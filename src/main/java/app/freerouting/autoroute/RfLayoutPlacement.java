package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.RoutingJob;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.IntVector;
import app.freerouting.rules.RfLayoutKind;
import app.freerouting.rules.RfLayoutModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Places unlocked components with the trained layout model, then by schematic page and connection.
 * Locked components stay where they are. Predicted rotations snap to 90-degree steps from the
 * starting orientation. The predicted pose is legalized against the Edge.Cuts outline, milled
 * holes, and other parts. The v22 layout model is kept only when its result is better.
 */
public final class RfLayoutPlacement {

  private RfLayoutPlacement() {}

  /** Runs layout placement when the setting and model are both present. */
  public static void run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || job.routerSettings.rf == null
        || !Boolean.TRUE.equals(job.routerSettings.rf.layoutSuggestion)
        || !job.routerSettings.rf.featuresEnabled()) {
      return;
    }
    job.layoutCourtyardOrigins = RfPlacementGeometry.snapshotPoses(job.board);
    if (job.kicadCourtyards == null) {
      job.logWarning(
          "Courtyard data is missing. Layout placement used pad bounding boxes. Send the KiCad"
              + " board so courtyards can be checked.");
    }
    boolean modelReady = true;
    if (job.routerSettings.rf.layoutModel == null || job.routerSettings.rf.layoutModel.isBlank()) {
      job.logWarning(
          "Layout suggestion was requested, but no layout model is loaded. The model step was"
              + " skipped. A layout suggestion is placement only and is never used for traces or"
              + " copper.");
      modelReady = false;
    }
    if (job.kicadFootprintLocks == null && !unknownLocksMayMove(job)) {
      job.logWarning(
          "Layout placement moved nothing: the footprint lock state is unknown. Name the components"
              + " that may move with router.rf.placement_allow, or set"
              + " router.rf.placement_allow_all=true.");
      return;
    }
    java.util.Map<Integer, double[]> modelPoses = null;
    double modelCost = Double.POSITIVE_INFINITY;
    if (modelReady) {
      placeWithModel(job);
      modelPoses = capturePoses(job);
      modelCost = RfCircuitPlacement.connectionCost(job);
    }
    RfPagePlacement.run(job);
    RfCircuitPlacement.run(job);
    RfPagePlacement.enforceCans(job);
    if (modelReady && modelPoses != null) {
      double afterCost = RfCircuitPlacement.connectionCost(job);
      if (afterCost > modelCost + 1.0e-6) {
        restorePoses(job, modelPoses);
        RfCircuitPlacement.run(job);
        RfPagePlacement.enforceCans(job);
        job.logInfo(
            "The v22 layout poses were kept because the page placement result was not better.");
      }
    }
    restoreLockedToOrigins(job);
  }

  /**
   * Puts every locked component back on the pose captured before placement. Circuit-following and
   * the layout model skip locked parts, but a later write-back must still see the original pose.
   */
  static void restoreLockedToOrigins(RoutingJob job) {
    if (job == null || job.board == null || job.layoutCourtyardOrigins == null) {
      return;
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    for (Component component : job.board.components.getAll()) {
      if (component == null || component.getExactLocation() == null || mayMove(job, component)) {
        continue;
      }
      double[] origin = job.layoutCourtyardOrigins.get(component.name);
      if (origin == null || origin.length < 3) {
        continue;
      }
      FloatPoint now = component.getExactLocation();
      if (Math.abs(now.x - origin[0]) <= 1.0e-6
          && Math.abs(now.y - origin[1]) <= 1.0e-6
          && Math.abs(component.getRotationInDegree() - origin[2]) <= 1.0e-9) {
        continue;
      }
      applyPose(job.board, component, origin[0] / scale, -origin[1] / scale, origin[2]);
      job.logInfo("Locked " + component.name + " restored to its original pose.");
    }
  }

  private static java.util.Map<Integer, double[]> capturePoses(RoutingJob job) {
    java.util.Map<Integer, double[]> poses = new java.util.TreeMap<>();
    for (Component component : job.board.components.getAll()) {
      if (component != null && component.getExactLocation() != null) {
        poses.put(
            component.id,
            new double[] {
              component.getExactLocation().x,
              component.getExactLocation().y,
              component.getRotationInDegree()
            });
      }
    }
    return poses;
  }

  private static void restorePoses(RoutingJob job, java.util.Map<Integer, double[]> poses) {
    double scale = job.board.communication.getResolution(Unit.MM);
    for (java.util.Map.Entry<Integer, double[]> entry : poses.entrySet()) {
      Component component = job.board.components.get(entry.getKey());
      if (component == null || !mayMove(job, component)) {
        continue;
      }
      double[] pose = entry.getValue();
      applyPose(job.board, component, pose[0] / scale, -pose[1] / scale, pose[2]);
    }
  }

  private static void placeWithModel(RoutingJob job) {
    RfLayoutModel model;
    try {
      model = job.loadLayoutModel();
    } catch (RuntimeException e) {
      job.logWarning("Layout placement stopped: " + e.getMessage());
      return;
    }
    if (model == null) {
      job.logWarning("Layout placement stopped: the layout model could not be loaded.");
      return;
    }
    logGroundPlanes(job);
    List<Component> parts = orderedComponents(job.board);
    double[] bbox = outlineBboxMm(job.board);
    if (bbox == null) {
      job.logWarning("Layout placement stopped: Edge.Cuts has no usable bounding box.");
      return;
    }
    int moved = 0;
    int skippedLocked = 0;
    int skippedCans = 0;
    int failed = 0;
    List<Integer> order = placementOrder(job, parts);
    for (int index : order) {
      if (stopped(job)) {
        job.logInfo("Layout placement stopped between components.");
        return;
      }
      Component component = parts.get(index);
      if (!mayMove(job, component)) {
        if (isLocked(job, component)) {
          skippedLocked++;
        }
        continue;
      }
      if (Boolean.TRUE.equals(job.routerSettings.rf.omitRfCans)
          && RfLayoutKind.isRfCan(
              component.name, packageName(component), component.getPartNumber())) {
        skippedCans++;
        continue;
      }
      boolean bottom = !component.placedOnFront();
      String kind =
          RfLayoutKind.of(component.name, packageName(component), component.getPartNumber());
      double[] features =
          RfLayoutModel.features(
              kind,
              true,
              bottom,
              index,
              parts.size(),
              bbox[2] - bbox[0],
              bbox[3] - bbox[1],
              job.routerSettings.rf.layoutBand);
      RfLayoutModel.Pose pose = model.predict(features, bbox[0], bbox[1], bbox[2], bbox[3]);
      if (applyLegalPose(job, component, pose, bbox)) {
        moved++;
        double scale = job.board.communication.getResolution(Unit.MM);
        job.logInfo(
            "Layout placement moved "
                + component.name
                + " to "
                + (component.getExactLocation().x / scale)
                + ", "
                + (-component.getExactLocation().y / scale)
                + " mm.");
      } else {
        failed++;
        job.logWarning(
            "Layout placement left "
                + component.name
                + " unmoved: no legal pose inside Edge.Cuts was found.");
      }
    }
    job.logInfo(
        "Layout placement moved "
            + moved
            + " unlocked component(s). Locked left in place: "
            + skippedLocked
            + ". RF cans omitted: "
            + skippedCans
            + ". Unplaced: "
            + failed
            + ".");
  }

  private static List<Integer> placementOrder(RoutingJob job, List<Component> parts) {
    List<Integer> order = new ArrayList<>();
    for (int i = 0; i < parts.size(); i++) {
      order.add(i);
    }
    order.sort(
        (a, b) -> {
          double areaA = boxArea(job.board, parts.get(a));
          double areaB = boxArea(job.board, parts.get(b));
          int cmp = Double.compare(areaB, areaA);
          return cmp != 0 ? cmp : Integer.compare(a, b);
        });
    return order;
  }

  private static double boxArea(RoutingBoard board, Component component) {
    IntBox box = componentBox(board, component);
    return (double) (box.ur.x - box.ll.x) * (box.ur.y - box.ll.y);
  }

  private static boolean applyLegalPose(
      RoutingJob job, Component component, RfLayoutModel.Pose pose, double[] bbox) {
    PoseSnapshot original = PoseSnapshot.capture(job.board, component);
    double snapped =
        RfPlacementGeometry.snapRotationDegrees(pose.rotationDegrees(), original.rotation);
    double[] rotations = {
      snapped,
      original.rotation,
      original.rotation + 90.0,
      original.rotation + 180.0,
      original.rotation + 270.0
    };
    if (tryPose(job, component, pose.xmm(), pose.ymm(), snapped)) {
      return true;
    }
    for (double rotation : rotations) {
      original.restore(job.board, component);
      if (tryPose(job, component, pose.xmm(), pose.ymm(), rotation)) {
        return true;
      }
    }
    double grid = 1.0;
    List<double[]> candidates = new ArrayList<>();
    for (double x = bbox[0] + grid; x <= bbox[2] - grid; x += grid) {
      for (double y = bbox[1] + grid; y <= bbox[3] - grid; y += grid) {
        candidates.add(new double[] {x, y, Math.hypot(x - pose.xmm(), y - pose.ymm())});
      }
    }
    candidates.sort((a, b) -> Double.compare(a[2], b[2]));
    for (double[] candidate : candidates) {
      for (double rotation : rotations) {
        original.restore(job.board, component);
        if (tryPose(job, component, candidate[0], candidate[1], rotation)) {
          return true;
        }
      }
    }
    original.restore(job.board, component);
    return false;
  }

  private static boolean tryPose(
      RoutingJob job, Component component, double xmm, double ymm, double rotationDegrees) {
    applyPose(job.board, component, xmm, ymm, rotationDegrees);
    return legal(job, component);
  }

  static void applyPose(
      RoutingBoard board, Component component, double xmm, double ymm, double rotationDegrees) {
    FloatPoint now = component.getExactLocation();
    if (now == null) {
      return;
    }
    IntPoint pole = now.round();
    double delta = rotationDegrees - component.getRotationInDegree();
    while (delta > 180.0) {
      delta -= 360.0;
    }
    while (delta < -180.0) {
      delta += 360.0;
    }
    if (Math.abs(delta) > 1.0e-9) {
      board.components.rotate(component.id, delta, pole);
      FloatPoint poleFloat = pole.toFloat();
      for (Item item : board.getComponentItems(component.id)) {
        board.searchTreeManager.remove(item);
        item.rotateApprox(delta, poleFloat);
        board.searchTreeManager.insert(item);
      }
    }
    double scale = board.communication.getResolution(Unit.MM);
    FloatPoint target = new FloatPoint(xmm * scale, -ymm * scale);
    FloatPoint after = component.getExactLocation();
    int dx = (int) Math.round(target.x - after.x);
    int dy = (int) Math.round(target.y - after.y);
    if (dx != 0 || dy != 0) {
      IntVector vector = new IntVector(dx, dy);
      board.components.move(component.id, vector);
      for (Item item : board.getComponentItems(component.id)) {
        item.moveBy(vector);
      }
    }
  }

  private static boolean legal(RoutingJob job, Component moved) {
    return RfPlacementGeometry.legal(job, moved, job.layoutCourtyardOrigins);
  }

  private static boolean overlapsHole(RoutingBoard board, Component component) {
    FloatPoint origin = component.getExactLocation();
    if (origin == null) {
      return false;
    }
    IntBox boardBox = board.getBoundingBox();
    for (Item item : board.getItems()) {
      if (!(item instanceof ObstacleArea hole) || item.getComponentId() >= 0) {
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

  private static IntBox componentBox(RoutingBoard board, Component component) {
    IntBox box = IntBox.EMPTY;
    for (Item item : board.getComponentItems(component.id)) {
      box = box.union(item.boundingBox());
    }
    if ((box.ll.x > box.ur.x || box.ll.y > box.ur.y) && component.getExactLocation() != null) {
      IntPoint point = component.getExactLocation().round();
      box = new IntBox(point.x, point.y, point.x, point.y);
    }
    return box;
  }

  private static List<Component> orderedComponents(RoutingBoard board) {
    List<Component> parts = new ArrayList<>();
    for (int i = 1; i <= board.components.count(); i++) {
      Component component = board.components.get(i);
      if (component != null && component.isPlaced()) {
        parts.add(component);
      }
    }
    return parts;
  }

  private static double[] outlineBboxMm(RoutingBoard board) {
    BoardOutline outline = board.getOutline();
    if (outline == null) {
      return null;
    }
    IntBox box = board.getBoundingBox();
    if (outline.boundingBox() != null && !outline.boundingBox().equals(IntBox.EMPTY)) {
      box = outline.boundingBox();
    }
    double scale = board.communication.getResolution(Unit.MM);
    double x0 = box.ll.x / scale;
    double x1 = box.ur.x / scale;
    double y0 = -box.ur.y / scale;
    double y1 = -box.ll.y / scale;
    if (x1 - x0 < 1.0e-6 || y1 - y0 < 1.0e-6) {
      return null;
    }
    return new double[] {x0, y0, x1, y1};
  }

  private static void logGroundPlanes(RoutingJob job) {
    List<String> planes = new ArrayList<>();
    for (int i = 0; i < job.board.getLayerCount(); i++) {
      if (!job.board.layerStructure.layers[i].isSignal) {
        planes.add(job.board.layerStructure.layers[i].name);
      }
    }
    if (!planes.isEmpty()) {
      job.logInfo("Ground plane layers: " + String.join(", ", planes) + ".");
    }
  }

  static boolean mayMove(RoutingJob job, Component component) {
    if (component.positionFixed) {
      return false;
    }
    if (excluded(job).contains(component.name)) {
      return false;
    }
    if (RfLayoutKind.isRfCan(component.name, packageName(component), component.getPartNumber())
        && (!Boolean.TRUE.equals(job.routerSettings.rf.layoutPlaceInCans)
            || Boolean.TRUE.equals(job.routerSettings.rf.omitRfCans))) {
      return false;
    }
    if (job.kicadFootprintLocks != null) {
      Boolean locked = job.kicadFootprintLocks.locked(component.name);
      return locked != null && !locked;
    }
    if (Boolean.TRUE.equals(job.routerSettings.rf.placementAllowAll)) {
      return true;
    }
    return allowedWhenUnknown(job).contains(component.name);
  }

  private static boolean isLocked(RoutingJob job, Component component) {
    if (component.positionFixed) {
      return true;
    }
    if (job.kicadFootprintLocks != null) {
      return Boolean.TRUE.equals(job.kicadFootprintLocks.locked(component.name));
    }
    return false;
  }

  static boolean unknownLocksMayMove(RoutingJob job) {
    if (Boolean.TRUE.equals(job.routerSettings.rf.placementAllowAll)) {
      return true;
    }
    return !allowedWhenUnknown(job).isEmpty();
  }

  private static Set<String> allowedWhenUnknown(RoutingJob job) {
    Set<String> names = new TreeSet<>();
    if (job.routerSettings.rf.placementAllow != null) {
      for (String name : job.routerSettings.rf.placementAllow) {
        if (name != null) {
          names.add(name);
        }
      }
    }
    return names;
  }

  private static Set<String> excluded(RoutingJob job) {
    Set<String> names = new TreeSet<>();
    if (job.routerSettings.rf.placementExclude != null) {
      for (String name : job.routerSettings.rf.placementExclude) {
        if (name != null) {
          names.add(name);
        }
      }
    }
    return names;
  }

  private static String packageName(Component component) {
    return component.getPackage() == null ? "" : component.getPackage().name;
  }

  private static boolean stopped(RoutingJob job) {
    return job.thread != null && job.thread.isStopRequested();
  }

  private record PoseSnapshot(double x, double y, double rotation) {
    static PoseSnapshot capture(RoutingBoard board, Component component) {
      FloatPoint location = component.getExactLocation();
      return new PoseSnapshot(location.x, location.y, component.getRotationInDegree());
    }

    void restore(RoutingBoard board, Component component) {
      double scale = board.communication.getResolution(Unit.MM);
      applyPose(board, component, x / scale, -y / scale, rotation);
    }
  }
}
