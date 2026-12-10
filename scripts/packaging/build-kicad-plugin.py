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


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_package(
    *,
    repo_root: Path,
    version: str,
    platform_id: str,
    cli_binary: Path,
    output_zip: Path,
) -> Path:
    kicad_src = repo_root / "integrations" / "KiCad" / "kicad-freerouting"
    shared_py = repo_root / "integrations" / "shared" / "python" / "freerouting_bridge"
    shared_ui = repo_root / "integrations" / "shared" / "web-ui"

    if not cli_binary.is_file():
        raise FileNotFoundError(f"CLI binary not found: {cli_binary}")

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

        # Bundle platform native freerouting-cli binary under plugins/bin/<platform_id>/
        bin_dst_dir = stage / "plugins" / "bin" / platform_id
        bin_dst_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy2(cli_binary, bin_dst_dir / cli_binary.name)

        # Insert/update dedicated version entry in in-archive metadata.json without mutating historical releases
        meta_file = stage / "metadata.json"
        meta = json.loads(meta_file.read_text(encoding="utf-8"))
        install_size = sum(item.stat().st_size for item in stage.rglob("*") if item.is_file())
        versions = [v for v in meta.get("versions", []) if v.get("version") != version]
        versions.insert(
            0,
            {
                "version": version,
                "status": "testing",
                "kicad_version": "9.0",
                "platforms": [platform_id],
                "install_size": install_size,
            },
        )
        meta["versions"] = versions
        meta_file.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")

        output_zip.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for item in sorted(stage.rglob("*")):
                if item.is_file():
                    zf.write(item, item.relative_to(stage).as_posix())

    print(f"Built {output_zip} ({output_zip.stat().st_size} bytes, sha256={_sha256(output_zip)})")
    return output_zip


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

        bins = list((plugins_dir / "bin").rglob("freerouting*"))
        assert bins, "No freerouting-cli binary found inside package"
        cli_bin = bins[0]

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
    parser.add_argument("--cli-binary", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--smoke-test", action="store_true")
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parents[2]
    zip_path = build_package(
        repo_root=repo_root,
        version=args.version,
        platform_id=args.platform,
        cli_binary=args.cli_binary,
        output_zip=args.output,
    )
    if args.smoke_test:
        smoke_test_zip(zip_path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
