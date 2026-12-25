package app.freerouting.board.signalintegrity.structure;

/** Immutable classification of a net group (differential pair hint, geometry pair, or bus). */
public record NetGroupClassification(
    int groupId,
    GroupKind kind,
    int[] netNumbers,
    double meanGapUnits,
    double gapCv,
    double totalOverlapUnits,
    double lengthSkewRatio) {}
