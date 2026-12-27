package app.freerouting.board.signalintegrity.model;

/**
 * Optional per-layer physical metadata distinguishing {@code ABSENT} ({@code null}) from {@code
 * PRESENT} (finite positive value) without fabricating default physical constants.
 */
public record LayerSpec(
    int index,
    boolean isSignal,
    Double zMm,
    Double conductorThicknessUm,
    Double dielectricGapBelowUm,
    Double relativePermittivityBelow,
    Boolean outerAirExposed) {

  /** Compact constructor validating finite values when present. */
  public LayerSpec {
    requireFiniteIfPresent("zMm", zMm, false);
    requireFiniteIfPresent("conductorThicknessUm", conductorThicknessUm, true);
    requireFiniteIfPresent("dielectricGapBelowUm", dielectricGapBelowUm, true);
    requireFiniteIfPresent("relativePermittivityBelow", relativePermittivityBelow, true);
  }

  /** Creates a geometry-only layer descriptor with all dielectric parameters absent. */
  public static LayerSpec geometryOnly(int index, boolean isSignal, Double zMm) {
    return new LayerSpec(index, isSignal, zMm, null, null, null, null);
  }

  /** Returns {@code true} when vertical Z coordinate is explicitly present. */
  public boolean hasZ() {
    return zMm != null;
  }

  /**
   * Returns {@code true} when dielectric thickness and permittivity below this layer are present.
   */
  public boolean hasDielectricBelow() {
    return dielectricGapBelowUm != null && relativePermittivityBelow != null;
  }

  private static void requireFiniteIfPresent(String field, Double value, boolean mustBePositive) {
    if (value == null) {
      return;
    }
    if (!Double.isFinite(value) || (mustBePositive && value <= 0.0)) {
      throw new IllegalArgumentException(
          field + " must be finite" + (mustBePositive ? " and > 0" : "") + ", got: " + value);
    }
  }
}
