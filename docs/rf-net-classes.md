# RF Net Classes

Freerouting can read impedance, frequency and current from a net-class name or from a net label. The values are stored on the board. With `router.rf.derive_widths_from_stackup` enabled, the trace width is set from the impedance and the stackup. A current that the width cannot carry produces a warning. The trace is not widened to carry more current, because a wider trace would change the impedance.

## Name format

The name starts with `RF_` in any letter case. Parts are separated by `_`, may come in any order, and are all optional.

Examples:

- `RF_145MHz_100R_3A7`
- `RF_2.4GHz_50R`
- `RF_100R_3A7_COMBINER1`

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

A part that starts with a letter is free text, so several nets can share the same values. A part that starts with a digit but matches no format gives a warning when the name also holds a valid value. Otherwise it is ignored. The same quantity given twice in one name gives a warning, and that quantity is not used. Names without any valid value, such as `RF_GND`, change nothing. Zero, negative and non-finite values are rejected. Parsing uses a decimal point and does not depend on the system locale.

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
