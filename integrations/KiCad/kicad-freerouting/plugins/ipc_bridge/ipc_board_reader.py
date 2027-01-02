"""
ipc_board_reader.py — KiCad Protobuf IPC Board Reader for Freerouting
----------------------------------------------------------------------
Connects to a running KiCad instance or headless `kicad-cli api-server`
via KiCad's official Protocol Buffers IPC API (kipy / NNG transport)
and serializes the PCB into the KiCadBoardJson format used by Freerouting.
"""

from __future__ import annotations

import json
import logging
import math
import os
import re
import sys
import threading
from pathlib import Path
from typing import Any, Dict, List, Optional

# Ensure both ipc_bridge and its parent (plugins) are in sys.path
_bridge_dir = Path(__file__).resolve().parent
_plugins_dir = _bridge_dir.parent
for _p in (_plugins_dir, _bridge_dir):
    if str(_p) not in sys.path:
        sys.path.insert(0, str(_p))

logger = logging.getLogger("freerouting.ipc")

_OUTLINE_EPS_MM = 0.1
_ARC_STEP_MM = 0.25


def _call_or_value(owner: Any, name: str, default: Any = False) -> Any:
    """Reads a kipy member that is a method in some versions and a property in others."""
    value = getattr(owner, name, default)
    return value() if callable(value) else value


def _saved_poses(text: str) -> Dict[str, tuple]:
    """Footprint positions and angles in .kicad_pcb text, keyed by reference."""
    poses: Dict[str, tuple] = {}
    for block in re.split(r"\n\s?\s?\((?:footprint|module) ", text)[1:]:
        ref = re.search(r'\((?:property "Reference"|fp_text reference) "?([^"\s)]+)', block)
        at = re.search(r"\(at ([-\d.]+) ([-\d.]+)(?: ([-\d.]+))?\)", block)
        if ref and at:
            poses[ref.group(1)] = (
                float(at.group(1)),
                float(at.group(2)),
                float(at.group(3) or 0.0),
            )
    return poses


def _is_technical_only(layers: List[str]) -> bool:
    """Whether a pad lies only on solder paste or solder mask layers."""
    return bool(layers) and all(str(layer).endswith((".Paste", ".Mask")) for layer in layers)


def _custom_pad_bounds(layer: Any, half_x: float, half_y: float):
    """Extent of a custom pad in its own frame, in millimetres, or None for other pads."""
    if getattr(layer, "shape", None) != 7:
        return None
    xs, ys = [-half_x, half_x], [-half_y, half_y]
    try:
        for shape in layer.custom_shapes:
            stroke = getattr(getattr(getattr(shape, "attributes", None), "stroke", None), "width", 0)
            grow = (stroke or 0) / 2e6
            kind = type(shape).__name__
            if kind == "BoardCircle":
                c = _nm_xy(shape.center)
                r = float(shape.radius()) / 1e6
                points = [{"x": c["x"] - r, "y": c["y"] - r}, {"x": c["x"] + r, "y": c["y"] + r}]
            elif kind == "BoardSegment":
                points = [_nm_xy(shape.start), _nm_xy(shape.end)]
            elif kind == "BoardArc":
                points = _tessellate_arc(_nm_xy(shape.start), _nm_xy(shape.mid), _nm_xy(shape.end))
            elif kind == "BoardRectangle":
                points = [_nm_xy(shape.top_left), _nm_xy(shape.bottom_right)]
            else:
                points = [p for contour in _polygon_contours(shape) for p in contour]
            for p in points:
                xs += [p["x"] - grow, p["x"] + grow]
                ys += [p["y"] - grow, p["y"] + grow]
    except (AttributeError, TypeError, ValueError) as exc:
        logger.warning(f"Could not read a custom pad shape: {exc}")
        return None
    return [min(xs), min(ys), max(xs), max(ys)]


def _nm_xy(point: Any) -> Dict[str, float]:
    return {"x": round(point.x / 1e6, 6), "y": round(point.y / 1e6, 6)}


def _same_point(a: Dict[str, float], b: Dict[str, float], eps: float = _OUTLINE_EPS_MM) -> bool:
    return (a["x"] - b["x"]) ** 2 + (a["y"] - b["y"]) ** 2 <= eps * eps


def _point_key(point: Dict[str, float], eps: float = _OUTLINE_EPS_MM) -> tuple[int, int]:
    return (round(point["x"] / eps), round(point["y"] / eps))


def _drop_closing_point(points: List[Dict[str, float]]) -> List[Dict[str, float]]:
    if len(points) >= 2 and _same_point(points[0], points[-1]):
        return points[:-1]
    return points


def _contour_area(points: List[Dict[str, float]]) -> float:
    ring = _drop_closing_point(points)
    if len(ring) < 3:
        return 0.0
    area = 0.0
    for i, current in enumerate(ring):
        nxt = ring[(i + 1) % len(ring)]
        area += current["x"] * nxt["y"] - nxt["x"] * current["y"]
    return abs(area) * 0.5


def _point_in_contour(point: Dict[str, float], contour: List[Dict[str, float]]) -> bool:
    ring = _drop_closing_point(contour)
    inside = False
    j = len(ring) - 1
    for i, current in enumerate(ring):
        prev = ring[j]
        intersects = (current["y"] > point["y"]) != (prev["y"] > point["y"])
        if intersects:
            denom = prev["y"] - current["y"]
            x_at_y = (prev["x"] - current["x"]) * (point["y"] - current["y"]) / (
                denom if denom != 0.0 else 1e-18
            ) + current["x"]
            if point["x"] < x_at_y:
                inside = not inside
        j = i
    return inside


def _circle_from_three_points(
    ax: float, ay: float, bx: float, by: float, cx: float, cy: float
) -> Optional[tuple[float, float, float]]:
    determinant = 2.0 * (ax * (by - cy) + bx * (cy - ay) + cx * (ay - by))
    if abs(determinant) < 1e-12:
        return None
    ux = (
        (ax * ax + ay * ay) * (by - cy)
        + (bx * bx + by * by) * (cy - ay)
        + (cx * cx + cy * cy) * (ay - by)
    ) / determinant
    uy = (
        (ax * ax + ay * ay) * (cx - bx)
        + (bx * bx + by * by) * (ax - cx)
        + (cx * cx + cy * cy) * (bx - ax)
    ) / determinant
    return ux, uy, math.hypot(ax - ux, ay - uy)


def _tessellate_arc(
    start: Dict[str, float], mid: Dict[str, float], end: Dict[str, float]
) -> List[Dict[str, float]]:
    circle = _circle_from_three_points(
        start["x"], start["y"], mid["x"], mid["y"], end["x"], end["y"]
    )
    if circle is None:
        return [start, end]
    ux, uy, radius = circle
    if radius <= 0.0:
        return [start, end]
    start_angle = math.atan2(start["y"] - uy, start["x"] - ux)
    mid_angle = math.atan2(mid["y"] - uy, mid["x"] - ux)
    end_angle = math.atan2(end["y"] - uy, end["x"] - ux)
    ccw_span = (end_angle - start_angle) % (2.0 * math.pi)
    mid_ccw = (mid_angle - start_angle) % (2.0 * math.pi)
    if mid_ccw <= ccw_span + 1e-9:
        span = ccw_span
        direction = 1.0
    else:
        span = (start_angle - end_angle) % (2.0 * math.pi)
        direction = -1.0
    steps = max(2, int(math.ceil((span * radius) / _ARC_STEP_MM)))
    points: List[Dict[str, float]] = []
    for i in range(steps + 1):
        angle = start_angle + direction * span * i / steps
        points.append(
            {
                "x": round(ux + radius * math.cos(angle), 6),
                "y": round(uy + radius * math.sin(angle), 6),
            }
        )
    points[0] = start
    points[-1] = end
    return points


def _tessellate_circle(center: Dict[str, float], radius_mm: float) -> List[Dict[str, float]]:
    if radius_mm <= 0.0:
        return []
    steps = max(12, int(math.ceil((2.0 * math.pi * radius_mm) / _ARC_STEP_MM)))
    points: List[Dict[str, float]] = []
    for i in range(steps):
        angle = 2.0 * math.pi * i / steps
        points.append(
            {
                "x": round(center["x"] + radius_mm * math.cos(angle), 6),
                "y": round(center["y"] + radius_mm * math.sin(angle), 6),
            }
        )
    return points


def _polyline_node_point(node: Any) -> Optional[Dict[str, float]]:
    if hasattr(node, "has_point") and node.has_point and hasattr(node, "point"):
        return _nm_xy(node.point)
    if hasattr(node, "x") and hasattr(node, "y"):
        return _nm_xy(node)
    if hasattr(node, "point"):
        return _nm_xy(node.point)
    return None


def _polygon_contours(shape: Any) -> List[List[Dict[str, float]]]:
    contours: List[List[Dict[str, float]]] = []
    polygons = getattr(shape, "polygons", None)
    if polygons:
        for polygon in polygons:
            outline = getattr(polygon, "outline", polygon)
            nodes = getattr(outline, "nodes", outline)
            points: List[Dict[str, float]] = []
            try:
                iterator = list(nodes)
            except TypeError:
                iterator = []
            for node in iterator:
                if getattr(node, "has_arc", False) and hasattr(node, "arc"):
                    arc = node.arc
                    points.extend(_tessellate_arc(_nm_xy(arc.start), _nm_xy(arc.mid), _nm_xy(arc.end)))
                else:
                    point = _polyline_node_point(node)
                    if point is not None:
                        points.append(point)
            points = _drop_closing_point(points)
            if len(points) >= 3:
                contours.append(points)
            for hole in getattr(polygon, "holes", []) or []:
                hole_nodes = getattr(hole, "nodes", hole)
                hole_points: List[Dict[str, float]] = []
                try:
                    hole_iter = list(hole_nodes)
                except TypeError:
                    hole_iter = []
                for node in hole_iter:
                    point = _polyline_node_point(node)
                    if point is not None:
                        hole_points.append(point)
                hole_points = _drop_closing_point(hole_points)
                if len(hole_points) >= 3:
                    contours.append(hole_points)
        return contours
    polygon = getattr(shape, "polygon", None)
    if polygon is None:
        return contours
    points = []
    for node in polygon:
        point = _polyline_node_point(node)
        if point is not None:
            points.append(point)
    points = _drop_closing_point(points)
    if len(points) >= 3:
        contours.append(points)
    return contours


def _snap_open_polyline_endpoints(
    polylines: List[List[Dict[str, float]]],
) -> List[List[Dict[str, float]]]:
    representatives: List[Dict[str, float]] = []

    def canonical(point: Dict[str, float]) -> Dict[str, float]:
        for representative in representatives:
            if _same_point(point, representative):
                return representative
        snapped = {"x": point["x"], "y": point["y"]}
        representatives.append(snapped)
        return snapped

    snapped_polylines: List[List[Dict[str, float]]] = []
    for polyline in polylines:
        if len(polyline) < 2:
            continue
        snapped = list(polyline)
        snapped[0] = canonical(polyline[0])
        snapped[-1] = canonical(polyline[-1])
        snapped_polylines.append(snapped)
    return snapped_polylines


def _chain_open_polylines(polylines: List[List[Dict[str, float]]]) -> List[List[Dict[str, float]]]:
    polylines = _snap_open_polyline_endpoints(polylines)
    edges: List[tuple[Dict[str, float], Dict[str, float]]] = []
    for polyline in polylines:
        for i in range(len(polyline) - 1):
            if not _same_point(polyline[i], polyline[i + 1]):
                edges.append((polyline[i], polyline[i + 1]))
    unused = set(range(len(edges)))
    adjacency: Dict[tuple[int, int], List[tuple[int, Dict[str, float]]]] = {}
    for index, (start, end) in enumerate(edges):
        adjacency.setdefault(_point_key(start), []).append((index, end))
        adjacency.setdefault(_point_key(end), []).append((index, start))

    contours: List[List[Dict[str, float]]] = []
    while unused:
        start_index = next(iter(unused))
        unused.remove(start_index)
        first, second = edges[start_index]
        loop = [first, second]
        closed = False
        while True:
            last = loop[-1]
            nxt = None
            for edge_index, candidate in adjacency.get(_point_key(last), []):
                if edge_index in unused:
                    nxt = (edge_index, candidate)
                    break
            if nxt is None:
                break
            unused.remove(nxt[0])
            if _same_point(nxt[1], loop[0]) and len(loop) >= 3:
                closed = True
                break
            loop.append(nxt[1])
        if closed and len(_drop_closing_point(loop)) >= 3:
            contours.append(_drop_closing_point(loop))
    return contours


def _on_segment(point, a, b) -> Optional[float]:
    """Position of a point along segment a-b in 0..1, or None when it is off the segment."""
    dx, dy = b["x"] - a["x"], b["y"] - a["y"]
    length2 = dx * dx + dy * dy
    if length2 <= 0.0:
        return None
    t = ((point["x"] - a["x"]) * dx + (point["y"] - a["y"]) * dy) / length2
    if t < -1e-6 or t > 1.0 + 1e-6:
        return None
    foot = {"x": a["x"] + t * dx, "y": a["y"] + t * dy}
    return t if _same_point(point, foot) else None


def _cut_notch(outer, inner):
    """Cuts a closed contour that shares one edge with the outline out of the outline."""
    outer = _drop_closing_point(outer)
    inner = _drop_closing_point(inner)
    count = len(inner)
    for i, a in enumerate(outer):
        b = outer[(i + 1) % len(outer)]
        for k in range(count):
            p, q = inner[k], inner[(k + 1) % count]
            tp, tq = _on_segment(p, a, b), _on_segment(q, a, b)
            if tp is None or tq is None:
                continue
            # Walk around the notch, leaving out the shared edge.
            if tp < tq:
                walk = [inner[(k - n) % count] for n in range(count)]
            else:
                walk = [inner[(k + 1 + n) % count] for n in range(count)]
            merged = outer[: i + 1] + walk + outer[i + 1 :]
            cleaned = []
            for point in merged:
                if not cleaned or not _same_point(cleaned[-1], point):
                    cleaned.append(point)
            return _drop_closing_point(cleaned)
    return None


def _split_outer_and_holes(
    contours: List[List[Dict[str, float]]],
) -> tuple[List[Dict[str, float]], List[List[Dict[str, float]]]]:
    usable = [contour for contour in contours if _contour_area(contour) > 0.0]
    if not usable:
        return [], []
    usable.sort(key=_contour_area, reverse=True)
    outer = usable[0]
    holes: List[List[Dict[str, float]]] = []
    for contour in usable[1:]:
        cut = _cut_notch(outer, contour)
        if cut is not None:
            outer = cut
            continue
        sample = contour[0]
        if _point_in_contour(sample, outer):
            holes.append(contour)
    return outer, holes




class KiCadIpcBoardReader:
    """Reads PCB data from KiCad via Protocol Buffers IPC (kipy)."""

    def __init__(self, socket_path: Optional[str] = None, timeout_ms: int = 5000):
        """Initializes connection to KiCad IPC API.

        Args:
            socket_path: Optional NNG socket path (e.g. ipc://<path>). If None,
                reads from KICAD_API_SOCKET env var or platform default.
            timeout_ms: Socket timeout in milliseconds.
        """
        import kipy

        self.kicad = kipy.KiCad(socket_path=socket_path, timeout_ms=timeout_ms)
        self._board = None
        self._project = None
        self._kicad_version = None
        self._api_version = None

    @property
    def board(self):
        if self._board is None:
            self._board = self.kicad.get_board()
        return self._board

    @property
    def project(self):
        if self._project is None:
            self._project = self.board.get_project()
        return self._project

    @property
    def kicad_version(self):
        if self._kicad_version is None:
            try:
                self._kicad_version = self.kicad.get_version()
            except Exception:
                self._kicad_version = "Unknown"
        return self._kicad_version

    @property
    def api_version(self):
        if self._api_version is None:
            try:
                self._api_version = self.kicad.get_api_version()
            except Exception:
                self._api_version = "Unknown"
        return self._api_version

    def read_board_data(self) -> Dict[str, Any]:
        """Serializes the board into KiCadBoardJson dictionary format via pure Protobuf IPC."""
        design_name = Path(self.board.name).stem if self.board.name else "Untitled"

        data: Dict[str, Any] = {
            "designName": design_name,
            "hostCad": "KiCad",
            "hostVersion": str(self.kicad_version),
            "unit": "MM",
            "resolution": 1.0,
            "layers": [],
            "netClasses": [],
            "nets": [],
            "clearanceRules": [],
            "components": [],
            "outline": {"corners": [], "holes": [], "clearance": 0.5},
            "traces": [],
            "vias": [],
            "conductionAreas": [],
        }

        layer_id_to_index: Dict[Any, int] = {}
        self._collect_layers(data, layer_id_to_index)
        self._collect_net_classes(data)
        self._collect_nets(data)
        self._collect_outline(data)
        self._collect_components(data, layer_id_to_index)
        self._collect_traces(data, layer_id_to_index)
        self._collect_vias(data, layer_id_to_index)
        self._collect_zones(data, layer_id_to_index)

        # Mark nets that have copper planes/conduction areas
        plane_nets = {
            ca["netName"]
            for ca in data.get("conductionAreas", [])
            if ca.get("netName") and not ca.get("isObstacle")
        }
        for net in data.get("nets", []):
            if net.get("name") in plane_nets:
                net["containsPlane"] = True

        return data

    def get_project_dir(self) -> Optional[Path]:
        """Resolves the KiCad project directory from the IPC project or board path."""
        try:
            proj_path = getattr(self.project, "path", None)
            if proj_path:
                p = Path(str(proj_path))
                if p.is_dir():
                    return p
        except Exception as exc:
            # Fall back to board path lookup if IPC project path is unavailable.
            logger.debug("Could not resolve KiCad project path: %s", exc)
        try:
            board_name = getattr(self.board, "name", None)
            if board_name:
                p = Path(str(board_name))
                if p.parent.is_dir():
                    return p.parent
        except Exception as exc:
            # Project directory is optional; return None if board path cannot be inspected.
            logger.debug("Could not resolve KiCad board parent directory: %s", exc)
        return None

    def read_sidecar_files(self) -> Dict[str, Dict[str, str]]:
        """Reads sibling .kicad_pro, .kicad_dru, and .kicad_pcb files for full rule fidelity."""
        sidecars: Dict[str, Dict[str, str]] = {}
        proj_dir = self.get_project_dir()
        if proj_dir is None:
            return sidecars

        stem = Path(self.board.name).stem if getattr(self.board, "name", None) else None
        if not stem:
            stem = getattr(self.project, "name", None)
        if not stem:
            return sidecars

        mapping = (
            ("kicad_project", ".kicad_pro"),
            ("kicad_design_rules", ".kicad_dru"),
            ("kicad_board", ".kicad_pcb"),
        )
        for key, suffix in mapping:
            candidate = proj_dir / f"{stem}{suffix}"
            if candidate.is_file():
                try:
                    sidecars[key] = {
                        "name": candidate.name,
                        "content_utf8": candidate.read_text(encoding="utf-8"),
                    }
                except Exception as exc:
                    logger.debug(f"Could not read sidecar {candidate}: {exc}")
        live = self._live_board_text()
        if live is not None:
            sidecars["kicad_board"] = {"name": f"{stem}.kicad_pcb", "content_utf8": live}
        elif "kicad_board" in sidecars:
            self._require_saved(sidecars["kicad_board"]["content_utf8"])
        return sidecars

    def _live_board_text(self) -> Optional[str]:
        """The open board in .kicad_pcb format, including unsaved changes."""
        get_as_string = getattr(self.board, "get_as_string", None)
        if not callable(get_as_string):
            return None
        try:
            text = get_as_string()
        except Exception as exc:
            logger.warning(f"Could not read the open board as text: {exc}")
            return None
        return text if isinstance(text, str) and text.lstrip().startswith("(kicad_pcb") else None

    def _require_saved(self, text: str) -> None:
        """Refuses to use a board file that differs from the open board."""
        saved = _saved_poses(text)
        if not saved:
            return
        changed: List[str] = []
        for fp in self.board.get_footprints():
            field = getattr(fp, "reference_field", None)
            ref = getattr(getattr(field, "text", None), "value", "") or ""
            if not ref:
                continue
            pose = saved.get(ref)
            rotation = self._angle_degrees(getattr(fp, "orientation", None), f"footprint {ref}")
            if (
                pose is None
                or abs(pose[0] - fp.position.x / 1e6) > 1e-3
                or abs(pose[1] - fp.position.y / 1e6) > 1e-3
                or abs((pose[2] - rotation + 180.0) % 360.0 - 180.0) > 0.01
            ):
                changed.append(ref)
        if changed:
            raise RuntimeError(
                "The board has unsaved changes ("
                + ", ".join(sorted(changed)[:5])
                + (" and more" if len(changed) > 5 else "")
                + "). This KiCad version cannot send the open board, so courtyards and zones"
                " must come from the file. Save the board in KiCad and try again."
            )

    def get_selection_names(self) -> tuple[List[str], List[str]]:
        """Returns (selected_net_names, selected_component_refs) from current KiCad selection."""
        selected_nets: set[str] = set()
        selected_components: set[str] = set()
        try:
            selection = self.board.get_selection()
        except Exception:
            return [], []

        for item in selection or []:
            net = getattr(item, "net", None)
            net_name = getattr(net, "name", None) if net is not None else None
            if net_name:
                selected_nets.add(str(net_name))
            ref = getattr(item, "reference_field", None)
            if ref is not None:
                ref_text = getattr(getattr(ref, "text", None), "value", None) or getattr(
                    ref, "value", None
                )
                if ref_text:
                    selected_components.add(str(ref_text))
        return sorted(selected_nets), sorted(selected_components)

    def _collect_layers(self, data: Dict[str, Any], layer_id_to_index: Dict[Any, int]) -> None:
        """Enumerates copper layers and builds layer mapping in physical stackup order."""
        from kipy.board_types import BoardLayer
        from kipy.util.board_layer import iter_copper_layers

        enabled = set(self.board.get_enabled_layers())
        copper_layers = [l for l in iter_copper_layers() if l in enabled]

        def _kipy_layer_sort_key(layer_enum):
            if layer_enum == BoardLayer.BL_F_Cu:
                return 0
            if layer_enum == BoardLayer.BL_B_Cu:
                return 999999
            name = self.board.get_layer_name(layer_enum)
            if name.startswith("In") and name.endswith(".Cu"):
                try:
                    return int(name[2:-3])
                except ValueError:
                    # Non-standard inner layer name format; fall back to enum value
                    pass
            return int(layer_enum)

        copper_layers.sort(key=_kipy_layer_sort_key)
        for idx, layer_enum in enumerate(copper_layers):
            layer_id_to_index[layer_enum] = idx
            layer_name = self.board.get_layer_name(layer_enum)
            layer_type = "signal"
            try:
                if hasattr(self.board, "get_layer_type"):
                    lt = self.board.get_layer_type(layer_enum)
                    if str(lt).lower() in ("power", "plane", "1"):
                        layer_type = "plane"
            except Exception:
                # get_layer_type failed or unsupported; default to signal
                pass
            data["layers"].append({
                "index": idx,
                "name": layer_name,
                "type": layer_type,
            })

        if not data["layers"]:
            # Fallback 2-layer default
            data["layers"] = [
                {"index": 0, "name": "F.Cu", "type": "signal"},
                {"index": 1, "name": "B.Cu", "type": "signal"},
            ]

    @staticmethod
    def _nm_to_mm(value: Any, fallback_mm: float) -> float:
        try:
            numeric = float(value)
        except (TypeError, ValueError):
            return fallback_mm
        return numeric / 1e6 if numeric else fallback_mm

    @staticmethod
    def _netclass_name(nc: Any) -> str:
        """Returns the class name KiCad writes to the DSN.

        When KiCad returns constituents, the name is those class names joined with
        commas in the order KiCad gives. The API name of a composite class is not used.
        Without constituents, the class name is used as it is.
        """
        constituents = getattr(nc, "constituents", None)
        names = [str(item) for item in constituents] if constituents else []
        if names:
            return ",".join(names)
        name = getattr(nc, "name", None) or ""
        return str(name) if name else "Default"

    def _netclass_entry(self, nc: Any) -> Dict[str, Any]:
        return {
            "name": self._netclass_name(nc),
            "clearance": round(self._nm_to_mm(getattr(nc, "clearance", None), 0.2), 6),
            "traceWidth": round(self._nm_to_mm(getattr(nc, "track_width", None), 0.2), 6),
            "viaDiameter": round(self._nm_to_mm(getattr(nc, "via_diameter", None), 0.6), 6),
            "viaDrill": round(self._nm_to_mm(getattr(nc, "via_drill", None), 0.3), 6),
            "netNames": [],
        }

    def _collect_net_classes(self, data: Dict[str, Any]) -> None:
        """Extracts explicit net classes from the project.

        ``NetClass.constituents`` names the classes that make up a composite class, not
        the nets of an ordinary class. Net membership is filled later from
        ``board.get_netclass_for_nets``.
        """
        try:
            net_classes = self.project.get_net_classes()
            for nc in net_classes:
                data["netClasses"].append(self._netclass_entry(nc))
        except Exception as e:
            logger.warning(f"Could not read net classes via IPC: {e}")

    def _ensure_netclass(self, data: Dict[str, Any], nc: Any) -> str:
        entry = self._netclass_entry(nc)
        name = entry["name"]
        for existing in data["netClasses"]:
            if existing.get("name") != name:
                continue
            for field in ("clearance", "traceWidth", "viaDiameter", "viaDrill"):
                if existing.get(field) != entry[field]:
                    logger.warning(
                        "Net class %s was already read with %s %s, but another net has %s %s.",
                        name,
                        field,
                        existing.get(field),
                        field,
                        entry[field],
                    )
            return name
        data["netClasses"].append(entry)
        return name

    def _collect_nets(self, data: Dict[str, Any]) -> None:
        """Extracts board nets and associates them with net classes."""
        try:
            nets = list(self.board.get_nets())
        except Exception as e:
            logger.warning(f"Could not read nets via IPC: {e}")
            return

        named_nets = [n for n in nets if getattr(n, "name", None)]
        net_to_class: Dict[str, str] = {}
        try:
            mapping = self.board.get_netclass_for_nets(named_nets)
            if mapping is None:
                raise RuntimeError("get_netclass_for_nets returned no mapping")
            for net_name, nc in mapping.items():
                if nc is None:
                    continue
                class_name = self._ensure_netclass(data, nc)
                net_to_class[str(net_name)] = class_name
                for nc_entry in data["netClasses"]:
                    if nc_entry.get("name") == class_name:
                        names = nc_entry.setdefault("netNames", [])
                        if str(net_name) not in names:
                            names.append(str(net_name))
                        break
        except Exception as e:
            logger.warning(
                "Could not read net classes with get_netclass_for_nets: %s. "
                "The nets stay in Default.",
                e,
            )
            net_to_class = {}

        net_idx = 1
        for n in named_nets:
            class_name = net_to_class.get(n.name, "Default")
            data["nets"].append({
                "id": net_idx,
                "name": n.name,
                "className": class_name,
                "containsPlane": False
            })
            net_idx += 1

    def _collect_outline(self, data: Dict[str, Any]) -> None:
        """Extracts board outline shapes and resolves copper-to-edge clearance."""
        # 1. Resolve copper-to-edge clearance from .kicad_pro project rules
        edge_clearance_mm = self._resolve_edge_clearance()
        data["outline"]["clearance"] = edge_clearance_mm

        # 2. Extract Edge.Cuts geometry
        from kipy.proto.board.board_types_pb2 import BL_Edge_Cuts

        closed_contours: List[List[Dict[str, float]]] = []
        open_polylines: List[List[Dict[str, float]]] = []
        fallback_points: List[Dict[str, float]] = []
        try:
            shapes = list(self.board.get_shapes())
            # Footprints such as edge connectors can carry part of the board edge.
            try:
                for fp in self.board.get_footprints():
                    for s in getattr(getattr(fp, "definition", None), "shapes", None) or []:
                        if getattr(s, "layer", None) == BL_Edge_Cuts:
                            shapes.append(s)
            except (TypeError, AttributeError) as exc:
                logger.debug(f"Could not read footprint edge shapes: {exc}")
            for s in shapes:
                # Check if on Edge.Cuts layer (layer enum or name)
                is_edge_cut = False
                if hasattr(s, "layer"):
                    if s.layer == BL_Edge_Cuts or getattr(s.layer, "name", "") == "BL_Edge_Cuts":
                        is_edge_cut = True
                    else:
                        try:
                            layer_name = self.board.get_layer_name(s.layer)
                            if layer_name == "Edge.Cuts":
                                is_edge_cut = True
                        except Exception:
                            # Layer name resolution failed; skip shape
                            pass

                if not is_edge_cut:
                    continue

                type_name = type(s).__name__
                if type_name == "BoardRectangle":
                    tl = _nm_xy(s.top_left)
                    br = _nm_xy(s.bottom_right)
                    closed_contours.append(
                        [
                            tl,
                            {"x": br["x"], "y": tl["y"]},
                            br,
                            {"x": tl["x"], "y": br["y"]},
                        ]
                    )
                elif type_name == "BoardSegment":
                    start = _nm_xy(s.start)
                    end = _nm_xy(s.end)
                    open_polylines.append([start, end])
                    fallback_points.extend([start, end])
                elif type_name == "BoardArc":
                    arc_points = _tessellate_arc(_nm_xy(s.start), _nm_xy(s.mid), _nm_xy(s.end))
                    open_polylines.append(arc_points)
                    fallback_points.extend(arc_points)
                elif type_name == "BoardCircle":
                    radius_mm = 0.0
                    if hasattr(s, "radius"):
                        radius_mm = float(s.radius()) / 1e6
                    elif hasattr(s, "radius_point") and hasattr(s, "center"):
                        radius_mm = (
                            math.hypot(
                                s.radius_point.x - s.center.x, s.radius_point.y - s.center.y
                            )
                            / 1e6
                        )
                    circle_points = _tessellate_circle(_nm_xy(s.center), radius_mm)
                    if len(circle_points) >= 3:
                        closed_contours.append(circle_points)
                else:
                    polygon_contours = _polygon_contours(s)
                    closed_contours.extend(polygon_contours)
                    for contour in polygon_contours:
                        fallback_points.extend(contour)

            contours = closed_contours + _chain_open_polylines(open_polylines)
            outer, holes = _split_outer_and_holes(contours)
            if len(outer) >= 3:
                data["outline"]["corners"] = outer
                data["outline"]["holes"] = holes
            else:
                data["outline"]["corners"] = fallback_points
                data["outline"]["holes"] = []
        except Exception as e:
            logger.warning(f"Could not read outline shapes via IPC: {e}")

    def _resolve_edge_clearance(self) -> float:
        """Reads min_copper_edge_clearance from .kicad_pro design settings."""
        default_clearance = 0.5
        try:
            proj_dir = self.get_project_dir()
            stem = Path(self.board.name).stem if getattr(self.board, "name", None) else None
            if not stem:
                stem = getattr(self.project, "name", None)
            pro_path = (proj_dir / f"{stem}.kicad_pro") if (proj_dir and stem) else None
            if pro_path and pro_path.is_file():
                with open(pro_path, "r", encoding="utf-8") as f:
                    pro_data = json.load(f)
                rules = (
                    pro_data.get("board", {})
                    .get("design_settings", {})
                    .get("rules", {})
                )
                val = rules.get("min_copper_edge_clearance")
                if val is not None and isinstance(val, (int, float)) and val > 0:
                    logger.info(f"Loaded copper-to-edge clearance from {pro_path.name}: {val} mm")
                    return float(val)
        except Exception as e:
            logger.debug(f"Could not inspect .kicad_pro for edge clearance: {e}")

        return default_clearance

    def _collect_components(
        self, data: Dict[str, Any], layer_id_to_index: Dict[Any, int]
    ) -> None:
        """Extracts footprints and pads."""
        # 1. Index pads by parent footprint KIID
        pads_by_footprint: Dict[str, List[Any]] = {}
        try:
            all_pads = self.board.get_pads()
            for p in all_pads:
                parent_id = str(p.parent.value) if hasattr(p.parent, "value") else str(p.parent)
                pads_by_footprint.setdefault(parent_id, []).append(p)
        except Exception as e:
            logger.warning(f"Could not read pads via IPC: {e}")

        copper_layer_names = []
        for lid in layer_id_to_index.keys():
            try:
                copper_layer_names.append(self.board.get_layer_name(lid))
            except Exception:
                # Layer name lookup may fail if layer ID is invalid or board API raises
                pass

        # 2. Extract footprints
        try:
            footprints = self.board.get_footprints()
            for fp in footprints:
                fp_id = str(fp.id.value) if hasattr(fp.id, "value") else str(fp.id)
                ref = fp.reference_field.text.value if fp.reference_field and fp.reference_field.text else ""
                val = fp.value_field.text.value if fp.value_field and fp.value_field.text else ""
                footprint_id = str(fp.definition.id) if fp.definition and hasattr(fp.definition, "id") else "Package"

                layer_name = "F.Cu"
                try:
                    layer_name = self.board.get_layer_name(fp.layer)
                except Exception:
                    # Layer name lookup failed; default to F.Cu
                    pass

                rotation_deg = self._angle_degrees(
                    getattr(fp, "orientation", None), f"footprint {ref}"
                )

                comp_dict: Dict[str, Any] = {
                    "reference": ref,
                    "value": val,
                    "footprint": footprint_id,
                    "position": {
                        "x": round(fp.position.x / 1e6, 6),
                        "y": round(fp.position.y / 1e6, 6),
                    },
                    "rotation": round(rotation_deg, 4),
                    "layer": layer_name,
                    "locked": bool(getattr(fp, "locked", False)),
                    "pads": [],
                }
                page_path = self._footprint_page_path(fp)
                sheet_name = str(getattr(fp, "symbol_sheet_name", "") or "")
                sheet_file = str(getattr(fp, "symbol_sheet_filename", "") or "")
                if page_path:
                    comp_dict["path"] = page_path
                if sheet_name:
                    comp_dict["sheetName"] = sheet_name
                if sheet_file:
                    comp_dict["sheetFile"] = sheet_file

                # Attach pads
                fp_pads = list(getattr(fp, "pads", []))
                if not fp_pads and hasattr(fp, "definition") and hasattr(fp.definition, "pads"):
                    fp_pads = list(fp.definition.pads)
                if not fp_pads and hasattr(fp, "definition") and hasattr(fp.definition, "items"):
                    try:
                        from kipy.board_types import Pad as KipyPad
                        fp_pads = [item for item in fp.definition.items if isinstance(item, KipyPad)]
                    except Exception:
                        # KipyPad type inspection failed or unavailable
                        pass
                if not fp_pads:
                    fp_pads = pads_by_footprint.get(fp_id, [])
                is_back = layer_name == "B.Cu"
                for pad in fp_pads:
                    pad_dict = self._serialize_pad(
                        pad, fp.position, rotation_deg, copper_layer_names, is_back
                    )
                    if pad_dict.get("drill", 0.0) <= 0.0 and _is_technical_only(
                        pad_dict.get("layers") or []
                    ):
                        # Paste-only and mask-only pads carry no copper.
                        continue
                    comp_dict["pads"].append(pad_dict)

                data["components"].append(comp_dict)
        except RuntimeError:
            raise
        except Exception as e:
            logger.warning(f"Could not read footprints via IPC: {e}")

    @staticmethod
    def _footprint_page_path(fp: Any) -> str:
        """Returns the KiCad sheet instance path, not only the sheet file name."""
        sheet_path = getattr(fp, "sheet_path", None)
        if sheet_path is None:
            return ""
        parts = getattr(sheet_path, "path", None)
        if not parts:
            return ""
        values = []
        for item in parts:
            value = getattr(item, "value", item)
            text = str(value).strip()
            if text:
                values.append(text)
        if not values:
            return ""
        return "/" + "/".join(values)

    @staticmethod
    def _angle_degrees(angle: Any, what: str) -> float:
        """Reads a KiCad angle in degrees.

        Current kipy exposes ``Angle.degrees``. Older wrappers used
        ``value_degrees``. A missing or non-numeric angle is an error.
        """
        if angle is None:
            raise RuntimeError(f"Cannot read {what} rotation: angle is missing")
        degrees = getattr(angle, "degrees", None)
        if isinstance(degrees, (int, float)) and not isinstance(degrees, bool):
            return float(degrees)
        value_degrees = getattr(angle, "value_degrees", None)
        if isinstance(value_degrees, (int, float)) and not isinstance(value_degrees, bool):
            return float(value_degrees)
        if isinstance(angle, (int, float)) and not isinstance(angle, bool):
            return float(angle)
        raise RuntimeError(f"Cannot read {what} rotation: angle has no numeric degrees")

    def _serialize_pad(
        self,
        pad: Any,
        fp_pos: Any,
        fp_rot_deg: float,
        copper_layer_names: Optional[List[str]] = None,
        is_back: bool = False,
    ) -> Dict[str, Any]:
        """Serializes a single pad object."""
        net_name = pad.net.name if pad.net and pad.net.name else ""
        pad_num = str(pad.number) if pad.number is not None else ""

        # Padstack properties
        shape_name = "rect"
        size_x_mm = 1.0
        size_y_mm = 1.0
        drill_mm = 0.0
        layers = ["F.Cu"]
        bounds = None

        ps = pad.padstack
        if ps:
            if ps.drill and ps.drill.diameter:
                drill_x = getattr(ps.drill.diameter, "x", getattr(ps.drill.diameter, "x_nm", 0))
                drill_mm = drill_x / 1e6

            # Layers
            layers = []
            if hasattr(ps, "layers") and ps.layers:
                for l_enum in ps.layers:
                    try:
                        layers.append(self.board.get_layer_name(l_enum))
                    except Exception:
                        # Layer name lookup failed for enum value; skip
                        pass

            has_copper = bool(copper_layer_names and any(l in copper_layer_names for l in layers))

            # Determine shape and size from copper layers
            if ps.copper_layers and has_copper:
                first_cl = ps.copper_layers[0]
                shape_val = getattr(first_cl, "shape", None)
                shape_str = str(shape_val).upper()
                if "CIRCLE" in shape_str or shape_val == 1:
                    shape_name = "circle"
                elif "OVAL" in shape_str or shape_val == 3:
                    shape_name = "oval"
                else:
                    shape_name = "rect"

                if first_cl.size:
                    size_x = getattr(first_cl.size, "x", getattr(first_cl.size, "x_nm", 1000000))
                    size_y = getattr(first_cl.size, "y", getattr(first_cl.size, "y_nm", 1000000))
                    size_x_mm = size_x / 1e6
                    size_y_mm = size_y / 1e6
                bounds = _custom_pad_bounds(first_cl, size_x_mm / 2.0, size_y_mm / 2.0)
            elif drill_mm > 0:
                shape_name = "circle"
                size_x_mm = drill_mm
                size_y_mm = drill_mm

            if copper_layer_names and drill_mm > 0 and not has_copper:
                layers = list(copper_layer_names)
            elif not layers:
                layers = ["F.Cu"]

        # Board delta in KiCad coordinates (Y down). Undo the footprint
        # rotation with KiCad's own direction, then mirror X on the back so
        # KiCadJsonReader can apply its back-side mirror.
        dx_nm = pad.position.x - fp_pos.x
        dy_nm = pad.position.y - fp_pos.y
        angle_rad = math.radians(fp_rot_deg)
        unrot_x = (dx_nm * math.cos(angle_rad) - dy_nm * math.sin(angle_rad)) / 1e6
        unrot_y = (dx_nm * math.sin(angle_rad) + dy_nm * math.cos(angle_rad)) / 1e6
        if is_back:
            unrot_x = -unrot_x

        pad_num_label = pad_num if pad_num else "?"
        padstack_angle = getattr(ps, "angle", None) if ps else None
        if padstack_angle is None:
            padstack_angle = getattr(pad, "orientation", None)
        pad_rot_deg = self._angle_degrees(padstack_angle, f"pad {pad_num_label}")
        relative_rot = pad_rot_deg - fp_rot_deg
        relative_rot = (relative_rot + 180.0) % 360.0 - 180.0
        # Java turns the pad, then mirrors it on the back. Negate the local
        # angle so that mirror restores KiCad's board direction.
        if is_back:
            relative_rot = -relative_rot

        result = {
            "name": pad_num,
            "netName": net_name,
            "shape": shape_name,
            "size": {"x": round(size_x_mm, 6), "y": round(size_y_mm, 6)},
            "offset": {"x": round(unrot_x, 6), "y": round(unrot_y, 6)},
            "position": {
                "x": round(pad.position.x / 1e6, 6),
                "y": round(pad.position.y / 1e6, 6),
            },
            "rotation": round(relative_rot, 4),
            "drill": round(drill_mm, 6),
            "layers": layers,
        }
        if drill_mm > 0 and not net_name and getattr(pad, "pad_type", None) == 4:
            result["npth"] = True
        if bounds is not None:
            flip = -1.0 if is_back else 1.0
            result["bounds"] = [
                {"x": round(flip * bounds[0], 6), "y": round(bounds[1], 6)},
                {"x": round(flip * bounds[2], 6), "y": round(bounds[3], 6)},
            ]
        return result

    def _collect_traces(self, data: Dict[str, Any], layer_id_to_index: Dict[Any, int]) -> None:
        """Extracts existing tracks."""
        try:
            tracks = self.board.get_tracks()
            tr_id = 1
            for tr in tracks:
                net_name = tr.net.name if tr.net and tr.net.name else ""
                layer_idx = layer_id_to_index.get(tr.layer, 0)
                width_mm = tr.width / 1e6 if tr.width else 0.25
                data["traces"].append({
                    "id": tr_id,
                    "netName": net_name,
                    "width": round(width_mm, 6),
                    "layerIndex": layer_idx,
                    "points": [
                        {"x": round(tr.start.x / 1e6, 6), "y": round(tr.start.y / 1e6, 6)},
                        {"x": round(tr.end.x / 1e6, 6), "y": round(tr.end.y / 1e6, 6)},
                    ]
                })
                tr_id += 1
        except Exception as e:
            logger.warning(f"Could not read tracks via IPC: {e}")

    def _collect_vias(self, data: Dict[str, Any], layer_id_to_index: Dict[Any, int]) -> None:
        """Extracts existing vias."""
        try:
            vias = self.board.get_vias()
            via_id = 1
            total_layers = len(data["layers"])
            for v in vias:
                net_name = v.net.name if v.net and v.net.name else ""
                dia_mm = v.diameter / 1e6 if v.diameter else 0.6
                drill_mm = v.drill_diameter / 1e6 if v.drill_diameter else 0.3

                start_layer = 0
                end_layer = max(1, total_layers - 1)
                padstack = getattr(v, "padstack", None)
                if padstack and hasattr(padstack, "layers") and padstack.layers:
                    via_layer_indices = [
                        layer_id_to_index[l]
                        for l in padstack.layers
                        if l in layer_id_to_index
                    ]
                    if via_layer_indices:
                        start_layer = min(via_layer_indices)
                        end_layer = max(via_layer_indices)

                data["vias"].append({
                    "id": via_id,
                    "netName": net_name,
                    "position": {
                        "x": round(v.position.x / 1e6, 6),
                        "y": round(v.position.y / 1e6, 6),
                    },
                    "diameter": round(dia_mm, 6),
                    "drill": round(drill_mm, 6),
                    "startLayerIndex": start_layer,
                    "endLayerIndex": end_layer,
                })
                via_id += 1
        except Exception as e:
            logger.warning(f"Could not read vias via IPC: {e}")

    def _collect_zones(self, data: Dict[str, Any], layer_id_to_index: Dict[Any, int]) -> None:
        """Extracts zones and keepouts."""
        try:
            zones = self.board.get_zones()
            zone_id = 1
            for z in zones:
                net_name = z.net.name if z.net and z.net.name else ""
                first_layer = z.layers[0] if z.layers else None
                layer_idx = layer_id_to_index.get(first_layer, 0)

                points = []
                if hasattr(z, "outline") and z.outline:
                    outline = getattr(z.outline, "outline", z.outline)
                    nodes = getattr(outline, "nodes", outline)
                    try:
                        for item in nodes:
                            pt = getattr(item, "point", item)
                            if hasattr(pt, "x") and hasattr(pt, "y"):
                                points.append({"x": round(pt.x / 1e6, 6), "y": round(pt.y / 1e6, 6)})
                    except TypeError:
                        # Nodes collection is not iterable or structure differs across KiCad versions
                        pass

                is_rule_area = bool(_call_or_value(z, "is_rule_area"))
                indices = [layer_id_to_index[l] for l in (z.layers or []) if l in layer_id_to_index]
                if not indices:
                    if z.layers and layer_id_to_index:
                        continue
                    indices = [layer_idx]
                for index in sorted(set(indices)):
                    data["conductionAreas"].append({
                        "id": zone_id,
                        "netName": net_name,
                        "layerIndex": index,
                        "isObstacle": is_rule_area,
                        "polygon": points
                    })
                    zone_id += 1
        except Exception as e:
            logger.warning(f"Could not read zones via IPC: {e}")
