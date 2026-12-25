package app.freerouting.board.signalintegrity.structure;

/** Structural provenance and classification for net groupings. */
public enum GroupKind {
  /** Group supplied externally via {@code NetGroupingPort} (e.g., differential-pair detector). */
  CONFIRMED_HINT,
  /** Two-net group inferred purely from sustained parallel low-skew, narrow-gap co-routing. */
  GEOMETRY_PAIR_CANDIDATE,
  /** Three or more nets co-routed in parallel across a shared bus corridor. */
  PARALLEL_BUS,
  /** Single ungrouped net. */
  SINGLE
}
