# Altium Designer Integration for Freerouting

This extension connects **Altium Designer (AD24–AD26)** on Windows with the **Freerouting** autorouter.

- **Zero Java & zero build tools required:** Bundles the native `freerouting-cli.exe` daemon over Windows Named Pipes (`NamedPipeDaemonClient`).
- **Unified Shared Web UI:** Runs in an Edge/Chrome `--app` window (`925 × 970`) with live routing progress, logs, schema-driven settings, and one-click diagnostics.
- **Native DXP Extraction & Back-Annotation:** Extracts `IPCB_Board` primitives at lossless 2.54 nm resolution and applies routed tracks/vias atomically (`Ctrl+Z` undoes the applied route).

> **Status:** Looking for community testers with Altium Designer 24–26 (see [#856](https://github.com/freerouting/freerouting/issues/856)).  
> For building from source or running `.NET 8` unit tests, see [`integrations/README.md`](../README.md).

---

## Installation (Windows 10 / 11, AD24–AD26)

### Option 1: Stable Release

1. Go to [GitHub Releases](https://github.com/freerouting/freerouting/releases).
2. Download **`freerouting-altium-extension-<version>-windows-x64.zip`**.
3. Extract the archive to a temporary folder.

### Option 2: Nightly / Snapshot Build

1. Go to the [Freerouting SNAPSHOT Release](https://github.com/freerouting/freerouting/releases/tag/SNAPSHOT).
2. Download **`freerouting-altium-extension-<version>-windows-x64.zip`**.
3. Extract the archive to a temporary folder.

### 1-Click Install

1. Close **Altium Designer** (`X2.exe`) if it is running.
2. Double-click **`Install.cmd`** inside the extracted folder (it requests Administrator privileges, auto-detects your Altium installation from the Windows Registry, and copies the extension DLLs, `.ins`/`.rcs` manifests, Shared Web UI, and `freerouting-cli.exe` into `C:\Program Files\Altium\AD<version>\System\`).

<!-- TODO: Screenshot — Install.cmd / PowerShell installer completing in Altium System directory -->

3. Restart **Altium Designer**.

*(To uninstall later, close Altium Designer and double-click **`Uninstall.cmd`**.)*

---

## Usage

1. Open any `.PcbDoc` file in **Altium Designer**.
2. Launch **Route > Auto Route > Freerouting** (or **Freerouting Auto-Router**).

<!-- TODO: Screenshot — Altium Designer Route menu showing Freerouting entry -->

3. The **Freerouting** companion window opens (`925 × 970`).
4. *(Optional)* Adjust **Basic Settings**, **Advanced Settings**, or **Routing Scope** for the current session.
5. Click **Start Routing** to extract the board, run `freerouting-cli.exe`, and back-annotate the routed tracks and vias onto your `.PcbDoc`.

<!-- TODO: Screenshot — Freerouting Web UI companion window alongside routed Altium .PcbDoc -->

*(Note: **Reload** is disabled in Altium Designer; use Altium's **Undo (`Ctrl+Z`)** if you want to revert an applied route.)*

---

## Reporting Issues

When reporting an Altium Designer issue (or sharing test feedback in [#856](https://github.com/freerouting/freerouting/issues/856)):
1. Click **Copy Diagnostics** in the bottom bar of the Freerouting window to copy the JSON diagnostics.
2. Open an issue at [github.com/freerouting/freerouting/issues/new/choose](https://github.com/freerouting/freerouting/issues/new/choose) (or reply in [#856](https://github.com/freerouting/freerouting/issues/856)) and include:
   - Your **Windows version** and **Altium Designer version** (e.g., AD24, AD25, AD26)
   - Whether you installed the **Stable** release or a **SNAPSHOT** build
   - The **Copy Diagnostics** output and any error text shown in the UI or Altium messages panel
   - A minimal `.PcbDoc` / `.dsn` test case if the issue is board-specific
