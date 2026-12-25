package app.freerouting.board.signalintegrity.models;

/** Explicit data fidelity state distinguishing calibrated physical units from fallbacks. */
public enum DataFidelity {
  /** Computed from explicit finite physical stackup and/or Z metadata. */
  CALIBRATED,
  /** Dimensionless or geometry-normalized relative indicator (missing dielectric/Z data). */
  RELATIVE_FALLBACK,
  /** Required input was null, missing, or invalid; no physical value fabricated. */
  UNAVAILABLE
}
