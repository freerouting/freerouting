"""Unit tests for the pure-IPC KiCad v2.7 plugin adapter and entry module."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import MagicMock

here = Path(__file__).resolve().parent
kicad_root = here.parent / "kicad-freerouting"
plugins_dir = kicad_root / "plugins"
shared_py = here.parents[1] / "shared" / "python"

for p in (plugins_dir, plugins_dir / "ipc_bridge", shared_py):
    if p.is_dir() and str(p) not in sys.path:
        sys.path.insert(0, str(p))

from entry import _drop_inherited_kicad_pythonpath  # noqa: E402
from kicad_adapter import KiCadBoardAdapter, KiCadIpcDisabledError  # noqa: E402


class TestPureIpcKiCadPlugin(unittest.TestCase):
    def test_no_legacy_swig_or_java_modules_in_v27_plugins(self):
        forbidden = {
            "plugin.py",
            "router_dsn.py",
            "router_json_api.py",
            "board_json_helpers.py",
            "router_ipc.py",
            "ipc_dialog.py",
            "java_utils.py",
            "api_client.py",
        }
        present = {p.name for p in plugins_dir.iterdir() if p.is_file()}
        self.assertEqual(set(), present & forbidden)

        for py_file in plugins_dir.rglob("*.py"):
            content = py_file.read_text(encoding="utf-8")
            self.assertNotIn("import pcbnew", content, f"{py_file} must not import pcbnew")

    def test_adapter_extracts_board_with_sidecars_and_selection(self):
        with tempfile.TemporaryDirectory() as tmp:
            proj = Path(tmp)
            (proj / "demo.kicad_pro").write_text('{"board":{}}', encoding="utf-8")
            (proj / "demo.kicad_dru").write_text('(version 1)', encoding="utf-8")

            mock_reader = MagicMock()
            mock_reader.kicad_version = "10.0.2"
            mock_reader.board.name = str(proj / "demo.kicad_pcb")
            mock_reader.get_project_dir.return_value = proj
            mock_reader.get_selection_names.return_value = (["SDA"], ["U1"])
            mock_reader.read_board_data.return_value = {
                "designName": "demo",
                "layers": [{"index": 0, "name": "F.Cu", "type": "signal"}],
            }
            mock_reader.read_sidecar_files.return_value = {
                "kicad_project": {"name": "demo.kicad_pro", "content_utf8": '{"board":{}}'},
                "kicad_design_rules": {"name": "demo.kicad_dru", "content_utf8": "(version 1)"},
            }

            mock_writer = MagicMock()
            mock_writer.write_routed_board.return_value = {
                "created_tracks": 3,
                "created_vias": 1,
            }

            adapter = KiCadBoardAdapter(reader=mock_reader, writer=mock_writer)
            ctx = adapter.get_board_context()
            self.assertEqual(ctx.selected_nets, ["SDA"])
            self.assertEqual(ctx.selected_components, ["U1"])

            extracted = adapter.extract_design()
            self.assertEqual(extracted.output_format, "kicad_json")
            self.assertEqual(extracted.kicad_project["name"], "demo.kicad_pro")
            self.assertEqual(extracted.kicad_design_rules["name"], "demo.kicad_dru")
            parsed_design = json.loads(extracted.design_content)
            self.assertEqual(parsed_design["designName"], "demo")

            adapter.apply_preview("kicad_json", '{"traces": [], "vias": []}')
            mock_writer.apply_preview.assert_called_once()
            adapter.discard_changes()
            mock_writer.discard_preview.assert_called_once()

            res = adapter.apply_final("kicad_json", '{"traces": [], "vias": []}')
            self.assertEqual(res["created_tracks"], 3)

    def test_drop_inherited_kicad_pythonpath_removes_dist_packages_shadow(self):
        dist_packages = "/usr/lib/python3/dist-packages"
        original_path = list(sys.path)
        original_pythonpath = sys.modules["os"].environ.get("PYTHONPATH")
        original_venv = sys.modules["os"].environ.get("VIRTUAL_ENV")
        try:
            sys.path[:] = [dist_packages, "/tmp/plugin-venv/lib/python3.12/site-packages"]
            sys.modules["os"].environ["PYTHONPATH"] = dist_packages
            sys.modules["os"].environ["VIRTUAL_ENV"] = "/tmp/plugin-venv"
            _drop_inherited_kicad_pythonpath()
            self.assertNotIn(dist_packages, sys.path)
            self.assertIn("/tmp/plugin-venv/lib/python3.12/site-packages", sys.path)
            self.assertNotIn("PYTHONPATH", sys.modules["os"].environ)
        finally:
            sys.path[:] = original_path
            if original_pythonpath is None:
                sys.modules["os"].environ.pop("PYTHONPATH", None)
            else:
                sys.modules["os"].environ["PYTHONPATH"] = original_pythonpath
            if original_venv is None:
                sys.modules["os"].environ.pop("VIRTUAL_ENV", None)
            else:
                sys.modules["os"].environ["VIRTUAL_ENV"] = original_venv

    def test_adapter_raises_clear_error_when_ipc_disabled(self):
        adapter = KiCadBoardAdapter(socket_path="ipc:///nonexistent/kicad-test.sock")
        with self.assertRaises(KiCadIpcDisabledError) as ctx:
            adapter.get_host_info()
        self.assertIn("Enable KiCad API", str(ctx.exception))


if __name__ == "__main__":
    unittest.main()
