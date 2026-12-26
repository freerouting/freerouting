package app.freerouting.board.signalintegrity;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.board.signalintegrity.model.BoardCoordSpace;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.List;

/**
 * Electrostatic trace repulsion ("Anti-PullTight") crosstalk energy evaluator.
 *
 * <p>Uses {@link ShapeSearchTree#overlappingTreeEntries} with reusable scratch buffers to compute
 * exact continuous 2D segment-to-segment separation {@code s} and parallel overlap {@code
 * l_parallel} with symmetric {@code 2x} pairwise energy accounting.
 */
public final class ElectrostaticRepulsionRule {

  /** Singleton instance of the stateless electrostatic repulsion rule. */
  public static final ElectrostaticRepulsionRule INSTANCE = new ElectrostaticRepulsionRule();

  private static final double MIN_PARALLEL_ALIGNMENT = 0.1;

  private ElectrostaticRepulsionRule() {}

  /** Evaluates crosstalk repulsion energy for a single trace segment against neighboring nets. */
  public double evaluateSegment(
      BasicBoard board,
      ShapeSearchTree tree,
      List<TreeEntry> scratchEntries,
      int[] scratchIgnoreNet,
      int layer,
      int netNo,
      int halfWidth,
      double x1,
      double y1,
      double x2,
      double y2,
      double cutoffUnits) {
    if (board == null || tree == null) {
      return 0.0;
    }
    double segLen = Math.hypot(x2 - x1, y2 - y1);
    if (segLen < 1.0) {
      return 0.0;
    }
    double ux = (x2 - x1) / segLen;
    double uy = (y2 - y1) / segLen;

    Net partner = null;
    if (netNo > 0 && board.rules != null && board.rules.nets != null) {
      Net net = board.rules.nets.get(netNo);
      if (net != null && board.rules.differentialPairs != null) {
        DifferentialPair pair = board.rules.differentialPairs.findForNet(net);
        if (pair != null) {
          partner = pair.getPartner(net);
        }
      }
    }

    int minX = BoardCoordSpace.clampToInt(Math.floor(Math.min(x1, x2) - halfWidth - cutoffUnits));
    int minY = BoardCoordSpace.clampToInt(Math.floor(Math.min(y1, y2) - halfWidth - cutoffUnits));
    int maxX = BoardCoordSpace.clampToInt(Math.ceil(Math.max(x1, x2) + halfWidth + cutoffUnits));
    int maxY = BoardCoordSpace.clampToInt(Math.ceil(Math.max(y1, y2) + halfWidth + cutoffUnits));
    IntBox queryBox = new IntBox(minX, minY, maxX, maxY);

    scratchEntries.clear();
    scratchIgnoreNet[0] = netNo;
    tree.overlappingTreeEntries(
        queryBox, layer, netNo > 0 ? scratchIgnoreNet : new int[0], scratchEntries);

    double energy = 0.0;
    double normScale = Math.max(1.0, cutoffUnits * 0.25);

    for (int i = 0, n = scratchEntries.size(); i < n; i++) {
      TreeEntry entry = scratchEntries.get(i);
      if (!(entry.object instanceof PolylineTrace other)) {
        continue;
      }
      // 1. Pre-filter: skip same-net traces
      if (netNo > 0 && other.containsNet(netNo)) {
        continue;
      }
      // 2. Pre-filter: 4-comparison axis-aligned IntBox distance > cutoff
      IntBox itemBox = other.boundingBox();
      if (itemBox == null
          || itemBox.ur.x < minX
          || itemBox.ll.x > maxX
          || itemBox.ur.y < minY
          || itemBox.ll.y > maxY) {
        continue;
      }
      // 3. Pre-filter: skip coupled differential-pair partner
      if (partner != null && other.containsNet(partner.netNumber)) {
        continue;
      }

      int segIdx = entry.shapeIndexInObject;
      Polyline otherPoly = other.polyline();
      if (segIdx < 0 || segIdx >= otherPoly.cornerCount() - 1) {
        continue;
      }
      FloatPoint o1 = otherPoly.corner(segIdx).toFloat();
      FloatPoint o2 = otherPoly.corner(segIdx + 1).toFloat();
      double oLen = Math.hypot(o2.x - o1.x, o2.y - o1.y);
      if (oLen < 1.0) {
        continue;
      }
      double vx = (o2.x - o1.x) / oLen;
      double vy = (o2.y - o1.y) / oLen;
      // 4. Pre-filter: skip nearly perpendicular segments
      double alignment = Math.abs(ux * vx + uy * vy);
      if (alignment < MIN_PARALLEL_ALIGNMENT) {
        continue;
      }

      // Project neighbor endpoints onto segment A's axis to get parallel overlap
      double p1 = (o1.x - x1) * ux + (o1.y - y1) * uy;
      double p2 = (o2.x - x1) * ux + (o2.y - y1) * uy;
      double oMin = Math.min(p1, p2);
      double oMax = Math.max(p1, p2);
      double overlap = Math.min(segLen, oMax) - Math.max(0.0, oMin);
      if (overlap <= 0.0) {
        continue;
      }

      // Exact 2D segment-to-segment centerline distance and edge-to-edge gap
      double centerDist = segmentToSegmentDistance(x1, y1, x2, y2, o1.x, o1.y, o2.x, o2.y);
      double edgeGap = Math.max(0.0, centerDist - halfWidth - other.getHalfWidth());
      if (edgeGap >= cutoffUnits) {
        continue;
      }

      double dNorm = Math.max(0.25, edgeGap / normScale);
      double lNorm = overlap / normScale;
      // Symmetric 2x pairwise interaction with inverse-square near-field decay so moves strongly
      // avoid slamming a trace close to a quiet neighbor to gain marginal far-field spacing.
      energy += 2.0 * alignment * (lNorm / (dNorm * dNorm));
    }
    return energy;
  }

  /**
   * Computes the exact minimum Euclidean distance between two 2D line segments {@code (ax1,
   * ay1)-(ax2, ay2)} and {@code (bx1, by1)-(bx2, by2)}.
   */
  public static double segmentToSegmentDistance(
      double ax1,
      double ay1,
      double ax2,
      double ay2,
      double bx1,
      double by1,
      double bx2,
      double by2) {
    double ux = ax2 - ax1;
    double uy = ay2 - ay1;
    double vx = bx2 - bx1;
    double vy = by2 - by1;
    double wx = ax1 - bx1;
    double wy = ay1 - by1;

    double a = ux * ux + uy * uy;
    double b = ux * vx + uy * vy;
    double c = vx * vx + vy * vy;
    double d = ux * wx + uy * wy;
    double e = vx * wx + vy * wy;
    double denom = a * c - b * b;

    double sN;
    double sD = denom;
    double tN;
    double tD = denom;

    if (denom < 1e-12) {
      sN = 0.0;
      sD = 1.0;
      tN = e;
      tD = c;
    } else {
      sN = (b * e - c * d);
      tN = (a * e - b * d);
      if (sN < 0.0) {
        sN = 0.0;
        tN = e;
        tD = c;
      } else if (sN > sD) {
        sN = sD;
        tN = e + b;
        tD = c;
      }
    }

    if (tN < 0.0) {
      tN = 0.0;
      if (-d < 0.0) {
        sN = 0.0;
      } else if (-d > a) {
        sN = sD;
      } else {
        sN = -d;
        sD = a;
      }
    } else if (tN > tD) {
      tN = tD;
      if ((-d + b) < 0.0) {
        sN = 0.0;
      } else if ((-d + b) > a) {
        sN = sD;
      } else {
        sN = (-d + b);
        sD = a;
      }
    }

    double sc = Math.abs(sN) < 1e-12 ? 0.0 : sN / sD;
    double tc = Math.abs(tN) < 1e-12 ? 0.0 : tN / tD;
    double dx = wx + sc * ux - tc * vx;
    double dy = wy + sc * uy - tc * vy;
    return Math.hypot(dx, dy);
  }

  /**
   * Returns the maximum continuous parallel overlap (in board units) between segment {@code (x1,
   * y1)-(x2, y2)} and any distinct-net {@link PolylineTrace} within {@code cutoffUnits}.
   */
  public double maxParallelOverlap(
      BasicBoard board,
      ShapeSearchTree tree,
      List<TreeEntry> scratchEntries,
      int[] scratchIgnoreNet,
      int layer,
      int netNo,
      int halfWidth,
      double x1,
      double y1,
      double x2,
      double y2,
      double cutoffUnits) {
    if (board == null || tree == null) {
      return 0.0;
    }
    double segLen = Math.hypot(x2 - x1, y2 - y1);
    if (segLen < 1.0) {
      return 0.0;
    }
    double ux = (x2 - x1) / segLen;
    double uy = (y2 - y1) / segLen;

    int minX = BoardCoordSpace.clampToInt(Math.floor(Math.min(x1, x2) - halfWidth - cutoffUnits));
    int minY = BoardCoordSpace.clampToInt(Math.floor(Math.min(y1, y2) - halfWidth - cutoffUnits));
    int maxX = BoardCoordSpace.clampToInt(Math.ceil(Math.max(x1, x2) + halfWidth + cutoffUnits));
    int maxY = BoardCoordSpace.clampToInt(Math.ceil(Math.max(y1, y2) + halfWidth + cutoffUnits));
    IntBox queryBox = new IntBox(minX, minY, maxX, maxY);

    scratchEntries.clear();
    scratchIgnoreNet[0] = netNo;
    tree.overlappingTreeEntries(
        queryBox, layer, netNo > 0 ? scratchIgnoreNet : new int[0], scratchEntries);

    double maxOverlap = 0.0;
    for (int i = 0, n = scratchEntries.size(); i < n; i++) {
      TreeEntry entry = scratchEntries.get(i);
      if (!(entry.object instanceof PolylineTrace other)) {
        continue;
      }
      if (netNo > 0 && other.containsNet(netNo)) {
        continue;
      }
      int segIdx = entry.shapeIndexInObject;
      Polyline otherPoly = other.polyline();
      if (segIdx < 0 || segIdx >= otherPoly.cornerCount() - 1) {
        continue;
      }
      FloatPoint o1 = otherPoly.corner(segIdx).toFloat();
      FloatPoint o2 = otherPoly.corner(segIdx + 1).toFloat();
      double oLen = Math.hypot(o2.x - o1.x, o2.y - o1.y);
      if (oLen < 1.0) {
        continue;
      }
      double vx = (o2.x - o1.x) / oLen;
      double vy = (o2.y - o1.y) / oLen;
      if (Math.abs(ux * vx + uy * vy) < 0.85) {
        continue;
      }
      double p1 = (o1.x - x1) * ux + (o1.y - y1) * uy;
      double p2 = (o2.x - x1) * ux + (o2.y - y1) * uy;
      double overlap = Math.min(segLen, Math.max(p1, p2)) - Math.max(0.0, Math.min(p1, p2));
      if (overlap > maxOverlap) {
        maxOverlap = overlap;
      }
    }
    return maxOverlap;
  }

  /** Evaluates total pairwise crosstalk repulsion energy across all traces on {@code board}. */
  public double evaluateBoard(BasicBoard board, BoardFieldContext context) {
    if (board == null || board.searchTreeManager == null) {
      return 0.0;
    }
    ShapeSearchTree tree = board.searchTreeManager.getDefaultTree();
    if (tree == null) {
      return 0.0;
    }
    List<TreeEntry> scratchEntries = new ArrayList<>(64);
    int[] scratchIgnoreNet = new int[1];
    double cellSize = context != null ? Math.max(1.0, context.getCellSizeBoardUnits()) : 100.0;

    double total = 0.0;
    for (Trace trace : board.getTraces()) {
      if (trace instanceof PolylineTrace polylineTrace) {
        int layer = polylineTrace.getLayer();
        int halfWidth = polylineTrace.getHalfWidth();
        int netNo = polylineTrace.netCount() > 0 ? polylineTrace.getNetNumber(0) : 0;
        double cutoff = Math.max(6.0 * halfWidth, 3.0 * cellSize);
        Polyline polyline = polylineTrace.polyline();
        int corners = polyline.cornerCount();
        for (int i = 0; i < corners - 1; i++) {
          FloatPoint p1 = polyline.corner(i).toFloat();
          FloatPoint p2 = polyline.corner(i + 1).toFloat();
          // Divide by 2.0 on full-board sum so each pairwise interaction is counted once globally
          total +=
              0.5
                  * evaluateSegment(
                      board,
                      tree,
                      scratchEntries,
                      scratchIgnoreNet,
                      layer,
                      netNo,
                      halfWidth,
                      p1.x,
                      p1.y,
                      p2.x,
                      p2.y,
                      cutoff);
        }
      }
    }
    return total;
  }
}
