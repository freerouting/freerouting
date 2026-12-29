package app.freerouting.rules;

import app.freerouting.board.model.structure.LayerStructure;
import java.io.Serializable;
import java.util.List;
import java.util.Objects;

/**
 * Physical PCB stackup assumption used by {@link ImpedanceSolver} when translating target
 * impedances (e.g. {@code 90 Ω} USB or {@code 100 Ω} Ethernet) into trace width and coupled gap.
 *
 * @param name display label for UI presets
 * @param dielectricHeightUm dielectric thickness from the signal trace to the reference plane, in
 *     micrometers. Copper thickness is not included.
 * @param er relative permittivity (dielectric constant, e.g. 4.4 for standard FR-4)
 * @param copperThicknessUm conductor thickness in micrometers (e.g. 35 µm for 1 oz copper)
 * @param lossTangent dielectric loss tangent, or {@code null} when unknown
 */
public record StackupProfile(
    String name, double dielectricHeightUm, double er, double copperThicknessUm, Double lossTangent)
    implements Serializable {

  public static final StackupProfile TWO_LAYER_FR4 =
      new StackupProfile("2-Layer Standard FR-4 (H=1.55mm, Er=4.4, 1oz)", 1550.0, 4.4, 35.0, 0.02);

  public static final StackupProfile FOUR_LAYER_FR4 =
      new StackupProfile("4-Layer Standard FR-4 (H=0.20mm, Er=4.4, 1oz)", 200.0, 4.4, 35.0, 0.02);

  public static final StackupProfile SIX_LAYER_HIGH_SPEED =
      new StackupProfile("6-Layer High-Speed FR-4 (H=0.12mm, Er=4.2, 1oz)", 120.0, 4.2, 35.0, 0.02);

  /** Compatibility constructor for callers that do not carry a loss tangent. */
  public StackupProfile(
      String name, double dielectricHeightUm, double er, double copperThicknessUm) {
    this(name, dielectricHeightUm, er, copperThicknessUm, null);
  }

  /** Validates physical bounds on construction. */
  public StackupProfile {
    Objects.requireNonNull(name, "name cannot be null");
    if (!Double.isFinite(dielectricHeightUm) || dielectricHeightUm <= 0.0) {
      throw new IllegalArgumentException(
          "dielectricHeightUm must be finite and positive: " + dielectricHeightUm);
    }
    if (!Double.isFinite(er) || er < 1.0) {
      throw new IllegalArgumentException("er must be finite and >= 1.0: " + er);
    }
    if (!Double.isFinite(copperThicknessUm) || copperThicknessUm <= 0.0) {
      throw new IllegalArgumentException(
          "copperThicknessUm must be finite and positive: " + copperThicknessUm);
    }
    if (lossTangent != null && (!Double.isFinite(lossTangent) || lossTangent < 0.0)) {
      throw new IllegalArgumentException(
          "lossTangent must be finite and non-negative: " + lossTangent);
    }
  }

  /** Returns the built-in stackup presets ordered with the recommended 4-layer default first. */
  public static List<StackupProfile> presets() {
    return List.of(FOUR_LAYER_FR4, TWO_LAYER_FR4, SIX_LAYER_HIGH_SPEED);
  }

  /**
   * Selects a sensible default stackup preset based on the board's layer count and optional Z
   * coordinates.
   *
   * <p>When copper-layer Z positions are known, the dielectric height is the centre-to-centre
   * spacing minus the assumed 35 µm copper thickness of each neighbouring foil, so the solver
   * receives dielectric thickness rather than copper-centre spacing. Relative permittivity 4.4 and
   * 35 µm copper remain assumptions of this fallback.
   */
  public static StackupProfile inferDefault(LayerStructure layerStructure) {
    if (layerStructure == null || layerStructure.layers == null) {
      return TWO_LAYER_FR4;
    }
    if (layerStructure.layers.length >= 2) {
      var l0 = layerStructure.layers[0];
      var l1 = layerStructure.layers[1];
      if (l0 != null && l1 != null && l0.zMm != null && l1.zMm != null) {
        double centreSpacingUm = Math.abs(l1.zMm - l0.zMm) * 1000.0;
        double dielectricUm = centreSpacingUm - 35.0;
        if (dielectricUm >= 30.0 && dielectricUm <= 2000.0) {
          return new StackupProfile(
              String.format(
                  java.util.Locale.ROOT,
                  "Board Stackup (H=%.2fmm, Er=4.4, 1oz)",
                  dielectricUm / 1000.0),
              dielectricUm,
              4.4,
              35.0,
              0.02);
        }
      }
    }
    if (layerStructure.layers.length <= 2) {
      return TWO_LAYER_FR4;
    }
    if (layerStructure.layers.length >= 6) {
      return SIX_LAYER_HIGH_SPEED;
    }
    return FOUR_LAYER_FR4;
  }

  /** One-line summary of the assumed height, permittivity and copper thickness. */
  public String assumedValuesSummary() {
    return String.format(
        java.util.Locale.ROOT,
        "H=%.3f mm, er=%.2f, copper=%.0f um",
        dielectricHeightUm / 1000.0,
        er,
        copperThicknessUm);
  }

  @Override
  public String toString() {
    return name;
  }
}
