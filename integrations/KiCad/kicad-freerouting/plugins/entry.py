"""Pure-IPC entrypoint for the KiCad v2.7+ Freerouting plugin."""

from __future__ import annotations

import argparse
import logging
import os
import sys
import threading
from pathlib import Path
from typing import Any, Dict, Optional, Tuple


def _drop_inherited_kicad_pythonpath() -> None:
    """Keep plugin-venv packages ahead of KiCad's inherited PYTHONPATH.

    On Linux, KiCad sets PYTHONPATH to its SWIG scripting directory, typically
    ``/usr/lib/python3/dist-packages``, and the IPC plugin process inherits that
    value. ``google.protobuf`` is a namespace package, so the distro protobuf
    then shadows the venv copy required by kipy and import fails with
    ``cannot import name 'runtime_version'``.
    """
    raw = os.environ.pop("PYTHONPATH", "")
    if not raw:
        return

    drop: set[str] = set()
    for part in raw.split(os.pathsep):
        if not part:
            continue
        try:
            drop.add(str(Path(part).resolve()))
        except OSError:
            drop.add(part)

    keep: set[str] = set()
    venv = os.environ.get("VIRTUAL_ENV")
    if venv:
        root = Path(venv)
        try:
            keep.add(str(root.resolve()))
        except OSError:
            keep.add(str(root))
        for site in root.glob("lib/python*/site-packages"):
            try:
                keep.add(str(site.resolve()))
            except OSError:
                keep.add(str(site))

    drop -= keep
    if not drop:
        return

    cleaned: list[str] = []
    for entry in sys.path:
        resolved = entry
        if entry:
            try:
                resolved = str(Path(entry).resolve())
            except OSError:
                resolved = entry
        if entry not in drop and resolved not in drop:
            cleaned.append(entry)
    sys.path[:] = cleaned


def _hide_windows_console() -> None:
    if sys.platform == "win32":
        try:
            import ctypes

            hwnd = ctypes.windll.kernel32.GetConsoleWindow()
            if hwnd:
                ctypes.windll.user32.ShowWindow(hwnd, 0)
        except Exception:
            # Non-fatal: console hiding is purely cosmetic on Windows.
            return


def _resolve_paths(here: Path) -> Tuple[Path, Path]:
    """Configures sys.path and returns (plugin_root, web_ui_dir)."""
    plugins_dir = here / "plugins" if (here / "plugins").is_dir() else here
    plugin_root = plugins_dir.parent
    ipc_bridge_dir = plugins_dir / "ipc_bridge"

    # Packaged layout: plugins/_shared/python + plugins/_shared/web-ui
    # Repo dev layout: integrations/shared/python + integrations/shared/web-ui
    shared_py_candidates = [
        plugins_dir / "_shared" / "python",
        plugin_root.parent.parent / "shared" / "python",
    ]
    web_ui_candidates = [
        plugins_dir / "_shared" / "web-ui",
        plugin_root.parent.parent / "shared" / "web-ui",
    ]

    for p in (plugins_dir, ipc_bridge_dir, *shared_py_candidates):
        if p.is_dir() and str(p) not in sys.path:
            sys.path.insert(0, str(p))

    web_ui_dir = next((p for p in web_ui_candidates if p.is_dir()), web_ui_candidates[0])
    return plugins_dir, web_ui_dir


def main(argv: Optional[list[str]] = None) -> int:
    _hide_windows_console()
    _drop_inherited_kicad_pythonpath()
    here = Path(__file__).resolve().parent
    plugin_root, web_ui_dir = _resolve_paths(here)

    log_dir = (
        Path(os.environ.get("LOCALAPPDATA", Path.home())) / "freerouting" / "logs" / "kicad"
        if sys.platform == "win32"
        else Path.home() / ".local" / "share" / "freerouting" / "logs" / "kicad"
    )
    log_dir.mkdir(parents=True, exist_ok=True)
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
        handlers=[logging.FileHandler(log_dir / "kicad_plugin.log", encoding="utf-8")],
    )
    logger = logging.getLogger("freerouting.kicad_entry")

    parser = argparse.ArgumentParser(description="Freerouting Pure-IPC KiCad Plugin")
    parser.add_argument("--socket", type=str, default=None, help="KiCad IPC socket path")
    parser.add_argument("--record", type=Path, default=None, help="Record extracted board JSON")
    parser.add_argument("--ui-mode", type=str, default=None, help="auto|app_window|browser|docked")
    args = parser.parse_args(argv)

    from freerouting_bridge.binary_resolver import resolve_cli_binary
    from freerouting_bridge.daemon_client import DaemonClient
    from freerouting_bridge.session_controller import SessionController
    from freerouting_bridge.settings_store import ProjectSettingsStore
    from freerouting_bridge.webui_host import (
        WebUiHost,
        launch_ui_url,
        try_focus_running_instance,
    )
    from kicad_adapter import KiCadBoardAdapter

    ui_mode_hint = args.ui_mode or "app_window"
    lock_file = log_dir.parent.parent / "run" / "kicad_ui_instance.json"
    if try_focus_running_instance(lock_file, ui_mode=ui_mode_hint):
        logger.info("Existing Freerouting Web UI instance focused; exiting secondary launcher.")
        return 0

    adapter = KiCadBoardAdapter(socket_path=args.socket, record_path=args.record)

    # Probe project dir if IPC is up; otherwise still launch UI with an actionable error.
    project_dir = None
    ipc_error: Optional[str] = None
    try:
        ctx = adapter.get_board_context()
        project_dir = ctx.project_dir
    except Exception as exc:
        ipc_error = str(exc)
        logger.warning("KiCad IPC preflight failed: %s", ipc_error)

    store = ProjectSettingsStore(project_dir)
    plugin_settings = store.load_plugin_settings()
    plugins_dir = here / "plugins" if (here / "plugins").is_dir() else here
    try:
        cli_binary = resolve_cli_binary(
            plugin_root=plugins_dir,
            explicit_path=plugin_settings.get("cli_path"),
        )
    except Exception:
        logger.exception("Could not locate the Freerouting CLI binary.")
        raise

    stop_event = threading.Event()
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

    with DaemonClient(
        cli_binary,
        check_for_updates=bool(plugin_settings.get("check_for_updates", True)),
        on_progress=on_progress,
        on_checkpoint=on_checkpoint,
        on_update_available=on_update,
        on_log=on_log,
    ) as daemon:
        if ipc_error is not None:
            # Serve UI with clear IPC enablement guidance
            def on_error_ui_msg(msg_type: str, _payload: Dict[str, Any]) -> None:
                if msg_type == "ui.ready":
                    host.broadcast(
                        "host.init",
                        {
                            "protocol_version": 1,
                            "host_eda": "KiCad",
                            "host_version": "",
                            "freerouting_version": (daemon.ready_info or {}).get(
                                "freerouting_version", ""
                            ),
                            "theme": "dark",
                            "state": "error",
                            "board": {"name": "Disconnected", "layers": []},
                            "router_settings_schema": {"type": "object", "properties": {}},
                            "router_settings_defaults": {},
                            "saved_settings": {},
                            "plugin_settings": plugin_settings,
                        },
                    )
                    host.broadcast(
                        "host.error",
                        {
                            "code": "IPC_UNAVAILABLE",
                            "message": "KiCad IPC API is not available.",
                            "details": ipc_error,
                        },
                    )

            host = WebUiHost(
                web_ui_dir,
                on_error_ui_msg,
                dev_mode=bool(plugin_settings.get("dev_mode", False)),
                on_idle_disconnect=stop_event.set,
            )
        else:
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
                on_idle_disconnect=stop_event.set,
            )
            controller.bind_emitter(host.broadcast)

        import json

        url = host.start()
        lock_file.parent.mkdir(parents=True, exist_ok=True)
        lock_file.write_text(
            json.dumps({"pid": os.getpid(), "port": host.port, "token": host.token}),
            encoding="utf-8",
        )
        ui_mode = args.ui_mode or str(plugin_settings.get("ui_mode", "app_window"))
        launch_ui_url(url, ui_mode=ui_mode)

        try:
            stop_event.wait()
        except KeyboardInterrupt:
            # Allow normal cleanup on Ctrl+C.
            stop_event.set()
        finally:
            try:
                lock_file.unlink(missing_ok=True)
            except OSError:
                # Ignore lockfile cleanup failure on exit; stale PID checks handle leftovers.
                pass
            host.stop()

    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except SystemExit:
        raise
    except Exception:
        logging.getLogger("freerouting.kicad_entry").exception("Plugin startup failed")
        raise
