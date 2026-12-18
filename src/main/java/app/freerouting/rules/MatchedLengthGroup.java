package app.freerouting.rules;

import java.io.Serializable;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable definition of a phase- or length-matched group of nets (e.g. from Specctra {@code
 * (match_net_length ...)} or phased-array/bus channel constraints).
 *
 * <p>Physical dimensions ({@code toleranceNm}, {@code targetLengthNm}) are stored canonically in
 * nanometers so group definitions are independent of DSN coordinate resolution.
 *
 * @param name unique group name (trimmed, non-blank)
 * @param netNames ordered list of member net names
 * @param toleranceNm maximum allowed effective-length delta across group members in nanometers
 *     ({@code <= 0} if ratio-based or default)
 * @param ratioTolerance optional fractional tolerance (e.g. {@code 0.05} for 5%), or {@code <= 0}
 *     if unused
 * @param targetLengthNm optional explicit target effective length in nanometers, or {@code <= 0} to
 *     match the longest member in the group
 * @param minSelfSpacingFactor minimum self-coupling spacing multiple of trace width (e.g. {@code
 *     3.0} for 3W, {@code <= 0} for default)
 */
public record MatchedLengthGroup(
    String name,
    List<String> netNames,
    long toleranceNm,
    double ratioTolerance,
    long targetLengthNm,
    double minSelfSpacingFactor,
    double targetDelayPs,
    double tolerancePs,
    double phaseFrequencyHz)
    implements Serializable {

  private static final long serialVersionUID = 1L;

  /** Backward-compatible 6-argument constructor for physical-length-only matched groups. */
  public MatchedLengthGroup(
      String name,
      List<String> netNames,
      long toleranceNm,
      double ratioTolerance,
      long targetLengthNm,
      double minSelfSpacingFactor) {
    this(
        name,
        netNames,
        toleranceNm,
        ratioTolerance,
        targetLengthNm,
        minSelfSpacingFactor,
        0.0,
        0.0,
        0.0);
  }

  /**
   * Compact constructor enforcing non-null fields, defensive list copy, and non-negative bounds.
   */
  public MatchedLengthGroup {
    Objects.requireNonNull(name, "name cannot be null");
    name = name.trim();
    if (name.isEmpty()) {
      throw new IllegalArgumentException("MatchedLengthGroup name cannot be empty");
    }
    netNames =
        (netNames != null)
            ? List.copyOf(
                netNames.stream()
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList())
            : Collections.emptyList();
    if (toleranceNm < 0L) {
      toleranceNm = 0L;
    }
    if (!Double.isFinite(ratioTolerance) || ratioTolerance < 0.0) {
      ratioTolerance = 0.0;
    }
    if (targetLengthNm < 0L) {
      targetLengthNm = 0L;
    }
    if (!Double.isFinite(minSelfSpacingFactor) || minSelfSpacingFactor < 0.0) {
      minSelfSpacingFactor = 0.0;
    }
    if (!Double.isFinite(targetDelayPs) || targetDelayPs < 0.0) {
      targetDelayPs = 0.0;
    }
    if (!Double.isFinite(tolerancePs) || tolerancePs < 0.0) {
      tolerancePs = 0.0;
    }
    if (!Double.isFinite(phaseFrequencyHz) || phaseFrequencyHz < 0.0) {
      phaseFrequencyHz = 0.0;
    }
  }

  /**
   * Returns the effective tolerance in nanometers given the reference group length in nanometers.
   */
  public long effectiveToleranceNm(long referenceLengthNm) {
    if (this.toleranceNm > 0L) {
      return this.toleranceNm;
    }
    if (this.ratioTolerance > 0.0 && referenceLengthNm > 0L) {
      return Math.round(referenceLengthNm * this.ratioTolerance);
    }
    return 0L;
  }

  /**
   * Returns the effective delay tolerance in picoseconds given the reference group delay in
   * picoseconds.
   */
  public double effectiveTolerancePs(double referenceDelayPs) {
    if (this.tolerancePs > 0.0) {
      return this.tolerancePs;
    }
    if (this.ratioTolerance > 0.0 && Double.isFinite(referenceDelayPs) && referenceDelayPs > 0.0) {
      return referenceDelayPs * this.ratioTolerance;
    }
    return 0.0;
  }
}
