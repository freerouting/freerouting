## Freerouting Settings Documentation

Freerouting uses a flexible settings system that allows users to customize various aspects of the application's behavior. These settings can be managed through a JSON configuration file, command-line arguments, or environment variables.

### Settings File (JSON)

The primary way to configure Freerouting is through a JSON settings file. This file contains key-value pairs for different settings and is usually located in the `%temp%\freerouting` directory (`%temp%` refers to your system's temporary folder). The file is created during Freerouting's first run if it doesn't already exist. The `"version"` field is set automatically to match your installed build.

```json
{
  "version": "<installed-version>",
  "profile": {
    "id": "09730e5f-4886-49f0-afba-76f459408907",
    "email": "info@freerouting.app"
  },
  "logging": {
    "console": {
      "enabled": true,
      "level": "INFO"
    },
    "file": {
      "enabled": true,
      "level": "INFO",
      "location": ""
    }
  },
  "gui": {
    "enabled": true,
    "input_directory": "",
    "dialog_confirmation_timeout": 5
  },
  "router": {
    "autorouter": {
      "enabled": true,
      "max_passes": 100
    },
    "optimizer": {
      "enabled": true,
      "improvement_threshold": 2.5
    },
    "scoring": {
      "default_preferred_direction_trace_cost": 1.0,
      "default_undesired_direction_trace_cost": 2.5,
      "via_costs": 50,
      "plane_via_costs": 5,
      "start_ripup_costs": 100
    },
    "max_threads": 11,
    "trace_pull_tight_accuracy": 500,
    "allowed_via_types": true,
    "plane_nets": ["GND", "VCC"],
    "plane_as_obstacle": false,
    "automatic_neckdown": true,
    "meander_min_amplitude_mm": 0.2,
    "meander_max_amplitude_mm": 1.0,
    "meander_spacing_mm": 0.6,
    "meander_corner_style": "FILLET",
    "meander_radius_percentage": 80.0,
    "meander_single_sided": false,
    "length_tuning": false,
    "meander_self_spacing_factor": 3.0,
    "coupled_diff_pair_routing": false,
    "auto_detect_diff_pairs": false,
    "diff_pair_target_impedance_ohms": null,
    "stackup_profile": "auto",
    "rf": {
      "enabled": true,
      "derive_widths_from_stackup": false,
      "max_temperature_rise_c": 20,
      "apply_voltage_clearance": false,
      "outer_layer_coating": "none",
      "voltage_clearance_factor": 1.0,
      "ground_beside_trace": "auto",
      "surrogate_model": null,
      "neural_routing": false,
      "neural_placement": false,
      "neural_candidates": 8,
      "neural_identical_mm": 0.02,
      "neural_perturbation_mm": 0.02,
      "neural_perturbation_count": 20,
      "neural_max_length_increase": 0.02,
      "placement_max_move_mm": 2.0,
      "placement_exclude": [],
      "placement_allow": [],
      "placement_allow_all": false,
      "layout_suggestion": false,
      "layout_model": null,
      "layout_graph_model": null,
      "layout_rf_scoring": false,
      "layout_effort": "Normal",
      "layout_band": null,
      "omit_rf_cans": false,
      "layout_spacing": 2.0
    }
  },
  "usage_and_diagnostic_data": {
    "basic_telemetry": true,
    "extended_telemetry": false,
    "analytics_modulo": 16
  },
  "feature_flags": {
    "multi_threading": false,
    "select_mode": false,
    "macros": false,
    "length_tuning": true,
    "diff_pair_routing": true,
    "other_menu": false,
    "snapshots": false,
    "file_load_dialog_at_startup": false,
    "save_jobs": false,
    "load_adjacent_files": false
  },
  "api_server": {
    "enabled": false,
    "http_allowed": true,
    "endpoints": [
      "http://0.0.0.0:37864"
    ],
    "cors_origins": "",
    "rate_limit": {
      "enabled": false,
      "requests_per_window": 120,
      "window_seconds": 60
    },
    "max_parallel_jobs": 5
  },
  "mcp_server": {
    "enabled": false,
    "http_allowed": true,
    "endpoints": [
      "http://127.0.0.1:37964"
    ],
    "authentication": {
      "enabled": true,
      "providers": ""
    },
    "cors_origins": "",
    "rate_limit": {
      "enabled": false,
      "requests_per_window": 120,
      "window_seconds": 60
    },
    "target_api_base_url": "http://127.0.0.1:37864"
  }
}
```

#### **`version` Section**

- **`version`**: Specifies the version of the settings file.

#### **`profile` Section**

- **`id`**: A unique identifier for the user's profile. This is typically a UUID (Universally Unique Identifier).
- **`email`**: The user's email address (optional).

#### **`logging` Section**

- **`console`**:
    - **`enabled`**: Enables or disables console logging. Default is `true`.
    - **`level`**: Sets the console log level (OFF, FATAL, ERROR, WARN, INFO, DEBUG, TRACE, ALL). Default is `INFO`.
- **`file`**:
    - **`enabled`**: Enables or disables file logging. Default is `true`.
    - **`level`**: Sets the file log level. Default is `INFO`.
    - **`location`**: Directory path for the log file. If empty, defaults to the user data path.

#### **`gui` Section**

- **`enabled`**: Enables or disables the graphical user interface (GUI). If set to `false`, Freerouting will run in
  headless mode.
- **`input_directory`**: Specifies the default directory for opening design files.
- **`dialog_confirmation_timeout`**: Sets the timeout in seconds for dialog confirmations.

#### **`router` Section**

- **`autorouter`**: Batch autorouter stage knobs. Canonical CLI is
  `--router.autorouter.max_passes`. Flat keys (`--router.max_passes`, `-mp`,
  `FREEROUTING__ROUTER__MAX_PASSES`) still apply and warn until they are removed.
    - **`enabled`**: Whether the autorouter stage runs after fanout.
    - **`algorithm`**: Algorithm identifier (`freerouting-router` by default; legacy identifiers such as `freerouting-router-v19` safely normalize to `freerouting-router`).
    - **`max_passes`**: Maximum autorouter passes. `0` means no limit.
    - **`stagnation_pass_limit`**: Consecutive passes without score improvement before the autorouter stops. Default is `10`. `0` (or negative) disables stagnation detection and allows routing to proceed up to `max_passes`. Equivalent CLI flag: `--router.autorouter.stagnation_pass_limit=<int>` (or `-spl <int>`).
    - **`max_items`**: Maximum items attempted in the autorouter stage.
    - **`item_order_seed`**: Optional extra seed for signal-item permutations after the first
      autorouter pass, for example `--router.autorouter.item_order_seed=42`. The first pass
      retains its existing ordering policy. The permutation starts from the items in id order, which
      does not depend on the order of the nets in the design file.
    - **`save_intermediate_stages`**: Save board snapshots between passes.
    - **`ignore_net_classes`**: Net class names the autorouter should skip. KiCad's default class may be given as `kicad_default` or `Default`; a composite KiCad name such as `PWR,Default` may be written as is on the command line.
    - **`priority_net_classes`**: Net classes routed first: in every pass their connections are
      routed right after the plane pads and before the other signal nets, which may not rip them up
      (in the maze search or when last-mile blockers are removed); priority nets may still rip each
      other. Use it for nets that must stay short or direct, such as differential pairs or analog
      inputs. Names resolve as for `ignore_net_classes`. CLI:
      `--router.autorouter.priority_net_classes=ETH_DIFF,ANALOG`.
    - **`priority_via_costs`**: Via costs of the nets of `priority_net_classes`. Unset: `router.scoring.via_costs`.
    - **`plane_as_priority`**: For nets with a plane on a power layer, leave each SMD pad out of
      the fanout and route it to its plane first, so that it drops into the plane through a via of
      its own instead of being joined to the nearest pad of the net. While it searches, copper of the
      same net belonging to other packages is an obstacle; pins of its own package are not. Default
      is `false`. CLI: `--router.autorouter.plane_as_priority=true`.
    - **`plane_share_gap_um`**: With `plane_as_priority`, two plane pads at most this far apart
      edge to edge (no room for a via between them) may share one via. Default is `500`.
    - **`max_threads`**: Stage-specific autorouter worker-thread limit. Canonical CLI is
      `--router.autorouter.max_threads`. Bounded by the global `--router.max_threads` ceiling.
      The autorouter stage currently runs single-threaded; this setting is reserved for future multi-threaded passes.
- **`result_json`**: Optional path for a machine-readable routing result manifest written at the
  end of a headless `-de`/`-do` run. Used by the benchmark and autopilot harnesses. Equivalent CLI
  flag: `--router.result_json=<path>`.
- **`max_threads`**: Global worker-thread ceiling across all stages (fanout, autorouter, and
  optimizer). From any source (GUI, JSON, environment, `--router.max_threads`), setting this caps
  the maximum number of threads any stage may use. Defaults to `cores - 1`. `0` means all
  processors. Nested stage settings (`--router.autorouter.max_threads`,
  `--router.optimizer.max_threads`) allow stage-specific fine-tuning within this ceiling.
  Legacy `-mt` maps here; `-mt 0` disables the optimizer like `--router.optimizer.enabled=false`.
- **`trace_pull_tight_accuracy`**: Accuracy for pulling traces tight.
- **`allowed_via_types`**: Enables or disables the use of different via types.
- **`plane_nets`**: Explicit array of net names to treat as power-plane nets, enabling plane-routing mode and discounted plane via costs for these nets.
- **`plane_as_obstacle`**: Boolean controlling whether conduction areas (copper pours) act as obstacles blocking foreign traces from passing through. Default is `false` (foreign traces may route through fills).
- **`automatic_neckdown`**: Enables or disables automatic neckdown of traces. When disabled, the router narrows no trace on its own: neither at the pins, nor with the `continue-auto-neck` fallback strategy (150 um when the routing stays incomplete). A `neck_width_um` that is set still applies.
- **`neck_stagnation_passes`**: The number of passes without improvement after which a connection that fails at its net class width is retried at `neck_width_um`. Default is `3`: an earlier failure is usually congestion that the next pass resolves. Set `0` to neck from the first pass, for boards whose pads cannot be routed at the net class width.
- **`meander_min_amplitude_mm`**: Minimum excursion amplitude for trace length tuning meanders in millimeters. Default is `0.2`.
- **`meander_max_amplitude_mm`**: Maximum excursion amplitude for trace length tuning meanders in millimeters. Default is `1.0`.
- **`meander_spacing_mm`**: Spacing between parallel meander traces in millimeters. Default is `0.6` (for single track and diff-pair skew; diff-pair preset spacing is `1.0`).
- **`meander_corner_style`**: Corner style for meander turns (`FILLET` or `CHAMFER`). Default is `FILLET`.
- **`meander_radius_percentage`**: Corner rounding / chamfer radius percentage (0.0 to 100.0). Default is `80.0`.
- **`meander_single_sided`**: Boolean restricting meanders to one side of the baseline track (`true`) or allowing two-sided excursions (`false`). Default is `false`.
- **`length_tuning`**: Enables or disables post-route trace length tuning (`true` or `false`). Default is `false` (per-job opt-in; global gate `feature_flags.length_tuning` defaults to `true`). CLI: `--router.length_tuning=true`.
- **`meander_self_spacing_factor`**: Minimum self-coupling spacing multiplier relative to trace width for parallel meander segments (for example `3.0` for 3W spacing per Specctra). Default is `3.0`. CLI: `--router.meander_self_spacing_factor=3.0`.
- **`coupled_diff_pair_routing`**: Enables coupled virtual-trunk differential-pair routing for registered pairs carrying explicit coupled spacing (`gap > 0`). Default is `false` (per-job opt-in; global gate `feature_flags.diff_pair_routing` defaults to `true`). CLI: `--router.coupled_diff_pair_routing=true`.
- **`auto_detect_diff_pairs`**: Automatically detects differential pairs from net names (honoring exclusions) and applies DRC-clamped coupled spacing and `3W` meander defaults during board setup. Default is `false`. CLI: `--router.auto_detect_diff_pairs=true`.
- **`diff_pair_target_impedance_ohms`**: Optional target differential impedance in ohms (for example `90` or `100`) solved against `stackup_profile` into dedicated differential-pair net classes and `3W` meander spacing. Default is `null`. CLI: `--router.diff_pair_target_impedance_ohms=90`.
- **`stackup_profile`**: Stackup preset (`auto`, `2layer`, `4layer`, or `6layer`) used when solving `diff_pair_target_impedance_ohms`. Default is `auto`. An explicit preset wins over the board. With `auto`, Freerouting uses the KiCad board dielectric height, permittivity, loss tangent and copper thickness when a `.kicad_pcb` stackup is available, and otherwise the built-in presets. Inner stripline layers are reported as unsupported because the solver is microstrip only. CLI: `--router.stackup_profile=4layer`.
- **`rf.enabled`**: When `false`, skip RF name setup, width derivation, voltage clearance, surrogate scoring, RF layout suggestion, and the neural RF steps. Default is `true`, which preserves the current RF behavior. The KiCad plugin **Basic Settings** tab exposes this as **RF Features**. CLI: `--router.rf.enabled=false`.
- **`rf.derive_widths_from_stackup`**: When `true`, sets the trace width of a net with an RF impedance from the stackup of each supported signal layer. Default is `false`. The KiCad plugin **Basic Settings** tab exposes this as **Derive RF Widths From Stackup**. KiCad always writes a class width, so that width is not treated as a deliberate override; the calculated width wins and the old and new widths are logged. The router never widens a trace to meet a current estimate, because that would change the impedance. CLI: `--router.rf.derive_widths_from_stackup=true`.
- **`rf.max_temperature_rise_c`**: Temperature rise in degrees Celsius used by the RF current estimate. Default is `20`. The KiCad plugin **Advanced Settings** tab exposes this as **Max Temperature Rise C**. CLI: `--router.rf.max_temperature_rise_c=20`.
- **`rf.apply_voltage_clearance`**: When `true`, raises clearance from the RF peak voltage. Default is `false`. The KiCad plugin **Basic Settings** tab exposes this as **Apply RF Voltage Clearance**. With the setting off, the spacing is calculated and reported only. An existing larger clearance is never lowered. CLI: `--router.rf.apply_voltage_clearance=true`.
- **`rf.outer_layer_coating`**: Outer-layer coating used by the voltage spacing table. `none` is an uncoated outer layer. `polymer` is a permanent polymer coating. Default is `none`. Ordinary solder mask should not automatically be counted as `polymer`. The KiCad plugin **Advanced Settings** tab exposes this as **Outer Layer Coating**. CLI: `--router.rf.outer_layer_coating=none`.
- **`rf.voltage_clearance_factor`**: Multiplier applied to the voltage spacing. Default is `1.0`. Values below `1.0` are treated as `1.0`. The KiCad plugin **Advanced Settings** tab exposes this as **Voltage Clearance Factor**. CLI: `--router.rf.voltage_clearance_factor=1.0`.
- **`rf.ground_beside_trace`**: Used only when `rf.derive_widths_from_stackup` is `true`. `ignore` keeps the microstrip width and warns when ground copper is closer than twice the dielectric height. `auto` uses a conductor-backed coplanar calculation when the signal layer has a ground zone, the KiCad fill clearance is known, and the zone net is the reference-plane net. Otherwise `auto` acts as `ignore`. Default is `auto`. The KiCad plugin **Advanced Settings** tab exposes this as **Ground Beside Trace**. CLI: `--router.rf.ground_beside_trace=auto`.
- **`rf.surrogate_model`**: Path of a versioned RF surrogate model file. Default is unset. With no file, routing is unchanged. Neural routing and neural placement also change nothing when this path is unset. A damaged or unsupported file is an error. Supported model ids are `v22_comp_fixed` and `v23_measured`. The model only reports a score, the scored frequency, or a refusal reason. It does not change trace width, clearance, or the route. `v23_measured` scores a chain even when an input is outside the training range, and it marks that result. The score is an estimate for 100 MHz to 1.5 GHz and does not replace simulation or measurement. The KiCad plugin **Basic Settings** tab exposes this as **RF Scoring Network (v23_measured)**. CLI: `--router.rf.surrogate_model=/path/to/model.json`.
- **`rf.neural_routing`**: When `true`, after optimization and before via demotion, try up to `rf.neural_candidates` legal route alternatives for each scorable RF chain. This step stays off unless `rf.enabled` is also on. If `rf.surrogate_model` is unset, the step changes nothing. A candidate is kept only when unrouted connections and clearance violations do not increase, width and current limits hold, locked copper and other nets stay unchanged, the layout is not identical to the original within `rf.neural_identical_mm`, the basic RF rules hold, and the bidirectional gain survives the fixed perturbations. The network is asked both ways: forward is the candidate score against the original, minus the original score against itself; backward is the original score against the candidate, minus the candidate score against itself. The candidate is kept only when forward is positive, backward is negative, and `(forward - backward) / 2` is larger than the known network error. The same test is applied to the candidate and to `rf.neural_perturbation_count` fixed length and distance variations of up to `rf.neural_perturbation_mm`; the lowest combined value is used. Coordinates are rounded to the SES resolution before scoring. Otherwise the previous route is restored. Default is `false`. The KiCad plugin **Basic Settings** tab exposes this as **Neural RF Routing**. CLI: `--router.rf.neural_routing=true`.
- **`rf.neural_placement`**: When `true`, before fanout, try 90-degree rotations and 0.5 mm and 1 mm moves of unlocked RF-chain components, then reroute the chain. This step stays off unless `rf.enabled` is also on. If `rf.surrogate_model` is unset, the step changes nothing. Rotations and a 1 mm move are tried first so they still happen when `rf.neural_candidates` is reached. The same gain rule and RF rules as neural routing are used. Default is `false`. If the footprint lock state cannot be read, nothing is moved unless `rf.placement_allow` names the components that may move, or `rf.placement_allow_all` is `true`. The log says so. Neural routing is not affected. The KiCad plugin sends each footprint lock and writes moved positions, rotation and side back with the traces and vias as one undo step. The KiCad plugin **Basic Settings** tab exposes this as **Neural RF Placement**. There is no general auto-placer; this control turns experimental neural RF placement off and on. CLI: `--router.rf.neural_placement=true`.
- **`rf.neural_candidates`**: Maximum alternatives tried for one RF chain during neural routing, or for one placement round during neural placement. Default is 8. A higher value tries more legal alternatives. A value below 1 is treated as 8. Used only when `rf.neural_routing` or `rf.neural_placement` is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Candidates**. CLI: `--router.rf.neural_candidates=8`.
- **`rf.neural_identical_mm`**: Unit is millimetres. A candidate is rejected as identical when the measured counts match the original and every other measured length or distance differs from the original by less than this value. Default is 0.02. A larger value treats more near-copies as identical and rejects them. A value that is missing, not finite, or not positive is treated as 0.02. Used only when neural routing or neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Identical (mm)**. CLI: `--router.rf.neural_identical_mm=0.02`.
- **`rf.neural_perturbation_mm`**: Unit is millimetres. When a neural candidate gain is checked, each length and distance input of the candidate is shifted by a fixed fraction of this amount, up to the full amount. Default is 0.02. A larger value makes that check stricter. A value of 0 leaves those inputs unchanged during the checks. A missing, negative, or non-finite value is treated as 0.02. Used only when neural routing or neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Perturbation (mm)**. CLI: `--router.rf.neural_perturbation_mm=0.02`.
- **`rf.neural_perturbation_count`**: Number of fixed, repeatable perturbations used to test a candidate gain. Default is 20. The candidate and every perturbation must keep a positive forward gain and a negative backward gain. The lowest combined bidirectional gain is compared with the known network error. A larger count runs more of those checks. A missing value, or a value below 1, is treated as 20. Used only when neural routing or neural placement is on. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Perturbation Count**. CLI: `--router.rf.neural_perturbation_count=20`.
- **`rf.neural_max_length_increase`**: This is a fraction, not millimetres and not a percent. A neural candidate is rejected when the signal path or the chain copper is longer than the original by more than this fraction. Default is 0.02, which is 2 percent. A larger value allows a longer neural candidate. This limit applies only to neural candidates. A missing, negative, or non-finite value is treated as 0.02. The KiCad plugin **Advanced Settings** tab exposes this as **Neural Max Length Increase**. CLI: `--router.rf.neural_max_length_increase=0.02`.
- **`rf.placement_max_move_mm`**: Unit is millimetres. Maximum neural placement move. Default is 2.0. Neural placement tries 90-degree rotations and axis-aligned moves in 0.5 mm steps up to this distance. A 1 mm move is included only when this value is at least 1. Used only when `rf.neural_placement` is on. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Max Move (mm)**. CLI: `--router.rf.placement_max_move_mm=2.0`.
- **`rf.placement_exclude`**: Component references that neural placement and RF layout suggestion must not move. Default is empty. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Exclude**. Enter the references as a comma-separated list. CLI: `--router.rf.placement_exclude=J1,U2`.
- **`rf.placement_allow`**: Used only when footprint locks are unknown, as with a plain DSN file. Only these named components may move during neural placement or RF layout suggestion. Default is empty. When locks are known, this list is ignored. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Allow**. CLI: `--router.rf.placement_allow=C1,R2`.
- **`rf.placement_allow_all`**: Used only when footprint locks are unknown. When `true`, every otherwise movable component may move during neural placement or RF layout suggestion. Default is `false`. When locks are known, this flag is ignored. The KiCad plugin **Advanced Settings** tab exposes this as **Placement Allow All**. CLI: `--router.rf.placement_allow_all=true`.
- **`rf.layout_suggestion`**: When `true`, unlocked components are placed by schematic page and connection. Networks named by `rf.layout_model` and `rf.layout_graph_model` suggest poses, which are kept only when the result is better. This step stays off unless `rf.enabled` is also on. Locked components stay where they are. A moved part ends on an absolute multiple of `rf.layout_rotation_step`. The pose is legalized against the Edge.Cuts outline, milled holes, and other parts. Default is `false`. If no layout model is loaded, page and connection placement still run. The model is placement only and is never used for traces or copper. The KiCad plugin **Basic Settings** tab exposes this as **RF Layout Suggestion**. CLI: `--router.rf.layout_suggestion=true`.
- **`rf.layout_model`**: Directory of the `v22_layout` network. Default is unset, which turns it off. When set, its poses give one starting layout and suggestions during the search. A suggestion is kept only when the score improves. If the network cannot be loaded, placement stops with an error. Weights stay outside the repository. Used only when `rf.layout_suggestion` is on. The KiCad plugin **Basic Settings** tab exposes this as **Layout Network (v22_layout)**. CLI: `--router.rf.layout_model=/path/to/v22_layout`.
- **`rf.layout_graph_model`**: Directory or `.json` file of the `v26_2/B` graph placement network. Default is unset, which turns it off. It is used like `v22_layout`. Its suggestions depend on the connections and are recomputed during the search. It needs circuit-following placement. The KiCad plugin **Basic Settings** tab exposes this as **Graph Placement Network (v26_2/B)**. CLI: `--router.rf.layout_graph_model=/path/to/v26_2/B`.
- **`rf.layout_rf_scoring`**: When `true`, layout placement routes the RF chains on a copy of the board, scores them with the `v23_measured` network named by `router.rf.surrogate_model`, and lets that score count when choosing between layouts. The both-ways check and the RF rules apply. Scores outside the training range are marked in the log. Default is `false`. If the network cannot be loaded or the board has no scorable RF chain, placement stops with an error. The KiCad plugin **Basic Settings** tab exposes this as **Score Placement With RF Network**. CLI: `--router.rf.layout_rf_scoring=true`.
- **`rf.layout_effort`**: How much work iterative layout placement does: `Fast`, `Normal` (default) or `Thorough`. Each level has a fixed number of steps and a fixed seed, so the result is repeatable. `Normal` and `Thorough` start from several layouts. `Thorough` also learns from short routing rounds. The KiCad plugin **Basic Settings** tab exposes this as **Placement Effort**. CLI: `--router.rf.layout_effort=Thorough`.
- **`rf.layout_band`**: Frequency band used as a layout-model feature, for example `UHF` or `VHF`. Default is unset, which the model treats as UHF. Used only when `rf.layout_suggestion` is on. The KiCad plugin **Advanced Settings** tab exposes this as **Layout Band**. CLI: `--router.rf.layout_band=UHF`.
- **`rf.omit_rf_cans`**: When `true`, layout placement leaves RF shield cans unmoved. Default is `false`. Used only when `rf.layout_suggestion` is on. The KiCad plugin **Basic Settings** tab exposes this as **Omit RF Cans**. CLI: `--router.rf.omit_rf_cans=true`.
- **`rf.layout_circuit_follow`**: When `true`, Freerouting improves the layout iteratively. It shortens weighted connection length, keeps RF chains in signal order, places decoupling capacitors next to the supply pin they serve, and forbids courtyard overlap. Locked parts stay fixed. A part that cannot be placed legally stays where it was, is named, and does not block the others. Default is `true`. Used only when `rf.layout_suggestion` is on. The KiCad plugin **Basic Settings** tab exposes this as **Follow Circuit After Layout**. CLI: `--router.rf.layout_circuit_follow=true`.
- **`rf.layout_place_seed`**: Fixed seed for circuit-following placement. Default is 1. The same input and seed give the same placement. CLI: `--router.rf.layout_place_seed=1`.
- **`rf.layout_place_timeout`**: Optional time limit for the improvement search of circuit-following placement as `HH:MM:SS`. Default is unset, so only the fixed step limit ends the search and the result is repeatable. The timeout only stops the search early and keeps the best placement found. CLI: `--router.rf.layout_place_timeout=00:01:00`.
- **`rf.layout_page_together`**: When `true`, keep parts from the same schematic page together. Default is `true`. Used only when `rf.layout_suggestion` is on. The page instance is the KiCad path, not only the sheet file name. The KiCad plugin **Basic Settings** tab exposes this as **Keep Parts From The Same Page Together**. CLI: `--router.rf.layout_page_together=true`.
- **`rf.layout_place_in_cans`**: When `true`, place unlocked parts inside the RF can of their page. Default is `false`. There is no training data for boards with cans. With the setting off, cans stay where they are. If a page has several cans, `rf.layout_can_assignments` must name which parts belong to which can. The KiCad plugin **Basic Settings** tab exposes this as **Place Parts Inside The Page RF Can**. CLI: `--router.rf.layout_place_in_cans=true`.
- **`rf.layout_rotation_step`**: Rotation step in degrees. Default is 90, which allows 0, 90, 180 and 270. Moved parts end on absolute multiples of the step. Locked and unplaced parts keep their angle. Other angles only when chosen. The KiCad plugin **Basic Settings** tab exposes this as **Rotation Step**. CLI: `--router.rf.layout_rotation_step=90`.
- **`rf.layout_spacing`**: Routing room kept between parts by layout placement, from `0` to `4`. Default is `2.0`. `0` turns it off and larger values leave more room. On a dense board, where parts and their room would fill more than 55 percent of one side, the factor is reduced, down to a quarter of its value, and the log says so. Pads of different nets on two parts always keep the clearance the board rules give that pair, up to 2 mm. Used only when `rf.layout_suggestion` is on. The KiCad plugin **Basic Settings** tab exposes this as **Routing Room**. CLI: `--router.rf.layout_spacing=2.0`.
- **`rf.layout_rf_weight`**: Weight of RF connection length in layout placement. An ordinary connection weighs 1. Default is `4.0`. Used only when `rf.layout_suggestion` is on. CLI: `--router.rf.layout_rf_weight=4.0`.
- **`rf.layout_supply_weight`**: Weight of supply connection length in layout placement. An ordinary connection weighs 1. Default is `0.15`. Used only when `rf.layout_suggestion` is on. CLI: `--router.rf.layout_supply_weight=0.15`.
- **`rf.layout_decoupling_weight`**: Weight that pulls a decoupling capacitor to the supply pin it serves. Default is `3.0`. Used only when `rf.layout_suggestion` is on. CLI: `--router.rf.layout_decoupling_weight=3.0`.
- **`rf.layout_page_weight`**: Weight that keeps a part inside the area of its schematic page. Default is `4.0`. Used only when `rf.layout_suggestion` is on. CLI: `--router.rf.layout_page_weight=4.0`.
- **`rf.layout_rf_separation_mm`**: Wanted distance in millimetres between the input and output of an RF stage. Default is `10.0`. Used only when `rf.layout_suggestion` is on. CLI: `--router.rf.layout_rf_separation_mm=10.0`.
- **`rf.layout_rf_nets`**: Net classes or nets that layout placement treats as RF, besides those with RF values or an RF class name. `*` matches any text. Separate entries with commas. Default is empty. CLI: `--router.rf.layout_rf_nets=MATCHING,ANT_*`.
- **`rf.layout_can_assignments`**: Which parts belong to which RF can when a page has several cans. Format `SH1:U1,C1;SH2:U2`. Empty leaves those parts outside. The KiCad plugin **Basic Settings** tab exposes this as **RF Can Assignments**. CLI: `--router.rf.layout_can_assignments=SH1:U1,C1`.
- The KiCad plugin **Basic Settings** tab shows **RF Features**, **Derive RF Widths From Stackup**, **Apply RF Voltage Clearance**, **Neural RF Routing**, **Neural RF Placement**, **RF Layout Suggestion**, **Omit RF Cans**, **Follow Circuit After Layout**, **Keep Parts From The Same Page Together**, **Place Parts Inside The Page RF Can**, **Rotation Step**, **Routing Room**, **Placement Effort**, **Layout Network (v22_layout)**, **Graph Placement Network (v26_2/B)**, **Score Placement With RF Network**, **RF Scoring Network (v23_measured)**, and **RF Can Assignments**. **Advanced Settings** shows the remaining RF controls: **Max Temperature Rise C**, **Outer Layer Coating**, **Voltage Clearance Factor**, **Ground Beside Trace**, **Neural Candidates**, **Neural Identical (mm)**, **Neural Perturbation (mm)**, **Neural Perturbation Count**, **Neural Max Length Increase**, **Placement Max Move (mm)**, **Placement Exclude**, **Placement Allow**, **Placement Allow All**, and **Layout Band**. The field notes above give the unit, default, and effect of each control. The plugin sends the chosen RF values as nested `rf` fields on the daemon `route` request. Unchanged controls keep the defaults above. Turning **RF Features** off leaves the other RF values stored, but the engine ignores them until RF features are on again.
- RF impedance, frequency, current, power, SWR and peak voltage can be given in a net-class name or in the last part of a net label. The name format is documented in [RF net classes](rf-net-classes.md).
- **`layers`**: An array of layer-specific settings (transient, typically set via CLI or loaded from board files). Each element contains:
    - **`routable`**: Boolean indicating if the layer is active/routable by the autorouter.
    - **`preferred_direction_horizontal`**: Boolean indicating if the preferred direction on this layer is horizontal.
- **`router_scoring`**: Autorouter board score (`V2_CONTINUOUS` by default; `V1_LEGACY`
  remains available). Used by the autorouter, board history, and API `normalized_score`.
  Incomplete connections are split at `unrouted_free_fraction` (0.5): the first half
  uses `unrouted_first_half_weight` (1000/3) and the last half uses
  `unrouted_second_half_weight` (2000/3), so a fully open board scores 0, a half-done
  board scores about 333, and a finished board scores 1000 before DRC. DRC adds
  `clearance_violation_count_weight` (25) times violation count / D plus
  `clearance_violation_depth_weight` (300) times stacked shortfall µm /
  `clearance_violation_depth_scale` (1000 µm) / D. D is max(1, pins × signal layers).
  `unrouted_connection_weight` is unused by V2.
  Equations and a glossary for every symbol are in [docs/scoring.md](scoring.md).
- **`optimizer_scoring`**: Optimizer board score (`V2_LOWER_BOUND` by default; `V1_LEGACY`
  remains available). Completeness and DRC count are keep/undo gates, not score terms.
  The score is 1000 minus excess wire length, vias, and bends versus placement lower
  bounds. Defaults: `excess_wire_length_weight` (1000), `excess_via_weight` (2000),
  `excess_bend_weight` (500), `length_floor` (1), `difficulty_scale_floor` (1). Via and
  bend excess divide by D; length excess divides by Lmin.
  Equations and a glossary for every symbol are in [docs/scoring.md](scoring.md).

The router and optimizer versions are independent. CLI aliases are
`--router.scoring.version=v1|v2` and `--optimizer.scoring.version=v1|v2`.

##### Reproducible placement import

All DSN imports (headless jobs, composite/API inputs, GUI sessions, and default reader overloads)
allocate component placements in exact reference-name order by default before routing.
For unique references, changing the order or grouping of placement records alone (e.g. from
KiCad re-saving and regenerating footprint UUIDs) preserves component, pad, and package-keepout
identities. Package association, geometry, side, fixed state, and pin-net membership remain
unchanged. Duplicate references retain their relative source order and are excluded from the
placement-order guarantee.

Any configured `router.autorouter.item_order_seed` is applied only after these identities exist,
providing an explicit, reproducible shuffle without relying on file order as an implicit seed.
Embedding callers can explicitly supply `DsnReadOptions.INPUT_ORDER` if legacy source order is
specifically required.

Use the same seed, settings, worker count, and deterministic work limits when comparing routing
runs. This guarantee does not canonicalize other DSN scopes or electrically equivalent copper
representations. In particular, KiCad can join fixed track segments differently on separate
exports; matching the seed alone does not make those different router inputs identical.

##### **`scoring` Sub-section**

Configures maze-search and rip-up costs used during routing (separate from the board-quality scores in `router_scoring` and `optimizer_scoring`; see [docs/scoring.md](scoring.md)). Canonical CLI prefix is `--router.scoring.*` (e.g., `--router.scoring.via_costs=100`, `--router.scoring.plane_via_costs=5`).

- **`default_preferred_direction_trace_cost`**: Default cost of 1 mm of trace length routed in the preferred direction.
- **`default_undesired_direction_trace_cost`**: Default cost of 1 mm of trace length routed in the undesired direction.
- **`via_costs`**: Cost factor for using vias on regular (non-plane) nets. Default is `50`.
- **`plane_via_costs`**: Cost factor for using vias on plane layers: a via that drops into a plane is priced with this factor, separately from a signal layer change (`via_costs`). Default is `5`.
- **`start_ripup_costs`**: Base cost factor for ripping up existing traces in the first pass. Default is `100`.
- **`default_bend_cost`**: Default bend cost/penalty per direction change on a layer.

##### **`optimizer` Sub-section**

Configures the optional route-optimization stage that runs after autorouting.

- **`enabled`**: Whether to run the optimizer. Default is `true`.
- **`max_passes`**: Maximum number of optimizer passes. Equivalent CLI flag:
  `--router.optimizer.max_passes=<int>`.
- **`patience`**: Preset profile controlling optimizer termination sensitivity and candidate sweep
  completeness. Presets:
  - `balanced` (Default): Fast interactive optimization (`improvement_threshold = 2.50%`,
    `max_consecutive_failures_pass1 = 12`, `max_consecutive_failures = 50`).
  - `patient`: Tuned for congested boards (`improvement_threshold = 0.50%`,
    `max_consecutive_failures_pass1 = 100`, `max_consecutive_failures = 250`).
  - `exhaustive`: Exhaustive mode evaluating all candidate items across every pass without early
    abort (`improvement_threshold = 0.00%`, `max_consecutive_failures = 0` / unlimited). Runs until
    `max_passes`, timeout, or two passes in a row without gain with the normal ripup costs (the
    next passes would repeat them).
  Equivalent CLI flag: `--router.optimizer.patience=<balanced|patient|exhaustive>`.
- **`max_items`**: Maximum number of item optimization attempts.
- **`max_threads`**: Optimizer worker-thread cap. Canonical CLI is
  `--router.optimizer.max_threads`. The default is the JVM-visible processor count minus one
  (`Runtime.getRuntime().availableProcessors() - 1`), with a minimum of one worker. Headless,
  API, and GUI all use this pool (`BatchOptimizer`). Independent of
  `feature_flags.multi_threading` (that GUI flag does **not** disable optimizer workers) and of
  `--router.autorouter.max_threads`. Each in-flight worker `deepCopy()`s the board, so peak heap
  scales with this value.
- **`improvement_threshold`**: Minimum **relative** optimizer-score percentage gain required to
  continue after a pass (default `2.5`, representing 2.5%). `BatchOptimizer` compares
  `((scoreAfter - scoreBefore) / scoreBefore) * 100`. A pass with the increased ripup costs of the
  start that gains less than the threshold does not stop the optimizer: it goes on with the normal
  ripup costs, and the threshold stops it after a pass with those (unless
  `keep_increased_ripup_costs` keeps the increased costs). Benchmark calibration across golden fixtures
  demonstrates that `2.5` saves ~25% optimizer runtime while retaining >80% of via reductions.
  - *Practical Ranges:*
    - `0.5 – 1.0` (0.5% – 1.0%): Precision mode. Runs full multi-pass tail to eliminate every possible via on complex designs.
    - `2.0 – 2.5` (2.0% – 2.5%): Balanced default. Retains >80% via reductions while pruning low-yield late passes.
    - `3.5 – 5.0` (3.5% – 5.0%): Fast mode. Cuts optimizer time by ~45%, retaining ~65% via cuts.
    - `> 5.5` (> 5.5%): Rapid prototyping. Stops after 1–2 passes; not recommended for production boards.
- **`keep_increased_ripup_costs`**: Whether the optimizer keeps the increased ripup costs of its
  first passes after a pass that does not improve the board. By default (`false`) it drops them for
  the rest of the run, and each later pass rips and reroutes far more items (several times the CPU
  time of a pass with the increased costs). With `true`, a pass without gain still restarts from the
  best board, and the next pass keeps the increased costs; after two passes in a row without gain,
  the optimizer stops. CLI:
  `--router.optimizer.keep_increased_ripup_costs=true`.
- **`via_nudge_enabled`**: Whether the optimizer ends with a pass that moves vias to shorten and
  straighten the traces of the whole board. `ViaOptimizer` moves a via along its own two traces
  only, without shoving; a via that sits in a channel of foreign traces stays there, and these traces
  keep a short detour around it. This pass tries a fixed set of translations for each via (8
  directions, 0.5 to 3 times the pitch of its thinnest trace), with shoving and pull tight, and
  keeps a translation only if the board has no more vias, incomplete connections, clearance
  violations, trace length or bends than before, and less trace length or fewer bends. A plane or
  copper zone is only known by its outline, not by the copper that is left once it is filled, so
  the pass stays away from them: a via that touches a plane, or that is inside a zone or closer to
  its outline than the clearance, is not moved, no via is moved to such a place, and a translation
  that shoves a trace into a zone is refused. On a board covered by a ground pour the pass does
  nothing, and neither on a board that already has clearance violations. The pass is
  deterministic and single-threaded, and it is skipped when the job was stopped or timed out.
  Default is `false`. CLI: `--router.optimizer.via_nudge_enabled=true`.
- **`step_slide_enabled`**: Whether the optimizer ends with a pass that slides the steps of the
  traces along them. A step is a short segment between two segments of the same direction: the trace
  moves sideways and goes on parallel to itself. It costs no length wherever it sits, so the pull
  tight leaves it where the shoving of a later connection made it, and the traces routed next to it
  copy it: bundles routed at the clearance end up with staircases. The pull tight moves one trace at
  a time and cannot move a step that the neighbouring trace blocks. This pass moves each step
  forward or backward along its trace until it merges with a parallel segment or meets another step,
  inserts the trace again with shoving and pull tight, and keeps the move only if the board has no
  more vias, incomplete connections, clearance violations, trace length or bends than before, and
  less trace length or fewer bends. A move that brings a trace into a copper zone or closer to its
  outline than the clearance is refused, and the pass does nothing on a board that already has
  clearance violations. It also runs when the pre-flight guards skip the optimizer. The pass is
  deterministic and single-threaded, and it is skipped when the job was stopped or timed out.
  Default is `true`. CLI to turn it off: `--router.optimizer.step_slide_enabled=false`.
- **`enable_preflight_guards`**: Whether pre-flight optimization guards are evaluated before starting the
  optimizer loop. If enabled, bypasses the optimizer stage when the board has no vias to eliminate (with trace
  length already near optimal), has an initial score at or near theoretical maximum, or all vias are mandatory
  layer transitions between SMD pins that cannot be eliminated. Default is `true`. A board with unrouted
  connections is optimized as well; the optimizer leaves those connections unrouted.
- **`max_consecutive_failures`**: Maximum consecutive candidate failures allowed before concluding the
  current pass. Default is `50`.
- **`max_consecutive_failures_pass1`**: Maximum consecutive candidate failures allowed in pass 1 before
  early-terminating the pass (canary probe). Default is `12`.

##### **`fanout` Sub-section**

Configures the SMD-pin fanout pre-pass stage.

- **`enabled`**: Whether to run the fanout pre-pass at all. Default is `true`.
- **`max_passes`**: Maximum number of fanout passes. Default is `20`.
- **`timeout`**: Optional wall-clock budget for the fanout stage (`HH:MM:SS`). When unset, fanout has no stage timeout of its own. `router.job_timeout` still covers fanout, autorouting, and optimization together.
- **`max_milliseconds_per_pin`**: Base time budget in milliseconds per SMD pin in pass 1. Scales with pass number. Default is `10000`.
- **`ripup_allowed`**: Whether fanout can rip up existing traces. Default is `true`.
- **`min_escape_length_mm`**: The minimum physical escape trace length in millimeters. Default is `2.5`. Landing vias and escape stubs are not placed closer than this distance from the pin center.
- **`max_escape_length_mm`**: The maximum physical escape trace length in millimeters. Default is `4.5`. Enforced directly during maze expansion.
- **`start_via_diameter_mm`**: The diameter of starting/escape vias used inside the pins during the fanout/escape stage (in millimeters). Default is `0.25`.
- **`end_via_diameter_mm`**: The diameter of landing/end vias used at the end of escaping wires during the fanout/escape stage (in millimeters). Default is `0.25`.
- **`bga_escape_enabled`**: Enables the deterministic CPU multi-layer BGA escape pre-pass during fanout. When `true`, Freerouting detects area-array BGA footprints with at least `bga_escape_min_pins` SMD pins, at least 90% of them with the same round or square pad, and escapes them with concentric Chebyshev ring peeling, 4-quadrant interstitial dogbones, and continuous DRC verification before the sequential SMD fanout pass runs. When fewer than half of the pins of a package get an escape, its escapes are removed and the whole package is left to the normal fanout. Default is `true`. CLI: `--router.fanout.bga_escape_enabled=true`.
- **`bga_escape_min_pins`**: Minimum SMD pin count required for a component footprint to be handled by the multi-layer BGA escape pre-pass. The pads of one pin (`9`, `9@1`, `9@2`...) count once. Default is `9` (the geometric minimum for a $3 \times 3$ area-array lattice). CLI: `--router.fanout.bga_escape_min_pins=9`.
- **`pin_sorting_order`**: Specifies the sorting order for pins within a component during fanout. Available strategies:
    - `"outer_first"` (Default): Pins further from the component center are processed first. This helps escape periphery pins early.
    - `"inner_first"`: Pins closer to the component center are processed first.
    - `"distance_to_closest_on_net"`: Pins are sorted by their distance to the closest item on the same net. Pins with closer targets are processed first.
    - `"surroundings_density"`: Measured by the count of SMD pins within a 20 mm proximity radius. Denser areas are processed first, allowing congested pins to escape before space is occupied.
    - `"unsorted"`: Pins are processed by pin number sequence.

#### **`usage_and_diagnostic_data` Section**

- **`basic_telemetry`**: Enables or disables anonymous basic telemetry (application version, OS, Java version, and aggregate routing metrics; no profile IDs, file paths, or filenames). Default is `true`.
- **`extended_telemetry`**: Opt-in toggle for pseudonymous extended telemetry (associates events with your persistent profile ID). Default is `false`.

#### **`feature_flags` Section**

- **`multi_threading`**: GUI opt-in for experimental multi-thread **autorouter** UI. It does
  **not** gate the optimizer worker pool (`optimizer.max_threads`) and does not change the
  production maze path, which still runs a single-thread pass.
- **`inspection_mode`**: Enables or disables inspection mode in the GUI.
- **`other_menu`**: Enables or disables the "Other" menu in the GUI.
- **`save_jobs`**: Enables or disables saving routing jobs to disk.
- **`offline_mode`**: When `true`, guarantees zero outbound network requests (disables all telemetry, skips update checks, and leaves `freerouting.json` untouched on CLI runs). Default is `false`.
- **`load_adjacent_files`**: Loads the KiCad files named like a DSN design and lying next to it (`<boardname>.kicad_pro`, `<boardname>.kicad_dru`, `<boardname>.kicad_pcb`) when they are not given with `-de`, with one `INFO` line per file. Off by default: the inputs stay explicit, and a warning names the adjacent files with the `-de` argument that loads them. In the GUI, the files found next to an opened DSN design are offered in a confirmation dialog; with the flag on, they are loaded without asking. It applies to the command line and the GUI only: the API and the MCP server always route the files they are given, and nothing else. Set it with `--feature_flags.load_adjacent_files=true` or `FREEROUTING__FEATURE_FLAGS__LOAD_ADJACENT_FILES=true`.

#### **`api_server` Section**

- **`enabled`**: Enables or disables the built-in API server.
- **`http_allowed`**: Allows or disallows HTTP connections to the API server.
- **`endpoints`**: A list of endpoints that the API server will listen on. Each endpoint is specified as
  `[protocol]://[host]:[port]`.
  When set via CLI or environment variable, provide a **comma-separated string** of endpoint URLs:
  - CLI: `--api_server.endpoints=http://0.0.0.0:37864,http://127.0.0.1:37864`
  - Env var: `FREEROUTING__API_SERVER__ENDPOINTS=http://0.0.0.0:37864,http://127.0.0.1:37864`
- *`cors_origins`*: A comma-separated list of origins for the `Access-Control-Allow-Origin` CORS header. Set to `*` to accept all origins (this can be a security risk). When CORS is enabled, the server automatically allows the following request headers in preflight responses: `Content-Type`, `Accept`, `Origin`, `X-Requested-With`, `Authorization`, `Freerouting-Profile-ID`, `Freerouting-Profile-Email`, and `Freerouting-Environment-Host`. This ensures browser-based clients (e.g. EasyEDA at `https://pro.lceda.cn`) can authenticate successfully without being blocked by CORS preflight checks.
- **`rate_limit`**: Fixed-window throttling for API requests.
  - `enabled`: Enable/disable API-side rate limiting.
  - `requests_per_window`: Maximum accepted requests per identity in each window.
  - `window_seconds`: Window duration in seconds.
- **`max_parallel_jobs`**: Maximum number of routing jobs the scheduler runs concurrently (default: `CPU cores - 1`, minimum `1`). Setting to `0` or omitting triggers auto-detection. Useful for self-hosted instances that size job concurrency to their hardware and JVM heap.
  - Env var: `FREEROUTING__API_SERVER__MAX_PARALLEL_JOBS=10`

#### **`mcp_server` Section**

- **`enabled`**: Enables or disables the dedicated MCP server.
- **`http_allowed`**: Allows or disallows HTTP connections to the MCP server.
- **`endpoints`**: A list of MCP listen endpoints (`[protocol]://[host]:[port]`).
- **`authentication`**: API-key authentication settings specific to MCP (`enabled`, `providers`, provider credentials).
- **`cors_origins`**: Optional CORS allowlist for browser-hosted MCP clients.
- **`target_api_base_url`**: Base URL of the REST API server used by MCP tools to execute operations.
  Must point to the REST API base URL (for example `http://127.0.0.1:37864`) and not to MCP paths such as `/v1/mcp` or `/.well-known/*`.
- **`rate_limit`**: Fixed-window throttling for MCP HTTP requests (for example `/v1/mcp`).
  - `enabled`: Enable/disable MCP-side rate limiting.
  - `requests_per_window`: Maximum accepted requests per identity in each window.
  - `window_seconds`: Window duration in seconds.

#### Recommended Rate-Limit Presets

Use these as practical starting points, then tune based on observed traffic and client retry behavior.

| Environment | API (`api_server.rate_limit`) | MCP (`mcp_server.rate_limit`) | Notes |
|---|---|---|---|
| Local development | `enabled=false` | `enabled=false` | Fast feedback loop, no throttling noise while debugging. |
| Staging / internal QA | `enabled=true`, `requests_per_window=120`, `window_seconds=60` | `enabled=true`, `requests_per_window=60`, `window_seconds=60` | Catches runaway polling while staying permissive for tests. |
| Production (default baseline) | `enabled=true`, `requests_per_window=180`, `window_seconds=60` | `enabled=true`, `requests_per_window=90`, `window_seconds=60` | Balanced baseline for mixed interactive + automation traffic. |
| Production (strict) | `enabled=true`, `requests_per_window=120`, `window_seconds=60` | `enabled=true`, `requests_per_window=45`, `window_seconds=60` | For public exposure or when abuse pressure is expected. |

Tuning guidance:

- If legitimate clients hit HTTP `429` frequently, raise `requests_per_window` first.
- Keep `window_seconds` at `60` unless you have a clear reason to use shorter bursts.
- MCP generally needs lower limits than REST because tool loops can burst quickly.
- Pair rate limits with authentication and correlation-ID logging for reliable incident analysis.

### Command Line Arguments

Freerouting can also be configured using command-line arguments. These arguments override the settings specified in the JSON configuration file. You must use `--{property-name}={property-value}` format, where `property-name` is the hierarchical definition of the property you want to change and the `property-value` is its desired value. You can use `.`, `-` and `:` characters to separate the hierarchical levels in the `property-name` parameter.

**Scalar example:**

```bash
java -jar freerouting.jar --gui.enabled=false --router.autorouter.max_passes=200
```

**List-valued settings** (e.g. `api_server.endpoints`, `mcp_server.endpoints`) must be passed as a **comma-separated string**; whitespace around commas is ignored:

```bash
java -jar freerouting.jar --api_server.endpoints=http://0.0.0.0:37864
java -jar freerouting.jar --api_server.endpoints=http://0.0.0.0:37864,http://127.0.0.1:37864
java -jar freerouting.jar --mcp_server.enabled=true --mcp_server.endpoints=http://127.0.0.1:37964 --mcp_server.target_api_base_url=http://127.0.0.1:37864
java -jar freerouting.jar --api_server.rate_limit.enabled=true --api_server.rate_limit.requests_per_window=120 --api_server.rate_limit.window_seconds=60
java -jar freerouting.jar --mcp_server.rate_limit.enabled=true --mcp_server.rate_limit.requests_per_window=60 --mcp_server.rate_limit.window_seconds=60
```

### Environment Variables

Environment variables provide another way to override settings. The environment variable names correspond to the keys in the JSON settings file, starting with `FREEROUTING__` and periods replaced by double underscores.

**Scalar example:**

```bash
FREEROUTING__GUI__ENABLED=false
FREEROUTING__ROUTER__AUTOROUTER__MAX_PASSES=200
java -jar freerouting.jar
```

**List-valued settings** use the same comma-separated format as CLI arguments:

```bash
FREEROUTING__API_SERVER__ENDPOINTS=http://0.0.0.0:37864,http://127.0.0.1:37864
FREEROUTING__MCP_SERVER__ENABLED=true
FREEROUTING__MCP_SERVER__ENDPOINTS=http://127.0.0.1:37964
FREEROUTING__MCP_SERVER__TARGET_API_BASE_URL=http://127.0.0.1:37864
java -jar freerouting.jar
```

### Plugin Settings (`plugin.*`)

Desktop EDA integrations (KiCad, Autodesk Fusion, Altium Designer) read their runtime preferences from the `"plugin"` section of `freerouting.json`, CLI flags (`--plugin.<property>=<value>`), or `FREEROUTING__PLUGIN__*` environment variables:

| Setting (`plugin.*`) | Environment Variable | Default | Description |
| --- | --- | --- | --- |
| `plugin.cli_path` | `FREEROUTING__PLUGIN__CLI_PATH` | `null` | Explicit override path to `freerouting-cli` |
| `plugin.dev_mode` | `FREEROUTING__PLUGIN__DEV_MODE` | `false` | Disables Web UI HTTP caching and enables verbose plugin diagnostics |
| `plugin.ui_mode` | `FREEROUTING__PLUGIN__UI_MODE` | `auto` | Preferred UI host mode (`auto`, `docked`, `app_window`, `browser`) |
| `plugin.check_for_updates` | `FREEROUTING__PLUGIN__CHECK_FOR_UPDATES` | `true` | Enables non-blocking online update checks (`false` for air-gapped hosts) |
| `plugin.live_preview` | `FREEROUTING__PLUGIN__LIVE_PREVIEW` | `true` | Enables throttled live canvas preview updates during routing |
| `plugin.preview_max_hz` | `FREEROUTING__PLUGIN__PREVIEW_MAX_HZ` | `5` | Maximum canvas preview refresh rate (Hz) |

## Settings Precedence

Settings are resolved by the `SettingsMerger` class, which collects all active `SettingsSource` implementations, sorts them by ascending priority, and applies each source on top of the previously accumulated result. The full priority ladder (lowest → highest) is:

| Priority | Source | Class |
|----------|--------|-------|
| 0 | Default Settings (hardcoded baseline) | `DefaultSettings` |
| 10 | JSON configuration file (`freerouting.json`) | `JsonFileSettings` |
| 20 | DSN file metadata | `DsnFileSettings` |
| 30 | SES file metadata | `SesFileSettings` |
| 40 | RULES file overrides | `RulesFileSettings` |
| 55 | Environment variables (`FREEROUTING__ROUTER__*`) | `EnvironmentVariablesSource` |
| 60 | CLI arguments (`--router.*`) | `CliSettings` |
| 65 | GUI (interactive user changes) | `GuiSettingsSource` / `WorkspaceSettings` |
| 70 | REST API caller — highest priority | `ApiSettings` |

If a setting is not defined in any source, the hardcoded default from `DefaultSettings` is used.

### Specctra `.rules` File Settings (Priority 40)

When a `.rules` file is provided (via CLI `-dr`, `-de board.dsn+board.rules`, API `POST /v1/jobs/{jobId}/rules`, or an adjacent `<designName>.rules` file), `RulesFileSettings` parses both general routing rules and the `(autoroute_settings ...)` block. Supported parameters include:
- `(autoroute on|off)` / `(postroute on|off)` / `(vias on|off)`
- `(via_costs <int>)`, `(plane_via_costs <int>)`, `(start_ripup_costs <int>)`
- Per-layer settings via `(layer_rule <layer_name> ...)`:
  - `(active on|off)`
  - `(preferred_direction horizontal|vertical)`
  - `(preferred_direction_trace_costs <float>)`
  - `(against_preferred_direction_trace_costs <float>)`

## Storage Locations

Freerouting stores configuration (`freerouting.json`), user data (`data/`), and logs (`freerouting.log`) in dedicated, platform-standard operating system directories:

| Platform | Configuration (`freerouting.json`) & Data (`data/`) | Logs (`freerouting.log`) | Cache (JREs, artifacts) |
|---|---|---|---|
| **Windows** | `%APPDATA%\freerouting` (e.g. `C:\Users\<User>\AppData\Roaming\freerouting`) | `%LOCALAPPDATA%\freerouting\logs` | `%LOCALAPPDATA%\freerouting\cache` |
| **macOS** | `~/Library/Application Support/freerouting` | `~/Library/Logs/freerouting` | `~/Library/Caches/freerouting` |
| **Linux / POSIX (XDG)** | `$XDG_CONFIG_HOME/freerouting` (`~/.config/freerouting`) | `$XDG_STATE_HOME/freerouting/logs` (`~/.local/state/freerouting/logs`) | `$XDG_CACHE_HOME/freerouting` (`~/.cache/freerouting`) |

You can override the base configuration/data root directory using `--user_data_path=<dir>` or the `FREEROUTING__USER_DATA_PATH` environment variable. On first launch, Freerouting automatically migrates any legacy configuration found in `<tmpdir>/freerouting/freerouting.json`.

## Settings Architecture — Why Fields Must Be Nullable

`RouterSettings` intentionally declares all its fields as nullable reference types (e.g. `Integer`, `Boolean`, `String`) **with no default initializers**. This is a deliberate architectural constraint required by the merge mechanism:

`SettingsMerger.merge()` calls `RouterSettings.applyNewValuesFrom(source)`, which delegates to `ReflectionUtil.copyFields()`. That method copies a field from the incoming source into the accumulated result **only when the source field is non-null and differs from the Java language default for that type**.

If any field were initialised to a non-null value inside the `RouterSettings` constructor (e.g. `public Integer maxPasses = 9999;`), every source's settings object would carry that value, and the merger would incorrectly treat it as an explicit override. A low-priority source (such as the JSON file) would then silently win over a higher-priority source (such as the API) whenever the user left that field unspecified in the high-priority source.

**Keep all `RouterSettings` fields null-initialised.** Concrete defaults belong exclusively in `DefaultSettings.getSettings()`, which is always the first source applied and therefore acts as the safe fallback for every field
