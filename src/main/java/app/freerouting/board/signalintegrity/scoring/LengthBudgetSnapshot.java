package app.freerouting.board.signalintegrity.scoring;

/**
 * Immutable global and per-net wire-length snapshot for enforcing Tier 3 length budgets.
 *
 * <p>{@code baseNetLengths} and {@code candidateNetLengths} are optional parallel arrays indexed by
 * the same canonical net order (in internal board units).
 */
public record LengthBudgetSnapshot(
    double baseTotalLength,
    double candidateTotalLength,
    double unitsPerMm,
    long[] baseNetLengths,
    long[] candidateNetLengths) {

  /** Returns {@code (candidateTotalLength - baseTotalLength) / baseTotalLength}, or {@code 0.0}. */
  public double globalOverheadRatio() {
    if (!Double.isFinite(baseTotalLength)
        || !Double.isFinite(candidateTotalLength)
        || baseTotalLength <= 0.0) {
      return 0.0;
    }
    return (candidateTotalLength - baseTotalLength) / baseTotalLength;
  }
}
