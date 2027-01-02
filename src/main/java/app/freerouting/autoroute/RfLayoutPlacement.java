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
import app.freerouting.geometry.planar.IntVector;
import app.freerouting.rules.RfLayoutKind;
import app.freerouting.rules.RfLayoutModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Places unlocked components with the trained layout model, then by schematic page and connection.
 * Locked components stay where they are. Rotations snap to absolute multiples of the rotation step.
 * The predicted pose is legalized against the Edge.Cuts outline, milled holes, and other parts. The
 * v22 layout model is kept as a starting point only when its result is better.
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
    RfPlacementModel model = RfPlacementModel.build(job);
    if (model == null) {
      job.logWarning("Layout placement stopped: Edge.Cuts has no usable bounding box.");
      return;
    }
    boolean seeded = modelReady && placeWithModel(job, model);
    RfPagePlacement.announce(job);
    boolean pages = Boolean.TRUE.equals(job.routerSettings.rf.layoutPageTogether);
    boolean cans = Boolean.TRUE.equals(job.routerSettings.rf.layoutPlaceInCans);
    boolean follow = !Boolean.FALSE.equals(job.routerSettings.rf.layoutCircuitFollow);
    if (!follow) {
      job.logInfo("Circuit-following placement is off. The layout-model poses were kept.");
    }
    if (!pages && !cans && !follow) {
      if (seeded) {
        model.apply();
      }
      return;
    }
    RfCircuitPlacement.addTerms(model);
    model.room.finish();
    List<RfPlacementModel.Group> groups = pages ? RfPagePlacement.groups(model) : List.of();
    if (seeded) {
      compareWithModel(job, model, groups, cans, follow);
    } else {
      RfCircuitPlacement.reportUnplaced(job, placeByRules(model, groups, cans, follow, true));
    }
    RfCircuitPlacement.reportChains(model);
    if (cans) {
      job.layoutAllowedCanOverlap = RfPagePlacement.usedCans(model);
    }
    model.apply();
  }

  /** Runs rule-based placement with and without the model start and keeps the better result. */
  private static void compareWithModel(
      RoutingJob job,
      RfPlacementModel model,
      List<RfPlacementModel.Group> groups,
      boolean cans,
      boolean follow) {
    RfPlacementModel.State start = model.save();
    double[][] seeds = new double[model.parts.size()][];
    for (RfPlacementModel.Part part : model.parts) {
      seeds[part.index] = new double[] {part.seedX, part.seedY};
      part.seedX = Double.NaN;
    }
    List<RfPlacementModel.Part> plainFailed = placeByRules(model, groups, cans, follow, false);
    double plainCost = model.totalCost();
    RfPlacementModel.State plain = model.save();
    model.restore(start);
    for (RfPlacementModel.Part part : model.parts) {
      part.seedX = seeds[part.index][0];
    }
    List<RfPlacementModel.Part> seededFailed = placeByRules(model, groups, cans, follow, true);
    double seededCost = model.totalCost();
    boolean keep =
        seededFailed.size() < plainFailed.size()
            || (seededFailed.size() == plainFailed.size() && seededCost < plainCost - 1.0e-6);
    String costs =
        String.format(
            Locale.ROOT, " (cost %.1f from the model, %.1f without it).", seededCost, plainCost);
    if (keep) {
      job.logInfo("The v22 layout poses were kept as the starting point" + costs);
      RfCircuitPlacement.reportUnplaced(job, seededFailed);
    } else {
      model.restore(plain);
      job.logInfo("The v22 layout poses were not used because they were not better" + costs);
      RfCircuitPlacement.reportUnplaced(job, plainFailed);
    }
  }

  private static List<RfPlacementModel.Part> placeByRules(
      RfPlacementModel model,
      List<RfPlacementModel.Group> groups,
      boolean cans,
      boolean follow,
      boolean log) {
    for (RfPlacementModel.Part part : model.parts) {
      if (part.movable) {
        model.setPose(part, part.startX, part.startY, model.rotationIndex(part.startRot));
        part.active = false;
        part.placed = false;
        part.host = null;
        part.squeezed = false;
      }
    }
    RfPagePlacement.assignCentres(model, groups);
    if (cans) {
      List<RfPagePlacement.CanPlan> plans =
          RfPagePlacement.placeCans(model, RfPagePlacement.planCans(model, log), log);
      for (RfPagePlacement.CanPlan plan : plans) {
        RfPagePlacement.fillCan(model, plan, log);
      }
    }
    List<RfPlacementModel.Part> todo = new ArrayList<>();
    for (RfPlacementModel.Part part : model.parts) {
      if (part.movable && !part.can && !part.placed) {
        todo.add(part);
      }
    }
    List<RfPlacementModel.Part> failed =
        RfCircuitPlacement.parkFailed(model, RfCircuitPlacement.construct(model, todo, null));
    if (follow) {
      RfCircuitPlacement.improve(model);
    }
    return failed;
  }

  private static boolean placeWithModel(RoutingJob job, RfPlacementModel placement) {
    RfLayoutModel model;
    try {
      model = job.loadLayoutModel();
    } catch (RuntimeException e) {
      job.logWarning("Layout placement stopped: " + e.getMessage());
      return false;
    }
    if (model == null) {
      job.logWarning("Layout placement stopped: the layout model could not be loaded.");
      return false;
    }
    logGroundPlanes(job);
    List<Component> parts = orderedComponents(job.board);
    double[] bbox = outlineBboxMm(job.board);
    if (bbox == null) {
      job.logWarning("Layout placement stopped: Edge.Cuts has no usable bounding box.");
      return false;
    }
    int moved = 0;
    int skippedLocked = 0;
    int skippedCans = 0;
    int failed = 0;
    List<Integer> order = placementOrder(job, parts);
    for (int index : order) {
      if (stopped(job)) {
        job.logInfo("Layout placement stopped between components.");
        break;
      }
      Component component = parts.get(index);
      if (RfPagePlacement.isCan(component)) {
        skippedCans++;
        continue;
      }
      if (!mayMove(job, component)) {
        if (isLocked(job, component)) {
          skippedLocked++;
        }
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
      RfPlacementModel.Part part = placement.partOf(component);
      if (part != null && applyLegalPose(placement, part, pose)) {
        moved++;
        job.logInfo(
            "Layout placement moved "
                + component.name
                + " to "
                + part.posX
                + ", "
                + -part.posY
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
    return moved > 0;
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
      RfPlacementModel placement, RfPlacementModel.Part part, RfLayoutModel.Pose pose) {
    int[] choices = placement.choicesFrom(placement.rotationIndex(pose.rotationDegrees()));
    double[] local = part.boxes[choices[0]];
    double x = pose.xmm() + (local[0] + local[2]) / 2.0;
    double y = -pose.ymm() + (local[1] + local[3]) / 2.0;
    if (!placement.placeNearest(part, x, y, choices)) {
      placement.park(part);
      return false;
    }
    part.active = true;
    part.placed = true;
    part.seedX = part.centreX();
    part.seedY = part.centreY();
    part.seedRot = part.rot;
    return true;
  }

  /**
   * Moves one component on the board. The caller refreshes the outline edge cache once after the
   * last move, because that refresh is expensive while parts are still outside the outline.
   */
  static void moveWithoutOutlineUpdate(
      RoutingBoard board, Component component, double x, double y, double turn) {
    FloatPoint now = component.getExactLocation();
    IntPoint pole = now.round();
    double delta = turn % 360.0;
    if (delta > 180.0) {
      delta -= 360.0;
    } else if (delta < -180.0) {
      delta += 360.0;
    }
    var items = board.getComponentItems(component.id);
    for (Item item : items) {
      board.itemList.saveForUndo(item);
      board.searchTreeManager.remove(item);
    }
    if (Math.abs(delta) > 1.0e-9) {
      board.components.rotate(component.id, delta, pole);
      FloatPoint poleFloat = pole.toFloat();
      for (Item item : items) {
        item.rotateApprox(delta, poleFloat);
      }
    }
    FloatPoint after = component.getExactLocation();
    int dx = (int) Math.round(x - after.x);
    int dy = (int) Math.round(y - after.y);
    if (dx != 0 || dy != 0) {
      IntVector vector = new IntVector(dx, dy);
      board.components.move(component.id, vector);
      for (Item item : items) {
        item.translateBy(vector);
      }
    }
    for (Item item : items) {
      board.searchTreeManager.insert(item);
      if (board.communication.observers != null) {
        board.communication.observers.notifyChanged(item);
      }
    }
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
    parts.sort(
        java.util.Comparator.comparing((Component c) -> c.name == null ? "" : c.name)
            .thenComparingDouble(c -> c.getExactLocation() == null ? 0.0 : c.getExactLocation().x)
            .thenComparingDouble(c -> c.getExactLocation() == null ? 0.0 : c.getExactLocation().y));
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
}
