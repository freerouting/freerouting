package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPlacementModel.Group;
import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.autoroute.RfPlacementModel.State;
import app.freerouting.autoroute.RfPlacementModel.Term;
import app.freerouting.core.RoutingJob;
import app.freerouting.settings.PlacementEffort;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Iterative improvement of a legal layout. Several starting layouts are improved by seeded
 * annealing with a fixed number of steps. The best legal layout is always kept. Thorough effort
 * then learns from short routing passes. The score is a cost, so lower is better.
 */
final class RfPlacementSearch {

  // Steps between refreshes of the crowding grid and of network suggestions.
  private static final int CROWD_REFRESH = 20_000;
  private static final int NETWORK_REFRESH = 50_000;
  // Progress lines per search.
  private static final int CURVE_POINTS = 10;
  // Connections tried in one short routing pass, which bounds its running time.
  private static final int PROBE_CONNECTIONS = 400;
  // One missing connection costs as much as 40 mm of extra connection length.
  private static final double MISSING_COST = 40.0;
  // Routing rounds without improvement before the rounds end.
  private static final int PATIENCE = 2;

  /** A layout with the changes that led to it. */
  static final class Layout {
    final String origin;
    State state;
    double score;
    int unplaced;
    final Map<String, Long> kept = new LinkedHashMap<>();
    RfPlacementProbe.Result probe;
    double rfBonus;

    Layout(String origin) {
      this.origin = origin;
    }

    double total() {
      return score - rfBonus + (probe == null ? 0.0 : MISSING_COST * probe.missing());
    }
  }

  private final RfPlacementModel model;
  private final RoutingJob job;
  private final RfPlacementNetworks networks;
  private final RfPlacementStats stats = new RfPlacementStats();
  private final Random random;
  private final Random networkRandom;
  private final long limitNanos;
  private final long started = System.nanoTime();
  private final double span;
  private final int quarter;
  private int round;
  private List<Part> movable = List.of();
  private List<Part> focus = List.of();
  private Map<String, Long> kept;
  private double cost;
  private double shown = Double.POSITIVE_INFINITY;

  RfPlacementSearch(RfPlacementModel model, RfPlacementNetworks networks) {
    this.model = model;
    this.job = model.job;
    this.networks = networks;
    Integer seed = job.routerSettings.rf.layoutPlaceSeed;
    long value = seed == null ? 1 : seed;
    random = new Random(value);
    networkRandom = new Random(value * 31L + 17L);
    limitNanos = RfCircuitPlacement.timeoutNanos(job);
    span = Math.max(model.bounds[2] - model.bounds[0], model.bounds[3] - model.bounds[1]);
    quarter = Math.max(1, model.rotations.length / 4);
    networks.attach(model, stats);
    job.placementStats = stats;
  }

  static PlacementEffort effort(RoutingJob job) {
    PlacementEffort effort = job.routerSettings.rf.layoutEffort;
    return effort == null ? PlacementEffort.NORMAL : effort;
  }

  boolean stopped() {
    if (!stats.stopped
        && ((job.thread != null
                && (job.thread.isStopRequested() || job.thread.isStopAutoRouterRequested()))
            || (limitNanos > 0 && System.nanoTime() - started > limitNanos))) {
      stats.stopped = true;
      job.logInfo(
          "Circuit-following placement stopped after "
              + stats.steps
              + " trial(s). The best placement found was kept.");
    }
    return stats.stopped;
  }

  /** Records the current layout as a starting layout. */
  Layout capture(String origin) {
    Layout layout = new Layout(origin);
    store(layout);
    return layout;
  }

  private void store(Layout layout) {
    layout.state = model.save();
    layout.score = model.totalCost();
    layout.unplaced = 0;
    for (Part part : model.parts) {
      if (part.movable && !part.can && !part.placed) {
        layout.unplaced++;
      }
    }
  }

  private static boolean better(Layout a, Layout b) {
    if (a.unplaced != b.unplaced) {
      return a.unplaced < b.unplaced;
    }
    return a.total() < b.total() - 1.0e-6;
  }

  /**
   * Improves the starting layouts. The first one is the plain rule-based layout. {@code
   * fromNetwork} maps starting layouts to the network that suggested them.
   */
  void run(List<Layout> starts, Map<Layout, String> fromNetwork) {
    PlacementEffort effort = effort(job);
    Layout first = starts.get(0);
    model.restore(first.state);
    collect();
    stats.firstScore = first.score;
    shown = first.score;
    point(first.score, "first layout");
    for (String name : fromNetwork.values()) {
      stats.row(name).tried++;
    }
    if (movable.isEmpty()) {
      job.logInfo("Circuit-following placement found no movable component.");
      finish(first);
      return;
    }
    int budget = effort.steps(movable.size());
    int rounds = effort.routingRounds();
    int searchBudget = rounds > 0 ? budget * 3 / 5 : budget;
    int perStart =
        starts.size() == 1
            ? (networks.rfScoring ? searchBudget * 3 / 5 : searchBudget)
            : searchBudget * 3 / 4 / starts.size();
    job.logInfo(
        String.format(
            Locale.ROOT,
            "Placement effort %s: %d steps from %d starting layout(s), up to %d routing"
                + " round(s). Lower scores are better.",
            effort,
            budget,
            starts.size(),
            rounds));
    List<Layout> results = new ArrayList<>();
    Layout best = first;
    for (Layout start : starts) {
      if (stopped()) {
        break;
      }
      round++;
      Layout result = anneal(start, perStart, 6.0, 0.25);
      results.add(result);
      job.logInfo(
          String.format(
              Locale.ROOT,
              "Placement start '%s': score %.1f before, %.1f after.",
              start.origin,
              start.score,
              result.score));
      if (better(result, best)) {
        best = result;
      }
      shown = best.score;
      point(best.score, "round " + round);
    }
    results.sort((a, b) -> better(a, b) ? -1 : better(b, a) ? 1 : 0);
    int polish = searchBudget - perStart * starts.size();
    if (networks.rfScoring && results.size() == 1 && !stopped()) {
      // The RF score needs a second layout to choose from.
      round++;
      polish = searchBudget / 5;
      Layout other = anneal(best, polish, 3.0, 0.15);
      results.add(other);
      if (better(other, best)) {
        best = other;
      }
      shown = best.score;
      point(best.score, "round " + round);
    }
    if (polish > 0 && !stopped()) {
      round++;
      Layout polished = anneal(best, polish, 1.5, 0.08);
      if (better(polished, best)) {
        if (!results.isEmpty() && results.get(0) == best) {
          results.set(0, polished);
        }
        best = polished;
      }
      shown = best.score;
      point(best.score, "round " + round);
    }
    if (!stopped() && (rounds > 0 || networks.rfScoring)) {
      RfPlacementProbe probe =
          new RfPlacementProbe(model, networks, stats, PROBE_CONNECTIONS, this::stopped);
      best = choose(probe, best, results, rounds > 0);
      if (rounds > 0 && best.probe != null) {
        best = learn(probe, best, rounds, (budget - searchBudget) / rounds);
        best = spendRest(probe, best, (int) (budget - stats.steps));
      }
    }
    for (Map.Entry<Layout, String> entry : fromNetwork.entrySet()) {
      if (entry.getKey().origin.equals(best.origin)) {
        stats.row(entry.getValue()).accepted++;
        best.kept.merge(entry.getValue(), 1L, Long::sum);
      }
    }
    finish(best);
  }

  private void finish(Layout best) {
    model.restore(best.state);
    stats.finalScore = best.score;
    for (Map.Entry<String, Long> entry : best.kept.entrySet()) {
      stats.row(entry.getKey()).kept = entry.getValue();
    }
    point(best.score, "final");
    for (String line : stats.table()) {
      job.logInfo(line);
    }
    if (networks.rfScoring) {
      job.logInfo(
          "RF scores outside the training range of the network: " + stats.outsideRange + ".");
      job.logInfo(
          "RF chains not scored because they were not routed: " + stats.unroutedChains + ".");
    }
    job.logInfo(
        String.format(
            Locale.ROOT,
            "Placement final: score %.1f after the first layout, %.1f at the end, from start"
                + " '%s', %d steps, %d routing round(s).",
            stats.firstScore,
            stats.finalScore,
            best.origin,
            stats.steps,
            stats.routingRounds));
  }

  private void point(double score, String phase) {
    stats.curve.add(new RfPlacementStats.Point(round, stats.steps, score, phase));
    job.logInfo(
        String.format(
            Locale.ROOT,
            "Placement progress: round=%d; step=%d; score=%.1f; missing=%s; networks=%s;"
                + " phase=%s",
            round,
            stats.steps,
            score,
            stats.missing < 0 ? "n/a" : String.valueOf(stats.missing),
            stats.networks(),
            phase));
  }

  /** Chooses among the best layouts with routing and RF feedback. */
  private Layout choose(
      RfPlacementProbe probe, Layout best, List<Layout> results, boolean everything) {
    model.restore(best.state);
    best.probe = probe.run(everything);
    if (best.probe == null) {
      return best;
    }
    report(best, everything);
    Layout chosen = best;
    int compared = 0;
    for (Layout other : results) {
      if (other == best || other.unplaced > best.unplaced || compared >= 2) {
        continue;
      }
      compared++;
      model.restore(other.state);
      other.probe = probe.run(everything);
      if (other.probe == null) {
        break;
      }
      report(other, everything);
      if (judge(probe, other, chosen)) {
        chosen = other;
      }
    }
    if (everything) {
      stats.missing = chosen.probe.missing();
    }
    shown = chosen.score;
    point(chosen.score, "routing check");
    return chosen;
  }

  private void report(Layout layout, boolean everything) {
    if (everything) {
      stats.missing = layout.probe.missing();
      job.logInfo(
          String.format(
              Locale.ROOT,
              "Placement routing check of '%s': %d connection(s) missing after %d attempt(s).",
              layout.origin,
              layout.probe.missing(),
              layout.probe.tried()));
    }
  }

  private boolean judge(RfPlacementProbe probe, Layout candidate, Layout reference) {
    RfPlacementProbe.RfGain gain = probe.compare(candidate.probe, reference.probe);
    stats.row(RfPlacementStats.RF_NET).accepted += gain.accepted();
    candidate.rfBonus = reference.rfBonus + gain.bonus();
    boolean keep = !gain.vetoed() && better(candidate, reference);
    job.logInfo(
        String.format(
            Locale.ROOT,
            "Placement choice: candidate %.1f (layout %.1f, missing %d, RF bonus %.1f) against"
                + " %.1f: %s.",
            candidate.total(),
            candidate.score,
            candidate.probe.missing(),
            gain.bonus(),
            reference.total(),
            keep ? "kept" : "refused"));
    if (keep && gain.accepted() > 0) {
      candidate.kept.put(RfPlacementStats.RF_NET, (long) gain.accepted());
    }
    return keep;
  }

  private Layout learn(RfPlacementProbe probe, Layout best, int rounds, int steps) {
    int stale = 0;
    for (int i = 0; i < rounds && stale < PATIENCE && !stopped(); i++) {
      if (best.probe.missing() == 0) {
        break;
      }
      round++;
      stats.routingRounds++;
      for (double[] gap : best.probe.gaps()) {
        model.room.learn(gap[0], gap[1], gap[2], gap[3]);
      }
      model.restore(best.state);
      collect();
      List<Part> crowded = new ArrayList<>();
      for (Part part : movable) {
        if (model.room.learnedAt(part.centreX(), part.centreY()) > 0.0) {
          crowded.add(part);
        }
      }
      focus = crowded;
      model.room.steer(true);
      Layout candidate = anneal(best, steps, 2.0, 0.1);
      model.room.steer(false);
      store(candidate);
      focus = List.of();
      if (stopped()) {
        break;
      }
      candidate.probe = probe.run(true);
      if (candidate.probe == null) {
        break;
      }
      report(candidate, true);
      if (judge(probe, candidate, best)) {
        best = candidate;
        stale = 0;
      } else {
        stale++;
      }
      stats.missing = best.probe.missing();
      shown = best.score;
      point(best.score, "routing round " + stats.routingRounds);
    }
    return best;
  }

  /** Uses the steps left when learning ended early, so that every run does the same work. */
  private Layout spendRest(RfPlacementProbe probe, Layout best, int steps) {
    if (steps <= 0 || stopped()) {
      return best;
    }
    round++;
    Layout candidate = anneal(best, steps, 1.5, 0.08);
    if (!stopped()) {
      candidate.probe = probe.run(true);
      if (candidate.probe != null) {
        report(candidate, true);
        if (judge(probe, candidate, best)) {
          best = candidate;
        }
      }
    }
    stats.missing = best.probe.missing();
    shown = best.score;
    point(best.score, "final check");
    return best;
  }

  private void collect() {
    List<Part> list = new ArrayList<>();
    for (Part part : model.parts) {
      if (part.movable
          && part.placed
          && !part.can
          && (!part.nets.isEmpty() || !part.terms.isEmpty())) {
        list.add(part);
      }
    }
    movable = list;
  }

  /** Improves the current layout without other starts. Used by tests. */
  RfPlacementStats improveOnly(int steps) {
    Layout first = capture("given");
    collect();
    stats.firstScore = first.score;
    point(first.score, "first layout");
    round++;
    Layout result = movable.isEmpty() ? first : anneal(first, steps, 6.0, 0.25);
    finish(better(result, first) ? result : first);
    return stats;
  }

  private Layout anneal(Layout start, int steps, double heat, double reachShare) {
    model.restore(start.state);
    collect();
    Layout result = new Layout(start.origin);
    result.kept.putAll(start.kept);
    if (movable.isEmpty() || steps <= 0) {
      store(result);
      return result;
    }
    kept = new LinkedHashMap<>(start.kept);
    cost = model.totalCost();
    double bestCost = cost;
    State best = model.save();
    Map<String, Long> bestKept = new LinkedHashMap<>(kept);
    int every = Math.max(1, steps / CURVE_POINTS);
    for (int step = 0; step < steps; step++) {
      if ((step & 255) == 0 && stopped()) {
        break;
      }
      if (step % NETWORK_REFRESH == 0) {
        for (RfPlacementNetworks.Source source : networks.sources) {
          source.refresh(movable, networkRandom);
        }
      }
      if (step > 0 && step % CROWD_REFRESH == 0) {
        // Compare both layouts on the same refreshed crowding grid.
        State now = model.save();
        model.restore(best);
        double bestNow = model.totalCost();
        model.restore(now);
        cost = model.totalCost();
        if (cost <= bestNow) {
          best = now;
          bestKept = new LinkedHashMap<>(kept);
        } else {
          model.restore(best);
          kept = new LinkedHashMap<>(bestKept);
          cost = model.totalCost();
        }
        bestCost = cost;
      }
      if (step > 0 && step % every == 0) {
        point(Math.min(shown, Math.min(bestCost, cost)), "search");
      }
      stats.steps++;
      double progress = step / (double) steps;
      double temperature = heat * StrictMath.pow(0.002, progress);
      double reach = Math.max(0.5, span * reachShare * StrictMath.pow(0.02, progress));
      trial(temperature, reach, progress);
      if (cost < bestCost - 1.0e-6 && (progress > 0.5 || (step & 63) == 0)) {
        bestCost = cost;
        best = model.save();
        bestKept = new LinkedHashMap<>(kept);
      }
    }
    if (cost > bestCost) {
      model.restore(best);
      kept = bestKept;
    }
    RfCircuitPlacement.regroup(model, movable);
    store(result);
    result.kept.putAll(kept);
    return result;
  }

  private void trial(double temperature, double reach, double progress) {
    List<Part> pool = !focus.isEmpty() && random.nextBoolean() ? focus : movable;
    Part part = pool.get(random.nextInt(pool.size()));
    int kind = random.nextInt(1000);
    if (kind < 20 && !networks.sources.isEmpty()) {
      suggest(part);
    } else if (kind < 120) {
      swap(part, temperature);
    } else if (kind < 320) {
      turn(part, temperature);
    } else if (kind < 340) {
      moveGroup(part, temperature, reach);
    } else if (kind < 343 && progress < 0.7) {
      movePage(part, temperature, reach);
    } else {
      move(part, temperature, reach, kind < 520);
    }
  }

  private boolean accept(double delta, double temperature) {
    return delta < 0.0 || random.nextDouble() < StrictMath.exp(-delta / temperature);
  }

  private void count(String name) {
    stats.row(name).accepted++;
    kept.merge(name, 1L, Long::sum);
  }

  /** Keeps or undoes the changed pose of one part. A NaN temperature keeps only improvements. */
  private void settle(
      String name, Part part, boolean ok, double oldCost, double[] old, double temperature) {
    if (ok) {
      double delta = model.localCost(part) - oldCost;
      if (Double.isNaN(temperature) ? delta < -1.0e-6 : accept(delta, temperature)) {
        model.commitLocalCost(part);
        cost += delta;
        count(name);
        return;
      }
    }
    part.squeezed = old[3] != 0.0;
    model.setPose(part, old[0], old[1], (int) old[2]);
  }

  private static double[] pose(Part part) {
    return new double[] {part.posX, part.posY, part.rot, part.squeezed ? 1.0 : 0.0};
  }

  private void move(Part part, double temperature, double reach, boolean toNeighbours) {
    stats.row(RfPlacementStats.MOVES).tried++;
    double[] old = pose(part);
    double oldCost = model.cachedLocalCost(part);
    boolean ok;
    double[] target = toNeighbours ? RfCircuitPlacement.neighbourCentre(model, part) : null;
    if (target != null) {
      double x = target[0] + (random.nextDouble() - 0.5) * reach;
      double y = target[1] + (random.nextDouble() - 0.5) * reach;
      int rot = random.nextBoolean() ? part.rot : random.nextInt(model.rotations.length);
      part.squeezed = false;
      ok = model.placeNearest(part, x, y, new int[] {rot}, 6.0);
    } else {
      part.squeezed = false;
      model.setPose(
          part,
          old[0] + (random.nextDouble() * 2.0 - 1.0) * reach,
          old[1] + (random.nextDouble() * 2.0 - 1.0) * reach,
          part.rot);
      ok = model.legal(part);
    }
    settle(RfPlacementStats.MOVES, part, ok, oldCost, old, temperature);
  }

  private void turn(Part part, double temperature) {
    int n = model.rotations.length;
    if (n < 2) {
      move(part, temperature, 1.0, false);
      return;
    }
    stats.row(RfPlacementStats.TURNS).tried++;
    double[] old = pose(part);
    double oldCost = model.cachedLocalCost(part);
    int rot = (part.rot + (random.nextBoolean() ? quarter : n - quarter)) % n;
    double cx = part.centreX();
    double cy = part.centreY();
    model.setCentre(part, cx, cy, rot);
    boolean ok = model.legal(part) || model.placeNearest(part, cx, cy, new int[] {rot}, 1.5);
    settle(RfPlacementStats.TURNS, part, ok, oldCost, old, temperature);
  }

  private void suggest(Part part) {
    RfPlacementNetworks.Source source =
        networks.sources.get(networkRandom.nextInt(networks.sources.size()));
    double[] goal = source.suggestion(part);
    for (int i = 0; goal == null && i < 8; i++) {
      part = movable.get(networkRandom.nextInt(movable.size()));
      goal = source.suggestion(part);
    }
    if (goal == null) {
      return;
    }
    stats.row(source.name()).tried++;
    double[] old = pose(part);
    double oldCost = model.cachedLocalCost(part);
    int rot = (int) goal[2];
    double cx = part.centreX();
    double cy = part.centreY();
    int variant = networkRandom.nextInt(3);
    boolean ok;
    if (variant == 0) {
      ok = model.placeNearest(part, goal[0], goal[1], new int[] {rot}, 3.0);
    } else if (variant == 1) {
      // Only the suggested rotation.
      model.setCentre(part, cx, cy, rot);
      ok = rot != (int) old[2] && model.legal(part);
    } else {
      // A step toward the suggested position.
      double x = cx + 0.3 * (goal[0] - cx);
      double y = cy + 0.3 * (goal[1] - cy);
      ok = model.placeNearest(part, x, y, new int[] {rot}, 2.0);
    }
    settle(source.name(), part, ok, oldCost, old, Double.NaN);
  }

  private void swap(Part a, double temperature) {
    Part b = movable.get(random.nextInt(movable.size()));
    if (b == a
        || b.host != a.host
        || b.group != a.group
        || b.area > 2.5 * a.area
        || a.area > 2.5 * b.area) {
      return;
    }
    stats.row(RfPlacementStats.MOVES).tried++;
    List<Part> pair = List.of(a, b);
    Change change = new Change(pair);
    double ax = a.centreX();
    double ay = a.centreY();
    model.setCentre(a, b.centreX(), b.centreY(), a.rot);
    model.setCentre(b, ax, ay, b.rot);
    change.settle(RfPlacementStats.MOVES, model.legal(a) && model.legal(b), temperature);
  }

  private void moveGroup(Part part, double temperature, double reach) {
    List<Part> members = new ArrayList<>();
    members.add(part);
    for (NetLink link : part.nets) {
      if (link.supply || link.parts.size() > 6) {
        continue;
      }
      for (Part other : link.parts) {
        if (members.size() < 5
            && other.movable
            && other.placed
            && !other.can
            && other.host == part.host
            && !members.contains(other)
            && Math.hypot(other.centreX() - part.centreX(), other.centreY() - part.centreY())
                < 15.0) {
          members.add(other);
        }
      }
    }
    if (members.size() < 2) {
      move(part, temperature, reach, false);
      return;
    }
    stats.row(RfPlacementStats.GROUPS).tried++;
    Change change = new Change(members);
    double dx = (random.nextDouble() * 2.0 - 1.0) * reach;
    double dy = (random.nextDouble() * 2.0 - 1.0) * reach;
    boolean ok = true;
    for (Part member : members) {
      model.setPose(member, member.posX + dx, member.posY + dy, member.rot);
    }
    for (Part member : members) {
      if (!model.legal(member)) {
        ok = false;
        break;
      }
    }
    change.settle(RfPlacementStats.GROUPS, ok, temperature);
  }

  private void movePage(Part part, double temperature, double reach) {
    Group group = part.group;
    if (group == null || group.anchored || part.host != null) {
      moveGroup(part, temperature, reach);
      return;
    }
    List<Part> members = new ArrayList<>();
    for (Part member : group.members) {
      if (member.movable && member.placed && !member.can && member.host == null) {
        members.add(member);
      }
    }
    if (members.size() < 2 || members.size() > 80) {
      return;
    }
    members.sort(Comparator.comparingDouble((Part p) -> -p.area).thenComparingInt(p -> p.index));
    stats.row(RfPlacementStats.GROUPS).tried++;
    Change change = new Change(members);
    double dx = (random.nextDouble() * 2.0 - 1.0) * reach;
    double dy = (random.nextDouble() * 2.0 - 1.0) * reach;
    for (Part member : members) {
      member.active = false;
    }
    boolean ok = true;
    for (Part member : members) {
      member.active = true;
      if (!model.placeNearest(
          member, member.centreX() + dx, member.centreY() + dy, new int[] {member.rot}, 4.0)) {
        ok = false;
        break;
      }
    }
    for (Part member : members) {
      member.active = true;
    }
    change.settle(RfPlacementStats.GROUPS, ok, temperature);
  }

  /** A change of several parts at once. */
  private final class Change {
    private final List<Part> parts;
    private final double[][] old;
    private final List<NetLink> nets = new ArrayList<>();
    private final List<Term> terms = new ArrayList<>();
    private final double before;

    Change(List<Part> parts) {
      this.parts = parts;
      old = new double[parts.size()][];
      Set<Object> seen = new HashSet<>();
      double sum = 0.0;
      for (int i = 0; i < parts.size(); i++) {
        Part part = parts.get(i);
        old[i] = pose(part);
        for (NetLink link : part.nets) {
          if (seen.add(link)) {
            nets.add(link);
            sum += link.cost;
          }
        }
        for (Term term : part.terms) {
          if (seen.add(term)) {
            terms.add(term);
            sum += term.cost;
          }
        }
      }
      before = sum;
    }

    void settle(String name, boolean ok, double temperature) {
      if (ok) {
        double after = 0.0;
        for (NetLink link : nets) {
          after += link.weight * model.netLength(link);
        }
        for (Term term : terms) {
          after += term.compute();
        }
        double delta = after - before;
        if (accept(delta, temperature)) {
          for (Part part : parts) {
            model.commitLocalCost(part);
          }
          cost += delta;
          count(name);
          return;
        }
      }
      for (int i = 0; i < parts.size(); i++) {
        model.setPose(parts.get(i), old[i][0], old[i][1], (int) old[i][2]);
      }
    }
  }
}
