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
 * Reserves net-exempt grounded coplanar waveguide (GCPW) guard-corridor halos around traces of
 * selected nets (#1250).
 *
 * <p>Each corridor emits a {@link WireObstacleArea} and a {@link ViaObstacleArea} spanning {@code
 * halfWidth + cpwGap + cpwShoulder} from the trace centerline, exempting both the trace's own
 * net(s) and the configured reference net(s) (e.g., GND) so reference copper and stitching vias may
 * occupy the shoulder while foreign signals and vias are excluded.
 */
public final class GuardCorridorBuilder {

  private static final int CAP_SEGMENTS = 4;

  private GuardCorridorBuilder() {}

  /** Summary counts of guard corridors inserted onto a board. */
  public record Result(int wireCorridors, int viaCorridors) {}

  /**
   * Inserts net-exempt GCPW guard corridors around all {@link PolylineTrace} segments belonging to
   * {@code targetNetNumbers}.
   *
   * @param board target routing board
   * @param targetNetNumbers net numbers whose traces receive a guard corridor
   * @param referenceNetNumbers net numbers permitted inside the corridor (e.g., GND)
   * @param corridorMarginBoardUnits additional margin beyond {@code trace.getHalfWidth()} (i.e.
   *     {@code cpwGap + cpwShoulder}) in board units
   * @param clearanceClassIndex clearance class index for the obstacle areas
   */
  public static Result insertCorridors(
      RoutingBoard board,
      Set<Integer> targetNetNumbers,
      Set<Integer> referenceNetNumbers,
      double corridorMarginBoardUnits,
      int clearanceClassIndex) {
    if (board == null
        || targetNetNumbers == null
        || targetNetNumbers.isEmpty()
        || corridorMarginBoardUnits <= 0.0) {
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
      TreeSet<Integer> allowed = new TreeSet<>();
      for (int i = 0; i < trace.netCount(); i++) {
        allowed.add(trace.getNetNumber(i));
      }
      if (referenceNetNumbers != null) {
        allowed.addAll(referenceNetNumbers);
      }
      int[] allowedNets = allowed.stream().mapToInt(Integer::intValue).toArray();
      double radius = trace.getHalfWidth() + corridorMarginBoardUnits;
      int layer = trace.getLayer();
      FloatPoint[] corners = polylineTrace.polyline().cornerApproxArr();
      for (int i = 0; i + 1 < corners.length; i++) {
        PolygonShape shape = capsule(corners[i], corners[i + 1], radius);
        if (shape == null) {
          continue;
        }
        WireObstacleArea wireObs =
            new WireObstacleArea(
                shape,
                layer,
                Vector.ZERO,
                0,
                false,
                allowedNets,
                clearanceClassIndex,
                0,
                0,
                "GCPW_WIRE",
                FixedState.SYSTEM_FIXED,
                board);
        board.insertItem(wireObs);
        wireCount++;

        ViaObstacleArea viaObs =
            new ViaObstacleArea(
                shape,
                layer,
                Vector.ZERO,
                0,
                false,
                allowedNets,
                clearanceClassIndex,
                0,
                0,
                "GCPW_VIA",
                FixedState.SYSTEM_FIXED,
                board);
        board.insertItem(viaObs);
        viaCount++;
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
