"""
ipc_board_writer.py — KiCad Protobuf IPC Board Writer for Freerouting
----------------------------------------------------------------------
Writes routed tracks, vias, and moved footprints back into the live KiCad
board using KiCad's official Protocol Buffers IPC API (kipy).
All modifications are wrapped in an atomic commit transaction
(begin_commit / update_items / create_items / push_commit) ensuring
single-step undo support (Ctrl+Z) in the KiCad GUI and automatic
rollback on error.
"""

from __future__ import annotations

import logging
import math
from typing import Any, Dict, List, Optional, Tuple

logger = logging.getLogger("freerouting.ipc_writer")

_POSE_EPS_MM = 1.0e-4
_ROT_EPS_DEG = 0.01


class KiCadIpcBoardWriter:
    """Applies routed traces, vias, and moved footprints to KiCad via IPC."""

    def __init__(
        self,
        board: Optional[Any] = None,
        socket_path: Optional[str] = None,
        timeout_ms: int = 5000,
    ):
        """Initializes board writer.

        Args:
            board: Optional existing `kipy.board.Board` instance.
            socket_path: Optional NNG socket path (if board is None).
            timeout_ms: Socket timeout in milliseconds.
        """
        if board is not None:
            self.board = board
            self.kicad = board.client if hasattr(board, "client") else None
        else:
            import kipy

            self.kicad = kipy.KiCad(socket_path=socket_path, timeout_ms=timeout_ms)
            self.board = self.kicad.get_board()
        self._preview_items: List[Any] = []
        self._preview_component_restore: List[Dict[str, Any]] = []

    def write_routed_board(
        self,
        board_data: Dict[str, Any],
        replace_unfixed: bool = True,
        commit_message: str = "Freerouting Autoroute",
        scoped_net_names: Optional[set[str]] = None,
        original_components: Optional[List[Dict[str, Any]]] = None,
        restore_poses: bool = False,
    ) -> Dict[str, int]:
        """Applies moved footprints, traces, and vias in an atomic commit.

        Args:
            board_data: Dictionary conforming to KiCadBoardJson schema,
                containing "traces", "vias", "layers", and optionally
                "components".
            replace_unfixed: If True, existing unlocked tracks and vias
                are deleted before creating the new routed items.
            commit_message: Message for KiCad's undo history.
            original_components: Component poses captured when the board
                was read. Required to detect a component the user moved
                in the meantime.
            scoped_net_names: Optional set of net names to write.

        Returns:
            Dictionary with counts of created and removed items.
        """
        from kipy.board_types import Track, Via, ViaType
        from kipy.geometry import Vector2
        from kipy.proto.board.board_types_pb2 import BL_F_Cu, BL_B_Cu

        moves, refusal = self._planned_component_moves(
            board_data, original_components, restore_poses
        )
        if refusal is not None:
            logger.error(refusal)
            raise ValueError(refusal)

        # 1. Map net names to Net objects
        net_map: Dict[str, Any] = {}
        unassigned_net: Optional[Any] = None
        try:
            for net in self.board.get_nets():
                if net.name:
                    net_map[net.name] = net
                else:
                    unassigned_net = net
                    net_map[""] = net
                    net_map["<no net>"] = net
            logger.info(f"Indexed {len(net_map)} nets from KiCad board.")
            if logger.isEnabledFor(logging.DEBUG):
                logger.debug(f"Available nets in KiCad board: {list(net_map.keys())}")
        except Exception as e:
            logger.warning(f"Could not enumerate nets via IPC: {e}")

        # 2. Build layer index -> BoardLayer enum mapping
        layer_specs = board_data.get("layers", [])
        index_to_layer_enum: Dict[int, Any] = {}
        for layer_spec in layer_specs:
            idx = layer_spec.get("index", 0)
            name = layer_spec.get("name", "")
            try:
                layer_enum = self.board.get_layer_by_name(name)
                index_to_layer_enum[idx] = layer_enum
            except Exception:
                # Layer name lookup by name failed; skip layer enum mapping
                pass

        # Fallback defaults for 2-layer boards
        if 0 not in index_to_layer_enum:
            index_to_layer_enum[0] = BL_F_Cu
        if 1 not in index_to_layer_enum:
            index_to_layer_enum[1] = BL_B_Cu

        # 3. Begin atomic transaction
        logger.info("Beginning atomic commit on KiCad board...")
        commit = self.board.begin_commit()

        removed_tracks_count = 0
        removed_vias_count = 0
        created_tracks_count = 0
        created_vias_count = 0
        moved_components_count = 0

        try:
            if moves:
                self._apply_component_moves(moves)
                moved_components_count = len(moves)
                if not replace_unfixed:
                    self._preview_component_restore = [
                        dict(move["original"]) for move in moves
                    ]

            # 4. Remove existing unfixed tracks and vias if requested
            if replace_unfixed:
                to_remove: List[Any] = []
                try:
                    for t in self.board.get_tracks():
                        if not t.locked:
                            if scoped_net_names is not None:
                                net_name = getattr(getattr(t, "net", None), "name", None)
                                if net_name not in scoped_net_names:
                                    continue
                            to_remove.append(t)
                            removed_tracks_count += 1
                except Exception as e:
                    logger.debug(f"No existing tracks to enumerate: {e}")

                try:
                    for v in self.board.get_vias():
                        if not v.locked:
                            if scoped_net_names is not None:
                                net_name = getattr(getattr(v, "net", None), "name", None)
                                if net_name not in scoped_net_names:
                                    continue
                            to_remove.append(v)
                            removed_vias_count += 1
                except Exception as e:
                    logger.debug(f"No existing vias to enumerate: {e}")

                if to_remove:
                    logger.info(
                        f"Removing {removed_tracks_count} unlocked tracks and "
                        f"{removed_vias_count} unlocked vias..."
                    )
                    self.board.remove_items(to_remove)

            # 5. Build new Track and Via objects
            items_to_create: List[Any] = []

            # Traces
            for tr in board_data.get("traces", []):
                net_name = tr.get("netName", "")
                if scoped_net_names is not None and net_name not in scoped_net_names:
                    continue
                net_obj = net_map.get(net_name)
                if not net_obj:
                    if not net_name:
                        net_obj = unassigned_net or net_map.get("") or net_map.get("<no net>")
                    if not net_obj:
                        raise ValueError(
                            f"Net '{net_name}' from routed trace does not exist on board; aborting write-back."
                        )
                layer_idx = tr.get("layerIndex", 0)
                layer_enum = index_to_layer_enum.get(layer_idx, BL_F_Cu)
                width_mm = float(tr.get("width", 0.25))
                width_nm = int(round(width_mm * 1e6))

                points = tr.get("points", [])
                for i in range(len(points) - 1):
                    p1 = points[i]
                    p2 = points[i + 1]

                    t = Track()
                    t.start = Vector2.from_xy_mm(float(p1["x"]), float(p1["y"]))
                    t.end = Vector2.from_xy_mm(float(p2["x"]), float(p2["y"]))
                    t.width = width_nm
                    t.layer = layer_enum
                    t.net = net_obj

                    items_to_create.append(t)
                    created_tracks_count += 1

            # Vias
            total_layers = len(index_to_layer_enum)
            for vj in board_data.get("vias", []):
                net_name = vj.get("netName", "")
                if scoped_net_names is not None and net_name not in scoped_net_names:
                    continue
                net_obj = net_map.get(net_name)
                if not net_obj:
                    if not net_name:
                        net_obj = unassigned_net or net_map.get("") or net_map.get("<no net>")
                    if not net_obj:
                        raise ValueError(
                            f"Net '{net_name}' for via does not exist on board; aborting write-back."
                        )
                pos = vj.get("position", {})
                dia_mm = float(vj.get("diameter", 0.6))
                drill_mm = float(vj.get("drill", 0.3))

                v = Via()
                start_idx = vj.get("startLayerIndex", 0)
                end_idx = vj.get("endLayerIndex", max(1, total_layers - 1))
                if start_idx == 0 and end_idx >= max(1, total_layers - 1):
                    v.type = ViaType.VT_THROUGH
                else:
                    v.type = ViaType.VT_BLIND_BURIED

                start_layer_enum = index_to_layer_enum.get(start_idx)
                end_layer_enum = index_to_layer_enum.get(end_idx)
                if start_layer_enum is not None and end_layer_enum is not None:
                    try:
                        v.padstack.layers.extend([start_layer_enum, end_layer_enum])
                    except Exception:
                        # Failed to set via layer span on padstack; defaults to through-via layers
                        pass

                v.position = Vector2.from_xy_mm(float(pos.get("x", 0.0)), float(pos.get("y", 0.0)))
                v.diameter = int(round(dia_mm * 1e6))
                v.drill_diameter = int(round(drill_mm * 1e6))
                v.net = net_obj

                items_to_create.append(v)
                created_vias_count += 1

            # 6. Create items and push commit
            created_items = None
            if items_to_create:
                logger.info(
                    f"Creating {created_tracks_count} track segments and "
                    f"{created_vias_count} vias via IPC..."
                )
                if logger.isEnabledFor(logging.DEBUG):
                    for idx, itm in enumerate(items_to_create):
                        logger.debug(f"Item {idx} before create: {itm.proto}")
                created_items = self.board.create_items(items_to_create)

            self.board.push_commit(commit, message=commit_message)
            if not replace_unfixed:
                self._preview_items = (
                    list(created_items) if created_items is not None else list(items_to_create)
                )
            else:
                self._preview_items = []
                self._preview_component_restore = []
            logger.info(f"Successfully committed changes: '{commit_message}'")

            return {
                "created_tracks": created_tracks_count,
                "created_vias": created_vias_count,
                "removed_tracks": removed_tracks_count,
                "removed_vias": removed_vias_count,
                "moved_components": moved_components_count,
            }

        except Exception as e:
            logger.error(f"Error during board write-back transaction: {e}", exc_info=True)
            if commit is not None:
                logger.info("Dropping (rolling back) open commit transaction...")
                try:
                    self.board.drop_commit(commit)
                except Exception as drop_err:
                    logger.warning(f"Could not drop commit: {drop_err}")
            if not replace_unfixed:
                self._preview_component_restore = []
            raise

    def apply_preview(
        self,
        board_data: Dict[str, Any],
        original_components: Optional[List[Dict[str, Any]]] = None,
    ) -> Dict[str, int]:
        """Applies a live preview checkpoint after clearing any prior preview items."""
        self.discard_preview()
        return self.write_routed_board(
            board_data,
            replace_unfixed=False,
            commit_message="Freerouting Live Preview",
            original_components=original_components,
        )

    def discard_preview(self) -> int:
        """Removes any items created during live preview and restores moved footprints."""
        items = list(self._preview_items)
        restore = list(self._preview_component_restore)
        self._preview_items.clear()
        self._preview_component_restore.clear()
        if not items and not restore:
            return 0
        commit = self.board.begin_commit()
        try:
            if restore:
                self._apply_component_moves(
                    [
                        {
                            "reference": pose["reference"],
                            "original": self._live_pose(pose["reference"]),
                            "target": pose,
                            "restore": True,
                        }
                        for pose in restore
                    ]
                )
            if items:
                self.board.remove_items(items)
            self.board.push_commit(commit, message="Discard Freerouting Preview")
            return len(items)
        except Exception:
            try:
                self.board.drop_commit(commit)
            except Exception as drop_exc:
                # Best-effort rollback before re-raising the original commit failure.
                logger.debug("Failed to drop preview discard commit: %s", drop_exc)
            raise

    def snapshot_components(self) -> List[Dict[str, Any]]:
        """Captures each footprint pose and lock state from the live board."""
        poses: List[Dict[str, Any]] = []
        for fp in self.board.get_footprints():
            pose = self._pose_of(fp)
            if pose is not None:
                poses.append(pose)
        return poses

    def _planned_component_moves(
        self,
        board_data: Dict[str, Any],
        original_components: Optional[List[Dict[str, Any]]],
        restore_poses: bool = False,
    ) -> Tuple[List[Dict[str, Any]], Optional[str]]:
        targets = board_data.get("components") or []
        if not targets:
            return [], None
        originals = original_components
        if originals is None:
            originals = self.snapshot_components()
        original_by_ref = {
            str(item.get("reference")): item for item in originals if item.get("reference")
        }
        live_by_ref = {pose["reference"]: pose for pose in self.snapshot_components()}
        moves: List[Dict[str, Any]] = []
        for target in targets:
            reference = str(target.get("reference") or "")
            if not reference:
                continue
            original = original_by_ref.get(reference)
            if original is None:
                continue
            if self._same_pose(original, target):
                continue
            live = live_by_ref.get(reference)
            if live is None:
                return [], (
                    f"Cannot write the routed board: component {reference} no longer exists."
                    " Nothing was written."
                )
            if live.get("locked"):
                return [], (
                    f"Cannot write the routed board: component {reference} is locked."
                    " Nothing was written."
                )
            if not self._same_pose(live, original):
                return [], (
                    f"Cannot write the routed board: component {reference} is no longer where it"
                    " was when the board was read. Nothing was written."
                )
            snapped_target = dict(target)
            if not restore_poses:
                snapped_target["rotation"] = self._snap_rotation_degrees(
                    float(target.get("rotation", 0.0)),
                    float(original.get("rotation", 0.0)),
                )
            if self._same_pose(original, snapped_target):
                continue
            moves.append(
                {
                    "reference": reference,
                    "original": original,
                    "target": snapped_target,
                    "restore": restore_poses,
                }
            )
        return moves, None

    def _apply_component_moves(self, moves: List[Dict[str, Any]]) -> None:
        from kipy.geometry import Vector2

        footprints = {}
        for fp in self.board.get_footprints():
            reference = self._reference_of(fp)
            if reference:
                footprints[reference] = fp
        for move in moves:
            reference = move["reference"]
            target = move["target"]
            fp = footprints.get(reference)
            if fp is None:
                raise ValueError(
                    f"Cannot move component {reference}: it no longer exists. Nothing was written."
                )
            if bool(getattr(fp, "locked", False)):
                raise ValueError(
                    f"Cannot move component {reference}: it is locked. Nothing was written."
                )
            target_layer_name = str(target.get("layer") or "F.Cu")
            current_layer_name = self.board.get_layer_name(fp.layer)
            if target_layer_name != current_layer_name:
                if not hasattr(self.board, "flip_items"):
                    raise ValueError(
                        f"Cannot move component {reference} to {target_layer_name}."
                        " Nothing was written."
                    )
                flipped = self.board.flip_items(fp)
                if isinstance(flipped, list) and flipped:
                    fp = flipped[0]
                    footprints[reference] = fp
                current_layer_name = self.board.get_layer_name(fp.layer)
                if target_layer_name != current_layer_name:
                    raise ValueError(
                        f"Cannot move component {reference} to {target_layer_name}."
                        " Nothing was written."
                    )
            position = target.get("position") or {}
            rotation = float(target.get("rotation", 0.0))
            if not move.get("restore"):
                rotation = self._snap_rotation_degrees(
                    rotation, float(move["original"].get("rotation", 0.0))
                )
            import footprint_pose

            if footprint_pose.is_protobuf_footprint(fp):
                try:
                    footprint_pose.apply_pose(
                        self.board,
                        fp,
                        int(round(float(position.get("x", 0.0)) * 1e6)),
                        int(round(float(position.get("y", 0.0)) * 1e6)),
                        rotation,
                    )
                except footprint_pose.PoseError as error:
                    raise ValueError(
                        f"Cannot move component {reference}: {error}. Nothing was written."
                    ) from error
                continue
            fp.position = Vector2.from_xy_mm(
                float(position.get("x", 0.0)), float(position.get("y", 0.0))
            )
            self._set_rotation(fp, rotation, reference)
            updated = self.board.update_items(fp)
            if updated is None:
                raise ValueError(
                    f"Cannot move component {reference}: KiCad did not apply the new position."
                    " Nothing was written."
                )
            if isinstance(updated, list) and not updated:
                raise ValueError(
                    f"Cannot move component {reference}: KiCad did not apply the new position."
                    " Nothing was written."
                )

    def _live_pose(self, reference: str) -> Dict[str, Any]:
        for fp in self.board.get_footprints():
            pose = self._pose_of(fp)
            if pose is not None and pose["reference"] == reference:
                return pose
        return {"reference": reference}

    def _pose_of(self, fp: Any) -> Optional[Dict[str, Any]]:
        reference = self._reference_of(fp)
        if not reference:
            return None
        try:
            layer_name = self.board.get_layer_name(fp.layer)
        except Exception:
            layer_name = "F.Cu"
        from ipc_board_reader import KiCadIpcBoardReader

        rotation = KiCadIpcBoardReader._angle_degrees(
            getattr(fp, "orientation", None), f"footprint {reference}"
        )
        return {
            "reference": reference,
            "position": {
                "x": round(fp.position.x / 1e6, 6),
                "y": round(fp.position.y / 1e6, 6),
            },
            "rotation": round(rotation, 4),
            "layer": layer_name,
            "locked": bool(getattr(fp, "locked", False)),
        }

    @staticmethod
    def _set_rotation(fp: Any, rotation: float, reference: str) -> None:
        """Writes a footprint rotation in KiCad degrees.

        kipy returns a copied Angle from the orientation getter, so assigning
        ``fp.orientation.degrees`` does not change the footprint. The new angle
        must be assigned back through the setter.
        """
        orientation = getattr(fp, "orientation", None)
        if orientation is None:
            raise ValueError(
                f"Cannot rotate component {reference}: orientation is missing."
                " Nothing was written."
            )
        angle_type = type(orientation)
        from_degrees = getattr(angle_type, "from_degrees", None)
        if angle_type.__name__ == "Angle" and callable(from_degrees):
            fp.orientation = from_degrees(rotation)
        else:
            degrees = getattr(orientation, "degrees", None)
            value_degrees = getattr(orientation, "value_degrees", None)
            if isinstance(degrees, (int, float)) and not isinstance(degrees, bool):
                orientation.degrees = float(rotation)
                fp.orientation = orientation
            elif isinstance(value_degrees, (int, float)) and not isinstance(
                value_degrees, bool
            ):
                orientation.value_degrees = float(rotation)
                fp.orientation = orientation
            else:
                raise ValueError(
                    f"Cannot rotate component {reference}: angle has no numeric degrees."
                    " Nothing was written."
                )
        from ipc_board_reader import KiCadIpcBoardReader

        written = KiCadIpcBoardReader._angle_degrees(
            getattr(fp, "orientation", None), f"footprint {reference}"
        )
        delta = abs((written % 360.0) - (float(rotation) % 360.0))
        if min(delta, 360.0 - delta) > _ROT_EPS_DEG:
            raise ValueError(
                f"Cannot rotate component {reference}: KiCad kept {written} degrees"
                f" instead of {rotation}. Nothing was written."
            )

    @staticmethod
    def _reference_of(fp: Any) -> str:
        field = getattr(fp, "reference_field", None)
        text = getattr(field, "text", None) if field is not None else None
        value = getattr(text, "value", None) if text is not None else None
        return str(value) if value else ""

    @staticmethod
    def _snap_rotation_degrees(predicted: float, start: float) -> float:
        """Snaps a written rotation to exactly 0, 90, 180 or 270 degrees."""
        return (math.floor((float(predicted) % 360.0) / 90.0 + 0.5) * 90.0) % 360.0

    @staticmethod
    def _same_pose(left: Dict[str, Any], right: Dict[str, Any]) -> bool:
        left_pos = left.get("position") or {}
        right_pos = right.get("position") or {}
        if abs(float(left_pos.get("x", 0.0)) - float(right_pos.get("x", 0.0))) > _POSE_EPS_MM:
            return False
        if abs(float(left_pos.get("y", 0.0)) - float(right_pos.get("y", 0.0))) > _POSE_EPS_MM:
            return False
        left_rot = float(left.get("rotation", 0.0)) % 360.0
        right_rot = float(right.get("rotation", 0.0)) % 360.0
        delta = abs(left_rot - right_rot)
        if min(delta, 360.0 - delta) > _ROT_EPS_DEG:
            return False
        left_layer = str(left.get("layer") or "F.Cu")
        right_layer = str(right.get("layer") or "F.Cu")
        return left_layer == right_layer
