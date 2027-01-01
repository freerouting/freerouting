package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.RoutingJob;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.io.kicad.KiCadCourtyards;
import app.freerouting.rules.PhysicalLengthUnits;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Courtyard and outline checks used by layout placement. Courtyard outlines are stored at the pose
 * they had when the KiCad board was read, then transformed with the current component pose.
 */
public final class RfPlacementGeometry {

  private RfPlacementGeometry() {}

  /**
   * Snaps an angle to the nearest multiple of 90 degrees. A part that starts at 45 degrees
   * therefore ends on 0, 90, 180 or 270. Free model angles such as 2.8 or 18.3 degrees are not
   * kept.
   */
  public static double snapRotationDegrees(double degrees) {
    return snapRotationDegrees(degrees, 90.0);
  }

  /** Snaps an angle to the nearest absolute multiple of {@code stepDegrees}. */
  public static double snapRotationDegrees(double degrees, double stepDegrees) {
    double step = stepDegrees <= 0.0 ? 90.0 : stepDegrees;
    double snapped = Math.round(normalizeDegrees(degrees) / step) * step;
    return snapped >= 360.0 - 1.0e-9 ? 0.0 : snapped;
  }

  /** Returns {@code true} when {@code degrees} is a multiple of 90. */
  public static boolean isNinetyDegreeStep(double degrees) {
    double delta = Math.abs(normalizeDegrees(degrees) - snapRotationDegrees(degrees));
    return Math.min(delta, 360.0 - delta) <= 1.0e-6;
  }

  /** Every allowed absolute angle for {@code stepDegrees}. */
  static double[] allowedRotations(double stepDegrees) {
    double step = stepDegrees <= 0.0 ? 90.0 : stepDegrees;
    int count = Math.max(1, (int) Math.ceil(360.0 / step - 1.0e-9));
    double[] result = new double[count];
    for (int i = 0; i < count; i++) {
      result[i] = i * step;
    }
    return result;
  }

  static double normalizeDegrees(double degrees) {
    double normalized = degrees % 360.0;
    if (normalized < 0.0) {
      normalized += 360.0;
    }
    return normalized;
  }

  /** Snapshot of component poses at the moment courtyards were captured. */
  public static Map<String, double[]> snapshotPoses(RoutingBoard board) {
    Map<String, double[]> poses = new HashMap<>();
    if (board == null) {
      return poses;
    }
    for (Component component : board.components.getAll()) {
      if (component == null || component.getExactLocation() == null || component.name == null) {
        continue;
      }
      poses.put(
          component.name,
          new double[] {
            component.getExactLocation().x,
            component.getExactLocation().y,
            component.getRotationInDegree()
          });
    }
    return poses;
  }

  /**
   * Returns {@code true} when every courtyard corner of {@code part} lies inside the can. A missing
   * can courtyard uses the can pad bounding box.
   */
  public static boolean insideCan(
      RoutingJob job, Component part, Component can, Map<String, double[]> courtyardOrigins) {
    List<List<double[]>> partPolys = courtyardPolygons(job, part, courtyardOrigins);
    List<List<double[]>> canPolys = courtyardPolygons(job, can, courtyardOrigins);
    if (partPolys.isEmpty() || canPolys.isEmpty()) {
      return false;
    }
    double[] inner = insetBox(canPolys, canInsetBoard(job));
    for (List<double[]> poly : partPolys) {
      for (double[] point : poly) {
        if (point[0] < inner[0]
            || point[0] > inner[2]
            || point[1] < inner[1]
            || point[1] > inner[3]) {
          return false;
        }
      }
    }
    return true;
  }

  private static double canInsetBoard(RoutingJob job) {
    return PhysicalLengthUnits.mmToBoard(0.4, job.board.communication);
  }

  private static double[] insetBox(List<List<double[]>> polygons, double inset) {
    double minX = Double.POSITIVE_INFINITY;
    double minY = Double.POSITIVE_INFINITY;
    double maxX = Double.NEGATIVE_INFINITY;
    double maxY = Double.NEGATIVE_INFINITY;
    for (List<double[]> poly : polygons) {
      for (double[] point : poly) {
        minX = Math.min(minX, point[0]);
        minY = Math.min(minY, point[1]);
        maxX = Math.max(maxX, point[0]);
        maxY = Math.max(maxY, point[1]);
      }
    }
    return new double[] {minX + inset, minY + inset, maxX - inset, maxY - inset};
  }

  private static boolean allowedCanOverlap(
      RoutingJob job, Component a, Component b, Map<String, double[]> courtyardOrigins) {
    if (job.layoutAllowedCanOverlap == null) {
      return false;
    }
    if (a.name != null
        && job.layoutAllowedCanOverlap.contains(a.name)
        && insideCan(job, b, a, courtyardOrigins)) {
      return true;
    }
    return b.name != null
        && job.layoutAllowedCanOverlap.contains(b.name)
        && insideCan(job, a, b, courtyardOrigins);
  }

  /** Counts courtyard or bounding-box overlaps among placed parts. */
  public static int overlapCount(RoutingJob job, Map<String, double[]> courtyardOrigins) {
    List<Component> parts = new ArrayList<>();
    for (Component component : job.board.components.getAll()) {
      if (component != null && component.isPlaced()) {
        parts.add(component);
      }
    }
    int count = 0;
    for (int i = 0; i < parts.size(); i++) {
      List<List<double[]>> a = courtyardPolygons(job, parts.get(i), courtyardOrigins);
      for (int j = i + 1; j < parts.size(); j++) {
        List<List<double[]>> b = courtyardPolygons(job, parts.get(j), courtyardOrigins);
        if (allowedCanOverlap(job, parts.get(i), parts.get(j), courtyardOrigins)) {
          continue;
        }
        if (anyOverlap(a, b)) {
          count++;
        }
      }
    }
    return count;
  }

  static List<List<double[]>> courtyardPolygons(
      RoutingJob job, Component component, Map<String, double[]> courtyardOrigins) {
    List<List<double[]>> fromKiCad = transformedCourtyards(job, component, courtyardOrigins);
    if (!fromKiCad.isEmpty()) {
      return fromKiCad;
    }
    List<double[]> fallback = boundingPolygon(job.board, component);
    return fallback.size() < 3 ? List.of() : List.of(fallback);
  }

  private static boolean anyOverlap(List<List<double[]>> a, List<List<double[]>> b) {
    for (List<double[]> left : a) {
      for (List<double[]> right : b) {
        if (polygonsOverlap(left, right)) {
          return true;
        }
      }
    }
    return false;
  }

  static List<List<double[]>> transformedCourtyards(
      RoutingJob job, Component component, Map<String, double[]> courtyardOrigins) {
    if (job.kicadCourtyards == null || component.name == null) {
      return List.of();
    }
    KiCadCourtyards.Footprint footprint = null;
    for (KiCadCourtyards.Footprint candidate : job.kicadCourtyards.footprints()) {
      if (component.name.equals(candidate.reference())) {
        footprint = candidate;
        break;
      }
    }
    if (footprint == null) {
      return List.of();
    }
    // The front side of a courtyard record is always the side the footprint is mounted on.
    KiCadCourtyards.Side side = footprint.front();
    if (side == null || side.outlines() == null || side.outlines().isEmpty()) {
      return List.of();
    }
    double[] origin = courtyardOrigins == null ? null : courtyardOrigins.get(component.name);
    if (origin == null || origin.length < 3 || component.getExactLocation() == null) {
      return List.of();
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    double nowX = component.getExactLocation().x;
    double nowY = component.getExactLocation().y;
    double delta = Math.toRadians(component.getRotationInDegree() - origin[2]);
    double cos = StrictMath.cos(delta);
    double sin = StrictMath.sin(delta);
    List<List<double[]>> polygons = new ArrayList<>();
    for (KiCadCourtyards.Outline outline : side.outlines()) {
      if (outline.xUm() == null || outline.yUm() == null) {
        continue;
      }
      int n = Math.min(outline.xUm().length, outline.yUm().length);
      if (n < 3) {
        continue;
      }
      List<double[]> points = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        double boardX = (outline.xUm()[i] / 1000.0) * scale;
        double boardY = -(outline.yUm()[i] / 1000.0) * scale;
        double dx = boardX - origin[0];
        double dy = boardY - origin[1];
        points.add(new double[] {nowX + dx * cos - dy * sin, nowY + dx * sin + dy * cos});
      }
      polygons.add(points);
    }
    return polygons;
  }

  private static List<double[]> boundingPolygon(RoutingBoard board, Component component) {
    IntBox box = IntBox.EMPTY;
    for (Item item : board.getComponentItems(component.id)) {
      box = box.union(item.boundingBox());
    }
    if ((box.ll.x > box.ur.x || box.ll.y > box.ur.y) && component.getExactLocation() != null) {
      IntPoint point = component.getExactLocation().round();
      box = new IntBox(point.x, point.y, point.x, point.y);
    }
    List<double[]> points = new ArrayList<>();
    points.add(new double[] {box.ll.x, box.ll.y});
    points.add(new double[] {box.ur.x, box.ll.y});
    points.add(new double[] {box.ur.x, box.ur.y});
    points.add(new double[] {box.ll.x, box.ur.y});
    return points;
  }

  static double edgeClearanceMm(RoutingJob job) {
    Double um = job.routerSettings == null ? null : job.routerSettings.copperToEdgeClearanceUm;
    return um == null || um <= 0.0 ? 0.0 : um / 1000.0;
  }

  static boolean polygonsOverlap(List<double[]> a, List<double[]> b) {
    if (a.size() < 3 || b.size() < 3) {
      return false;
    }
    if (!boxesOverlap(a, b)) {
      return false;
    }
    // Axis-aligned courtyards can overlap in a rectangle whose edges only meet at endpoints.
    // A separating-axis test catches that case, including a part contained in another.
    return !hasSeparatingAxis(a, b) && !hasSeparatingAxis(b, a);
  }

  private static boolean hasSeparatingAxis(List<double[]> polygon, List<double[]> other) {
    for (int i = 0; i < polygon.size(); i++) {
      double[] p1 = polygon.get(i);
      double[] p2 = polygon.get((i + 1) % polygon.size());
      double nx = p1[1] - p2[1];
      double ny = p2[0] - p1[0];
      double length = Math.hypot(nx, ny);
      if (length <= 1.0e-12) {
        continue;
      }
      nx /= length;
      ny /= length;
      double[] a = projection(polygon, nx, ny);
      double[] b = projection(other, nx, ny);
      if (a[1] < b[0] - 1.0e-6 || b[1] < a[0] - 1.0e-6) {
        return true;
      }
    }
    return false;
  }

  private static double[] projection(List<double[]> polygon, double nx, double ny) {
    double min = Double.POSITIVE_INFINITY;
    double max = Double.NEGATIVE_INFINITY;
    for (double[] point : polygon) {
      double value = point[0] * nx + point[1] * ny;
      min = Math.min(min, value);
      max = Math.max(max, value);
    }
    return new double[] {min, max};
  }

  private static boolean boxesOverlap(List<double[]> a, List<double[]> b) {
    double[] ab = bounds(a);
    double[] bb = bounds(b);
    return ab[0] <= bb[2] && ab[2] >= bb[0] && ab[1] <= bb[3] && ab[3] >= bb[1];
  }

  private static double[] bounds(List<double[]> polygon) {
    double minX = Double.POSITIVE_INFINITY;
    double minY = Double.POSITIVE_INFINITY;
    double maxX = Double.NEGATIVE_INFINITY;
    double maxY = Double.NEGATIVE_INFINITY;
    for (double[] point : polygon) {
      minX = Math.min(minX, point[0]);
      minY = Math.min(minY, point[1]);
      maxX = Math.max(maxX, point[0]);
      maxY = Math.max(maxY, point[1]);
    }
    return new double[] {minX, minY, maxX, maxY};
  }
}
