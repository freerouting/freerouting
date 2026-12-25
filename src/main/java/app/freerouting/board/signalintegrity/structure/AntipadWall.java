package app.freerouting.board.signalintegrity.structure;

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
