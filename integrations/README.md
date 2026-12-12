# Freerouting EDA Integrations — Testing & Packaging Guide

This guide covers testing and packaging Freerouting's desktop EDA integrations on **Windows 11** using **PowerShell** from the repository root (`c:\Work\freerouting`).

---

## Architecture Overview

All modern Freerouting desktop integrations share a common architecture ([`docs/shared-plugin-architecture-plan.md`](../docs/shared-plugin-architecture-plan.md)):

- **Daemon (`freerouting-cli`):** Bundled native executable per OS communicating over NDJSON (`stdio` or Windows Named Pipes).
- **Shared Web UI ([`shared/web-ui/`](./shared/web-ui/)):** Zero-build vanilla ES modules + CSS served over `127.0.0.1` loopback HTTP + WebSocket.
- **Shared Python Bridge ([`shared/python/freerouting_bridge/`](./shared/python/freerouting_bridge/)):** Pure-stdlib Python runtime shared by KiCad and Autodesk Fusion.
- **Thin EDA Adapters (End-User Guides):**
  - [`KiCad/README.md`](./KiCad/README.md) — Pure Protobuf IPC (`kipy`) for KiCad 9/10/11+ (no Java, no SWIG, no DSN/SES).
  - [`AutodeskFusion/README.md`](./AutodeskFusion/README.md) — Python Add-In hosting the Shared Web UI in a `925 × 970` companion window.
  - [`Altium/README.md`](./Altium/README.md) — .NET 8 DXP extension (`Freerouting.Altium.Extension`) with Named Pipe daemon and Shared Web UI.

---

## 1. Prerequisites & Building the Local Daemon

Build either the fast executable JAR (for rapid local dev) or the native Windows executable (for release-parity packaging):

```powershell
# Fast local daemon target (builds build\libs\freerouting-current-executable.jar)
.\gradlew.bat executableJar

# Native Windows executable (requires Oracle GraalVM 25 + MSVC build tools; builds build\native\nativeCompile\freerouting-cli.exe)
.\gradlew.bat nativeCompile
```

Point the shared plugin resolver at your local build during development (optional — overrides bundled binaries):

```powershell
$env:FREEROUTING__PLUGIN__DEV_MODE = "true"
$env:FREEROUTING__PLUGIN__CLI_PATH = "$PWD\build\libs\freerouting-current-executable.jar"
# Or, if you built nativeCompile:
# $env:FREEROUTING__PLUGIN__CLI_PATH = "$PWD\build\native\nativeCompile\freerouting-cli.exe"
```

---

## 2. Shared Web UI & Python Bridge (No EDA Required)

Run these fast checks whenever modifying the UI, daemon protocol, or shared Python bridge:

```powershell
# 1. Generate build-time RouterSettings JSON Schema
.\gradlew.bat generateSettingsSchema

# 2. Run Shared Web UI automated tests (Node.js)
node --test integrations\shared\web-ui\tests\webui.test.mjs

# 3. Run Shared Python Bridge unit + real-daemon end-to-end tests
pytest integrations\shared\python\tests -v
```

### Interactive Browser Dev Mode (`F5` Reload)

```powershell
$env:PYTHONPATH = "$PWD\integrations\shared\python"

# Synthetic mock host (zero daemon needed)
python -m freerouting_bridge.dev_server --mode mock

# Real daemon against a fixture board
python -m freerouting_bridge.dev_server --mode daemon --fixture fixtures\Issue508-DAC2020_bm01.dsn
```

---

## 3. KiCad (v2.7 Pure Protobuf IPC)

Assumes **KiCad 10** is installed at `C:\Program Files\KiCad\10.0\`.

### Automated Tests

```powershell
python integrations\KiCad\tests\test_plugin_fallback.py
python integrations\KiCad\tests\test_ipc_mock_ci.py
python scripts\kicad\validate_pcm_package.py
```

### Live End-to-End Test in KiCad 10 GUI

1. Link the working tree directly into KiCad's user plugin folder (zero-reinstall dev loop):
   ```powershell
   ./scripts/dev/link-plugins.ps1 -KiCadVersion 10.0
   ```
2. Open KiCad 10 (`C:\Program Files\KiCad\10.0\bin\kicad.exe`), go to **Preferences > Plugins**, check **Enable KiCad API**, and restart KiCad.
3. Open any PCB in the PCB Editor and click the **Freerouting** toolbar button.
4. Verify:
   - Board name, copper layers, nets/components, and `.kicad_pro`/`.kicad_dru` rules load cleanly.
   - **Start Routing -> Pause -> Resume -> Stop & Keep Best** updates live metrics and canvas previews.
   - **Apply to Board** commits tracks/vias atomically (`Ctrl+Z` undoes the entire route in one step).
   - **Discard** cleans up preview copper without touching pre-existing tracks.

### Headless Real-IPC Test (KiCad 10.99 / 11 `kicad-cli`)

```powershell
# Terminal 1: Start headless KiCad IPC server
& "C:\Program Files\KiCad\10.99\bin\kicad-cli.exe" api-server `
    --socket "\\.\pipe\kicad-freerouting-test" `
    "path\to\board.kicad_pcb"

# Terminal 2: Run the pure-IPC plugin entrypoint against the pipe
$env:KICAD_API_SOCKET = "\\.\pipe\kicad-freerouting-test"
& "$env:LOCALAPPDATA/KiCad/10.99/python-environments/app.freerouting.kicad-plugin/Scripts/python.exe" `
    integrations\KiCad\kicad-freerouting\plugins\entry.py --socket "\\.\pipe\kicad-freerouting-test"
```

### Build & Smoke-Test Offline PCM Package

```powershell
python scripts\packaging\build-kicad-plugin.py `
    --version 2.7.0 `
    --platform windows-x64 `
    --cli-binary build\native\nativeCompile\freerouting-cli.exe `
    --output build\dist\freerouting-kicad-plugin-2.7.0-windows-x64.zip `
    --smoke-test
```

*(For local packaging smoke tests without GraalVM Native Image, pass `--cli-binary build\libs\freerouting-current-executable.jar`.)*  
To test the zip inside KiCad, open **Plugin and Content Manager > Install from File...** and select the generated `.zip`.

---

## 4. Autodesk Fusion Electronics

### Automated Tests

```powershell
python integrations\AutodeskFusion\tests\test_fusion_adapter.py
```

### Live End-to-End Test in Autodesk Fusion

1. Ensure `$env:FREEROUTING__PLUGIN__CLI_PATH` is set (or build the offline Add-In package below so `bin\windows-x64\freerouting-cli.exe` is bundled).
2. In **Autodesk Fusion** (Electronics PCB workspace), open **Utilities > Add-Ins > Scripts and Add-Ins**.
3. Click **`+` > `Script or add-in from device`** and select `c:\Work\freerouting\integrations\AutodeskFusion\add-in` (or the extracted `Freerouting` folder).
4. Toggle **Freerouting** on and click **Freerouting** under **UTILITIES > ADD-INS** to open the Shared Web UI (`925 × 970` `--app` pop-up window).

### Build & Smoke-Test Offline Add-In Package

```powershell
python scripts\packaging\build-fusion-plugin.py `
    --platform windows-x64 `
    --cli-binary build\native\nativeCompile\freerouting-cli.exe `
    --output build\dist\freerouting-fusion-addin-2.7.0-windows-x64.zip `
    --smoke-test
```

---

## 5. Altium Designer (.NET 8)

### Automated Tests (`xUnit`)

```powershell
dotnet test integrations\Altium\Freerouting.Altium.Daemon.Tests\Freerouting.Altium.Daemon.Tests.csproj
```

### Build & Smoke-Test Offline Extension Package

```powershell
python scripts\packaging\build-altium-plugin.py `
    --cli-binary build\native\nativeCompile\freerouting-cli.exe `
    --output build\dist\freerouting-altium-extension-2.7.0-windows-x64.zip `
    --smoke-test
```

*(Compiles `Freerouting.Altium.Extension.dll` against `\System\Altium.*.dll` when installed, or compile-time `AltiumSdkStubs` otherwise; never bundles stub DLLs.)*

### Live Installation

See [`integrations/Altium/README.md`](./Altium/README.md) for 1-click installation (`Install.cmd`) and testing inside Altium Designer (`X2.exe`).

---

## 6. Other Integrations

- **MCP Server:** [`integrations/mcp-server/README.md`](./mcp-server/README.md)
- **Autodesk EAGLE:** [`integrations/Eagle/README.md`](./Eagle/README.md)
- **EasyEDA:** [`integrations/EasyEDA/README.md`](./EasyEDA/README.md)
- **Target 3001!:** [`integrations/Target3001!/`](./Target3001!/)
