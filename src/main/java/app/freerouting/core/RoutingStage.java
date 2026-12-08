package app.freerouting.core;

/** The different stages a routing job can be in. */
public enum RoutingStage {
  IDLE, // The job hasn't started yet
  ROUTING, // The board is currently being processed by the auto-router
  OPTIMIZATION, // The board is routed, and it is currently being optimized
  LENGTH_TUNING // Post-route length equalization and differential pair skew tuning
}
