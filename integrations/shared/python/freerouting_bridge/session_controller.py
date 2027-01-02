"""Routing session orchestration shared across KiCad and Autodesk Fusion."""

from __future__ import annotations

import subprocess
import threading
import time
import uuid
from pathlib import Path
from typing import Any, Callable, Dict, Optional

from .adapter import BoardContext, EdaBoardAdapter, ExtractedDesign
from .daemon_client import DaemonClient, DaemonError
from .settings_store import ProjectSettingsStore


class SessionController:
    """Coordinates EdaBoardAdapter <-> DaemonClient <-> WebUiHost."""

    def __init__(
        self,
        adapter: EdaBoardAdapter,
        daemon: DaemonClient,
        settings_store: Optional[ProjectSettingsStore] = None,
        plugin_settings: Optional[Dict[str, Any]] = None,
    ):
        self.adapter = adapter
        self.daemon = daemon
        self.plugin_settings = dict(plugin_settings or {})
        self._lock = threading.RLock()

        ctx = self.adapter.get_board_context()
        self.board_context: BoardContext = ctx
        self.settings_store = settings_store or ProjectSettingsStore(ctx.project_dir)

        self.state: str = "idle"
        self.active_job_id: Optional[str] = None
        self._aborted_job_ids: set[str] = set()
        self.pending_output: Optional[tuple[str, str]] = None
        self.has_preview_changes: bool = False
        self._initial_snapshot: Any = None
        self._can_discard: bool = False
        self._last_preview_ts: float = 0.0
        self._cached_schema: Optional[Dict[str, Any]] = None
        self._emit_fn: Optional[Callable[[str, Dict[str, Any]], None]] = None
        self.session_settings: Dict[str, Any] = self.settings_store.load_router_settings()

    def bind_emitter(self, emit_fn: Callable[[str, Dict[str, Any]], None]) -> None:
        self._emit_fn = emit_fn

    def _emit(self, msg_type: str, payload: Dict[str, Any]) -> None:
        if self._emit_fn is not None:
            self._emit_fn(msg_type, payload)

    def _set_state(
        self,
        state: str,
        message: str,
        *,
        can_apply: Optional[bool] = None,
        can_discard: Optional[bool] = None,
    ) -> None:
        self.state = state
        apply_flag = False if can_apply is None else can_apply
        discard_flag = self._can_discard if can_discard is None else can_discard
        self._emit(
            "host.state",
            {
                "state": state,
                "message": message,
                "can_apply": apply_flag,
                "can_discard": discard_flag,
                "supports_rollback": self.adapter.supports_rollback(),
                "rollback_unavailable_reason": self.adapter.rollback_unavailable_reason(),
            },
        )

    def ensure_schema(self) -> Dict[str, Any]:
        if self._cached_schema is None:
            self._cached_schema = self.daemon.get_schema()
        return self._cached_schema

    def build_init_payload(self) -> Dict[str, Any]:
        host_info = self.adapter.get_host_info()
        self.board_context = self.adapter.get_board_context()
        schema_resp = self.ensure_schema()

        return {
            "protocol_version": 1,
            "host_eda": host_info.get("host_eda", "EDA"),
            "host_version": host_info.get("host_version", ""),
            "freerouting_version": schema_resp.get("freerouting_version", ""),
            "theme": host_info.get("theme", "dark"),
            "state": self.state,
            "board": self.board_context.to_ui_dict(),
            "router_settings_schema": schema_resp.get("router_settings_schema", {}),
            "router_settings_defaults": schema_resp.get("router_settings_defaults", {}),
            "saved_settings": self.session_settings,
            "plugin_settings": self.plugin_settings,
            "supports_rollback": self.adapter.supports_rollback(),
            "rollback_unavailable_reason": self.adapter.rollback_unavailable_reason(),
        }

    def handle_ui_message(self, msg_type: str, payload: Dict[str, Any]) -> None:
        if msg_type == "ui.ready":
            self._emit("host.init", self.build_init_payload())
            if self.daemon.update_info:
                u = self.daemon.update_info
                self._emit(
                    "host.update_available",
                    {
                        "current_version": u.get("current_version", ""),
                        "latest_version": u.get("latest_version", ""),
                        "release_url": u.get("release_url", ""),
                    },
                )
        elif msg_type == "route.start":
            self.start_route(
                settings=payload.get("settings") or {},
                routing_scope=payload.get("routing_scope"),
            )
        elif msg_type == "route.place":
            place_settings = dict(payload.get("settings") or {})
            place_settings["fanout"] = {**(place_settings.get("fanout") or {}), "enabled": False}
            place_settings["autorouter"] = {
                **(place_settings.get("autorouter") or {}),
                "enabled": False,
            }
            place_settings["optimizer"] = {
                **(place_settings.get("optimizer") or {}),
                "enabled": False,
            }
            place_settings["decoupling"] = {
                **(place_settings.get("decoupling") or {}),
                "enabled": False,
            }
            self.start_route(
                settings=place_settings,
                routing_scope=payload.get("routing_scope"),
            )
        elif msg_type == "route.pause":
            self.pause_route()
        elif msg_type == "route.resume":
            self.resume_route()
        elif msg_type == "route.stop_keep_best":
            self.stop_keep_best()
        elif msg_type == "route.abort":
            self.abort_route()
        elif msg_type == "route.apply":
            self.apply_pending()
        elif msg_type == "route.discard":
            self.discard_pending()
        elif msg_type == "settings.save":
            self.session_settings = dict(payload.get("settings") or {})
        elif msg_type == "settings.reset":
            self.session_settings = {}
            self._emit("host.log", {"level": "INFO", "message": "Reset settings to defaults."})
        elif msg_type == "diagnostics.export":
            host_info = self.adapter.get_host_info()
            self._emit(
                "host.diagnostics",
                {
                    "bundle": {
                        "host_eda": host_info.get("host_eda"),
                        "host_version": host_info.get("host_version"),
                        "freerouting_version": (self.daemon.ready_info or {}).get(
                            "freerouting_version"
                        ),
                        "state": self.state,
                        "plugin_settings": self.plugin_settings,
                        "saved_settings": self.session_settings,
                        "recent_logs": self.daemon.recent_stderr()[-100:],
                    }
                },
            )

    def start_route(
        self,
        *,
        settings: Dict[str, Any],
        routing_scope: Optional[Dict[str, Any]] = None,
    ) -> None:
        with self._lock:
            if self.active_job_id is not None:
                self._emit(
                    "host.error",
                    {"code": "BUSY", "message": "A routing job is already running."},
                )
                return
            job_id = f"job-{uuid.uuid4().hex[:8]}"
            self.active_job_id = job_id
            self.pending_output = None
            self.has_preview_changes = False
            self._initial_snapshot = None
            self._can_discard = False

        self.session_settings = dict(settings)

        threading.Thread(
            target=self._run_route_worker,
            args=(job_id, settings, routing_scope),
            name=f"fr-route-{job_id}",
            daemon=True,
        ).start()

    def _is_job_aborted(self, job_id: str) -> bool:
        with self._lock:
            return job_id in self._aborted_job_ids or self.active_job_id != job_id

    def _run_route_worker(
        self,
        job_id: str,
        settings: Dict[str, Any],
        routing_scope: Optional[Dict[str, Any]],
    ) -> None:
        try:
            if self._is_job_aborted(job_id):
                return
            self._set_state("extracting", "Extracting board geometry and design rules...")
            self.adapter.set_routing_scope(routing_scope)
            self._initial_snapshot = self.adapter.capture_snapshot()
            extracted: ExtractedDesign = self.adapter.extract_design()

            if self._is_job_aborted(job_id):
                return

            route_req: Dict[str, Any] = {
                "design": {
                    "name": extracted.design_name,
                    "content_utf8": extracted.design_content,
                },
                "settings": settings,
                "options": {
                    "output_format": extracted.output_format,
                    "checkpoint_format": extracted.checkpoint_format,
                    "encoding": "utf8",
                    "run_drc": True,
                    "emit_progress": True,
                    "emit_checkpoints": bool(self.plugin_settings.get("live_preview", True)),
                },
            }
            if extracted.kicad_project:
                route_req["kicad_project"] = extracted.kicad_project
            if extracted.kicad_design_rules:
                route_req["kicad_design_rules"] = extracted.kicad_design_rules
            if extracted.kicad_board:
                route_req["kicad_board"] = extracted.kicad_board
            else:
                self._emit(
                    "host.log",
                    {
                        "level": "WARN",
                        "message": (
                            "The KiCad board file was not sent. Courtyards cannot be checked"
                            " unless the .kicad_pcb is saved next to the project."
                        ),
                    },
                )
            rf_settings = settings.get("rf") if isinstance(settings.get("rf"), dict) else {}
            autorouter = settings.get("autorouter") if isinstance(settings.get("autorouter"), dict) else {}
            fanout = settings.get("fanout") if isinstance(settings.get("fanout"), dict) else {}
            place_only = autorouter.get("enabled") is False and fanout.get("enabled") is False
            if place_only:
                if rf_settings.get("enabled") is False:
                    reason = (
                        "Layout placement cannot run: RF Features are off."
                    )
                    self._emit("host.log", {"level": "WARN", "message": reason})
                    self._set_state("routing", reason)
                elif not rf_settings.get("layout_suggestion"):
                    reason = (
                        "Layout placement cannot run: RF Layout Suggestion is off."
                    )
                    self._emit("host.log", {"level": "WARN", "message": reason})
                    self._set_state("routing", reason)
                elif not rf_settings.get("layout_model") and not rf_settings.get("layout_graph_model"):
                    self._emit(
                        "host.log",
                        {
                            "level": "WARN",
                            "message": (
                                "No layout model is loaded. Placement uses schematic pages"
                                " and connections."
                            ),
                        },
                    )
            self._warn_schematic_board_mismatch(extracted)
            plugin_commit = plugin_git_commit()
            jar_commit = str((self.daemon.ready_info or {}).get("jar_commit") or "unknown")
            jar_path = str(
                (self.daemon.ready_info or {}).get("jar_path")
                or getattr(self.daemon, "cli_path", "unknown")
            )
            route_req["plugin_commit"] = plugin_commit
            self._emit(
                "host.log",
                {
                    "level": "INFO",
                    "message": (
                        f"Job start: plugin commit {plugin_commit}, JAR commit {jar_commit},"
                        f" JAR path {jar_path}"
                    ),
                },
            )
            if (
                plugin_commit not in ("", "unknown")
                and jar_commit not in ("", "unknown")
                and plugin_commit != jar_commit
            ):
                warning = (
                    f"Plugin commit {plugin_commit} differs from JAR commit {jar_commit}."
                    " Use the plugin and the JAR from the same Freerouting checkout."
                )
                self._emit("host.log", {"level": "WARN", "message": warning})
                self._set_state("routing", warning)

            if routing_scope and routing_scope.get("mode") == "selected":
                route_req["routing_scope"] = {
                    "include_net_names": routing_scope.get("include_net_names", []),
                    "include_component_refs": routing_scope.get("include_component_refs", []),
                    "lock_unscoped_traces": bool(routing_scope.get("lock_unscoped_traces", True)),
                }

            if self._is_job_aborted(job_id):
                return

            self._set_state("routing", "Routing in progress...")
            result = self.daemon.route(route_req, job_id=job_id, timeout_s=None)

            outputs = result.get("outputs") or {}
            chosen: Optional[tuple[str, str]] = None
            for fmt in ("kicad_json", "fusion_scr", "ses"):
                blob = outputs.get(fmt)
                if isinstance(blob, dict) and blob.get("content_utf8"):
                    chosen = (fmt, blob["content_utf8"])
                    break

            with self._lock:
                aborted = job_id in self._aborted_job_ids
                if self.active_job_id == job_id:
                    self.active_job_id = None
                if not aborted:
                    self.pending_output = chosen

            if aborted:
                return

            if chosen is not None and result.get("cancel_mode") != "hard":
                self._set_state("applying", "Applying routed tracks and vias to board...")
                summary = self.adapter.apply_final(chosen[0], chosen[1])
                with self._lock:
                    self.pending_output = None
                    self.has_preview_changes = False
                    self._can_discard = self._initial_snapshot is not None
                self._emit("host.log", {"level": "INFO", "message": f"Applied to board: {summary}"})
                self._emit(
                    "host.completed",
                    {
                        "status": result.get("status", "completed"),
                        "completed": bool(result.get("completed", False)),
                        "drc_clean": bool(result.get("drc_clean", False)),
                        "unrouted_connections": result.get("unrouted_connections", 0),
                        "clearance_violation_count": result.get("clearance_violation_count", 0),
                        "vias": result.get("vias", 0),
                        "trace_length_mm": result.get("trace_length_mm", 0.0),
                        "board_score": result.get("board_score"),
                        "execution_time_ms": result.get("execution_time_ms", 0),
                        "auto_applied": True,
                    },
                )
                self._set_state(
                    "idle",
                    "Routing finished and applied to board.",
                    can_discard=True,
                )
            else:
                self._emit(
                    "host.completed",
                    {
                        "status": result.get("status", "completed"),
                        "completed": bool(result.get("completed", False)),
                        "drc_clean": bool(result.get("drc_clean", False)),
                        "unrouted_connections": result.get("unrouted_connections", 0),
                        "clearance_violation_count": result.get("clearance_violation_count", 0),
                        "vias": result.get("vias", 0),
                        "trace_length_mm": result.get("trace_length_mm", 0.0),
                        "execution_time_ms": result.get("execution_time_ms", 0),
                        "auto_applied": False,
                    },
                )
                self._set_state("idle", "Routing finished.", can_discard=self._can_discard)
        except DaemonError as err:
            with self._lock:
                aborted = job_id in self._aborted_job_ids
                if self.active_job_id == job_id:
                    self.active_job_id = None
            if aborted:
                return
            self._restore_or_discard()
            self._emit("host.error", {"code": err.code, "message": err.message})
            prefix = "" if err.code == "PLACEMENT_NETWORK_FAILED" else "Routing failed: "
            self._set_state("error", f"{prefix}{err.message}", can_discard=False)
        except Exception as exc:
            with self._lock:
                aborted = job_id in self._aborted_job_ids
                if self.active_job_id == job_id:
                    self.active_job_id = None
            if aborted:
                return
            self._restore_or_discard()
            self._emit("host.error", {"code": "ROUTE_ERROR", "message": str(exc)})
            self._set_state("error", f"Routing failed: {exc}", can_discard=False)

    def handle_daemon_progress(self, msg: Dict[str, Any]) -> None:
        self._emit(
            "host.progress",
            {
                "stage": msg.get("stage", "routing"),
                "pass": msg.get("pass", 0),
                "unrouted": msg.get("unrouted", 0),
                "clearance_violations": msg.get("clearance_violations", 0),
                "vias": msg.get("vias", 0),
                "trace_length_mm": msg.get("trace_length_mm", 0.0),
                "board_score": msg.get("board_score"),
                "elapsed_seconds": msg.get("elapsed_seconds", 0.0),
                "failures": msg.get("failures"),
            },
        )

    def handle_daemon_checkpoint(self, msg: Dict[str, Any]) -> None:
        if not self.plugin_settings.get("live_preview", True):
            return
        max_hz = max(1, int(self.plugin_settings.get("preview_max_hz", 5)))
        min_interval = 1.0 / max_hz
        content = msg.get("content_utf8")
        fmt = msg.get("format", "kicad_json")
        if not content:
            return
        with self._lock:
            if self.active_job_id is None or self.active_job_id in self._aborted_job_ids:
                return
            now = time.monotonic()
            if (now - self._last_preview_ts) < min_interval:
                return
            self._last_preview_ts = now
            try:
                self.adapter.apply_preview(fmt, content)
                self.has_preview_changes = True
            except Exception as exc:
                self._emit("host.log", {"level": "WARN", "message": f"Preview skipped: {exc}"})

    def handle_daemon_update_available(self, msg: Dict[str, Any]) -> None:
        self._emit(
            "host.update_available",
            {
                "current_version": msg.get("current_version", ""),
                "latest_version": msg.get("latest_version", ""),
                "release_url": msg.get("release_url", ""),
            },
        )

    def handle_daemon_log(self, level: str, message: str) -> None:
        parsed_level = level
        upper = message.upper()
        if " WARN " in f" {upper} " or upper.startswith("WARN"):
            parsed_level = "WARN"
        elif " ERROR " in f" {upper} " or upper.startswith("ERROR"):
            parsed_level = "ERROR"
        self._emit("host.log", {"level": parsed_level, "message": message})
        lowered = message.lower()
        if parsed_level == "WARN" and (
            "layout" in lowered
            or "placement" in lowered
            or "courtyard" in lowered
            or "plugin commit" in lowered
            or "unplaced" in lowered
        ):
            self._set_state(self.state, message)

    def pause_route(self) -> None:
        if self.active_job_id:
            self.daemon.pause(self.active_job_id)
            self._set_state("paused", "Routing paused.")

    def resume_route(self) -> None:
        if self.active_job_id:
            self.daemon.resume(self.active_job_id)
            self._set_state("routing", "Routing resumed...")

    def stop_keep_best(self) -> None:
        if self.active_job_id:
            self._set_state("stopping", "Stopping at next boundary and keeping best checkpoint...")
            self.daemon.soft_cancel(self.active_job_id)

    def abort_route(self) -> None:
        with self._lock:
            job_id = self.active_job_id
            if job_id:
                self._aborted_job_ids.add(job_id)
                self.active_job_id = None
        if job_id:
            self._set_state("stopping", "Aborting routing and restoring original board...")
            try:
                self.daemon.hard_cancel(job_id)
            except Exception:
                # Job may not exist in the daemon yet if aborted during extraction.
                pass
        self._restore_or_discard()
        if job_id:
            self._set_state("idle", "Routing aborted.", can_discard=False)

    def _restore_or_discard(self) -> None:
        with self._lock:
            try:
                if self._initial_snapshot is not None:
                    self.adapter.restore_snapshot(self._initial_snapshot)
                elif self.has_preview_changes:
                    self.adapter.discard_changes()
            finally:
                self.pending_output = None
                self.has_preview_changes = False
                self._initial_snapshot = None
                self._can_discard = False

    def apply_pending(self) -> None:
        with self._lock:
            pending = self.pending_output
        if pending is None:
            return
        fmt, content = pending
        self._set_state("applying", "Applying routed traces and vias to board...")
        try:
            summary = self.adapter.apply_final(fmt, content)
            with self._lock:
                self.pending_output = None
                self.has_preview_changes = False
            self._emit("host.log", {"level": "INFO", "message": f"Applied to board: {summary}"})
            self._set_state("idle", "Applied routed board.", can_apply=False, can_discard=False)
        except Exception as exc:
            self._emit("host.error", {"code": "APPLY_FAILED", "message": str(exc)})
            self._set_state("error", f"Failed to apply result: {exc}")

    def _warn_schematic_board_mismatch(self, extracted: ExtractedDesign) -> None:
        """Warns about parts missing on one side or placed on another page. Never writes files."""
        project_dir = self.board_context.project_dir
        if project_dir is None or not Path(project_dir).is_dir():
            return
        schematic_refs: Dict[str, tuple[str, str]] = {}
        labels: set[str] = set()
        try:
            for sch in Path(project_dir).glob("*.kicad_sch"):
                text = sch.read_text(encoding="utf-8")
                for token in (
                    "hierarchical_label",
                    "global_label",
                    "label",
                ):
                    start = 0
                    needle = f"({token} \""
                    while True:
                        at = text.find(needle, start)
                        if at < 0:
                            break
                        end = text.find('"', at + len(needle))
                        if end < 0:
                            break
                        labels.add(text[at + len(needle) : end])
                        start = end + 1
                pin_at = 0
                while True:
                    at = text.find('(pin "', pin_at)
                    if at < 0:
                        break
                    end = text.find('"', at + 6)
                    if end < 0:
                        break
                    labels.add(text[at + 6 : end])
                    pin_at = end + 1
                refs = _schematic_references(text)
                for ref in refs:
                    schematic_refs.setdefault(ref, (sch.name, sch.name))
                sheet_files = _property_values(text, "Sheetfile")
                sheet_names = _property_values(text, "Sheetname")
                for sheet_file, sheet_name in zip(sheet_files, sheet_names):
                    child = Path(project_dir) / sheet_file
                    if not child.is_file():
                        continue
                    for ref in _schematic_references(child.read_text(encoding="utf-8")):
                        schematic_refs[ref] = (sheet_name, sheet_file)
        except OSError as exc:
            self._emit(
                "host.log",
                {"level": "WARN", "message": f"Could not read the schematic files: {exc}"},
            )
            return
        if not schematic_refs and not labels:
            return
        board_pages: Dict[str, tuple[str, str]] = {}
        try:
            import json

            design = json.loads(extracted.design_content)
            for component in design.get("components") or []:
                ref = str(component.get("reference") or "")
                if not ref:
                    continue
                board_pages[ref] = (
                    str(component.get("sheetName") or ""),
                    str(component.get("sheetFile") or ""),
                )
        except Exception:
            board_pages = {}
        if not board_pages and extracted.kicad_board:
            board_pages = _board_pages_from_pcb(extracted.kicad_board.get("content_utf8") or "")
        for ref, (sheet_name, sheet_file) in board_pages.items():
            if not _placed_reference(ref):
                continue
            part = schematic_refs.get(ref)
            if part is None:
                self._emit(
                    "host.log",
                    {"level": "WARN", "message": f"{ref} is on the board but not on the schematic."},
                )
            elif sheet_file and part[1] and sheet_file != part[1]:
                self._emit(
                    "host.log",
                    {
                        "level": "WARN",
                        "message": (
                            f"{ref} is on board page {sheet_file} but the schematic has it on"
                            f" {part[1]}."
                        ),
                    },
                )
            elif (
                sheet_name
                and part[0]
                and _normalize_page(sheet_name) != _normalize_page(part[0])
            ):
                self._emit(
                    "host.log",
                    {
                        "level": "WARN",
                        "message": (
                            f"{ref} is on board page {sheet_name} but the schematic has it on"
                            f" {part[0]}."
                        ),
                    },
                )
        for ref in schematic_refs:
            if _placed_reference(ref) and ref not in board_pages:
                self._emit(
                    "host.log",
                    {
                        "level": "WARN",
                        "message": f"{ref} is on the schematic but not on the board.",
                    },
                )

    def discard_pending(self) -> None:
        self._restore_or_discard()
        self._emit("host.log", {"level": "INFO", "message": "Restored original board."})
        self._set_state("idle", "Restored original board.", can_discard=False)


def _placed_reference(reference: str) -> bool:
    return bool(reference) and reference[0].isalpha() and not reference.startswith("#")


def _normalize_page(name: str) -> str:
    value = name.strip()
    if value.startswith("/"):
        value = value[1:]
    if value.endswith("/"):
        value = value[:-1]
    return value


def _property_values(text: str, name: str) -> list[str]:
    values: list[str] = []
    needle = f'(property "{name}" "'
    start = 0
    while True:
        at = text.find(needle, start)
        if at < 0:
            break
        begin = at + len(needle)
        end = text.find('"', begin)
        if end < 0:
            break
        values.append(text[begin:end])
        start = end + 1
    return values


def _without_library_symbols(text: str) -> str:
    """Drops the lib_symbols block, whose Reference properties are only prefixes such as "C"."""
    start = text.find("(lib_symbols")
    if start < 0:
        return text
    depth = 0
    quoted = False
    escaped = False
    for index in range(start, len(text)):
        char = text[index]
        if quoted:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                quoted = False
        elif char == '"':
            quoted = True
        elif char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
            if depth == 0:
                return text[:start] + text[index + 1 :]
    return text


def _schematic_references(text: str) -> list[str]:
    body = _without_library_symbols(text)
    return [ref for ref in _property_values(body, "Reference") if _placed_reference(ref)]


def _board_pages_from_pcb(text: str) -> Dict[str, tuple[str, str]]:
    pages: Dict[str, tuple[str, str]] = {}
    start = 0
    while True:
        at = text.find("(footprint", start)
        if at < 0:
            break
        end = text.find("(footprint", at + 10)
        block = text[at:] if end < 0 else text[at:end]
        refs = _property_values(block, "Reference")
        if refs:
            sheet_name = ""
            sheet_file = ""
            name_at = block.find('(sheetname "')
            if name_at >= 0:
                name_end = block.find('"', name_at + 12)
                sheet_name = block[name_at + 12 : name_end]
            file_at = block.find('(sheetfile "')
            if file_at >= 0:
                file_end = block.find('"', file_at + 12)
                sheet_file = block[file_at + 12 : file_end]
            pages[refs[0]] = (sheet_name, sheet_file)
        start = at + 10
    return pages


def plugin_git_commit() -> str:
    """Returns the git commit of the plugin checkout, or unknown."""
    start = Path(__file__).resolve()
    for parent in [start.parent, *start.parents]:
        git_dir = parent / ".git"
        if git_dir.exists():
            try:
                output = subprocess.check_output(
                    ["git", "-C", str(parent), "rev-parse", "HEAD"],
                    text=True,
                    stderr=subprocess.DEVNULL,
                )
                return output.strip() or "unknown"
            except (OSError, subprocess.CalledProcessError):
                return "unknown"
    return "unknown"
