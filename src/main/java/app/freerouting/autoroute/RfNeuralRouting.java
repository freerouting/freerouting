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
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.RfNeuralAcceptance;
import app.freerouting.rules.RfNeuralRfRules;
import app.freerouting.settings.LayerSettings;
import app.freerouting.settings.RouterSettings;
import java.util.ArrayList;
import java.util.Collections;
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
    if (!RfNeuralScoring.ready(job)) {
      job.logInfo(
          "Neural routing is on, but router.rf.surrogate_model is not set. Nothing changed.");
      return;
    }
    int candidates = candidateLimit(job.routerSettings);
    List<app.freerouting.rules.RfSurrogateScorer.ScorableChain> chains =
        RfNeuralScoring.chains(job);
    for (app.freerouting.rules.RfSurrogateScorer.ScorableChain chain : chains) {
      if (stopped(job)) {
        job.logInfo("Neural routing stopped between chains. Later chains were left unchanged.");
        return;
      }
      improveChain(job, chain, candidates);
    }
  }

  private static void improveChain(
      RoutingJob job, app.freerouting.rules.RfSurrogateScorer.ScorableChain chain, int candidates) {
    Map<String, Double> originalInputs = originalInputs(job, chain);
    RfNeuralScoring.Result original =
        RfNeuralScoring.score(job.board, job, chain, Map.of(), originalInputs);
    if (original.refusal() != null || original.score() == null) {
      job.logInfo(
          "Neural routing skipped chain " + chain.netNames() + ": " + original.refusal() + ".");
      return;
    }
    Snapshot before = Snapshot.capture(job, chain.netNumbers());
    Map<String, RfNeuralRfRules.ChainShape> originalShapes =
        RfNeuralRfRules.measureAll(job.board, RfNeuralScoring.chains(job));
    double originalScore = original.score();
    double bestScore = originalScore;
    double threshold = original.knownError();
    int kept = 0;
    int tried = 0;
    double bestCombined = 0.0;
    for (int index = 0; index < candidates; index++) {
      if (stopped(job)) {
        job.logInfo(
            "Neural routing reached the time limit or a cancel between candidates. The last"
                + " accepted route was kept.");
        return;
      }
      String variation = variationName(job, chain.netNumbers(), index);
      if (variation.startsWith("skip:")) {
        tried++;
        job.logInfo(
            "Neural routing rejected candidate "
                + index
                + " for chain "
                + chain.netNames()
                + ": not legal ("
                + variation.substring(5)
                + "), change 0.0 mm.");
        continue;
      }
      RoutingBoard saved = job.board;
      RoutingBoard trial = saved.deepCopy();
      if (trial == null) {
        job.logInfo("Neural routing skipped a candidate because the board could not be copied.");
        continue;
      }
      job.board = trial;
      SettingsBackup backup = SettingsBackup.capture(job.routerSettings, job.board);
      try {
        applyVariation(job, chain.netNumbers(), index);
        reroute(job, chain.netNumbers(), reversePins(index));
      } finally {
        backup.restore(job.routerSettings, job.board);
      }
      tried++;
      RfNeuralScoring.Result scored =
          RfNeuralScoring.score(job.board, job, chain, Map.of(), originalInputs);
      Snapshot after = Snapshot.capture(job, chain.netNumbers());
      String reason =
          rejectReason(
              job,
              originalInputs,
              scored,
              before,
              after,
              originalScore,
              bestScore,
              threshold,
              chain,
              originalShapes);
      double changeMm =
          scored.layout() == null
              ? 0.0
              : RfNeuralAcceptance.changeMm(scored.layout(), originalInputs);
      if (reason == null) {
        RfNeuralAcceptance.BidirectionalGain gains =
            RfNeuralScoring.bidirectional(job, chain, scored.layout(), originalInputs);
        bestCombined = gains.combined();
        bestScore = scored.score();
        before = after;
        kept++;
        job.logInfo(
            "Neural routing kept candidate "
                + index
                + " ("
                + variation
                + ") for chain "
                + chain.netNames()
                + " with predicted score "
                + scored.score()
                + ", forward "
                + gains.forward()
                + ", backward "
                + gains.backward()
                + ", lowest combined "
                + gains.combined()
                + ", threshold "
                + threshold
                + ", change "
                + changeMm
                + " mm.");
      } else {
        job.board = saved;
        job.logInfo(
            "Neural routing rejected candidate "
                + index
                + " ("
                + variation
                + ") for chain "
                + chain.netNames()
                + ": "
                + reason
                + ", change "
                + changeMm
                + " mm.");
      }
    }
    job.logInfo(
        "Neural routing tried "
            + tried
            + " candidate(s) and kept "
            + kept
            + " for chain "
            + chain.netNames()
            + ". Lowest accepted combined gain "
            + bestCombined
            + ", threshold "
            + threshold
            + ".");
  }

  private static String rejectReason(
      RoutingJob job,
      Map<String, Double> originalInputs,
      RfNeuralScoring.Result scored,
      Snapshot before,
      Snapshot after,
      double originalScore,
      double bestScore,
      double threshold,
      app.freerouting.rules.RfSurrogateScorer.ScorableChain chain,
      Map<String, RfNeuralRfRules.ChainShape> originalShapes) {
    if (scored.refusal() != null || scored.score() == null || scored.layout() == null) {
      return "unrouted";
    }
    if (RfNeuralAcceptance.nearlyIdentical(
        scored.layout(), originalInputs, RfNeuralScoring.identicalMm(job))) {
      return "identical";
    }
    if (after.unrouted > before.unrouted) {
      return "unrouted";
    }
    if (after.violations > before.violations
        || !after.widthOk(before)
        || !after.otherCopper.equals(before.otherCopper)
        || !after.lockedCopper.equals(before.lockedCopper)) {
      return "not legal";
    }
    String rfReason = RfNeuralScoring.rfReject(job, chain, originalShapes);
    if (rfReason != null) {
      return rfReason;
    }
    RfNeuralAcceptance.BidirectionalGain gains =
        RfNeuralScoring.bidirectional(job, chain, scored.layout(), originalInputs);
    if (!gains.accepted(threshold)
        || scored.score() <= bestScore
        || scored.score() <= originalScore) {
      return "no better score (forward "
          + gains.forward()
          + ", backward "
          + gains.backward()
          + ", lowest combined "
          + gains.combined()
          + ", threshold "
          + threshold
          + ")";
    }
    return null;
  }

  private static Map<String, Double> originalInputs(
      RoutingJob job, app.freerouting.rules.RfSurrogateScorer.ScorableChain chain) {
    String key = app.freerouting.rules.RfSurrogateScorer.chainKey(chain.netNames());
    if (job.rfOriginalChainInputs != null && job.rfOriginalChainInputs.get(key) != null) {
      return job.rfOriginalChainInputs.get(key);
    }
    return RfNeuralScoring.measured(job.board, job, chain);
  }

  private static void reroute(RoutingJob job, Set<Integer> nets, boolean reverse) {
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
    if (reverse) {
      Collections.reverse(pins);
    }
    int viaCosts = job.routerSettings.getViaCosts();
    for (Pin pin : pins) {
      if (pin.getUnconnectedSet(pin.getNetNumber(0)).isEmpty()) {
        continue;
      }
      job.board.autoroute(pin, job.routerSettings, viaCosts, job.thread, new TimeLimit(30_000));
    }
  }

  private static void applyVariation(RoutingJob job, Set<Integer> nets, int index) {
    RouterSettings settings = job.routerSettings;
    int viaCosts = settings.getViaCosts();
    switch (index % 8) {
      case 1 -> settings.setViaCosts(Math.max(1, viaCosts * 2));
      case 2 -> settings.setViaCosts(Math.max(1, viaCosts / 2));
      case 3 -> preferLayer(settings, firstAllowedLayer(job, nets, 0));
      case 4 -> preferLayer(settings, firstAllowedLayer(job, nets, job.board.getLayerCount() - 1));
      case 5 -> job.board.rules.setTraceAngleRestriction(AngleRestriction.NINETY_DEGREE);
      case 6 -> job.board.rules.setTraceAngleRestriction(AngleRestriction.FORTYFIVE_DEGREE);
      case 7 ->
          preferLayer(
              settings, firstAllowedLayer(job, nets, Math.min(1, job.board.getLayerCount() - 1)));
      default -> {
        // Candidate 0 repeats the current costs and routes the pins in reverse order.
      }
    }
  }

  private static boolean reversePins(int index) {
    return index % 2 == 0;
  }

  private static String variationName(RoutingJob job, Set<Integer> nets, int index) {
    return switch (index % 8) {
      case 1 -> "via cost x2";
      case 2 -> "via cost /2";
      case 3 -> layerName(job, nets, 0);
      case 4 -> layerName(job, nets, job.board.getLayerCount() - 1);
      case 5 -> "90 degree corners";
      case 6 -> "45 degree corners";
      case 7 -> layerName(job, nets, Math.min(1, job.board.getLayerCount() - 1));
      default -> "reverse pin order";
    };
  }

  private static String layerName(RoutingJob job, Set<Integer> nets, int preferred) {
    int layer = firstAllowedLayer(job, nets, preferred);
    if (layer < 0) {
      return "skip:net class forbids layer " + preferred;
    }
    return "prefer layer " + layer;
  }

  private static int firstAllowedLayer(RoutingJob job, Set<Integer> nets, int preferred) {
    if (preferred >= 0
        && preferred < job.board.getLayerCount()
        && layerAllowed(job, nets, preferred)) {
      return preferred;
    }
    return -1;
  }

  private static boolean layerAllowed(RoutingJob job, Set<Integer> nets, int layer) {
    for (int netNumber : nets) {
      Net net = job.board.rules.nets.get(netNumber);
      if (net == null) {
        return false;
      }
      NetClass netClass = net.getNetClass();
      if (netClass != null && !netClass.isActiveRoutingLayer(layer)) {
        return false;
      }
    }
    return true;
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
