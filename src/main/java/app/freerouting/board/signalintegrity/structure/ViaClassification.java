package app.freerouting.board.signalintegrity.structure;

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
