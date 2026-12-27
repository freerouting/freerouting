package app.freerouting.board.signalintegrity.model;

/**
 * Compact immutable spatial summary of a board item with explicit {@code [firstLayer, lastLayer]}
 * span and {@code long} bounds to avoid coordinate wrap and duplicate heavy polygon storage.
 */
public record SpanRecord(
    int itemId,
    ItemKind kind,
    int firstLayer,
    int lastLayer,
    int primaryNetNo,
    int clearanceClass,
    boolean fixed,
    boolean obstacle,
    long minX,
    long minY,
    long maxX,
    long maxY) {

  /** Returns {@code true} if this item's layer span overlaps {@code [queryFirst, queryLast]}. */
  public boolean overlapsSpan(int queryFirst, int queryLast) {
    return BoardCoordSpace.spansOverlap(firstLayer, lastLayer, queryFirst, queryLast);
  }

  /** Returns {@code true} if this item intersects {@code layer}. */
  public boolean intersectsLayer(int layer) {
    return firstLayer <= layer && layer <= lastLayer;
  }

  /** Returns {@code true} if this item's bounding box overlaps the given query box. */
  public boolean overlapsBox(long qMinX, long qMinY, long qMaxX, long qMaxY) {
    return maxX >= qMinX && minX <= qMaxX && maxY >= qMinY && minY <= qMaxY;
  }
}
