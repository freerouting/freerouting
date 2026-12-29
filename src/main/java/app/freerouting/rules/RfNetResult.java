package app.freerouting.rules;

import java.util.List;

/**
 * Structured RF result for one net. Widths and limits are estimates used before routing. This is
 * not a post-route report.
 *
 * @param netName net name
 * @param className original net-class name
 * @param spec effective frequency, impedance and current
 * @param frequencySource {@code label}, {@code class}, or {@code none}
 * @param impedanceSource {@code label}, {@code class}, or {@code none}
 * @param currentSource {@code label}, {@code class}, or {@code none}
 * @param widthUmByLayer trace width in micrometers for each layer, or empty when unchanged
 * @param achievedOhmByLayer impedance achieved at that width, or {@code null} on a layer
 * @param currentLimitAmpereByLayer estimated current limit, or {@code null} when no current was
 *     given
 * @param minimumWidthForCurrentUm minimum width for the requested current, or {@code null}
 * @param warnings warnings for this net
 */
public record RfNetResult(
    String netName,
    String className,
    RfNetSpec spec,
    String frequencySource,
    String impedanceSource,
    String currentSource,
    double[] widthUmByLayer,
    Double[] achievedOhmByLayer,
    Double[] currentLimitAmpereByLayer,
    Double minimumWidthForCurrentUm,
    List<String> warnings) {

  /** Copies arrays and the warning list so the result stays immutable. */
  public RfNetResult {
    widthUmByLayer = widthUmByLayer == null ? new double[0] : widthUmByLayer.clone();
    achievedOhmByLayer = achievedOhmByLayer == null ? new Double[0] : achievedOhmByLayer.clone();
    currentLimitAmpereByLayer =
        currentLimitAmpereByLayer == null ? new Double[0] : currentLimitAmpereByLayer.clone();
    warnings = warnings == null ? List.of() : List.copyOf(warnings);
  }
}
