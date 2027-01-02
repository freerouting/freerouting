package app.freerouting.autoroute.path;

import app.freerouting.autoroute.maze.AreaRouting;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.rules.AreaTraceRules;
import app.freerouting.rules.AreaTraceRules.LayerRule;
import app.freerouting.rules.AreaTraceRules.Zone;
import java.util.ArrayList;
import java.util.List;

/**
 * Inserts a found trace of a net with area rules: at full width outside the areas, and inside them
 * at the preferred width, or at the minimum width where the preferred one does not fit.
 */
final class AreaTraceInserter {

  private record Piece(IntPoint from, IntPoint to, Zone zone) {}

  private final RoutingBoard board;
  private final AutorouteControl ctrl;
  private final AreaRouting routing;
  private final int layer;
  private final int[] nets;

  AreaTraceInserter(RoutingBoard board, AutorouteControl ctrl, int layer) {
    this.board = board;
    this.ctrl = ctrl;
    this.routing = ctrl.areaRouting;
    this.layer = layer;
    this.nets = new int[] {ctrl.netNumber};
  }

  /** Whether the trace through {@code corners} touches a zone. */
  static boolean crosses(IntPoint[] corners, LayerRule rule) {
    for (int i = 0; i + 1 < corners.length; i++) {
      for (Zone zone : rule.zones) {
        if (zone.touches(corners[i].x, corners[i].y, corners[i + 1].x, corners[i + 1].y)) {
          return true;
        }
      }
    }
    return false;
  }

  /** Inserts the trace through {@code corners}; false if a part of it does not fit. */
  boolean insert(IntPoint[] corners, LayerRule rule) {
    int full = ctrl.traceHalfWidth[layer];
    List<Piece> pieces = new ArrayList<>();
    for (int i = 0; i + 1 < corners.length; i++) {
      IntPoint a = corners[i];
      IntPoint b = corners[i + 1];
      if (a.equals(b)) {
        continue;
      }
      List<LayerRule.Span> spans =
          rule.split(
              a.x, a.y, b.x, b.y, AreaTraceRules.extension(full), AreaTraceRules.minCrossing(full));
      IntPoint from = a;
      for (int s = 0; s < spans.size(); s++) {
        LayerRule.Span span = spans.get(s);
        IntPoint to = s == spans.size() - 1 ? b : along(a, b, span.to());
        if (!from.equals(to)) {
          pieces.add(new Piece(from, to, span.zone()));
          from = to;
        }
      }
    }
    int i = 0;
    while (i < pieces.size()) {
      int j = i + 1;
      while (j < pieces.size() && pieces.get(j).zone() == pieces.get(i).zone()) {
        j++;
      }
      List<Piece> run = pieces.subList(i, j);
      Zone zone = run.getFirst().zone();
      if (zone == null) {
        if (!insertRun(run, full, ctrl.traceClearanceClassIndex)) {
          return false;
        }
      } else if (!insertInside(run, zone)) {
        return false;
      }
      i = j;
    }
    return true;
  }

  private static IntPoint along(IntPoint a, IntPoint b, double t) {
    int dx = b.x - a.x;
    int dy = b.y - a.y;
    if (Math.abs(dx) == Math.abs(dy)) {
      int d = (int) Math.round(Math.abs(dx) * t);
      return new IntPoint(a.x + Integer.signum(dx) * d, a.y + Integer.signum(dy) * d);
    }
    return new IntPoint((int) Math.round(a.x + dx * t), (int) Math.round(a.y + dy * t));
  }

  private boolean insertInside(List<Piece> run, Zone zone) {
    int clearance = routing.clearanceClass(zone);
    int preferred = routing.searchHalfWidth(zone, layer);
    int min = routing.minHalfWidth(zone, layer);
    if (min >= preferred) {
      return insertRun(run, preferred, clearance);
    }
    board.generateSnapshot();
    if (insertRun(run, preferred, clearance)) {
      board.popSnapshot();
      return true;
    }
    board.undo(null);
    return insertRun(run, min, clearance);
  }

  private boolean insertRun(List<Piece> run, int halfWidth, int clearance) {
    int start = 0;
    for (int i = 0; i < run.size(); i++) {
      Point[] corners = new Point[i - start + 2];
      corners[0] = run.get(start).from();
      for (int k = start; k <= i; k++) {
        corners[k - start + 1] = run.get(k).to();
      }
      Polyline polyline = new Polyline(corners);
      Point ok =
          board.insertForcedTracePolyline(
              polyline,
              halfWidth,
              layer,
              nets,
              clearance,
              ctrl.maxShoveTraceRecursionDepth,
              ctrl.maxShoveViaRecursionDepth,
              ctrl.maxSpringOverRecursionDepth,
              Integer.MAX_VALUE,
              ctrl.pullTightAccuracy,
              true,
              null);
      if (ok == polyline.lastCorner()) {
        start = i + 1;
      } else if (ok == polyline.firstCorner() && i < run.size() - 1) {
        // as in FoundConnectionInserter: a longer piece may spring over the obstacle
        if (start > 0 && corners.length < 3 && run.getFirst().zone() == null) {
          start--;
        }
      } else {
        return false;
      }
    }
    return true;
  }

  /** The half width and clearance class for a short connection to a trace at {@code p}. */
  static int[] atPoint(AutorouteControl ctrl, int layer, Point p) {
    FloatPoint f = p.toFloat();
    LayerRule rule = ctrl.areaRouting.rule(layer);
    Zone zone = rule == null ? null : rule.zoneAt(f.x, f.y);
    if (zone == null) {
      return new int[] {ctrl.traceHalfWidth[layer], ctrl.traceClearanceClassIndex};
    }
    return new int[] {ctrl.areaRouting.searchHalfWidth(zone, layer), ctrl.traceClearanceClassIndex};
  }
}
