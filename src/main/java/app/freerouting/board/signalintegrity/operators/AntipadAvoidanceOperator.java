package app.freerouting.board.signalintegrity.operators;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.AntipadWall;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Slides unfixed first interior trace spans ({@code corners[1] -> corners[2]}) laterally away from
 * adjacent-layer {@link AntipadWall} clusters on reference planes to preserve continuous
 * return-current paths.
 */
public final class AntipadAvoidanceOperator implements SignalIntegrityOperator {

  private static final int[][] CARDINAL_DIRS = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}};

  private final int stepUnits;
  private final int maxMovesPerPass;

  /** Creates an antipad-avoidance operator using the given step size and pass cap. */
  public AntipadAvoidanceOperator(int stepUnits, int maxMovesPerPass) {
    this.stepUnits = Math.max(1, stepUnits);
    this.maxMovesPerPass = Math.max(1, maxMovesPerPass);
  }

  @Override
  public MoveOutcome apply(OperatorContext context) {
    if (context == null || context.isCancelled()) {
      return new MoveOutcome(0, 0, context != null && context.isCancelled());
    }
    StructuralContext structural = context.structuralContext();
    if (structural == null || structural.antipadWalls().length == 0) {
      return MoveOutcome.NONE;
    }

    RoutingBoard board = context.board();
    BoardDeltaJournal journal = context.journal();
    MoveTelemetry telemetry = context.telemetry();
    Set<Integer> lockedNets = OperatorSupport.collectLockedNets(structural, context.policy());

    List<PolylineTrace> traces = new ArrayList<>();
    for (Trace t : board.getTraces()) {
      if (t instanceof PolylineTrace pt
          && !pt.isShoveFixed()
          && !pt.isUserFixed()
          && !pt.isDeletionForbidden()
          && !OperatorSupport.hasLockedNet(pt, lockedNets)
          && pt.polyline().cornerCount() >= 4) {
        traces.add(pt);
      }
    }
    traces.sort(Comparator.comparingInt(PolylineTrace::getLayer).thenComparingInt(Item::getId));

    int tried = 0;
    int accepted = 0;
    boolean cancelled = false;
    double margin = this.stepUnits * 2.0;

    for (PolylineTrace trace : traces) {
      if (accepted >= this.maxMovesPerPass) {
        break;
      }
      if (context.isCancelled()) {
        cancelled = true;
        break;
      }
      if (board.getItem(trace.getId()) == null) {
        continue;
      }
      Polyline poly = trace.polyline();
      FloatPoint p1 = poly.corner(1).toFloat();
      FloatPoint p2 = poly.corner(2).toFloat();
      AntipadWall hit =
          findAdjacentWall(structural.antipadWalls(), trace.getLayer(), p1, p2, margin);
      if (hit == null) {
        continue;
      }

      double wallCx = OperatorSupport.midpoint(hit.minX(), hit.maxX());
      double wallCy = OperatorSupport.midpoint(hit.minY(), hit.maxY());
      double baseDist = Math.hypot(0.5 * (p1.x + p2.x) - wallCx, 0.5 * (p1.y + p2.y) - wallCy);

      Polyline legPlus =
          OperatorSupport.shiftAlongIncidentLegs(poly, this.stepUnits, context.angleRestriction());
      Polyline legMinus =
          OperatorSupport.shiftAlongIncidentLegs(poly, -this.stepUnits, context.angleRestriction());
      Polyline[] legCandidates = new Polyline[] {legPlus, legMinus};
      boolean moved = false;
      for (Polyline cand : legCandidates) {
        if (cand == null) {
          continue;
        }
        if (!passesMoveGuards(board, poly, cand, wallCx, wallCy, baseDist, context, telemetry)) {
          continue;
        }
        tried++;
        if (commitReplacement(board, trace, cand, journal, telemetry)) {
          accepted++;
          moved = true;
          break;
        }
      }
      if (moved) {
        continue;
      }

      for (int[] dir : CARDINAL_DIRS) {
        int dx = dir[0] * this.stepUnits;
        int dy = dir[1] * this.stepUnits;
        Polyline cand =
            OperatorSupport.shiftFirstInteriorSegment(poly, dx, dy, context.angleRestriction());
        if (cand == null) {
          if (telemetry != null) {
            telemetry.recordRejectedAngle();
          }
          continue;
        }
        if (!passesMoveGuards(board, poly, cand, wallCx, wallCy, baseDist, context, telemetry)) {
          continue;
        }
        tried++;
        if (commitReplacement(board, trace, cand, journal, telemetry)) {
          accepted++;
          break;
        }
      }
    }
    return new MoveOutcome(tried, accepted, cancelled);
  }

  private static boolean passesMoveGuards(
      RoutingBoard board,
      Polyline poly,
      Polyline cand,
      double wallCx,
      double wallCy,
      double baseDist,
      OperatorContext context,
      MoveTelemetry telemetry) {
    FloatPoint c1 = cand.corner(1).toFloat();
    FloatPoint c2 = cand.corner(2).toFloat();
    double candDist = Math.hypot(0.5 * (c1.x + c2.x) - wallCx, 0.5 * (c1.y + c2.y) - wallCy);
    if (!Double.isFinite(baseDist) || !Double.isFinite(candDist) || candDist <= baseDist + 1e-6) {
      if (telemetry != null) {
        telemetry.recordRejectedEnergy();
      }
      return false;
    }
    double addedLen = cand.lengthApprox() - poly.lengthApprox();
    double maxAllowed =
        Math.max(
            context.policy().shortTraceFloorMm() * OperatorSupport.resolveUnitsPerMm(board),
            poly.lengthApprox() * context.policy().maxPerNetOverheadRatio());
    if (!Double.isFinite(addedLen) || !Double.isFinite(maxAllowed) || addedLen > maxAllowed) {
      if (telemetry != null) {
        telemetry.recordRejectedLength();
      }
      return false;
    }
    return true;
  }

  private static AntipadWall findAdjacentWall(
      AntipadWall[] walls, int traceLayer, FloatPoint p1, FloatPoint p2, double margin) {
    double minX = Math.min(p1.x, p2.x) - margin;
    double maxX = Math.max(p1.x, p2.x) + margin;
    double minY = Math.min(p1.y, p2.y) - margin;
    double maxY = Math.max(p1.y, p2.y) + margin;
    for (AntipadWall wall : walls) {
      if (wall == null || Math.abs(wall.layer() - traceLayer) != 1) {
        continue;
      }
      if (wall.maxX() >= minX
          && wall.minX() <= maxX
          && wall.maxY() >= minY
          && wall.minY() <= maxY) {
        return wall;
      }
    }
    return null;
  }

  private static boolean commitReplacement(
      RoutingBoard board,
      PolylineTrace trace,
      Polyline candPolyline,
      BoardDeltaJournal journal,
      MoveTelemetry telemetry) {
    Set<Pin> contactPins = trace.touchingPinsAtEndCorners();
    TileShape[] shapes =
        candPolyline.offsetShapes(trace.getHalfWidth(), 0, Math.min(4, candPolyline.cornerCount()));
    boolean removed = false;
    boolean committed = false;
    PolylineTrace inserted = null;
    try {
      if (!board.removeItems(List.of((Item) trace))) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      removed = true;
      inserted =
          OperatorSupport.checkAndInsertTrace(board, trace, candPolyline, shapes, contactPins);
      if (inserted == null) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      journal.recordReplacement(trace, inserted);
      committed = true;
      if (telemetry != null) {
        telemetry.recordAccepted();
      }
      return true;
    } finally {
      if (!committed && removed) {
        if (inserted != null) {
          board.removeItem(inserted);
        }
        board.insertItem(trace);
      }
    }
  }
}
