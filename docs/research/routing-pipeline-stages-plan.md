# Routing Pipeline Stages Plan

This document outlines the six-stage routing pipeline architecture for Freerouting, ordered by dependency, optimization objective, and acceptance guardrails:

```text
Fanout  ->  Autoroute  ->  Optimize  ->  ViaDemotion  ->  LengthTuning  ->  SignalIntegrity
```

Each stage has a distinct responsibility so that geometric cost minimization (`Optimize`) stays cleanly separated from manufacturing-cost reduction (`ViaDemotion`), timing/length constraints (`LengthTuning`), and post-route signal-quality trade-offs (`SignalIntegrity`).

---

## 1. `Fanout` *(existing on `master`)*

- **Goal:** Escape dense SMD and BGA pads to open routing channels or inner layers before main autorouting begins.
- **Tasks:**
  - SMD and BGA escape routing (`BatchFanout`, `BgaEscapeCommitter`), placing escape vias and short breakout stubs.
  - *(Future)* VIPPO, microvia, and blind-via-aware fanout for fine-pitch (< 0.5 mm) BGAs (`#1160`, `#1294`).
- **Guardrail:** Deterministic escape ordering, stagnation detection (`#1133`), and zero new DRC violations.

## 2. `Autoroute` *(existing on `master`)*

- **Goal:** Achieve 100% net connectivity while respecting all hard design rules.
- **Tasks:**
  - Multi-pass maze expansion and rip-up/reroute (`AutorouteBatchLoop`, `BatchAutorouter`).
  - *(Upcoming)* Coupled differential-pair routing (`#1308`) and hard creepage, isolation, and reference-plane continuity rules (`#1285`, `#1286`, `#1249`).
- **Guardrail:** Hard DRC compliance and best-board restoration via `BoardHistory`.

## 3. `Optimize` *(existing on `master`)*

- **Goal:** Minimize geometric cost (total wire length, via count, and bends) without regressing connectivity or DRC cleanliness.
- **Tasks:**
  - Rip-up-and-reroute optimization passes (`BatchOptimizer`).
  - Local geometric cleanup: `StepSlider`, `ViaNudger`, `TraceTightener`, and general `ViaOptimizer`.
  - *(Future)* Corner mitering and smooth arcs (`#1253`), executed here so any resulting trace-length reduction happens *before* `LengthTuning`.
- **Guardrail:** Strict non-regression on `incompleteCount`, `clearanceViolations`, and `optimizerRank` (restores `bestBoard` if regressed).

## 4. `ViaDemotion` *(PR `#1294`)*

- **Goal:** Reduce PCB fabrication cost by replacing blind and buried vias with cheaper through-hole (or lower-cost span) vias wherever clearance permits.
- **Tasks:**
  - Deterministic post-route scan (`ViaOptimizer.demoteExpensiveVias`) ordered by item ID.
  - Strict cost-reduction replacement (`candidateCost < currentCost`) validated against the net class's trace clearance class.
- **Guardrail:** Zero new DRC violations or unrouted connections; never increases via cost.

## 5. `LengthTuning` *(PR `#1308` / `#716` / `#1254`)*

- **Goal:** Satisfy physical or electrical length targets, intra-pair differential skew limits, and matched-group bus timing.
- **Tasks:**
  - Single-ended serpentine/accordion meander insertion (`PostRouteLengthTuner`).
  - Differential-pair intra-pair skew equalization (`DifferentialPairSkewTuner`).
  - *(Future)* Multi-net `MatchedLengthGroup` bus equalization (`MatchedGroupTuner`) and time-domain (`ps`) rules.
- **Guardrail:** Read-only DRC validation before committing meanders; lock tuned traces (`FixedState.SHOVE_FIXED`) so later stages preserve their tuned length.

## 6. `SignalIntegrity` *(evolved from PR `#1224`)*

- **Goal:** Improve electrical signal quality and manufacturing margin on an already-routed, length-tuned board—explicitly permitted to trade a small, bounded amount of wire length when enabled.
- **Tasks:**
  - **Parallel trace spreading (crosstalk reduction):** Push parallel distinct-net segments apart in open space.
  - **Channel centering and isolation margining:** Center traces between pins, vias, and keepouts, and add extra margin around noisy or high-voltage nets where room exists.
  - *(Future)* **Ground via stitching/fencing** along RF nets (`#1251`) and **teardrops** (run last, after all trace movement and stitching).
- **Guardrail:**
  - **Hard invariants:** `incompleteCount <= before`, `clearanceViolations <= before`, and tuned trace lengths preserved.
  - **Bounded trade-off:** Accept the post-stage board only if the signal-integrity metric improves within the user-configured wire-length/via overhead budget; otherwise roll back to the pre-stage snapshot.
