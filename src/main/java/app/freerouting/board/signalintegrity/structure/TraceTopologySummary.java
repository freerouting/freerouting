package app.freerouting.board.signalintegrity.structure;

/**
 * Compact immutable trace-topology feature summary for downstream Tier 2–4 rules.
 *
 * <p>Uses primitive ID/index arrays to keep heap footprint small and avoid boxing overhead.
 */
public record TraceTopologySummary(
    int[] danglingStubTraceIds,
    int[] acuteCornerTraceIds,
    int[] acuteCornerIndices,
    int[] neckDownTraceIds,
    int parallelSpanCount) {}
