"""Abstract EDA board adapter contract implemented by KiCad and Autodesk Fusion."""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, List, Optional


@dataclass
class BoardContext:
    """Lightweight metadata describing the active EDA board for the Shared Web UI."""

    name: str
    layers: List[Dict[str, Any]] = field(default_factory=list)
    nets: List[str] = field(default_factory=list)
    components: List[str] = field(default_factory=list)
    selected_nets: List[str] = field(default_factory=list)
    selected_components: List[str] = field(default_factory=list)
    project_dir: Optional[Path] = None

    def to_ui_dict(self) -> Dict[str, Any]:
        return {
            "name": self.name,
            "layers": self.layers,
            "nets": self.nets,
            "components": self.components,
            "selected_nets": self.selected_nets,
            "selected_components": self.selected_components,
        }


@dataclass
class ExtractedDesign:
    """In-memory design payload and optional sidecars sent to the freerouting-cli daemon."""

    design_name: str
    design_content: str
    output_format: str = "auto"
    checkpoint_format: str = "auto"
    kicad_project: Optional[Dict[str, str]] = None
    kicad_design_rules: Optional[Dict[str, str]] = None
    kicad_board: Optional[Dict[str, str]] = None


class EdaBoardAdapter(ABC):
    """Thin EDA-specific adapter bridging an EDA tool to SessionController."""

    @abstractmethod
    def get_host_info(self) -> Dict[str, str]:
        """Returns {'host_eda': ..., 'host_version': ..., 'theme': 'dark'|'light'}."""

    @abstractmethod
    def get_board_context(self) -> BoardContext:
        """Returns current board metadata, selection, and project directory."""

    def set_routing_scope(self, routing_scope: Optional[Dict[str, Any]]) -> None:
        """Optional hook to inform the adapter of the active routing scope before extraction/apply."""

    @abstractmethod
    def extract_design(self) -> ExtractedDesign:
        """Extracts current board geometry and design rules in-memory."""

    def apply_preview(self, output_format: str, content: str) -> None:
        """Optional hook to render a throttled live checkpoint on the EDA canvas."""

    @abstractmethod
    def apply_final(self, output_format: str, content: str) -> Dict[str, Any]:
        """Commits the final routed result to the EDA board atomically."""

    def discard_changes(self) -> None:
        """Reverts any preview items created during routing if the user discards."""

    def capture_snapshot(self) -> Any:
        """Optional hook to capture pre-routing board state for Abort/Discard restore."""
        return None

    def restore_snapshot(self, snapshot: Any) -> None:
        """Optional hook to restore the pre-routing board state on Abort/Discard."""
        self.discard_changes()

    def supports_rollback(self) -> bool:
        """Whether Reload / Discard can revert routed board changes."""
        return True

    def rollback_unavailable_reason(self) -> Optional[str]:
        """Optional explanation shown when supports_rollback() is False."""
        return None
