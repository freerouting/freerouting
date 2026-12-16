"""Autodesk Fusion Electronics board adapter for freerouting_bridge."""

from __future__ import annotations

import logging
import tempfile
from pathlib import Path
from typing import Any, Callable, Dict, Optional

from freerouting_bridge.adapter import BoardContext, EdaBoardAdapter, ExtractedDesign

logger = logging.getLogger("freerouting.fusion_adapter")


class FusionBoardAdapter(EdaBoardAdapter):
    """Thin adapter bridging Autodesk Fusion Electronics to SessionController."""

    def __init__(
        self,
        *,
        app: Any = None,
        ulp_dir: Optional[Path] = None,
        command_runner: Optional[Callable[[str], str]] = None,
    ):
        self._app = app
        if ulp_dir is not None:
            self.ulp_dir = Path(ulp_dir)
        else:
            here = Path(__file__).resolve().parent
            self.ulp_dir = here if (here / "freerouting_fusion_plugin.ulp").is_file() else here.parent
        self._command_runner = command_runner

    def _run_text_command(self, cmd: str) -> str:
        if self._command_runner is not None:
            return self._command_runner(cmd)
        if self._app is not None:
            return str(self._app.executeTextCommand(cmd))
        raise RuntimeError("No active Autodesk Fusion application handle.")

    def get_host_info(self) -> Dict[str, str]:
        version = ""
        if self._app is not None:
            version = str(getattr(self._app, "version", "") or "")
        return {
            "host_eda": "Autodesk Fusion",
            "host_version": version,
            "theme": "dark",
        }

    def get_board_context(self) -> BoardContext:
        doc_name = "FusionPCB"
        project_dir: Optional[Path] = None
        if self._app is not None:
            doc = getattr(self._app, "activeDocument", None)
            if doc is not None:
                doc_name = str(getattr(doc, "name", doc_name) or doc_name)
                data_file = getattr(doc, "dataFile", None)
                if data_file is not None and getattr(data_file, "parentFolder", None):
                    # Cloud-hosted Fusion designs may not have a local directory
                    project_dir = None
        return BoardContext(
            name=Path(doc_name).stem,
            layers=[],
            nets=[],
            components=[],
            project_dir=project_dir,
        )

    def extract_design(self) -> ExtractedDesign:
        ulp_path = self.ulp_dir / "freerouting_fusion_plugin.ulp"
        if not ulp_path.is_file():
            raise RuntimeError(f"Fusion ULP not found at '{ulp_path}'.")
        with tempfile.TemporaryDirectory() as tmp:
            dsn_path = Path(tmp) / "fusion_export.dsn"
            cmd_out = self._run_text_command(
                f"RUN '{ulp_path.as_posix()}' '--export-dsn' '{dsn_path.as_posix()}';"
            )
            if not dsn_path.is_file():
                raise RuntimeError(
                    "Fusion board export did not produce a DSN file. "
                    "Ensure a 2D PCB document is active in Autodesk Fusion. "
                    f"(Command output: {cmd_out!r})"
                )
            content = dsn_path.read_text(encoding="utf-8")

        return ExtractedDesign(
            design_name=f"{self.get_board_context().name}.dsn",
            design_content=content,
            output_format="fusion_scr",
            checkpoint_format="ses",
        )

    def apply_final(self, output_format: str, content: str) -> Dict[str, Any]:
        if output_format != "fusion_scr":
            raise ValueError(f"Unsupported output format for Fusion adapter: {output_format}")
        with tempfile.TemporaryDirectory() as tmp:
            scr_path = Path(tmp) / "freerouting_route.scr"
            scr_path.write_text(content, encoding="utf-8")
            self._run_text_command(f'SCRIPT "{scr_path.as_posix()}";')
        return {"format": "fusion_scr", "bytes": len(content)}

    def supports_rollback(self) -> bool:
        return False

    def rollback_unavailable_reason(self) -> Optional[str]:
        return (
            "Reload is unavailable in Autodesk Fusion because routed scripts are applied "
            "directly; use Fusion Undo (Ctrl+Z) to revert."
        )
