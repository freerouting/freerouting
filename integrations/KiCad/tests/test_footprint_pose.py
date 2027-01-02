"""Lossless footprint moves. Needs kipy and is skipped without it."""

import sys
import unittest
from pathlib import Path

sys.path.insert(
    0, str(Path(__file__).resolve().parent.parent / "kicad-freerouting" / "plugins" / "ipc_bridge")
)
import footprint_pose  # noqa: E402

try:
    from kipy.board_types import FootprintInstance
    from kipy.proto.board import board_types_pb2 as types
    from kipy.util.proto import unpack_any
except ImportError:
    types = None


def _footprint():
    fp = types.FootprintInstance()
    fp.position.x_nm, fp.position.y_nm = 10_000_000, 10_000_000
    fp.reference_field.name = "Reference"
    fp.reference_field.text.text.text = "R1"
    fp.reference_field.text.text.position.x_nm = 10_000_000
    fp.reference_field.text.text.position.y_nm = 9_000_000
    pad = types.Pad()
    pad.id.value = "pad"
    pad.number = "1"
    pad.position.x_nm, pad.position.y_nm = 11_000_000, 10_000_000
    pad.pad_stack.angle.value_degrees = 0
    text = types.BoardText()
    text.id.value = "text"
    text.text.text = "label"
    text.text.position.x_nm, text.text.position.y_nm = 10_000_000, 11_000_000
    model = types.Footprint3DModel(filename="r.step", visible=True)
    for child in (pad, text, model):
        fp.definition.items.add().Pack(child)
    return fp


class _Board:
    def __init__(self, tamper=None):
        self.tamper = tamper

    def update_items(self, fp):
        proto = types.FootprintInstance()
        proto.CopyFrom(fp.proto)
        if self.tamper:
            self.tamper(proto)
        return [FootprintInstance(proto=proto)]


@unittest.skipIf(types is None, "kipy is not installed")
class FootprintPoseTest(unittest.TestCase):
    def test_move_and_turn_keep_every_item(self):
        before = _footprint()
        after = footprint_pose.moved_proto(before, 20_000_000, 5_000_000, 90.0)
        self.assertIsNone(
            footprint_pose.pose_only_difference(before, after, 20_000_000, 5_000_000, 90.0)
        )
        pad, text, model = (unpack_any(i) for i in after.definition.items)
        self.assertEqual((pad.position.x_nm, pad.position.y_nm), (20_000_000, 4_000_000))
        self.assertEqual(pad.pad_stack.angle.value_degrees, 90.0)
        self.assertEqual(text.text.text, "label")
        self.assertEqual(model.filename, "r.step")
        fp = FootprintInstance(proto=before)
        self.assertTrue(footprint_pose.is_protobuf_footprint(fp))
        footprint_pose.apply_pose(_Board(), fp, 0, 0, 270.0)

    def test_lost_model_or_changed_field_is_refused(self):
        def lose(proto):
            del proto.definition.items[2]

        def rename(proto):
            proto.reference_field.text.text.text = "R2"

        for tamper, reason in ((lose, "Footprint3DModel"), (rename, "reference_field")):
            with self.assertRaisesRegex(footprint_pose.PoseError, reason):
                footprint_pose.apply_pose(
                    _Board(tamper), FootprintInstance(proto=_footprint()), 0, 0, 90.0
                )

    def test_unknown_child_is_refused(self):
        before = _footprint()
        before.definition.items.add().Pack(types.Zone())
        with self.assertRaisesRegex(footprint_pose.PoseError, "Zone"):
            footprint_pose.moved_proto(before, 0, 0, 90.0)


if __name__ == "__main__":
    unittest.main()
