# Freerouting Plugin UI Bridge Protocol (v1)

This document defines the universal loopback HTTP + WebSocket protocol spoken between any EDA plugin host (KiCad, Autodesk Fusion, Altium Designer) and the Shared Web UI (`integrations/shared/web-ui/`).

Because every host serves the identical Web UI bundle over `http://127.0.0.1:<ephemeral_port>/?token=<token>`, the frontend requires **zero** EDA-specific JavaScript shims.

---

## 1. Transport & Security

- **Bind address:** `127.0.0.1:0` (IPv4 loopback only, ephemeral port).
- **Authentication:** A cryptographically random per-session token (`token=<hex>`) is passed in the query string when opening the UI and sent as `?token=<hex>` on the WebSocket URL (`ws://127.0.0.1:<port>/ws?token=<hex>`). Requests without a valid token receive `401 Unauthorized` (HTTP) or immediate close `1008` (WebSocket).
- **Header validation:** HTTP/WebSocket upgrade requests validate that `Host` is `127.0.0.1:<port>` or `localhost:<port>` and `Origin` (if present) matches `http://127.0.0.1:<port>` or `http://localhost:<port>`.
- **Lifecycle:** When all WebSocket clients disconnect, the host starts a short grace timer (e.g. `10 s`, cancelled if the user refreshes and reconnects) before shutting down the daemon and exiting cleanly.

---

## 2. Routing Session State Machine

```text
idle ──(route.start)──▶ extracting ──▶ routing ◀──(route.pause / route.resume)──▶ paused
                                           │
                          (completed or route.stop_keep_best)
                                           ▼
                                     pending_apply ──(route.apply)──▶ applied (returns to idle)
                                           │
                                    (route.discard)
                                           ▼
                                       discarded (returns to idle)
```

---

## 3. Host -> UI Messages

Every WebSocket frame is a single JSON object with `"type"` and `"payload"`.

### `host.init`
Sent immediately on WebSocket connection (and whenever the board context refreshes):
```json
{
  "type": "host.init",
  "payload": {
    "protocol_version": 1,
    "host_eda": "KiCad",
    "host_version": "10.0.2",
    "freerouting_version": "2.7.0",
    "theme": "dark",
    "state": "idle",
    "board": {
      "name": "my_board",
      "layers": [
        { "index": 0, "name": "F.Cu", "type": "signal" },
        { "index": 1, "name": "B.Cu", "type": "signal" }
      ],
      "nets": ["GND", "VCC", "SDA", "SCL"],
      "components": ["U1", "R1", "C1"],
      "selected_nets": ["SDA", "SCL"],
      "selected_components": ["U1"]
    },
    "router_settings_schema": { "type": "object", "properties": {} },
    "router_settings_defaults": {},
    "saved_settings": {},
    "plugin_settings": {
      "dev_mode": false,
      "live_preview": true,
      "preview_max_hz": 5
    }
  }
}
```

### `host.state`
```json
{
  "type": "host.state",
  "payload": {
    "state": "routing",
    "message": "Routing in progress...",
    "can_apply": false,
    "can_discard": false
  }
}
```
Supported `state` values: `"idle"`, `"extracting"`, `"routing"`, `"paused"`, `"stopping"`, `"pending_apply"`, `"applying"`, `"error"`.

### `host.progress`
Forwarded from daemon `progress` events:
```json
{
  "type": "host.progress",
  "payload": {
    "stage": "routing",
    "pass": 2,
    "unrouted": 4,
    "clearance_violations": 0,
    "vias": 12,
    "trace_length_mm": 84.5,
    "board_score": 1234.5,
    "elapsed_seconds": 3.4,
    "failures": { "total": 1, "by_type": { "CLEARANCE": 1 } }
  }
}
```

### `host.completed`
Sent when routing finishes or unwinds from `soft_cancel` with a buffered result ready for **Apply** / **Discard**:
```json
{
  "type": "host.completed",
  "payload": {
    "status": "completed",
    "completed": true,
    "drc_clean": true,
    "unrouted_connections": 0,
    "clearance_violation_count": 0,
    "vias": 12,
    "trace_length_mm": 84.5,
    "execution_time_ms": 3420,
    "auto_applied": false
  }
}
```

### `host.update_available`
Optional non-blocking notification emitted when `plugin.check_for_updates` is `true` and a newer stable release is detected:
```json
{
  "type": "host.update_available",
  "payload": {
    "current_version": "v2.7.0",
    "latest_version": "v2.7.1",
    "release_url": "https://github.com/freerouting/freerouting/releases/tag/v2.7.1"
  }
}
```

### `host.log`
```json
{
  "type": "host.log",
  "payload": {
    "level": "INFO",
    "message": "Pass #1 completed with 4 unrouted connections."
  }
}
```

### `host.error`
```json
{
  "type": "host.error",
  "payload": {
    "code": "IPC_DISABLED",
    "message": "KiCad IPC API is not enabled.",
    "details": "Open Preferences > Plugins > Enable KiCad API and restart KiCad."
  }
}
```

### `host.diagnostics`
Response to `diagnostics.export`:
```json
{
  "type": "host.diagnostics",
  "payload": {
    "bundle": {
      "host_eda": "KiCad",
      "freerouting_version": "2.7.0",
      "state": "idle",
      "recent_logs": []
    }
  }
}
```

---

## 4. UI -> Host Messages

| `type` | `payload` | Description |
| :--- | :--- | :--- |
| `ui.ready` | `{}` | Sent after WebSocket connects; triggers `host.init` (plus any buffered `update_available`). |
| `route.start` | `{ "settings": {...}, "routing_scope": { "mode": "all" \| "selected", "include_net_names": [...], "include_component_refs": [...], "lock_unscoped_traces": true } }` | Starts routing with current settings and optional scope. |
| `route.pause` | `{}` | Pauses active routing job at next pass/item boundary. |
| `route.resume` | `{}` | Resumes paused routing job. |
| `route.stop_keep_best` | `{}` | Sends `soft_cancel` to daemon and moves to `pending_apply` with best checkpoint. |
| `route.abort` | `{}` | Sends `hard_cancel` to daemon and discards any preview changes. |
| `route.apply` | `{}` | Commits pending routed traces/vias to the host EDA board. |
| `route.discard` | `{}` | Discards pending routed result and reverts any live preview changes on the EDA board. |
| `settings.save` | `{ "settings": {...} }` | Persists project `freerouting.json` settings without starting a route. |
| `settings.reset` | `{}` | Resets persisted project settings back to `router_settings_defaults`. |
| `diagnostics.export` | `{}` | Requests `host.diagnostics` bundle for clipboard copy / support triage. |
