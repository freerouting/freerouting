package app.freerouting.rules;

import java.util.List;

/**
 * Copper geometry used to measure one RF chain. Coordinates and sizes are millimetres. The
 * measurement does not read files.
 */
public final class RfMeasuredGeometry {

  private RfMeasuredGeometry() {}

  /** One copper pad. {@code id} is {@code REF.PAD}. */
  public record Pad(
      String ref,
      String number,
      String net,
      double xMm,
      double yMm,
      double sizeXMm,
      double sizeYMm) {
    /** Pad name used by the measuring definitions. */
    public String id() {
      return ref + "." + number;
    }
  }

  /** One footprint and the pads that belong to it. */
  public record Footprint(String ref, List<Pad> pads) {}

  /**
   * One track centre-line. A straight track has a {@code null} mid point. An arc stores the mid
   * point of the arc.
   */
  public record Track(
      double x1Mm,
      double y1Mm,
      Double midXMm,
      Double midYMm,
      double x2Mm,
      double y2Mm,
      double widthMm,
      String layer,
      String net) {}

  /** One via. {@code sizeMm} is the copper diameter. */
  public record Via(double xMm, double yMm, double sizeMm, String net) {}

  /** One zone outline. Keepouts are not copper. */
  public record Zone(String net, List<double[]> outlineMm, boolean keepout) {}

  /** Stackup values used for impedance. */
  public record Stackup(
      String source, double dielectricHeightMm, Double epsilonR, Double copperThicknessMm) {}

  /** Board copper and stackup. */
  public record Board(
      List<Pad> pads,
      List<Footprint> footprints,
      List<Track> tracks,
      List<Via> vias,
      List<Zone> zones,
      Stackup stackup) {}
}
