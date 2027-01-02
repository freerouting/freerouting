package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.AutorouteAttemptResult;
import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.autoroute.maze.AutorouteEngine;
import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.datastructures.SearchLimit;
import app.freerouting.datastructures.WorkLimit;
import app.freerouting.drc.ClearanceBaseline;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.settings.FeatureFlagsSettings;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/** Executes one autoroute connection, including necked retry and strict-DRC recovery. */
final class AutorouteConnectionRouter {

  /**
   * The steps the search for one connection may take in ripup pass 1. The limit doubles with each
   * further pass. A step is one check of the limit by the maze search (see {@link
   * AutorouteEngine#isStopRequested()}). Counting steps instead of milliseconds stops a search at
   * the same point on every machine and under any load. The routing test fixtures need at most
   * about 250,000 steps for one connection.
   */
  static final long FIRST_PASS_MAX_SEARCH_STEPS = 10_000_000L;

  private static final long COUPLED_NEIGHBOR_MAX_SEARCH_STEPS = 25_000L;

  private final BatchAutorouter router;

  AutorouteConnectionRouter(BatchAutorouter router) {
    this.router = router;
  }

  /**
   * Set by {@link #route(Item, int, SortedSet, Map, int, boolean)} when it aimed at the plane only.
   */
  private boolean aimedAtPlaneOnly;

  /**
   * plane_as_priority: pads of the net already in the plane and at most plane_share_gap_um from
   * {@code item}, edge to edge, are accepted as destinations next to the plane. No via fits between
   * two such pads; sharing one is the usual practice for adjacent pins of a package.
   */
  private void addSharablePads(Item item, int netNo, Set<Item> destinations) {
    if (!(item instanceof Pin pin)
        || pin.firstLayer() != pin.lastLayer()
        || router.settings.autorouter == null
        || !Boolean.TRUE.equals(router.settings.autorouter.planeAsPriority)) {
      return;
    }
    Double gapUm = router.settings.autorouter.planeShareGapUm;
    double shareGapUm = gapUm != null ? gapUm : 500.0;
    if (shareGapUm <= 0) {
      return;
    }
    int resolution = Math.max(1, router.board.communication.resolution);
    double maxGap = Unit.scale(shareGapUm * resolution, Unit.UM, router.board.communication.unit);
    IntBox box = pin.boundingBox();
    Set<Item> inPlane = new java.util.TreeSet<>();
    for (Item plane : List.copyOf(destinations)) {
      inPlane.addAll(plane.getConnectedSet(netNo));
    }
    for (Item other : inPlane) {
      if (other instanceof Pin otherPin
          && otherPin != pin
          && otherPin.isOnLayer(pin.firstLayer())
          && boxGap(box, otherPin.boundingBox()) <= maxGap) {
        destinations.add(otherPin);
      }
    }
  }

  /**
   * Returns the items of {@code items} that are not fractured conduction areas, or {@code items}
   * itself when nothing else is left.
   */
  static Set<Item> withoutFracturedAreas(Set<Item> items) {
    Set<Item> filtered = new TreeSet<>();
    for (Item it : items) {
      if (!(it instanceof ConductionArea ca && ca.isFractured())) {
        filtered.add(it);
      }
    }
    return filtered.isEmpty() ? items : filtered;
  }

  private Set<Item> planeEscapeObstacles(
      Item item, int netNo, Set<Item> connectedSet, Set<Item> destinations) {
    if (!(item instanceof Pin pin)
        || router.settings.autorouter == null
        || !Boolean.TRUE.equals(router.settings.autorouter.planeAsPriority)) {
      return Set.of();
    }
    return router.board.planeEscapeObstacles(pin, netNo, connectedSet, destinations);
  }

  private static double boxGap(IntBox a, IntBox b) {
    double dx = Math.max(0, Math.max(b.ll.x - a.ur.x, a.ll.x - b.ur.x));
    double dy = Math.max(0, Math.max(b.ll.y - a.ur.y, a.ll.y - b.ur.y));
    return Math.hypot(dx, dy);
  }

  /**
   * Returns the steps the search for one connection may take in the given ripup pass: {@link
   * #FIRST_PASS_MAX_SEARCH_STEPS} in pass 1, doubled with each further pass, at most {@link
   * Long#MAX_VALUE}.
   */
  static long maxSearchSteps(int ripupPassNo) {
    int doublings = Math.max(0, ripupPassNo - 1);
    // A shift by fewer places than the leading zeros of the value keeps its sign bit clear.
    if (doublings >= Long.numberOfLeadingZeros(FIRST_PASS_MAX_SEARCH_STEPS)) {
      return Long.MAX_VALUE;
    }
    return FIRST_PASS_MAX_SEARCH_STEPS << doublings;
  }

  /**
   * Routes one connection of {@code item}. A pad of a plane net is first routed to its planes on
   * power layers only, so that it drops into the plane through a via of its own instead of reaching
   * a neighbouring pad of the same net on the outer layers (a short trace costs less than a via,
   * and every unconnected pad of the net used to be a valid destination). Only when no route to the
   * plane is found is the rest of the net accepted as destination, so a pad with no room for a via
   * still gets connected.
   */
  AutorouteAttemptResult route(
      Item item,
      int routeNetNo,
      SortedSet<Item> rippedItemList,
      Map<Item, Integer> ripupCosts,
      int ripupPassNo) {
    AutorouteAttemptResult result =
        route(item, routeNetNo, rippedItemList, ripupCosts, ripupPassNo, true);
    if (aimedAtPlaneOnly
        && (result.state == AutorouteAttemptState.FAILED
            || result.state == AutorouteAttemptState.INSERT_ERROR)) {
      result = route(item, routeNetNo, rippedItemList, ripupCosts, ripupPassNo, false);
    }
    return result;
  }

  private AutorouteAttemptResult route(
      Item item,
      int routeNetNo,
      SortedSet<Item> rippedItemList,
      Map<Item, Integer> ripupCosts,
      int ripupPassNo,
      boolean planeOnly) {
    aimedAtPlaneOnly = false;
    try {
      Net routeNet = router.board.rules.nets.get(routeNetNo);
      boolean containsPlane = routeNet != null && routeNet.containsPlane();
      boolean routedFirst = routeNet != null && routeNet.isRoutedFirst();
      int signalViaCosts =
          routedFirst ? router.settings.getPriorityViaCosts() : router.settings.getViaCosts();
      int currentViaCosts =
          containsPlane
              ? Math.min(router.settings.getPlaneViaCosts(), signalViaCosts)
              : signalViaCosts;

      AutorouteControl autorouteControl =
          new AutorouteControl(
              router.board,
              routeNetNo,
              router.settings,
              currentViaCosts,
              traceCostsWithPartnerLayerBias(routeNetNo));
      autorouteControl.ripupAllowed = true;
      autorouteControl.ripupCosts = router.getStartRipupCosts() * ripupPassNo;
      autorouteControl.netsNotToRip =
          routedFirst
              ? router.ripupMemory.netsNotToRip(routeNetNo)
              : router.netsNotToRipFor(routeNetNo);
      boolean protectedCoupledNeighbors = false;
      Set<Integer> newlyProtectedCoupledNets = Collections.emptySet();
      if (router.isOptimizerAutorouter
          && router.settings != null
          && FeatureFlagsSettings.isDiffPairRoutingEnabled()
          && router.settings.isCoupledDiffPairRoutingEnabled()
          && router.board != null
          && router.board.rules != null
          && router.board.rules.differentialPairs != null
          && !router.board.rules.differentialPairs.isEmpty()) {
        Set<Integer> baseProtected =
            autorouteControl.netsNotToRip != null
                ? autorouteControl.netsNotToRip
                : Collections.emptySet();
        Set<Integer> protectedNets = new TreeSet<>(baseProtected);
        Set<Integer> addedCoupled = new TreeSet<>();
        for (DifferentialPair pair : router.board.rules.differentialPairs.all()) {
          if (pair == null
              || !pair.hasCoupledSpacing()
              || !isPairCoupledOnSameSignalLayer(router.board, pair)) {
            continue;
          }
          if (pair.positiveNet() != null
              && pair.positiveNet().netNumber != routeNetNo
              && !router.coupledFallbackNets.contains(pair.positiveNet().netNumber)
              && protectedNets.add(pair.positiveNet().netNumber)) {
            addedCoupled.add(pair.positiveNet().netNumber);
          }
          if (pair.negativeNet() != null
              && pair.negativeNet().netNumber != routeNetNo
              && !router.coupledFallbackNets.contains(pair.negativeNet().netNumber)
              && protectedNets.add(pair.negativeNet().netNumber)) {
            addedCoupled.add(pair.negativeNet().netNumber);
          }
        }
        autorouteControl.netsNotToRip = protectedNets;
        newlyProtectedCoupledNets = addedCoupled;
      }
      boolean[] savedLayerActive = autorouteControl.layerActive.clone();
      boolean hardLayerRestricted =
          !router.isOptimizerAutorouter
              && applyHardPartnerLayerRestriction(autorouteControl, routeNetNo);
      autorouteControl.removeUnconnectedVias = router.isRemoveUnconnectedVias();

      Set<Item> unconnectedSet = item.getUnconnectedSet(routeNetNo);
      if (unconnectedSet.isEmpty()) {
        return new AutorouteAttemptResult(AutorouteAttemptState.NO_UNCONNECTED_NETS);
      }

      Set<Item> connectedSet = item.getConnectedSet(routeNetNo);
      Set<Item> routeStartSet;
      Set<Item> routeDestSet;
      Set<Item> planeEscapeObstacles = Set.of();
      if (containsPlane) {
        if (ConductionArea.coversAllPlanesOfNet(connectedSet, unconnectedSet, routeNetNo)) {
          return new AutorouteAttemptResult(AutorouteAttemptState.CONNECTED_TO_PLANE);
        }
        routeStartSet = connectedSet;
        routeDestSet = unconnectedSet;
        if (planeOnly) {
          Set<Item> planes = router.board.powerLayerPlanes(unconnectedSet);
          planes.removeIf(p -> p instanceof ConductionArea ca && ca.isFractured());
          if (!planes.isEmpty()) {
            addSharablePads(item, routeNetNo, planes);
            routeDestSet = planes;
            aimedAtPlaneOnly = true;
            planeEscapeObstacles = planeEscapeObstacles(item, routeNetNo, connectedSet, planes);
          }
        }
      } else {
        routeStartSet = unconnectedSet;
        routeDestSet = connectedSet;
      }
      // A fractured area belongs to the connected set through one island only, but its shape still
      // spans the others. As a start or destination it would let the search end on an island the
      // net does not reach, without a connection being made. This holds for any net that owns a
      // conduction area, not only for nets routed as planes.
      routeStartSet = withoutFracturedAreas(routeStartSet);
      routeDestSet = withoutFracturedAreas(routeDestSet);
      router.setAirLine(AutorouteAirlineCalculator.calculateAirline(routeStartSet, routeDestSet));

      if (!newlyProtectedCoupledNets.isEmpty()) {
        IntBox routeRegion = unionItemBounds(routeStartSet, routeDestSet);
        if (routeRegion != null) {
          for (int protectedNetNo : newlyProtectedCoupledNets) {
            for (Item protectedItem : router.board.getConnectableItems(protectedNetNo)) {
              if (protectedItem instanceof Trace trace
                  && trace.isOnTheBoard()
                  && routeRegion.intersects(trace.boundingBox())) {
                protectedCoupledNeighbors = true;
                break;
              }
            }
            if (protectedCoupledNeighbors) {
              break;
            }
          }
        }
      }
      long effectiveSearchSteps = Math.min(router.probeSearchSteps, maxSearchSteps(ripupPassNo));
      if (protectedCoupledNeighbors) {
        effectiveSearchSteps = Math.min(effectiveSearchSteps, COUPLED_NEIGHBOR_MAX_SEARCH_STEPS);
      }
      SearchLimit searchLimit = new WorkLimit(effectiveSearchSteps);

      boolean strictDrc = router.settings.isStrictDrc();
      // The obstacles of a plane escape are set around the class-width search below only. A necked
      // search builds its own engine without them and would reach the plane through the copper
      // they block, so a plane escape is never necked: when it fails, the search to the whole net
      // follows and may neck.
      boolean escaping = !planeEscapeObstacles.isEmpty();

      // start_necked: a net that needed the neck before routes at the neck width, ripping like any
      // search, and
      // that result stands. The class-width search it skips would use up the space before the
      // necked retry
      // and, when it routes, displace the neighbours the neck fits beside.
      if (router.startNecked
          && !escaping
          && router.settings.getNeckWidthUm() > 0
          && router.neckedRouteNets.contains(routeNetNo)) {
        int beforeStart = router.board.communication.idGenerator.maxGeneratedId();
        byte[] startSnapshot = strictDrc ? router.board.serialize(false) : null;
        AutorouteAttemptResult started =
            retryConnectionNecked(
                routeNetNo,
                autorouteControl,
                currentViaCosts,
                routeStartSet,
                routeDestSet,
                rippedItemList,
                ripupCosts,
                ripupPassNo,
                searchLimit,
                /* planned= */ true,
                /* quiet= */ true);
        if (started != null) {
          if (started.state != AutorouteAttemptState.ROUTED) {
            router.startNeckedFailed++;
            return started;
          }
          AutorouteAttemptResult rejection =
              applyStrictDrcAfterRoute(routeNetNo, beforeStart, startSnapshot, ripupPassNo);
          if (rejection != null) {
            return rejection;
          }
          router.startNeckedRouted++;
          return started;
        }
      }

      AutorouteEngine autorouteEngine =
          router.board.initAutoroute(
              routeNetNo, autorouteControl.traceClearanceClassIndex, router.thread, searchLimit);
      int maxItemIdBeforeRoute = router.board.communication.idGenerator.maxGeneratedId();
      // Strict DRC needs this snapshot to undo a rejected route together with the ripups it made,
      // so it is applied only when enabled explicitly: snapshotting every connection of every late
      // pass would serialize the whole board per connection.
      byte[] strictDrcBoardSnapshot = strictDrc ? router.board.serialize(false) : null;

      long mazeSearchStart = BatchAutorouter.isBenchmarkProfileEnabled() ? System.nanoTime() : 0;
      AutorouteAttemptResult searchResult;
      planeEscapeObstacles.forEach(obstacle -> obstacle.setPlaneEscapeObstacle(true));
      try {
        searchResult =
            autorouteEngine.autorouteConnection(
                routeStartSet, routeDestSet, autorouteControl, rippedItemList, ripupCosts);
      } finally {
        planeEscapeObstacles.forEach(obstacle -> obstacle.setPlaneEscapeObstacle(false));
        if (escaping) {
          router.board.finishAutoroute();
        }
      }
      if (hardLayerRestricted
          && !escaping
          && (searchResult.state == AutorouteAttemptState.FAILED
              || searchResult.state == AutorouteAttemptState.INSERT_ERROR)) {
        // Restore unrestricted signal layers and retry once so we never leave an avoidable
        // unrouted connection when the partner's layer is completely blocked.
        System.arraycopy(
            savedLayerActive, 0, autorouteControl.layerActive, 0, savedLayerActive.length);
        FRLogger.warn(
            "AutorouteConnectionRouter: net "
                + routeNetNo
                + " could not route strictly on its coupled partner's signal layer(s); retrying"
                + " without hard layer restriction.");
        SearchLimit retryLimit =
            new WorkLimit(Math.min(router.probeSearchSteps, maxSearchSteps(ripupPassNo)));
        AutorouteEngine retryEngine =
            router.board.initAutoroute(
                routeNetNo, autorouteControl.traceClearanceClassIndex, router.thread, retryLimit);
        searchResult =
            retryEngine.autorouteConnection(
                routeStartSet, routeDestSet, autorouteControl, rippedItemList, ripupCosts);
      }
      final AutorouteAttemptResult autorouteResult = searchResult;
      if (BatchAutorouter.isBenchmarkProfileEnabled()) {
        router.addProfileMazeSearchNanos(System.nanoTime() - mazeSearchStart);
      }

      if (autorouteResult.state == AutorouteAttemptState.ROUTED) {
        int maxItemIdBeforeOpt = router.board.communication.idGenerator.maxGeneratedId();
        FRLogger.trace(
            "compare_trace_opt_changed_area_before net="
                + routeNetNo
                + ", maxItemId="
                + maxItemIdBeforeOpt);
        long pullTightStart = BatchAutorouter.isBenchmarkProfileEnabled() ? System.nanoTime() : 0;
        router.board.optChangedArea(
            new int[0],
            null,
            router.getTracePullTightAccuracy(),
            autorouteControl.traceCosts,
            router.thread);
        if (BatchAutorouter.isBenchmarkProfileEnabled()) {
          router.addProfileOptChangedAreaNanos(System.nanoTime() - pullTightStart);
        }
        int maxItemIdAfterOpt = router.board.communication.idGenerator.maxGeneratedId();
        FRLogger.trace(
            "compare_trace_opt_changed_area_after net="
                + routeNetNo
                + ", maxItemId="
                + maxItemIdAfterOpt
                + ", delta="
                + (maxItemIdAfterOpt - maxItemIdBeforeOpt));
      }

      if ((autorouteResult.state == AutorouteAttemptState.FAILED
              || autorouteResult.state == AutorouteAttemptState.INSERT_ERROR)
          && !escaping
          && router.settings.getNeckWidthUm() > 0
          && neckAllowed(routeNetNo)) {
        AutorouteAttemptResult neckedResult =
            retryConnectionNecked(
                routeNetNo,
                autorouteControl,
                currentViaCosts,
                routeStartSet,
                routeDestSet,
                rippedItemList,
                ripupCosts,
                ripupPassNo,
                searchLimit,
                /* planned= */ false,
                /* quiet= */ false);
        if (neckedResult != null) {
          AutorouteAttemptResult strictResult =
              applyStrictDrcAfterRoute(
                  routeNetNo, maxItemIdBeforeRoute, strictDrcBoardSnapshot, ripupPassNo);
          if (strictResult != null) {
            return strictResult;
          }
          return neckedResult;
        }
      }

      if (autorouteResult.state == AutorouteAttemptState.ROUTED) {
        AutorouteAttemptResult strictResult =
            applyStrictDrcAfterRoute(
                routeNetNo, maxItemIdBeforeRoute, strictDrcBoardSnapshot, ripupPassNo);
        if (strictResult != null) {
          return strictResult;
        }
      }

      return autorouteResult;
    } catch (Exception e) {
      FRLogger.error("Error during routing passes", e);
      return new AutorouteAttemptResult(
          AutorouteAttemptState.FAILED,
          "Unexpected exception during routing: " + e.getMessage(),
          new FailureReason(
              FailureReason.FailureType.UNEXPECTED_EXCEPTION,
              "Unexpected exception aborted the routing attempt: " + e));
    }
  }

  /**
   * Whether a connection that failed at its class width may be retried at the neck width. The
   * necked retry routes the whole connection at the neck width, and start_necked then every later
   * connection of its net, so it is kept for connections that the class width cannot route: in the
   * pass loop, once the passes stop improving the board ({@link BatchAutorouter#neckingUnlocked}).
   * Before that, a failure is as often congestion, which the next pass resolves by ripping up at
   * higher costs, as a width that cannot pass (a fine-pitch pad, a pin next to the outline), which
   * keeps failing (discussion #508). The optimizer necks only the nets that carry necked traces
   * already: a connection that the passes routed at its class width keeps its route when the
   * optimizer finds none at that width.
   */
  private boolean neckAllowed(int routeNetNo) {
    if (router.isOptimizerAutorouter) {
      return router.neckedRouteNets.contains(routeNetNo);
    }
    return router.neckingUnlocked;
  }

  private AutorouteAttemptResult retryConnectionNecked(
      int routeNetNo,
      AutorouteControl originalControl,
      int viaCosts,
      Set<Item> routeStartSet,
      Set<Item> routeDestSet,
      SortedSet<Item> rippedItemList,
      Map<Item, Integer> ripupCosts,
      int ripupPassNo,
      SearchLimit searchLimit,
      boolean planned,
      boolean quiet) {
    int neckHalfWidth = AutorouteControl.neckHalfWidth(router.board, router.settings);
    boolean narrowerSomewhere = false;
    for (int i = 0; i < originalControl.layerCount; i++) {
      if (originalControl.areaRouting != null
          && !originalControl.areaRouting.genericNeckdownAllowed(i)) {
        continue;
      }
      if (originalControl.layerActive[i] && originalControl.traceHalfWidth[i] > neckHalfWidth) {
        narrowerSomewhere = true;
        break;
      }
    }
    if (!narrowerSomewhere) {
      return null;
    }

    AutorouteControl neckControl =
        new AutorouteControl(
            router.board,
            routeNetNo,
            router.settings,
            viaCosts,
            traceCostsWithPartnerLayerBias(routeNetNo));
    neckControl.ripupAllowed = true;
    neckControl.ripupCosts = router.getStartRipupCosts() * ripupPassNo;
    neckControl.netsNotToRip = originalControl.netsNotToRip;
    neckControl.removeUnconnectedVias = router.isRemoveUnconnectedVias();
    for (int i = 0; i < neckControl.layerCount; i++) {
      if (neckControl.areaRouting != null && !neckControl.areaRouting.genericNeckdownAllowed(i)) {
        continue;
      }
      int compensation = neckControl.compensatedTraceHalfWidth[i] - neckControl.traceHalfWidth[i];
      neckControl.traceHalfWidth[i] = Math.min(neckControl.traceHalfWidth[i], neckHalfWidth);
      neckControl.compensatedTraceHalfWidth[i] = neckControl.traceHalfWidth[i] + compensation;
      neckControl.updateTraceClearanceOffset(i, router.board);
    }

    AutorouteEngine neckEngine =
        router.board.initAutoroute(
            routeNetNo, neckControl.traceClearanceClassIndex, router.thread, searchLimit);
    long neckMazeSearchStart = BatchAutorouter.isBenchmarkProfileEnabled() ? System.nanoTime() : 0;
    AutorouteAttemptResult neckResult =
        neckEngine.autorouteConnection(
            routeStartSet, routeDestSet, neckControl, rippedItemList, ripupCosts);
    if (BatchAutorouter.isBenchmarkProfileEnabled()) {
      router.addProfileMazeSearchNanos(System.nanoTime() - neckMazeSearchStart);
    }
    if (neckResult.state != AutorouteAttemptState.ROUTED) {
      return planned ? neckResult : null;
    }

    router.neckedRouteNets.add(routeNetNo);

    long neckPullTightStart = BatchAutorouter.isBenchmarkProfileEnabled() ? System.nanoTime() : 0;
    router.board.optChangedArea(
        new int[0],
        null,
        router.getTracePullTightAccuracy(),
        neckControl.traceCosts,
        router.thread);
    if (BatchAutorouter.isBenchmarkProfileEnabled()) {
      router.addProfileOptChangedAreaNanos(System.nanoTime() - neckPullTightStart);
    }
    if (!quiet) {
      Net routeNet = router.board.rules.nets.get(routeNetNo);
      FRLogger.info(
          (planned ? "Retry plan routed net '" : "Necked retry routed net '")
              + (routeNet != null ? routeNet.name : "#" + routeNetNo)
              + "' at "
              + router.settings.getNeckWidthUm()
              + " um trace width.");
    }
    return neckResult;
  }

  /**
   * Rejects the route when its new items carry clearance violations and restores the board from the
   * snapshot taken before it. Without a snapshot the route is kept: removing only its new items
   * would leave the connections it ripped up unrouted.
   */
  private AutorouteAttemptResult applyStrictDrcAfterRoute(
      int routeNetNo, int maxItemIdBefore, byte[] boardSnapshotBeforeRoute, int ripupPassNo) {
    if (boardSnapshotBeforeRoute == null) {
      return null;
    }
    AutorouteAttemptResult rejection =
        BatchAutorouter.enforceStrictDrc(router.board, routeNetNo, maxItemIdBefore);
    if (rejection != null) {
      FRLogger.trace(
          "AutorouteConnectionRouter.apply_strict_drc",
          "strict_drc_rejection",
          "pass=" + ripupPassNo + ", net=" + routeNetNo + ", reason=" + rejection.details,
          "",
          null);
      ClearanceBaseline baseline = router.board.clearanceBaseline;
      router.board = (RoutingBoard) BasicBoard.deserialize(boardSnapshotBeforeRoute);
      router.board.clearanceBaseline = baseline;
    }
    return rejection;
  }

  private static IntBox unionItemBounds(Set<Item> first, Set<Item> second) {
    IntBox union = null;
    for (Item candidate : first) {
      if (candidate == null) {
        continue;
      }
      IntBox b = candidate.boundingBox();
      if (b != null && !b.isEmpty()) {
        union = union == null ? b : union.union(b);
      }
    }
    for (Item candidate : second) {
      if (candidate == null) {
        continue;
      }
      IntBox b = candidate.boundingBox();
      if (b != null && !b.isEmpty()) {
        union = union == null ? b : union.union(b);
      }
    }
    return union;
  }

  /**
   * Restricts {@code autorouteControl.layerActive} to signal layers already occupied by the coupled
   * partner net when single-ended fallback routing handles the second leg of a declared pair.
   * Returns {@code true} if at least one active signal layer was disabled.
   */
  private boolean applyHardPartnerLayerRestriction(
      AutorouteControl autorouteControl, int routeNetNo) {
    if (autorouteControl == null
        || router.settings == null
        || !FeatureFlagsSettings.isDiffPairRoutingEnabled()
        || !router.settings.isCoupledDiffPairRoutingEnabled()
        || router.board == null
        || router.board.rules == null
        || router.board.rules.nets == null
        || router.board.rules.differentialPairs == null
        || router.board.layerStructure == null
        || router.board.layerStructure.layers == null) {
      return false;
    }
    DifferentialPair pair = router.board.rules.differentialPairs.findForNet(routeNetNo);
    if (pair == null || !pair.hasCoupledSpacing()) {
      return false;
    }
    Net routeNet = router.board.rules.nets.get(routeNetNo);
    Net partnerNet = routeNet != null ? pair.getPartner(routeNet) : null;
    if (partnerNet == null) {
      return false;
    }
    Set<Integer> partnerLayers = collectTraceLayers(router.board, partnerNet.netNumber);
    if (partnerLayers.isEmpty()) {
      return false;
    }
    boolean restrictedAny = false;
    for (int layer = 0; layer < autorouteControl.layerActive.length; layer++) {
      if (layer < router.board.layerStructure.layers.length
          && router.board.layerStructure.layers[layer] != null
          && router.board.layerStructure.layers[layer].isSignal
          && autorouteControl.layerActive[layer]
          && !partnerLayers.contains(layer)) {
        autorouteControl.layerActive[layer] = false;
        restrictedAny = true;
      }
    }
    return restrictedAny;
  }

  /**
   * Returns trace costs biased toward signal layers already occupied by the coupled partner net so
   * single-ended fallback routing keeps both legs on the same reference plane.
   */
  private AutorouteControl.ExpansionCostFactor[] traceCostsWithPartnerLayerBias(int routeNetNo) {
    AutorouteControl.ExpansionCostFactor[] base = router.getTraceCosts();
    if (base == null
        || router.settings == null
        || !FeatureFlagsSettings.isDiffPairRoutingEnabled()
        || !router.settings.isCoupledDiffPairRoutingEnabled()
        || router.coupledFallbackNets.contains(routeNetNo)
        || router.board == null
        || router.board.rules == null
        || router.board.rules.nets == null
        || router.board.rules.differentialPairs == null
        || router.board.layerStructure == null
        || router.board.layerStructure.layers == null) {
      return base;
    }
    DifferentialPair pair = router.board.rules.differentialPairs.findForNet(routeNetNo);
    if (pair == null || !pair.hasCoupledSpacing()) {
      return base;
    }
    Net routeNet = router.board.rules.nets.get(routeNetNo);
    Net partnerNet = routeNet != null ? pair.getPartner(routeNet) : null;
    if (partnerNet == null) {
      return base;
    }
    boolean[] partnerLayers = new boolean[base.length];
    boolean hasPartnerTrace = false;
    for (Item partnerItem : router.board.getConnectableItems(partnerNet.netNumber)) {
      if (partnerItem instanceof Trace trace && trace.isOnTheBoard()) {
        int layer = trace.getLayer();
        if (layer >= 0 && layer < base.length) {
          partnerLayers[layer] = true;
          hasPartnerTrace = true;
        }
      }
    }
    if (!hasPartnerTrace) {
      return base;
    }
    AutorouteControl.ExpansionCostFactor[] biased = base.clone();
    for (int layer = 0; layer < biased.length; layer++) {
      if (layer < router.board.layerStructure.layers.length
          && router.board.layerStructure.layers[layer] != null
          && router.board.layerStructure.layers[layer].isSignal
          && !partnerLayers[layer]
          && biased[layer] != null) {
        biased[layer] =
            new AutorouteControl.ExpansionCostFactor(
                biased[layer].horizontal() * 24.0, biased[layer].vertical() * 24.0);
      }
    }
    return biased;
  }

  /**
   * Returns {@code true} only when both legs of a differential pair have traces on the board and
   * share the exact same set of signal layers, preventing single-ended or split fallbacks from
   * being permanently frozen in {@code netsNotToRip}.
   */
  static boolean isPairCoupledOnSameSignalLayer(RoutingBoard board, DifferentialPair pair) {
    if (board == null || pair == null) {
      return false;
    }
    Net posNet = pair.positiveNet();
    Net negNet = pair.negativeNet();
    if (posNet == null || negNet == null) {
      return false;
    }
    Set<Integer> posLayers = collectTraceLayers(board, posNet.netNumber);
    Set<Integer> negLayers = collectTraceLayers(board, negNet.netNumber);
    return !posLayers.isEmpty() && posLayers.equals(negLayers);
  }

  private static Set<Integer> collectTraceLayers(RoutingBoard board, int netNo) {
    Set<Integer> layers = new TreeSet<>();
    for (Item item : board.getConnectableItems(netNo)) {
      if (item instanceof Trace trace && trace.isOnTheBoard()) {
        layers.add(trace.getLayer());
      }
    }
    return layers;
  }
}
