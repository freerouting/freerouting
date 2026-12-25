package app.freerouting.board.signalintegrity.structure;

/** Immutable pair of distinct-net vias within a bounded radius sharing overlapping layer spans. */
public record ForeignViaPair(
    int firstViaId,
    int secondViaId,
    int firstNetNo,
    int secondNetNo,
    int overlapStartLayer,
    int overlapEndLayer,
    double centerDistUnits) {}
