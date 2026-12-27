package app.freerouting.board.signalintegrity.scoring;

import app.freerouting.board.signalintegrity.models.ParasiticSummary.DataFidelity;
import java.util.TreeMap;

/**
 * Immutable Tier 3 composite SI/DFM evaluation result carrying per-term normalized scores,
 * active-term evaluability mask, truncation flag, and per-pair coupling peaks for hot-spot checks.
 */
public record CompositeScore(
    double totalScore,
    DataFidelity overallFidelity,
    int activeTermMask,
    boolean couplingsTruncated,
    double couplingTerm,
    double returnPathTerm,
    double viaStubTerm,
    double discontinuityTerm,
    double densityTerm,
    double lengthTerm,
    double maxCoupling,
    TreeMap<Long, Double> pairMaxCoupling,
    ObjectiveWeights weights,
    RulePolicy policy) {

  /** Bitmask flag for the edge/broadside coupling term. */
  public static final int BIT_COUPLING = 1;

  /** Bitmask flag for the return-path continuity risk term. */
  public static final int BIT_RETURN_PATH = 2;

  /** Bitmask flag for the via/stub parasitic term. */
  public static final int BIT_VIA_STUB = 4;

  /** Bitmask flag for the trace discontinuity term. */
  public static final int BIT_DISCONTINUITY = 8;

  /** Bitmask flag for the copper-density imbalance term. */
  public static final int BIT_DENSITY = 16;

  /** Bitmask flag for the wire-length overhead term. */
  public static final int BIT_LENGTH = 32;

  /** Returns an {@link DataFidelity#UNAVAILABLE} empty score when required inputs are absent. */
  public static CompositeScore unavailable(ObjectiveWeights weights, RulePolicy policy) {
    return new CompositeScore(
        Double.NaN,
        DataFidelity.UNAVAILABLE,
        0,
        false,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        new TreeMap<>(),
        weights,
        policy);
  }

  /** Returns {@code true} when at least one weighted term was evaluable. */
  public boolean isAvailable() {
    return activeTermMask != 0 && Double.isFinite(totalScore);
  }
}
