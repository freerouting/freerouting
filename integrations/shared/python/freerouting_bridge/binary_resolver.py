"""Offline-first resolver for the bundled native freerouting-cli executable."""

from __future__ import annotations

import os
import platform
import shutil
import sys
from pathlib import Path
from typing import Iterable, Optional


class CliBinaryNotFoundError(FileNotFoundError):
    """Raised when no local freerouting-cli binary can be located."""


def current_platform_dir() -> str:
    """Returns the canonical '<os>-<arch>' directory name for the current host."""
    sys_plat = sys.platform.lower()
    if sys_plat.startswith("win"):
        os_name = "windows"
    elif sys_plat == "darwin":
        os_name = "macos"
    else:
        os_name = "linux"

    machine = platform.machine().lower()
    if machine in ("x86_64", "amd64"):
        arch = "x64"
    elif machine in ("arm64", "aarch64"):
        arch = "arm64"
    else:
        arch = machine or "x64"
    return f"{os_name}-{arch}"


def _binary_names() -> tuple[str, ...]:
    if sys.platform.startswith("win"):
        return ("freerouting-cli.exe", "freerouting-cli.bat", "freerouting-cli.cmd")
    return ("freerouting-cli",)


def resolve_cli_binary(
    plugin_root: Optional[Path] = None,
    explicit_path: Optional[str] = None,
    extra_search_dirs: Iterable[Path] = (),
) -> Path:
    """Resolves freerouting-cli strictly from local disk (no runtime downloads).

    Resolution order:
      1. ``explicit_path`` or ``FREEROUTING__PLUGIN__CLI_PATH`` environment variable.
      2. Bundled ``<plugin_root>/bin/<os>-<arch>/freerouting-cli[.exe]``,
         ``<plugin_root>/bin/macos-universal/freerouting-cli`` (on macOS),
         or ``<plugin_root>/bin/freerouting-cli[.exe]``.
      3. ``extra_search_dirs``.
      4. System ``PATH``.
    """
    checked: list[str] = []

    env_override = explicit_path or os.environ.get("FREEROUTING__PLUGIN__CLI_PATH")
    if env_override:
        p = Path(env_override).expanduser()
        checked.append(str(p))
        if p.is_file():
            return p.resolve()

    names = _binary_names()
    plat_dir = current_platform_dir()
    candidate_dirs: list[Path] = []
    if plugin_root is not None:
        root = Path(plugin_root)
        candidate_dirs.append(root / "bin" / plat_dir)
        if sys.platform == "darwin":
            candidate_dirs.append(root / "bin" / "macos-universal")
        candidate_dirs.append(root / "bin")
    candidate_dirs.extend(Path(d) for d in extra_search_dirs)

    for directory in candidate_dirs:
        for name in names:
            candidate = directory / name
            checked.append(str(candidate))
            if candidate.is_file():
                if os.name != "nt" and candidate.suffix.lower() != ".jar" and not os.access(candidate, os.X_OK):
                    try:
                        os.chmod(candidate, candidate.stat().st_mode | 0o755)
                    except OSError:
                        # Best-effort chmod if packaged without POSIX execute bits.
                        pass
                return candidate.resolve()

    for name in names:
        found = shutil.which(name)
        if found:
            return Path(found).resolve()

    raise CliBinaryNotFoundError(
        "Could not locate offline freerouting-cli binary. Checked: "
        + (", ".join(checked) if checked else "<none>")
        + ". Set FREEROUTING__PLUGIN__CLI_PATH or reinstall the plugin package."
    )
