package app.freerouting.rules;

/**
 * Estimates the RMS current a trace can carry. The result is an approximation, not a thermal
 * measurement.
 *
 * <p>The DC limit is IPC-2221 for an outer layer: {@code I = 0.048 * dT^0.44 * A^0.725}, with
 * {@code A} in square mils. At RF the estimate uses a conservative single-sided skin-effect
 * thickness {@code t_eff = d * (1 - exp(-t / d))} and scales the DC current by {@code sqrt(t_eff /
 * t)}. Copper resistivity is {@code 1.72e-8} ohm metre.
 *
 * <p>The estimate leaves out dielectric loss, standing waves (the caller must supply the worst-case
 * current) and the better cooling of aluminium-core boards.
 */
public final class RfCurrentEstimator {

  /** Copper resistivity in ohm metre. */
  public static final double COPPER_RESISTIVITY_OHM_M = 1.72e-8;

  private static final double MU0 = 4.0e-7 * Math.PI;
  private static final double UM_PER_MIL = 25.4;

  private RfCurrentEstimator() {}

  /**
   * Current estimate for one trace.
   *
   * @param dcLimitAmpere IPC-2221 DC limit
   * @param rfLimitAmpere RF limit, or the DC limit when frequency is absent
   * @param minimumWidthUm width needed for the requested current, or {@code null} when no current
   *     was requested
   * @param skinEffectIncluded {@code true} when a frequency was used
   * @param detail short explanation of the estimate
   */
  public record Estimate(
      double dcLimitAmpere,
      double rfLimitAmpere,
      Double minimumWidthUm,
      boolean skinEffectIncluded,
      String detail) {}

  /** Skin depth of copper in micrometers at {@code frequencyHz}. */
  public static double skinDepthUm(double frequencyHz) {
    if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
      throw new IllegalArgumentException("frequencyHz must be positive: " + frequencyHz);
    }
    double depthM = Math.sqrt(COPPER_RESISTIVITY_OHM_M / (Math.PI * frequencyHz * MU0));
    return depthM * 1.0e6;
  }

  /**
   * Estimates the current limit of a trace and, when {@code requestedCurrentA} is set, the minimum
   * width for that current.
   */
  public static Estimate estimate(
      double widthUm,
      double copperThicknessUm,
      Double frequencyHz,
      double temperatureRiseC,
      Double requestedCurrentA) {
    double dc = dcLimitAmpere(widthUm, copperThicknessUm, temperatureRiseC);
    boolean skin = frequencyHz != null && Double.isFinite(frequencyHz) && frequencyHz > 0.0;
    double limit = dc;
    String detail;
    if (skin) {
      double depthUm = skinDepthUm(frequencyHz);
      double teff = depthUm * (1.0 - Math.exp(-copperThicknessUm / depthUm));
      limit = dc * Math.sqrt(teff / copperThicknessUm);
      detail =
          "estimate includes a conservative single-sided skin-effect thickness; dielectric loss,"
              + " standing waves and aluminium-core cooling are not included";
    } else {
      detail =
          "estimate is the IPC-2221 DC limit; skin effect was not included because no frequency"
              + " was given; dielectric loss, standing waves and aluminium-core cooling are not"
              + " included";
    }
    Double minimumWidth = null;
    if (requestedCurrentA != null
        && Double.isFinite(requestedCurrentA)
        && requestedCurrentA > 0.0) {
      minimumWidth =
          minimumWidthUm(requestedCurrentA, copperThicknessUm, frequencyHz, temperatureRiseC, skin);
    }
    return new Estimate(dc, limit, minimumWidth, skin, detail);
  }

  static double dcLimitAmpere(double widthUm, double copperThicknessUm, double temperatureRiseC) {
    double areaMil2 = (widthUm / UM_PER_MIL) * (copperThicknessUm / UM_PER_MIL);
    return 0.048 * Math.pow(temperatureRiseC, 0.44) * Math.pow(areaMil2, 0.725);
  }

  private static double minimumWidthUm(
      double currentA,
      double copperThicknessUm,
      Double frequencyHz,
      double temperatureRiseC,
      boolean skin) {
    double dcCurrent = currentA;
    if (skin) {
      double depthUm = skinDepthUm(frequencyHz);
      double teff = depthUm * (1.0 - Math.exp(-copperThicknessUm / depthUm));
      dcCurrent = currentA / Math.sqrt(teff / copperThicknessUm);
    }
    double k = 0.048 * Math.pow(temperatureRiseC, 0.44);
    double areaMil2 = Math.pow(dcCurrent / k, 1.0 / 0.725);
    double thicknessMil = copperThicknessUm / UM_PER_MIL;
    return (areaMil2 / thicknessMil) * UM_PER_MIL;
  }
}
