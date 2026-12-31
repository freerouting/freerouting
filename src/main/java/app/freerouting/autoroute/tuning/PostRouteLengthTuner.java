package app.freerouting.autoroute.tuning;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.board.trace.TraceCorridorScanner;
import app.freerouting.board.trace.TraceCorridorScanner.CandidateCorridor;
import app.freerouting.geometry.planar.Direction;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.rules.PhysicalLengthUnits;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntToDoubleFunction;

/**
 * Post-route optimization engine that equalizes trace lengths to satisfy target length constraints
 * by inserting serpentine meander (accordion) patterns into straight trace corridors.
 */
public final class PostRouteLengthTuner {

  private static final int MAX_ITERATIONS_PER_NET = 20;

  /** Result summary of a post-route length tuning execution. */
  public record TuningReport(
      int netsAttempted,
      int netsSuccessfullyTuned,
      int totalMeandersInserted,
      double totalLengthAddedMm) {}

  private PostRouteLengthTuner() {
    // Utility class
  }

  /**
   * Executes post-route trace length tuning on all constrained nets of the given board.
   *
   * @param board the routing board with routed and optimized traces
   * @return summary report of tuning operations performed
   */
  public static TuningReport tune(RoutingBoard board) {
    return tune(board, () -> false);
  }

  /**
   * Executes post-route trace length tuning on all constrained nets with cancellation support.
   *
   * @param board the routing board with routed and optimized traces
   * @param stopRequested supplier returning true if tuning should stop early
   * @return summary report of tuning operations performed
   */
  public static TuningReport tune(RoutingBoard board, BooleanSupplier stopRequested) {
    if (board == null || board.rules == null || board.rules.nets == null) {
      return new TuningReport(0, 0, 0, 0.0);
    }

    List<Net> allNets = new ArrayList<>();
    int netCount = board.rules.nets.maxNetNumber();
    for (int netNo = 1; netNo <= netCount; netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net != null) {
        allNets.add(net);
      }
    }
    return tune(board, allNets, stopRequested);
  }

  /**
   * Executes post-route trace length tuning on the specified collection of nets.
   *
   * @param board the routing board with routed and optimized traces
   * @param netsToTune collection of candidate nets to evaluate and tune
   * @return summary report of tuning operations performed
   */
  public static TuningReport tune(RoutingBoard board, Collection<Net> netsToTune) {
    return tune(board, netsToTune, () -> false);
  }

  /**
   * Executes post-route trace length tuning on the specified collection of nets with cancellation
   * support.
   *
   * @param board the routing board with routed and optimized traces
   * @param netsToTune collection of candidate nets to evaluate and tune
   * @param stopRequested supplier returning true if tuning should stop early
   * @return summary report of tuning operations performed
   */
  public static TuningReport tune(
      RoutingBoard board, Collection<Net> netsToTune, BooleanSupplier stopRequested) {
    if (board == null || board.rules == null || netsToTune == null || netsToTune.isEmpty()) {
      return new TuningReport(0, 0, 0, 0.0);
    }

    int attempted = 0;
    int success = 0;
    int meandersInserted = 0;
    double totalAddedLength = 0.0;

    boolean fortyFiveDegreeOnly = board.rules.getTraceAngleRestriction() != AngleRestriction.NONE;
    double oneMm = getOneMm(board);

    // Prioritize nets with larger length deficits so they secure spacious corridors first,
    // breaking ties deterministically by netNumber ascending.
    List<Net> sortedNets = new ArrayList<>(netsToTune);
    sortedNets.sort(
        (n1, n2) -> {
          int cmp = Double.compare(getDeficit(n2), getDeficit(n1));
          if (cmp != 0) {
            return cmp;
          }
          int id1 = n1 != null ? n1.netNumber : Integer.MAX_VALUE;
          int id2 = n2 != null ? n2.netNumber : Integer.MAX_VALUE;
          return Integer.compare(id1, id2);
        });

    Set<Integer> tunedNetNumbers = new HashSet<>();
    Set<Integer> preExistingUnfixedTraceIds = new HashSet<>();
    List<TuningAttemptConfig> reusableConfigs = new ArrayList<>(4);

    for (Net net : sortedNets) {
      if (stopRequested != null && stopRequested.getAsBoolean()) {
        break;
      }
      if (net == null) {
        continue;
      }

      NetLengthConstraint lengthConstraint = net.getLengthConstraint();
      if (lengthConstraint == null || !lengthConstraint.isConstrained()) {
        continue;
      }

      double targetLength = lengthConstraint.targetLength();
      if (targetLength <= 0.0) {
        continue;
      }

      double currentLength = net.getEffectiveLengthBoardUnits();
      if (currentLength <= 0.0
          || currentLength >= targetLength
          || lengthConstraint.isSatisfied(currentLength)) {
        continue;
      }

      double deficit = targetLength - currentLength;
      if (deficit <= 0.0) {
        continue;
      }

      attempted++;
      double startLength = currentLength;
      recordPreExistingUnfixedIds(board, net.netNumber, preExistingUnfixedTraceIds);

      int insertedForNet =
          tuneNet(
              board,
              net,
              lengthConstraint,
              targetLength,
              fortyFiveDegreeOnly,
              oneMm,
              reusableConfigs,
              stopRequested);
      if (insertedForNet > 0) {
        tunedNetNumbers.add(net.netNumber);
        meandersInserted += insertedForNet;
        double endLength = net.getEffectiveLengthBoardUnits();
        double added = Math.max(0.0, endLength - startLength);
        totalAddedLength += added;
        if (lengthConstraint.isSatisfied(endLength) || endLength >= targetLength) {
          success++;
        }
        FRLogger.info(
            String.format(
                Locale.ROOT,
                "PostRouteLengthTuner: tuned net '%s' — added %.2f mm "
                    + "(start: %.2f mm, end: %.2f mm, target: %.2f mm)",
                net.name,
                toMm(board, added),
                toMm(board, startLength),
                toMm(board, endLength),
                toMm(board, targetLength)));
      }
    }

    promoteNewTracesToShoveFixed(board, tunedNetNumbers, preExistingUnfixedTraceIds);

    double totalAddedMm = toMm(board, totalAddedLength);
    return new TuningReport(attempted, success, meandersInserted, totalAddedMm);
  }

  /**
   * Equalizes trace lengths across an arbitrary group of nets to match the longest net in the group
   * within the given tolerance.
   *
   * @param board the routing board with routed traces
   * @param netGroup collection of nets to equalize
   * @param toleranceBoardUnits allowable tolerance window in board units
   * @return summary report of tuning operations performed
   */
  public static TuningReport equalizeNetGroup(
      RoutingBoard board, Collection<Net> netGroup, double toleranceBoardUnits) {
    if (board == null || netGroup == null || netGroup.size() < 2) {
      return new TuningReport(0, 0, 0, 0.0);
    }

    double maxLen = 0.0;
    for (Net net : netGroup) {
      if (net != null) {
        maxLen = Math.max(maxLen, net.getEffectiveLengthBoardUnits());
      }
    }
    if (maxLen <= 0.0) {
      return new TuningReport(0, 0, 0, 0.0);
    }

    double minTol = Math.max(1.0, 0.01 * getOneMm(board));
    double tol = Math.max(minTol, toleranceBoardUnits);
    for (Net net : netGroup) {
      if (net != null) {
        net.setLengthConstraint(new NetLengthConstraint(Math.max(0.0, maxLen - tol), maxLen + tol));
      }
    }

    return tune(board, netGroup);
  }

  /**
   * Equalizes trace lengths across nets identified by name to match the longest net in the group.
   *
   * @param board the routing board with routed traces
   * @param netNames names of the nets in the group
   * @param toleranceBoardUnits allowable tolerance window in board units
   * @return summary report of tuning operations performed
   */
  public static TuningReport equalizeNetGroupByName(
      RoutingBoard board, Collection<String> netNames, double toleranceBoardUnits) {
    if (board == null
        || netNames == null
        || netNames.size() < 2
        || board.rules == null
        || board.rules.nets == null) {
      return new TuningReport(0, 0, 0, 0.0);
    }
    List<Net> group = new ArrayList<>();
    for (String name : netNames) {
      if (name != null) {
        Collection<Net> found = board.rules.nets.get(name);
        if (found != null) {
          group.addAll(found);
        }
      }
    }
    return equalizeNetGroup(board, group, toleranceBoardUnits);
  }

  /** Configuration for a single meander generation attempt along a corridor. */
  private record TuningAttemptConfig(
      Direction normal, double clearance, boolean forceSingleSided) {}

  private static int tuneNet(
      RoutingBoard board,
      Net net,
      NetLengthConstraint lengthConstraint,
      double targetLength,
      boolean fortyFiveDegreeOnly,
      double oneMm,
      List<TuningAttemptConfig> reusableConfigs,
      BooleanSupplier stopRequested) {
    int insertedCount = 0;

    NetMeanderConstraint meanderConstraint = board.rules.getMeanderConstraint(net);
    if (meanderConstraint == null || !meanderConstraint.isConstrained()) {
      meanderConstraint =
          NetMeanderConstraint.createDefaultPreset(MeanderPatternType.SINGLE_TRACK, oneMm);
    }

    int defaultHalfWidth = board.rules.getTraceHalfWidth(net.netNumber, 0);
    int clClass = net.getNetClass() != null ? net.getNetClass().getTraceClearanceClass() : 0;
    int minClearance =
        board.rules.clearanceMatrix != null
            ? board.rules.clearanceMatrix.getValue(clClass, clClass, 0, false)
            : 0;
    double selfSpacingFactor = board.rules.getMeanderSelfSpacingFactor();
    double defaultWidth = 2.0 * defaultHalfWidth;
    double minPhysicalSpacing =
        Math.max(defaultWidth * selfSpacingFactor, defaultWidth + minClearance);

    double defaultSpacingFallback = 0.6 * oneMm;
    double baseSpacing =
        meanderConstraint.spacing() > 0.0 ? meanderConstraint.spacing() : defaultSpacingFallback;
    double effSpacing = Math.max(baseSpacing, minPhysicalSpacing);
    double minLength = 3.0 * effSpacing;

    double defaultMaxAmp =
        meanderConstraint.maxAmplitude() > 0.0 ? meanderConstraint.maxAmplitude() : 2.0 * oneMm;
    double scanMinAmp =
        meanderConstraint.minAmplitude() > 0.0
            ? Math.min(0.025 * oneMm, meanderConstraint.minAmplitude())
            : 0.025 * oneMm;
    double minFeatureFloor = Math.max(2.0, 0.02 * oneMm);
    double minStep = Math.max(2.0, 0.01 * oneMm);

    for (int iter = 0; iter < MAX_ITERATIONS_PER_NET; iter++) {
      if (stopRequested != null && stopRequested.getAsBoolean()) {
        break;
      }

      double currentLength = net.getEffectiveLengthBoardUnits();
      double remainingDeficit = targetLength - currentLength;
      if (remainingDeficit <= 0.0 || lengthConstraint.isSatisfied(currentLength)) {
        break;
      }

      double maxAllowedExtra =
          lengthConstraint.maxLength() > 0.0
              ? Math.max(0.0, lengthConstraint.maxLength() - currentLength)
              : Double.POSITIVE_INFINITY;

      List<CandidateCorridor> corridors =
          TraceCorridorScanner.scanCorridors(board, net, minLength, scanMinAmp, defaultMaxAmp);

      if (corridors.isEmpty()) {
        break;
      }

      boolean replacedAny = false;
      for (CandidateCorridor corridor : corridors) {
        if (stopRequested != null && stopRequested.getAsBoolean()) {
          break;
        }
        PolylineTrace targetTrace = corridor.trace();
        if (targetTrace == null || !targetTrace.isOnTheBoard() || targetTrace.isUserFixed()) {
          continue;
        }

        int traceHalfWidth = targetTrace.getHalfWidth();
        int traceClClass = targetTrace.clearanceClassIndex();
        int traceLayer = targetTrace.getLayer();
        int traceClearance =
            (board.rules.clearanceMatrix != null)
                ? board.rules.clearanceMatrix.getValue(
                    traceClClass, traceClClass, traceLayer, false)
                : 0;
        double corridorWidth = 2.0 * traceHalfWidth;
        double corridorMinSpacing =
            Math.max(corridorWidth * selfSpacingFactor, corridorWidth + traceClearance);
        double corridorSpacing = Math.max(effSpacing, corridorMinSpacing);
        if (corridor.length() < 3.0 * corridorSpacing) {
          continue;
        }

        Direction prefNorm = corridor.preferredNormal();
        if (prefNorm == null) {
          continue;
        }
        double prefClear = Math.max(corridor.leftClearDepth(), corridor.rightClearDepth());
        double oppClear = Math.min(corridor.leftClearDepth(), corridor.rightClearDepth());

        reusableConfigs.clear();
        if (!meanderConstraint.singleSided() && oppClear >= scanMinAmp) {
          reusableConfigs.add(new TuningAttemptConfig(prefNorm, oppClear, false));
        }
        if (prefClear >= scanMinAmp) {
          reusableConfigs.add(new TuningAttemptConfig(prefNorm, prefClear, true));
        }
        if (oppClear >= scanMinAmp) {
          Direction oppNorm = prefNorm.turn45Degree(4);
          reusableConfigs.add(new TuningAttemptConfig(oppNorm, oppClear, true));
        }

        double origTraceLength = targetTrace.polyline().lengthApprox();
        int[] ignoreIds = new int[] {targetTrace.getId()};

        for (TuningAttemptConfig config : reusableConfigs) {
          double startAmp = Math.min(config.clearance, defaultMaxAmp);
          double minAmp = Math.min(scanMinAmp, startAmp);
          if (startAmp < minAmp || startAmp <= 0.0) {
            continue;
          }

          // Distribute large deficits smoothly across corridors when multiple corridors exist
          double targetForCorridor = remainingDeficit;
          if (corridors.size() > 1 && remainingDeficit > 4.0 * (2.0 * corridorSpacing)) {
            targetForCorridor =
                Math.min(
                    remainingDeficit,
                    Math.max(remainingDeficit / 2.0, 3.0 * (2.0 * corridorSpacing)));
          }
          if (Double.isFinite(maxAllowedExtra)) {
            targetForCorridor = Math.min(targetForCorridor, maxAllowedExtra);
          }
          if (targetForCorridor <= 0.0) {
            continue;
          }

          NetMeanderConstraint activeConstraint =
              new NetMeanderConstraint(
                  meanderConstraint.minAmplitude(),
                  defaultMaxAmp,
                  corridorSpacing,
                  meanderConstraint.cornerStyle(),
                  meanderConstraint.radiusPercentage(),
                  config.forceSingleSided);

          double step = Math.max(minStep, (startAmp - minAmp) / 4.0);
          for (double testAmp = startAmp; testAmp >= minAmp - 1e-6; testAmp -= step) {
            double clampedAmp = Math.max(minAmp, testAmp);
            Point[] meanderPoints =
                MeanderGenerator.generateMeander(
                    corridor.startPoint(),
                    corridor.endPoint(),
                    targetForCorridor,
                    activeConstraint,
                    config.normal,
                    clampedAmp,
                    fortyFiveDegreeOnly,
                    corridorMinSpacing,
                    minFeatureFloor);

            if (meanderPoints == null || meanderPoints.length < 3) {
              continue;
            }

            Polyline newPolyline =
                spliceMeanderIntoTrace(targetTrace, corridor.segmentIndex(), meanderPoints);
            if (newPolyline == null) {
              continue;
            }

            double delta = newPolyline.lengthApprox() - origTraceLength;
            if (delta <= 0.0) {
              continue;
            }
            if (Double.isFinite(maxAllowedExtra) && delta > maxAllowedExtra + minFeatureFloor) {
              continue;
            }

            int[] netNumbers = targetTrace.netNumbers;
            // Read-only verification BEFORE board mutation avoids search-tree churn on rejected
            // tries
            boolean fits =
                checkSplicedTraceFits(
                    board, targetTrace, corridor.segmentIndex(), newPolyline, ignoreIds);

            if (fits) {
              FixedState originalState = targetTrace.getFixedState();
              targetTrace.setFixedState(FixedState.UNFIXED);
              board.removeItem(targetTrace);
              board.insertTrace(
                  newPolyline, traceLayer, traceHalfWidth, netNumbers, traceClClass, originalState);
              insertedCount++;
              replacedAny = true;
              break;
            }
          }

          if (replacedAny) {
            break;
          }
        }

        if (replacedAny) {
          break;
        }
      }

      if (!replacedAny) {
        break;
      }
    }

    return insertedCount;
  }

  /**
   * Package-private single-pass corridor meander insertion helper shared with {@link
   * MatchedGroupTuner}, avoiding mutation of per-net {@link NetLengthConstraint}.
   */
  static int tuneNetExtraLength(
      RoutingBoard board,
      Net net,
      double remainingDeficit,
      double maxAllowedExtra,
      double selfSpacingFactor,
      boolean fortyFiveDegreeOnly,
      double oneMm,
      BooleanSupplier stopRequested) {
    return tuneNetExtraLength(
        board,
        net,
        layer -> remainingDeficit,
        maxAllowedExtra,
        selfSpacingFactor,
        fortyFiveDegreeOnly,
        oneMm,
        stopRequested);
  }

  /**
   * Package-private single-pass corridor meander insertion helper accepting a per-layer deficit
   * converter so time-domain callers convert picosecond deficits using each candidate corridor's
   * own layer propagation factor.
   */
  static int tuneNetExtraLength(
      RoutingBoard board,
      Net net,
      IntToDoubleFunction deficitByLayer,
      double maxAllowedExtra,
      double selfSpacingFactor,
      boolean fortyFiveDegreeOnly,
      double oneMm,
      BooleanSupplier stopRequested) {
    if (board == null
        || net == null
        || deficitByLayer == null
        || maxAllowedExtra <= 0.0
        || (stopRequested != null && stopRequested.getAsBoolean())) {
      return 0;
    }

    NetMeanderConstraint meanderConstraint = board.rules.getMeanderConstraint(net);
    if (meanderConstraint == null || !meanderConstraint.isConstrained()) {
      meanderConstraint =
          NetMeanderConstraint.createDefaultPreset(MeanderPatternType.SINGLE_TRACK, oneMm);
    }

    int defaultHalfWidth = board.rules.getTraceHalfWidth(net.netNumber, 0);
    int clClass = net.getNetClass() != null ? net.getNetClass().getTraceClearanceClass() : 0;
    int minClearance =
        board.rules.clearanceMatrix != null
            ? board.rules.clearanceMatrix.getValue(clClass, clClass, 0, false)
            : 0;
    double defaultWidth = 2.0 * defaultHalfWidth;
    double minPhysicalSpacing =
        Math.max(defaultWidth * selfSpacingFactor, defaultWidth + minClearance);

    double defaultSpacingFallback = 0.6 * oneMm;
    double baseSpacing =
        meanderConstraint.spacing() > 0.0 ? meanderConstraint.spacing() : defaultSpacingFallback;
    double effSpacing = Math.max(baseSpacing, minPhysicalSpacing);
    double minLength = 3.0 * effSpacing;

    double defaultMaxAmp =
        meanderConstraint.maxAmplitude() > 0.0 ? meanderConstraint.maxAmplitude() : 2.0 * oneMm;
    double scanMinAmp =
        meanderConstraint.minAmplitude() > 0.0
            ? Math.min(0.025 * oneMm, meanderConstraint.minAmplitude())
            : 0.025 * oneMm;
    double minFeatureFloor = Math.max(2.0, 0.02 * oneMm);
    double minStep = Math.max(2.0, 0.01 * oneMm);

    List<CandidateCorridor> corridors =
        TraceCorridorScanner.scanCorridors(board, net, minLength, scanMinAmp, defaultMaxAmp);
    if (corridors.isEmpty()) {
      return 0;
    }

    List<TuningAttemptConfig> reusableConfigs = new ArrayList<>(4);
    for (CandidateCorridor corridor : corridors) {
      if (stopRequested != null && stopRequested.getAsBoolean()) {
        break;
      }
      PolylineTrace targetTrace = corridor.trace();
      if (targetTrace == null || !targetTrace.isOnTheBoard() || targetTrace.isUserFixed()) {
        continue;
      }

      int traceHalfWidth = targetTrace.getHalfWidth();
      int traceClClass = targetTrace.clearanceClassIndex();
      int traceLayer = targetTrace.getLayer();
      int traceClearance =
          (board.rules.clearanceMatrix != null)
              ? board.rules.clearanceMatrix.getValue(traceClClass, traceClClass, traceLayer, false)
              : 0;
      double corridorWidth = 2.0 * traceHalfWidth;
      double corridorMinSpacing =
          Math.max(corridorWidth * selfSpacingFactor, corridorWidth + traceClearance);
      double corridorSpacing = Math.max(effSpacing, corridorMinSpacing);
      if (corridor.length() < 3.0 * corridorSpacing) {
        continue;
      }

      Direction prefNorm = corridor.preferredNormal();
      if (prefNorm == null) {
        continue;
      }
      double prefClear = Math.max(corridor.leftClearDepth(), corridor.rightClearDepth());
      double oppClear = Math.min(corridor.leftClearDepth(), corridor.rightClearDepth());

      reusableConfigs.clear();
      if (!meanderConstraint.singleSided() && oppClear >= scanMinAmp) {
        reusableConfigs.add(new TuningAttemptConfig(prefNorm, oppClear, false));
      }
      if (prefClear >= scanMinAmp) {
        reusableConfigs.add(new TuningAttemptConfig(prefNorm, prefClear, true));
      }
      if (oppClear >= scanMinAmp) {
        Direction oppNorm = prefNorm.turn45Degree(4);
        reusableConfigs.add(new TuningAttemptConfig(oppNorm, oppClear, true));
      }

      double remainingDeficit = deficitByLayer.applyAsDouble(traceLayer);
      if (remainingDeficit <= 0.0) {
        continue;
      }

      double origTraceLength = targetTrace.polyline().lengthApprox();
      int[] ignoreIds = new int[] {targetTrace.getId()};

      for (TuningAttemptConfig config : reusableConfigs) {
        double startAmp = Math.min(config.clearance, defaultMaxAmp);
        double minAmp = Math.min(scanMinAmp, startAmp);
        if (startAmp < minAmp || startAmp <= 0.0) {
          continue;
        }

        double targetForCorridor = remainingDeficit;
        if (corridors.size() > 1 && remainingDeficit > 4.0 * (2.0 * corridorSpacing)) {
          targetForCorridor =
              Math.min(
                  remainingDeficit,
                  Math.max(remainingDeficit / 2.0, 3.0 * (2.0 * corridorSpacing)));
        }
        if (Double.isFinite(maxAllowedExtra)) {
          targetForCorridor = Math.min(targetForCorridor, maxAllowedExtra);
        }
        if (targetForCorridor <= 0.0) {
          continue;
        }

        NetMeanderConstraint activeConstraint =
            new NetMeanderConstraint(
                meanderConstraint.minAmplitude(),
                defaultMaxAmp,
                corridorSpacing,
                meanderConstraint.cornerStyle(),
                meanderConstraint.radiusPercentage(),
                config.forceSingleSided);

        double step = Math.max(minStep, (startAmp - minAmp) / 4.0);
        for (double testAmp = startAmp; testAmp >= minAmp - 1e-6; testAmp -= step) {
          double clampedAmp = Math.max(minAmp, testAmp);
          Point[] meanderPoints =
              MeanderGenerator.generateMeander(
                  corridor.startPoint(),
                  corridor.endPoint(),
                  targetForCorridor,
                  activeConstraint,
                  config.normal,
                  clampedAmp,
                  fortyFiveDegreeOnly,
                  corridorMinSpacing,
                  minFeatureFloor);

          if (meanderPoints == null || meanderPoints.length < 3) {
            continue;
          }

          Polyline newPolyline =
              spliceMeanderIntoTrace(targetTrace, corridor.segmentIndex(), meanderPoints);
          if (newPolyline == null) {
            continue;
          }

          double newTraceLength = newPolyline.lengthApprox();
          double delta = newTraceLength - origTraceLength;
          if (delta <= 0.0 || (Double.isFinite(maxAllowedExtra) && delta > maxAllowedExtra)) {
            continue;
          }

          int[] netArr = targetTrace.netNumbers;
          if (checkSplicedTraceFits(
              board, targetTrace, corridor.segmentIndex(), newPolyline, ignoreIds)) {
            FixedState origFixed = targetTrace.getFixedState();
            targetTrace.setFixedState(FixedState.UNFIXED);
            board.removeItem(targetTrace);
            board.insertTrace(
                newPolyline, traceLayer, traceHalfWidth, netArr, traceClClass, origFixed);
            return 1;
          }
        }
      }
    }
    return 0;
  }

  private static void recordPreExistingUnfixedIds(
      RoutingBoard board, int netNumber, Set<Integer> unfixedIds) {
    for (Item item : board.getConnectableItems(netNumber)) {
      if (item instanceof PolylineTrace trace && trace.getFixedState() == FixedState.UNFIXED) {
        unfixedIds.add(trace.getId());
      }
    }
  }

  private static void promoteNewTracesToShoveFixed(
      RoutingBoard board, Set<Integer> tunedNetNumbers, Set<Integer> preExistingUnfixedTraceIds) {
    for (int netNumber : tunedNetNumbers) {
      for (Item item : board.getConnectableItems(netNumber)) {
        if (item instanceof PolylineTrace trace
            && trace.getFixedState() == FixedState.UNFIXED
            && !preExistingUnfixedTraceIds.contains(trace.getId())) {
          trace.setFixedState(FixedState.SHOVE_FIXED);
        }
      }
    }
  }

  private static double getDeficit(Net net) {
    if (net == null) {
      return 0.0;
    }
    NetLengthConstraint c = net.getLengthConstraint();
    if (c == null || !c.isConstrained()) {
      return 0.0;
    }
    double target = c.targetLength();
    double current = net.getEffectiveLengthBoardUnits();
    return (target > current && !c.isSatisfied(current)) ? (target - current) : 0.0;
  }

  /**
   * Splices meander corner points into the given trace's polyline at the specified segment index.
   */
  public static Polyline spliceMeanderIntoTrace(
      PolylineTrace trace, int segmentIndex, Point[] meanderPoints) {
    if (trace == null || meanderPoints == null || meanderPoints.length < 2) {
      return null;
    }

    Polyline poly = trace.polyline();
    int cornerCount = poly.cornerCount();
    if (segmentIndex < 0 || segmentIndex >= cornerCount - 1) {
      return null;
    }

    List<Point> newCorners = new ArrayList<>(cornerCount + meanderPoints.length);

    for (int i = 0; i <= segmentIndex; i++) {
      Point pt = poly.corner(i);
      if (newCorners.isEmpty() || !newCorners.get(newCorners.size() - 1).equals(pt)) {
        newCorners.add(pt);
      }
    }

    for (Point pt : meanderPoints) {
      if (newCorners.isEmpty() || !newCorners.get(newCorners.size() - 1).equals(pt)) {
        newCorners.add(pt);
      }
    }

    for (int i = segmentIndex + 1; i < cornerCount; i++) {
      Point pt = poly.corner(i);
      if (newCorners.isEmpty() || !newCorners.get(newCorners.size() - 1).equals(pt)) {
        newCorners.add(pt);
      }
    }

    if (newCorners.size() < 2) {
      return null;
    }

    return new Polyline(newCorners.toArray(new Point[0]));
  }

  /**
   * Validates a candidate trace after splicing a meander or skew bump into {@code segmentIndex}.
   * External-obstacle clearance is checked only on the modified segment range so that unmodified
   * coupled segments touching a partner's clearance boundary do not block tuning, while
   * self-clearance is still checked across the full trace.
   */
  public static boolean checkSplicedTraceFits(
      RoutingBoard board,
      PolylineTrace targetTrace,
      int segmentIndex,
      Polyline newPolyline,
      int[] ignoreIds) {
    if (board == null || targetTrace == null || newPolyline == null) {
      return false;
    }
    Polyline origPoly = targetTrace.polyline();
    int origCount = origPoly.cornerCount();
    int newCount = newPolyline.cornerCount();
    if (newCount < 2) {
      return false;
    }
    int maxPrefix = Math.min(segmentIndex + 1, Math.min(origCount, newCount));
    int prefixLen = 0;
    while (prefixLen < maxPrefix
        && origPoly.corner(prefixLen).equals(newPolyline.corner(prefixLen))) {
      prefixLen++;
    }
    int maxSuffix = Math.min(origCount - 1 - segmentIndex, Math.min(origCount, newCount));
    int suffixLen = 0;
    while (suffixLen < maxSuffix
        && origPoly
            .corner(origCount - 1 - suffixLen)
            .equals(newPolyline.corner(newCount - 1 - suffixLen))) {
      suffixLen++;
    }
    int fromShape = Math.max(0, prefixLen - 1);
    int toShape = Math.max(fromShape, (newCount - 2) - Math.max(0, suffixLen - 1));
    return board.checkPolylineTraceSegmentRangeIgnoring(
        newPolyline,
        targetTrace.getLayer(),
        targetTrace.getHalfWidth(),
        targetTrace.netNumbers,
        targetTrace.clearanceClassIndex(),
        ignoreIds,
        fromShape,
        toShape);
  }

  private static double getOneMm(RoutingBoard board) {
    if (board != null && board.communication != null) {
      double res = board.communication.getResolution(Unit.MM);
      if (res > 0.0) {
        return res;
      }
    }
    return 10000.0;
  }

  private static double toMm(RoutingBoard board, double boardUnits) {
    return board != null && board.communication != null
        ? PhysicalLengthUnits.boardToMm(boardUnits, board.communication)
        : boardUnits;
  }
}
