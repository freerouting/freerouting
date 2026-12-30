package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.rules.RfNeuralAcceptance;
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

  static double lowestGain(
      RoutingJob job,
      RfSurrogateScorer.ScorableChain chain,
      Map<String, Double> candidate,
      Map<String, Double> original,
      double originalScore,
      double perturbationMm,
      int count) {
    if (job.usesShortestChainScorer()) {
      return RfNeuralAcceptance.lowestShortestGain(
          candidate, original, originalScore, perturbationMm, count);
    }
    return RfNeuralAcceptance.lowestGain(
        job.loadSurrogateModel(),
        chain.frequencyMhz(),
        candidate,
        original,
        originalScore,
        perturbationMm,
        count);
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

  record Result(Double score, double knownError, Map<String, Double> layout, String refusal) {
    static Result refused(String reason) {
      return new Result(null, 0.0, null, reason);
    }
  }
}
