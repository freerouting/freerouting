"""Pure-stdlib loopback HTTP + WebSocket host for integrations/shared/web-ui."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import mimetypes
import os
import secrets
import shutil
import socket
import struct
import subprocess
import sys
import threading
import urllib.parse
import webbrowser
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Set

_WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def find_chromium_app_binary() -> Optional[str]:
    """Finds a Chromium-based browser supporting --app=<url> without external deps."""
    candidates: List[str] = []
    if sys.platform.startswith("win"):
        pf = os.environ.get("ProgramFiles", r"C:\Program Files")
        pf86 = os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")
        local = os.environ.get("LOCALAPPDATA", "")
        candidates.extend(
            [
                rf"{pf86}\Microsoft\Edge\Application\msedge.exe",
                rf"{pf}\Microsoft\Edge\Application\msedge.exe",
                rf"{pf}\Google\Chrome\Application\chrome.exe",
                rf"{pf86}\Google\Chrome\Application\chrome.exe",
                rf"{local}\Google\Chrome\Application\chrome.exe",
                rf"{pf}\BraveSoftware\Brave-Browser\Application\brave.exe",
            ]
        )
        for cmd in ("msedge", "chrome", "chromium", "brave"):
            w = shutil.which(cmd)
            if w:
                candidates.append(w)
    elif sys.platform == "darwin":
        candidates.extend(
            [
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
                "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser",
                "/Applications/Chromium.app/Contents/MacOS/Chromium",
            ]
        )
    else:
        for cmd in (
            "google-chrome",
            "chromium",
            "chromium-browser",
            "microsoft-edge",
            "brave-browser",
        ):
            w = shutil.which(cmd)
            if w:
                candidates.append(w)

    for path in candidates:
        if path and Path(path).is_file():
            return path
    return None


def launch_ui_url(url: str, ui_mode: str = "auto") -> str:
    """Opens the Shared Web UI URL according to ``ui_mode`` ('docked', 'app_window', 'browser').

    Returns the effective mode used.
    """
    mode = (ui_mode or "auto").strip().lower().replace("-", "_")
    if mode == "docked":
        return "docked"

    if mode in ("auto", "app_window"):
        browser_bin = find_chromium_app_binary()
        if browser_bin:
            popen_kwargs: Dict[str, Any] = {
                "stdout": subprocess.DEVNULL,
                "stderr": subprocess.DEVNULL,
            }
            if sys.platform.startswith("win"):
                popen_kwargs["creationflags"] = getattr(subprocess, "DETACHED_PROCESS", 0x00000008)
            else:
                popen_kwargs["start_new_session"] = True
            subprocess.Popen(
                [browser_bin, f"--app={url}", "--window-size=925,970"],
                **popen_kwargs,
            )
            return "app_window"

    webbrowser.open(url, new=1)
    return "browser"


def focus_existing_app_window(title_prefix: str = "Freerouting") -> bool:
    """Brings an existing Freerouting companion window to the foreground on Windows."""
    if sys.platform != "win32":
        return False
    try:
        import ctypes

        user32 = ctypes.windll.user32
        matched: list[int] = []
        enum_proc_type = ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)

        def _cb(hwnd: int, _lparam: int) -> bool:
            if not user32.IsWindowVisible(hwnd):
                return True
            length = user32.GetWindowTextLengthW(hwnd)
            if length <= 0:
                return True
            buf = ctypes.create_unicode_buffer(length + 1)
            user32.GetWindowTextW(hwnd, buf, length + 1)
            if buf.value.startswith(title_prefix):
                matched.append(hwnd)
                return False
            return True

        user32.EnumWindows(enum_proc_type(_cb), 0)
        if matched:
            hwnd = matched[0]
            user32.ShowWindow(hwnd, 9)  # SW_RESTORE
            user32.SetForegroundWindow(hwnd)
            return True
    except Exception:
        # Window focusing via Win32 EnumWindows is best-effort; caller falls back to browser/app launch.
        return False
    return False


def try_focus_running_instance(lock_file: Path, ui_mode: str = "app_window") -> bool:
    """Checks an instance lockfile; focuses existing UI if alive, else removes stale lock."""
    import urllib.request

    if not lock_file.is_file():
        return False
    try:
        info = json.loads(lock_file.read_text(encoding="utf-8"))
        port = int(info["port"])
        token = str(info["token"])
        url = (
            f"http://127.0.0.1:{port}/focus?token={urllib.parse.quote(token)}"
            f"&ui_mode={urllib.parse.quote(ui_mode)}"
        )
        with urllib.request.urlopen(url, timeout=1.5) as resp:
            if resp.status == 200:
                return True
    except Exception:
        try:
            lock_file.unlink(missing_ok=True)
        except OSError:
            # Best-effort stale lockfile cleanup before launching a fresh UI instance.
            pass
    return False


class _WebSocketClient:
    """Minimal RFC 6455 text-frame WebSocket connection."""

    def __init__(self, sock: socket.socket):
        self.sock = sock
        self._send_lock = threading.Lock()
        self.closed = False

    def send_text(self, text: str) -> None:
        if self.closed:
            return
        payload = text.encode("utf-8")
        header = bytearray()
        header.append(0x81)  # FIN + text frame
        length = len(payload)
        if length < 126:
            header.append(length)
        elif length < 65536:
            header.append(126)
            header.extend(struct.pack("!H", length))
        else:
            header.append(127)
            header.extend(struct.pack("!Q", length))
        with self._send_lock:
            self.sock.sendall(bytes(header) + payload)

    def send_pong(self, payload: bytes) -> None:
        if self.closed:
            return
        frame = bytearray([0x8A, len(payload) & 0x7F]) + payload
        with self._send_lock:
            self.sock.sendall(bytes(frame))

    def read_text(self) -> Optional[str]:
        while not self.closed:
            first_two = self._recv_exact(2)
            if not first_two:
                return None
            b1, b2 = first_two[0], first_two[1]
            opcode = b1 & 0x0F
            masked = bool(b2 & 0x80)
            length = b2 & 0x7F

            if length == 126:
                ext = self._recv_exact(2)
                if not ext:
                    return None
                length = struct.unpack("!H", ext)[0]
            elif length == 127:
                ext = self._recv_exact(8)
                if not ext:
                    return None
                length = struct.unpack("!Q", ext)[0]

            mask_key = self._recv_exact(4) if masked else b""
            if masked and len(mask_key) < 4:
                return None

            data = self._recv_exact(length) if length > 0 else b""
            if len(data) < length:
                return None

            if masked:
                data = bytes(b ^ mask_key[i % 4] for i, b in enumerate(data))

            if opcode == 0x8:  # close
                self.close()
                return None
            if opcode == 0x9:  # ping
                self.send_pong(data)
                continue
            if opcode == 0xA:  # pong
                continue
            if opcode in (0x1, 0x0):
                return data.decode("utf-8", errors="replace")
        return None

    def _recv_exact(self, n: int) -> bytes:
        buf = bytearray()
        while len(buf) < n:
            try:
                chunk = self.sock.recv(n - len(buf))
            except OSError:
                return b""
            if not chunk:
                return b""
            buf.extend(chunk)
        return bytes(buf)

    def close(self) -> None:
        if self.closed:
            return
        self.closed = True
        try:
            self.sock.close()
        except OSError:
            # Socket may already be closed or reset by the browser client.
            pass


class WebUiHost:
    """Loopback HTTP + WebSocket server hosting integrations/shared/web-ui."""

    def __init__(
        self,
        web_ui_dir: Path,
        on_ui_message: Callable[[str, Dict[str, Any]], None],
        *,
        dev_mode: bool = False,
        on_idle_disconnect: Optional[Callable[[], None]] = None,
        disconnect_grace_s: float = 10.0,
    ):
        self.web_ui_dir = Path(web_ui_dir).resolve()
        self.on_ui_message = on_ui_message
        self.dev_mode = dev_mode
        self.on_idle_disconnect = on_idle_disconnect
        self.disconnect_grace_s = disconnect_grace_s
        self.token = secrets.token_hex(24)

        self._clients_lock = threading.Lock()
        self._clients: Set[_WebSocketClient] = set()
        self._grace_timer: Optional[threading.Timer] = None
        self._server: Optional[ThreadingHTTPServer] = None
        self._thread: Optional[threading.Thread] = None
        self.port: int = 0

    @property
    def url(self) -> str:
        return f"http://127.0.0.1:{self.port}/?token={self.token}"

    def start(self) -> str:
        host_ref = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
                pass

            def _is_valid_host_and_origin(self) -> bool:
                expected_hosts = {f"127.0.0.1:{host_ref.port}", f"localhost:{host_ref.port}"}
                host_hdr = (self.headers.get("Host") or "").strip().lower()
                if host_hdr not in expected_hosts:
                    return False
                origin_hdr = (self.headers.get("Origin") or "").strip().lower()
                if origin_hdr:
                    parsed = urllib.parse.urlparse(origin_hdr)
                    if parsed.netloc not in expected_hosts:
                        return False
                return True

            def _is_authorized(self, query_params: Dict[str, List[str]]) -> bool:
                q_tok = (query_params.get("token") or [""])[0]
                if q_tok and hmac.compare_digest(q_tok, host_ref.token):
                    return True
                cookie_hdr = self.headers.get("Cookie") or ""
                for part in cookie_hdr.split(";"):
                    name, _, val = part.strip().partition("=")
                    if name == "fr_token" and val and hmac.compare_digest(val, host_ref.token):
                        return True
                # Same-origin static asset subresources (CSS/JS/images) loaded from index.html
                referrer_hdr = self.headers.get("Refer" + "er") or ""
                if referrer_hdr:
                    ref_q = urllib.parse.parse_qs(urllib.parse.urlparse(referrer_hdr).query)
                    r_tok = (ref_q.get("token") or [""])[0]
                    if r_tok and hmac.compare_digest(r_tok, host_ref.token):
                        return True
                return False

            def do_GET(self) -> None:  # noqa: N802
                if not self._is_valid_host_and_origin():
                    self.send_error(HTTPStatus.FORBIDDEN, "Invalid Host or Origin")
                    return

                parsed = urllib.parse.urlparse(self.path)
                query = urllib.parse.parse_qs(parsed.query)

                if parsed.path == "/ws":
                    q_tok = (query.get("token") or [""])[0]
                    if not hmac.compare_digest(q_tok, host_ref.token):
                        self.send_error(HTTPStatus.UNAUTHORIZED, "Invalid token")
                        return
                    self._handle_ws_upgrade()
                    return

                if parsed.path == "/focus":
                    q_tok = (query.get("token") or [""])[0]
                    if not hmac.compare_digest(q_tok, host_ref.token):
                        self.send_error(HTTPStatus.UNAUTHORIZED, "Invalid token")
                        return
                    with host_ref._clients_lock:
                        has_clients = len(host_ref._clients) > 0
                    if has_clients:
                        focus_existing_app_window()
                        host_ref.broadcast("host.focus", {})
                    else:
                        ui_mode = (query.get("ui_mode") or ["app_window"])[0]
                        launch_ui_url(host_ref.url, ui_mode=ui_mode)
                    body = b'{"focused":true}'
                    self.send_response(HTTPStatus.OK)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                    return

                if parsed.path == "/favicon.ico":
                    rel_path = "assets/favicon.ico"
                else:
                    if not self._is_authorized(query):
                        self.send_error(HTTPStatus.UNAUTHORIZED, "Missing or invalid token")
                        return
                    rel_path = parsed.path.lstrip("/") or "index.html"
                ui_root = host_ref.web_ui_dir.resolve()
                target = (ui_root / rel_path).resolve()
                if not target.is_relative_to(ui_root) or not target.is_file():
                    self.send_error(HTTPStatus.NOT_FOUND, "Not found")
                    return

                content = target.read_bytes()
                ctype, _ = mimetypes.guess_type(str(target))
                if target.suffix == ".js" or target.suffix == ".mjs":
                    ctype = "application/javascript; charset=utf-8"
                elif target.suffix == ".css":
                    ctype = "text/css; charset=utf-8"
                elif target.suffix == ".html":
                    ctype = "text/html; charset=utf-8"
                elif ctype is None:
                    ctype = "application/octet-stream"

                self.send_response(HTTPStatus.OK)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(content)))
                q_tok = (query.get("token") or [""])[0]
                if q_tok and hmac.compare_digest(q_tok, host_ref.token):
                    self.send_header(
                        "Set-Cookie",
                        f"fr_token={host_ref.token}; Path=/; HttpOnly; SameSite=Strict",
                    )
                if host_ref.dev_mode:
                    self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(content)

            def _handle_ws_upgrade(self) -> None:
                ws_key = self.headers.get("Sec-WebSocket-Key")
                if not ws_key:
                    self.send_error(HTTPStatus.BAD_REQUEST, "Missing Sec-WebSocket-Key")
                    return

                accept_raw = (ws_key.strip() + _WS_GUID).encode("ascii")
                accept_val = base64.b64encode(hashlib.sha1(accept_raw).digest()).decode("ascii")

                self.send_response(HTTPStatus.SWITCHING_PROTOCOLS)
                self.send_header("Upgrade", "websocket")
                self.send_header("Connection", "Upgrade")
                self.send_header("Sec-WebSocket-Accept", accept_val)
                self.end_headers()
                self.wfile.flush()

                client = _WebSocketClient(self.connection)
                host_ref._register_client(client)
                try:
                    while True:
                        raw_msg = client.read_text()
                        if raw_msg is None:
                            break
                        try:
                            msg = json.loads(raw_msg)
                        except json.JSONDecodeError:
                            continue
                        msg_type = msg.get("type")
                        payload = msg.get("payload") or {}
                        if isinstance(msg_type, str):
                            try:
                                host_ref.on_ui_message(msg_type, payload)
                            except Exception as exc:
                                host_ref.broadcast(
                                    "host.error",
                                    {
                                        "code": "HOST_HANDLER_ERROR",
                                        "message": f"Error handling '{msg_type}'",
                                        "details": str(exc),
                                    },
                                )
                finally:
                    host_ref._unregister_client(client)

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self._server.daemon_threads = True
        self.port = self._server.server_address[1]
        self._thread = threading.Thread(
            target=self._server.serve_forever, name="fr-webui-http", daemon=True
        )
        self._thread.start()
        return self.url

    def _register_client(self, client: _WebSocketClient) -> None:
        with self._clients_lock:
            if self._grace_timer is not None:
                self._grace_timer.cancel()
                self._grace_timer = None
            self._clients.add(client)

    def _unregister_client(self, client: _WebSocketClient) -> None:
        client.close()
        with self._clients_lock:
            self._clients.discard(client)
            no_clients = len(self._clients) == 0
            if no_clients and self.on_idle_disconnect is not None and self.disconnect_grace_s > 0:
                if self._grace_timer is not None:
                    self._grace_timer.cancel()
                self._grace_timer = threading.Timer(
                    self.disconnect_grace_s, self._fire_idle_disconnect
                )
                self._grace_timer.daemon = True
                self._grace_timer.start()

    def _fire_idle_disconnect(self) -> None:
        with self._clients_lock:
            if self._clients:
                return
        if self.on_idle_disconnect is not None:
            self.on_idle_disconnect()

    def broadcast(self, msg_type: str, payload: Dict[str, Any]) -> None:
        frame = json.dumps({"type": msg_type, "payload": payload})
        dead: List[_WebSocketClient] = []
        with self._clients_lock:
            clients = list(self._clients)
        for c in clients:
            try:
                c.send_text(frame)
            except OSError:
                dead.append(c)
        if dead:
            for c in dead:
                self._unregister_client(c)

    def stop(self) -> None:
        with self._clients_lock:
            if self._grace_timer is not None:
                self._grace_timer.cancel()
                self._grace_timer = None
            clients = list(self._clients)
            self._clients.clear()
        for c in clients:
            c.close()
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()
            self._server = None
