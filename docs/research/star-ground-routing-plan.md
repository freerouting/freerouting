# Star-Ground Routing Topology Plan (`#383`)

This document specifies the design and implementation plan for automatic and DSN-guided star-ground routing topology in Freerouting (`#383`).

---

## 1. Goals & Locked Design Decisions

1. **DSN Precedence:** If the input Specctra `.dsn` already defines a star topology via `(fromto <star_pin> <branch_pin>)` pairs (as verified in `#1075`), Freerouting honors that topology directly and does not override it.
2. **Auto-Detection (Opt-In / Configurable):** When no explicit `fromto` topology is present and star-ground routing is enabled, Freerouting automatically identifies eligible ground nets (for example `GND`, `AGND`, `DGND`, `PGND`, `SGND`, `VSS`, excluding nets that already have copper planes/zones covering their pads unless explicitly requested). Users can also override or disable auto-detection via settings.
3. **Virtual Hub Via:** Rather than forcing an arbitrary component pin to act as the star point, Freerouting computes an optimal **virtual hub via** placement on the board (with deterministic fallback to the pin medoid if no legal via placement exists).
4. **Strict Branch Separation:** Every star branch stays strictly separate all the way to the star hub via—no mid-trace T-junctions or merging between branches.
5. **Post-Route Preservation:** Stage 3 (`Optimize`) and subsequent stages (`ViaDemotion`, `LengthTuning`, `SignalIntegrity`) strictly preserve the star-hub topology and never collapse separate branches back into a minimum spanning tree (MST) or Steiner tree.

---

## 2. Pipeline Placement

Per [`docs/research/routing-pipeline-stages-plan.md`](routing-pipeline-stages-plan.md):

```text
Fanout  ->  [StarGround Topology Setup]  ->  Autoroute  ->  Optimize  ->  ViaDemotion  ->  LengthTuning  ->  SignalIntegrity
```

- **Topology Decomposition & Hub Placement:** Runs deterministically after `Fanout` and before `Autoroute` (so BGA/SMD escape vias are already placed and accounted for when computing the hub site and clearance).
- **Routing (`Autoroute`) & Cleanup (`Optimize`):** Reuses Freerouting's native multi-subnet `Net` model (`Net.subnetNumber` / distinct `netNumber` per branch), so maze expansion, rip-up/reroute, clearance checking, and optimization enforce branch separation natively.

---

## 3. Core Architecture: Native Multi-Subnet Star Representation

Freerouting's `Net` class (`app.freerouting.rules.Net`) already supports splitting a single electrical net into multiple `subnetNumber` entries (used by Specctra `fromto` rules). Leveraging this mechanism keeps the implementation clean and avoids invasive special cases in `MazeExpansionEngine` or `BatchOptimizer`:

1. **Net Splitting (`StarGroundTopologyBuilder` in `app.freerouting.autoroute.topology`):**
   - For a qualifying ground net $N$ with $k \ge 3$ unconnected pins $\{p_1, p_2, \dots, p_k\}$:
     - Create $k$ subnets under the same net name $N$ (`subnetNumber = 1..k`), each receiving its own unique `netNumber` $n_1, \dots, n_k$ in `board.rules.nets`.
     - Reassign each pin $p_i$ (and any fanout stub/via already attached exclusively to $p_i$) from net $N$ to subnet $n_i$.
     - Preserve the original `NetClass`, clearance class, and rules on every subnet.
2. **Virtual Hub Via Insertion:**
   - Insert a single `Via` (using the net class's default or configured via padstack) at the chosen hub coordinate $H$ with `netNumbers = {n_1, n_2, ..., n_k}` and `FixedState.SYSTEM_FIXED` (so neither rip-up nor `ViaNudger` / `ViaOptimizer` deletes or detaches it).
   - Because the hub via belongs to all $k$ subnets while pin $p_i$ belongs only to subnet $n_i$:
     - `NetIncompletes` sees exactly $k$ 2-terminal connections: $(H, p_1), (H, p_2), \dots, (H, p_k)$.
     - `MazeExpansionEngine` routes each branch $i$ independently to $H$.
     - `ClearanceMatrix` / DRC automatically prevents branch $i$ from touching or merging into branch $j$ ($i \ne j$) anywhere before $H$.
     - `BatchOptimizer`, `TraceTightener`, and `StepSlider` optimize each branch geometrically while preserving strict separation up to $H$.

---

## 4. Auto-Detection Rules

To prevent unintended regressions on boards with solid ground planes or single-branch grounds, auto-detection follows deterministic, conservative criteria:

1. **Skip if DSN already specifies `fromto` subnets** for that net name.
2. **Name matching:** Match standard ground net naming patterns (case-insensitive exact/prefix/suffix tokens: `GND`, `AGND`, `DGND`, `PGND`, `SGND`, `VSS`, `AVSS`, `DVSS`, `0V`, `COM`), configurable via `--router.star_ground.net_patterns`.
3. **Plane / Pour Exclusion:** Skip nets where `net.containsPlane()` is true or where a `ConductionArea` already connects $\ge 2$ pins of the net (unless explicitly overridden), because a solid ground plane already provides a low-impedance return path and should not be broken into discrete star traces.
4. **Minimum Pin Count:** Require $k \ge 3$ distinct pins (for $k \le 2$, MST and star topologies are identical).
5. **Determinism:** Candidate nets are processed in ascending `netNumber` order.

---

## 5. Virtual Hub Via Placement Algorithm

1. **Ideal Target Point ($H_0$):**
   - Compute the **geometric median** (Weiszfeld's algorithm with deterministic fixed iteration cap and tie-breaking) of the $k$ pin coordinates $\{p_1, \dots, p_k\}$ (projected to integer board units).
   - Unlike the arithmetic centroid, the geometric median directly minimizes total star wire length $\sum_{i=1}^{k} \|H - p_i\|_2$ and is robust against a single distant connector pin.
2. **Legal Clearance Site Search:**
   - Search outward from $H_0$ on a deterministic spiral/ring grid (step = `max(minTraceHalfWidth, viaRadius / 2)`, bounded to the net's pin bounding box).
   - At each candidate point $c$, check `board.checkViaClearance(c, viaPadstack, allSubnets, ...)` across all spanned layers so the virtual hub via introduces **zero** DRC violations against pins, keepouts, board outline, and pre-existing fixed copper.
   - Score legal candidates by `totalManhattanDistance(c, pins) + congestionPenalty(c)` with deterministic `(x, y)` tie-breaking.
3. **Fallback:**
   - If no DRC-clean virtual via site exists within the search window, fall back deterministically to the **pin medoid** (the existing pin $p_m$ minimizing $\sum_i \|p_m - p_i\|_1$) and attach all $k - 1$ subnets to $p_m$.

---

## 6. Settings & Configuration

All fields in `RouterSettings` / `StarGroundSettings` must remain nullable with no field initializers; defaults belong exclusively in `DefaultSettings.getSettings()` (per [`docs/settings.md`](../settings.md)):

- `--router.star_ground.enabled=false` *(default `false` in initial rollout; opt-in until corpus-validated)*
- `--router.star_ground.auto_detect=true` *(auto-detect eligible ground nets when enabled)*
- `--router.star_ground.net_patterns=GND,AGND,DGND,PGND,SGND,VSS`
- `--router.star_ground.skip_plane_nets=true`
- `--router.star_ground.hub_strategy=virtual_via` *(`virtual_via` | `pin_medoid`)*

---

## 7. Specctra SES / KiCad I/O & Post-Route Considerations

- **SES Export (`SesWriter`):** All $k$ subnets share the same `Net.name` (for example `GND`). When writing `.ses`, verify whether emitting a single merged `(net GND ...)` block vs. per-subnet blocks works cleanly in KiCad's SES importer (deferred to post-implementation verification as agreed).
- **Clearance Near the Hub Via:** Because $k$ branches converge on one via pad, the via's pad diameter must physically accommodate the arriving traces, or branches may arrive on multiple layers through the hub via. A through-hole hub via (spanning all signal layers) naturally distributes arrivals across layers and prevents 2D planar crowding around the hub.
- **Stage 3 (`Optimize`) & Stage 4 (`ViaDemotion`):**
  - `SYSTEM_FIXED` on the hub via prevents `ViaNudger` and `ViaOptimizer` from moving or deleting it.
  - Because each branch has its own `netNumber`, `BatchOptimizer` cannot merge two branches into a T-junction.
  - Ensure `ViaDemotionStage` skips `SYSTEM_FIXED` star-hub vias (or preserves their full layer span so all arriving branches remain connected).

---

## 8. Risks & Mitigations

| Risk | Severity | Mitigation |
|---|---|---|
| Planar crowding around a single hub via when $k$ is large (e.g., $k > 12$) | High | Place a through-hole hub via spanning all signal layers so branches can arrive on multiple layers; document practical fan-in limits and support future hierarchical/clustered stars if needed. |
| Auto-detection unexpectedly splitting a plane-connected ground net | Medium | Skip nets with `containsPlane()` or existing `ConductionArea`s by default, and keep `--router.star_ground.enabled=false` initially. |
| Undo/snapshot or `BoardStatistics` double-counting subnets as separate nets | Medium | Audit `BoardStatistics`, `RoutingResultManifest`, and `DesignRulesChecker` to ensure multi-subnet nets are reported consistently with existing `fromto` tests (`#1075`). |
| Clearance violations between same-net branches right at the hub via entry | Medium | Rely on `Via.isObstacle` / `Item.sharesNet(Via)` since the hub via carries all $k$ subnet numbers; add targeted DRC tests verifying 0 violations at the hub. |

---

## 9. Phased Implementation & Verification Plan

1. **Phase 1 — Settings & Net Auto-Detection:**
   - Add `StarGroundSettings` (nullable fields, defaults in `DefaultSettings`) and `StarGroundDetector` with unit tests covering name matching, `fromto` precedence, plane exclusion, and determinism.
2. **Phase 2 — Virtual Hub Placement & Subnet Decomposition:**
   - Implement `StarGroundHubPlacer` (Weiszfeld geometric median + spiral DRC-clean search + pin-medoid fallback) and `StarGroundTopologyBuilder` (subnet creation, pin reassignment, `SYSTEM_FIXED` hub via insertion).
   - Add unit tests verifying strict branch separation, 0 DRC violations, and `BoardHistory` / undo integrity.
3. **Phase 3 — Pipeline Wiring & Optimizer Preservation:**
   - Wire into `RoutingPipeline` / `AutorouteBatchLoop` between `Fanout` and `Autoroute`.
   - Add end-to-end fixture tests verifying that `BatchOptimizer` preserves all $k$ distinct branches to the hub with 0 clearance violations.
4. **Phase 4 — SES / KiCad Import Verification & Benchmarks:**
   - Verify `.ses` re-import in KiCad on a multi-branch star-ground test board.
   - Run `Dac2020Bm01RoutingTest`, `ModuleBoundariesArchTest`, `spotlessCheck`, `checkstyleMain`, `checkstyleTest`, and PCBench Tier T regression check with default settings (`enabled=false` -> bit-identical output).
