"""Pad placement through the IPC reader with KiCad Angle attributes.

The mocks use the same public attributes as kipy Angle: ``degrees``, and not
``value_degrees``. Board positions come from KiCad 10 pcbnew for a two-pad
footprint at 0, 45, 90, 180 and 270 degrees, on the front and on the back,
with a second pad that has its own 90 degree rotation and a different net.
"""

from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path
from typing import Any
from unittest.mock import MagicMock, patch

here = Path(__file__).resolve().parent
kicad_root = here.parent / "kicad-freerouting"
bridge_dir = kicad_root / "plugins" / "ipc_bridge"
if not bridge_dir.is_dir():
    bridge_dir = here / "plugins" / "ipc_bridge"
if not bridge_dir.is_dir():
    bridge_dir = here / "ipc_bridge"
sys.path.insert(0, str(bridge_dir))
if (kicad_root / "plugins").is_dir():
    sys.path.insert(0, str(kicad_root / "plugins"))


def _kipy_angle(degrees: float) -> Any:
    try:
        from kipy.geometry import Angle

        return Angle.from_degrees(degrees)
    except ImportError:

        class Angle:
            def __init__(self, value: float):
                self.degrees = float(value)

        return Angle(degrees)


class _Vec2:
    def __init__(self, x_nm: int, y_nm: int):
        self.x = x_nm
        self.y = y_nm


class _Net:
    def __init__(self, name: str):
        self.name = name


class _Copper:
    def __init__(self, size: _Vec2):
        self.shape = "RECTANGLE"
        self.size = size


class _PadStack:
    def __init__(self, layers, size, angle_deg):
        self.drill = MagicMock()
        self.drill.diameter = _Vec2(0, 0)
        self.copper_layers = [_Copper(size)]
        self.layers = layers
        self.angle = _kipy_angle(angle_deg)


class _Pad:
    def __init__(self, parent_id, number, pos, net, layers, size, angle_deg):
        self.parent = MagicMock()
        self.parent.value = parent_id
        self.number = number
        self.position = pos
        self.net = net
        self.padstack = _PadStack(layers, size, angle_deg)


class _Field:
    def __init__(self, text: str):
        self.text = MagicMock()
        self.text.value = text


class _Footprint:
    def __init__(self, rec):
        self.id = MagicMock()
        self.id.value = rec["ref"]
        self.reference_field = _Field(rec["ref"])
        self.value_field = _Field(rec["ref"])
        self.definition = MagicMock()
        self.definition.id = "Test:TwoPad"
        self.definition.pads = []
        self.definition.items = []
        self.position = _Vec2(int(round(rec["x"] * 1e6)), int(round(rec["y"] * 1e6)))
        self.layer = 31 if rec["back"] else 0
        self.orientation = rec["orientation"]
        self.locked = False
        self.pads = []


class _BoardRectangle:
    def __init__(self, tl, br, layer=44):
        self.layer = layer
        self.top_left = _Vec2(*tl)
        self.bottom_right = _Vec2(*br)


class _Board:
    def __init__(self, truth):
        self.name = "pads.kicad_pcb"
        self.project = MagicMock()
        self.project.path = ""
        self.project.name = "pads"
        self.project.copper_to_edge_clearance = 500000
        self.project.get_net_classes = MagicMock(return_value=[])
        self.nets = [_Net(""), _Net("NET_A"), _Net("NET_B")]
        self.footprints = []
        self.pads = []
        self.shapes = [
            _BoardRectangle((0, 0), (120000000, 0)),
            _BoardRectangle((120000000, 0), (120000000, 80000000)),
            _BoardRectangle((120000000, 80000000), (0, 80000000)),
            _BoardRectangle((0, 80000000), (0, 0)),
        ]
        net_a = self.nets[1]
        net_b = self.nets[2]
        for rec in truth:
            fp = _Footprint(rec)
            layer = 31 if rec["back"] else 0
            for pad in rec["pads"]:
                net = net_a if pad["net"] == "NET_A" else net_b
                mock_pad = _Pad(
                    rec["ref"],
                    pad["num"],
                    _Vec2(int(round(pad["x"] * 1e6)), int(round(pad["y"] * 1e6))),
                    net,
                    [layer],
                    _Vec2(int(round(pad["sx"] * 1e6)), int(round(pad["sy"] * 1e6))),
                    pad["rot"],
                )
                fp.pads.append(mock_pad)
                self.pads.append(mock_pad)
            self.footprints.append(fp)

    def get_project(self):
        return self.project

    def get_nets(self):
        return self.nets

    def get_tracks(self):
        return []

    def get_vias(self):
        return []

    def get_footprints(self):
        return self.footprints

    def get_pads(self):
        return self.pads

    def get_shapes(self):
        return self.shapes

    def get_zones(self):
        return []

    def get_drawings(self):
        return []

    def get_enabled_layers(self):
        return [0, 31]

    def get_layer_name(self, layer_num):
        return {0: "F.Cu", 31: "B.Cu", 44: "Edge.Cuts"}.get(layer_num, "Unknown")


# KiCad 10 pcbnew truth for pads whose own rotation is 30 or 45 degrees.
# Board positions, sizes and absolute pad angles come from pcbnew.
OWN_ROTATION_TRUTH = [
    {
        "ref": "F0",
        "x": 10.0,
        "y": 10.0,
        "rot": 0.0,
        "back": False,
        "pads": [
            {"num": "1", "x": 11.0, "y": 10.0, "sx": 0.8, "sy": 0.4, "rot": 30.0, "net": "NET_A"},
            {"num": "2", "x": 10.0, "y": 11.0, "sx": 0.8, "sy": 0.4, "rot": 45.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "F45",
        "x": 30.0,
        "y": 10.0,
        "rot": 45.0,
        "back": False,
        "pads": [
            {
                "num": "1",
                "x": 30.707107,
                "y": 9.292893,
                "sx": 0.8,
                "sy": 0.4,
                "rot": 75.0,
                "net": "NET_A",
            },
            {
                "num": "2",
                "x": 30.707107,
                "y": 10.707107,
                "sx": 0.8,
                "sy": 0.4,
                "rot": 90.0,
                "net": "NET_B",
            },
        ],
    },
    {
        "ref": "F90",
        "x": 50.0,
        "y": 10.0,
        "rot": 90.0,
        "back": False,
        "pads": [
            {"num": "1", "x": 50.0, "y": 9.0, "sx": 0.8, "sy": 0.4, "rot": 120.0, "net": "NET_A"},
            {"num": "2", "x": 51.0, "y": 10.0, "sx": 0.8, "sy": 0.4, "rot": 135.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "B0",
        "x": 10.0,
        "y": 30.0,
        "rot": 0.0,
        "back": True,
        "pads": [
            {"num": "1", "x": 11.0, "y": 30.0, "sx": 0.8, "sy": 0.4, "rot": 330.0, "net": "NET_A"},
            {"num": "2", "x": 10.0, "y": 29.0, "sx": 0.8, "sy": 0.4, "rot": 315.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "B45",
        "x": 30.0,
        "y": 30.0,
        "rot": 45.0,
        "back": True,
        "pads": [
            {
                "num": "1",
                "x": 30.707107,
                "y": 29.292893,
                "sx": 0.8,
                "sy": 0.4,
                "rot": 15.0,
                "net": "NET_A",
            },
            {
                "num": "2",
                "x": 29.292893,
                "y": 29.292893,
                "sx": 0.8,
                "sy": 0.4,
                "rot": 0.0,
                "net": "NET_B",
            },
        ],
    },
    {
        "ref": "B90",
        "x": 50.0,
        "y": 30.0,
        "rot": 90.0,
        "back": True,
        "pads": [
            {"num": "1", "x": 50.0, "y": 29.0, "sx": 0.8, "sy": 0.4, "rot": 60.0, "net": "NET_A"},
            {"num": "2", "x": 49.0, "y": 30.0, "sx": 0.8, "sy": 0.4, "rot": 45.0, "net": "NET_B"},
        ],
    },
]


# KiCad 10 pcbnew truth. Back parts were flipped left-right, so a front
# rotation of 0 is stored as 180 on B.Cu.
KICAD_TRUTH = [
    {
        "ref": "F0",
        "x": 30.0,
        "y": 10.0,
        "rot": 0.0,
        "back": False,
        "pads": [
            {"num": "1", "x": 31.0, "y": 10.0, "sx": 0.6, "sy": 0.3, "rot": 0.0, "net": "NET_A"},
            {"num": "2", "x": 30.0, "y": 11.0, "sx": 0.8, "sy": 0.4, "rot": 90.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "F45",
        "x": 50.0,
        "y": 10.0,
        "rot": 45.0,
        "back": False,
        "pads": [
            {
                "num": "1",
                "x": 50.707107,
                "y": 9.292893,
                "sx": 0.6,
                "sy": 0.3,
                "rot": 45.0,
                "net": "NET_A",
            },
            {
                "num": "2",
                "x": 50.707107,
                "y": 10.707107,
                "sx": 0.8,
                "sy": 0.4,
                "rot": 135.0,
                "net": "NET_B",
            },
        ],
    },
    {
        "ref": "F90",
        "x": 70.0,
        "y": 10.0,
        "rot": 90.0,
        "back": False,
        "pads": [
            {"num": "1", "x": 70.0, "y": 9.0, "sx": 0.6, "sy": 0.3, "rot": 90.0, "net": "NET_A"},
            {"num": "2", "x": 71.0, "y": 10.0, "sx": 0.8, "sy": 0.4, "rot": 180.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "F180",
        "x": 90.0,
        "y": 10.0,
        "rot": 180.0,
        "back": False,
        "pads": [
            {"num": "1", "x": 89.0, "y": 10.0, "sx": 0.6, "sy": 0.3, "rot": 180.0, "net": "NET_A"},
            {"num": "2", "x": 90.0, "y": 9.0, "sx": 0.8, "sy": 0.4, "rot": 270.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "F270",
        "x": 10.0,
        "y": 30.0,
        "rot": -90.0,
        "back": False,
        "pads": [
            {"num": "1", "x": 10.0, "y": 31.0, "sx": 0.6, "sy": 0.3, "rot": 270.0, "net": "NET_A"},
            {"num": "2", "x": 9.0, "y": 30.0, "sx": 0.8, "sy": 0.4, "rot": 0.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "B0",
        "x": 30.0,
        "y": 30.0,
        "rot": 180.0,
        "back": True,
        "pads": [
            {"num": "1", "x": 29.0, "y": 30.0, "sx": 0.6, "sy": 0.3, "rot": 180.0, "net": "NET_A"},
            {"num": "2", "x": 30.0, "y": 31.0, "sx": 0.8, "sy": 0.4, "rot": 90.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "B45",
        "x": 50.0,
        "y": 30.0,
        "rot": 135.0,
        "back": True,
        "pads": [
            {
                "num": "1",
                "x": 49.292893,
                "y": 29.292893,
                "sx": 0.6,
                "sy": 0.3,
                "rot": 135.0,
                "net": "NET_A",
            },
            {
                "num": "2",
                "x": 49.292893,
                "y": 30.707107,
                "sx": 0.8,
                "sy": 0.4,
                "rot": 45.0,
                "net": "NET_B",
            },
        ],
    },
    {
        "ref": "B90",
        "x": 70.0,
        "y": 30.0,
        "rot": 90.0,
        "back": True,
        "pads": [
            {"num": "1", "x": 70.0, "y": 29.0, "sx": 0.6, "sy": 0.3, "rot": 90.0, "net": "NET_A"},
            {"num": "2", "x": 69.0, "y": 30.0, "sx": 0.8, "sy": 0.4, "rot": 0.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "B180",
        "x": 90.0,
        "y": 30.0,
        "rot": 0.0,
        "back": True,
        "pads": [
            {"num": "1", "x": 91.0, "y": 30.0, "sx": 0.6, "sy": 0.3, "rot": 0.0, "net": "NET_A"},
            {"num": "2", "x": 90.0, "y": 29.0, "sx": 0.8, "sy": 0.4, "rot": 270.0, "net": "NET_B"},
        ],
    },
    {
        "ref": "B270",
        "x": 10.0,
        "y": 50.0,
        "rot": -90.0,
        "back": True,
        "pads": [
            {"num": "1", "x": 10.0, "y": 51.0, "sx": 0.6, "sy": 0.3, "rot": 270.0, "net": "NET_A"},
            {"num": "2", "x": 11.0, "y": 50.0, "sx": 0.8, "sy": 0.4, "rot": 180.0, "net": "NET_B"},
        ],
    },
]


def _truth_with_angles(angle_factory, truth=None):
    prepared = []
    for rec in KICAD_TRUTH if truth is None else truth:
        item = dict(rec)
        item["orientation"] = angle_factory(rec["rot"])
        prepared.append(item)
    return prepared


def _read_with_mocks(truth):
    board = _Board(truth)
    mock_kipy = MagicMock()
    mock_kipy.KiCad.return_value.get_board.return_value = board
    mock_kipy.KiCad.return_value.get_version.return_value = "10.0.9"
    mock_kipy.KiCad.return_value.get_api_version.return_value = "1.0.0"
    mock_board_types = MagicMock(spec=["BoardLayer", "Pad"])
    mock_util = MagicMock()
    mock_util.iter_copper_layers = MagicMock(return_value=[0, 31])
    mock_proto = MagicMock()
    mock_proto.board_types_pb2.BL_Edge_Cuts = 44
    with patch.dict(
        sys.modules,
        {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": MagicMock(),
            "kipy.proto": MagicMock(),
            "kipy.proto.board": mock_proto,
            "kipy.proto.board.board_types_pb2": mock_proto.board_types_pb2,
            "kipy.util": MagicMock(),
            "kipy.util.board_layer": mock_util,
        },
    ):
        from ipc_board_reader import KiCadIpcBoardReader

        reader = KiCadIpcBoardReader(socket_path="mock://rotated-pads")
        return reader.read_board_data()


class TestIpcRotatedPads(unittest.TestCase):
    def test_reader_keeps_kicad_rotation_and_local_pad_geometry(self):
        data = _read_with_mocks(_truth_with_angles(_kipy_angle))
        by_ref = {comp["reference"]: comp for comp in data["components"]}
        self.assertEqual(set(by_ref), {rec["ref"] for rec in KICAD_TRUTH})
        for rec in KICAD_TRUTH:
            comp = by_ref[rec["ref"]]
            self.assertAlmostEqual(comp["rotation"], rec["rot"], places=4)
            self.assertEqual(comp["layer"], "B.Cu" if rec["back"] else "F.Cu")
            pads = {pad["name"]: pad for pad in comp["pads"]}
            self.assertEqual(pads["1"]["netName"], "NET_A")
            self.assertEqual(pads["2"]["netName"], "NET_B")
            self.assertEqual(pads["1"]["size"], {"x": 0.6, "y": 0.3})
            self.assertEqual(pads["2"]["size"], {"x": 0.8, "y": 0.4})
            if rec["back"]:
                self.assertAlmostEqual(pads["1"]["offset"]["x"], -1.0, places=5)
                self.assertAlmostEqual(pads["1"]["offset"]["y"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["x"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["y"], -1.0, places=5)
                self.assertAlmostEqual(pads["1"].get("rotation", 0.0), 0.0, places=4)
                self.assertAlmostEqual(pads["2"].get("rotation", 0.0), 90.0, places=4)
            else:
                self.assertAlmostEqual(pads["1"]["offset"]["x"], 1.0, places=5)
                self.assertAlmostEqual(pads["1"]["offset"]["y"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["x"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["y"], 1.0, places=5)
                self.assertAlmostEqual(pads["1"].get("rotation", 0.0), 0.0, places=4)
                self.assertAlmostEqual(pads["2"].get("rotation", 0.0), 90.0, places=4)

        out = Path("/tmp/kicad-pad-proof/reader-from-test.json")
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(data), encoding="utf-8")

    def test_reader_keeps_own_pad_rotation_of_30_and_45_degrees(self):
        data = _read_with_mocks(_truth_with_angles(_kipy_angle, OWN_ROTATION_TRUTH))
        by_ref = {comp["reference"]: comp for comp in data["components"]}
        self.assertEqual(set(by_ref), {rec["ref"] for rec in OWN_ROTATION_TRUTH})
        for rec in OWN_ROTATION_TRUTH:
            comp = by_ref[rec["ref"]]
            self.assertAlmostEqual(comp["rotation"], rec["rot"], places=4)
            self.assertEqual(comp["layer"], "B.Cu" if rec["back"] else "F.Cu")
            pads = {pad["name"]: pad for pad in comp["pads"]}
            self.assertEqual(pads["1"]["size"], {"x": 0.8, "y": 0.4})
            self.assertEqual(pads["2"]["size"], {"x": 0.8, "y": 0.4})
            if rec["back"]:
                self.assertAlmostEqual(pads["1"]["offset"]["x"], -1.0, places=5)
                self.assertAlmostEqual(pads["1"]["offset"]["y"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["x"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["y"], -1.0, places=5)
                self.assertAlmostEqual(pads["1"].get("rotation", 0.0), 30.0, places=4)
                self.assertAlmostEqual(pads["2"].get("rotation", 0.0), 45.0, places=4)
            else:
                self.assertAlmostEqual(pads["1"]["offset"]["x"], 1.0, places=5)
                self.assertAlmostEqual(pads["1"]["offset"]["y"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["x"], 0.0, places=5)
                self.assertAlmostEqual(pads["2"]["offset"]["y"], 1.0, places=5)
                self.assertAlmostEqual(pads["1"].get("rotation", 0.0), 30.0, places=4)
                self.assertAlmostEqual(pads["2"].get("rotation", 0.0), 45.0, places=4)

    def test_reader_accepts_older_value_degrees_name(self):
        class OlderAngle:
            def __init__(self, degrees: float):
                self.value_degrees = float(degrees)

        data = _read_with_mocks(_truth_with_angles(OlderAngle))
        by_ref = {comp["reference"]: comp for comp in data["components"]}
        self.assertAlmostEqual(by_ref["F90"]["rotation"], 90.0, places=4)
        self.assertAlmostEqual(by_ref["F90"]["pads"][0]["offset"]["x"], 1.0, places=5)

    def test_unreadable_rotation_raises(self):
        class BrokenAngle:
            pass

        truth = _truth_with_angles(_kipy_angle)
        truth[0]["orientation"] = BrokenAngle()
        with self.assertRaises(RuntimeError) as raised:
            _read_with_mocks(truth)
        self.assertIn("rotation", str(raised.exception).lower())


if __name__ == "__main__":
    unittest.main()
