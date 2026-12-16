package app.freerouting.core;

/**
 * The different stages a routing job can be in.
 *
 * <p>Planned pipeline order: {@code FANOUT -> ROUTING -> OPTIMIZATION -> VIA_DEMOTION ->
 * LENGTH_TUNING -> SIGNAL_INTEGRITY}.
 */
public enum RoutingStage {
  /** The job hasn't started yet or has returned to idle. */
  IDLE,
  /** Dense SMD/BGA escape routing before main autorouting. */
  FANOUT,
  /** The board is currently being processed by the auto-router. */
  ROUTING,
  /** The board is routed, and it is currently being geometrically optimized. */
  OPTIMIZATION,
  /** Post-route replacement of blind/buried vias with lower-cost through-hole vias. */
  VIA_DEMOTION,
  /** Post-route serpentine/accordion length and differential-pair skew tuning. */
  LENGTH_TUNING,
  /** Post-route signal-integrity and manufacturing-margin polish (e.g., trace spreading). */
  SIGNAL_INTEGRITY
}
