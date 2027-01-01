package app.freerouting.autoroute.tuning;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.board.trace.TraceCorridorScanner;
import app.freerouting.board.trace.TraceCorridorScanner.CandidateCorridor;
import app.freerouting.geometry.planar.Direction;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.rules.PhysicalLengthUnits;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Post-route optimization engine that equalizes intra-pair trace lengths of differential pairs by
 * inserting single-sided skew bumps on the shorter trace of each pair.
 */
public final class DifferentialPairSkewTuner {

  private static final int MAX_PASSES_PER_PAIR = 16;

  /** Failure counters recorded when a pair cannot fit any skew bumps. */
  private static final class SkewFailureStats {
    int noCorridor;
    int noOutwardNormal;
    int ampTooSmall;
    int corridorTooShort;
    int partnerCross;
    int clearanceReject;

    String formatSummary() {
      return String.format(
          Locale.ROOT,
          "noCorridor=%d, noOutwardNormal=%d, ampTooSmall=%d, corridorTooShort=%d,"
              + " partnerCross=%d, clearanceReject=%d",
          noCorridor,
          noOutwardNormal,
          ampTooSmall,
          corridorTooShort,
          partnerCross,
          clearanceReject);
    }
  }

  /** Result summary of differential pair skew tuning operations. */
  public record SkewTuningReport(
      int pairsAttempted, int pairsEqualized, int bumpsInserted, double totalSkewCompensatedMm) {}

  private DifferentialPairSkewTuner() {
    // Utility class
  }

  /**
   * Executes differential pair intra-pair skew tuning across all registered differential pairs.
   *
   * @param board the routing board
   * @return summary report of skew tuning operations
   */
  public static SkewTuningReport tune(RoutingBoard board) {
    return tune(board, () -> false);
  }

  /**
   * Executes differential pair intra-pair skew tuning across all pairs with cancellation support.
   *
   * @param board the routing board
   * @param stopRequested supplier returning true if tuning should stop early
   * @return summary report of skew tuning operations
   */
  public static SkewTuningReport tune(RoutingBoard board, BooleanSupplier stopRequested) {
    if (board == null
        || board.rules == null
        || board.rules.differentialPairs == null
        || board.rules.differentialPairs.isEmpty()) {
      return new SkewTuningReport(0, 0, 0, 0.0);
    }
    return tune(board, board.rules.differentialPairs.all(), stopRequested);
  }

  /**
   * Executes differential pair intra-pair skew tuning on the specified collection of pairs.
   *
   * @param board the routing board
   * @param pairs collection of differential pairs to evaluate and tune
   * @return summary report of skew tuning operations
   */
  public static SkewTuningReport tune(RoutingBoard board, Collection<DifferentialPair> pairs) {
    return tune(board, pairs, () -> false);
  }

  /**
   * Executes differential pair intra-pair skew tuning on the specified collection of pairs with
   * cancellation support.
   *
   * @param board the routing board
   * @param pairs collection of differential pairs to evaluate and tune
   * @param stopRequested supplier returning true if tuning should stop early
   * @return summary report of skew tuning operations
   */
  public static SkewTuningReport tune(
      RoutingBoard board, Collection<DifferentialPair> pairs, BooleanSupplier stopRequested) {
    if (board == null || board.rules == null || pairs == null || pairs.isEmpty()) {
      return new SkewTuningReport(0, 0, 0, 0.0);
    }

    int attempted = 0;
    int equalized = 0;
    int bumpsInserted = 0;
    double totalCompensated = 0.0;

    boolean fortyFiveDegreeOnly = board.rules.getTraceAngleRestriction() != AngleRestriction.NONE;
    double oneMm = getOneMm(board);
    double defaultToleranceFloor = Math.max(1.0, 0.001 * oneMm);

    // Deterministic ordering of pairs by baseName
    List<DifferentialPair> sortedPairs = new ArrayList<>(pairs);
    sortedPairs.sort(
        Comparator.comparing(
            p -> (p != null && p.baseName() != null) ? p.baseName() : "", String::compareTo));

    Set<Integer> tunedNetNumbers = new HashSet<>();
    Set<Integer> preExistingUnfixedTraceIds = new HashSet<>();
    List<Point> reusableBends = new ArrayList<>();

    for (DifferentialPair pair : sortedPairs) {
      if (stopRequested != null && stopRequested.getAsBoolean()) {
        break;
      }
      if (pair == null) {
        continue;
      }
      Net posNet = pair.positiveNet();
      Net negNet = pair.negativeNet();
      if (posNet == null || negNet == null) {
        continue;
      }

      double posLen = posNet.getEffectiveLengthBoardUnits();
      double negLen = negNet.getEffectiveLengthBoardUnits();
      if (posLen <= 0.0 || negLen <= 0.0) {
        continue;
      }

      double physicalSkew = Math.abs(posLen - negLen);
      double physicalAllowed = pair.hasMaxSkew() ? pair.maxSkew() : 0.10 * oneMm;
      boolean enforcePhysical = pair.hasMaxSkew() || !pair.hasMaxSkewPs();
      boolean physicalViolated =
          enforcePhysical && physicalSkew > Math.max(physicalAllowed, defaultToleranceFloor);

      Double posDelayPs = pair.hasMaxSkewPs() ? posNet.getEffectiveDelayPs() : null;
      Double negDelayPs = pair.hasMaxSkewPs() ? negNet.getEffectiveDelayPs() : null;
      boolean enforceTimeDomain = pair.hasMaxSkewPs() && posDelayPs != null && negDelayPs != null;
      boolean timeDomainViolated =
          enforceTimeDomain && Math.abs(posDelayPs - negDelayPs) > pair.maxSkewPs();

      if (!physicalViolated && !timeDomainViolated) {
        continue;
      }

      boolean useTimeDomain = timeDomainViolated;
      double skew =
          useTimeDomain
              ? MatchedGroupTuner.deficitPsToBoard(
                  board,
                  (posDelayPs < negDelayPs) ? posNet : negNet,
                  Math.abs(posDelayPs - negDelayPs))
              : physicalSkew;
      double allowedSkew =
          useTimeDomain
              ? MatchedGroupTuner.deficitPsToBoard(
                  board, (posDelayPs < negDelayPs) ? posNet : negNet, pair.maxSkewPs())
              : physicalAllowed;
      if (useTimeDomain && (skew <= 0.0 || skew <= allowedSkew)) {
        continue;
      }
      double effectiveAllowed = Math.max(allowedSkew, defaultToleranceFloor);

      attempted++;
      recordPreExistingUnfixedIds(board, posNet.netNumber, preExistingUnfixedTraceIds);
      recordPreExistingUnfixedIds(board, negNet.netNumber, preExistingUnfixedTraceIds);

      SkewFailureStats failureStats = new SkewFailureStats();
      int bumpsForPair =
          tunePairSkew(
              board,
              posNet,
              negNet,
              enforcePhysical,
              physicalAllowed,
              enforceTimeDomain,
              pair.maxSkewPs(),
              defaultToleranceFloor,
              fortyFiveDegreeOnly,
              oneMm,
              reusableBends,
              failureStats,
              stopRequested);
      if (bumpsForPair > 0) {
        tunedNetNumbers.add(posNet.netNumber);
        tunedNetNumbers.add(negNet.netNumber);
        bumpsInserted += bumpsForPair;
        double updatedPosLen = posNet.getEffectiveLengthBoardUnits();
        double updatedNegLen = negNet.getEffectiveLengthBoardUnits();
        Double updatedPosDelayPs = useTimeDomain ? posNet.getEffectiveDelayPs() : null;
        Double updatedNegDelayPs = useTimeDomain ? negNet.getEffectiveDelayPs() : null;
        double newSkew;
        if (useTimeDomain && updatedPosDelayPs != null && updatedNegDelayPs != null) {
          Net updatedShorter = (updatedPosDelayPs <= updatedNegDelayPs) ? posNet : negNet;
          newSkew =
              MatchedGroupTuner.deficitPsToBoard(
                  board, updatedShorter, Math.abs(updatedPosDelayPs - updatedNegDelayPs));
        } else {
          newSkew = Math.abs(updatedPosLen - updatedNegLen);
        }
        double compensated = skew - newSkew;
        totalCompensated += Math.max(0.0, compensated);
        if (newSkew <= allowedSkew || newSkew <= skew * 0.2) {
          equalized++;
        }
        FRLogger.info(
            String.format(
                Locale.ROOT,
                "DifferentialPairSkewTuner: tuned pair '%s' with %d bump(s) — skew reduced "
                    + "from %.3f mm to %.3f mm (allowed: %.3f mm)%s",
                pair.baseName(),
                bumpsForPair,
                toMm(board, skew),
                toMm(board, newSkew),
                toMm(board, allowedSkew),
                newSkew > effectiveAllowed ? " [partial]" : ""));
      } else {
        FRLogger.info(
            String.format(
                Locale.ROOT,
                "DifferentialPairSkewTuner: could not reduce skew on pair '%s' "
                    + "(current: %.3f mm, allowed: %.3f mm, 0 bumps fit [%s])",
                pair.baseName(),
                toMm(board, skew),
                toMm(board, allowedSkew),
                failureStats.formatSummary()));
      }
    }

    promoteNewTracesToShoveFixed(board, tunedNetNumbers, preExistingUnfixedTraceIds);

    double totalCompensatedMm = toMm(board, totalCompensated);
    return new SkewTuningReport(attempted, equalized, bumpsInserted, totalCompensatedMm);
  }

  private static int tunePairSkew(
      RoutingBoard board,
      Net posNet,
      Net negNet,
      boolean enforcePhysical,
      double physicalAllowed,
      boolean enforceTimeDomain,
      double allowedSkewPs,
      double defaultToleranceFloor,
      boolean fortyFiveDegreeOnly,
      double oneMm,
      List<Point> reusableBends,
      SkewFailureStats failureStats,
      BooleanSupplier stopRequested) {
    int bumpsAdded = 0;
    double minFeatureFloor = Math.max(2.0, 0.02 * oneMm);
    double minOutwardClear = Math.max(2.0, 0.005 * oneMm);
    double minStep = Math.max(2.0, 0.01 * oneMm);
    double selfSpacingFactor = board.rules.getMeanderSelfSpacingFactor();

    for (int pass = 0; pass < MAX_PASSES_PER_PAIR; pass++) {
      if (stopRequested != null && stopRequested.getAsBoolean()) {
        break;
      }

      double posLen = posNet.getEffectiveLengthBoardUnits();
      double negLen = negNet.getEffectiveLengthBoardUnits();
      double physicalSkew = Math.abs(posLen - negLen);
      boolean physicalViolated =
          enforcePhysical && physicalSkew > Math.max(physicalAllowed, defaultToleranceFloor);

      Double posDelayPs = enforceTimeDomain ? posNet.getEffectiveDelayPs() : null;
      Double negDelayPs = enforceTimeDomain ? negNet.getEffectiveDelayPs() : null;
      boolean canTimeDomain = enforceTimeDomain && posDelayPs != null && negDelayPs != null;
      double currentSkewPs = canTimeDomain ? Math.abs(posDelayPs - negDelayPs) : 0.0;
      boolean timeDomainViolated = canTimeDomain && currentSkewPs > allowedSkewPs;

      if (!physicalViolated && !timeDomainViolated) {
        break;
      }

      // Prefer time-domain equalization when both limits are active and delay skew is violated;
      // recompute absolute skew and currently shorter leg on every pass so overshoots keep tuning.
      boolean useTimeDomain = timeDomainViolated;
      Net shorterNet =
          useTimeDomain
              ? ((posDelayPs <= negDelayPs) ? posNet : negNet)
              : ((posLen <= negLen) ? posNet : negNet);
      Net partnerNet = (shorterNet == posNet) ? negNet : posNet;

      double currentSkew =
          useTimeDomain
              ? MatchedGroupTuner.deficitPsToBoard(board, shorterNet, currentSkewPs)
              : physicalSkew;
      if (currentSkew <= 0.0) {
        break;
      }

      NetMeanderConstraint constraint =
          board.rules.getMeanderConstraint(shorterNet, MeanderPatternType.DIFF_PAIR_SKEW);
      if (constraint == null || !constraint.isConstrained()) {
        constraint =
            NetMeanderConstraint.createDefaultPreset(MeanderPatternType.DIFF_PAIR_SKEW, oneMm);
      }

      int defaultHalfWidth = board.rules.getTraceHalfWidth(shorterNet.netNumber, 0);
      int clClass =
          shorterNet.getNetClass() != null ? shorterNet.getNetClass().getTraceClearanceClass() : 0;
      int minClearance =
          board.rules.clearanceMatrix != null
              ? board.rules.clearanceMatrix.getValue(clClass, clClass, 0, false)
              : 0;
      double defaultWidth = 2.0 * defaultHalfWidth;
      double defaultPhysicalSpacing =
          Math.max(defaultWidth * selfSpacingFactor, defaultWidth + minClearance);
      double baseSpacing = constraint.spacing() > 0.0 ? constraint.spacing() : 0.6 * oneMm;
      double effSpacing = Math.max(baseSpacing, defaultPhysicalSpacing);
      double maxAmpBound =
          constraint.maxAmplitude() > 0.0 ? constraint.maxAmplitude() : 2.0 * oneMm;
      double minAmpRule = constraint.minAmplitude() > 0.0 ? constraint.minAmplitude() : 0.1 * oneMm;

      double minLength = 3.0 * effSpacing;
      double scanMinAmp = Math.min(minAmpRule, Math.max(minFeatureFloor, currentSkew / 4.0));

      findBendsOnNet(board, shorterNet, reusableBends);
      List<CandidateCorridor> corridors =
          collectPrioritizedCorridors(
              board, shorterNet, minLength, scanMinAmp, maxAmpBound, reusableBends);

      if (corridors.isEmpty()) {
        failureStats.noCorridor++;
        break;
      }

      boolean insertedInPass = false;
      for (CandidateCorridor corridor : corridors) {
        if (stopRequested != null && stopRequested.getAsBoolean()) {
          break;
        }
        PolylineTrace targetTrace = corridor.trace();
        if (targetTrace == null || !targetTrace.isOnTheBoard() || targetTrace.isUserFixed()) {
          continue;
        }

        Direction normalDir = determineOutwardNormal(corridor, board, partnerNet, minOutwardClear);
        if (normalDir == null) {
          normalDir = corridor.preferredNormal();
        }
        if (normalDir == null) {
          failureStats.noOutwardNormal++;
          continue;
        }

        double maxClear =
            (normalDir.equals(corridor.preferredNormal()) && corridor.maxClearDepth() > 0.0)
                ? corridor.maxClearDepth()
                : Math.max(corridor.leftClearDepth(), corridor.rightClearDepth());
        double startAmp = Math.min(maxClear, maxAmpBound);
        double minAmp = scanMinAmp;
        if (startAmp < minAmp || startAmp <= 0.0) {
          failureStats.ampTooSmall++;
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
        double passSpacing = Math.max(effSpacing, corridorMinSpacing);
        if (corridor.length() < 3.0 * passSpacing) {
          failureStats.corridorTooShort++;
          continue;
        }

        int[] ignoreIds = new int[] {targetTrace.getId()};
        CornerStyle bumpStyle =
            (constraint.cornerStyle() != null) ? constraint.cornerStyle() : CornerStyle.CHAMFER;

        // When time-domain tuning on a mixed-layer net, convert the picosecond deficit using the
        // candidate corridor's own layer propagation factor rather than the net's first trace.
        double corridorSkew =
            useTimeDomain
                ? MatchedGroupTuner.deficitPsToBoard(board, shorterNet, traceLayer, currentSkewPs)
                : currentSkew;
        if (corridorSkew <= 0.0) {
          continue;
        }

        // When multiple corridors exist, also allow a split target so large skew can be
        // distributed across shorter corridors rather than failing on a single tall bump.
        double[] skewTargets =
            (corridors.size() > 1 && corridorSkew * 0.5 >= minFeatureFloor)
                ? new double[] {corridorSkew, corridorSkew * 0.5}
                : new double[] {corridorSkew};

        double step = Math.max(minStep, (startAmp - minAmp) / 4.0);
        for (double skewTarget : skewTargets) {
          for (double testAmp = startAmp; testAmp >= minAmp - 1e-6; testAmp -= step) {
            double clampedAmp = Math.max(minAmp, testAmp);
            NetMeanderConstraint stepConstraint =
                new NetMeanderConstraint(
                    minAmp,
                    clampedAmp,
                    passSpacing,
                    bumpStyle,
                    constraint.radiusPercentage(),
                    true);

            Point[] bumpPoints =
                MeanderGenerator.generateSkewBump(
                    corridor.startPoint(),
                    corridor.endPoint(),
                    skewTarget,
                    stepConstraint,
                    normalDir,
                    clampedAmp,
                    fortyFiveDegreeOnly,
                    corridorMinSpacing,
                    minFeatureFloor);

            if (bumpPoints == null || bumpPoints.length < 3) {
              continue;
            }
            if (doesBumpCrossPartnerXy(
                board, partnerNet, bumpPoints, traceHalfWidth + traceClearance)) {
              failureStats.partnerCross++;
              continue;
            }

            Polyline newPolyline =
                PostRouteLengthTuner.spliceMeanderIntoTrace(
                    targetTrace, corridor.segmentIndex(), bumpPoints);
            if (newPolyline == null) {
              continue;
            }

            double origLen = targetTrace.polyline().lengthApprox();
            double deltaLen = newPolyline.lengthApprox() - origLen;
            if (deltaLen <= 0.0) {
              continue;
            }
            // Reject candidates that overshoot and worsen absolute skew in the active domain.
            if (Math.abs(deltaLen - corridorSkew) >= corridorSkew) {
              continue;
            }

            int[] netNumbers = targetTrace.netNumbers;
            boolean fits =
                PostRouteLengthTuner.checkSplicedTraceFits(
                    board, targetTrace, corridor.segmentIndex(), newPolyline, ignoreIds);

            if (fits) {
              FixedState originalState = targetTrace.getFixedState();
              targetTrace.setFixedState(FixedState.UNFIXED);
              board.removeItem(targetTrace);
              board.insertTrace(
                  newPolyline, traceLayer, traceHalfWidth, netNumbers, traceClClass, originalState);
              bumpsAdded++;
              insertedInPass = true;
              break;
            } else {
              failureStats.clearanceReject++;
            }
          }
          if (insertedInPass) {
            break;
          }
        }

        if (insertedInPass) {
          break;
        }
      }

      if (!insertedInPass) {
        break;
      }
    }

    return bumpsAdded;
  }

  private static List<CandidateCorridor> collectPrioritizedCorridors(
      RoutingBoard board,
      Net shorterNet,
      double minLength,
      double scanMinAmp,
      double maxAmpBound,
      List<Point> bends) {
    List<CandidateCorridor> corridors =
        new ArrayList<>(
            TraceCorridorScanner.scanCorridors(
                board, shorterNet, minLength, scanMinAmp, maxAmpBound));
    if (corridors.size() <= 1 || bends.isEmpty()) {
      return corridors;
    }
    corridors.sort(
        Comparator.comparingDouble((CandidateCorridor c) -> minDistSqToBends(c, bends))
            .thenComparingInt(c -> c.trace() != null ? c.trace().getId() : Integer.MAX_VALUE)
            .thenComparingInt(CandidateCorridor::segmentIndex));
    return corridors;
  }

  private static double minDistSqToBends(CandidateCorridor corridor, List<Point> bends) {
    if (corridor.startPoint() == null || corridor.endPoint() == null) {
      return Double.MAX_VALUE;
    }
    FloatPoint s0 = corridor.startPoint().toFloat();
    FloatPoint s1 = corridor.endPoint().toFloat();
    double best = Double.MAX_VALUE;
    for (Point bend : bends) {
      double dSq = pointToSegmentDistSq(bend.toFloat(), s0, s1);
      if (dSq < best) {
        best = dSq;
      }
    }
    return best;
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

  private static void findBendsOnNet(RoutingBoard board, Net net, List<Point> outBends) {
    outBends.clear();
    Collection<Item> items = board.getConnectableItems(net.netNumber);
    for (Item item : items) {
      if (item instanceof PolylineTrace trace) {
        Polyline poly = trace.polyline();
        int count = poly.cornerCount();
        for (int i = 1; i < count - 1; i++) {
          Point prev = poly.corner(i - 1);
          Point curr = poly.corner(i);
          Point next = poly.corner(i + 1);
          Direction d1 = Direction.getInstance(prev, curr);
          Direction d2 = Direction.getInstance(curr, next);
          if (d1 != null && d2 != null && !d1.equals(d2)) {
            outBends.add(curr);
          }
        }
      }
    }
    outBends.sort(
        Comparator.comparingDouble((Point p) -> p.toFloat().x)
            .thenComparingDouble(p -> p.toFloat().y));
  }

  private static Direction determineOutwardNormal(
      CandidateCorridor corridor, RoutingBoard board, Net partnerNet, double minOutwardClearance) {
    Direction baseDir = Direction.getInstance(corridor.startPoint(), corridor.endPoint());
    if (baseDir == null) {
      return corridor.preferredNormal();
    }
    Direction leftDir = baseDir.turn45Degree(2);
    Direction rightDir = baseDir.turn45Degree(-2);

    FloatPoint p0 = corridor.startPoint().toFloat();
    FloatPoint p1 = corridor.endPoint().toFloat();
    Point midPoint =
        new IntPoint((int) Math.round((p0.x + p1.x) / 2.0), (int) Math.round((p0.y + p1.y) / 2.0));

    Point nearestPartnerPoint = findNearestPointOnNet(board, partnerNet, midPoint);
    if (nearestPartnerPoint == null) {
      return corridor.preferredNormal();
    }

    FloatPoint mid = midPoint.toFloat();
    FloatPoint partner = nearestPartnerPoint.toFloat();
    double toPartnerX = partner.x - mid.x;
    double toPartnerY = partner.y - mid.y;

    FloatPoint leftVec = leftDir.getVector().toFloat();
    double leftDot = leftVec.x * toPartnerX + leftVec.y * toPartnerY;

    FloatPoint rightVec = rightDir.getVector().toFloat();
    double rightDot = rightVec.x * toPartnerX + rightVec.y * toPartnerY;

    Direction outwardDir = (leftDot <= rightDot) ? leftDir : rightDir;
    double outwardClear =
        (outwardDir.equals(leftDir)) ? corridor.leftClearDepth() : corridor.rightClearDepth();

    if (outwardClear >= minOutwardClearance) {
      return outwardDir;
    }
    return null;
  }

  private static Point findNearestPointOnNet(RoutingBoard board, Net net, Point queryPoint) {
    if (board == null || net == null || queryPoint == null) {
      return null;
    }
    FloatPoint qp = queryPoint.toFloat();
    Point bestPoint = null;
    double minDistanceSq = Double.MAX_VALUE;

    Collection<Item> items = board.getConnectableItems(net.netNumber);
    for (Item item : items) {
      if (item instanceof PolylineTrace trace) {
        Polyline poly = trace.polyline();
        int count = poly.cornerCount();
        for (int i = 0; i < count - 1; i++) {
          FloatPoint p0 = poly.corner(i).toFloat();
          FloatPoint p1 = poly.corner(i + 1).toFloat();
          double segLenSq = (p1.x - p0.x) * (p1.x - p0.x) + (p1.y - p0.y) * (p1.y - p0.y);
          if (segLenSq <= 0.0) {
            double distSq = qp.distanceSquare(p0);
            if (distSq < minDistanceSq) {
              minDistanceSq = distSq;
              bestPoint = poly.corner(i);
            }
            continue;
          }
          double t =
              Math.max(
                  0.0,
                  Math.min(
                      1.0,
                      ((qp.x - p0.x) * (p1.x - p0.x) + (qp.y - p0.y) * (p1.y - p0.y)) / segLenSq));
          double projX = p0.x + t * (p1.x - p0.x);
          double projY = p0.y + t * (p1.y - p0.y);
          double distSq = (qp.x - projX) * (qp.x - projX) + (qp.y - projY) * (qp.y - projY);
          if (distSq < minDistanceSq) {
            minDistanceSq = distSq;
            bestPoint = new IntPoint((int) Math.round(projX), (int) Math.round(projY));
          }
        }
      } else if (item instanceof DrillItem drillItem) {
        Point center = drillItem.getCenter();
        if (center != null) {
          double distSq = qp.distanceSquare(center.toFloat());
          if (distSq < minDistanceSq) {
            minDistanceSq = distSq;
            bestPoint = center;
          }
        }
      }
    }
    return bestPoint;
  }

  private static boolean doesBumpCrossPartnerXy(
      RoutingBoard board, Net partnerNet, Point[] bumpPoints, double minXyClearance) {
    if (board == null || partnerNet == null || bumpPoints == null || bumpPoints.length < 2) {
      return false;
    }
    double thresholdSq = minXyClearance * minXyClearance;
    Collection<Item> partnerItems = board.getConnectableItems(partnerNet.netNumber);
    for (Item item : partnerItems) {
      if (!(item instanceof PolylineTrace trace) || !trace.isOnTheBoard()) {
        continue;
      }
      Polyline poly = trace.polyline();
      int count = poly.cornerCount();
      for (int i = 0; i < count - 1; i++) {
        FloatPoint a0 = poly.corner(i).toFloat();
        FloatPoint a1 = poly.corner(i + 1).toFloat();
        for (int j = 0; j < bumpPoints.length - 1; j++) {
          FloatPoint b0 = bumpPoints[j].toFloat();
          FloatPoint b1 = bumpPoints[j + 1].toFloat();
          if (segmentsDistanceSq(a0, a1, b0, b1) <= thresholdSq) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private static double segmentsDistanceSq(
      FloatPoint a0, FloatPoint a1, FloatPoint b0, FloatPoint b1) {
    if (segmentsIntersect(a0, a1, b0, b1)) {
      return 0.0;
    }
    double d1 = pointToSegmentDistSq(a0, b0, b1);
    double d2 = pointToSegmentDistSq(a1, b0, b1);
    double d3 = pointToSegmentDistSq(b0, a0, a1);
    double d4 = pointToSegmentDistSq(b1, a0, a1);
    return Math.min(Math.min(d1, d2), Math.min(d3, d4));
  }

  private static boolean segmentsIntersect(
      FloatPoint a0, FloatPoint a1, FloatPoint b0, FloatPoint b1) {
    double d1 = cross(b0, b1, a0);
    double d2 = cross(b0, b1, a1);
    double d3 = cross(a0, a1, b0);
    double d4 = cross(a0, a1, b1);
    return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
  }

  private static double cross(FloatPoint o, FloatPoint a, FloatPoint b) {
    return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
  }

  private static double pointToSegmentDistSq(FloatPoint p, FloatPoint s0, FloatPoint s1) {
    double dx = s1.x - s0.x;
    double dy = s1.y - s0.y;
    double lenSq = dx * dx + dy * dy;
    if (lenSq <= 0.0) {
      return p.distanceSquare(s0);
    }
    double t = Math.max(0.0, Math.min(1.0, ((p.x - s0.x) * dx + (p.y - s0.y) * dy) / lenSq));
    double px = s0.x + t * dx;
    double py = s0.y + t * dy;
    return (p.x - px) * (p.x - px) + (p.y - py) * (p.y - py);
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
