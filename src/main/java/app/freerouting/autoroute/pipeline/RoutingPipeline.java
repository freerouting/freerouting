package app.freerouting.autoroute.pipeline;

import app.freerouting.autoroute.decoupling.BatchDecouplingRouter;
import app.freerouting.autoroute.decoupling.DecouplingRoutingSummary;
import app.freerouting.autoroute.events.BoardUpdatedEventListener;
import app.freerouting.autoroute.events.TaskStateChangedEventListener;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.core.RouterCounters;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingStage;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.settings.DecouplingLockMode;
import app.freerouting.settings.FeatureFlagsSettings;
import app.freerouting.settings.RouterSettings;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Sequences the shared pipeline stages for a routing job: {@code Fanout -> Autoroute -> Optimize ->
 * ViaDemotion -> LengthTuning -> SignalIntegrity}.
 */
public final class RoutingPipeline {

  /** Receives lifecycle callbacks between pipeline stages. */
  public interface StageListener {
    /** Invoked after fanout and autorouting have completed. */
    default void afterRouting(BatchAutorouter autorouter) {}

    /** Invoked immediately before optimization starts. */
    default void beforeOptimization(BatchOptimizer optimizer) {}

    /** Invoked after optimization has completed. */
    default void afterOptimization(BatchOptimizer optimizer) {}

    /** Invoked immediately before post-route via demotion starts. */
    default void beforeViaDemotion(RoutingJob job) {}

    /** Invoked after post-route via demotion has completed. */
    default void afterViaDemotion(RoutingJob job) {}

    /** Invoked immediately before post-route length tuning starts. */
    default void beforeLengthTuning(RoutingJob job) {}

    /** Invoked after post-route length tuning has completed. */
    default void afterLengthTuning(RoutingJob job) {}

    /** Invoked immediately before post-route signal-integrity polish starts. */
    default void beforeSignalIntegrity(RoutingJob job) {}

    /** Invoked after post-route signal-integrity polish has completed. */
    default void afterSignalIntegrity(RoutingJob job) {}
  }

  private final RoutingJob job;
  private BatchAutorouter autorouter;
  private final BatchOptimizer optimizer;
  private final List<StageListener> stageListeners = new ArrayList<>();
  private final List<Integer> exitStubItems = new ArrayList<>();

  private RoutingPipeline(RoutingJob job, Function<RoutingJob, BatchOptimizer> optimizerFactory) {
    this.job = job;
    normalizeRouterAlgorithm(job);
    this.autorouter = new BatchAutorouter(job);
    this.optimizer = job.routerSettings.getRunOptimizer() ? optimizerFactory.apply(job) : null;
  }

  /** Creates the canonical routing pipeline for a routing job. */
  public static RoutingPipeline create(RoutingJob job) {
    return new RoutingPipeline(job, BatchOptimizer::create);
  }

  /** Creates a pipeline using the GUI optimizer policy. */
  public static RoutingPipeline createForGui(RoutingJob job) {
    return create(job);
  }

  /** Creates a pipeline using the headless optimizer policy. */
  public static RoutingPipeline createForHeadless(RoutingJob job) {
    return create(job);
  }

  /** Returns the shared autorouter stage. */
  public BatchAutorouter getAutorouter() {
    return this.autorouter;
  }

  /** Returns the configured optimizer stage, or {@code null} when optimization is disabled. */
  public BatchOptimizer getOptimizer() {
    return this.optimizer;
  }

  /** Registers a listener for stage transitions. */
  public void addStageListener(StageListener listener) {
    this.stageListeners.add(listener);
  }

  /** Forwards board updates from both algorithm stages to the supplied listener. */
  public void addBoardUpdatedEventListener(BoardUpdatedEventListener listener) {
    this.autorouter.addBoardUpdatedEventListener(listener);
    if (this.optimizer != null) {
      this.optimizer.addBoardUpdatedEventListener(listener);
    }
  }

  /** Forwards task-state updates from both algorithm stages to the supplied listener. */
  public void addTaskStateChangedEventListener(TaskStateChangedEventListener listener) {
    this.autorouter.addTaskStateChangedEventListener(listener);
    if (this.optimizer != null) {
      this.optimizer.addTaskStateChangedEventListener(listener);
    }
  }

  /** Runs the configured stages in order. */
  public void run() {
    app.freerouting.core.JobBuildIdentity.logJobStart(this.job);
    if (this.job != null && this.job.board != null) {
      this.job.board.awaitPostLoad();
      snapshotBoardBeforeNeuralPlacement();
      String chosen = TwoLayerBga.apply(this.job.routerSettings, this.job.board);
      if (chosen != null) {
        this.job.logInfo(chosen);
      }
      String stubs = ExitStubs.apply(this.job.routerSettings, this.job.board, this.exitStubItems);
      if (stubs != null) {
        this.job.logInfo(stubs);
      }
    }
    app.freerouting.autoroute.RfNeuralPlacement.run(this.job);
    if (this.job != null) {
      app.freerouting.rules.AreaTraceRules.follow(this.job.board);
    }
    if (this.job != null && this.job.board != null && this.autorouter != null) {
      this.autorouter.useBoard(this.job.board);
    }
    runDecouplingStage();
    runRoutingStage();
    runOptimizationStage();
    captureRfOriginals();
    app.freerouting.autoroute.RfNeuralRouting.run(this.job);
    runViaDemotionStage();
    runLengthTuningStage();
    runSignalIntegrityStage();
    releaseExitStubs();
    removeDanglingCopper();
    prepareRfReportOriginals();
    this.job.stage = RoutingStage.IDLE;
  }

  /**
   * Last-stage dangling-copper cleanup runs after the optimizer whenever the autorouter ran. {@code
   * maxPasses == 0} means unlimited passes (same as the pass loop), so it must still run.
   */
  static boolean runsLastStageDanglingCopper(RouterSettings settings) {
    if (settings == null || !settings.getRunRouter()) {
      return false;
    }
    Integer maxPasses = settings.autorouter == null ? null : settings.autorouter.maxPasses;
    return maxPasses == null || maxPasses >= 0;
  }

  private void snapshotBoardBeforeNeuralPlacement() {
    if (this.job == null
        || this.job.board == null
        || this.job.rfCapturingReportOriginals
        || this.job.routerSettings == null
        || this.job.routerSettings.rf == null
        || !this.job.routerSettings.rf.neuralPlacementEnabled()) {
      return;
    }
    this.job.rfBoardBeforeNeuralPlacement = this.job.board.deepCopy();
  }

  private void captureRfOriginals() {
    if (this.job == null || this.job.board == null || this.job.routerSettings == null) {
      return;
    }
    if (this.job.routerSettings.rf != null && !this.job.routerSettings.rf.featuresEnabled()) {
      return;
    }
    if (this.job.usesShortestChainScorer()) {
      this.job.rfOriginalChainInputs =
          app.freerouting.rules.RfSurrogateScorer.captureOriginals(this.job.board);
      return;
    }
    app.freerouting.rules.RfSurrogateModel model = this.job.loadSurrogateModel();
    if (model == null) {
      return;
    }
    this.job.rfOriginalChainInputs =
        app.freerouting.rules.RfSurrogateScorer.captureOriginals(this.job.board, model);
  }

  /**
   * The end-of-job report scores the finished layout against the original layout. When neural
   * placement moved a component, the original layout is obtained by routing the saved original
   * placement with neural placement and neural routing off. The finished board is restored after
   * that measurement.
   */
  private void prepareRfReportOriginals() {
    if (this.job == null || this.job.rfCapturingReportOriginals) {
      return;
    }
    this.job.rfEndReportOriginalChainInputs = this.job.rfOriginalChainInputs;
    if (!neuralPlacementMovedAComponent()) {
      return;
    }
    app.freerouting.board.facade.RoutingBoard finished = this.job.board;
    Boolean placement = this.job.routerSettings.rf.neuralPlacement;
    Boolean routing = this.job.routerSettings.rf.neuralRouting;
    this.job.logInfo(
        "Routing the original placement to score the finished layout against the original layout.");
    this.job.rfCapturingReportOriginals = true;
    this.job.routerSettings.rf.neuralPlacement = false;
    this.job.routerSettings.rf.neuralRouting = false;
    try {
      this.job.board = this.job.rfBoardBeforeNeuralPlacement;
      RoutingPipeline.create(this.job).run();
      this.job.rfEndReportOriginalChainInputs = this.job.rfOriginalChainInputs;
    } finally {
      this.job.board = finished;
      this.job.routerSettings.rf.neuralPlacement = placement;
      this.job.routerSettings.rf.neuralRouting = routing;
      this.job.rfCapturingReportOriginals = false;
    }
  }

  private boolean neuralPlacementMovedAComponent() {
    if (this.job == null
        || this.job.board == null
        || this.job.rfBoardBeforeNeuralPlacement == null) {
      return false;
    }
    for (app.freerouting.board.model.structure.Component component :
        this.job.rfBoardBeforeNeuralPlacement.components.getAll()) {
      app.freerouting.board.model.structure.Component placed =
          this.job.board.components.get(component.id);
      if (placed == null) {
        return true;
      }
      if (component.getExactLocation().distance(placed.getExactLocation()) > 1.0e-6) {
        return true;
      }
      if (Math.abs(component.getRotationInDegree() - placed.getRotationInDegree()) > 1.0e-9) {
        return true;
      }
    }
    return false;
  }

  private void removeDanglingCopper() {
    boolean routerRan = this.job != null && runsLastStageDanglingCopper(this.job.routerSettings);
    if (routerRan && this.job.board != null) {
      String line = DanglingCopper.remove(this.job.board, "the last stage");
      if (line != null) {
        this.job.logInfo(line);
      }
    }
  }

  private void releaseExitStubs() {
    if (!this.exitStubItems.isEmpty() && this.job.board != null) {
      String stubLine = ExitStubs.release(this.job.board, this.exitStubItems);
      if (stubLine != null) {
        this.job.logInfo(stubLine);
      }
      this.exitStubItems.clear();
    }
  }

  private void runDecouplingStage() {
    if (this.job == null
        || this.job.board == null
        || this.job.routerSettings == null
        || !this.job.routerSettings.isDecouplingEnabled()
        || this.job.thread.isStopAutoRouterRequested()) {
      return;
    }

    this.job.stage = RoutingStage.ROUTING;
    this.job.logInfo("Decoupling capacitor pre-routing pass started.");
    Instant decapStart = Instant.now();
    float decapCpuStart = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
    RouterCounters decapStartCounters = new RouterCounters();
    decapStartCounters.phase = "decoupling";
    decapStartCounters.queuedToBeRoutedCount = 0;
    decapStartCounters.routedCount = 0;
    decapStartCounters.failedToBeRoutedCount = 0;
    decapStartCounters.fanoutExtraViasCount = 0;
    this.autorouter.fireBoardUpdatedEvent(
        new BoardStatistics(this.job.board), decapStartCounters, this.job.board);

    DecouplingRoutingSummary summary =
        BatchDecouplingRouter.run(this.job.board, this.job.routerSettings, this.job.thread);
    if (this.job.resultPhaseMetrics != null && summary != null) {
      RoutingResultManifest.DecouplingPhaseDetail phase =
          new RoutingResultManifest.DecouplingPhaseDetail();
      phase.durationSeconds =
          (float) (Duration.between(decapStart, Instant.now()).toMillis() / 1000.0);
      float decapCpuEnd = AutorouteRuntimeMetrics.currentThreadCpuSeconds();
      if (decapCpuStart >= 0f && decapCpuEnd >= decapCpuStart) {
        phase.cpuSeconds = decapCpuEnd - decapCpuStart;
      }
      phase.candidatesTotal = summary.candidatesTotal();
      phase.strapsRouted = summary.strapsRouted();
      phase.alreadyConnected = summary.alreadyConnected();
      phase.viasPlaced = summary.viasPlaced();
      phase.coupledViaPairs = summary.coupledViaPairs();
      phase.fallbackViaPairs = summary.fallbackViaPairs();
      phase.failed = summary.failed();
      phase.totalStrapLengthMm = summary.totalStrapLengthMm();
      this.job.resultPhaseMetrics.decoupling = phase;
    }
    if (summary != null) {
      RouterCounters decouplingCounters = new RouterCounters();
      decouplingCounters.phase = "decoupling";
      decouplingCounters.passCount = 1;
      decouplingCounters.queuedToBeRoutedCount = summary.candidatesTotal();
      decouplingCounters.routedCount = summary.strapsRouted();
      decouplingCounters.failedToBeRoutedCount = summary.failed();
      decouplingCounters.fanoutExtraViasCount = summary.viasPlaced();
      BoardStatistics stats = new BoardStatistics(this.job.board);
      decouplingCounters.incompleteCount = stats.connections.incompleteCount;
      this.autorouter.fireBoardUpdatedEvent(stats, decouplingCounters, this.job.board);
    }
  }

  private void runRoutingStage() {
    boolean routerEnabled =
        this.job.routerSettings.getRunRouter()
            && (this.job.routerSettings.autorouter.maxPasses == null
                || this.job.routerSettings.autorouter.maxPasses >= 0);

    if (routerEnabled
        || this.job.routerSettings.isFanoutEnabled()
        || this.job.routerSettings.isDecouplingEnabled()) {
      this.job.stage = RoutingStage.ROUTING;
    }

    if (routerEnabled && !this.job.thread.isStopAutoRouterRequested()) {
      List<RoutingFallback.Strategy> strategies =
          RoutingFallback.parse(
              this.job.routerSettings,
              name ->
                  this.job.logWarning(
                      "Unknown routing fallback strategy '"
                          + name
                          + "' ignored; known strategies: "
                          + knownStrategyNames()
                          + "."));
      byte[] input = null;
      if (!strategies.isEmpty() && this.job.board != null) {
        try {
          input = this.job.board.serialize(false);
        } catch (RuntimeException e) {
          this.job.logWarning(
              "Routing fallback disabled; the input board could not be saved: " + e.getMessage());
        }
      }
      this.autorouter.runBatchLoop();
      RoutingFallbackRunner fallback = new RoutingFallbackRunner(this.autorouter);
      if (input != null) {
        this.autorouter = fallback.run(this.job, this.autorouter, strategies, input);
      }
      if (RoutingSupervisor.explores(this.job.routerSettings)) {
        this.autorouter = fallback.explore(this.job, this.autorouter);
      }
    } else if ((this.job.routerSettings.isFanoutEnabled()
            || this.job.routerSettings.isDecouplingEnabled())
        && !this.job.thread.isStopAutoRouterRequested()) {
      Integer originalMaxPasses = this.job.routerSettings.autorouter.maxPasses;
      try {
        this.job.routerSettings.autorouter.maxPasses = 0;
        this.autorouter.runBatchLoop();
      } finally {
        this.job.routerSettings.autorouter.maxPasses = originalMaxPasses;
      }
    }

    this.job.board.finishAutoroute();
    for (StageListener listener : this.stageListeners) {
      listener.afterRouting(this.autorouter);
    }
  }

  private void runOptimizationStage() {
    if (this.optimizer == null || this.job.thread.isStopRequested()) {
      return;
    }

    this.job.stage = RoutingStage.OPTIMIZATION;
    for (StageListener listener : this.stageListeners) {
      listener.beforeOptimization(this.optimizer);
    }

    DecouplingLockMode decouplingLockMode =
        (this.job.routerSettings != null
                && this.job.routerSettings.decoupling != null
                && this.job.routerSettings.decoupling.lockMode != null)
            ? this.job.routerSettings.decoupling.lockMode
            : DecouplingLockMode.SOFT;
    boolean isDecouplingSoftLocked =
        this.job.routerSettings != null
            && this.job.routerSettings.isDecouplingEnabled()
            && decouplingLockMode == DecouplingLockMode.SOFT;

    Set<Item> elevatedSoftLockedItems = new java.util.HashSet<>();
    if (isDecouplingSoftLocked && this.job.board != null) {
      for (Item it : this.job.board.getItems()) {
        if ((it instanceof Trace || it instanceof Via)
            && it.isDecouplingProtected()
            && it.getFixedState() == FixedState.UNFIXED) {
          it.setFixedState(FixedState.SYSTEM_FIXED);
          elevatedSoftLockedItems.add(it);
        }
      }
    }

    try {
      this.optimizer.runBatchLoop();
    } finally {
      if (isDecouplingSoftLocked && this.job.board != null) {
        for (Item it : elevatedSoftLockedItems) {
          if (it.isOnTheBoard() && it.getFixedState() == FixedState.SYSTEM_FIXED) {
            it.setFixedState(FixedState.UNFIXED);
          }
        }
      }
    }

    for (StageListener listener : this.stageListeners) {
      listener.afterOptimization(this.optimizer);
    }
  }

  /**
   * Stage 4 ({@link RoutingStage#VIA_DEMOTION}): replaces expensive blind/buried vias with cheaper
   * through-hole (or lower-cost span) vias where clearance permits.
   */
  private void runViaDemotionStage() {
    if (this.job == null || this.job.thread.isStopRequested()) {
      return;
    }
    if (ViaDemotionStage.run(this.job)) {
      this.job.stage = RoutingStage.VIA_DEMOTION;
      for (StageListener listener : this.stageListeners) {
        listener.afterViaDemotion(this.job);
      }
    }
  }

  /**
   * Stage 5 ({@link RoutingStage#LENGTH_TUNING}): inserts meanders and equalizes differential-pair
   * / matched-group skew before signal-integrity polish, locking tuned traces against later moves.
   */
  private void runLengthTuningStage() {
    if (this.job == null
        || this.job.routerSettings == null
        || !FeatureFlagsSettings.isLengthTuningEnabled()
        || !this.job.routerSettings.isLengthTuningEnabled()
        || this.job.thread.isStopRequested()) {
      return;
    }
    this.job.stage = RoutingStage.LENGTH_TUNING;
    for (StageListener listener : this.stageListeners) {
      listener.beforeLengthTuning(this.job);
    }
    if (LengthTuningStage.run(this.job)) {
      for (StageListener listener : this.stageListeners) {
        listener.afterLengthTuning(this.job);
      }
    }
  }

  /**
   * Stage 6 ({@link RoutingStage#SIGNAL_INTEGRITY}): improves signal quality and manufacturing
   * margin (parallel trace spreading, channel centering, ground via stitching) while preserving
   * hard invariants (no new unrouted nets, DRC violations, or tuned-length regressions) within a
   * bounded wire-length/via trade-off budget.
   */
  private void runSignalIntegrityStage() {
    if (this.job == null || this.job.thread.isStopRequested()) {
      return;
    }
    if (SignalIntegrityStage.run(this.job)) {
      this.job.stage = RoutingStage.SIGNAL_INTEGRITY;
      for (StageListener listener : this.stageListeners) {
        listener.afterSignalIntegrity(this.job);
      }
    }
  }

  private static String knownStrategyNames() {
    StringBuilder names = new StringBuilder();
    for (RoutingFallback.Strategy strategy : RoutingFallback.KNOWN) {
      if (!names.isEmpty()) {
        names.append(", ");
      }
      names.append(strategy.name);
    }
    return names.toString();
  }

  private static void normalizeRouterAlgorithm(RoutingJob job) {
    String algorithm = job.routerSettings.autorouter.algorithm;
    if (!RouterSettings.ALGORITHM_CURRENT.equals(algorithm)) {
      job.logWarning(
          "The algorithm '"
              + algorithm
              + "' is not supported. The default algorithm '"
              + RouterSettings.ALGORITHM_CURRENT
              + "' will be used instead.");
      job.routerSettings.autorouter.algorithm = RouterSettings.ALGORITHM_CURRENT;
    }
  }
}
