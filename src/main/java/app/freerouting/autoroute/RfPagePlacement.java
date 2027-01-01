package app.freerouting.autoroute;

import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.core.RoutingJob;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.io.kicad.KiCadFootprintPages;
import app.freerouting.io.kicad.KiCadSchematicCompare;
import app.freerouting.rules.Net;
import app.freerouting.rules.RfLayoutKind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Places unlocked parts by schematic page and connection. Locked parts stay fixed and ignore page
 * and can rules. Neighbour-centre placement and a shortest-tree cost replace the v26_2 networks.
 */
public final class RfPagePlacement {

  private static final double PAGE_GAP_MM = 2.0;
  private static final double PART_ROOM_MM = 4.0;

  private RfPagePlacement() {}

  /** Runs page and can placement when layout suggestion is on. */
  public static void run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || job.routerSettings.rf == null
        || !Boolean.TRUE.equals(job.routerSettings.rf.layoutSuggestion)
        || !job.routerSettings.rf.featuresEnabled()) {
      return;
    }
    warnSchematicMismatch(job);
    if (!Boolean.TRUE.equals(job.routerSettings.rf.layoutPlaceInCans)) {
      job.logInfo(
          "RF cans were not placed. Turn on Place Parts Inside The Page RF Can to place them.");
    }
    boolean pages = Boolean.TRUE.equals(job.routerSettings.rf.layoutPageTogether);
    boolean cans = Boolean.TRUE.equals(job.routerSettings.rf.layoutPlaceInCans);
    if (!pages && !cans) {
      return;
    }
    Map<String, double[]> origins = job.layoutCourtyardOrigins;
    if (origins == null) {
      origins = RfPlacementGeometry.snapshotPoses(job.board);
      job.layoutCourtyardOrigins = origins;
    }
    if (cans) {
      allowCanOverlap(job);
    }
    if (pages) {
      placePages(job, origins);
    }
    if (cans) {
      placeInCans(job, origins);
    }
  }

  /** Re-places parts inside cans after circuit-following, which must not empty a can. */
  public static void enforceCans(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || job.routerSettings.rf == null
        || !Boolean.TRUE.equals(job.routerSettings.rf.layoutSuggestion)
        || !Boolean.TRUE.equals(job.routerSettings.rf.layoutPlaceInCans)
        || !job.routerSettings.rf.featuresEnabled()) {
      return;
    }
    Map<String, double[]> origins = job.layoutCourtyardOrigins;
    if (origins == null) {
      origins = RfPlacementGeometry.snapshotPoses(job.board);
      job.layoutCourtyardOrigins = origins;
    }
    allowCanOverlap(job);
    placeInCans(job, origins);
  }

  private static void allowCanOverlap(RoutingJob job) {
    Set<String> allowed = new HashSet<>();
    for (Component component : job.board.components.getAll()) {
      if (component != null && isCan(component) && component.name != null) {
        allowed.add(component.name);
      }
    }
    job.layoutAllowedCanOverlap = allowed;
  }

  private static void warnSchematicMismatch(RoutingJob job) {
    if (job.kicadFootprintPages == null || job.kicadProjectDirectory == null) {
      return;
    }
    for (KiCadSchematicCompare.Warning warning :
        KiCadSchematicCompare.compare(job.kicadProjectDirectory, job.kicadFootprintPages)) {
      job.logWarning(warning.message());
    }
  }

  private static void placePages(RoutingJob job, Map<String, double[]> origins) {
    Map<String, List<Component>> pages = groupByPage(job);
    if (pages.size() <= 1) {
      placeWithinPages(job, pages, origins);
      return;
    }
    Map<String, double[]> areas = assignPageAreas(job, pages);
    for (String page : orderPages(job, pages)) {
      double[] area = areas.get(page);
      List<Component> parts = movableOnPage(job, pages.get(page));
      if (parts.isEmpty() || area == null) {
        continue;
      }
      Component main = mainPart(job, parts);
      if (main != null) {
        placeAt(job, main, (area[0] + area[2]) / 2.0, (area[1] + area[3]) / 2.0, origins);
      }
    }
    placeWithinPages(job, pages, origins);
  }

  private static void placeWithinPages(
      RoutingJob job, Map<String, List<Component>> pages, Map<String, double[]> origins) {
    for (List<Component> page : pages.values()) {
      List<Component> parts = movableOnPage(job, page);
      if (parts.isEmpty()) {
        continue;
      }
      Component main = mainPart(job, parts);
      List<Component> rest = new ArrayList<>(parts);
      rest.remove(main);
      rest.sort((a, b) -> a.name.compareTo(b.name));
      for (Component part : rest) {
        FloatPoint target = neighbourCentre(job, part, page);
        if (target == null && main != null && main.getExactLocation() != null) {
          target = main.getExactLocation();
        }
        if (target == null) {
          continue;
        }
        double scale = job.board.communication.getResolution(Unit.MM);
        placeAt(job, part, target.x / scale, -target.y / scale, origins);
      }
      placeThermistors(job, page, main, origins);
    }
  }

  static Map<String, List<Component>> groupByPage(RoutingJob job) {
    Map<String, List<Component>> pages = new TreeMap<>();
    for (Component component : job.board.components.getAll()) {
      if (component == null || !component.isPlaced()) {
        continue;
      }
      pages.computeIfAbsent(pageOf(job, component), _ -> new ArrayList<>()).add(component);
    }
    return pages;
  }

  static String pageOf(RoutingJob job, Component component) {
    if (job.kicadFootprintPages != null && component.name != null) {
      KiCadFootprintPages.Page page = job.kicadFootprintPages.page(component.name);
      if (page != null && !page.instance().isBlank()) {
        return page.instance();
      }
    }
    return "";
  }

  private static Map<String, double[]> assignPageAreas(
      RoutingJob job, Map<String, List<Component>> pages) {
    double[] board = outlineMm(job);
    Map<String, double[]> areas = new LinkedHashMap<>();
    if (board == null) {
      return areas;
    }
    List<String> order = orderPages(job, pages);
    int n = Math.max(1, order.size());
    int cols = (int) Math.ceil(Math.sqrt(n));
    int rows = (int) Math.ceil(n / (double) cols);
    double width = Math.max(8.0, (board[2] - board[0] - PAGE_GAP_MM * (cols + 1)) / cols);
    double height = Math.max(8.0, (board[3] - board[1] - PAGE_GAP_MM * (rows + 1)) / rows);
    for (int i = 0; i < order.size(); i++) {
      int col = i % cols;
      int row = i / cols;
      double x0 = board[0] + PAGE_GAP_MM + col * (width + PAGE_GAP_MM);
      double y0 = board[1] + PAGE_GAP_MM + row * (height + PAGE_GAP_MM);
      double needed = Math.sqrt(Math.max(1, pages.get(order.get(i)).size())) * PART_ROOM_MM;
      double useW = Math.min(Math.max(width, needed), Math.max(8.0, board[2] - x0 - PAGE_GAP_MM));
      double useH = Math.min(Math.max(height, needed), Math.max(8.0, board[3] - y0 - PAGE_GAP_MM));
      areas.put(order.get(i), new double[] {x0, y0, x0 + useW, y0 + useH});
    }
    pullTowardLocked(job, pages, areas, board);
    return areas;
  }

  private static void pullTowardLocked(
      RoutingJob job,
      Map<String, List<Component>> pages,
      Map<String, double[]> areas,
      double[] board) {
    double scale = job.board.communication.getResolution(Unit.MM);
    for (Map.Entry<String, List<Component>> entry : pages.entrySet()) {
      double sx = 0.0;
      double sy = 0.0;
      int count = 0;
      for (Component component : entry.getValue()) {
        if (RfLayoutPlacement.mayMove(job, component) || component.getExactLocation() == null) {
          continue;
        }
        sx += component.getExactLocation().x / scale;
        sy += -component.getExactLocation().y / scale;
        count++;
      }
      double[] area = areas.get(entry.getKey());
      if (count == 0 || area == null) {
        continue;
      }
      double dx = sx / count - (area[0] + area[2]) / 2.0;
      double dy = sy / count - (area[1] + area[3]) / 2.0;
      double w = area[2] - area[0];
      double h = area[3] - area[1];
      area[0] = clamp(area[0] + dx, board[0], board[2] - w);
      area[1] = clamp(area[1] + dy, board[1], board[3] - h);
      area[2] = area[0] + w;
      area[3] = area[1] + h;
    }
  }

  private static List<String> orderPages(RoutingJob job, Map<String, List<Component>> pages) {
    List<String> names = new ArrayList<>(pages.keySet());
    names.sort(String::compareTo);
    List<String> ordered = new ArrayList<>();
    Set<String> used = new HashSet<>();
    while (ordered.size() < names.size()) {
      String next = null;
      int best = -1;
      for (String name : names) {
        if (used.contains(name)) {
          continue;
        }
        int score = lockedCount(job, pages.get(name)) * 100 + sharedNets(job, pages.get(name));
        if (!ordered.isEmpty()) {
          score += sharedBetween(job, pages.get(ordered.get(ordered.size() - 1)), pages.get(name));
        }
        if (score > best) {
          best = score;
          next = name;
        }
      }
      if (next == null) {
        break;
      }
      used.add(next);
      ordered.add(next);
    }
    return ordered;
  }

  private static int sharedNets(RoutingJob job, List<Component> parts) {
    return netsOf(job, parts).size();
  }

  private static int sharedBetween(RoutingJob job, List<Component> a, List<Component> b) {
    Set<Integer> nets = netsOf(job, a);
    int shared = 0;
    for (Integer net : netsOf(job, b)) {
      if (nets.contains(net)) {
        shared++;
      }
    }
    return shared;
  }

  private static Set<Integer> netsOf(RoutingJob job, List<Component> parts) {
    Set<Integer> nets = new HashSet<>();
    for (Component part : parts) {
      for (Pin pin : job.board.getComponentPins(part.id)) {
        for (int i = 0; i < pin.netCount(); i++) {
          Net net = job.board.rules.nets.get(pin.getNetNumber(i));
          if (net != null && !ignoreNet(net)) {
            nets.add(net.netNumber);
          }
        }
      }
    }
    return nets;
  }

  private static int lockedCount(RoutingJob job, List<Component> parts) {
    int count = 0;
    for (Component part : parts) {
      if (!RfLayoutPlacement.mayMove(job, part)) {
        count++;
      }
    }
    return count;
  }

  private static List<Component> movableOnPage(RoutingJob job, List<Component> parts) {
    List<Component> movable = new ArrayList<>();
    if (parts == null) {
      return movable;
    }
    for (Component part : parts) {
      if (RfLayoutPlacement.mayMove(job, part) && !isCan(part)) {
        movable.add(part);
      }
    }
    movable.sort((a, b) -> a.name.compareTo(b.name));
    return movable;
  }

  private static Component mainPart(RoutingJob job, List<Component> parts) {
    Component best = null;
    int bestCount = -1;
    boolean bestIc = false;
    for (Component part : parts) {
      int count = connectionCount(job, part);
      boolean ic =
          "ic"
              .equals(
                  RfLayoutKind.of(
                      part.name,
                      part.getPackage() == null ? "" : part.getPackage().name,
                      part.getPartNumber()));
      if (best == null
          || count > bestCount
          || (count == bestCount && ic && !bestIc)
          || (count == bestCount && ic == bestIc && part.name.compareTo(best.name) < 0)) {
        best = part;
        bestCount = count;
        bestIc = ic;
      }
    }
    return best;
  }

  static int connectionCount(RoutingJob job, Component component) {
    Set<Integer> others = new HashSet<>();
    for (Pin pin : job.board.getComponentPins(component.id)) {
      for (int i = 0; i < pin.netCount(); i++) {
        Net net = job.board.rules.nets.get(pin.getNetNumber(i));
        if (net == null || ignoreNet(net)) {
          continue;
        }
        for (Pin other : job.board.getPins()) {
          if (other.getComponentId() != component.id && other.containsNet(net.netNumber)) {
            others.add(other.getComponentId());
          }
        }
      }
    }
    return others.size();
  }

  /** Centre of the parts this component is connected to. Plane nets are ignored. */
  static FloatPoint neighbourCentre(
      RoutingJob job, Component component, List<Component> pageParts) {
    double sx = 0.0;
    double sy = 0.0;
    double weightSum = 0.0;
    Set<Integer> seen = new HashSet<>();
    Set<Integer> pageIds = new HashSet<>();
    if (pageParts != null) {
      for (Component part : pageParts) {
        pageIds.add(part.id);
      }
    }
    for (Pin pin : job.board.getComponentPins(component.id)) {
      for (int i = 0; i < pin.netCount(); i++) {
        Net net = job.board.rules.nets.get(pin.getNetNumber(i));
        if (net == null || ignoreNet(net)) {
          continue;
        }
        double base = supplyNet(net) ? 0.15 : rfNet(net) ? 4.0 : 1.0;
        for (Pin other : job.board.getPins()) {
          if (other.getComponentId() == component.id || !other.containsNet(net.netNumber)) {
            continue;
          }
          Component otherComponent = job.board.components.get(other.getComponentId());
          if (otherComponent == null
              || otherComponent.getExactLocation() == null
              || !seen.add(otherComponent.id * 100000 + net.netNumber)) {
            continue;
          }
          double weight = base;
          if (!pageIds.isEmpty() && !pageIds.contains(otherComponent.id)) {
            weight *= 0.25;
          }
          if (!RfLayoutPlacement.mayMove(job, otherComponent)) {
            weight *= 6.0;
          }
          FloatPoint center = otherComponent.getExactLocation();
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

  private static void placeThermistors(
      RoutingJob job, List<Component> page, Component main, Map<String, double[]> origins) {
    Component power = main;
    for (Component part : page) {
      if (part.name != null && part.name.toUpperCase(Locale.ROOT).startsWith("U")) {
        power = part;
        break;
      }
    }
    if (power == null || power.getExactLocation() == null) {
      return;
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    for (Component part : page) {
      if (part.name == null || !part.name.toUpperCase(Locale.ROOT).startsWith("TH")) {
        continue;
      }
      if (!RfLayoutPlacement.mayMove(job, part)) {
        continue;
      }
      placeAt(
          job,
          part,
          power.getExactLocation().x / scale + 2.0,
          -power.getExactLocation().y / scale,
          origins);
    }
  }

  private static void placeInCans(RoutingJob job, Map<String, double[]> origins) {
    Map<String, List<Component>> pages = groupByPage(job);
    Map<String, String> assignments = parseAssignments(job.routerSettings.rf.layoutCanAssignments);
    Set<String> allowed = new HashSet<>();
    job.layoutAllowedCanOverlap = allowed;
    for (Map.Entry<String, List<Component>> entry : pages.entrySet()) {
      List<Component> cans = new ArrayList<>();
      for (Component part : entry.getValue()) {
        if (isCan(part)) {
          cans.add(part);
        }
      }
      cans.sort((a, b) -> a.name.compareTo(b.name));
      if (cans.isEmpty()) {
        continue;
      }
      if (cans.size() > 1 && assignments.isEmpty()) {
        job.logWarning(
            "Page "
                + entry.getKey()
                + " has several RF cans. Name which parts belong to which can. Those parts were"
                + " left outside.");
        continue;
      }
      for (Component can : cans) {
        allowed.add(can.name);
        List<Component> members =
            membersOf(job, entry.getValue(), can, cans.size() == 1, assignments);
        if (!partsFit(job, can, members, origins)) {
          double missing = missingSpaceMm2(job, can, members, origins);
          job.logWarning(
              "RF can "
                  + can.name
                  + " does not have room for its parts. Missing about "
                  + String.format(Locale.ROOT, "%.1f", missing)
                  + " mm2. The parts were not placed inside.");
          continue;
        }
        if (RfLayoutPlacement.mayMove(job, can)
            && !Boolean.TRUE.equals(job.routerSettings.rf.omitRfCans)) {
          moveCanWithMembers(job, can, members, origins);
        }
        placeMembersInside(job, can, members, origins);
      }
    }
  }

  private static void moveCanWithMembers(
      RoutingJob job, Component can, List<Component> members, Map<String, double[]> origins) {
    if (members.isEmpty() || can.getExactLocation() == null) {
      return;
    }
    double sx = 0.0;
    double sy = 0.0;
    int count = 0;
    for (Component member : members) {
      if (member.getExactLocation() == null) {
        continue;
      }
      sx += member.getExactLocation().x;
      sy += member.getExactLocation().y;
      count++;
    }
    if (count == 0) {
      return;
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    double dx = (sx / count - can.getExactLocation().x) / scale;
    double dy = -(sy / count - can.getExactLocation().y) / scale;
    double xmm = can.getExactLocation().x / scale + dx;
    double ymm = -can.getExactLocation().y / scale + dy;
    placeAt(job, can, xmm, ymm, origins);
  }

  private static void placeMembersInside(
      RoutingJob job, Component can, List<Component> members, Map<String, double[]> origins) {
    double[] inner = RfPlacementGeometry.canInnerBox(job, can, origins);
    double scale = job.board.communication.getResolution(Unit.MM);
    double x0 = inner[0] / scale;
    double y0 = -inner[3] / scale;
    double x1 = inner[2] / scale;
    double y1 = -inner[1] / scale;
    List<Component> ordered = new ArrayList<>(members);
    ordered.sort((a, b) -> a.name.compareTo(b.name));
    List<Component> placed = new ArrayList<>();
    for (Component member : ordered) {
      if (!RfLayoutPlacement.mayMove(job, member)) {
        if (!RfPlacementGeometry.insideCan(job, member, can, origins)) {
          job.logWarning(
              member.name
                  + " is locked and stays outside "
                  + can.name
                  + ". Locked parts do not follow the can rule.");
        }
        continue;
      }
      boolean fitted = false;
      for (double x = x0 + 0.5; x <= x1 - 0.5 && !fitted; x += 0.5) {
        for (double y = y0 + 0.5; y <= y1 - 0.5 && !fitted; y += 0.5) {
          placeAt(job, member, x, y, origins);
          if (RfPlacementGeometry.insideCan(job, member, can, origins)
              && RfPlacementGeometry.legal(job, member, origins)) {
            fitted = true;
          }
        }
      }
      if (!fitted) {
        restoreOrigin(job, member, origins);
        for (Component previous : placed) {
          restoreOrigin(job, previous, origins);
        }
        job.logWarning(
            "RF can "
                + can.name
                + " could not hold every part. The parts were left outside rather than placing"
                + " half of them inside.");
        return;
      }
      placed.add(member);
    }
  }

  private static List<Component> membersOf(
      RoutingJob job,
      List<Component> page,
      Component can,
      boolean onlyCan,
      Map<String, String> assignments) {
    List<Component> members = new ArrayList<>();
    for (Component part : page) {
      if (part.id == can.id || isCan(part)) {
        continue;
      }
      if (onlyCan) {
        members.add(part);
        continue;
      }
      if (can.name.equals(assignments.get(part.name))) {
        members.add(part);
      }
    }
    return members;
  }

  private static boolean partsFit(
      RoutingJob job, Component can, List<Component> members, Map<String, double[]> origins) {
    double[] inner = RfPlacementGeometry.canInnerBox(job, can, origins);
    if (inner[2] <= inner[0] || inner[3] <= inner[1]) {
      return false;
    }
    double innerArea = (inner[2] - inner[0]) * (inner[3] - inner[1]);
    double needed = 0.0;
    for (Component member : members) {
      needed += courtyardArea(job, member, origins);
    }
    return needed <= innerArea;
  }

  private static double missingSpaceMm2(
      RoutingJob job, Component can, List<Component> members, Map<String, double[]> origins) {
    double[] inner = RfPlacementGeometry.canInnerBox(job, can, origins);
    double innerArea = Math.max(0.0, (inner[2] - inner[0]) * (inner[3] - inner[1]));
    double needed = 0.0;
    for (Component member : members) {
      needed += courtyardArea(job, member, origins);
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    return Math.max(0.0, (needed - innerArea) / (scale * scale));
  }

  private static double courtyardArea(
      RoutingJob job, Component component, Map<String, double[]> origins) {
    List<List<double[]>> polys = RfPlacementGeometry.courtyardPolygons(job, component, origins);
    double minX = Double.POSITIVE_INFINITY;
    double minY = Double.POSITIVE_INFINITY;
    double maxX = Double.NEGATIVE_INFINITY;
    double maxY = Double.NEGATIVE_INFINITY;
    for (List<double[]> poly : polys) {
      for (double[] point : poly) {
        minX = Math.min(minX, point[0]);
        minY = Math.min(minY, point[1]);
        maxX = Math.max(maxX, point[0]);
        maxY = Math.max(maxY, point[1]);
      }
    }
    if (!Double.isFinite(minX)) {
      return 0.0;
    }
    return Math.max(0.0, maxX - minX) * Math.max(0.0, maxY - minY);
  }

  static Map<String, String> parseAssignments(String text) {
    Map<String, String> result = new HashMap<>();
    if (text == null || text.isBlank()) {
      return result;
    }
    for (String group : text.split(";")) {
      String[] parts = group.split(":", 2);
      if (parts.length != 2) {
        continue;
      }
      String can = parts[0].trim();
      for (String ref : parts[1].split(",")) {
        if (!ref.isBlank()) {
          result.put(ref.trim(), can);
        }
      }
    }
    return result;
  }

  private static void placeAt(
      RoutingJob job, Component component, double xmm, double ymm, Map<String, double[]> origins) {
    if (!RfLayoutPlacement.mayMove(job, component) || component.getExactLocation() == null) {
      return;
    }
    double[] origin = origins.get(component.name);
    double start =
        origin == null || origin.length < 3 ? component.getRotationInDegree() : origin[2];
    double step =
        job.routerSettings.rf.layoutRotationStep == null
            ? 90.0
            : job.routerSettings.rf.layoutRotationStep;
    double rotation =
        RfPlacementGeometry.snapRotationDegrees(component.getRotationInDegree(), start, step);
    double beforeCost = RfCircuitPlacement.connectionCost(job);
    RfLayoutPlacement.applyPose(job.board, component, xmm, ymm, rotation);
    if (RfPlacementGeometry.legal(job, component, origins)
        && RfCircuitPlacement.connectionCost(job) <= beforeCost + 1.0e-6) {
      return;
    }
    double[] bbox = outlineMm(job);
    if (bbox == null) {
      restoreOrigin(job, component, origins);
      job.logWarning(component.name + " could not be placed and stayed where it was.");
      return;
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
      RfLayoutPlacement.applyPose(
          job.board, component, candidates.get(i)[0], candidates.get(i)[1], rotation);
      if (RfPlacementGeometry.legal(job, component, origins)
          && RfCircuitPlacement.connectionCost(job) <= beforeCost + 1.0e-6) {
        return;
      }
    }
    restoreOrigin(job, component, origins);
    job.logWarning(component.name + " could not be placed and stayed where it was.");
  }

  static void restoreOrigin(RoutingJob job, Component component, Map<String, double[]> origins) {
    double[] origin = origins.get(component.name);
    if (origin == null || origin.length < 3) {
      return;
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    RfLayoutPlacement.applyPose(
        job.board, component, origin[0] / scale, -origin[1] / scale, origin[2]);
  }

  private static double[] outlineMm(RoutingJob job) {
    var box = job.board.getBoundingBox();
    if (job.board.getOutline() != null
        && job.board.getOutline().boundingBox() != null
        && !job.board
            .getOutline()
            .boundingBox()
            .equals(app.freerouting.geometry.planar.IntBox.EMPTY)) {
      box = job.board.getOutline().boundingBox();
    }
    double scale = job.board.communication.getResolution(Unit.MM);
    return new double[] {box.ll.x / scale, -box.ur.y / scale, box.ur.x / scale, -box.ll.y / scale};
  }

  private static double clamp(double value, double min, double max) {
    return Math.max(min, Math.min(max, value));
  }

  static boolean isCan(Component part) {
    return RfLayoutKind.isRfCan(
        part.name, part.getPackage() == null ? "" : part.getPackage().name, part.getPartNumber());
  }

  static boolean ignoreNet(Net net) {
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

  static boolean supplyNet(Net net) {
    String name = net.name == null ? "" : net.name.toUpperCase(Locale.ROOT);
    return name.equals("VCC")
        || name.equals("VDD")
        || name.startsWith("+")
        || name.contains("VCC")
        || name.contains("VDD")
        || name.startsWith("VIN")
        || name.equals("VBUS");
  }

  static boolean rfNet(Net net) {
    if (net.getEffectiveRfSpec() != null) {
      return true;
    }
    String name = net.name == null ? "" : net.name.toUpperCase(Locale.ROOT);
    return name.startsWith("RF") || name.contains("SWR") || name.contains("VSWR");
  }
}
