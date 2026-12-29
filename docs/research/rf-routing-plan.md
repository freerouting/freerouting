# RF Routing Support Plan (`#1259`, `#1248`–`#1258`)

This document outlines the engineering plan for RF-capable PCB routing in Freerouting, targeting open-hardware X-band phased-array radar boards (2.4 GHz, 5.8 GHz, and 10 GHz ISM, 4-layer FR-4/low-loss hybrids, GCPW feeds, LO/IF distribution, and LNA/PA/phase-shifter exposed-pad packages).

Freerouting remains a **geometric router, not an EM field solver**: it routes deterministically within physical constraints supplied by KiCad / Specctra / settings and exports clean geometry and reports for external EM verification (such as `openEMS`).

---

## 1. Prerequisites (Assumed Merged Before Starting)

This plan assumes the following foundational pillars are already implemented and merged on `master`:

1. **Differential-Pair Routing & Length/Phase Matching (`#1285`, `#1254`, `#1255`, `#1308`):** Coupled differential-pair routing, Stage 5 `LengthTuning` (`PostRouteLengthTuner`, `DifferentialPairSkewTuner`, `MatchedGroupTuner`), and physical/phase-matched net groups.
2. **Analog / Digital Keepout, Creepage & Isolation Rules (`#1286`, `#1249`, `#1250`, `#1256`):** Net-specific isolation spacing, continuous adjacent reference-plane constraints (no routing across plane splits/voids), and reserved grounded coplanar waveguide (GCPW) corridors.
3. **Star-Ground Routing Topology (`#383`, [`docs/research/star-ground-routing-plan.md`](star-ground-routing-plan.md)):** Isolated multi-subnet star routing for analog/RF reference grounds.
4. **Via-In-Pad Plated Over — VIPPO (`#1160`, [`docs/research/vippo-routing-plan.md`](vippo-routing-plan.md)):** Direct pad-centered vias for exposed-pad LNA/PA/phase-shifter ground slugs and fine-pitch RF packages.

With those four pillars in place, the remaining RF-specific work consists of **six focused deliverables** (`#1257`, `#1248`, `#1252`, `#1253`, `#1251`, `#1258`).

---

## 2. Pipeline Placement

Per [`docs/research/routing-pipeline-stages-plan.md`](routing-pipeline-stages-plan.md):

```text
[Load & Stackup/Impedance Rules (#1248)]
  ->  1. Fanout (VIPPO #1160)
  ->  2. Autoroute (Via Limits #1252 + Diff-Pair #1255 + Isolation/Plane/GCPW #1249/#1250/#1256)
  ->  3. Optimize (Mitred & Smooth-Arc Bends #1253)
  ->  4. ViaDemotion
  ->  5. LengthTuning (Phase-Matched Groups #1254)
  ->  6. SignalIntegrity (Ground Via Fencing/Stitching #1251)
  ->  [Post-Route RF Report & openEMS Export Hooks (#1258)]
```

Running mitred/arc bends in **Stage 3 (`Optimize`)** ensures any trace-length reduction from chamfering/curving happens *before* **Stage 5 (`LengthTuning`)**, and running ground via stitching in **Stage 6 (`SignalIntegrity`)** ensures stitching vias are placed only after all traces are in their final positions.

---

## 3. Deliverable Breakdown

### 3.1 Deliverable A: Open-Hardware X-Band RF Regression Fixture (`#1257`)

*Start here so every subsequent RF deliverable has a concrete, deterministic regression board.*

- **Location:** `fixtures/` (lightweight CI fixture bounded via `TestingSettings`) + PCBench corpus entry (`scripts/benchmark/fixtures/`).
- **Board Characteristics:** 4-layer stackup (RF top signal, solid L2 GND reference plane, L3 power/control with a deliberate plane split for `#1249` verification, bottom signal), 50-ohm GCPW feed lines, a 4-channel phase-matched LO distribution tree, an exposed-pad LNA/PA footprint, and a noisy digital control net.
- **Verification:** Dedicated `RoutingFixtureTest` asserting 0 DRC violations, 100% completion, and deterministic SES output.

### 3.2 Deliverable B: Stackup-Derived Per-Layer RF Trace Width (`#1248`)

- **Goal:** Derive per-layer trace widths from board stackup dielectric parameters ($\varepsilon_r$, substrate height $h$, copper thickness $t$, coplanar gap $g$) and target characteristic impedance $Z_0$ (for example $50\ \Omega$ single-ended or $100\ \Omega$ differential), or import KiCad tuning profiles directly.
- **Implementation (`app.freerouting.rules.rf` + `app.freerouting.io.kicad`):**
  - Parse stackup dielectric height and $\varepsilon_r$ from `.kicad_pcb` / `.kicad_pro` (and KiCad tuning profiles when present).
  - Implement closed-form analytical microstrip (Hammerstad-Jensen) and GCPW (Wadell / Ghione-Naldi) impedance-to-width solvers in `ImpedanceWidthCalculator` (pure, deterministic math in `app.freerouting.rules.rf`, zero external dependencies).
  - Populate per-layer trace half-widths on the net class (`NetClass.setTraceHalfWidth(layer, halfWidth)`) before `Autoroute` starts. KiCad always exports a width for every class, so that class width is not a deliberate override. When `router.rf.derive_widths_from_stackup` is true, the width calculated from the stackup and the named impedance wins, and the old and new widths are logged. With the setting off, the class width is left unchanged.
- **Acceptance:** Unit tests comparing calculated microstrip and GCPW widths against standard analytical reference values within $\le 2\%$ tolerance across 4-layer FR-4 and Rogers 4350B stackups.

### 3.3 Deliverable C: Per-Net-Class Via Limits & Forbidden Layer Changes (`#1252`)

- **Goal:** Allow RF net classes to bound via count (`maxViasPerNet`, e.g., `0` or `1`) and restrict allowed routing layers (e.g., top RF layer only) so 10 GHz paths do not suffer unnecessary via discontinuities.
- **Implementation (`app.freerouting.rules` + `app.freerouting.autoroute.maze`):**
  - Extend `NetClass` with `Integer maxVias` (nullable = unlimited) and per-layer routing allow-list (`boolean[] allowedLayers`, reusing/extending existing `activeRoutingLayer` per net class).
  - Enforce forbidden layers during `MazeExpansionEngine` via-transition expansion (`AutorouteControl`) so illegal layer changes are pruned immediately at zero extra search cost.
  - Track via count along each partial maze path in `MazeSearchElement` (or post-path validation with escalating via penalty / hard rejection when `viaCount > maxVias`) while remaining 100% deterministic.
  - Enforce the same `maxVias` and `allowedLayers` limits in `BatchOptimizer` and `DesignRulesChecker` so violations are caught and never introduced during optimization.

### 3.4 Deliverable D: Mitred & Smooth-Arc Bends with SES/KiCad Export (`#1253`)

- **Goal:** Replace sharp 90-degree / 45-degree corners on RF nets with chamfered (optimal 52%–60% Douville-James mitre) or smooth circular-arc bends, and export them faithfully to Specctra `.ses` / KiCad IPC.
- **Implementation (Stage 3 `Optimize` + `app.freerouting.io`):**
  - **Mitred Bends (Phase 1 — low geometric risk):** In `Optimize`, add `RfBendOptimizer` that replaces 90-degree / 45-degree corners on RF-tagged nets with 2-segment or 3-segment chamfered polylines (using existing `PolylineTrace` geometry), verifying full DRC clearance before committing each corner.
  - **Smooth-Arc Representation & Export (Phase 2):**
    - Preserve exact arc metadata (`ArcBendMetadata` or polygonalized internal representation + tangent-arc reconstruction at export time) so core planar geometry (`IntOctagon`, `TileShape`, `ShapeSearchTree`) stays fast and convex without destabilizing the spatial index.
    - Export true `(arc ...)` / KiCad `gr_arc` / `segment` arc primitives in the KiCad IPC adapter (`#1287`) and polyline-approximated fallback in standard Specctra `.ses` (since legacy `.ses` consumers vary in arc support).
- **Guardrail:** Runs in Stage 3 (`Optimize`) *before* Stage 5 (`LengthTuning`), with strict non-regression on `incompleteCount` and `clearanceViolations`.

### 3.5 Deliverable E: Post-Route Ground Via Fencing / Stitching (`#1251`)

- **Goal:** Place deterministic rows of ground stitching vias along both sides of GCPW and stripline RF traces (pitch $\le \lambda_g / 10$ to $\lambda_g / 20$, configurable via `--router.rf.stitch_pitch_um` and `--router.rf.stitch_offset_um`) to suppress parallel-plate modes and isolate RF channels.
- **Implementation (Stage 6 `SignalIntegrity`):**
  - Add `GroundViaStitcher` invoked inside `SignalIntegrityStage` after parallel trace spreading and channel centering (and before teardrops).
  - For each RF net with stitching enabled:
    - Walk its final routed segments in deterministic item-ID and segment order.
    - Sample candidate points offset symmetrically on both sides of the trace centerline at `offset = halfWidth + gcpwGap + viaRadius + margin` with spacing `stitchPitch`.
    - Validate each candidate via against `board.checkViaClearance(...)` (zero DRC violations against all nets, pads, keepouts, board outline, and already-placed stitching vias) and verify it connects to at least two ground-net copper shapes/planes (or top+bottom ground pours).
    - Insert legal vias on the configured ground net (`GND`).
- **Guardrail:** Zero new DRC violations; never moves or reroutes any existing trace (preserves Stage 5 tuned lengths 100%); rolls back if any invariant fails.

### 3.6 Deliverable F: Post-Route RF Report & `openEMS` Export Hooks (`#1258`)

- **Goal:** Emit a structured machine-readable post-route RF summary (per-net length, electrical phase delay, layer breakdown, via count, minimum clearance to non-ground nets, reference-plane coverage %, stitching via count) and provide a clean hook/exporter for external EM simulation (`openEMS` / `CSXCAD` XML or Python script stub).
- **Implementation (`app.freerouting.core.results` + `app.freerouting.api` / `cli`):**
  - Extend `RoutingResultManifest` with an optional `RfRoutingReport` block (populated when RF nets are present or `--router.rf.report_enabled=true`).
  - Add a CLI/API export option (`--router.rf.export_openems=<path>`) that writes a deterministic JSON/CSXCAD geometry bundle (stackup layers, RF trace polygons, ground planes, stitching vias, and port locations at RF net endpoints) for external `openEMS` scripts.
  - Keep all `openEMS` execution strictly external—no shell invocation of external solvers from inside Freerouting (preserving security and sandbox boundaries).

---

## 4. Settings & Configuration

All new settings live in nullable fields under `RfSettings` (`RouterSettings.rf`), with defaults defined exclusively in `DefaultSettings.getSettings()`:

- `--router.rf.enabled=false`
- `--router.rf.derive_widths_from_stackup=false`
- `--router.rf.bend_style=mitre` *(`none` | `mitre` | `arc`)*
- `--router.rf.stitch_enabled=false`
- `--router.rf.stitch_pitch_um=1500`
- `--router.rf.stitch_offset_um=500`
- `--router.rf.stitch_ground_net=GND`
- `--router.rf.report_enabled=false`
- `--router.rf.export_openems` *(nullable file path)*

---

## 5. Risks & Mitigations

| Risk | Severity | Mitigation |
|---|---|---|
| Curved arc geometry destabilizing `TileShape` / `ShapeSearchTree` | High | Keep internal board geometry polygonal (convex segments) for DRC and spatial indexing; reconstruct exact tangent arcs at KiCad IPC / report export time. |
| Hard `maxVias` cap causing unrouted RF nets on congested boards | Medium | Enforce `maxVias` strictly on RF nets when configured, log clear per-net diagnostics in `RfRoutingReport`, and keep `maxVias = null` (unlimited) for non-RF net classes. |
| Ground stitching vias violating clearance or encroaching on tuned meanders | Medium | Run `GroundViaStitcher` in Stage 6 (`SignalIntegrity`) strictly as read-only on existing traces; skip any candidate site that fails full multi-layer DRC. |
| Scope creep into EM field solving | Medium | Keep analytical width formulas strictly closed-form (Hammerstad-Jensen / Wadell) and delegate all S-parameter / 3D EM validation to external `openEMS` via the exported geometry bundle. |

---

## 6. Recommended Execution Order

1. **`#1257`** — Land the X-band RF regression fixture first.
2. **`#1248` & `#1252`** — Stackup/impedance width derivation and per-net-class via/layer limits (Stage 2 `Autoroute` rules).
3. **`#1253`** — Mitred bends first, followed by tangent-arc export for KiCad IPC (Stage 3 `Optimize`).
4. **`#1251`** — Post-route ground via fencing/stitching (Stage 6 `SignalIntegrity`).
5. **`#1258`** — Post-route `RfRoutingReport` and `openEMS` geometry export hook.
6. **Final Validation:** Verify 0 DRC violations, 100% completion, and deterministic outputs on the `#1257` RF fixture, plus full `ModuleBoundariesArchTest`, `Dac2020Bm01RoutingTest`, `spotlessCheck`, `checkstyleMain`, `checkstyleTest`, and PCBench Tier T regression check.
