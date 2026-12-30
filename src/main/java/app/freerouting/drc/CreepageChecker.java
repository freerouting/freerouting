package app.freerouting.drc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Evaluates surface creepage distances between points in the presence of board cutouts / milling
 * slots.
 *
 * <p>When a straight line between two conductors crosses a milling slot, the true surface creepage
 * path routes around the slot perimeter. This class computes the shortest unobstructed surface path
 * using a deterministic visibility graph over the endpoints and slot vertices.
 */
public final class CreepageChecker {

  private static final double EPS = 1e-9;

  private CreepageChecker() {}

  /** A closed polygonal milling slot or inner board cutout. */
  public record Slot(double[] x, double[] y) {

    /** Number of vertices in the slot contour. */
    public int vertexCount() {
      return x.length;
    }

    /** Signed area (positive for CCW, negative for CW). */
    public double signedArea() {
      double sum = 0;
      int n = x.length;
      for (int i = 0; i < n; i++) {
        int j = (i + 1) % n;
        sum += x[i] * y[j] - x[j] * y[i];
      }
      return 0.5 * sum;
    }
  }

  /** A pair of points and their required minimum surface creepage distance. */
  public record Pair(
      String labelA,
      String labelB,
      double ax,
      double ay,
      double bx,
      double by,
      double requiredDistance) {}

  /** A creepage violation where the shortest surface path is below {@code requiredDistance}. */
  public record CreepageViolation(
      String labelA, String labelB, double actualDistance, double requiredDistance) {}

  /**
   * Computes the shortest surface creepage distance between {@code (ax, ay)} and {@code (bx, by)}
   * avoiding the interior of all {@code slots}.
   */
  public static double surfaceDistance(
      double ax, double ay, double bx, double by, List<Slot> slots) {
    if (slots == null || slots.isEmpty() || !crossesAnySlot(ax, ay, bx, by, slots)) {
      return Math.hypot(bx - ax, by - ay);
    }

    // Build vertex list: 0 = start, 1 = end, 2..N-1 = slot vertices
    List<double[]> vertices = new ArrayList<>();
    vertices.add(new double[] {ax, ay});
    vertices.add(new double[] {bx, by});
    for (Slot slot : slots) {
      if (slot == null || slot.vertexCount() < 3) {
        continue;
      }
      for (int i = 0; i < slot.vertexCount(); i++) {
        vertices.add(new double[] {slot.x()[i], slot.y()[i]});
      }
    }

    int n = vertices.size();
    double[] dist = new double[n];
    Arrays.fill(dist, Double.POSITIVE_INFINITY);
    dist[0] = 0.0;
    PriorityQueue<QueueNode> pq = new PriorityQueue<>();
    pq.add(new QueueNode(0, 0.0));
    boolean[] visited = new boolean[n];

    while (!pq.isEmpty()) {
      QueueNode current = pq.poll();
      int u = current.index();
      if (visited[u]) {
        continue;
      }
      visited[u] = true;
      if (u == 1) {
        return current.distance();
      }
      double[] pu = vertices.get(u);
      for (int v = 0; v < n; v++) {
        if (visited[v] || u == v) {
          continue;
        }
        double[] pv = vertices.get(v);
        if (crossesAnySlot(pu[0], pu[1], pv[0], pv[1], slots)) {
          continue;
        }
        double cand = current.distance() + Math.hypot(pv[0] - pu[0], pv[1] - pu[1]);
        if (cand < dist[v]) {
          dist[v] = cand;
          pq.add(new QueueNode(v, cand));
        }
      }
    }
    return Math.hypot(bx - ax, by - ay);
  }

  private record QueueNode(int index, double distance) implements Comparable<QueueNode> {
    @Override
    public int compareTo(QueueNode other) {
      int cmp = Double.compare(this.distance, other.distance);
      return cmp != 0 ? cmp : Integer.compare(this.index, other.index);
    }
  }

  /** Evaluates all pairs and returns those whose surface creepage is below their requirement. */
  public static List<CreepageViolation> checkPairs(List<Pair> pairs, List<Slot> slots) {
    List<CreepageViolation> violations = new ArrayList<>();
    for (Pair pair : pairs) {
      double actual = surfaceDistance(pair.ax(), pair.ay(), pair.bx(), pair.by(), slots);
      if (actual + EPS < pair.requiredDistance()) {
        violations.add(
            new CreepageViolation(pair.labelA(), pair.labelB(), actual, pair.requiredDistance()));
      }
    }
    return violations;
  }

  private static boolean crossesAnySlot(
      double ax, double ay, double bx, double by, List<Slot> slots) {
    for (Slot slot : slots) {
      if (slot == null || slot.vertexCount() < 3) {
        continue;
      }
      if (segmentCrossesSlotInterior(ax, ay, bx, by, slot)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns true if the open segment {@code (a, b)} enters the strict interior of {@code slot}.
   * Edges and grazing vertices of the slot remain allowed so the path can hug the cutout wall.
   */
  private static boolean segmentCrossesSlotInterior(
      double ax, double ay, double bx, double by, Slot slot) {
    int n = slot.vertexCount();
    double[] sx = slot.x();
    double[] sy = slot.y();
    double dx = bx - ax;
    double dy = by - ay;
    double lenSq = dx * dx + dy * dy;
    if (lenSq <= EPS) {
      return false;
    }

    // Collect split parameters along [0, 1] at every edge intersection and slot vertex on segment
    List<Double> params = new ArrayList<>();
    params.add(0.0);
    params.add(1.0);
    for (int i = 0; i < n; i++) {
      int j = (i + 1) % n;
      if (properIntersect(ax, ay, bx, by, sx[i], sy[i], sx[j], sy[j])) {
        return true;
      }
      if (pointOnSegment(sx[i], sy[i], ax, ay, bx, by)) {
        double t = ((sx[i] - ax) * dx + (sy[i] - ay) * dy) / lenSq;
        if (t > EPS && t < 1.0 - EPS) {
          params.add(t);
        }
      }
    }
    params.sort(Double::compare);
    for (int i = 0; i + 1 < params.size(); i++) {
      double t0 = params.get(i);
      double t1 = params.get(i + 1);
      if (t1 - t0 <= EPS) {
        continue;
      }
      double tm = 0.5 * (t0 + t1);
      if (pointStrictlyInside(ax + tm * dx, ay + tm * dy, sx, sy)) {
        return true;
      }
    }
    return false;
  }

  private static boolean properIntersect(
      double ax, double ay, double bx, double by, double cx, double cy, double dx, double dy) {
    double d1 = cross(cx, cy, dx, dy, ax, ay);
    double d2 = cross(cx, cy, dx, dy, bx, by);
    double d3 = cross(ax, ay, bx, by, cx, cy);
    double d4 = cross(ax, ay, bx, by, dx, dy);
    return ((d1 > EPS && d2 < -EPS) || (d1 < -EPS && d2 > EPS))
        && ((d3 > EPS && d4 < -EPS) || (d3 < -EPS && d4 > EPS));
  }

  private static double cross(double ox, double oy, double ax, double ay, double bx, double by) {
    return (ax - ox) * (by - oy) - (ay - oy) * (bx - ox);
  }

  private static boolean pointStrictlyInside(double px, double py, double[] sx, double[] sy) {
    int n = sx.length;
    for (int i = 0; i < n; i++) {
      int j = (i + 1) % n;
      if (pointOnSegment(px, py, sx[i], sy[i], sx[j], sy[j])) {
        return false;
      }
    }
    boolean inside = false;
    for (int i = 0, j = n - 1; i < n; j = i++) {
      double xi = sx[i];
      double yi = sy[i];
      double xj = sx[j];
      double yj = sy[j];
      boolean intersect = ((yi > py) != (yj > py)) && (px < (xj - xi) * (py - yi) / (yj - yi) + xi);
      if (intersect) {
        inside = !inside;
      }
    }
    return inside;
  }

  private static boolean pointOnSegment(
      double px, double py, double ax, double ay, double bx, double by) {
    if (Math.abs(cross(ax, ay, bx, by, px, py)) > EPS) {
      return false;
    }
    return px >= Math.min(ax, bx) - EPS
        && px <= Math.max(ax, bx) + EPS
        && py >= Math.min(ay, by) - EPS
        && py <= Math.max(ay, by) + EPS;
  }
}
