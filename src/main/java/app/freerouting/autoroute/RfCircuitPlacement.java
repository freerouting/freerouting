package app.freerouting.autoroute;

import app.freerouting.autoroute.decoupling.CapacitorCandidate;
import app.freerouting.autoroute.decoupling.DecouplingIdentifier;
import app.freerouting.autoroute.decoupling.IdentificationResult;
import app.freerouting.autoroute.decoupling.OwnerCandidate;
import app.freerouting.autoroute.decoupling.Verdict;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.RoutingJob;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.rules.Net;
import app.freerouting.rules.RfLayoutKind;
import app.freerouting.rules.RfSurrogateScorer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/**
 * Circuit-following placement that starts from the layout-model or page poses. Locked parts stay
 * fixed and act as landmarks. Moves, swaps and rotation-step turns shorten the shortest-tree
 * connection length, keep RF chains in order, pull unlocked parts toward locked pins on the same
 * net, and put decoupling capacitors next to the supply pin they serve. Courtyard overlap is
 * forbidden. A part that cannot be placed legally stays where it was and is named.
 */
public final class RfCircuitPlacement {

  private static final double RF_WEIGHT = 4.0;
  private static final double ORDER_WEIGHT = 2.0;
  private static final double DECOUPLE_WEIGHT = 3.0;
  private static final double LANDMARK_WEIGHT = 6.0;
  private static final double SUPPLY_WEIGHT = 0.15;

  private RfCircuitPlacement() {}

  /** Runs the circuit-following step when layout suggestion is on. */
  public static void run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || job.routerSettings.rf == null
        || !Boolean.TRUE.equals(job.routerSettings.rf.layoutSuggestion)
        || !job.routerSettings.rf.featuresEnabled()) {
      return;
    }
    if (Boolean.FALSE.equals(job.routerSettings.rf.layoutCircuitFollow)) {
      job.logInfo("Circuit-following placement is off. The layout-model poses were kept.");
      return;
    }
    if (job.kicadFootprintLocks == null && !RfLayoutPlacement.unknownLocksMayMove(job)) {
      job.logWarning(
          "Circuit-following placement moved nothing: the footprint lock state is unknown.");
      return;
    }
    if (job.kicadCourtyards == null) {
      job.logWarning(
          "Courtyard data is missing. Placement used pad bounding boxes. Send the KiCad board from"
              + " the plugin so courtyards can be checked.");
    }
    Map<String, double[]> origins = job.layoutCourtyardOrigins;
    if (origins == null) {
      origins = RfPlacementGeometry.snapshotPoses(job.board);
      job.layoutCourtyardOrigins = origins;
    }
    List<Component> movable = movableComponents(job);
    snapMovableRotations(job, movable, origins);
    legalizeOrPark(job, movable, origins);
    if (movable.isEmpty()) {
      job.logInfo("Circuit-following placement found no movable component.");
      return;
    }
    pullTowardConnections(job, movable, origins);
    pullTowardLockedLandmarks(job, movable, origins);
    pullDecoupling(job, origins);
    int seed =
        job.routerSettings.rf.layoutPlaceSeed == null ? 1 : job.routerSettings.rf.layoutPlaceSeed;
    Random random = new Random(seed);
    Map<Integer, Pose> best = capture(job.board);
    double bestCost = cost(job);
    int trials = Math.max(40, 60 * movable.size());
    int accepted = 0;
    for (int trial = 0; trial < trials; trial++) {
      if (stopped(job)) {
        job.logInfo(
            "Circuit-following placement stopped after "
                + trial
                + " trial(s). The last accepted placement was kept.");
        break;
      }
      Map<Integer, Pose> before = capture(job.board);
      boolean changed = applyTrial(job, movable, random, trial);
      if (!changed || !allLegal(job, movable, origins)) {
        restore(job, before);
        continue;
      }
      double next = cost(job);
      if (next + 1.0e-9 < bestCost) {
        bestCost = next;
        best = capture(job.board);
        accepted++;
      } else {
        restore(job, before);
      }
    }
    restore(job, best);
    legalizeOrPark(job, movable, origins);
    job.logInfo(
        "Circuit-following placement accepted "
            + accepted
            + " improving trial(s). Connection cost "
            + bestCost
            + ".");
  }

  private static void pullTowardConnections(
      RoutingJob job, List<Component> movable, Map<String, double[]> origins) {
    double scale = job.board.communication.getResolution(Unit.MM);
    for (int pass = 0; pass < 24; pass++) {
      boolean moved = false;
      for (Component component : movable) {
        FloatPoint target = connectionTarget(job, component);
        if (target == null || component.getExactLocation() == null) {
          continue;
        }
        FloatPoint now = component.getExactLocation();
        double dx = target.x - now.x;
        double dy = target.y - now.y;
        double dist = Math.hypot(dx, dy);
        if (dist < scale * 0.2) {
          continue;
        }
        double step = Math.min(dist, scale * 1.0);
        double nx = now.x + dx / dist * step;
        double ny = now.y + dy / dist * step;
        Pose before = Pose.capture(component);
        RfLayoutPlacement.applyPose(
            job.board, component, nx / scale, -ny / scale, component.getRotationInDegree());
        if (RfPlacementGeometry.legal(job, component, origins)
            && RfPlacementGeometry.overlapCount(job, origins) == 0) {
          moved = true;
        } else {
          RfLayoutPlacement.applyPose(
              job.board, component, before.x / scale, -before.y / scale, before.rotation);
        }
      }
      if (!moved) {
        break;
      }
    }
  }

  private static void pullTowardLockedLandmarks(
      RoutingJob job, List<Component> movable, Map<String, double[]> origins) {
    double scale = job.board.communication.getResolution(Unit.MM);
    for (int pass = 0; pass < 24; pass++) {
      boolean moved = false;
      for (Component component : movable) {
        FloatPoint target = landmarkTarget(job, component);
        if (target == null || component.getExactLocation() == null) {
          continue;
        }
        FloatPoint now = component.getExactLocation();
        double dx = target.x - now.x;
        double dy = target.y - now.y;
        double dist = Math.hypot(dx, dy);
        if (dist < scale * 0.2) {
          continue;
        }
        double step = Math.min(dist, scale * 1.0);
        double nx = now.x + dx / dist * step;
        double ny = now.y + dy / dist * step;
        Pose before = Pose.capture(component);
        RfLayoutPlacement.applyPose(
            job.board, component, nx / scale, -ny / scale, component.getRotationInDegree());
        if (RfPlacementGeometry.legal(job, component, origins)
            && RfPlacementGeometry.overlapCount(job, origins) == 0) {
          moved = true;
        } else {
          RfLayoutPlacement.applyPose(
              job.board, component, before.x / scale, -before.y / scale, before.rotation);
        }
      }
      if (!moved) {
        break;
      }
    }
  }

  private static FloatPoint connectionTarget(RoutingJob job, Component component) {
    return RfPagePlacement.neighbourCentre(job, component, null);
  }

  private static FloatPoint landmarkTarget(RoutingJob job, Component component) {
    double sx = 0.0;
    double sy = 0.0;
    double weightSum = 0.0;
    for (Pin pin : job.board.getComponentPins(component.id)) {
      for (int i = 0; i < pin.netCount(); i++) {
        Net net = job.board.rules.nets.get(pin.getNetNumber(i));
        if (net == null || ignoreNet(net)) {
          continue;
        }
        for (Pin other : job.board.getPins()) {
          if (other.getComponentId() == component.id || !other.containsNet(net.netNumber)) {
            continue;
          }
          Component otherComponent = job.board.components.get(other.getComponentId());
          if (otherComponent == null || RfLayoutPlacement.mayMove(job, otherComponent)) {
            continue;
          }
          FloatPoint center = otherComponent.getExactLocation();
          if (center == null) {
            continue;
          }
          double weight = pinWeight(job, net, other);
          sx += weight * center.x;
          sy += weight * center.y;
          weightSum += weight;
        }
      }
    }
    if (weightSum == 0.0) {
      return null;
    }
    return new FloatPoint(sx / weightSum, sy / weightSum);
  }

  private static double pinWeight(RoutingJob job, Net net, Pin other) {
    double weight = rfNet(net) ? RF_WEIGHT : supplyNet(net) ? SUPPLY_WEIGHT : 1.0;
    Component otherComponent = job.board.components.get(other.getComponentId());
    if (otherComponent != null && !RfLayoutPlacement.mayMove(job, otherComponent)) {
      weight *= LANDMARK_WEIGHT;
    }
    return weight;
  }

  private static void pullDecoupling(RoutingJob job, Map<String, double[]> origins) {
    IdentificationResult identified = DecouplingIdentifier.identify(job.board);
    double scale = job.board.communication.getResolution(Unit.MM);
    for (CapacitorCandidate candidate : identified.candidates()) {
      if (candidate.verdict() != Verdict.DECOUPLING && candidate.verdict() != Verdict.REVIEW) {
        continue;
      }
      if (candidate.owners() == null || candidate.owners().isEmpty()) {
        continue;
      }
      Component capacitor = job.board.components.get(candidate.componentId());
      if (capacitor == null || !RfLayoutPlacement.mayMove(job, capacitor)) {
        continue;
      }
      Pin supply = pinById(job.board, candidate.owners().get(0).pinId());
      if (supply == null || capacitor.getExactLocation() == null) {
        continue;
      }
      FloatPoint target = supply.getCenter().toFloat();
      for (int step = 0; step < 20; step++) {
        FloatPoint now = capacitor.getExactLocation();
        double dx = target.x - now.x;
        double dy = target.y - now.y;
        double dist = Math.hypot(dx, dy);
        if (dist < scale * 0.8) {
          break;
        }
        double move = Math.min(dist - scale * 0.6, scale * 0.5);
        Pose before = Pose.capture(capacitor);
        RfLayoutPlacement.applyPose(
            job.board,
            capacitor,
            (now.x + dx / dist * move) / scale,
            -(now.y + dy / dist * move) / scale,
            capacitor.getRotationInDegree());
        if (!(RfPlacementGeometry.legal(job, capacitor, origins)
            && RfPlacementGeometry.overlapCount(job, origins) == 0)) {
          RfLayoutPlacement.applyPose(
              job.board, capacitor, before.x / scale, -before.y / scale, before.rotation);
          break;
        }
      }
    }
  }

  private static void legalizeOrPark(
      RoutingJob job, List<Component> movable, Map<String, double[]> origins) {
    List<String> parked = new ArrayList<>();
    for (Component component : movable) {
      if (RfPlacementGeometry.legal(job, component, origins)) {
        continue;
      }
      if (tryNearbyLegal(job, component, origins)) {
        continue;
      }
      restoreOrigin(job, component, origins);
      parked.add(component.name);
      job.logWarning(component.name + " could not be placed and stayed where it was.");
    }
    if (!parked.isEmpty()) {
      job.logWarning("Unplaced parts stayed where they were: " + String.join(", ", parked) + ".");
    }
  }

  private static void restoreOrigin(
      RoutingJob job, Component component, Map<String, double[]> origins) {
    RfPagePlacement.restoreOrigin(job, component, origins);
  }

  private static boolean tryNearbyLegal(
      RoutingJob job, Component component, Map<String, double[]> origins) {
    Pose original = Pose.capture(component);
    double scale = job.board.communication.getResolution(Unit.MM);
    double[] bbox = outlineMm(job.board);
    if (bbox == null) {
      return false;
    }
    double step = rotationStep(job);
    double[] rotations = {
      original.rotation,
      original.rotation + step,
      original.rotation + 2.0 * step,
      original.rotation + 3.0 * step
    };
    double xmm = original.x / scale;
    double ymm = -original.y / scale;
    for (double rotation : rotations) {
      RfLayoutPlacement.applyPose(job.board, component, xmm, ymm, rotation);
      if (RfPlacementGeometry.legal(job, component, origins)) {
        return true;
      }
    }
    double grid = 0.5;
    List<double[]> candidates = new ArrayList<>();
    for (double x = bbox[0] + grid; x <= bbox[2] - grid; x += grid) {
      for (double y = bbox[1] + grid; y <= bbox[3] - grid; y += grid) {
        candidates.add(new double[] {x, y, Math.hypot(x - xmm, y - ymm)});
      }
    }
    candidates.sort((a, b) -> Double.compare(a[2], b[2]));
    int limit = Math.min(candidates.size(), 400);
    for (int i = 0; i < limit; i++) {
      double[] candidate = candidates.get(i);
      for (double rotation : rotations) {
        RfLayoutPlacement.applyPose(job.board, component, candidate[0], candidate[1], rotation);
        if (RfPlacementGeometry.legal(job, component, origins)) {
          return true;
        }
      }
    }
    RfLayoutPlacement.applyPose(job.board, component, xmm, ymm, original.rotation);
    return false;
  }

  private static boolean applyTrial(
      RoutingJob job, List<Component> movable, Random random, int trial) {
    int kind = trial % 3;
    Component first = movable.get(random.nextInt(movable.size()));
    if (kind == 0) {
      return nudge(job, first, random);
    }
    if (kind == 1 && movable.size() >= 2) {
      Component second = movable.get(random.nextInt(movable.size()));
      if (second.id == first.id) {
        return false;
      }
      return swap(job.board, first, second);
    }
    return turn(job, first);
  }

  private static boolean nudge(RoutingJob job, Component component, Random random) {
    double scale = job.board.communication.getResolution(Unit.MM);
    double step = 0.5 + random.nextInt(4) * 0.5;
    int dir = random.nextInt(4);
    double dx = dir == 0 ? step : dir == 1 ? -step : 0.0;
    double dy = dir == 2 ? step : dir == 3 ? -step : 0.0;
    double xmm = component.getExactLocation().x / scale + dx;
    double ymm = -component.getExactLocation().y / scale + dy;
    RfLayoutPlacement.applyPose(job.board, component, xmm, ymm, component.getRotationInDegree());
    return true;
  }

  private static boolean swap(RoutingBoard board, Component a, Component b) {
    Pose pa = Pose.capture(a);
    Pose pb = Pose.capture(b);
    double scale = board.communication.getResolution(Unit.MM);
    RfLayoutPlacement.applyPose(board, a, pb.x / scale, -pb.y / scale, pa.rotation);
    RfLayoutPlacement.applyPose(board, b, pa.x / scale, -pa.y / scale, pb.rotation);
    return true;
  }

  private static boolean turn(RoutingJob job, Component component) {
    double scale = job.board.communication.getResolution(Unit.MM);
    RfLayoutPlacement.applyPose(
        job.board,
        component,
        component.getExactLocation().x / scale,
        -component.getExactLocation().y / scale,
        component.getRotationInDegree() + rotationStep(job));
    return true;
  }

  private static double rotationStep(RoutingJob job) {
    Integer step = job.routerSettings.rf.layoutRotationStep;
    return step == null || step <= 0 ? 90.0 : step.doubleValue();
  }

  private static boolean allLegal(
      RoutingJob job, List<Component> movable, Map<String, double[]> origins) {
    for (Component component : movable) {
      if (!RfPlacementGeometry.legal(job, component, origins)) {
        return false;
      }
    }
    return RfPlacementGeometry.overlapCount(job, origins) == 0;
  }

  private static double cost(RoutingJob job) {
    return connectionCost(job) + orderCost(job) + decouplingCost(job) + landmarkCost(job);
  }

  private static double landmarkCost(RoutingJob job) {
    double total = 0.0;
    double scale = job.board.communication.getResolution(Unit.MM);
    for (int i = 1; i <= job.board.components.count(); i++) {
      Component component = job.board.components.get(i);
      if (component == null
          || !component.isPlaced()
          || !RfLayoutPlacement.mayMove(job, component)) {
        continue;
      }
      for (Pin pin : job.board.getComponentPins(component.id)) {
        for (int n = 0; n < pin.netCount(); n++) {
          Net net = job.board.rules.nets.get(pin.getNetNumber(n));
          if (net == null || ignoreNet(net)) {
            continue;
          }
          FloatPoint from = pin.getCenter().toFloat();
          for (Pin other : job.board.getPins()) {
            if (other.getComponentId() == component.id || !other.containsNet(net.netNumber)) {
              continue;
            }
            Component otherComponent = job.board.components.get(other.getComponentId());
            if (otherComponent == null || RfLayoutPlacement.mayMove(job, otherComponent)) {
              continue;
            }
            double weight = rfNet(net) ? RF_WEIGHT : supplyNet(net) ? SUPPLY_WEIGHT : 1.0;
            total += LANDMARK_WEIGHT * weight * from.distance(other.getCenter().toFloat()) / scale;
          }
        }
      }
    }
    return total;
  }

  static double connectionCost(RoutingJob job) {
    double total = 0.0;
    int netCount = job.board.rules.nets.maxNetNumber();
    for (int netNumber = 1; netNumber <= netCount; netNumber++) {
      Net net = job.board.rules.nets.get(netNumber);
      if (net == null || ignoreNet(net)) {
        continue;
      }
      List<FloatPoint> pins = pinPoints(job.board, netNumber);
      if (pins.size() < 2) {
        continue;
      }
      double weight = rfNet(net) ? RF_WEIGHT : supplyNet(net) ? SUPPLY_WEIGHT : 1.0;
      total += weight * mstLength(pins);
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    return total / scale;
  }

  private static double orderCost(RoutingJob job) {
    double penalty = 0.0;
    List<RfSurrogateScorer.ScorableChain> chains = RfSurrogateScorer.scorableChains(job.board);
    for (RfSurrogateScorer.ScorableChain chain : chains) {
      List<Component> ordered = chainComponents(job.board, chain);
      if (ordered.size() < 3) {
        continue;
      }
      FloatPoint start = ordered.get(0).getExactLocation();
      FloatPoint end = ordered.get(ordered.size() - 1).getExactLocation();
      if (start == null || end == null) {
        continue;
      }
      double ax = end.x - start.x;
      double ay = end.y - start.y;
      double last = Double.NEGATIVE_INFINITY;
      for (Component component : ordered) {
        FloatPoint location = component.getExactLocation();
        if (location == null) {
          continue;
        }
        double proj = (location.x - start.x) * ax + (location.y - start.y) * ay;
        if (proj + 1.0e-6 < last) {
          penalty += ORDER_WEIGHT;
        }
        last = proj;
      }
    }
    return penalty;
  }

  private static double decouplingCost(RoutingJob job) {
    IdentificationResult identified = DecouplingIdentifier.identify(job.board);
    double total = 0.0;
    double scale = job.board.communication.getResolution(Unit.MM);
    for (CapacitorCandidate candidate : identified.candidates()) {
      if (candidate.verdict() != Verdict.DECOUPLING && candidate.verdict() != Verdict.REVIEW) {
        continue;
      }
      if (candidate.owners() == null || candidate.owners().isEmpty()) {
        continue;
      }
      OwnerCandidate owner = candidate.owners().get(0);
      Pin capPin = pinById(job.board, candidate.pinIdA());
      Pin supply = pinById(job.board, owner.pinId());
      if (capPin == null || supply == null) {
        continue;
      }
      FloatPoint a = capPin.getCenter().toFloat();
      FloatPoint b = supply.getCenter().toFloat();
      total += DECOUPLE_WEIGHT * a.distance(b) / scale;
    }
    return total;
  }

  private static Pin pinById(RoutingBoard board, int pinId) {
    for (Pin pin : board.getPins()) {
      if (pin.getId() == pinId) {
        return pin;
      }
    }
    return null;
  }

  private static List<Component> chainComponents(
      RoutingBoard board, RfSurrogateScorer.ScorableChain chain) {
    List<Component> ordered = new ArrayList<>();
    Set<Integer> seen = new HashSet<>();
    addPadComponent(board, chain.startPad(), ordered, seen);
    for (int netNumber : sorted(chain.netNumbers())) {
      for (Pin pin : board.getPins()) {
        if (!pin.containsNet(netNumber)) {
          continue;
        }
        Component component = board.components.get(pin.getComponentId());
        if (component != null && seen.add(component.id)) {
          ordered.add(component);
        }
      }
    }
    addPadComponent(board, chain.endPad(), ordered, seen);
    return ordered;
  }

  private static void addPadComponent(
      RoutingBoard board, String pad, List<Component> ordered, Set<Integer> seen) {
    if (pad == null || !pad.contains("-")) {
      return;
    }
    String name = pad.substring(0, pad.indexOf('-'));
    Component component = board.components.get(name);
    if (component != null && seen.add(component.id)) {
      ordered.add(component);
    }
  }

  private static List<Integer> sorted(Set<Integer> values) {
    List<Integer> list = new ArrayList<>(values);
    list.sort(Integer::compareTo);
    return list;
  }

  private static boolean ignoreNet(Net net) {
    if (net.containsPlane()) {
      return true;
    }
    String name = net.name == null ? "" : net.name.toUpperCase(Locale.ROOT);
    return name.equals("GND")
        || name.equals("GROUND")
        || name.startsWith("GND")
        || name.equals("VSS")
        || name.equals("AGND")
        || name.equals("DGND");
  }

  private static boolean rfNet(Net net) {
    if (net.getEffectiveRfSpec() != null) {
      return true;
    }
    String name = net.name == null ? "" : net.name.toUpperCase(Locale.ROOT);
    return name.startsWith("RF") || name.contains("SWR") || name.contains("VSWR");
  }

  private static boolean supplyNet(Net net) {
    return RfPagePlacement.supplyNet(net);
  }

  private static List<FloatPoint> pinPoints(RoutingBoard board, int netNumber) {
    List<FloatPoint> points = new ArrayList<>();
    for (Pin pin : board.getPins()) {
      if (pin.containsNet(netNumber)) {
        points.add(pin.getCenter().toFloat());
      }
    }
    return points;
  }

  private static double mstLength(List<FloatPoint> points) {
    int n = points.size();
    boolean[] used = new boolean[n];
    double[] best = new double[n];
    for (int i = 0; i < n; i++) {
      best[i] = Double.POSITIVE_INFINITY;
    }
    best[0] = 0.0;
    double total = 0.0;
    for (int k = 0; k < n; k++) {
      int next = -1;
      for (int i = 0; i < n; i++) {
        if (!used[i] && (next < 0 || best[i] < best[next])) {
          next = i;
        }
      }
      used[next] = true;
      total += best[next];
      for (int i = 0; i < n; i++) {
        if (!used[i]) {
          best[i] = Math.min(best[i], points.get(next).distance(points.get(i)));
        }
      }
    }
    return total;
  }

  private static List<Component> movableComponents(RoutingJob job) {
    List<Component> movable = new ArrayList<>();
    for (int i = 1; i <= job.board.components.count(); i++) {
      Component component = job.board.components.get(i);
      if (component == null || !component.isPlaced()) {
        continue;
      }
      if (!RfLayoutPlacement.mayMove(job, component)) {
        continue;
      }
      if (RfLayoutKind.isRfCan(
          component.name,
          component.getPackage() == null ? "" : component.getPackage().name,
          component.getPartNumber())) {
        continue;
      }
      movable.add(component);
    }
    movable.sort((a, b) -> a.name.compareTo(b.name));
    return movable;
  }

  private static void snapMovableRotations(
      RoutingJob job, List<Component> movable, Map<String, double[]> origins) {
    double scale = job.board.communication.getResolution(Unit.MM);
    for (Component component : movable) {
      double[] origin = origins.get(component.name);
      double start =
          origin == null || origin.length < 3 ? component.getRotationInDegree() : origin[2];
      double step = rotationStep(job);
      double snapped =
          RfPlacementGeometry.snapRotationDegrees(component.getRotationInDegree(), start, step);
      if (Math.abs(snapped - component.getRotationInDegree()) <= 1.0e-9) {
        continue;
      }
      RfLayoutPlacement.applyPose(
          job.board,
          component,
          component.getExactLocation().x / scale,
          -component.getExactLocation().y / scale,
          snapped);
    }
  }

  private static Map<Integer, Pose> capture(RoutingBoard board) {
    Map<Integer, Pose> poses = new TreeMap<>();
    for (Component component : board.components.getAll()) {
      if (component != null && component.getExactLocation() != null) {
        poses.put(component.id, Pose.capture(component));
      }
    }
    return poses;
  }

  private static void restore(RoutingJob job, Map<Integer, Pose> poses) {
    double scale = job.board.communication.getResolution(Unit.MM);
    for (Map.Entry<Integer, Pose> entry : poses.entrySet()) {
      Component component = job.board.components.get(entry.getKey());
      if (component == null || !RfLayoutPlacement.mayMove(job, component)) {
        continue;
      }
      Pose pose = entry.getValue();
      RfLayoutPlacement.applyPose(
          job.board, component, pose.x / scale, -pose.y / scale, pose.rotation);
    }
  }

  private static double[] outlineMm(RoutingBoard board) {
    IntBox box = board.getBoundingBox();
    if (board.getOutline() != null
        && board.getOutline().boundingBox() != null
        && !board.getOutline().boundingBox().equals(IntBox.EMPTY)) {
      box = board.getOutline().boundingBox();
    }
    double scale = board.communication.getResolution(Unit.MM);
    return new double[] {box.ll.x / scale, -box.ur.y / scale, box.ur.x / scale, -box.ll.y / scale};
  }

  private static boolean stopped(RoutingJob job) {
    return job.thread != null && job.thread.isStopRequested();
  }

  private record Pose(double x, double y, double rotation) {
    static Pose capture(Component component) {
      FloatPoint location = component.getExactLocation();
      return new Pose(location.x, location.y, component.getRotationInDegree());
    }
  }
}
