"""Shared pure-stdlib Python runtime for Freerouting desktop EDA plugins."""

from .adapter import BoardContext, EdaBoardAdapter, ExtractedDesign
from .binary_resolver import CliBinaryNotFoundError, resolve_cli_binary
from .daemon_client import DaemonClient, DaemonError
from .session_controller import SessionController
from .settings_store import ProjectSettingsStore, load_plugin_env_settings
from .webui_host import WebUiHost, launch_ui_url

__all__ = [
    "BoardContext",
    "CliBinaryNotFoundError",
    "DaemonClient",
    "DaemonError",
    "EdaBoardAdapter",
    "ExtractedDesign",
    "ProjectSettingsStore",
    "SessionController",
    "WebUiHost",
    "launch_ui_url",
    "load_plugin_env_settings",
    "resolve_cli_binary",
]
