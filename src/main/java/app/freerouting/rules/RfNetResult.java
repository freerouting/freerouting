package app.freerouting.rules;

import java.util.List;

/**
 * Structured RF result for one net. Widths, limits and spacing are estimates used before routing.
 * This is not a post-route report.
 *
 * @param netName net name
 * @param className original net-class name
 * @param spec effective entered frequency, impedance, current, power, SWR and peak voltage
 * @param frequencySource {@code label}, {@code class}, or {@code none}
 * @param impedanceSource {@code label}, {@code class}, or {@code none}
 * @param currentSource {@code label}, {@code class}, {@code calculated}, or {@code none}
 * @param powerSource {@code label}, {@code class}, or {@code none}
 * @param swrSource {@code label}, {@code class}, or {@code none}
 * @param voltageSource {@code label}, {@code class}, {@code calculated}, or {@code none}
 * @param currentAmpere resulting RMS current, or {@code null}
 * @param peakVoltageVolt resulting peak voltage, or {@code null}
 * @param widthUmByLayer trace width in micrometers for each layer, or empty when unchanged
 * @param achievedOhmByLayer impedance achieved at that width, or {@code null} on a layer
 * @param currentLimitAmpereByLayer estimated current limit, or {@code null} when no current was
 *     given
 * @param minimumWidthForCurrentUm minimum width for the requested current, or {@code null}
 * @param requiredSpacingMmByLayer required voltage spacing in millimetres, or {@code null}
 * @param clearanceUsedMmByLayer clearance used after setup, in millimetres, or {@code null}
 * @param coplanarByLayer {@code true} when that layer used the coplanar width
 * @param warnings warnings for this net
 */
public record RfNetResult(
    String netName,
    String className,
    RfNetSpec spec,
    String frequencySource,
    String impedanceSource,
    String currentSource,
    String powerSource,
    String swrSource,
    String voltageSource,
    Double currentAmpere,
    Double peakVoltageVolt,
    double[] widthUmByLayer,
    Double[] achievedOhmByLayer,
    Double[] currentLimitAmpereByLayer,
    Double minimumWidthForCurrentUm,
    Double[] requiredSpacingMmByLayer,
    Double[] clearanceUsedMmByLayer,
    boolean[] coplanarByLayer,
    List<String> warnings) {

  /** Copies arrays and the warning list so the result stays immutable. */
  public RfNetResult {
    widthUmByLayer = widthUmByLayer == null ? new double[0] : widthUmByLayer.clone();
    achievedOhmByLayer = achievedOhmByLayer == null ? new Double[0] : achievedOhmByLayer.clone();
    currentLimitAmpereByLayer =
        currentLimitAmpereByLayer == null ? new Double[0] : currentLimitAmpereByLayer.clone();
    requiredSpacingMmByLayer =
        requiredSpacingMmByLayer == null ? new Double[0] : requiredSpacingMmByLayer.clone();
    clearanceUsedMmByLayer =
        clearanceUsedMmByLayer == null ? new Double[0] : clearanceUsedMmByLayer.clone();
    coplanarByLayer = coplanarByLayer == null ? new boolean[0] : coplanarByLayer.clone();
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
  }
}
