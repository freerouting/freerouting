package app.freerouting.rules;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Physical copper and dielectric stack of a board, independent of any file format.
 *
 * <p>Dielectric height for a signal layer is the insulating thickness to the nearest copper layer,
 * which is treated as the reference plane. That nearest-copper choice is an assumption: a signal
 * neighbour is used as the plane when no dedicated plane is marked. Inner layers with copper on
 * both sides are stripline and are reported as unsupported because {@link ImpedanceSolver} is
 * microstrip only. A metal base such as aluminium is not treated as a dielectric.
 */
public final class BoardPhysicalStackup implements Serializable {

  private static final long serialVersionUID = 1L;

  /** Assumed relative permittivity when a dielectric sheet omits {@code epsilon_r}. */
  public static final double DEFAULT_ER = 4.4;

  /** Assumed copper thickness in micrometers when a copper layer omits thickness. */
  public static final double DEFAULT_COPPER_THICKNESS_UM = 35.0;

  /** One copper foil. Thickness is in micrometers. */
  public record CopperLayer(String name, double thicknessUm) implements Serializable {}

  /** One dielectric sheet. Thickness is in micrometers. */
  public record DielectricSublayer(
      double thicknessUm, String material, Double epsilonR, Double lossTangent)
      implements Serializable {}

  /** One dielectric layer, possibly made of several stacked sheets. */
  public record DielectricLayer(String name, String type, List<DielectricSublayer> sublayers)
      implements Serializable {
    /** Copies the sheet list so the layer stays immutable. */
    public DielectricLayer {
      sublayers = sublayers == null ? List.of() : List.copyOf(sublayers);
    }

    /** Sum of the sheet thicknesses, ignoring non-positive values. */
    public double totalThicknessUm() {
      double sum = 0.0;
      for (DielectricSublayer sublayer : sublayers) {
        if (sublayer != null && sublayer.thicknessUm() > 0.0) {
          sum += sublayer.thicknessUm();
        }
      }
      return sum;
    }
  }

  /** Transmission-line class of one copper layer for the current solver. */
  public enum LineKind implements Serializable {
    MICROSTRIP,
    STRIPLINE,
    UNSUPPORTED
  }

  /**
   * Impedance view of one copper layer.
   *
   * @param layerName copper layer name
   * @param kind microstrip, stripline, or otherwise unsupported
   * @param profile microstrip inputs when {@code kind} is {@link LineKind#MICROSTRIP}
   * @param assumedEr true when at least one sheet used the default permittivity
   * @param detail human-readable reason or assumption
   */
  public record LayerProfile(
      String layerName, LineKind kind, StackupProfile profile, boolean assumedEr, String detail)
      implements Serializable {}

  private final List<CopperLayer> copperLayers;
  private final List<DielectricLayer> dielectricLayers;

  /** Creates a stackup from copper layers and the dielectric layers between them. */
  public BoardPhysicalStackup(
      List<CopperLayer> copperLayers, List<DielectricLayer> dielectricLayers) {
    this.copperLayers = copperLayers == null ? List.of() : List.copyOf(copperLayers);
    this.dielectricLayers = dielectricLayers == null ? List.of() : List.copyOf(dielectricLayers);
  }

  /** Copper layers from top to bottom. */
  public List<CopperLayer> copperLayers() {
    return copperLayers;
  }

  /** Dielectric layers from top to bottom. */
  public List<DielectricLayer> dielectricLayers() {
    return dielectricLayers;
  }

  /** Returns {@code true} when at least one copper layer is known. */
  public boolean isPresent() {
    return !copperLayers.isEmpty();
  }

  /**
   * Builds the impedance profile of {@code layerName}. Missing thickness or a metal sheet yields
   * {@link LineKind#UNSUPPORTED} rather than an exception.
   */
  public LayerProfile profileForLayer(String layerName) {
    int index = copperIndex(layerName);
    if (index < 0) {
      return unsupported(layerName, "copper layer is not in the physical stackup");
    }
    if (copperLayers.size() == 1) {
      return microstripFromDielectric(layerName, dielectricBelowSingleCopper(), index);
    }
    boolean hasCopperAbove = index > 0;
    boolean hasCopperBelow = index < copperLayers.size() - 1;
    if (hasCopperAbove && hasCopperBelow) {
      return new LayerProfile(
          layerName,
          LineKind.STRIPLINE,
          null,
          false,
          "inner layer " + layerName + " is stripline; the current solver is microstrip only");
    }
    DielectricLayer dielectric =
        index == 0 ? dielectricBelowOuter(0) : dielectricBelowOuter(index - 1);
    return microstripFromDielectric(layerName, dielectric, index);
  }

  /**
   * Outer-layer microstrip profile preferred for solvers that still take one stackup. Inner
   * stripline layers are skipped.
   */
  public LayerProfile preferredMicrostripProfile() {
    for (CopperLayer copper : copperLayers) {
      LayerProfile profile = profileForLayer(copper.name());
      if (profile.kind() == LineKind.MICROSTRIP && profile.profile() != null) {
        return profile;
      }
    }
    if (!copperLayers.isEmpty()) {
      return profileForLayer(copperLayers.get(0).name());
    }
    return unsupported(null, "physical stackup has no copper layer");
  }

  /** Profiles of every copper layer, in stack order. */
  public List<LayerProfile> layerProfiles() {
    List<LayerProfile> profiles = new ArrayList<>(copperLayers.size());
    for (CopperLayer copper : copperLayers) {
      profiles.add(profileForLayer(copper.name()));
    }
    return profiles;
  }

  private LayerProfile microstripFromDielectric(
      String layerName, DielectricLayer dielectric, int copperIndex) {
    if (dielectric == null || dielectric.totalThicknessUm() <= 0.0) {
      return unsupported(layerName, "dielectric thickness is missing for " + layerName);
    }
    EquivalentDielectric equivalent = equivalentDielectric(dielectric);
    if (equivalent == null) {
      return unsupported(
          layerName, "no usable dielectric remains under " + layerName + " after metal sheets");
    }
    CopperLayer copper = copperLayers.get(copperIndex);
    double copperUm =
        copper.thicknessUm() > 0.0 ? copper.thicknessUm() : DEFAULT_COPPER_THICKNESS_UM;
    String name =
        String.format(
            Locale.ROOT,
            "Board stackup %s (H=%.3fmm, Er=%.2f, T=%.0fum)",
            layerName,
            equivalent.thicknessUm / 1000.0,
            equivalent.er,
            copperUm);
    StackupProfile profile =
        new StackupProfile(
            name, equivalent.thicknessUm, equivalent.er, copperUm, equivalent.lossTangent);
    String detail =
        "microstrip on " + layerName + "; nearest copper is assumed to be the reference plane";
    if (equivalent.assumedEr) {
      detail += String.format(Locale.ROOT, "; default er=%.1f used", DEFAULT_ER);
    }
    return new LayerProfile(layerName, LineKind.MICROSTRIP, profile, equivalent.assumedEr, detail);
  }

  private DielectricLayer dielectricBelowSingleCopper() {
    if (dielectricLayers.isEmpty()) {
      return null;
    }
    return dielectricLayers.get(0);
  }

  private DielectricLayer dielectricBelowOuter(int dielectricIndex) {
    if (dielectricIndex < 0 || dielectricIndex >= dielectricLayers.size()) {
      return null;
    }
    return dielectricLayers.get(dielectricIndex);
  }

  private int copperIndex(String layerName) {
    if (layerName == null) {
      return -1;
    }
    for (int i = 0; i < copperLayers.size(); i++) {
      if (layerName.equals(copperLayers.get(i).name())) {
        return i;
      }
    }
    return -1;
  }

  private static LayerProfile unsupported(String layerName, String detail) {
    return new LayerProfile(layerName, LineKind.UNSUPPORTED, null, false, detail);
  }

  /**
   * Series-capacitance equivalent of stacked sheets: {@code er_eff = sum(h_i) / sum(h_i / er_i)}.
   * Sheets whose material is aluminium are skipped.
   */
  static EquivalentDielectric equivalentDielectric(DielectricLayer dielectric) {
    Objects.requireNonNull(dielectric, "dielectric");
    double thickness = 0.0;
    double thicknessOverEr = 0.0;
    double lossWeighted = 0.0;
    boolean assumedEr = false;
    boolean anyLoss = false;
    for (DielectricSublayer sublayer : dielectric.sublayers()) {
      if (sublayer == null || sublayer.thicknessUm() <= 0.0 || isMetalBase(sublayer.material())) {
        continue;
      }
      double er = sublayer.epsilonR() != null ? sublayer.epsilonR() : DEFAULT_ER;
      if (sublayer.epsilonR() == null) {
        assumedEr = true;
      }
      if (er < 1.0) {
        continue;
      }
      thickness += sublayer.thicknessUm();
      thicknessOverEr += sublayer.thicknessUm() / er;
      if (sublayer.lossTangent() != null) {
        lossWeighted += sublayer.thicknessUm() * sublayer.lossTangent();
        anyLoss = true;
      }
    }
    if (thickness <= 0.0 || thicknessOverEr <= 0.0) {
      return null;
    }
    Double loss = anyLoss ? lossWeighted / thickness : null;
    return new EquivalentDielectric(thickness, thickness / thicknessOverEr, loss, assumedEr);
  }

  static boolean isMetalBase(String material) {
    if (material == null || material.isBlank()) {
      return false;
    }
    String normalized = material.toLowerCase(Locale.ROOT);
    return normalized.contains("aluminium")
        || normalized.contains("aluminum")
        || normalized.equals("al")
        || normalized.contains("ims");
  }

  record EquivalentDielectric(
      double thicknessUm, double er, Double lossTangent, boolean assumedEr) {}
}
