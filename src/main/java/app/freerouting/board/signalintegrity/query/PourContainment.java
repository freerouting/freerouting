package app.freerouting.board.signalintegrity.query;

/** Conservative containment classification for probing raw {@code ConductionArea} copper pours. */
public enum PourContainment {
  /** Point lies outside every raw pour boundary on the target layer. */
  OUTSIDE,
  /** Point lies inside a raw pour boundary and not inside any cutout hole. */
  INSIDE_COPPER,
  /** Point lies inside a cutout/hole of a raw pour boundary. */
  INSIDE_HOLE,
  /** Point lies within the caller-supplied margin of a pour outer boundary or hole edge. */
  NEAR_EDGE
}
