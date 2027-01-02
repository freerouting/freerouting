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

4. *(Optional)* Adjust **Basic Settings**, **Advanced Settings**, or **Routing Scope** (changes apply immediately for the current session). The RF and neural controls are listed below. Units, defaults, and the effect of changing each value are in [`docs/settings.md`](../../docs/settings.md). Turning **RF Features** off leaves the other RF values stored, but the engine ignores them until RF features are on again.

   **Basic Settings**

   - **RF Features** (`router.rf.enabled`, default on): Turns RF setup, width derivation, voltage clearance, surrogate scoring, layout suggestion, and the neural RF steps on or off.
   - **Derive RF Widths From Stackup** (`router.rf.derive_widths_from_stackup`, default off): Sets the width of a net with an RF impedance from the stackup of each supported signal layer.
   - **Apply RF Voltage Clearance** (`router.rf.apply_voltage_clearance`, default off): Raises clearance from the RF peak voltage. With the control off, the spacing is calculated and reported only.
   - **Neural RF Routing** (`router.rf.neural_routing`, default off): After optimization, tries legal route alternatives for each scorable RF chain. The network only ranks those candidates. The step needs a surrogate model and stays off when **RF Features** is off.
   - **Neural RF Placement** (`router.rf.neural_placement`, default off): Before fanout, tries 90-degree rotations and small moves of unlocked RF-chain components, then reroutes the chain. There is no general auto-placer. The step needs a surrogate model and stays off when **RF Features** is off.
   - **RF Layout Suggestion** (`router.rf.layout_suggestion`, default off): Places unlocked components by schematic page and connection. The layout is improved iteratively, and suggestions from the networks below are kept only when the result is better. The window shows the round, the score, missing connections and network use. **Stop & Keep Best** keeps the best layout so far. Locked components stay where they are. Placement stays inside the Edge.Cuts board outline. The model files stay outside the repository.
   - **Omit RF Cans** (`router.rf.omit_rf_cans`, default off): Leaves RF shield cans unmoved during layout suggestion. Used only when **RF Layout Suggestion** is on.
   - **Keep Parts From The Same Page Together** (`router.rf.layout_page_together`, default on): Gives each schematic page its own area. Used only when **RF Layout Suggestion** is on. The page instance is the KiCad path, not only the sheet file name.
   - **Place Parts Inside The Page RF Can** (`router.rf.layout_place_in_cans`, default off): Places unlocked parts of a page inside that page's RF can. There is no training data for boards with cans. With the setting off, cans stay where they are.
   - **Rotation Step** (`router.rf.layout_rotation_step`, default 90): Moved parts end on 0, 90, 180 or 270 degrees. Other angles only when chosen.
   - **Routing Room** (`router.rf.layout_spacing`, default 2.0, range 0 to 4): Room left between parts for traces and plane vias. `0` turns it off and larger values leave more room.
   - **Placement Effort** (`router.rf.layout_effort`, default `Normal`): How much work iterative layout placement does: `Fast`, `Normal` (default) or `Thorough`. Each level has a fixed number of steps and a fixed seed, so the result is repeatable. `Normal` and `Thorough` start from several layouts. `Thorough` also learns from short routing rounds.
   - **Layout Network (v22_layout)** (`router.rf.layout_model`, default unset): Directory of the `v22_layout` network. Default is unset, which turns it off. When set, its poses give one starting layout and suggestions during the search. A suggestion is kept only when the score improves. If the network cannot be loaded, placement stops with an error. Weights stay outside the repository.
   - **Graph Placement Network (v26_2/B)** (`router.rf.layout_graph_model`, default unset): Directory or `.json` file of the `v26_2/B` graph placement network. Default is unset, which turns it off. It is used like `v22_layout`. Its suggestions depend on the connections and are recomputed during the search. It needs circuit-following placement.
   - **Score Placement With RF Network** (`router.rf.layout_rf_scoring`, default off): When `true`, layout placement routes the RF chains on a copy of the board, scores them with the `v23_measured` network named by `router.rf.surrogate_model`, and lets that score count when choosing between layouts. The both-ways check and the RF rules apply. Scores outside the training range are marked in the log. Default is `false`. If the network cannot be loaded or the board has no scorable RF chain, placement stops with an error.
   - **RF Scoring Network (v23_measured)** (`router.rf.surrogate_model`, default unset): Path of the RF surrogate model file. With no file, routing is unchanged, and neural routing or neural placement changes nothing. Model files stay outside the repository.
   - **RF Can Assignments** (`router.rf.layout_can_assignments`, default empty): Which parts belong to which can when a page has several cans. Format `SH1:U1,C1;SH2:U2`. Empty leaves those parts outside.

   **Advanced Settings**

   - **Max Temperature Rise C** (`router.rf.max_temperature_rise_c`, default 20): Temperature rise in degrees Celsius used by the RF current estimate.
   - **Outer Layer Coating** (`router.rf.outer_layer_coating`, default `none`): Outer-layer coating used by the voltage spacing table. `polymer` means a permanent polymer coating. Ordinary solder mask is not that coating.
   - **Voltage Clearance Factor** (`router.rf.voltage_clearance_factor`, default 1.0): Multiplier applied to the voltage spacing. Values below 1.0 are treated as 1.0.
   - **Ground Beside Trace** (`router.rf.ground_beside_trace`, default `auto`): Used only when **Derive RF Widths From Stackup** is on. `ignore` keeps the microstrip width. `auto` uses the coplanar calculation when the board and the fill clearance allow it.
   - **Neural Candidates** (`router.rf.neural_candidates`, default 8): Maximum alternatives tried for one RF chain during neural routing, or for one placement round during neural placement. Used only when **Neural RF Routing** or **Neural RF Placement** is on.
   - **Neural Identical (mm)** (`router.rf.neural_identical_mm`, default 0.02): A candidate is rejected as identical when the measured counts match the original and every other measured length or distance differs from the original by less than this many millimetres.
   - **Neural Perturbation (mm)** (`router.rf.neural_perturbation_mm`, default 0.02): When a neural candidate gain is checked, the candidate length and distance inputs are shifted by up to this many millimetres. A larger value makes that check stricter.
   - **Neural Perturbation Count** (`router.rf.neural_perturbation_count`, default 20): Number of fixed, repeatable perturbations used to test a candidate gain. The lowest combined gain is compared with the known network error.
   - **Neural Max Length Increase** (`router.rf.neural_max_length_increase`, default 0.02): Fraction, not millimetres. A neural candidate is rejected when the signal path or the chain copper is longer than the original by more than this fraction. 0.02 is 2 percent. This limit applies only to neural candidates.
   - **Placement Max Move (mm)** (`router.rf.placement_max_move_mm`, default 2.0): Maximum neural placement move in millimetres. Neural placement tries 0.5 mm steps up to this distance, plus 90-degree rotations.
   - **Placement Exclude** (`router.rf.placement_exclude`, default empty): Component references that neural placement and RF layout suggestion must not move. Enter a comma-separated list.
   - **Placement Allow** (`router.rf.placement_allow`, default empty): Used only when footprint locks are unknown. Only these named components may move.
   - **Placement Allow All** (`router.rf.placement_allow_all`, default off): Used only when footprint locks are unknown. When on, every otherwise movable component may move.
   - **Layout Band** (`router.rf.layout_band`, default unset): Frequency band used as a layout-model feature, for example `UHF` or `VHF`. Unset is treated as UHF. Used only when **RF Layout Suggestion** is on.

   CLI examples: `--router.rf.layout_suggestion=true`, `--router.rf.layout_model=/path/to/v22_layout`, `--router.rf.layout_effort=Thorough`, `--router.rf.layout_page_together=true`, `--router.rf.layout_place_in_cans=false`, `--router.rf.layout_rotation_step=90`, `--router.rf.layout_spacing=2.0`, `--router.rf.omit_rf_cans=true`, `--router.rf.neural_candidates=8`, and `--router.rf.neural_perturbation_mm=0.02`. The plugin reads each footprint page from the live board first, then from the `.kicad_pcb`. If schematic files are present, the plugin window warns about parts missing on one side or placed on another page. The schematic and the board page data are never changed.

   The plugin reads positions, zones and the board outline from the open board, including outline segments inside footprints. If it has to read the saved file and the board has unsaved changes, it asks you to save first. Before a moved or turned part is written, the plugin compares it with the original. If anything other than position and rotation would change, such as a 3D model, text or field, nothing is written and the window says why. One undo in KiCad restores the whole layout.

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
