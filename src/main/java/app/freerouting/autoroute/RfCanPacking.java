package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPagePlacement.CanPlan;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.autoroute.RfPlacementModel.State;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * Fallback search for places of several RF cans around the locked parts, and the explanation given
 * when a can finds no place.
 */
final class RfCanPacking {

  private static final int NODE_LIMIT = 4000;
  private static final int BRANCH = 12;
  private static final double EPS = 1.0e-3;
  private static final int SCAN = 80;

  private final RfPlacementModel model;
  private final List<CanPlan> movable = new ArrayList<>();
  private final List<CanPlan> fixed = new ArrayList<>();
  private final List<CanPlan> current = new ArrayList<>();
  private List<CanPlan> best = new ArrayList<>();
  private State bestState;
  private int nodes;

  private RfCanPacking(RfPlacementModel model) {
    this.model = model;
  }

  /** Tries to fit the cans with a bounded backtracking search. Leaves the best result in place. */
  static List<CanPlan> pack(RfPlacementModel model, List<CanPlan> plans) {
    RfCanPacking search = new RfCanPacking(model);
    for (CanPlan plan : plans) {
      if (plan.can().movable) {
        search.movable.add(plan);
      } else if (plan.can().placed) {
        search.fixed.add(plan);
      }
    }
    search.bestState = model.save();
    search.search(0);
    model.restore(search.bestState);
    for (CanPlan plan : search.movable) {
      if (!search.best.contains(plan)) {
        model.park(plan.can());
        if (plan.can().active && !model.legal(plan.can())) {
          // A can parked on the board would overlap. Keep the caller's earlier result instead.
          return List.of();
        }
      }
    }
    List<CanPlan> result = new ArrayList<>(search.fixed);
    result.addAll(search.best);
    return result;
  }

  private void search(int index) {
    if (current.size() > best.size()) {
      best = new ArrayList<>(current);
      bestState = model.save();
    }
    if (index == movable.size()
        || best.size() == movable.size()
        || current.size() + movable.size() - index <= best.size()
        || nodes > NODE_LIMIT) {
      return;
    }
    CanPlan plan = movable.get(index);
    Part can = plan.can();
    for (double[] spot : candidates(can)) {
      nodes++;
      model.setCentre(can, spot[0], spot[1], (int) spot[2]);
      can.active = true;
      can.placed = true;
      current.add(plan);
      search(index + 1);
      current.remove(current.size() - 1);
      can.active = false;
      can.placed = false;
      if (best.size() == movable.size() || nodes > NODE_LIMIT) {
        return;
      }
    }
    search(index + 1);
  }

  /** Legal places flush against board edges and obstacles, lowest and leftmost first. */
  private List<double[]> candidates(Part can) {
    List<double[]> blockers = new ArrayList<>(model.obstacles);
    for (Part part : model.parts) {
      if (part.active && part != can) {
        blockers.add(part.box);
      }
    }
    List<double[]> result = new ArrayList<>();
    double gap = RfPlacementModel.GAP_MM + EPS;
    double edge = model.clearance + EPS;
    double[] b = model.bounds;
    for (int rot : RfPagePlacement.canRotations(model, can)) {
      double[] local = can.boxes[rot];
      double hw = (local[2] - local[0]) / 2.0;
      double hh = (local[3] - local[1]) / 2.0;
      TreeSet<Double> xs = new TreeSet<>();
      TreeSet<Double> ys = new TreeSet<>();
      xs.add(b[0] + edge + hw);
      xs.add(b[2] - edge - hw);
      ys.add(b[1] + edge + hh);
      ys.add(b[3] - edge - hh);
      for (double[] o : blockers) {
        xs.add(o[2] + gap + hw);
        xs.add(o[0] - gap - hw);
        ys.add(o[3] + gap + hh);
        ys.add(o[1] - gap - hh);
      }
      List<double[]> found = new ArrayList<>();
      for (double x : xs) {
        if (x - hw < b[0] || x + hw > b[2]) {
          continue;
        }
        for (double y : ys) {
          if (y - hh < b[1] || y + hh > b[3]) {
            continue;
          }
          model.setCentre(can, x, y, rot);
          if (model.legal(can)) {
            found.add(new double[] {x, y, rot});
          }
        }
      }
      // Keep places that are not dominated by another place further down and left.
      for (double[] spot : found) {
        boolean dominated = false;
        for (double[] other : found) {
          if (other != spot && other[0] <= spot[0] && other[1] <= spot[1]) {
            dominated = true;
            break;
          }
        }
        if (!dominated) {
          result.add(spot);
        }
      }
    }
    return result.size() > BRANCH ? result.subList(0, BRANCH) : result;
  }

  /** Names the locked parts in the way of {@code can} and how much space is missing. */
  static String explain(RfPlacementModel model, Part can, List<CanPlan> plans) {
    String local = explainLocal(model, can);
    List<Part> cans = new ArrayList<>();
    List<Part> hidden = new ArrayList<>();
    for (CanPlan plan : plans) {
      if (plan.can().movable) {
        cans.add(plan.can());
      }
    }
    for (Part part : model.parts) {
      if (part.movable && part.active) {
        hidden.add(part);
        part.active = false;
      }
    }
    try {
      StringBuilder text = new StringBuilder(local);
      List<String> single = new ArrayList<>();
      for (Part other : model.parts) {
        if (other.movable || !other.active || cans.size() < 2) {
          continue;
        }
        other.active = false;
        if (fits(model, cans, 1.0)) {
          single.add(other.name);
        }
        other.active = true;
      }
      if (!single.isEmpty()) {
        text.append(" All cans would fit without any one of: ")
            .append(String.join(", ", single))
            .append('.');
      }
      double low = 0.3;
      double high = 1.0;
      if (fits(model, cans, low)) {
        for (int i = 0; i < 7; i++) {
          double mid = (low + high) / 2.0;
          if (fits(model, cans, mid)) {
            low = mid;
          } else {
            high = mid;
          }
        }
        double[] box = can.boxes[can.rot];
        double side = Math.max(box[2] - box[0], box[3] - box[1]);
        text.append(
            String.format(
                Locale.ROOT,
                " Around the locked parts, all %d can(s) would fit at %.0f%% of their size, so"
                    + " about %.1f mm per side is missing.",
                cans.size(),
                low * 100.0,
                side * (1.0 - low)));
      }
      return text.toString();
    } finally {
      for (Part part : hidden) {
        part.active = true;
      }
    }
  }

  private static boolean fits(RfPlacementModel model, List<Part> cans, double scale) {
    List<double[]> blockers = new ArrayList<>(model.obstacles);
    for (Part part : model.parts) {
      if (part.active) {
        blockers.addAll(part.fixedBoxes == null ? List.<double[]>of(part.box) : part.fixedBoxes);
      }
    }
    return fit(model, cans, 0, scale, blockers, new int[] {200});
  }

  private static boolean fit(
      RfPlacementModel model,
      List<Part> cans,
      int index,
      double scale,
      List<double[]> blockers,
      int[] budget) {
    if (index == cans.size()) {
      return true;
    }
    if (budget[0]-- <= 0) {
      return false;
    }
    Part can = cans.get(index);
    double[] local = can.boxes[can.rot];
    double w = (local[2] - local[0]) * scale;
    double h = (local[3] - local[1]) * scale;
    double gap = RfPlacementModel.GAP_MM + EPS;
    double edge = model.clearance + EPS;
    double[] b = model.bounds;
    TreeSet<Double> xs = new TreeSet<>(List.of(b[0] + edge, b[2] - edge - w));
    TreeSet<Double> ys = new TreeSet<>(List.of(b[1] + edge, b[3] - edge - h));
    for (double[] o : blockers) {
      xs.add(o[2] + gap);
      xs.add(o[0] - gap - w);
      ys.add(o[3] + gap);
      ys.add(o[1] - gap - h);
    }
    double lowest = Double.POSITIVE_INFINITY;
    for (double x : xs) {
      for (double y : ys) {
        if (y >= lowest) {
          break;
        }
        double[] box = {x, y, x + w, y + h};
        boolean free = true;
        for (double[] o : blockers) {
          if (RfPlacementModel.overlaps(box, o, RfPlacementModel.GAP_MM)) {
            free = false;
            break;
          }
        }
        if (!free || !model.insideBoard(box)) {
          continue;
        }
        lowest = y;
        blockers.add(box);
        boolean done = fit(model, cans, index + 1, scale, blockers, budget);
        blockers.remove(blockers.size() - 1);
        if (done) {
          return true;
        }
        break;
      }
    }
    return false;
  }

  private static String explainLocal(RfPlacementModel model, Part can) {
    double[] b = model.bounds;
    double[] local = can.boxes[can.rot];
    double width = local[2] - local[0];
    double height = local[3] - local[1];
    double boardWidth = b[2] - b[0] - 2 * model.clearance;
    double boardHeight = b[3] - b[1] - 2 * model.clearance;
    String head =
        String.format(Locale.ROOT, "RF can %s needs %.1f x %.1f mm.", can.name, width, height);
    if (width > boardWidth || height > boardHeight) {
      return head
          + String.format(
              Locale.ROOT,
              " The board is %.1f mm too narrow and %.1f mm too short for it.",
              Math.max(0.0, width - boardWidth),
              Math.max(0.0, height - boardHeight));
    }
    double[] bestBox = null;
    double bestCost = Double.POSITIVE_INFINITY;
    for (int i = 0; i <= SCAN; i++) {
      for (int j = 0; j <= SCAN; j++) {
        double x = b[0] + model.clearance + EPS + (boardWidth - width - 2 * EPS) * i / SCAN;
        double y = b[1] + model.clearance + EPS + (boardHeight - height - 2 * EPS) * j / SCAN;
        double[] box = {x, y, x + width, y + height};
        double cost = 0.0;
        for (Part other : model.parts) {
          if (blocks(can, other)) {
            cost += overlap(box, other.box) * (other.movable ? 4.0 : 1.0);
          }
        }
        for (double[] o : model.obstacles) {
          cost += overlap(box, o) * 4.0;
        }
        if (cost < bestCost && model.insideBoard(box)) {
          bestCost = cost;
          bestBox = box;
        }
      }
    }
    if (bestBox == null) {
      return head + " It does not fit inside the board outline.";
    }
    List<String> locked = new ArrayList<>();
    List<String> others = new ArrayList<>();
    double covered = 0.0;
    for (Part other : model.parts) {
      if (!blocks(can, other)) {
        continue;
      }
      double area = overlap(bestBox, other.box);
      if (area <= 0.0) {
        continue;
      }
      covered += area;
      (other.movable ? others : locked).add(other.name);
    }
    StringBuilder text = new StringBuilder(head);
    if (!locked.isEmpty()) {
      text.append(" Locked parts in the way at the least blocked place: ")
          .append(String.join(", ", locked))
          .append('.');
    }
    if (!others.isEmpty()) {
      text.append(" Already placed there: ").append(String.join(", ", others)).append('.');
    }
    if (covered > 0.0) {
      text.append(String.format(Locale.ROOT, " %.0f mm2 of space are missing there.", covered));
    } else {
      text.append(" A keepout or the gap between parts blocks it.");
    }
    return text.toString();
  }

  private static boolean blocks(Part can, Part other) {
    return other != can
        && other.active
        && (other.front == can.front || other.through || can.through);
  }

  private static double overlap(double[] a, double[] b) {
    double w = Math.min(a[2], b[2]) - Math.max(a[0], b[0]);
    double h = Math.min(a[3], b[3]) - Math.max(a[1], b[1]);
    return w > 0.0 && h > 0.0 ? w * h : 0.0;
  }
}
