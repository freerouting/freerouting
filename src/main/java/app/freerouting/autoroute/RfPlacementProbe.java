package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Pad;
import app.freerouting.autoroute.pipeline.BatchAutorouter;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.core.RoutingJob;
import app.freerouting.rules.RfBoardGeometry;
import app.freerouting.rules.RfChainMeasurement;
import app.freerouting.rules.RfNeuralAcceptance;
import app.freerouting.rules.RfNeuralRfRules;
import app.freerouting.rules.RfSurrogateScorer;
import app.freerouting.rules.RfSurrogateScorer.ScorableChain;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/**
 * Short routing pass on a copy of the board, used to compare layouts. Work is bounded by a fixed
 * number of connections and search steps. The copy is thrown away afterwards.
 */
final class RfPlacementProbe {

  // Fixed search limits per connection, so that a short pass gives the same result every time.
  private static final long STEPS_PER_CONNECTION = 250_000L;
  private static final long STEPS_PER_RF_CONNECTION = 300_000L;
  // Score given per unit of accepted RF gain, in multiples of the known error of the network.
  private static final double RF_WEIGHT = 20.0;
  private static final double RF_CAP = 5.0;

  /** One measured RF chain. */
  record Chain(
      ScorableChain chain,
      Map<String, Double> inputs,
      RfNeuralRfRules.ChainShape shape,
      double knownError) {}

  /** Outcome of one pass. Missing connections are {x0, y0, x1, y1}. */
  record Result(int missing, int tried, List<double[]> gaps, Map<String, Chain> chains) {}

  private final RfPlacementModel model;
  private final RoutingJob job;
  private final RfPlacementNetworks networks;
  private final RfPlacementStats stats;
  private final BooleanSupplier stopped;
  private BatchAutorouter router;
  private final Map<Integer, String> failures = new LinkedHashMap<>();
  private final List<NetLink> sample = new ArrayList<>();

  RfPlacementProbe(
      RfPlacementModel model,
      RfPlacementNetworks networks,
      RfPlacementStats stats,
      int maxConnections,
      BooleanSupplier stopped) {
    this.model = model;
    this.job = model.job;
    this.networks = networks;
    this.stats = stats;
    this.stopped = stopped;
    job.routerSettings.applyBoardSpecificOptimizationsIfNeeded(job.board);
    // The same nets are routed for every layout, so that the counts can be compared.
    Set<Integer> rfNets = new TreeSet<>();
    for (ScorableChain chain : networks.rfChains) {
      rfNets.addAll(chain.netNumbers());
    }
    List<NetLink> rest = new ArrayList<>();
    int count = 0;
    for (NetLink link : model.nets) {
      if (!rfNets.contains(link.number)) {
        rest.add(link);
        count += link.parts.size() - 1;
      }
    }
    double share = count <= maxConnections ? 1.0 : maxConnections / (double) count;
    double credit = 0.0;
    for (NetLink link : rest) {
      credit += share;
      if (credit >= 1.0 - 1.0e-9) {
        credit -= 1.0;
        sample.add(link);
      }
    }
  }

  /** Routes the current layout. Returns null when stopped. */
  Result run(boolean everything) {
    RoutingBoard board = job.board.deepCopy();
    if (board == null) {
      throw new IllegalStateException("Layout placement could not copy the board for routing.");
    }
    model.applyTo(board);
    failures.clear();
    router = BatchAutorouter.createAttempt(job, board, job.routerSettings, false);
    Set<Integer> rfNets = new TreeSet<>();
    for (ScorableChain chain : networks.rfChains) {
      rfNets.addAll(chain.netNumbers());
    }
    List<double[]> gaps = new ArrayList<>();
    int tried = 0;
    for (NetLink link : model.nets) {
      if (rfNets.contains(link.number)) {
        if (stopped.getAsBoolean()) {
          return null;
        }
        tried += route(board, link, STEPS_PER_RF_CONNECTION, gaps);
      }
    }
    Map<String, Chain> chains = measure(board);
    if (everything) {
      List<NetLink> order = new ArrayList<>(sample);
      Map<NetLink, Double> length = new java.util.IdentityHashMap<>();
      for (NetLink link : order) {
        length.put(link, model.netLength(link) / link.weight);
      }
      order.sort(Comparator.comparingDouble(length::get));
      for (NetLink link : order) {
        if (stopped.getAsBoolean()) {
          return null;
        }
        tried += route(board, link, STEPS_PER_CONNECTION, gaps);
      }
    } else {
      gaps.clear();
      tried = 0;
    }
    router = null;
    board.clearTransientAutorouteState();
    return new Result(gaps.size(), tried, gaps, chains);
  }

  private int route(RoutingBoard board, NetLink link, long steps, List<double[]> gaps) {
    int tried = 0;
    List<Pad> pads = new ArrayList<>();
    for (Pad pad : link.pads) {
      if (pad.part.placed) {
        pads.add(pad);
      }
    }
    if (pads.size() < 2) {
      return 0;
    }
    Set<Integer> done = new TreeSet<>();
    for (Pad pad : pads) {
      if (done.contains(pad.id)) {
        continue;
      }
      Item item = board.getItem(pad.id);
      if (item == null || item.netCount() != 1) {
        continue;
      }
      for (int guard = 0; guard < pads.size(); guard++) {
        if (item.getUnconnectedSet(link.number).isEmpty()) {
          break;
        }
        tried++;
        AutorouteAttemptResult result = router.probeConnection(item, link.number, steps);
        if (result.state != AutorouteAttemptState.ROUTED) {
          String details = result.details == null ? "" : result.details;
          int because = details.indexOf("because ");
          failures.put(
              link.number,
              because < 0
                  ? String.valueOf(result.state)
                  : details.substring(because + 8).replaceAll("\\.$", ""));
          break;
        }
      }
      for (Item member : item.getConnectedSet(link.number)) {
        done.add(member.getId());
      }
      done.add(pad.id);
    }
    // One gap per island after the first, drawn to the nearest pad of the islands before it.
    List<List<Pad>> islands = new ArrayList<>();
    Map<Integer, List<Pad>> owner = new java.util.HashMap<>();
    for (Pad pad : pads) {
      List<Pad> island = owner.get(pad.id);
      if (island == null) {
        island = new ArrayList<>();
        islands.add(island);
        owner.put(pad.id, island);
        Item item = board.getItem(pad.id);
        if (item != null) {
          for (Item member : item.getConnectedSet(link.number)) {
            owner.put(member.getId(), island);
          }
        }
      }
      island.add(pad);
    }
    for (int i = 1; i < islands.size(); i++) {
      double best = Double.POSITIVE_INFINITY;
      double[] gap = null;
      for (Pad a : islands.get(i)) {
        for (int j = 0; j < i; j++) {
          for (Pad b : islands.get(j)) {
            double[] line = {
              a.part.padAtX(a), a.part.padAtY(a), b.part.padAtX(b), b.part.padAtY(b)
            };
            double d = Math.hypot(line[0] - line[2], line[1] - line[3]);
            if (d < best) {
              best = d;
              gap = line;
            }
          }
        }
      }
      gaps.add(gap);
    }
    return tried;
  }

  private Map<String, Chain> measure(RoutingBoard board) {
    Map<String, Chain> result = new LinkedHashMap<>();
    for (ScorableChain chain : networks.rfChains) {
      Map<String, Double> inputs = RfSurrogateScorer.measuredInputs(board, chain);
      if (inputs == null || inputs.get("path_length_mm") == null) {
        RfChainMeasurement.Result measured =
            RfChainMeasurement.measureForScoring(
                RfBoardGeometry.fromBoardForScoring(board), chain.startPad(), chain.endPad());
        String why = measured.ok() ? "no measurable path" : measured.reason();
        for (int net : chain.netNumbers()) {
          why = failures.getOrDefault(net, why);
        }
        job.logInfo(
            "RF score for chain "
                + chain.netNames()
                + ": not routed in the short routing pass ("
                + why
                + ").");
        stats.unroutedChains++;
        continue;
      }
      stats.row(RfPlacementStats.RF_NET).tried++;
      stats.called(RfPlacementStats.RF_NET);
      double knownError = 0.0;
      if (networks.rfModel != null) {
        RfSurrogateScorer.ChainScore score =
            RfSurrogateScorer.scorePlacementChain(board, networks.rfModel, chain, inputs);
        if (score.refusal() != null || score.score() == null) {
          job.logInfo("RF score for chain " + chain.netNames() + " refused: " + score.refusal());
          continue;
        }
        knownError = score.knownError() == null ? 0.0 : score.knownError();
        String outside = score.outsideTrainingRange();
        if (outside != null) {
          stats.outsideRange++;
        }
        job.logInfo(
            String.format(
                Locale.ROOT,
                "RF score for chain %s at %d MHz: %.3f%s",
                chain.netNames(),
                chain.frequencyMhz(),
                score.score(),
                outside == null ? "." : " [outside training range: " + outside + "]."));
      }
      result.put(
          RfSurrogateScorer.chainKey(chain.netNames()),
          new Chain(chain, inputs, RfNeuralRfRules.measure(board, chain), knownError));
    }
    return result;
  }

  /** RF comparison of a candidate with the reference. */
  record RfGain(double bonus, int accepted, boolean vetoed) {}

  /**
   * Bonus for the candidate. A chain counts only when the RF rules hold and the gain passes the
   * both-ways check. A chain that gets worse in both ways counts against the candidate. Losing a
   * chain that the reference routed vetoes the candidate.
   */
  RfGain compare(Result candidate, Result reference) {
    double bonus = 0.0;
    int accepted = 0;
    boolean vetoed = false;
    for (Map.Entry<String, Chain> entry : reference.chains().entrySet()) {
      Chain before = entry.getValue();
      Chain now = candidate.chains().get(entry.getKey());
      String name = before.chain().netNames().toString();
      if (now == null) {
        vetoed = true;
        job.logInfo("RF rule: chain " + name + " is no longer routed. Layout refused.");
        continue;
      }
      if (RfNeuralAcceptance.nearlyIdentical(
          now.inputs(), before.inputs(), RfNeuralScoring.identicalMm(job))) {
        continue;
      }
      double unit = Math.max(before.knownError(), networks.rfModel == null ? 1.0 : 0.01);
      String rule =
          RfNeuralRfRules.rejectReason(
              before.shape(), now.shape(), RfNeuralScoring.maxLengthIncrease(job));
      RfNeuralAcceptance.BidirectionalGain gain =
          RfNeuralScoring.bidirectional(job, now.chain(), now.inputs(), before.inputs());
      if (rule == null && gain.accepted(before.knownError())) {
        bonus += RF_WEIGHT * Math.min(RF_CAP, gain.combined() / unit);
        accepted++;
        job.logInfo(
            String.format(
                Locale.ROOT, "RF gain %.3f accepted for chain %s.", gain.combined(), name));
        continue;
      }
      RfNeuralAcceptance.BidirectionalGain loss =
          RfNeuralScoring.bidirectional(job, now.chain(), before.inputs(), now.inputs());
      if (loss.accepted(before.knownError())) {
        bonus -= RF_WEIGHT * Math.min(RF_CAP, loss.combined() / unit);
      }
      job.logInfo(
          String.format(
              Locale.ROOT,
              "RF gain %.3f not counted for chain %s: %s.",
              gain.combined(),
              name,
              rule == null ? "both-ways check failed" : "RF rule " + rule));
    }
    return new RfGain(bonus, accepted, vetoed);
  }
}
