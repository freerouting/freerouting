package app.freerouting.autoroute.rf;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.items.WireObstacleArea;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolygonShape;
import app.freerouting.geometry.planar.Vector;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reserves two-ring grounded coplanar waveguide (GCPW) guard-corridor halos around traces of
 * selected nets (#1250).
 *
 * <p>For each trace segment:
 *
 * <ul>
 *   <li><b>Inner gap ring</b> ({@code halfWidth + cpwGap}): exempts only the trace's own net(s),
 *       keeping both reference copper/vias and foreign nets out of the coplanar gap.
 *   <li><b>Outer shoulder ring</b> ({@code halfWidth + cpwGap + cpwShoulder}): exempts both the
 *       trace's own net(s) and the configured reference net(s) (e.g., GND), allowing reference
 *       ground copper and stitching vias while blocking foreign signals and vias.
 * </ul>
 */
public final class GuardCorridorBuilder {

  private static final int CAP_SEGMENTS = 4;

  private GuardCorridorBuilder() {}

  /** Summary counts of guard corridors inserted onto a board. */
  public record Result(int wireCorridors, int viaCorridors) {}

  /**
   * Inserts two-ring GCPW guard corridors around all {@link PolylineTrace} segments belonging to
   * {@code targetNetNumbers}.
   */
  public static Result insertCorridors(
      RoutingBoard board,
      Set<Integer> targetNetNumbers,
      Set<Integer> referenceNetNumbers,
      double cpwGapBoardUnits,
      double cpwShoulderBoardUnits,
      int clearanceClassIndex) {
    if (board == null
        || targetNetNumbers == null
        || targetNetNumbers.isEmpty()
        || (cpwGapBoardUnits <= 0.0 && cpwShoulderBoardUnits <= 0.0)) {
      return new Result(0, 0);
    }
    List<Trace> traces = new ArrayList<>();
    for (Trace trace : board.getTraces()) {
      for (int i = 0; i < trace.netCount(); i++) {
        if (targetNetNumbers.contains(trace.getNetNumber(i))) {
          traces.add(trace);
          break;
        }
      }
    }
    traces.sort(Comparator.comparingInt(Item::getId));

    int wireCount = 0;
    int viaCount = 0;
    for (Trace trace : traces) {
      if (!(trace instanceof PolylineTrace polylineTrace)) {
        continue;
      }
      TreeSet<Integer> ownNets = new TreeSet<>();
      for (int i = 0; i < trace.netCount(); i++) {
        ownNets.add(trace.getNetNumber(i));
      }
      TreeSet<Integer> shoulderNets = new TreeSet<>(ownNets);
      if (referenceNetNumbers != null) {
        shoulderNets.addAll(referenceNetNumbers);
      }
      int[] ownArr = ownNets.stream().mapToInt(Integer::intValue).toArray();
      int[] shoulderArr = shoulderNets.stream().mapToInt(Integer::intValue).toArray();
      int layer = trace.getLayer();
      FloatPoint[] corners = polylineTrace.polyline().cornerApproxArr();

      double gapRadius = trace.getHalfWidth() + Math.max(0.0, cpwGapBoardUnits);
      double shoulderRadius = gapRadius + Math.max(0.0, cpwShoulderBoardUnits);

      for (int i = 0; i + 1 < corners.length; i++) {
        if (cpwGapBoardUnits > 0.0) {
          PolygonShape gapShape = capsule(corners[i], corners[i + 1], gapRadius);
          if (gapShape != null) {
            board.insertItem(
                new WireObstacleArea(
                    gapShape,
                    layer,
                    Vector.ZERO,
                    0,
                    false,
                    ownArr,
                    clearanceClassIndex,
                    0,
                    0,
                    "GCPW_GAP_WIRE",
                    FixedState.SYSTEM_FIXED,
                    board));
            wireCount++;
            board.insertItem(
                new ViaObstacleArea(
                    gapShape,
                    layer,
                    Vector.ZERO,
                    0,
                    false,
                    ownArr,
                    clearanceClassIndex,
                    0,
                    0,
                    "GCPW_GAP_VIA",
                    FixedState.SYSTEM_FIXED,
                    board));
            viaCount++;
          }
        }
        if (cpwShoulderBoardUnits > 0.0) {
          PolygonShape shoulderShape = capsule(corners[i], corners[i + 1], shoulderRadius);
          if (shoulderShape != null) {
            board.insertItem(
                new WireObstacleArea(
                    shoulderShape,
                    layer,
                    Vector.ZERO,
                    0,
                    false,
                    shoulderArr,
                    clearanceClassIndex,
                    0,
                    0,
                    "GCPW_SHOULDER_WIRE",
                    FixedState.SYSTEM_FIXED,
                    board));
            wireCount++;
            board.insertItem(
                new ViaObstacleArea(
                    shoulderShape,
                    layer,
                    Vector.ZERO,
                    0,
                    false,
                    shoulderArr,
                    clearanceClassIndex,
                    0,
                    0,
                    "GCPW_SHOULDER_VIA",
                    FixedState.SYSTEM_FIXED,
                    board));
            viaCount++;
          }
        }
      }
    }
    return new Result(wireCount, viaCount);
  }

  private static PolygonShape capsule(FloatPoint a, FloatPoint b, double halfWidth) {
    double dx = b.x - a.x;
    double dy = b.y - a.y;
    double len = Math.hypot(dx, dy);
    if (len < 1e-6 || halfWidth <= 0) {
      return null;
    }
    double dir = Math.atan2(dy, dx);
    double r = halfWidth / Math.cos(Math.PI / (2 * CAP_SEGMENTS)) + 1.0;
    List<Point> points = new ArrayList<>();
    for (int end = 0; end < 2; end++) {
      FloatPoint center = end == 0 ? b : a;
      double start = dir - Math.PI / 2.0 + end * Math.PI;
      for (int i = 0; i <= CAP_SEGMENTS; i++) {
        double angle = start + i * Math.PI / CAP_SEGMENTS;
        points.add(
            new IntPoint(
                (int) Math.round(center.x + r * Math.cos(angle)),
                (int) Math.round(center.y + r * Math.sin(angle))));
      }
    }
    PolygonShape shape = new PolygonShape(points.toArray(new Point[0]));
    return shape.borderLineCount() >= 3 && !shape.isEmpty() ? shape : null;
  }
}
