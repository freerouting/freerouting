"""Persistent NDJSON stdio client for the freerouting-cli daemon."""

from __future__ import annotations

import collections
import json
import subprocess
import sys
import threading
import uuid
from concurrent.futures import Future
from pathlib import Path
from typing import Any, Callable, Deque, Dict, List, Optional


class DaemonError(RuntimeError):
    """Raised when the daemon returns an error frame or exits unexpectedly."""

    def __init__(self, code: str, message: str):
        super().__init__(f"{code}: {message}")
        self.code = code
        self.message = message


class DaemonClient:
    """Manages a persistent ``freerouting-cli --cli.daemon=stdio`` subprocess."""

    def __init__(
        self,
        cli_path: Path,
        *,
        check_for_updates: bool = True,
        on_progress: Optional[Callable[[Dict[str, Any]], None]] = None,
        on_checkpoint: Optional[Callable[[Dict[str, Any]], None]] = None,
        on_update_available: Optional[Callable[[Dict[str, Any]], None]] = None,
        on_log: Optional[Callable[[str, str], None]] = None,
    ):
        self.cli_path = Path(cli_path)
        self.check_for_updates = check_for_updates
        self.on_progress = on_progress
        self.on_checkpoint = on_checkpoint
        self.on_update_available = on_update_available
        self.on_log = on_log

        self._proc: Optional[subprocess.Popen[str]] = None
        self._write_lock = threading.Lock()
        self._pending_lock = threading.Lock()
        self._pending: Dict[str, Future[Dict[str, Any]]] = {}
        self._ready_future: Optional[Future[Dict[str, Any]]] = None
        self._stderr_lines: Deque[str] = collections.deque(maxlen=400)
        self.ready_info: Optional[Dict[str, Any]] = None
        self.update_info: Optional[Dict[str, Any]] = None

    def start(self, timeout_s: float = 15.0) -> Dict[str, Any]:
        """Spawns the daemon process and waits for the ``ready`` handshake."""
        if self._proc is not None and self._proc.poll() is None and self.ready_info is not None:
            return self.ready_info

        cmd: List[str]
        if self.cli_path.suffix.lower() == ".jar":
            cmd = ["java", "-jar", str(self.cli_path)]
        else:
            cmd = [str(self.cli_path)]
        cmd.append("--cli.daemon=stdio")
        if not self.check_for_updates:
            cmd.append("--plugin.check_for_updates=false")

        popen_kwargs: Dict[str, Any] = {
            "stdin": subprocess.PIPE,
            "stdout": subprocess.PIPE,
            "stderr": subprocess.PIPE,
            "text": True,
            "encoding": "utf-8",
            "errors": "replace",
            "bufsize": 1,
        }
        if sys.platform.startswith("win"):
            popen_kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000)

        self._ready_future = Future()
        self._proc = subprocess.Popen(cmd, **popen_kwargs)

        threading.Thread(target=self._read_stdout_loop, name="fr-daemon-stdout", daemon=True).start()
        threading.Thread(target=self._read_stderr_loop, name="fr-daemon-stderr", daemon=True).start()

        self.ready_info = self._ready_future.result(timeout=timeout_s)
        return self.ready_info

    @property
    def is_running(self) -> bool:
        return self._proc is not None and self._proc.poll() is None

    def recent_stderr(self) -> List[str]:
        return list(self._stderr_lines)

    def _next_id(self, prefix: str = "req") -> str:
        return f"{prefix}-{uuid.uuid4().hex[:10]}"

    def _send_frame(self, payload: Dict[str, Any]) -> None:
        if self._proc is None or self._proc.stdin is None or self._proc.poll() is not None:
            raise DaemonError("DAEMON_NOT_RUNNING", "freerouting-cli daemon is not running.")
        line = json.dumps(payload, separators=(",", ":")) + "\n"
        with self._write_lock:
            self._proc.stdin.write(line)
            self._proc.stdin.flush()

    def request(
        self,
        command_type: str,
        payload: Optional[Dict[str, Any]] = None,
        *,
        request_id: Optional[str] = None,
        timeout_s: Optional[float] = 30.0,
    ) -> Dict[str, Any]:
        req_id = request_id or self._next_id(command_type)
        frame = dict(payload or {})
        frame["type"] = command_type
        frame["id"] = req_id

        fut: Future[Dict[str, Any]] = Future()
        with self._pending_lock:
            self._pending[req_id] = fut

        try:
            self._send_frame(frame)
            return fut.result(timeout=timeout_s)
        finally:
            with self._pending_lock:
                self._pending.pop(req_id, None)

    def ping(self, timeout_s: float = 5.0) -> Dict[str, Any]:
        return self.request("ping", timeout_s=timeout_s)

    def get_schema(self, timeout_s: float = 10.0) -> Dict[str, Any]:
        return self.request("get_schema", timeout_s=timeout_s)

    def pause(self, target_id: str, timeout_s: float = 5.0) -> Dict[str, Any]:
        return self.request("pause", {"target_id": target_id}, timeout_s=timeout_s)

    def resume(self, target_id: str, timeout_s: float = 5.0) -> Dict[str, Any]:
        return self.request("resume", {"target_id": target_id}, timeout_s=timeout_s)

    def soft_cancel(self, target_id: str, timeout_s: float = 5.0) -> Dict[str, Any]:
        return self.request("soft_cancel", {"target_id": target_id}, timeout_s=timeout_s)

    def hard_cancel(self, target_id: str, timeout_s: float = 5.0) -> Dict[str, Any]:
        return self.request("hard_cancel", {"target_id": target_id}, timeout_s=timeout_s)

    def route(
        self,
        route_payload: Dict[str, Any],
        *,
        job_id: Optional[str] = None,
        timeout_s: Optional[float] = None,
    ) -> Dict[str, Any]:
        return self.request("route", route_payload, request_id=job_id, timeout_s=timeout_s)

    def shutdown(self, cancel_mode: str = "hard", timeout_s: float = 5.0) -> None:
        if self._proc is None:
            return
        if self._proc.poll() is None:
            try:
                self.request("shutdown", {"cancel_mode": cancel_mode}, timeout_s=timeout_s)
            except Exception:
                # Best-effort graceful shutdown; fall through to process wait/terminate.
                pass
            try:
                self._proc.wait(timeout=timeout_s)
            except subprocess.TimeoutExpired:
                self._proc.terminate()
                try:
                    self._proc.wait(timeout=2.0)
                except subprocess.TimeoutExpired:
                    self._proc.kill()
        self._proc = None

    def _read_stdout_loop(self) -> None:
        assert self._proc is not None and self._proc.stdout is not None
        try:
            for raw_line in self._proc.stdout:
                line = raw_line.strip()
                if not line:
                    continue
                try:
                    msg = json.loads(line)
                except json.JSONDecodeError:
                    continue
                self._dispatch_message(msg)
        finally:
            eof_err = DaemonError("DAEMON_EXITED", "freerouting-cli daemon closed stdout.")
            if self._ready_future is not None and not self._ready_future.done():
                self._ready_future.set_exception(eof_err)
            with self._pending_lock:
                for fut in self._pending.values():
                    if not fut.done():
                        fut.set_exception(eof_err)
                self._pending.clear()

    def _read_stderr_loop(self) -> None:
        assert self._proc is not None and self._proc.stderr is not None
        for raw_line in self._proc.stderr:
            line = raw_line.rstrip("\r\n")
            if line:
                self._stderr_lines.append(line)
                if self.on_log is not None:
                    level = "INFO"
                    upper = line.upper()
                    if " WARN " in f" {upper} " or "WARNING" in upper:
                        level = "WARN"
                    elif " ERROR " in f" {upper} ":
                        level = "ERROR"
                    self.on_log(level, line)

    def _dispatch_message(self, msg: Dict[str, Any]) -> None:
        msg_type = msg.get("type")
        req_id = msg.get("id")

        if msg_type == "ready":
            if self._ready_future is not None and not self._ready_future.done():
                self._ready_future.set_result(msg)
            return

        if msg_type == "update_available":
            self.update_info = msg
            if self.on_update_available is not None:
                self.on_update_available(msg)
            return

        if msg_type == "progress":
            if self.on_progress is not None:
                self.on_progress(msg)
            return

        if msg_type == "checkpoint":
            if self.on_checkpoint is not None:
                self.on_checkpoint(msg)
            return

        if req_id is not None:
            with self._pending_lock:
                fut = self._pending.get(req_id)
            if fut is not None and not fut.done():
                if msg_type == "error":
                    fut.set_exception(
                        DaemonError(
                            str(msg.get("code", "DAEMON_ERROR")),
                            str(msg.get("message", "Unknown daemon error")),
                        )
                    )
                else:
                    fut.set_result(msg)

    def __enter__(self) -> "DaemonClient":
        self.start()
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self.shutdown()
