# `freerouting-cli` Daemon & IPC Protocol (v1)

The `freerouting-cli` daemon mode provides a persistent, zero-disk, bidirectional NDJSON IPC transport over `stdin`/`stdout` (`--cli.daemon=stdio`) or Windows Named Pipes (`--cli.daemon=pipe --cli.daemon_pipe=<name>`).

## Starting the Daemon

```bash
# Cross-platform stdio mode (logs automatically redirected to stderr)
freerouting-cli --cli.daemon=stdio

# Windows Named Pipe mode (\\.\pipe\freerouting-cli)
freerouting-cli.exe --cli.daemon=pipe --cli.daemon_pipe=freerouting-cli
```

## Framing

- UTF-8 Newline-Delimited JSON (`\n`-terminated, `\r\n` tolerated on input).
- Maximum incoming frame size defaults to 64 MiB (`--cli.daemon_max_frame_bytes`).

## Handshake & Control Messages

- **On connect (`Daemon -> Client`):**
  ```json
  {"type":"ready","protocol_version":1,"freerouting_version":"2.7.0","transport":"stdio","capabilities":["route","drc","pause","resume","soft_cancel","hard_cancel","checkpoints","routing_scope","ses","kicad_json","fusion_scr","schema","update_check"]}
  ```
- **Schema Introspection (`Client -> Daemon` -> `Daemon -> Client`):**
  Returns the build-time JSON Schema and defaults for `RouterSettings` and `PluginSettings` (embedded from `META-INF/freerouting/router-settings-schema.json`):
  ```json
  {"type":"get_schema","id":"s1"}
  {"type":"schema","id":"s1","protocol_version":1,"freerouting_version":"2.7.0","schema_version":1,"router_settings_schema":{...},"router_settings_defaults":{...},"plugin_settings_schema":{...},"plugin_settings_defaults":{...}}
  ```
- **Asynchronous Update Notification (`Daemon -> Client`, optional):**
  Emitted once if `plugin.check_for_updates` is `true`, an internet connection is available, and GitHub Releases reports a strictly newer semantic version:
  ```json
  {"type":"update_available","current_version":"v2.7.0","latest_version":"v2.7.1","release_url":"https://github.com/freerouting/freerouting/releases/tag/v2.7.1"}
  ```
- **Ping (`Client -> Daemon` -> `Daemon -> Client`):**
  ```json
  {"type":"ping","id":"p1"}
  {"type":"pong","id":"p1","busy":false,"paused":false}
  ```
- **Pause / Resume (`Client -> Daemon` -> `Daemon -> Client`):**
  Pauses or resumes the active routing job cooperatively at the next pass/item boundary without losing board state:
  ```json
  {"type":"pause","id":"pa1","target_id":"job-1"}
  {"type":"ack","id":"pa1","command":"pause","target_id":"job-1","accepted":true}
  {"type":"resume","id":"re1","target_id":"job-1"}
  {"type":"ack","id":"re1","command":"resume","target_id":"job-1","accepted":true}
  ```
- **Two-stage cancellation (`Client -> Daemon` -> `Daemon -> Client`):**
  - `soft_cancel`: unwinds at the current pass/item boundary and serializes the best checkpoint in the final `result`.
  - `hard_cancel`: aborts immediately with empty `outputs`.
  ```json
  {"type":"soft_cancel","id":"c1","target_id":"job-1"}
  {"type":"ack","id":"c1","command":"soft_cancel","target_id":"job-1","accepted":true}
  ```
- **Shutdown (`Client -> Daemon`):**
  ```json
  {"type":"shutdown","id":"s1","cancel_mode":"hard"}
  ```

## `route` Request & Streaming Events

1. **Request (`Client -> Daemon`):**
   ```json
   {
     "type": "route",
     "id": "job-1",
     "design": { "name": "board.dsn", "content_utf8": "(pcb ...)" },
     "rules": { "name": "board.rules", "content_utf8": "..." },
     "session": { "name": "board.ses", "content_utf8": "..." },
     "kicad_project": { "name": "board.kicad_pro", "content_utf8": "..." },
     "kicad_design_rules": { "name": "board.kicad_dru", "content_utf8": "..." },
     "kicad_board": { "name": "board.kicad_pcb", "content_utf8": "..." },
     "settings": { "autorouter": { "max_passes": 10 } },
     "routing_scope": {
       "include_net_names": ["SDA", "SCL"],
       "include_component_refs": ["U1"],
       "lock_unscoped_traces": true
     },
     "options": {
       "output_format": "auto",
       "checkpoint_format": "auto",
       "encoding": "utf8",
       "run_drc": true,
       "emit_progress": true,
       "emit_checkpoints": true
     }
   }
   ```
   Input blobs accept either `content_utf8` or `content_base64`.
   `output_format` accepts `"auto"` (matches input format), `"ses"`, `"kicad_json"`, `"fusion_scr"`, `"both"`, or `"none"`.
   `checkpoint_format` accepts `"auto"` (matches input format), `"ses"`, or `"kicad_json"`.
2. **Progress (`Daemon -> Client`):** `{"type":"progress","id":"job-1","event":"board_updated","stage":"routing","pass":1,"unrouted":4,"clearance_violations":0,"vias":6,"trace_length_mm":42.5,"board_score":...,"elapsed_seconds":...,"failures":{...}}`
3. **Checkpoint (`Daemon -> Client`):** `{"type":"checkpoint","id":"job-1","stage":"routing","pass":1,"unrouted":4,"vias":6,"trace_length_mm":42.5,"format":"ses","encoding":"utf8","content_utf8":"(session ...)"}` (or `"format":"kicad_json"` when `checkpoint_format` is `"kicad_json"` / `"auto"` on KiCad JSON input).
4. **Result (`Daemon -> Client`):** `{"type":"result","id":"job-1","command":"route","status":"completed","completed":true,"drc_clean":true,"unrouted_connections":0,"clearance_violation_count":0,"vias":6,"trace_length_mm":42.5,"execution_time_ms":123,"outputs":{"ses":{"encoding":"utf8","content_utf8":"..."}}}`

## `drc` Request

```json
{"type":"drc","id":"d1","design":{"name":"board.dsn","content_utf8":"(pcb ...)"}}
```
Returns `{"type":"result","id":"d1","command":"drc","status":"completed","execution_time_ms":...,"report":{...}}`.
