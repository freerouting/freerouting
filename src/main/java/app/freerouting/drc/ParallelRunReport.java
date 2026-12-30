package app.freerouting.drc;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic, report-only analyzer detecting parallel trace runs between distinct nets that
 * exceed a configured maximum parallel length within a coupling spacing band (#1256).
 *
 * <p>Does not modify the board or routing behavior.
 */
public final class ParallelRunReport {

  /** Cosine of the maximum angle (5 degrees) for two segments to count as parallel. */
  private static final double MIN_PARALLEL_COS = Math.cos(Math.toRadians(5.0));

  private static final double EPS = 1e-9;

  private ParallelRunReport() {}

  /** A single trace segment on a copper layer, in micrometres. */
  public record Segment(
      int netNumber,
      String netName,
      String netClass,
      int layer,
      double ax,
      double ay,
      double bx,
      double by,
      double halfWidthUm) {}

  /** A reported parallel-run violation exceeding {@code maxParallelLengthMm}. */
  public record Violation(
      String netA, String netB, int layer, double parallelLengthMm, double minSpacingUm) {}

  /** Aggregated parallel-run report. */
  public record Report(List<Violation> violations, double maxObservedMm) {

    /** Formats a deterministic, locale-independent summary line for logs. */
    public String formatSummary() {
      return String.format(
          Locale.ROOT,
          "Parallel-run check: %d violation(s), max observed %.3f mm",
          violations.size(),
          maxObservedMm);
    }
  }

  /**
   * Analyzes all {@link PolylineTrace} segments on {@code board} and reports unordered net pairs
   * whose cumulative same-layer parallel run within {@code spacingUm} exceeds {@code
   * maxParallelLengthMm}.
   */
  public static Report analyze(
      RoutingBoard board,
      double spacingUm,
      double maxParallelLengthMm,
      String classFilterA,
      String classFilterB) {
    if (board == null || spacingUm < 0 || maxParallelLengthMm < 0) {
      return new Report(List.of(), 0.0);
    }
    List<Segment> segments = extractSegments(board);
    return analyzeSegments(segments, spacingUm, maxParallelLengthMm, classFilterA, classFilterB);
  }

  /** Analyzes extracted micrometre-space segments deterministically. */
  public static Report analyzeSegments(
      List<Segment> segments,
      double spacingUm,
      double maxParallelLengthMm,
      String classFilterA,
      String classFilterB) {
    if (segments == null || segments.size() < 2) {
      return new Report(List.of(), 0.0);
    }
    // Group by layer and accumulate per (netA, netB, layer) in deterministic order
    Map<String, double[]> totals = new LinkedHashMap<>();
    double maxObservedMm = 0.0;
    for (int i = 0; i < segments.size(); i++) {
      Segment s1 = segments.get(i);
      for (int j = i + 1; j < segments.size(); j++) {
        Segment s2 = segments.get(j);
        if (s1.layer() != s2.layer() || s1.netNumber() == s2.netNumber()) {
          continue;
        }
        if (!matchesClassPair(s1.netClass(), s2.netClass(), classFilterA, classFilterB)) {
          continue;
        }
        double[] overlapAndGap = computeParallelOverlapUm(s1, s2, spacingUm);
        if (overlapAndGap == null || overlapAndGap[0] <= EPS) {
          continue;
        }
        String netA = s1.netName().compareTo(s2.netName()) <= 0 ? s1.netName() : s2.netName();
        String netB = s1.netName().compareTo(s2.netName()) <= 0 ? s2.netName() : s1.netName();
        String key = netA + "\u0000" + netB + "\u0000" + s1.layer();
        double[] acc =
            totals.computeIfAbsent(key, k -> new double[] {0.0, Double.POSITIVE_INFINITY});
        acc[0] += overlapAndGap[0] / 1000.0; // um -> mm
        acc[1] = Math.min(acc[1], overlapAndGap[1]);
        maxObservedMm = Math.max(maxObservedMm, acc[0]);
      }
    }

    List<Violation> violations = new ArrayList<>();
    for (Map.Entry<String, double[]> entry : totals.entrySet()) {
      double lengthMm = entry.getValue()[0];
      if (lengthMm > maxParallelLengthMm + EPS) {
        String[] parts = entry.getKey().split("\u0000");
        violations.add(
            new Violation(
                parts[0], parts[1], Integer.parseInt(parts[2]), lengthMm, entry.getValue()[1]));
      }
    }
    violations.sort(
        Comparator.comparing(Violation::netA)
            .thenComparing(Violation::netB)
            .thenComparingInt(Violation::layer));
    return new Report(List.copyOf(violations), maxObservedMm);
  }

  /**
   * Returns {@code [overlapLengthUm, edgeGapUm]} when {@code s1} and {@code s2} are parallel within
   * {@code maxSpacingUm}, or {@code null} otherwise.
   */
  static double[] computeParallelOverlapUm(Segment s1, Segment s2, double maxSpacingUm) {
    double dx1 = s1.bx() - s1.ax();
    double dy1 = s1.by() - s1.ay();
    double len1 = Math.hypot(dx1, dy1);
    double dx2 = s2.bx() - s2.ax();
    double dy2 = s2.by() - s2.ay();
    double len2 = Math.hypot(dx2, dy2);
    if (len1 <= EPS || len2 <= EPS) {
      return null;
    }
    double ux = dx1 / len1;
    double uy = dy1 / len1;
    double dot = Math.abs(ux * (dx2 / len2) + uy * (dy2 / len2));
    if (dot < MIN_PARALLEL_COS) {
      return null;
    }

    // Perpendicular distance between segment s1's line and the endpoints of s2 (average for slight
    // tilt)
    double nx = -uy;
    double ny = ux;
    double dA = Math.abs((s2.ax() - s1.ax()) * nx + (s2.ay() - s1.ay()) * ny);
    double dB = Math.abs((s2.bx() - s1.ax()) * nx + (s2.by() - s1.ay()) * ny);
    double centerDist = 0.5 * (dA + dB);
    double edgeGap = Math.max(0.0, centerDist - s1.halfWidthUm() - s2.halfWidthUm());
    if (edgeGap > maxSpacingUm + EPS) {
      return null;
    }

    // Longitudinal projection overlap along s1's axis
    double pA = (s2.ax() - s1.ax()) * ux + (s2.ay() - s1.ay()) * uy;
    double pB = (s2.bx() - s1.ax()) * ux + (s2.by() - s1.ay()) * uy;
    double lo = Math.max(0.0, Math.min(pA, pB));
    double hi = Math.min(len1, Math.max(pA, pB));
    double overlap = hi - lo;
    if (overlap <= EPS) {
      return null;
    }
    return new double[] {overlap, edgeGap};
  }

  private static boolean matchesClassPair(
      String class1, String class2, String filterA, String filterB) {
    boolean hasA = filterA != null && !filterA.isBlank();
    boolean hasB = filterB != null && !filterB.isBlank();
    if (!hasA && !hasB) {
      return true;
    }
    if (hasA && hasB) {
      return (filterA.equalsIgnoreCase(class1) && filterB.equalsIgnoreCase(class2))
          || (filterA.equalsIgnoreCase(class2) && filterB.equalsIgnoreCase(class1));
    }
    String only = hasA ? filterA : filterB;
    return only.equalsIgnoreCase(class1) || only.equalsIgnoreCase(class2);
  }

  private static List<Segment> extractSegments(RoutingBoard board) {
    List<Trace> traces = new ArrayList<>();
    for (Trace trace : board.getTraces()) {
      traces.add(trace);
    }
    traces.sort(Comparator.comparingInt(Item::getId));

    List<Segment> segments = new ArrayList<>();
    var transform = board.communication.coordinateTransform;
    Unit unit = board.communication.unit;
    for (Trace trace : traces) {
      if (!(trace instanceof PolylineTrace polylineTrace) || trace.netCount() == 0) {
        continue;
      }
      int netNo = trace.getNetNumber(0);
      Net net = board.rules.nets.get(netNo);
      String netName = net != null ? net.name : "net_" + netNo;
      String netClass = net != null && net.getNetClass() != null ? net.getNetClass().getName() : "";
      double halfWidthUm = Unit.scale(trace.getHalfWidth(), unit, Unit.UM);
      FloatPoint[] corners = polylineTrace.polyline().cornerApproxArr();
      for (int i = 0; i + 1 < corners.length; i++) {
        double[] a = transform.boardToDsn(corners[i]);
        double[] b = transform.boardToDsn(corners[i + 1]);
        segments.add(
            new Segment(
                netNo,
                netName,
                netClass,
                trace.getLayer(),
                Unit.scale(a[0], unit, Unit.UM),
                Unit.scale(a[1], unit, Unit.UM),
                Unit.scale(b[0], unit, Unit.UM),
                Unit.scale(b[1], unit, Unit.UM),
                halfWidthUm));
      }
    }
    return segments;
  }
}
