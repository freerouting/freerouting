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
    TARGET_UNREACHABLE,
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

  /** Runs {@link DifferentialPairDetector} while honoring suppressed/excluded pairs. */
  public static List<DifferentialPair> detectMissingPairs(BoardRules rules) {
    if (rules == null) {
      return List.of();
    }
    return DifferentialPairDetector.detect(rules);
  }

  /**
   * Excludes a differential pair from automatic re-detection and removes it from {@link
   * BoardRules#differentialPairs}.
   */
  public static boolean excludePair(BoardRules rules, DifferentialPair pair) {
    if (rules == null || rules.differentialPairs == null || pair == null) {
      return false;
    }
    return rules.differentialPairs.remove(pair);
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
    Objects.requireNonNull(rules, "rules cannot be null");
    Objects.requireNonNull(pair, "pair cannot be null");

    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    double existingWidthUm = traceWidthUm(rules, communication, posNet);
    double clrFloorUm = clearanceFloorUm(rules, communication, posNet, negNet);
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
      FeasibilityStatus status;
      String detail;
      if (!solved.targetReachable() && !solved.clampedToDrc()) {
        status = FeasibilityStatus.TARGET_UNREACHABLE;
        detail =
            String.format(
                java.util.Locale.ROOT,
                "Target %.1f Ω not reachable (~%.1f Ω at %.1f um)",
                targetZdiffOhms,
                solved.achievedOhms(),
                solved.traceWidthUm());
      } else if (solved.clampedToDrc()) {
        status = FeasibilityStatus.CLAMPED_TO_DRC;
        detail =
            String.format(
                java.util.Locale.ROOT,
                "Clamped by board DRC (~%.0f Ω achieved)",
                solved.achievedOhms());
      } else {
        status = FeasibilityStatus.OK;
        detail =
            String.format(
                java.util.Locale.ROOT,
                "~%.1f Ω on %s",
                solved.achievedOhms(),
                effectiveStackup.name());
      }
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
    Objects.requireNonNull(rules, "rules cannot be null");
    Objects.requireNonNull(pair, "pair cannot be null");

    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    double clrFloorUm = clearanceFloorUm(rules, communication, posNet, negNet);
    double effectiveGapUm = Math.max(clrFloorUm, Math.max(0.0, gapUm));
    double widthUm = traceWidthUm(rules, communication, posNet);

    if (targetZdiffOhms != null && targetZdiffOhms > 0.0) {
      PairAdvice solved = evaluatePair(rules, communication, pair, stackup, targetZdiffOhms);
      widthUm = solved.widthUm();
      effectiveGapUm = solved.gapUm();
      assignDedicatedPairNetClass(rules, communication, pair, widthUm);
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

    // Propagate 3W meander spacing downstream so length tuning matches the solved width.
    double spacingMm = Math.max(0.15, (3.0 * widthUm) / 1000.0);
    propagateMeanderSpacing(posNet, spacingMm, communication);
    propagateMeanderSpacing(negNet, spacingMm, communication);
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

    double widthUm = traceWidthUm(rules, communication, net);
    double recGapUm = Math.max(clearanceFloorUm(rules, communication, net, net), 3.0 * widthUm);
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
            || advice.status() == FeasibilityStatus.CLAMPED_TO_DRC
            || advice.status() == FeasibilityStatus.TARGET_UNREACHABLE) {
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
      BoardRules rules, Communication communication, DifferentialPair pair, double widthUm) {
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
    pairClass.setTraceHalfWidth(halfWidthBoard);
    posNet.setClass(pairClass);
    pair.negativeNet().setClass(pairClass);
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

  private static double traceWidthUm(BoardRules rules, Communication comm, Net net) {
    int hwBoard = rules.getTraceHalfWidth(net != null ? net.netNumber : 1, 0);
    return boardToUm(2.0 * Math.max(1, hwBoard), comm);
  }

  private static double clearanceFloorUm(
      BoardRules rules, Communication comm, Net posNet, Net negNet) {
    int clPos =
        posNet != null && posNet.getNetClass() != null
            ? posNet.getNetClass().getTraceClearanceClass()
            : 1;
    int clNeg =
        negNet != null && negNet.getNetClass() != null
            ? negNet.getNetClass().getTraceClearanceClass()
            : 1;
    int clrBoard =
        rules.clearanceMatrix != null ? rules.clearanceMatrix.getValue(clPos, clNeg, 0, true) : 0;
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
