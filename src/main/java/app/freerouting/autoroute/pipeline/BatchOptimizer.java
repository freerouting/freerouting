package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.ItemRouteResult;
import app.freerouting.autoroute.ItemSelectionStrategy;
import app.freerouting.autoroute.events.TaskStateChangedEvent;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.optimize.StepSlider;
import app.freerouting.board.optimize.ViaNudger;
import app.freerouting.core.ProgressThrottler;
import app.freerouting.core.RouterCounters;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.settings.FeatureFlagsSettings;
import app.freerouting.settings.OptimizerPatience;
import app.freerouting.settings.OptimizerSettings;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Optimizes the routed connections of a board after auto-routing, using a deterministic thread pool
 * pipeline.
 */
public final class BatchOptimizer extends NamedAlgorithm {

  private CandidateTaskFactory candidateTaskFactory;

  protected final ProgressThrottler progressThrottler = new ProgressThrottler(1000);
  protected ReadSortedRouteItems sortedRouteItems;
  // In the first passes the ripup costs are increased for better performance.
  protected boolean useIncreasedRipupCosts;
  // The minimum cumulative trace length that was reached during the optimization
  protected double minCumulativeTraceLength = 0.0;
  protected RoutingJob job;
  protected int totalItemsOptimized;

  /** Returns the total number of candidate items evaluated by this optimizer run. */
  public int getTotalItemsOptimized() {
    return this.totalItemsOptimized;
  }

  /**
   * Whether the next pass of this optimizer run would still use the increased ripup costs of the
   * start; after the run, whether it ended without a pass with the normal ripup costs.
   */
  public boolean usesIncreasedRipupCosts() {
    return this.useIncreasedRipupCosts;
  }

  protected Long deadlineMs;
  protected boolean isTimedOut;
  protected RoutingBoard bestBoard;
  protected float bestScore;
  protected int bestIncompleteCount;
  protected int bestClearanceViolationCount;
  protected final Map<Integer, ItemRouteResult> resultMap = new HashMap<>();
  protected final AtomicLong workerCpuNanos = new AtomicLong(0);
  protected final AtomicLong workerAllocBytes = new AtomicLong(0);
  protected volatile FloatPoint currentPosition = null;
  private final ThreadLocal<WorkerBoardState> workerBoardStates =
      ThreadLocal.withInitial(WorkerBoardState::new);

  /**
   * Creates a new instance of BatchOptimizer, which is used to optimize the board.
   *
   * @param job the routing job to optimize.
   */
  public BatchOptimizer(RoutingJob job) {
    super(job.thread, job.board, job.routerSettings);
    this.job = job;
  }

  /** Creates the canonical optimizer for a routing job. */
  public static BatchOptimizer create(RoutingJob job) {
    BatchOptimizer optimizer = new BatchOptimizer(job);
    normalizeAlgorithm(job, optimizer);
    return optimizer;
  }

  /** Creates the optimizer used by headless jobs. */
  public static BatchOptimizer createForHeadless(RoutingJob job) {
    return create(job);
  }

  /** Creates the optimizer used by GUI jobs. */
  public static BatchOptimizer createForGui(RoutingJob job) {
    return create(job);
  }

  private static void normalizeAlgorithm(RoutingJob job, BatchOptimizer optimizer) {
    if (!optimizer.getId().equals(job.routerSettings.optimizer.algorithm)) {
      job.logWarning(
          "The algorithm '"
              + job.routerSettings.optimizer.algorithm
              + "' is not supported by the batch autorouter. The default algorithm '"
              + optimizer.getId()
              + "' will be used instead.");
      job.routerSettings.optimizer.algorithm = optimizer.getId();
    }
  }

  /** Returns true if timed out. */
  public boolean isTimedOut() {
    return this.isTimedOut;
  }

  static boolean containsOnlyUnfixedTraces(Collection<Item> itemList) {
    for (Item currentItem : itemList) {
      if (currentItem.isUserFixed() || !(currentItem instanceof Trace)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Evaluates whether optimization can be safely bypassed before starting the batch loop.
   *
   * @param stats current board statistics
   * @return reason string explaining why optimization is bypassed, or {@code null} if guards pass
   */
  public String evaluatePreFlightGuards(BoardStatistics stats) {
    if (this.settings.optimizer != null
        && Boolean.FALSE.equals(this.settings.optimizer.enablePreflightGuards)) {
      return null;
    }

    float initialScore = stats.getOptimizerScore(this.job.routerSettings);

    // Guard 2: Zero vias and optimal trace length
    if (stats.vias.totalCount == 0) {
      if (initialScore >= 950.0f) {
        return String.format(
            Locale.US,
            "the board has no vias to eliminate and initial optimizer score (%.2f) is already >= 950.00",
            initialScore);
      }
      if (stats.bounds != null
          && stats.bounds.minTraceLengthMm != null
          && stats.bounds.minTraceLengthMm > 0
          && stats.traces.totalLengthMm != null
          && stats.traces.totalLengthMm <= stats.bounds.minTraceLengthMm * 1.05f) {
        return String.format(
            Locale.US,
            "the board has no vias to eliminate and trace length (%.2f mm) is within 5%% of theoretical minimum (%.2f mm)",
            stats.traces.totalLengthMm,
            stats.bounds.minTraceLengthMm);
      }
    }

    // Guard 3: Score ceiling / theoretical optimum
    if (initialScore >= 995.0f) {
      return String.format(
          Locale.US,
          "the initial optimizer score (%.2f) is already at or near theoretical maximum (995.00)",
          initialScore);
    }
    if (stats.bounds != null
        && stats.bounds.minTraceLengthMm != null
        && stats.bounds.minTraceLengthMm > 0
        && stats.traces.totalLengthMm != null
        && stats.traces.totalLengthMm <= stats.bounds.minTraceLengthMm * 1.02f
        && (stats.bounds.minViaCount == null
            || stats.vias.totalCount <= stats.bounds.minViaCount)) {
      return String.format(
          Locale.US,
          "total trace length (%.2f mm) is already within 2%% of the theoretical minimum (%.2f mm)",
          stats.traces.totalLengthMm,
          stats.bounds.minTraceLengthMm);
    }

    // Guard 4: All vias mandatory layer transitions, and nothing left to shorten. Vias that cannot
    // be removed say nothing about the traces: the optimizer also removes detours and loops.
    if (this.board != null
        && stats.bounds != null
        && stats.bounds.minTraceLengthMm != null
        && stats.bounds.minTraceLengthMm > 0
        && stats.traces.totalLengthMm != null
        && stats.traces.totalLengthMm <= stats.bounds.minTraceLengthMm * 1.05f
        && areAllViasMandatoryLayerTransitions(this.board)) {
      return String.format(
          Locale.US,
          "all vias on the board are mandatory layer transitions between SMD pins that cannot be eliminated and trace length (%.2f mm) is within 5%% of theoretical minimum (%.2f mm)",
          stats.traces.totalLengthMm,
          stats.bounds.minTraceLengthMm);
    }

    return null;
  }

  /**
   * Checks if all vias on the board are mandatory layer transitions between SMD pins on different
   * layers, with no alternative routing possible.
   *
   * <p>Fixed vias are skipped, since the optimizer cannot remove them anyway. When every via is
   * fixed, no via has been examined and this returns false: the vias say nothing about whether the
   * traces can still be improved.
   */
  public static boolean areAllViasMandatoryLayerTransitions(RoutingBoard routingBoard) {
    Collection<Via> vias = routingBoard.getVias();
    if (vias.isEmpty()) {
      return false;
    }
    int examinedViaCount = 0;
    for (Via via : vias) {
      if (via.isUserFixed()) {
        continue;
      }
      examinedViaCount++;
      if (via.netCount() == 0) {
        return false;
      }
      int netNo = via.getNetNumber(0);
      Set<Item> connected = via.getConnectedSet(netNo, true);
      List<Pin> smdPins = new ArrayList<>();
      boolean onlySmdPinsAndTraces = true;
      for (Item item : connected) {
        if (item instanceof Pin pin) {
          if (pin.firstLayer() == pin.lastLayer()) {
            smdPins.add(pin);
          } else {
            onlySmdPinsAndTraces = false;
            break;
          }
        } else if (item instanceof Via v) {
          if (v != via) {
            onlySmdPinsAndTraces = false;
            break;
          }
        } else if (!(item instanceof Trace)) {
          onlySmdPinsAndTraces = false;
          break;
        }
      }
      if (!onlySmdPinsAndTraces || smdPins.size() < 2) {
        return false;
      }
      int firstLayer = smdPins.get(0).firstLayer();
      boolean crossesLayers = false;
      for (Pin pin : smdPins) {
        if (pin.firstLayer() != firstLayer) {
          crossesLayers = true;
          break;
        }
      }
      if (!crossesLayers) {
        return false;
      }
    }
    return examinedViaCount > 0;
  }

  /** Optimize the route on the board. */
  public void runBatchLoop() {
    if (this.job != null && this.job.board != null) {
      this.board = this.job.board;
    }
    if (this.thread != null) {
      this.thread.resetStopAutoRouterRequest();
    }

    job.logDebug(
        "Before optimization: Via count: "
            + board.getViaCount()
            + ", trace length: "
            + Math.round(board.cumulativeTraceLength()));

    useIncreasedRipupCosts = true;

    // Capture initial board state for baseline and session summary
    BoardStatistics initialStats = board.getStatistics();
    float initialRouterScore = initialStats.getRouterScore(job.routerSettings);
    float initialOptimizerScore = initialStats.getOptimizerRank(job.routerSettings);
    RoutingResultManifest.PhaseDetail phase = job.resultPhaseMetrics.optimizer;
    phase.before =
        RoutingResultManifest.PhaseSnapshot.fromBoardStatistics(
            initialStats, job.routerSettings, "current");
    phase.before.score = phase.before.optimizerScore;
    int initialIncomplete = initialStats.connections.incompleteCount;
    int initialViolations = initialStats.clearanceViolations.totalCount;

    String bypassReason = evaluatePreFlightGuards(initialStats);
    if (bypassReason != null) {
      job.logInfo("Skipping optimization stage: " + bypassReason + ".");
      long bypassStartNanos = System.nanoTime();
      float bypassCpuStart = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
      float bypassAllocStart = AutorouteRuntimeMetrics.currentThreadAllocatedMb();
      // The guards look at vias and trace length; the steps of a bundle cost neither.
      if (slideSteps()) {
        initialStats = board.getStatistics();
      }
      float bypassCpuEnd = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
      float bypassAllocEnd = AutorouteRuntimeMetrics.currentThreadAllocatedMb();
      phase.durationSeconds = (float) ((System.nanoTime() - bypassStartNanos) / 1e9);
      phase.cpuSeconds =
          (bypassCpuStart >= 0f && bypassCpuEnd >= bypassCpuStart)
              ? bypassCpuEnd - bypassCpuStart
              : 0.0f;
      phase.totalAllocatedGb =
          (bypassAllocStart >= 0f && bypassAllocEnd >= bypassAllocStart)
              ? (bypassAllocEnd - bypassAllocStart) / 1024.0f
              : 0.0f;
      phase.peakHeapMb = AutorouteRuntimeMetrics.currentHeapUsageMb();
      phase.after =
          RoutingResultManifest.PhaseSnapshot.fromBoardStatistics(
              initialStats, job.routerSettings, "current");
      phase.after.score = phase.after.optimizerScore;
      phase.passesCompleted = 0;
      this.fireTaskStateChangedEvent(
          new TaskStateChangedEvent(this, TaskState.FINISHED, 0, this.board.getHash()));
      return;
    }

    this.bestBoard = this.board.deepCopy();
    this.bestScore = initialOptimizerScore;
    this.bestIncompleteCount = initialIncomplete;
    this.bestClearanceViolationCount = initialViolations;

    job.logInfo(
        String.format(
            Locale.US,
            "Optimization stage started on board '%s'. Baseline router score: %.2f, "
                + "optimizer score: %.2f, incomplete connections: %d, "
                + "clearance violations: %d.",
            this.board.getHash(),
            initialRouterScore,
            initialOptimizerScore,
            initialIncomplete,
            initialViolations));

    // Capture start-of-session resource usage baselines
    long sessionStartMs = System.currentTimeMillis();
    final float cpuSecondsStart = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
    final float allocMbStart = AutorouteRuntimeMetrics.currentThreadAllocatedMb();
    float peakHeapMb = AutorouteRuntimeMetrics.currentHeapUsageMb();
    workerCpuNanos.set(0);
    workerAllocBytes.set(0);

    if (this.settings.optimizer != null && this.settings.optimizer.timeoutString != null) {
      Long timeoutSeconds =
          app.freerouting.util.TextManager.parseTimespanString(
              this.settings.optimizer.timeoutString);
      if (timeoutSeconds != null) {
        this.deadlineMs = sessionStartMs + timeoutSeconds * 1000;
      }
    }

    OptimizerPatience patience =
        (this.settings.optimizer != null && this.settings.optimizer.patience != null)
            ? this.settings.optimizer.patience
            : OptimizerPatience.BALANCED;
    float defaultThreshold = patience.getDefaultImprovementThreshold();
    float effectiveImprovementThreshold = defaultThreshold;

    if (this.settings.optimizer != null
        && this.settings.optimizer.optimizationImprovementThreshold != null) {
      float threshold = this.settings.optimizer.optimizationImprovementThreshold;
      if (Float.isNaN(threshold) || Float.isInfinite(threshold) || threshold < 0.0f) {
        job.logWarning(
            String.format(
                Locale.US,
                "Invalid optimizer improvement threshold: %.4f. Resetting to default %.2f%%.",
                threshold,
                defaultThreshold));
        effectiveImprovementThreshold = defaultThreshold;
      } else if (threshold > 0.0f && threshold < 0.1f) {
        float scaled = threshold * 100.0f;
        job.logInfo(
            String.format(
                Locale.US,
                "Optimizer improvement threshold appears to be specified as a fraction (%.4f). "
                    + "Auto-scaling to percentage (%.2f%%).",
                threshold,
                scaled));
        effectiveImprovementThreshold = scaled;
      } else {
        effectiveImprovementThreshold = threshold;
      }
    }

    this.fireTaskStateChangedEvent(
        new TaskStateChangedEvent(this, TaskState.STARTED, 0, this.board.getHash()));

    double scoreImprovement = -1;
    int currentPass = 0;
    int passesWithoutGainInARow = 0;
    while ((this.settings.optimizer.maxPasses == null
            || this.settings.optimizer.maxPasses <= 0
            || currentPass < this.settings.optimizer.maxPasses)
        && (this.settings.optimizer.maxItems == null
            || this.totalItemsOptimized < this.settings.optimizer.maxItems)
        && (!this.thread.isStopRequested())) {
      if (this.deadlineMs != null && System.currentTimeMillis() >= this.deadlineMs) {
        this.isTimedOut = true;
        job.logInfo("Optimizer stage timed out before starting pass #" + (currentPass + 1));
        break;
      }
      ++currentPass;

      float scoreBeforePass = board.getStatistics().getOptimizerRank(job.routerSettings);

      String currentBoardHash = this.board.getHash();
      this.fireTaskStateChangedEvent(
          new TaskStateChangedEvent(this, TaskState.RUNNING, currentPass, currentBoardHash));

      boolean withPreferredDirections = currentPass % 2 != 0; // to create more variations
      optRoutePass(currentPass, withPreferredDirections);
      peakHeapMb = Math.max(peakHeapMb, AutorouteRuntimeMetrics.currentHeapUsageMb());

      if (this.isTimedOut) {
        break;
      }

      BoardStatistics passStats = board.getStatistics();
      float scoreAfterPass = passStats.getOptimizerRank(job.routerSettings);
      String rejectionReason =
          optimizerCandidateRejectionReason(
              this.bestIncompleteCount,
              this.bestClearanceViolationCount,
              this.bestScore,
              passStats,
              scoreAfterPass);
      if (rejectionReason == null) {
        this.bestScore = scoreAfterPass;
        this.bestIncompleteCount = passStats.connections.incompleteCount;
        this.bestClearanceViolationCount = passStats.clearanceViolations.totalCount;
        this.bestBoard = this.board.deepCopy();
      } else {
        job.logInfo(
            String.format(
                Locale.US,
                "Optimizer pass #%d candidate rejected: %s. Restoring incumbent "
                    + "(optimizer score %.2f, incomplete connections: %d, clearance violations: %d).",
                currentPass,
                rejectionReason,
                this.bestScore,
                this.bestIncompleteCount,
                this.bestClearanceViolationCount));
        restoreIncumbentBoard();
      }

      float effectiveScoreAfterPass = rejectionReason == null ? scoreAfterPass : this.bestScore;
      boolean effectiveConnectionsOpen =
          rejectionReason == null
              ? passStats.connections.incompleteCount > 0
              : this.bestIncompleteCount > 0;
      StopRuleView stopRuleView =
          stopRuleScores(scoreBeforePass, effectiveScoreAfterPass, effectiveConnectionsOpen);
      double passImprovementPercent = scoreImprovementPercent(scoreBeforePass, scoreAfterPass);
      String passOutcome =
          scoreAfterPass > scoreBeforePass
              ? "IMPROVED"
              : (scoreAfterPass < scoreBeforePass ? "REGRESSED" : "UNCHANGED");
      String passImprovementPercentStr =
          String.format(Locale.US, "%.4f%%", passImprovementPercent)
              + (scoreBeforePass > 0 ? "" : " of the excess");
      job.logInfo(
          String.format(
              Locale.US,
              "Optimizer pass #%d: optimizer score %.2f -> %.2f (%s, %s), router score: %.2f, "
                  + "incomplete connections: %d, clearance violations: %d.",
              currentPass,
              scoreBeforePass,
              scoreAfterPass,
              passOutcome,
              passImprovementPercentStr,
              passStats.getRouterScore(job.routerSettings),
              passStats.connections.incompleteCount,
              passStats.clearanceViolations.totalCount));

      boolean passHadGain = hasPassGain(rejectionReason, scoreBeforePass, scoreAfterPass);

      if (this.useIncreasedRipupCosts && !passHadGain) {
        ++passesWithoutGainInARow;
        this.useIncreasedRipupCosts =
            increasedRipupCostsAfterPassWithoutGain(job.routerSettings.optimizer);
        // Keep the optimizer going: with normal ripup costs, or with the increased ones and the
        // other preferred directions of the next pass. With the increased costs kept, a second
        // pass in a row without gain has tried both directions from the same incumbent: the next
        // passes would only repeat them, so the stop rule applies.
        if (shouldStopAfterConsecutivePassesWithoutGain(
            job.routerSettings.optimizer, passesWithoutGainInARow)) {
          job.logInfo(
              String.format(
                  Locale.US,
                  "Stopping optimizer after %d consecutive passes without gain with increased ripup costs.",
                  passesWithoutGainInARow));
          break;
        }
        if (!this.useIncreasedRipupCosts) {
          // The next passes use the normal ripup costs: they start their own count.
          passesWithoutGainInARow = 0;
        }
        scoreImprovement = -1;
      } else if (!passHadGain) {
        ++passesWithoutGainInARow;
        // A pass without gain restarts from the same incumbent, with the same ripup costs: only
        // the preferred directions, which alternate, tell it apart from the pass before. After a
        // second pass in a row without gain, both have been tried, and the next passes would
        // only repeat them. A threshold above zero stops on the first one; a threshold of zero
        // (optimizer.patience=exhaustive) never does, and the optimizer would cycle until its
        // timeout or max_passes.
        if (stopAfterPassesWithoutGainWithNormalRipupCosts(passesWithoutGainInARow)) {
          job.logInfo(
              String.format(
                  Locale.US,
                  "Stopping optimizer after %d consecutive passes without gain with normal ripup costs.",
                  passesWithoutGainInARow));
          break;
        }
        scoreImprovement = stopRuleView.percent();
      } else {
        passesWithoutGainInARow = 0;
        scoreImprovement = stopRuleView.percent();
      }

      if (scoreImprovement != -1
          && effectiveImprovementThreshold > 0.0f
          && scoreImprovement < effectiveImprovementThreshold) {
        if (continueWithNormalRipupCostsBelowThreshold(
            job.routerSettings.optimizer, this.useIncreasedRipupCosts)) {
          // The increased ripup costs only let the pass reroute few items: a small gain says
          // that they have run their course, not that the board is done. Go on with the normal
          // ripup costs, as after a pass without gain, and let the threshold judge those passes.
          job.logInfo(
              String.format(
                  Locale.US,
                  "Optimizer pass #%d with increased ripup costs improved by %.4f%%, below the "
                      + "threshold (%.2f%%): going on with normal ripup costs.",
                  currentPass,
                  scoreImprovement,
                  effectiveImprovementThreshold));
          this.useIncreasedRipupCosts = false;
          continue;
        }
        job.logInfo(
            String.format(
                Locale.US,
                "Stopping optimizer because the improvement in this pass (%.4f%%) is below "
                    + "the threshold (%.2f%%).",
                scoreImprovement,
                effectiveImprovementThreshold));
        break;
      }
    }

    this.currentPosition = null;

    // Restore best board achieved if final state regressed below best score or added
    // violations/opens
    BoardStatistics endStats = this.board.getStatistics();
    float finalBoardScore = endStats.getOptimizerRank(job.routerSettings);
    int finalIncomplete = endStats.connections.incompleteCount;
    int finalViolations = endStats.clearanceViolations.totalCount;

    boolean regressed =
        finalBoardRegressed(
            this.bestScore,
            this.bestIncompleteCount,
            this.bestClearanceViolationCount,
            finalBoardScore,
            finalIncomplete,
            finalViolations);

    if (regressed && this.bestBoard != null) {
      job.logInfo(
          String.format(
              Locale.US,
              "Restoring best board achieved (score %.2f vs final %.2f, incomplete connections %d vs %d, clearance violations %d vs %d).",
              this.bestScore,
              finalBoardScore,
              this.bestIncompleteCount,
              finalIncomplete,
              this.bestClearanceViolationCount,
              finalViolations));
      restoreIncumbentBoard();
    }
    this.bestBoard = null;

    nudgeVias();
    slideSteps();

    this.fireTaskStateChangedEvent(
        new TaskStateChangedEvent(this, TaskState.FINISHED, currentPass, this.board.getHash()));

    // Session summary
    double sessionDurationSeconds = (System.currentTimeMillis() - sessionStartMs) / 1000.0;
    float cpuSecondsEnd = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
    float allocMbEnd = AutorouteRuntimeMetrics.currentThreadAllocatedMb();
    boolean cpuSupported = cpuSecondsStart >= 0f && cpuSecondsEnd >= cpuSecondsStart;
    boolean allocSupported = allocMbStart >= 0f && allocMbEnd >= allocMbStart;
    float cpuSecondsMain = cpuSupported ? cpuSecondsEnd - cpuSecondsStart : 0f;
    float allocMbMain = allocSupported ? allocMbEnd - allocMbStart : 0f;
    long workerCpu = workerCpuNanos.get();
    long workerAlloc = workerAllocBytes.get();
    float cpuSecondsUsed = cpuSecondsMain + (workerCpu / 1_000_000_000.0f);
    float allocMbUsed = allocMbMain + (workerAlloc / (1024.0f * 1024.0f));
    peakHeapMb = Math.max(peakHeapMb, AutorouteRuntimeMetrics.currentHeapUsageMb());
    phase.durationSeconds = (float) sessionDurationSeconds;
    phase.cpuSeconds = cpuSecondsUsed;
    phase.totalAllocatedGb = allocMbUsed / 1024.0f;
    phase.peakHeapMb = peakHeapMb;

    BoardStatistics finalStats = new BoardStatistics(this.board);
    float finalRouterScore = finalStats.getRouterScore(job.routerSettings);
    float finalOptimizerScore = finalStats.getOptimizerScore(job.routerSettings);
    phase.after =
        RoutingResultManifest.PhaseSnapshot.fromBoardStatistics(
            finalStats, job.routerSettings, "current");
    phase.after.score = phase.after.optimizerScore;
    phase.passesCompleted = currentPass;
    String completionStatus =
        this.isTimedOut
            ? "completed with timeout:"
            : (this.thread.isStopRequested() ? "interrupted:" : "completed:");
    String cpuSummary =
        AutorouteRuntimeMetrics.formatOptionalMetric(
            (!cpuSupported && workerCpu == 0L) ? -1f : cpuSecondsUsed, "%.2f");
    String allocSummary =
        AutorouteRuntimeMetrics.formatOptionalMetric(
            (!allocSupported && workerAlloc == 0L) ? -1f : allocMbUsed / 1024.0f, "%.2f");
    job.logInfo(
        String.format(
            Locale.US,
            "Optimization stage %s. Baseline router score: %.2f, baseline optimizer score: %.2f, "
                + "final router score: %.2f, final optimizer score: %.2f, completed in %.2f "
                + "seconds, using %s total CPU seconds, %s GB total allocated, and %.1f MB "
                + "peak heap usage.",
            completionStatus,
            initialRouterScore,
            initialOptimizerScore,
            finalRouterScore,
            finalOptimizerScore,
            sessionDurationSeconds,
            cpuSummary,
            allocSummary,
            peakHeapMb));
  }

  /** Whether the optimizer ends with the via nudge pass: {@code optimizer.via_nudge_enabled}. */
  static boolean viaNudgeEnabled(OptimizerSettings optimizerSettings) {
    return optimizerSettings != null && Boolean.TRUE.equals(optimizerSettings.viaNudgeEnabled);
  }

  /**
   * After the last pass, moves vias where that shortens or straightens the traces of the board as a
   * whole. Not done on a job that was stopped or timed out: the pass has no partial result worth
   * more than the board it started from.
   */
  private void nudgeVias() {
    if (!viaNudgeEnabled(job.routerSettings.optimizer)
        || this.isTimedOut
        || this.thread.isStopRequested()) {
      return;
    }
    long startNanos = System.nanoTime();
    float cpuStart = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
    ViaNudger.Result result =
        ViaNudger.run(this.board, job.routerSettings.tracePullTightAccuracy, this.thread);
    double toMm = this.board.communication.getResolution(Unit.MM);
    job.logInfo(
        String.format(
            Locale.US,
            "Via nudge: %d of %d tried moves kept in %d passes, trace length %.2f -> %.2f mm, "
                + "bends %d -> %d, vias %d -> %d, incomplete connections %d -> %d, "
                + "clearance violations %d -> %d, in %.2f seconds using %.2f CPU seconds.",
            result.acceptedMoves(),
            result.triedMoves(),
            result.passes(),
            result.lengthBefore() / toMm,
            result.lengthAfter() / toMm,
            result.bendsBefore(),
            result.bendsAfter(),
            result.viasBefore(),
            result.viasAfter(),
            result.incompleteBefore(),
            result.incompleteAfter(),
            result.violationsBefore(),
            result.violationsAfter(),
            (System.nanoTime() - startNanos) / 1e9,
            AutorouteRuntimeMetrics.currentThreadCpuSeconds() - cpuStart));
    if (result.acceptedMoves() > 0) {
      this.fireBoardUpdatedEvent(new BoardStatistics(this.board), null, this.board);
    }
  }

  /** Whether the optimizer ends with the step slide pass: {@code optimizer.step_slide_enabled}. */
  static boolean stepSlideEnabled(OptimizerSettings optimizerSettings) {
    return optimizerSettings == null || !Boolean.FALSE.equals(optimizerSettings.stepSlideEnabled);
  }

  /**
   * Slides the steps of the traces, with shoving, where that shortens or straightens the traces of
   * the board as a whole (issue #1161). Not done on a job that was stopped or timed out: the pass
   * has no partial result worth more than the board it started from. Returns whether the board
   * changed.
   */
  private boolean slideSteps() {
    if (!stepSlideEnabled(job.routerSettings.optimizer)
        || this.isTimedOut
        || this.thread.isStopRequested()) {
      return false;
    }
    long startNanos = System.nanoTime();
    float cpuStart = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
    StepSlider.Result result =
        StepSlider.run(this.board, job.routerSettings.tracePullTightAccuracy, this.thread);
    double toMm = this.board.communication.getResolution(Unit.MM);
    job.logInfo(
        String.format(
            Locale.US,
            "Step slide: %d of %d tried moves kept in %d passes, trace length %.2f -> %.2f mm, "
                + "bends %d -> %d, vias %d -> %d, incomplete connections %d -> %d, "
                + "clearance violations %d -> %d, in %.2f seconds using %.2f CPU seconds.",
            result.acceptedMoves(),
            result.triedMoves(),
            result.passes(),
            result.lengthBefore() / toMm,
            result.lengthAfter() / toMm,
            result.bendsBefore(),
            result.bendsAfter(),
            result.viasBefore(),
            result.viasAfter(),
            result.incompleteBefore(),
            result.incompleteAfter(),
            result.violationsBefore(),
            result.violationsAfter(),
            (System.nanoTime() - startNanos) / 1e9,
            AutorouteRuntimeMetrics.currentThreadCpuSeconds() - cpuStart));
    if (result.acceptedMoves() == 0) {
      return false;
    }
    this.fireBoardUpdatedEvent(new BoardStatistics(this.board), null, this.board);
    return true;
  }

  /**
   * Restores a working copy of the incumbent snapshot. The live board is mutated in place by later
   * passes, so assigning {@code this.board = this.bestBoard} would alias and destroy the snapshot.
   */
  private void restoreIncumbentBoard() {
    this.board = this.bestBoard.deepCopy();
    this.job.board = this.board;
    this.fireBoardUpdatedEvent(new BoardStatistics(this.board), null, this.board);
  }

  /**
   * Returns the explicit reason a candidate must be rejected, or {@code null} when it is accepted.
   *
   * <p>Completeness and DRC count are vetoes; optimizer score ranks candidates that pass both
   * vetoes. In particular, a more-complete but uglier candidate is not an automatic win.
   */
  static String optimizerCandidateRejectionReason(
      int incumbentIncompleteCount,
      int incumbentClearanceViolationCount,
      float incumbentOptimizerScore,
      BoardStatistics candidate,
      float candidateOptimizerScore) {
    if (candidate.connections.incompleteCount > incumbentIncompleteCount) {
      return "CONNECTIVITY_REGRESSION";
    }
    if (candidate.clearanceViolations.totalCount > incumbentClearanceViolationCount) {
      return "DRC_COUNT_REGRESSION";
    }
    if (!(candidateOptimizerScore > incumbentOptimizerScore)) {
      return "OPTIMIZER_SCORE_NOT_IMPROVED";
    }
    return null;
  }

  /**
   * Calculates what a pass gained, in percent, for the stop rule's improvement threshold: of the
   * score while it is above zero, and at or below zero ({@link BoardStatistics#getOptimizerRank}),
   * where the score is no base, of the excess the score charges (1,000 less the score).
   */
  public static double scoreImprovementPercent(float before, float after) {
    double fraction =
        before > 0
            ? (double) (after - before) / before
            : (double) (after - before) / (1000.0 - before);
    return fraction * 100.0;
  }

  /** The scores and the gain in percent read by the pass loop's stop rule. */
  public record StopRuleView(float before, float after, double percent) {}

  /**
   * Calculates what the stop rule reads of a pass's scores. Passes are accepted by rank; the stop
   * rule reads the rank too, except on a board with open connections from a score at or below zero,
   * where it reads the score with its floor so an incomplete board does not loop fruitlessly.
   */
  public static StopRuleView stopRuleScores(float before, float after, boolean connectionsOpen) {
    return connectionsOpen && before <= 0
        ? new StopRuleView(0f, Math.max(0f, after), 0.0)
        : new StopRuleView(before, after, scoreImprovementPercent(before, after));
  }

  /**
   * Checks whether the final board at the end of the optimizer regressed compared to the best
   * accepted incumbent board. Replaced if score is lower, or if incomplete connections or clearance
   * violations increased (FR-077).
   */
  public static boolean finalBoardRegressed(
      float bestScore,
      int bestIncomplete,
      int bestViolations,
      float finalScore,
      int finalIncomplete,
      int finalViolations) {
    return finalScore < bestScore
        || finalIncomplete > bestIncomplete
        || finalViolations > bestViolations;
  }

  private List<Integer> prepareCandidateItems() {
    List<Integer> itemIds = new ArrayList<>();
    this.sortedRouteItems = new ReadSortedRouteItems();

    ItemSelectionStrategy strategy =
        this.settings.optimizer != null ? this.settings.optimizer.itemSelectionStrategy : null;
    if (strategy == null) {
      strategy = ItemSelectionStrategy.SEQUENTIAL;
    }

    if (strategy == ItemSelectionStrategy.PRIORITIZED && !resultMap.isEmpty()) {
      List<Integer> nonPrioritized = new ArrayList<>();
      PriorityQueue<ItemRouteResult> pq = new PriorityQueue<>();

      for (Item item = sortedRouteItems.next(); item != null; item = sortedRouteItems.next()) {
        if (FeatureFlagsSettings.isDiffPairRoutingEnabled()
            && this.settings.isCoupledDiffPairRoutingEnabled()
            && isCoupledDiffPairItem(this.job, this.board, item)) {
          continue;
        }
        ItemRouteResult r = resultMap.get(item.getId());
        if (r != null) {
          pq.add(r);
        } else {
          nonPrioritized.add(item.getId());
        }
      }

      while (!pq.isEmpty()) {
        itemIds.add(pq.poll().itemId());
      }
      itemIds.addAll(nonPrioritized);
    } else {
      for (Item item = sortedRouteItems.next(); item != null; item = sortedRouteItems.next()) {
        if (FeatureFlagsSettings.isDiffPairRoutingEnabled()
            && this.settings.isCoupledDiffPairRoutingEnabled()
            && isCoupledDiffPairItem(this.job, this.board, item)) {
          continue;
        }
        itemIds.add(item.getId());
      }
    }

    this.sortedRouteItems = null;
    resultMap.clear();
    return itemIds;
  }

  /**
   * Tries to reduce the number of vias and the trace length of the routed connections. Returns the
   * amount of improvements made in percentage (expressed between 0.0 and 1.0), or -1 if the routing
   * must go on no matter how much it improved.
   */
  protected float optRoutePass(int passNo, boolean withPreferredDirections) {
    BoardStatistics boardStatisticsBefore = board.getStatistics();
    RouterCounters routerCounters = new RouterCounters();
    routerCounters.passCount = passNo;
    progressThrottler.reset();
    this.fireBoardUpdatedEvent(boardStatisticsBefore, routerCounters, this.board);

    this.minCumulativeTraceLength = boardStatisticsBefore.traces.totalWeightedLength;
    List<Integer> candidateItemIds = prepareCandidateItems();

    if (this.settings.optimizer != null
        && this.settings.optimizer.maxItems != null
        && this.settings.optimizer.maxItems > 0) {
      int remaining = this.settings.optimizer.maxItems - this.totalItemsOptimized;
      if (remaining <= 0) {
        job.logInfo(
            "Max items limit reached ("
                + this.settings.optimizer.maxItems
                + "). Stopping optimizer.");
        return 0.0f;
      }
      if (candidateItemIds.size() > remaining) {
        candidateItemIds = new ArrayList<>(candidateItemIds.subList(0, remaining));
      }
    }

    if (candidateItemIds.isEmpty()) {
      return 0.0f;
    }

    int threadPoolSize = Math.max(1, this.settings.getOptimizerMaxThreads());

    String optimizationPassId =
        "BatchOptRoute.opt_route_pass #"
            + passNo
            + " with "
            + candidateItemIds.size()
            + " items, "
            + boardStatisticsBefore.items.viaCount
            + " vias and "
            + "%(,.2f".formatted(boardStatisticsBefore.traces.totalLength)
            + " trace length running on "
            + threadPoolSize
            + " thread(s).";

    FRLogger.traceEntry(optimizationPassId);

    ExecutorService pool =
        Executors.newFixedThreadPool(
            threadPoolSize,
            r -> {
              Thread t = new Thread(r, "batch-optimizer-worker");
              t.setDaemon(true);
              t.setUncaughtExceptionHandler(
                  (t1, e) -> job.logError("Exception in thread pool worker thread: " + t1, e));
              return t;
            });

    CandidateResult winningCandidate = null;
    // A new candidate starts as soon as a thread is free, even while an older and slower
    // candidate is still running, so one slow candidate does not idle the other threads. The
    // results are still read in candidate order, so the winner and the early stop are the same.
    // A result keeps no board, so the results waiting to be read are small: the winner is
    // replayed on a copy of the baseline board at the end of the pass.
    int maxRunning = threadPoolSize * 2;
    int maxUnread = Math.max(threadPoolSize * 64, 128);
    boolean stoppedOrTimedOut = false;
    boolean earlyStopDueToFailures = false;
    int consecutiveFailures = 0;
    OptimizerPatience patience =
        (this.settings.optimizer != null && this.settings.optimizer.patience != null)
            ? this.settings.optimizer.patience
            : OptimizerPatience.BALANCED;
    int maxConsecutiveFailures =
        passNo == 1
            ? (this.settings.optimizer != null
                    && this.settings.optimizer.maxConsecutiveFailuresPass1 != null
                ? this.settings.optimizer.maxConsecutiveFailuresPass1
                : patience.getDefaultMaxConsecutiveFailuresPass1())
            : (this.settings.optimizer != null
                    && this.settings.optimizer.maxConsecutiveFailures != null
                ? this.settings.optimizer.maxConsecutiveFailures
                : patience.getDefaultMaxConsecutiveFailures());

    // The baseline board does not change during the pass: the winner replaces it at the end.
    BoardStatistics.OptimizerMetrics baselineMetrics =
        BoardStatistics.OptimizerMetrics.of(this.board);
    try {
      ArrayDeque<Future<CandidateResult>> futures = new ArrayDeque<>(maxUnread);
      Semaphore completions = new Semaphore(0);
      int nextCandidate = 0;
      while (nextCandidate < candidateItemIds.size() || !futures.isEmpty()) {
        if (this.deadlineMs != null && System.currentTimeMillis() >= this.deadlineMs) {
          job.logInfo("Optimizer stage timed out.");
          this.isTimedOut = true;
          stoppedOrTimedOut = true;
          break;
        }
        if (this.thread != null && this.thread.isStopRequested()) {
          stoppedOrTimedOut = true;
          break;
        }

        int running = 0;
        for (Future<CandidateResult> f : futures) {
          if (!f.isDone()) {
            running++;
          }
        }
        while (running < maxRunning
            && futures.size() < maxUnread
            && nextCandidate < candidateItemIds.size()) {
          FutureTask<CandidateResult> task =
              new FutureTask<>(
                  createCandidateTask(
                      candidateItemIds.get(nextCandidate++),
                      withPreferredDirections,
                      baselineMetrics)) {
                @Override
                protected void done() {
                  completions.release();
                }
              };
          pool.execute(task);
          futures.add(task);
          running++;
        }

        if (!futures.peek().isDone()) {
          // Wait for any candidate to finish, then feed the free threads again.
          try {
            completions.acquire();
          } catch (InterruptedException e) {
            stoppedOrTimedOut = true;
            Thread.currentThread().interrupt();
            break;
          }
          completions.drainPermits();
          continue;
        }

        Future<CandidateResult> future = futures.poll();
        try {
          CandidateResult res = future.get();
          this.totalItemsOptimized++;
          if (res != null) {
            this.workerCpuNanos.addAndGet(res.cpuUsedNanos);
            this.workerAllocBytes.addAndGet(res.allocUsedBytes);
            this.resultMap.put(res.result.itemId(), res.result);

            if (res.itemPosition != null) {
              this.currentPosition = res.itemPosition;
            }

            if (res.result.improved()) {
              consecutiveFailures = 0;
              if (winningCandidate == null || res.result.improvedOver(winningCandidate.result)) {
                winningCandidate = res;
              }
            } else {
              consecutiveFailures++;
              if (maxConsecutiveFailures > 0 && consecutiveFailures >= maxConsecutiveFailures) {
                job.logInfo(
                    String.format(
                        Locale.US,
                        "Stopping optimization pass #%d early after %d consecutive items could "
                            + "not be improved.",
                        passNo,
                        consecutiveFailures));
                earlyStopDueToFailures = true;
                break;
              }
            }
          }
        } catch (InterruptedException e) {
          stoppedOrTimedOut = true;
          Thread.currentThread().interrupt();
          break;
        } catch (ExecutionException e) {
          Throwable cause = e.getCause();
          job.logError("Error in candidate optimization task", cause);
          if (cause instanceof VirtualMachineError fatal) {
            // The heap is already exhausted. Continuing the pass only wedges the process.
            throw fatal;
          }
        }

        if (stoppedOrTimedOut || earlyStopDueToFailures) {
          break;
        }
      }
    } finally {
      pool.shutdownNow();
    }

    float routeImproved = 0.0f;

    if (!stoppedOrTimedOut && winningCandidate != null && winningCandidate.result.improved()) {
      winningCandidate =
          replayWinner(job, winningCandidate, withPreferredDirections, baselineMetrics);
    }
    if (!stoppedOrTimedOut
        && winningCandidate != null
        && winningCandidate.result.improved()
        && winningCandidate.board != null) {
      this.board = winningCandidate.board;
      this.job.board = this.board;
      this.minCumulativeTraceLength = this.board.getStatistics().traces.totalWeightedLength;

      BoardStatistics boardStatisticsAfter = this.board.getStatistics();
      this.fireBoardUpdatedEvent(boardStatisticsAfter, routerCounters, this.board);
      routeImproved = winningCandidate.result.improvementPercentage();
    }

    double routeoptimizerPassDuration = FRLogger.traceExit(optimizationPassId);
    BoardStatistics boardStatisticsAfter = new BoardStatistics(this.board);
    this.fireBoardUpdatedEvent(boardStatisticsAfter, routerCounters, this.board);
    job.logInfo(
        String.format(
            Locale.US,
            "Optimizer pass #%d on board '%s' was completed in %.2f seconds with the score of %s.",
            passNo,
            this.board.getHash(),
            routeoptimizerPassDuration,
            FRLogger.formatScore(
                boardStatisticsAfter.getOptimizerRank(job.routerSettings),
                boardStatisticsAfter.connections.incompleteCount,
                boardStatisticsAfter.clearanceViolations.totalCount)));
    return routeImproved;
  }

  private static boolean isCoupledDiffPairItem(RoutingJob job, RoutingBoard board, Item item) {
    if (board == null
        || board.rules == null
        || board.rules.differentialPairs == null
        || item == null) {
      return false;
    }
    for (int i = 0; i < item.netCount(); i++) {
      int netNo = item.getNetNumber(i);
      if (job != null
          && job.coupledFallbackNets != null
          && job.coupledFallbackNets.contains(netNo)) {
        continue;
      }
      DifferentialPair pair = board.rules.differentialPairs.findForNet(netNo);
      if (pair != null
          && pair.hasCoupledSpacing()
          && AutorouteConnectionRouter.isPairCoupledOnSameSignalLayer(board, pair)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Try to improve the route by re-routing the connections containing item.
   *
   * @param item the item to be re-routed
   * @param withPreferredDirections if true, the preferred directions are used for the traces
   */
  protected ItemRouteResult optRouteItem(Item item, boolean withPreferredDirections) {
    if (!(item.board instanceof RoutingBoard routingBoard)) {
      job.logWarning("The item to be optimized is not on a RoutingBoard.");
      return new ItemRouteResult(item.getId());
    }

    double baseline =
        this.minCumulativeTraceLength > 0
            ? this.minCumulativeTraceLength
            : routingBoard.getStatistics().traces.totalWeightedLength;

    return optRouteItemOnBoard(
        job,
        routingBoard,
        item,
        baseline,
        withPreferredDirections,
        this.useIncreasedRipupCosts,
        this.thread,
        this.deadlineMs);
  }

  static ItemRouteResult optRouteItemOnBoard(
      RoutingJob job,
      RoutingBoard routingBoard,
      Item item,
      double baselineTraceLength,
      boolean withPreferredDirections,
      boolean useIncreasedRipupCosts,
      StoppableThread thread,
      Long deadlineMs) {
    return optRouteItemOnBoard(
        job,
        routingBoard,
        item,
        baselineTraceLength,
        withPreferredDirections,
        useIncreasedRipupCosts,
        thread,
        deadlineMs,
        null);
  }

  static ItemRouteResult optRouteItemOnBoard(
      RoutingJob job,
      RoutingBoard routingBoard,
      Item item,
      double baselineTraceLength,
      boolean withPreferredDirections,
      boolean useIncreasedRipupCosts,
      StoppableThread thread,
      Long deadlineMs,
      BoardStatistics.OptimizerMetrics baselineMetrics) {
    BoardStatistics.OptimizerMetrics metricsBefore =
        baselineMetrics != null
            ? baselineMetrics
            : BoardStatistics.OptimizerMetrics.of(routingBoard);
    double baseline =
        baselineTraceLength > 0 ? baselineTraceLength : metricsBefore.totalWeightedLength();
    RouterCounters routerCountersBefore = new RouterCounters();
    if (item.hasIgnoredNets()
        || (job != null
            && job.routerSettings != null
            && FeatureFlagsSettings.isDiffPairRoutingEnabled()
            && job.routerSettings.isCoupledDiffPairRoutingEnabled()
            && isCoupledDiffPairItem(job, routingBoard, item))) {
      return new ItemRouteResult(item.getId());
    }
    routerCountersBefore.incompleteCount = calculateIncompleteCount(routingBoard);
    final Set<Integer> netsLeftUnrouted = netsLeftUnrouted(routingBoard, item);

    Set<Item> rippedItems = new TreeSet<>();
    rippedItems.add(item);

    if (item instanceof Trace currentTrace) {
      Set<Item> currentContactList = currentTrace.getStartContacts();
      for (int i = 0; i < 2; i++) {
        if (containsOnlyUnfixedTraces(currentContactList)) {
          rippedItems.addAll(currentContactList);
        }
        currentContactList = currentTrace.getEndContacts();
      }
    }

    Set<Item> rippedConnections = new TreeSet<>();
    for (Item currentItem : rippedItems) {
      rippedConnections.addAll(currentItem.getConnectionItems(Item.StopConnectionOption.NONE));
    }

    for (Item currentItem : rippedConnections) {
      if (currentItem.isUserFixed() || currentItem.hasIgnoredNets()) {
        return new ItemRouteResult(item.getId());
      }
    }

    // Read before the rip: the router of the reroute finds the necked nets on the board, where the
    // ripped traces are gone.
    Set<Integer> rippedNeckedNets = new TreeSet<>();
    BatchAutorouter.addNeckedNets(routingBoard, rippedConnections, rippedNeckedNets);
    routingBoard.removeItems(rippedConnections);
    for (int i = 0; i < item.netCount(); i++) {
      routingBoard.combineTraces(item.getNetNumber(i));
    }

    int ripupCosts = job.routerSettings.getStartRipupCosts();
    if (useIncreasedRipupCosts && job.routerSettings.optimizer != null) {
      ripupCosts *= job.routerSettings.optimizer.additionalRipupCostFactorAtStart;
    }

    if (item instanceof Trace && job.routerSettings.optimizer != null) {
      ripupCosts =
          (int) Math.round(job.routerSettings.optimizer.traceRipupCostFactor * (double) ripupCosts);
    }

    int maxAutoroutePasses =
        job.routerSettings.optimizer != null ? job.routerSettings.optimizer.maxAutoroutePasses : 1;

    BatchAutorouter.autoroutePassesForOptimizingItem(
        job,
        maxAutoroutePasses,
        ripupCosts,
        job.routerSettings.tracePullTightAccuracy,
        withPreferredDirections,
        routingBoard,
        job.routerSettings,
        netsLeftUnrouted,
        rippedNeckedNets);

    BoardStatistics.OptimizerMetrics metricsAfter =
        BoardStatistics.OptimizerMetrics.of(routingBoard);
    RouterCounters routerCountersAfter = new RouterCounters();
    routerCountersAfter.incompleteCount = calculateIncompleteCount(routingBoard);

    ItemRouteResult result =
        new ItemRouteResult(
            item.getId(),
            metricsBefore.viaCount(),
            metricsAfter.viaCount(),
            baseline,
            metricsAfter.totalWeightedLength(),
            routerCountersBefore.incompleteCount,
            routerCountersAfter.incompleteCount);
    boolean routeImproved =
        (thread == null || !thread.isStopRequested())
            && (deadlineMs == null || System.currentTimeMillis() < deadlineMs)
            && result.improved();
    result.updateImproved(routeImproved);
    return result;
  }

  /**
   * Returns the nets that are unrouted before item is ripped, except the nets of item. A candidate
   * re-routes only what it ripped: the router rips the copper of a net that keeps failing, so
   * retrying the connections the routing stage could not complete would cost every candidate the
   * routed part of such a net.
   */
  private static Set<Integer> netsLeftUnrouted(RoutingBoard routingBoard, Item item) {
    Set<Integer> result = routingBoard.routingLedger().incompleteNetNumbers();
    for (int i = 0; i < item.netCount(); i++) {
      result.remove(item.getNetNumber(i));
    }
    return result;
  }

  private static FloatPoint getItemPosition(Item item) {
    if (item instanceof Via via) {
      return via.getCenter().toFloat();
    } else if (item instanceof Trace trace) {
      return trace.firstCorner().toFloat();
    }
    return null;
  }

  /**
   * Reroutes the winning candidate again, on a fresh copy of the baseline board as every candidate
   * is, and keeps that board. The deadline does not apply to it, so it repeats the candidate that
   * won. Returns null if the replay does not reach the same result, for example after a stop
   * request.
   */
  private CandidateResult replayWinner(
      RoutingJob job,
      CandidateResult winner,
      boolean withPreferredDirections,
      BoardStatistics.OptimizerMetrics baselineMetrics) {
    CandidateResult replay =
        new OptimizeCandidateTask(
                job,
                this.board,
                winner.result.itemId(),
                this.minCumulativeTraceLength,
                withPreferredDirections,
                this.useIncreasedRipupCosts,
                this.thread,
                null,
                this.workerBoardStates,
                baselineMetrics,
                true)
            .call();
    if (replay.board == null
        || replay.result.compareTo(winner.result) != 0
        || replay.result.improvementPercentage() != winner.result.improvementPercentage()) {
      job.logWarning(
          "Optimizer: replaying the winning candidate (item "
              + winner.result.itemId()
              + ") did not give the same result; the pass keeps the current board.");
      return null;
    }
    return replay;
  }

  /** Functional factory for creating candidate evaluation tasks. */
  @FunctionalInterface
  public interface CandidateTaskFactory {
    Callable<CandidateResult> create(
        int itemId,
        boolean withPreferredDirections,
        BoardStatistics.OptimizerMetrics baselineMetrics);
  }

  /** Overrides the candidate evaluation task factory (intended for deterministic testing). */
  public void setCandidateTaskFactory(CandidateTaskFactory candidateTaskFactory) {
    this.candidateTaskFactory = candidateTaskFactory;
  }

  /** Creates the candidate evaluation task for a single board item. */
  private Callable<CandidateResult> createCandidateTask(
      int itemId,
      boolean withPreferredDirections,
      BoardStatistics.OptimizerMetrics baselineMetrics) {
    if (this.candidateTaskFactory != null) {
      return this.candidateTaskFactory.create(itemId, withPreferredDirections, baselineMetrics);
    }
    return new OptimizeCandidateTask(
        job,
        this.board,
        itemId,
        this.minCumulativeTraceLength,
        withPreferredDirections,
        this.useIncreasedRipupCosts,
        this.thread,
        this.deadlineMs,
        this.workerBoardStates,
        baselineMetrics,
        false);
  }

  /** Creates a non-improving candidate result for controlled testing of failure-cap behavior. */
  public static CandidateResult unimprovedCandidate(int itemId) {
    return new CandidateResult(new ItemRouteResult(itemId), null, null, 0, 0);
  }

  /** Result of evaluating a single candidate item. */
  public static final class CandidateResult {
    final ItemRouteResult result;
    final RoutingBoard board;
    final FloatPoint itemPosition;
    final long cpuUsedNanos;
    final long allocUsedBytes;

    CandidateResult(
        ItemRouteResult result,
        RoutingBoard board,
        FloatPoint itemPosition,
        long cpuUsedNanos,
        long allocUsedBytes) {
      this.result = result;
      this.board = board;
      this.itemPosition = itemPosition;
      this.cpuUsedNanos = cpuUsedNanos;
      this.allocUsedBytes = allocUsedBytes;
    }
  }

  /**
   * Reuses one candidate board on each executor thread while the baseline board remains unchanged.
   * A candidate that is not selected is undone in place; an improved candidate transfers ownership
   * of the worker board to the result and removes the snapshot without undoing its changes.
   */
  private static final class WorkerBoardState {
    private RoutingBoard baselineBoard;
    private RoutingBoard workerBoard;

    RoutingBoard acquire(RoutingBoard baselineBoard) {
      if (this.workerBoard == null || this.baselineBoard != baselineBoard) {
        this.baselineBoard = baselineBoard;
        this.workerBoard = baselineBoard.deepCopy();
      }
      this.workerBoard.generateSnapshot();
      return this.workerBoard;
    }

    void finish(boolean transferOwnership) {
      if (this.workerBoard == null) {
        return;
      }
      if (!transferOwnership) {
        // Discard the private candidate wholesale. Undoing its items cannot make it a
        // pristine baseline (leaves incremented item ids and failure history) and is
        // wasted work when the candidate will not be reused.
        this.workerBoard = null;
        this.baselineBoard = null;
        return;
      }
      boolean restored = this.workerBoard.popSnapshot();
      this.workerBoard.clearTransientAutorouteState();
      if (!restored) {
        FRLogger.warn("BatchOptimizer: failed to restore the worker-board snapshot");
      }
      this.workerBoard = null;
      this.baselineBoard = null;
    }
  }

  private static final class OptimizeCandidateTask implements Callable<CandidateResult> {
    private final RoutingJob job;
    private final RoutingBoard baselineBoard;
    private final int itemId;
    private final double baselineTraceLength;
    private final boolean withPreferredDirections;
    private final boolean useIncreasedRipupCosts;
    private final StoppableThread thread;
    private final Long deadlineMs;
    private final ThreadLocal<WorkerBoardState> workerBoardStates;
    private final BoardStatistics.OptimizerMetrics baselineMetrics;
    private final boolean keepBoard;

    OptimizeCandidateTask(
        RoutingJob job,
        RoutingBoard baselineBoard,
        int itemId,
        double baselineTraceLength,
        boolean withPreferredDirections,
        boolean useIncreasedRipupCosts,
        StoppableThread thread,
        Long deadlineMs,
        ThreadLocal<WorkerBoardState> workerBoardStates,
        BoardStatistics.OptimizerMetrics baselineMetrics,
        boolean keepBoard) {
      this.job = job;
      this.baselineBoard = baselineBoard;
      this.itemId = itemId;
      this.baselineTraceLength = baselineTraceLength;
      this.withPreferredDirections = withPreferredDirections;
      this.useIncreasedRipupCosts = useIncreasedRipupCosts;
      this.thread = thread;
      this.deadlineMs = deadlineMs;
      this.workerBoardStates = workerBoardStates;
      this.baselineMetrics = baselineMetrics;
      this.keepBoard = keepBoard;
    }

    OptimizeCandidateTask(
        RoutingJob job,
        RoutingBoard baselineBoard,
        int itemId,
        double baselineTraceLength,
        boolean withPreferredDirections,
        boolean useIncreasedRipupCosts,
        StoppableThread thread,
        Long deadlineMs,
        ThreadLocal<WorkerBoardState> workerBoardStates) {
      this(
          job,
          baselineBoard,
          itemId,
          baselineTraceLength,
          withPreferredDirections,
          useIncreasedRipupCosts,
          thread,
          deadlineMs,
          workerBoardStates,
          null,
          true);
    }

    @Override
    public CandidateResult call() {
      if ((thread != null && thread.isStopRequested())
          || (deadlineMs != null && System.currentTimeMillis() >= deadlineMs)) {
        return new CandidateResult(new ItemRouteResult(itemId), null, null, 0, 0);
      }

      long cpuStart = AutorouteRuntimeMetrics.currentThreadCpuNanos();
      long allocStart = AutorouteRuntimeMetrics.currentThreadAllocatedBytes();

      WorkerBoardState workerBoardState = workerBoardStates.get();
      RoutingBoard workerBoard = workerBoardState.acquire(baselineBoard);
      boolean snapshotFinished = false;
      try {
        Item item = workerBoard.getItem(itemId);
        if (item == null) {
          workerBoardState.finish(false);
          snapshotFinished = true;
          return new CandidateResult(new ItemRouteResult(itemId), null, null, 0, 0);
        }

        FloatPoint position = getItemPosition(item);

        RoutingJob candidateJob = new RoutingJob();
        candidateJob.name = job.name;
        candidateJob.shortName = job.shortName;
        candidateJob.routerSettings = job.routerSettings.clone();
        candidateJob.thread = thread;
        candidateJob.board = workerBoard;
        candidateJob.timeoutAt = job.timeoutAt;

        ItemRouteResult result =
            optRouteItemOnBoard(
                candidateJob,
                workerBoard,
                item,
                baselineTraceLength,
                withPreferredDirections,
                useIncreasedRipupCosts,
                thread,
                deadlineMs,
                baselineMetrics);

        long cpuUsed = 0;
        if (cpuStart >= 0) {
          long cpuEnd = AutorouteRuntimeMetrics.currentThreadCpuNanos();
          if (cpuEnd >= cpuStart) {
            cpuUsed = cpuEnd - cpuStart;
          }
        }
        long allocUsed = 0;
        if (allocStart >= 0) {
          long allocEnd = AutorouteRuntimeMetrics.currentThreadAllocatedBytes();
          if (allocEnd >= allocStart) {
            allocUsed = allocEnd - allocStart;
          }
        }

        boolean improved = result.improved() && keepBoard;
        workerBoardState.finish(improved);
        snapshotFinished = true;
        if (improved) {
          return new CandidateResult(result, workerBoard, position, cpuUsed, allocUsed);
        }
        return new CandidateResult(result, null, position, cpuUsed, allocUsed);
      } finally {
        if (!snapshotFinished) {
          workerBoardState.finish(false);
        }
      }
    }
  }

  /**
   * Returns the current position of the item, which will be rerouted or null, if the optimizer is
   * not active.
   */
  public FloatPoint getCurrentPosition() {
    return this.currentPosition;
  }

  @Override
  public String getId() {
    return "freerouting-optimizer";
  }

  @Override
  protected String getName() {
    return "Freerouting Optimizer";
  }

  @Override
  protected String getVersion() {
    return "1.0";
  }

  @Override
  protected String getDescription() {
    return "Freerouting Optimizer v1.0";
  }

  @Override
  protected NamedAlgorithmType getType() {
    return NamedAlgorithmType.OPTIMIZER;
  }

  private static int calculateIncompleteCount(RoutingBoard board) {
    return board.routingLedger().incompleteCount();
  }

  /** Reads the vias and traces on the board in ascending x order. */
  protected class ReadSortedRouteItems {

    protected FloatPoint minItemCoor;
    protected int minItemLayer;

    ReadSortedRouteItems() {
      minItemCoor = new FloatPoint(Integer.MIN_VALUE, Integer.MIN_VALUE);
      minItemLayer = -1;
    }

    Item next() {
      Item result = null;
      FloatPoint currentMinCoor = new FloatPoint(Integer.MAX_VALUE, Integer.MAX_VALUE);
      int currentMinLayer = Integer.MAX_VALUE;
      Iterator<UndoableObjects.UndoableObjectNode> it = board.itemList.startReadObject();
      for (; ; ) {
        UndoableObjects.Storable currentItem = board.itemList.readObject(it);
        if (currentItem == null) {
          break;
        }
        if (currentItem instanceof Via currentVia) {
          if (!currentVia.isUserFixed() && !currentVia.hasIgnoredNets()) {
            FloatPoint currentViaCenter = currentVia.getCenter().toFloat();
            int currentViaMinLayer = currentVia.firstLayer();
            if (currentViaCenter.x > minItemCoor.x
                || currentViaCenter.x == minItemCoor.x
                    && (currentViaCenter.y > minItemCoor.y
                        || currentViaCenter.y == minItemCoor.y
                            && currentViaMinLayer > minItemLayer)) {
              if (currentViaCenter.x < currentMinCoor.x
                  || currentViaCenter.x == currentMinCoor.x
                      && (currentViaCenter.y < currentMinCoor.y
                          || currentViaCenter.y == currentMinCoor.y
                              && currentViaMinLayer < currentMinLayer)) {
                currentMinCoor = currentViaCenter;
                currentMinLayer = currentViaMinLayer;
                result = currentVia;
              }
            }
          }
        }
      }
      // Read traces last to prefer vias to traces at the same location
      it = board.itemList.startReadObject();
      for (; ; ) {
        UndoableObjects.Storable currentItem = board.itemList.readObject(it);
        if (currentItem == null) {
          break;
        }
        if (currentItem instanceof Trace currentTrace) {
          if (!currentTrace.isShoveFixed() && !currentTrace.hasIgnoredNets()) {
            FloatPoint firstCorner = currentTrace.firstCorner().toFloat();
            FloatPoint lastCorner = currentTrace.lastCorner().toFloat();
            FloatPoint compareCorner;
            if (firstCorner.x < lastCorner.x
                || firstCorner.x == lastCorner.x && firstCorner.y < lastCorner.y) {
              compareCorner = lastCorner;
            } else {
              compareCorner = firstCorner;
            }
            int currentTraceLayer = currentTrace.getLayer();
            if (compareCorner.x > minItemCoor.x
                || compareCorner.x == minItemCoor.x
                    && (compareCorner.y > minItemCoor.y
                        || compareCorner.y == minItemCoor.y && currentTraceLayer > minItemLayer)) {
              if (compareCorner.x < currentMinCoor.x
                  || compareCorner.x == currentMinCoor.x
                      && (compareCorner.y < currentMinCoor.y
                          || compareCorner.y == currentMinCoor.y
                              && currentTraceLayer < currentMinLayer)) {
                boolean isConnectedToVia = false;
                Set<Item> traceContacts = currentTrace.getNormalContacts();
                for (Item currentContact : traceContacts) {
                  if (currentContact instanceof Via && !currentContact.isUserFixed()) {
                    isConnectedToVia = true;
                    break;
                  }
                }
                if (!isConnectedToVia) {
                  currentMinCoor = compareCorner;
                  currentMinLayer = currentTraceLayer;
                  result = currentTrace;
                }
              }
            }
          }
        }
      }
      minItemCoor = currentMinCoor;
      minItemLayer = currentMinLayer;
      return result;
    }

    FloatPoint getCurrentPosition() {
      return minItemCoor;
    }
  }

  /**
   * Whether the increased ripup costs of the start are still used after a pass that did not improve
   * the board. By default they are dropped, and the optimizer goes on with the normal ripup costs;
   * {@code optimizer.keep_increased_ripup_costs} keeps them.
   */
  static boolean increasedRipupCostsAfterPassWithoutGain(OptimizerSettings optimizerSettings) {
    return optimizerSettings != null
        && Boolean.TRUE.equals(optimizerSettings.keepIncreasedRipupCosts);
  }

  /**
   * Whether the optimizer goes on, whatever the stop rule says, after a pass with the increased
   * ripup costs that did not improve the board. By default it always does, once, with the normal
   * ripup costs. With {@code optimizer.keep_increased_ripup_costs}, it does after the first such
   * pass, to try the other preferred directions, but not after a second one in a row: each pass
   * restarts from the same incumbent, so the next ones would only repeat the last two.
   */
  static boolean continueAfterPassWithoutGain(
      OptimizerSettings optimizerSettings, int passesWithoutGainInARow) {
    return !increasedRipupCostsAfterPassWithoutGain(optimizerSettings)
        || passesWithoutGainInARow < 2;
  }

  /**
   * Whether the optimizer goes on with the normal ripup costs, instead of stopping, after a pass
   * whose gain is below the improvement threshold. It does after a pass with the increased ripup
   * costs of the start, unless {@code optimizer.keep_increased_ripup_costs} keeps them: the
   * threshold judges what the passes with the normal ripup costs gain, as a pass without gain with
   * the increased ones already hands over to them.
   */
  static boolean continueWithNormalRipupCostsBelowThreshold(
      OptimizerSettings optimizerSettings, boolean useIncreasedRipupCosts) {
    return useIncreasedRipupCosts && !increasedRipupCostsAfterPassWithoutGain(optimizerSettings);
  }

  /**
   * Whether the optimizer stops after passes in a row without gain with the normal ripup costs.
   * Each one restarts from the same incumbent, and only its preferred directions, which alternate,
   * tell it apart from the one before: after two, the next passes would only repeat them, whatever
   * the improvement threshold.
   */
  static boolean stopAfterPassesWithoutGainWithNormalRipupCosts(int passesWithoutGainInARow) {
    return passesWithoutGainInARow >= 2;
  }

  /**
   * Evaluates whether an optimizer pass produced an accepted improvement. A pass has gain only if
   * the candidate was not vetoed and its optimizer score improved over the score before the pass.
   */
  static boolean hasPassGain(String rejectionReason, float scoreBeforePass, float scoreAfterPass) {
    return rejectionReason == null && scoreAfterPass > scoreBeforePass;
  }

  /**
   * Decides whether the optimizer should stop after evaluating consecutive passes without gain.
   *
   * @param optimizerSettings router optimizer settings
   * @param passesWithoutGainInARow consecutive passes without gain
   * @return true if the optimizer should stop immediately due to consecutive passes without gain
   */
  static boolean shouldStopAfterConsecutivePassesWithoutGain(
      OptimizerSettings optimizerSettings, int passesWithoutGainInARow) {
    return !continueAfterPassWithoutGain(optimizerSettings, passesWithoutGainInARow);
  }
}
