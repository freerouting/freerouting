package app.freerouting.board.signalintegrity.operators;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.model.BoardCoordSpace;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Tier 4 Wave 1 collective ribbon-spreading operator with rigid pair-lock protection and foreign
 * drill (pin/via) repulsion.
 *
 * <p>Shifts movable first interior trace spans ({@code corners[1] -> corners[2]}) atomically inside
 * a {@link BoardDeltaJournal#mark()} / {@link BoardDeltaJournal#rollbackTo(int)} savepoint,
 * validating moved candidate shapes against both the live board and sibling candidates to prevent
 * self-collision.
 */
public final class CollectiveRibbonOperator implements SignalIntegrityOperator {

  private static final int[] EMPTY_IGNORE_NET = new int[0];

  private final int stepUnits;
  private final int maxPairsPerPass;

  /** Creates a collective operator using the specified lateral step size and pass cap. */
  public CollectiveRibbonOperator(int stepUnits, int maxPairsPerPass) {
    this.stepUnits = Math.max(1, stepUnits);
    this.maxPairsPerPass = Math.max(1, maxPairsPerPass);
  }

  /** Computes simple inverse-distance repulsion energy against nearby foreign pins and vias. */
  public static double foreignDrillRepulsion(
      ShapeSearchTree tree,
      List<TreeEntry> scratchEntries,
      int[] scratchIgnoreNet,
      int layer,
      int netNo,
      double x1,
      double y1,
      double x2,
      double y2,
      double cutoffUnits) {
    if (tree == null || scratchEntries == null || cutoffUnits <= 0.0) {
      return 0.0;
    }
    double segLen = Math.hypot(x2 - x1, y2 - y1);
    if (segLen < 1.0) {
      return 0.0;
    }
    IntBox query =
        new IntBox(
            BoardCoordSpace.clampToInt(Math.floor(Math.min(x1, x2) - cutoffUnits)),
            BoardCoordSpace.clampToInt(Math.floor(Math.min(y1, y2) - cutoffUnits)),
            BoardCoordSpace.clampToInt(Math.ceil(Math.max(x1, x2) + cutoffUnits)),
            BoardCoordSpace.clampToInt(Math.ceil(Math.max(y1, y2) + cutoffUnits)));
    scratchEntries.clear();
    int[] ignoreNet = EMPTY_IGNORE_NET;
    if (netNo > 0) {
      scratchIgnoreNet[0] = netNo;
      ignoreNet = scratchIgnoreNet;
    }
    tree.overlappingTreeEntries(query, layer, ignoreNet, scratchEntries);

    double energy = 0.0;
    for (int i = 0, n = scratchEntries.size(); i < n; i++) {
      Object obj = scratchEntries.get(i).object;
      if (!(obj instanceof DrillItem drill)) {
        continue;
      }
      if (netNo > 0 && drill.containsNet(netNo)) {
        continue;
      }
      FloatPoint c = drill.getCenter().toFloat();
      double dist = pointToSegmentDistance(c.x, c.y, x1, y1, x2, y2);
      if (dist < cutoffUnits) {
        double norm = Math.max(0.25, dist / (cutoffUnits * 0.25));
        energy += 1.0 / norm;
      }
    }
    return energy;
  }

  private static double pointToSegmentDistance(
      double px, double py, double x1, double y1, double x2, double y2) {
    double dx = x2 - x1;
    double dy = y2 - y1;
    double lenSq = dx * dx + dy * dy;
    if (lenSq < 1e-12) {
      return Math.hypot(px - x1, py - y1);
    }
    double t = ((px - x1) * dx + (py - y1) * dy) / lenSq;
    t = Math.max(0.0, Math.min(1.0, t));
    return Math.hypot(px - (x1 + t * dx), py - (y1 + t * dy));
  }

  /** Returns {@code true} if two candidate shape arrays intersect (sibling self-collision). */
  static boolean shapesOverlap(TileShape[] shapesA, TileShape[] shapesB) {
    if (shapesA == null || shapesB == null) {
      return false;
    }
    for (TileShape a : shapesA) {
      if (a == null) {
        continue;
      }
      IntBox boxA = a.boundingBox();
      for (TileShape b : shapesB) {
        if (b == null) {
          continue;
        }
        IntBox boxB = b.boundingBox();
        if (boxA.intersects(boxB) && a.intersects(b)) {
          return true;
        }
      }
    }
    return false;
  }

  @Override
  public MoveOutcome apply(OperatorContext context) {
    if (context == null || context.isCancelled()) {
      return new MoveOutcome(0, 0, context != null && context.isCancelled());
    }
    RoutingBoard board = context.board();
    ShapeSearchTree tree =
        board.searchTreeManager != null ? board.searchTreeManager.getDefaultTree() : null;
    if (tree == null) {
      return MoveOutcome.NONE;
    }

    StructuralContext structural = context.structuralContext();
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

    List<TreeEntry> scratch = new ArrayList<>(32);
    int[] scratchIgnoreNet = new int[1];
    double unitsPerMm = OperatorSupport.resolveUnitsPerMm(board);
    int tried = 0;
    int accepted = 0;
    boolean cancelled = false;

    for (int i = 0; i < traces.size() && accepted < this.maxPairsPerPass; i++) {
      if (context.isCancelled()) {
        cancelled = true;
        break;
      }
      PolylineTrace traceA = traces.get(i);
      if (board.getItem(traceA.getId()) == null) {
        continue;
      }
      int netA = traceA.netCount() > 0 ? traceA.getNetNumber(0) : 0;

      for (int j = i + 1; j < traces.size() && accepted < this.maxPairsPerPass; j++) {
        PolylineTrace traceB = traces.get(j);
        if (traceB.getLayer() != traceA.getLayer() || board.getItem(traceB.getId()) == null) {
          continue;
        }
        int netB = traceB.netCount() > 0 ? traceB.getNetNumber(0) : 0;
        if (netA > 0 && netA == netB) {
          continue;
        }

        // Fast O(1) bounding-box proximity filter before constructing shifted polylines
        IntBox boxA = traceA.boundingBox();
        IntBox boxB = traceB.boundingBox();
        long pad = this.stepUnits * 4L;
        if (boxA == null
            || boxB == null
            || boxA.ur.x + pad < boxB.ll.x
            || boxB.ur.x + pad < boxA.ll.x
            || boxA.ur.y + pad < boxB.ll.y
            || boxB.ur.y + pad < boxA.ll.y) {
          continue;
        }

        tried++;
        if (tryRigidPairShift(
            board, tree, traceA, traceB, context, unitsPerMm, scratch, scratchIgnoreNet)) {
          accepted++;
          break;
        }
      }
    }
    return new MoveOutcome(tried, accepted, cancelled);
  }

  private boolean tryRigidPairShift(
      RoutingBoard board,
      ShapeSearchTree tree,
      PolylineTrace traceA,
      PolylineTrace traceB,
      OperatorContext context,
      double unitsPerMm,
      List<TreeEntry> scratch,
      int[] scratchIgnoreNet) {
    AngleRestriction angle = context.angleRestriction();
    BoardDeltaJournal journal = context.journal();
    MoveTelemetry telemetry = context.telemetry();
    int layer = traceA.getLayer();
    double cutoff =
        Math.max(
            4.0 * Math.max(traceA.getHalfWidth(), traceB.getHalfWidth()), this.stepUnits * 4.0);

    Polyline polyA = traceA.polyline();
    Polyline polyB = traceB.polyline();
    if (polyA.cornerCount() < 4 || polyB.cornerCount() < 4) {
      return false;
    }

    // First try exact leg-guided normal slides (+step, -step), preserving 45-degree ramps
    // without wasting angle rejections on rigid cardinal vectors.
    Polyline[] legCandA =
        new Polyline[] {
          OperatorSupport.shiftAlongIncidentLegs(polyA, this.stepUnits, angle),
          OperatorSupport.shiftAlongIncidentLegs(polyA, -this.stepUnits, angle)
        };
    Polyline[] legCandB =
        new Polyline[] {
          OperatorSupport.shiftAlongIncidentLegs(polyB, this.stepUnits, angle),
          OperatorSupport.shiftAlongIncidentLegs(polyB, -this.stepUnits, angle)
        };
    boolean triedLeg = false;
    for (int k = 0; k < 2; k++) {
      if (legCandA[k] != null && legCandB[k] != null) {
        triedLeg = true;
        if (attemptPairCandidate(
            board,
            tree,
            traceA,
            polyA,
            legCandA[k],
            traceB,
            polyB,
            legCandB[k],
            layer,
            cutoff,
            context,
            unitsPerMm,
            journal,
            telemetry,
            scratch,
            scratchIgnoreNet)) {
          return true;
        }
      }
    }
    if (triedLeg) {
      return false;
    }

    int[][] dirs = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    for (int[] dir : dirs) {
      int dx = dir[0] * this.stepUnits;
      int dy = dir[1] * this.stepUnits;

      Polyline candA = OperatorSupport.shiftFirstInteriorSegment(polyA, dx, dy, angle);
      Polyline candB = OperatorSupport.shiftFirstInteriorSegment(polyB, dx, dy, angle);
      if (candA == null || candB == null) {
        if (telemetry != null) {
          telemetry.recordRejectedAngle();
        }
        continue;
      }

      if (attemptPairCandidate(
          board,
          tree,
          traceA,
          polyA,
          candA,
          traceB,
          polyB,
          candB,
          layer,
          cutoff,
          context,
          unitsPerMm,
          journal,
          telemetry,
          scratch,
          scratchIgnoreNet)) {
        return true;
      }
    }
    return false;
  }

  private static boolean attemptPairCandidate(
      RoutingBoard board,
      ShapeSearchTree tree,
      PolylineTrace traceA,
      Polyline polyA,
      Polyline candA,
      PolylineTrace traceB,
      Polyline polyB,
      Polyline candB,
      int layer,
      double cutoff,
      OperatorContext context,
      double unitsPerMm,
      BoardDeltaJournal journal,
      MoveTelemetry telemetry,
      List<TreeEntry> scratch,
      int[] scratchIgnoreNet) {
    // Evaluate foreign drill repulsion improvement across the shifted pair
    double beforeDrill =
        pairDrillEnergy(tree, scratch, scratchIgnoreNet, layer, traceA, polyA, cutoff)
            + pairDrillEnergy(tree, scratch, scratchIgnoreNet, layer, traceB, polyB, cutoff);
    double afterDrill =
        pairDrillEnergy(tree, scratch, scratchIgnoreNet, layer, traceA, candA, cutoff)
            + pairDrillEnergy(tree, scratch, scratchIgnoreNet, layer, traceB, candB, cutoff);
    if (!Double.isFinite(beforeDrill)
        || !Double.isFinite(afterDrill)
        || afterDrill >= beforeDrill - 1e-9) {
      if (telemetry != null) {
        telemetry.recordRejectedEnergy();
      }
      return false;
    }

    // Reject detours exceeding per-trace length budget (floor + ratio)
    double baseLen = polyA.lengthApprox() + polyB.lengthApprox();
    double addedLen = (candA.lengthApprox() + candB.lengthApprox()) - baseLen;
    double maxAllowed =
        Math.max(
            context.policy().shortTraceFloorMm() * unitsPerMm,
            baseLen * context.policy().maxPerNetOverheadRatio());
    if (!Double.isFinite(addedLen) || !Double.isFinite(maxAllowed) || addedLen > maxAllowed) {
      if (telemetry != null) {
        telemetry.recordRejectedLength();
      }
      return false;
    }

    TileShape[] shapesA =
        candA.offsetShapes(traceA.getHalfWidth(), 0, Math.min(4, candA.cornerCount()));
    TileShape[] shapesB =
        candB.offsetShapes(traceB.getHalfWidth(), 0, Math.min(4, candB.cornerCount()));
    if (shapesOverlap(shapesA, shapesB)) {
      if (telemetry != null) {
        telemetry.recordRejectedClearance();
      }
      return false;
    }

    Set<Pin> contactPinsA = traceA.touchingPinsAtEndCorners();
    Set<Pin> contactPinsB = traceB.touchingPinsAtEndCorners();

    // Atomic two-trace transaction: remove BOTH before checking/inserting so traceA's new
    // position is never falsely blocked by traceB's old (vacated) position!
    boolean removedA = false;
    boolean removedB = false;
    boolean recordedA = false;
    boolean recordedB = false;
    PolylineTrace insA = null;
    PolylineTrace insB = null;
    boolean ok = false;
    int mark = journal.mark();
    try {
      if (!board.removeItems(List.of((Item) traceA))) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      removedA = true;
      if (!board.removeItems(List.of((Item) traceB))) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      removedB = true;

      insA = OperatorSupport.checkAndInsertTrace(board, traceA, candA, shapesA, contactPinsA);
      if (insA == null) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      insB = OperatorSupport.checkAndInsertTrace(board, traceB, candB, shapesB, contactPinsB);
      if (insB == null) {
        return OperatorSupport.rejectClearance(telemetry);
      }
      journal.recordReplacement(traceA, insA);
      recordedA = true;
      journal.recordReplacement(traceB, insB);
      recordedB = true;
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
        if (!recordedB) {
          if (insB != null) {
            board.removeItem(insB);
          }
          if (removedB) {
            board.insertItem(traceB);
          }
        }
        if (!recordedA) {
          if (insA != null) {
            board.removeItem(insA);
          }
          if (removedA) {
            board.insertItem(traceA);
          }
        }
      }
    }
  }

  private static double pairDrillEnergy(
      ShapeSearchTree tree,
      List<TreeEntry> scratch,
      int[] scratchIgnoreNet,
      int layer,
      PolylineTrace trace,
      Polyline poly,
      double cutoff) {
    int netNo = trace.netCount() > 0 ? trace.getNetNumber(0) : 0;
    FloatPoint p1 = poly.corner(1).toFloat();
    FloatPoint p2 = poly.corner(2).toFloat();
    return foreignDrillRepulsion(
        tree, scratch, scratchIgnoreNet, layer, netNo, p1.x, p1.y, p2.x, p2.y, cutoff);
  }
}
