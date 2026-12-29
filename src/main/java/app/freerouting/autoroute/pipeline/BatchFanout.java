package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.AutorouteAttemptResult;
import app.freerouting.autoroute.fanout.BgaEscapeCommitter;
import app.freerouting.autoroute.fanout.BgaEscapeDescriptor;
import app.freerouting.autoroute.fanout.BgaEscapeSolver;
import app.freerouting.autoroute.fanout.BgaFootprintDetector;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.ProgressThrottler;
import app.freerouting.core.StoppableThread;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.FeatureFlagsSettings;
import app.freerouting.settings.RouterSettings;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Consumer;

/** Handles the sequencing of the fanout inside the batch autorouter. */
public final class BatchFanout {

  private final StoppableThread thread;
  private final RoutingBoard routingBoard;
  private final RouterSettings settings;
  private final SortedSet<Component> sortedComponents;
  private final int totalSmdPinCount;
  private final int alreadyConnectedPinCount;
  private final ProgressThrottler progressThrottler = new ProgressThrottler(1000);
  private int lastNotRoutedCount;
  private int extraViasTotal;
  public int totalItemsFanouted;
  private Long deadlineMs;
  private boolean isTimedOut;

  /** Pin id to the component generation observed when that pin failed. */
  private final Map<Integer, Integer> failedPinGeneration = new HashMap<>();

  /** Successful escapes in a component. A change allows a previously failed pin to be retried. */
  private final Map<Integer, Integer> componentGeneration = new HashMap<>();

  private BatchFanout(RoutingBoard board, RouterSettings settings, StoppableThread thread) {
    this(board, settings, thread, Collections.emptySet());
  }

  private BatchFanout(
      RoutingBoard board,
      RouterSettings settings,
      StoppableThread thread,
      Set<app.freerouting.board.model.items.Pin> bgaCommittedPins) {
    this.thread = thread;
    this.routingBoard = board;
    this.settings = settings;
    String sortingOrder =
        settings.fanout != null && settings.fanout.pinSortingOrder != null
            ? settings.fanout.pinSortingOrder
            : "outer_first";
    Collection<app.freerouting.board.model.items.Pin> boardSmdPinList = routingBoard.getSmdPins();
    // Filter out SMD pins that belong to no net or an ignored net class, or were already
    // escaped by the BGA escape committer — they don't need fanout and would inflate total
    // pin counts and escape statistics, or cause duplicate/dangling fanout retries.
    Collection<app.freerouting.board.model.items.Pin> boardSmdPinListWithNets = new LinkedList<>();
    for (app.freerouting.board.model.items.Pin pin : boardSmdPinList) {
      if (pin.netCount() > 0
          && !pin.hasIgnoredNets()
          && (bgaCommittedPins == null || !bgaCommittedPins.contains(pin))
          && !leftToPlaneRouting(routingBoard, settings, pin)
          && !leftToCoupledDiffPairRouting(routingBoard, settings, pin)) {
        boardSmdPinListWithNets.add(pin);
      }
    }
    this.sortedComponents = new TreeSet<>();
    for (int i = 1; i <= routingBoard.components.count(); ++i) {
      app.freerouting.board.model.structure.Component currentBoardComponent =
          routingBoard.components.get(i);
      Component currentComponent =
          new Component(currentBoardComponent, boardSmdPinListWithNets, sortingOrder, routingBoard);
      if (currentComponent.smdPinCount > 0) {
        sortedComponents.add(currentComponent);
      }
    }
    int pinCount = 0;
    int alreadyConnected = 0;
    for (Component component : sortedComponents) {
      pinCount += component.smdPinCount;
      for (Component.Pin pin : component.smdPins) {
        // A pin is already connected if all items in its connected set are on the pin's layer
        // and its unconnected set is empty — same logic as RoutingBoard.fanout().
        app.freerouting.board.model.items.Pin boardPin = pin.boardPin;
        int netNumber = boardPin.getNetNumber(0);
        if (boardPin.getUnconnectedSet(netNumber).isEmpty()) {
          alreadyConnected++;
        }
      }
    }
    this.totalSmdPinCount = pinCount;
    this.alreadyConnectedPinCount = alreadyConnected;
  }

  /**
   * Fans out SMD pins of a differential pair that fell back from coupled routing to single-ended
   * routing, when fanout is enabled.
   */
  static void fanoutFallbackPairPins(
      RoutingBoard board,
      RouterSettings settings,
      StoppableThread thread,
      int posNetNo,
      int negNetNo) {
    if (board == null
        || settings == null
        || !settings.isFanoutEnabled()
        || (thread != null && thread.isStopRequested())) {
      return;
    }
    for (app.freerouting.board.model.items.Pin pin : board.getSmdPins()) {
      if (thread != null && thread.isStopRequested()) {
        break;
      }
      if (pin.netCount() != 1 || pin.hasIgnoredNets()) {
        continue;
      }
      int netNo = pin.getNetNumber(0);
      if ((netNo == posNetNo || netNo == negNetNo) && !pin.getUnconnectedSet(netNo).isEmpty()) {
        board.fanout(pin, settings, -1, thread, null);
      }
    }
  }

  /**
   * coupled_diff_pair_routing: leaves SMD pads belonging to a coupled differential pair for
   * symmetric coupled breakout by {@link CoupledDiffPairRouter} instead of single-ended fanout.
   */
  private static boolean leftToCoupledDiffPairRouting(
      RoutingBoard board, RouterSettings settings, app.freerouting.board.model.items.Pin pin) {
    return settings != null
        && FeatureFlagsSettings.isDiffPairRoutingEnabled()
        && settings.isCoupledDiffPairRoutingEnabled()
        && board != null
        && board.rules != null
        && board.rules.differentialPairs != null
        && pin.netCount() == 1
        && board.rules.differentialPairs.isCoupledNet(pin.getNetNumber(0));
  }

  /**
   * plane_as_priority: a pad of a net with a plane on a power layer is left to the autorouter,
   * which routes it to the plane first and gives it a via of its own; the fanout would join it to
   * the nearest pad or via of the net.
   */
  static boolean leftToPlaneRouting(
      RoutingBoard board, RouterSettings settings, app.freerouting.board.model.items.Pin pin) {
    if (settings.autorouter == null
        || !Boolean.TRUE.equals(settings.autorouter.planeAsPriority)
        || pin.netCount() != 1) {
      return false;
    }
    int netNo = pin.getNetNumber(0);
    boolean powerPlane = false;
    for (var area : board.getConductionAreas()) {
      if (area.containsNet(netNo) && !board.layerStructure.layers[area.firstLayer()].isSignal) {
        powerPlane = true;
        break;
      }
    }
    return powerPlane && !isFinePitch(board, pin, netNo);
  }

  /**
   * A pad closer to another pad of its package than a via and two clearances (QFN, TSSOP, SOT-23)
   * keeps its fanout: it needs the fanout's escape stub to leave the package at all.
   */
  private static boolean isFinePitch(
      RoutingBoard board, app.freerouting.board.model.items.Pin pin, int netNo) {
    var net = board.rules.nets.get(netNo);
    if (net == null || net.getNetClass() == null) {
      return true;
    }
    var viaRule = net.getNetClass().getViaRule();
    if (viaRule == null || viaRule.viaCount() == 0) {
      return true;
    }
    var viaShape = viaRule.getVia(0).getPadstack().getShape(pin.firstLayer());
    if (viaShape == null) {
      return true;
    }
    int layer = pin.firstLayer();
    double clearance =
        board.clearanceValue(pin.clearanceClassIndex(), pin.clearanceClassIndex(), layer);
    double limit = viaShape.maxWidth() + 2 * clearance;
    var center = pin.getCenter().toFloat();
    for (var other : board.getPins()) {
      if (other != pin
          && other.getComponentId() == pin.getComponentId()
          && other.getCenter().toFloat().distance(center) < limit) {
        return true;
      }
    }
    return false;
  }

  /** Performs fanout routing for SMD components on board. */
  public static FanoutRunSummary fanoutBoard(
      RoutingBoard board, RouterSettings settings, StoppableThread thread) {
    return fanoutBoard(board, settings, thread, null, null);
  }

  /** Performs fanout routing for SMD components on board with a progress listener. */
  public static FanoutRunSummary fanoutBoard(
      RoutingBoard board,
      RouterSettings settings,
      StoppableThread thread,
      FanoutProgressListener progressListener) {
    return fanoutBoard(board, settings, thread, progressListener, null);
  }

  /**
   * Performs fanout routing for SMD components on board with a progress listener and optional info
   * logger.
   */
  public static FanoutRunSummary fanoutBoard(
      RoutingBoard board,
      RouterSettings settings,
      StoppableThread thread,
      FanoutProgressListener progressListener,
      Consumer<String> infoLogger) {
    if (settings.usesDirectPinRouting()) {
      return DirectPinRouting.run(board, settings, thread);
    }

    // Pre-pass: deterministic CPU multi-layer BGA escape routing
    boolean fanoutEnabled = settings.getRunFanout();
    boolean bgaEscapeEnabled =
        fanoutEnabled
            && (settings.fanout == null
                || settings.fanout.bgaEscapeEnabled == null
                || Boolean.TRUE.equals(settings.fanout.bgaEscapeEnabled));

    Set<Pin> bgaCommittedPins = new HashSet<>();
    Set<Integer> bgaCommittedItemIds = new HashSet<>();
    if (bgaEscapeEnabled
        && board != null
        && board.components != null
        && board.components.count() > 0) {
      try {
        List<BgaEscapeDescriptor> bgas = BgaFootprintDetector.detect(board, settings, infoLogger);
        for (BgaEscapeDescriptor bga : bgas) {
          if (thread != null && thread.isInterrupted()) {
            break;
          }
          List<BgaEscapeSolver.PinEscapeProposal> proposals =
              BgaEscapeSolver.solve(board, bga, infoLogger);
          if (!proposals.isEmpty()) {
            var commitResult = BgaEscapeCommitter.commit(board, bga, proposals);
            if (commitResult.committedPins() != null) {
              bgaCommittedPins.addAll(commitResult.committedPins());
            }
            if (commitResult.committedItemIds() != null) {
              bgaCommittedItemIds.addAll(commitResult.committedItemIds());
            }
            String committedMsg =
                "BGA escape committer: committed "
                    + commitResult.pinsCommitted()
                    + "/"
                    + proposals.size()
                    + " escape routes for "
                    + bga.component().name
                    + (commitResult.drcRejections() > 0
                        ? " (" + commitResult.drcRejections() + " rejected by DRC)"
                        : "")
                    + ".";
            FRLogger.info(committedMsg);
            if (infoLogger != null) {
              infoLogger.accept(committedMsg);
            }
            if (progressListener != null) {
              BoardStatistics stats = new BoardStatistics(board, null, false);
              EscapeStatistics escapeStats = EscapeStatistics.fromBoardStatistics(stats);
              progressListener.onProgress(
                  new FanoutPassStatus(
                      0,
                      0,
                      bga.pins().size(),
                      0,
                      commitResult.pinsCommitted(),
                      0,
                      commitResult.drcRejections(),
                      commitResult.viasInserted(),
                      commitResult.viasInserted(),
                      0L,
                      stats,
                      true,
                      escapeStats));
            }
          }
        }
      } catch (Exception ex) {
        if (Thread.currentThread().isInterrupted() || ex instanceof InterruptedException) {
          Thread.currentThread().interrupt();
          FRLogger.warn("BGA escape fanout pre-pass interrupted");
        } else {
          String errMsg = "BGA escape fanout pre-pass skipped due to error: " + ex.getMessage();
          FRLogger.warn(errMsg);
          if (infoLogger != null) {
            infoLogger.accept(errMsg);
          }
        }
      }
    }

    if (!bgaCommittedPins.isEmpty()) {
      FRLogger.info(
          "CPU fanout: bypassing "
              + bgaCommittedPins.size()
              + " already-escaped BGA pin(s) to prevent redundant passes and stubs.");
    }

    BatchFanout fanoutInstance = new BatchFanout(board, settings, thread, bgaCommittedPins);
    long fanoutStart = System.currentTimeMillis();
    if (settings.fanout != null && settings.fanout.timeoutString != null) {
      Long timeoutSeconds =
          app.freerouting.util.TextManager.parseTimespanString(settings.fanout.timeoutString);
      if (timeoutSeconds != null) {
        fanoutInstance.deadlineMs = fanoutStart + timeoutSeconds * 1000;
      }
    }
    int maxPasses =
        settings.fanout != null && settings.fanout.maxPasses != null
            ? settings.fanout.maxPasses
            : 20;
    int completedPasses = 0;
    BoardStatistics initialStats = new BoardStatistics(board, null, false);
    int initialEscapedCount = EscapeStatistics.fromBoardStatistics(initialStats).escapedCount();
    StagnationTracker stagnationTracker =
        new StagnationTracker(initialEscapedCount, DEFAULT_STAGNATION_PASS_LIMIT);
    int lastEscapedCount = initialEscapedCount;
    int bestNotRoutedCount = 0;
    int bestExtraViasTotal = 0;
    String lastBoardHash = board.getHash();
    board.generateSnapshot();
    java.util.concurrent.atomic.AtomicBoolean snapshotActive =
        new java.util.concurrent.atomic.AtomicBoolean(true);
    try {
      for (int i = 0; i < maxPasses; ++i) {
        if (fanoutInstance.deadlineMs != null
            && System.currentTimeMillis() >= fanoutInstance.deadlineMs) {
          fanoutInstance.isTimedOut = true;
          FRLogger.info("Fanout stage timed out before starting pass #" + (i + 1));
          break;
        }
        if (settings.fanout != null
            && settings.fanout.maxItems != null
            && settings.fanout.maxItems > 0
            && fanoutInstance.totalItemsFanouted >= settings.fanout.maxItems) {
          break;
        }
        PassResult passResult = fanoutInstance.fanoutPass(i, progressListener);
        completedPasses++;
        lastEscapedCount = passResult.escapeStatistics().escapedCount();
        if (stagnationTracker.recordPass(lastEscapedCount)) {
          if (snapshotActive.getAndSet(false)) {
            board.popSnapshot();
          }
          board.generateSnapshot();
          snapshotActive.set(true);
          bestNotRoutedCount = fanoutInstance.lastNotRoutedCount;
          bestExtraViasTotal = fanoutInstance.extraViasTotal;
        }
        if (passResult.routedCount() == 0) {
          break;
        }
        if (stagnationTracker.isStagnated()) {
          FRLogger.info(
              "Fanout stopped after "
                  + completedPasses
                  + " passes: best escaped pin count ("
                  + stagnationTracker.bestEscapedCount()
                  + ") did not improve for "
                  + DEFAULT_STAGNATION_PASS_LIMIT
                  + " consecutive passes.");
          break;
        }
        if (fanoutInstance.isTimedOut) {
          break;
        }
        String currentBoardHash = board.getHash();
        if (currentBoardHash != null && currentBoardHash.equals(lastBoardHash)) {
          break;
        }
        lastBoardHash = currentBoardHash;
      }
      restoreBestSnapshotIfRegressed(
          board,
          lastEscapedCount,
          stagnationTracker.bestEscapedCount(),
          snapshotActive,
          progressListener,
          completedPasses,
          settings.getStartRipupCosts() * completedPasses,
          fanoutInstance.totalSmdPinCount,
          bestNotRoutedCount,
          bestExtraViasTotal,
          Math.max(0, System.currentTimeMillis() - fanoutStart));
    } finally {
      if (snapshotActive.getAndSet(false)) {
        board.popSnapshot();
      }
    }
    BoardStatistics stats = new BoardStatistics(board, null, false);
    EscapeStatistics finalEscape = EscapeStatistics.fromBoardStatistics(stats);
    long totalDurationMillis = Math.max(0, System.currentTimeMillis() - fanoutStart);
    return new FanoutRunSummary(
        completedPasses,
        totalDurationMillis,
        finalEscape,
        fanoutInstance.isTimedOut,
        bgaCommittedItemIds);
  }

  /** Routes a fanout pass and returns the routed pin count and resulting escape statistics. */
  private PassResult fanoutPass(int passNo, FanoutProgressListener progressListener) {
    long passStart = System.currentTimeMillis();
    int pinsToGo = this.totalSmdPinCount;
    int routedCount = 0;
    int notRoutedCount = 0;
    int insertErrorCount = 0;
    final int viasBeforePass = this.routingBoard.getViaCount();
    int ripupCosts = this.settings.getStartRipupCosts() * (passNo + 1);

    long baseMillisPerPin =
        this.settings.fanout != null && this.settings.fanout.maxMillisecondsPerPin != null
            ? this.settings.fanout.maxMillisecondsPerPin
            : 10000L;
    boolean ripupAllowed =
        (this.settings.fanout == null || this.settings.fanout.ripupAllowed == null)
            || Boolean.TRUE.equals(this.settings.fanout.ripupAllowed);
    // Negative ripup costs signal "no ripup" to RoutingBoard.fanout()
    int effectiveRipupCosts = ripupAllowed ? ripupCosts : -1;

    FRLogger.trace(
        "BatchFanout.fanout_pass",
        "pass_start",
        "pass="
            + (passNo + 1)
            + ", totalPins="
            + this.totalSmdPinCount
            + ", alreadyConnected="
            + this.alreadyConnectedPinCount
            + ", pinsToFanout="
            + (this.totalSmdPinCount - this.alreadyConnectedPinCount)
            + ", ripupCosts="
            + effectiveRipupCosts
            + ", baseMillisPerPin="
            + baseMillisPerPin,
        "",
        new app.freerouting.geometry.planar.Point[0]);

    this.progressThrottler.reset();
    BoardStatistics progressStats = new BoardStatistics(this.routingBoard, null, false);
    publishProgress(
        progressListener,
        passNo,
        ripupCosts,
        pinsToGo,
        routedCount,
        notRoutedCount,
        insertErrorCount,
        0,
        new EscapeStatistics(this.totalSmdPinCount, 0, 0.0),
        false,
        passStart,
        progressStats);
    boolean maxLimitReached = false;
    int alreadyConnectedCount = 0;
    for (Component currentComponent : this.sortedComponents) {
      for (Component.Pin currentPin : currentComponent.smdPins) {
        if (this.settings.fanout != null
            && this.settings.fanout.maxItems != null
            && this.settings.fanout.maxItems > 0
            && this.totalItemsFanouted >= this.settings.fanout.maxItems) {
          FRLogger.info(
              "Max items limit reached (" + this.settings.fanout.maxItems + "). Stopping fanout.");
          maxLimitReached = true;
          break;
        }
        double maxMilliseconds = baseMillisPerPin * (passNo + 1);
        final TimeLimit timeLimit = new TimeLimit((int) maxMilliseconds);
        if (currentPin.boardPin.hasIgnoredNets()) {
          --pinsToGo;
          continue;
        }
        String fullPinName =
            currentComponent.boardComponent.name + "-" + currentPin.boardPin.name();
        int netNumber = currentPin.boardPin.getNetNumber(0);
        int targetCount = currentPin.boardPin.getUnconnectedSet(netNumber).size();

        app.freerouting.rules.Net net = this.routingBoard.rules.nets.get(netNumber);
        if (net != null) {
          app.freerouting.rules.NetClass netClass = net.getNetClass();
          app.freerouting.rules.ViaRule viaRule = netClass != null ? netClass.getViaRule() : null;
          boolean hasBoardVias =
              !this.routingBoard.rules.viaRules.isEmpty()
                  && this.routingBoard.rules.viaRules.firstElement().viaCount() > 0;
          boolean fallbackAllowed =
              (netClass == null || !netClass.areViasForbidden())
                  && this.settings.fanout != null
                  && Boolean.TRUE.equals(this.settings.fanout.fallbackToBoardVias)
                  && hasBoardVias;
          boolean canUseVias = (viaRule != null && viaRule.viaCount() > 0) || fallbackAllowed;
          if (!canUseVias) {
            FRLogger.debug(
                "BatchFanout: skipping pin "
                    + fullPinName
                    + " because its net class has no vias defined and fallback is "
                    + "disabled/unavailable.");
            --pinsToGo;
            continue;
          }
        }

        if (!retryFanout(
            failedPinGeneration.get(currentPin.boardPin.getId()),
            componentGeneration.getOrDefault(currentComponent.boardComponent.id, 0))) {
          --pinsToGo;
          continue;
        }

        FRLogger.trace(
            "BatchFanout.fanout_pass",
            "pin_start",
            "pin="
                + fullPinName
                + ", net="
                + netNumber
                + ", targetCount="
                + targetCount
                + ", center="
                + currentPin.boardPin.getCenter()
                + ", layer="
                + currentPin.boardPin.firstLayer()
                + ", pass="
                + (passNo + 1),
            fullPinName,
            new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});

        int maxItemIdBeforeFanout = this.routingBoard.communication.idGenerator.maxGeneratedId();
        this.routingBoard.startMarkingChangedArea();
        long pinStartNanos = System.nanoTime();
        AutorouteAttemptResult currentResult =
            this.routingBoard.fanout(
                currentPin.boardPin, this.settings, effectiveRipupCosts, this.thread, timeLimit);
        long pinDurationMs = (System.nanoTime() - pinStartNanos) / 1_000_000L;

        if (currentResult.state == app.freerouting.autoroute.AutorouteAttemptState.ROUTED) {
          AutorouteAttemptResult fanoutDrcRejection =
              BatchAutorouter.enforceStrictDrc(this.routingBoard, netNumber, maxItemIdBeforeFanout);
          if (fanoutDrcRejection != null) {
            FRLogger.trace(
                "BatchFanout.fanout_pass",
                "fanout_via_reverted",
                "pin="
                    + fullPinName
                    + ", net="
                    + netNumber
                    + ", reason="
                    + fanoutDrcRejection.details,
                fullPinName,
                new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});
            currentResult = fanoutDrcRejection;
          }
        }

        switch (currentResult.state) {
          case ROUTED -> {
            ++routedCount;
            this.totalItemsFanouted++;
            componentGeneration.merge(currentComponent.boardComponent.id, 1, Integer::sum);
            FRLogger.trace(
                "BatchFanout.fanout_pass",
                "pin_routed",
                "pin="
                    + fullPinName
                    + ", net="
                    + netNumber
                    + ", durationMs="
                    + pinDurationMs
                    + ", targetCount="
                    + targetCount,
                fullPinName,
                new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});
          }
          case ALREADY_CONNECTED -> {
            ++alreadyConnectedCount;
            FRLogger.trace(
                "BatchFanout.fanout_pass",
                "pin_already_connected",
                "pin="
                    + fullPinName
                    + ", net="
                    + netNumber
                    + ", targetCount="
                    + targetCount
                    + ", detail="
                    + currentResult.details,
                fullPinName,
                new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});
          }
          case FAILED -> {
            ++notRoutedCount;
            this.totalItemsFanouted++;
            failedPinGeneration.put(
                currentPin.boardPin.getId(),
                componentGeneration.getOrDefault(currentComponent.boardComponent.id, 0));
            FRLogger.trace(
                "BatchFanout.fanout_pass",
                "pin_failed",
                "pin="
                    + fullPinName
                    + ", net="
                    + netNumber
                    + ", targetCount="
                    + targetCount
                    + ", durationMs="
                    + pinDurationMs
                    + ", detail="
                    + (currentResult.details == null || currentResult.details.isEmpty()
                        ? "no detail"
                        : currentResult.details),
                fullPinName,
                new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});
          }
          case INSERT_ERROR -> {
            ++insertErrorCount;
            this.totalItemsFanouted++;
            failedPinGeneration.put(
                currentPin.boardPin.getId(),
                componentGeneration.getOrDefault(currentComponent.boardComponent.id, 0));
            FRLogger.trace(
                "BatchFanout.fanout_pass",
                "pin_insert_error",
                "pin="
                    + fullPinName
                    + ", net="
                    + netNumber
                    + ", detail="
                    + (currentResult.details == null || currentResult.details.isEmpty()
                        ? "no detail"
                        : currentResult.details),
                fullPinName,
                new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});
          }
          case NO_UNCONNECTED_NETS -> {
            FRLogger.trace(
                "BatchFanout.fanout_pass",
                "pin_no_unconnected_nets",
                "pin=" + fullPinName + ", net=" + netNumber + ", detail=" + currentResult.details,
                fullPinName,
                new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});
          }
          default -> {
            FRLogger.trace(
                "BatchFanout.fanout_pass",
                "pin_other_state",
                "pin="
                    + fullPinName
                    + ", net="
                    + netNumber
                    + ", state="
                    + currentResult.state
                    + ", detail="
                    + currentResult.details,
                fullPinName,
                new app.freerouting.geometry.planar.Point[] {currentPin.boardPin.getCenter()});
          }
        }
        --pinsToGo;
        int extraViasThisPass = Math.max(0, this.routingBoard.getViaCount() - viasBeforePass);
        maybePublishProgress(
            progressListener,
            passNo,
            ripupCosts,
            pinsToGo,
            routedCount,
            notRoutedCount,
            insertErrorCount,
            extraViasThisPass,
            false,
            passStart,
            progressStats);
        if (this.deadlineMs != null && System.currentTimeMillis() >= this.deadlineMs) {
          FRLogger.info("Fanout stage timed out.");
          this.isTimedOut = true;
          BoardStatistics passStats = new BoardStatistics(this.routingBoard, null, false);
          EscapeStatistics escapeStats = EscapeStatistics.fromBoardStatistics(passStats);
          publishProgress(
              progressListener,
              passNo,
              ripupCosts,
              pinsToGo,
              routedCount,
              notRoutedCount,
              insertErrorCount,
              extraViasThisPass,
              escapeStats,
              true,
              passStart,
              passStats);
          this.extraViasTotal += extraViasThisPass;
          this.lastNotRoutedCount = notRoutedCount;
          return new PassResult(routedCount, escapeStats);
        }
        if (this.thread != null && this.thread.isStopAutoRouterRequested()) {
          BoardStatistics passStats = new BoardStatistics(this.routingBoard, null, false);
          EscapeStatistics escapeStats = EscapeStatistics.fromBoardStatistics(passStats);
          publishProgress(
              progressListener,
              passNo,
              ripupCosts,
              pinsToGo,
              routedCount,
              notRoutedCount,
              insertErrorCount,
              extraViasThisPass,
              escapeStats,
              true,
              passStart,
              passStats);
          this.extraViasTotal += extraViasThisPass;
          this.lastNotRoutedCount = notRoutedCount;
          return new PassResult(routedCount, escapeStats);
        }
      }
      if (maxLimitReached) {
        break;
      }
    }
    int extraViasThisPass = Math.max(0, this.routingBoard.getViaCount() - viasBeforePass);
    this.extraViasTotal += extraViasThisPass;
    BoardStatistics passStats = new BoardStatistics(this.routingBoard, null, false);
    EscapeStatistics escapeStats = EscapeStatistics.fromBoardStatistics(passStats);

    long passDurationMs = System.currentTimeMillis() - passStart;
    FRLogger.trace(
        "BatchFanout.fanout_pass",
        "pass_end",
        "pass="
            + (passNo + 1)
            + ", durationMs="
            + passDurationMs
            + ", routed="
            + routedCount
            + ", notRouted="
            + notRoutedCount
            + ", insertErrors="
            + insertErrorCount
            + ", alreadyConnected="
            + alreadyConnectedCount
            + ", escaped="
            + escapeStats.escapedCount()
            + "/"
            + escapeStats.totalSmdPins()
            + " ("
            + String.format("%.1f", escapeStats.escapedPercentage())
            + "%)",
        "",
        new app.freerouting.geometry.planar.Point[0]);

    if (progressListener == null) {
      FRLogger.info(
          "fanout pass: "
              + (passNo + 1)
              + ", routed: "
              + routedCount
              + ", not routed: "
              + notRoutedCount
              + ", errors: "
              + insertErrorCount
              + ", extra vias: +"
              + extraViasThisPass
              + ", escaped SMD pins: "
              + escapeStats.escapedCount()
              + "/"
              + escapeStats.totalSmdPins()
              + " ("
              + String.format("%.1f", escapeStats.escapedPercentage())
              + "%)");
    }
    this.lastNotRoutedCount = notRoutedCount;
    publishProgress(
        progressListener,
        passNo,
        ripupCosts,
        pinsToGo,
        routedCount,
        notRoutedCount,
        insertErrorCount,
        extraViasThisPass,
        escapeStats,
        true,
        passStart,
        passStats);

    return new PassResult(routedCount, escapeStats);
  }

  /**
   * A pin is retried when it has not failed, or when its component has escaped another pin since
   * that failure. One thread and many threads take the same decision because the generation is
   * updated only after a successful escape on the calling thread.
   */
  static boolean retryFanout(Integer failedGeneration, int currentGeneration) {
    return failedGeneration == null || failedGeneration.intValue() != currentGeneration;
  }

  private void maybePublishProgress(
      FanoutProgressListener progressListener,
      int passNo,
      int ripupCosts,
      int pinsToGo,
      int routedCount,
      int notRoutedCount,
      int insertErrorCount,
      int extraViasThisPass,
      boolean passCompleted,
      long passStart,
      BoardStatistics progressStats) {
    if (passCompleted || progressThrottler.shouldUpdate()) {
      // Mid-pass interim updates use a lightweight empty escape statistics placeholder
      // to avoid the cost of a full escape scan on every tick.
      EscapeStatistics interimEscape = new EscapeStatistics(this.totalSmdPinCount, 0, 0.0);
      if (progressStats != null) {
        progressStats.vias.totalCount = this.routingBoard.getViaCount();
        progressStats.traces.totalCount = this.routingBoard.getTraces().size();
      }
      publishProgress(
          progressListener,
          passNo,
          ripupCosts,
          pinsToGo,
          routedCount,
          notRoutedCount,
          insertErrorCount,
          extraViasThisPass,
          interimEscape,
          passCompleted,
          passStart,
          progressStats);
    }
  }

  private void publishProgress(
      FanoutProgressListener progressListener,
      int passNo,
      int ripupCosts,
      int pinsToGo,
      int routedCount,
      int notRoutedCount,
      int insertErrorCount,
      int extraViasThisPass,
      EscapeStatistics escapeStatistics,
      boolean passCompleted,
      long passStart,
      BoardStatistics boardStatistics) {
    if (progressListener == null) {
      return;
    }
    long duration = Math.max(0, System.currentTimeMillis() - passStart);
    progressListener.onProgress(
        new FanoutPassStatus(
            passNo + 1,
            ripupCosts,
            this.totalSmdPinCount,
            pinsToGo,
            routedCount,
            notRoutedCount,
            insertErrorCount,
            extraViasThisPass,
            this.extraViasTotal + extraViasThisPass,
            duration,
            boardStatistics,
            passCompleted,
            escapeStatistics));
  }

  /** Listener for fanout pass progress updates. */
  @FunctionalInterface
  public interface FanoutProgressListener {
    /** Reports fanout pass progress. */
    void onProgress(FanoutPassStatus status);
  }

  /**
   * Statistics about how many SMD pins were successfully escaped after a fanout pass. A pin is
   * considered escaped when it has at least one Trace (wire) or Via directly connected to it (with
   * no clearance violations on the trace/via), or a Via that itself has a Trace connected to it
   * (also without clearance violations).
   */
  public record EscapeStatistics(int totalSmdPins, int escapedCount, double escapedPercentage) {

    /** Creates escape statistics from board statistics. */
    public static EscapeStatistics fromBoardStatistics(BoardStatistics stats) {
      double percentage =
          stats.fanout.totalSmdPins > 0
              ? (stats.fanout.escapedCount * 100.0) / stats.fanout.totalSmdPins
              : 0.0;
      return new EscapeStatistics(stats.fanout.totalSmdPins, stats.fanout.escapedCount, percentage);
    }

    @Override
    public String toString() {
      return String.format("%d/%d (%.1f%%)", escapedCount, totalSmdPins, escapedPercentage);
    }
  }

  /** Status snapshot for a single fanout pass. */
  public record FanoutPassStatus(
      int passNo,
      int ripupCosts,
      int totalPins,
      int pinsToGo,
      int routedCount,
      int notRoutedCount,
      int insertErrorCount,
      int extraViasThisPass,
      int extraViasTotal,
      long passDurationMillis,
      BoardStatistics boardStatistics,
      boolean passCompleted,
      EscapeStatistics escapeStatistics) {}

  static final int DEFAULT_STAGNATION_PASS_LIMIT = 4;

  static boolean restoreBestSnapshotIfRegressed(
      RoutingBoard board,
      int lastEscapedCount,
      int bestEscapedCount,
      java.util.concurrent.atomic.AtomicBoolean snapshotActive,
      FanoutProgressListener progressListener,
      int completedPasses,
      int ripupCosts,
      int totalSmdPinCount,
      int bestNotRoutedCount,
      int bestExtraViasTotal,
      long totalDurationMillis) {
    if (lastEscapedCount >= bestEscapedCount || !snapshotActive.getAndSet(false)) {
      return false;
    }
    board.undo(null);
    FRLogger.info(
        "Fanout restored best board state with "
            + bestEscapedCount
            + " escaped pins (reverted from "
            + lastEscapedCount
            + ").");
    if (progressListener != null && completedPasses > 0) {
      BoardStatistics restoredStats = new BoardStatistics(board, null, false);
      EscapeStatistics restoredEscape = EscapeStatistics.fromBoardStatistics(restoredStats);
      progressListener.onProgress(
          new FanoutPassStatus(
              completedPasses,
              ripupCosts,
              totalSmdPinCount,
              0,
              0,
              bestNotRoutedCount,
              0,
              0,
              bestExtraViasTotal,
              totalDurationMillis,
              restoredStats,
              false,
              restoredEscape));
    }
    return true;
  }

  private record PassResult(int routedCount, EscapeStatistics escapeStatistics) {}

  /**
   * Tracks fanout progress across passes by monitoring the best escaped SMD pin count.
   *
   * <p>Deterministic and time-budget agnostic: stops when {@code stagnationPassLimit} consecutive
   * passes fail to strictly improve the best escaped pin count.
   */
  static final class StagnationTracker {
    private final int stagnationPassLimit;
    private int bestEscapedCount;
    private int passesWithoutImprovement;

    StagnationTracker(int initialEscapedCount, int stagnationPassLimit) {
      this.bestEscapedCount = initialEscapedCount;
      this.stagnationPassLimit = stagnationPassLimit;
    }

    /**
     * Records a completed pass and returns {@code true} if {@code bestEscapedCount} strictly
     * improved (meaning a new best board snapshot should be captured).
     */
    boolean recordPass(int escapedCount) {
      if (escapedCount > bestEscapedCount) {
        bestEscapedCount = escapedCount;
        passesWithoutImprovement = 0;
        return true;
      }
      passesWithoutImprovement++;
      return false;
    }

    boolean isStagnated() {
      return passesWithoutImprovement >= stagnationPassLimit;
    }

    int bestEscapedCount() {
      return bestEscapedCount;
    }

    int passesWithoutImprovement() {
      return passesWithoutImprovement;
    }
  }

  /** Summary of a complete fanout run. */
  public record FanoutRunSummary(
      int completedPassCount,
      long totalDurationMillis,
      EscapeStatistics escapeStatistics,
      boolean isTimedOut,
      Set<Integer> bgaCommittedItemIds) {

    public FanoutRunSummary(
        int completedPassCount,
        long totalDurationMillis,
        EscapeStatistics escapeStatistics,
        boolean isTimedOut) {
      this(
          completedPassCount,
          totalDurationMillis,
          escapeStatistics,
          isTimedOut,
          Collections.emptySet());
    }
  }

  private static class Component implements Comparable<Component> {

    final app.freerouting.board.model.structure.Component boardComponent;
    final int smdPinCount;
    final SortedSet<Pin> smdPins;

    /** The center of gravity of all SMD pins of this component. */
    final FloatPoint gravityCenterOfSmdPins;

    final String pinSortingOrder;

    Component(
        app.freerouting.board.model.structure.Component boardComponent,
        Collection<app.freerouting.board.model.items.Pin> boardSmdPinList,
        String pinSortingOrder,
        RoutingBoard routingBoard) {
      this.boardComponent = boardComponent;
      this.pinSortingOrder = pinSortingOrder;

      // calculate the center of gravity of all SMD pins of this component.
      Collection<app.freerouting.board.model.items.Pin> currentPinList = new LinkedList<>();
      int componentId = boardComponent.id;
      for (app.freerouting.board.model.items.Pin currentBoardPin : boardSmdPinList) {
        if (currentBoardPin.getComponentId() == componentId) {
          currentPinList.add(currentBoardPin);
        }
      }
      double x = 0;
      double y = 0;
      for (app.freerouting.board.model.items.Pin currentPin : currentPinList) {
        FloatPoint currentPoint = currentPin.getCenter().toFloat();
        x += currentPoint.x;
        y += currentPoint.y;
      }
      this.smdPinCount = currentPinList.size();
      if (this.smdPinCount > 0) {
        x /= this.smdPinCount;
        y /= this.smdPinCount;
      }
      this.gravityCenterOfSmdPins = new FloatPoint(x, y);

      // calculate the sorted SMD pins of this component
      this.smdPins = new TreeSet<>();

      for (app.freerouting.board.model.items.Pin currentBoardPin : currentPinList) {
        this.smdPins.add(new Pin(currentBoardPin, boardSmdPinList, routingBoard));
      }
    }

    /** Sort the components, so that components with more pins come first. */
    @Override
    public int compareTo(Component other) {
      int compareValue = this.smdPinCount - other.smdPinCount;
      int result;
      if (compareValue > 0) {
        result = -1;
      } else if (compareValue < 0) {
        result = 1;
      } else {
        result = this.boardComponent.id - other.boardComponent.id;
      }
      return result;
    }

    class Pin implements Comparable<Pin> {

      final app.freerouting.board.model.items.Pin boardPin;
      final double distanceToComponentCenter;
      final double distanceToClosestOnNet;
      final int surroundingsDensity;

      Pin(
          app.freerouting.board.model.items.Pin boardPin,
          Collection<app.freerouting.board.model.items.Pin> boardSmdPinList,
          RoutingBoard routingBoard) {
        this.boardPin = boardPin;
        FloatPoint pinLocation = boardPin.getCenter().toFloat();
        this.distanceToComponentCenter = pinLocation.distance(gravityCenterOfSmdPins);

        // distanceToClosestOnNet calculation
        double minDistance = Double.MAX_VALUE;
        int netNumber = boardPin.netCount() > 0 ? boardPin.getNetNumber(0) : 0;
        if (netNumber > 0) {
          for (app.freerouting.board.model.items.Pin otherPin : routingBoard.getPins()) {
            if (otherPin != boardPin && otherPin.containsNet(netNumber)) {
              double dist = pinLocation.distance(otherPin.getCenter().toFloat());
              if (dist < minDistance) {
                minDistance = dist;
              }
            }
          }
        }
        this.distanceToClosestOnNet = minDistance;

        // surroundingsDensity calculation
        double resolution =
            routingBoard.communication.getResolution(app.freerouting.board.model.structure.Unit.UM);
        double maxDist = 20000.0 * resolution; // 20.0 mm in coordinate units
        int density = 0;
        for (app.freerouting.board.model.items.Pin otherPin : boardSmdPinList) {
          if (otherPin != boardPin) {
            double dist = pinLocation.distance(otherPin.getCenter().toFloat());
            if (dist <= maxDist) {
              density++;
            }
          }
        }
        this.surroundingsDensity = density;
      }

      @Override
      public int compareTo(Pin other) {
        int result = 0;
        if ("inner_first".equals(pinSortingOrder)) {
          double deltaDist = this.distanceToComponentCenter - other.distanceToComponentCenter;
          if (deltaDist > 0) {
            result = 1;
          } else if (deltaDist < 0) {
            result = -1;
          }
        } else if ("outer_first".equals(pinSortingOrder)) {
          double deltaDist = this.distanceToComponentCenter - other.distanceToComponentCenter;
          if (deltaDist > 0) {
            result = -1;
          } else if (deltaDist < 0) {
            result = 1;
          }
        } else if ("distanceToClosestOnNet".equals(pinSortingOrder)) {
          double delta = this.distanceToClosestOnNet - other.distanceToClosestOnNet;
          if (delta > 0) {
            result = 1;
          } else if (delta < 0) {
            result = -1;
          }
        } else if ("surroundingsDensity".equals(pinSortingOrder)) {
          int delta = other.surroundingsDensity - this.surroundingsDensity; // densest first
          if (delta > 0) {
            result = 1;
          } else if (delta < 0) {
            result = -1;
          }
        }
        if (result == 0) {
          result = this.boardPin.pinIndex - other.boardPin.pinIndex;
        }
        return result;
      }
    }
  }
}
