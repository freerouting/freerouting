"""
test_ipc_mock_ci.py — Offline Mock IPC Tests for CI Automation
--------------------------------------------------------------
Tests KiCadIpcBoardReader and KiCadIpcBoardWriter using mocked kipy
Protobuf objects so these tests can run in headless CI environments
(e.g., GitHub Actions Ubuntu runners) without KiCad or Xvfb installed.
"""

from __future__ import annotations

import sys
import unittest
from pathlib import Path
from typing import Any
from unittest.mock import MagicMock, patch

# Add plugins and ipc_bridge directory to sys.path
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


class MockProtoVec2:
    def __init__(self, x_nm: int = 0, y_nm: int = 0):
        self.x = x_nm
        self.y = y_nm

    @classmethod
    def from_xy_mm(cls, x_mm: float, y_mm: float):
        return cls(int(round(x_mm * 1e6)), int(round(y_mm * 1e6)))


class MockNet:
    def __init__(self, name: str, net_number: int):
        self.name = name
        self.net_number = net_number
        self.proto = MagicMock()
        self.proto.name = name
        self.proto.number = net_number


class MockTrack:
    def __init__(self, start=None, end=None, width_nm: int = 0, layer_name: str = "", net: MockNet = None, locked: bool = False):
        self.start = start or MockProtoVec2()
        self.end = end or MockProtoVec2()
        self.width = width_nm
        self.layer = layer_name
        self.net = net
        self.locked = locked
        self.proto = MagicMock()


class MockVia:
    def __init__(self, pos=None, diameter_nm: int = 0, drill_nm: int = 0, net: MockNet = None, locked: bool = False):
        self.position = pos or MockProtoVec2()
        self.diameter = diameter_nm
        self.drill_diameter = drill_nm
        self.net = net
        self.locked = locked
        self.type = None
        self.proto = MagicMock()


class MockPadStackCopperLayer:
    def __init__(self, shape="RECTANGLE", size=None):
        self.shape = shape
        self.size = size or MockProtoVec2(1000000, 1000000)


class MockPadAngle:
    def __init__(self, degrees: float = 0.0):
        self.degrees = float(degrees)


class MockPadStack:
    def __init__(self, layers=None, shape="RECTANGLE", size=None):
        self.drill = MagicMock()
        self.drill.diameter = MockProtoVec2(0, 0)
        self.copper_layers = [MockPadStackCopperLayer(shape, size)]
        self.layers = layers or [0]
        self.angle = MockPadAngle(0.0)


class MockPad:
    def __init__(self, parent_id: str, number: str, pos: tuple[int, int], net: MockNet):
        self.parent = MagicMock()
        self.parent.value = parent_id
        self.number = number
        self.position = MockProtoVec2(pos[0], pos[1])
        self.net = net
        self.padstack = MockPadStack(layers=[0], shape="RECTANGLE", size=MockProtoVec2(1000000, 1000000))


class MockField:
    def __init__(self, text: str):
        self.text = MagicMock()
        self.text.value = text


class MockFootprint:
    def __init__(self, fp_id: str, ref: str, val: str, pos: tuple[int, int], layer: int = 0):
        self.id = MagicMock()
        self.id.value = fp_id
        self.reference_field = MockField(ref)
        self.value_field = MockField(val)
        self.definition = MagicMock()
        self.definition.id = f"Package:{val}"
        self.position = MockProtoVec2(pos[0], pos[1])
        self.layer = layer
        self.orientation = MagicMock()
        self.orientation.value_degrees = 0.0
        self.locked = False


class MockNetClass:
    def __init__(
        self,
        name,
        clearance=200000,
        track_width=200000,
        via_diameter=600000,
        via_drill=300000,
        constituents=None,
    ):
        self.name = name
        self.clearance = clearance
        self.track_width = track_width
        self.via_diameter = via_diameter
        self.via_drill = via_drill
        self.constituents = constituents


class MockProject:
    def __init__(self):
        self.path = ""
        self.name = "mock_project"
        self.copper_to_edge_clearance = 500000  # 0.5 mm in nm
        self.copper_to_copper_clearance = 200000  # 0.2 mm in nm
        self.copper_to_hole_clearance = 250000
        self.hole_to_hole_clearance = 250000
        self.net_classes = []

    def get_net_classes(self):
        return list(self.net_classes)


class BoardRectangle:
    def __init__(self, tl: tuple[int, int], br: tuple[int, int], layer: int = 44):
        self.layer = layer
        self.top_left = MockProtoVec2(tl[0], tl[1])
        self.bottom_right = MockProtoVec2(br[0], br[1])


class BoardSegment:
    def __init__(self, start: tuple[float, float], end: tuple[float, float], layer: int = 44):
        self.layer = layer
        self.start = MockProtoVec2.from_xy_mm(start[0], start[1])
        self.end = MockProtoVec2.from_xy_mm(end[0], end[1])


class MockBoard:
    def __init__(self):
        self.name = "mock_board.kicad_pcb"
        self.project = MockProject()
        self.nets = [MockNet("", 0), MockNet("GND", 1), MockNet("+3V3", 2)]
        self.tracks: list[MockTrack] = []
        self.vias: list[MockVia] = []
        self.footprints: list[MockFootprint] = []
        self.pads: list[MockPad] = []
        self.shapes: list[Any] = []
        self.zones: list[Any] = []
        self.drawings: list[Any] = []
        self.commits_pushed = []
        self.commits_dropped = []

    def get_project(self):
        return self.project

    def get_nets(self):
        return self.nets

    def get_netclass_for_nets(self, nets):
        mapping = {}
        default = MockNetClass("Default")
        for net in nets:
            mapping[net.name] = default
        return mapping

    def get_tracks(self):
        return list(self.tracks)

    def get_vias(self):
        return list(self.vias)

    def get_footprints(self):
        return list(self.footprints)

    def get_pads(self):
        return list(self.pads)

    def get_shapes(self):
        return list(self.shapes)

    def get_zones(self):
        return list(self.zones)

    def get_drawings(self):
        return list(self.drawings)

    def get_enabled_layers(self):
        return [0, 31]

    def get_layer_name(self, layer_num):
        if layer_num == 0:
            return "F.Cu"
        elif layer_num == 31:
            return "B.Cu"
        elif layer_num == 44:
            return "Edge.Cuts"
        return "Unknown"

    def get_layer_by_name(self, name):
        if name == "F.Cu":
            return 0
        elif name == "B.Cu":
            return 31
        elif name == "Edge.Cuts":
            return 44
        return 0

    def begin_commit(self):
        return "mock_commit_token"

    def create_items(self, items):
        for it in items:
            if isinstance(it, MockTrack):
                self.tracks.append(it)
            elif isinstance(it, MockVia):
                self.vias.append(it)

    def update_items(self, items):
        if getattr(self, "fail_update", False):
            raise RuntimeError("simulated footprint update failure")
        if not isinstance(items, list):
            items = [items]
        return list(items)

    def flip_items(self, items):
        if not isinstance(items, list):
            items = [items]
        for item in items:
            item.layer = 31 if item.layer == 0 else 0
        return list(items)

    def remove_items(self, items):
        for it in items:
            if it in self.tracks:
                self.tracks.remove(it)
            elif it in self.vias:
                self.vias.remove(it)

    def push_commit(self, commit, message=""):
        self.commits_pushed.append((commit, message))

    def drop_commit(self, commit):
        self.commits_dropped.append(commit)


class TestMockIpcCi(unittest.TestCase):
    """Offline unit tests verifying IPC reader and writer logic using mocks."""

    def test_mock_ipc_board_reader(self):
        mock_board = MockBoard()
        # Add outline rectangle on Edge.Cuts (layer 44)
        mock_board.shapes.append(BoardRectangle((0, 0), (100000000, 80000000), layer=44))

        # Add footprint and pad rotated 90 degrees
        fp = MockFootprint("fp_1", "R1", "10k", (10000000, 20000000), layer=0)
        fp.orientation.value_degrees = 90.0
        # KiCad 90 degrees maps a local (1, 0) mm pad to board offset (0, -1) mm.
        pad = MockPad("fp_1", "1", (10000000, 19000000), mock_board.nets[2])
        mock_board.footprints.append(fp)
        mock_board.pads.append(pad)

        # Add zone for GND net to verify containsPlane is set to True
        mock_zone = MagicMock()
        mock_zone.net = mock_board.nets[1]  # GND
        mock_zone.is_rule_area = lambda: False
        mock_zone.layers = [0]
        mock_zone.outline = None
        mock_board.zones.append(mock_zone)

        # Setup mock kipy hierarchy
        mock_kipy = MagicMock()
        mock_kipy.KiCad.return_value.get_board.return_value = mock_board
        mock_kipy.KiCad.return_value.get_version.return_value = "10.99.0"
        mock_kipy.KiCad.return_value.get_api_version.return_value = "1.0.0"

        mock_board_types = MagicMock(spec=["BoardLayer", "Pad"])
        mock_util_board_layer = MagicMock()
        mock_util_board_layer.iter_copper_layers = MagicMock(return_value=[0, 31])

        mock_proto_board = MagicMock()
        mock_proto_board.board_types_pb2.BL_Edge_Cuts = 44

        with patch.dict(sys.modules, {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": MagicMock(),
            "kipy.proto": MagicMock(),
            "kipy.proto.board": mock_proto_board,
            "kipy.proto.board.board_types_pb2": mock_proto_board.board_types_pb2,
            "kipy.util": MagicMock(),
            "kipy.util.board_layer": mock_util_board_layer,
        }):
            from ipc_board_reader import KiCadIpcBoardReader
            reader = KiCadIpcBoardReader(socket_path="mock://test")
            board_data = reader.read_board_data()

            self.assertEqual(board_data["designName"], "mock_board")
            self.assertEqual(board_data["hostCad"], "KiCad")
            self.assertEqual(len(board_data["layers"]), 2)
            # Net 0 is empty string name (unconnected), nets 1 and 2 are GND and +3V3
            self.assertEqual(len(board_data["nets"]), 2)
            gnd_net = next(n for n in board_data["nets"] if n["name"] == "GND")
            v33_net = next(n for n in board_data["nets"] if n["name"] == "+3V3")
            self.assertTrue(gnd_net["containsPlane"])
            self.assertFalse(v33_net["containsPlane"])

            self.assertEqual(len(board_data["components"]), 1)
            self.assertEqual(board_data["components"][0]["reference"], "R1")
            self.assertFalse(board_data["components"][0]["locked"])
            self.assertNotIn("path", board_data["components"][0])
            self.assertEqual(len(board_data["components"][0]["pads"]), 1)
            # Verify pad un-rotation: local offset must be (1.0, 0.0) mm
            self.assertEqual(board_data["components"][0]["pads"][0]["offset"], {"x": 1.0, "y": 0.0})
            self.assertEqual(board_data["outline"]["clearance"], 0.5)
            self.assertEqual(len(board_data["outline"]["corners"]), 4)

    def test_mock_ipc_reads_schematic_page_instance(self):
        mock_board = MockBoard()
        mock_board.shapes.append(BoardRectangle((0, 0), (100000000, 80000000), layer=44))
        fp = MockFootprint("fp_1", "U3", "COUPLER", (10000000, 20000000), layer=0)
        fp.sheet_path = MagicMock()
        kiid_a = MagicMock()
        kiid_a.value = "11111111-1111-4111-8111-111111111111"
        kiid_b = MagicMock()
        kiid_b.value = "22222222-2222-4222-8222-222222222222"
        fp.sheet_path.path = [kiid_a, kiid_b]
        fp.symbol_sheet_name = "/Filters, couplers and power/"
        fp.symbol_sheet_filename = "filters.kicad_sch"
        mock_board.footprints.append(fp)
        board_data = self._read_mock_board(mock_board)
        component = board_data["components"][0]
        self.assertEqual(
            component["path"],
            "/11111111-1111-4111-8111-111111111111/22222222-2222-4222-8222-222222222222",
        )
        self.assertEqual(component["sheetName"], "/Filters, couplers and power/")
        self.assertEqual(component["sheetFile"], "filters.kicad_sch")

    def _read_mock_board(self, mock_board):
        mock_kipy = MagicMock()
        mock_kipy.KiCad.return_value.get_board.return_value = mock_board
        mock_kipy.KiCad.return_value.get_version.return_value = "10.99.0"
        mock_kipy.KiCad.return_value.get_api_version.return_value = "1.0.0"

        mock_board_types = MagicMock(spec=["BoardLayer", "Pad"])
        mock_util_board_layer = MagicMock()
        mock_util_board_layer.iter_copper_layers = MagicMock(return_value=[0, 31])

        mock_proto_board = MagicMock()
        mock_proto_board.board_types_pb2.BL_Edge_Cuts = 44

        with patch.dict(sys.modules, {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": MagicMock(),
            "kipy.proto": MagicMock(),
            "kipy.proto.board": mock_proto_board,
            "kipy.proto.board.board_types_pb2": mock_proto_board.board_types_pb2,
            "kipy.util": MagicMock(),
            "kipy.util.board_layer": mock_util_board_layer,
        }):
            from ipc_board_reader import KiCadIpcBoardReader
            reader = KiCadIpcBoardReader(socket_path="mock://test")
            return reader.read_board_data()

    def test_edge_cut_segments_keep_usable_board_and_cutout_hole(self):
        mock_board = MockBoard()
        notch = [
            ((0.0, 0.0), (40.0, 0.0)),
            ((25.0, 12.0), (15.0, 12.0)),
            ((40.0, 20.0), (25.0, 20.0)),
            ((0.0, 20.0), (0.0, 0.0)),
            ((40.0, 0.0), (40.0, 20.0)),
            ((15.0, 12.0), (15.0, 20.0)),
            ((25.0, 20.0), (25.0, 12.0)),
            ((15.0, 20.0), (0.0, 20.0)),
        ]
        hole = [
            ((18.0, 4.0), (22.0, 4.0)),
            ((22.0, 8.0), (18.0, 8.0)),
            ((22.0, 4.0), (22.0, 8.0)),
            ((18.0, 8.0), (18.0, 4.0)),
        ]
        for start, end in notch + hole:
            mock_board.shapes.append(BoardSegment(start, end))

        board_data = self._read_mock_board(mock_board)
        corners = board_data["outline"]["corners"]
        holes = board_data["outline"]["holes"]
        self.assertGreaterEqual(len(corners), 8)
        self.assertEqual(len(holes), 1)
        xs = [corner["x"] for corner in corners]
        ys = [corner["y"] for corner in corners]
        self.assertEqual(min(xs), 0.0)
        self.assertEqual(max(xs), 40.0)
        self.assertEqual(min(ys), 0.0)
        self.assertEqual(max(ys), 20.0)
        self.assertTrue(any(abs(corner["x"] - 15.0) < 1e-6 and abs(corner["y"] - 12.0) < 1e-6 for corner in corners))
        hole_xs = [corner["x"] for corner in holes[0]]
        hole_ys = [corner["y"] for corner in holes[0]]
        self.assertEqual(min(hole_xs), 18.0)
        self.assertEqual(max(hole_xs), 22.0)
        self.assertEqual(min(hole_ys), 4.0)
        self.assertEqual(max(hole_ys), 8.0)

    def test_footprint_notch_is_cut_out_of_the_outline(self):
        mock_board = MockBoard()
        mock_board.shapes.append(BoardRectangle((0, 0), (40000000, 20000000), layer=44))
        fp = MockFootprint("fp_1", "J1", "conn", (38000000, 10000000))
        fp.definition.shapes = [
            BoardSegment((40.0, 8.0), (30.0, 8.0)),
            BoardSegment((30.0, 8.0), (30.0, 12.0)),
            BoardSegment((30.0, 12.0), (40.0, 12.0)),
            BoardSegment((40.0, 12.0), (40.0, 8.0)),
        ]
        mock_board.footprints.append(fp)
        outline = self._read_mock_board(mock_board)["outline"]
        self.assertEqual(outline["holes"], [])
        self.assertEqual(len(outline["corners"]), 8)
        self.assertIn({"x": 30.0, "y": 8.0}, outline["corners"])

    def test_paste_only_pad_is_left_out(self):
        mock_board = MockBoard()
        names = mock_board.get_layer_name
        mock_board.get_layer_name = lambda layer: "F.Paste" if layer == 50 else names(layer)
        mock_board.footprints.append(MockFootprint("fp_1", "U1", "ic", (10000000, 10000000)))
        mock_board.pads.append(MockPad("fp_1", "1", (10000000, 10000000), mock_board.nets[1]))
        paste = MockPad("fp_1", "", (10000000, 10000000), mock_board.nets[0])
        paste.padstack.layers = [50]
        mock_board.pads.append(paste)
        pads = self._read_mock_board(mock_board)["components"][0]["pads"]
        self.assertEqual([pad["name"] for pad in pads], ["1"])

    def test_board_text_comes_from_the_open_board_or_asks_to_save(self):
        import tempfile
        from ipc_board_reader import KiCadIpcBoardReader

        mock_board = MockBoard()
        fp = MockFootprint("fp_1", "R1", "1k", (10000000, 5000000))
        mock_board.footprints.append(fp)
        reader = KiCadIpcBoardReader.__new__(KiCadIpcBoardReader)
        reader._board = mock_board
        reader._project = mock_board.project
        saved = '(kicad_pcb\n\t(footprint "R"\n\t\t(at 10 5)\n\t\t(property "Reference" "R1")\n\t)\n)'
        with tempfile.TemporaryDirectory() as folder:
            mock_board.project.path = folder
            (Path(folder) / "mock_board.kicad_pcb").write_text(saved, encoding="utf-8")
            self.assertEqual(reader.read_sidecar_files()["kicad_board"]["content_utf8"], saved)
            fp.position = MockProtoVec2(12000000, 5000000)
            with self.assertRaisesRegex(RuntimeError, "Save the board"):
                reader.read_sidecar_files()
            live = saved.replace("(at 10 5)", "(at 12 5)")
            mock_board.get_as_string = lambda: live
            self.assertEqual(reader.read_sidecar_files()["kicad_board"]["content_utf8"], live)

    def test_rotation_snaps_to_an_absolute_quarter_turn(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        for start in (45.0, -30.0, 0.0):
            for wanted, expected in ((0.0, 0.0), (100.0, 90.0), (-170.0, 180.0), (-90.0, 270.0)):
                self.assertEqual(
                    KiCadIpcBoardWriter._snap_rotation_degrees(wanted, start), expected
                )

    def test_edge_cut_segments_snap_small_endpoint_gaps(self):
        mock_board = MockBoard()
        gap = 0.05
        notch = [
            ((0.0, 0.0), (40.0, 0.0)),
            ((25.0, 12.0 + gap), (15.0, 12.0)),
            ((40.0, 20.0), (25.0, 20.0)),
            ((0.0, 20.0 + gap), (0.0, 0.0)),
            ((40.0 + gap, 0.0), (40.0, 20.0)),
            ((15.0, 12.0), (15.0, 20.0)),
            ((25.0, 20.0), (25.0, 12.0)),
            ((15.0, 20.0), (0.0, 20.0)),
        ]
        for start, end in notch:
            mock_board.shapes.append(BoardSegment(start, end))

        board_data = self._read_mock_board(mock_board)
        corners = board_data["outline"]["corners"]
        self.assertEqual(len(corners), 8)
        self.assertEqual(board_data["outline"]["holes"], [])
        xs = [corner["x"] for corner in corners]
        ys = [corner["y"] for corner in corners]
        self.assertLessEqual(min(xs), 0.05)
        self.assertGreaterEqual(max(xs), 40.0)
        self.assertLessEqual(min(ys), 0.05)
        self.assertGreaterEqual(max(ys), 20.0)
        self.assertTrue(
            any(
                abs(corner["x"] - 15.0) < 0.06 and abs(corner["y"] - 12.0) < 0.06
                for corner in corners
            )
        )

    def test_mock_ipc_assigns_ordinary_composite_and_default_net_classes(self):
        mock_board = MockBoard()
        mock_board.shapes.append(BoardRectangle((0, 0), (100000000, 80000000), layer=44))
        power = MockNetClass("Power", clearance=300000, track_width=400000, via_diameter=800000, via_drill=400000)
        default = MockNetClass("Default")
        vcc = MockNetClass(
            "Effective for net: VCC",
            clearance=300000,
            track_width=400000,
            via_diameter=800000,
            via_drill=400000,
            constituents=["Power", "Default"],
        )
        vcc_pair = MockNetClass(
            "Effective for net: VCC2",
            clearance=300000,
            track_width=400000,
            via_diameter=800000,
            via_drill=400000,
            constituents=["Power", "Default"],
        )
        usb = MockNetClass("USB", clearance=150000, track_width=180000)
        sig = MockNetClass(
            "Effective for net: SIG",
            clearance=150000,
            track_width=180000,
            constituents=["USB", "Default"],
        )
        composite = MockNetClass(
            "Effective for net: MIXED",
            clearance=300000,
            track_width=400000,
            via_diameter=800000,
            via_drill=400000,
            constituents=["Power", "USB", "Default"],
        )
        mock_board.project.net_classes = [default, power, usb]
        mock_board.nets = [
            MockNet("", 0),
            MockNet("GND", 1),
            MockNet("VCC", 2),
            MockNet("VCC2", 3),
            MockNet("SIG", 4),
            MockNet("MIXED", 5),
        ]

        def mapping(nets):
            assigned = {
                "GND": default,
                "VCC": vcc,
                "VCC2": vcc_pair,
                "SIG": sig,
                "MIXED": composite,
            }
            return {net.name: assigned[net.name] for net in nets}

        mock_board.get_netclass_for_nets = mapping

        mock_kipy = MagicMock()
        mock_kipy.KiCad.return_value.get_board.return_value = mock_board
        mock_kipy.KiCad.return_value.get_version.return_value = "10.99.0"
        mock_kipy.KiCad.return_value.get_api_version.return_value = "1.0.0"
        mock_board_types = MagicMock(spec=["BoardLayer", "Pad"])
        mock_util_board_layer = MagicMock()
        mock_util_board_layer.iter_copper_layers = MagicMock(return_value=[0, 31])
        mock_proto_board = MagicMock()
        mock_proto_board.board_types_pb2.BL_Edge_Cuts = 44

        with patch.dict(sys.modules, {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": MagicMock(),
            "kipy.proto": MagicMock(),
            "kipy.proto.board": mock_proto_board,
            "kipy.proto.board.board_types_pb2": mock_proto_board.board_types_pb2,
            "kipy.util": MagicMock(),
            "kipy.util.board_layer": mock_util_board_layer,
        }):
            from ipc_board_reader import KiCadIpcBoardReader
            reader = KiCadIpcBoardReader(socket_path="mock://test")
            board_data = reader.read_board_data()

        by_name = {net["name"]: net["className"] for net in board_data["nets"]}
        self.assertEqual(by_name["VCC"], "Power,Default")
        self.assertEqual(by_name["VCC2"], "Power,Default")
        self.assertEqual(by_name["SIG"], "USB,Default")
        self.assertEqual(by_name["GND"], "Default")
        self.assertEqual(by_name["MIXED"], "Power,USB,Default")
        shared = [nc for nc in board_data["netClasses"] if nc["name"] == "Power,Default"]
        self.assertEqual(len(shared), 1)
        self.assertEqual(shared[0]["clearance"], 0.3)
        self.assertEqual(shared[0]["traceWidth"], 0.4)
        self.assertEqual(shared[0]["viaDiameter"], 0.8)
        self.assertEqual(shared[0]["viaDrill"], 0.4)
        self.assertEqual(sorted(shared[0]["netNames"]), ["VCC", "VCC2"])
        mixed_class = next(nc for nc in board_data["netClasses"] if nc["name"] == "Power,USB,Default")
        self.assertEqual(mixed_class["clearance"], 0.3)
        self.assertEqual(mixed_class["traceWidth"], 0.4)

    def test_mock_ipc_reads_rf_net_class_values(self):
        mock_board = MockBoard()
        mock_board.shapes.append(BoardRectangle((0, 0), (100000000, 80000000), layer=44))
        default = MockNetClass("Default")
        rf = MockNetClass(
            "RF_145MHz_100R_3A7",
            clearance=250000,
            track_width=450000,
            via_diameter=700000,
            via_drill=350000,
        )
        effective = MockNetClass(
            "Effective for net: ANT",
            clearance=250000,
            track_width=450000,
            via_diameter=700000,
            via_drill=350000,
            constituents=["RF_145MHz_100R_3A7", "Default"],
        )
        mock_board.project.net_classes = [default, rf]
        mock_board.nets = [MockNet("", 0), MockNet("ANT", 1), MockNet("GND", 2)]
        mock_board.get_netclass_for_nets = lambda nets: {
            net.name: effective if net.name == "ANT" else default for net in nets
        }

        mock_kipy = MagicMock()
        mock_kipy.KiCad.return_value.get_board.return_value = mock_board
        mock_kipy.KiCad.return_value.get_version.return_value = "10.0.9"
        mock_kipy.KiCad.return_value.get_api_version.return_value = "1.0.0"
        mock_board_types = MagicMock(spec=["BoardLayer", "Pad"])
        mock_util_board_layer = MagicMock()
        mock_util_board_layer.iter_copper_layers = MagicMock(return_value=[0, 31])
        mock_proto_board = MagicMock()
        mock_proto_board.board_types_pb2.BL_Edge_Cuts = 44

        with patch.dict(sys.modules, {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": MagicMock(),
            "kipy.proto": MagicMock(),
            "kipy.proto.board": mock_proto_board,
            "kipy.proto.board.board_types_pb2": mock_proto_board.board_types_pb2,
            "kipy.util": MagicMock(),
            "kipy.util.board_layer": mock_util_board_layer,
        }):
            from ipc_board_reader import KiCadIpcBoardReader
            reader = KiCadIpcBoardReader(socket_path="mock://test")
            board_data = reader.read_board_data()

        ant = next(net for net in board_data["nets"] if net["name"] == "ANT")
        self.assertEqual(ant["className"], "RF_145MHz_100R_3A7,Default")
        rf_class = next(
            nc for nc in board_data["netClasses"] if nc["name"] == "RF_145MHz_100R_3A7,Default"
        )
        self.assertEqual(rf_class["clearance"], 0.25)
        self.assertEqual(rf_class["traceWidth"], 0.45)
        self.assertEqual(rf_class["viaDiameter"], 0.7)
        self.assertEqual(rf_class["viaDrill"], 0.35)

    def test_mock_ipc_leaves_nets_in_default_when_netclass_lookup_fails(self):
        """A class named VCC must not claim the net named VCC when the board lookup fails."""
        mock_board = MockBoard()
        mock_board.shapes.append(BoardRectangle((0, 0), (100000000, 80000000), layer=44))
        mock_board.project.net_classes = [MockNetClass("Default"), MockNetClass("VCC")]
        mock_board.nets = [MockNet("", 0), MockNet("VCC", 1)]

        def boom(_nets):
            raise RuntimeError("IPC netclass lookup failed")

        mock_board.get_netclass_for_nets = boom

        mock_kipy = MagicMock()
        mock_kipy.KiCad.return_value.get_board.return_value = mock_board
        mock_kipy.KiCad.return_value.get_version.return_value = "10.99.0"
        mock_kipy.KiCad.return_value.get_api_version.return_value = "1.0.0"
        mock_board_types = MagicMock(spec=["BoardLayer", "Pad"])
        mock_util_board_layer = MagicMock()
        mock_util_board_layer.iter_copper_layers = MagicMock(return_value=[0, 31])
        mock_proto_board = MagicMock()
        mock_proto_board.board_types_pb2.BL_Edge_Cuts = 44

        with patch.dict(sys.modules, {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": MagicMock(),
            "kipy.proto": MagicMock(),
            "kipy.proto.board": mock_proto_board,
            "kipy.proto.board.board_types_pb2": mock_proto_board.board_types_pb2,
            "kipy.util": MagicMock(),
            "kipy.util.board_layer": mock_util_board_layer,
        }):
            from ipc_board_reader import KiCadIpcBoardReader
            reader = KiCadIpcBoardReader(socket_path="mock://test")
            with self.assertLogs("freerouting.ipc", level="WARNING") as captured:
                board_data = reader.read_board_data()

        vcc = next(net for net in board_data["nets"] if net["name"] == "VCC")
        self.assertEqual(vcc["className"], "Default")
        self.assertTrue(any("The nets stay in Default." in line for line in captured.output))

    def test_mock_ipc_board_writer_transaction(self):
        mock_board = MockBoard()

        mock_kipy = MagicMock()
        mock_board_types = MagicMock()
        mock_board_types.Track = MockTrack
        mock_board_types.Via = MockVia
        mock_board_types.ViaType = MagicMock()

        mock_geometry = MagicMock()
        mock_geometry.Vector2 = MockProtoVec2

        with patch.dict(sys.modules, {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": mock_geometry,
            "kipy.proto": MagicMock(),
            "kipy.proto.board": MagicMock(),
            "kipy.proto.board.board_types_pb2": MagicMock(),
        }):
            from ipc_board_writer import KiCadIpcBoardWriter
            writer = KiCadIpcBoardWriter(board=mock_board)

            payload = {
                "layers": [{"index": 0, "name": "F.Cu"}, {"index": 1, "name": "B.Cu"}],
                "traces": [
                    {
                        "netName": "+3V3",
                        "width": 0.25,
                        "layerIndex": 0,
                        "points": [{"x": 10.0, "y": 20.0}, {"x": 15.0, "y": 20.0}],
                    }
                ],
                "vias": [
                    {
                        "netName": "+3V3",
                        "position": {"x": 15.0, "y": 20.0},
                        "diameter": 0.6,
                        "drill": 0.3,
                    }
                ],
            }

            result = writer.write_routed_board(payload, replace_unfixed=True)
            self.assertEqual(result["created_tracks"], 1)
            self.assertEqual(result["created_vias"], 1)
            self.assertEqual(len(mock_board.tracks), 1)
            self.assertEqual(len(mock_board.vias), 1)
            self.assertEqual(mock_board.tracks[0].width, 250000)
            self.assertEqual(mock_board.vias[0].diameter, 600000)
            self.assertEqual(len(mock_board.commits_pushed), 1)

    def test_mock_ipc_board_writer_rejects_missing_net(self):
        mock_board = MockBoard()

        mock_kipy = MagicMock()
        mock_board_types = MagicMock()
        mock_board_types.Track = MockTrack
        mock_board_types.Via = MockVia
        mock_board_types.ViaType = MagicMock()

        mock_geometry = MagicMock()
        mock_geometry.Vector2 = MockProtoVec2

        with patch.dict(sys.modules, {
            "kipy": mock_kipy,
            "kipy.board_types": mock_board_types,
            "kipy.geometry": mock_geometry,
            "kipy.proto": MagicMock(),
            "kipy.proto.board": MagicMock(),
            "kipy.proto.board.board_types_pb2": MagicMock(),
        }):
            from ipc_board_writer import KiCadIpcBoardWriter
            writer = KiCadIpcBoardWriter(board=mock_board)

            payload = {
                "layers": [{"index": 0, "name": "F.Cu"}],
                "traces": [
                    {
                        "netName": "UnknownNet",
                        "width": 0.25,
                        "layerIndex": 0,
                        "points": [{"x": 10.0, "y": 20.0}, {"x": 15.0, "y": 20.0}],
                    }
                ],
            }

            with self.assertRaises(ValueError):
                writer.write_routed_board(payload)

            self.assertEqual(len(mock_board.commits_dropped), 1)
            self.assertEqual(len(mock_board.commits_pushed), 0)

    def _writer_with_footprint(self, footprint):
        mock_board = MockBoard()
        mock_board.footprints.append(footprint)
        mock_board_types = MagicMock()
        mock_board_types.Track = MockTrack
        mock_board_types.Via = MockVia
        mock_board_types.ViaType = MagicMock()
        mock_geometry = MagicMock()
        mock_geometry.Vector2 = MockProtoVec2
        return mock_board, {
            "kipy": MagicMock(),
            "kipy.board_types": mock_board_types,
            "kipy.geometry": mock_geometry,
            "kipy.proto": MagicMock(),
            "kipy.proto.board": MagicMock(),
            "kipy.proto.board.board_types_pb2": MagicMock(),
        }

    def _routed_payload(self, component):
        return {
            "layers": [{"index": 0, "name": "F.Cu"}, {"index": 1, "name": "B.Cu"}],
            "components": [component],
            "traces": [
                {
                    "netName": "+3V3",
                    "width": 0.25,
                    "layerIndex": 0,
                    "points": [{"x": 10.0, "y": 20.0}, {"x": 15.0, "y": 20.0}],
                }
            ],
            "vias": [],
        }

    def test_moved_component_is_written_with_traces(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_1", "C1", "100n", (15000000, 16000000), layer=0)
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 14.5},
                "rotation": 0.0,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            result = writer.write_routed_board(payload, original_components=original)
        self.assertEqual(result["moved_components"], 1)
        self.assertEqual(fp.position.y, 14500000)
        self.assertEqual(len(mock_board.tracks), 1)
        self.assertEqual(len(mock_board.commits_pushed), 1)

    def test_locked_component_is_not_moved(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_2", "J2", "PAD", (26000000, 10000000), layer=0)
        fp.locked = True
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "J2",
                "position": {"x": 26.0, "y": 10.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": True,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "J2",
                "position": {"x": 26.0, "y": 9.0},
                "rotation": 0.0,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            with self.assertRaises(ValueError) as raised:
                writer.write_routed_board(payload, original_components=original)
        self.assertIn("locked", str(raised.exception))
        self.assertEqual(fp.position.y, 10000000)
        self.assertEqual(len(mock_board.tracks), 0)
        self.assertEqual(len(mock_board.commits_pushed), 0)

    def test_rotated_component_is_written(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_3", "C1", "100n", (15000000, 16000000), layer=0)
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 90.0,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            writer.write_routed_board(payload, original_components=original)
        self.assertEqual(fp.orientation.value_degrees, 90.0)
        self.assertEqual(len(mock_board.tracks), 1)

    def test_free_rotation_is_snapped_to_a_ninety_degree_step(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_3", "C1", "100n", (15000000, 16000000), layer=0)
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 16.0, "y": 16.0},
                "rotation": 18.3,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            writer.write_routed_board(payload, original_components=original)
        self.assertEqual(fp.orientation.value_degrees, 0.0)

    def test_kipy_angle_copy_is_written_back_through_the_setter(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        class CopyingAngle:
            def __init__(self, degrees: float):
                self.degrees = float(degrees)

            @classmethod
            def from_degrees(cls, degrees: float):
                return cls(degrees)

        class CopyingFootprint(MockFootprint):
            def __init__(self):
                super().__init__("fp_copy", "C1", "100n", (15000000, 16000000), layer=0)
                self._orientation = CopyingAngle(0.0)

            @property
            def orientation(self):
                return CopyingAngle(self._orientation.degrees)

            @orientation.setter
            def orientation(self, value):
                self._orientation = CopyingAngle(value.degrees)

        fp = CopyingFootprint()
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 17.0, "y": 16.0},
                "rotation": 90.0,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            writer.write_routed_board(payload, original_components=original)
        self.assertEqual(fp._orientation.degrees, 90.0)
        self.assertEqual(fp.position.x, 17000000)

    def test_unreadable_rotation_is_not_written_as_zero(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_bad", "C1", "100n", (15000000, 16000000), layer=0)
        fp.orientation = object()
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 16.0, "y": 16.0},
                "rotation": 90.0,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            with self.assertRaises((RuntimeError, ValueError)):
                writer.write_routed_board(payload, original_components=original)
        self.assertEqual(fp.position.x, 15000000)

    def test_back_side_component_is_written(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_4", "C1", "100n", (15000000, 16000000), layer=0)
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "B.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            writer.write_routed_board(payload, original_components=original)
        self.assertEqual(fp.layer, 31)
        self.assertEqual(len(mock_board.tracks), 1)

    def test_user_moved_component_meantime_writes_nothing(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_5", "C1", "100n", (16000000, 16000000), layer=0)
        mock_board, modules = self._writer_with_footprint(fp)
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 14.5},
                "rotation": 0.0,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            with self.assertRaises(ValueError) as raised:
                writer.write_routed_board(payload, original_components=original)
        self.assertIn("no longer where it was", str(raised.exception))
        self.assertEqual(fp.position.x, 16000000)
        self.assertEqual(len(mock_board.tracks), 0)
        self.assertEqual(len(mock_board.commits_pushed), 0)

    def test_failed_component_write_writes_no_traces(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        fp = MockFootprint("fp_6", "C1", "100n", (15000000, 16000000), layer=0)
        mock_board, modules = self._writer_with_footprint(fp)
        mock_board.fail_update = True
        original = [
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 16.0},
                "rotation": 0.0,
                "layer": "F.Cu",
                "locked": False,
            }
        ]
        payload = self._routed_payload(
            {
                "reference": "C1",
                "position": {"x": 15.0, "y": 14.5},
                "rotation": 0.0,
                "layer": "F.Cu",
            }
        )
        with patch.dict(sys.modules, modules):
            writer = KiCadIpcBoardWriter(board=mock_board)
            with self.assertRaises(RuntimeError):
                writer.write_routed_board(payload, original_components=original)
        self.assertEqual(len(mock_board.tracks), 0)
        self.assertEqual(len(mock_board.commits_pushed), 0)
        self.assertEqual(len(mock_board.commits_dropped), 1)


class TestPureIpcEntryAndPreview(unittest.TestCase):
    """Tests pure-IPC entry path resolution and preview/discard tracking."""

    def test_entry_resolves_shared_web_ui_and_bridge_paths(self):
        plugins_dir = kicad_root / "plugins"
        if str(plugins_dir) not in sys.path:
            sys.path.insert(0, str(plugins_dir))
        import entry

        resolved_plugins, web_ui_dir = entry._resolve_paths(plugins_dir)
        self.assertEqual(resolved_plugins, plugins_dir)
        self.assertTrue((web_ui_dir / "index.html").is_file())

    def test_writer_apply_preview_and_discard_preview(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        mock_board = MockBoard()
        mock_board_types = MagicMock()
        mock_board_types.Track = MockTrack
        mock_board_types.Via = MockVia
        mock_board_types.ViaType = MagicMock()
        mock_geometry = MagicMock()
        mock_geometry.Vector2 = MockProtoVec2

        payload = {
            "layers": [{"index": 0, "name": "F.Cu"}],
            "traces": [
                {
                    "netName": "GND",
                    "layerIndex": 0,
                    "width": 0.25,
                    "points": [{"x": 0.0, "y": 0.0}, {"x": 5.0, "y": 0.0}],
                }
            ],
            "vias": [],
        }

        with patch.dict(
            sys.modules,
            {
                "kipy": MagicMock(),
                "kipy.board_types": mock_board_types,
                "kipy.geometry": mock_geometry,
                "kipy.proto": MagicMock(),
                "kipy.proto.board": MagicMock(),
                "kipy.proto.board.board_types_pb2": MagicMock(),
            },
        ):
            writer = KiCadIpcBoardWriter(board=mock_board)
            initial_tracks = len(mock_board.tracks)
            writer.apply_preview(payload)
            self.assertEqual(len(mock_board.tracks), initial_tracks + 1)
            removed = writer.discard_preview()
            self.assertEqual(removed, 1)
            self.assertEqual(len(mock_board.tracks), initial_tracks)

    def test_write_routed_board_scoped_net_names_skips_unscoped_copper(self):
        from ipc_board_writer import KiCadIpcBoardWriter

        mock_board = MockBoard()
        net_gnd = MockNet("GND", 1)
        net_3v3 = MockNet("+3V3", 2)
        mock_board.nets = [net_gnd, net_3v3]

        existing_gnd = MockTrack()
        existing_gnd.net = net_gnd
        existing_3v3 = MockTrack()
        existing_3v3.net = net_3v3
        mock_board.tracks = [existing_gnd, existing_3v3]

        existing_via_3v3 = MockVia()
        existing_via_3v3.net = net_3v3
        mock_board.vias = [existing_via_3v3]

        mock_board_types = MagicMock()
        mock_board_types.Track = MockTrack
        mock_board_types.Via = MockVia
        mock_board_types.ViaType = MagicMock()
        mock_geometry = MagicMock()
        mock_geometry.Vector2 = MockProtoVec2

        payload = {
            "layers": [{"index": 0, "name": "F.Cu"}, {"index": 1, "name": "B.Cu"}],
            "traces": [
                {
                    "netName": "GND",
                    "layerIndex": 0,
                    "width": 0.25,
                    "points": [{"x": 0.0, "y": 0.0}, {"x": 5.0, "y": 0.0}],
                },
                {
                    "netName": "+3V3",
                    "layerIndex": 0,
                    "width": 0.25,
                    "points": [{"x": 1.0, "y": 1.0}, {"x": 6.0, "y": 1.0}],
                },
            ],
            "vias": [
                {
                    "netName": "GND",
                    "position": {"x": 5.0, "y": 0.0},
                    "diameter": 0.6,
                    "drill": 0.3,
                },
                {
                    "netName": "+3V3",
                    "position": {"x": 6.0, "y": 1.0},
                    "diameter": 0.6,
                    "drill": 0.3,
                },
            ],
        }

        with patch.dict(
            sys.modules,
            {
                "kipy": MagicMock(),
                "kipy.board_types": mock_board_types,
                "kipy.geometry": mock_geometry,
                "kipy.proto": MagicMock(),
                "kipy.proto.board": MagicMock(),
                "kipy.proto.board.board_types_pb2": MagicMock(),
            },
        ):
            writer = KiCadIpcBoardWriter(board=mock_board)
            summary = writer.write_routed_board(
                payload,
                replace_unfixed=True,
                scoped_net_names={"GND"},
            )
            self.assertEqual(summary["removed_tracks"], 1)
            self.assertEqual(summary["removed_vias"], 0)
            self.assertEqual(summary["created_tracks"], 1)
            self.assertEqual(summary["created_vias"], 1)
            self.assertEqual(len(mock_board.tracks), 2)
            self.assertEqual(len(mock_board.vias), 2)
            self.assertIn(existing_3v3, mock_board.tracks)
            self.assertNotIn(existing_gnd, mock_board.tracks)


if __name__ == "__main__":
    unittest.main()
