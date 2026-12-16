# Via-In-Pad Plated Over (VIPPO) Routing & Fanout Plan (`#1160`)

This document specifies the design and implementation plan for end-to-end Via-In-Pad Plated Over (VIPPO) fanout and routing in Freerouting (`#1160`).

---

## 1. Problem Statement & Main Benefit

On fine-pitch area-array packages ($\le 0.5\text{ mm}$ BGAs, CSPs, WLCSPs), dense $0.65\text{ mm}$–$0.8\text{ mm}$ BGAs with opposite-side decoupling capacitors, and QFN/DFN thermal ground slugs, there is physically no room beside or between SMD pads for a standard off-pad dog-bone via plus pad-to-via clearance.

**What already exists on `master`:**
- `router.autorouter.via_in_pad` (`AutorouterSettings.viaInPad`), `BoardRules.isViaInPad()`, `AutorouteControl.viaInPad`, `FoundConnectionInserter`, and `Via` already permit the maze router to attach/place vias inside same-net SMD pads when enabled.

**What is missing:**
- `app.freerouting.autoroute.fanout` (`BgaEscapeSolver`, `BgaEscapeCommitter`) and `BatchFanout` have **no** VIPPO support—they only attempt off-pad interstitial dog-bone escapes.
- Post-route optimization (`ViaNudger`, `ViaOptimizer`, `ViaDemotionStage`) does not explicitly distinguish intentional pad-centered VIPPO vias from ordinary off-pad vias.

**Main Benefit:**
- Unlocks 100% escape and routing completion on fine-pitch BGAs ($\le 0.5\text{ mm}$), dense HDI layouts, and QFN/DFN exposed pads.
- Eliminates dog-bone breakout stubs (reducing parasitic inductance and freeing outer-layer routing channels).
- Reduces wasted fanout passes and rip-up churn on congested BGA footprints.

---

## 2. Pipeline Placement

Per [`docs/research/routing-pipeline-stages-plan.md`](routing-pipeline-stages-plan.md):

```text
Fanout (BGA/SMD VIPPO)  ->  Autoroute  ->  Optimize (VIPPO Guard)  ->  ViaDemotion (VIPPO Guard)  ->  LengthTuning  ->  SignalIntegrity
```

- **Stage 1 (`Fanout`):** Primary home for deterministic VIPPO pad-via placement (`BgaEscapeSolver`, `BgaEscapeCommitter`, `BatchFanout`).
- **Stage 2 (`Autoroute`):** Uses existing `via_in_pad` support to route out from committed VIPPO vias on inner layers (and place additional VIPPO vias on remaining unescaped SMD pads if needed).
- **Stage 3 (`Optimize`) & Stage 4 (`ViaDemotion`):** Must respect VIPPO vias so `ViaNudger` does not shove them off-pad into clearance violations and `ViaDemotionStage` only replaces a VIPPO via when the replacement padstack still fits within the SMD pad and respects `ViaRule` / drill-to-pad rules.

---

## 3. Detailed Design

### 3.1 Eligible Pad & Via Padstack Selection (`VippoEligibility`)

Introduce a pure, deterministic helper `app.freerouting.autoroute.fanout.VippoEligibility`:

1. **Policy Gate:** VIPPO placement runs only when `settings.autorouter.viaInPad == true` (or `--router.fanout.vippo_mode` is `always` / `auto_fine_pitch` with `via_in_pad=true`).
2. **Pad Eligibility:**
   - Single-layer SMD `Pin` with `netCount() == 1` and not ignored by autorouter.
   - Skip pins that are already escaped (`!pin.getNormalContacts().isEmpty()`).
   - For `auto_fine_pitch` mode: trigger VIPPO on BGA inner rings when pitch $\le 500\ \mu\text{m}$ (or when the interstitial diagonal window is smaller than `viaDiameter + 2 * clearance`), or when a standard dog-bone escape fails.
   - For thermal/exposed pads: optionally support single centered VIPPO via (multi-via thermal arrays remain out of scope for v1).
3. **Via Padstack Selection:**
   - Inspect the net class's `ViaRule` (`ViaInfo` list) in deterministic order.
   - Prefer padstacks where `viaInfo.attachSmdAllowed()` is true (or allowed via `viaInPad`), and where the via's outer copper shape on the pin's layer is **contained within** (or does not violate clearance beyond) the SMD pad shape, and the drill diameter fits cleanly inside the pad with sufficient annular ring.
   - When blind/microvias (`#1294`) are available in the `ViaRule`, prefer the shortest-span microvia/blind via that reaches an available escape layer before falling back to a through-hole via.

### 3.2 BGA Escape Pre-Pass (`BgaEscapeSolver` & `BgaEscapeCommitter`)

1. **`BgaEscapeSolver.PinEscapeProposal`:**
   - Extend `PinEscapeProposal` with a boolean `boolean viaInPad` (or `EscapeKind` enum: `SURFACE_DIRECT`, `DOGBONE_VIA`, `VIPPO_VIA`).
2. **Ring-by-Ring Wavefront Integration:**
   - Keep outer ring(s) eligible for surface-layer direct escapes (no via needed).
   - For inner rings:
     - If `vippoMode == ALWAYS`, propose `VIPPO_VIA` at `pin.getCenter()` directly.
     - If `vippoMode == FALLBACK` (default when `via_in_pad=true`), attempt standard 4-quadrant dog-bone escape first; if no DRC-clean dog-bone site fits (such as $\le 0.5\text{ mm}$ pitch or opposite-side pad collision), emit a `VIPPO_VIA` proposal at `pin.getCenter()`.
3. **`BgaEscapeCommitter.commit`:**
   - For `VIPPO_VIA` proposals:
     - Validate full DRC clearance at `pin.getCenter()` across all spanned layers of the chosen via padstack (ignoring the host SMD pin of the same net, while strictly checking all other-net pins, opposite-side pads, traces, keepouts, and board outline).
     - Insert the `Via` directly at `pin.getCenter()` with `attachAllowed = true` and zero stub trace (no redundant 0-length `PolylineTrace`).
     - Record the pin in `bgaCommittedPins` so `BatchFanout` does not redundantly re-fan it.
     - Deterministic ordering: process pins in existing sorted ring/pin order.

### 3.3 General SMD Fanout (`BatchFanout`)

- For non-BGA SMD pins (for example QFN/DFN center pads, fine-pitch QFPs, or tight passives) when `via_in_pad=true`:
  - If standard outward fanout fails to find a legal escape path in `fanoutPass`, attempt a direct centered `VIPPO_VIA` placement at `pin.getCenter()` using the same DRC-validated `VippoEligibility` + insertion helper.

### 3.4 Post-Route Guards (`Optimize` & `ViaDemotion`)

1. **`ViaNudger` & `ViaOptimizer`:**
   - Detect vias centered inside a same-net SMD pad (`isViaInsideOwnNetSmdPad(via)`).
   - Do not nudge a VIPPO via off the pad center unless the target position is also a legal, DRC-clean position with strictly lower cost and no new stub violation; never delete a VIPPO via if it is the sole layer transition for the SMD pin.
2. **`ViaDemotionStage` (`#1294`):**
   - When demoting a blind/microvia VIPPO via to a through-hole via, verify that the replacement through-hole via's copper and drill clearance are still legal on **all** layers (especially opposite-side SMD pads under the BGA).

---

## 4. Settings & Configuration

Nullable fields only in `FanoutSettings` / `AutorouterSettings`; defaults exclusively in `DefaultSettings.getSettings()`:

- `--router.autorouter.via_in_pad` *(existing; remains `null` = auto-detect from board's own vias, or explicit `true`/`false`)*
- `--router.fanout.vippo_mode=fallback` *(`off` | `fallback` | `always`; active only when `via_in_pad` resolves to `true`)*

No new shorthand CLI flags are introduced.

---

## 5. Specctra DSN/SES & KiCad I/O Compatibility

- **Specctra SES:** A VIPPO via is a standard `(via <padstack> <x> <y>)` placed at the SMD pad's center coordinates—fully valid in Specctra `.ses` and KiCad's SES/IPC importers.
- **KiCad IPC Plugin (`#1287`):** Ensure the pure-IPC adapter imports vias whose center coincides with an SMD pad without filtering them out as duplicates.
- **DRC (`DesignRulesChecker`):** `DesignRulesChecker.getAllClearanceViolations()` already respects `BoardRules.isViaInPad()`. Verify that `-drc` mode (`#1281` / `#1282`) reports 0 false violations on VIPPO vias when `--router.autorouter.via_in_pad=true` and still flags them when `--router.autorouter.via_in_pad=false`.

---

## 6. Risks & Mitigations

| Risk | Severity | Mitigation |
|---|---|---|
| Opposite-side component pad collisions when placing through-hole VIPPO vias | High | Run full multi-layer DRC clearance check across the entire via span before committing; reject through-hole VIPPO if opposite-side copper is blocked and prefer blind/microvias when defined. |
| Auto-detection enabling VIPPO on boards that forbid it | High | Never override `via_in_pad=false`; `vippo_mode` only activates when `via_in_pad` is explicitly `true` (or already resolved `true` from the board's own vias). |
| `ViaNudger` / `BatchOptimizer` pulling VIPPO vias partially off-pad (creating illegal `via_touching_pad` or solder-wicking geometry) | Medium | Guard `ViaNudger` / `ViaOptimizer` to keep VIPPO vias centered inside their host SMD pad unless moving completely off-pad with full pad-to-via clearance. |
| Regression on standard dog-bone BGA boards | Medium | Keep `vippo_mode=fallback` so standard-pitch BGAs continue to use dog-bones whenever they fit; verify zero regressions on PCBench Tier T and `Dac2020Bm01RoutingTest`. |

---

## 7. Phased Implementation & Verification Plan

1. **Phase 1 — `VippoEligibility` & Settings:**
   - Add `FanoutSettings.vippoMode` (nullable, default in `DefaultSettings`) and `VippoEligibility` with unit tests for pad containment, padstack selection, and `via_in_pad=false` gating.
2. **Phase 2 — BGA Escape VIPPO (`BgaEscapeSolver` + `BgaEscapeCommitter`):**
   - Add `VIPPO_VIA` proposal generation (fallback for blocked dog-bones / $\le 0.5\text{ mm}$ pitch, or `always` mode) and DRC-validated commit with zero stub trace.
   - Add synthetic 0.4 mm / 0.5 mm BGA fixture tests verifying 100% escape with 0 DRC violations when `via_in_pad=true` and 0 VIPPO placements when `via_in_pad=false`.
3. **Phase 3 — General `BatchFanout` & Optimizer Guards:**
   - Add VIPPO fallback in `BatchFanout.fanoutPass` and center-preservation guards in `ViaNudger` / `ViaOptimizer` / `ViaDemotionStage`.
4. **Phase 4 — Full Verification & Benchmarks:**
   - Run `Dac2020Bm01RoutingTest`, `ModuleBoundariesArchTest`, `DrcRunnerRouterSettingsTest`, `spotlessCheck`, `checkstyleMain`, `checkstyleTest`, and PCBench Tier T before/after comparison.
