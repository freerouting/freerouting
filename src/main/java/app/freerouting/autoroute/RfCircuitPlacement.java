package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPlacementModel.Group;
import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Pad;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.autoroute.RfPlacementModel.State;
import app.freerouting.autoroute.RfPlacementModel.Term;
import app.freerouting.autoroute.decoupling.CapacitorCandidate;
import app.freerouting.autoroute.decoupling.DecouplingIdentifier;
import app.freerouting.autoroute.decoupling.Verdict;
import app.freerouting.core.RoutingJob;
import app.freerouting.util.TextManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Connection-driven placement. Each part starts at the legal place nearest to the centre of the
 * parts it is connected to. A seeded search with a fixed number of steps then lowers the weighted
 * shortest-tree length, keeps RF chains in order, keeps RF input and output apart, and holds
 * decoupling capacitors and thermistors next to the part they serve. A step is judged only by the
 * parts it moves, so one part that could not be placed does not block the others.
 */
final class RfCircuitPlacement {

  private static final double DECOUPLE_WEIGHT = 3.0;
  private static final double THERMISTOR_WEIGHT = 4.0;
  private static final double ORDER_WEIGHT = 3.0;
  private static final double APART_WEIGHT = 3.0;
  private static final double APART_MM = 10.0;
  private static final double CHAIN_TOLERANCE_MM = 1.0;
  private static final double GROUP_WEIGHT = 4.0;
  private static final double SEED_WEIGHT = 1.0;
  private static final double CROSS_PAGE = 0.25;
  private static final int STEPS_PER_PART = 3000;
  private static final int MAX_STEPS = 800_000;
  private static final int CROWD_REFRESH = 20_000;

  private RfCircuitPlacement() {}

  /** Adds the cost terms that do not depend on the page rule. */
  static void addTerms(RfPlacementModel model) {
    addDecoupling(model);
    addThermistors(model);
    addChains(model);
  }

  private static void addDecoupling(RfPlacementModel model) {
    Map<Integer, Integer> identified = new HashMap<>();
    try {
      for (CapacitorCandidate candidate :
          DecouplingIdentifier.identify(model.job.board).candidates()) {
        if (candidate.verdict() == Verdict.DECOUPLING || candidate.verdict() == Verdict.REVIEW) {
          identified.put(candidate.componentId(), candidate.railNetNumber());
        }
      }
    } catch (RuntimeException e) {
      model.job.logWarning("Decoupling capacitors were found by net name only: " + e.getMessage());
    }
    Map<NetLink, Integer> used = new HashMap<>();
    for (Part part : model.parts) {
      if (!part.movable || part.pads.size() != 2 || !"capacitor".equals(part.kind)) {
        continue;
      }
      Pad rail = part.pads.get(0).ground ? part.pads.get(1) : part.pads.get(0);
      Pad ground = rail == part.pads.get(0) ? part.pads.get(1) : part.pads.get(0);
      if (!ground.ground || rail.net == null || rail.net.rf) {
        continue;
      }
      Integer known = identified.get(part.component.id);
      if (!rail.net.supply && (known == null || known != rail.net.number)) {
        continue;
      }
      List<Pad> owners = owners(rail, true);
      if (owners.isEmpty()) {
        owners = owners(rail, false);
      }
      if (owners.isEmpty()) {
        continue;
      }
      int next = used.merge(rail.net, 1, Integer::sum) - 1;
      addPadLink(model, rail, owners.get(next % owners.size()), DECOUPLE_WEIGHT);
    }
  }

  private static List<Pad> owners(Pad rail, boolean samePage) {
    List<Pad> result = new ArrayList<>();
    Set<Part> seen = new HashSet<>();
    for (Pad pad : rail.net.pads) {
      Part owner = pad.part;
      if (owner == rail.part
          || owner.pads.size() < 3
          || (samePage && !owner.page.equals(rail.part.page))) {
        continue;
      }
      if (owner.isIc() || "filter".equals(owner.kind) || "crystal".equals(owner.kind)) {
        // One pad per owner, so that every part on the rail gets a share of the capacitors.
        if (seen.add(owner)) {
          result.add(pad);
        }
      }
    }
    if (seen.size() == 1) {
      result.clear();
      for (Pad pad : rail.net.pads) {
        if (seen.contains(pad.part)) {
          result.add(pad);
        }
      }
    }
    return result;
  }

  private static void addThermistors(RfPlacementModel model) {
    for (Part part : model.parts) {
      String name = part.name.toUpperCase(Locale.ROOT);
      if (!part.movable || !name.matches("(TH|RT|NTC)\\d.*")) {
        continue;
      }
      Part best = null;
      double bestScore = -1.0;
      for (Part other : model.parts) {
        if (other == part || !other.isIc() || !other.page.equals(part.page)) {
          continue;
        }
        double score = other.pads.size();
        for (NetLink link : other.nets) {
          if (link.power) {
            score += 100.0;
          } else if (link.rf) {
            score += 20.0;
          }
        }
        if (score > bestScore) {
          bestScore = score;
          best = other;
        }
      }
      if (best != null) {
        addPartLink(model, part, best, THERMISTOR_WEIGHT, 0.0);
      }
    }
  }

  static void addPadLink(RfPlacementModel model, Pad a, Pad b, double weight) {
    Term term =
        new Term() {
          @Override
          double compute() {
            if (!a.part.placed || !b.part.placed) {
              return 0.0;
            }
            return weight
                * Math.hypot(
                    a.part.padAtX(a) - b.part.padAtX(b), a.part.padAtY(a) - b.part.padAtY(b));
          }
        };
    model.room.keepClose(a.part, b.part);
    term.parts.add(a.part);
    term.parts.add(b.part);
    model.addTerm(term);
    model
        .links
        .computeIfAbsent(a.part, _ -> new ArrayList<>())
        .add(new double[] {b.part.index, b.index, weight});
    model
        .links
        .computeIfAbsent(b.part, _ -> new ArrayList<>())
        .add(new double[] {a.part.index, a.index, weight});
  }

  private static void addPartLink(
      RfPlacementModel model, Part a, Part b, double weight, double free) {
    Term term =
        new Term() {
          @Override
          double compute() {
            if (!a.placed || !b.placed) {
              return 0.0;
            }
            double d = Math.hypot(a.centreX() - b.centreX(), a.centreY() - b.centreY());
            return weight * Math.max(0.0, d - free);
          }
        };
    term.parts.add(a);
    term.parts.add(b);
    model.addTerm(term);
    if (free == 0.0) {
      model.room.keepClose(a, b);
      model
          .links
          .computeIfAbsent(a, _ -> new ArrayList<>())
          .add(new double[] {b.index, -1, weight});
      model
          .links
          .computeIfAbsent(b, _ -> new ArrayList<>())
          .add(new double[] {a.index, -1, weight});
    }
  }

  /** Keeps a part within the radius of its page. */
  static void addGroupTerm(RfPlacementModel model, Part part, Group group) {
    Part main = group.main;
    if (main != part) {
      addPartLink(model, part, main, GROUP_WEIGHT, group.radius);
    }
  }

  private static boolean series(Part part) {
    return part.pads.size() == 2
        && part.pads.get(0).net != null
        && part.pads.get(1).net != null
        && part.pads.get(0).net != part.pads.get(1).net;
  }

  private static boolean chainEnd(Part part) {
    return part.pads.size() >= 3 || "connector".equals(part.kind);
  }

  /** Finds RF chains by following series parts from one active part or connector to another. */
  static List<List<Part>> chains(RfPlacementModel model) {
    List<List<Part>> result = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (Part start : model.parts) {
      if (!chainEnd(start)) {
        continue;
      }
      for (NetLink first : start.nets) {
        if (!first.rf) {
          continue;
        }
        Map<Part, Part> previous = new HashMap<>();
        Set<NetLink> visited = new HashSet<>();
        List<NetLink> frontier = new ArrayList<>();
        final Map<NetLink, Part> via = new HashMap<>();
        previous.put(start, start);
        visited.add(first);
        frontier.add(first);
        via.put(first, start);
        Part end = null;
        for (int i = 0; i < frontier.size() && end == null; i++) {
          NetLink link = frontier.get(i);
          Part from = via.get(link);
          for (Part next : link.parts) {
            if (previous.containsKey(next)) {
              continue;
            }
            if (chainEnd(next)) {
              previous.put(next, from);
              end = next;
              break;
            }
            if (series(next)) {
              NetLink other =
                  next.pads.get(0).net == link ? next.pads.get(1).net : next.pads.get(0).net;
              if (other.supply || other.parts.size() > 8 || !visited.add(other)) {
                continue;
              }
              previous.put(next, from);
              via.put(other, next);
              frontier.add(other);
            }
          }
        }
        if (end == null) {
          continue;
        }
        List<Part> queue = new ArrayList<>();
        queue.add(end);
        for (Part at = previous.get(end); at != start; at = previous.get(at)) {
          queue.add(0, at);
        }
        queue.add(0, start);
        if (queue.size() >= 3) {
          List<String> key = new ArrayList<>();
          for (Part part : queue) {
            key.add(part.name);
          }
          key.sort(null);
          if (seen.add(String.join(",", key))) {
            result.add(queue);
          }
        }
      }
    }
    return result;
  }

  private static void addChains(RfPlacementModel model) {
    Map<Part, List<Part>> neighbours = new LinkedHashMap<>();
    for (List<Part> chain : chains(model)) {
      Part first = chain.get(0);
      Part last = chain.get(chain.size() - 1);
      neighbours.computeIfAbsent(first, _ -> new ArrayList<>()).add(chain.get(1));
      neighbours.computeIfAbsent(last, _ -> new ArrayList<>()).add(chain.get(chain.size() - 2));
      Term term =
          new Term() {
            @Override
            double compute() {
              if (!first.placed || !last.placed) {
                return 0.0;
              }
              double ax = last.centreX() - first.centreX();
              double ay = last.centreY() - first.centreY();
              double length = Math.hypot(ax, ay);
              if (length < 1.0e-6) {
                return 0.0;
              }
              double penalty = 0.0;
              double reached = 0.0;
              for (int i = 1; i < chain.size(); i++) {
                Part part = chain.get(i);
                if (!part.placed) {
                  continue;
                }
                double along =
                    ((part.centreX() - first.centreX()) * ax
                            + (part.centreY() - first.centreY()) * ay)
                        / length;
                if (along < reached) {
                  penalty += reached - along;
                }
                reached = Math.max(reached, along);
              }
              return ORDER_WEIGHT * penalty;
            }
          };
      term.parts.addAll(chain);
      model.addTerm(term);
    }
    for (Map.Entry<Part, List<Part>> entry : neighbours.entrySet()) {
      List<Part> ends = entry.getValue();
      if (!entry.getKey().isIc() || ends.size() != 2 || ends.get(0) == ends.get(1)) {
        continue;
      }
      addApart(model, ends.get(0), ends.get(1));
    }
    if (neighbours.isEmpty()) {
      Part in = null;
      Part out = null;
      for (NetLink link : model.nets) {
        if (!link.rf) {
          continue;
        }
        for (Part part : link.parts) {
          if (in == null && link.name.matches(".*RF[_-]?IN.*")) {
            in = part;
          } else if (out == null && link.name.matches(".*RF[_-]?OUT.*") && part != in) {
            out = part;
          }
        }
      }
      if (in != null && out != null && in != out) {
        addApart(model, in, out);
      }
    }
  }

  /** Reports RF chains whose parts do not follow the signal order between their two ends. */
  static void reportChains(RfPlacementModel model) {
    int total = 0;
    int disordered = 0;
    for (List<Part> chain : chains(model)) {
      if (chain.stream().anyMatch(p -> !p.placed)) {
        continue;
      }
      total++;
      Part first = chain.get(0);
      Part last = chain.get(chain.size() - 1);
      double ax = last.centreX() - first.centreX();
      double ay = last.centreY() - first.centreY();
      double span = Math.hypot(ax, ay);
      double length = 0.0;
      double reached = 0.0;
      double back = 0.0;
      List<String> names = new ArrayList<>();
      for (int i = 0; i < chain.size(); i++) {
        Part part = chain.get(i);
        names.add(part.name);
        if (i > 0) {
          Part before = chain.get(i - 1);
          length +=
              Math.hypot(part.centreX() - before.centreX(), part.centreY() - before.centreY());
        }
        if (span > 1.0e-6) {
          double along =
              ((part.centreX() - first.centreX()) * ax + (part.centreY() - first.centreY()) * ay)
                  / span;
          back = Math.max(back, reached - along);
          reached = Math.max(reached, along);
        }
      }
      if (back > CHAIN_TOLERANCE_MM) {
        disordered++;
        model.job.logInfo(
            String.format(
                Locale.ROOT,
                "RF chain out of signal order: %s, length %.1f mm, %.1f mm between its ends,"
                    + " turns back %.1f mm.",
                String.join(" > ", names),
                length,
                span,
                back));
      }
    }
    if (total > 0) {
      model.job.logInfo(
          "RF chains checked: " + total + ", out of signal order: " + disordered + ".");
    }
  }

  private static void addApart(RfPlacementModel model, Part a, Part b) {
    double wanted =
        Math.min(
            APART_MM,
            0.25 * Math.min(model.bounds[2] - model.bounds[0], model.bounds[3] - model.bounds[1]));
    Term term =
        new Term() {
          @Override
          double compute() {
            if (!a.placed || !b.placed) {
              return 0.0;
            }
            double d = Math.hypot(a.centreX() - b.centreX(), a.centreY() - b.centreY());
            return APART_WEIGHT * Math.max(0.0, wanted - d);
          }
        };
    term.parts.add(a);
    term.parts.add(b);
    model.addTerm(term);
  }

  /** Weighted centre of the placed neighbours, with the total weight. Null without neighbours. */
  static double[] neighbourCentre(RfPlacementModel model, Part part) {
    double sx = 0.0;
    double sy = 0.0;
    double sum = 0.0;
    for (NetLink link : part.nets) {
      double base = link.weight / Math.sqrt(Math.max(1, link.parts.size() - 1));
      Part last = null;
      for (Pad pad : link.pads) {
        Part other = pad.part;
        if (other == part || other == last || !other.placed) {
          continue;
        }
        last = other;
        double weight = base;
        if (part.group != null && other.group != part.group) {
          weight *= CROSS_PAGE;
        }
        sx += weight * other.padAtX(pad);
        sy += weight * other.padAtY(pad);
        sum += weight;
      }
    }
    List<double[]> links = model.links.get(part);
    if (links != null) {
      for (double[] link : links) {
        Part other = model.parts.get((int) link[0]);
        if (!other.placed) {
          continue;
        }
        int pad = (int) link[1];
        sx += link[2] * (pad < 0 ? other.centreX() : other.padAtX(other.pads.get(pad)));
        sy += link[2] * (pad < 0 ? other.centreY() : other.padAtY(other.pads.get(pad)));
        sum += link[2];
      }
    }
    return sum == 0.0 ? null : new double[] {sx / sum, sy / sum, sum};
  }

  /**
   * Places the given parts one by one, always taking the part most strongly tied to what is already
   * placed. Returns the parts that found no legal place.
   */
  static List<Part> construct(RfPlacementModel model, List<Part> todo, double[] fallback) {
    List<Part> pending = new ArrayList<>(todo);
    List<Part> failed = new ArrayList<>();
    while (!pending.isEmpty()) {
      Part next = null;
      double[] target = null;
      double bestScore = Double.NEGATIVE_INFINITY;
      for (Part part : pending) {
        double[] centre = neighbourCentre(model, part);
        double score = Math.sqrt(part.area) * 0.5 + part.pads.size() * 0.1;
        if (centre != null) {
          score += 5.0 + centre[2];
        }
        if (part.group != null && part.group.main == part) {
          score += 1000.0;
        }
        if (score > bestScore) {
          bestScore = score;
          next = part;
          target = centre;
        }
      }
      pending.remove(next);
      double[] goal = goal(model, next, target, fallback);
      if (!placeBest(model, next, goal[0], goal[1])) {
        failed.add(next);
      }
    }
    return failed;
  }

  private static double[] goal(
      RfPlacementModel model, Part part, double[] target, double[] fallback) {
    Group group = part.group;
    if (group != null && group.main == part && part.host == null) {
      return new double[] {group.posX, group.posY};
    }
    if (target != null && part.hasSeed() && part.host == null) {
      target =
          new double[] {
            (target[0] * target[2] + part.seedX * SEED_WEIGHT) / (target[2] + SEED_WEIGHT),
            (target[1] * target[2] + part.seedY * SEED_WEIGHT) / (target[2] + SEED_WEIGHT)
          };
    }
    if (target == null) {
      if (part.hasSeed() && part.host == null) {
        return new double[] {part.seedX, part.seedY};
      }
      if (group != null && group.main != part && group.main.placed) {
        return new double[] {group.main.centreX(), group.main.centreY()};
      }
      if (fallback != null) {
        return fallback;
      }
      if (group != null) {
        return new double[] {group.posX, group.posY};
      }
      return new double[] {part.centreX(), part.centreY()};
    }
    if (group != null && part.host == null && group.main.placed) {
      double dx = target[0] - group.main.centreX();
      double dy = target[1] - group.main.centreY();
      double d = Math.hypot(dx, dy);
      if (d > group.radius) {
        return new double[] {
          group.main.centreX() + dx / d * group.radius, group.main.centreY() + dy / d * group.radius
        };
      }
    }
    return target;
  }

  /** Places the part near the target in the cheapest of the allowed rotations. */
  static boolean placeBest(RfPlacementModel model, Part part, double x, double y) {
    int first = part.hasSeed() ? part.seedRot : part.rot;
    int[] choices = model.choicesFrom(first);
    part.active = true;
    part.placed = true;
    part.squeezed = false;
    if (!model.placeNearest(part, x, y, choices)) {
      // Routing room is given up for this part before the part itself is given up.
      part.squeezed = model.room.factor > 0.0;
      if (!part.squeezed || !model.placeNearest(part, x, y, choices)) {
        part.squeezed = false;
        part.active = false;
        part.placed = false;
        return false;
      }
    }
    double nearest = Math.hypot(part.centreX() - x, part.centreY() - y);
    double bestCost = model.localCost(part) + 0.5 * nearest;
    double bestX = part.posX;
    double bestY = part.posY;
    int bestRot = part.rot;
    int stride = Math.max(1, choices.length / 8);
    for (int i = 0; i < choices.length; i += stride) {
      if (choices[i] == bestRot) {
        continue;
      }
      if (model.placeNearest(part, x, y, new int[] {choices[i]}, nearest + 4.0)) {
        double cost =
            model.localCost(part) + 0.5 * Math.hypot(part.centreX() - x, part.centreY() - y);
        if (cost < bestCost - 1.0e-9) {
          bestCost = cost;
          bestX = part.posX;
          bestY = part.posY;
          bestRot = choices[i];
        }
      }
    }
    model.setPose(part, bestX, bestY, bestRot);
    return true;
  }

  /** Parks parts that found no place and moves aside any placed part they now overlap. */
  static List<Part> parkFailed(RfPlacementModel model, List<Part> failed) {
    List<Part> unplaced = new ArrayList<>(failed);
    for (Part part : failed) {
      model.park(part);
    }
    for (Part parked : failed) {
      if (!parked.active) {
        continue;
      }
      for (Part other : model.parts) {
        if (!other.movable || !other.placed || other.can) {
          continue;
        }
        if (RfPlacementModel.overlaps(parked.box, other.box, 0.1) && !model.legal(other)) {
          other.active = false;
          other.placed = false;
          if (!placeBest(model, other, other.centreX(), other.centreY())) {
            model.park(other);
            unplaced.add(other);
          }
        }
      }
    }
    unplaced.sort(Comparator.comparingInt(p -> p.index));
    return unplaced;
  }

  static void reportUnplaced(RoutingJob job, List<Part> unplaced) {
    if (unplaced.isEmpty()) {
      return;
    }
    List<String> names = new ArrayList<>();
    for (Part part : unplaced) {
      names.add(part.name);
      job.logWarning(part.name + " could not be placed and stayed where it was.");
    }
    job.logWarning("Unplaced parts stayed where they were: " + String.join(", ", names) + ".");
  }

  /** Seeded improvement with a fixed step count. A timeout can only end it early. */
  static void improve(RfPlacementModel model) {
    List<Part> movable = new ArrayList<>();
    for (Part part : model.parts) {
      if (part.movable
          && part.placed
          && !part.can
          && (!part.nets.isEmpty() || !part.terms.isEmpty())) {
        movable.add(part);
      }
    }
    if (movable.isEmpty()) {
      model.job.logInfo("Circuit-following placement found no movable component.");
      return;
    }
    RoutingJob job = model.job;
    int seed =
        job.routerSettings.rf.layoutPlaceSeed == null ? 1 : job.routerSettings.rf.layoutPlaceSeed;
    Random random = new Random(seed);
    long limitNanos = timeoutNanos(job);
    long started = System.nanoTime();
    int steps = Math.min(MAX_STEPS, STEPS_PER_PART * movable.size());
    double span = Math.max(model.bounds[2] - model.bounds[0], model.bounds[3] - model.bounds[1]);
    double cost = model.totalCost();
    final double before = cost;
    double bestCost = cost;
    State best = model.save();
    int accepted = 0;
    int rotations = model.rotations.length;
    for (int step = 0; step < steps; step++) {
      if ((step & 255) == 0
          && ((job.thread != null && job.thread.isStopRequested())
              || (limitNanos > 0 && System.nanoTime() - started > limitNanos))) {
        job.logInfo(
            "Circuit-following placement stopped after "
                + step
                + " trial(s). The best placement found was kept.");
        break;
      }
      if (model.room.factor > 0.0 && step > 0 && step % CROWD_REFRESH == 0) {
        // The crowding grid is refreshed in fixed intervals, so the cost scale shifts slightly.
        cost = model.totalCost();
        bestCost = cost;
        best = model.save();
      }
      double progress = step / (double) steps;
      double temperature = 6.0 * StrictMath.pow(0.002, progress);
      double reach = Math.max(0.5, span * 0.25 * StrictMath.pow(0.02, progress));
      Part part = movable.get(random.nextInt(movable.size()));
      double oldX = part.posX;
      double oldY = part.posY;
      int oldRot = part.rot;
      int kind = random.nextInt(10);
      if (kind == 0 && movable.size() > 1) {
        Part other = movable.get(random.nextInt(movable.size()));
        if (other == part
            || other.host != part.host
            || other.group != part.group
            || other.area > 2.5 * part.area
            || part.area > 2.5 * other.area) {
          continue;
        }
        double delta = trySwap(model, part, other, temperature, random);
        if (!Double.isNaN(delta)) {
          cost += delta;
          accepted++;
        }
      } else {
        double oldCost = model.cachedLocalCost(part);
        boolean ok;
        if (kind <= 2 && rotations > 1) {
          model.setCentre(part, part.centreX(), part.centreY(), random.nextInt(rotations));
          ok = model.legal(part);
        } else if (kind <= 4) {
          double[] target = neighbourCentre(model, part);
          if (target == null) {
            continue;
          }
          double x = target[0] + (random.nextDouble() - 0.5) * reach;
          double y = target[1] + (random.nextDouble() - 0.5) * reach;
          int rot = random.nextBoolean() ? oldRot : random.nextInt(rotations);
          ok = model.placeNearest(part, x, y, new int[] {rot}, 6.0);
        } else {
          model.setPose(
              part,
              oldX + (random.nextDouble() * 2.0 - 1.0) * reach,
              oldY + (random.nextDouble() * 2.0 - 1.0) * reach,
              oldRot);
          ok = model.legal(part);
        }
        if (!ok) {
          model.setPose(part, oldX, oldY, oldRot);
          continue;
        }
        double delta = model.localCost(part) - oldCost;
        if (accept(delta, temperature, random)) {
          model.commitLocalCost(part);
          cost += delta;
          if (delta < 0.0) {
            accepted++;
          }
        } else {
          model.setPose(part, oldX, oldY, oldRot);
        }
      }
      if (cost < bestCost - 1.0e-6 && (progress > 0.5 || (step & 63) == 0)) {
        bestCost = cost;
        best = model.save();
      }
    }
    if (cost > bestCost) {
      model.restore(best);
    }
    regroup(model, movable);
    job.logInfo(
        String.format(
            Locale.ROOT,
            "Circuit-following placement accepted %d improving trial(s). Connection cost %.1f"
                + " before, %.1f after.",
            accepted,
            before,
            model.totalCost()));
  }

  /** Brings parts that drifted away from their page back next to the main part of the page. */
  private static void regroup(RfPlacementModel model, List<Part> movable) {
    for (int pass = 0; pass < 3; pass++) {
      boolean moved = false;
      for (Part part : movable) {
        Group group = part.group;
        if (group == null || group.main == part || part.host != null || !group.main.placed) {
          continue;
        }
        double dx = part.centreX() - group.main.centreX();
        double dy = part.centreY() - group.main.centreY();
        double d = Math.hypot(dx, dy);
        if (d <= group.radius) {
          continue;
        }
        double oldX = part.posX;
        double oldY = part.posY;
        int oldRot = part.rot;
        boolean oldSqueezed = part.squeezed;
        double oldCost = model.localCost(part);
        double reach = group.radius * 0.7 / d;
        if (placeBest(
                model, part, group.main.centreX() + dx * reach, group.main.centreY() + dy * reach)
            && model.localCost(part) < oldCost - 1.0e-6) {
          moved = true;
        } else {
          part.active = true;
          part.placed = true;
          part.squeezed = oldSqueezed;
          model.setPose(part, oldX, oldY, oldRot);
        }
      }
      if (!moved) {
        return;
      }
    }
  }

  private static boolean accept(double delta, double temperature, Random random) {
    return delta < 0.0 || random.nextDouble() < StrictMath.exp(-delta / temperature);
  }

  private static double trySwap(
      RfPlacementModel model, Part a, Part b, double temperature, Random random) {
    final double ax = a.posX;
    final double ay = a.posY;
    final double bx = b.posX;
    final double by = b.posY;
    double acx = a.centreX();
    double acy = a.centreY();
    double oldCost = pairCost(model, a, b, true);
    model.setCentre(a, b.centreX(), b.centreY(), a.rot);
    model.setCentre(b, acx, acy, b.rot);
    if (model.legal(a) && model.legal(b)) {
      double delta = pairCost(model, a, b, false) - oldCost;
      if (accept(delta, temperature, random)) {
        model.commitLocalCost(a);
        model.commitLocalCost(b);
        return delta;
      }
    }
    model.setPose(a, ax, ay, a.rot);
    model.setPose(b, bx, by, b.rot);
    return Double.NaN;
  }

  private static double pairCost(RfPlacementModel model, Part a, Part b, boolean cached) {
    double total = cached ? model.cachedLocalCost(a) : model.localCost(a);
    for (NetLink link : b.nets) {
      if (!a.nets.contains(link)) {
        total += cached ? link.cost : link.weight * model.netLength(link);
      }
    }
    for (Term term : b.terms) {
      if (!a.terms.contains(term)) {
        total += cached ? term.cost : term.compute();
      }
    }
    return total;
  }

  private static long timeoutNanos(RoutingJob job) {
    String text = job.routerSettings.rf.layoutPlaceTimeout;
    if (text == null || text.isBlank()) {
      return 0L;
    }
    Long seconds = TextManager.parseTimespanString(text);
    if (seconds == null) {
      job.logWarning("Ignored router.rf.layout_place_timeout: '" + text + "' is not HH:MM:SS.");
      return 0L;
    }
    return Math.max(0L, Math.min(seconds, 86_400L * 365)) * 1_000_000_000L;
  }
}
