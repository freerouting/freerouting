package app.freerouting.rules;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Polyline;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Trace widths and clearances that depend on where a trace lies: the full width and clearance
 * outside of a set of areas (KiCad courtyards), and narrower values inside them. Each area belongs
 * to a component and follows it when the component moves.
 */
public final class AreaTraceRules implements Serializable {

  private static final long serialVersionUID = 1L;

  /** Tolerance, in board units, for rounding at the edge of an area. */
  private static final double EDGE_TOLERANCE = 4.0;

  /** A polygon attached to a component. */
  public static final class Area implements Serializable {
    private static final long serialVersionUID = 1L;
    private final int componentId;
    private final double[] poseX;
    private final double[] poseY;
    private final double[] x;
    private final double[] y;
    private final boolean convex;
    private double minX;
    private double minY;
    private double maxX;
    private double maxY;

    /** An area given in board coordinates at the current pose of its component (0: none). */
    public Area(BasicBoard board, int componentId, double[] x, double[] y) {
      this.componentId = componentId;
      this.x = x.clone();
      this.y = y.clone();
      this.poseX = x.clone();
      this.poseY = y.clone();
      this.convex = isConvex(x, y);
      Component component = component(board, componentId);
      if (component != null) {
        double[] pose = pose(board, component);
        for (int i = 0; i < x.length; i++) {
          double dx = x[i] - pose[0];
          double dy = y[i] - pose[1];
          poseX[i] = (dx * pose[2] + dy * pose[3]) * pose[4];
          poseY[i] = -dx * pose[3] + dy * pose[2];
        }
      }
      updateBox();
    }

    private void follow(BasicBoard board) {
      Component component = component(board, componentId);
      if (component == null) {
        return;
      }
      double[] pose = pose(board, component);
      for (int i = 0; i < x.length; i++) {
        double lx = poseX[i] * pose[4];
        double ly = poseY[i];
        x[i] = pose[0] + lx * pose[2] - ly * pose[3];
        y[i] = pose[1] + lx * pose[3] + ly * pose[2];
      }
      updateBox();
    }

    private static Component component(BasicBoard board, int id) {
      Component component = id > 0 ? board.components.get(id) : null;
      return component != null && component.getExactLocation() != null ? component : null;
    }

    /** Origin, cosine and sine of the world rotation, and the mirror sign. */
    private static double[] pose(BasicBoard board, Component component) {
      boolean back = !component.placedOnFront();
      double angle = component.getRotationInDegree();
      if (back && board.components.getFlipStyleRotateFirst()) {
        angle = -angle;
      }
      double radians = Math.toRadians(angle);
      FloatPoint at = component.getExactLocation();
      return new double[] {
        at.x, at.y, StrictMath.cos(radians), StrictMath.sin(radians), back ? -1 : 1
      };
    }

    private void updateBox() {
      minX = Double.POSITIVE_INFINITY;
      minY = Double.POSITIVE_INFINITY;
      maxX = Double.NEGATIVE_INFINITY;
      maxY = Double.NEGATIVE_INFINITY;
      for (int i = 0; i < x.length; i++) {
        minX = Math.min(minX, x[i]);
        minY = Math.min(minY, y[i]);
        maxX = Math.max(maxX, x[i]);
        maxY = Math.max(maxY, y[i]);
      }
    }

    private static boolean isConvex(double[] x, double[] y) {
      int sign = 0;
      int n = x.length;
      for (int i = 0; i < n; i++) {
        int j = (i + 1) % n;
        int k = (i + 2) % n;
        double cross = (x[j] - x[i]) * (y[k] - y[j]) - (y[j] - y[i]) * (x[k] - x[j]);
        if (Math.abs(cross) < 1e-6) {
          continue;
        }
        int s = cross > 0 ? 1 : -1;
        if (sign != 0 && s != sign) {
          return false;
        }
        sign = s;
      }
      return sign != 0;
    }

    /** Whether the point lies inside the polygon. */
    public boolean contains(double px, double py) {
      if (px < minX || px > maxX || py < minY || py > maxY) {
        return false;
      }
      boolean inside = false;
      for (int i = 0, j = x.length - 1; i < x.length; j = i++) {
        if ((y[i] > py) != (y[j] > py) && px < (x[j] - x[i]) * (py - y[i]) / (y[j] - y[i]) + x[i]) {
          inside = !inside;
        }
      }
      return inside;
    }

    private double edgeDistance(double px, double py) {
      double best = Double.POSITIVE_INFINITY;
      for (int i = 0, j = x.length - 1; i < x.length; j = i++) {
        double ex = x[i] - x[j];
        double ey = y[i] - y[j];
        double len = ex * ex + ey * ey;
        double t = len == 0 ? 0 : Math.clamp(((px - x[j]) * ex + (py - y[j]) * ey) / len, 0, 1);
        best = Math.min(best, Math.hypot(px - x[j] - t * ex, py - y[j] - t * ey));
      }
      return best;
    }

    /** The parameters along the segment a-b at which it crosses the polygon edges. */
    private void crossings(double ax, double ay, double bx, double by, List<Double> out) {
      double dx = bx - ax;
      double dy = by - ay;
      for (int i = 0, j = x.length - 1; i < x.length; j = i++) {
        double ex = x[i] - x[j];
        double ey = y[i] - y[j];
        double den = dx * ey - dy * ex;
        if (Math.abs(den) < 1e-9) {
          continue;
        }
        double wx = x[j] - ax;
        double wy = y[j] - ay;
        double t = (wx * ey - wy * ex) / den;
        double u = (wx * dy - wy * dx) / den;
        if (t > 0 && t < 1 && u >= 0 && u <= 1) {
          out.add(t);
        }
      }
    }
  }

  /**
   * What applies to the traces of a net on a layer inside a set of areas. Half widths of 0 leave
   * the width unchanged; a clearance class of -1 leaves the clearance unchanged.
   */
  public static final class Zone implements Serializable {
    private static final long serialVersionUID = 1L;
    private final Area[] areas;
    public final int preferredHalfWidth;
    public final int minHalfWidth;
    public final int clearanceClass;

    /** The clearance class the reduced class replaces. */
    public final int baseClearanceClass;

    /** How much closer to other copper the maze search may pass inside the zone. */
    public final int clearanceSaving;

    /** Creates a zone. */
    public Zone(
        List<Area> areas,
        int preferredHalfWidth,
        int minHalfWidth,
        int clearanceClass,
        int baseClearanceClass,
        int clearanceSaving) {
      this.areas = areas.toArray(new Area[0]);
      this.preferredHalfWidth = preferredHalfWidth;
      this.minHalfWidth = minHalfWidth;
      this.clearanceClass = clearanceClass;
      this.baseClearanceClass = baseClearanceClass;
      this.clearanceSaving = clearanceSaving;
    }

    /** Whether the point lies in one of the areas. */
    public boolean contains(double x, double y) {
      for (Area area : areas) {
        if (area.contains(x, y)) {
          return true;
        }
      }
      return false;
    }

    /** Whether the point lies in one of the areas or within {@code distance} of one. */
    public boolean near(double x, double y, double distance) {
      for (Area area : areas) {
        if (x < area.minX - distance
            || x > area.maxX + distance
            || y < area.minY - distance
            || y > area.maxY + distance) {
          continue;
        }
        if (area.contains(x, y) || area.edgeDistance(x, y) <= distance) {
          return true;
        }
      }
      return false;
    }

    /** Whether the segment touches one of the areas. */
    public boolean touches(double ax, double ay, double bx, double by) {
      for (Area area : areas) {
        if (Math.max(ax, bx) < area.minX
            || Math.min(ax, bx) > area.maxX
            || Math.max(ay, by) < area.minY
            || Math.min(ay, by) > area.maxY) {
          continue;
        }
        if (area.contains(ax, ay) || area.contains(bx, by)) {
          return true;
        }
        List<Double> cuts = new ArrayList<>();
        area.crossings(ax, ay, bx, by, cuts);
        if (!cuts.isEmpty()) {
          return true;
        }
      }
      return false;
    }

    /** Whether the segment runs at least {@code length} (or wholly) inside the zone. */
    public boolean crosses(FloatPoint a, FloatPoint b, double length) {
      double total = a.distance(b);
      if (total <= 0) {
        return contains(a.x, a.y);
      }
      List<Double> cuts = new ArrayList<>();
      cuts.add(0.0);
      cuts.add(1.0);
      for (Area area : areas) {
        if (Math.max(a.x, b.x) < area.minX
            || Math.min(a.x, b.x) > area.maxX
            || Math.max(a.y, b.y) < area.minY
            || Math.min(a.y, b.y) > area.maxY) {
          continue;
        }
        area.crossings(a.x, a.y, b.x, b.y, cuts);
      }
      cuts.sort(null);
      double inside = 0;
      for (int i = 0; i + 1 < cuts.size(); i++) {
        double tm = (cuts.get(i) + cuts.get(i + 1)) / 2;
        if (contains(a.x + tm * (b.x - a.x), a.y + tm * (b.y - a.y))) {
          inside += (cuts.get(i + 1) - cuts.get(i)) * total;
        }
      }
      return inside >= Math.min(length, total) - 1e-6 && inside > 0;
    }

    /** Whether both points lie in the same convex area. */
    boolean sameConvexArea(FloatPoint a, FloatPoint b) {
      for (Area area : areas) {
        if (area.convex && area.contains(a.x, a.y) && area.contains(b.x, b.y)) {
          return true;
        }
      }
      return false;
    }
  }

  /** The rules of one net on one layer. */
  public static final class LayerRule implements Serializable {
    private static final long serialVersionUID = 1L;

    /** The narrowest half width outside the zones; 0 if no rule limits it. */
    public final int outsideMinHalfWidth;

    public final Zone[] zones;

    /** Creates the rule of a layer. */
    public LayerRule(int outsideMinHalfWidth, List<Zone> zones) {
      this.outsideMinHalfWidth = outsideMinHalfWidth;
      this.zones = zones.toArray(new Zone[0]);
    }

    /** The zone at a point, or null outside every zone. */
    public Zone zoneAt(double x, double y) {
      for (Zone zone : zones) {
        if (zone.contains(x, y)) {
          return zone;
        }
      }
      return null;
    }

    /** The zone at a point, or else one within {@code distance}; null if there is none. */
    public Zone zoneNear(double x, double y, double distance) {
      Zone zone = zoneAt(x, y);
      if (zone != null) {
        return zone;
      }
      for (Zone candidate : zones) {
        if (candidate.near(x, y, distance)) {
          return candidate;
        }
      }
      return null;
    }

    /** A part of a segment, from {@code from} to {@code to} (0 to 1), in {@code zone} or null. */
    public record Span(double from, double to, Zone zone) {}

    /**
     * Splits the segment a-b into the parts inside and outside the zones. Inside parts reach {@code
     * extension} beyond the edge, so that the end of the full-width trace stays mostly outside;
     * inside parts shorter than {@code minInside} are dropped.
     */
    public List<Span> split(
        double ax, double ay, double bx, double by, double extension, double minInside) {
      double length = Math.hypot(bx - ax, by - ay);
      List<Span> result = new ArrayList<>();
      if (length <= 0) {
        return result;
      }
      List<Double> cuts = new ArrayList<>();
      cuts.add(0.0);
      cuts.add(1.0);
      double loX = Math.min(ax, bx);
      double hiX = Math.max(ax, bx);
      double loY = Math.min(ay, by);
      double hiY = Math.max(ay, by);
      boolean any = false;
      for (Zone zone : zones) {
        for (Area area : zone.areas) {
          if (hiX < area.minX || loX > area.maxX || hiY < area.minY || loY > area.maxY) {
            continue;
          }
          any = true;
          area.crossings(ax, ay, bx, by, cuts);
        }
      }
      if (!any) {
        result.add(new Span(0, 1, null));
        return result;
      }
      cuts.sort(null);
      List<Span> raw = new ArrayList<>();
      for (int i = 0; i + 1 < cuts.size(); i++) {
        double t0 = cuts.get(i);
        double t1 = cuts.get(i + 1);
        if (t1 - t0 <= 1e-12) {
          continue;
        }
        double tm = (t0 + t1) / 2;
        add(raw, t0, t1, zoneAt(ax + tm * (bx - ax), ay + tm * (by - ay)));
      }
      List<Span> kept = new ArrayList<>();
      for (Span span : raw) {
        boolean whole = span.from() == 0 && span.to() == 1;
        boolean drop =
            span.zone() != null && !whole && (span.to() - span.from()) * length < minInside;
        add(kept, span.from(), span.to(), drop ? null : span.zone());
      }
      double cursor = 0;
      for (int i = 0; i < kept.size(); i++) {
        Span span = kept.get(i);
        if (span.zone() == null) {
          continue;
        }
        double from = span.from();
        double to = span.to();
        double ext = span.zone().minHalfWidth > 0 ? extension / length : 0;
        if (i > 0 && kept.get(i - 1).zone() == null) {
          from = Math.max(cursor, from - ext);
        }
        if (i + 1 < kept.size() && kept.get(i + 1).zone() == null) {
          to = Math.min(kept.get(i + 1).to(), to + ext);
        }
        if (from - cursor > 0) {
          if ((from - cursor) * length < minInside) {
            from = cursor;
          } else {
            add(result, cursor, from, null);
          }
        }
        if ((1 - to) * length < minInside && i + 2 >= kept.size()) {
          to = 1;
        }
        add(result, from, to, span.zone());
        cursor = to;
      }
      if (cursor < 1) {
        add(result, cursor, 1, null);
      }
      return result;
    }

    private static void add(List<Span> spans, double from, double to, Zone zone) {
      if (to <= from) {
        return;
      }
      if (!spans.isEmpty() && spans.getLast().zone() == zone) {
        spans.set(spans.size() - 1, new Span(spans.getLast().from(), to, zone));
      } else {
        spans.add(new Span(from, to, zone));
      }
    }
  }

  private final List<Area> areas = new ArrayList<>();
  private final Map<Integer, LayerRule[]> nets = new HashMap<>();

  /** Registers an area so that it follows its component. */
  public Area addArea(Area area) {
    areas.add(area);
    return area;
  }

  /** Sets the rules of a net, one per layer (null for a layer without rules). */
  public void put(int netNumber, LayerRule[] layers) {
    nets.put(netNumber, layers);
  }

  public boolean isEmpty() {
    return nets.isEmpty();
  }

  /** The number of nets with rules. */
  public int netCount() {
    return nets.size();
  }

  /** The rules of a net by layer, or null. */
  public LayerRule[] forNet(int netNumber) {
    return nets.get(netNumber);
  }

  /** The rule of a net on a layer, or null. */
  public LayerRule get(int netNumber, int layer) {
    LayerRule[] layers = nets.get(netNumber);
    return layers == null || layer < 0 || layer >= layers.length ? null : layers[layer];
  }

  /** Moves the areas of {@code board}, if it has any, to the current poses of its components. */
  public static void follow(BasicBoard board) {
    if (board != null && board.rules != null && board.rules.getAreaTraceRules() != null) {
      board.rules.getAreaTraceRules().followComponents(board);
    }
  }

  /** Moves the areas to the current poses of their components. */
  public void followComponents(BasicBoard board) {
    for (Area area : areas) {
      area.follow(board);
    }
  }

  /**
   * How far beyond the edge of an area a narrowed trace may reach: the full half width, so that the
   * round end of the full-width trace does not fill the margin of the area.
   */
  public static double extension(int fullHalfWidth) {
    return fullHalfWidth;
  }

  private static Zone zoneOfTrace(BasicBoard board, Trace trace) {
    AreaTraceRules rules = board.rules.getAreaTraceRules();
    if (rules == null || trace.netCount() != 1) {
      return null;
    }
    int net = trace.getNetNumber(0);
    LayerRule rule = rules.get(net, trace.getLayer());
    if (rule == null || rule.zones.length == 0) {
      return null;
    }
    for (Zone zone : rule.zones) {
      if (trace.clearanceClassIndex() == zone.clearanceClass) {
        return zone;
      }
    }
    int full = board.rules.getTraceHalfWidth(net, trace.getLayer());
    FloatPoint a = trace.firstCorner().toFloat();
    FloatPoint b = trace.lastCorner().toFloat();
    for (Zone zone : rule.zones) {
      boolean reduced = zone.minHalfWidth > 0 && trace.getHalfWidth() < full;
      if (reduced
          && (zone.near(a.x, a.y, 2 * extension(full) + EDGE_TOLERANCE)
              || zone.near(b.x, b.y, 2 * extension(full) + EDGE_TOLERANCE))) {
        return zone;
      }
    }
    return null;
  }

  /** Whether {@code item} is a trace that uses the reduced width or clearance of an area. */
  public static boolean isReducedTrace(BasicBoard board, Item item) {
    return board != null
        && board.rules.getAreaTraceRules() != null
        && item instanceof Trace trace
        && zoneOfTrace(board, trace) != null;
  }

  /** Whether {@code item} touches a trace that uses the reduced values of an area. */
  public static boolean touchesReducedTrace(BasicBoard board, Item item) {
    if (board.rules.getAreaTraceRules() == null) {
      return false;
    }
    for (Item contact : item.getNormalContacts()) {
      if (isReducedTrace(board, contact)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether a reduced trace may take the shape {@code changed}: every segment must still touch the
   * zone, and no corner may move farther out of it than the original shape reached.
   */
  public static boolean keepsInside(BasicBoard board, Trace trace, Polyline changed) {
    Zone zone = zoneOfTrace(board, trace);
    if (zone == null || !(trace instanceof PolylineTrace poly)) {
      return true;
    }
    FloatPoint[] before = poly.polyline().cornerApproxArr();
    FloatPoint[] after = changed.cornerApproxArr();
    if (before.length == 0 || after.length == 0) {
      return true;
    }
    if (zone.sameConvexArea(before[0], before[before.length - 1])) {
      boolean inside = true;
      for (FloatPoint p : after) {
        inside &= zone.contains(p.x, p.y);
      }
      if (inside) {
        return true;
      }
    }
    double reach = EDGE_TOLERANCE;
    for (FloatPoint p : before) {
      reach = Math.max(reach, distance(zone, p) + EDGE_TOLERANCE);
    }
    for (int i = 0; i < after.length; i++) {
      if (distance(zone, after[i]) > reach) {
        return false;
      }
      if (i > 0 && !zone.crosses(after[i - 1], after[i], minCrossing(trace.getHalfWidth()))) {
        return false;
      }
    }
    return true;
  }

  /** The least length a reduced segment must run inside its zone. */
  public static double minCrossing(int halfWidth) {
    return Math.max(10, halfWidth / 2.0);
  }

  private static double distance(Zone zone, FloatPoint p) {
    double best = Double.POSITIVE_INFINITY;
    for (Area area : zone.areas) {
      if (area.contains(p.x, p.y)) {
        return 0;
      }
      best = Math.min(best, area.edgeDistance(p.x, p.y));
    }
    return best;
  }
}
