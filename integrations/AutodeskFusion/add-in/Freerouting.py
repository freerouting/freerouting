"""Autodesk Fusion Electronics Add-In entrypoint hosting the Shared Web UI Palette."""

from __future__ import annotations

import logging
import sys
import threading
from pathlib import Path
from typing import Any, Dict

logger = logging.getLogger("freerouting.fusion_addin")

_PALETTE_ID = "app_freerouting_palette_v2"
_CMD_ID = "app_freerouting_route_cmd"
_TEXT_CMD_EVENT_ID = "app_freerouting_text_cmd_event"

_STATE: Dict[str, Any] = {
    "daemon": None,
    "host": None,
    "controller": None,
    "handlers": [],
    "text_cmd_event": None,
    "text_cmd_handler": None,
}


def _execute_fusion_text_command(app: Any, cmd: str) -> str:
    """Executes an Electronics command on Fusion's main thread, trying Electron.run if needed."""
    try:
        res = str(app.executeTextCommand(cmd))
        if res and "unknown" not in res.lower() and "error" not in res.lower():
            return res
    except Exception as first_exc:
        if not cmd.lstrip().lower().startswith("electron."):
            try:
                return str(app.executeTextCommand(f"Electron.run {cmd}"))
            except Exception:
                # Re-raise original error if Electron.run fallback also fails.
                raise first_exc
        raise
    if not cmd.lstrip().lower().startswith("electron."):
        try:
            return str(app.executeTextCommand(f"Electron.run {cmd}"))
        except Exception:
            # Return original response if Electron.run also fails.
            return res
    return res


def _make_main_thread_command_runner(app: Any):
    """Creates a thread-safe executeTextCommand wrapper using a Fusion CustomEvent."""
    import adsk.core

    pending_lock = threading.Lock()
    pending_box: Dict[str, Any] = {}

    try:
        app.unregisterCustomEvent(_TEXT_CMD_EVENT_ID)
    except Exception:
        # Event may not exist yet on first run.
        pass

    custom_event = app.registerCustomEvent(_TEXT_CMD_EVENT_ID)

    class TextCmdHandler(adsk.core.CustomEventHandler):
        def notify(self, args: Any) -> None:
            cmd = getattr(args, "additionalInfo", "") or ""
            with pending_lock:
                done_evt = pending_box.get("done")
            try:
                res = _execute_fusion_text_command(app, cmd)
                with pending_lock:
                    pending_box["result"] = res
                    pending_box["error"] = None
            except Exception as exc:
                with pending_lock:
                    pending_box["result"] = ""
                    pending_box["error"] = exc
            finally:
                if done_evt is not None:
                    done_evt.set()

    handler = TextCmdHandler()
    custom_event.add(handler)
    _STATE["text_cmd_event"] = custom_event
    _STATE["text_cmd_handler"] = handler

    def run_cmd(cmd: str) -> str:
        if threading.current_thread() is threading.main_thread():
            return _execute_fusion_text_command(app, cmd)
        done = threading.Event()
        with pending_lock:
            pending_box["done"] = done
            pending_box["result"] = ""
            pending_box["error"] = None
        app.fireCustomEvent(_TEXT_CMD_EVENT_ID, cmd)
        if not done.wait(timeout=60.0):
            raise TimeoutError(f"Timed out waiting for Fusion main thread to run: {cmd}")
        with pending_lock:
            err = pending_box.get("error")
            res = str(pending_box.get("result", ""))
        if err is not None:
            raise err
        return res

    return run_cmd


def _resolve_shared_paths(here: Path) -> tuple[Path, Path]:
    add_in_root = here
    shared_py_candidates = [
        add_in_root / "_shared" / "python",
        add_in_root.parents[1] / "shared" / "python",
    ]
    web_ui_candidates = [
        add_in_root / "_shared" / "web-ui",
        add_in_root.parents[1] / "shared" / "web-ui",
    ]
    for p in (add_in_root, *shared_py_candidates):
        if p.is_dir() and str(p) not in sys.path:
            sys.path.insert(0, str(p))
    web_ui_dir = next((p for p in web_ui_candidates if p.is_dir()), web_ui_candidates[0])
    return add_in_root, web_ui_dir


def open_freerouting_panel(app: Any, ui: Any) -> None:
    """Starts daemon + loopback WebUiHost and opens the Shared Web UI in a docked Palette."""
    here = Path(__file__).resolve().parent
    add_in_root, web_ui_dir = _resolve_shared_paths(here)

    import importlib
    import fusion_adapter

    importlib.reload(fusion_adapter)
    from freerouting_bridge.binary_resolver import resolve_cli_binary
    from freerouting_bridge.daemon_client import DaemonClient
    from freerouting_bridge.session_controller import SessionController
    from freerouting_bridge.settings_store import ProjectSettingsStore
    from freerouting_bridge.webui_host import WebUiHost, launch_ui_url
    from fusion_adapter import FusionBoardAdapter

    stop_runtime()

    cmd_runner = _make_main_thread_command_runner(app) if app is not None else None
    adapter = FusionBoardAdapter(app=app, command_runner=cmd_runner)
    store = ProjectSettingsStore(adapter.get_board_context().project_dir)
    plugin_settings = store.load_plugin_settings()
    cli_bin = resolve_cli_binary(
        plugin_root=add_in_root,
        explicit_path=plugin_settings.get("cli_path"),
    )

    controller_ref: list[SessionController] = []

    def on_progress(msg: Dict[str, Any]) -> None:
        if controller_ref:
            controller_ref[0].handle_daemon_progress(msg)

    def on_checkpoint(msg: Dict[str, Any]) -> None:
        if controller_ref:
            controller_ref[0].handle_daemon_checkpoint(msg)

    def on_update(msg: Dict[str, Any]) -> None:
        if controller_ref:
            controller_ref[0].handle_daemon_update_available(msg)

    def on_log(level: str, line: str) -> None:
        if controller_ref:
            controller_ref[0].handle_daemon_log(level, line)

    daemon = DaemonClient(
        cli_bin,
        check_for_updates=bool(plugin_settings.get("check_for_updates", True)),
        on_progress=on_progress,
        on_checkpoint=on_checkpoint,
        on_update_available=on_update,
        on_log=on_log,
    )
    daemon.start()

    controller = SessionController(
        adapter,
        daemon,
        settings_store=store,
        plugin_settings=plugin_settings,
    )
    controller_ref.append(controller)

    host = WebUiHost(
        web_ui_dir,
        controller.handle_ui_message,
        dev_mode=bool(plugin_settings.get("dev_mode", False)),
        disconnect_grace_s=0,
    )
    controller.bind_emitter(host.broadcast)
    url = host.start()

    _STATE["daemon"] = daemon
    _STATE["host"] = host
    _STATE["controller"] = controller

    ui_mode = str(plugin_settings.get("ui_mode", "docked")).lower()
    if ui_mode in ("auto", "docked") and ui is not None and hasattr(ui, "palettes"):
        existing = ui.palettes.itemById(_PALETTE_ID)
        if existing:
            existing.deleteMe()
        palette = ui.palettes.add(
            _PALETTE_ID,
            "Freerouting",
            url,
            True,
            True,
            True,
            925,
            970,
        )
        try:
            import adsk.core

            palette.dockingState = adsk.core.PaletteDockingStates.PaletteDockingStateFloating
        except Exception:
            # Docking state adjustment is optional across Fusion versions.
            pass
        try:
            palette.width = 925
            palette.height = 970
        except Exception:
            # Some Fusion builds expose width/height as read-only.
            pass
        palette.isVisible = True
        try:
            palette.width = 925
            palette.height = 970
            if palette.width < 900 or palette.height < 900:
                palette.setMinimumSize(925, 970)
                palette.setMinimumSize(420, 480)
        except Exception:
            # Some Fusion builds do not allow resizing palettes programmatically.
            pass
    else:
        launch_ui_url(url, ui_mode=ui_mode)


def stop_runtime() -> None:
    if _STATE["host"] is not None:
        try:
            _STATE["host"].stop()
        except Exception as exc:
            logger.debug("Ignoring host stop error during Fusion add-in shutdown: %s", exc)
        _STATE["host"] = None
    if _STATE["daemon"] is not None:
        try:
            _STATE["daemon"].shutdown()
        except Exception as exc:
            logger.debug("Ignoring daemon shutdown error during Fusion add-in shutdown: %s", exc)
        _STATE["daemon"] = None
    _STATE["controller"] = None


def _find_pcb_addins_panel(ui: Any) -> Any:
    """Finds the Electronics 2D PCB Add-Ins toolbar panel across Fusion versions."""
    workspace = None
    for ws_id in (
        "BoardLayoutEnvironement",
        "BoardLayoutEnvironment",
        "FusionElectronicsPCBWorkspace",
    ):
        workspace = ui.workspaces.itemById(ws_id)
        if workspace:
            break
    if workspace is None:
        active = getattr(ui, "activeWorkspace", None)
        if active is not None and (
            "boardlayout" in active.id.lower() or "pcb" in active.id.lower()
        ):
            workspace = active
    if workspace is None:
        return None

    for panel_id in ("EaglePcbScriptsAddinsPanel", "SolidScriptsAddinsPanel"):
        panel = workspace.toolbarPanels.itemById(panel_id)
        if panel:
            return panel
    for panel in workspace.toolbarPanels:
        if panel.id.endswith("ScriptsAddinsPanel"):
            return panel
    return None


def run(_context: Any) -> None:  # pragma: no cover - Fusion host entrypoint
    import adsk.core

    app = adsk.core.Application.get()
    ui = app.userInterface

    existing_cmd = ui.commandDefinitions.itemById(_CMD_ID)
    if existing_cmd:
        existing_cmd.deleteMe()

    resource_dir = Path(__file__).resolve().parent / "resources"
    if resource_dir.is_dir():
        cmd_def = ui.commandDefinitions.addButtonDefinition(
            _CMD_ID,
            "Freerouting",
            "Auto-route active PCB with Freerouting",
            str(resource_dir),
        )
    else:
        cmd_def = ui.commandDefinitions.addButtonDefinition(
            _CMD_ID,
            "Freerouting",
            "Auto-route active PCB with Freerouting",
        )

    class CommandCreatedHandler(adsk.core.CommandCreatedEventHandler):
        def notify(self, _args: Any) -> None:
            open_freerouting_panel(app, ui)

    on_created = CommandCreatedHandler()
    cmd_def.commandCreated.add(on_created)
    _STATE["handlers"].append(on_created)

    panel = _find_pcb_addins_panel(ui)
    if panel:
        ctrl = panel.controls.itemById(_CMD_ID)
        if not ctrl:
            ctrl = panel.controls.addCommand(cmd_def)
        try:
            ctrl.isPromoted = True
            ctrl.isPromotedByDefault = True
        except Exception:
            # Promotion is optional; command remains accessible under the ADD-INS dropdown.
            pass


def stop(_context: Any) -> None:  # pragma: no cover - Fusion host entrypoint
    import adsk.core

    stop_runtime()
    app = adsk.core.Application.get()
    ui = app.userInterface
    panel = _find_pcb_addins_panel(ui)
    if panel:
        ctrl = panel.controls.itemById(_CMD_ID)
        if ctrl:
            ctrl.deleteMe()
    palette = ui.palettes.itemById(_PALETTE_ID)
    if palette:
        palette.deleteMe()
    cmd_def = ui.commandDefinitions.itemById(_CMD_ID)
    if cmd_def:
        cmd_def.deleteMe()
    _STATE["handlers"].clear()
