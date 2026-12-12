#!/usr/bin/env python3
"""Packages the Autodesk Fusion Electronics Add-In with bundled shared assets and freerouting-cli."""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path


def _write_fusion_icons(logo_src: Path, res_dst: Path) -> None:
    """Generates 16x16 and 32x32 PNG icons from assets/icon/freerouting_icon_256x256_v3.png."""
    try:
        from PIL import Image
    except ImportError:
        shutil.copy2(logo_src, res_dst / "32x32.png")
        shutil.copy2(logo_src, res_dst / "16x16.png")
        return

    src_img = Image.open(logo_src).convert("RGBA")
    for size in (16, 32):
        resized = src_img.resize((size, size), Image.Resampling.LANCZOS)
        resized.save(res_dst / f"{size}x{size}.png", format="PNG")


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
    cli_binaries: dict[str, Path],
    output_zip: Path,
) -> Path:
    fusion_src = repo_root / "integrations" / "AutodeskFusion"
    shared_py = repo_root / "integrations" / "shared" / "python" / "freerouting_bridge"
    shared_ui = repo_root / "integrations" / "shared" / "web-ui"

    for plat, cli_binary in cli_binaries.items():
        if not cli_binary.is_file():
            raise FileNotFoundError(f"CLI binary for '{plat}' not found: {cli_binary}")

    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "Freerouting"
        shutil.copytree(
            fusion_src / "add-in",
            stage,
            ignore=shutil.ignore_patterns("__pycache__", "*.pyc", ".DS_Store"),
        )
        shutil.copy2(fusion_src / "freerouting_fusion_plugin.ulp", stage / "freerouting_fusion_plugin.ulp")
        shutil.copytree(fusion_src / "include", stage / "include")

        shutil.copytree(
            shared_py,
            stage / "_shared" / "python" / "freerouting_bridge",
            ignore=shutil.ignore_patterns("__pycache__", "*.pyc"),
        )
        shutil.copytree(
            shared_ui,
            stage / "_shared" / "web-ui",
            ignore=shutil.ignore_patterns("tests", "*.test.mjs"),
        )

        # Stage toolbar button icon resources for Autodesk Fusion (16x16.png / 32x32.png)
        logo_src = repo_root / "assets" / "icon" / "freerouting_icon_256x256_v3.png"
        if not logo_src.is_file():
            logo_src = shared_ui / "assets" / "logo.png"
        if logo_src.is_file():
            res_dst = stage / "resources"
            res_dst.mkdir(parents=True, exist_ok=True)
            _write_fusion_icons(logo_src, res_dst)

        for plat, cli_binary in cli_binaries.items():
            bin_dst = stage / "bin" / plat
            bin_dst.mkdir(parents=True, exist_ok=True)
            shutil.copy2(cli_binary, bin_dst / cli_binary.name)

        output_zip.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for item in sorted(stage.rglob("*")):
                if item.is_file():
                    rel = item.relative_to(stage.parent).as_posix()
                    is_unix_bin = rel.startswith("Freerouting/bin/") and item.suffix.lower() not in (".exe", ".jar", ".bat", ".cmd")
                    _write_zip_entry(zf, item, rel, executable=is_unix_bin)

    print(f"Built {output_zip} ({output_zip.stat().st_size} bytes, sha256={_sha256(output_zip)})")
    return output_zip


def smoke_test_zip(zip_path: Path) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        extract_dir = Path(tmp)
        with zipfile.ZipFile(zip_path, "r") as zf:
            zf.extractall(extract_dir)
        root = extract_dir / "Freerouting"
        assert (root / "Freerouting.manifest").is_file()
        assert (root / "Freerouting.py").is_file()
        assert (root / "_shared" / "web-ui" / "index.html").is_file()
        import os
        import platform
        import sys

        bins = list((root / "bin").rglob("freerouting*"))
        assert bins
        sys_plat = sys.platform.lower()
        os_name = "windows" if sys_plat.startswith("win") else ("macos" if sys_plat == "darwin" else "linux")
        mach = platform.machine().lower()
        arch = "x64" if mach in ("x86_64", "amd64") else ("arm64" if mach in ("arm64", "aarch64") else mach)
        host_dir = f"{os_name}-{arch}"
        host_bins = [b for b in bins if b.parent.name == host_dir]
        cli_bin = host_bins[0] if host_bins else bins[0]
        if os.name != "nt" and cli_bin.suffix.lower() != ".jar":
            os.chmod(cli_bin, cli_bin.stat().st_mode | 0o755)
        cmd = ["java", "-jar", str(cli_bin)] if cli_bin.suffix.lower() == ".jar" else [str(cli_bin)]
        cmd.extend(["--cli.daemon=stdio", "--plugin.check_for_updates=false"])
        proc = subprocess.run(
            cmd,
            input='{"type":"ping","id":"p1"}\n{"type":"get_schema","id":"s1"}\n{"type":"shutdown","id":"sd1"}\n',
            text=True,
            capture_output=True,
            timeout=20,
            check=True,
        )
        types = [json.loads(l).get("type") for l in proc.stdout.strip().splitlines() if l.strip()]
        assert "ready" in types and "pong" in types and "schema" in types
        print(f"Offline Fusion smoke test passed for {zip_path.name}: {types}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build offline Autodesk Fusion Add-In zip")
    parser.add_argument("--platform", default="windows-x64")
    parser.add_argument(
        "--cli-binary",
        action="append",
        required=True,
        help="Path to freerouting-cli binary or '<platform>=<path>' (repeatable for multi-platform zips).",
    )
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--smoke-test", action="store_true")
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parents[2]
    cli_binaries = _parse_cli_binaries(args.cli_binary, args.platform)
    zip_path = build_package(
        repo_root=repo_root,
        cli_binaries=cli_binaries,
        output_zip=args.output,
    )
    if args.smoke_test:
        smoke_test_zip(zip_path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
