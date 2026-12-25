package app.freerouting.board.signalintegrity.structure;

/** Semantics-free classification of whether a board layer plausibly acts as a reference plane. */
public enum PlaneStatus {
  /** Layer has dominant contiguous copper pour coverage with low competing routing density. */
  CANDIDATE,
  /** Layer carries substantial pour coverage, but split/fractured into multiple islands. */
  SPLIT_CANDIDATE,
  /** Layer has no copper pours (e.g., signal-only or 2-layer pour-free boards). */
  NONE,
  /** Layer carries pours whose reference suitability cannot be established reliably. */
  UNKNOWN
}
