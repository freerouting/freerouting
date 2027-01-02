package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.library.Package;
import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Scores whole RF chains. A chain is refused when its nets or its two ends are unclear, when a net
 * has no frequency, when the frequency is unsupported, or when a required input cannot be measured.
 * A feature outside the training range is scored and marked. Scoring does not change the board.
 */
public final class RfSurrogateScorer {

  private RfSurrogateScorer() {}

  /** Score or refusal for one net that belongs to an RF chain. */
  public record ChainScore(
      String netName,
      Double score,
      Double frequencyMhz,
      String refusal,
      Double deltaS11,
      Double deltaS21,
      Double knownError,
      String outsideTrainingRange) {

    ChainScore withNet(String name) {
      return new ChainScore(
          name, score, frequencyMhz, refusal, deltaS11, deltaS21, knownError, outsideTrainingRange);
    }
  }

  /** One RF chain that can be scored, in a fixed net order. */
  public record ScorableChain(
      List<String> netNames,
      Set<Integer> netNumbers,
      int frequencyMhz,
      String startPad,
      String endPad) {}

  private static final java.util.regex.Pattern SHORT_FREQUENCY =
      java.util.regex.Pattern.compile(
          "(?:^|,)RF_(?:.*_)?(\\d+(?:\\.\\d+)?)(M|G)(?:HZ)?(?:_|$|,)",
          java.util.regex.Pattern.CASE_INSENSITIVE);

  /**
   * Chains for layout placement. Besides the usual RF names, a short frequency in an RF net class
   * such as {@code RF_50R,RF_870M} counts. {@code model} may be {@code null}.
   */
  public static List<ScorableChain> placementChains(RoutingBoard board, RfSurrogateModel model) {
    List<ScorableChain> result = new ArrayList<>();
    if (board == null || board.rules == null) {
      return result;
    }
    for (Chain chain : buildChains(board, model, true)) {
      if (chain.refusal == null
          && chain.scoredFrequencyMhz != null
          && chain.startPad != null
          && chain.endPad != null) {
        result.add(
            new ScorableChain(
                chain.netNames,
                chain.netNumbers,
                chain.scoredFrequencyMhz,
                chain.startPad,
                chain.endPad));
      }
    }
    result.sort((a, b) -> chainKey(a.netNames()).compareTo(chainKey(b.netNames())));
    return result;
  }

  /** Scores a chain found by {@link #placementChains}. */
  public static ChainScore scorePlacementChain(
      RoutingBoard board,
      RfSurrogateModel model,
      ScorableChain wanted,
      Map<String, Double> referenceInputs) {
    for (Chain chain : buildChains(board, model, true)) {
      if (chain.netNumbers.equals(wanted.netNumbers())) {
        return scoreChain(board, model, chain, Map.of(), referenceInputs);
      }
    }
    return refuse(wanted.netNames().get(0), (double) wanted.frequencyMhz(), "chain is unclear");
  }

  private static Double shortFrequencyMhz(Net net) {
    if (net.getNetClass() == null || net.getNetClass().getExportName() == null) {
      return null;
    }
    java.util.regex.Matcher matcher = SHORT_FREQUENCY.matcher(net.getNetClass().getExportName());
    if (!matcher.find()) {
      return null;
    }
    double value = Double.parseDouble(matcher.group(1));
    return "G".equalsIgnoreCase(matcher.group(2)) ? value * 1000.0 : value;
  }

  /** Returns the chains that the model can score, ordered by the lowest net number. */
  public static List<ScorableChain> scorableChains(RoutingBoard board, RfSurrogateModel model) {
    List<ScorableChain> result = new ArrayList<>();
    if (board == null || board.rules == null || model == null) {
      return result;
    }
    for (Chain chain : buildChains(board, model)) {
      if (chain.refusal == null && chain.scoredFrequencyMhz != null) {
        result.add(
            new ScorableChain(
                chain.netNames,
                chain.netNumbers,
                chain.scoredFrequencyMhz,
                chain.startPad,
                chain.endPad));
      }
    }
    result.sort((a, b) -> Integer.compare(minNet(a.netNumbers()), minNet(b.netNumbers())));
    return result;
  }

  /**
   * Returns scorable chains using the four surrogate frequencies, without a loaded model. Used by
   * the shortest-chain test scorer.
   */
  public static List<ScorableChain> scorableChains(RoutingBoard board) {
    List<ScorableChain> result = new ArrayList<>();
    if (board == null || board.rules == null) {
      return result;
    }
    for (Chain chain : buildChains(board, null)) {
      if (chain.refusal == null && chain.scoredFrequencyMhz != null) {
        result.add(
            new ScorableChain(
                chain.netNames,
                chain.netNumbers,
                chain.scoredFrequencyMhz,
                chain.startPad,
                chain.endPad));
      }
    }
    result.sort((a, b) -> Integer.compare(minNet(a.netNumbers()), minNet(b.netNumbers())));
    return result;
  }

  private static int minNet(Set<Integer> nets) {
    int min = Integer.MAX_VALUE;
    for (int net : nets) {
      min = Math.min(min, net);
    }
    return min;
  }

  /**
   * Scores one scorable chain. This does not depend on {@code rf_nets} being present, so a board
   * snapshot that dropped those results can still be scored.
   */
  public static ChainScore scoreScorableChain(
      RoutingBoard board,
      RfSurrogateModel model,
      ScorableChain wanted,
      Map<String, double[]> movesMm) {
    if (board == null || board.rules == null || model == null || wanted == null) {
      return refuse(
          wanted == null || wanted.netNames().isEmpty() ? "" : wanted.netNames().get(0),
          wanted == null ? null : (double) wanted.frequencyMhz(),
          "chain is unclear");
    }
    return scoreScorableChain(board, model, wanted, movesMm, null);
  }

  /**
   * Scores one scorable chain against the original measured inputs of the same chain. A {@code
   * null} reference uses the current layout as the reference.
   */
  public static ChainScore scoreScorableChain(
      RoutingBoard board,
      RfSurrogateModel model,
      ScorableChain wanted,
      Map<String, double[]> movesMm,
      Map<String, Double> referenceInputs) {
    if (board == null || board.rules == null || model == null || wanted == null) {
      return refuse(
          wanted == null || wanted.netNames().isEmpty() ? "" : wanted.netNames().get(0),
          wanted == null ? null : (double) wanted.frequencyMhz(),
          "chain is unclear");
    }
    for (Chain chain : buildChains(board, model)) {
      if (chain.netNumbers.equals(wanted.netNumbers())) {
        return scoreChain(
            board, model, chain, movesMm == null ? Map.of() : movesMm, referenceInputs);
      }
    }
    return refuse(wanted.netNames().get(0), (double) wanted.frequencyMhz(), "chain is unclear");
  }

  /** Measured layout inputs of one scorable chain, after scoring-time segment joining. */
  public static Map<String, Double> measuredInputs(
      RoutingBoard board, RfSurrogateModel model, ScorableChain wanted) {
    if (board == null || model == null || wanted == null || !model.usesMeasuredInputs()) {
      return null;
    }
    if (wanted.startPad() == null || wanted.endPad() == null) {
      return null;
    }
    RfChainMeasurement.Result measured =
        RfChainMeasurement.measureForScoring(
            RfBoardGeometry.fromBoardForScoring(board), wanted.startPad(), wanted.endPad());
    return measured.ok() ? measured.inputs() : null;
  }

  /** Measured layout inputs of one scorable chain, without a loaded model. */
  public static Map<String, Double> measuredInputs(RoutingBoard board, ScorableChain wanted) {
    if (board == null || wanted == null) {
      return null;
    }
    if (wanted.startPad() == null || wanted.endPad() == null) {
      return null;
    }
    RfChainMeasurement.Result measured =
        RfChainMeasurement.measureForScoring(
            RfBoardGeometry.fromBoardForScoring(board), wanted.startPad(), wanted.endPad());
    return measured.ok() ? measured.inputs() : null;
  }

  /** Scores every RF net. Nets in the same chain share one result. */
  public static List<ChainScore> scoreBoard(RoutingBoard board, RfSurrogateModel model) {
    return scoreBoard(board, model, Map.of());
  }

  /** Scores every RF net, using placement moves relative to the starting positions. */
  public static List<ChainScore> scoreBoard(
      RoutingBoard board, RfSurrogateModel model, Map<String, double[]> movesMm) {
    return scoreBoard(board, model, movesMm, null);
  }

  /**
   * Scores every RF net against the stored original inputs of each chain. A missing original uses
   * the current layout as the reference.
   */
  public static List<ChainScore> scoreBoard(
      RoutingBoard board,
      RfSurrogateModel model,
      Map<String, double[]> movesMm,
      Map<String, Map<String, Double>> originalInputs) {
    List<ChainScore> results = new ArrayList<>();
    if (board == null || board.rules == null || model == null) {
      return results;
    }
    List<Chain> chains = buildChains(board, model);
    Map<String, ChainScore> byNet = new LinkedHashMap<>();
    for (Chain chain : chains) {
      Map<String, Double> reference =
          originalInputs == null ? null : originalInputs.get(chainKey(chain.netNames));
      ChainScore scored = scoreChain(board, model, chain, movesMm, reference);
      for (String netName : chain.netNames) {
        byNet.put(netName, scored.withNet(netName));
      }
    }
    for (RfNetResult setup : board.rules.getRfNetResults()) {
      ChainScore existing = byNet.get(setup.netName());
      if (existing != null) {
        results.add(existing);
      } else {
        results.add(
            refuse(setup.netName(), frequencyMhz(board, setup.netName()), "chain is unclear"));
      }
    }
    return results;
  }

  /** Measured inputs of every scorable chain, keyed by the chain net names. */
  public static Map<String, Map<String, Double>> captureOriginals(
      RoutingBoard board, RfSurrogateModel model) {
    Map<String, Map<String, Double>> originals = new LinkedHashMap<>();
    if (board == null || model == null) {
      return originals;
    }
    for (ScorableChain chain : scorableChains(board, model)) {
      Map<String, Double> inputs = measuredInputs(board, model, chain);
      if (inputs != null) {
        originals.put(chainKey(chain.netNames()), inputs);
      }
    }
    return originals;
  }

  /** Measured inputs of every scorable chain, without a loaded model. */
  public static Map<String, Map<String, Double>> captureOriginals(RoutingBoard board) {
    Map<String, Map<String, Double>> originals = new LinkedHashMap<>();
    if (board == null) {
      return originals;
    }
    for (ScorableChain chain : scorableChains(board)) {
      Map<String, Double> inputs = measuredInputs(board, chain);
      if (inputs != null) {
        originals.put(chainKey(chain.netNames()), inputs);
      }
    }
    return originals;
  }

  /** Stable key for one chain. */
  public static String chainKey(List<String> netNames) {
    return netNames == null ? "" : String.join(",", netNames);
  }

  /** Logs each score or refusal. Routing is not changed. */
  public static void report(RoutingBoard board, RfSurrogateModel model) {
    report(board, model, null);
  }

  /**
   * Logs each score or refusal against the original layout of the same chain. A {@code null}
   * original map scores each layout against itself.
   */
  public static void report(
      RoutingBoard board, RfSurrogateModel model, Map<String, Map<String, Double>> originalInputs) {
    for (ChainScore score : scoreBoard(board, model, Map.of(), originalInputs)) {
      if (score.refusal() != null) {
        FRLogger.info(
            "RF surrogate refused net '"
                + score.netName()
                + "': "
                + score.refusal()
                + ". The routing is not changed.");
      } else {
        String outside =
            score.outsideTrainingRange() == null || score.outsideTrainingRange().isBlank()
                ? ""
                : " outside training range: " + score.outsideTrainingRange() + ".";
        String against =
            originalInputs == null ? " against itself" : " against the original layout";
        FRLogger.info(
            "RF surrogate score for net '"
                + score.netName()
                + "': "
                + score.score()
                + " at "
                + score.frequencyMhz()
                + " MHz"
                + against
                + "."
                + outside
                + " The score is an estimate and does not replace simulation or measurement.");
      }
    }
  }

  private static ChainScore scoreChain(
      RoutingBoard board,
      RfSurrogateModel model,
      Chain chain,
      Map<String, double[]> movesMm,
      Map<String, Double> referenceInputs) {
    String first = chain.netNames.get(0);
    if (chain.refusal != null) {
      Double reported =
          chain.scoredFrequencyMhz == null
              ? chain.frequencyMhz
              : chain.scoredFrequencyMhz.doubleValue();
      return refuse(first, reported, chain.refusal);
    }
    if (model.usesMeasuredInputs()) {
      return scoreMeasured(board, model, chain, referenceInputs);
    }
    double[] features =
        RfSurrogateFeatures.fromBoard(
            board, model, chain.netNumbers, chain.scoredFrequencyMhz, movesMm);
    String outside = model.featureOutsideRange(features);
    if (outside != null) {
      return refuse(
          first, (double) chain.scoredFrequencyMhz, "feature outside training range: " + outside);
    }
    RfSurrogateModel.Score score = model.score(chain.scoredFrequencyMhz, features);
    return new ChainScore(
        first,
        score.value(),
        (double) chain.scoredFrequencyMhz,
        null,
        finiteOrNull(score.deltaS11()),
        finiteOrNull(score.deltaS21()),
        score.knownError(),
        null);
  }

  private static ChainScore scoreMeasured(
      RoutingBoard board,
      RfSurrogateModel model,
      Chain chain,
      Map<String, Double> referenceInputs) {
    String first = chain.netNames.get(0);
    if (chain.startPad == null || chain.endPad == null) {
      return refuse(first, (double) chain.scoredFrequencyMhz, "required input cannot be measured");
    }
    RfChainMeasurement.Result measured =
        RfChainMeasurement.measureForScoring(
            RfBoardGeometry.fromBoardForScoring(board), chain.startPad, chain.endPad);
    if (!measured.ok()) {
      return refuse(first, (double) chain.scoredFrequencyMhz, "required input cannot be measured");
    }
    Map<String, Double> reference = referenceInputs == null ? measured.inputs() : referenceInputs;
    double[] features = RfMeasuredFeatures.vector(measured.inputs(), reference);
    List<String> outside = model.featuresOutsideRange(features);
    RfSurrogateModel.Score score = model.score(chain.scoredFrequencyMhz, features);
    String mark = outside.isEmpty() ? null : String.join(", ", outside);
    return new ChainScore(
        first,
        score.value(),
        (double) chain.scoredFrequencyMhz,
        null,
        finiteOrNull(score.deltaS11()),
        finiteOrNull(score.deltaS21()),
        score.knownError(),
        mark);
  }

  private static Double finiteOrNull(double value) {
    return Double.isFinite(value) ? value : null;
  }

  private static ChainScore refuse(String netName, Double frequencyMhz, String reason) {
    return new ChainScore(netName, null, frequencyMhz, reason, null, null, null, null);
  }

  private static List<Chain> buildChains(RoutingBoard board, RfSurrogateModel model) {
    return buildChains(board, model, false);
  }

  private static List<Chain> buildChains(
      RoutingBoard board, RfSurrogateModel model, boolean shortNames) {
    TreeMap<Integer, NetInfo> rfNets = new TreeMap<>();
    for (int netNumber = 1; netNumber <= board.rules.nets.maxNetNumber(); netNumber++) {
      Net net = board.rules.nets.get(netNumber);
      if (net == null) {
        continue;
      }
      RfNetSpec spec = net.getEffectiveRfSpec();
      if (spec == null || spec.frequencyHz() == null) {
        Double named = shortNames ? shortFrequencyMhz(net) : null;
        if (named != null) {
          rfNets.put(netNumber, new NetInfo(netNumber, net.name, named));
        } else if (hasRfResult(board, net.name)) {
          rfNets.put(netNumber, new NetInfo(netNumber, net.name, null));
        }
        continue;
      }
      rfNets.put(netNumber, new NetInfo(netNumber, net.name, spec.frequencyHz() / 1.0e6));
    }
    UnionFind union = new UnionFind(rfNets.keySet());
    Map<Integer, List<Integer>> componentNets = new LinkedHashMap<>();
    for (Pin pin : board.getPins()) {
      Component component = board.components.get(pin.getComponentId());
      if (component == null) {
        continue;
      }
      for (int i = 0; i < pin.netCount(); i++) {
        int netNumber = pin.getNetNumber(i);
        if (!rfNets.containsKey(netNumber)) {
          continue;
        }
        componentNets.computeIfAbsent(component.id, key -> new ArrayList<>()).add(netNumber);
      }
    }
    for (Map.Entry<Integer, List<Integer>> entry : componentNets.entrySet()) {
      Component component = board.components.get(entry.getKey());
      if (component == null || !joinsChain(component)) {
        continue;
      }
      List<Integer> nets = unique(entry.getValue());
      for (int i = 1; i < nets.size(); i++) {
        union.union(nets.get(0), nets.get(i));
      }
    }
    Map<Integer, List<NetInfo>> grouped = new TreeMap<>();
    for (NetInfo info : rfNets.values()) {
      grouped.computeIfAbsent(union.find(info.netNumber), key -> new ArrayList<>()).add(info);
    }
    List<Chain> chains = new ArrayList<>();
    for (List<NetInfo> members : grouped.values()) {
      members.sort((a, b) -> Integer.compare(a.netNumber, b.netNumber));
      Chain chain = finishChain(board, model, members, componentNets);
      if (shortNames && members.size() == 1 && "chain ends are unclear".equals(chain.refusal)) {
        chain = singleNetChain(board, model, members.get(0));
      }
      chains.add(chain);
    }
    return chains;
  }

  /**
   * A lone RF net, such as the line between an amplifier and its coupling capacitor. The path runs
   * between the two parts with the most pins.
   */
  private static Chain singleNetChain(RoutingBoard board, RfSurrogateModel model, NetInfo net) {
    List<String> names = List.of(net.name);
    Set<Integer> numbers = Set.of(net.netNumber);
    Integer scored =
        model == null
            ? nearestDefaultFrequency(net.frequencyMhz)
            : model.nearestFrequencyMhz(net.frequencyMhz);
    if (scored == null) {
      return new Chain(
          names, numbers, net.frequencyMhz, null, "frequency is unsupported", null, null);
    }
    TreeMap<String, String> byPart = new TreeMap<>();
    Map<String, Integer> size = new java.util.HashMap<>();
    for (Pin pin : board.getPins()) {
      Component component = board.components.get(pin.getComponentId());
      if (!pin.containsNet(net.netNumber) || component == null || component.name == null) {
        continue;
      }
      String id = component.name + "." + pin.name();
      byPart.merge(component.name, id, (a, b) -> a.compareTo(b) <= 0 ? a : b);
      size.put(
          component.name,
          (isConnector(component) ? 100_000 : 0)
              + (component.getPackage() == null ? 0 : component.getPackage().pinCount()));
    }
    List<String> parts = new ArrayList<>(byPart.keySet());
    if (parts.size() < 2) {
      return new Chain(
          names, numbers, net.frequencyMhz, null, "chain ends are unclear", null, null);
    }
    parts.sort((a, b) -> Integer.compare(size.get(b), size.get(a)));
    return new Chain(
        names,
        numbers,
        net.frequencyMhz,
        scored,
        null,
        byPart.get(parts.get(0)),
        byPart.get(parts.get(1)));
  }

  private static Chain finishChain(
      RoutingBoard board,
      RfSurrogateModel model,
      List<NetInfo> members,
      Map<Integer, List<Integer>> componentNets) {
    List<String> names = new ArrayList<>();
    Set<Integer> numbers = new LinkedHashSet<>();
    Double frequency = null;
    for (NetInfo member : members) {
      names.add(member.name);
      numbers.add(member.netNumber);
      if (member.frequencyMhz == null) {
        return new Chain(names, numbers, null, null, "net has no frequency", null, null);
      }
      if (frequency == null) {
        frequency = member.frequencyMhz;
      } else if (StrictMath.abs(member.frequencyMhz - frequency) / frequency > 0.05) {
        return new Chain(names, numbers, frequency, null, "chain frequencies disagree", null, null);
      }
    }
    List<String> ends = new ArrayList<>();
    List<Integer> endNets = new ArrayList<>();
    for (NetInfo member : members) {
      int joins = 0;
      boolean connector = false;
      for (Pin pin : board.getPins()) {
        if (!pin.containsNet(member.netNumber)) {
          continue;
        }
        Component component = board.components.get(pin.getComponentId());
        if (component == null) {
          continue;
        }
        if (isConnector(component)) {
          connector = true;
        }
        List<Integer> nets = unique(componentNets.getOrDefault(component.id, List.of()));
        if (joinsChain(component) && nets.size() >= 2 && nets.contains(member.netNumber)) {
          joins++;
        }
      }
      if (connector || joins <= 1) {
        ends.add(member.name);
        endNets.add(member.netNumber);
      }
    }
    if (ends.size() != 2) {
      return new Chain(names, numbers, frequency, null, "chain ends are unclear", null, null);
    }
    Integer scored =
        model == null ? nearestDefaultFrequency(frequency) : model.nearestFrequencyMhz(frequency);
    if (scored == null) {
      return new Chain(names, numbers, frequency, null, "frequency is unsupported", null, null);
    }
    String startPad = padOnNet(board, endNets.get(0));
    String endPad = padOnNet(board, endNets.get(1));
    return new Chain(names, numbers, frequency, scored, null, startPad, endPad);
  }

  private static Integer nearestDefaultFrequency(double frequencyMhz) {
    int[] supported = {145, 435, 870, 1296};
    Integer best = null;
    double bestDelta = Double.POSITIVE_INFINITY;
    for (int frequency : supported) {
      double delta = StrictMath.abs(frequencyMhz - frequency) / frequency;
      if (delta < bestDelta) {
        bestDelta = delta;
        best = frequency;
      }
    }
    if (best == null || bestDelta > 0.05) {
      return null;
    }
    return best;
  }

  private static String padOnNet(RoutingBoard board, int netNumber) {
    String connector = null;
    String other = null;
    for (Pin pin : board.getPins()) {
      if (!pin.containsNet(netNumber)) {
        continue;
      }
      Component component = board.components.get(pin.getComponentId());
      if (component == null) {
        continue;
      }
      String id = component.name + "." + pin.name();
      if (isConnector(component)) {
        if (connector == null || id.compareTo(connector) < 0) {
          connector = id;
        }
      } else if (other == null || id.compareTo(other) < 0) {
        other = id;
      }
    }
    return connector != null ? connector : other;
  }

  private static boolean joinsChain(Component component) {
    Package pack = component.getPackage();
    int pins = pack == null ? 0 : pack.pinCount();
    if (pins == 2) {
      return true;
    }
    return isFilter(component);
  }

  private static boolean isFilter(Component component) {
    String text =
        ((component.name == null ? "" : component.name)
                + " "
                + (component.getPackage() == null ? "" : component.getPackage().name)
                + " "
                + (component.getPartNumber() == null ? "" : component.getPartNumber()))
            .toLowerCase(Locale.ROOT);
    return text.contains("filter")
        || text.contains("saw")
        || (component.name != null && component.name.toUpperCase(Locale.ROOT).startsWith("FL"));
  }

  private static boolean isConnector(Component component) {
    String text =
        ((component.name == null ? "" : component.name)
                + " "
                + (component.getPackage() == null ? "" : component.getPackage().name))
            .toLowerCase(Locale.ROOT);
    return text.startsWith("j")
        || text.contains("conn")
        || text.contains("sma")
        || text.contains("usb");
  }

  private static boolean hasRfResult(RoutingBoard board, String netName) {
    for (RfNetResult result : board.rules.getRfNetResults()) {
      if (netName.equals(result.netName())) {
        return true;
      }
    }
    return false;
  }

  private static Double frequencyMhz(RoutingBoard board, String netName) {
    Net net = board.rules.nets.get(netName, 1);
    if (net == null
        || net.getEffectiveRfSpec() == null
        || net.getEffectiveRfSpec().frequencyHz() == null) {
      return null;
    }
    return net.getEffectiveRfSpec().frequencyHz() / 1.0e6;
  }

  private static List<Integer> unique(List<Integer> values) {
    List<Integer> out = new ArrayList<>();
    for (Integer value : values) {
      if (!out.contains(value)) {
        out.add(value);
      }
    }
    out.sort(Integer::compare);
    return out;
  }

  private record NetInfo(int netNumber, String name, Double frequencyMhz) {}

  private static final class Chain {
    final List<String> netNames;
    final Set<Integer> netNumbers;
    final Double frequencyMhz;
    final Integer scoredFrequencyMhz;
    final String refusal;
    final String startPad;
    final String endPad;

    Chain(
        List<String> netNames,
        Set<Integer> netNumbers,
        Double frequencyMhz,
        Integer scoredFrequencyMhz,
        String refusal,
        String startPad,
        String endPad) {
      this.netNames = List.copyOf(netNames);
      this.netNumbers = Set.copyOf(netNumbers);
      this.frequencyMhz = frequencyMhz;
      this.scoredFrequencyMhz = scoredFrequencyMhz;
      this.refusal = refusal;
      this.startPad = startPad;
      this.endPad = endPad;
    }
  }

  private static final class UnionFind {
    private final Map<Integer, Integer> parent = new TreeMap<>();

    UnionFind(Set<Integer> values) {
      for (Integer value : values) {
        parent.put(value, value);
      }
    }

    int find(int value) {
      int current = value;
      while (parent.get(current) != current) {
        current = parent.get(current);
      }
      return current;
    }

    void union(int a, int b) {
      int pa = find(a);
      int pb = find(b);
      if (pa == pb) {
        return;
      }
      if (pa < pb) {
        parent.put(pb, pa);
      } else {
        parent.put(pa, pb);
      }
    }
  }
}
