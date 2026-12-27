package app.freerouting.board.signalintegrity.scoring;

import app.freerouting.board.signalintegrity.structure.StructuralContext.GroupKind;

/**
 * Immutable hard- and soft-rule policy governing acceptability of candidate board edits.
 *
 * <p>Hard gates (non-regression of {@code incompleteCount}, zero authoritative DRC violations,
 * {@code SHOVE_FIXED}/{@code USER_FIXED} protection, global and per-net wire-length caps) are never
 * tradable for lower SI energy. Note that {@code BIT_LENGTH} clamps at {@code 1.0}; hard
 * enforcement of {@code globalOverheadRatio > maxGlobalOverheadRatio} happens explicitly in {@link
 * #isLengthBudgetSatisfied(LengthBudgetSnapshot)}.
 */
public record RulePolicy(
    double maxGlobalOverheadRatio,
    double maxPerNetOverheadRatio,
    double shortTraceFloorMm,
    double maxPairHotSpotIncrease,
    double hotSpotAbsFloor,
    boolean lockConfirmedHintPairs,
    boolean lockGeometryPairCandidates) {

  /** Compact constructor validating finite, non-negative policy bounds. */
  public RulePolicy {
    requireNonNegFinite("maxGlobalOverheadRatio", maxGlobalOverheadRatio);
    requireNonNegFinite("maxPerNetOverheadRatio", maxPerNetOverheadRatio);
    requireNonNegFinite("shortTraceFloorMm", shortTraceFloorMm);
    requireNonNegFinite("maxPairHotSpotIncrease", maxPairHotSpotIncrease);
    requireNonNegFinite("hotSpotAbsFloor", hotSpotAbsFloor);
  }

  /**
   * Default conservative policy: locks {@code CONFIRMED_HINT} differential pairs while keeping
   * heuristic {@code GEOMETRY_PAIR_CANDIDATE} groups non-locking until false-positive rates are
   * proven on a larger corpus.
   */
  public static RulePolicy defaults() {
    return new RulePolicy(0.05, 0.15, 0.5, 0.05, 0.02, true, false);
  }

  /** Returns {@code true} when a group of {@code kind} must be treated as locked/rigid. */
  public boolean isGroupLocked(GroupKind kind) {
    if (kind == null) {
      return false;
    }
    return switch (kind) {
      case CONFIRMED_HINT -> lockConfirmedHintPairs;
      case GEOMETRY_PAIR_CANDIDATE -> lockGeometryPairCandidates;
      case PARALLEL_BUS, SINGLE -> false;
    };
  }

  /** Evaluates non-tradable hard routing invariants (incomplete count and authoritative DRC). */
  public boolean hardGatesPass(
      int beforeIncomplete, int afterIncomplete, int beforeViolations, int afterViolations) {
    return afterIncomplete <= beforeIncomplete && afterViolations <= beforeViolations;
  }

  /**
   * Evaluates global and per-net wire-length overhead budgets with short-trace floor tolerance.
   * Returns {@code true} when {@code snapshot} is {@code null} (no budget supplied).
   */
  public boolean isLengthBudgetSatisfied(LengthBudgetSnapshot snapshot) {
    if (snapshot == null) {
      return true;
    }
    double globalRatio = snapshot.globalOverheadRatio();
    if (!Double.isFinite(globalRatio) || globalRatio > maxGlobalOverheadRatio) {
      return false;
    }
    double floorUnits = shortTraceFloorMm * Math.max(1.0, snapshot.unitsPerMm());
    long[] baseLens = snapshot.baseNetLengths();
    long[] candLens = snapshot.candidateNetLengths();
    if (baseLens != null && candLens != null) {
      int n = Math.min(baseLens.length, candLens.length);
      for (int i = 0; i < n; i++) {
        double base = Math.max(0.0, (double) baseLens[i]);
        double added = (double) candLens[i] - base;
        double allowed = Math.max(floorUnits, base * maxPerNetOverheadRatio);
        if (added > allowed) {
          return false;
        }
      }
    }
    return true;
  }

  private static void requireNonNegFinite(String name, double value) {
    if (!Double.isFinite(value) || value < 0.0) {
      throw new IllegalArgumentException(name + " must be finite and >= 0.0, got: " + value);
    }
  }
}
