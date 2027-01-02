package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Basic RF limits that a neural candidate cannot override. These checks apply only to neural
 * candidates. They do not change normal routing.
 */
public final class RfNeuralRfRules {

  /** Target used when a net class has no impedance. */
  public static final double DEFAULT_TARGET_OHM = 50.0;

  private RfNeuralRfRules() {}

  /** Measured RF properties of one chain, used only by the neural reject rules. */
  public record ChainShape(
      double pathMm,
      double copperMm,
      int sharpCorners,
      int signalVias,
      double sideBranchMm,
      double maxImpedanceErrorOhm,
      boolean usedDefaultTarget) {}

  /** Measures one chain for the neural reject rules. Coordinates use the scoring SES grid. */
  public static ChainShape measure(RoutingBoard board, RfSurrogateScorer.ScorableChain chain) {
    if (board == null || chain == null || chain.startPad() == null || chain.endPad() == null) {
      return null;
    }
    RfMeasuredGeometry.Board geometry = RfBoardGeometry.fromBoardForScoring(board);
    RfChainMeasurement.Result measured =
        RfChainMeasurement.measureForScoring(geometry, chain.startPad(), chain.endPad());
    if (!measured.ok()) {
      return null;
    }
    Map<String, Double> inputs = measured.inputs();
    Double path = inputs.get("path_length_mm");
    Double copper = inputs.get("chain_copper_length_mm");
    Double vias = inputs.get("n_signal_vias");
    if (path == null || copper == null || vias == null) {
      return null;
    }
    ImpedanceError impedance = impedanceError(board, geometry, chain);
    if (impedance.usedDefaultTarget()) {
      FRLogger.info(
          "Neural RF rule: no target impedance in the net class of chain "
              + chain.netNames()
              + "; using 50 ohm.");
    }
    return new ChainShape(
        path,
        copper,
        RfChainMeasurement.sharpCornerCount(geometry, chain.startPad(), chain.endPad()),
        (int) Math.round(vias),
        RfChainMeasurement.sideBranchLengthMm(geometry, chain.startPad(), chain.endPad()),
        impedance.maxErrorOhm(),
        impedance.usedDefaultTarget());
  }

  /** Measures every scorable chain, keyed by the chain net names. */
  public static Map<String, ChainShape> measureAll(
      RoutingBoard board, List<RfSurrogateScorer.ScorableChain> chains) {
    Map<String, ChainShape> result = new LinkedHashMap<>();
    if (board == null || chains == null) {
      return result;
    }
    for (RfSurrogateScorer.ScorableChain chain : chains) {
      ChainShape shape = measure(board, chain);
      if (shape != null) {
        result.put(RfSurrogateScorer.chainKey(chain.netNames()), shape);
      }
    }
    return result;
  }

  /**
   * Returns the first rule that rejects {@code candidate} against {@code original}, or {@code null}
   * when every rule holds.
   */
  public static String rejectReason(ChainShape original, ChainShape candidate, double maxIncrease) {
    if (original == null || candidate == null) {
      return "unrouted";
    }
    double limit = Double.isFinite(maxIncrease) && maxIncrease >= 0.0 ? maxIncrease : 0.02;
    if (longerByMoreThan(candidate.pathMm(), original.pathMm(), limit)) {
      return "path longer than 2 percent";
    }
    if (longerByMoreThan(candidate.copperMm(), original.copperMm(), limit)) {
      return "chain copper longer than 2 percent";
    }
    if (candidate.sharpCorners() > original.sharpCorners()) {
      return "more 90-degree corners";
    }
    if (candidate.signalVias() > original.signalVias()) {
      return "more signal vias";
    }
    if (candidate.sideBranchMm() > original.sideBranchMm() + 1.0e-9) {
      return "more side-branch copper";
    }
    if (candidate.maxImpedanceErrorOhm() > original.maxImpedanceErrorOhm() + 1.0e-9) {
      return "impedance farther from target";
    }
    return null;
  }

  /**
   * Returns a reject reason when any other RF chain is worse than its original shape, or {@code
   * null} when every other chain still holds.
   */
  public static String rejectIfOtherChainWorse(
      Map<String, ChainShape> original,
      Map<String, ChainShape> candidate,
      String currentKey,
      double maxIncrease) {
    if (original == null || candidate == null) {
      return null;
    }
    for (Map.Entry<String, ChainShape> entry : original.entrySet()) {
      if (entry.getKey().equals(currentKey)) {
        continue;
      }
      ChainShape now = candidate.get(entry.getKey());
      String reason = rejectReason(entry.getValue(), now, maxIncrease);
      if (reason != null) {
        return "other RF chain worse: " + reason;
      }
    }
    return null;
  }

  static boolean longerByMoreThan(double candidate, double original, double maxIncrease) {
    if (!Double.isFinite(candidate) || !Double.isFinite(original) || original <= 0.0) {
      return candidate > original;
    }
    return candidate > original * (1.0 + maxIncrease);
  }

  private record ImpedanceError(double maxErrorOhm, boolean usedDefaultTarget) {}

  private static ImpedanceError impedanceError(
      RoutingBoard board,
      RfMeasuredGeometry.Board geometry,
      RfSurrogateScorer.ScorableChain chain) {
    List<String> nets = new ArrayList<>(chain.netNames());
    double maxError = 0.0;
    boolean usedDefault = false;
    boolean any = false;
    for (RfMeasuredGeometry.Track track : geometry.tracks()) {
      if (track.net() == null || !nets.contains(track.net()) || track.widthMm() <= 0.0) {
        continue;
      }
      Double z0 =
          RfChainMeasurement.impedance(
              track.widthMm(),
              geometry.stackup().dielectricHeightMm(),
              geometry.stackup().copperThicknessMm(),
              geometry.stackup().epsilonR());
      if (z0 == null) {
        continue;
      }
      Target target = targetOhm(board, track.net());
      usedDefault = usedDefault || target.usedDefault();
      maxError = Math.max(maxError, StrictMath.abs(z0 - target.ohm()));
      any = true;
    }
    return new ImpedanceError(any ? maxError : 0.0, usedDefault);
  }

  private record Target(double ohm, boolean usedDefault) {}

  private static Target targetOhm(RoutingBoard board, String netName) {
    if (board == null || board.rules == null || board.rules.nets == null || netName == null) {
      return new Target(DEFAULT_TARGET_OHM, true);
    }
    Net net = board.rules.nets.get(netName, 1);
    if (net != null && net.getNetClass() != null && net.getNetClass().getRfSpec() != null) {
      Double impedance = net.getNetClass().getRfSpec().impedanceOhm();
      if (impedance != null && Double.isFinite(impedance) && impedance > 0.0) {
        return new Target(impedance, false);
      }
    }
    return new Target(DEFAULT_TARGET_OHM, true);
  }
}
