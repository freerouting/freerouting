package app.freerouting.rules;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Decides whether a neural candidate score is a real gain. The network is asked both ways, because
 * a layout scored against itself is not always zero.
 */
public final class RfNeuralAcceptance {

  /** Length and distance inputs that may move by a fraction of a millimetre. */
  public static final String[] LENGTH_DISTANCE_KEYS = {
    "path_length_mm",
    "chain_copper_length_mm",
    "stub_length_total_mm",
    "return_via_min_mm",
    "return_via_mean_mm",
    "ground_gap_min_mm",
    "ground_gap_mean_mm",
    "start_end_distance_mm"
  };

  private static final String[] COUNT_KEYS = {
    "bend_count", "return_via_count", "n_signal_vias", "path_connected"
  };

  private RfNeuralAcceptance() {}

  /** Candidate score against the original, minus the original score against itself. */
  public static double gain(double candidateScore, double originalScore) {
    return candidateScore - originalScore;
  }

  /**
   * Forward gain, backward gain and their mean. A real improvement has a positive forward gain and
   * a negative backward gain.
   */
  public record BidirectionalGain(
      double forward, double backward, double combined, boolean signsAgree) {

    /** True when both signs agree and the combined gain is larger than the known error. */
    public boolean accepted(double knownError) {
      return signsAgree && combined > knownError;
    }
  }

  /**
   * Forward: candidate against the original, minus the original against itself. Backward: original
   * against the candidate, minus the candidate against itself.
   */
  public static BidirectionalGain bidirectional(
      double candidateAgainstOriginal,
      double originalAgainstSelf,
      double originalAgainstCandidate,
      double candidateAgainstSelf) {
    double forward = candidateAgainstOriginal - originalAgainstSelf;
    double backward = originalAgainstCandidate - candidateAgainstSelf;
    double combined = 0.5 * (forward - backward);
    boolean signs = forward > 0.0 && backward < 0.0;
    return new BidirectionalGain(forward, backward, combined, signs);
  }

  /**
   * Lowest combined gain after {@code count} fixed perturbations. The unperturbed candidate is
   * included. Returns the candidate's forward and backward gains together with that lowest combined
   * value. {@code signsAgree} is true only when the candidate and every perturbation have a
   * positive forward gain and a negative backward gain.
   */
  public static BidirectionalGain lowestBidirectional(
      RfSurrogateModel model,
      int frequencyMhz,
      Map<String, Double> candidate,
      Map<String, Double> original,
      double perturbationMm,
      int count) {
    BidirectionalGain first = scoreBidirectional(model, frequencyMhz, candidate, original);
    double lowest = first.combined();
    boolean signs = first.signsAgree();
    int variations = Math.max(count, 0);
    for (int index = 0; index < variations; index++) {
      Map<String, Double> perturbed = perturb(candidate, perturbationMm, index);
      BidirectionalGain next = scoreBidirectional(model, frequencyMhz, perturbed, original);
      lowest = Math.min(lowest, next.combined());
      signs = signs && next.signsAgree();
    }
    return new BidirectionalGain(first.forward(), first.backward(), lowest, signs);
  }

  /** Lowest bidirectional combined gain for the shortest-chain test scorer. */
  public static BidirectionalGain lowestShortestBidirectional(
      Map<String, Double> candidate,
      Map<String, Double> original,
      double perturbationMm,
      int count) {
    BidirectionalGain first = shortestBidirectional(candidate, original);
    double lowest = first.combined();
    boolean signs = first.signsAgree();
    int variations = Math.max(count, 0);
    for (int index = 0; index < variations; index++) {
      Map<String, Double> perturbed = perturb(candidate, perturbationMm, index);
      BidirectionalGain next = shortestBidirectional(perturbed, original);
      lowest = Math.min(lowest, next.combined());
      signs = signs && next.signsAgree();
    }
    return new BidirectionalGain(first.forward(), first.backward(), lowest, signs);
  }

  /**
   * Returns {@code true} when every measured input is the same, or differs by less than {@code
   * identicalMm} for a length or distance.
   */
  public static boolean nearlyIdentical(
      Map<String, Double> candidate, Map<String, Double> original, double identicalMm) {
    if (candidate == null || original == null) {
      return false;
    }
    for (String key : COUNT_KEYS) {
      if (!sameCount(candidate.get(key), original.get(key))) {
        return false;
      }
    }
    for (String key : RfMeasuredFeatures.LAYOUT_KEYS) {
      if (isCount(key)) {
        continue;
      }
      if (!sameMeasure(candidate.get(key), original.get(key), identicalMm)) {
        return false;
      }
    }
    return true;
  }

  /** Largest absolute length or distance change, in millimetres. */
  public static double changeMm(Map<String, Double> candidate, Map<String, Double> original) {
    double largest = 0.0;
    if (candidate == null || original == null) {
      return largest;
    }
    for (String key : LENGTH_DISTANCE_KEYS) {
      Double left = candidate.get(key);
      Double right = original.get(key);
      if (left == null || right == null || !Double.isFinite(left) || !Double.isFinite(right)) {
        continue;
      }
      largest = Math.max(largest, StrictMath.abs(left - right));
    }
    return largest;
  }

  /**
   * Lowest gain after {@code count} fixed perturbations of the candidate length and distance
   * inputs. Both the candidate and each perturbation are scored against {@code original}.
   */
  public static double lowestGain(
      RfSurrogateModel model,
      int frequencyMhz,
      Map<String, Double> candidate,
      Map<String, Double> original,
      double originalScore,
      double perturbationMm,
      int count) {
    double lowest = gain(score(model, frequencyMhz, candidate, original), originalScore);
    int variations = Math.max(count, 0);
    for (int index = 0; index < variations; index++) {
      Map<String, Double> perturbed = perturb(candidate, perturbationMm, index);
      lowest =
          Math.min(lowest, gain(score(model, frequencyMhz, perturbed, original), originalScore));
    }
    return lowest;
  }

  /** Lowest shortest-chain gain, using the negated path length as the score. */
  public static double lowestShortestGain(
      Map<String, Double> candidate,
      Map<String, Double> original,
      double originalScore,
      double perturbationMm,
      int count) {
    double lowest = gain(shortestScore(candidate), originalScore);
    int variations = Math.max(count, 0);
    for (int index = 0; index < variations; index++) {
      Map<String, Double> perturbed = perturb(candidate, perturbationMm, index);
      lowest = Math.min(lowest, gain(shortestScore(perturbed), originalScore));
    }
    return lowest;
  }

  /** Score that prefers the shortest measured path. Higher is better. */
  public static double shortestScore(Map<String, Double> layout) {
    if (layout == null) {
      return Double.NEGATIVE_INFINITY;
    }
    Double path = layout.get("path_length_mm");
    if (path == null || !Double.isFinite(path)) {
      return Double.NEGATIVE_INFINITY;
    }
    return -path;
  }

  static Map<String, Double> perturb(
      Map<String, Double> candidate, double perturbationMm, int index) {
    Map<String, Double> copy = new LinkedHashMap<>();
    if (candidate != null) {
      copy.putAll(candidate);
    }
    double amplitude = perturbationMm * ((index % 4) + 1) / 4.0;
    for (int keyIndex = 0; keyIndex < LENGTH_DISTANCE_KEYS.length; keyIndex++) {
      String key = LENGTH_DISTANCE_KEYS[keyIndex];
      Double value = copy.get(key);
      if (value == null || !Double.isFinite(value)) {
        continue;
      }
      int sign = (((index + keyIndex) & 1) == 0) ? 1 : -1;
      if (((index >> (keyIndex % 5)) & 1) != 0) {
        sign = -sign;
      }
      copy.put(key, value + sign * amplitude);
    }
    return copy;
  }

  private static BidirectionalGain scoreBidirectional(
      RfSurrogateModel model,
      int frequencyMhz,
      Map<String, Double> candidate,
      Map<String, Double> original) {
    return bidirectional(
        score(model, frequencyMhz, candidate, original),
        score(model, frequencyMhz, original, original),
        score(model, frequencyMhz, original, candidate),
        score(model, frequencyMhz, candidate, candidate));
  }

  private static BidirectionalGain shortestBidirectional(
      Map<String, Double> candidate, Map<String, Double> original) {
    double candidateScore = shortestScore(candidate);
    double originalScore = shortestScore(original);
    return bidirectional(candidateScore, originalScore, originalScore, candidateScore);
  }

  private static double score(
      RfSurrogateModel model,
      int frequencyMhz,
      Map<String, Double> layout,
      Map<String, Double> original) {
    return model.score(frequencyMhz, RfMeasuredFeatures.vector(layout, original)).value();
  }

  private static boolean isCount(String key) {
    for (String count : COUNT_KEYS) {
      if (count.equals(key)) {
        return true;
      }
    }
    return false;
  }

  private static boolean sameCount(Double left, Double right) {
    if (left == null && right == null) {
      return true;
    }
    if (left == null || right == null || !Double.isFinite(left) || !Double.isFinite(right)) {
      return false;
    }
    return left.doubleValue() == right.doubleValue();
  }

  private static boolean sameMeasure(Double left, Double right, double identicalMm) {
    if (left == null && right == null) {
      return true;
    }
    if (left == null || right == null || !Double.isFinite(left) || !Double.isFinite(right)) {
      return false;
    }
    return StrictMath.abs(left - right) < identicalMm;
  }
}
