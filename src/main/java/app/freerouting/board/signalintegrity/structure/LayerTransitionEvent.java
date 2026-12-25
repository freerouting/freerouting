package app.freerouting.board.signalintegrity.structure;

/** Immutable summary of a signal via crossing between layers with distinct reference planes. */
public record LayerTransitionEvent(
    int viaId,
    int netNo,
    int fromLayer,
    int toLayer,
    int nearestStitchViaId,
    double nearestStitchDistUnits,
    boolean hasNearbyStitchVia) {}
