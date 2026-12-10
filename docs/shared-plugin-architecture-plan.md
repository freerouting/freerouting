# Shared Web UI, Native `freerouting-cli` Daemon & Pure-IPC EDA Plugins — Plan & Tracker

**Tracking Issues:** [#1288](https://github.com/freerouting/freerouting/issues/1288) (v2.7 Roadmap) / [#1287](https://github.com/freerouting/freerouting/issues/1287) (Shared Web UI + Native Daemon Plugins)  
**Foundations Completed:** [#1247](https://github.com/freerouting/freerouting/issues/1247) / PR #1306 (Persistent CLI Daemon & IPC Transport), PR #1307 (Windows Named Pipe GraalVM FFM fix)  
**Related Integrations:** KiCad (v2.7 pure IPC), Autodesk Fusion Electronics, Altium Designer ([#856](https://github.com/freerouting/freerouting/issues/856) / PR #1207)

---

## 1. Purpose & Core Goals

This document is the authoritative engineering plan and live implementation tracker for standardizing Freerouting's desktop EDA integrations on a **thin-adapter + shared-frontend + bundled-native-daemon** architecture.

### Non-Negotiable Principles
1. **Maximize Code Sharing:** UI, settings schema, routing orchestration, progress/checkpoint streaming, diagnostics, and version checking live in shared layers. Each EDA integration contains only thin board extraction, canvas write-back, and packaging glue.
2. **Offline-First & Zero Java Prerequisite:** Every plugin package bundles its platform-specific native `freerouting-cli` executable(s). Routing, UI rendering, and settings management must work with zero internet access and zero JRE installation.
3. **Clean Pure-IPC KiCad v2.7:** The v2.7 KiCad plugin drops legacy SWIG (`pcbnew`), Specctra DSN/SES round-trip, Tkinter UI, local HTTP REST launching, and JRE management. (Specctra DSN/SES remains supported in Freerouting core, standalone desktop, batch CLI, and legacy v2.6 plugins.)
4. **Online Update Awareness (Optional & Non-Blocking):** When an internet connection is available and update checks are enabled, the daemon checks for newer Freerouting releases asynchronously and surfaces a dismissible update banner in the Web UI. Offline hosts fail silently with zero startup delay.
5. **Freerouting Branding & Sponsorship:** The Shared Web UI adopts Freerouting's PCB dark-emerald and copper-gold design system, official logo, light/dark theme support, and donation link.
6. **Zero-Build Shared Frontend:** The Shared Web UI uses vanilla ES modules (`<script type="module">`) and CSS with no Node/npm build pipeline required to develop, test, or bundle.
7. **Deterministic, Automated Testing Outside EDA GUIs:** 95% of plugin logic must be testable automatically via JUnit, `pytest`, browser/DOM tests, and recorded EDA fixtures without launching KiCad, Fusion, or Altium GUIs.

---

## 2. Current State Baseline (as of v2.7.0-RC4)

| Layer | Current Status | Key Files & Gaps |
| :--- | :--- | :--- |
| **Native `freerouting-cli` Binary** | **Done** | Oracle GraalVM 25 Native Image + PGO across 5 targets (`windows-x64`, `linux-x64`, `linux-arm64`, `macos-x64`, `macos-arm64`) in `.github/workflows/create-release.yml` and `create-snapshot.yml`. |
| **Daemon IPC Transport (NDJSON v1)** | **Mostly Done** | `app.freerouting.cli.daemon.*` (`--cli.daemon=stdio`, `--cli.daemon=pipe`). Supports `ready`, `ping`/`pong`, `route`, `drc`, `pause`, `resume`, `soft_cancel`, `hard_cancel`, `shutdown`, streaming `progress`, and `ses` / `kicad_json` checkpoints. **Gaps:** `get_schema` command, build-time `RouterSettings` schema resource, async semver `update_available` event, optional `fusion_scr` output format, `PluginSettings` sub-settings class. |
| **Headless Session + KiCad Sidecars** | **Done** | `HeadlessRoutingSession` already loads `kicad_json` in memory alongside `.kicad_pro`, `.kicad_dru`, and `.kicad_pcb` sidecars and supports `routing_scope`. **Gap:** Dedicated end-to-end daemon tests covering `kicad_json` + all three sidecars + checkpoints + soft-cancel. |
| **Shared Web UI (`HTML/CSS/JS`)** | **Not Started** | Needs `docs/plugin-ui-bridge-protocol.md`, `integrations/shared/contracts/`, and `integrations/shared/web-ui/`. |
| **Shared Python Bridge Core** | **Not Started** | Needs `integrations/shared/python/freerouting_bridge/` shared by KiCad and Autodesk Fusion. |
| **KiCad Plugin (`integrations/KiCad/`)** | **Legacy Hybrid** | `ipc_entry.py` still launches `java -jar` HTTP REST + Tkinter (`ipc_dialog.py`); `ipc_board_reader.py` / `ipc_board_writer.py` still carry SWIG `pcbnew` fallbacks and do not forward `.kicad_dru` / `.kicad_pro` / `.kicad_pcb` sidecars or support throttled previews / Discard. |
| **Autodesk Fusion (`integrations/AutodeskFusion/`)** | **Legacy ULP** | `freerouting_fusion_plugin.ulp` uses Java + JAR + DSN/SCR file round-trip. Needs Python Add-In + docked `Palette` reusing `freerouting_bridge` and Shared Web UI. |
| **Altium Designer (#856 / PR #1207)** | **WIP WinForms/JAR** | .NET 8 DXP extension with WinForms `SettingsDialog`/`RoutingProgressDialog` and Java JAR runner. Needs WebView2 (or loopback fallback) + Named Pipe daemon client + bundled `freerouting-cli.exe`. |

---

## 3. Target Shared Architecture

```mermaid
flowchart TD
    subgraph adapters ["Layer 3: Thin EDA Adapters (EDA-Specific Only)"]
        KICAD["KiCad v2.7 (Python)\n• kipy board read/write\n• .kicad_pro/.dru/.pcb sidecars\n• selection -> routing_scope\n• plugin.json + PCM packaging"]
        FUSION["Autodesk Fusion (Python Add-In)\n• Fusion Palette URL mount\n• Board extract / SCR apply\n• Add-In manifest"]
        ALTIUM["Altium Designer (.NET 8 C#)\n• WebView2 URL mount / fallback\n• Named Pipe daemon client\n• PcbDocExtractor / BackAnnotator"]
    end

    subgraph pycore ["Layer 2: Shared Python Bridge Core (KiCad + Fusion)"]
        PYBRIDGE["integrations/shared/python/freerouting_bridge/\n• BinaryResolver (offline bundled + FREEROUTING__PLUGIN__CLI_PATH)\n• DaemonClient (stdio NDJSON async framing)\n• EdaBoardAdapter ABC + SessionController\n• Loopback WebUiHost (127.0.0.1 HTTP + WS, --app window / browser fallback)\n• Session-only settings (read-only freerouting.json if present) + diagnostics"]
    end

    subgraph webui ["Layer 1: Shared Web UI (100% Shared Across All EDAs)"]
        UI["integrations/shared/web-ui/\n• Zero-build vanilla ES modules + CSS\n• Single loopback HTTP+WS transport (zero per-EDA JS shims)\n• Schema-driven RouterSettings UI (Basic / Advanced)\n• Live metrics, Start/Pause/Stop/Apply/Discard, Routing Scope\n• Freerouting emerald/gold theme, logo, update banner, donation link"]
    end

    subgraph daemon ["Layer 0: Bundled Native freerouting-cli Daemon (Java 25 AOT)"]
        CLI["freerouting-cli (--cli.daemon=stdio | pipe)\n• get_schema (build-time RouterSettings JSON Schema + defaults)\n• route / drc / pause / resume / soft_cancel / hard_cancel / shutdown\n• progress / checkpoint (kicad_json, ses) / fusion_scr output\n• async semver update_available (silent when offline)"]
    end

    KICAD --> PYBRIDGE
    FUSION --> PYBRIDGE
    PYBRIDGE --> CLI
    ALTIUM --> CLI
    UI <-->|"127.0.0.1 HTTP + WS\n(token-authenticated)"| PYBRIDGE
    UI <-->|"127.0.0.1 HTTP + WS\n(token-authenticated)"| ALTIUM
```

### 3.1 Single Universal Web UI Transport (Zero Per-EDA JS Shims)
Every EDA host serves `integrations/shared/web-ui/` over a local loopback endpoint bound strictly to `127.0.0.1:0` (ephemeral port) with a cryptographically random per-session token:

- **KiCad (and generic/fallback EDAs):** Opens a frameless companion window via Chromium/Edge/Brave `--app=http://127.0.0.1:<port>/?token=...` (zero extra Python dependencies, 100% offline), falling back to `webbrowser.open(...)` if no Chromium-based browser is installed.
- **Autodesk Fusion:** Mounts `http://127.0.0.1:<port>/?token=...` directly inside a native docked Fusion `Palette` (or falls back to `--app` window / browser if configured via `plugin.ui_mode`).
- **Altium Designer:** Navigates a docked `WebView2` panel to `http://127.0.0.1:<port>/?token=...` (or falls back to `--app` window / browser if WebView2 runtime is absent).

Because every host serves the same loopback URL and WebSocket/HTTP contract, `integrations/shared/web-ui/` requires **zero** host-specific JS adapters (`pywebview`, `adsk.fusionSendData`, `chrome.webview.postMessage`).

### 3.2 Plugin Settings Namespace (`PluginSettings` / `FREEROUTING__PLUGIN__*`)
Add `app.freerouting.settings.PluginSettings` wired onto `GlobalSettings` as `@SerializedName("plugin") public PluginSettings pluginSettings = new PluginSettings();`:

| Property (`freerouting.json` / CLI) | Environment Variable | Default | Purpose |
| :--- | :--- | :--- | :--- |
| `plugin.cli_path` | `FREEROUTING__PLUGIN__CLI_PATH` | `null` | Override path to `freerouting-cli` (used by dev mode or custom installs). |
| `plugin.dev_mode` | `FREEROUTING__PLUGIN__DEV_MODE` | `false` | Disables Web UI HTTP caching, enables verbose NDJSON/bridge debug logging. |
| `plugin.ui_mode` | `FREEROUTING__PLUGIN__UI_MODE` | `"auto"` | UI host preference: `auto`, `docked`, `app_window`, or `browser`. |
| `plugin.check_for_updates` | `FREEROUTING__PLUGIN__CHECK_FOR_UPDATES` | `true` | Enables non-blocking online update check; set `false` in air-gapped setups. |
| `plugin.live_preview` | `FREEROUTING__PLUGIN__LIVE_PREVIEW` | `true` | Enables throttled (5-10 Hz) pass-boundary checkpoint previews on the EDA canvas. |
| `plugin.preview_max_hz` | `FREEROUTING__PLUGIN__PREVIEW_MAX_HZ` | `5` | Maximum canvas preview refresh rate (Hz) during routing. |

Benefits of defining `PluginSettings` directly on `GlobalSettings`:
- Consistent with `FREEROUTING__<SECTION>__<PROPERTY>` across the codebase.
- `GlobalSettings.applyNonRouterEnvironmentVariables()` accepts `FREEROUTING__PLUGIN__*` cleanly with no unknown-property warnings.
- Standalone Freerouting preserves the `"plugin"` block when reading and saving `freerouting.json`.

### 3.3 Branding, Visual Identity & Sponsorship in Shared Web UI
- **Color Palette (from `website/style.css`):**
  - Dark mode (default, matching PCB aesthetic): `--bg-base: #012414`, `--bg-surface: #012b18`, `--bg-darker: #00170c`, `--gold-primary: #e8cc87`, `--gold-light: #f5dfa8`, `--gold-dark: #c5a862`, `--accent-green: #10b981`, `--accent-amber: #e6a700`, `--accent-pink: #e0245e`, `--text-primary: #f9fafb`.
  - Light mode counterpart (matching light EDA themes when requested by host): crisp light emerald/slate surfaces with high-contrast deep emerald text (`#013a20`) and warm copper accents.
- **Logo:** Bundled locally inside `integrations/shared/web-ui/assets/` (derived from `website/logo_transparent.png` / crisp SVG mark). Zero remote asset fetches.
- **Donation Link:** Subtle, non-intrusive "Support Freerouting" link in the UI footer and post-routing completion card pointing to `https://www.freerouting.app/donate.html` with allowlisted UTM parameters (update `ALLOWED_UTM_SOURCES` / `ALLOWED_UTM_MEDIUMS` in `website/website-telemetry.js` to allowlist plugin attribution cleanly).

### 3.4 Offline Binary Packaging Strategy
No plugin downloads executables at runtime. Every release archive includes its native `freerouting-cli` binary under `bin/`:

| EDA | Package Layout | Approximate Binary Footprint |
| :--- | :--- | :--- |
| **KiCad PCM** | Per-OS archives declared with `platforms` in `integrations/KiCad/metadata.json`: `windows` (`windows-x64`), `macos` (universal Mach-O via `lipo` of `macos-arm64` + `macos-x64`), `linux` (`linux-x64`, plus `linux-arm64` archive). | ~45-60 MB per OS zip (comparable to current ~61 MB v2.6.0 zip). |
| **Autodesk Fusion** | Per-OS Add-In archives for Windows x64 and macOS universal (`arm64` + `x64`), bundling `freerouting_bridge/`, `web-ui/`, and `bin/freerouting-cli[.exe]`. | ~45-60 MB per OS zip. |
| **Altium Designer** | Windows x64 installer/extension bundling `web-ui/` and `bin/freerouting-cli.exe`. | ~45-55 MB. |

---

## 4. Development & Testing Architecture

To avoid slow manual GUI edit-zip-reinstall-restart cycles, testing is built on four layers:

1. **Layer 0 — Java Daemon & Schema Tests (JUnit, `< 5 s`):**
   - Unit and integration coverage for `PluginSettings`, build-time `router-settings-schema.json`, `get_schema`, `update_available` semver logic, `fusion_scr` output, and `kicad_json` + `.kicad_pro`/`.kicad_dru`/`.kicad_pcb` sidecars.
2. **Layer 1 — Standalone Shared Web UI Dev Server & Browser Tests (Zero EDA, Zero Build):**
   - `python -m freerouting_bridge.dev_server --mode mock` (synthetic progress/checkpoints/errors) and `--mode daemon --fixture fixtures/Issue508-DAC2020_bm01.dsn` (real `freerouting-cli`).
   - Edit vanilla ES modules/CSS and hit `F5` immediately.
   - Automated headless browser checks (Playwright / DOM tests) verifying schema form rendering, controls state machine, theme toggle, update banner, and donation link.
3. **Layer 2 — Shared Python Bridge + Real `freerouting-cli` Integration Tests (`pytest`, `< 10 s`):**
   - A `FixtureBoardAdapter` runs `SessionController` + `DaemonClient` + `WebUiHost` end-to-end against real `freerouting-cli` (or JAR wrapper in fast local dev) covering `Start -> Progress -> Checkpoint -> Pause -> Resume -> Soft-Cancel -> Apply -> Discard` and `DRC`.
4. **Layer 3 — Record-and-Replay EDA Fixtures + Headless KiCad CLI + Cross-Language Contracts:**
   - **Shared Contract Vectors (`integrations/shared/contracts/`):** Canonical JSON transcripts for Daemon NDJSON and Web UI Bridge messages verified by both Python (`pytest`) and C# (`xUnit`).
   - **Recorded EDA Snapshots (`--record <file.json>`):** Captures live board payloads from KiCad/Fusion/Altium once so CI replays real boards offline without launching any EDA GUI.
   - **Headless KiCad 10.99/11 Integration:** Uses `kicad-cli api-server --socket <pipe> board.kicad_pcb` for full real-IPC end-to-end tests (`kipy read -> freerouting-cli -> kipy commit -> kicad-cli pcb drc`).
   - **Zero-Reinstall Dev Script (`scripts/dev/link-plugins.ps1` / `.sh`):** Symlinks repo plugin directories into local KiCad/Fusion plugin folders and sets `FREEROUTING__PLUGIN__DEV_MODE=true` + `FREEROUTING__PLUGIN__CLI_PATH=...` so Python edits apply on the next toolbar click and Web UI edits apply on `F5`.
   - **Offline Packaging Smoke Test:** Release packaging extracts every produced zip into a clean temp directory with no network access and verifies `ping`, `get_schema`, and a bounded fixture route.

---

## 5. Phased Implementation Plan & Progress Tracker

### Master Milestone Status

| Phase / PR | Tracking Issue | Scope | Status | PR / Commit |
| :--- | :--- | :--- | :--- | :--- |
| **Phase 0** | [#1247](https://github.com/freerouting/freerouting/issues/1247) | Persistent `freerouting-cli` daemon (`stdio` + Windows Named Pipes) & 5-platform GraalVM Native Image | **Completed** | #1306, #1307 |
| **Phase 1 (PR 1)** | [#1316](https://github.com/freerouting/freerouting/issues/1316) | `PluginSettings`, build-time `RouterSettings` schema + daemon `get_schema`, semver `update_available`, `fusion_scr`, KiCad sidecar daemon tests | **Done (Local)** | `feat/daemon-schema-plugin-settings` |
| **Phase 2 (PR 2)** | [#1317](https://github.com/freerouting/freerouting/issues/1317) | Bridge protocol spec, cross-language contract vectors, Shared Web UI (`integrations/shared/web-ui/`) with branding & standalone mock harness | **Done (Local)** | `feat/daemon-schema-plugin-settings` |
| **Phase 3 (PR 3)** | [#1318](https://github.com/freerouting/freerouting/issues/1318) | Shared Python bridge core (`integrations/shared/python/freerouting_bridge/`) + dev server + `pytest` suite against real daemon | **Done (Local)** | `feat/daemon-schema-plugin-settings` |
| **Phase 4 (PR 4)** | [#1319](https://github.com/freerouting/freerouting/issues/1319) | Clean pure-IPC KiCad v2.7 plugin (no SWIG/DSN/SES/Tkinter/JRE), dev symlink script, per-OS offline PCM packaging | **Done (Local)** | `feat/daemon-schema-plugin-settings` |
| **Phase 5 (PR 5)** | [#1320](https://github.com/freerouting/freerouting/issues/1320) | Autodesk Fusion Python Add-In + docked `Palette` reusing `freerouting_bridge` and Shared Web UI | **Done (Local)** | `feat/daemon-schema-plugin-settings` |
| **Phase 6 (PR 6)** | [#1321](https://github.com/freerouting/freerouting/issues/1321) | Altium Designer migration (PR #1207 -> WebView2/loopback + Named Pipe daemon + bundled `freerouting-cli.exe`) | **Done (Daemon + Loopback Host; ready for PR #1207)** | `feat/daemon-schema-plugin-settings` |

---

### Phase 1 (PR 1): Daemon Schema Introspection, `PluginSettings`, Update Check & `fusion_scr`

**Objective:** Make `freerouting-cli` completely self-describing and feature-complete for all three desktop EDA integrations while preserving `ModuleBoundariesArchTest` and GraalVM Native Image compatibility.

#### Tasks
- [ ] **Add `PluginSettings` (`app.freerouting.settings.PluginSettings`):**
  - [ ] Fields: `cliPath` (`cli_path`), `devMode` (`dev_mode`), `uiMode` (`ui_mode`), `checkForUpdates` (`check_for_updates`), `livePreview` (`live_preview`), `previewMaxHz` (`preview_max_hz`).
  - [ ] Wire `@SerializedName("plugin") public PluginSettings pluginSettings = new PluginSettings();` onto `GlobalSettings`.
  - [ ] Support `FREEROUTING__PLUGIN__*` in `GlobalSettings.applyNonRouterEnvironmentVariables()` and `setValue(...)`, with validation and unit tests.
  - [ ] Document `plugin.*` settings in `docs/settings.md` and `docs/command_line_arguments.md`.
- [ ] **Build-time `RouterSettings` JSON Schema Generator:**
  - [ ] Add a lightweight Gradle build-time schema generator (zero runtime Jackson/Swagger dependency in `freerouting-core` / `freerouting-cli`) emitting `META-INF/freerouting/router-settings-schema.json` into generated resources.
  - [ ] Include JSON Schema types, `@SerializedName` keys, descriptions, enum values, numeric bounds, nested sections (`autorouter`, `fanout`, `optimizer`, `scoring`, `layers`), `DefaultSettings` default values, and UI metadata (`tier: "basic" | "advanced"`, `group`, `unit`, `label`).
  - [ ] Include `PluginSettings` schema block in the same resource (or alongside it) for optional Plugin Preferences rendering.
  - [ ] Register resource inclusion in `build.gradle` / `reachability-metadata.json` for GraalVM Native Image.
- [ ] **Daemon `get_schema` Command (`DaemonProtocol` / `DaemonConnectionSession`):**
  - [ ] Implement `{"type":"get_schema","id":"..."}` returning `{"type":"schema","id":"...","protocol_version":1,"freerouting_version":"...","router_settings_schema":{...},"router_settings_defaults":{...},"plugin_settings_schema":{...}}`.
  - [ ] Add `"schema"` to `ready.capabilities`.
- [ ] **Async Semver Update Notification (`VersionChecker` + Daemon):**
  - [ ] Upgrade `VersionChecker` to proper semver comparison (`latest > current`, ignoring `-SNAPSHOT` / `-RC` false positives) and callback hook.
  - [ ] Trigger non-blocking check on daemon start when `plugin.check_for_updates` is `true` (bounded 4 s timeout, silent on offline/network error) and emit `{"type":"update_available","current_version":"...","latest_version":"...","release_url":"..."}` if a newer stable release exists.
  - [ ] Add `"update_check"` to `ready.capabilities`.
- [ ] **Fusion `.scr` Output in Daemon (`DaemonProtocol` / `DaemonJobRunner`):**
  - [ ] Add `"fusion_scr"` as a supported `options.output_format` value wrapping existing `SessionToFusion` in-memory.
  - [ ] Add `"fusion_scr"` to `ready.capabilities`.
- [ ] **Tests & Docs:**
  - [ ] Unit tests for `PluginSettings` env/JSON round-trip, `router-settings-schema.json` completeness against `RouterSettings` fields (drift guard test!), `get_schema`, semver `VersionChecker`, `fusion_scr` output, and `kicad_json` + `.kicad_pro`/`.kicad_dru`/`.kicad_pcb` sidecars + checkpoints + `soft_cancel`.
  - [ ] Update `docs/cli-daemon-protocol.md` and `docs/architecture.md`.
  - [ ] Update `website/website-telemetry.js` UTM allowlist if new plugin UTM source/medium tags are introduced.

#### Exit Criteria (PR 1)
- `./gradlew verifyCoreJar spotlessCheck checkstyleMain checkstyleTest test` passes (including `ModuleBoundariesArchTest`).
- Drift-guard test fails automatically if a new `RouterSettings` field is added without appearing in the generated schema.
- `freerouting-cli --cli.daemon=stdio` (both JAR and Native Image smoke test) responds to `get_schema` and routes a `kicad_json` board with `.kicad_pro`/`.kicad_dru` sidecars cleanly.

---

### Phase 2 (PR 2): UI Bridge Protocol, Contract Vectors & Shared Web UI

**Objective:** Build the single offline, branded, schema-driven frontend in `integrations/shared/web-ui/` using zero-build vanilla ES modules + CSS.

#### Tasks
- [ ] **Protocol Spec & Contract Vectors:**
  - [ ] Write `docs/plugin-ui-bridge-protocol.md` specifying all WebSocket/HTTP messages (`host.init`, `host.state`, `host.progress`, `host.update_available`, `host.completed`, `host.error`, `host.log`, `ui.ready`, `route.start`, `route.pause`, `route.resume`, `route.stop_keep_best`, `route.abort`, `route.apply`, `route.discard`, `settings.save`, `settings.reset`, `diagnostics.export`).
  - [ ] Create `integrations/shared/contracts/` with canonical JSON message fixtures for both daemon NDJSON and Web UI bridge messages.
- [ ] **Shared Web UI (`integrations/shared/web-ui/`):**
  - [ ] Structure: `index.html`, `styles/tokens.css` (emerald/gold dark + light themes), `styles/app.css`, `assets/logo.svg` (or `logo_transparent.png`), `js/main.js`, `js/transport.js` (single loopback WS + token auth + reconnect), `js/schema-form.js` (dynamic settings renderer), `js/dashboard.js` (live metrics & controls), `js/scope-picker.js` (nets/components scope), `js/diagnostics.js`.
  - [ ] **Header & Branding:** Freerouting logo, version badge, host EDA indicator (KiCad / Fusion / Altium), light/dark theme toggle, dismissible online update banner (shown only when `host.update_available` arrives).
  - [ ] **Routing Control Bar & State Machine:** Start, Pause / Resume, Stop & Keep Best (`soft_cancel`), Abort (`hard_cancel`), Apply, Discard / Reset.
  - [ ] **Live Metrics Panel:** Stage badge (Fanout / Routing / Optimizing / DRC), pass number, unrouted connections, clearance violations, vias, total trace length, elapsed time, failure-reason summary, collapsible log drawer.
  - [ ] **Schema-Driven Settings Tabs:** Basic view (most-used knobs + per-layer direction matrix) and Advanced view (full `RouterSettings` tree generated from `get_schema`, search/filter box, non-default highlight indicator, per-field reset, Reset All to Defaults, validation warnings display).
  - [ ] **Routing Scope Selector:** All nets vs. selected nets / selected components (pre-populated from EDA selection), plus "Lock unscoped traces" toggle.
  - [ ] **Footer:** "Copy Diagnostics / Open Logs" button + "Support Freerouting" donation link (`https://www.freerouting.app/donate.html?...`).
- [ ] **Standalone Dev Harness & Automated UI Tests:**
  - [ ] Add `integrations/shared/web-ui/mock-host.js` / dev launch mode so the UI can be opened and tested directly in any browser without a running EDA.
  - [ ] Add automated UI verification suite testing schema rendering, control state transitions, offline asset loading (zero external HTTP requests), update banner, and donation link.

#### Exit Criteria (PR 2)
- Opening the Web UI against the mock host renders all `RouterSettings` fields from the real PR 1 schema with zero console errors and zero external network requests.
- Full simulated lifecycle (`Idle -> Routing -> Paused -> Resumed -> Soft-Cancel -> Pending Apply -> Applied / Discarded`) passes automated tests.

---

### Phase 3 (PR 3): Shared Python Bridge Core (`integrations/shared/python/freerouting_bridge/`)

**Objective:** Implement the reusable Python runtime shared by KiCad and Autodesk Fusion.

#### Tasks
- [ ] **Package Layout (`integrations/shared/python/freerouting_bridge/`):**
  - [ ] `binary_resolver.py`: Resolves `freerouting-cli` strictly offline in priority order: `FREEROUTING__PLUGIN__CLI_PATH` / `plugin.cli_path` -> bundled `bin/<os>-<arch>/freerouting-cli[.exe]` -> `PATH`. Never downloads binaries at runtime.
  - [ ] `daemon_client.py`: Launches `freerouting-cli --cli.daemon=stdio`, handles framed NDJSON I/O on background threads, correlates request IDs, captures `stderr` to rolling log file, dispatches streaming `progress`, `checkpoint`, and `update_available` events, handles clean `shutdown` and crash recovery.
  - [ ] `adapter.py`: Abstract `EdaBoardAdapter` interface (`get_host_info`, `get_project_dir`, `extract_board`, `get_selection`, `apply_preview`, `apply_final`, `discard_changes`, `open_external_url`).
  - [ ] `settings_store.py`: Reads/writes per-project `freerouting.json` (preserving unrelated keys) and resolves `FREEROUTING__PLUGIN__*` env vars.
  - [ ] `session_controller.py`: Thread-safe state machine coordinating `EdaBoardAdapter` <-> `DaemonClient` <-> `WebUiHost`, implementing 5-10 Hz checkpoint preview throttling, pending-result buffering for explicit Apply/Discard, and diagnostics bundle assembly.
  - [ ] `webui_host.py`: Pure-stdlib loopback server (`127.0.0.1:0`, random bearer token, static `web-ui/` serving, minimal RFC 6455 stdlib WebSocket server — zero third-party packages), plus launcher supporting `docked` (returns URL), `app_window` (Chromium/Edge/Brave `--app` with companion geometry), and `browser` fallback, with heartbeat idle shutdown.
  - [ ] `dev_server.py`: CLI entry point (`python -m freerouting_bridge.dev_server`) supporting `--mode mock` and `--mode daemon --fixture <path>` for rapid UI and daemon development.
- [ ] **Automated Test Suite (`integrations/shared/python/tests/`):**
  - [ ] `pytest` unit tests for `binary_resolver`, `daemon_client`, `settings_store`, `session_controller`, `webui_host`, and contract vector conformance against `integrations/shared/contracts/`.
  - [ ] End-to-end `pytest` integration test using `FixtureBoardAdapter` + real `freerouting-cli` binary (or JAR) routing `Issue508-DAC2020_bm01.dsn` (bounded `max_items`) through `Start -> Progress -> Pause -> Resume -> Soft-Cancel -> Apply -> Discard`.
  - [ ] Wire `pytest` into `.github/workflows/gradle-build-on-pr.yml` (or dedicated Python plugin CI job).

#### Exit Criteria (PR 3)
- `integrations/shared/python/freerouting_bridge/` has zero third-party Python dependencies (100% Python 3.10+ stdlib).
- Full `pytest` suite passes on Windows, Linux, and macOS in CI.

---

### Phase 4 (PR 4): Clean Pure-IPC KiCad v2.7 Plugin (`integrations/KiCad/`)

**Objective:** Replace the legacy hybrid KiCad plugin with a clean, Java-free, SWIG-free, DSN/SES-free pure-IPC plugin built on `freerouting_bridge` and `shared/web-ui`.

#### Tasks
- [ ] **Clean v2.7 Plugin Removal of Legacy Paths:**
  - [ ] Remove SWIG/DSN/HTTP/Tkinter/JRE files from the v2.7 plugin source tree (`plugin.py`, `router_dsn.py`, `router_json_api.py`, `board_json_helpers.py`, `router_ipc.py`, `ipc_dialog.py`, `java_utils.py`, `process_utils.py`, `gui_helpers.py`, `api_client.py`).
  - [ ] Keep `requirements.txt` strictly minimal (`kicad-python>=0.4.0` — verify latest stable `kipy` version).
  - [ ] Update `plugin.json` manifest (action entrypoint -> `entry.py`, scope `["pcb"]`, icons).
- [ ] **Thin `KiCadBoardAdapter` (`integrations/KiCad/kicad-freerouting/plugins/`):**
  - [ ] Refactor `ipc_board_reader.py`: remove all `pcbnew` SWIG fallbacks (`_try_read_via_save_document`); extract live board geometry via `kipy` into `KiCadBoardJson`; read sibling `.kicad_pro`, `.kicad_dru`, and `.kicad_pcb` from project directory and attach as daemon sidecars; read current selection (`board.get_selection()`) to populate `routing_scope`.
  - [ ] Refactor `ipc_board_writer.py`: remove all SWIG fallbacks; implement atomic `begin_commit()` / `push_commit()` for final Apply; implement throttled preview updates and clean Discard (rollback / remove created track+via IDs without touching pre-existing or locked copper).
  - [ ] Clear, actionable error screen in the Web UI if KiCad's IPC API server is disabled (**Preferences > Plugins > Enable KiCad API**) or if another KiCad instance causes a token mismatch.
  - [ ] Add `--record <snapshot.json>` mode to capture real board extractions for offline CI regression tests.
- [ ] **Developer Tooling & Per-OS Offline Packaging:**
  - [ ] Add `scripts/dev/link-plugins.ps1` and `scripts/dev/link-plugins.sh` for zero-reinstall local dev.
  - [ ] Add unified packaging script (`scripts/packaging/build-kicad-plugin.py`) assembling per-OS zips (`windows-x64`, `macos-universal`, `linux-x64`, `linux-arm64`) containing `shared/web-ui/`, `shared/python/freerouting_bridge/`, KiCad adapter, and the target `bin/freerouting-cli[.exe]`.
  - [ ] Update `integrations/KiCad/metadata.json` with per-platform `versions` entries and remove the "needs Java JRE 25" notice.
  - [ ] Add offline zip smoke test (extract zip -> verify binary, `get_schema`, and bounded route with zero network).
- [ ] **Verification:**
  - [ ] Update `integrations/KiCad/tests/` for pure-IPC recorded fixtures + `KiCadBoardAdapter` tests (zero `pcbnew` mocks).
  - [ ] Run live parity validation against KiCad 10 and KiCad 10.99 (`kicad-cli api-server`) on `bm01`, `bm02`, and `.kicad_dru` / copper-to-edge clearance test boards, verifying single-step `Ctrl+Z` undo and clean `kicad-cli pcb drc`.

#### Exit Criteria (PR 4)
- Zero references to `pcbnew`, Specctra `.dsn`/`.ses`, `java`, `tkinter`, or `127.0.0.1:37864` remain in the v2.7 KiCad plugin.
- Clean end-to-end routing in KiCad 10/10.99 with live progress, pause/resume, soft-cancel, Apply, Discard, and single-step `Ctrl+Z` undo, completely offline.

---

### Phase 5 (PR 5): Autodesk Fusion Python Add-In (`integrations/AutodeskFusion/`)

**Objective:** Deliver a zero-Java, docked-panel Autodesk Fusion Electronics add-in reusing Layers 0-2.

#### Tasks
- [ ] **Fusion Python Add-In Skeleton:**
  - [ ] Add Fusion Add-In manifest (`Freerouting.manifest`) and toolbar command entry point in `integrations/AutodeskFusion/add-in/`.
  - [ ] Host the Shared Web UI URL (`http://127.0.0.1:<port>/?token=...`) inside a native docked Fusion `Palette` (`ui.palettes.add(...)`), respecting `plugin.ui_mode` (`docked` default, `--app` / `browser` fallback).
  - [ ] Reuse `integrations/shared/python/freerouting_bridge/` directly (vendored at packaging time).
- [ ] **Thin `FusionBoardAdapter`:**
  - [ ] Extract active PCB design + rules (reusing the proven headless ULP exporter in Step 5a, with optional migration to direct Fusion Electronics API where supported).
  - [ ] Request `"fusion_scr"` output from `freerouting-cli` daemon and apply on **Apply** via Fusion's `SCRIPT` command queue (with clean undo transaction / Discard support).
  - [ ] Add recorded Fusion board fixture tests in `integrations/AutodeskFusion/tests/`.
- [ ] **Packaging & Docs:**
  - [ ] Add `scripts/packaging/build-fusion-plugin.py` producing offline Windows x64 and macOS universal add-in bundles with bundled `freerouting-cli`.
  - [ ] Update `integrations/AutodeskFusion/README.md` and `docs/integrations.md`.

#### Exit Criteria (PR 5)
- Autodesk Fusion routes boards end-to-end from a docked Shared Web UI panel using the bundled `freerouting-cli` daemon with zero Java requirement.

---

### Phase 6 (PR 6): Altium Designer Migration (#856 / PR #1207)

**Objective:** Replace WinForms dialogs and Java JAR launching in PR #1207 with WebView2 (or loopback fallback) hosting the Shared Web UI and a C# Named Pipe client talking to bundled `freerouting-cli.exe`.

#### Tasks
- [ ] **Thin C# Daemon & Loopback Host (`Freerouting.Altium.Daemon`):**
  - [ ] Implement `NamedPipeDaemonClient` connecting to bundled `freerouting-cli.exe --cli.daemon=pipe --cli.daemon_pipe=<name>` (respecting `FREEROUTING__PLUGIN__CLI_PATH`).
  - [ ] Implement lightweight C# loopback HTTP+WS host serving bundled `integrations/shared/web-ui/` conforming to `docs/plugin-ui-bridge-protocol.md` and verified against `integrations/shared/contracts/` via `xUnit`.
- [ ] **WebView2 Docked Panel (Replacing WinForms):**
  - [ ] Remove `SettingsDialog.cs`, `RoutingProgressDialog.cs`, and Java JAR `FreeroutingProcessRunner.cs` from `Freerouting.Altium.Extension`.
  - [ ] Mount docked `WebView2` panel pointed at `http://127.0.0.1:<port>/?token=...` (with automatic `--app` / browser fallback if WebView2 runtime is unavailable).
- [ ] **Wire Existing Geometry Bridge:**
  - [ ] Connect `PcbDocExtractor` (in-memory) -> daemon `route` request -> live progress & checkpoint preview -> `PcbDocBackAnnotator` atomic `PreProcess`/`PostProcess` transaction on **Apply** (or rollback on **Discard**).
- [ ] **Installer & Offline Verification:**
  - [ ] Bundle `freerouting-cli.exe` and `web-ui/` in `Freerouting.Altium.Installer`.
  - [ ] Run `xUnit` contract + integration tests against real `freerouting-cli.exe` over Windows Named Pipes in CI.

#### Exit Criteria (PR 6)
- Zero duplicated settings/progress UI code in Altium; all three EDAs (KiCad, Fusion, Altium) run the identical `integrations/shared/web-ui/` frontend and `freerouting-cli` daemon protocol.

---

## 6. Key Risks & Mitigations

| Risk | Impact | Mitigation |
| :--- | :--- | :--- |
| **`RouterSettings` schema drifting from Java fields** | High | Build-time generator + JUnit drift-guard test that inspects every `@SerializedName` field of `RouterSettings` and nested classes and fails CI on mismatch. |
| **Offline KiCad first-run venv creation (`requirements.txt`)** | Medium | Keep `requirements.txt` strictly to `kicad-python` (zero UI deps). Document optional offline wheel cache / `--find-links` packaging for air-gapped enterprise deployments. |
| **KiCad 9/10 `AS_BUSY` during live IPC calls** | Medium | Never run blocking work inside KiCad's UI thread (plugin runs out-of-process); throttle canvas preview commits to <= 5 Hz and add bounded retry/backoff on transient `AS_BUSY`. |
| **Loopback port security on multi-user machines** | High | Bind strictly to `127.0.0.1` (never `0.0.0.0`), require a 256-bit per-session random bearer token on every HTTP/WebSocket request, and validate `Origin` / `Host` headers against `127.0.0.1:<port>`. |
| **Orphaned `freerouting-cli` daemon processes** | Medium | Daemon exits automatically on `stdin` EOF (parent crash/kill) and Web UI host shuts down cleanly after WebSocket disconnect grace timeout. |
| **Native binary size in KiCad PCM zips** | Medium | Use per-OS archives via KiCad PCM `platforms` metadata + macOS universal `lipo` binary instead of packing all 5 OS/arch binaries into one zip. |

---

## 7. Reference Documents
- [CLI Daemon & IPC Protocol (v1)](./cli-daemon-protocol.md)
- [Freerouting Architecture Map](./architecture.md)
- [Settings & Configuration System](./settings.md)
- [Command Line Arguments](./command_line_arguments.md)
- [KiCad IPC API Research](./research/kicad_ipc_api_research.md)
- [Native CLI & KiCad UX Roadmap](./research/native_cli_and_kicad_ux_roadmap.md)
