package app.freerouting.board.signalintegrity.models;

/** Immutable trace discontinuity score combining acute bends, width neck-downs, and stubs. */
public record DiscontinuityReport(
    int traceId,
    int acuteCornerCount,
    boolean isNeckDown,
    boolean isDanglingStub,
    double severity) {}
