package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPlacementModel.Group;
import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.autoroute.RfPlacementModel.State;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.io.kicad.KiCadFootprintPages;
import app.freerouting.io.kicad.KiCadSchematicCompare;
import app.freerouting.rules.RfPartKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Groups parts by schematic page and places them inside RF cans. Locked parts stay fixed and ignore
 * page and can rules. Neighbour-centre placement and a shortest-tree cost replace the v26_2
 * networks.
 */
final class RfPagePlacement {

  // A page may use three times the area of its parts, which leaves room for traces and for
  // parts of other pages that pass through. The slack keeps very small pages usable.
  private static final double PAGE_SPREAD = 3.0;
  private static final double PAGE_SLACK_MM = 3.0;

  private RfPagePlacement() {}

  /** One can and the movable parts that belong inside it. */
  record CanPlan(Part can, List<Part> members, List<Part> locked) {}

  static void announce(RoutingJob job) {
    if (job.kicadFootprintPages != null && job.kicadProjectDirectory != null) {
      for (KiCadSchematicCompare.Warning warning :
          KiCadSchematicCompare.compare(job.kicadProjectDirectory, job.kicadFootprintPages)) {
        job.logWarning(warning.message());
      }
    }
    if (!Boolean.TRUE.equals(job.routerSettings.rf.layoutPlaceInCans)) {
      job.logInfo(
          "RF cans were not placed. Turn on Place Parts Inside The Page RF Can to place them.");
    }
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

  private static Map<String, List<Part>> byPage(RfPlacementModel model) {
    Map<String, List<Part>> pages = new TreeMap<>();
    for (Part part : model.parts) {
      pages.computeIfAbsent(part.page, _ -> new ArrayList<>()).add(part);
    }
    return pages;
  }

  /** Creates one group per page that has parts to place. */
  static List<Group> groups(RfPlacementModel model) {
    List<Group> result = new ArrayList<>();
    Map<String, List<Part>> pages = byPage(model);
    if (pages.size() <= 1) {
      return result;
    }
    for (Map.Entry<String, List<Part>> entry : pages.entrySet()) {
      if (entry.getKey().isEmpty()) {
        continue;
      }
      Group group = new Group();
      group.name = entry.getKey();
      double front = 0.0;
      double back = 0.0;
      for (Part part : entry.getValue()) {
        if (part.can || (!part.movable && !part.placed)) {
          continue;
        }
        group.members.add(part);
        if (part.movable) {
          front += part.front || part.through ? part.area : 0.0;
          back += !part.front || part.through ? part.area : 0.0;
        }
      }
      // Parts on opposite sides share the same place, so the fuller side sets the size.
      double area = Math.max(front, back);
      if (area <= 0.0 || !cohesive(model, group)) {
        continue;
      }
      group.main = mainPart(group.members);
      group.anchored = !group.main.movable;
      group.radius =
          Math.sqrt(area * PAGE_SPREAD * model.room.spread() / Math.PI)
              + Math.sqrt(group.main.area) / 2.0
              + PAGE_SLACK_MM;
      for (Part part : group.members) {
        part.group = group;
      }
      result.add(group);
    }
    for (Group group : result) {
      for (Part part : group.members) {
        if (part.movable) {
          RfCircuitPlacement.addGroupTerm(model, part, group);
        }
      }
    }
    return result;
  }

  /**
   * Whether the parts of a page belong together. A page whose parts connect only to other pages,
   * such as a root page that holds loose test points, is not kept together.
   */
  private static boolean cohesive(RfPlacementModel model, Group group) {
    boolean outward = false;
    for (Part part : group.members) {
      List<double[]> links = model.links.get(part);
      if (links != null) {
        for (double[] link : links) {
          if (model.parts.get((int) link[0]).page.equals(part.page)) {
            return true;
          }
        }
      }
      for (NetLink link : part.nets) {
        for (Part other : link.parts) {
          if (other == part) {
            continue;
          }
          if (other.page.equals(part.page)) {
            return true;
          }
          outward |= !link.supply;
        }
      }
    }
    return !outward;
  }

  private static Part mainPart(List<Part> members) {
    return members.stream()
        .min(
            Comparator.comparing((Part p) -> !"ic".equals(p.kind))
                .thenComparingInt(p -> -p.connections)
                .thenComparing(p -> p.movable)
                .thenComparingInt(p -> p.index))
        .orElseThrow();
  }

  /** Chooses a centre for every page, close to the pages and fixed parts it connects to. */
  static void assignCentres(RfPlacementModel model, List<Group> groups) {
    int n = groups.size();
    double[] b = model.bounds;
    double cx = (b[0] + b[2]) / 2.0;
    double cy = (b[1] + b[3]) / 2.0;
    // Page areas include spare room. When together they exceed the board, their centres move
    // closer in proportion, so that connections and not crowding decide where pages go.
    double wanted = 0.0;
    for (Group group : groups) {
      wanted += Math.PI * group.radius * group.radius;
    }
    double board = (b[2] - b[0]) * (b[3] - b[1]);
    double shrink = wanted > board ? Math.sqrt(board / wanted) : 1.0;
    for (Group group : groups) {
      group.pitch = group.radius * shrink;
    }
    Map<Group, Integer> index = new HashMap<>();
    for (int i = 0; i < n; i++) {
      index.put(groups.get(i), i);
    }
    double[][] pull = new double[n][n];
    double[][] fixed = new double[n][3];
    for (NetLink link : model.nets) {
      if (link.supply) {
        continue;
      }
      for (Part a : link.parts) {
        Integer i = a.group == null ? null : index.get(a.group);
        if (i == null) {
          continue;
        }
        for (Part c : link.parts) {
          if (c.group == a.group) {
            continue;
          }
          double weight = link.weight / link.parts.size();
          if (!c.movable && c.placed) {
            fixed[i][0] += weight * c.centreX();
            fixed[i][1] += weight * c.centreY();
            fixed[i][2] += weight;
          } else if (c.group != null && index.containsKey(c.group)) {
            pull[i][index.get(c.group)] += weight;
          }
        }
      }
    }
    // A fixed part of the same page pulls like four connections, a network suggestion like two.
    // Pages without either start on a ring at 30 percent of the board size from its centre.
    for (int i = 0; i < n; i++) {
      Group group = groups.get(i);
      if (group.anchored) {
        group.posX = group.main.centreX();
        group.posY = group.main.centreY();
        continue;
      }
      double sx = 0.0;
      double sy = 0.0;
      int count = 0;
      for (Part part : group.members) {
        if (!part.movable) {
          fixed[i][0] += 4.0 * part.centreX();
          fixed[i][1] += 4.0 * part.centreY();
          fixed[i][2] += 4.0;
        } else if (part.hasSeed()) {
          sx += part.seedX;
          sy += part.seedY;
          count++;
        }
      }
      if (count > 0) {
        group.posX = sx / count;
        group.posY = sy / count;
        fixed[i][0] += 2.0 * group.posX;
        fixed[i][1] += 2.0 * group.posY;
        fixed[i][2] += 2.0;
      } else {
        double angle = 2.0 * Math.PI * i / n + model.pageTurn;
        if (model.pageJitter != null) {
          angle += (model.pageJitter.nextDouble() - 0.5) * Math.PI;
        }
        group.posX = cx + 0.3 * (b[2] - b[0]) * StrictMath.cos(angle);
        group.posY = cy + 0.3 * (b[3] - b[1]) * StrictMath.sin(angle);
      }
    }
    // Damped relaxation: each round moves a centre a tenth of the way toward its neighbours.
    // A faint pull to the middle keeps unconnected pages from drifting.
    for (int iteration = 0; iteration < 300; iteration++) {
      for (int i = 0; i < n; i++) {
        Group group = groups.get(i);
        if (group.anchored) {
          continue;
        }
        double sx = fixed[i][0] + 0.05 * cx;
        double sy = fixed[i][1] + 0.05 * cy;
        double sum = fixed[i][2] + 0.05;
        for (int j = 0; j < n; j++) {
          sx += pull[i][j] * groups.get(j).posX;
          sy += pull[i][j] * groups.get(j).posY;
          sum += pull[i][j];
        }
        group.posX += 0.1 * (sx / sum - group.posX);
        group.posY += 0.1 * (sy / sum - group.posY);
      }
      for (int i = 0; i < n; i++) {
        for (int j = i + 1; j < n; j++) {
          separate(groups.get(i), groups.get(j), i + j);
        }
      }
      for (Group group : groups) {
        if (!group.anchored) {
          double mx = Math.min(group.pitch, (b[2] - b[0]) / 2.0);
          double my = Math.min(group.pitch, (b[3] - b[1]) / 2.0);
          group.posX = Math.max(b[0] + mx, Math.min(b[2] - mx, group.posX));
          group.posY = Math.max(b[1] + my, Math.min(b[3] - my, group.posY));
        }
      }
    }
  }

  private static void separate(Group a, Group c, int salt) {
    if (a.anchored && c.anchored) {
      return;
    }
    double dx = c.posX - a.posX;
    double dy = c.posY - a.posY;
    double d = Math.hypot(dx, dy);
    // Page areas may overlap slightly, since they already include spare room.
    double wanted = (a.pitch + c.pitch) * 0.9;
    if (d >= wanted) {
      return;
    }
    if (d < 1.0e-6) {
      dx = StrictMath.cos(salt);
      dy = StrictMath.sin(salt);
      d = 1.0;
    }
    double push = (wanted - d) * 0.5;
    double shareA = a.anchored ? 0.0 : c.anchored ? 1.0 : 0.5;
    double shareC = 1.0 - shareA;
    a.posX -= dx / d * push * shareA;
    a.posY -= dy / d * push * shareA;
    c.posX += dx / d * push * shareC;
    c.posY += dy / d * push * shareC;
  }

  /** Decides which parts belong in which can. Cans that cannot hold their parts are reported. */
  static List<CanPlan> planCans(RfPlacementModel model, boolean log) {
    RoutingJob job = model.job;
    Map<String, String> assignments = parseAssignments(job.routerSettings.rf.layoutCanAssignments);
    List<CanPlan> plans = new ArrayList<>();
    for (Map.Entry<String, List<Part>> entry : byPage(model).entrySet()) {
      List<Part> cans = entry.getValue().stream().filter(p -> p.can).toList();
      if (cans.isEmpty()) {
        continue;
      }
      if (cans.size() > 1 && assignments.isEmpty()) {
        if (log) {
          model.job.logWarning(
              "Page "
                  + entry.getKey()
                  + " has several RF cans. Name which parts belong to which can. Those parts were"
                  + " left outside.");
        }
        continue;
      }
      for (Part can : cans) {
        List<Part> members = new ArrayList<>();
        List<Part> locked = new ArrayList<>();
        double needed = 0.0;
        for (Part part : entry.getValue()) {
          if (part.can || (cans.size() > 1 && !can.name.equals(assignments.get(part.name)))) {
            continue;
          }
          if (part.movable) {
            members.add(part);
            needed += part.area;
          } else if (part.placed) {
            locked.add(part);
          }
        }
        if (members.isEmpty()) {
          if (log) {
            job.logInfo(
                "RF can " + can.name + " has no unlocked parts to hold and was left alone.");
          }
          continue;
        }
        double[] inner = can.localInner;
        double room = Math.max(0.0, inner[2] - inner[0]) * Math.max(0.0, inner[3] - inner[1]);
        if (needed > room) {
          if (log) {
            model.job.logWarning(
                String.format(
                    Locale.ROOT,
                    "RF can %s does not have room for its parts. Missing about %.1f mm2. The parts"
                        + " were not placed inside.",
                    can.name,
                    needed - room));
          }
          continue;
        }
        if (log && !can.hasCourtyard) {
          job.logInfo("RF can " + can.name + " has no courtyard. Its pad outline was used.");
        }
        plans.add(new CanPlan(can, members, locked));
      }
    }
    return plans;
  }

  /** Reserves a place for every can before other parts are placed. Returns the cans in use. */
  static List<CanPlan> placeCans(RfPlacementModel model, List<CanPlan> plans, boolean log) {
    Set<Part> planned = new HashSet<>();
    for (CanPlan plan : plans) {
      planned.add(plan.can());
    }
    for (Part part : model.parts) {
      if (part.can && part.movable && !planned.contains(part)) {
        model.park(part);
      }
    }
    List<CanPlan> order = new ArrayList<>(plans);
    Comparator<CanPlan> fixedFirst = Comparator.comparing((CanPlan p) -> p.can().movable);
    order.sort(
        fixedFirst
            .thenComparingInt(p -> p.locked().size())
            .thenComparingDouble(p -> -p.can().area)
            .thenComparingInt(p -> p.can().index));
    State start = model.save();
    List<CanPlan> best = tryCanOrder(model, order, false);
    State bestState = model.save();
    // Greedy placement of large cans can waste room, so a few other orders are tried.
    for (int shift = 0; shift < order.size() && best.size() < order.size() && shift < 8; shift++) {
      List<CanPlan> other = new ArrayList<>(order);
      Collections.rotate(other, shift);
      other.sort(fixedFirst);
      for (boolean corner : new boolean[] {true, false}) {
        model.restore(start);
        List<CanPlan> attempt = tryCanOrder(model, other, corner);
        if (canScore(attempt) > canScore(best)) {
          best = attempt;
          bestState = model.save();
        }
      }
    }
    if (best.size() < order.size()) {
      model.restore(start);
      List<CanPlan> packed = RfCanPacking.pack(model, order);
      if (canScore(packed) > canScore(best)) {
        best = packed;
        bestState = model.save();
      }
    }
    model.restore(bestState);
    if (log) {
      for (CanPlan plan : order) {
        if (best.contains(plan)) {
          continue;
        }
        if (plan.can().movable) {
          model.job.logWarning(
              "RF can "
                  + plan.can().name
                  + " found no free place on the board and stayed where it was. Its parts were"
                  + " placed outside.");
          model.job.logWarning(RfCanPacking.explain(model, plan.can(), order));
        } else {
          model.job.logWarning(
              "RF can "
                  + plan.can().name
                  + " is fixed outside the board. Its parts were left outside.");
        }
      }
    }
    return best;
  }

  /** More cans win. On a tie, cans whose page has no fixed parts left outside win. */
  private static int canScore(List<CanPlan> used) {
    int score = 0;
    for (CanPlan plan : used) {
      score += plan.locked().isEmpty() ? 1001 : 1000;
    }
    return score;
  }

  private static List<CanPlan> tryCanOrder(
      RfPlacementModel model, List<CanPlan> order, boolean corner) {
    List<CanPlan> used = new ArrayList<>();
    List<Part> failed = new ArrayList<>();
    for (CanPlan plan : order) {
      Part can = plan.can();
      if (!can.movable) {
        if (can.placed) {
          used.add(plan);
        }
        continue;
      }
      double[] goal = canGoal(model, plan);
      if (corner) {
        goal = nearestCorner(model, goal);
      }
      if (model.placeNearest(can, goal[0], goal[1], canRotations(model, can))) {
        can.active = true;
        can.placed = true;
        used.add(plan);
      } else {
        failed.add(can);
      }
    }
    for (Part can : failed) {
      parkCan(model, can, used);
    }
    return used;
  }

  private static double[] nearestCorner(RfPlacementModel model, double[] goal) {
    double[] b = model.bounds;
    return new double[] {
      goal[0] < (b[0] + b[2]) / 2.0 ? b[0] : b[2], goal[1] < (b[1] + b[3]) / 2.0 ? b[1] : b[3]
    };
  }

  static int[] canRotations(RfPlacementModel model, Part can) {
    double width = can.local[2] - can.local[0];
    double height = can.local[3] - can.local[1];
    if (Math.abs(width - height) < 0.5) {
      return new int[] {can.rot};
    }
    int quarter = (can.rot + Math.max(1, model.rotations.length / 4)) % model.rotations.length;
    return new int[] {can.rot, quarter};
  }

  private static void parkCan(RfPlacementModel model, Part can, List<CanPlan> used) {
    model.park(can);
    if (!can.active) {
      return;
    }
    for (CanPlan other : List.copyOf(used)) {
      Part moved = other.can();
      if (moved.movable
          && !model.legal(moved)
          && !model.placeNearest(
              moved, moved.centreX(), moved.centreY(), canRotations(model, moved))) {
        used.remove(other);
        model.park(moved);
      }
    }
  }

  private static double[] canGoal(RfPlacementModel model, CanPlan plan) {
    final Part can = plan.can();
    Part main = mainPart(plan.members());
    if (main.group != null) {
      return new double[] {main.group.posX, main.group.posY};
    }
    for (Part locked : plan.locked()) {
      if (locked.isIc()) {
        return new double[] {locked.centreX(), locked.centreY()};
      }
    }
    double sx = 0.0;
    double sy = 0.0;
    double sum = 0.0;
    for (Part member : plan.members()) {
      double[] centre = RfCircuitPlacement.neighbourCentre(model, member);
      if (centre != null) {
        sx += centre[0] * centre[2];
        sy += centre[1] * centre[2];
        sum += centre[2];
      }
    }
    if (sum > 0.0) {
      return new double[] {sx / sum, sy / sum};
    }
    return new double[] {can.centreX(), can.centreY()};
  }

  /** Fills one can, all or nothing. Returns false and undoes the attempt when a part fails. */
  static boolean fillCan(RfPlacementModel model, CanPlan plan, boolean log) {
    Part can = plan.can();
    final State before = model.save();
    double[] inner = model.innerOf(can);
    double[] centre = {(inner[0] + inner[2]) / 2.0, (inner[1] + inner[3]) / 2.0};
    for (Part member : plan.members()) {
      member.host = can;
    }
    Part main = mainPart(plan.members());
    List<Part> rest = new ArrayList<>(plan.members());
    rest.remove(main);
    boolean fitted = RfCircuitPlacement.placeBest(model, main, centre[0], centre[1]);
    if (fitted) {
      fitted = RfCircuitPlacement.construct(model, rest, centre).isEmpty();
    }
    if (!fitted && model.room.factor > 0.0) {
      // The can is too tight for routing room, so its parts are packed without it.
      model.restore(before);
      for (Part member : plan.members()) {
        member.host = can;
      }
      model.room.relaxed = true;
      fitted =
          RfCircuitPlacement.placeBest(model, main, centre[0], centre[1])
              && RfCircuitPlacement.construct(model, rest, centre).isEmpty();
      model.room.relaxed = false;
      if (fitted) {
        for (Part member : plan.members()) {
          member.squeezed = true;
        }
        if (log) {
          model.job.logInfo(
              "RF can " + can.name + " is too tight for routing room. Its parts were packed.");
        }
      }
    }
    if (!fitted) {
      model.restore(before);
      List<Part> bySize = new ArrayList<>(plan.members());
      bySize.sort(Comparator.comparingDouble((Part p) -> -p.area).thenComparingInt(p -> p.index));
      fitted = true;
      for (Part member : bySize) {
        member.host = can;
        member.squeezed = true;
        member.active = true;
        member.placed = true;
        if (!model.placeNearest(member, inner[0], inner[1], model.choicesFrom(member.rot))) {
          fitted = false;
          break;
        }
      }
    }
    if (!fitted) {
      model.restore(before);
      for (Part member : plan.members()) {
        member.squeezed = false;
      }
      if (can.movable) {
        model.park(can);
        can.active = can.active && model.legal(can);
      }
      if (log) {
        model.job.logWarning(
            "RF can "
                + can.name
                + " could not hold every part. The parts were left outside rather than placing"
                + " half of them inside.");
      }
      return false;
    }
    if (log) {
      for (Part locked : plan.locked()) {
        if (locked.centreX() < inner[0]
            || locked.centreX() > inner[2]
            || locked.centreY() < inner[1]
            || locked.centreY() > inner[3]) {
          model.job.logWarning(
              locked.name
                  + " is locked and stays outside "
                  + can.name
                  + ". Locked parts do not follow the can rule.");
        }
      }
      model.job.logInfo(
          "RF can " + can.name + " holds all " + plan.members().size() + " of its unlocked parts.");
    }
    return true;
  }

  static Set<String> usedCans(RfPlacementModel model) {
    Set<String> names = new HashSet<>();
    for (Part part : model.parts) {
      if (part.host != null && part.placed) {
        names.add(part.host.name);
      }
    }
    return names;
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

  static boolean isCan(RoutingJob job, Component part) {
    return RfPartKind.isCan(
        part.name, RfPlacementModel.footprintOf(job, part), RfPlacementModel.valueOf(job, part));
  }
}
