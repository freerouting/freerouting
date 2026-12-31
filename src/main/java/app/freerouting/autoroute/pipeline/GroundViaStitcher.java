package app.freerouting.autoroute.pipeline;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic post-route ground via fencing/stitching along RF traces (#1251).
 *
 * <p>Strictly read-only on existing traces: candidates that would violate board bounds or DRC
 * clearance are skipped and reported as fence gaps.
 */
public final class GroundViaStitcher {

  private GroundViaStitcher() {}

  /** A skipped fence position where no DRC-clean via could be placed. */
  public record FenceGap(String netName, int layer, int x, int y, boolean positiveSide) {}

  /** Summary report of a stitching pass. */
  public record Report(int viasPlaced, int candidatesSkipped, List<FenceGap> gaps) {

    /** Formats a deterministic, locale-independent summary line for logs. */
    public String formatSummary() {
      return String.format(
          Locale.ROOT,
          "Ground via stitching: %d via(s) placed, %d candidate(s) skipped",
          viasPlaced,
          candidatesSkipped);
    }
  }

  /**
   * Places ground fence vias on both sides of all {@link PolylineTrace} segments belonging to
   * {@code targetNetNumbers}.
   */
  public static Report stitch(
      RoutingBoard board,
      Set<Integer> targetNetNumbers,
      int groundNetNumber,
      Padstack viaPadstack,
      int clearanceClassIndex,
      double pitchBoardUnits,
      double offsetBoardUnits) {
    if (board == null
        || targetNetNumbers == null
        || targetNetNumbers.isEmpty()
        || viaPadstack == null
        || pitchBoardUnits <= 0.0
        || offsetBoardUnits <= 0.0) {
      return new Report(0, 0, List.of());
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

    int[] groundNets = new int[] {groundNetNumber};
    int viasPlaced = 0;
    int skipped = 0;
    List<FenceGap> gaps = new ArrayList<>();
    Set<Long> visitedCoords = new HashSet<>();

    for (Trace trace : traces) {
      if (!(trace instanceof PolylineTrace polylineTrace)) {
        continue;
      }
      int layer = trace.getLayer();
      int netNo = trace.getNetNumber(0);
      String netName =
          board.rules.nets.get(netNo) != null ? board.rules.nets.get(netNo).name : "net_" + netNo;
      FloatPoint[] corners = polylineTrace.polyline().cornerApproxArr();
      for (int i = 0; i + 1 < corners.length; i++) {
        FloatPoint a = corners[i];
        FloatPoint b = corners[i + 1];
        double dx = b.x - a.x;
        double dy = b.y - a.y;
        double len = Math.hypot(dx, dy);
        if (len < pitchBoardUnits * 0.5) {
          continue;
        }
        double ux = dx / len;
        double uy = dy / len;
        double nx = -uy;
        double ny = ux;
        int steps = (int) Math.floor(len / pitchBoardUnits);
        for (int s = 0; s <= steps; s++) {
          double dist = Math.min(len, s * pitchBoardUnits);
          double cx = a.x + ux * dist;
          double cy = a.y + uy * dist;
          for (int side = -1; side <= 1; side += 2) {
            int vx = (int) Math.round(cx + side * nx * offsetBoardUnits);
            int vy = (int) Math.round(cy + side * ny * offsetBoardUnits);
            long coordKey = (((long) vx) << 32) | (vy & 0xFFFFFFFFL);
            if (!visitedCoords.add(coordKey)) {
              continue;
            }
            IntPoint loc = new IntPoint(vx, vy);
            if (!canPlaceViaCleanly(
                board, viaPadstack, loc, groundNetNumber, clearanceClassIndex)) {
              skipped++;
              gaps.add(new FenceGap(netName, layer, vx, vy, side > 0));
              continue;
            }
            Via placed =
                board.insertVia(
                    viaPadstack, loc, groundNets, clearanceClassIndex, FixedState.UNFIXED, true);
            if (placed != null) {
              viasPlaced++;
            } else {
              skipped++;
              gaps.add(new FenceGap(netName, layer, vx, vy, side > 0));
            }
          }
        }
      }
    }
    return new Report(viasPlaced, skipped, List.copyOf(gaps));
  }

  private static boolean canPlaceViaCleanly(
      RoutingBoard board,
      Padstack padstack,
      IntPoint location,
      int groundNetNumber,
      int clearanceClassIndex) {
    int classCount = board.rules.clearanceMatrix.getClassCount();
    for (int layer = padstack.fromLayer(); layer <= padstack.toLayer(); layer++) {
      ConvexShape viaShape = padstack.getShape(layer);
      if (viaShape == null) {
        continue;
      }
      Area translated = viaShape.translateBy(location.differenceBy(IntPoint.ZERO));
      TileShape viaBox = translated.boundingBox();
      if (!board.boundingBox.contains(viaBox)) {
        return false;
      }
      if (board.getOutline() != null
          && board.getOutline().lineCount() > 0
          && !board.getOutline().boundingBox().contains(viaBox)) {
        return false;
      }
      int maxClearance = 0;
      for (int c = 0; c < classCount; c++) {
        int a = board.rules.clearanceMatrix.getValue(c, clearanceClassIndex, layer, false);
        int b = board.rules.clearanceMatrix.getValue(clearanceClassIndex, c, layer, false);
        maxClearance = Math.max(maxClearance, Math.max(a, b));
      }
      Shape checkBox = viaBox.enlarge(maxClearance);
      for (Item item : board.overlappingItems(checkBox, layer)) {
        int required =
            Math.max(
                board.rules.clearanceMatrix.getValue(
                    item.clearanceClassIndex(), clearanceClassIndex, layer, false),
                board.rules.clearanceMatrix.getValue(
                    clearanceClassIndex, item.clearanceClassIndex(), layer, false));
        Shape expanded = viaBox.enlarge(Math.max(0, required));
        // Check obstacle drillability and clearance before same-net fast path.
        if (item instanceof ObstacleArea obstacle) {
          if (!obstacle.isDrillable(groundNetNumber) && item.boundingBox().intersects(expanded)) {
            return false;
          }
          continue;
        }
        if (item instanceof Pin pin
            && !pin.drillAllowed()
            && item.boundingBox().intersects(viaBox)) {
          return false;
        }
        if (item instanceof Via existingVia && existingVia.getCenter().equals(location)) {
          return false;
        }
        if (item.containsNet(groundNetNumber)) {
          continue;
        }
        if (item.boundingBox().intersects(expanded)) {
          return false;
        }
      }
    }
    return true;
  }
}
