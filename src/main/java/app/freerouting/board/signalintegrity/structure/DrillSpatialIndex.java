package app.freerouting.board.signalintegrity.structure;

import java.util.Arrays;

/**
 * Compact, bounded 2D grid bucket index over drilled items ({@code Via}/{@code Pin}) using flat
 * primitive linked-list arrays for {@code O(1)} average neighbor queries without {@code O(V^2)}
 * scans or boxed collections.
 *
 * <p><b>Known scaling caveat:</b> Because the uniform grid is capped at {@value #MAX_BUCKET_DIM}
 * cells per axis over the full board bounding box, a very tight BGA cluster on a physically huge
 * board (or a distant outlier item) can map many drills into the same 1–2 buckets, degrading local
 * lookup toward {@code O(V^2)}. Acceptable for Tier 1; a hierarchical index can replace this in a
 * later tier if dense-outlier boards show measurable build time.
 */
final class DrillSpatialIndex {

  /** Hard per-axis bucket cap to guarantee bounded memory even on huge sparse boards. */
  static final int MAX_BUCKET_DIM = 256;

  private final int width;
  private final int height;
  private final long originX;
  private final long originY;
  private final double cellSize;
  private final int[] head;
  private final int[] next;
  private final int count;

  DrillSpatialIndex(
      long[] cx,
      long[] cy,
      long originX,
      long originY,
      long maxX,
      long maxY,
      double targetCellSize) {
    this.count = cx.length;
    this.originX = originX;
    this.originY = originY;
    long spanX = Math.max(1L, maxX - originX);
    long spanY = Math.max(1L, maxY - originY);
    double cell = (Double.isFinite(targetCellSize) && targetCellSize > 0.0) ? targetCellSize : 1.0;

    long w = Math.max(1L, Math.min(MAX_BUCKET_DIM, (long) Math.ceil(spanX / cell)));
    long h = Math.max(1L, Math.min(MAX_BUCKET_DIM, (long) Math.ceil(spanY / cell)));
    double effectiveCellX = (double) spanX / w;
    double effectiveCellY = (double) spanY / h;
    this.cellSize = Math.max(1.0, Math.max(effectiveCellX, effectiveCellY));
    this.width =
        (int) Math.max(1L, Math.min(MAX_BUCKET_DIM, (long) Math.ceil(spanX / this.cellSize)));
    this.height =
        (int) Math.max(1L, Math.min(MAX_BUCKET_DIM, (long) Math.ceil(spanY / this.cellSize)));

    this.head = new int[this.width * this.height];
    Arrays.fill(this.head, -1);
    this.next = new int[this.count];

    for (int i = 0; i < this.count; i++) {
      int bucket = bucketOf(cellX(cx[i]), cellY(cy[i]));
      this.next[i] = this.head[bucket];
      this.head[bucket] = i;
    }
  }

  /**
   * Collects candidate drill indices within {@code radius} of {@code (x, y)} into caller-owned
   * {@code outIndices}. Returns the number of candidates written (bounded by {@code
   * outIndices.length}).
   */
  int queryRadius(long x, long y, double radius, int[] outIndices) {
    if (this.count == 0 || outIndices.length == 0) {
      return 0;
    }
    int minCx = cellX((long) Math.floor(x - radius));
    int maxCx = cellX((long) Math.ceil(x + radius));
    int minCy = cellY((long) Math.floor(y - radius));
    int maxCy = cellY((long) Math.ceil(y + radius));

    int found = 0;
    for (int by = minCy; by <= maxCy; by++) {
      int rowOffset = by * this.width;
      for (int bx = minCx; bx <= maxCx; bx++) {
        for (int idx = this.head[rowOffset + bx]; idx != -1; idx = this.next[idx]) {
          if (found < outIndices.length) {
            outIndices[found++] = idx;
          } else {
            return found;
          }
        }
      }
    }
    return found;
  }

  private int cellX(long boardX) {
    int c = (int) Math.floor((boardX - this.originX) / this.cellSize);
    return Math.max(0, Math.min(c, this.width - 1));
  }

  private int cellY(long boardY) {
    int c = (int) Math.floor((boardY - this.originY) / this.cellSize);
    return Math.max(0, Math.min(c, this.height - 1));
  }

  private int bucketOf(int cx, int cy) {
    return (cy * this.width) + cx;
  }
}
