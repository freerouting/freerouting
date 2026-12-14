"""Unit tests for the Autodesk Fusion Python Add-In adapter."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path
from unittest.mock import MagicMock

here = Path(__file__).resolve().parent
fusion_addin = here.parent / "add-in"
shared_py = here.parents[1] / "shared" / "python"

for p in (fusion_addin, shared_py):
    if p.is_dir() and str(p) not in sys.path:
        sys.path.insert(0, str(p))

from fusion_adapter import FusionBoardAdapter  # noqa: E402


class TestFusionBoardAdapter(unittest.TestCase):
    def test_host_info_and_apply_final_executes_script(self):
        executed_cmds: list[str] = []
        mock_app = MagicMock()
        mock_app.version = "2.0.20000"
        mock_app.activeDocument.name = "SensorBoard.fbrd"
        mock_app.activeDocument.dataFile = None

        adapter = FusionBoardAdapter(
            app=mock_app,
            command_runner=lambda cmd: executed_cmds.append(cmd) or "OK",
        )
        info = adapter.get_host_info()
        self.assertEqual(info["host_eda"], "Autodesk Fusion")
        self.assertEqual(info["host_version"], "2.0.20000")

        ctx = adapter.get_board_context()
        self.assertEqual(ctx.name, "SensorBoard")

        res = adapter.apply_final("fusion_scr", "GRID MM;\nWIRE 'GND' 0.25 (0 0) (10 0);\n")
        self.assertEqual(res["format"], "fusion_scr")
        self.assertEqual(len(executed_cmds), 1)
        self.assertTrue(executed_cmds[0].startswith('SCRIPT "'))

    def test_apply_final_rejects_non_scr_format(self):
        adapter = FusionBoardAdapter(command_runner=lambda _c: "")
        with self.assertRaises(ValueError):
            adapter.apply_final("ses", "(session s)")


if __name__ == "__main__":
    unittest.main()
