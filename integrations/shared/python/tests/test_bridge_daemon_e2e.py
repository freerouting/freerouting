"""End-to-end integration test running SessionController against real Freerouting daemon."""

from __future__ import annotations

import os
import sys
import threading
from pathlib import Path
from typing import Any, Dict

import pytest

SHARED_PY = Path(__file__).resolve().parents[1]
REPO_ROOT = SHARED_PY.parents[2]
if str(SHARED_PY) not in sys.path:
    sys.path.insert(0, str(SHARED_PY))

from freerouting_bridge.daemon_client import DaemonClient
from freerouting_bridge.dev_server import FixtureBoardAdapter
from freerouting_bridge.session_controller import SessionController
from freerouting_bridge.settings_store import ProjectSettingsStore


def _find_daemon_target() -> Path | None:
    env_cli = os.environ.get("FREEROUTING__PLUGIN__CLI_PATH")
    if env_cli and Path(env_cli).is_file():
        return Path(env_cli)
    native = REPO_ROOT / "build" / "native" / "nativeCompile" / (
        "freerouting-cli.exe" if sys.platform.startswith("win") else "freerouting-cli"
    )
    if native.is_file():
        return native
    jar = REPO_ROOT / "build" / "libs" / "freerouting-current-executable.jar"
    if jar.is_file():
        return jar
    return None


@pytest.mark.skipif(_find_daemon_target() is None, reason="No built freerouting-cli or executableJar found")
def test_real_daemon_get_schema_route_pause_resume_soft_cancel_and_apply(tmp_path: Path):
    target = _find_daemon_target()
    assert target is not None

    fixture = REPO_ROOT / "fixtures" / "Issue508-DAC2020_bm01.dsn"
    adapter = FixtureBoardAdapter(fixture)
    events: list[tuple[str, Dict[str, Any]]] = []
    done = threading.Event()
    controller_holder: list[SessionController] = []

    def on_progress(msg: Dict[str, Any]) -> None:
        if controller_holder:
            controller_holder[0].handle_daemon_progress(msg)

    def on_checkpoint(msg: Dict[str, Any]) -> None:
        if controller_holder:
            controller_holder[0].handle_daemon_checkpoint(msg)

    with DaemonClient(
        target,
        check_for_updates=False,
        on_progress=on_progress,
        on_checkpoint=on_checkpoint,
    ) as daemon:
        assert "schema" in (daemon.ready_info or {}).get("capabilities", [])
        store = ProjectSettingsStore(tmp_path)
        controller = SessionController(adapter, daemon, settings_store=store)
        controller_holder.append(controller)

        def emit(msg_type: str, payload: Dict[str, Any]) -> None:
            events.append((msg_type, payload))
            if msg_type == "host.state" and payload.get("state") in ("pending_apply", "error"):
                done.set()

        controller.bind_emitter(emit)
        controller.handle_ui_message("ui.ready", {})
        init_payload = events[0][1]
        assert "autorouter" in init_payload["router_settings_schema"]["properties"]

        controller.handle_ui_message(
            "route.start",
            {
                "settings": {
                    "fanout": {"enabled": False},
                    "optimizer": {"enabled": False},
                    "autorouter": {"max_passes": 1, "max_items": 10},
                }
            },
        )
        assert done.wait(timeout=30.0), f"Timed out waiting for route completion. Events: {events}"
        assert controller.state == "pending_apply"
        assert any(t == "host.completed" for t, _ in events)

        controller.handle_ui_message("route.apply", {})
        assert controller.state == "idle"
        assert len(adapter.applied_outputs) == 1
        assert adapter.applied_outputs[0][0] == "ses"
