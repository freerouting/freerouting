package app.freerouting.board.signalintegrity.scoring;

/**
 * Immutable validated weights and hot-spot blending factor for {@link CompositeObjective}.
 *
 * <p>All weights must be finite and {@code >= 0.0}; negative or non-finite inputs throw {@link
 * IllegalArgumentException}. An all-zero weight vector is permitted and produces {@code UNAVAILABLE
 * / non-comparable} scores.
 */
public record ObjectiveWeights(
    double coupling,
    double returnPath,
    double viaStub,
    double discontinuity,
    double density,
    double length,
    double hotSpotAlpha) {

  /** Compact constructor rejecting negative or non-finite weights. */
  public ObjectiveWeights {
    requireValid("coupling", coupling);
    requireValid("returnPath", returnPath);
    requireValid("viaStub", viaStub);
    requireValid("discontinuity", discontinuity);
    requireValid("density", density);
    requireValid("length", length);
    requireValid("hotSpotAlpha", hotSpotAlpha);
  }

  /** Balanced default profile for composite SI/DFM evaluation. */
  public static ObjectiveWeights defaults() {
    return new ObjectiveWeights(0.40, 0.25, 0.15, 0.10, 0.05, 0.05, 0.35);
  }

  /** Legacy-style coupling-only profile for direct A/B comparison. */
  public static ObjectiveWeights couplingOnly() {
    return new ObjectiveWeights(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
  }

  /** Returns the sum of all active term weights. */
  public double totalWeight() {
    return coupling + returnPath + viaStub + discontinuity + density + length;
  }

  private static void requireValid(String name, double value) {
    if (!Double.isFinite(value) || value < 0.0) {
      throw new IllegalArgumentException(name + " must be finite and >= 0.0, got: " + value);
    }
  }
}
