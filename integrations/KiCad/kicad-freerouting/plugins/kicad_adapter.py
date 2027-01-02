"""Pure-IPC KiCad board adapter for freerouting_bridge."""

from __future__ import annotations

import json
import logging
from pathlib import Path
from typing import Any, Dict, List, Optional

from freerouting_bridge.adapter import BoardContext, EdaBoardAdapter, ExtractedDesign
from ipc_board_reader import KiCadIpcBoardReader
from ipc_board_writer import KiCadIpcBoardWriter

logger = logging.getLogger("freerouting.kicad_adapter")


class KiCadIpcDisabledError(RuntimeError):
    """Raised when KiCad's Protobuf IPC server cannot be reached."""


class KiCadBoardAdapter(EdaBoardAdapter):
    """Thin pure-IPC adapter bridging KiCad 9/10/11+ (kipy) to SessionController."""

    def __init__(
        self,
        socket_path: Optional[str] = None,
        *,
        reader: Optional[KiCadIpcBoardReader] = None,
        writer: Optional[KiCadIpcBoardWriter] = None,
        record_path: Optional[Path] = None,
    ):
        self.socket_path = socket_path
        self._reader = reader
        self._writer = writer
        self.record_path = Path(record_path) if record_path else None
        self._active_scoped_nets: Optional[set[str]] = None
        self._cached_snapshot: Optional[Dict[str, Any]] = None
        self._original_components: Optional[List[Dict[str, Any]]] = None
        self._written = False

    def set_routing_scope(self, routing_scope: Optional[Dict[str, Any]]) -> None:
        if not routing_scope or routing_scope.get("mode") != "selected":
            self._active_scoped_nets = None
            return
        nets = routing_scope.get("include_net_names") or []
        self._active_scoped_nets = {str(n) for n in nets if n} or None

    def _ensure_reader(self) -> KiCadIpcBoardReader:
        if self._reader is None:
            try:
                self._reader = KiCadIpcBoardReader(socket_path=self.socket_path)
            except Exception as exc:
                msg = str(exc)
                if "kicad_token did not match" in msg.lower():
                    raise KiCadIpcDisabledError(
                        "KiCad IPC Token Mismatch: another KiCad instance is running. "
                        "Close other KiCad windows and try again."
                    ) from exc
                raise KiCadIpcDisabledError(
                    f"Failed to connect to KiCad IPC ({msg}). "
                    "Enable 'Preferences > Plugins > Enable KiCad API' and restart KiCad."
                ) from exc
        return self._reader

    def _ensure_writer(self) -> KiCadIpcBoardWriter:
        if self._writer is None:
            reader = self._ensure_reader()
            self._writer = KiCadIpcBoardWriter(board=reader.board, socket_path=self.socket_path)
        return self._writer

    def get_host_info(self) -> Dict[str, str]:
        reader = self._ensure_reader()
        return {
            "host_eda": "KiCad",
            "host_version": str(reader.kicad_version),
            "theme": "dark",
        }

    def get_board_context(self) -> BoardContext:
        reader = self._ensure_reader()
        board = reader.board
        board_name = Path(board.name).stem if getattr(board, "name", None) else "KiCad PCB"

        layers = []
        try:
            data_tmp: Dict[str, Any] = {"layers": []}
            reader._collect_layers(data_tmp, {})
            layers = data_tmp["layers"]
        except Exception as exc:
            logger.debug(f"Could not enumerate layers: {exc}")

        nets: list[str] = []
        try:
            nets = sorted({n.name for n in board.get_nets() if getattr(n, "name", None)})
        except Exception as exc:
            logger.debug(f"Could not enumerate nets: {exc}")

        components: list[str] = []
        try:
            for fp in board.get_footprints():
                ref = getattr(fp, "reference_field", None)
                val = getattr(getattr(ref, "text", None), "value", None) if ref else None
                if val:
                    components.append(str(val))
            components = sorted(set(components))
        except Exception as exc:
            logger.debug(f"Could not enumerate footprints: {exc}")

        sel_nets, sel_comps = reader.get_selection_names()
        return BoardContext(
            name=board_name,
            layers=layers,
            nets=nets,
            components=components,
            selected_nets=sel_nets,
            selected_components=sel_comps,
            project_dir=reader.get_project_dir(),
        )

    def extract_design(self) -> ExtractedDesign:
        reader = self._ensure_reader()
        if self._cached_snapshot is not None:
            board_data = self._cached_snapshot
            self._cached_snapshot = None
        else:
            board_data = reader.read_board_data()
        self._original_components = list(board_data.get("components") or [])
        self._written = False
        sidecars = reader.read_sidecar_files()
        board_json_str = json.dumps(board_data)

        if self.record_path is not None:
            self.record_path.parent.mkdir(parents=True, exist_ok=True)
            self.record_path.write_text(
                json.dumps({"board_data": board_data, "sidecars": sidecars}, indent=2),
                encoding="utf-8",
            )

        design_name = f"{board_data.get('designName', 'board')}.json"
        return ExtractedDesign(
            design_name=design_name,
            design_content=board_json_str,
            output_format="kicad_json",
            checkpoint_format="kicad_json",
            kicad_project=sidecars.get("kicad_project"),
            kicad_design_rules=sidecars.get("kicad_design_rules"),
            kicad_board=sidecars.get("kicad_board"),
        )

    def apply_preview(self, output_format: str, content: str) -> None:
        if output_format != "kicad_json":
            return
        writer = self._ensure_writer()
        self._written = True
        writer.apply_preview(
            json.loads(content), original_components=self._original_components
        )

    def apply_final(self, output_format: str, content: str) -> Dict[str, Any]:
        if output_format != "kicad_json":
            raise ValueError(f"Unsupported output format for KiCad IPC writer: {output_format}")
        writer = self._ensure_writer()
        writer.discard_preview()
        self._written = True
        return writer.write_routed_board(
            json.loads(content),
            replace_unfixed=True,
            commit_message="Freerouting Autoroute",
            scoped_net_names=self._active_scoped_nets,
            original_components=self._original_components,
        )

    def discard_changes(self) -> None:
        if self._writer is not None:
            self._writer.discard_preview()

    def capture_snapshot(self) -> Optional[Dict[str, Any]]:
        reader = self._ensure_reader()
        self._cached_snapshot = reader.read_board_data()
        return self._cached_snapshot

    def restore_snapshot(self, snapshot: Any) -> None:
        if not isinstance(snapshot, dict):
            self.discard_changes()
            return
        writer = self._ensure_writer()
        writer.discard_preview()
        if not self._written:
            return
        self._written = False
        writer.write_routed_board(
            snapshot,
            restore_poses=True,
            replace_unfixed=True,
            commit_message="Freerouting Restore Original",
            original_components=writer.snapshot_components(),
        )
