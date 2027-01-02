"""
footprint_pose.py — Lossless footprint moves for the KiCad IPC writer
----------------------------------------------------------------------
kipy's ``FootprintInstance.orientation`` setter rebuilds the item list of a
footprint and leaves out 3D models and other item types. This module moves
and turns a footprint directly in its protobuf message, keeps every item,
and compares the result with the original so that only the pose changes.
"""

from __future__ import annotations

import math
from typing import Any, Callable, List, Optional, Tuple

# Rounding of rotated integer coordinates, in nanometres.
_TOLERANCE_NM = 50
_TOLERANCE_DEG = 0.01

_FIELDS = ("reference_field", "value_field", "datasheet_field", "description_field")

# Fields that describe the pose of a footprint or of one of its children.
_POSE_POINTS = {
    ("FootprintInstance", "position"),
    ("Pad", "position"),
    ("Text", "position"),
}
_POSE_ANGLES = {
    ("FootprintInstance", "orientation"),
    ("PadStack", "angle"),
    ("TextAttributes", "angle"),
}
# Children whose contents are stored in board coordinates.
_BOARD_SPACE = {
    "FootprintInstance",
    "Footprint",
    "Field",
    "BoardText",
    "Text",
    "TextAttributes",
    "Pad",
    "PadStack",
    "BoardGraphicShape",
    "GraphicShape",
    "GraphicSegmentAttributes",
    "GraphicRectangleAttributes",
    "GraphicArcAttributes",
    "GraphicCircleAttributes",
    "GraphicBezierAttributes",
    "PolySet",
    "PolygonWithHoles",
    "PolyLine",
    "PolyLineNode",
    "ArcStartMidEnd",
}
# Children stored in footprint coordinates, which a move leaves untouched.
_LOCAL_SPACE = {"Footprint3DModel", "Group"}


class PoseError(ValueError):
    """A footprint cannot be moved without changing something else."""


def is_protobuf_footprint(fp: Any) -> bool:
    proto = getattr(fp, "__dict__", {}).get("_proto")
    descriptor = getattr(proto, "DESCRIPTOR", None)
    return getattr(descriptor, "name", None) == "FootprintInstance"


def _repeated(field: Any) -> bool:
    flag = getattr(field, "is_repeated", None)
    if flag is None:
        flag = field.label == field.LABEL_REPEATED
    return bool(flag)


def _copy(message: Any) -> Any:
    clone = type(message)()
    clone.CopyFrom(message)
    return clone


def _unpack(item: Any) -> Any:
    from kipy.util.proto import unpack_any

    return unpack_any(item)


def _angle_delta(left: float, right: float) -> float:
    return (left - right + 180.0) % 360.0 - 180.0


def _kicad_angle(degrees: float) -> float:
    """Normalizes to KiCad's (-180, 180] range."""
    value = degrees % 360.0
    return value - 360.0 if value > 180.0 else value


def _transformer(before: Any, x: int, y: int, rotation: float):
    ox, oy = before.position.x_nm, before.position.y_nm
    delta = _angle_delta(rotation, before.orientation.value_degrees)
    quarter = round(delta / 90.0)
    if abs(delta - quarter * 90.0) < 1e-6:
        delta = quarter * 90.0
        cos_a, sin_a = [(1, 0), (0, 1), (-1, 0), (0, -1)][quarter % 4]
    else:
        cos_a, sin_a = math.cos(math.radians(delta)), math.sin(math.radians(delta))

    def move(px: int, py: int) -> Tuple[int, int]:
        dx, dy = px - ox, py - oy
        return (
            x + int(round(dx * cos_a + dy * sin_a)),
            y + int(round(dy * cos_a - dx * sin_a)),
        )

    return move, delta


def _walk(message: Any, visit: Callable[[Any, Any], bool]) -> None:
    for field in message.DESCRIPTOR.fields:
        if field.message_type is None:
            continue
        if visit(message, field):
            continue
        if field.message_type.name not in _BOARD_SPACE:
            continue
        value = getattr(message, field.name)
        if _repeated(field):
            for child in value:
                _walk(child, visit)
        elif message.HasField(field.name):
            _walk(value, visit)


def _is_pose_point(message: Any, field: Any) -> bool:
    name = message.DESCRIPTOR.name
    if (name, field.name) in _POSE_POINTS:
        return True
    return field.message_type.name == "Vector2" and (
        name.startswith("Graphic") or name in ("PolyLineNode", "ArcStartMidEnd")
    )


def _is_pose_angle(message: Any, field: Any) -> bool:
    return (message.DESCRIPTOR.name, field.name) in _POSE_ANGLES


def _check_supported(child: Any) -> None:
    name = child.DESCRIPTOR.name
    if name not in _BOARD_SPACE and name not in _LOCAL_SPACE:
        raise PoseError(f"it contains a {name} item, which cannot be moved safely")


def _transform(message: Any, move, delta: float) -> None:
    name = message.DESCRIPTOR.name
    if name == "GraphicShape" and message.WhichOneof("geometry") == "rectangle":
        rect = message.rectangle
        ax, ay = move(rect.top_left.x_nm, rect.top_left.y_nm)
        bx, by = move(rect.bottom_right.x_nm, rect.bottom_right.y_nm)
        if abs(delta / 90.0 - round(delta / 90.0)) > 1e-6:
            corners = [
                (rect.top_left.x_nm, rect.top_left.y_nm),
                (rect.bottom_right.x_nm, rect.top_left.y_nm),
                (rect.bottom_right.x_nm, rect.bottom_right.y_nm),
                (rect.top_left.x_nm, rect.bottom_right.y_nm),
            ]
            message.ClearField("rectangle")
            outline = message.polygon.polygons.add().outline
            outline.closed = True
            for cx, cy in corners:
                node = outline.nodes.add()
                node.point.x_nm, node.point.y_nm = move(cx, cy)
        else:
            rect.top_left.x_nm, rect.top_left.y_nm = min(ax, bx), min(ay, by)
            rect.bottom_right.x_nm, rect.bottom_right.y_nm = max(ax, bx), max(ay, by)
        return
    for field in message.DESCRIPTOR.fields:
        if field.message_type is None:
            continue
        if _is_pose_point(message, field):
            point = getattr(message, field.name)
            if name in ("PolyLineNode",) and not message.HasField(field.name):
                continue
            point.x_nm, point.y_nm = move(point.x_nm, point.y_nm)
        elif _is_pose_angle(message, field):
            angle = getattr(message, field.name)
            angle.value_degrees = _kicad_angle(angle.value_degrees + delta)
        elif field.message_type.name in _BOARD_SPACE:
            value = getattr(message, field.name)
            if _repeated(field):
                for child in value:
                    _transform(child, move, delta)
            elif message.HasField(field.name):
                _transform(value, move, delta)


def moved_proto(before: Any, x: int, y: int, rotation: float) -> Any:
    """Returns a copy of a FootprintInstance message in the new pose."""
    move, delta = _transformer(before, x, y, rotation)
    after = _copy(before)
    _transform(after, move, delta)
    after.position.x_nm, after.position.y_nm = x, y
    after.orientation.value_degrees = _kicad_angle(rotation)
    for item in after.definition.items:
        child = _unpack(item)
        _check_supported(child)
        if child.DESCRIPTOR.name in _LOCAL_SPACE:
            continue
        _transform(child, move, delta)
        item.value = child.SerializeToString()
    return after


def _points(message: Any, out: List[Tuple[int, int]]) -> List[Tuple[int, int]]:
    def visit(parent, field):
        if _is_pose_point(parent, field):
            if parent.HasField(field.name) or parent.DESCRIPTOR.name != "PolyLineNode":
                point = getattr(parent, field.name)
                out.append((point.x_nm, point.y_nm))
            return True
        return False

    _walk(message, visit)
    return out


def _angles(message: Any, out: List[Tuple[float, bool]]) -> List[Tuple[float, bool]]:
    def visit(parent, field):
        if _is_pose_angle(parent, field):
            upright = bool(getattr(parent, "keep_upright", False))
            out.append((getattr(parent, field.name).value_degrees, upright))
            return True
        return False

    _walk(message, visit)
    return out


def _strip_pose(message: Any) -> Any:
    clone = _copy(message)

    def visit(parent, field):
        if _is_pose_point(parent, field) or _is_pose_angle(parent, field):
            parent.ClearField(field.name)
            return True
        return False

    _walk(clone, visit)
    if clone.DESCRIPTOR.name == "BoardGraphicShape":
        clone.shape.ClearField("geometry")
    return clone


def _bbox(points: List[Tuple[int, int]]) -> Tuple[int, int, int, int]:
    xs = [p[0] for p in points]
    ys = [p[1] for p in points]
    return min(xs), min(ys), max(xs), max(ys)


def _diff_path(left: Any, right: Any, path: str) -> str:
    for field in left.DESCRIPTOR.fields:
        a, b = getattr(left, field.name), getattr(right, field.name)
        here = f"{path}.{field.name}"
        if a == b:
            continue
        if field.message_type is not None and not _repeated(field):
            return _diff_path(a, b, here)
        return here
    return path


def _compare(before: Any, after: Any, move, delta: float, path: str) -> Optional[str]:
    left, right = _strip_pose(before), _strip_pose(after)
    if left != right:
        return f"{_diff_path(left, right, path)} changed"
    expected = [move(px, py) for px, py in _points(before, [])]
    actual = _points(after, [])
    if before.DESCRIPTOR.name == "BoardGraphicShape" and expected and actual:
        kind = before.shape.WhichOneof("geometry")
        if kind == "circle":
            ra = math.dist(expected[0], expected[1])
            rb = math.dist(actual[0], actual[1])
            if abs(ra - rb) > _TOLERANCE_NM:
                return f"{path} radius changed"
            expected, actual = expected[:1], actual[:1]
        elif kind in ("rectangle", "polygon"):
            # KiCad may reorder corners or swap a rectangle for a polygon.
            expected, actual = [tuple(_bbox(expected))], [tuple(_bbox(actual))]
    if len(expected) != len(actual):
        return f"{path} geometry changed"
    for want, got in zip(expected, actual):
        if any(abs(w - g) > _TOLERANCE_NM for w, g in zip(want, got)):
            return f"{path} position changed by more than the move"
    for (a, upright), (b, _) in zip(_angles(before, []), _angles(after, [])):
        error = abs(_angle_delta(b, a + delta))
        if upright:
            error = min(error, abs(180.0 - error))
        if error > _TOLERANCE_DEG:
            return f"{path} angle changed by more than the turn"
    return None


def _item_key(child: Any, index: int) -> str:
    ident = getattr(child, "id", None)
    if child.DESCRIPTOR.name == "Field":
        ident = child.text.id
    value = getattr(ident, "value", "")
    return f"{child.DESCRIPTOR.name}:{value or index}"


def _items(proto: Any) -> dict:
    result = {}
    for index, item in enumerate(proto.definition.items):
        child = _unpack(item)
        key = _item_key(child, index)
        if child.DESCRIPTOR.name == "Footprint3DModel":
            key = f"Footprint3DModel:{sum(k.startswith('Footprint3DModel') for k in result)}"
        result[key] = child
    return result


def pose_only_difference(
    before: Any, after: Any, x: int, y: int, rotation: float
) -> Optional[str]:
    """Returns None when only the pose differs, otherwise the reason."""
    if (
        abs(after.position.x_nm - x) > _TOLERANCE_NM
        or abs(after.position.y_nm - y) > _TOLERANCE_NM
        or abs(_angle_delta(after.orientation.value_degrees, rotation)) > _TOLERANCE_DEG
    ):
        return "KiCad did not apply the requested position and rotation"
    move, delta = _transformer(before, x, y, rotation)
    old_items, new_items = _items(before), _items(after)
    if set(old_items) != set(new_items):
        missing = sorted(set(old_items) ^ set(new_items))
        return f"{len(missing)} item(s) were added or lost ({missing[0]})"
    left, right = _copy(before), _copy(after)
    del left.definition.items[:]
    del right.definition.items[:]
    problem = _compare(left, right, move, delta, "footprint")
    if problem:
        return problem
    for key, child in old_items.items():
        other = new_items[key]
        if child.DESCRIPTOR.name in _LOCAL_SPACE:
            if child != other:
                return f"{_diff_path(child, other, key)} changed"
            continue
        problem = _compare(child, other, move, delta, key)
        if problem:
            return problem
    return None


def apply_pose(board: Any, fp: Any, x: int, y: int, rotation: float) -> None:
    """Moves a live footprint and verifies the result inside the open commit."""
    before = _copy(fp.proto)
    after = moved_proto(before, x, y, rotation)
    problem = pose_only_difference(before, after, x, y, rotation)
    if problem:
        raise PoseError(problem)
    updated = board.update_items(type(fp)(proto=after))
    if not updated:
        raise PoseError("KiCad did not apply the new position")
    result = updated[0] if isinstance(updated, list) else updated
    problem = pose_only_difference(before, result.proto, x, y, rotation)
    if problem:
        raise PoseError(problem)
