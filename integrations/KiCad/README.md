# KiCad Integration for Freerouting

This integration connects **KiCad 9 / 10 / 11+** PCB Editor directly with the **Freerouting** autorouter over KiCad's native Protobuf IPC API (`kipy`).

- **Zero Java prerequisite:** Bundles the native `freerouting-cli` daemon for Windows, Linux, and macOS.
- **No DSN/SES round-trip:** Reads board geometry, footprint locks, `.kicad_pro`, and `.kicad_dru` rules directly in memory and writes tracks, vias, and moved footprints back atomically (`Ctrl+Z` undoes the entire route in one step). Before writing a moved footprint, the plugin checks that it still exists, is still unlocked, and is still where it was when the board was read. If a check fails, nothing is written.
- **Live progress & rollback:** Streams live pass previews onto the KiCad canvas and supports **Pause**, **Resume**, **Stop & Keep Best**, **Abort**, and **Reload** (to restore the pre-routing board).

> For building from source, local development linking, or running automated tests, see [`integrations/README.md`](../README.md).

---

## Installation

### Option 1: Stable Release (KiCad Plugin and Content Manager — Recommended)

1. Open **KiCad 9.0 or newer**.
2. Open **Tools > Plugin and Content Manager** (`Ctrl+M` in PCB Editor).
3. Search for **Freerouting**, click **Install**, and click **Apply Changes**.

<!-- TODO: Screenshot — KiCad Plugin and Content Manager showing Freerouting -->

*Alternatively, download `freerouting-kicad-plugin-<version>.zip` from [GitHub Releases](https://github.com/freerouting/freerouting/releases) and use **Plugin and Content Manager > Install from File...**.*

### Option 2: Nightly / Snapshot Build

1. Go to the [Freerouting SNAPSHOT Release](https://github.com/freerouting/freerouting/releases/tag/SNAPSHOT).
2. Download **`freerouting-kicad-plugin-<version>.zip`**.
3. In KiCad, open **Tools > Plugin and Content Manager**.
4. Click **Install from File...** and select the downloaded `.zip` archive.

<!-- TODO: Screenshot — KiCad Plugin and Content Manager "Install from File..." dialog -->

---

## First-Time Setup in KiCad

KiCad disables its Protobuf IPC server by default. Enable it once before using Freerouting:

1. Open KiCad **Preferences > Plugins**.
2. Check **Enable KiCad API**.
3. Restart KiCad.

*(If you launch Freerouting without enabling this first, the Freerouting window will still open and show a reminder with these exact steps.)*

<!-- TODO: Screenshot — KiCad Preferences > Plugins with "Enable KiCad API" checked -->

---

## Usage

1. Open your `.kicad_pcb` design in **KiCad PCB Editor**.
2. Click the **Freerouting** toolbar icon (or **Tools > External Plugins > Freerouting**).
3. The **Freerouting** companion window opens automatically.

<!-- TODO: Screenshot — Freerouting Web UI companion window connected to KiCad -->

4. *(Optional)* Adjust **Basic Settings**, **Advanced Settings**, or **Routing Scope** (changes apply immediately for the current session). **Basic Settings** includes **RF Features** (`router.rf.enabled`, default on), **Neural RF Placement** (`router.rf.neural_placement`, default off), **RF Layout Suggestion** (`router.rf.layout_suggestion`, default off), **Omit RF Cans** (`router.rf.omit_rf_cans`, default off), and the other RF feature switches. **RF Layout Suggestion** places unlocked components with the trained layout model named by `router.rf.layout_model`. Locked components stay where they are. Placement stays inside the Edge.Cuts board outline. **Omit RF Cans** leaves RF shield cans unmoved. The model files stay outside the repository. CLI: `--router.rf.layout_suggestion=true`, `--router.rf.layout_model=/path/to/v22_layout`, and `--router.rf.omit_rf_cans=true`.
5. Click **Start Routing**:
   - Watch live metrics, logs, and canvas previews as Freerouting routes and optimizes the board.
   - Use **Pause / Resume**, **Stop & Keep Best**, or **Abort** at any time.
   - Click **Reload** after routing if you want to revert to the pre-routing board state.

<!-- TODO: Screenshot — KiCad PCB Editor showing routed tracks and vias after completion -->

---

## Reporting Issues

When reporting a KiCad plugin issue:
1. Click **Copy Diagnostics** in the bottom bar of the Freerouting window to copy the JSON diagnostics (host KiCad version, Freerouting version, plugin settings, and recent routing logs).
2. Open an issue at [github.com/freerouting/freerouting/issues/new/choose](https://github.com/freerouting/freerouting/issues/new/choose) and include:
   - Your **OS** and **KiCad version** (e.g., Windows 11, KiCad 10.0.2)
   - Whether you installed the **Stable** release or a **SNAPSHOT** build
   - The **Copy Diagnostics** output
   - A minimal `.kicad_pcb` / `.kicad_pro` / `.kicad_dru` sample (or steps to reproduce) if the issue is board-specific
