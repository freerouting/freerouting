# Freerouting Command Line Interface (CLI) Documentation

## Introduction

The Freerouting Command Line Interface (CLI) allows you to automate PCB routing tasks without using the graphical user interface (GUI). This is particularly useful for integrating Freerouting into scripts, build systems, or other software tools where automated routing is required.

This document provides detailed information on how to use Freerouting via the CLI, including available command-line options and how to adjust internal settings for advanced configurations.

## Usage

To run Freerouting from the command line, use the following syntax:

```bash
java -jar path/to/freerouting.jar [options]
```

Download the latest `freerouting-<version>.jar` from the [Releases page](https://github.com/freerouting/freerouting/releases) and substitute its path above.

## Command-Line Options

Below is a comprehensive list of command-line options available in Freerouting, organized by category.

### Input and Output Files

- **`-de [design input file]`**
  Loads a design file at startup. The input can be:
    - Specctra board (`.dsn`)
    - Specctra session file (`.ses` - optional)
    - Freerouting design rules file (`.rules` - optional)
    - KiCad custom design rules file (`.kicad_dru` - optional)
    - KiCad project file (`.kicad_pro` - optional)
    - KiCad board file (`.kicad_pcb` - optional)

  The DSN file is mandatory, while the SES, RULES, KiCad design rules (`.kicad_dru`), KiCad project (`.kicad_pro`), and KiCad board (`.kicad_pcb`) files are optional.
  They can be provided in any order, separately or combined with the `+` delimiter (e.g. `-de myboard.dsn+myboard.ses+myboard.rules` or `-de myboard.dsn+myboard.rules`). When a `.rules` file is loaded, its design rules, net classes, clearances, via definitions, and `(autoroute_settings ...)` / `(layer_rule ...)` parameters are applied to the board and autorouter configuration. If no rules file is explicitly specified, Freerouting still looks for an adjacent `<boardname>.rules` file in the same directory as the DSN file, but automatic `.rules` discovery is **deprecated** and logs a warning; pass `.rules` explicitly via `-de <design.dsn>+<rules.rules>` instead.

  KiCad writes only the clearances of its net classes into a DSN file: the custom rules of the board (`.kicad_dru`) are lost. When a `.kicad_dru` file is explicitly given (e.g. `-de myboard.dsn+myboard.kicad_dru` or `-de myboard.dsn myboard.kicad_dru`), Freerouting translates its minimum clearance rules into clearance classes of the board, as KiCad evaluates them: the last matching rule wins over the net class clearance, conditions on `NetClass`, `NetName`, `Type`, `Pad_Type`, `Reference`, `Parent`, `Pad_Number`, `memberOfFootprint()`, `hasNetclass()` and `isPlated()` are evaluated, and `(layer ...)` clauses are honoured. `intersectsCourtyard()`, `intersectsFrontCourtyard()` and `intersectsBackCourtyard()` (and the deprecated `insideCourtyard()` variants) are evaluated when the `.kicad_pcb` file is given too, against the courtyards of its footprints, for the pins, the zones and the traces and vias the DSN file fixes (`(type fix)`); for the copper the router adds, for copper at the edge of a courtyard, for a custom pad that crosses a courtyard with none of its corners (KiCad exports a custom pad as its convex hull), and for a courtyard that does not close, they cannot be evaluated. The exception is a lower clearance inside a courtyard, which routed traces may use there (see below). A `via_count` rule with a maximum of 0 (`(constraint via_count (max 0))`, for example on an RF net) takes the vias away from the nets it applies to: the router keeps them on one layer and leaves unrouted what it cannot connect there. A maximum above 0 is not translated. A part of a condition Freerouting cannot evaluate (for example a geometric function such as `intersectsArea()`) makes the rule apply wherever it may match, so the board is never less strict than KiCad. Every rule, constraint or condition that is not translated (creepage, track widths in a file without courtyard track width rules, ...) is reported as a warning in the log. A `.kicad_dru` file given with `-de` that cannot be read stops a command-line run. Unlike `.rules` files, an adjacent `<boardname>.kicad_dru` file is not loaded automatically unless explicitly passed as an input or `--feature_flags.load_adjacent_files=true` is set (see below).

  When the `.kicad_pcb` file is given and a `track_width` rule of the `.kicad_dru` file tests a courtyard, Freerouting translates the `track_width` rules of that file. Outside the courtyards the trace keeps its full width: `opt`, limited by `min` and `max`, or at least `min`. Inside a courtyard where the rules allow a narrower trace, the router prefers `opt` and falls back to `min` when it finds no path. A narrow piece may reach about half the full width beyond the courtyard edge. Traces may also use a lower clearance that the rules allow inside a courtyard; when the file has courtyard track width rules, only the nets those rules govern get it. Vias keep the outside clearance. The courtyards move with their components. This works with DSN and KiCad JSON input and needs no setting. Coupled differential pairs and the dedicated BGA and decoupling routing do not use these rules, and a trace that the router pushes aside can leave its courtyard.

  KiCad does not write the minimum track width of the board (`Board Setup > Constraints`) into a DSN file either, and its DRC reports every narrower trace as a `track_width` error. When a `.kicad_pro` file is explicitly given (e.g. `-de myboard.dsn+myboard.kicad_pro`), the larger of its `board.design_settings.rules.min_track_width` and `min_connection` (the minimum connection width, which the KiCad DRC also checks on traces, as `connection_width`) becomes the default of `--router.neck_width_um`, the narrowest trace the router may use, and the narrowest trace of the board: no automatic narrowing goes below it, not even the fallback strategies that relax the neck width (`no-neck`, `continue-no-neck`, `continue-fine-neck`, `continue-auto-neck`, `neck-100um`). A `--router.neck_width_um` given on the command line, in an environment variable, in the GUI or through the API still wins. A `.kicad_pro` file given with `-de` that cannot be read stops a command-line run; an adjacent `<boardname>.kicad_pro` file is not loaded automatically unless `--feature_flags.load_adjacent_files=true` is set (see below).

  KiCad exports the DSN file into the folder of its project. By default, only the KiCad files given with `-de` are read, so that a run does not depend on what else lies in the folder. When a `<boardname>.kicad_pro`, `<boardname>.kicad_dru` or `<boardname>.kicad_pcb` file lies next to `<boardname>.dsn` and no file of that kind is given with `-de`, it is not loaded, but a warning names it and prints the `-de` argument that would load it, for example:

  ```
  WARN   'myboard.kicad_pro', 'myboard.kicad_pcb' lie next to the design but are not loaded, because these KiCad files are only read when given with -de. The KiCad DRC checks the rules that the DSN file does not carry (minimum track width, custom rules, zone fills), so the routed board may fail it. To use them, run with: -de myboard.dsn+myboard.kicad_pro+myboard.kicad_pcb (or add --feature_flags.load_adjacent_files=true to load the files next to the design automatically)
  ```

  To load these files without naming them, opt in with `--feature_flags.load_adjacent_files=true` (also `"feature_flags": {"load_adjacent_files": true}` in `freerouting.json`, or the environment variable `FREEROUTING__FEATURE_FLAGS__LOAD_ADJACENT_FILES=true`). Each adjacent file of a kind that is not given with `-de` is then loaded as if it had been given, and the log names it with one line per file:

  ```
  INFO   Loading '/path/to/myboard.kicad_pro', found next to the design and not given with -de.
  ```

  A file given with `-de` is never replaced by the adjacent one, and is read only once. In the GUI, when a DSN design is opened (from the command line, the File menu or by drag and drop) and such files lie next to it, a dialog names them and asks whether to load them; with the flag, they are loaded without asking. The API and the MCP server never look for adjacent files, whatever the flag: they route the files they are given, and nothing else.

  KiCad does not write the copper to edge clearance and the hole clearance of the board into a DSN file either, but its DRC checks them (`copper_edge_clearance`, `hole_clearance`). When a `.kicad_pro` or a `.kicad_pcb` file is given, they become the defaults of `--router.copper_to_edge_clearance_um` and `--router.hole_clearance_um`: `board.design_settings.rules.min_copper_edge_clearance` and `min_hole_clearance` of the `.kicad_pro`, else the defaults that KiCad checks, 0.5 mm and 0.25 mm (always the case for a `.kicad_pcb` given alone). A value given on the command line, in an environment variable, in the GUI or through the API still wins. A pin closer to the board outline than this clearance can still be reached: the outline next to it does not block the traces of its own nets, as for a pin on the outline.

  KiCad writes a copper zone into a DSN file as a plane with the clearance of its net class: the clearance of the zone and its minimum width are lost, and the refill of the zone after the routing can remove copper that Freerouting counted on. When the `.kicad_pcb` file of the board is explicitly given (e.g. `-de myboard.dsn+myboard.kicad_pcb`), Freerouting reads the `clearance` and `min_thickness` of each zone and applies them to the plane of the same net and layer: where the traces of other nets leave less plane than the zone will keep, the plane counts as cut, and the pads on its islands as not connected. The connection of the pads to the zone is read as well (`connect_pads` of the zone, `thermal_gap`, `thermal_bridge_width`, and the `zone_connect`, `thermal_gap`, `thermal_bridge_width` and `thermal_bridge_angle` of a footprint or a pad): a pad with a thermal relief is connected to the plane only by the spokes that the refill keeps, a pad of a zone that connects no pads is never connected by the plane. One spoke is enough for a connection. The plane also stops at the thermal gap or the clearance of the pads of its own net, a trace or a via of the net is connected to the plane only where the fill reaches it, the fill keeps the copper to edge clearance of the project (or 0.5 mm, the default of KiCad, when no `.kicad_pro` sets one) to the board edge, and it follows the outline of the zone with its corners rounded or chamfered as the zone says (`smoothing`, `radius`). A board written by KiCad 5 or earlier has no `.kicad_pro`: it keeps its minimum track width in the board file, as `(setup (trace_min ...))`, and KiCad still checks it. When no `.kicad_pro` is given, that value is taken as the minimum track width of a `.kicad_pro` would be (default of `--router.neck_width_um`, narrowest trace of the board). The courtyards of the footprints (`F.CrtYd`, `B.CrtYd`) are read for the courtyard functions of a `.kicad_dru` (see above). Nothing else is read from the board file.

  A job of the API or the MCP server takes the same three KiCad files (`.kicad_dru`, `.kicad_pro`, `.kicad_pcb`) through `POST /v1/jobs/{jobId}/kicad` (MCP `upload_job_kicad_file`, or `upload_job_input_from_local_file` with the path of the file); see [the API documentation](API/API_v1.md).

- **`-do [design output file]`**
  Saves the routing results when the routing is finished. The output can be:
  - Specctra board (`.dsn`)
  - Specctra session file (`.ses`)
  - Autodesk Fusion script file (`.scr`)

  The output format is determined by the file extension provided.

- **`--gui.input_directory=[design input directory]`**
  Sets the default folder for the open design dialogs when using the GUI.

- **`-di [design input directory]`** (Deprecated)
  Legacy shorthand for `--gui.input_directory=[design input directory]`. A warning is logged when it is used and it will be removed in a future release.

- **`-dr [design rules file]`** (Deprecated)
  Reads design rules from an explicit `.rules` file. Deprecated and will be removed in a future release; pass `.rules` explicitly via `-de <design.dsn>+<rules.rules>` instead.

- **`-drc [design rules check json file]`**
  Writes the design rules check report in KiCad JSON DRC schema format.

### Routing Parameters

- **`--router.autorouter.max_passes=[number of passes]`**
  Sets the upper limit for the number of autorouter passes to perform. More passes may result in better optimization but will take longer.

- **`-mp [number of passes]`** (Deprecated)
  Legacy shorthand for `--router.autorouter.max_passes`. A warning is logged when it is used.

- **`--router.max_threads=[number of threads]`**
  Sets the global maximum thread ceiling across all routing stages (fanout, autorouter, and optimizer):
  - Default: One less than the number of logical processors on the system (`cores - 1`).
  - Set to `0` to use all available logical processors.
  - Acts as an upper bound: no individual stage will exceed this limit.

- **`--router.autorouter.max_threads=[number of threads]`**
  Sets the thread limit specifically for the autorouter stage (bounded by `--router.max_threads`).
  *Note:* The autorouter currently runs single-threaded; this setting is reserved for future multi-threaded passes.

- **`--router.optimizer.max_threads=[number of threads]`**
  Sets the thread limit specifically for the optimizer stage (bounded by `--router.max_threads`).

- **`-mt [number of threads]`** (Deprecated)
  Legacy shorthand for `--router.max_threads`. A warning is logged when it is used:
  - Setting `0` or less as a legacy shorthand to disable route optimization is deprecated; use `--router.optimizer.enabled=false` instead.
  - Increasing the number may improve performance on multi-core systems.

- **`--router.optimizer.enabled=[true|false]`**
  Runs the route optimizer after autorouting. Default is `true`.

- **`--router.optimizer.improvement_threshold=[percentage]`**
  Specifies the relative optimizer pass-improvement stopping threshold directly as a percentage (e.g. `2.5` = 2.5%, `5.5` = 5.5%):
  - Default: `2.5` (2.5%)
  - Practical ranges and tradeoffs:
    - `0.5 – 1.0` (0.5% – 1.0%): Precision mode. Maximizes via elimination on complex boards, but runs significantly longer with diminishing-return tail passes.
    - `2.0 – 2.5` (2.0% – 2.5%): Balanced default. Retains >80% of via reductions while cutting optimizer runtime by ~25%.
    - `3.5 – 5.0` (3.5% – 5.0%): Fast mode. Cuts optimizer runtime by ~45%, retaining ~65% of via reductions.
    - `> 5.5` (> 5.5%): Rapid prototyping. Stops after 1–2 passes; not recommended for production boards where via minimization matters.
  - Setting `0.0` continues optimization until `max_passes` is reached or no further improvements are possible.
  - *Note:* The legacy `-oit [percentage]` flag is deprecated but still applied. A warning is logged when it is used.

- **`--router.autorouter.ignore_net_classes=[net class names]`**
  Lists net classes to ignore during autorouting:
  - Provide a comma-separated list (e.g., `--router.autorouter.ignore_net_classes=GND,VCC`).
  - The autorouter will not route nets belonging to these classes.

- **`-inc [net class names]`** (Deprecated)
  Legacy shorthand for `--router.autorouter.ignore_net_classes`. A warning is logged when it is used and it will be removed in a future release.

- **`-im`** (Removed)
  No longer has any effect. Intermediate steps are not saved, and routing cannot be resumed
  from a checkpoint. A warning is logged when it is used.


### Optimization Strategies

- **`--router.optimizer.item_selection_strategy=[sequential|prioritized]`**
  Sets the item selection strategy for route optimization:
  - `sequential` (default): Processes items in order.
  - `prioritized`: Selects items based on calculated scores from previous rounds.

- **`-is [sequential | prioritized]`** (Deprecated)
  Legacy shorthand for `--router.optimizer.item_selection_strategy`. A warning is logged when it is used.

- **`-us [greedy | global | hybrid]`** and **`-hr [m:n]`** (Removed)
  No longer have any effect. The optimizer only uses the global optimal board update strategy.
  A warning is logged when they are used.

### Language and Localization

- **`-l [language code]`**
  Sets the language for the user interface:
  - Supported codes:
    - `en`: English
    - `de`: German
    - `zh`: Simplified Chinese
  - If unsupported, defaults to the system language or English.

### Host Integration

- **`-host [host_name host_version]`**
  Specifies the name and version of the host application if Freerouting is run as an external library or plugin.

### Debugging Options

- **`--debug.enable_detailed_logging=[true|false]`**
  Enables detailed trace logging to the log file. Default is `false`.
  - Effect: Sets the file logging level to TRACE. Note that this can generate very large log files.

- **`--debug.single_step_execution=[true|false]`**
  Enables single-step execution mode. Default is `false`.
  - Effect: Shows "Play", "Pause", "Next", and "Previous" buttons in the toolbar. The autorouter will start valid pauses at breakpoints (e.g. trace insertion).

- **`--debug.trace_insertion_delay=[milliseconds]`**
  Adds a delay in milliseconds after each trace insertion or major routing step. Default is `0`.
  - Effect: Slows down the routing process for visual debugging.

- **`--debug.filter_by_net=[net1,net2,...]`**
  Restricts debug actions (stepping, delays) to specific nets.
  - Format: Comma-separated list of net names or numbers (e.g. `Net1,Net #2,3`).
  - Effect: Other nets are routed at full speed.

### Miscellaneous Options

- **`--gui.dialog_confirmation_timeout=[seconds]`**
  Sets the dialog confirmation timeout:
  - Specifies the number of seconds before dialogs proceed with the default action.
  - Default is `20` seconds.

- **`-dct [seconds]`** (Deprecated)
  Legacy shorthand for `--gui.dialog_confirmation_timeout`. A warning is logged when it is used and it will be removed in a future release.

- **`--usage_and_diagnostic_data.basic_telemetry=[true|false]`**
  Enables or disables anonymous basic telemetry (application version, OS, Java version, and aggregate routing metrics, without profile IDs, file paths, or filenames). Default is `true`.

- **`--usage_and_diagnostic_data.extended_telemetry=[true|false]`**
  Opt-in toggle for pseudonymous extended telemetry (links events to your persistent profile ID). Default is `false`.

- **`--feature_flags.offline_mode=[true|false]`**
  Enables guaranteed offline mode when set to `true`. Disables all telemetry, skips update/version checks, makes zero outbound network requests, and avoids modifying `freerouting.json`. Default is `false`.

- **`--cli.progress_format=[none|ndjson]`**
  Selects the structured progress telemetry format emitted on stdout during headless CLI routing runs.
  - `none` (default): Disabled; standard human-readable console/log output is unchanged.
  - `ndjson`: Emits one single-line JSON object per routing pass or stage event (Newline-Delimited JSON), flushed immediately after each line. Each object includes `event`, `stage`, `pass`, `elapsed_seconds`, `message`, and—when available—`unrouted`, `clearance_violations`, `board_score`, and a structured `failures` summary (`total_nets`, `by_type`, `by_category`) from the board's routing failure log. Combine with `--logging.console.enabled=false` when piping stdout directly to a JSON line parser.

- **`--cli.daemon=[none|stdio|pipe]`**
  Runs `freerouting-cli` as a persistent bidirectional NDJSON IPC daemon (see `docs/cli-daemon-protocol.md`).
  - `none` (default): Standard one-shot CLI execution.
  - `stdio`: Cross-platform persistent daemon over `stdin`/`stdout`. Console logs are automatically redirected to `stderr` so `stdout` carries only NDJSON protocol frames.
  - `pipe`: Windows Named Pipes server (`\\.\pipe\<name>`) using overlapped I/O. Only supported on Windows.

- **`--cli.daemon_pipe=[name]`**
  Sets the Windows Named Pipe name when `--cli.daemon=pipe` is active (default: `freerouting-cli`, resolving to `\\.\pipe\freerouting-cli`). Must match `^[A-Za-z0-9._-]{1,128}$` (with optional `\\.\pipe\` prefix).

- **`--cli.daemon_max_frame_bytes=[bytes]`**
  Sets the maximum allowed size in bytes of a single incoming NDJSON frame in daemon mode (default: `67108864` / 64 MiB).

- **`--logging.console.enabled=[true|false]`**
  Enables or disables console logging. Default is `true`.

- **`--logging.console.level=[level]`**
  Sets the console logging level.
  - Valid values: `OFF`, `FATAL`, `ERROR`, `WARN`, `INFO` (default), `DEBUG`, `TRACE`, `ALL`.

- **`--logging.file.enabled=[true|false]`**
  Enables or disables file logging. Default is `true`.

- **`--logging.file.level=[level]`**
  Sets the file logging level. Default is `INFO`.

- **`--logging.file.location=[directory]`**
  Defines the directory where `freerouting.log` is stored.

- **`-dl`** (Deprecated)
  Legacy shorthand for `--logging.file.enabled=false`. A warning is logged when it is used and it will be removed in a future release.

- **`-ll [level]`** (Deprecated)
  Legacy shorthand for `--logging.console.level=[level]`. A warning is logged when it is used and it will be removed in a future release.

- **`--user_data_path=[directory]`**
  Defines the directory where configuration and user data files are stored.
  - Purpose:
    - `freerouting.json` (settings) will be read from this directory if it exists, or created there if it doesn't.
    - Saved routing jobs (`data/`) will be stored under this directory.
    - When `--logging.file.location` is not specified, `freerouting.log` will be created in this directory if `--user_data_path` is explicitly set, or in the platform default log directory if left at default.
  - Default locations:
    - **Windows:** `%APPDATA%\freerouting` (e.g. `C:\Users\<User>\AppData\Roaming\freerouting`)
    - **macOS:** `~/Library/Application Support/freerouting`
    - **Linux / POSIX:** `$XDG_CONFIG_HOME/freerouting` (default `~/.config/freerouting`)
  - Format constraint: Must use the `--user_data_path=path` syntax with an equals sign.
  - If the directory does not exist when Freerouting starts, it is created automatically on the first write (e.g. when `freerouting.json` is saved for the first time). A warning is printed to stderr if the initial `mkdirs()` attempt fails; the path is still registered and the directory will be created later.
  - This option takes priority over the `FREEROUTING__USER_DATA_PATH` environment variable and over `FREEROUTING__LOGGING__FILE__LOCATION`.

- **`-help`**
  Displays help information and exits.

- **`--version`**
  Prints the version (e.g. `Freerouting 2.6.0`) on stdout and exits with code 0, without reading the settings file, writing a log, or starting the GUI, the API server or the MCP server. Useful for tools that need to check that a Freerouting JAR runs and which version it is.

## Adjusting Internal Settings

Freerouting allows you to fine-tune its internal settings beyond the standard command-line options. To modify these settings, use the double dash `--` prefix followed by the setting name and its value.

**Syntax:**

```bash
java -jar freerouting.jar --setting_name=value
```

**Examples:**

- **Disable the GUI:**

  ```bash
  java -jar freerouting.jar --gui.enabled=false
  ```

- **Adjust the via cost:**

  ```bash
  java -jar freerouting.jar --router.scoring.via_costs=150
  ```

### List-valued settings

Settings whose value is a list (e.g. `api_server.endpoints`) accept a **comma-separated string** when set via CLI argument or environment variable. Whitespace around each comma is stripped automatically.

```bash
# Single endpoint
java -jar freerouting.jar --api_server.endpoints=http://0.0.0.0:37864

# Multiple endpoints (comma-separated)
java -jar freerouting.jar --api_server.endpoints=http://0.0.0.0:37864,http://127.0.0.1:37864
```

The equivalent environment-variable syntax is:

```bash
FREEROUTING__API_SERVER__ENDPOINTS=http://0.0.0.0:37864,http://127.0.0.1:37864
```

> **Note:** Commas are the chosen delimiter because URL characters that would normally include a comma are percent-encoded by browsers/tools, so plain commas in the string unambiguously mark element boundaries.

### Layer-specific settings (Arrays)

Settings for individual board layers can be specified as a comma-separated list of values, where each value corresponds to a layer in order (from the top-most layer to the bottom-most):

- **`--router.layers.routable=false,true`**: Sets which layers are active/routable (e.g. `false,true` disables layer 1 and enables layer 2).
- **`--router.layers.preferred_direction_horizontal=true,false`**: Sets if the preferred direction on each layer is horizontal (`true`) or vertical (`false`).

For example, to route a board using only the second (bottom) layer:

```bash
java -jar freerouting.jar -de MyBoard.dsn -do MyBoard.ses --router.layers.routable=false,true
```

The equivalent environment-variable syntax is:

```bash
FREEROUTING__ROUTER__LAYERS__ROUTABLE=false,true
FREEROUTING__ROUTER__LAYERS__PREFERRED_DIRECTION_HORIZONTAL=true,false
```

### RF Parameters

These flags match the RF controls in the KiCad plugin **Basic Settings** and **Advanced Settings** tabs. The longer field notes are in [settings.md](settings.md).

- **`--router.rf.enabled=[true|false]`**: Turns RF features on or off. Default is `true`. With `false`, Freerouting skips RF setup, width derivation, voltage clearance, surrogate scoring, RF layout suggestion, and neural RF placement or routing. The KiCad plugin **Basic Settings** tab exposes this as **RF Features**.
- **`--router.rf.derive_widths_from_stackup=[true|false]`**: Sets RF trace widths from the stackup and the impedance named on the net class or net label. Default is `false`. The calculated width wins over the class width exported by KiCad. A current estimate may warn, but it never widens the trace. The KiCad plugin **Basic Settings** tab exposes this as **Derive RF Widths From Stackup**. See [RF net classes](rf-net-classes.md).
- **`--router.rf.max_temperature_rise_c=[celsius]`**: Temperature rise used by the RF current estimate. Default is `20`. The KiCad plugin **Advanced Settings** tab exposes this as **Max Temperature Rise C**.
- **`--router.rf.apply_voltage_clearance=[true|false]`**: Raises clearance from the RF peak voltage. Default is `false`. With the setting off, the spacing is only reported. The KiCad plugin **Basic Settings** tab exposes this as **Apply RF Voltage Clearance**.
- **`--router.rf.outer_layer_coating=[none|polymer]`**: Outer-layer coating for the voltage spacing table. Default is `none`. Ordinary solder mask should not automatically be counted as `polymer`. The KiCad plugin **Advanced Settings** tab exposes this as **Outer Layer Coating**.
- **`--router.rf.voltage_clearance_factor=[factor]`**: Multiplier for the voltage spacing. Default is `1.0`, and values below `1.0` are treated as `1.0`. The KiCad plugin **Advanced Settings** tab exposes this as **Voltage Clearance Factor**.
- **`--router.rf.ground_beside_trace=[ignore|auto]`**: Used only when `--router.rf.derive_widths_from_stackup=true`. `ignore` keeps the microstrip width. `auto` uses the coplanar calculation when the board and the fill clearance allow it. Default is `auto`. The KiCad plugin **Advanced Settings** tab exposes this as **Ground Beside Trace**.
- **`--router.rf.surrogate_model=[path]`**: Path of a versioned RF surrogate model file. Default is unset. With no file, routing is unchanged, and neural routing or neural placement changes nothing. The KiCad plugin **Basic Settings** tab exposes this as **RF Scoring Network (v23_measured)**.
- **`--router.rf.neural_routing=[true|false]`**: Turns experimental neural RF routing on or off. Default is `false`. The step also needs `--router.rf.enabled=true` and a surrogate model. The KiCad plugin **Basic Settings** tab exposes this as **Neural RF Routing**.
- **`--router.rf.neural_placement=[true|false]`**: Turns experimental neural RF placement on or off. Default is `false`. The step also needs `--router.rf.enabled=true` and a surrogate model. There is no general auto-placer. The KiCad plugin **Basic Settings** tab exposes this as **Neural RF Placement**.
- **`--router.rf.neural_candidates=[count]`**: Maximum alternatives tried for one RF chain or one placement round. Default is `8`. Used only when neural routing or neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Candidates**.
- **`--router.rf.neural_identical_mm=[mm]`**: A candidate whose measured lengths and distances all differ from the original by less than this many millimeters, with the same counts, is rejected as identical. Default is `0.02`. Used only when neural routing or neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Identical (mm)**.
- **`--router.rf.neural_perturbation_mm=[mm]`**: Length and distance inputs of a candidate are varied by up to this many millimeters when the gain is checked. Default is `0.02`. Used only when neural routing or neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Perturbation (mm)**.
- **`--router.rf.neural_perturbation_count=[count]`**: Number of fixed, repeatable perturbations used to test a candidate gain. The lowest combined bidirectional gain is compared with the known network error. Default is `20`. Used only when neural routing or neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Perturbation Count**.
- **`--router.rf.neural_max_length_increase=[fraction]`**: A neural candidate is rejected when the signal path or the chain copper is longer than the original by more than this fraction. Default is `0.02`, which is 2 percent. This is not a millimeter value. The limit applies only to neural candidates. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Max Length Increase**.
- **`--router.rf.placement_max_move_mm=[mm]`**: Maximum neural placement move in millimeters. Default is `2.0`. Neural placement tries 0.5 mm steps up to this distance, plus 90-degree rotations. Used only when neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Max Move (mm)**.
- **`--router.rf.placement_exclude=[references]`**: Component references that neural placement and RF layout suggestion must not move. Default is empty. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Exclude**. Example: `--router.rf.placement_exclude=J1,U2`.
- **`--router.rf.placement_allow=[references]`**: Used only when footprint locks are unknown. Only these named components may move during neural placement or RF layout suggestion. Default is empty. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Allow**.
- **`--router.rf.placement_allow_all=[true|false]`**: Used only when footprint locks are unknown. When `true`, every otherwise movable component may move during neural placement or RF layout suggestion. Default is `false`. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Allow All**.
- **`--router.rf.layout_suggestion=[true|false]`**: Places unlocked components by schematic page and connection. The layout is improved iteratively. Network suggestions are kept only when the result is better. Locked components stay where they are. Placement stays inside the Edge.Cuts board outline. Default is `false`. If no layout model is loaded, page and connection placement still run. The KiCad plugin **Basic Settings** tab exposes this as **RF Layout Suggestion**. See [RF net classes](rf-net-classes.md).
- **`--router.rf.layout_model=[directory]`**: Directory of the `v22_layout` network. Default is unset, which turns it off. When set, its poses give one starting layout and suggestions during the search. A suggestion is kept only when the score improves. If the network cannot be loaded, placement stops with an error. Weights stay outside the repository. The KiCad plugin **Basic Settings** tab exposes this as **Layout Network (v22_layout)**.
- **`--router.rf.layout_graph_model=[path]`**: Directory or `.json` file of the `v26_2/B` graph placement network. Default is unset, which turns it off. It is used like `v22_layout`. Its suggestions depend on the connections and are recomputed during the search. It needs circuit-following placement. The KiCad plugin **Basic Settings** tab exposes this as **Graph Placement Network (v26_2/B)**.
- **`--router.rf.layout_rf_scoring=[true|false]`**: When `true`, layout placement routes the RF chains on a copy of the board, scores them with the `v23_measured` network named by `router.rf.surrogate_model`, and lets that score count when choosing between layouts. The both-ways check and the RF rules apply. Scores outside the training range are marked in the log. Default is `false`. If the network cannot be loaded or the board has no scorable RF chain, placement stops with an error. The KiCad plugin **Basic Settings** tab exposes this as **Score Placement With RF Network**.
- **`--router.rf.layout_effort=[Fast|Normal|Thorough]`**: How much work iterative layout placement does: `Fast`, `Normal` (default) or `Thorough`. Each level has a fixed number of steps and a fixed seed, so the result is repeatable. `Normal` and `Thorough` start from several layouts. `Thorough` also learns from short routing rounds. The KiCad plugin **Basic Settings** tab exposes this as **Placement Effort**.
- **`--router.rf.layout_band=[band]`**: Frequency band used as a layout-model feature, for example `UHF` or `VHF`. Default is unset, which the model treats as UHF. Used only when layout suggestion is on. The KiCad plugin **Advanced Settings** tab exposes this as **Layout Band**.
- **`--router.rf.omit_rf_cans=[true|false]`**: When `true`, layout placement leaves RF shield cans unmoved. Default is `false`. Used only when layout suggestion is on. The KiCad plugin **Basic Settings** tab exposes this as **Omit RF Cans**.
- **`--router.rf.layout_page_together=[true|false]`**: Keep parts from the same schematic page together. Default is `true`. Used only when layout suggestion is on. The KiCad plugin **Basic Settings** tab exposes this as **Keep Parts From The Same Page Together**.
- **`--router.rf.layout_place_in_cans=[true|false]`**: Place unlocked parts inside the RF can of their page. Default is `false`. Used only when layout suggestion is on. The KiCad plugin **Basic Settings** tab exposes this as **Place Parts Inside The Page RF Can**.
- **`--router.rf.layout_rotation_step=[degrees]`**: Rotation step in degrees. Default is `90`. Moved parts end on absolute multiples of the step. Other angles only when chosen. The KiCad plugin **Basic Settings** tab exposes this as **Rotation Step**.
- **`--router.rf.layout_spacing=[factor]`**: Routing room kept between parts by layout placement, from `0` to `4`. Default is `2.0`. `0` turns it off and larger values leave more room. Pads of different nets on two parts always keep the clearance the board rules give that pair, up to 2 mm. The KiCad plugin **Basic Settings** tab exposes this as **Routing Room**.
- **`--router.rf.layout_rf_weight=[value]`**: Weight of RF connection length in layout placement. An ordinary connection weighs 1. Default is `4.0`.
- **`--router.rf.layout_supply_weight=[value]`**: Weight of supply connection length in layout placement. An ordinary connection weighs 1. Default is `0.15`.
- **`--router.rf.layout_decoupling_weight=[value]`**: Weight that pulls a decoupling capacitor to the supply pin it serves. Default is `3.0`.
- **`--router.rf.layout_page_weight=[value]`**: Weight that keeps a part inside the area of its schematic page. Default is `4.0`.
- **`--router.rf.layout_rf_separation_mm=[value]`**: Wanted distance in millimetres between the input and output of an RF stage. Default is `10.0`.
- **`--router.rf.layout_rf_nets=[names]`**: Net classes or nets that layout placement treats as RF, besides those with RF values or an RF class name. `*` matches any text. Separate entries with commas. Default is empty.
- **`--router.rf.layout_place_timeout=[HH:MM:SS]`**: Optional time limit that stops the placement improvement search early. Default is unset, so only the fixed step limit applies.
- **`--router.rf.layout_can_assignments=[assignments]`**: Which parts belong to which RF can when a page has several cans. Format `SH1:U1,C1;SH2:U2`. Empty leaves those parts outside. The KiCad plugin **Basic Settings** tab exposes this as **RF Can Assignments**.

### Meander & Length-Tuning Parameters

- **`--router.length_tuning=[true|false]`**: Enables post-route length tuning when supported by the pipeline. Default is `false` (per-job opt-in; global gate `--feature_flags.length_tuning` defaults to `true`).
- **`--router.coupled_diff_pair_routing=[true|false]`**: Enables coupled virtual-trunk differential-pair routing for registered pairs with explicit coupled spacing constraints (`gap > 0`). Default is `false` (per-job opt-in; global gate `--feature_flags.diff_pair_routing` defaults to `true`).
- **`--router.auto_detect_diff_pairs=[true|false]`**: Automatically detects differential pairs from net names (honoring exclusions) and applies DRC-clamped coupled spacing and `3W` meander defaults during board setup. Default is `false`.
- **`--router.diff_pair_target_impedance_ohms=[ohms]`**: Optional target differential impedance in ohms (e.g., `90` or `100`) solved against `--router.stackup_profile` into dedicated differential-pair net classes and `3W` meander spacing. Default is unset (`null`).
- **`--router.stackup_profile=[auto|2layer|4layer|6layer]`**: Stackup used when solving `--router.diff_pair_target_impedance_ohms`. Default is `auto`. An explicit preset wins; `auto` uses the board's KiCad stackup when present, then the built-in presets.
- **`--router.meander_min_amplitude_mm=[mm]`**: Minimum excursion amplitude for meander patterns in millimeters. Default is `0.2`.
- **`--router.meander_max_amplitude_mm=[mm]`**: Maximum excursion amplitude for meander patterns in millimeters. Default is `1.0`.
- **`--router.meander_spacing_mm=[mm]`**: Center-to-center spacing between parallel meander legs in millimeters. Default is `0.6`.
- **`--router.meander_self_spacing_factor=[factor]`**: Minimum spacing multiplier relative to trace width (e.g. `3.0` for 3W). Default is `3.0`.
- **`--router.meander_corner_style=[FILLET|CHAMFER]`**: Corner geometry for meander turns. Default is `FILLET`.
- **`--router.meander_radius_percentage=[0..100]`**: Corner rounding or chamfer radius percentage. Default is `80.0`.
- **`--router.meander_single_sided=[true|false]`**: Restricts meanders to one side of the baseline trace (`true`) or allows two-sided excursions (`false`). Default is `false`.

### API Server Settings

| Setting | Type | Description |
|---------|------|-------------|
| `api_server.enabled` | Boolean | Enable or disable the built-in REST API server. |
| `api_server.http_allowed` | Boolean | Allow plain HTTP connections (in addition to HTTPS). |
| `api_server.endpoints` | String list | Comma-separated list of `protocol://host:port` endpoints the server will bind to. Default: `http://127.0.0.1:37864`. |
| `api_server.authentication.enabled` | Boolean | Require API-key authentication. Default: `true`. |
| `api_server.cors_origins` | String | Comma-separated CORS origin allowlist (use `*` for all origins). |

**Example — expose to all network interfaces without authentication (Docker or LAN):**

```bash
java -jar freerouting-executable.jar \
  --gui.enabled=false \
  --api_server.enabled=true \
  --api_server.authentication.enabled=false \
  --api_server.endpoints=http://0.0.0.0:37864
```

For a complete self-hosting walkthrough — including Docker Compose, systemd, and platform-specific notes — see the [Self-Hosting Guide](self-hosting.md).

## Examples

Below are some common usage examples to help you get started.

### Example 1: Basic Autorouting

Autoroute a design and save the results:

```bash
java -jar freerouting.jar -de MyBoard.dsn -do MyBoard.ses
```

- Loads `MyBoard.dsn`.
- Performs autorouting.
- Saves the routed design to `MyBoard.ses`.

### Example 2: Ignoring Specific Net Classes

Ignore the `GND` and `VCC` net classes during routing:

```bash
java -jar freerouting.jar -de MyBoard.dsn -do MyBoard.ses -inc GND,VCC
```

- Nets in the `GND` and `VCC` classes will not be routed.
- Useful when you plan to route these nets manually.

### Example 3: Limiting the Number of Passes and Threads

Limit the autorouter to 10 passes and use 4 threads:

```bash
java -jar freerouting.jar -de MyBoard.dsn -do MyBoard.ses -mp 10 -mt 4
```

- Sets a cap on routing time and resource usage.
- Adjust `-mt` based on your system's capabilities.

## Conclusion

By leveraging Freerouting's CLI, you can integrate advanced PCB routing into your automated workflows, scripts, or applications. The flexibility of command-line options and internal settings allows for customized routing solutions tailored to your project's requirements.

For further customization and advanced configurations, refer to the [Settings Documentation](settings.md) and other resources provided with Freerouting.
