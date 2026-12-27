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

  /**
   * Immutable merged cluster of overlapping foreign drill antipads on a pour-bearing layer,
   * representing a potential virtual plane slot or narrow return-current neck.
   */
  public record AntipadWall(
      int layer,
      int clusterId,
      int[] drillItemIds,
      long minX,
      long minY,
      long maxX,
      long maxY,
      int drillCount) {}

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

  /** Immutable classification of a net group (differential pair hint, geometry pair, or bus). */
  public record NetGroupClassification(
      int groupId,
      GroupKind kind,
      int[] netNumbers,
      double meanGapUnits,
      double gapCv,
      double totalOverlapUnits,
      double lengthSkewRatio) {}

  /** Layer-span classification of a drilled via. */
  public enum ViaKind {
    /** Spans from top layer {@code 0} to bottom layer {@code layerCount - 1}. */
    THROUGH_HOLE,
    /** Touches one outer layer ({@code 0} or {@code layerCount - 1}) and ends on an inner layer. */
    BLIND,
    /** Spans strictly inner layers (neither outer layer). */
    BURIED,
    /**
     * Single-layer transition (adjacent layers only, e.g., {@code lastLayer - firstLayer == 1}).
     */
    MICROVIA
  }

  /**
   * Immutable structural classification of a single via including active span vs. dangling stub
   * layers, stacked/staggered chain membership, and nearest same-net stitching via.
   *
   * <p>{@code stubLengthMm} is {@code null} when layer Z metadata is absent.
   */
  public record ViaClassification(
      int itemId,
      ViaKind kind,
      int netNo,
      int firstLayer,
      int lastLayer,
      int minActiveLayer,
      int maxActiveLayer,
      int upperStubLayers,
      int lowerStubLayers,
      Double stubLengthMm,
      int chainId,
      int nearestStitchViaId,
      double nearestStitchDistUnits) {}

  /**
   * Immutable pair of distinct-net vias within a bounded radius sharing overlapping layer spans.
   */
  public record ForeignViaPair(
      int firstViaId,
      int secondViaId,
      int firstNetNo,
      int secondNetNo,
      int overlapStartLayer,
      int overlapEndLayer,
      double centerDistUnits) {}

  /** Immutable summary of a signal via crossing between layers with distinct reference planes. */
  public record LayerTransitionEvent(
      int viaId,
      int netNo,
      int fromLayer,
      int toLayer,
      int nearestStitchViaId,
      double nearestStitchDistUnits,
      boolean hasNearbyStitchVia) {}

  /**
   * Compact immutable trace-topology feature summary for downstream Tier 2-4 rules.
   *
   * <p>Uses primitive ID/index arrays to keep heap footprint small and avoid boxing overhead.
   */
  public record TraceTopologySummary(
      int[] danglingStubTraceIds,
      int[] acuteCornerTraceIds,
      int[] acuteCornerIndices,
      int[] neckDownTraceIds,
      int parallelSpanCount) {}

  /** Compact constructor normalizing null arrays to empty arrays for safe downstream reads. */
  public StructuralContext {
    planesByLayer = planesByLayer != null ? planesByLayer : new PlaneCandidate[0];
    antipadWalls = antipadWalls != null ? antipadWalls : new AntipadWall[0];
    netGroups = netGroups != null ? netGroups : new NetGroupClassification[0];
    vias = vias != null ? vias : new ViaClassification[0];
    sharedSpanViaPairs = sharedSpanViaPairs != null ? sharedSpanViaPairs : new ForeignViaPair[0];
    layerTransitions = layerTransitions != null ? layerTransitions : new LayerTransitionEvent[0];
    topology =
        topology != null
            ? topology
            : new TraceTopologySummary(new int[0], new int[0], new int[0], new int[0], 0);
  }

  /** Returns {@code true} when {@code layer} is classified as a reference-plane candidate. */
  public boolean isReferencePlaneLayer(int layer) {
    if (layer < 0 || layer >= planesByLayer.length || planesByLayer[layer] == null) {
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
