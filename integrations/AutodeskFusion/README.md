# Autodesk Fusion Integration for Freerouting

This add-in connects **Autodesk Fusion Electronics** (2D PCB workspace) with the **Freerouting** autorouter.

- **Zero Java prerequisite:** Bundles the native `freerouting-cli` daemon for Windows and macOS.
- **Unified Web UI:** Runs in a companion Edge/Chrome `--app` window (`925 × 970`) with live metrics, logs, schema-driven settings, and one-click diagnostics.
- **Automated export & apply:** Exports the active 2D PCB via `freerouting_fusion_plugin.ulp` and applies routed tracks/vias cleanly with `SET CONFIRM YES;` (no confirmation pop-up).

> For building from source, local development, or running automated tests, see [`integrations/README.md`](../README.md).

---

## Installation

### Option 1: Stable Release

1. Go to [GitHub Releases](https://github.com/freerouting/freerouting/releases).
2. Download **`freerouting-fusion-addin-<version>.zip`**.
3. Extract the archive to a permanent folder on your machine (for example `C:\Tools\FreeroutingFusion\`). Inside you will find a **`Freerouting`** subfolder containing `Freerouting.manifest` and `Freerouting.py`.

### Option 2: Nightly / Snapshot Build

1. Go to the [Freerouting SNAPSHOT Release](https://github.com/freerouting/freerouting/releases/tag/SNAPSHOT).
2. Download **`freerouting-fusion-addin-<version>.zip`**.
3. Extract the archive as described above.

### Loading the Add-In in Autodesk Fusion

1. Open **Autodesk Fusion** and switch to a **2D PCB** document (Electronics workspace).
2. Open **Utilities > Add-Ins > Scripts and Add-Ins** (`Shift+S`).
3. Click the **`+`** dropdown button and choose **Script or add-in from device**.

<!-- TODO: Screenshot — Fusion Scripts and Add-Ins "+" dropdown showing "Script or add-in from device" -->

4. Select the extracted **`Freerouting`** folder (the folder directly containing `Freerouting.manifest` and `Freerouting.py`).
5. Toggle **Freerouting** **on** under **Run** (optionally check **Run on Startup**), then click **Close**.

<!-- TODO: Screenshot — Fusion Scripts and Add-Ins list with Freerouting toggled on -->

---

## Usage

1. In the 2D PCB **UTILITIES** tab, click the **Freerouting** icon in the **ADD-INS** toolbar panel.

<!-- TODO: Screenshot — Fusion UTILITIES > ADD-INS toolbar showing the Freerouting icon -->

2. The **Freerouting** companion window opens (`925 × 970`).
3. *(Optional)* Adjust **Basic Settings** or **Advanced Settings** for the current session.
4. Click **Start Routing** to export, route, and apply the routed tracks and vias to your Fusion 2D PCB.

<!-- TODO: Screenshot — Freerouting Web UI companion window alongside routed Fusion 2D PCB -->

*(Note: **Reload** is disabled in Autodesk Fusion because routed `.scr` scripts are applied directly; use Fusion's **Undo (`Ctrl+Z`)** if you want to revert an applied route.)*

---

## Reporting Issues

When reporting an Autodesk Fusion issue:
1. Click **Copy Diagnostics** in the bottom bar of the Freerouting window to copy the JSON diagnostics.
2. Open an issue at [github.com/freerouting/freerouting/issues/new/choose](https://github.com/freerouting/freerouting/issues/new/choose) and include:
   - Your **OS** and **Autodesk Fusion version**
   - Whether you installed the **Stable** release or a **SNAPSHOT** build
   - The **Copy Diagnostics** output and any error banner text shown in the UI
   - Fusion's ULP log if relevant (`%LOCALAPPDATA%\freerouting\logs\fusion\fusion2freerouting.log`)
