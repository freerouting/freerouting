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
 * @param dielectricHeightUm distance from signal trace to nearest reference plane in micrometers
 * @param er relative permittivity (dielectric constant, e.g. 4.4 for standard FR-4)
 * @param copperThicknessUm conductor thickness in micrometers (e.g. 35 µm for 1 oz copper)
 */
public record StackupProfile(
    String name, double dielectricHeightUm, double er, double copperThicknessUm)
    implements Serializable {

  public static final StackupProfile TWO_LAYER_FR4 =
      new StackupProfile("2-Layer Standard FR-4 (H=1.55mm, Er=4.4, 1oz)", 1550.0, 4.4, 35.0);

  public static final StackupProfile FOUR_LAYER_FR4 =
      new StackupProfile("4-Layer Standard FR-4 (H=0.20mm, Er=4.4, 1oz)", 200.0, 4.4, 35.0);

  public static final StackupProfile SIX_LAYER_HIGH_SPEED =
      new StackupProfile("6-Layer High-Speed FR-4 (H=0.12mm, Er=4.2, 1oz)", 120.0, 4.2, 35.0);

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
  }

  /** Returns the built-in stackup presets ordered with the recommended 4-layer default first. */
  public static List<StackupProfile> presets() {
    return List.of(FOUR_LAYER_FR4, TWO_LAYER_FR4, SIX_LAYER_HIGH_SPEED);
  }

  /**
   * Selects a sensible default stackup preset based on the board's layer count and optional Z
   * coordinates.
   */
  public static StackupProfile inferDefault(LayerStructure layerStructure) {
    if (layerStructure == null
        || layerStructure.layers == null
        || layerStructure.layers.length <= 2) {
      return TWO_LAYER_FR4;
    }
    // TODO: Check explicit zMm spacing before the >= 6-layer shortcut so 6+ layer boards with
    // (z_mm ...) data use their actual dielectric height instead of SIX_LAYER_HIGH_SPEED.
    if (layerStructure.layers.length >= 6) {
      return SIX_LAYER_HIGH_SPEED;
    }
    // Check if explicit zMm spacing between layers 0 and 1 exists and is reasonable.
    var l0 = layerStructure.layers[0];
    var l1 = layerStructure.layers[1];
    if (l0 != null && l1 != null && l0.zMm != null && l1.zMm != null) {
      double deltaUm = Math.abs(l1.zMm - l0.zMm) * 1000.0;
      if (deltaUm >= 30.0 && deltaUm <= 2000.0) {
        return new StackupProfile(
            String.format(
                java.util.Locale.ROOT, "Board Stackup (H=%.2fmm, Er=4.4, 1oz)", deltaUm / 1000.0),
            deltaUm,
            4.4,
            35.0);
      }
    }
    return FOUR_LAYER_FR4;
  }

  @Override
  public String toString() {
    return name;
  }
}
