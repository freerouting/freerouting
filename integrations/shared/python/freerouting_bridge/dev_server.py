"""Standalone dev server to develop and test Shared Web UI without launching any EDA."""

from __future__ import annotations

import argparse
import sys
import threading
import time
from pathlib import Path
from typing import Any, Dict

from .adapter import BoardContext, EdaBoardAdapter, ExtractedDesign
from .binary_resolver import resolve_cli_binary
from .daemon_client import DaemonClient
from .session_controller import SessionController
from .settings_store import ProjectSettingsStore
from .webui_host import WebUiHost, launch_ui_url


class FixtureBoardAdapter(EdaBoardAdapter):
    """EdaBoardAdapter backed by a local DSN or KiCad JSON fixture file."""

    def __init__(self, fixture_path: Path):
        self.fixture_path = Path(fixture_path).resolve()
        self.applied_outputs: list[tuple[str, str]] = []
        self.preview_count = 0

    def get_host_info(self) -> Dict[str, str]:
        return {
            "host_eda": "Fixture Dev Host",
            "host_version": "dev",
            "theme": "dark",
        }

    def get_board_context(self) -> BoardContext:
        return BoardContext(
            name=self.fixture_path.stem,
            layers=[
                {"index": 0, "name": "F.Cu", "type": "signal"},
                {"index": 1, "name": "B.Cu", "type": "signal"},
            ],
            nets=[],
            components=[],
            project_dir=self.fixture_path.parent,
        )

    def extract_design(self) -> ExtractedDesign:
        content = self.fixture_path.read_text(encoding="utf-8")
        is_json = self.fixture_path.suffix.lower() == ".json"
        return ExtractedDesign(
            design_name=self.fixture_path.name,
            design_content=content,
            output_format="kicad_json" if is_json else "ses",
            checkpoint_format="kicad_json" if is_json else "ses",
        )

    def apply_preview(self, output_format: str, content: str) -> None:
        self.preview_count += 1

    def apply_final(self, output_format: str, content: str) -> Dict[str, Any]:
        self.applied_outputs.append((output_format, content))
        return {"format": output_format, "bytes": len(content)}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Freerouting Shared Web UI Dev Server")
    parser.add_argument("--mode", choices=("mock", "daemon"), default="mock")
    parser.add_argument("--fixture", type=Path, default=None, help="Fixture path for daemon mode")
    parser.add_argument("--cli", type=str, default=None, help="Override freerouting-cli path")
    parser.add_argument("--ui-mode", default="browser", help="auto|app_window|browser|docked")
    parser.add_argument("--no-open", action="store_true", help="Print URL without opening browser")
    args = parser.parse_args(argv)

    shared_root = Path(__file__).resolve().parents[2]
    web_ui_dir = shared_root / "web-ui"

    if args.mode == "mock":
        host = WebUiHost(web_ui_dir, lambda _t, _p: None, dev_mode=True, disconnect_grace_s=0)
        base_url = host.start()
        url = f"{base_url}&mock=1"
        print(f"Mock Web UI running at: {url}")
        if not args.no_open:
            launch_ui_url(url, args.ui_mode)
        try:
            while True:
                time.sleep(1)
        except KeyboardInterrupt:
            host.stop()
        return 0

    if args.fixture is None or not args.fixture.is_file():
        print("--fixture <path> is required in daemon mode", file=sys.stderr)
        return 2

    cli_bin = resolve_cli_binary(explicit_path=args.cli)
    adapter = FixtureBoardAdapter(args.fixture)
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
        cli_bin,
        check_for_updates=False,
        on_progress=on_progress,
        on_checkpoint=on_checkpoint,
        on_update_available=on_update,
        on_log=on_log,
    ) as daemon:
        store = ProjectSettingsStore(args.fixture.parent, filename=".freerouting-dev.json")
        controller = SessionController(adapter, daemon, settings_store=store)
        controller_ref.append(controller)

        host = WebUiHost(
            web_ui_dir,
            controller.handle_ui_message,
            dev_mode=True,
            on_idle_disconnect=stop_event.set,
            disconnect_grace_s=0,
        )
        controller.bind_emitter(host.broadcast)
        url = host.start()
        print(f"Daemon Web UI running at: {url}")
        if not args.no_open:
            launch_ui_url(url, args.ui_mode)
        try:
            while not stop_event.is_set():
                time.sleep(0.5)
        except KeyboardInterrupt:
            # Allow clean exit on Ctrl+C in the finally block.
            stop_event.set()
        finally:
            host.stop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
