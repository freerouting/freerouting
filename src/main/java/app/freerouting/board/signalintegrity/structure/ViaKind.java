package app.freerouting.board.signalintegrity.structure;

/** Layer-span classification of a drilled via. */
public enum ViaKind {
  /** Spans from top layer {@code 0} to bottom layer {@code layerCount - 1}. */
  THROUGH_HOLE,
  /** Touches one outer layer ({@code 0} or {@code layerCount - 1}) and ends on an inner layer. */
  BLIND,
  /** Spans strictly inner layers (neither outer layer). */
  BURIED,
  /** Single-layer transition (adjacent layers only, e.g., {@code lastLayer - firstLayer == 1}). */
  MICROVIA
}
