#!/usr/bin/env python3
"""Format ONLY changed (or specified) Java files via Spotless without touching unrelated files.

Avoids running global ``spotlessApply`` across the whole repository while eliminating
manual trial-and-error line-wrapping loops against ``spotlessCheck``.

Usage:
  python scripts/dev/format_changed.py
  python scripts/dev/format_changed.py --files src/main/java/app/freerouting/settings/GlobalSettings.java
  python scripts/dev/format_changed.py --base origin/master
"""

from __future__ import annotations

import argparse
from pathlib import Path
import subprocess
import sys

REPO_ROOT = Path(__file__).resolve().parents[2]
ALLOWED_PREFIXES = ("src/main/java/", "src/test/java/")


def gradle_executable() -> str:
    if sys.platform == "win32":
        return str(REPO_ROOT / "gradlew.bat")
    return str(REPO_ROOT / "gradlew")


def filter_java_targets(paths: list[str], repo_root: Path = REPO_ROOT) -> list[Path]:
    """Keep only existing .java files inside src/main/java or src/test/java."""
    seen: set[Path] = set()
    targets: list[Path] = []
    for raw in paths:
        norm = raw.replace("\\", "/").strip()
        if not norm.endswith(".java"):
            continue
        candidate = (repo_root / norm).resolve()
        try:
            rel = candidate.relative_to(repo_root.resolve()).as_posix()
        except ValueError:
            continue
        if not rel.startswith(ALLOWED_PREFIXES):
            continue
        if candidate.is_file() and candidate not in seen:
            seen.add(candidate)
            targets.append(candidate)
    return sorted(targets)


def detect_changed_java_files(base_ref: str | None = None, repo_root: Path = REPO_ROOT) -> list[Path]:
    """Return modified/staged/untracked Java files in src/main/java and src/test/java."""
    raw_paths: list[str] = []
    if base_ref:
        diff_res = subprocess.run(
            ["git", "diff", "--name-only", "--diff-filter=ACMR", f"{base_ref}...HEAD"],
            cwd=repo_root,
            capture_output=True,
            text=True,
            check=True,
        )
        raw_paths.extend(diff_res.stdout.splitlines())

    status_res = subprocess.run(
        ["git", "status", "--porcelain"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=True,
    )
    for line in status_res.stdout.splitlines():
        if len(line) < 4:
            continue
        code = line[:2]
        if "D" in code:
            continue
        entry = line[3:].strip()
        if " -> " in entry:
            entry = entry.split(" -> ", 1)[1].strip()
        raw_paths.append(entry.strip('"'))

    return filter_java_targets(raw_paths, repo_root=repo_root)


def format_file_with_spotless(file_path: Path, repo_root: Path = REPO_ROOT) -> None:
    """Apply Spotless strictly to a single Java file via -PspotlessIdeHook."""
    cmd = [
        gradle_executable(),
        "spotlessApply",
        f"-PspotlessIdeHook={file_path.resolve()}",
        "-q",
    ]
    res = subprocess.run(cmd, cwd=repo_root, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(
            f"Spotless formatting failed for {file_path}:\n{res.stdout}\n{res.stderr}"
        )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--files",
        nargs="*",
        default=None,
        help="Explicit Java files to format (defaults to git-changed files).",
    )
    parser.add_argument(
        "--base",
        default=None,
        help="Optional git base ref (e.g. origin/master) to also include committed branch changes.",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Print target files without modifying them.",
    )
    args = parser.parse_args(argv)

    if args.files:
        targets = filter_java_targets(args.files)
    else:
        targets = detect_changed_java_files(base_ref=args.base)

    if not targets:
        print("No changed Java files found under src/main/java or src/test/java.")
        return 0

    for target in targets:
        rel = target.relative_to(REPO_ROOT.resolve()).as_posix()
        if args.dry_run:
            print(f"[dry-run] {rel}")
        else:
            print(f"Formatting {rel}...")
            format_file_with_spotless(target)

    print(f"Formatted {len(targets)} file(s).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
