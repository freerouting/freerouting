# RF Net Classes

Freerouting can read impedance, frequency, current, power, SWR and peak voltage from a net-class name or from a net label. The values are stored on the board. With `router.rf.derive_widths_from_stackup` enabled, the trace width is set from the impedance and the stackup. A current that the width cannot carry produces a warning. The trace is not widened to carry more current, because a wider trace would change the impedance. Power and SWR are used to calculate current and peak voltage. The spacing for that voltage is reported, and it is applied only when `router.rf.apply_voltage_clearance` is `true`.

## Name format

The name starts with `RF_` in any letter case. Parts are separated by `_`, may come in any order, and are all optional.

Examples:

- `RF_145MHz_100R_3A7`
- `RF_2.4GHz_50R`
- `RF_100R_3A7_COMBINER1`
- `RF_145MHz_100R_1400W_SWR3`

Frequency:

- `145MHz`
- `2.4GHz`
- `2G4Hz`
- `500kHz`

Impedance:

- `100R`
- `70R7`
- `70.7R`

Current, in ampere RMS:

- `3A7`
- `3.7A`
- `500mA`

Power, continuous forward power:

- `1400W`
- `1.4kW`
- `1kW4`
- `500mW`

Worst-case SWR, 1 or higher:

- `SWR3`
- `SWR2.5`
- `SWR2R5`
- `VSWR3`

Peak voltage:

- `600V`
- `1.2kV`
- `1kV2`

A part that starts with a letter is free text, so several nets can share the same values. `SWR` or `VSWR` followed by a number is an SWR value. `SWR` followed by letters, as in the parts of `SWR_BRIDGE`, is still free text. An SWR below 1 is not used. A part that starts with a digit but matches no format gives a warning when the name also holds a valid value. Otherwise it is ignored. The same quantity given twice in one name gives a warning, and that quantity is not used. Names without any valid value, such as `RF_GND`, change nothing. Zero, negative and non-finite values are rejected. Parsing uses a decimal point and does not depend on the system locale.

## Net labels

The same format is read from the last part of the net name, after the final `/`. For example, `/PA/RF_145MHz_100R_3A7_ANT` is valid.

## Composite classes

KiCad joins several class names with commas, such as `RF_145MHz_100R,HighVoltage`. Each name is parsed separately. Each quantity is taken from the first class that has it. KiCad writes those constituents in priority order, with the highest-precedence class first. A lower KiCad priority number means higher precedence.

## Precedence

For each quantity, the net label wins over the net class. A net labelled `RF_70R7_ARM1` in class `RF_145MHz_50R_5A3` gets 70.7 ohm, 145 MHz and 5.3 A.

## Width and current

`router.rf.derive_widths_from_stackup` defaults to `false`. When it is `true`, each supported signal layer gets the microstrip width for the net impedance. Inner layers have no supported formula yet. Those layers are left unused while at least one supported signal layer remains. If the impedance cannot be reached, or the board minimum trace width prevents it, the original width is kept and a warning reports the achievable value.

Registered differential pairs stay with the existing pair logic.

The current check is an estimate. It uses IPC-2221 for an outer-layer DC limit and a conservative single-sided skin-effect thickness when a frequency is given. Without a frequency, the DC limit is used and the log states that skin effect was not included. The estimate leaves out dielectric loss, standing waves and the better cooling of aluminium boards. Enter the worst-case current. `router.rf.max_temperature_rise_c` defaults to 20.

If the minimum width for the current is larger than the trace width, the warning names the net or class, the layer, the impedance width, the current width and the estimated limit. A thicker dielectric, thicker copper or another layer may help. Automatic neckdown can still narrow a trace near a pad; that behaviour is unchanged and is mentioned in the log.

After routing, the narrowest routed width of each RF net with a known current is checked again. If that width cannot carry the current, the log warns. A short narrow part is cooled by its surroundings, so this is a cautious estimate. The neckdown is not changed.

## Power, SWR and voltage

After the effective value of each quantity is known, Freerouting calculates current and peak voltage when power and impedance are both known. With forward power `P`, impedance `Z` and SWR `S`:

- `g = (S - 1) / (S + 1)`
- highest RMS current: `I = sqrt(P / Z) * (1 + g)`
- highest peak voltage: `V = sqrt(2 * P * Z) * (1 + g)`

Without an SWR, `S = 1` is used and the log says that a matched load was assumed. An entered current or peak voltage wins over the calculated value. If the entered value is lower than the calculated value, the warning names both. With an entered current and no power, the peak voltage is `V = sqrt(2) * I * Z`. That entered current is treated as the worst case, and SWR is not applied again. The current check uses the resulting current.

Amplitude-modulated signals and SSB have a higher peak envelope power than the average power. Enter the peak voltage yourself for those signals.

The required spacing comes from published copies of the IPC-2221B conductor spacing table, not from the standard itself. One published copy gives 2.5 mm instead of 1.25 mm for an uncoated outer layer at 251-300 V. The other published copies, and the table used here, give 1.25 mm. The paid standard was not available to check. A voltage between two rows uses the higher row. Above 500 V the spacing grows per volt over 500.

The table is meant for DC and low frequency. Breakdown can happen at a lower voltage at RF. The result is not a safety certification. Voltage through the dielectric between layers is not checked.

Between an RF net and an ordinary net, the RF peak voltage is used. The ordinary net's own voltage is unknown and is taken as zero. Between two RF nets, the peak voltages are added, because combiner and push-pull nets can be in opposite phase.

`router.rf.apply_voltage_clearance` defaults to `false`. With the setting off, the spacing is calculated and reported only. With the setting on, the spacing is written into the clearance matrix for traces, vias, pads and copper areas of RF nets with a known voltage. An existing larger clearance is kept, including clearances from a KiCad project and from `.kicad_dru`. Ordinary nets keep their clearances to each other. An internal clearance class is created only when the required spacing is larger than the clearance the board already has, on at least one layer and against at least one class. When nothing is raised, the clearance matrix and the classes stay the same as with the setting off. Net-class names and clearance-class names returned to KiCad stay the original names.

`router.rf.outer_layer_coating` is `none` for an uncoated outer layer and `polymer` for a permanent polymer coating. The default is `none`. Ordinary solder mask should not automatically be counted as `polymer`. Inner layers use the inner-layer column.

`router.rf.voltage_clearance_factor` defaults to `1.0` and is not allowed below `1.0`.

Pads of one component can be closer than the required spacing. Freerouting reports the component, the pads, the available distance and the required distance. It does not lower the clearance to get the net routed. If that leaves a connection unrouted, the report says why. Copper that is already on the board and too close is reported, not moved.

Without the printed rule, KiCad fills the copper zone too close to the RF trace, and KiCad's DRC does not report that fill. The log prints one `.kicad_dru` file: a rule for an RF net to anything, and a stricter rule for a pair of RF nets. Rules are printed from the smallest clearance to the largest, because KiCad uses the last matching rule. `hasNetclass` matches one class name. For a joined name such as `RF_X,Default`, the rule uses `hasNetclass('RF_X')` and leaves `Default` out. Several classes besides Default are joined with `&&`. When the RF values come from a net label and not from a class, the rule names the net. Save the text as `<project>.kicad_dru` and refill the zones. `hasNetclass` needs KiCad 9.0 or later. The rule was checked on KiCad 10.0.9. Freerouting does not write the user's files.

After a CLI or API run, the result manifest includes the RF nets when the board has any: the narrowest routed width, the layers used, the via count, the smallest actual distance to other nets, and the length and impedance of segments narrower than the calculated width. Those narrow segments are also written to the log. The routing is not changed.

When `router.rf.surrogate_model` names a model file, each RF net also reports a surrogate score, the scored frequency, or a refusal reason. The setting chooses the model. `v22_comp_fixed` keeps its previous calculation. `v23_measured` measures the chain the same way as the delivered Python measurer, joins connected straight segments that lie in line when scoring, and compares each candidate with the original layout of the same chain on the same board. The network scores a whole RF chain. Freerouting does not let the network choose trace width, clearance, or the route. A chain is not scored when its nets or its two ends are unclear, when a required input cannot be measured, or when the frequency is more than 5 percent from 145, 435, 870, or 1296 MHz. A layout that differs from the training layouts or from the original board is still scored. If an input is outside the training range, the chain is scored and the log and the report say "outside training range" and list those inputs. `v23_measured` uses only the targets that passed, so 145 MHz uses the predicted `dS21` change alone. At 1296 MHz the score is the predicted `dS21` minus the predicted `dS11`, and the known error is the sum of those two mean absolute errors. A score change is a predicted change. The score is an estimate for 100 MHz to 1.5 GHz and does not replace simulation or measurement. Boards outside the training range are less certain. The dataset licence is CC-BY-NC-SA-4.0. Freerouting does not ship the trained weights. At the end of a job the finished layout is scored against the original layout, not against itself. Coordinates are rounded to the SES resolution before scoring, so the live score matches the score of the written session file. When neural placement moved a component, that original layout is the routed board with the original component positions. The built-in name `shortest_chain` is a test scorer that prefers the shortest measured path. It is not a trained model.

`router.rf.enabled` defaults to `true`. With `false`, Freerouting skips RF setup and the neural RF steps. The KiCad plugin **Basic Settings** tab exposes **RF Features** and **Neural RF Placement**. The neural step is experimental. `router.rf.neural_routing` and `router.rf.neural_placement` are off by default. When they are on, Freerouting makes legal candidates and the network only ranks them. Clearance, width and current rules stay hard limits. The network is asked both ways. Forward is the candidate score against the original, minus the original score against itself. Backward is the original score against the candidate, minus the candidate score against itself. A candidate is kept only when the board does not get worse, the layout is not identical to the original within `router.rf.neural_identical_mm`, forward is positive, backward is negative, and `(forward - backward) / 2` stays larger than the known network error after the candidate and the 20 fixed perturbations. The lowest combined value is used. Basic RF rules cannot be overridden by the network: the signal path or the chain copper must not be more than `router.rf.neural_max_length_increase` longer (default 0.02), the chain must not have more 90-degree or sharper corners, more signal vias, or more real side-branch copper, the largest distance from the trace impedance to the net-class target must not grow, and no other RF chain may get worse by those same rules. If the net class has no target impedance, 50 ohm is used and the log says so. Each rejected candidate is logged with the rule that rejected it. These rules apply only to neural candidates. Neural placement runs before fanout and tries 90-degree rotations and 0.5 mm and 1 mm moves of unlocked components, then reroutes the chain. The candidate list puts a rotation and a 1 mm move first, so those tries still happen when the candidate limit is reached. KiCad 10 writes locks for traces and vias into the design, but not footprint locks, so a DSN job reads the lock state from the `.kicad_pcb`. The KiCad plugin sends each footprint lock in the JSON and writes the new position, rotation and side of a moved component back with the traces and vias as one undo step. Before writing, the plugin checks that the component still exists, is still unlocked, and is still where it was when the board was read. If any of those checks fails, or if a move cannot be written, nothing is written. If the lock state is unknown, as with a plain DSN file, neural placement moves nothing unless `router.rf.placement_allow` names the components that may move, or `router.rf.placement_allow_all` is true. The log says so. Neural routing is not affected. A SES import can move footprints. Gains from the network are predictions, not measured S-parameters.

## Layout suggestion

When `router.rf.layout_suggestion` is `true`, unlocked components are placed. Locked components stay where they are and act as fixed points. Freerouting places each part at the centre of the parts it is connected to, then at the nearest legal place, and improves the board iteratively as described below. Ground nets and supply nets carried by a plane do not count as connections. Other supply nets count little. Decoupling capacitors go beside the supply pin they serve, also when a plane carries that supply. When `router.rf.layout_page_together` is on, each schematic page gets its own area. The page instance is the KiCad path, so one sheet file used twice stays two pages. RF chains stay in signal order, RF input and output stay apart, and thermistors go close to the power part on their page. A moved part ends on an absolute multiple of `router.rf.layout_rotation_step` (default 90), whatever angle it started at. Locked and unplaced parts keep their angle. Courtyard overlap is forbidden. The whole part stays inside Edge.Cuts with the edge clearance. The search for a legal place covers the whole board. A part that does not fit stays where it was, is named, and does not stop the improvement of the other parts. The improvement ends after a fixed number of steps. RF chains are found by following series parts between active parts and connectors. `router.rf.layout_place_in_cans` defaults to `false`. With that setting off, RF cans stay where they are. When it is on and a page has one can, unlocked parts of that page are placed inside the can. Several cans need `router.rf.layout_can_assignments`. A missing courtyard uses the pad bounding box. The usable area of a can lies inside its wall pads. Cans get their place before other parts, and an unlocked can may move onto the board. If a can finds no room, or cannot hold all of its parts, it stays where it was, its parts are placed outside, and the log says why. For a can without room, the log names the locked parts in the way and estimates the missing space. Locked parts are never moved. Default of layout suggestion is `false`. If no layout model is loaded, page and connection placement still run. The model is placement only and is never used for traces or copper. The model files stay outside the repository. `router.rf.omit_rf_cans` defaults to `false`. The KiCad plugin **Basic Settings** tab exposes **RF Layout Suggestion**, **Omit RF Cans**, **Follow Circuit After Layout**, **Keep Parts From The Same Page Together**, **Place Parts Inside The Page RF Can**, **Rotation Step**, **Routing Room**, **Placement Effort**, the network controls, and **RF Can Assignments**. The **Place Only** button runs placement without routing. CLI: `--router.rf.layout_suggestion=true`, `--router.rf.layout_model=/path/to/v22_layout`, `--router.rf.layout_page_together=true`, `--router.rf.layout_place_in_cans=false`, and `--router.rf.layout_spacing=2.0`.

Pads of different nets on two parts keep the clearance the board rules give that pair, up to 2 mm. `router.rf.layout_spacing` (default `2.0`, range `0` to `4`, `0` is off) scales the routing room on top of that:

- The room is measured in trace channels. One channel is the trace width plus the clearance of the default net class. Two ordinary neighbours leave one channel at factor `1`.
- ICs and connectors with five or more pads keep escape room that grows with the number of connected pads, up to 3 mm at factor `1`.
- Decoupling capacitors, thermistors and parts sharing an RF net of up to eight parts keep 40% of that room to their partner.
- Each surface pad whose plane lies on another layer keeps a place for a via and a short trace. Pads of the same part and net within 1.5 mm share one via, and reserved places of the same net on different parts may overlap. These places are only kept free. The router still creates the vias.
- Crowding on a coarse grid (6 mm, or coarser on boards over 600 mm) adds to the connection length cost. Page areas grow with the factor, and parts still stay near their page.
- A part or a can that does not fit with routing room is packed without it.

After placement, the log lists each RF chain that turns back more than 1 mm along the line between its ends, with its length.

### How placement recognises nets and parts

- **RF nets** are nets with RF values in the format above, nets in a class named `RF` or starting with `RF` followed by `_`, `-`, `.`, a space or a digit, and nets or classes listed in `router.rf.layout_rf_nets`. Other net names, such as `RF_ENABLE`, do not make a net RF.
- **Planes** are nets whose copper zones cover at least 10 percent of the board. A smaller local pour leaves its net an ordinary connection.
- **Supply nets** are found first from KiCad power pins (`power_in`, `power_out`) and planes. Without pin types, a net with three or more capacitors to ground that the decoupling check accepts also counts. A class with `power` or `pwr` in its name and common names such as `+5V`, `3V3`, `VCC`, `VDD`, `VBAT`, `VSYS` and `V_...` help after that. Names of control signals, such as `3V3_EN`, do not count.
- **Pages** are kept together when their parts connect to each other. A page whose parts connect only to other pages, such as a root page with loose test points, is not grouped. When the areas of all pages together exceed the board, their centres are placed closer in proportion.
- **Ground nets** are found from power pins named like `GND` or `VSS` and from net names like `GND`, `AGND` and `VSS`.
- **Parts** are recognised by footprint name, then value, then pin data. The reference designator decides only when those say nothing, or when a footprint is shared by several kinds of parts. Thermistors are found by `NTC`, `PTC` or `thermistor` in the footprint, value or description, and then by the references `TH`, `RT` and `NTC`. The trained networks keep the reference-based kinds they were trained with.

The weights a user may want to change are `router.rf.layout_rf_weight` (`4.0`), `layout_supply_weight` (`0.15`), `layout_decoupling_weight` (`3.0`) and `layout_page_weight` (`4.0`), relative to `1` for an ordinary connection. `router.rf.layout_rf_separation_mm` (`10`) is the wanted distance between RF input and output, at most a quarter of the shorter board side.

### Iterative placement

After the first legal layout, placement tries moves, swaps, 90-degree turns, moves of a small connected group, moves of a whole page, and network suggestions. Early on it also accepts some worse layouts, later almost none. The best legal layout is always kept, and **Stop & Keep Best** in the plugin returns it.

One common score decides. It is a cost, so lower is better. It adds connection length, crowding, missing room for vias and wide traces, distance from the page, distance of decoupling capacitors from their supply pins, and RF chains out of order. When layouts are compared after a short routing pass, each missing connection adds 40 and an accepted RF gain lowers the cost.

| `router.rf.layout_effort` | Starting layouts | Routing rounds |
| --- | --- | --- |
| `Fast` | 1 | none |
| `Normal` (default) | 3 | none |
| `Thorough` | 4 | up to 6 |

Each level has a fixed number of steps, shared by all starting layouts. With the same input and `router.rf.layout_place_seed` the result is the same. Parts, pads and nets are sorted first, so the live plugin and a DSN file give the same layout.

With `Thorough`, the three best layouts are routed briefly on a copy of the board, using the same fixed sample of up to about 400 connections for each. The best one is kept. Each round then raises the crowding cost along the missing connections, searches again and routes again. The rounds end when two in a row bring no improvement. Steps left over are then used for one more search, whose result is also checked by routing, so every run uses the same number of steps. The learned cost only steers the search. Layouts are then compared by the unchanged score plus the missing connections, so the logged layout score can rise in a routing round when fewer connections are missing.

The log has `Placement progress:` lines with round, step, score, missing connections and network use, which the plugin window shows. At the end, `Placement table` lines give for each kind of change how often it was tried, how often it was accepted, and how many accepted changes led to the final layout. For `v23_measured`, tried counts the chains that were routed and scored. Chains that could not be routed are counted on a separate line.

### Networks in placement

All networks are off by default. If a network is switched on and cannot be loaded or used, placement stops before any part moves and the plugin window shows the reason.

- `router.rf.layout_model` (`v22_layout`) and `router.rf.layout_graph_model` (`v26_2/B`): the poses of each network steer one extra starting layout, and 2 percent of the search steps try a suggested position, rotation, or a step toward the suggested position. A suggestion is kept only when the score improves, and all legality checks apply. `v26_2/B` scored worse than a simple method in its own tests, so treat its suggestions as candidates only.
- `router.rf.layout_rf_scoring` with `router.rf.surrogate_model` (`v23_measured`): after each short routing pass the RF chains are scored. With `Fast` and `Normal` only the RF chains are routed. An RF net class must name a frequency, such as `RF_435MHz` or `RF_50R,RF_870M`. A lone RF net between two parts also counts here. A gain counts only when the RF rules hold and the both-ways check passes. A loss that passes the check the other way counts against the layout, and losing a routed chain refuses it. Scores outside the training range are marked `[outside training range: ...]`.

KiCad reports a courtyard overlap for every part inside its own RF can. To let KiCad ignore those, add one custom rule per can to the `.kicad_dru` file and replace the reference and the sheet path. Freerouting does not write this rule.

```
(rule "parts_inside_own_can_SH1"
  (constraint courtyard_clearance (min -1mm))
  (severity ignore)
  (condition "(A.Reference == 'SH1' && B.memberOfSheet('/Amplifier/')) || (B.Reference == 'SH1' && A.memberOfSheet('/Amplifier/'))"))
```

`router.rf.ground_beside_trace` defaults to `auto`, and it has an effect only when `router.rf.derive_widths_from_stackup` is `true`. With `ignore`, the width stays the microstrip width. When a calculated width has ground copper closer than twice the dielectric height, the log warns that the microstrip formula ignores that copper. The gap is the larger of the zone clearance and the net-class clearance, and a custom rule replaces the net-class clearance when the rule can be evaluated. If only part of the clearance is known, the calculation or the warning uses the known value and says so.

With `auto`, the width uses a conductor-backed coplanar calculation when the signal layer has a zone, the fill clearance is known, and the zone net is the same net as the reference plane. The formula assumes ground on both sides along the whole trace. The ground copper needs vias to the plane beside the trace, and Freerouting does not place them yet. The log gives the width, the gap, the impedance, and the microstrip width that would have been used. Ground beside a trace cannot raise the impedance, so the result is not allowed above the microstrip impedance. If the corrected gap is not clearly positive, the coplanar formula is not used and the warning stays. If the target cannot be reached, the width is below the board minimum, or the width is too narrow for the current, the log warns and suggests a zone clearance. That clearance is the smallest one at which the needed width is within 2 percent of the microstrip width, roughly twice the dielectric height or more. When voltage clearance is on, the clearance is set first and the width is calculated afterwards. The width then depends on the printed KiCad rule, because KiCad leaves that gap only after the rule is added and the zones are refilled.
