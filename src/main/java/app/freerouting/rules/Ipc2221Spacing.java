package app.freerouting.rules;

/**
 * Conductor spacing from peak voltage, using published copies of the IPC-2221B table. The values
 * are in millimetres.
 *
 * <p>The table is meant for DC and low frequency. Breakdown can happen at a lower voltage at RF.
 * This calculation is not a safety certification.
 *
 * <p>A voltage between two rows uses the higher row. Above 500 V the spacing grows by a fixed
 * amount per volt.
 */
public final class Ipc2221Spacing {

  /** Outer-layer surface used by the spacing table. */
  public enum OuterCoating {
    /** Uncoated outer layer, column B2. */
    NONE,
    /** Permanent polymer coating, column B4. Ordinary solder mask is not this coating. */
    POLYMER
  }

  private static final double[] LIMITS_V = {
    15.0, 30.0, 50.0, 100.0, 150.0, 170.0, 250.0, 300.0, 500.0
  };
  private static final double[] B1_MM = {0.05, 0.05, 0.1, 0.1, 0.2, 0.2, 0.2, 0.2, 0.25};
  private static final double[] B2_MM = {0.1, 0.1, 0.6, 0.6, 0.6, 1.25, 1.25, 1.25, 2.5};
  private static final double[] B4_MM = {0.05, 0.05, 0.13, 0.13, 0.4, 0.4, 0.4, 0.4, 0.8};
  private static final double B1_PER_VOLT = 0.0025;
  private static final double B2_PER_VOLT = 0.005;
  private static final double B4_PER_VOLT = 0.00305;

  private Ipc2221Spacing() {}

  /**
   * Spacing in millimetres for {@code peakVoltageVolt} on an inner layer (B1) or on an outer layer
   * with the given coating. A non-positive voltage returns 0.
   */
  public static double spacingMm(double peakVoltageVolt, boolean innerLayer, OuterCoating coating) {
    if (!Double.isFinite(peakVoltageVolt) || peakVoltageVolt <= 0.0) {
      return 0.0;
    }
    double[] column = column(innerLayer, coating);
    double perVolt = perVolt(innerLayer, coating);
    if (peakVoltageVolt > 500.0) {
      return column[column.length - 1] + perVolt * (peakVoltageVolt - 500.0);
    }
    for (int i = 0; i < LIMITS_V.length; i++) {
      if (peakVoltageVolt <= LIMITS_V[i]) {
        return column[i];
      }
    }
    return column[column.length - 1];
  }

  private static double[] column(boolean innerLayer, OuterCoating coating) {
    if (innerLayer) {
      return B1_MM;
    }
    return coating == OuterCoating.POLYMER ? B4_MM : B2_MM;
  }

  private static double perVolt(boolean innerLayer, OuterCoating coating) {
    if (innerLayer) {
      return B1_PER_VOLT;
    }
    return coating == OuterCoating.POLYMER ? B4_PER_VOLT : B2_PER_VOLT;
  }
}
