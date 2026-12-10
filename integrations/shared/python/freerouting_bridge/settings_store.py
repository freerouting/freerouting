"""Per-project freerouting.json and FREEROUTING__PLUGIN__* settings persistence."""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any, Dict, Optional

DEFAULT_PLUGIN_SETTINGS: Dict[str, Any] = {
    "cli_path": None,
    "dev_mode": False,
    "ui_mode": "auto",
    "check_for_updates": True,
    "live_preview": True,
    "preview_max_hz": 5,
}


def _parse_bool(raw: str) -> Optional[bool]:
    val = raw.strip().lower()
    if val in ("true", "1", "yes", "on"):
        return True
    if val in ("false", "0", "no", "off"):
        return False
    return None


def load_plugin_env_settings(env: Optional[Dict[str, str]] = None) -> Dict[str, Any]:
    """Reads FREEROUTING__PLUGIN__* environment variables into a dictionary."""
    source = env if env is not None else os.environ
    result: Dict[str, Any] = {}

    cli_path = source.get("FREEROUTING__PLUGIN__CLI_PATH")
    if cli_path is not None and cli_path.strip():
        result["cli_path"] = cli_path.strip()

    dev_mode = source.get("FREEROUTING__PLUGIN__DEV_MODE")
    if dev_mode is not None:
        parsed = _parse_bool(dev_mode)
        if parsed is not None:
            result["dev_mode"] = parsed

    ui_mode = source.get("FREEROUTING__PLUGIN__UI_MODE")
    if ui_mode is not None and ui_mode.strip():
        normalized = ui_mode.strip().lower().replace("-", "_")
        if normalized in ("auto", "docked", "app_window", "browser"):
            result["ui_mode"] = normalized

    check_updates = source.get("FREEROUTING__PLUGIN__CHECK_FOR_UPDATES")
    if check_updates is not None:
        parsed = _parse_bool(check_updates)
        if parsed is not None:
            result["check_for_updates"] = parsed

    live_preview = source.get("FREEROUTING__PLUGIN__LIVE_PREVIEW")
    if live_preview is not None:
        parsed = _parse_bool(live_preview)
        if parsed is not None:
            result["live_preview"] = parsed

    preview_hz = source.get("FREEROUTING__PLUGIN__PREVIEW_MAX_HZ")
    if preview_hz is not None:
        try:
            hz = int(preview_hz.strip())
            if hz > 0:
                result["preview_max_hz"] = hz
        except ValueError:
            # Ignore invalid integer env var and retain the default preview rate.
            pass

    return result


class ProjectSettingsStore:
    """Manages per-project freerouting.json without clobbering unrelated sections."""

    def __init__(self, project_dir: Optional[Path] = None, filename: str = "freerouting.json"):
        self.project_dir = Path(project_dir) if project_dir is not None else None
        self.filename = filename

    @property
    def settings_path(self) -> Optional[Path]:
        if self.project_dir is None:
            return None
        return self.project_dir / self.filename

    def _read_raw(self) -> Dict[str, Any]:
        path = self.settings_path
        if path is None or not path.is_file():
            return {}
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            return data if isinstance(data, dict) else {}
        except Exception:
            return {}

    def _write_raw(self, data: Dict[str, Any]) -> None:
        path = self.settings_path
        if path is None:
            return
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

    def load_router_settings(self) -> Dict[str, Any]:
        raw = self._read_raw()
        router = raw.get("router")
        return dict(router) if isinstance(router, dict) else {}

    def save_router_settings(self, router_settings: Dict[str, Any]) -> None:
        raw = self._read_raw()
        raw["router"] = dict(router_settings)
        self._write_raw(raw)

    def reset_router_settings(self) -> None:
        raw = self._read_raw()
        if "router" in raw:
            del raw["router"]
            self._write_raw(raw)

    def load_plugin_settings(self, env: Optional[Dict[str, str]] = None) -> Dict[str, Any]:
        merged = dict(DEFAULT_PLUGIN_SETTINGS)
        raw = self._read_raw()
        file_plugin = raw.get("plugin")
        if isinstance(file_plugin, dict):
            for k, v in file_plugin.items():
                if v is not None:
                    merged[k] = v
        merged.update(load_plugin_env_settings(env))
        return merged
