package app.freerouting.board.signalintegrity.operators;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.AntipadWall;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ForeignViaPair;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Nudges strictly degree-2 unfixed vias away from foreign shared-span vias ({@link ForeignViaPair})
 * or merged {@link AntipadWall} bottlenecks while preserving exact {@code [firstLayer, lastLayer]}
 * spans and re-attaching both endpoint traces atomically.
 *
 * <p>Never touches 3+ branch T-vias, pin-attached vias, escape vias, stacked via chains, {@code
 * SHOVE_FIXED}/{@code USER_FIXED} items, or locked {@code CONFIRMED_HINT} differential pairs.
 */
public final class DegreeTwoViaNudgingOperator implements SignalIntegrityOperator {

  private static final int[][] CARDINAL_DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

  private final int stepUnits;
  private final int maxMovesPerPass;

  /** Creates a degree-2 via-nudging operator with the given step size and pass cap. */
  public DegreeTwoViaNudgingOperator(int stepUnits, int maxMovesPerPass) {
    this.stepUnits = Math.max(1, stepUnits);
    this.maxMovesPerPass = Math.max(1, maxMovesPerPass);
  }

  @Override
  public MoveOutcome apply(OperatorContext context) {
    if (context == null || context.isCancelled()) {
      return new MoveOutcome(0, 0, context != null && context.isCancelled());
    }
    StructuralContext structural = context.structuralContext();
    if (structural == null
        || (structural.sharedSpanViaPairs().length == 0 && structural.antipadWalls().length == 0)) {
      return MoveOutcome.NONE;
    }

    RoutingBoard board = context.board();
    Set<Integer> lockedNets = OperatorSupport.collectLockedNets(structural, context.policy());
    Map<Integer, List<FloatPoint>> targetsByViaId = buildRepulsionTargets(board, structural);
    if (targetsByViaId.isEmpty()) {
      return MoveOutcome.NONE;
    }

    Map<IntPoint, Integer> viaCountAtCenter = new HashMap<>();
    List<Via> vias = new ArrayList<>();
    for (Via v : board.getVias()) {
      if (v.getCenter() instanceof IntPoint vc) {
        viaCountAtCenter.merge(vc, 1, Integer::sum);
      }
      if (!v.isShoveFixed()
          && !v.isUserFixed()
          && !v.isEscapeVia
          && !v.isDeletionForbidden()
          && !OperatorSupport.hasLockedNet(v, lockedNets)
          && targetsByViaId.containsKey(v.getId())) {
        vias.add(v);
      }
    }
    if (vias.isEmpty()) {
      return MoveOutcome.NONE;
    }
    vias.sort(Comparator.comparingInt(Item::getId));

    Set<IntPoint> pinCenters = new HashSet<>();
    for (Pin pin : board.getPins()) {
      if (pin.getCenter() instanceof IntPoint pc) {
        pinCenters.add(pc);
      }
    }

    AngleRestriction angleRestriction =
        context.angleRestriction() != null ? context.angleRestriction() : AngleRestriction.NONE;
    double unitsPerMm = OperatorSupport.resolveUnitsPerMm(board);
    int tried = 0;
    int accepted = 0;
    boolean cancelled = false;

    for (Via via : vias) {
      if (accepted >= this.maxMovesPerPass) {
        break;
      }
      if (context.isCancelled()) {
        cancelled = true;
        break;
      }
      if (board.getItem(via.getId()) == null || !(via.getCenter() instanceof IntPoint center)) {
        continue;
      }
      // Exclude stacked non-overlapping vias and pin-coincident vias across all layers
      if (viaCountAtCenter.getOrDefault(center, 0) > 1 || pinCenters.contains(center)) {
        continue;
      }

      // Strictly require exactly 2 unfixed non-loop PolylineTrace contacts
      Collection<Item> contacts = via.getNormalContacts();
      if (contacts.size() != 2) {
        continue;
      }
      List<PolylineTrace> traces = new ArrayList<>(2);
      boolean eligible = true;
      for (Item c : contacts) {
        if (!(c instanceof PolylineTrace pt)
            || pt.isShoveFixed()
            || pt.isUserFixed()
            || pt.isDeletionForbidden()
            || OperatorSupport.hasLockedNet(pt, lockedNets)
            || pt.polyline().cornerCount() < 2
            || pt.firstCorner().equals(pt.lastCorner())
            || (!pt.firstCorner().equals(center) && !pt.lastCorner().equals(center))) {
          eligible = false;
          break;
        }
        traces.add(pt);
      }
      if (!eligible || traces.size() != 2) {
        continue;
      }

      List<FloatPoint> repels = targetsByViaId.get(via.getId());
      PolylineTrace t1 = traces.get(0);
      PolylineTrace t2 = traces.get(1);

      for (int[] dir : CARDINAL_DIRS) {
        long nx = (long) center.x + ((long) dir[0] * this.stepUnits);
        long ny = (long) center.y + ((long) dir[1] * this.stepUnits);
        if (nx < Integer.MIN_VALUE
            || nx > Integer.MAX_VALUE
            || ny < Integer.MIN_VALUE
            || ny > Integer.MAX_VALUE) {
          continue;
        }
        if (!improvesAllTargets(center, nx, ny, repels)) {
          if (context.telemetry() != null) {
            context.telemetry().recordRejectedEnergy();
          }
          continue;
        }
        IntPoint newCenter = new IntPoint((int) nx, (int) ny);
        if (pinCenters.contains(newCenter) || viaCountAtCenter.getOrDefault(newCenter, 0) > 0) {
          if (context.telemetry() != null) {
            context.telemetry().recordRejectedClearance();
          }
          continue;
        }
        Polyline newP1 = reattachEnd(t1.polyline(), center, newCenter, angleRestriction);
        Polyline newP2 = reattachEnd(t2.polyline(), center, newCenter, angleRestriction);
        if (newP1 == null || newP2 == null) {
          if (context.telemetry() != null) {
            context.telemetry().recordRejectedAngle();
          }
          continue;
        }
        double baseLen = t1.polyline().lengthApprox() + t2.polyline().lengthApprox();
        double addedLen = (newP1.lengthApprox() + newP2.lengthApprox()) - baseLen;
        double maxAllowed =
            Math.max(
                context.policy().shortTraceFloorMm() * unitsPerMm,
                baseLen * context.policy().maxPerNetOverheadRatio());
        if (!Double.isFinite(addedLen) || !Double.isFinite(maxAllowed) || addedLen > maxAllowed) {
          if (context.telemetry() != null) {
            context.telemetry().recordRejectedLength();
          }
          continue;
        }

        tried++;
        if (commitViaNudge(board, via, newCenter, t1, newP1, t2, newP2, context)) {
          viaCountAtCenter.merge(center, -1, Integer::sum);
          viaCountAtCenter.merge(newCenter, 1, Integer::sum);
          accepted++;
          break;
        }
      }
    }
    return new MoveOutcome(tried, accepted, cancelled);
  }

  private static boolean improvesAllTargets(
      IntPoint center, long nx, long ny, List<FloatPoint> repels) {
    if (repels == null || repels.isEmpty()) {
      return false;
    }
    boolean anyImproved = false;
    for (FloatPoint repel : repels) {
      if (repel == null) {
        continue;
      }
      double baseDist = Math.hypot(center.x - repel.x, center.y - repel.y);
      double candDist = Math.hypot(nx - repel.x, ny - repel.y);
      if (!Double.isFinite(baseDist) || !Double.isFinite(candDist)) {
        return false;
      }
      if (candDist < baseDist - 1e-6) {
        return false;
      }
      if (candDist > baseDist + 1e-6) {
        anyImproved = true;
      }
    }
    return anyImproved;
  }

  private static boolean commitViaNudge(
      RoutingBoard board,
      Via oldVia,
      IntPoint newCenter,
      PolylineTrace t1,
      Polyline newP1,
      PolylineTrace t2,
      Polyline newP2,
      OperatorContext context) {
    BoardDeltaJournal journal = context.journal();
    MoveTelemetry telemetry = context.telemetry();

    TileShape[] s1 = newP1.offsetShapes(t1.getHalfWidth(), 0, newP1.cornerCount());
    TileShape[] s2 = newP2.offsetShapes(t2.getHalfWidth(), 0, newP2.cornerCount());
    Set<Pin> contactPins1 = t1.touchingPinsAtEndCorners();
    Set<Pin> contactPins2 = t2.touchingPinsAtEndCorners();

    boolean removedV = false;
    boolean removed1 = false;
    boolean removed2 = false;
    boolean recordedV = false;
    boolean recorded1 = false;
    boolean recorded2 = false;
    Via newVia = null;
    PolylineTrace ins1 = null;
    PolylineTrace ins2 = null;
    boolean ok = false;
    int mark = journal.mark();
    try {
      if (!board.removeItems(List.of((Item) oldVia))) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      removedV = true;
      if (!board.removeItems(List.of((Item) t1))) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      removed1 = true;
      if (!board.removeItems(List.of((Item) t2))) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      removed2 = true;

      // Insert moved via first and verify clearance
      int[] netCopy = oldVia.netNumbers != null ? oldVia.netNumbers.clone() : new int[0];
      newVia =
          new Via(
              oldVia.getPadstack(),
              newCenter,
              netCopy,
              oldVia.clearanceClassIndex(),
              0,
              oldVia.getComponentId(),
              oldVia.getFixedState(),
              oldVia.attachAllowed,
              board);
      board.insertItem(newVia);
      if (!newVia.clearanceViolations().isEmpty()) {
        return OperatorSupport.rejectClearance(telemetry);
      }

      ins1 = OperatorSupport.checkAndInsertTrace(board, t1, newP1, s1, contactPins1);
      if (ins1 == null) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      ins2 = OperatorSupport.checkAndInsertTrace(board, t2, newP2, s2, contactPins2);
      if (ins2 == null) {
        return OperatorSupport.rejectClearance(telemetry);
      }

      journal.recordReplacement(oldVia, newVia);
      recordedV = true;
      journal.recordReplacement(t1, ins1);
      recorded1 = true;
      journal.recordReplacement(t2, ins2);
      recorded2 = true;
      ok = true;
      if (telemetry != null) {
        telemetry.recordAccepted();
      }
      return true;
    } finally {
      if (!ok) {
        if (journal.size() > mark) {
          journal.rollbackTo(mark);
        }
        if (!recorded2) {
          if (ins2 != null) {
            board.removeItem(ins2);
          }
          if (removed2) {
            board.insertItem(t2);
          }
        }
        if (!recorded1) {
          if (ins1 != null) {
            board.removeItem(ins1);
          }
          if (removed1) {
            board.insertItem(t1);
          }
        }
        if (!recordedV) {
          if (newVia != null) {
            board.removeItem(newVia);
          }
          if (removedV) {
            board.insertItem(oldVia);
          }
        }
      }
    }
  }

  private static Polyline reattachEnd(
      Polyline poly, IntPoint oldEnd, IntPoint newEnd, AngleRestriction restriction) {
    int n = poly.cornerCount();
    if (n < 2) {
      return null;
    }
    Point[] corners = new Point[n];
    for (int i = 0; i < n; i++) {
      corners[i] = poly.corner(i);
    }
    int movedSegStart;
    if (corners[0].equals(oldEnd)) {
      if (newEnd.equals(corners[1])) {
        return null;
      }
      corners[0] = newEnd;
      movedSegStart = 0;
    } else if (corners[n - 1].equals(oldEnd)) {
      if (newEnd.equals(corners[n - 2])) {
        return null;
      }
      corners[n - 1] = newEnd;
      movedSegStart = n - 2;
    } else {
      return null;
    }
    if (!OperatorSupport.isValidAngle(
        corners[movedSegStart], corners[movedSegStart + 1], restriction)) {
      return null;
    }
    Polyline updated = new Polyline(corners);
    return updated.cornerCount() == n ? updated : null;
  }

  private static Map<Integer, List<FloatPoint>> buildRepulsionTargets(
      RoutingBoard board, StructuralContext structural) {
    Map<Integer, List<FloatPoint>> targets = new HashMap<>();
    for (ForeignViaPair pair : structural.sharedSpanViaPairs()) {
      if (pair == null) {
        continue;
      }
      Item a = board.getItem(pair.firstViaId());
      Item b = board.getItem(pair.secondViaId());
      if (a instanceof Via va && b instanceof Via vb) {
        targets
            .computeIfAbsent(va.getId(), ignored -> new ArrayList<>())
            .add(vb.getCenter().toFloat());
        targets
            .computeIfAbsent(vb.getId(), ignored -> new ArrayList<>())
            .add(va.getCenter().toFloat());
      }
    }
    for (AntipadWall wall : structural.antipadWalls()) {
      if (wall == null || wall.drillItemIds() == null) {
        continue;
      }
      FloatPoint wc =
          new FloatPoint(
              OperatorSupport.midpoint(wall.minX(), wall.maxX()),
              OperatorSupport.midpoint(wall.minY(), wall.maxY()));
      for (int id : wall.drillItemIds()) {
        targets.computeIfAbsent(id, ignored -> new ArrayList<>()).add(wc);
      }
    }
    return targets;
  }
}
