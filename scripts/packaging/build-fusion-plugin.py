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
    """Generates 16x16, 32x32, and 64x64 dark-green-backed PNG icons for Fusion's toolbar."""
    try:
        from PIL import Image, ImageDraw
    except ImportError:
        shutil.copy2(logo_src, res_dst / "16x16.png")
        shutil.copy2(logo_src, res_dst / "32x32.png")
        return

    src_img = Image.open(logo_src).convert("RGBA")
    bg_color = (1, 36, 20, 255)  # --bg-base: #012414
    for size in (16, 32, 64):
        canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        mask = Image.new("L", (size, size), 0)
        draw = ImageDraw.Draw(mask)
        radius = max(2, size // 5)
        draw.rounded_rectangle([(0, 0), (size - 1, size - 1)], radius=radius, fill=255)
        bg = Image.new("RGBA", (size, size), bg_color)
        canvas.paste(bg, (0, 0), mask)

        pad = max(1, round(size * 0.12))
        inner_size = max(4, size - 2 * pad)
        resized_logo = src_img.resize((inner_size, inner_size), Image.Resampling.LANCZOS)
        canvas.paste(resized_logo, (pad, pad), resized_logo)
        canvas.save(res_dst / f"{size}x{size}.png", format="PNG")


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_package(
    *,
    repo_root: Path,
    platform_id: str,
    cli_binary: Path,
    output_zip: Path,
) -> Path:
    fusion_src = repo_root / "integrations" / "AutodeskFusion"
    shared_py = repo_root / "integrations" / "shared" / "python" / "freerouting_bridge"
    shared_ui = repo_root / "integrations" / "shared" / "web-ui"

    if not cli_binary.is_file():
        raise FileNotFoundError(f"CLI binary not found: {cli_binary}")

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

        # Stage toolbar button icon resources for Autodesk Fusion (16x16.png / 32x32.png / 64x64.png)
        logo_src = shared_ui / "assets" / "logo.png"
        if logo_src.is_file():
            res_dst = stage / "resources"
            res_dst.mkdir(parents=True, exist_ok=True)
            _write_fusion_icons(logo_src, res_dst)

        bin_dst = stage / "bin" / platform_id
        bin_dst.mkdir(parents=True, exist_ok=True)
        shutil.copy2(cli_binary, bin_dst / cli_binary.name)

        output_zip.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for item in sorted(stage.rglob("*")):
                if item.is_file():
                    zf.write(item, item.relative_to(stage.parent).as_posix())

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
        bins = list((root / "bin").rglob("freerouting*"))
        assert bins
        cli_bin = bins[0]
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
    parser.add_argument("--cli-binary", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--smoke-test", action="store_true")
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parents[2]
    zip_path = build_package(
        repo_root=repo_root,
        platform_id=args.platform,
        cli_binary=args.cli_binary,
        output_zip=args.output,
    )
    if args.smoke_test:
        smoke_test_zip(zip_path)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
