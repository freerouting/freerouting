package app.freerouting.board.signalintegrity.models;

/** Immutable return-path continuity risk indicator for a via transition or trace near a void. */
public record ReturnPathRisk(
    int itemId,
    int layer,
    boolean crossesSplitPlane,
    boolean nearAntipadWall,
    boolean missingStitchVia,
    double severity,
    DataFidelity fidelity) {}
