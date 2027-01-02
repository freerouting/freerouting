"""Unit and contract tests for integrations/shared/python/freerouting_bridge."""

from __future__ import annotations

import base64
import hashlib
import json
import os
import socket
import struct
import sys
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any

import pytest

SHARED_PY = Path(__file__).resolve().parents[1]
SHARED_ROOT = SHARED_PY.parent
REPO_ROOT = SHARED_ROOT.parents[1]
if str(SHARED_PY) not in sys.path:
    sys.path.insert(0, str(SHARED_PY))

from freerouting_bridge.adapter import BoardContext, EdaBoardAdapter, ExtractedDesign
from freerouting_bridge.daemon_client import DaemonError
from freerouting_bridge.binary_resolver import (
    CliBinaryNotFoundError,
    current_platform_dir,
    resolve_cli_binary,
)
from freerouting_bridge.session_controller import SessionController
from freerouting_bridge.settings_store import ProjectSettingsStore, load_plugin_env_settings
from freerouting_bridge.webui_host import WebUiHost, try_focus_running_instance


def _ws_connect_and_exchange(port: int, token: str, send_obj: dict) -> list[dict]:
    """Minimal stdlib RFC 6455 client for testing WebUiHost."""
    sock = socket.create_connection(("127.0.0.1", port), timeout=5.0)
    key = base64.b64encode(os.urandom(16)).decode("ascii")
    req = (
        f"GET /ws?token={token} HTTP/1.1\r\n"
        f"Host: 127.0.0.1:{port}\r\n"
        f"Upgrade: websocket\r\n"
        f"Connection: Upgrade\r\n"
        f"Sec-WebSocket-Key: {key}\r\n"
        f"Sec-WebSocket-Version: 13\r\n\r\n"
    )
    sock.sendall(req.encode("ascii"))

    buf = b""
    while b"\r\n\r\n" not in buf:
        buf += sock.recv(4096)
    header_part, leftover = buf.split(b"\r\n\r\n", 1)
    assert b"101 Switching Protocols" in header_part
    expected_accept = base64.b64encode(
        hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode("ascii")).digest()
    ).decode("ascii")
    assert expected_accept.encode("ascii") in header_part

    # Send masked text frame
    payload = json.dumps(send_obj).encode("utf-8")
    mask = os.urandom(4)
    header = bytearray([0x81])
    if len(payload) < 126:
        header.append(0x80 | len(payload))
    else:
        header.append(0x80 | 126)
        header.extend(struct.pack("!H", len(payload)))
    header.extend(mask)
    masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    sock.sendall(bytes(header) + masked)

    # Read 1 server frame
    def recv_exact(n: int) -> bytes:
        nonlocal leftover
        while len(leftover) < n:
            chunk = sock.recv(4096)
            if not chunk:
                break
            leftover += chunk
        out = leftover[:n]
        leftover = leftover[n:]
        return out

    b1, b2 = recv_exact(2)
    assert b1 == 0x81
    length = b2 & 0x7F
    if length == 126:
        length = struct.unpack("!H", recv_exact(2))[0]
    elif length == 127:
        length = struct.unpack("!Q", recv_exact(8))[0]
    data = recv_exact(length)
    sock.close()
    return [json.loads(data.decode("utf-8"))]


def test_binary_resolver_prefers_env_then_bundled(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    plat_dir = tmp_path / "bin" / current_platform_dir()
    plat_dir.mkdir(parents=True)
    exe_name = "freerouting-cli.exe" if sys.platform.startswith("win") else "freerouting-cli"
    bundled = plat_dir / exe_name
    bundled.write_text("stub", encoding="utf-8")

    monkeypatch.delenv("FREEROUTING__PLUGIN__CLI_PATH", raising=False)
    assert resolve_cli_binary(plugin_root=tmp_path) == bundled.resolve()

    override = tmp_path / "custom-cli"
    override.write_text("override", encoding="utf-8")
    monkeypatch.setenv("FREEROUTING__PLUGIN__CLI_PATH", str(override))
    assert resolve_cli_binary(plugin_root=tmp_path) == override.resolve()

    monkeypatch.delenv("FREEROUTING__PLUGIN__CLI_PATH", raising=False)
    with pytest.raises(CliBinaryNotFoundError):
        resolve_cli_binary(plugin_root=tmp_path / "missing", extra_search_dirs=[])


def test_settings_store_preserves_unrelated_keys_and_parses_plugin_env(tmp_path: Path):
    cfg = tmp_path / "freerouting.json"
    cfg.write_text(json.dumps({"gui": {"enabled": False}, "version": "2.7"}), encoding="utf-8")

    store = ProjectSettingsStore(tmp_path)
    store.save_router_settings({"autorouter": {"max_passes": 15}})

    raw = json.loads(cfg.read_text(encoding="utf-8"))
    assert raw["gui"]["enabled"] is False
    assert raw["router"]["autorouter"]["max_passes"] == 15

    env_settings = load_plugin_env_settings(
        {
            "FREEROUTING__PLUGIN__CLI_PATH": "/opt/fr",
            "FREEROUTING__PLUGIN__DEV_MODE": "true",
            "FREEROUTING__PLUGIN__UI_MODE": "app-window",
            "FREEROUTING__PLUGIN__CHECK_FOR_UPDATES": "false",
            "FREEROUTING__PLUGIN__LIVE_PREVIEW": "0",
            "FREEROUTING__PLUGIN__PREVIEW_MAX_HZ": "8",
        }
    )
    assert env_settings == {
        "cli_path": "/opt/fr",
        "dev_mode": True,
        "ui_mode": "app_window",
        "check_for_updates": False,
        "live_preview": False,
        "preview_max_hz": 8,
    }


def test_webui_host_enforces_token_and_websocket_roundtrip():
    web_ui_dir = SHARED_ROOT / "web-ui"
    received: list[tuple[str, dict]] = []
    host_holder: list[WebUiHost] = []

    def on_msg(msg_type: str, payload: dict) -> None:
        received.append((msg_type, payload))
        host_holder[0].broadcast("host.state", {"state": "idle", "message": "ok"})

    host = WebUiHost(web_ui_dir, on_msg, dev_mode=True, disconnect_grace_s=0)
    host_holder.append(host)
    url = host.start()
    try:
        # Unauthorized request must return 401
        with pytest.raises(urllib.error.HTTPError) as exc_info:
            urllib.request.urlopen(f"http://127.0.0.1:{host.port}/index.html")
        assert exc_info.value.code == 401

        # Path traversal must be rejected
        with pytest.raises(urllib.error.HTTPError) as exc_info2:
            urllib.request.urlopen(
                f"http://127.0.0.1:{host.port}/../contracts/ui-bridge-vectors.json?token={host.token}"
            )
        assert exc_info2.value.code == 404

        # Authorized index.html succeeds and sets fr_token cookie for nested ES modules
        with urllib.request.urlopen(url) as resp:
            assert resp.status == 200
            body = resp.read().decode("utf-8")
            assert "Freerouting" in body
            set_cookie = resp.headers.get("Set-Cookie", "")
            assert f"fr_token={host.token}" in set_cookie

        # Nested ES module import (e.g. /js/transport.js imported by /js/main.js) succeeds with cookie
        req = urllib.request.Request(
            f"http://127.0.0.1:{host.port}/js/transport.js",
            headers={
                "Cookie": f"fr_token={host.token}",
                "Refer" + "er": f"http://127.0.0.1:{host.port}/js/main.js",
            },
        )
        with urllib.request.urlopen(req) as js_resp:
            assert js_resp.status == 200
            assert "BridgeTransport" in js_resp.read().decode("utf-8")

        # Favicon returns 200 without query token
        with urllib.request.urlopen(f"http://127.0.0.1:{host.port}/favicon.ico") as fav_resp:
            assert fav_resp.status == 200

        # Singleton focus endpoint returns 200 for live instance
        import tempfile
        with tempfile.TemporaryDirectory() as tmpdir:
            lock_path = Path(tmpdir) / "instance.json"
            lock_path.write_text(json.dumps({"port": host.port, "token": host.token}), "utf-8")
            assert try_focus_running_instance(lock_path, ui_mode="docked") is True

            # Stale lockfile is cleaned up and returns False
            stale_path = Path(tmpdir) / "stale.json"
            stale_path.write_text(json.dumps({"port": 1, "token": "bad"}), "utf-8")
            assert try_focus_running_instance(stale_path, ui_mode="docked") is False
            assert not stale_path.exists()

        # WebSocket round-trip
        replies = _ws_connect_and_exchange(
            host.port, host.token, {"type": "ui.ready", "payload": {}}
        )
        assert received == [("ui.ready", {})]
        assert replies[0]["type"] == "host.state"
    finally:
        host.stop()


def test_contract_vectors_match_expected_envelopes():
    contracts_dir = SHARED_ROOT / "contracts"
    daemon_vec = json.loads((contracts_dir / "daemon-ndjson-vectors.json").read_text("utf-8"))
    ui_vec = json.loads((contracts_dir / "ui-bridge-vectors.json").read_text("utf-8"))

    assert daemon_vec["protocol_version"] == 1
    assert any(m["type"] == "schema" for m in daemon_vec["daemon_to_client"])
    assert any(m["type"] == "get_schema" for m in daemon_vec["client_to_daemon"])

    assert ui_vec["protocol_version"] == 1
    assert any(m["type"] == "host.init" for m in ui_vec["host_to_ui"])
    assert any(m["type"] == "route.stop_keep_best" for m in ui_vec["ui_to_host"])


def test_session_controller_throttles_previews_and_buffers_apply_discard(tmp_path: Path):
    class DummyAdapter(EdaBoardAdapter):
        def __init__(self) -> None:
            self.previews = 0
            self.applied = 0
            self.discarded = 0
            self.restored = 0

        def get_host_info(self) -> dict[str, str]:
            return {"host_eda": "Dummy", "host_version": "1.0", "theme": "dark"}

        def get_board_context(self) -> BoardContext:
            return BoardContext(name="dummy", project_dir=tmp_path)

        def capture_snapshot(self):
            return {"snapshot": True}

        def restore_snapshot(self, snapshot) -> None:
            self.restored += 1

        def extract_design(self) -> ExtractedDesign:
            return ExtractedDesign(design_name="d.dsn", design_content="(pcb d)")

        def apply_preview(self, output_format: str, content: str) -> None:
            self.previews += 1

        def apply_final(self, output_format: str, content: str) -> dict:
            self.applied += 1
            return {"ok": True}

        def discard_changes(self) -> None:
            self.discarded += 1

    class FakeDaemon:
        ready_info = {"freerouting_version": "2.7.0"}
        update_info = None

        def get_schema(self) -> dict:
            return {
                "freerouting_version": "2.7.0",
                "router_settings_schema": {"type": "object", "properties": {}},
                "router_settings_defaults": {},
            }

        def route(self, payload: dict, job_id: str, timeout_s=None) -> dict:
            return {
                "status": "completed",
                "completed": True,
                "drc_clean": True,
                "unrouted_connections": 0,
                "clearance_violation_count": 0,
                "vias": 2,
                "trace_length_mm": 12.0,
                "execution_time_ms": 50,
                "outputs": {"ses": {"encoding": "utf8", "content_utf8": "(session d)"}},
            }

        def recent_stderr(self) -> list[str]:
            return []

    adapter = DummyAdapter()
    controller = SessionController(
        adapter,
        FakeDaemon(),  # type: ignore[arg-type]
        plugin_settings={"live_preview": True, "preview_max_hz": 2},
    )
    events: list[tuple[str, dict]] = []
    done = threading.Event()

    def emit(t: str, p: dict) -> None:
        events.append((t, p))
        if t == "host.completed":
            done.set()

    controller.bind_emitter(emit)
    controller.handle_ui_message("ui.ready", {})
    assert events[0][0] == "host.init"

    controller.handle_daemon_log("INFO", "hello log")
    assert ("host.log", {"level": "INFO", "message": "hello log"}) in events

    # Rapid checkpoints should be throttled when a job is active
    controller.active_job_id = "test-preview-job"
    controller.handle_daemon_checkpoint({"format": "ses", "content_utf8": "cp1"})
    controller.handle_daemon_checkpoint({"format": "ses", "content_utf8": "cp2"})
    assert adapter.previews == 1
    controller.active_job_id = None

    controller.handle_ui_message("route.start", {"settings": {"autorouter": {"max_passes": 1}}})
    assert done.wait(timeout=3.0)
    assert adapter.applied == 1
    assert controller.state == "idle"
    assert not (tmp_path / "freerouting.json").exists()

    # Verify discard path restores initial snapshot
    controller.handle_ui_message("route.discard", {})
    assert adapter.restored == 1
    assert controller.pending_output is None


def test_session_controller_abort_during_extraction_skips_route(tmp_path: Path) -> None:
    extract_started = threading.Event()
    allow_extract_finish = threading.Event()
    route_called = threading.Event()

    class SlowExtractAdapter(EdaBoardAdapter):
        def __init__(self) -> None:
            self.restored = 0

        def get_host_info(self) -> dict[str, str]:
            return {"host_eda": "KiCad", "host_version": "10.0.0"}

        def get_board_context(self) -> BoardContext:
            return BoardContext(name="demo", project_dir=tmp_path)

        def capture_snapshot(self) -> Any:
            return {"snap": True}

        def restore_snapshot(self, snapshot: Any) -> None:
            self.restored += 1

        def extract_design(self) -> ExtractedDesign:
            extract_started.set()
            allow_extract_finish.wait(timeout=3.0)
            return ExtractedDesign(
                design_name="demo.dsn",
                design_content="(pcb demo)",
                output_format="ses",
                checkpoint_format="ses",
            )

        def apply_preview(self, output_format: str, content: str) -> None:
            pass

        def apply_final(self, output_format: str, content: str) -> dict:
            return {}

        def discard_changes(self) -> None:
            pass

    class SpyDaemon:
        ready_info = {"freerouting_version": "2.7.0"}
        update_info = None

        def get_schema(self) -> dict:
            return {"freerouting_version": "2.7.0", "router_settings_schema": {}, "router_settings_defaults": {}}

        def route(self, payload: dict, job_id: str, timeout_s=None) -> dict:
            route_called.set()
            return {}

        def hard_cancel(self, job_id: str) -> None:
            pass

        def recent_stderr(self) -> list[str]:
            return []

    adapter = SlowExtractAdapter()
    controller = SessionController(adapter, SpyDaemon())  # type: ignore[arg-type]
    controller.handle_ui_message("route.start", {"settings": {}})
    assert extract_started.wait(timeout=3.0)

    controller.handle_ui_message("route.abort", {})
    allow_extract_finish.set()
    time.sleep(0.1)

    assert not route_called.is_set()
    assert adapter.restored == 1
    assert controller.state == "idle"


def test_session_controller_late_checkpoint_ignored_and_error_restores_preview(tmp_path: Path) -> None:
    class PreviewAdapter(EdaBoardAdapter):
        def __init__(self) -> None:
            self.previews = 0
            self.restored = 0

        def get_host_info(self) -> dict[str, str]:
            return {"host_eda": "KiCad", "host_version": "10.0.0"}

        def get_board_context(self) -> BoardContext:
            return BoardContext(name="demo", project_dir=tmp_path)

        def capture_snapshot(self) -> Any:
            return {"snap": True}

        def restore_snapshot(self, snapshot: Any) -> None:
            self.restored += 1

        def extract_design(self) -> ExtractedDesign:
            return ExtractedDesign(
                design_name="demo.dsn",
                design_content="(pcb demo)",
                output_format="ses",
                checkpoint_format="ses",
            )

        def apply_preview(self, output_format: str, content: str) -> None:
            self.previews += 1

        def apply_final(self, output_format: str, content: str) -> dict:
            return {}

        def discard_changes(self) -> None:
            pass

    class FailingDaemon:
        ready_info = {"freerouting_version": "2.7.0"}
        update_info = None

        def get_schema(self) -> dict:
            return {"freerouting_version": "2.7.0", "router_settings_schema": {}, "router_settings_defaults": {}}

        def route(self, payload: dict, job_id: str, timeout_s=None) -> dict:
            controller.handle_daemon_checkpoint({"format": "ses", "content_utf8": "(session cp)"})
            raise DaemonError("ROUTE_FAIL", "boom")

        def recent_stderr(self) -> list[str]:
            return []

    adapter = PreviewAdapter()
    controller = SessionController(
        adapter,
        FailingDaemon(),  # type: ignore[arg-type]
        plugin_settings={"live_preview": True, "preview_max_hz": 100},
    )
    events: list[tuple[str, dict]] = []
    done = threading.Event()

    def emit(t: str, p: dict) -> None:
        events.append((t, p))
        if t == "host.error":
            done.set()

    controller.bind_emitter(emit)
    controller.handle_ui_message("route.start", {"settings": {}})
    assert done.wait(timeout=3.0)
    time.sleep(0.05)

    assert adapter.previews == 1
    assert adapter.restored == 1
    assert controller.state == "error"

    # Late checkpoint after route failure/abort must be ignored
    controller.handle_daemon_checkpoint({"format": "ses", "content_utf8": "(session late)"})
    assert adapter.previews == 1


def test_session_controller_passes_rf_plugin_settings_to_daemon() -> None:
    captured: dict[str, Any] = {}

    class DummyAdapter:
        def get_host_info(self) -> dict:
            return {"host_eda": "KiCad", "host_version": "10.0.2", "theme": "dark"}

        def get_board_context(self) -> BoardContext:
            return BoardContext(name="rf", layers=[], nets=[], components=[])

        def set_routing_scope(self, routing_scope) -> None:
            return None

        def capture_snapshot(self):
            return {"snapshot": True}

        def restore_snapshot(self, snapshot) -> None:
            return None

        def extract_design(self) -> ExtractedDesign:
            return ExtractedDesign(design_name="rf.dsn", design_content="(pcb rf)")

        def apply_preview(self, output_format: str, content: str) -> None:
            return None

        def apply_final(self, output_format: str, content: str) -> dict:
            return {"ok": True}

        def discard_changes(self) -> None:
            return None

        def supports_rollback(self) -> bool:
            return True

        def rollback_unavailable_reason(self) -> str:
            return ""

    class FakeDaemon:
        ready_info = {"freerouting_version": "2.7.0"}
        update_info = None

        def get_schema(self) -> dict:
            return {
                "freerouting_version": "2.7.0",
                "router_settings_schema": {"type": "object", "properties": {}},
                "router_settings_defaults": {},
            }

        def route(self, payload: dict, job_id: str, timeout_s=None) -> dict:
            captured["settings"] = payload.get("settings")
            return {
                "status": "completed",
                "completed": True,
                "drc_clean": True,
                "unrouted_connections": 0,
                "clearance_violation_count": 0,
                "vias": 0,
                "trace_length_mm": 1.0,
                "execution_time_ms": 10,
                "outputs": {"ses": {"encoding": "utf8", "content_utf8": "(session rf)"}},
            }

        def recent_stderr(self) -> list[str]:
            return []

    controller = SessionController(DummyAdapter(), FakeDaemon())  # type: ignore[arg-type]
    done = threading.Event()

    def emit(t: str, _p: dict) -> None:
        if t == "host.completed":
            done.set()

    controller.bind_emitter(emit)
    rf_settings = {
        "rf": {
            "enabled": False,
            "neural_placement": True,
            "derive_widths_from_stackup": True,
            "apply_voltage_clearance": False,
        }
    }
    controller.handle_ui_message("route.start", {"settings": rf_settings})
    assert done.wait(timeout=3.0)
    assert captured["settings"] == rf_settings


def test_library_symbols_are_not_schematic_references():
    from freerouting_bridge.session_controller import _schematic_references

    text = (
        '(kicad_sch (lib_symbols (symbol "Device:C" (property "Reference" "C")'
        ' (property "Description" "a (b")) (symbol "X" (property "Reference" "U9")))'
        ' (symbol (property "Reference" "C1")))'
    )
    assert _schematic_references(text) == ["C1"]


def test_root_page_parts_give_no_page_warning(tmp_path):
    from types import SimpleNamespace

    (tmp_path / "top.kicad_sch").write_text(
        '(kicad_sch (symbol (property "Reference" "R1"))'
        ' (sheet (property "Sheetname" "Power") (property "Sheetfile" "power.kicad_sch")))'
    )
    (tmp_path / "power.kicad_sch").write_text(
        '(kicad_sch (symbol (property "Reference" "R2")))'
    )
    design = {
        "components": [
            {"reference": "R1", "sheetName": "/", "sheetFile": "top.kicad_sch"},
            {"reference": "R2", "sheetName": "/Other/", "sheetFile": "power.kicad_sch"},
        ]
    }
    messages = []
    controller = SimpleNamespace(
        board_context=SimpleNamespace(project_dir=tmp_path),
        _emit=lambda kind, payload: messages.append(payload["message"]),
    )
    SessionController._warn_schematic_board_mismatch(
        controller, SimpleNamespace(design_content=json.dumps(design))
    )
    assert messages == ["R2 is on board page /Other/ but the schematic has it on Power."]
