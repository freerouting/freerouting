package app.freerouting.rules;

import app.freerouting.board.model.items.Pin;
import app.freerouting.board.state.Communication;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Headless rule synthesis and pre-route feasibility advisor for differential pairs and length
 * tuning. Bridges beginner inputs (auto-detection, target impedance in ohms, "Match Longest") with
 * DRC-safe physical board rules without any GUI dependencies.
 */
public final class TuningRuleAdvisor {

  private static final double DEFAULT_AUTO_MAX_SKEW_UM = 500.0;
  private static final double DEFAULT_AUTO_MAX_UNCOUPLED_UM = 5000.0;
  private static final String DIFF_NETCLASS_PREFIX = "fr_diff_";

  private TuningRuleAdvisor() {}

  /** Pre-route physical feasibility classification for a pair or length-constrained net. */
  public enum FeasibilityStatus {
    OK,
    CLAMPED_TO_DRC,
    TIGHT_CORRIDOR,
    IMPOSSIBLE_LENGTH,
    UNCONSTRAINED
  }

  /** Evaluated advice for a single differential pair. */
  public record PairAdvice(
      String baseName,
      String posNetName,
      String negNetName,
      Double targetZdiffOhms,
      double widthUm,
      double gapUm,
      double maxSkewUm,
      FeasibilityStatus status,
      String detail) {}

  /** Evaluated advice for a single-ended net or bus member. */
  public record LengthAdvice(
      int netNumber,
      String netName,
      String groupName,
      double currentLengthUm,
      double minLengthUm,
      double maxLengthUm,
      double minFlightUm,
      double recommendedMeanderGapUm,
      FeasibilityStatus status,
      String detail) {}

  /** Compact rule summary for the main autorouter settings window. */
  public record BoardSummary(
      int totalPairs, int coupledPairs, int constrainedNets, int matchedGroups, int warningCount) {}

  /** Extended board summary distinguishing explicit vs. effective (class-inherited) constraints. */
  public record DetailedBoardSummary(
      int totalPairs,
      int coupledPairs,
      int unconfiguredPairs,
      int explicitConstrainedNets,
      int effectiveConstrainedNets,
      int matchedGroups,
      int warningCount) {}

  /** Runs {@link DifferentialPairDetector} while honoring suppressed/excluded pairs. */
  public static List<DifferentialPair> detectMissingPairs(BoardRules rules) {
    if (rules == null) {
      return List.of();
    }
    return DifferentialPairDetector.detect(rules);
  }

  /**
   * Excludes a differential pair from automatic re-detection and removes it from {@link
   * BoardRules#differentialPairs} if already registered. Works for unregistered preview pairs too.
   */
  public static boolean excludePair(BoardRules rules, DifferentialPair pair) {
    if (rules == null || rules.differentialPairs == null || pair == null) {
      return false;
    }
    return rules.differentialPairs.exclude(pair.baseName(), pair.positiveNet(), pair.negativeNet());
  }

  /**
   * Detects missing differential pairs (respecting exclusions) and applies DRC-clamped coupled
   * spacing and {@code 3W} meander defaults.
   */
  public static List<DifferentialPair> detectAndApplyMissingPairs(
      BoardRules rules, Communication communication, StackupProfile stackup) {
    List<DifferentialPair> detected = detectMissingPairs(rules);
    if (detected.isEmpty()) {
      return List.of();
    }
    StackupProfile effectiveStackup =
        stackup != null ? stackup : StackupProfile.inferDefault(rules.getLayerStructure());
    for (DifferentialPair pair : detected) {
      PairAdvice advice = evaluatePair(rules, communication, pair, effectiveStackup, null);
      applyPairOverride(
          rules, communication, pair, effectiveStackup, null, advice.gapUm(), advice.maxSkewUm());
    }
    return detected;
  }

  /** Evaluates a differential pair against the board rules and optional target impedance. */
  public static PairAdvice evaluatePair(
      BoardRules rules,
      Communication communication,
      DifferentialPair pair,
      StackupProfile stackup,
      Double targetZdiffOhms) {
    return evaluatePair(rules, communication, pair, stackup, targetZdiffOhms, -1);
  }

  /**
   * Evaluates a differential pair against the board rules on the specified signal layer (or the
   * first signal layer when {@code targetLayer < 0}).
   */
  public static PairAdvice evaluatePair(
      BoardRules rules,
      Communication communication,
      DifferentialPair pair,
      StackupProfile stackup,
      Double targetZdiffOhms,
      int targetLayer) {
    Objects.requireNonNull(rules, "rules cannot be null");
    Objects.requireNonNull(pair, "pair cannot be null");

    int layer = resolveSignalLayer(rules, targetLayer);
    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    double existingWidthUm = traceWidthUm(rules, communication, posNet, layer);
    double clrFloorUm = clearanceFloorUm(rules, communication, posNet, negNet, layer);
    double maxSkewUm =
        pair.hasMaxSkew() ? boardToUm(pair.maxSkew(), communication) : DEFAULT_AUTO_MAX_SKEW_UM;

    if (targetZdiffOhms != null && targetZdiffOhms > 0.0) {
      StackupProfile effectiveStackup =
          stackup != null ? stackup : StackupProfile.inferDefault(rules.getLayerStructure());
      double minWidthFloor =
          Math.max(50.0, boardToUm(rules.getMinTraceHalfWidth() * 2.0, communication));
      ImpedanceSolver.SolvedGeometry solved =
          ImpedanceSolver.solveEdgeCoupledDiffPair(
              targetZdiffOhms, effectiveStackup, minWidthFloor, clrFloorUm);
      FeasibilityStatus status =
          solved.clampedToDrc() ? FeasibilityStatus.CLAMPED_TO_DRC : FeasibilityStatus.OK;
      String detail =
          solved.clampedToDrc()
              ? String.format(
                  java.util.Locale.ROOT,
                  "Clamped by board DRC (~%.0f Ω achieved)",
                  solved.achievedOhms())
              : String.format(
                  java.util.Locale.ROOT,
                  "~%.1f Ω on %s",
                  solved.achievedOhms(),
                  effectiveStackup.name());
      return new PairAdvice(
          pair.baseName(),
          posNet.name,
          negNet.name,
          targetZdiffOhms,
          solved.traceWidthUm(),
          solved.coupledGapUm(),
          maxSkewUm,
          status,
          detail);
    }

    double gapUm =
        pair.hasCoupledSpacing()
            ? boardToUm(pair.coupledSpacing(), communication)
            : Math.max(clrFloorUm, existingWidthUm);
    FeasibilityStatus status =
        pair.hasCoupledSpacing() ? FeasibilityStatus.OK : FeasibilityStatus.UNCONSTRAINED;
    String detail =
        pair.hasCoupledSpacing()
            ? "From board rules"
            : String.format(java.util.Locale.ROOT, "Suggested %.2f mm gap", gapUm / 1000.0);
    return new PairAdvice(
        pair.baseName(),
        posNet.name,
        negNet.name,
        null,
        existingWidthUm,
        gapUm,
        maxSkewUm,
        status,
        detail);
  }

  /**
   * Applies solved or user-overridden differential pair parameters back onto {@link BoardRules},
   * isolating custom trace widths into a dedicated pair {@link NetClass} so unrelated nets on
   * {@code default} are never widened/narrowed. Also updates {@link NetMeanderConstraint} spacing
   * to {@code 3 * W}.
   */
  public static void applyPairOverride(
      BoardRules rules,
      Communication communication,
      DifferentialPair pair,
      StackupProfile stackup,
      Double targetZdiffOhms,
      double gapUm,
      double maxSkewUm) {
    applyPairOverride(rules, communication, pair, stackup, targetZdiffOhms, gapUm, maxSkewUm, -1);
  }

  /**
   * Layer-aware overload of {@link #applyPairOverride(BoardRules, Communication, DifferentialPair,
   * StackupProfile, Double, double, double)}. Preserves distinct inner-layer widths when targeting
   * a specific layer and updates all logical subnets of both pair members.
   */
  public static void applyPairOverride(
      BoardRules rules,
      Communication communication,
      DifferentialPair pair,
      StackupProfile stackup,
      Double targetZdiffOhms,
      double gapUm,
      double maxSkewUm,
      int targetLayer) {
    Objects.requireNonNull(rules, "rules cannot be null");
    Objects.requireNonNull(pair, "pair cannot be null");
    if (rules.differentialPairs == null) {
      return;
    }

    int layer = resolveSignalLayer(rules, targetLayer);
    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    double clrFloorUm = clearanceFloorUm(rules, communication, posNet, negNet, layer);
    double effectiveGapUm = Math.max(clrFloorUm, Math.max(0.0, gapUm));
    double widthUm = traceWidthUm(rules, communication, posNet, layer);

    if (targetZdiffOhms != null && targetZdiffOhms > 0.0) {
      PairAdvice solved = evaluatePair(rules, communication, pair, stackup, targetZdiffOhms, layer);
      widthUm = solved.widthUm();
      effectiveGapUm = solved.gapUm();
      assignDedicatedPairNetClass(rules, communication, pair, widthUm, targetLayer);
    }

    double gapBoard = umToBoard(effectiveGapUm, communication);
    double skewBoard = maxSkewUm > 0.0 ? umToBoard(maxSkewUm, communication) : 0.0;
    double uncoupledBoard =
        pair.hasMaxUncoupledLength()
            ? pair.maxUncoupledLength()
            : umToBoard(DEFAULT_AUTO_MAX_UNCOUPLED_UM, communication);

    rules.differentialPairs.add(
        new DifferentialPair(
            posNet,
            negNet,
            pair.baseName(),
            gapBoard,
            skewBoard,
            uncoupledBoard,
            pair.maxSkewPs()));

    // Propagate 3W meander spacing downstream across all logical subnets.
    double spacingMm = Math.max(0.15, (3.0 * widthUm) / 1000.0);
    for (Net sub : logicalSubnetsOf(posNet)) {
      propagateMeanderSpacing(sub, spacingMm, communication);
    }
    for (Net sub : logicalSubnetsOf(negNet)) {
      propagateMeanderSpacing(sub, spacingMm, communication);
    }
  }

  /**
   * Assigns an explicit trace width (in micrometers) to a differential pair using its dedicated
   * {@code fr_diff_<baseName>} net class so unrelated nets remain unaffected. Preserves distinct
   * inner-layer widths when targeting a specific layer and propagates {@code 3W} meander spacing.
   */
  public static void setPairTraceWidthUm(
      BoardRules rules,
      Communication communication,
      DifferentialPair pair,
      double widthUm,
      int targetLayer) {
    Objects.requireNonNull(rules, "rules cannot be null");
    Objects.requireNonNull(pair, "pair cannot be null");
    if (!Double.isFinite(widthUm) || widthUm <= 0.0) {
      return;
    }
    double minWidthUm =
        Math.max(25.0, boardToUm(rules.getMinTraceHalfWidth() * 2.0, communication));
    double clampedWidthUm = Math.max(minWidthUm, widthUm);
    assignDedicatedPairNetClass(rules, communication, pair, clampedWidthUm, targetLayer);

    double spacingMm = Math.max(0.15, (3.0 * clampedWidthUm) / 1000.0);
    for (Net sub : logicalSubnetsOf(pair.positiveNet())) {
      propagateMeanderSpacing(sub, spacingMm, communication);
    }
    for (Net sub : logicalSubnetsOf(pair.negativeNet())) {
      propagateMeanderSpacing(sub, spacingMm, communication);
    }
  }

  /**
   * Detaches both legs of a pair from a synthetic {@code fr_diff_<baseName>} net class back to the
   * default net class and removes the synthetic class when no other nets reference it.
   */
  public static boolean clearDedicatedPairNetClass(BoardRules rules, DifferentialPair pair) {
    if (rules == null || rules.netClasses == null || pair == null) {
      return false;
    }
    String targetName = DIFF_NETCLASS_PREFIX + pair.baseName();
    NetClass pairClass = rules.netClasses.get(targetName);
    if (pairClass == null) {
      return false;
    }
    NetClass fallback = rules.getDefaultNetClass();
    if (fallback == null || fallback == pairClass) {
      return false;
    }
    for (Net sub : logicalSubnetsOf(pair.positiveNet())) {
      if (sub.getNetClass() == pairClass) {
        sub.setClass(fallback);
      }
    }
    for (Net sub : logicalSubnetsOf(pair.negativeNet())) {
      if (sub.getNetClass() == pairClass) {
        sub.setClass(fallback);
      }
    }
    boolean stillUsed = false;
    if (rules.nets != null) {
      int maxNet = rules.nets.maxNetNumber();
      for (int i = 1; i <= maxNet; i++) {
        Net n = rules.nets.get(i);
        if (n != null && n.getNetClass() == pairClass) {
          stillUsed = true;
          break;
        }
      }
    }
    if (!stillUsed) {
      rules.netClasses.remove(pairClass);
    }
    return true;
  }

  /** Summarizes active pairs, explicit + inherited length constraints, groups, and warnings. */
  public static DetailedBoardSummary summarizeEffective(
      BoardRules rules, Communication communication) {
    if (rules == null) {
      return new DetailedBoardSummary(0, 0, 0, 0, 0, 0, 0);
    }
    int totalPairs = rules.differentialPairs != null ? rules.differentialPairs.count() : 0;
    int coupledPairs = 0;
    int warnings = 0;
    StackupProfile stackup = StackupProfile.inferDefault(rules.getLayerStructure());
    if (rules.differentialPairs != null) {
      for (DifferentialPair pair : rules.differentialPairs.all()) {
        if (pair.hasCoupledSpacing()) {
          coupledPairs++;
        }
        PairAdvice advice = evaluatePair(rules, communication, pair, stackup, null);
        if (advice.status() == FeasibilityStatus.IMPOSSIBLE_LENGTH
            || advice.status() == FeasibilityStatus.CLAMPED_TO_DRC) {
          warnings++;
        }
      }
    }

    int explicitNets = 0;
    int effectiveNets = 0;
    if (rules.nets != null) {
      java.util.Set<String> seenLogical = new java.util.HashSet<>();
      java.util.Set<String> explicitLogical = new java.util.HashSet<>();
      java.util.Set<String> effectiveLogical = new java.util.HashSet<>();
      int maxNet = rules.nets.maxNetNumber();
      for (int i = 1; i <= maxNet; i++) {
        Net net = rules.nets.get(i);
        if (net == null || net.name == null) {
          continue;
        }
        String key = net.name.toLowerCase(java.util.Locale.ROOT);
        NetLengthConstraint explicit = net.getExplicitLengthConstraint();
        if (explicit != null && explicit.isConstrained() && explicitLogical.add(key)) {
          explicitNets++;
        }
        NetLengthConstraint effective = net.getLengthConstraint();
        if (effective != null && effective.isConstrained()) {
          if (effectiveLogical.add(key)) {
            effectiveNets++;
          }
          if (seenLogical.add(key)) {
            LengthAdvice advice =
                evaluateNetLength(
                    rules, communication, net, null, effective.minLength(), effective.maxLength());
            if (advice.status() == FeasibilityStatus.IMPOSSIBLE_LENGTH) {
              warnings++;
            }
          }
        }
      }
    }

    int groups = rules.matchedLengthGroups != null ? rules.matchedLengthGroups.count() : 0;
    return new DetailedBoardSummary(
        totalPairs,
        coupledPairs,
        Math.max(0, totalPairs - coupledPairs),
        explicitNets,
        effectiveNets,
        groups,
        warnings);
  }

  /** Evaluates single-net or matched-group length feasibility before routing starts. */
  public static LengthAdvice evaluateNetLength(
      BoardRules rules,
      Communication communication,
      Net net,
      String groupName,
      double minLengthBoard,
      double maxLengthBoard) {
    Objects.requireNonNull(rules, "rules cannot be null");
    Objects.requireNonNull(net, "net cannot be null");

    int layer = resolveSignalLayer(rules, -1);
    double widthUm = traceWidthUm(rules, communication, net, layer);
    double recGapUm =
        Math.max(clearanceFloorUm(rules, communication, net, net, layer), 3.0 * widthUm);
    double currentUm = boardToUm(net.getEffectiveLengthBoardUnits(), communication);
    double minMicrometers = minLengthBoard > 0.0 ? boardToUm(minLengthBoard, communication) : 0.0;
    double maxUm = maxLengthBoard > 0.0 ? boardToUm(maxLengthBoard, communication) : 0.0;
    double flightUm = estimateManhattanFlightUm(net, communication);

    if (maxUm > 0.0 && flightUm > 0.0 && maxUm + 1e-3 < flightUm) {
      return new LengthAdvice(
          net.netNumber,
          net.name,
          groupName,
          currentUm,
          minMicrometers,
          maxUm,
          flightUm,
          recGapUm,
          FeasibilityStatus.IMPOSSIBLE_LENGTH,
          String.format(
              java.util.Locale.ROOT,
              "Max %.2f mm < %.2f mm pin flight",
              maxUm / 1000.0,
              flightUm / 1000.0));
    }

    if (minMicrometers > 0.0 && maxUm > 0.0 && minMicrometers > maxUm) {
      return new LengthAdvice(
          net.netNumber,
          net.name,
          groupName,
          currentUm,
          minMicrometers,
          maxUm,
          flightUm,
          recGapUm,
          FeasibilityStatus.IMPOSSIBLE_LENGTH,
          "Min length exceeds max length");
    }

    if (minMicrometers <= 0.0 && maxUm <= 0.0 && (groupName == null || groupName.isBlank())) {
      return new LengthAdvice(
          net.netNumber,
          net.name,
          groupName,
          currentUm,
          minMicrometers,
          maxUm,
          flightUm,
          recGapUm,
          FeasibilityStatus.UNCONSTRAINED,
          "No limit set");
    }

    return new LengthAdvice(
        net.netNumber,
        net.name,
        groupName,
        currentUm,
        minMicrometers,
        maxUm,
        flightUm,
        recGapUm,
        FeasibilityStatus.OK,
        String.format(java.util.Locale.ROOT, "3W meander gap %.2f mm", recGapUm / 1000.0));
  }

  /** Summarizes active pairs, constrained nets, matched groups, and pre-route warnings. */
  public static BoardSummary summarize(BoardRules rules, Communication communication) {
    if (rules == null) {
      return new BoardSummary(0, 0, 0, 0, 0);
    }
    int totalPairs = rules.differentialPairs != null ? rules.differentialPairs.count() : 0;
    int coupledPairs = 0;
    int warnings = 0;
    StackupProfile stackup = StackupProfile.inferDefault(rules.getLayerStructure());
    if (rules.differentialPairs != null) {
      for (DifferentialPair pair : rules.differentialPairs.all()) {
        if (pair.hasCoupledSpacing()) {
          coupledPairs++;
        }
        PairAdvice advice = evaluatePair(rules, communication, pair, stackup, null);
        if (advice.status() == FeasibilityStatus.IMPOSSIBLE_LENGTH
            || advice.status() == FeasibilityStatus.CLAMPED_TO_DRC) {
          warnings++;
        }
      }
    }

    int constrainedNets = 0;
    if (rules.nets != null) {
      for (int i = 1; i <= rules.nets.maxNetNumber(); i++) {
        Net net = rules.nets.get(i);
        if (net == null) {
          continue;
        }
        NetLengthConstraint c = net.getExplicitLengthConstraint();
        if (c != null && c.isConstrained()) {
          constrainedNets++;
          LengthAdvice advice =
              evaluateNetLength(rules, communication, net, null, c.minLength(), c.maxLength());
          if (advice.status() == FeasibilityStatus.IMPOSSIBLE_LENGTH) {
            warnings++;
          }
        }
      }
    }

    int groups = rules.matchedLengthGroups != null ? rules.matchedLengthGroups.count() : 0;
    return new BoardSummary(totalPairs, coupledPairs, constrainedNets, groups, warnings);
  }

  private static void assignDedicatedPairNetClass(
      BoardRules rules,
      Communication communication,
      DifferentialPair pair,
      double widthUm,
      int targetLayer) {
    Net posNet = pair.positiveNet();
    NetClass baseClass =
        posNet.getNetClass() != null ? posNet.getNetClass() : rules.getDefaultNetClass();
    String targetName = DIFF_NETCLASS_PREFIX + pair.baseName();
    NetClass pairClass = rules.netClasses.get(targetName);
    if (pairClass == null) {
      pairClass =
          rules.netClasses.append(
              targetName, rules.getLayerStructure(), rules.clearanceMatrix, false);
      if (baseClass != null) {
        pairClass.copySettingsFrom(baseClass);
      }
    }
    int halfWidthBoard = Math.max(1, (int) Math.round(0.5 * umToBoard(widthUm, communication)));
    var ls = rules.getLayerStructure();
    if (targetLayer >= 0 && ls != null && ls.layers != null && targetLayer < ls.layers.length) {
      pairClass.setTraceHalfWidth(targetLayer, halfWidthBoard);
    } else if (hasUniformActiveLayerWidth(pairClass, ls)) {
      pairClass.setTraceHalfWidth(halfWidthBoard);
    } else {
      // Preserve distinct inner-layer stripline widths when layers differ; update outer signal
      // layers where edge-coupled microstrip solving applies.
      for (int i = 0; i < ls.layers.length; i++) {
        if (ls.layers[i] != null
            && ls.layers[i].isSignal
            && (i == 0 || i == ls.layers.length - 1)) {
          pairClass.setTraceHalfWidth(i, halfWidthBoard);
        }
      }
    }
    for (Net sub : logicalSubnetsOf(posNet)) {
      sub.setClass(pairClass);
    }
    for (Net sub : logicalSubnetsOf(pair.negativeNet())) {
      sub.setClass(pairClass);
    }
  }

  private static boolean hasUniformActiveLayerWidth(
      NetClass netClass, app.freerouting.board.model.structure.LayerStructure ls) {
    if (netClass == null || ls == null || ls.layers == null) {
      return true;
    }
    Integer first = null;
    for (int i = 0; i < ls.layers.length; i++) {
      if (ls.layers[i] != null && ls.layers[i].isSignal && netClass.isActiveRoutingLayer(i)) {
        int hw = netClass.getTraceHalfWidth(i);
        if (first == null) {
          first = hw;
        } else if (hw != first) {
          return false;
        }
      }
    }
    return true;
  }

  private static List<Net> logicalSubnetsOf(Net net) {
    if (net == null) {
      return List.of();
    }
    if (net.netList != null && net.name != null) {
      Collection<Net> subs = net.netList.get(net.name);
      if (subs != null && !subs.isEmpty()) {
        return List.copyOf(subs);
      }
    }
    return List.of(net);
  }

  private static int resolveSignalLayer(BoardRules rules, int requestedLayer) {
    var ls = rules != null ? rules.getLayerStructure() : null;
    if (ls == null || ls.layers == null || ls.layers.length == 0) {
      return 0;
    }
    if (requestedLayer >= 0
        && requestedLayer < ls.layers.length
        && ls.layers[requestedLayer] != null
        && ls.layers[requestedLayer].isSignal) {
      return requestedLayer;
    }
    for (int i = 0; i < ls.layers.length; i++) {
      if (ls.layers[i] != null && ls.layers[i].isSignal) {
        return i;
      }
    }
    return 0;
  }

  private static void propagateMeanderSpacing(
      Net net, double spacingMm, Communication communication) {
    if (net == null) {
      return;
    }
    double scale = mmToBoardScale(communication);
    double spacingBoard = spacingMm * scale;
    NetMeanderConstraint existing = net.getExplicitMeanderConstraint();
    if (existing != null && existing.hasAnyConstraint()) {
      net.setMeanderConstraint(existing.withSpacing(spacingBoard));
    } else {
      net.setMeanderConstraint(
          NetMeanderConstraint.ofMm(
              NetMeanderConstraint.DEFAULT_MIN_AMPLITUDE_MM,
              NetMeanderConstraint.DEFAULT_MAX_AMPLITUDE_MM,
              spacingMm,
              NetMeanderConstraint.DEFAULT_CORNER_STYLE,
              NetMeanderConstraint.DEFAULT_RADIUS_PERCENTAGE,
              NetMeanderConstraint.DEFAULT_SINGLE_SIDED,
              scale));
    }
  }

  private static double estimateManhattanFlightUm(Net net, Communication communication) {
    Collection<Pin> pins = net.getPins();
    if (pins == null || pins.size() < 2) {
      return 0.0;
    }
    int minX = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE;
    int minY = Integer.MAX_VALUE;
    int maxY = Integer.MIN_VALUE;
    for (Pin pin : pins) {
      var center = pin.getCenter();
      if (center == null) {
        continue;
      }
      var fp = center.toFloat();
      int x = (int) Math.round(fp.x);
      int y = (int) Math.round(fp.y);
      minX = Math.min(minX, x);
      maxX = Math.max(maxX, x);
      minY = Math.min(minY, y);
      maxY = Math.max(maxY, y);
    }
    if (minX == Integer.MAX_VALUE) {
      return 0.0;
    }
    double flightBoard = (double) (maxX - minX) + (double) (maxY - minY);
    return boardToUm(flightBoard, communication);
  }

  private static double traceWidthUm(BoardRules rules, Communication comm, Net net, int layer) {
    int hwBoard;
    if (net != null && net.getNetClass() != null) {
      hwBoard = Math.max(net.getNetClass().getTraceHalfWidth(layer), rules.getMinTraceHalfWidth());
    } else if (rules.getDefaultNetClass() != null) {
      hwBoard =
          Math.max(
              rules.getDefaultNetClass().getTraceHalfWidth(layer), rules.getMinTraceHalfWidth());
    } else {
      hwBoard = Math.max(1, rules.getMinTraceHalfWidth());
    }
    return boardToUm(2.0 * Math.max(1, hwBoard), comm);
  }

  private static double clearanceFloorUm(
      BoardRules rules, Communication comm, Net posNet, Net negNet, int layer) {
    int clPos =
        posNet != null && posNet.getNetClass() != null
            ? posNet.getNetClass().getTraceClearanceClass()
            : 1;
    int clNeg =
        negNet != null && negNet.getNetClass() != null
            ? negNet.getNetClass().getTraceClearanceClass()
            : 1;
    int clrBoard =
        rules.clearanceMatrix != null
            ? rules.clearanceMatrix.getValue(clPos, clNeg, layer, true)
            : 0;
    return boardToUm(Math.max(1, clrBoard), comm);
  }

  private static double boardToUm(double boardUnits, Communication communication) {
    return PhysicalLengthUnits.boardToMm(boardUnits, communication) * 1000.0;
  }

  private static double umToBoard(double um, Communication communication) {
    return PhysicalLengthUnits.mmToBoard(um / 1000.0, communication);
  }

  private static double mmToBoardScale(Communication communication) {
    return PhysicalLengthUnits.mmToBoard(1.0, communication);
  }
}
