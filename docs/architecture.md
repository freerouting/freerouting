# Freerouting Architecture Map

This document provides a concise map of the current codebase for contributors and maintainers. It highlights the principal packages, the repository layout, and the fastest path to the code that owns a given behavior.

For the GUI/headless separation rules and boundary-debt ledger, see [Module Boundaries](#module-boundaries-archunit)
below, which mirrors the strict ArchUnit rules in `src/test/java/app/freerouting/architecture/ModuleBoundariesArchTest.java`.

## System Overview

The runtime flow is:

`DSN input -> parser -> board and rule model -> autorouter -> design-rule checking -> SES output`

The GUI, API, and job scheduler all build on this core pipeline. When investigating a feature or defect, begin with the package that owns the data model or behavior, then follow the call chain outward.

```mermaid
flowchart TD
    DSN([".dsn — Design input"])
    SES([".ses — Routed output"])

    subgraph interfaces ["User Interfaces"]
        direction LR
        GUI["**gui windows/menus/board + workspace + interactive + a11y**\nSwing desktop"]
        RENDER["**gui.rendering**\nGUI-owned board renderer"]
        A11Y["**gui.a11y**\nAccessibility locators"]
        API["**api.v1**\nREST / HTTP"]
        MCP["**api.mcp**\nMCP JSON-RPC + SSE + WS"]
        CLI["**cli**\nNative CLI entry point"]
    end

    subgraph services ["Shared Services"]
        direction LR
        MGMT["**management**\nScheduler · sessions"]
        ANALYTICS["**analytics**\nMetrics · telemetry"]
        CORE["**core**\nJobs · sessions · stats"]
        CFG["**settings**\nConfig merging"]
    end

    subgraph pipeline ["Core Routing Pipeline"]
        IO["**io.specctra**\nDSN / SES reader-writer"]
        BOARD["**board.model/facade/state/actions/trace + searchtree + optimize**\nLive board model · search trees · optimization"]
        RULES["**rules**\nNets · clearances"]
        AR["**autoroute.pipeline + maze + expansion + drill + path + decoupling + plane + fanout + tuning**\nRouting stages · maze · expansion · path · decoupling · plane · BGA fanout · length tuning"]
        DRC["**drc**\nDesign-rule checking"]
        GEO["**geometry.planar**\nShapes · points · math"]
    end

    DSN --> IO --> BOARD
    MGMT -->|resolved import options| IO
    RULES --> AR
    BOARD --> AR
    AR --> DRC --> IO --> SES
    GEO -. foundation .-> BOARD
    GEO -. foundation .-> AR
    GEO -. foundation .-> RULES

    GUI --> MGMT
    GUI --> RENDER --> BOARD
    RENDER --> AR
    A11Y -. helpers .-> GUI
    API --> MGMT
    MCP --> API
    CLI --> MGMT
    MGMT <--> CORE
    CFG --> AR
    CORE --> AR
```

## Routing output and stream ownership

`management.jobs.RoutingJobOutputWriter` serializes a complete board snapshot through the existing
SES, Fusion script, or KiCad JSON writer. Export failure discards unavailable bytes while preserving
the caller's output format, destination, and listeners. Successful final publication precedes the
`COMPLETED` state; unsuccessful publication produces `INVALID`, unless cancellation or timeout
already takes precedence.

Job state, output descriptors, and board references are volatile for publication to polling threads.
File bytes are published after their derived metadata is ready; this does not make mutation of the
live routing board thread-safe or replace the routing pipeline's board synchronization.

`core.RoutingJobState.isTerminal()` defines the finished states used by CLI waiting and API streaming.
Output downloads and disk writers treat an empty snapshot as unavailable, so a failed export cannot
overwrite a destination with an empty file.

`api.v1.JobOutputStream` owns one subscriber's checksum, polling executor, and asynchronous send.
SES and KiCad JSON subscriptions share cleanup and bounded delivery while retaining their existing
payload formats and polling intervals. A subscriber has at most one send in flight; intermediate
updates are coalesced into the next snapshot. Successful completion waits for the final send before
closing. Terminal errors, a closed client, or failed delivery release the worker; a stalled send is
bounded to ten seconds to prevent indefinite retention by a client that stops reading. Checksums
are subscription-local so reconnecting or additional clients receive the current snapshot.

## Repository Layout

| Path | Purpose |
| --- | --- |
| `src/main/java/app/freerouting/` | Production Java sources for routing, UI, API, loading, settings, and support code. |
| `src/schemaGen/java/app/freerouting/build/` | Build-time `RouterSettingsSchemaGenerator` emitting `META-INF/freerouting/router-settings-schema.json`. |
| `src/test/java/app/freerouting/` | JUnit tests, including real-board fixture tests and package-level unit tests. |
| `src/main/resources/` | Localized strings and runtime resources loaded at startup. |
| `fixtures/` | DSN boards and related inputs used by regression tests and debugging. |
| `docs/` | User documentation, developer notes, issue analyses, and design references. |
| `integrations/` | Unified Shared Web UI (`integrations/shared/web-ui/`), Python bridge (`integrations/shared/python/`), and EDA plugins (KiCad pure IPC, Autodesk Fusion `--app` add-in, Altium Designer `.NET 8` extension). |
| `scripts/` | Automation, benchmarking, and comparison scripts. |

## Navigation Guide

Use the table below to jump to the package most likely to own the behavior you are investigating.

| If you are working on... | Start with... |
| --- | --- |
| DSN / SES file loading or writing | `app.freerouting.io.specctra` |
| Board items, board state, or board-level helpers | `app.freerouting.board.model.items`, `app.freerouting.board.model.structure`, `app.freerouting.board.facade`, `app.freerouting.board.state`, `app.freerouting.board.actions`, and `app.freerouting.board.trace` |
| Routing decisions, fanout, maze search, optimization, or length tuning | `app.freerouting.autoroute.pipeline`, `app.freerouting.autoroute.maze`, `app.freerouting.autoroute.expansion`, `app.freerouting.autoroute.drill`, `app.freerouting.autoroute.path`, `app.freerouting.autoroute.tuning`, and `app.freerouting.board.optimize` |
| Nets, vias, clearance classes, or board rules | `app.freerouting.rules` |
| Clearance violations or design-rule checks | `app.freerouting.drc` |
| GUI windows, panels, menus, editor state, accessibility locators, or drawing | `app.freerouting.gui.windows.board`, `app.freerouting.gui.windows.routing`, `app.freerouting.gui.menus`, `app.freerouting.gui.board`, `app.freerouting.gui.controls`, `app.freerouting.gui.support`, `app.freerouting.gui.workspace`, `app.freerouting.gui.interactive`, `app.freerouting.gui.a11y`, and `app.freerouting.gui.rendering` |
| API endpoints or background job execution | `app.freerouting.api.v1` and `app.freerouting.management` |
| MCP server protocol bridge | `app.freerouting.api.mcp` |
| Runtime settings and settings sources | `app.freerouting.settings` |
| Router or optimizer board scores | `app.freerouting.core.scoring` (`BoardStatistics.getRouterScore` / `getOptimizerScore`) |
| Geometry, shapes, points, and planar math | `app.freerouting.geometry.planar` |
| CLI entry point and native execution | `app.freerouting.cli` |
| Startup bootstrap, settings initialization, and CPU calibration | `app.freerouting.startup` |

## Clearance-query geometry contracts

`ShapeSearchTree.overlappingTreeEntriesWithClearance` and its item/object wrappers
share one dispatch under the tree read lock. Queries use raw geometry in an
uncompensated tree and already compensated geometry in a tree for the query's
clearance class. The latter performs direct overlap testing; adding explicit
clearance again would reject usable space. For an unmatched query class, prepared
shapes may not cover the pairwise requirement. Add only the missing remainder:
`max(0, clearance(a,b,layer) - compensation(a,layer) - compensation(b,layer))`.
Existing excess compensation is not removed, so some legal passages may still be
rejected. Callers with raw geometry can use the general uncompensated tree to
avoid that excess.

A larger envelope is safe only if its consumers handle enclosed copper correctly.
`ShapeTraceEntries` rejects a foreign trace when an endpoint strictly inside the
shove envelope has either no contact or multiple contacts. Replacement pieces can
project a single movable contact, but cannot preserve an enclosed free endpoint or
branching junction. A fully enclosed trace can have no boundary crossings and still
be an obstacle; a partial cutout must not silently erase its endpoint or junction.
Rejecting during shared obstacle analysis protects both pad and trace
checking/insertion, including obstacle lists with other valid replacement pieces.
Same-net copper and supported single-contact replacements retain their existing
handling. The safety policy deliberately favors refusal over collision or lost
connectivity. Excess compensation can enclose a physically movable junction, so
refusal may require another route or leave a connection unrouted. Recovering those
moves requires topology-preserving reconstruction, not weakening the rejection.
Insertion failure keeps the existing undo-required API contract; this is
not a guarantee of rollback after earlier recursive via movements.

`Item.getTileShape()` returns default-tree geometry, so moved items and net-change
checks must not compensate it again. `BasicBoard.checkShape`, trace-end pin searches,
and `ForcedViaInserter` construct physical geometry and prepare it before querying.
This includes the wider trace launched from a via, as well as the via pad itself.
Orthogonal via shapes remain `IntBox` instances after compensation: their four-sided
entry indices and shove policy must not be changed by an octagonal enlargement.
The optimizer's segment-length check similarly prepares its physical width and uses
that width when calculating a stopping distance; for a mismatched class it uses an
uncompensated tree to preserve the actual pairwise rules. `Item.clearanceViolations`
also queries and measures uncompensated shapes in that tree, applying pairwise
clearance once. Both use `SearchTreeManager.getUncompensatedTree()`, which avoids
specialized autoroute-tree approximations for obstacle areas. This is not exact
analytic copper geometry: the general tree still uses angle-dependent pad bounds
and hole-clearance envelopes. Circle obstacle areas retain the existing 64-gon
approximation; circular pads can still use bounding boxes or octagons. Independent
physical-distance checks and external EDA DRC provide separate safety evidence.
The managed tree is reused and participates in normal edits and reindexing; it is
published only after initialization. The normal uncompensated default is reused
without allocating another tree.
Detached component transforms initialize this tree before temporarily indexing their
items, so before/after DRC snapshots contain the same peers even though those items
are not in the persistent board item list.
Hole-check shapes already encode hole clearance and use class zero; they retain
explicit checking. Uncompensated queries retain their symmetric half-clearance
expansions and safety margin. All-layer queries evaluate each layer's clearance rule.

This contract does not change the separate search/insertion envelope tolerance
problem (#961), circle discretization (#954), or preserved-junction connectivity
and normalization (#958/#960). The default tree remains uncompensated.

### Net-tie clustering and pad-stacking DRC contracts

Footprints often place multiple pads or through-holes at overlapping coordinates across
distinct electrical nets (e.g. net-ties, star grounds, power distribution connectors).
At board post-load time, `RoutingBoard.clusterNetTies()` identifies physically overlapping
pads sharing copper layers within each footprint via Disjoint-Set Union (union-find) and
assigns a shared positive `netTieClusterId` to each participating `Pin`.

`Pin.isObstacle(Item other)` consults `netTieClusterId` in $O(1)$ time without allocations:
pins sharing the same positive cluster ID within a footprint are treated as non-obstacles.
`Item.clearanceViolations()` correspondingly exempts traces contacting their designated pin
from clearance violations against foreign partner pins in the same net-tie cluster. Distinct
clusters on the same footprint or overlapping pins on different footprints remain isolated
and enforce standard clearance rules (#718).

### Net topology: `fromto` and `order`

A net is normally routed as a tree that joins its pins in any order. The Specctra DSN can
constrain that topology inside the `net` scope, and `Network.readNetScope` turns it into subnets:

- each `(fromto P1 P2)` becomes a subnet of its own that connects these two pins;
- `(order P1 P2 P3 ...)` becomes a chain of two-pin subnets, P1-P2, P2-P3 and so on.

The subnets get distinct net numbers and keep the name of the net, so the SES output lists one
`net` block per subnet under the same name. A pin named in several subnets carries all their net
numbers, like a net-tie pad. Copper of different subnets keeps its clearance from each other: two
subnets only meet at the pins they share.

A star ground is therefore written as one `fromto` per branch, all starting at the star point:

```
(net GND (fromto R-1 A-1) (fromto R-1 B-1) (fromto R-1 C-1))
```

Each of A, B and C then gets its own trace to R (`StarGroundFromtoTest`). The star point is the
pin named in the `fromto` scopes; the router does not choose it. KiCad does not write `fromto`
scopes when it exports a DSN, so they have to be added to the file before routing.

## Module Boundaries (ArchUnit)

Architectural boundaries are codified in `src/test/java/app/freerouting/architecture/ModuleBoundariesArchTest.java`.

- **Strict boundaries (must pass):**
  - `rules`, `drc`, `geometry`, and `datastructures` must not depend on `gui`/`gui.interactive` or `api`.
  - `settings`, `logger`, and `debug` must not depend on `gui`/`gui.interactive`, `api`, `management`, or `analytics`.
  - `core`, `board`, and `autoroute` must not depend on `gui`/`gui.interactive`.
  - `cli` and `startup` must not depend on `gui`/`gui.interactive` or `api`.
  - `api`, `management`, and `analytics` must not depend on `GuiBoardManager` or `InteractiveState`, nor on `gui`/`gui.rendering` types.
- **Strict boundaries (continued):**
  - `gui.interactive` concrete state classes must only be used from within the GUI layer.
  - `gui.workspace` owns the opaque editor-state handles, events, commands, manager, settings, messages,
    and action threads; it must not depend on `gui.interactive`.
  - `board` and `autoroute` must not depend on `gui.rendering`; rendering is GUI-owned.
  - Pipeline/support packages (`board`, `rules`, `autoroute`, `drc`, `geometry`, `datastructures`,
    `settings`, `logger`, `debug`, `util`, `io`, `core`, `analytics`, `cli`, `startup`) must not depend on Swing or on
    any AWT / `java.desktop` types (`java.awt..`).
  - `io.specctra.parser` internals must not be used outside `io..` (the `io.kicad` importer is an allowed consumer).
  - `gui.workspace`, `gui.interactive`, and `gui.rendering` must stay cycle-free (slices rule).
  - Background workspace workers (`InteractiveActionThread`, `GuiRoutingJobWorker`) must reach
    presentation only through workspace ports, never Swing or window owners.

The only intentional GUI boundary exception is the documented D26 `gui.workspace` →
`gui.rendering` dependency used by `GuiBoardManager` for its graphics context state. These
boundaries are strict ArchUnit rules; no frozen violation store is required.

## Accepted architectural debt

- `board.actions.ItemInfoPrinter` remains a presentation-shaped writer API; converting it to DTOs is
  outside this initiative.
- Incomplete-connection computation remains under `drc`; the package name is broader than
  clearance checking by design.
- `gui.workspace` may depend on `gui.rendering` for the `GuiBoardManager` graphics context (D26);
  moving that state fully into views is outside this initiative.
- `gui.board`, `gui.windows.*`, `gui.menus`, and `gui.controls` retain bidirectional `BoardFrame`
  owner references after the Phase 8 split; ArchUnit cycle checks apply to
  `gui.workspace` / `gui.interactive` / `gui.rendering` only.

## Package Glossary

### `app.freerouting`

Application bootstrap and top-level wiring. Start here when you need the entry point for the program, [Freerouting.java](../src/main/java/app/freerouting/Freerouting.java).

### `app.freerouting.io.specctra`

Import and export for board files. The public DSN and SES entry points are in this package, and parser internals live in `io.specctra.parser`.

`DsnReadOptions` carries immutable allocation decisions into `DsnReader`; the parser does not
inspect application settings or GUI state. Placements are allocated canonically in exact
reference-name order by default across all imports (headless jobs, composite/API inputs, GUI
sessions, and standalone reader overloads). Legacy file-order allocation remains accessible via
explicit `DsnReadOptions.INPUT_ORDER`. Any configured `router.autorouter.item_order_seed` is
applied after item identities exist as an explicit shuffle.

### `app.freerouting.board`

The live board model is split into cohesive subpackages. There are no remaining Java sources in the
`board` root package.

- `board.model.items` — pins, vias, traces, conduction areas, keepouts, and connectivity.
- `board.model.structure` — layers, outline, components, units, and fixed-state.
- `board.trace` — polyline-trace geometry, normalization, and search-tree adaptation.
- `board.facade` — `BasicBoard`, `RoutingBoard`, and repository/snapshot/search/undo façades.
- `board.state` — observers, communication, changed-area, coordinate transform, and comparison.
- `board.actions` — forced routing, item inspection/selection, drill-item moves, and ID generation.

Start with [BasicBoard.java](../src/main/java/app/freerouting/board/facade/BasicBoard.java) and
[RoutingBoard.java](../src/main/java/app/freerouting/board/facade/RoutingBoard.java).

### `app.freerouting.board.searchtree`

Board search-tree implementations and their manager/trace-entry support. These trees index board
items for clearance and overlap queries and remain headless.

### `app.freerouting.board.optimize`

Board trace-pull-tight, shove, and via-optimization implementations. The package contains
algorithmic board mutation helpers and has no GUI dependency.

### `app.freerouting.autoroute.pipeline`

Routing orchestration and stage implementations: optional RF layout suggestion, optional RF neural placement, fanout, batch autorouting, coupled differential-pair routing (`CoupledDiffPairRouter`), optimization, optional RF neural routing, via demotion, post-route length tuning, pipeline
lifecycle, and per-pass autorouter workers.

### `app.freerouting.autoroute.maze`

Maze-search control, engine, distance/list elements, and maze trace-shoving support.

### `app.freerouting.autoroute.expansion`

Expansion rooms, doors, and angle-specific room-neighbour calculations used by maze routing.

### `app.freerouting.autoroute.drill`

Drill-page indexing and expansion-drill support used during maze expansion.

### `app.freerouting.autoroute.path`

Found-connection reconstruction and insertion, including path connection value objects.

### `app.freerouting.autoroute.decoupling`

Read-only, deterministic identification of IC supply decoupling capacitors on a `RoutingBoard`.
Computes confidence scores, explainable bitmask reason codes, and candidate IC supply owners
without modifying board items, routing traces, or locking copper.

### `app.freerouting.autoroute.plane`

High-performance topological plane connectivity analysis and fracture detection.

- `FastPlaneConnectivityGrid` — Flat `long[]` bitset ($<32\text{ KB}$ RAM) with adaptive cell resolution. Replaces slow $O(N \cdot V^2)$ 2D polygon clipping (`Area.subtract`) with sub-millisecond dilated span rasterization and queue-based flood fill. Evaluates plane reachability on signal layers (`--router.plane_as_obstacle=false`), detects severed topological islands caused by foreign trace cuts, and enables `BatchAutorouter` to route DRC-clean physical bridge traces connecting disconnected plane pins across all CAD formats (Altium, EAGLE, KiCad).

### `app.freerouting.autoroute.fanout`

Deterministic CPU multi-layer BGA footprint analysis and escape fanout preprocessing.

- `BgaFootprintDetector` — Deterministic classification of dense Ball Grid Array packages ($\ge \text{bga\_escape\_min\_pins}$, pitch $\le 1.27\text{ mm}$), Chebyshev concentric ring peeling, sector decomposition, plane-drop identification, and multi-layer stackup distribution.
- `BgaEscapeSolver` — Deterministic ring-staged CPU wavefront solver that assigns surface-layer escapes and 4-quadrant interstitial dogbone via proposals using a pitch-harmonic quantized cell grid.
- `BgaEscapeCommitter` — Authoritative continuous host DRC verification (`RoutingBoard.checkTraceSegment`, `HoleSpacing.clear`, search-tree clearances), 4-corner interstitial fallback, continuous `okLength` truncation, and transactional board insertion with `USER_FIXED` tail-removal protection.

### `app.freerouting.autoroute.tuning`

Deterministic post-route serpentine meander length equalization and differential-pair skew compensation (`RoutingStage.LENGTH_TUNING`, gated by `--router.length_tuning=true`):

- `DifferentialPairSkewTuner`, `PostRouteLengthTuner`, & `MatchedGroupTuner` — Runs after optimization, exit-stub release, and dangling-copper cleanup. Evaluates net effective electrical lengths (`Net.getEffectiveLengthBoardUnits()`, `Net.getLogicalEffectiveLengthNm()`) and time-domain propagation delays (`Net.getEffectiveDelayPs()`, `Net.getLogicalEffectiveDelayPs()`, including Via Z propagation) against `NetLengthConstraint`, `DifferentialPair` skew limits, and `MatchedLengthGroup` skew/phase targets, enforces `meander_self_spacing_factor` (`3W` default) plus same-net clearance floors, validates replacements read-only via `BasicBoard.checkPolylineTraceIgnoring` before mutating the board, and promotes newly tuned traces to `FixedState.SHOVE_FIXED` (protecting meanders from optimizer passes while keeping `.ses` exports unfixed).
- `CoupledDiffPairRouter` (`app.freerouting.autoroute.pipeline`) — Routes coupled differential pairs concurrently as parallel twin rails (`--router.coupled_diff_pair_routing`) with symmetric layer transitions and uncoupled-length limits.
- `TraceCorridorScanner` (`app.freerouting.board.trace`) — Extracts non-user-fixed octilinear trace corridors with an O(1) expanded bounding-box pre-filter and pitch-adaptive obstacle probing, sorting candidates deterministically by `(capacity, length, id, segmentIndex)`.
- `StepSlider`, `ViaNudger`, `ViaOptimizer`, & `TraceTightener` (`app.freerouting.board.optimize`) — Skip traces and vias belonging to differential pairs with explicit `coupledSpacing > 0` (`DifferentialPairs.isCoupledNet`) so single-leg optimization and asymmetric via motion never uncouple routed pairs.
- `MeanderGenerator` & `PolylineFillet` (`app.freerouting.geometry.planar`) — Synthesizes 45-degree chamfered or any-angle filleted accordion patterns using closed-loop 6-step binary amplitude search and exact integer axial/diagonal setbacks.

### `app.freerouting.autoroute`

Remaining autoroute support types and routing diagnostics. The implementation families are kept in
the dedicated subpackages above; `app.freerouting.autoroute.events` remains the event boundary.

### `app.freerouting.rules`

The rule model that defines nets, clearance classes, via rules, layer constraints, trace length bounds, and meander pattern tuning constraints.

- `NetLengthConstraint` — Immutable record representing minimum and maximum trace length bounds (`minLength`, `maxLength`), target length calculation (midpoint or single bound), boundary checks (`isSatisfied(traceLength)`), and canonical nanometer conversions via `PhysicalLengthUnits` (`fromNanometers`, `minLengthNm`, `maxLengthNm`, `targetLengthNm`).
- Trace length bounds are supported at both the `NetClass` level and as explicit overrides at the `Net` level (parsed from Specctra DSN `(circuit (length ...))` / `(length_limit ...)` or `(rule ...)` scopes, supporting `actual` and `ratio` types). When unconstrained at the net level, a net transparently falls back to its net class constraint.
- `NetMeanderConstraint` — Immutable record representing trace length tuning meander (accordion) constraints: excursion bounds (`minAmplitude`, `maxAmplitude`), segment spacing (`spacing`), corner geometry (`CornerStyle`: `FILLET` or `CHAMFER`), corner radius percentage (`radiusPercentage`), baseline side restriction (`singleSided`), and `fromNanometers` / `*Nm` conversions.
- Meander pattern constraints are resolved across a 4-tier fallback hierarchy: explicit `Net` override → `NetClass` constraint → `BoardRules` default preset → `RouterSettings` / `DefaultSettings`.
- Specctra DSN grammar support includes standard Specctra descriptors (`length_amplitude`, `length_gap`, `length_limit`, `match_net_length`, `effective_via_length`, `(pair (nets ...))` with `?` wildcards), extension descriptors (`corner_style`, `radius`, `single_sided`, `max_skew`, `max_uncoupled_length`), and grouped scopes (`meander_pattern`), supporting both reading and lossless round-trip serialization.
- `DifferentialPair` — Immutable record representing a differential signal pair linking two complementary nets (`positiveNet`, `negativeNet`) with a common logical base name (`baseName`), target coupled spacing (`coupledSpacing`), maximum allowable intra-pair skew (`maxSkew`), and maximum uncoupled length (`maxUncoupledLength`), with nanometer conversions.
- `DifferentialPairs` — Thread-safe collection and bidirectional index for differential signal pairs on a board, facilitating $O(1)$ lookups by base name (case-insensitive) or by net reference/number, plus user-exclusion tracking so removed pairs are not re-detected automatically.
- `MatchedLengthGroup` / `MatchedLengthGroups` — Canonical nanometer- and picosecond-based matched-length/phase group model (`toleranceNm`, `targetDelayPs`, `tolerancePs`, `phaseFrequencyHz`) and thread-safe registry populated from Specctra `(match_net_length ...)` class rules and KiCad `.kicad_dru` `(constraint skew ...)` rules.
- `TuningProfile` / `TuningProfiles` / `TrackPropagation` / `ViaDelayOverride` — Time-domain (`ps/cm`) and target-impedance tuning profiles parsed from Specctra DSN `(tuning_profile ...)` via `TuningProfileParser` (`io.specctra.parser`), bridging physical length and propagation delay (`Net.getEffectiveDelayPs()`, `Net.getLogicalEffectiveDelayPs()`).
- `ImpedanceSolver` / `StackupProfile` / `BoardPhysicalStackup` / `TuningRuleAdvisor` — Headless microstrip and edge-coupled differential-pair impedance solver (`Z0` / `Zdiff`). `BoardPhysicalStackup` holds format-independent copper and dielectric sheets, builds a per-layer microstrip profile from real height, permittivity, loss tangent and copper thickness, and reports inner stripline layers as unsupported. Presets (`TWO_LAYER_FR4`, `FOUR_LAYER_FR4`, `SIX_LAYER_HIGH_SPEED`) remain the fallback. Precedence is an explicit `--router.stackup_profile`, then board stackup, then the presets. `io.kicad.KiCadBoardStackup` parses every dielectric `addsublayer` and converts into `BoardPhysicalStackup`; `rules` does not depend on `io.kicad`. `BoardPhysicalStackup` is serialized with the board rules so a deep copy and undo keep the stackup.
- `RfNetSpec` / `RfNameParser` / `RfLineCalculator` / `Ipc2221Spacing` / `RfCurrentEstimator` / `RfBoardSetup` / `RfVoltageClearance` / `RfNetResult` — RF quantities parsed from an `RF_` net-class name or from the last segment of a net label. `RfNetSpec` stores nullable frequency, impedance, current, power, SWR and peak voltage without recording the source. Class values live on `NetClass`, label values on `Net`, and `Net.getEffectiveRfSpec()` prefers the label for each quantity. `RfLineCalculator` turns power, impedance and SWR into the worst-case current and peak voltage. An entered current or voltage wins. `BoardSettingsApplier` parses these names on the shared DSN, KiCad JSON, API and GUI load path, after KiCad design rules and the physical stackup are applied, and again after differential-pair detection. When `router.rf.derive_widths_from_stackup` is true, supported microstrip layers get a calculated width. Inner layers without a formula are left unused while another supported signal layer remains. Registered differential pairs stay with the pair logic. A derived internal class `fr_rf_<net>` is used when the net values differ from the class, when a registered pair shares the class, or when voltage clearance is applied; DSN, SES and KiCad export keep the original class name. `RfCurrentEstimator` is an IPC-2221 estimate with a conservative skin-effect thickness. It uses the resulting current, warns when the impedance width is too narrow, and does not widen the trace. `CoplanarWaveguideSolver` is the conductor-backed coplanar impedance formula, with the complete elliptic integral evaluated by the arithmetic-geometric mean. `RfGroundBesideTrace` uses it for the RF width when `router.rf.ground_beside_trace` is `auto` and the signal-layer zone belongs to the reference-plane net. `RfSurrogateModel` evaluates a versioned JSON forest in `rules` with `double` and `StrictMath`. `v22_comp_fixed` keeps the previous 47 features. `v23_measured` uses 57 measured inputs. `RfChainMeasurement` and `RfBoardGeometry` measure those inputs in `rules`. `KiCadRfGeometryReader` in `io.kicad` reads KiCad copper for the measurement tests. `RfSurrogateModelLoader` in `core` reads the file named by `router.rf.surrogate_model`. `rules` does not read the file. With no file, routing is unchanged. The score is reported on `rf_nets` and does not change the route. `router.rf.enabled` defaults to `true` and preserves the current RF behavior. When it is `false`, `BoardSettingsApplier` skips RF setup and the neural RF steps do not run. When `router.rf.layout_suggestion` is true, `RfLayoutPlacement` places unlocked components before fanout. `RfPlacementNetworks` first loads every network that is switched on (`RfLayoutModel`, `RfGraphPlacementModel` through `RfGraphPlacementModelLoader`, and the RF surrogate model). A network that cannot be used stops the job, and the daemon reports it as `PLACEMENT_NETWORK_FAILED`. `RfPartKind` recognises parts by footprint, value and pin data, and `RfPlacementNets` recognises ground, supply and RF nets. `RfPagePlacement` then keeps parts of the same schematic page together and, when `router.rf.layout_place_in_cans` is on, places those parts inside the page RF can. `RfCircuitPlacement` puts each other part at the centre of the parts it is connected to and adds the cost terms. `RfPlacementSearch` then improves several starting layouts by seeded annealing with a fixed step budget from `PlacementEffort`. `RfPlacementProbe` routes a bounded set of connections on a board copy through `BatchAutorouter.probeConnection` to compare layouts and to learn crowding. `RfPlacementStats` collects the counts and the score curve, which are logged as `Placement progress:` and `Placement table` lines. The plugin Web UI reads those progress lines from the log stream. Locked components stay where they are. The pose is legalized so the whole part stays inside the Edge.Cuts board outline with the copper-to-edge clearance, and courtyards do not overlap. `RfPlacementModel` holds an in-memory copy of courtyards, pads and nets, so trials never touch the board and the result is written back once. `RfPlacementRoom` adds pairwise pad clearance, routing room, reserved plane via places and a crowding cost to that model, scaled by `router.rf.layout_spacing`. `RfCanPacking` is the bounded fallback search for can places and explains which locked parts block a can. `RfCircuitPlacement.reportChains` logs RF chains that are out of signal order. A moved part snaps to an absolute multiple of `router.rf.layout_rotation_step`. `router.rf.layout_suggestion` defaults to false. If no layout model is loaded, page and connection placement still run. `router.rf.omit_rf_cans` leaves RF shield cans unmoved. The KiCad plugin **Place Only** button runs placement with fanout, routing, optimization and decoupling routing turned off. The KiCad plugin **Basic Settings** tab exposes **RF Layout Suggestion**, **Omit RF Cans**, **Keep Parts From The Same Page Together**, **Place Parts Inside The Page RF Can**, **Rotation Step**, **Routing Room**, and **RF Can Assignments**. CLI: `--router.rf.layout_suggestion=true`, `--router.rf.layout_model=/path/to/v22_layout`, `--router.rf.layout_page_together=true`, `--router.rf.layout_place_in_cans=false`, and `--router.rf.omit_rf_cans=true`. The model files stay outside the repository. `RfNeuralPlacement` runs before fanout when `router.rf.neural_placement` is true and RF features are on. `RfNeuralRouting` runs after optimization and before via demotion when `router.rf.neural_routing` is true. Both keep a candidate only after a snapshot comparison, the basic RF rules in `RfNeuralRfRules`, and a bidirectional gain that survives the fixed length and distance perturbations in `RfNeuralAcceptance`. The neural step is experimental and off by default. Its gains are predictions, and boards outside the training range are less certain. The original chain inputs are captured after optimization so the end-of-job report scores the finished layout against that original, not against itself. When neural placement is on, the report uses the chain inputs from before any move. `KiCadFootprintLocks` reads footprint locks from a `.kicad_pcb`; `rules` does not depend on `io.kicad`. `Ipc2221Spacing` is the pure IPC-2221B spacing table. When `router.rf.apply_voltage_clearance` is true, `RfVoltageClearance` gives an RF net an internal clearance class `fr_rf_v_<net>` only when the required spacing is larger than the clearance the board already has, raises pairwise clearances, and never lowers an existing clearance. When nothing is raised, the clearance matrix and the classes stay as they were. Export maps those internal clearance classes back to the original clearance-class names. Ordinary nets keep their clearances to each other.
- `Net.getEffectiveLengthMm()` / `getEffectiveLengthBoardUnits()` — Computes total net length combining 2D trace lengths with vertical via barrel Z-length from `LayerStructure.viaLengthMm(...)` (falling back to Specctra `effective_via_length`).
- `DifferentialPairDetector` — Automated detector recognizing standard EDA differential pair suffix conventions (`_P`/`_N`, `_DP`/`_DM`, `_D+`/`_D-`, `_+`/`_-`, `_POS`/`_NEG`, `.P`/`.N`, and scoped `D+`/`D-` USB fallback), requiring `_` or `.` delimiters to eliminate false positives on terminal polarities (`LED+`, `MOTOR+`, `SPK+`), excluding power/battery/ground rails (`GND`, `VCC`, `+5V`, `BAT+`, `V+`, etc.), and registering complementary pairs during post-load board processing in `HeadlessBoardManager`.
- Differential pair nets integrate into the meander constraint fallback hierarchy: when unconstrained at the net or net-class level, nets belonging to a registered differential pair automatically inherit the `DIFF_PAIR` meander preset rather than `SINGLE_TRACK`.
- **Active High-Speed Capabilities:** Post-routing net length tuning (`#716`), coupled differential-pair routing (`#1255`), matched-length/phase group tuning (`#1254`), and `ps/cm` tuning profiles (`#1025`) are implemented across `autoroute.tuning`, `CoupledDiffPairRouter`, `rules`, `drc`, `io.specctra.parser`, and `io.kicad`.

### `app.freerouting.drc`

Design-rule checking and violation reporting. Use this package when you need to understand why a routed board is still invalid.

- `DesignRulesChecker` — Computes clearance violations, unconnected nets, zone islands, via-Z-aware net effective-length violations (`NetLengthViolation`), differential-pair intra-pair skew and coupling violations (`DiffPairSkewViolation`, `DiffPairCouplingViolation`), and matched-length/phase group violations (`MatchedGroupViolation`) for `KiCadDrcReport` and `DrcSummaryResponse`.
- `NetRoutingLedger` — Incremental incomplete-connection ledger and net tracker. Dynamically tracks conduction areas and invalidates plane net caches whenever items on their layers are inserted or removed, ensuring real-time DRC accuracy for severed and bridged plane islands.

### Precise component placement

`Component` retains one precise placement; its integer location is derived. Package pin
positions retain their fractional offsets. `geometry.planar.PlacementTransform` composes
pin rotation, package offsets, component rotation, side mirroring and world translation
before quantizing pad geometry. Pins, component outlines and component keepouts use this
shared transform. DSN/SES writers and component copies retain the precise pose. Copy
previews apply a display translation without mutating the source component. Rebinding
a copied item invalidates its derived geometry before clearance checks and insertion.

`board.actions.ComponentItemTransform` validates rotations and reflections of detached
editor selections. It captures their contact graph, transforms copies, and applies a
uniform grid correction to each connected trace/via group when required by its pin
anchors. Conflicting anchors, changed contacts, collapsed traces, new angle violations,
and new clearance violations reject the operation and restore the component poses. It
never widens contact tolerances. The GUI uses `BasicBoard.detachItemForMove` to remove
component items from the board and its search trees without granting ordinary deletion
permission. It retains ownership of the existing move snapshot, final insertion, observer
notifications and ratsnest updates. Standalone low-level item
mutators still require callers to manage board search trees and connectivity.

### `app.freerouting.geometry.planar`

Planar geometry primitives and helper classes used throughout routing and board operations.

### `app.freerouting.gui`

The Swing user interface is split into cohesive subpackages. There are no remaining Java sources in
the `gui` root package.

- `gui.windows.board` — board/information windows (`WindowAbout`, `WindowNets`, `WindowVisibility`).
- `gui.windows.routing` — routing, rules, clearance, via, and autoroute windows.
- `gui.menus` — board menus and popup menus (`BoardMenuBar`, `BoardMenuFile`, `PopupMenuMain`).
- `gui.board` — board shell and frame classes (`BoardFrame`, `BoardPanel`, `GuiManager`, toolbars).
- `gui.controls` — reusable controls (`ColorManager`, combo boxes, progress controls).
- `gui.support` — GUI defaults, text, and progress support (`GuiDefaultsFile`, `GuiTextManager`).
- `gui.a11y` — accessibility helpers and stable component locators (`A11y`, `GuiLocators`) used by views and the component-only test harness.

Accessibility coverage uses the frame-free component seams in `BoardMenuBar`, `BoardToolbar`, and
`WindowVisibility`; these keep menu, toolbar, and settings workflows testable under forced
headless mode without creating top-level windows.

### `app.freerouting.gui.interactive`

Concrete GUI editor states and their controller implementation. States implement the workspace-owned
opaque handle/command contracts; views register the controller and bootstrap the initial route-menu
state.

### `app.freerouting.gui.workspace`

The GUI board workspace boundary. The root package is a compatibility façade with `GuiBoardManager`,
`WorkspaceContract`, and `WorkspaceSettings`. Collaborators live in `gui.workspace.controllers`,
`gui.workspace.session`, `gui.workspace.ports`, and `gui.workspace.progress` (`ScreenMessages`,
`GuiRoutingJobWorker`, ratsnest, and route-progress façades). This package owns no
concrete editor state and has no dependency on `gui.interactive`; GUI views perform initial-state
registration.

### `app.freerouting.api`

HTTP API controllers, filters, and server-facing request handling. The concrete REST endpoints live in `api.v1`, MCP server infrastructure lives in `api.mcp`, supporting DTOs are in `api.dto`, authentication in `api.security`, and developer-only mocks in `api.dev`.

### `app.freerouting.analytics`

Telemetry and metrics dispatch (`FRTelemetry`, `BigQueryClient`, `FreeroutingAnalyticsClient`, and event DTOs).

### `app.freerouting.io`

Board and design file input/output serialization, parsing, and multi-format generation. Specific formats include Specctra (`io.specctra`, including `TuningProfileParser` in `io.specctra.parser`), KiCad JSON, KiCad custom design rules and project settings (`io.kicad`; `KiCadJsonReader` keeps an ordered Edge.Cuts contour as the board outline and inserts milled cutout holes as keepouts; `KiCadJsonWriter` writes millimetre coordinates with micrometre precision so KiCad write-back does not treat a locked footprint as moved; `KiCadDesignRulesTranslator` and `KiCadHighSpeedRulesTranslator` apply `.kicad_dru` clearance, creepage, diff-pair, skew, and length rules to a board loaded from DSN, `KiCadProject` reads the minimum track and connection widths, the copper to edge clearance and the hole clearance of a `.kicad_pro`, `KiCadLayerNames` maps the fixed copper names of a `.kicad_pcb` and of `.kicad_dru` layer conditions to the user names of the layer table, which is what the Specctra design uses; `KiCadBoardZones` the clearance, the minimum width, the corner smoothing and the pad connection (solid, thermal relief, none) of the zones and pads of a `.kicad_pcb`, and the `trace_min` of a KiCad 5 board; `KiCadCourtyards` the courtyards of its footprints, against which `KiCadCourtyardContacts` tests the fixed copper of the design; `KiCadFootprintLocks` the footprint lock state from a `.kicad_pcb` or from complete KiCad JSON, because KiCad 10 does not write footprint locks into the Specctra design; `KiCadFootprintPages` the schematic page instance of each footprint from the live plugin JSON or from `path`, `sheetname` and `sheetfile` in the `.kicad_pcb`; `KiCadSchematicCompare` a read-only comparison of schematic symbols and board footprints; `KiCadRfGeometryReader` the pad, track, via, zone and stackup geometry used to check the RF chain measurement), and multi-output synthesis (`MultiOutputGenerator`). Courtyard-scoped `track_width` and clearance rules are translated by `KiCadCourtyardAreas` into `rules.AreaTraceRules`, which `autoroute.maze.AreaRouting` and `autoroute.path.AreaTraceInserter` apply.

### `app.freerouting.management`

Headless board management (using `BoardManager` and `HeadlessBoardManager`), composite board input assembly (`CompositeBoardInput`), board loading (`BoardLoader`), job scheduling (`management.jobs`), and session lifecycle management (`management.sessions`).

### `app.freerouting.core`

Shared application data such as routing jobs, sessions, job/board-file events (`core.events`),
scoring (`core.scoring`), CLI result manifests (`core.results`), board library definitions (`core.library`), and `JobBuildIdentity` (plugin commit, JAR commit and JAR path logged at job start).

### `app.freerouting.core.facade`

Single-entry, in-memory headless routing facade (`FreeroutingHeadlessEngine`, `HeadlessRoutingRequest`, `HeadlessRoutingResult`, `CancellationToken`, `HeadlessRoutingProgressListener`).
Acts as the primary driving port of the routing engine, executing board parsing, settings resolution, pipeline execution, DRC, and SES serialization synchronously on the caller thread without requiring disk I/O, daemon schedulers, GUI managers, or cloud telemetry. Designed for embedding in WebAssembly (TeaVM, CheerpJ), Web Workers, CLI pipelines, microservices, and in-memory unit tests.

### `app.freerouting.settings`

Application configuration, defaults, and the priority-based `SettingsMerger`. Stage knobs live under `router.fanout`, `router.autorouter`, and `router.optimizer`; `max_threads` stays on the parent `router` object.

### `app.freerouting.datastructures`

Reusable support structures that are shared across feature areas.

### `app.freerouting.logger`

Logging helpers and the `FRLogger` entry point.

### `app.freerouting.debug`

Diagnostics and debugging utilities.

### `app.freerouting.gui.rendering`

GUI-owned board rendering: layer/virtual-layer ordering, viewport culling, draw-priority traversal,
component fabrication labels, dispatch to board-item paint strategies, and adaptation of opt-in
headless autorouter diagnostic snapshots. `BoardRenderer` and `AutorouteDiagnosticRenderer` are the
GUI rendering entry points; `BasicBoard` and `autoroute` remain headless and do not own GUI painting.

### Notable Nested Packages

Several implementation areas live one level below the top-level package grouping above:

- `app.freerouting.geometry.planar` contains the actual planar primitives and helper classes; start with [Point.java](../src/main/java/app/freerouting/geometry/planar/Point.java) and [Shape.java](../src/main/java/app/freerouting/geometry/planar/Shape.java).
- `app.freerouting.io.specctra` contains DSN and SES import/export; parser internals live in `parser/`. Start with [DsnReader.java](../src/main/java/app/freerouting/io/specctra/DsnReader.java), [DsnWriter.java](../src/main/java/app/freerouting/io/specctra/DsnWriter.java), [SesReader.java](../src/main/java/app/freerouting/io/specctra/SesReader.java), and [SesWriter.java](../src/main/java/app/freerouting/io/specctra/SesWriter.java).
- `app.freerouting.analytics` contains telemetry and metrics dispatch; start with [FRTelemetry.java](../src/main/java/app/freerouting/analytics/FRTelemetry.java).
- `app.freerouting.util.gson` contains Gson adapters and JSON provider helpers; start with [GsonProvider.java](../src/main/java/app/freerouting/util/gson/GsonProvider.java).
- `app.freerouting.core.scoring` contains board statistics and scoring helpers; start with [BoardStatistics.java](../src/main/java/app/freerouting/core/scoring/BoardStatistics.java).
- `app.freerouting.core.results` contains the headless CLI routing result manifest; start with [RoutingResultManifest.java](../src/main/java/app/freerouting/core/results/RoutingResultManifest.java).
- `app.freerouting.api.v1`, `app.freerouting.api.dto`, `app.freerouting.api.security`, and `app.freerouting.api.dev` contain the public controllers, payloads, authentication, and mocked endpoints; start with [JobControllerV1.java](../src/main/java/app/freerouting/api/v1/JobControllerV1.java), [BoardFilePayload.java](../src/main/java/app/freerouting/api/dto/BoardFilePayload.java), and [ApiKeyValidationService.java](../src/main/java/app/freerouting/api/security/ApiKeyValidationService.java).
- `app.freerouting.autoroute.events` contains routing event callbacks; start with [BoardUpdatedEvent.java](../src/main/java/app/freerouting/autoroute/events/BoardUpdatedEvent.java).
- `app.freerouting.autoroute.pipeline` contains the shared routing sequencer; start with [RoutingPipeline.java](../src/main/java/app/freerouting/autoroute/pipeline/RoutingPipeline.java).
- `app.freerouting.autoroute.fanout` contains deterministic BGA footprint classification, wavefront escape solving, and DRC-checked escape committing; start with [BgaFootprintDetector.java](../src/main/java/app/freerouting/autoroute/fanout/BgaFootprintDetector.java).
- `app.freerouting.board.searchtree` contains board spatial indexes; start with [SearchTreeManager.java](../src/main/java/app/freerouting/board/searchtree/SearchTreeManager.java).
- `app.freerouting.board.facade` keeps board services behind the stable `BasicBoard` and `RoutingBoard`
  façades: item storage/connectivity/snapshots, routing operations/search, and routing undo/redo.
- `app.freerouting.gui.windows.board` and `app.freerouting.gui.windows.routing` contain the Swing
  information and routing-parameter windows; start with [WindowVisibility.java](../src/main/java/app/freerouting/gui/windows/board/WindowVisibility.java) and [WindowAutorouteParameter.java](../src/main/java/app/freerouting/gui/windows/routing/WindowAutorouteParameter.java).
- `app.freerouting.gui.board` contains the board shell; start with [BoardFrame.java](../src/main/java/app/freerouting/gui/board/BoardFrame.java).

## How The Code Fits Together

### Routing Path

The primary routing packages are `board`, `board.searchtree`, `board.optimize`, `autoroute.pipeline`,
`autoroute.maze`, `autoroute.expansion`, `autoroute.drill`, `autoroute.path`, `rules`, `drc`, and
`geometry.planar`.

- `board` stores the current design.
- `rules` defines what is permitted.
- `autoroute.pipeline` sequences routing stages and `autoroute.maze` chooses the next routing action.
- `drc` validates the result.
- `geometry.planar` provides the shapes and measurements used by all of the above.

When diagnosing routing behavior, start in `autoroute`, then trace the data into the board and rule objects it reads.

### Routing Algorithm

Freerouting routing is easiest to think about in two steps: first connect everything, then improve the result.

#### High-Level Overview

Freerouting has two related routing stages:

| Stage | Purpose | Board impact |
| --- | --- | --- |
| Autorouter | Attempts to make every required connection | Adds missing traces and vias so unfinished nets become complete |
| Optimizer | Improve route quality | Reroutes parts of existing connections to reduce length, vias, and awkward shapes |

In settings, fanout, autorouter, and optimizer options are nested under the same `router` object so they can be reviewed before you run a job. During execution, Freerouting runs optional RF layout suggestion, then optional neural placement, then fanout, then autorouter passes, then optimizer passes, then optional neural routing, then via demotion and length tuning (if each stage is enabled and the run is not interrupted). RF layout suggestion places unlocked components by schematic page and connection, optionally starting from the trained `v22_layout` model, and is off by default. Moved parts snap to absolute multiples of the rotation step (90 degrees by default). The neural step is experimental and off by default. A neural candidate is kept only when the network agrees both ways, the combined gain after the fixed length and distance perturbations stays larger than the known network error, and the basic RF rules still hold. Coordinates are rounded to the SES resolution before scoring. At the end of the job the finished layout is scored against that original layout. If neural placement moved a component, Freerouting routes the original placement again only to measure that original layout, then restores the finished board.

#### Autorouter

The autorouter is the "make it work" stage. It solves missing connections one at a time by finding a legal path through free space, writing that path onto the board, and then cleaning it up.

- Find unfinished connections.

    The batch router scans the board for items that are not yet fully connected and works through them in passes. If a pass does not make useful progress, it stops instead of looping forever.

- Search for a legal path.

    For each unfinished connection, the router checks the net rules and searches for a path that respects clearance, layer limits, and via cost. In plain terms, it looks for a route that is both possible and allowed as specified by the user in their EDA software.

- Turn the path into board geometry.

    When the search succeeds, the path is converted into real traces and vias on the board. This step decides where the route changes layer and how it connects to existing items.

- Clean up the new route.

    The new geometry is inserted into the board, temporary artifacts are removed, and the route is tightened so it fits better into nearby routing.

The autorouter may also temporarily rip up nearby conflicting traces or vias if needed to find a legal route. Its job is to turn an incomplete design into one that is electrically connected.

- Remember who moved whom.

    Two nets that want the same space can otherwise take it from each other pass after pass: net A rips net B to route, B rips A back on its next attempt, A rips B again, or a board restore replays the same rip-up, and the board never gets both. `RipupMemory` (in `autoroute.pipeline`) records every rip-up of the stage: which net was being routed and which nets it removed. Recording changes nothing; the memory only steps in when the same rip-up (A removes B) happens again in a later pass. B is then kept away from A: its maze search may not rip A (`AutorouteControl.netsNotToRip`, checked in `MazeRipupResolver.checkRipup`), and B is routed after A in the pass. B has to find another way, for example a via to the other layer.

    The restriction is bounded. When B fails twice while kept away, the relation flips: A's traces and vias across B's open connections are removed and A is kept away from B, so B routes first and A looks for the other way. When the flipped relation fails twice as well, the pair is released and never restricted again. The memory is kept across board restores within a stage and is keyed by net number, so routing stays deterministic. A board that routes without such a repeat is routed exactly as before. The events are logged at debug level (`Pass #n: net 'B' ...`).

#### Preserved Traces and Centerline Junction Connectivity

Preserved traces (`USER_FIXED` and `SYSTEM_FIXED`, such as KiCad footprint tracks or SPECCTRA DSN `route`/`fix` wires) must retain their exact geometry without mutation or splitting throughout routing, normalization, and export:

- **Centerline Contact Model:** Rather than splitting preserved geometry into separate sub-traces (which would mutate user geometry and emit fragmented wires upon export), Freerouting recognizes electrical junctions where branch trace endpoints or drill items lie along the centerline or internal bends of an existing trace via `Trace.contains(Point)`.
- **Exact Finite Membership:** Integer points and finite rational line intersections are supported at trace endpoints, internal bends, and segment interiors. Membership requires exact collinearity and closed finite bounds, without coordinate rounding or a distance tolerance. Contact queries retain net/layer filtering, and multiple distinct shared points remain ambiguous to `normalContactPoint()`.
- **Bidirectional Contact Symmetry:** `Trace.getNormalContacts()`, `Trace.getNormalContacts(Point, boolean)`, `Trace.normalContactPoint()`, and `DrillItem.getNormalContacts()` inspect overlapping items to ensure symmetric reachability for connected set traversal (`getConnectedSetRecu`).
- **Tail Cleanup Safety:** `isTail()` retains its diagnostic meaning: an outer endpoint dangles, including on traces with unsplit interior junctions. Cleanup separately protects whole traces containing interior trace/drill contacts. Endpoint-tail lookup and whole-connection collection preserve those junctions; normalization can split them before trimming the dangling portions. Ordinary endpoint-only stubs remain removable, and DRC still reports dangling endpoints.
- **Exact Rational Splitting:** Rational split points use integer-defined nonparallel caps with exact intersection checks. Existing endpoint caps are reused; interior points try bounded nearby lattice anchors without moving the point. If no supported cap is found, splitting safely returns no change before mutation. The bounded search is not a complete solver for all representable rational points.
- **Supporting-Line Invariant:** `Line` operations retain bounded integer defining points. Point-based constructors convert representable rational input to an exact integer lattice line, preserving direction, and reject unsupported lines before creating invalid geometry. Polyline endpoint caps may be nonperpendicular when required to retain an exact rational endpoint. Projection connectors decline geometry that cannot satisfy this representation.
- **Rational Queries and Integer Placement:** Rational projections retain their denominator and exact orientation; surrounding bounds round outward using integer arithmetic. Drill centres and primitive circle/box/octagon translations require integer board positions. Integral rational representations are canonicalized exactly; fractional drill moves are rejected before undo/search-tree mutation. This is a placement boundary, not a rounding policy for routing intersections.
- **Normalization Stability:** Traces meeting preserved copper do not oscillate between split and combine passes in `BasicBoard.normalizeTraces()`, preventing infinite ping-pong loops.
- **Export Fidelity:** Preserved traces are written to Specctra SES files (`SesWriter`) with their original unbroken coordinate spans, preserving 1:1 parity with KiCad and other EDA tools.

`FoundConnectionInserter` completes both endpoint attachments before stub cleanup and
normalization, checks each attachment result using that endpoint's layer width, and
requires same-net normal-contact reachability between the terminal components before
reporting success. Mutable terminal traces can be replaced by splitting or combining;
captured component witnesses and exact-point lookup resolve the surviving board items.
Both fixed and mutable terminals capture their original components, including mutable
branches. A single live graph traversal must reach every surviving witness from both
components, rather than accepting one member from each or seeding disconnected members.
This verifies surviving-item reachability; replacement of an entirely removed component
uses its exact anchor, rather than asserting preservation of every old geometric span.
A fanout without a destination item must reach its newly inserted via. Failed insertion
returns failure while leaving successfully inserted copper to the existing retry and
cleanup flow.

#### Optimizer

The optimizer is the "make it better" stage. It runs after routing is already complete and tries to improve the quality of existing routes without changing what connects to what.

- Choose an existing route.

    The optimizer picks a trace or route segment that looks improvable.

- Remove and reroute locally.

    It temporarily rips up the selected area and reroutes it using optimizer-specific rules and scoring. This can use different priorities, preferred directions, or multiple candidate attempts.

- Measure the result.

    The new route is compared with the old one using metrics such as trace length and via count. In multi-threaded mode, several candidates may be tried and the best one wins.

- Keep the improvement or undo it.

    If the new version is better, it stays on the board. If not, the optimizer restores the previous state so the design does not get worse.

The optimizer changes the board more conservatively than the autorouter. Its job is to shorten routes, reduce vias, and polish the final layout.

#### Board scores (router vs optimizer)

Autorouter and optimizer **do not share a score**. Maze-search costs (`via_costs`, preferred-direction trace costs, rip-up costs) stay on `RoutingCostSettings` and are independent of these board scores. Both V2 scores are on a 0–1000 scale (higher is better). `getNormalizedScore()` is a deprecated alias of the **router** score.

The equations, default weights, and a technical-plus-plain-language glossary for every symbol are in **[docs/scoring.md](scoring.md)**. Settings keys live in [docs/settings.md](settings.md).

| Score | Used by | V2 default | What it measures |
| --- | --- | --- | --- |
| Router | `BatchAutorouter`, `BoardHistory`, API `normalized_score` | `V2_CONTINUOUS` | Incomplete connections (first half cheaper than the last half) plus DRC count and stacked violation depth |
| Optimizer | `BatchOptimizer` candidate keep/undo, API `optimizer_score` | `V2_LOWER_BOUND` | Excess wire length, vias, and bends versus placement-derived lower bounds. Completeness and DRC count are gates, not score terms |

Router V2:

$$\mathrm{score}_{\mathrm{router}} = \max\bigl(0,\ 1000 - W_1 o_1 - W_2 o_2 - W_C N_{\mathrm{viol}}/D - W_D (\sum L_{\mathrm{um}})/(U_{\mathrm{scale}} D)\bigr)$$

Optimizer V2:

$$\mathrm{score}_{\mathrm{opt}} = \max\bigl(0,\ 1000 - \Delta L - \Delta V - \Delta B\bigr)$$

The optimizer stops a pass series when relative score gain falls below
`optimizer.improvement_threshold` (default 0.01 of the incumbent optimizer score), not when
the score is merely close to 1000.

Difficulty \(D = \max(1,\ P \times N_L)\) (pins × signal layers) scales DRC, via, and bend penalties. Unrouted fraction and length excess do **not** divide by \(D\).

### GUI and Interaction Path

The interactive editor is split between GUI window/shell packages, `gui.workspace`, and `gui.interactive`.

- `gui.windows.*`, `gui.menus`, `gui.board`, `gui.controls`, and `gui.support` contain the visible application components.
- `gui.workspace` contains the opaque workspace facade and board-workspace services.
- `gui.interactive` contains the concrete state machine and its inverted controller.
- Views construct the controller and bootstrap `RouteMenuState`; workspace code never names a concrete state.

When diagnosing user interaction, rendering, or editor state, begin here.

The GUI rendering path is intentionally one-way: `GuiBoardManager` invokes `gui.rendering.BoardRenderer`,
which reads the headless board model and paints the current view. The opt-in expansion-test view
passes headless `AutorouteDiagnostic` snapshots to `AutorouteDiagnosticRenderer`; normal autorouting
does not collect snapshots. Board traversal and presentation ordering do not belong in `BasicBoard`,
and autoroute does not import AWT or `gui.rendering`.

### API and Headless Path

Server-side operation is handled by `api.v1` and `management`.

- `api` exposes HTTP endpoints and request filters.
- `management` coordinates jobs, sessions, and background services.

When diagnosing headless execution or API behavior, begin here.

### File I/O Path

File parsing and export live in `io.specctra`.

- `io.specctra` is the public import/export layer.
- `io.specctra.parser` contains the lower-level grammar and parsing logic.

When diagnosing a load or export issue, begin here.

SES geometry conversion stays in `io.specctra`, independently of routing algorithms.
`SesTracePath` uses `Point.exactCoordinates()` and exact unit/resolution scaling rather
than converting rational corners through floating point. `SesNumbers` emits ordinary
decimal tokens accepted by KiCad. Noninteger coordinates retain a fixed fractional
scale of at least 24 places and more than twice the reduced denominator's decimal
length. Trailing zeros certify a rounding interval narrow enough to recover the
original as its unique lowest-denominator fraction. Endpoint snapping cannot collapse
a nonzero segment; real point copper retains its width and two coincident endpoints.

`SesReader` enables exact decimal tokens on `SpecctraDsnStreamReader`; the default DSN
scanner keeps its existing integer/double token types. Decimal text and session scaling
remain exact through `SesNumbers` and `SesPathGeometry`. Rational recovery identifies
the lowest-denominator fraction in the external token's half-last-place interval before
applying session scaling, then checks the result against the existing four-ULP binary
serialization envelope. Legacy widths and via centres may recover an integer only
inside that same envelope. This is representation recovery, not a contact-matching
or manufacturing tolerance. Exact integer coordinates beyond the scanner's old 32-bit
raw-token limit are permitted when the scaled board geometry is representable.

Older double-derived sessions do not carry enough digits to guarantee original exact
incidence. For an otherwise unrepresentable two-corner connector with an integer
endpoint, legacy recovery constrains a primitive direction and a single rational
parameter using both original coordinate envelopes together. Every restored endpoint
must remain inside the unchanged four-ULP envelopes and have bounded integer supports;
ambiguous, collapsed or unsupported geometry is refused. No broader electrical
connectivity policy or board-grid change is implied. Files reformatted by another
program need not retain the new writer's precision guarantee.

Apache Commons Numbers Fraction supplies exact fraction arithmetic. The main and
standalone CLI classpaths include it; executable JARs preserve its core/fraction licence
and notice files under distinct `META-INF/licenses/commons-numbers-*` paths. Integer
congruence bases use at most 128 reduction steps to restore supported endpoint caps.

The reader checks actual insertion before counting an imported wire. Legacy
single-vertex paths create real point copper. Invalid paths, out-of-range coordinates,
unrepresentable widths/supports, distinct endpoints that collapse during conversion and
collinear reversals are reported as errors rather than moved or counted as imports.
Monotone collinear simplification is allowed because it preserves the same copper.
Via centres must remain integer board positions. Validate live connectivity, SES
reimport, preserved geometry and comprehensive DRC independently, then check the host
EDA import: KiCad performs its own final nanometre-grid conversion.


### Native CLI and Startup Path

The headless command-line interface and bootstrap orchestration live in `app.freerouting.cli` and `app.freerouting.startup`.

- `app.freerouting.cli` contains `FreeroutingCli`, the native CLI entry point built for GraalVM native image execution without GUI or server dependencies.
- `app.freerouting.cli.daemon` and `app.freerouting.cli.daemon.transport` implement the persistent bidirectional NDJSON daemon (`--cli.daemon=stdio|pipe`) over `stdin`/`stdout` and Win32 overlapped Named Pipes (`java.lang.foreign`), serving `get_schema` (from build-time `RouterSettingsSchemaGenerator`), `fusion_scr` output, async semver `VersionChecker` update checks, streaming `HeadlessRoutingSession` progress, pass-boundary checkpoints, and two-stage cancellation (`soft_cancel` / `hard_cancel`). The ready frame includes `jar_commit` and `jar_path`. Each route request may carry `plugin_commit`. `JobBuildIdentity` logs those values at job start and warns when the plugin and JAR commits differ.
- `app.freerouting.settings.PluginSettings` (`plugin.*` / `FREEROUTING__PLUGIN__*`) holds plugin-host options (`cli_path`, `dev_mode`, `ui_mode`, `check_for_updates`, `live_preview`, `preview_max_hz`).
- The shared plugin Web UI builds Basic and Advanced Settings from `RouterSettingsSchemaGenerator`. RF feature switches, including **RF Features** (`router.rf.enabled`), **Neural RF Placement** (`router.rf.neural_placement`), **RF Layout Suggestion** (`router.rf.layout_suggestion`), **Omit RF Cans** (`router.rf.omit_rf_cans`), **Follow Circuit After Layout** (`router.rf.layout_circuit_follow`), **Keep Parts From The Same Page Together** (`router.rf.layout_page_together`), **Place Parts Inside The Page RF Can** (`router.rf.layout_place_in_cans`), **Rotation Step** (`router.rf.layout_rotation_step`), **Routing Room** (`router.rf.layout_spacing`), **Placement Effort** (`router.rf.layout_effort`), the network locations (`router.rf.layout_model`, `router.rf.layout_graph_model`, `router.rf.surrogate_model`), **Score Placement With RF Network** (`router.rf.layout_rf_scoring`), and **RF Can Assignments** (`router.rf.layout_can_assignments`), are basic-tier `rf` fields. The plugin **Place Only** button starts a job with fanout, routing, optimization and decoupling routing off. If layout placement cannot run, the plugin window shows the reason. The plugin sends the chosen nested `rf` object to the daemon; it does not keep a separate RF settings store.
- `app.freerouting.startup` contains `GlobalSettingsBootstrap`, coordinating decoupled settings initialization, system environment setup, and lazy CPU benchmarking.

## Test Layout

Tests follow the production layout where practical.

- `src/test/java/app/freerouting/fixtures/` contains real-board regression tests that load DSN fixtures from `fixtures/`.
- `src/test/java/app/freerouting/board/` contains focused tests for board helpers and board-item behavior.
- Package-specific test directories such as `src/test/java/app/freerouting/gui/interactive/` contain unit tests for that package.
- Component-only accessibility tests are tagged `@Tag("gui")` and run through `testGui`; the
  path-filtered `.github/workflows/gui-a11y.yml` invokes that task when GUI production, tests,
  resources, or GUI-test configuration changes.

For routing regressions, fixture tests are usually the most informative starting point because they exercise file loading, routing, and scoring together.

## Baseline & Historical Reference

The release baseline for routing quality and benchmark comparisons is **v2.5.0**, declared in `scripts/benchmark/baselines/baseline-manifest.json` and tracked under `scripts/benchmark/binaries/freerouting-2.5.0.jar`.

The historical v1.9 reference implementation is preserved in Git tag `v1.9.0` for optional algorithm archaeology. For comparison work, use `scripts/benchmark/Build-Baseline.ps1` or git worktrees.

## Terminology / Glossary

To maintain clarity and consistency across the codebase, user interfaces, logs, and documentation, the following standardized terms are used:

- **Session:**
  - **User Session (API):** A logical workspace or connection context representing a client's work (e.g. via REST API or MCP server). It spans the lifetime of the client interaction and can contain multiple routing jobs.
  - **Application Launches (GUI):** The number of times the Freerouting desktop application has been started, tracked in the user settings statistics.
  - **Specctra Session File (.ses):** The standard industry-wide output file format containing routed tracks and vias for import back into CAD tools. This term is kept exact to align with external EDA standards.
- **Job:**
  - An asynchronous execution instance of the routing pipeline on a board design using specific settings. A job goes through distinct workflow stages and produces routed output files and logs.
- **Routing Pipeline:**
  - The complete sequence of processing stages that a board design undergoes: Input DSN parsing -> Fanout -> Auto-routing -> Optimization -> Output SES/SCR writing.
- **Routing Stages:**
  - High-level, distinct phases of the Routing Pipeline. The three primary stages are:
    1. **Fanout Stage:** Generates escape vias/traces from dense pads (e.g. BGAs).
    2. **Auto-routing Stage:** The main connection phase using maze routing. We refer to the process as **Auto-routing** and the underlying programmatic engine as the **Autorouter**.
    3. **Optimization Stage:** Refines trace paths to reduce lengths and via counts. This is also referred to as the **Optimizer**. The term "Post-routing" or "Postroute" is deprecated.
- **Pass:**
  - A single iteration loop over all nets or items within a specific routing stage (e.g. an Auto-routing pass, or an Optimization pass).

## Suggested Reading Order

1. [README.md](../README.md) for the product overview.
2. [docs/developer.md](developer.md) for build, test, and release guidance.
3. [docs/settings.md](settings.md) for the settings merge model.
4. [docs/scoring.md](scoring.md) for V2 router and optimizer board-score equations.
5. This document again, using the package glossary above to jump directly to the relevant area.

## Practical Rules Of Thumb

- Routing behavior usually starts in `board`, `autoroute`, `rules`, and `drc`.
- User interaction usually starts in `gui` and `gui.interactive`.
- Server and job execution usually starts in `api` and `management`.
- File parsing and export usually starts in `io`.
- When in doubt, follow the data model first, then the orchestration layer, then the UI.
