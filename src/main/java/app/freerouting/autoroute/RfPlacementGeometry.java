package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.RoutingJob;
import app.freerouting.geometry.planar.FloatPoint;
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
   * Snaps a predicted angle to the nearest 90-degree step from {@code startDegrees}. A part that
   * starts at 45 degrees therefore stays on 45, 135, 225 or 315. Free model angles such as 2.8 or
   * 18.3 degrees are not kept.
   */
  public static double snapRotationDegrees(double predictedDegrees, double startDegrees) {
    return snapRotationDegrees(predictedDegrees, startDegrees, 90.0);
  }

  /** Snaps a predicted angle to the nearest {@code stepDegrees} from {@code startDegrees}. */
  public static double snapRotationDegrees(
      double predictedDegrees, double startDegrees, double stepDegrees) {
    double step = stepDegrees <= 0.0 ? 90.0 : stepDegrees;
    double start = normalizeDegrees(startDegrees);
    double predicted = normalizeDegrees(predictedDegrees);
    double delta = predicted - start;
    while (delta > 180.0) {
      delta -= 360.0;
    }
    while (delta < -180.0) {
      delta += 360.0;
    }
    double snappedDelta = Math.round(delta / step) * step;
    return normalizeDegrees(start + snappedDelta);
  }

  /** Returns {@code true} when {@code degrees} is a 90-degree step from {@code startDegrees}. */
  public static boolean isNinetyDegreeStep(double degrees, double startDegrees) {
    double snapped = snapRotationDegrees(degrees, startDegrees);
    double delta = Math.abs(normalizeDegrees(degrees) - snapped);
    return Math.min(delta, 360.0 - delta) <= 1.0e-6;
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
   * Returns {@code true} when the moved part is inside the outline and courtyards do not overlap.
   */
  static boolean legal(RoutingJob job, Component moved, Map<String, double[]> courtyardOrigins) {
    BoardOutline outline = job.board.getOutline();
    if (outline == null || moved.getExactLocation() == null) {
      return false;
    }
    double clearance = edgeClearanceBoard(job);
    List<List<double[]>> movedPolys = courtyardPolygons(job, moved, courtyardOrigins);
    if (movedPolys.isEmpty()) {
      return false;
    }
    for (List<double[]> movedPoly : movedPolys) {
      if (!wholePartInside(outline, movedPoly, clearance)) {
        return false;
      }
    }
    if (overlapsHole(job.board, moved)) {
      return false;
    }
    if (!staysInsideAssignedCan(job, moved, courtyardOrigins)) {
      return false;
    }
    for (Component other : job.board.components.getAll()) {
      if (other.id == moved.id || !other.isPlaced()) {
        continue;
      }
      if (!outline.contains(other.getExactLocation())) {
        continue;
      }
      if (allowedCanOverlap(job, moved, other, courtyardOrigins)) {
        continue;
      }
      List<List<double[]>> otherPolys = courtyardPolygons(job, other, courtyardOrigins);
      if (anyOverlap(movedPolys, otherPolys)) {
        return false;
      }
    }
    return true;
  }

  private static boolean staysInsideAssignedCan(
      RoutingJob job, Component moved, Map<String, double[]> courtyardOrigins) {
    if (job.routerSettings == null
        || job.routerSettings.rf == null
        || !Boolean.TRUE.equals(job.routerSettings.rf.layoutPlaceInCans)
        || moved.name == null) {
      return true;
    }
    if (app.freerouting.rules.RfLayoutKind.isRfCan(
        moved.name,
        moved.getPackage() == null ? "" : moved.getPackage().name,
        moved.getPartNumber())) {
      return true;
    }
    List<List<double[]>> movedPolys = courtyardPolygons(job, moved, courtyardOrigins);
    for (Component other : job.board.components.getAll()) {
      if (other.id == moved.id || other.name == null) {
        continue;
      }
      if (!app.freerouting.rules.RfLayoutKind.isRfCan(
          other.name,
          other.getPackage() == null ? "" : other.getPackage().name,
          other.getPartNumber())) {
        continue;
      }
      List<List<double[]>> canPolys = courtyardPolygons(job, other, courtyardOrigins);
      if (!anyOverlap(movedPolys, canPolys)) {
        continue;
      }
      if (!insideCan(job, moved, other, courtyardOrigins)) {
        return false;
      }
    }
    return true;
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

  /** Inner box of a can: {@code {minX, minY, maxX, maxY}} in board units. */
  static double[] canInnerBox(
      RoutingJob job, Component can, Map<String, double[]> courtyardOrigins) {
    return insetBox(courtyardPolygons(job, can, courtyardOrigins), canInsetBoard(job));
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

  private static List<List<double[]>> transformedCourtyards(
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
    KiCadCourtyards.Side side = component.placedOnFront() ? footprint.front() : footprint.back();
    if (side == null || side.outlines() == null || side.outlines().isEmpty()) {
      side = footprint.front();
    }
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

  private static boolean wholePartInside(
      BoardOutline outline, List<double[]> polygon, double clearance) {
    if (polygon.isEmpty()) {
      return false;
    }
    for (double[] point : polygon) {
      if (!insideWithClearance(outline, point[0], point[1], clearance)) {
        return false;
      }
    }
    for (int i = 0; i < polygon.size(); i++) {
      double[] a = polygon.get(i);
      double[] b = polygon.get((i + 1) % polygon.size());
      double mx = (a[0] + b[0]) / 2.0;
      double my = (a[1] + b[1]) / 2.0;
      if (!insideWithClearance(outline, mx, my, clearance)) {
        return false;
      }
    }
    return true;
  }

  private static boolean insideWithClearance(
      BoardOutline outline, double x, double y, double clearance) {
    FloatPoint point = new FloatPoint(x, y);
    if (!outline.contains(point)) {
      return false;
    }
    if (clearance <= 0.0) {
      return true;
    }
    double[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    double inv = 1.0 / Math.sqrt(2.0);
    for (double[] dir : dirs) {
      double sx = dir[0] == 0 || dir[1] == 0 ? dir[0] : dir[0] * inv;
      double sy = dir[0] == 0 || dir[1] == 0 ? dir[1] : dir[1] * inv;
      if (!outline.contains(new FloatPoint(x + sx * clearance, y + sy * clearance))) {
        return false;
      }
    }
    return true;
  }

  private static double edgeClearanceBoard(RoutingJob job) {
    Double um = job.routerSettings == null ? null : job.routerSettings.copperToEdgeClearanceUm;
    if (um == null || um <= 0.0) {
      return 0.0;
    }
    return PhysicalLengthUnits.mmToBoard(um / 1000.0, job.board.communication);
  }

  private static boolean overlapsHole(RoutingBoard board, Component component) {
    FloatPoint origin = component.getExactLocation();
    if (origin == null) {
      return false;
    }
    IntBox boardBox = board.getBoundingBox();
    for (Item item : board.getItems()) {
      if (!(item instanceof app.freerouting.board.model.items.ObstacleArea hole)
          || item.getComponentId() >= 0) {
        continue;
      }
      if (item.getFixedState() != app.freerouting.board.model.structure.FixedState.SYSTEM_FIXED) {
        continue;
      }
      IntBox holeBox = hole.boundingBox();
      if (holeBox.width() > boardBox.width() / 2 || holeBox.height() > boardBox.height() / 2) {
        continue;
      }
      if (hole.getArea() != null && hole.getArea().contains(origin.round())) {
        return true;
      }
    }
    return false;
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
