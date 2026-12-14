#!/usr/bin/env python3
"""Packages the pure-IPC KiCad v2.7+ plugin with bundled shared assets and freerouting-cli."""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path


PCM_PLATFORM_MAP = {
    "windows-x64": "windows",
    "linux-x64": "linux",
    "linux-arm64": "linux",
    "macos-arm64": "macos",
    "macos-x64": "macos",
}


def _pcm_platforms(cli_platforms: list[str]) -> list[str]:
    return list(dict.fromkeys(PCM_PLATFORM_MAP.get(p, p.split("-", 1)[0]) for p in cli_platforms))


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _write_zip_entry(zf: zipfile.ZipFile, src_file: Path, arcname: str, *, executable: bool = False) -> None:
    if executable:
        info = zipfile.ZipInfo.from_file(src_file, arcname)
        info.external_attr = (0o100755 & 0xFFFF) << 16
        zf.writestr(info, src_file.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
    else:
        zf.write(src_file, arcname)


def _parse_cli_binaries(raw_args: list[str], fallback_platform: str | None) -> dict[str, Path]:
    mapping: dict[str, Path] = {}
    for item in raw_args:
        if "=" in item:
            plat, path_str = item.split("=", 1)
            mapping[plat.strip()] = Path(path_str.strip())
        else:
            if not fallback_platform:
                raise ValueError("--platform is required when --cli-binary omits '<platform>='.")
            mapping[fallback_platform] = Path(item)
    return mapping


def build_package(
    *,
    repo_root: Path,
    version: str,
    cli_binaries: dict[str, Path],
    output_zip: Path,
) -> Path:
    kicad_src = repo_root / "integrations" / "KiCad" / "kicad-freerouting"
    shared_py = repo_root / "integrations" / "shared" / "python" / "freerouting_bridge"
    shared_ui = repo_root / "integrations" / "shared" / "web-ui"

    for plat, cli_binary in cli_binaries.items():
        if not cli_binary.is_file():
            raise FileNotFoundError(f"CLI binary for '{plat}' not found: {cli_binary}")

    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "pkg"
        shutil.copytree(
            kicad_src,
            stage,
            ignore=shutil.ignore_patterns("__pycache__", "*.pyc", "jar", ".DS_Store"),
        )

        # Vendor shared Python bridge & Web UI under plugins/_shared/
        shared_dst_py = stage / "plugins" / "_shared" / "python" / "freerouting_bridge"
        shutil.copytree(
            shared_py,
            shared_dst_py,
            ignore=shutil.ignore_patterns("__pycache__", "*.pyc"),
        )
        shared_dst_ui = stage / "plugins" / "_shared" / "web-ui"
        shutil.copytree(
            shared_ui,
            shared_dst_ui,
            ignore=shutil.ignore_patterns("tests", "*.test.mjs"),
        )

        # Bundle platform native freerouting-cli binaries under plugins/bin/<platform_id>/
        for plat, cli_binary in cli_binaries.items():
            bin_dst_dir = stage / "plugins" / "bin" / plat
            bin_dst_dir.mkdir(parents=True, exist_ok=True)
            shutil.copy2(cli_binary, bin_dst_dir / cli_binary.name)

        # Write single-version in-archive metadata.json (PCM requires exactly 1 version, no download_* keys)
        meta_file = stage / "metadata.json"
        meta = json.loads(meta_file.read_text(encoding="utf-8"))
        install_size = sum(item.stat().st_size for item in stage.rglob("*") if item.is_file())
        pcm_platforms = _pcm_platforms(list(cli_binaries.keys()))
        meta["versions"] = [
            {
                "version": version,
                "status": "testing",
                "kicad_version": "9.0",
                "platforms": pcm_platforms,
                "install_size": install_size,
            }
        ]
        meta_file.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")

        output_zip.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for item in sorted(stage.rglob("*")):
                if item.is_file():
                    rel = item.relative_to(stage).as_posix()
                    is_unix_bin = rel.startswith("plugins/bin/") and item.suffix.lower() not in (".exe", ".jar", ".bat", ".cmd")
                    _write_zip_entry(zf, item, rel, executable=is_unix_bin)

    print(f"Built {output_zip} ({output_zip.stat().st_size} bytes, sha256={_sha256(output_zip)})")
    return output_zip


def update_repo_metadata(
    *,
    repo_root: Path,
    version: str,
    cli_platforms: list[str],
    zip_path: Path,
    download_url: str,
) -> Path:
    """Updates integrations/KiCad/metadata.json with the published release zip metadata."""
    repo_meta_file = repo_root / "integrations" / "KiCad" / "metadata.json"
    meta = json.loads(repo_meta_file.read_text(encoding="utf-8"))

    with zipfile.ZipFile(zip_path, "r") as zf:
        install_size = sum(info.file_size for info in zf.infolist() if not info.is_dir())

    pcm_platforms = _pcm_platforms(cli_platforms)
    status = "testing" if "-" in version else "stable"
    entry = {
        "version": version,
        "status": status,
        "kicad_version": "9.0",
        "platforms": pcm_platforms,
        "download_sha256": _sha256(zip_path),
        "download_size": zip_path.stat().st_size,
        "download_url": download_url,
        "install_size": install_size,
    }
    versions = [v for v in meta.get("versions", []) if v.get("version") != version]
    versions.insert(0, entry)
    meta["versions"] = versions
    repo_meta_file.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
    print(f"Updated {repo_meta_file} for version {version} (sha256={entry['download_sha256']})")
    return repo_meta_file


def smoke_test_zip(zip_path: Path) -> None:
    """Extracts the zip to a clean temp dir and verifies bundled CLI responds to ping & get_schema."""
    with tempfile.TemporaryDirectory() as tmp:
        extract_dir = Path(tmp)
        with zipfile.ZipFile(zip_path, "r") as zf:
            zf.extractall(extract_dir)

        plugins_dir = extract_dir / "plugins"
        assert (plugins_dir / "entry.py").is_file()
        assert (plugins_dir / "_shared" / "web-ui" / "index.html").is_file()
        assert (plugins_dir / "_shared" / "python" / "freerouting_bridge" / "__init__.py").is_file()

        import os
        import platform
        import sys

        bins = list((plugins_dir / "bin").rglob("freerouting*"))
        assert bins, "No freerouting-cli binary found inside package"
        sys_plat = sys.platform.lower()
        os_name = "windows" if sys_plat.startswith("win") else ("macos" if sys_plat == "darwin" else "linux")
        mach = platform.machine().lower()
        arch = "x64" if mach in ("x86_64", "amd64") else ("arm64" if mach in ("arm64", "aarch64") else mach)
        host_dir = f"{os_name}-{arch}"
        host_bins = [b for b in bins if b.parent.name == host_dir]
        cli_bin = host_bins[0] if host_bins else bins[0]
        if os.name != "nt" and cli_bin.suffix.lower() != ".jar":
            os.chmod(cli_bin, cli_bin.stat().st_mode | 0o755)

        cmd = (
            ["java", "-jar", str(cli_bin)]
            if cli_bin.suffix.lower() == ".jar"
            else [str(cli_bin)]
        )
        cmd.extend(["--cli.daemon=stdio", "--plugin.check_for_updates=false"])
        proc = subprocess.run(
            cmd,
            input='{"type":"ping","id":"p1"}\n{"type":"get_schema","id":"s1"}\n{"type":"shutdown","id":"sd1"}\n',
            text=True,
            capture_output=True,
            timeout=20,
            check=True,
        )
        lines = [json.loads(line) for line in proc.stdout.strip().splitlines() if line.strip()]
        types = [m.get("type") for m in lines]
        assert "ready" in types
        assert "pong" in types
        assert "schema" in types
        print(f"Offline smoke test passed for {zip_path.name}: {types}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build offline KiCad v2.7+ PCM zip package")
    parser.add_argument("--version", default="2.7.0")
    parser.add_argument("--platform", default="windows-x64")
    parser.add_argument(
        "--cli-binary",
        action="append",
        required=True,
        help="Path to freerouting-cli binary or '<platform>=<path>' (repeatable for multi-platform zips).",
    )
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--smoke-test", action="store_true")
    parser.add_argument(
        "--update-repo-metadata",
        metavar="DOWNLOAD_URL",
        help="Update integrations/KiCad/metadata.json with this archive's sha256, sizes, and download_url.",
    )
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parents[2]
    cli_binaries = _parse_cli_binaries(args.cli_binary, args.platform)
    zip_path = build_package(
        repo_root=repo_root,
        version=args.version,
        cli_binaries=cli_binaries,
        output_zip=args.output,
    )
    if args.smoke_test:
        smoke_test_zip(zip_path)
    if args.update_repo_metadata:
        update_repo_metadata(
            repo_root=repo_root,
            version=args.version,
            cli_platforms=list(cli_binaries.keys()),
            zip_path=zip_path,
            download_url=args.update_repo_metadata,
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
