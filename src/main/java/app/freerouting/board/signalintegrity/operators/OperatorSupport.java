package app.freerouting.board.signalintegrity.operators;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.NetGroupClassification;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.TileShape;
import java.util.HashSet;
import java.util.Set;

/** Shared package-private helpers for Tier 4 signal-integrity movement operators. */
final class OperatorSupport {

  private OperatorSupport() {}

  /** Collects every net number belonging to a policy-locked group in {@code ctx}. */
  static Set<Integer> collectLockedNets(StructuralContext ctx, RulePolicy policy) {
    Set<Integer> locked = new HashSet<>();
    if (ctx == null || policy == null) {
      return locked;
    }
    for (NetGroupClassification group : ctx.netGroups()) {
      if (group != null && group.netNumbers() != null && policy.isGroupLocked(group.kind())) {
        for (int netNo : group.netNumbers()) {
          locked.add(netNo);
        }
      }
    }
    return locked;
  }

  /** Returns {@code true} if any net attached to {@code item} is in {@code lockedNets}. */
  static boolean hasLockedNet(Item item, Set<Integer> lockedNets) {
    if (item == null || lockedNets.isEmpty() || item.netNumbers == null) {
      return false;
    }
    for (int netNo : item.netNumbers) {
      if (lockedNets.contains(netNo)) {
        return true;
      }
    }
    return false;
  }

  /** Computes the midpoint of two {@code long} coordinates without signed addition overflow. */
  static double midpoint(long a, long b) {
    return 0.5 * a + 0.5 * b;
  }

  /** Records a clearance rejection on {@code telemetry} if non-null and returns {@code false}. */
  static boolean rejectClearance(MoveTelemetry telemetry) {
    if (telemetry != null) {
      telemetry.recordRejectedClearance();
    }
    return false;
  }

  /** Validates that segment {@code a -> b} is non-degenerate and satisfies {@code restriction}. */
  static boolean isValidAngle(Point a, Point b, AngleRestriction restriction) {
    if (a == null || b == null || a.equals(b)) {
      return false;
    }
    if (restriction == null || restriction == AngleRestriction.NONE) {
      return true;
    }
    if (!(a instanceof IntPoint ia) || !(b instanceof IntPoint ib)) {
      return false;
    }
    long dx = Math.abs((long) ib.x - ia.x);
    long dy = Math.abs((long) ib.y - ia.y);
    return switch (restriction) {
      case NINETY_DEGREE -> dx == 0L || dy == 0L;
      case FORTYFIVE_DEGREE -> dx == 0L || dy == 0L || dx == dy;
      case NONE -> true;
    };
  }

  /**
   * Validates precomputed candidate trace shapes against the live board and inserts {@code cand}
   * without cleaning, using {@code contactPins} captured before removing {@code orig}. Removes and
   * returns {@code null} if insertion creates any violation.
   */
  static PolylineTrace checkAndInsertTrace(
      RoutingBoard board,
      PolylineTrace orig,
      Polyline cand,
      TileShape[] precomputed,
      Set<Pin> contactPins) {
    Set<Pin> pins = contactPins != null ? contactPins : orig.touchingPinsAtEndCorners();
    for (TileShape shape : precomputed) {
      if (shape == null
          || !board.checkTraceShape(
              shape, orig.getLayer(), orig.netNumbers, orig.clearanceClassIndex(), pins)) {
        return null;
      }
    }
    FixedState fixedState =
        orig.getFixedState() != null ? orig.getFixedState() : FixedState.UNFIXED;
    PolylineTrace inserted =
        board.insertTraceWithoutCleaning(
            cand,
            orig.getLayer(),
            orig.getHalfWidth(),
            orig.netNumbers,
            orig.clearanceClassIndex(),
            fixedState);
    if (inserted == null || !inserted.clearanceViolations().isEmpty()) {
      if (inserted != null) {
        board.removeItem(inserted);
      }
      return null;
    }
    return inserted;
  }

  /**
   * Shifts the first interior orthogonal span ({@code corners[1] -> corners[2]}) perpendicular by
   * {@code delta} along its exact incident orthogonal or 45-degree legs.
   */
  static Polyline shiftAlongIncidentLegs(Polyline poly, int delta, AngleRestriction angle) {
    int n = poly.cornerCount();
    if (n < 4
        || !(poly.corner(0) instanceof IntPoint ip0)
        || !(poly.corner(1) instanceof IntPoint ip1)
        || !(poly.corner(2) instanceof IntPoint ip2)
        || !(poly.corner(3) instanceof IntPoint ip3)) {
      return null;
    }
    long dx1;
    long dy1;
    long dx2;
    long dy2;
    if (ip1.y == ip2.y && ip1.x != ip2.x) {
      dy1 = delta;
      dy2 = delta;
      dx1 = legOffset(ip0, ip1, true, delta);
      dx2 = legOffset(ip3, ip2, true, delta);
      if (dx1 == Long.MIN_VALUE || dx2 == Long.MIN_VALUE) {
        return null;
      }
    } else if (ip1.x == ip2.x && ip1.y != ip2.y) {
      dx1 = delta;
      dx2 = delta;
      dy1 = legOffset(ip0, ip1, false, delta);
      dy2 = legOffset(ip3, ip2, false, delta);
      if (dy1 == Long.MIN_VALUE || dy2 == Long.MIN_VALUE) {
        return null;
      }
    } else {
      return null;
    }
    long nx1 = (long) ip1.x + dx1;
    long ny1 = (long) ip1.y + dy1;
    long nx2 = (long) ip2.x + dx2;
    long ny2 = (long) ip2.y + dy2;
    if (nx1 < Integer.MIN_VALUE
        || nx1 > Integer.MAX_VALUE
        || ny1 < Integer.MIN_VALUE
        || ny1 > Integer.MAX_VALUE
        || nx2 < Integer.MIN_VALUE
        || nx2 > Integer.MAX_VALUE
        || ny2 < Integer.MIN_VALUE
        || ny2 > Integer.MAX_VALUE) {
      return null;
    }
    IntPoint c1 = new IntPoint((int) nx1, (int) ny1);
    IntPoint c2 = new IntPoint((int) nx2, (int) ny2);
    if (!isValidAngle(ip0, c1, angle)
        || !isValidAngle(c1, c2, angle)
        || !isValidAngle(c2, ip3, angle)) {
      return null;
    }
    Point[] corners = new Point[n];
    for (int i = 0; i < n; i++) {
      corners[i] = poly.corner(i);
    }
    corners[1] = c1;
    corners[2] = c2;
    Polyline cand = new Polyline(corners);
    return cand.cornerCount() == n ? cand : null;
  }

  /** Resolves board units per millimeter, defaulting safely to {@code 1.0}. */
  static double resolveUnitsPerMm(RoutingBoard board) {
    if (board == null || board.communication == null) {
      return 1.0;
    }
    double u = board.communication.getResolution(Unit.MM);
    return (Double.isFinite(u) && u > 0.0) ? u : 1.0;
  }

  /**
   * Shifts {@code corners[1]} and {@code corners[2]} rigidly by {@code (dx, dy)} if all three
   * modified segments satisfy {@code angle} and stay within {@code int} bounds.
   */
  static Polyline shiftFirstInteriorSegment(Polyline poly, int dx, int dy, AngleRestriction angle) {
    int n = poly.cornerCount();
    if (n < 4
        || !(poly.corner(1) instanceof IntPoint ip1)
        || !(poly.corner(2) instanceof IntPoint ip2)) {
      return null;
    }
    long nx1 = (long) ip1.x + dx;
    long ny1 = (long) ip1.y + dy;
    long nx2 = (long) ip2.x + dx;
    long ny2 = (long) ip2.y + dy;
    if (nx1 < Integer.MIN_VALUE
        || nx1 > Integer.MAX_VALUE
        || ny1 < Integer.MIN_VALUE
        || ny1 > Integer.MAX_VALUE
        || nx2 < Integer.MIN_VALUE
        || nx2 > Integer.MAX_VALUE
        || ny2 < Integer.MIN_VALUE
        || ny2 > Integer.MAX_VALUE) {
      return null;
    }
    IntPoint c1 = new IntPoint((int) nx1, (int) ny1);
    IntPoint c2 = new IntPoint((int) nx2, (int) ny2);
    Point[] corners = new Point[n];
    for (int i = 0; i < n; i++) {
      corners[i] = poly.corner(i);
    }
    if (!isValidAngle(corners[0], c1, angle)
        || !isValidAngle(c1, c2, angle)
        || !isValidAngle(c2, corners[3], angle)) {
      return null;
    }
    corners[1] = c1;
    corners[2] = c2;
    Polyline cand = new Polyline(corners);
    return cand.cornerCount() == n ? cand : null;
  }

  private static long legOffset(IntPoint anchor, IntPoint corner, boolean shiftY, int delta) {
    long ldx = (long) corner.x - anchor.x;
    long ldy = (long) corner.y - anchor.y;
    if ((shiftY ? ldx : ldy) == 0L) {
      return 0L;
    }
    if (Math.abs(ldx) == Math.abs(ldy)) {
      return ((ldx > 0L) == (ldy > 0L)) ? delta : -delta;
    }
    return Long.MIN_VALUE;
  }
}
