package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.autoroute.maze.AutorouteEngine;
import app.freerouting.autoroute.path.PlannedConnection;
import app.freerouting.board.actions.ForcedViaInserter;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Padstack;
import app.freerouting.datastructures.WorkLimit;
import app.freerouting.geometry.planar.Direction;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import app.freerouting.settings.FeatureFlagsSettings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Thread-confined coupled differential-pair router using virtual-trunk maze search followed by
 * parallel offset rail splitting, octilinear breakout leads, and symmetric via insertion.
 */
final class CoupledDiffPairRouter {

  private static final double SQRT2 = Math.sqrt(2.0);
  private static final long COUPLED_TRUNK_MAX_SEARCH_STEPS = 50_000L;
  private static final int MAX_COUPLED_LEGS_PER_PAIR = 4;
  private static final int[] VIA_LONGITUDINAL_SHIFT_STEPS = {0, 1, -1, 2, -2};
  private static final int[][] OCT_DIRS = {
    {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}
  };

  private CoupledDiffPairRouter() {}

  /**
   * Attempts coupled virtual-trunk routing for eligible registered differential pairs before
   * single-ended pass routing runs. Returns the count of pair connections routed (2 per pair).
   */
  static int routeEligiblePairs(BatchAutorouter router, int passNo) {
    return routeEligiblePairs(router, passNo, null);
  }

  static int routeEligiblePairs(
      BatchAutorouter router, int passNo, Collection<Item> autorouteItemList) {
    if (router == null
        || router.board == null
        || router.board.rules == null
        || router.board.rules.differentialPairs == null
        || router.board.rules.differentialPairs.isEmpty()
        || router.settings == null
        || !FeatureFlagsSettings.isDiffPairRoutingEnabled()
        || !router.settings.isCoupledDiffPairRoutingEnabled()) {
      return 0;
    }

    Set<Integer> eligibleNets = null;
    if (autorouteItemList != null) {
      eligibleNets = new HashSet<>();
      for (Item item : autorouteItemList) {
        for (int i = 0; i < item.netCount(); i++) {
          eligibleNets.add(item.getNetNumber(i));
        }
      }
    }

    List<DifferentialPair> pairs = new ArrayList<>(router.board.rules.differentialPairs.all());
    pairs.sort(Comparator.comparing(DifferentialPair::baseName));

    int routedConnections = 0;
    for (DifferentialPair pair : pairs) {
      if (pair == null) {
        continue;
      }
      if (router.thread != null && router.thread.isStopAutoRouterRequested()) {
        break;
      }
      if (!isEligibleForCoupledAttempt(router, pair, eligibleNets)) {
        continue;
      }
      if (hasReachedMaxItems(router)) {
        break;
      }
      int legsRoutedForPair = 0;
      while (legsRoutedForPair < MAX_COUPLED_LEGS_PER_PAIR
          && !hasReachedMaxItems(router)
          && (router.thread == null || !router.thread.isStopAutoRouterRequested())
          && isEligibleForCoupledAttempt(router, pair, eligibleNets)) {
        if (tryRoutePair(router, pair, passNo)) {
          routedConnections += 2;
          router.totalItemsRouted += 2;
          legsRoutedForPair++;
        } else {
          break;
        }
      }
      boolean stillIncomplete =
          router.board.routingLedger() != null
              && (router.board.routingLedger().incompleteCount(pair.positiveNet().netNumber) > 0
                  || router.board.routingLedger().incompleteCount(pair.negativeNet().netNumber)
                      > 0);
      boolean alreadyMarkedFallback =
          router.coupledFallbackNets.contains(pair.positiveNet().netNumber)
              || router.coupledFallbackNets.contains(pair.negativeNet().netNumber);
      if (legsRoutedForPair > 0 && !stillIncomplete) {
        if (!alreadyMarkedFallback) {
          recordPairOutcome(router, pair, true);
        }
      } else if (stillIncomplete) {
        boolean hasRemainingInterComponent =
            hasUnconnectedComponentPair(router.board, pair.positiveNet().netNumber)
                || hasUnconnectedComponentPair(router.board, pair.negativeNet().netNumber);
        if (legsRoutedForPair > 0 && !hasRemainingInterComponent) {
          // All inter-component coupled trunks succeeded; remaining items are local same-component
          // ties (e.g. USB-C dual shorted pins). Keep coupled protection unless a prior pass
          // already recorded fallback routing on this pair.
          if (!alreadyMarkedFallback) {
            recordPairOutcome(router, pair, true);
          }
        } else {
          recordPairOutcome(router, pair, false);
          if (passNo == 1 && legsRoutedForPair == 0) {
            BatchFanout.fanoutFallbackPairPins(
                router.board,
                router.settings,
                router.thread,
                pair.positiveNet().netNumber,
                pair.negativeNet().netNumber);
          }
        }
      }
    }
    return routedConnections;
  }

  private static void recordPairOutcome(
      BatchAutorouter router, DifferentialPair pair, boolean coupledSuccess) {
    if (router == null || pair == null) {
      return;
    }
    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    if (posNet == null || negNet == null) {
      return;
    }
    if (coupledSuccess) {
      router.coupledRoutedNets.add(posNet.netNumber);
      router.coupledRoutedNets.add(negNet.netNumber);
      router.coupledFallbackNets.remove(posNet.netNumber);
      router.coupledFallbackNets.remove(negNet.netNumber);
      if (router.job != null && router.job.coupledFallbackNets != null) {
        router.job.coupledFallbackNets.remove(posNet.netNumber);
        router.job.coupledFallbackNets.remove(negNet.netNumber);
      }
    } else if (!router.coupledRoutedNets.contains(posNet.netNumber)
        && !router.coupledRoutedNets.contains(negNet.netNumber)) {
      router.coupledFallbackNets.add(posNet.netNumber);
      router.coupledFallbackNets.add(negNet.netNumber);
      if (router.job != null && router.job.coupledFallbackNets != null) {
        router.job.coupledFallbackNets.add(posNet.netNumber);
        router.job.coupledFallbackNets.add(negNet.netNumber);
      }
    }
  }

  private static boolean hasReachedMaxItems(BatchAutorouter router) {
    Integer maxItems =
        router.settings != null && router.settings.autorouter != null
            ? router.settings.autorouter.maxItems
            : null;
    return maxItems != null && maxItems > 0 && router.totalItemsRouted + 1 >= maxItems;
  }

  private static boolean isEligibleForCoupledAttempt(
      BatchAutorouter router, DifferentialPair pair, Set<Integer> eligibleNets) {
    if (pair == null || !pair.hasCoupledSpacing()) {
      return false;
    }
    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    if (posNet == null || negNet == null || posNet.containsPlane() || negNet.containsPlane()) {
      return false;
    }
    if (eligibleNets != null
        && (!eligibleNets.contains(posNet.netNumber) || !eligibleNets.contains(negNet.netNumber))) {
      return false;
    }
    RoutingBoard board = router.board;
    if (board.routingLedger() == null) {
      return false;
    }
    int incPos = board.routingLedger().incompleteCount(posNet.netNumber);
    int incNeg = board.routingLedger().incompleteCount(negNet.netNumber);
    if (incPos <= 0 || incNeg <= 0) {
      return false;
    }
    return true;
  }

  private static boolean tryRoutePair(BatchAutorouter router, DifferentialPair pair, int passNo) {
    RoutingBoard board = router.board;
    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    int posNetNo = posNet.netNumber;
    int negNetNo = negNet.netNumber;

    List<EndpointMatch> matches = findEndpointMatches(board, posNetNo, negNetNo, pair, 4);
    if (matches.isEmpty()) {
      FRLogger.debug("CoupledDiffPairRouter[" + pair.baseName() + "]: no endpoint match");
      return false;
    }

    boolean fortyFiveOnly = board.rules.getTraceAngleRestriction() != AngleRestriction.NONE;
    for (EndpointMatch match : matches) {
      List<Integer> startLayers = collectSharedLayers(match.startPos, match.startNeg, router);
      List<Integer> targetLayers = collectSharedLayers(match.endPos, match.endNeg, router);
      if (startLayers.isEmpty() || targetLayers.isEmpty()) {
        continue;
      }
      // Prefer same-layer trunks before attempting cross-layer via-pair transitions.
      List<int[]> layerPairs = new ArrayList<>(startLayers.size() * targetLayers.size());
      for (int startLayer : startLayers) {
        for (int targetLayer : targetLayers) {
          layerPairs.add(new int[] {startLayer, targetLayer});
        }
      }
      layerPairs.sort(
          Comparator.comparingInt((int[] lp) -> Math.abs(lp[0] - lp[1]))
              .thenComparingInt(lp -> lp[0])
              .thenComparingInt(lp -> lp[1]));
      for (int[] lp : layerPairs) {
        if (tryRoutePairOnLayers(router, pair, passNo, match, lp[0], lp[1], fortyFiveOnly)) {
          return true;
        }
      }
    }
    FRLogger.debug(
        "CoupledDiffPairRouter["
            + pair.baseName()
            + "]: no routable trunk across "
            + matches.size()
            + " candidate endpoint match(es)");
    return false;
  }

  private static boolean tryRoutePairOnLayers(
      BatchAutorouter router,
      DifferentialPair pair,
      int passNo,
      EndpointMatch match,
      int startLayer,
      int targetLayer,
      boolean fortyFiveOnly) {
    RoutingBoard board = router.board;
    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    int posNetNo = posNet.netNumber;
    int negNetNo = negNet.netNumber;

    PairGeometry geom = computePairGeometry(board, posNet, negNet, pair, startLayer, targetLayer);
    if (geom == null) {
      FRLogger.debug("CoupledDiffPairRouter[" + pair.baseName() + "]: null geometry");
      return false;
    }

    FloatPoint startMidApprox =
        midpoint(itemCenter(match.startPos, startLayer), itemCenter(match.startNeg, startLayer));
    FloatPoint endMidApprox =
        midpoint(itemCenter(match.endPos, targetLayer), itemCenter(match.endNeg, targetLayer));

    BreakoutCandidate startBreak =
        findBreakout(
            board,
            match.startPos,
            match.startNeg,
            posNetNo,
            negNetNo,
            startLayer,
            geom.clPos,
            geom.clNeg,
            geom.halfWidthPos[startLayer],
            geom.halfWidthNeg[startLayer],
            geom.railOffset(startLayer),
            geom.intraClearance(startLayer),
            geom.virtualHalfWidth[startLayer],
            endMidApprox,
            fortyFiveOnly);
    if (startBreak == null) {
      FRLogger.debug("CoupledDiffPairRouter[" + pair.baseName() + "]: startBreak null");
      return false;
    }

    BreakoutCandidate endBreak =
        findBreakout(
            board,
            match.endPos,
            match.endNeg,
            posNetNo,
            negNetNo,
            targetLayer,
            geom.clPos,
            geom.clNeg,
            geom.halfWidthPos[targetLayer],
            geom.halfWidthNeg[targetLayer],
            geom.railOffset(targetLayer),
            geom.intraClearance(targetLayer),
            geom.virtualHalfWidth[targetLayer],
            startMidApprox,
            fortyFiveOnly);
    if (endBreak == null) {
      FRLogger.debug("CoupledDiffPairRouter[" + pair.baseName() + "]: endBreak null");
      return false;
    }

    if (pair.hasMaxUncoupledLength()) {
      double uncoupledStart = Math.max(startBreak.posLen, startBreak.negLen);
      double uncoupledEnd = Math.max(endBreak.posLen, endBreak.negLen);
      if (uncoupledStart + uncoupledEnd > pair.maxUncoupledLength()) {
        FRLogger.warn(
            "CoupledDiffPairRouter["
                + pair.baseName()
                + "]: uncoupled breakout length "
                + (uncoupledStart + uncoupledEnd)
                + " exceeds max_uncoupled_length "
                + pair.maxUncoupledLength()
                + "; clearing coupled protection on fallback.");
        return false;
      }
    }

    TrunkSearchResult trunkResult = null;
    boolean usedDirectPlan = false;
    board.generateSnapshot();
    try {
      trunkResult = searchVirtualTrunk(router, pair, geom, startBreak, endBreak, passNo, false);
    } catch (Exception e) {
      FRLogger.debug(
          "CoupledDiffPairRouter virtual trunk search exception on pair '"
              + pair.baseName()
              + "': "
              + e.getMessage());
    } finally {
      board.undo(null);
      board.clearTransientAutorouteState();
    }

    if (trunkResult == null
        || trunkResult.plan() == null
        || trunkResult.plan().segments == null
        || trunkResult.plan().segments.length == 0) {
      FRLogger.debug("CoupledDiffPairRouter[" + pair.baseName() + "]: trunkPlan null/empty");
      return false;
    }

    board.generateSnapshot();
    boolean hasCommitSnapshot = true;
    boolean committed = false;
    try {
      if (passNo > 1 && !trunkResult.rippedItemIds().isEmpty()) {
        ripItemsAsPairUnits(board, trunkResult.rippedItemIds());
      }
      committed =
          commitSplitPair(
              board, pair, geom, match, startBreak, endBreak, trunkResult.plan(), fortyFiveOnly);
      if (!committed) {
        board.undo(null);
        hasCommitSnapshot = false;
        board.clearTransientAutorouteState();
        // If the maze search returned a plan whose offset rails failed commit (e.g. a detour on a
        // collinear vertical pair), retry once with a direct aligned same-layer trunk plan.
        board.generateSnapshot();
        TrunkSearchResult directFallback = null;
        try {
          directFallback =
              searchVirtualTrunk(router, pair, geom, startBreak, endBreak, passNo, true);
        } finally {
          board.undo(null);
          board.clearTransientAutorouteState();
        }
        if (directFallback == null
            || directFallback.plan() == null
            || directFallback.plan().segments == null
            || directFallback.plan().segments.length == 0) {
          FRLogger.debug("CoupledDiffPairRouter[" + pair.baseName() + "]: commitSplitPair false");
          return false;
        }
        board.generateSnapshot();
        hasCommitSnapshot = true;
        usedDirectPlan = true;
        committed =
            commitSplitPair(
                board,
                pair,
                geom,
                match,
                startBreak,
                endBreak,
                directFallback.plan(),
                fortyFiveOnly);
        if (!committed) {
          FRLogger.debug(
              "CoupledDiffPairRouter["
                  + pair.baseName()
                  + "]: direct collinear commitSplitPair false");
          return false;
        }
      }
      board.popSnapshot();
      hasCommitSnapshot = false;
      board.clearTransientAutorouteState();
      FRLogger.info(
          String.format(
              "CoupledDiffPairRouter: routed coupled pair '%s' (%s, %s) on pass #%d%s.",
              pair.baseName(),
              posNet.name,
              negNet.name,
              passNo,
              usedDirectPlan ? " [direct]" : ""));
      return true;
    } catch (Exception e) {
      FRLogger.debug(
          "CoupledDiffPairRouter commit fallback on pair '"
              + pair.baseName()
              + "': "
              + e.getMessage());
      return false;
    } finally {
      if (!committed && hasCommitSnapshot) {
        board.undo(null);
        board.clearTransientAutorouteState();
      }
    }
  }

  private record TrunkSearchResult(PlannedConnection plan, List<Integer> rippedItemIds) {}

  private static TrunkSearchResult searchVirtualTrunk(
      BatchAutorouter router,
      DifferentialPair pair,
      PairGeometry geom,
      BreakoutCandidate startBreak,
      BreakoutCandidate endBreak,
      int passNo,
      boolean directOnly) {
    RoutingBoard board = router.board;
    int posNetNo = pair.positiveNet().netNumber;
    int[] virtualNetArr = new int[] {posNetNo};

    int stubLen = 2;
    Polyline seedPoly = buildTinyStub(startBreak.anchorMid, startBreak.dirVec, stubLen);
    Polyline goalPoly = buildTinyStub(endBreak.anchorMid, endBreak.dirVec, stubLen);
    if (seedPoly == null || goalPoly == null) {
      return null;
    }

    int hwStart = Math.max(1, geom.halfWidthPos[startBreak.layer]);
    int hwEnd = Math.max(1, geom.halfWidthPos[endBreak.layer]);
    if (!board.checkPolylineTrace(seedPoly, startBreak.layer, hwStart, virtualNetArr, geom.clPos)
        || !board.checkPolylineTrace(goalPoly, endBreak.layer, hwEnd, virtualNetArr, geom.clPos)) {
      return null;
    }

    board.insertTrace(
        seedPoly, startBreak.layer, hwStart, virtualNetArr, geom.clPos, FixedState.UNFIXED);
    PolylineTrace seedTrace =
        findTraceAtEndpoint(board, posNetNo, startBreak.layer, seedPoly.firstCorner());

    board.insertTrace(
        goalPoly, endBreak.layer, hwEnd, virtualNetArr, geom.clPos, FixedState.UNFIXED);
    PolylineTrace goalTrace =
        findTraceAtEndpoint(board, posNetNo, endBreak.layer, goalPoly.firstCorner());
    if (seedTrace == null || goalTrace == null) {
      return null;
    }

    boolean routedFirst = pair.positiveNet().isRoutedFirst() || pair.negativeNet().isRoutedFirst();
    int viaCost =
        routedFirst ? router.settings.getPriorityViaCosts() : router.settings.getViaCosts();
    AutorouteControl ctrl =
        new AutorouteControl(board, posNetNo, router.settings, viaCost, router.getTraceCosts());
    ctrl.coupledPartnerNetNumber = pair.negativeNet().netNumber;
    ctrl.coupledGapBoardUnits = (int) Math.ceil(pair.coupledSpacing());
    ctrl.coupledMaxUncoupledLengthBoardUnits = pair.maxUncoupledLength();
    ctrl.ripupAllowed = passNo > 1;
    ctrl.ripupCosts = router.getStartRipupCosts() * passNo;
    ctrl.removeUnconnectedVias = router.isRemoveUnconnectedVias();

    for (int layer = 0; layer < ctrl.layerCount; layer++) {
      int origHw = ctrl.traceHalfWidth[layer];
      int comp = ctrl.compensatedTraceHalfWidth[layer] - origHw;
      ctrl.traceHalfWidth[layer] = geom.virtualHalfWidth[layer];
      ctrl.compensatedTraceHalfWidth[layer] = geom.virtualHalfWidth[layer] + comp;
      ctrl.updateTraceClearanceOffset(layer, board);
      if (layer < ctrl.viaRadii.length) {
        ctrl.viaRadii[layer] += geom.railOffset(layer);
      }
    }

    if (directOnly) {
      PlannedConnection directPlan =
          buildDirectCollinearTrunkPlan(
              board,
              pair,
              geom,
              startBreak,
              endBreak,
              virtualNetArr,
              seedTrace.getId(),
              goalTrace.getId());
      return directPlan != null ? new TrunkSearchResult(directPlan, List.of()) : null;
    }

    AutorouteEngine engine =
        board.initAutoroute(
            posNetNo,
            ctrl.traceClearanceClassIndex,
            router.thread,
            new WorkLimit(COUPLED_TRUNK_MAX_SEARCH_STEPS));
    SortedSet<Item> rippedItems = new TreeSet<>();
    Map<Item, Integer> ripupCosts = new LinkedHashMap<>();
    PlannedConnection plan =
        engine.findConnectionPlan(
            Set.of(seedTrace), Set.of(goalTrace), ctrl, rippedItems, ripupCosts);
    if (plan == null) {
      PlannedConnection directPlan =
          buildDirectCollinearTrunkPlan(
              board,
              pair,
              geom,
              startBreak,
              endBreak,
              virtualNetArr,
              seedTrace.getId(),
              goalTrace.getId());
      return directPlan != null ? new TrunkSearchResult(directPlan, List.of()) : null;
    }
    List<Integer> rippedIds = new ArrayList<>(rippedItems.size());
    for (Item item : rippedItems) {
      if (item != null && !item.isUserFixed() && !item.isShoveFixed()) {
        rippedIds.add(item.getId());
      }
    }
    return new TrunkSearchResult(plan, rippedIds);
  }

  private static PlannedConnection buildDirectCollinearTrunkPlan(
      RoutingBoard board,
      DifferentialPair pair,
      PairGeometry geom,
      BreakoutCandidate startBreak,
      BreakoutCandidate endBreak,
      int[] virtualNetArr,
      int seedTraceId,
      int goalTraceId) {
    if (startBreak.layer != endBreak.layer) {
      return null;
    }
    IntPoint start = startBreak.anchorMid;
    IntPoint end = endBreak.anchorMid;
    if (start == null || end == null || start.equals(end)) {
      return null;
    }
    Direction dir = Direction.getInstance(start, end);
    if (dir == null || !dir.isMultipleOf45Degree()) {
      return null;
    }
    AngleRestriction restriction =
        board.rules != null
            ? board.rules.getTraceAngleRestriction()
            : AngleRestriction.FORTYFIVE_DEGREE;
    // Skip direct fallback on strict 90-degree boards because commitSplitPair's join helpers use
    // 45-degree elbows when breakout/rail tips are not already orthogonally aligned.
    if (restriction == AngleRestriction.NINETY_DEGREE) {
      return null;
    }
    int layer = startBreak.layer;
    Polyline directPoly = new Polyline(new Point[] {start, end});
    int checkHw = Math.max(1, geom.virtualHalfWidth[layer]);
    int[] negNetArr = new int[] {pair.negativeNet().netNumber};
    int[] ignoreStubs = new int[] {seedTraceId, goalTraceId};
    // Verify clearance for both nets at virtual half-width, ignoring the temporary seed/goal stubs.
    if (!board.checkPolylineTraceIgnoring(
            directPoly, layer, checkHw, virtualNetArr, geom.clPos, ignoreStubs)
        || !board.checkPolylineTraceIgnoring(
            directPoly, layer, checkHw, negNetArr, geom.clNeg, ignoreStubs)) {
      return null;
    }
    // PlannedConnection stores segments target -> start, matching AutorouteEngine output.
    return PlannedConnection.direct(
        pair.positiveNet().netNumber, seedTraceId, goalTraceId, layer, new IntPoint[] {end, start});
  }

  private static void ripItemsAsPairUnits(RoutingBoard board, List<Integer> rippedItemIds) {
    if (board == null || rippedItemIds == null || rippedItemIds.isEmpty()) {
      return;
    }
    Set<Integer> seedIds = new HashSet<>(rippedItemIds);
    Map<Integer, IntBox> partnerNetRegions = new LinkedHashMap<>();
    Set<Item> toRemove = new java.util.LinkedHashSet<>();
    Set<Integer> affectedNets = new HashSet<>();
    for (Item item : board.getItems()) {
      if (item == null || !item.isOnTheBoard()) {
        continue;
      }
      if (seedIds.contains(item.getId()) && !item.isUserFixed() && !item.isShoveFixed()) {
        toRemove.addAll(item.getConnectionItems(Item.StopConnectionOption.NONE));
        for (int i = 0; i < item.netCount(); i++) {
          int netNo = item.getNetNumber(i);
          affectedNets.add(netNo);
          if (board.rules != null && board.rules.differentialPairs != null) {
            Net net = board.rules.nets.get(netNo);
            DifferentialPair dp =
                net != null ? board.rules.differentialPairs.findForNet(net) : null;
            if (dp != null) {
              Net partner = dp.getPartner(net);
              if (partner != null) {
                int margin =
                    (int) Math.ceil(Math.max(500.0, dp.coupledSpacing() * 6.0))
                        + board.rules.getTraceHalfWidth(partner.netNumber, 0) * 4;
                IntBox expanded = item.boundingBox().offset(margin);
                partnerNetRegions.merge(partner.netNumber, expanded, IntBox::union);
              }
            }
          }
        }
      }
    }
    if (!partnerNetRegions.isEmpty()) {
      for (Map.Entry<Integer, IntBox> entry : partnerNetRegions.entrySet()) {
        int partnerNetNo = entry.getKey();
        IntBox region = entry.getValue();
        for (Item item : board.getConnectableItems(partnerNetNo)) {
          if ((item instanceof Trace || item instanceof app.freerouting.board.model.items.Via)
              && item.isOnTheBoard()
              && !item.isUserFixed()
              && !item.isShoveFixed()
              && item.boundingBox().intersects(region)) {
            toRemove.addAll(item.getConnectionItems(Item.StopConnectionOption.NONE));
            affectedNets.add(partnerNetNo);
          }
        }
      }
    }
    for (Item item : toRemove) {
      if (item != null && item.isOnTheBoard() && !item.isUserFixed() && !item.isShoveFixed()) {
        for (int i = 0; i < item.netCount(); i++) {
          affectedNets.add(item.getNetNumber(i));
        }
        board.removeItem(item);
      }
    }
    for (int netNo : affectedNets) {
      board.removeTraceTails(netNo, Item.StopConnectionOption.NONE);
    }
  }

  private static PolylineTrace findTraceAtEndpoint(
      RoutingBoard board, int netNo, int layer, Point pt) {
    for (Item item : board.getConnectableItems(netNo)) {
      if (item instanceof PolylineTrace trace && trace.getLayer() == layer) {
        if (trace.firstCorner().equals(pt) || trace.lastCorner().equals(pt)) {
          return trace;
        }
      }
    }
    return null;
  }

  private static boolean commitSplitPair(
      RoutingBoard board,
      DifferentialPair pair,
      PairGeometry geom,
      EndpointMatch match,
      BreakoutCandidate startBreak,
      BreakoutCandidate endBreak,
      PlannedConnection trunkPlan,
      boolean fortyFiveOnly) {
    int posNetNo = pair.positiveNet().netNumber;
    int negNetNo = pair.negativeNet().netNumber;
    int[] posNetArr = new int[] {posNetNo};
    int[] negNetArr = new int[] {negNetNo};

    // PlannedConnection segments are stored target -> start; reverse to start -> end.
    List<PlannedConnection.Segment> forwardSegments = new ArrayList<>();
    for (int i = trunkPlan.segments.length - 1; i >= 0; i--) {
      PlannedConnection.Segment src = trunkPlan.segments[i];
      if (src.corners == null || src.corners.length < 2) {
        continue;
      }
      IntPoint[] rev = new IntPoint[src.corners.length];
      for (int c = 0; c < src.corners.length; c++) {
        rev[c] = src.corners[src.corners.length - 1 - c];
      }
      IntPoint[] cleaned = removeMicroSegments(rev, 10.0);
      if (cleaned.length >= 2) {
        forwardSegments.add(new PlannedConnection.Segment(cleaned, src.layer));
      }
    }
    if (forwardSegments.isEmpty()) {
      return false;
    }

    int maxItemIdBefore = board.communication.idGenerator.maxGeneratedId();

    Point prevPosEnd = startBreak.posLaunch;
    Point prevNegEnd = startBreak.negLaunch;
    int prevLayer = startBreak.layer;
    boolean startLeadConsumed = false;

    for (int segIndex = 0; segIndex < forwardSegments.size(); segIndex++) {
      PlannedConnection.Segment seg = forwardSegments.get(segIndex);
      int layer = seg.layer;
      if (layer != prevLayer) {
        if (!startLeadConsumed) {
          List<Point> initPos = new ArrayList<>();
          Collections.addAll(initPos, startBreak.posLead);
          List<Point> initNeg = new ArrayList<>();
          Collections.addAll(initNeg, startBreak.negLead);
          if (!insertCheckedTrace(
                  board, initPos, prevLayer, geom.halfWidthPos[prevLayer], posNetArr, geom.clPos)
              || !insertCheckedTrace(
                  board, initNeg, prevLayer, geom.halfWidthNeg[prevLayer], negNetArr, geom.clNeg)) {
            return false;
          }
          startLeadConsumed = true;
        }
        Point viaCenter = seg.corners[0];
        FloatPoint outTan = segDirection(seg.corners[0], seg.corners[1]);
        FloatPoint bisectorTan = outTan;
        if (segIndex > 0) {
          var prevCorners = forwardSegments.get(segIndex - 1).corners;
          FloatPoint inTan =
              segDirection(
                  prevCorners[prevCorners.length - 2], prevCorners[prevCorners.length - 1]);
          double bx = inTan.x + outTan.x;
          double by = inTan.y + outTan.y;
          double bisectorLen = Math.hypot(bx, by);
          if (bisectorLen > 1e-3) {
            bisectorTan = new FloatPoint(bx / bisectorLen, by / bisectorLen);
          }
        }
        ViaPairTips tips =
            insertSymmetricViaPair(
                board,
                geom,
                posNetArr,
                negNetArr,
                viaCenter,
                bisectorTan,
                prevLayer,
                layer,
                prevPosEnd,
                prevNegEnd);
        if (tips == null) {
          return false;
        }
        if (!prevPosEnd.equals(tips.posTip)) {
          List<Point> bridgePos = new ArrayList<>();
          bridgePos.add(prevPosEnd);
          appendJoined(bridgePos, prevPosEnd, tips.posTip, fortyFiveOnly);
          if (!insertCheckedTrace(
              board, bridgePos, prevLayer, geom.halfWidthPos[prevLayer], posNetArr, geom.clPos)) {
            return false;
          }
        }
        if (!prevNegEnd.equals(tips.negTip)) {
          List<Point> bridgeNeg = new ArrayList<>();
          bridgeNeg.add(prevNegEnd);
          appendJoined(bridgeNeg, prevNegEnd, tips.negTip, fortyFiveOnly);
          if (!insertCheckedTrace(
              board, bridgeNeg, prevLayer, geom.halfWidthNeg[prevLayer], negNetArr, geom.clNeg)) {
            return false;
          }
        }
        prevPosEnd = tips.posTip;
        prevNegEnd = tips.negTip;
        prevLayer = layer;
      }

      double offset = geom.railOffset(layer);
      FloatPoint firstTan = segDirection(seg.corners[0], seg.corners[1]);
      boolean positiveOnLeft = isPositiveOnLeft(prevPosEnd, prevNegEnd, firstTan);

      Point[] posTrunk =
          buildParallelOffsetPolyline(
              seg.corners, positiveOnLeft ? offset : -offset, fortyFiveOnly);
      Point[] negTrunk =
          buildParallelOffsetPolyline(
              seg.corners, positiveOnLeft ? -offset : offset, fortyFiveOnly);
      if (posTrunk == null || negTrunk == null) {
        return false;
      }

      List<Point> posCorners = new ArrayList<>();
      if (!startLeadConsumed) {
        spliceLeadToTrunkStart(posCorners, startBreak.posLead, posTrunk, offset, fortyFiveOnly);
      } else {
        connectTipToTrunkStart(posCorners, prevPosEnd, posTrunk, fortyFiveOnly);
      }

      List<Point> negCorners = new ArrayList<>();
      if (!startLeadConsumed) {
        spliceLeadToTrunkStart(negCorners, startBreak.negLead, negTrunk, offset, fortyFiveOnly);
      } else {
        connectTipToTrunkStart(negCorners, prevNegEnd, negTrunk, fortyFiveOnly);
      }
      startLeadConsumed = true;

      if (segIndex == forwardSegments.size() - 1) {
        if (layer != endBreak.layer) {
          Point endViaCenter = seg.corners[seg.corners.length - 1];
          Point endPos = posCorners.get(posCorners.size() - 1);
          Point endNeg = negCorners.get(negCorners.size() - 1);
          ViaPairTips endTips =
              insertSymmetricViaPair(
                  board,
                  geom,
                  posNetArr,
                  negNetArr,
                  endViaCenter,
                  segDirection(
                      seg.corners[seg.corners.length - 2], seg.corners[seg.corners.length - 1]),
                  layer,
                  endBreak.layer,
                  endPos,
                  endNeg);
          if (endTips == null) {
            return false;
          }
          appendJoined(posCorners, endPos, endTips.posTip, fortyFiveOnly);
          appendJoined(negCorners, endNeg, endTips.negTip, fortyFiveOnly);
          if (!insertCheckedTrace(
                  board, posCorners, layer, geom.halfWidthPos[layer], posNetArr, geom.clPos)
              || !insertCheckedTrace(
                  board, negCorners, layer, geom.halfWidthNeg[layer], negNetArr, geom.clNeg)) {
            return false;
          }
          if (!insertBreakoutFinish(
                  board,
                  endTips.posTip,
                  endBreak.posLead,
                  endBreak.layer,
                  geom.halfWidthPos[endBreak.layer],
                  posNetArr,
                  geom.clPos,
                  fortyFiveOnly)
              || !insertBreakoutFinish(
                  board,
                  endTips.negTip,
                  endBreak.negLead,
                  endBreak.layer,
                  geom.halfWidthNeg[endBreak.layer],
                  negNetArr,
                  geom.clNeg,
                  fortyFiveOnly)) {
            return false;
          }
          break;
        } else {
          spliceTrunkEndToLead(posCorners, endBreak.posLead, offset, fortyFiveOnly);
          spliceTrunkEndToLead(negCorners, endBreak.negLead, offset, fortyFiveOnly);
        }
      }

      if (!insertCheckedTrace(
              board, posCorners, layer, geom.halfWidthPos[layer], posNetArr, geom.clPos)
          || !insertCheckedTrace(
              board, negCorners, layer, geom.halfWidthNeg[layer], negNetArr, geom.clNeg)) {
        return false;
      }

      prevPosEnd = posCorners.get(posCorners.size() - 1);
      prevNegEnd = negCorners.get(negCorners.size() - 1);
      prevLayer = layer;
    }

    if (!match.startPos.getConnectedSet(posNetNo).contains(match.endPos)
        || !match.startNeg.getConnectedSet(negNetNo).contains(match.endNeg)) {
      FRLogger.info("CoupledDiffPairRouter post-insert NOT CONNECTED pair=" + pair.baseName());
      return false;
    }

    if (!hasSameLayerCoupling(board, pair, posNetNo, negNetNo, maxItemIdBefore)) {
      FRLogger.info("CoupledDiffPairRouter post-insert LAYER MISMATCH pair=" + pair.baseName());
      return false;
    }

    boolean okViol =
        hasZeroNewViolations(board, posNetNo, maxItemIdBefore)
            && hasZeroNewViolations(board, negNetNo, maxItemIdBefore);
    if (!okViol) {
      FRLogger.info("CoupledDiffPairRouter post-insert VIOLATION pair=" + pair.baseName());
    }
    return okViol;
  }

  private static boolean insertBreakoutFinish(
      RoutingBoard board,
      Point fromPt,
      Point[] endLeadReversed,
      int layer,
      int halfWidth,
      int[] netArr,
      int clClass,
      boolean fortyFiveOnly) {
    List<Point> corners = new ArrayList<>();
    corners.add(fromPt);
    Point launchPt = endLeadReversed[endLeadReversed.length - 1];
    appendJoined(corners, fromPt, launchPt, fortyFiveOnly);
    for (int i = endLeadReversed.length - 2; i >= 0; i--) {
      appendUnique(corners, endLeadReversed[i]);
    }
    return insertCheckedTrace(board, corners, layer, halfWidth, netArr, clClass);
  }

  private static boolean hasSameLayerCoupling(
      RoutingBoard board, DifferentialPair pair, int posNetNo, int negNetNo, int maxItemIdBefore) {
    List<PolylineTrace> posTraces = new ArrayList<>();
    List<PolylineTrace> negTraces = new ArrayList<>();
    Set<Integer> posLayers = new TreeSet<>();
    Set<Integer> negLayers = new TreeSet<>();
    for (Item item : board.getConnectableItems(posNetNo)) {
      if (item instanceof PolylineTrace trace && item.getId() > maxItemIdBefore) {
        posTraces.add(trace);
        posLayers.add(trace.getLayer());
      }
    }
    for (Item item : board.getConnectableItems(negNetNo)) {
      if (item instanceof PolylineTrace trace && item.getId() > maxItemIdBefore) {
        negTraces.add(trace);
        negLayers.add(trace.getLayer());
      }
    }
    if (posLayers.isEmpty() || !posLayers.equals(negLayers)) {
      return false;
    }
    int margin = (int) Math.ceil(Math.max(100.0, pair.coupledSpacing() * 6.0)) + 400;
    for (PolylineTrace pt : posTraces) {
      IntBox pBox = pt.boundingBox().offset(margin);
      boolean hasPartnerOnLayer = false;
      for (PolylineTrace nt : negTraces) {
        if (nt.getLayer() == pt.getLayer() && pBox.intersects(nt.boundingBox())) {
          hasPartnerOnLayer = true;
          break;
        }
      }
      if (!hasPartnerOnLayer) {
        return false;
      }
    }
    for (PolylineTrace nt : negTraces) {
      IntBox nBox = nt.boundingBox().offset(margin);
      boolean hasPartnerOnLayer = false;
      for (PolylineTrace pt : posTraces) {
        if (pt.getLayer() == nt.getLayer() && nBox.intersects(pt.boundingBox())) {
          hasPartnerOnLayer = true;
          break;
        }
      }
      if (!hasPartnerOnLayer) {
        return false;
      }
    }
    return true;
  }

  private static boolean hasZeroNewViolations(RoutingBoard board, int netNo, int maxItemIdBefore) {
    for (Item item : board.getConnectableItems(netNo)) {
      if (item.getId() > maxItemIdBefore && !item.clearanceViolations().isEmpty()) {
        return false;
      }
    }
    return true;
  }

  private static boolean insertCheckedTrace(
      RoutingBoard board,
      List<Point> cornerList,
      int layer,
      int halfWidth,
      int[] netArr,
      int clClass) {
    if (cornerList.size() < 2) {
      return false;
    }
    Polyline poly = new Polyline(cornerList.toArray(new Point[0]));
    if (poly.cornerCount() < 2 || poly.lengthApprox() < 1.0) {
      return true;
    }
    if (!board.checkPolylineTraceIgnoring(poly, layer, halfWidth, netArr, clClass, new int[0])) {
      FRLogger.debug(
          "CoupledDiffPairRouter insertCheckedTrace rejected net="
              + netArr[0]
              + " layer="
              + layer
              + " corners="
              + cornerList);
      return false;
    }
    board.insertTrace(poly, layer, halfWidth, netArr, clClass, FixedState.UNFIXED);
    return true;
  }

  private record ViaPairTips(Point posTip, Point negTip) {}

  private static ViaPairTips insertSymmetricViaPair(
      RoutingBoard board,
      PairGeometry geom,
      int[] posNetArr,
      int[] negNetArr,
      Point center,
      FloatPoint tan,
      int fromLayer,
      int toLayer,
      Point prevPosEnd,
      Point prevNegEnd) {
    int minLayer = Math.min(fromLayer, toLayer);
    int maxLayer = Math.max(fromLayer, toLayer);
    Padstack padstack = findPadstack(board, geom, minLayer, maxLayer);
    if (padstack == null) {
      return null;
    }

    int viaDiameter = Math.max(1, board.clearanceValue(geom.clPos, geom.clNeg, minLayer));
    int clr = 0;
    int maxHw = 0;
    for (int l = minLayer; l <= maxLayer; l++) {
      var shape = padstack.getShape(l);
      if (shape != null) {
        viaDiameter =
            Math.max(
                viaDiameter, Math.max(shape.boundingBox().width(), shape.boundingBox().height()));
      }
      clr = Math.max(clr, board.clearanceValue(geom.clPos, geom.clNeg, l));
      maxHw = Math.max(maxHw, Math.max(geom.halfWidthPos[l], geom.halfWidthNeg[l]));
    }
    double minRailToOppositeVia = 0.5 * viaDiameter + maxHw + clr;
    double viaHalfPitch =
        Math.max(
            Math.max(geom.railOffset(minLayer), 0.5 * (viaDiameter + clr) + 6.0),
            (minRailToOppositeVia - geom.railOffset(minLayer)) / 0.92 + 50.0);

    FloatPoint leftNormal = new FloatPoint(-tan.y, tan.x);
    boolean posLeft = isPositiveOnLeft(prevPosEnd, prevNegEnd, tan);
    double sign = posLeft ? 1.0 : -1.0;

    FloatPoint cf = center.toFloat();
    ViaInfo dummyInfo = findViaInfo(board, geom, padstack);
    if (dummyInfo == null) {
      return null;
    }

    int shiftStep = Math.max(viaDiameter, 100);
    for (int shiftIndex : VIA_LONGITUDINAL_SHIFT_STEPS) {
      double longShift = shiftIndex * shiftStep;
      double midX = cf.x + longShift * tan.x;
      double midY = cf.y + longShift * tan.y;
      IntPoint viaPosPt =
          new IntPoint(
              (int) Math.round(midX + sign * viaHalfPitch * leftNormal.x),
              (int) Math.round(midY + sign * viaHalfPitch * leftNormal.y));
      IntPoint viaNegPt =
          new IntPoint(
              (int) Math.round(midX - sign * viaHalfPitch * leftNormal.x),
              (int) Math.round(midY - sign * viaHalfPitch * leftNormal.y));
      if (viaPosPt.equals(viaNegPt)) {
        continue;
      }
      if (!ForcedViaInserter.check(
              dummyInfo, viaPosPt, posNetArr, 0, 0, board, geom.halfWidthPos, geom.clPos, false)
          || !ForcedViaInserter.check(
              dummyInfo, viaNegPt, negNetArr, 0, 0, board, geom.halfWidthNeg, geom.clNeg, false)) {
        continue;
      }
      board.insertVia(padstack, viaPosPt, posNetArr, geom.clPos, FixedState.UNFIXED, false);
      board.insertVia(padstack, viaNegPt, negNetArr, geom.clNeg, FixedState.UNFIXED, false);
      return viaPosPt.toFloat().distance(viaNegPt.toFloat()) >= viaHalfPitch
          ? new ViaPairTips(viaPosPt, viaNegPt)
          : null;
    }
    return null;
  }

  private static ViaInfo findViaInfo(RoutingBoard board, PairGeometry geom, Padstack padstack) {
    ViaRule rule = geom.viaRule;
    if (rule != null) {
      for (int i = 0; i < rule.viaCount(); i++) {
        ViaInfo info = rule.getVia(i);
        if (info.getPadstack() == padstack) {
          return info;
        }
      }
    }
    return new ViaInfo("coupled_via", padstack, geom.clPos, false, board.rules);
  }

  private static Padstack findPadstack(
      RoutingBoard board, PairGeometry geom, int minLayer, int maxLayer) {
    if (geom.viaRule != null) {
      for (int i = 0; i < geom.viaRule.viaCount(); i++) {
        Padstack ps = geom.viaRule.getVia(i).getPadstack();
        if (ps != null && ps.fromLayer() <= minLayer && ps.toLayer() >= maxLayer) {
          return ps;
        }
      }
    }
    if (board.library != null && board.library.viaPadstackCount() > 0) {
      for (int i = 0; i < board.library.viaPadstackCount(); i++) {
        Padstack ps = board.library.getViaPadstack(i);
        if (ps != null && ps.fromLayer() <= minLayer && ps.toLayer() >= maxLayer) {
          return ps;
        }
      }
    }
    return null;
  }

  private static Point[] buildParallelOffsetPolyline(
      IntPoint[] corners, double signedOffset, boolean fortyFiveOnly) {
    int count = corners.length;
    if (count < 2) {
      return null;
    }

    double[] px = new double[count - 1];
    double[] py = new double[count - 1];
    double[] ux = new double[count - 1];
    double[] uy = new double[count - 1];

    for (int i = 0; i < count - 1; i++) {
      FloatPoint a = corners[i].toFloat();
      FloatPoint b = corners[i + 1].toFloat();
      double dx = b.x - a.x;
      double dy = b.y - a.y;
      double len = Math.hypot(dx, dy);
      if (len < 1e-6) {
        return null;
      }
      ux[i] = dx / len;
      uy[i] = dy / len;

      double nx = -uy[i];
      double ny = ux[i];
      double shiftX = signedOffset * nx;
      double shiftY = signedOffset * ny;
      if (fortyFiveOnly) {
        shiftX = Math.round(shiftX);
        shiftY = Math.round(shiftY);
      }
      px[i] = a.x + shiftX;
      py[i] = a.y + shiftY;
    }

    List<Point> shifted = new ArrayList<>(count);
    shifted.add(new IntPoint((int) Math.round(px[0]), (int) Math.round(py[0])));

    for (int i = 0; i < count - 2; i++) {
      double det = ux[i] * uy[i + 1] - uy[i] * ux[i + 1];
      if (Math.abs(det) < 1e-4) {
        continue;
      }
      double diffX = px[i + 1] - px[i];
      double diffY = py[i + 1] - py[i];
      double t = (diffX * uy[i + 1] - diffY * ux[i + 1]) / det;
      IntPoint corner =
          new IntPoint((int) Math.round(px[i] + t * ux[i]), (int) Math.round(py[i] + t * uy[i]));
      Point prev = shifted.get(shifted.size() - 1);
      FloatPoint pf = prev.toFloat();
      FloatPoint cf = corner.toFloat();
      if ((cf.x - pf.x) * ux[i] + (cf.y - pf.y) * uy[i] < -1.0) {
        return null;
      }
      if (!prev.equals(corner)) {
        shifted.add(corner);
      }
    }

    FloatPoint lastOrig = corners[count - 1].toFloat();
    double lastShiftX = signedOffset * (-uy[count - 2]);
    double lastShiftY = signedOffset * ux[count - 2];
    if (fortyFiveOnly) {
      lastShiftX = Math.round(lastShiftX);
      lastShiftY = Math.round(lastShiftY);
    }
    IntPoint endPt =
        new IntPoint(
            (int) Math.round(lastOrig.x + lastShiftX), (int) Math.round(lastOrig.y + lastShiftY));
    if (!shifted.get(shifted.size() - 1).equals(endPt)) {
      shifted.add(endPt);
    }
    return shifted.toArray(new Point[0]);
  }

  private static boolean isPositiveOnLeft(Point posPt, Point negPt, FloatPoint tanVec) {
    FloatPoint pos = posPt.toFloat();
    FloatPoint neg = negPt.toFloat();
    double dx = pos.x - neg.x;
    double dy = pos.y - neg.y;
    double leftX = -tanVec.y;
    double leftY = tanVec.x;
    return (dx * leftX + dy * leftY) >= 0.0;
  }

  private static FloatPoint segDirection(Point a, Point b) {
    FloatPoint fa = a.toFloat();
    FloatPoint fb = b.toFloat();
    double dx = fb.x - fa.x;
    double dy = fb.y - fa.y;
    double len = Math.hypot(dx, dy);
    return len > 0.0 ? new FloatPoint(dx / len, dy / len) : new FloatPoint(1.0, 0.0);
  }

  private static void connectTipToTrunkStart(
      List<Point> dst, Point tip, Point[] trunk, boolean fortyFiveOnly) {
    dst.add(tip);
    int startIdx = 0;
    if (trunk.length >= 2) {
      FloatPoint tf = tip.toFloat();
      FloatPoint t0 = trunk[0].toFloat();
      FloatPoint t1 = trunk[1].toFloat();
      double dx = t1.x - t0.x;
      double dy = t1.y - t0.y;
      // If tip is already ahead of trunk[0] along trunk[0]->trunk[1], skip trunk[0] so the fan-in
      // doesn't double back over the via pad.
      if ((t0.x - tf.x) * dx + (t0.y - tf.y) * dy < 0.0
          && (t1.x - tf.x) * dx + (t1.y - tf.y) * dy > 0.0) {
        startIdx = 1;
      }
    }
    appendJoined(dst, tip, trunk[startIdx], fortyFiveOnly);
    for (int c = startIdx + 1; c < trunk.length; c++) {
      appendUnique(dst, trunk[c]);
    }
  }

  private static IntPoint[] removeMicroSegments(IntPoint[] corners, double minLen) {
    if (corners.length <= 2) {
      return corners;
    }
    List<IntPoint> out = new ArrayList<>(corners.length);
    out.add(corners[0]);
    for (int i = 1; i < corners.length - 1; i++) {
      if (out.get(out.size() - 1).toFloat().distance(corners[i].toFloat()) >= minLen) {
        out.add(corners[i]);
      }
    }
    IntPoint last = corners[corners.length - 1];
    if (out.size() >= 2 && out.get(out.size() - 1).toFloat().distance(last.toFloat()) < minLen) {
      out.set(out.size() - 1, last);
    } else if (!out.get(out.size() - 1).equals(last)) {
      out.add(last);
    }
    return out.toArray(new IntPoint[0]);
  }

  private static void spliceLeadToTrunkStart(
      List<Point> dst, Point[] lead, Point[] trunk, double offset, boolean fortyFiveOnly) {
    if (lead.length >= 2 && trunk.length >= 2) {
      Point a1 = lead[lead.length - 2];
      Point a2 = lead[lead.length - 1];
      IntPoint miter = computeForwardMiter(a1, a2, trunk[0], trunk[1], 4.0 * offset);
      int skipIdx = 1;
      if (miter == null && trunk.length >= 3) {
        miter = computeForwardMiter(a1, a2, trunk[1], trunk[2], 4.0 * offset);
        skipIdx = 2;
      }
      if (miter != null) {
        for (int i = 0; i < lead.length - 1; i++) {
          appendUnique(dst, lead[i]);
        }
        appendJoined(dst, a1, miter, fortyFiveOnly);
        appendJoined(dst, miter, trunk[skipIdx], fortyFiveOnly);
        for (int c = skipIdx + 1; c < trunk.length; c++) {
          appendUnique(dst, trunk[c]);
        }
        return;
      }
    }
    Collections.addAll(dst, lead);
    appendJoined(dst, lead[lead.length - 1], trunk[0], fortyFiveOnly);
    for (int c = 1; c < trunk.length; c++) {
      appendUnique(dst, trunk[c]);
    }
  }

  private static void spliceTrunkEndToLead(
      List<Point> dst, Point[] endLead, double offset, boolean fortyFiveOnly) {
    if (dst.size() >= 2 && endLead.length >= 2) {
      Point t1 = dst.get(dst.size() - 2);
      Point t2 = dst.get(dst.size() - 1);
      Point leadLaunch = endLead[endLead.length - 1];
      Point leadNext = endLead[endLead.length - 2];
      IntPoint miter = computeForwardMiter(t1, t2, leadLaunch, leadNext, 4.0 * offset);
      if (miter != null) {
        dst.remove(dst.size() - 1);
        appendJoined(dst, t1, miter, fortyFiveOnly);
        appendJoined(dst, miter, leadNext, fortyFiveOnly);
        for (int c = endLead.length - 3; c >= 0; c--) {
          appendUnique(dst, endLead[c]);
        }
        return;
      }
      if (dst.size() >= 3) {
        Point t0 = dst.get(dst.size() - 3);
        IntPoint prevMiter = computeForwardMiter(t0, t1, leadLaunch, leadNext, 4.0 * offset);
        if (prevMiter != null) {
          dst.remove(dst.size() - 1);
          dst.remove(dst.size() - 1);
          appendJoined(dst, t0, prevMiter, fortyFiveOnly);
          appendJoined(dst, prevMiter, leadNext, fortyFiveOnly);
          for (int c = endLead.length - 3; c >= 0; c--) {
            appendUnique(dst, endLead[c]);
          }
          return;
        }
      }
    }
    appendJoined(dst, dst.get(dst.size() - 1), endLead[endLead.length - 1], fortyFiveOnly);
    for (int c = endLead.length - 2; c >= 0; c--) {
      appendUnique(dst, endLead[c]);
    }
  }

  private static IntPoint computeForwardMiter(
      Point seg1A, Point seg1B, Point seg2A, Point seg2B, double maxSnapDist) {
    FloatPoint a1 = seg1A.toFloat();
    FloatPoint a2 = seg1B.toFloat();
    FloatPoint b1 = seg2A.toFloat();
    FloatPoint b2 = seg2B.toFloat();
    double dax = a2.x - a1.x;
    double day = a2.y - a1.y;
    double dbx = b2.x - b1.x;
    double dby = b2.y - b1.y;
    double det = dax * dby - day * dbx;
    if (Math.abs(det) < 1e-6) {
      return null;
    }
    double t = ((b1.x - a1.x) * dby - (b1.y - a1.y) * dbx) / det;
    double u = ((b1.x - a1.x) * day - (b1.y - a1.y) * dax) / det;
    if (t <= 0.0 || u >= 1.0) {
      return null;
    }
    FloatPoint hit = new FloatPoint(a1.x + t * dax, a1.y + t * day);
    if (hit.distance(a2) > maxSnapDist && hit.distance(b1) > maxSnapDist) {
      return null;
    }
    return new IntPoint((int) Math.round(hit.x), (int) Math.round(hit.y));
  }

  private static void appendJoined(List<Point> dst, Point from, Point to, boolean fortyFiveOnly) {
    if (from.equals(to)) {
      return;
    }
    if (!fortyFiveOnly) {
      appendUnique(dst, to);
      return;
    }
    Direction direct = Direction.getInstance(from, to);
    if (direct != null && direct.isMultipleOf45Degree()) {
      appendUnique(dst, to);
      return;
    }
    IntPoint fp = (IntPoint) from;
    IntPoint tp = (IntPoint) to;
    int dx = tp.x - fp.x;
    int dy = tp.y - fp.y;
    int diag = Math.min(Math.abs(dx), Math.abs(dy));
    IntPoint elbow =
        new IntPoint(fp.x + Integer.signum(dx) * diag, fp.y + Integer.signum(dy) * diag);
    appendUnique(dst, elbow);
    appendUnique(dst, to);
  }

  private static void appendUnique(List<Point> dst, Point pt) {
    if (dst.isEmpty() || !dst.get(dst.size() - 1).equals(pt)) {
      dst.add(pt);
    }
  }

  private static Polyline buildTinyStub(IntPoint anchor, int[] dirVec, int stubLen) {
    IntPoint end = new IntPoint(anchor.x + dirVec[0] * stubLen, anchor.y + dirVec[1] * stubLen);
    return new Polyline(new Point[] {anchor, end});
  }

  private static BreakoutCandidate findBreakout(
      RoutingBoard board,
      Item posItem,
      Item negItem,
      int posNetNo,
      int negNetNo,
      int layer,
      int clPos,
      int clNeg,
      int hwPos,
      int hwNeg,
      double railOffset,
      int intraClearance,
      int virtualHalfWidth,
      FloatPoint targetPoint,
      boolean fortyFiveOnly) {
    FloatPoint posCenter = itemCenter(posItem, layer);
    FloatPoint negCenter = itemCenter(negItem, layer);
    if (posCenter == null || negCenter == null) {
      return null;
    }

    double midX = 0.5 * (posCenter.x + negCenter.x);
    double midY = 0.5 * (posCenter.y + negCenter.y);
    double toTargetX = targetPoint.x - midX;
    double toTargetY = targetPoint.y - midY;

    List<int[]> sortedDirs = new ArrayList<>();
    Collections.addAll(sortedDirs, OCT_DIRS);
    sortedDirs.sort(
        Comparator.comparingDouble(
                (int[] dir) -> {
                  double len = Math.hypot(dir[0], dir[1]);
                  return (dir[0] * toTargetX + dir[1] * toTargetY) / len;
                })
            .reversed());

    double padSpan =
        0.5
            * Math.max(
                Math.max(posItem.boundingBox().width(), posItem.boundingBox().height()),
                Math.max(negItem.boundingBox().width(), negItem.boundingBox().height()));
    double minDist = Math.max(2.0 * railOffset, padSpan + virtualHalfWidth + intraClearance);
    double[] distSteps = {minDist * 1.2, minDist, minDist * 1.8, minDist * 2.8, minDist * 4.0};
    int stubLen = Math.max(50, hwPos);

    int[] posArr = new int[] {posNetNo};
    int[] negArr = new int[] {negNetNo};

    for (int[] dir : sortedDirs) {
      double dirLen = Math.hypot(dir[0], dir[1]);
      double ux = dir[0] / dirLen;
      double uy = dir[1] / dirLen;
      double nx = -uy;
      double ny = ux;

      double posSideDot = (posCenter.x - midX) * nx + (posCenter.y - midY) * ny;
      double sign = (posSideDot >= 0.0) ? 1.0 : -1.0;

      for (double dist : distSteps) {
        IntPoint anchorMid =
            new IntPoint((int) Math.round(midX + dist * ux), (int) Math.round(midY + dist * uy));
        Polyline anchorCheckStub = buildTinyStub(anchorMid, dir, stubLen);
        if (!board.checkPolylineTrace(anchorCheckStub, layer, virtualHalfWidth, posArr, clPos)
            || !board.checkPolylineTrace(anchorCheckStub, layer, virtualHalfWidth, negArr, clNeg)) {
          continue;
        }
        double stepScale = (dir[0] != 0 && dir[1] != 0) ? SQRT2 : 1.0;
        int offStep =
            fortyFiveOnly
                ? Math.max(1, (int) Math.ceil((railOffset + 2.0) / stepScale))
                : (int) Math.ceil(railOffset + 2.0);
        int perpX = (int) Math.round(nx * stepScale);
        int perpY = (int) Math.round(ny * stepScale);
        IntPoint posLaunch =
            new IntPoint(
                anchorMid.x + (int) sign * offStep * perpX,
                anchorMid.y + (int) sign * offStep * perpY);
        IntPoint negLaunch =
            new IntPoint(
                anchorMid.x - (int) sign * offStep * perpX,
                anchorMid.y - (int) sign * offStep * perpY);

        Point[] posLead = buildLead(posCenter, posLaunch, fortyFiveOnly);
        Point[] negLead = buildLead(negCenter, negLaunch, fortyFiveOnly);
        if (posLead == null || negLead == null) {
          continue;
        }

        Polyline posPoly = new Polyline(posLead);
        Polyline negPoly = new Polyline(negLead);
        if (!board.checkPolylineTrace(posPoly, layer, hwPos, posArr, clPos)
            || !board.checkPolylineTrace(negPoly, layer, hwNeg, negArr, clNeg)
            || !leadsClearEachOther(board, posPoly, hwPos, clPos, negPoly, hwNeg, clNeg, layer)) {
          continue;
        }

        return new BreakoutCandidate(
            layer,
            anchorMid,
            dir,
            posLaunch,
            negLaunch,
            posLead,
            negLead,
            posPoly.lengthApprox(),
            negPoly.lengthApprox());
      }
    }
    return null;
  }

  private static boolean leadsClearEachOther(
      RoutingBoard board,
      Polyline posPoly,
      int hwPos,
      int clPos,
      Polyline negPoly,
      int hwNeg,
      int clNeg,
      int layer) {
    int requiredGap = board.clearanceValue(clPos, clNeg, layer);
    PolylineTrace tmpPos =
        new PolylineTrace(
            posPoly, layer, hwPos, new int[] {1}, clPos, 0, 0, FixedState.UNFIXED, board);
    PolylineTrace tmpNeg =
        new PolylineTrace(
            negPoly, layer, hwNeg, new int[] {2}, clNeg, 0, 0, FixedState.UNFIXED, board);
    for (int i = 0; i < tmpPos.tileShapeCount(); i++) {
      var inflatedPos = tmpPos.getTileShape(i).offset(requiredGap);
      for (int j = 0; j < tmpNeg.tileShapeCount(); j++) {
        if (inflatedPos.intersects(tmpNeg.getTileShape(j))) {
          return false;
        }
      }
    }
    return true;
  }

  private static Point[] buildLead(FloatPoint startFloat, IntPoint endPt, boolean fortyFiveOnly) {
    IntPoint startPt = new IntPoint((int) Math.round(startFloat.x), (int) Math.round(startFloat.y));
    if (startPt.equals(endPt)) {
      return null;
    }
    if (!fortyFiveOnly) {
      return new Point[] {startPt, endPt};
    }
    Direction dir = Direction.getInstance(startPt, endPt);
    if (dir != null && dir.isMultipleOf45Degree()) {
      return new Point[] {startPt, endPt};
    }
    int dx = endPt.x - startPt.x;
    int dy = endPt.y - startPt.y;
    int diag = Math.min(Math.abs(dx), Math.abs(dy));
    IntPoint elbow =
        new IntPoint(startPt.x + Integer.signum(dx) * diag, startPt.y + Integer.signum(dy) * diag);
    return new Point[] {startPt, elbow, endPt};
  }

  private static FloatPoint itemCenter(Item item, int layer) {
    if (item instanceof DrillItem drill) {
      return drill.getCenter().toFloat();
    }
    if (item instanceof Trace trace && trace.getLayer() == layer) {
      return trace.firstCorner().toFloat();
    }
    return item.boundingBox().centreOfGravity();
  }

  private static List<Integer> collectSharedLayers(Item a, Item b, BatchAutorouter router) {
    List<Integer> layers = new ArrayList<>();
    int count = router.board.getLayerCount();
    for (int l = 0; l < count; l++) {
      if (router.settings.getLayerActive(l)
          && router.board.layerStructure.layers[l].isSignal
          && a.isOnLayer(l)
          && b.isOnLayer(l)) {
        layers.add(l);
      }
    }
    return layers;
  }

  private static List<EndpointMatch> findEndpointMatches(
      RoutingBoard board, int posNetNo, int negNetNo, DifferentialPair pair, int maxCandidates) {
    List<Item> posItems = collectTerminals(board, posNetNo);
    List<Item> negItems = collectTerminals(board, negNetNo);
    if (posItems.size() < 2 || negItems.size() < 2) {
      return List.of();
    }

    double oneMm =
        board.communication != null ? board.communication.getResolution(Unit.MM) : 10000.0;
    double centerPitchEstimate =
        2.0 * board.rules.getTraceHalfWidth(posNetNo, 0) + pair.coupledSpacing();
    double maxAnchorSpread = Math.max(5.0 * oneMm, 12.0 * centerPitchEstimate);

    Comparator<ScoredEndpointMatch> matchComparator =
        Comparator.comparing(ScoredEndpointMatch::interComponent)
            .reversed()
            .thenComparingDouble(ScoredEndpointMatch::score)
            .thenComparingInt(c -> c.match().startPos().getId())
            .thenComparingInt(c -> c.match().startNeg().getId())
            .thenComparingInt(c -> c.match().endPos().getId())
            .thenComparingInt(c -> c.match().endNeg().getId());
    List<ScoredEndpointMatch> topCandidates = new ArrayList<>(Math.max(1, maxCandidates));

    for (int i = 0; i < posItems.size(); i++) {
      Item posA = posItems.get(i);
      Set<Item> posConnA = posA.getConnectedSet(posNetNo);
      for (int j = i + 1; j < posItems.size(); j++) {
        Item posB = posItems.get(j);
        if (posConnA.contains(posB)) {
          continue;
        }
        for (int k = 0; k < negItems.size(); k++) {
          Item negA = negItems.get(k);
          double spreadA =
              posA.boundingBox().centreOfGravity().distance(negA.boundingBox().centreOfGravity());
          if (spreadA > maxAnchorSpread) {
            continue;
          }
          Set<Item> negConnA = negA.getConnectedSet(negNetNo);
          for (int m = 0; m < negItems.size(); m++) {
            if (m == k) {
              continue;
            }
            Item negB = negItems.get(m);
            if (negConnA.contains(negB)) {
              continue;
            }
            double spreadB =
                posB.boundingBox().centreOfGravity().distance(negB.boundingBox().centreOfGravity());
            if (spreadB > maxAnchorSpread) {
              continue;
            }
            double score = spreadA + spreadB;
            boolean interComponent =
                isDistinctComponent(posA, posB) && isDistinctComponent(negA, negB);
            ScoredEndpointMatch candidate =
                new ScoredEndpointMatch(
                    new EndpointMatch(posA, negA, posB, negB), interComponent, score);
            if (topCandidates.size() < maxCandidates) {
              topCandidates.add(candidate);
              topCandidates.sort(matchComparator);
            } else if (matchComparator.compare(candidate, topCandidates.get(maxCandidates - 1))
                < 0) {
              topCandidates.set(maxCandidates - 1, candidate);
              topCandidates.sort(matchComparator);
            }
          }
        }
      }
    }
    List<EndpointMatch> result = new ArrayList<>(topCandidates.size());
    for (ScoredEndpointMatch entry : topCandidates) {
      result.add(entry.match());
    }
    return result;
  }

  private static List<Item> collectTerminals(RoutingBoard board, int netNo) {
    List<Item> result = new ArrayList<>();
    for (Item item : board.getConnectableItems(netNo)) {
      if (item instanceof Pin) {
        result.add(item);
      }
    }
    result.sort(Comparator.comparingInt(Item::getId));
    return result;
  }

  private static FloatPoint midpoint(FloatPoint fa, FloatPoint fb) {
    return new FloatPoint(0.5 * (fa.x + fb.x), 0.5 * (fa.y + fb.y));
  }

  private static PairGeometry computePairGeometry(
      RoutingBoard board,
      Net posNet,
      Net negNet,
      DifferentialPair pair,
      int startLayer,
      int targetLayer) {
    int layerCount = board.getLayerCount();
    int[] hwPos = new int[layerCount];
    int[] hwNeg = new int[layerCount];
    int[] intraClr = new int[layerCount];
    int[] virtualHw = new int[layerCount];

    int clPos = posNet.getNetClass() != null ? posNet.getNetClass().getTraceClearanceClass() : 1;
    int clNeg = negNet.getNetClass() != null ? negNet.getNetClass().getTraceClearanceClass() : 1;
    ViaRule viaRule = posNet.getNetClass() != null ? posNet.getNetClass().getViaRule() : null;
    if (viaRule == null) {
      viaRule = board.rules.getDefaultViaRule();
    }

    for (int l = 0; l < layerCount; l++) {
      hwPos[l] = Math.max(1, board.rules.getTraceHalfWidth(posNet.netNumber, l));
      hwNeg[l] = Math.max(1, board.rules.getTraceHalfWidth(negNet.netNumber, l));
      int matrixClr = board.clearanceValue(clPos, clNeg, l);
      // +4 board units absorbs integer/45-degree rounding so parallel rails never touch <=
      // clearance.
      intraClr[l] = Math.max(matrixClr, (int) Math.ceil(pair.coupledSpacing())) + 4;
      double pitch = hwPos[l] + intraClr[l] + hwNeg[l];
      double offset = 0.5 * pitch;
      virtualHw[l] = (int) Math.ceil(offset + Math.max(hwPos[l], hwNeg[l])) + 1;
    }
    if (hwPos[startLayer] <= 0 || hwNeg[targetLayer] <= 0) {
      return null;
    }
    return new PairGeometry(clPos, clNeg, viaRule, hwPos, hwNeg, intraClr, virtualHw);
  }

  private record EndpointMatch(Item startPos, Item startNeg, Item endPos, Item endNeg) {}

  /**
   * Returns true if at least two pins on distinct components of {@code netNo} are not yet
   * electrically connected (meaning an inter-component leg still remains unrouted).
   */
  private static boolean hasUnconnectedComponentPair(RoutingBoard board, int netNo) {
    List<Item> pins = collectTerminals(board, netNo);
    if (pins.size() < 2) {
      return false;
    }
    Map<Integer, Integer> parent = new LinkedHashMap<>();
    for (Item pin : pins) {
      int compId = pin.getComponentId();
      if (compId > 0) {
        parent.putIfAbsent(compId, compId);
      }
    }
    if (parent.size() < 2) {
      return false;
    }
    // Union-Find over distinct component IDs connected through pin connected sets.
    Map<Integer, Set<Item>> pinConnCache = new LinkedHashMap<>();
    for (int i = 0; i < pins.size(); i++) {
      Item a = pins.get(i);
      int compA = a.getComponentId();
      if (compA <= 0) {
        continue;
      }
      Set<Item> connA = pinConnCache.computeIfAbsent(a.getId(), id -> a.getConnectedSet(netNo));
      for (int j = i + 1; j < pins.size(); j++) {
        Item b = pins.get(j);
        int compB = b.getComponentId();
        if (compB <= 0 || compA == compB) {
          continue;
        }
        if (connA.contains(b)) {
          int rootA = findComponentRoot(parent, compA);
          int rootB = findComponentRoot(parent, compB);
          if (rootA != rootB) {
            parent.put(rootB, rootA);
          }
        }
      }
    }
    Integer firstRoot = null;
    for (int compId : parent.keySet()) {
      int root = findComponentRoot(parent, compId);
      if (firstRoot == null) {
        firstRoot = root;
      } else if (firstRoot != root) {
        return true;
      }
    }
    return false;
  }

  private static int findComponentRoot(Map<Integer, Integer> parent, int compId) {
    int root = compId;
    while (parent.get(root) != root) {
      root = parent.get(root);
    }
    int cur = compId;
    while (parent.get(cur) != root) {
      int next = parent.get(cur);
      parent.put(cur, root);
      cur = next;
    }
    return root;
  }

  private static boolean isDistinctComponent(Item a, Item b) {
    int compA = a.getComponentId();
    int compB = b.getComponentId();
    return compA > 0 && compB > 0 && compA != compB;
  }

  private record ScoredEndpointMatch(EndpointMatch match, boolean interComponent, double score) {}

  private record BreakoutCandidate(
      int layer,
      IntPoint anchorMid,
      int[] dirVec,
      IntPoint posLaunch,
      IntPoint negLaunch,
      Point[] posLead,
      Point[] negLead,
      double posLen,
      double negLen) {}

  private record PairGeometry(
      int clPos,
      int clNeg,
      ViaRule viaRule,
      int[] halfWidthPos,
      int[] halfWidthNeg,
      int[] intraClearanceByLayer,
      int[] virtualHalfWidth) {

    double railOffset(int layer) {
      return 0.5 * (halfWidthPos[layer] + intraClearanceByLayer[layer] + halfWidthNeg[layer]);
    }

    int intraClearance(int layer) {
      return intraClearanceByLayer[layer];
    }
  }
}
