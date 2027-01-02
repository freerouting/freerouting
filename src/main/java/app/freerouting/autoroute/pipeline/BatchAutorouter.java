package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.AutorouteAttemptResult;
import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.BoardHistory;
import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Connectable;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.geometry.planar.FloatLine;
import app.freerouting.geometry.planar.Point;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.Net;
import app.freerouting.settings.RouterSettings;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/** Handles the sequencing of the auto-router passes. */
public final class BatchAutorouter extends NamedAlgorithm {

  // The lowest rank of the board to be selected to go back to.
  // Must not exceed BoardHistory.MAX_HISTORY_SIZE so the check can actually fire.
  static final int BOARD_RANK_LIMIT = BoardHistory.MAX_HISTORY_SIZE;
  // Maximum number of tries on the same board
  static final int MAXIMUM_TRIES_ON_THE_SAME_BOARD = 3;
  // The minimum number of passes to complete the board, unless all items are
  // routed
  static final int STOP_AT_PASS_MINIMUM = 8;
  // The modulo of the pass number to check if the improvements were so small that
  // process should stop despite not all items are routed
  static final int STOP_AT_PASS_MODULO = 4;
  // Number of consecutive passes with no meaningful score improvement before
  // aborting (prevents endless looping when items cannot be routed)
  static final int STAGNATION_PASS_LIMIT = 10;
  // Number of no-improvement passes before attempting a one-time fanout-tail cleanup.
  static final int FANOUT_RECOVERY_STAGNATION_PASSES = 3;
  // Last-mile rip-up: when only a few connections remain, remove foreign traces and vias
  // that cross those airlines so the next passes can escape a local blockage.
  static final int LAST_MILE_INCOMPLETE_LIMIT = 8;
  static final int LAST_MILE_STAGNATION_PASSES = 3;
  static final int LAST_MILE_MAX_ATTEMPTS = 2;
  // Progress statistics are informational only; avoid rebuilding the expensive snapshot for
  // every item while keeping the GUI reasonably current on large boards.
  static final int PROGRESS_STATISTICS_ITEM_INTERVAL = 10;
  // Minimum score gain (on the 0–1000 normalized scale) that counts as a
  // meaningful improvement; gains smaller than this are treated as stagnation.
  static final float STAGNATION_SCORE_THRESHOLD = 0.5F;
  private static final boolean BENCHMARK_PROFILE_ENABLED =
      Boolean.getBoolean("freerouting.benchmark.profile");

  final boolean removeUnconnectedVias;
  final boolean preferredDirections;
  final AutorouteControl.ExpansionCostFactor[] traceCosts;
  final int startRipupCosts;
  final int tracePullTightAccuracy;
  // Reusable collections to reduce memory churn (thread-safe as each thread has
  // its own BatchAutorouter instance)
  private final List<Item> reusableAutorouteItemList = new ArrayList<>();
  private final List<Item> reusablePlaneItemList = new ArrayList<>();
  private final List<Item> reusableSignalItemList = new ArrayList<>();
  private final Set<Item> reusableHandledItems = new TreeSet<>();
  private final AutorouteConnectionRouter connectionRouter;
  private final AutoroutePassRunner passRunner;
  private final AutorouteBatchLoop batchLoop;

  /** Which net ripped which during this stage, so a moved net does not take its space back. */
  final RipupMemory ripupMemory = new RipupMemory();

  /** Nets of the priority net classes, in net order; null until first asked. */
  private SortedSet<Integer> routedFirstNets;

  /**
   * Nets whose traces and vias {@code netNo} may not rip: those the rip-up memory keeps it away
   * from, and, for a net outside the priority net classes, every net of those classes.
   */
  Set<Integer> netsNotToRipFor(int netNo) {
    if (routedFirstNets == null) {
      routedFirstNets = new TreeSet<>();
      for (int i = 1; i <= board.rules.nets.maxNetNumber(); i++) {
        Net net = board.rules.nets.get(i);
        if (net != null && net.isRoutedFirst()) {
          routedFirstNets.add(i);
        }
      }
    }
    Set<Integer> remembered = ripupMemory.netsNotToRip(netNo);
    if (routedFirstNets.isEmpty()) {
      return remembered;
    }
    SortedSet<Integer> result = new TreeSet<>(remembered);
    result.addAll(routedFirstNets);
    return result;
  }

  protected RoutingJob job;
  int totalItemsRouted;
  boolean fanoutTimedOut;

  /** Time when the routing session started. */
  Random random;

  /** Used to draw the airline of the current routed incomplete. */
  FloatLine airLine;

  /** Initial number of unrouted nets at the start of the routing session. */
  int initialUnroutedCount;

  /** Time when the routing session started. */
  Instant sessionStartTime;

  long lastBoardUpdateTimestamp;
  boolean isOptimizerAutorouter;

  /** Nets whose open connections this router does not try to route. */
  Set<Integer> netsLeftUnrouted = Set.of();

  /** Nets routed as a coupled differential pair during this autorouter session. */
  final Set<Integer> coupledRoutedNets = new TreeSet<>();

  /**
   * Nets of declared coupled differential pairs whose coupled attempt failed and fell back to
   * single-ended routing during this autorouter session.
   */
  final Set<Integer> coupledFallbackNets = new TreeSet<>();

  long profileItemSelectionNanos;
  long profileIntermediateStatisticsNanos;
  long profileBoardStatisticsNanos;
  long profileIncompleteDrcNanos;
  long profileAutorouteItemNanos;
  long profileMazeSearchNanos;
  long profileOptChangedAreaNanos;
  long profileTailRemovalNanos;
  int profileRouteItemCount;
  int profilePlaneItemCount;
  BoardStatistics progressStatistics;
  int progressItemsSinceStatistics;

  /**
   * Erik Gavriluk (freerouting.net): nets that routed at neck width earlier in the pass loop (or
   * had necked traces when the loop started).
   */
  final Set<Integer> neckedRouteNets = new TreeSet<>();

  /**
   * Whether the necked retry may run in the pass loop. It is set once the passes stop improving the
   * board with connections still open (see {@link RouterSettings#neckStagnationPasses}), and stays
   * set: until then a connection that fails at its class width is left to the next pass, whose
   * higher ripup costs resolve congestion, the usual cause of such a failure (discussion #508).
   */
  boolean neckingUnlocked;

  /**
   * Erik Gavriluk (freerouting.net): whether nets in neckedRouteNets route at neck width directly.
   */
  boolean startNecked;

  public int startNeckedRouted;
  public int startNeckedFailed;

  private BallEscapeOrder ballEscapeOrder;
  private boolean ballEscapeOrderFound;

  public BallEscapeOrder getBallEscapeOrder() {
    if (!this.ballEscapeOrderFound) {
      this.ballEscapeOrder =
          BallEscapeOrder.of(
              this.board,
              this.settings.autorouter != null ? this.settings.autorouter.ballEscapeOrder : null);
      this.ballEscapeOrderFound = true;
    }
    return this.ballEscapeOrder;
  }

  /** Why the last pass loop stopped. Null until the loop records a reason. */
  public StopReason lastStopReason;

  /** Board hash after fanout, where the pass loop started. */
  public String passLoopStartHash;

  private java.util.function.Predicate<String> repeatsPassLoop;
  private String strategyName;

  void setStrategyName(String strategyName) {
    this.strategyName = strategyName;
  }

  String getStrategyName() {
    return this.strategyName;
  }

  /** Why {@link #runBatchLoop()} stopped. */
  public enum StopReason {
    COMPLETED,
    MAX_PASSES,
    STAGNATION,
    NO_IMPROVEMENT,
    TIMED_OUT,
    CANCELLED,
    REPEATED
  }

  /**
   * Builds an attempt on a private board and settings. {@code removeUnconnectedVias} stays false
   * for a continuation that must keep the incumbent's fanout vias.
   */
  public static BatchAutorouter createAttempt(
      RoutingJob job, RoutingBoard board, RouterSettings settings, boolean removeUnconnectedVias) {
    int accuracy = settings.tracePullTightAccuracy != null ? settings.tracePullTightAccuracy : 500;
    BatchAutorouter router =
        new BatchAutorouter(
            job.thread,
            board,
            settings,
            removeUnconnectedVias,
            true,
            settings.getStartRipupCosts(),
            accuracy);
    router.job = job;
    return router;
  }

  /** Fanout-only attempts stop when this returns true for the post-fanout board hash. */
  public void setRepeatsPassLoop(java.util.function.Predicate<String> repeatsPassLoop) {
    this.repeatsPassLoop = repeatsPassLoop;
  }

  boolean repeatsEarlierPassLoop(String hash) {
    return hash != null && this.repeatsPassLoop != null && this.repeatsPassLoop.test(hash);
  }

  /** Creates a BatchAutorouter for the given routing job. */
  public BatchAutorouter(RoutingJob job) {
    this(
        job.thread,
        job.board,
        job.routerSettings,
        !job.routerSettings.isFanoutEnabled(),
        true,
        job.routerSettings.getStartRipupCosts(),
        job.routerSettings.tracePullTightAccuracy != null
            ? job.routerSettings.tracePullTightAccuracy
            : 500);
    this.job = job;
  }

  /** Creates a new BatchAutorouter instance. */
  public BatchAutorouter(
      StoppableThread thread,
      RoutingBoard board,
      RouterSettings settings,
      boolean removeUnconnectedVias,
      boolean withPreferredDirections,
      int startRipupCosts,
      int pullTightAccuracy) {
    super(thread, board, settings);

    this.random = new Random(0);

    this.removeUnconnectedVias = removeUnconnectedVias;
    this.preferredDirections = withPreferredDirections;
    if (withPreferredDirections) {
      this.traceCosts = this.settings.getTraceCosts();
    } else {
      // remove preferred direction
      this.traceCosts = new AutorouteControl.ExpansionCostFactor[this.board.getLayerCount()];
      for (int i = 0; i < this.traceCosts.length; i++) {
        double currentMinCost = this.settings.getPreferredDirectionTraceCosts(i);
        this.traceCosts[i] =
            new AutorouteControl.ExpansionCostFactor(currentMinCost, currentMinCost);
      }
    }

    this.startRipupCosts = startRipupCosts;
    this.tracePullTightAccuracy = pullTightAccuracy;
    this.neckingUnlocked = settings.getNeckStagnationPasses() == 0;
    this.startNecked =
        settings.autorouter == null
            || settings.autorouter.startNecked == null
            || settings.autorouter.startNecked;
    // Also read by the optimizer, which has start_necked off but necks only the nets found here.
    if (board != null) {
      app.freerouting.rules.AreaTraceRules.follow(board);
      addNeckedNets(board, board.getTraces(), neckedRouteNets);
    }
    this.connectionRouter = new AutorouteConnectionRouter(this);
    this.passRunner = new AutoroutePassRunner(this);
    this.batchLoop = new AutorouteBatchLoop(this);
    BallEscapeOrder.checkMode(
        this.settings.autorouter != null ? this.settings.autorouter.ballEscapeOrder : null);
  }

  /**
   * Adds to {@code result} the net of every trace among {@code items} that is narrower than its net
   * class width on its layer.
   */
  static void addNeckedNets(
      RoutingBoard board, Collection<? extends Item> items, Set<Integer> result) {
    for (Item item : items) {
      if (item instanceof Trace trace
          && trace.netCount() == 1
          && board.rules.nets.get(trace.getNetNumber(0)) != null
          && trace.getHalfWidth()
              < board.rules.getTraceHalfWidth(trace.getNetNumber(0), trace.getLayer())) {
        result.add(trace.getNetNumber(0));
      }
    }
  }

  static boolean isBenchmarkProfileEnabled() {
    return BENCHMARK_PROFILE_ENABLED;
  }

  boolean isRemoveUnconnectedVias() {
    return this.removeUnconnectedVias;
  }

  AutorouteControl.ExpansionCostFactor[] getTraceCosts() {
    return this.traceCosts;
  }

  int getStartRipupCosts() {
    return this.startRipupCosts;
  }

  int getTracePullTightAccuracy() {
    return this.tracePullTightAccuracy;
  }

  void addProfileMazeSearchNanos(long elapsedNanos) {
    this.profileMazeSearchNanos += elapsedNanos;
  }

  void addProfileOptChangedAreaNanos(long elapsedNanos) {
    this.profileOptChangedAreaNanos += elapsedNanos;
  }

  void setAirLine(FloatLine airLine) {
    this.airLine = airLine;
  }

  void resetPassProfile() {
    this.profileItemSelectionNanos = 0;
    this.profileIntermediateStatisticsNanos = 0;
    this.profileBoardStatisticsNanos = 0;
    this.profileIncompleteDrcNanos = 0;
    this.profileAutorouteItemNanos = 0;
    this.profileMazeSearchNanos = 0;
    this.profileOptChangedAreaNanos = 0;
    this.profileTailRemovalNanos = 0;
    this.profileRouteItemCount = 0;
    this.profilePlaneItemCount = 0;
  }

  void logBenchmarkProfile(int passNo) {
    if (!BENCHMARK_PROFILE_ENABLED) {
      return;
    }
    FRLogger.info(
        "BENCHMARK_PROFILE pass="
            + passNo
            + ", items="
            + this.profileRouteItemCount
            + ", plane_items="
            + this.profilePlaneItemCount
            + ", selection_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileItemSelectionNanos)
            + ", autoroute_item_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileAutorouteItemNanos)
            + ", maze_search_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileMazeSearchNanos)
            + ", opt_changed_area_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileOptChangedAreaNanos)
            + ", tail_removal_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileTailRemovalNanos)
            + ", statistics_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileIntermediateStatisticsNanos)
            + ", board_statistics_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileBoardStatisticsNanos)
            + ", incomplete_drc_ms="
            + AutorouteRuntimeMetrics.nanosToMillis(this.profileIncompleteDrcNanos));
  }

  /**
   * Auto-routes ripup passes until the board is completed or the auto-router is stopped by the
   * user, or if maxPassCount is exceeded. Is currently used in the optimize via batch pass. The
   * open connections of netsLeftUnrouted are not routed. Returns the number of passes to complete
   * the board or maxPassCount + 1, if the board is not completed.
   */
  public static int autoroutePassesForOptimizingItem(
      RoutingJob job,
      int maxPassCount,
      int ripupCosts,
      int tracePullTightAccuracy,
      boolean withPreferredDirections,
      RoutingBoard updatedRoutingBoard,
      RouterSettings routerSettings,
      Set<Integer> netsLeftUnrouted,
      Set<Integer> rippedNeckedNets) {
    BatchAutorouter routerInstance =
        new BatchAutorouter(
            job.thread,
            updatedRoutingBoard,
            routerSettings,
            true,
            withPreferredDirections,
            ripupCosts,
            tracePullTightAccuracy);
    routerInstance.job = job;
    routerInstance.isOptimizerAutorouter = true;
    routerInstance.startNecked = false;
    routerInstance.netsLeftUnrouted = netsLeftUnrouted;
    // The optimizer ripped its item before this router read the board: a net whose only necked
    // traces were ripped is necked all the same.
    routerInstance.neckedRouteNets.addAll(rippedNeckedNets);

    boolean stillUnroutedItems = true;
    int currentPassNo = 1;
    while (stillUnroutedItems
        && !job.thread.isStopAutoRouterRequested()
        && currentPassNo <= maxPassCount) {
      stillUnroutedItems = routerInstance.autoroutePass(currentPassNo);
      if (stillUnroutedItems
          && !job.thread.isStopAutoRouterRequested()
          && updatedRoutingBoard == null) {}
      ++currentPassNo;
    }
    routerInstance.removeTails(Item.StopConnectionOption.NONE);
    if (!stillUnroutedItems) {
      --currentPassNo;
    }
    return currentPassNo;
  }

  static Point[] getImpactedPoints(Item item) {
    if (item instanceof Trace trace) {
      return new Point[] {trace.firstCorner(), trace.lastCorner()};
    }
    if (item instanceof Via via) {
      return new Point[] {via.getCenter()};
    }
    if (item instanceof Pin pin) {
      return new Point[] {pin.getCenter()};
    }
    if (item instanceof DrillItem drillItem) {
      return new Point[] {drillItem.getCenter()};
    }
    return new Point[0];
  }

  /**
   * Strict-DRC enforcement: if any trace/via inserted by the connection that just routed (item id
   * above {@code maxItemIdBefore}) carries a clearance violation, rip the whole set of new items
   * and report the connection FAILED, so the pass counts it as not routed and later passes (higher
   * ripup costs) retry it. Returns null when the connection is clean and may be kept.
   */
  public static AutorouteAttemptResult enforceStrictDrc(
      app.freerouting.board.facade.RoutingBoard board, int routeNetNo, int maxItemIdBefore) {
    List<Item> newItems = new ArrayList<>();
    boolean hasViolation = false;
    for (Item currentItem : board.getConnectableItems(routeNetNo)) {
      if (currentItem.getId() <= maxItemIdBefore
          || !(currentItem instanceof Trace
              || currentItem instanceof app.freerouting.board.model.items.Via)) {
        continue;
      }
      newItems.add(currentItem);
      if (!hasViolation && !currentItem.clearanceViolations().isEmpty()) {
        hasViolation = true;
      }
    }
    if (!hasViolation) {
      return null;
    }
    board.removeItems(newItems);
    return new AutorouteAttemptResult(
        AutorouteAttemptState.FAILED,
        "strict_drc: connection ripped because "
            + newItems.size()
            + " new item(s) included clearance violations",
        new FailureReason(
            FailureReason.FailureType.STRICT_DRC_REJECTED,
            "The routed connection was ripped because "
                + newItems.size()
                + " new item(s) included clearance violations."));
  }

  public boolean isFanoutTimedOut() {
    return this.fanoutTimedOut;
  }

  boolean shouldFireBoardUpdate() {
    long currentTime = System.currentTimeMillis();
    if (currentTime - lastBoardUpdateTimestamp
        > 250) { // Limit updates to 4 times per second (250ms)
      lastBoardUpdateTimestamp = currentTime;
      return true;
    }
    return false;
  }

  List<Item> getAutorouteItems(RoutingBoard board) {
    // Reuse instance collections to reduce memory allocation
    reusableAutorouteItemList.clear();
    reusablePlaneItemList.clear();
    reusableSignalItemList.clear();
    reusableHandledItems.clear();
    List<Item> autorouteItemList = reusableAutorouteItemList;
    Set<Item> handledItems = reusableHandledItems;
    Map<Integer, NetPlanes> planesByNet = new HashMap<>();
    Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
    for (; ; ) {
      UndoableObjects.Storable currentObject = board.itemList.readObject(it);
      if (currentObject == null) {
        break;
      }
      if (currentObject instanceof Connectable && currentObject instanceof Item currentItem) {
        // This is a connectable item, like PolylineTrace or Pin
        if (!currentItem.isRoutable()) {
          if (!handledItems.contains(currentItem)) {

            boolean needsRouting = false;
            boolean hasPlaneNet = false;
            String queuedNetName = null;
            int queuedConnected = 0;
            int queuedTotal = 0;

            // Let's go through all nets of this item
            for (int i = 0; i < currentItem.netCount(); i++) {
              int currentNetNumber = currentItem.getNetNumber(i);
              if (netsLeftUnrouted.contains(currentNetNumber)) {
                continue;
              }
              Set<Item> connectedSet = currentItem.getConnectedSet(currentNetNumber);
              for (Item currentConnectedItem : connectedSet) {
                if (currentConnectedItem.netCount() <= 1) {
                  handledItems.add(currentConnectedItem);
                }
              }
              int netItemCount = board.connectableItemCount(currentNetNumber);

              // If the item is not connected to all other items of the net, we add it to the
              // auto-router's to-do list
              if ((connectedSet.size() < netItemCount) && (!currentItem.hasIgnoredNets())) {
                Net net = board.rules.nets.get(currentNetNumber);
                boolean isPlane = net != null && net.containsPlane();
                if (isPlane) {
                  if (coversAllPlanesOfNet(connectedSet, planesByNet, board, currentNetNumber)) {
                    continue;
                  }
                  hasPlaneNet = true;
                }
                needsRouting = true;
                if (queuedNetName == null) {
                  queuedNetName = net != null ? net.name : "net#" + currentNetNumber;
                  queuedConnected = connectedSet.size();
                  queuedTotal = netItemCount;
                }
              }
            }

            if (needsRouting) {
              if (hasPlaneNet) {
                reusablePlaneItemList.add(currentItem);
              } else {
                reusableSignalItemList.add(currentItem);
              }
              FRLogger.debug(
                  "Queuing item for routing: "
                      + currentItem.getClass().getSimpleName()
                      + " on net '"
                      + queuedNetName
                      + "' (connected: "
                      + queuedConnected
                      + "/"
                      + queuedTotal
                      + ", plane: "
                      + hasPlaneNet
                      + ")");
            }
          }
        }
      }
    }
    // Route power plane-nets first: placing short stubs and vias early leaves escape
    // corridors open around pads and prevents signal traces from blocking via placement.
    autorouteItemList.addAll(reusablePlaneItemList);
    autorouteItemList.addAll(reusableSignalItemList);
    return autorouteItemList;
  }

  /**
   * The unfractured planes of a net, those of them that a pin of the net reaches, and one
   * representative pin per pin-bearing island of any fractured planes of the net.
   */
  record NetPlanes(
      List<ConductionArea> all, List<ConductionArea> withPins, List<Pin> fracturedIslandPins) {}

  /**
   * Returns true if the connected set reaches an unfractured plane of the net and contains every
   * unfractured plane of that net that a pin reaches, as well as every pin-bearing island of any
   * fractured planes of that net. A net can have several disjoint planes: an item on one of them
   * still needs routing to the pins on the others. A floating plane fragment (no pin of the net
   * reaches it) needs no connection, and an item on such fragments only is not routed. The planes
   * of each net are collected once per call of {@link #getAutorouteItems}, so each item costs one
   * membership test per plane/island.
   */
  static boolean coversAllPlanesOfNet(
      Set<Item> connectedSet, Map<Integer, NetPlanes> planesByNet, RoutingBoard board, int netNo) {
    NetPlanes planes =
        planesByNet.computeIfAbsent(
            netNo,
            n -> {
              List<ConductionArea> all = new ArrayList<>();
              List<ConductionArea> withPins = new ArrayList<>();
              List<Pin> fracturedIslandPins = new ArrayList<>();
              for (ConductionArea ca : board.getConductionAreas()) {
                if (ca.containsNet(n)) {
                  if (!ca.isFractured()) {
                    all.add(ca);
                    if (ca.reachesPinOfNet(n)) {
                      withPins.add(ca);
                    }
                  } else {
                    ca.collectPinsOnFracturedIslands(fracturedIslandPins);
                  }
                }
              }
              return new NetPlanes(all, withPins, fracturedIslandPins);
            });
    boolean onPlane = false;
    for (ConductionArea plane : planes.all()) {
      if (connectedSet.contains(plane)) {
        onPlane = true;
        break;
      }
    }
    if (!onPlane) {
      return false;
    }
    int reached = 0;
    for (ConductionArea plane : planes.withPins()) {
      if (connectedSet.contains(plane)) {
        reached++;
      }
    }
    if (reached == 0) {
      // the item is on floating unfractured fragments only, which nothing needs
      return true;
    }
    if (reached < planes.withPins().size()) {
      return false;
    }
    for (Pin pin : planes.fracturedIslandPins()) {
      if (!connectedSet.contains(pin)) {
        return false;
      }
    }
    return true;
  }

  /** Returns true if the given item belongs to at least one net with containsPlane = true. */
  boolean isPlaneItem(Item item, RoutingBoard board) {
    if (item == null || board == null) {
      return false;
    }
    for (int i = 0; i < item.netCount(); i++) {
      Net net = board.rules.nets.get(item.getNetNumber(i));
      if (net != null && net.containsPlane()) {
        return true;
      }
    }
    return false;
  }

  /**
   * Auto-routes one ripup pass of all items of the board. Returns false, if the board is already
   * completely routed.
   */
  boolean autoroutePass(int passNo) {
    return passRunner.runSingleThread(passNo);
  }

  void resetAntiOscillationState() {
    if (this.passRunner != null) {
      this.passRunner.resetAntiOscillationState();
    }
  }

  @Override
  public String getId() {
    return "freerouting-router";
  }

  @Override
  public String getName() {
    return "Freerouting Auto-router";
  }

  @Override
  public String getVersion() {
    return "1.0";
  }

  @Override
  public String getDescription() {
    return "Freerouting Auto-router v1.0";
  }

  /**
   * Builds a human-readable summary of all unrouted connections on the current board, grouped by
   * net. For each unrouted connection the component and pin names of both endpoints are listed so
   * that the user can identify exactly which connections are missing and address them in their
   * design.
   *
   * <p>Example output:
   *
   * <pre>
   *   Net 'GND' (1 unrouted connection):
   *     - J2-A1  ->  U1-1
   *   Net '/MIPI_CSI_D0_N' (1 unrouted connection):
   *     - J2-A2  ->  U1-2
   * </pre>
   *
   * @return a formatted, multi-line string describing every unrouted airline
   */
  @Override
  public NamedAlgorithmType getType() {
    return NamedAlgorithmType.ROUTER;
  }

  /** Returns the initial number of unrouted nets at the start of the routing session. */
  public int getInitialUnroutedCount() {
    return this.initialUnroutedCount;
  }

  /** Returns the time when the routing session started. */
  public Instant getSessionStartTime() {
    return this.sessionStartTime;
  }

  /**
   * Autoroutes ripup passes until the board is completed or the autorouter is stopped by the user.
   * Returns true if the board is completed.
   */
  public boolean runBatchLoop() {
    this.board.awaitPostLoad();
    return batchLoop.run();
  }

  String buildUnroutedConnectionsReport() {
    return AutorouteUnroutedReport.build(this.board);
  }

  void removeTails(Item.StopConnectionOption stopConnectionOption) {
    final long tailRemovalStart = BENCHMARK_PROFILE_ENABLED ? System.nanoTime() : 0;
    board.startMarkingChangedArea();
    board.removeTraceTails(-1, stopConnectionOption);
    long pullTightStart = BENCHMARK_PROFILE_ENABLED ? System.nanoTime() : 0;
    board.optChangedArea(
        new int[0], null, this.tracePullTightAccuracy, this.traceCosts, this.thread);
    if (BENCHMARK_PROFILE_ENABLED) {
      this.profileTailRemovalNanos += System.nanoTime() - tailRemovalStart;
      this.profileOptChangedAreaNanos += System.nanoTime() - pullTightStart;
    }
  }

  long probeSearchSteps = Long.MAX_VALUE;

  /**
   * Routes one connection for a short routing pass of layout placement, with a fixed limit on
   * search steps.
   */
  public AutorouteAttemptResult probeConnection(Item item, int routeNetNo, long maxSearchSteps) {
    this.probeSearchSteps = maxSearchSteps;
    return autorouteItem(
        item, routeNetNo, new java.util.TreeSet<>(), new java.util.LinkedHashMap<>(), 1);
  }

  // Tries to route an item on a specific net. Returns true, if the item is
  // routed.
  AutorouteAttemptResult autorouteItem(
      Item item,
      int routeNetNo,
      SortedSet<Item> rippedItemList,
      Map<Item, Integer> ripupCosts,
      int ripupPassNo) {
    return connectionRouter.route(item, routeNetNo, rippedItemList, ripupCosts, ripupPassNo);
  }

  /**
   * Returns the airline of the current autorouted connection, or null if no such airline exists.
   */
  public FloatLine getAirLine() {
    if (this.airLine == null) {
      return null;
    }
    if (this.airLine.a == null || this.airLine.b == null) {
      return null;
    }
    return this.airLine;
  }

  int calculateIncompleteCount(RoutingBoard board) {
    return calculateIncompleteCount(board, null);
  }

  /**
   * Counts incomplete connections once. When {@code incompleteNets} is non-null, also records every
   * net that still has an incomplete connection from that same scan.
   */
  int calculateIncompleteCount(RoutingBoard board, Set<Integer> incompleteNets) {
    long drcStart = BENCHMARK_PROFILE_ENABLED ? System.nanoTime() : 0;
    int incompleteCount = board.routingLedger().incompleteCount();
    if (BENCHMARK_PROFILE_ENABLED) {
      this.profileIncompleteDrcNanos += System.nanoTime() - drcStart;
    }
    if (incompleteNets != null) {
      incompleteNets.addAll(board.routingLedger().incompleteNetNumbers());
    }
    return incompleteCount;
  }

  public boolean isStartNecked() {
    return startNecked;
  }

  public void setStartNecked(boolean startNecked) {
    this.startNecked = startNecked;
  }

  public Set<Integer> getNeckedRouteNets() {
    return neckedRouteNets;
  }

  public int getStartNeckedRouted() {
    return startNeckedRouted;
  }

  public int getStartNeckedFailed() {
    return startNeckedFailed;
  }
}
