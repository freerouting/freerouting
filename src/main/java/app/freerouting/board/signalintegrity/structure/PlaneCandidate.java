package app.freerouting.board.signalintegrity.structure;

/**
 * Immutable per-layer reference-plane candidate summary derived purely from copper geometry.
 *
 * <p>When {@link #maxIslandCount} is {@code -1}, island fracture info was not evaluated
 * (lazy/absent state).
 */
public record PlaneCandidate(
    int layer,
    PlaneStatus status,
    double coverageRatio,
    double traceDensity,
    int pourCount,
    int maxIslandCount,
    double confidence) {}
