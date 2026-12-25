package app.freerouting.board.signalintegrity.structure;

/**
 * Immutable Tier 1 structural classification snapshot derived from a single board state.
 *
 * <p>Retains zero references to {@code BasicBoard}, {@code Item}, or {@code ConductionArea}, so it
 * is safe to share read-only across worker threads once constructed.
 */
public record StructuralContext(
    long boardRevisionAtBuild,
    long buildNanos,
    PlaneCandidate[] planesByLayer,
    AntipadWall[] antipadWalls,
    NetGroupClassification[] netGroups,
    ViaClassification[] vias,
    ForeignViaPair[] sharedSpanViaPairs,
    LayerTransitionEvent[] layerTransitions,
    TraceTopologySummary topology) {

  /** Returns {@code true} when {@code layer} is classified as a reference-plane candidate. */
  public boolean isReferencePlaneLayer(int layer) {
    if (layer < 0 || layer >= planesByLayer.length) {
      return false;
    }
    PlaneStatus status = planesByLayer[layer].status();
    return status == PlaneStatus.CANDIDATE || status == PlaneStatus.SPLIT_CANDIDATE;
  }

  /** Returns {@code true} when the cached context matches {@code currentRevision}. */
  public boolean isCurrentForRevision(long currentRevision) {
    return this.boardRevisionAtBuild == currentRevision;
  }
}
