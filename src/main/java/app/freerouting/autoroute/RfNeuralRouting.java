package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.rules.RfSurrogateModel;
import app.freerouting.rules.RfSurrogateScorer;
import app.freerouting.settings.LayerSettings;
import app.freerouting.settings.RouterSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Optional RF neural routing. It runs after optimization and before via demotion. The network only
 * scores legal candidates. Width, clearance and current limits stay hard limits.
 */
public final class RfNeuralRouting {

  private RfNeuralRouting() {}

  /** Runs neural routing when the setting is on. Does nothing when it is off. */
  public static void run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || job.routerSettings.rf == null
        || !Boolean.TRUE.equals(job.routerSettings.rf.neuralRouting)) {
      return;
    }
    RfSurrogateModel model = job.loadSurrogateModel();
    if (model == null) {
      job.logInfo(
          "Neural routing is on, but router.rf.surrogate_model is not set. Nothing changed.");
      return;
    }
    int candidates = candidateLimit(job.routerSettings);
    List<RfSurrogateScorer.ScorableChain> chains =
        RfSurrogateScorer.scorableChains(job.board, model);
    for (RfSurrogateScorer.ScorableChain chain : chains) {
      if (stopped(job)) {
        job.logInfo("Neural routing stopped between chains. Later chains were left unchanged.");
        return;
      }
      improveChain(job, model, chain, candidates);
    }
  }

  private static void improveChain(
      RoutingJob job,
      RfSurrogateModel model,
      RfSurrogateScorer.ScorableChain chain,
      int candidates) {
    Map<String, Double> originalInputs = RfSurrogateScorer.measuredInputs(job.board, model, chain);
    RfSurrogateScorer.ChainScore original = scoreOf(job.board, model, chain, originalInputs);
    if (original.refusal() != null || original.score() == null) {
      job.logInfo(
          "Neural routing skipped chain " + chain.netNames() + ": " + original.refusal() + ".");
      return;
    }
    Snapshot before = Snapshot.capture(job, chain.netNumbers());
    double bestScore = original.score();
    int kept = 0;
    int tried = 0;
    for (int index = 0; index < candidates; index++) {
      if (stopped(job)) {
        job.logInfo(
            "Neural routing reached the time limit or a cancel between candidates. The last"
                + " accepted route was kept.");
        return;
      }
      // Undo cannot restore a pristine board after a reroute, so a rejected candidate is
      // discarded by putting the previous board back.
      RoutingBoard saved = job.board;
      RoutingBoard trial = saved.deepCopy();
      if (trial == null) {
        job.logInfo("Neural routing skipped a candidate because the board could not be copied.");
        continue;
      }
      job.board = trial;
      SettingsBackup backup = SettingsBackup.capture(job.routerSettings, job.board);
      try {
        applyVariation(job, index);
        reroute(job, chain.netNumbers());
      } finally {
        backup.restore(job.routerSettings, job.board);
      }
      tried++;
      RfSurrogateScorer.ChainScore scored = scoreOf(job.board, model, chain, originalInputs);
      Snapshot after = Snapshot.capture(job, chain.netNumbers());
      boolean improved =
          scored.refusal() == null
              && scored.score() != null
              && scored.score() > bestScore + original.knownError()
              && after.unrouted <= before.unrouted
              && after.violations <= before.violations
              && after.widthOk(before)
              && after.otherCopper.equals(before.otherCopper)
              && after.lockedCopper.equals(before.lockedCopper);
      if (improved) {
        bestScore = scored.score();
        before = after;
        kept++;
        job.logInfo(
            "Neural routing kept candidate "
                + index
                + " for chain "
                + chain.netNames()
                + " with predicted score "
                + scored.score()
                + ".");
      } else {
        job.board = saved;
      }
    }
    job.logInfo(
        "Neural routing tried "
            + tried
            + " candidate(s) and kept "
            + kept
            + " for chain "
            + chain.netNames()
            + ".");
  }

  private static void reroute(RoutingJob job, Set<Integer> nets) {
    List<Item> remove = new ArrayList<>();
    for (Trace trace : job.board.getTraces()) {
      if (onChain(trace, nets) && !trace.isUserFixed()) {
        remove.add(trace);
      }
    }
    for (Via via : job.board.getVias()) {
      if (onChain(via, nets) && !via.isUserFixed()) {
        remove.add(via);
      }
    }
    for (Item item : remove) {
      job.board.removeItem(item);
    }
    List<Pin> pins = new ArrayList<>();
    for (Pin pin : job.board.getPins()) {
      if (onChain(pin, nets)) {
        pins.add(pin);
      }
    }
    pins.sort((a, b) -> Integer.compare(a.getId(), b.getId()));
    int viaCosts = job.routerSettings.getViaCosts();
    for (Pin pin : pins) {
      if (pin.getUnconnectedSet(pin.getNetNumber(0)).isEmpty()) {
        continue;
      }
      job.board.autoroute(pin, job.routerSettings, viaCosts, job.thread, new TimeLimit(30_000));
    }
  }

  private static void applyVariation(RoutingJob job, int index) {
    RouterSettings settings = job.routerSettings;
    int viaCosts = settings.getViaCosts();
    switch (index % 8) {
      case 1 -> settings.setViaCosts(Math.max(1, viaCosts * 2));
      case 2 -> settings.setViaCosts(Math.max(1, viaCosts / 2));
      case 3 -> preferLayer(settings, 0);
      case 4 -> preferLayer(settings, job.board.getLayerCount() - 1);
      case 5 -> job.board.rules.setTraceAngleRestriction(AngleRestriction.NINETY_DEGREE);
      case 6 -> job.board.rules.setTraceAngleRestriction(AngleRestriction.FORTYFIVE_DEGREE);
      case 7 -> preferLayer(settings, Math.min(1, job.board.getLayerCount() - 1));
      default -> {
        // Candidate 0 repeats the current costs and only changes the route order of the pins.
      }
    }
  }

  private static void preferLayer(RouterSettings settings, int layer) {
    if (settings.layers == null || layer < 0 || layer >= settings.layers.length) {
      return;
    }
    for (int i = 0; i < settings.layers.length; i++) {
      if (settings.layers[i] == null) {
        settings.layers[i] = new LayerSettings();
      }
      settings.layers[i].routable = i == layer;
    }
  }

  private static RfSurrogateScorer.ChainScore scoreOf(
      RoutingBoard board,
      RfSurrogateModel model,
      RfSurrogateScorer.ScorableChain chain,
      java.util.Map<String, Double> referenceInputs) {
    return RfSurrogateScorer.scoreScorableChain(
        board, model, chain, java.util.Map.of(), referenceInputs);
  }

  private static boolean onChain(Item item, Set<Integer> nets) {
    for (int net : nets) {
      if (item.containsNet(net)) {
        return true;
      }
    }
    return false;
  }

  private static int candidateLimit(RouterSettings settings) {
    if (settings.rf.neuralCandidates == null || settings.rf.neuralCandidates < 1) {
      return 8;
    }
    return settings.rf.neuralCandidates;
  }

  private static boolean stopped(RoutingJob job) {
    return job.thread != null && job.thread.isStopRequested();
  }

  private record Snapshot(
      int unrouted,
      int violations,
      double minWidth,
      Set<Integer> otherCopper,
      Set<Integer> lockedCopper) {

    static Snapshot capture(RoutingJob job, Set<Integer> nets) {
      BoardStatistics stats = new BoardStatistics(job.board);
      int violations =
          new DesignRulesChecker(job.board, job.drcSettings).getAllClearanceViolations().size();
      double minWidth = Double.POSITIVE_INFINITY;
      Set<Integer> other = new TreeSet<>();
      Set<Integer> locked = new TreeSet<>();
      for (Trace trace : job.board.getTraces()) {
        if (RfNeuralRouting.onChain(trace, nets)) {
          minWidth = Math.min(minWidth, trace.getHalfWidth());
        } else {
          other.add(trace.getId());
        }
        if (trace.isUserFixed()) {
          locked.add(trace.getId());
        }
      }
      for (Via via : job.board.getVias()) {
        if (!RfNeuralRouting.onChain(via, nets)) {
          other.add(via.getId());
        }
        if (via.isUserFixed()) {
          locked.add(via.getId());
        }
      }
      int unrouted =
          stats.connections.incompleteCount == null ? 0 : stats.connections.incompleteCount;
      return new Snapshot(unrouted, violations, minWidth, other, locked);
    }

    boolean widthOk(Snapshot before) {
      return minWidth + 1.0e-9 >= before.minWidth;
    }
  }

  private static final class SettingsBackup {
    private final int viaCosts;
    private final AngleRestriction angle;
    private final Boolean[] routable;

    private SettingsBackup(int viaCosts, AngleRestriction angle, Boolean[] routable) {
      this.viaCosts = viaCosts;
      this.angle = angle;
      this.routable = routable;
    }

    static SettingsBackup capture(RouterSettings settings, RoutingBoard board) {
      Boolean[] routable = null;
      if (settings.layers != null) {
        routable = new Boolean[settings.layers.length];
        for (int i = 0; i < settings.layers.length; i++) {
          routable[i] = settings.layers[i] == null ? null : settings.layers[i].routable;
        }
      }
      return new SettingsBackup(
          settings.getViaCosts(), board.rules.getTraceAngleRestriction(), routable);
    }

    void restore(RouterSettings settings, RoutingBoard board) {
      settings.setViaCosts(viaCosts);
      board.rules.setTraceAngleRestriction(angle);
      if (routable != null && settings.layers != null) {
        for (int i = 0; i < routable.length && i < settings.layers.length; i++) {
          if (settings.layers[i] != null) {
            settings.layers[i].routable = routable[i];
          }
        }
      }
    }
  }
}
