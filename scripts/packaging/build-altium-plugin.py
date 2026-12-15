#!/usr/bin/env python3
"""Packages the Altium Designer .NET 8 extension with bundled Shared Web UI and freerouting-cli.exe."""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

REQUIRED_DLLS = (
    "Freerouting.Altium.Extension.dll",
    "Freerouting.Altium.Core.dll",
    "Freerouting.Altium.Daemon.dll",
)
REQUIRED_MANIFESTS = ("Freerouting.ins", "Freerouting.rcs")


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def build_package(
    *,
    repo_root: Path,
    cli_binary: Path,
    output_zip: Path,
    skip_build: bool = False,
) -> Path:
    altium_dir = repo_root / "integrations" / "Altium"
    ext_csproj = altium_dir / "Freerouting.Altium.Extension" / "Freerouting.Altium.Extension.csproj"
    core_bin_dir = altium_dir / "Freerouting.Altium.Core" / "bin" / "Release" / "net8.0"
    daemon_bin_dir = altium_dir / "Freerouting.Altium.Daemon" / "bin" / "Release" / "net8.0"
    ext_bin_dir = altium_dir / "Freerouting.Altium.Extension" / "bin" / "x64" / "Release"
    shared_ui = repo_root / "integrations" / "shared" / "web-ui"

    if not cli_binary.is_file():
        raise FileNotFoundError(f"CLI binary not found: {cli_binary}")

    if not skip_build:
        subprocess.run(
            ["dotnet", "build", str(ext_csproj), "-c", "Release"],
            cwd=repo_root,
            check=True,
        )

    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "Freerouting.Altium"
        stage.mkdir(parents=True, exist_ok=True)

        # Copy compiled extension + core + daemon DLLs (never copy Altium.* stub assemblies)
        for dll_name in REQUIRED_DLLS:
            candidates = [ext_bin_dir / dll_name, core_bin_dir / dll_name, daemon_bin_dir / dll_name]
            src = next((c for c in candidates if c.is_file()), None)
            if src is None:
                raise FileNotFoundError(f"Missing built assembly '{dll_name}' in {ext_bin_dir}")
            shutil.copy2(src, stage / dll_name)

        for mf in REQUIRED_MANIFESTS:
            src = ext_bin_dir / mf
            if not src.is_file():
                src = altium_dir / "Freerouting.Altium.Extension" / mf
            shutil.copy2(src, stage / mf)

        for script in ("install.ps1", "Install.cmd", "Uninstall.cmd"):
            shutil.copy2(altium_dir / script, stage / script)

        icon_src = repo_root / "assets" / "icon" / "freerouting_icon_24x24_v3.png"
        if icon_src.is_file():
            shutil.copy2(icon_src, stage / "Freerouting.png")

        shutil.copytree(
            shared_ui,
            stage / "_shared" / "web-ui",
            ignore=shutil.ignore_patterns("tests", "*.test.mjs"),
        )

        bin_dst = stage / "bin" / "windows-x64"
        bin_dst.mkdir(parents=True, exist_ok=True)
        shutil.copy2(cli_binary, bin_dst / cli_binary.name)

        output_zip.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for item in sorted(stage.rglob("*")):
                if item.is_file():
                    zf.write(item, item.relative_to(stage).as_posix())

    print(f"Built {output_zip} ({output_zip.stat().st_size} bytes, sha256={_sha256(output_zip)})")
    return output_zip


def smoke_test_zip(zip_path: Path, *, run_cli: bool = True) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        with zipfile.ZipFile(zip_path, "r") as zf:
            zf.extractall(root)

        for dll_name in REQUIRED_DLLS:
            assert (root / dll_name).is_file(), f"Missing {dll_name}"
        for mf in REQUIRED_MANIFESTS:
            assert (root / mf).is_file(), f"Missing {mf}"
        assert (root / "install.ps1").is_file()
        assert (root / "Install.cmd").is_file()
        assert (root / "_shared" / "web-ui" / "index.html").is_file()
        assert not list(root.glob("Altium.*.dll")), "Compile-time Altium SDK stubs must not be packaged"

        bins = list((root / "bin" / "windows-x64").glob("freerouting*"))
        assert bins, "No freerouting-cli binary found inside Altium package"

        if run_cli:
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
            print(f"Offline Altium smoke test passed for {zip_path.name}: {types}")
        else:
            print(f"Offline Altium structure check passed for {zip_path.name}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build offline Altium Designer Extension zip")
    parser.add_argument("--cli-binary", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--smoke-test", action="store_true")
    parser.add_argument("--skip-cli-smoke", action="store_true")
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parents[2]
    zip_path = build_package(
        repo_root=repo_root,
        cli_binary=args.cli_binary,
        output_zip=args.output,
        skip_build=args.skip_build,
    )
    if args.smoke_test:
        smoke_test_zip(zip_path, run_cli=not args.skip_cli_smoke)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
