package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.rules.RfNeuralAcceptance;
import app.freerouting.rules.RfNeuralRfRules;
import app.freerouting.rules.RfSurrogateModel;
import app.freerouting.rules.RfSurrogateScorer;
import java.util.List;
import java.util.Map;

/** Scores a neural candidate with either a loaded model or the shortest-chain test scorer. */
final class RfNeuralScoring {

  private RfNeuralScoring() {}

  static boolean ready(RoutingJob job) {
    return job.usesShortestChainScorer() || job.loadSurrogateModel() != null;
  }

  static List<RfSurrogateScorer.ScorableChain> chains(RoutingJob job) {
    if (job.usesShortestChainScorer()) {
      return RfSurrogateScorer.scorableChains(job.board);
    }
    return RfSurrogateScorer.scorableChains(job.board, job.loadSurrogateModel());
  }

  static Map<String, Double> measured(
      RoutingBoard board, RoutingJob job, RfSurrogateScorer.ScorableChain chain) {
    if (job.usesShortestChainScorer()) {
      return RfSurrogateScorer.measuredInputs(board, chain);
    }
    return RfSurrogateScorer.measuredInputs(board, job.loadSurrogateModel(), chain);
  }

  static Result score(
      RoutingBoard board,
      RoutingJob job,
      RfSurrogateScorer.ScorableChain chain,
      Map<String, double[]> movesMm,
      Map<String, Double> referenceInputs) {
    Map<String, Double> layout = measured(board, job, chain);
    if (layout == null) {
      return Result.refused("required input cannot be measured");
    }
    if (job.usesShortestChainScorer()) {
      double value = RfNeuralAcceptance.shortestScore(layout);
      if (!Double.isFinite(value)) {
        return Result.refused("required input cannot be measured");
      }
      return new Result(value, 0.0, layout, null);
    }
    RfSurrogateModel model = job.loadSurrogateModel();
    RfSurrogateScorer.ChainScore scored =
        RfSurrogateScorer.scoreScorableChain(
            board, model, chain, movesMm == null ? Map.of() : movesMm, referenceInputs);
    if (scored.refusal() != null || scored.score() == null) {
      return Result.refused(scored.refusal());
    }
    double error = scored.knownError() == null ? 0.0 : scored.knownError();
    return new Result(scored.score(), error, layout, null);
  }

  static RfNeuralAcceptance.BidirectionalGain bidirectional(
      RoutingJob job,
      RfSurrogateScorer.ScorableChain chain,
      Map<String, Double> candidate,
      Map<String, Double> original) {
    if (job.usesShortestChainScorer()) {
      return RfNeuralAcceptance.lowestShortestBidirectional(
          candidate, original, perturbationMm(job), perturbationCount(job));
    }
    return RfNeuralAcceptance.lowestBidirectional(
        job.loadSurrogateModel(),
        chain.frequencyMhz(),
        candidate,
        original,
        perturbationMm(job),
        perturbationCount(job));
  }

  static String rfReject(
      RoutingJob job,
      RfSurrogateScorer.ScorableChain chain,
      Map<String, RfNeuralRfRules.ChainShape> originalShapes) {
    String key = RfSurrogateScorer.chainKey(chain.netNames());
    RfNeuralRfRules.ChainShape original = originalShapes == null ? null : originalShapes.get(key);
    RfNeuralRfRules.ChainShape candidate = RfNeuralRfRules.measure(job.board, chain);
    String reason = RfNeuralRfRules.rejectReason(original, candidate, maxLengthIncrease(job));
    if (reason != null) {
      return reason;
    }
    Map<String, RfNeuralRfRules.ChainShape> now =
        RfNeuralRfRules.measureAll(job.board, chains(job));
    return RfNeuralRfRules.rejectIfOtherChainWorse(
        originalShapes, now, key, maxLengthIncrease(job));
  }

  static double identicalMm(RoutingJob job) {
    Double value = job.routerSettings.rf.neuralIdenticalMm;
    return value == null || !Double.isFinite(value) || value <= 0.0 ? 0.02 : value;
  }

  static double perturbationMm(RoutingJob job) {
    Double value = job.routerSettings.rf.neuralPerturbationMm;
    return value == null || !Double.isFinite(value) || value < 0.0 ? 0.02 : value;
  }

  static int perturbationCount(RoutingJob job) {
    Integer value = job.routerSettings.rf.neuralPerturbationCount;
    return value == null || value < 1 ? 20 : value;
  }

  static double maxLengthIncrease(RoutingJob job) {
    Double value = job.routerSettings.rf.neuralMaxLengthIncrease;
    return value == null || !Double.isFinite(value) || value < 0.0 ? 0.02 : value;
  }

  record Result(Double score, double knownError, Map<String, Double> layout, String refusal) {
    static Result refused(String reason) {
      return new Result(null, 0.0, null, reason);
    }
  }
}
