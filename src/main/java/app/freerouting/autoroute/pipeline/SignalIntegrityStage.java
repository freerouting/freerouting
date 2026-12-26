package app.freerouting.autoroute.pipeline;

import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.signalintegrity.TraceSpreadingOptimizer;
import app.freerouting.board.signalintegrity.adapter.BasicBoardPhysicsAdapter;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.model.BoardCoordSpace;
import app.freerouting.board.signalintegrity.models.ParasiticModelEngine;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.operators.AntipadAvoidanceOperator;
import app.freerouting.board.signalintegrity.operators.CollectiveRibbonOperator;
import app.freerouting.board.signalintegrity.operators.DeadStubTrimmingOperator;
import app.freerouting.board.signalintegrity.operators.DegreeTwoViaNudgingOperator;
import app.freerouting.board.signalintegrity.operators.MoveOutcome;
import app.freerouting.board.signalintegrity.operators.OperatorContext;
import app.freerouting.board.signalintegrity.operators.SignalIntegrityOperator;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.query.NetGroupingPort;
import app.freerouting.board.signalintegrity.scoring.ComparisonResult;
import app.freerouting.board.signalintegrity.scoring.CompositeObjective;
import app.freerouting.board.signalintegrity.scoring.CompositeScore;
import app.freerouting.board.signalintegrity.scoring.LengthBudgetSnapshot;
import app.freerouting.board.signalintegrity.scoring.ObjectiveWeights;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralClassifier;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.settings.SignalIntegritySettings;
import app.freerouting.util.RuntimeTelemetryProvider;
import java.util.Locale;

/**
 * Stage 6 ({@link app.freerouting.core.RoutingStage#SIGNAL_INTEGRITY}): improves electrical signal
 * quality and manufacturing margin on an already-routed, length-tuned board.
 *
 * <p>Currently executes parallel trace spreading ({@link TraceSpreadingOptimizer}) to reduce
 * crosstalk in open routing space while preserving hard invariants ({@code incompleteCount <=
 * before}, {@code clearanceViolations <= before}, {@code SHOVE_FIXED} tuned trace lengths) within
 * the configured wire-length overhead budget.
 */
public final class SignalIntegrityStage {

  private static final double DEFAULT_MAX_LENGTH_OVERHEAD_RATIO = 0.05;

  private SignalIntegrityStage() {}

  /**
   * Executes post-route signal-integrity and manufacturing-margin polish when enabled for the job.
   *
   * @param job the active routing job
   * @return {@code true} if the stage performed accepted modifications; {@code false} when skipped
   *     or rolled back
   */
  public static boolean run(RoutingJob job) {
    if (job == null
        || job.board == null
        || job.routerSettings == null
        || !job.routerSettings.getRunSignalIntegrity()
        || (job.thread != null && job.thread.isStopRequested())) {
      return false;
    }

    SignalIntegritySettings settings = job.routerSettings.signalIntegrity;
    int beforeIncomplete = job.board.routingLedger().incompleteCount();
    int beforeViolations =
        new DesignRulesChecker(job.board, null).getAllClearanceViolations().size();
    double beforeLength = job.board.getStatistics().traces.totalWeightedLength;

    RuntimeTelemetryProvider telemetryProvider = RuntimeTelemetryProvider.get();
    float entryHeapMb = telemetryProvider.currentHeapUsageMb();
    float peakHeapMb = entryHeapMb;

    BoardDeltaJournal journal = new BoardDeltaJournal(job.board);
    MoveTelemetry moveTelemetry = new MoveTelemetry();
    boolean committed = false;
    try {
      int coupledAccepted = 0;
      if (settings != null && Boolean.TRUE.equals(settings.enableCoupledOperators)) {
        coupledAccepted = runCoupledOperators(job, settings, beforeLength, journal, moveTelemetry);
        peakHeapMb = Math.max(peakHeapMb, telemetryProvider.currentHeapUsageMb());
      }

      TraceSpreadingOptimizer.Result result =
          TraceSpreadingOptimizer.run(job.board, settings, job.thread, journal, moveTelemetry);
      peakHeapMb = Math.max(peakHeapMb, telemetryProvider.currentHeapUsageMb());

      job.logInfo(
          String.format(
              Locale.US,
              "Signal-integrity trace spreading: energy %.4f -> %.4f in %d iterations (%d of %d"
                  + " moves kept; rejected clearance=%d, length=%d, angle=%d, energy=%d) in %.3f"
                  + " ms.",
              result.initialEnergy(),
              result.finalEnergy(),
              result.iterations(),
              result.acceptedMoves(),
              result.triedMoves(),
              moveTelemetry.rejectedClearance(),
              moveTelemetry.rejectedLength(),
              moveTelemetry.rejectedAngle(),
              moveTelemetry.rejectedEnergy(),
              result.elapsedNanos() / 1_000_000.0));

      int totalAccepted = coupledAccepted + result.acceptedMoves();
      if (totalAccepted == 0) {
        return false;
      }

      if (job.thread != null && job.thread.isStopRequested()) {
        return false;
      }

      int afterIncomplete = job.board.routingLedger().incompleteCount();
      int afterViolations =
          new DesignRulesChecker(job.board, null).getAllClearanceViolations().size();
      double afterLength = job.board.getStatistics().traces.totalWeightedLength;
      double overheadRatio =
          (settings != null
                  && settings.maxLengthOverheadRatio != null
                  && Double.isFinite(settings.maxLengthOverheadRatio)
                  && settings.maxLengthOverheadRatio >= 0.0)
              ? settings.maxLengthOverheadRatio
              : DEFAULT_MAX_LENGTH_OVERHEAD_RATIO;
      double maxAllowedLength =
          beforeLength > 0.0 ? beforeLength * (1.0 + overheadRatio) : Double.POSITIVE_INFINITY;

      boolean regressed =
          afterIncomplete > beforeIncomplete
              || afterViolations > beforeViolations
              || !Double.isFinite(result.finalEnergy())
              || !Double.isFinite(result.initialEnergy())
              || result.finalEnergy() > result.initialEnergy() + 1e-9
              || !Double.isFinite(afterLength)
              || afterLength > maxAllowedLength;

      if (regressed) {
        return false;
      }

      journal.commit();
      committed = true;
      return true;
    } finally {
      if (!committed && !journal.isEmpty()) {
        int reverted = journal.rollback();
        moveTelemetry.recordRolledBack();
        job.logInfo(
            "Signal-integrity stage rolled back "
                + reverted
                + " trace edit(s) because invariants regressed or execution was interrupted.");
      }
      float exitHeapMb = telemetryProvider.currentHeapUsageMb();
      peakHeapMb = Math.max(peakHeapMb, exitHeapMb);
      job.logInfo(
          String.format(
              Locale.US,
              "Signal-integrity stage heap: entry %.1f MB, exit %.1f MB, %.1f MB peak heap usage.",
              entryHeapMb,
              exitHeapMb,
              peakHeapMb));
    }
  }

  private static int runCoupledOperators(
      RoutingJob job,
      SignalIntegritySettings settings,
      double beforeLength,
      BoardDeltaJournal journal,
      MoveTelemetry telemetry) {
    long startNanos = System.nanoTime();
    double unitsPerMm =
        job.board.communication != null ? job.board.communication.getResolution(Unit.MM) : 1.0;
    if (!Double.isFinite(unitsPerMm) || unitsPerMm <= 0.0) {
      unitsPerMm = 1.0;
    }
    int stepUnits = Math.max(1, BoardCoordSpace.clampToInt(Math.round(0.25 * unitsPerMm)));
    double overheadRatio =
        (settings.maxLengthOverheadRatio != null
                && Double.isFinite(settings.maxLengthOverheadRatio)
                && settings.maxLengthOverheadRatio >= 0.0)
            ? settings.maxLengthOverheadRatio
            : DEFAULT_MAX_LENGTH_OVERHEAD_RATIO;
    AngleRestriction angleRestriction =
        job.board.rules != null
            ? job.board.rules.getTraceAngleRestriction()
            : AngleRestriction.NONE;
    ObjectiveWeights weights = ObjectiveWeights.defaults();
    RulePolicy basePolicy = RulePolicy.defaults();
    RulePolicy policy =
        new RulePolicy(
            overheadRatio,
            basePolicy.maxPerNetOverheadRatio(),
            basePolicy.shortTraceFloorMm(),
            basePolicy.maxPairHotSpotIncrease(),
            basePolicy.hotSpotAbsFloor(),
            basePolicy.lockConfirmedHintPairs(),
            basePolicy.lockGeometryPairCandidates());
    NetGroupingPort groupingPort = BasicBoardPhysicsAdapter.fromBoard(job.board).netGroups();

    StructuralContext structural =
        StructuralClassifier.analyze(job.board, groupingPort, job.thread, false);
    ParasiticSummary initialSummary =
        ParasiticModelEngine.analyze(job.board, structural, null, job.thread);
    LengthBudgetSnapshot initialLen =
        new LengthBudgetSnapshot(beforeLength, beforeLength, unitsPerMm, null, null);
    CompositeScore initialScore =
        CompositeObjective.evaluate(initialSummary, initialLen, weights, policy, job.thread);

    WaveState state = new WaveState(structural, initialSummary, initialScore, 0);
    WaveResult stubRes =
        runGuardedWave(
            job,
            new DeadStubTrimmingOperator(64),
            state,
            groupingPort,
            beforeLength,
            unitsPerMm,
            weights,
            policy,
            journal,
            telemetry,
            angleRestriction);
    WaveResult ribbonRes =
        stubRes.cancelled()
            ? WaveResult.SKIPPED
            : runGuardedWave(
                job,
                new CollectiveRibbonOperator(stepUnits, 128),
                state,
                groupingPort,
                beforeLength,
                unitsPerMm,
                weights,
                policy,
                journal,
                telemetry,
                angleRestriction);
    WaveResult antipadRes =
        (stubRes.cancelled() || ribbonRes.cancelled())
            ? WaveResult.SKIPPED
            : runGuardedWave(
                job,
                new AntipadAvoidanceOperator(stepUnits, 128),
                state,
                groupingPort,
                beforeLength,
                unitsPerMm,
                weights,
                policy,
                journal,
                telemetry,
                angleRestriction);
    WaveResult viaRes =
        (stubRes.cancelled() || ribbonRes.cancelled() || antipadRes.cancelled())
            ? WaveResult.SKIPPED
            : runGuardedWave(
                job,
                new DegreeTwoViaNudgingOperator(stepUnits, 64),
                state,
                groupingPort,
                beforeLength,
                unitsPerMm,
                weights,
                policy,
                journal,
                telemetry,
                angleRestriction);

    double elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0;
    CompositeScore finalScore = state.score;
    job.logInfo(
        String.format(
            Locale.US,
            "Signal-integrity coupled operators: score %.4f -> %.4f (cpl=%.3f->%.3f,"
                + " risk=%.3f->%.3f, via=%.3f->%.3f, disc=%.3f->%.3f, dens=%.3f->%.3f,"
                + " len=%.3f->%.3f) [stubs=%d/%d%s, ribbon=%d/%d%s, antipad=%d/%d%s,"
                + " viaNudge=%d/%d%s] in %.3f ms.",
            initialScore.totalScore(),
            finalScore.totalScore(),
            initialScore.couplingTerm(),
            finalScore.couplingTerm(),
            initialScore.returnPathTerm(),
            finalScore.returnPathTerm(),
            initialScore.viaStubTerm(),
            finalScore.viaStubTerm(),
            initialScore.discontinuityTerm(),
            finalScore.discontinuityTerm(),
            initialScore.densityTerm(),
            finalScore.densityTerm(),
            initialScore.lengthTerm(),
            finalScore.lengthTerm(),
            stubRes.outcome().accepted(),
            stubRes.outcome().tried(),
            stubRes.reverted() ? " reverted" : "",
            ribbonRes.outcome().accepted(),
            ribbonRes.outcome().tried(),
            ribbonRes.reverted() ? " reverted" : "",
            antipadRes.outcome().accepted(),
            antipadRes.outcome().tried(),
            antipadRes.reverted() ? " reverted" : "",
            viaRes.outcome().accepted(),
            viaRes.outcome().tried(),
            viaRes.reverted() ? " reverted" : "",
            elapsedMs));
    return state.totalAccepted;
  }

  private static final class WaveState {
    StructuralContext structural;
    ParasiticSummary summary;
    CompositeScore score;
    int totalAccepted;

    WaveState(
        StructuralContext structural,
        ParasiticSummary summary,
        CompositeScore score,
        int totalAccepted) {
      this.structural = structural;
      this.summary = summary;
      this.score = score;
      this.totalAccepted = totalAccepted;
    }
  }

  private record WaveResult(MoveOutcome outcome, boolean reverted, boolean cancelled) {
    static final WaveResult SKIPPED = new WaveResult(MoveOutcome.NONE, false, false);
  }

  /**
   * Executes one operator wave inside its own {@link BoardDeltaJournal#mark()} savepoint and rolls
   * back only that wave if {@link CompositeObjective#compare} detects a regression, preserving
   * improvements accepted by sibling waves.
   */
  private static WaveResult runGuardedWave(
      RoutingJob job,
      SignalIntegrityOperator operator,
      WaveState state,
      NetGroupingPort groupingPort,
      double beforeLength,
      double unitsPerMm,
      ObjectiveWeights weights,
      RulePolicy policy,
      BoardDeltaJournal journal,
      MoveTelemetry telemetry,
      AngleRestriction angleRestriction) {
    int waveMark = journal.mark();
    double curLength = job.board.getStatistics().traces.totalWeightedLength;
    LengthBudgetSnapshot curLen =
        new LengthBudgetSnapshot(beforeLength, curLength, unitsPerMm, null, null);
    MoveOutcome outcome =
        operator.apply(
            new OperatorContext(
                job.board,
                state.structural,
                state.summary,
                weights,
                policy,
                curLen,
                journal,
                telemetry,
                job.thread,
                angleRestriction));
    if (outcome.accepted() == 0) {
      return new WaveResult(outcome, false, outcome.cancelled());
    }
    if (outcome.cancelled()) {
      journal.rollbackTo(waveMark);
      telemetry.recordRolledBack();
      return new WaveResult(outcome, true, true);
    }
    StructuralContext nextStructural =
        StructuralClassifier.analyze(job.board, groupingPort, job.thread, false);
    ParasiticSummary nextSummary =
        ParasiticModelEngine.analyze(job.board, nextStructural, null, job.thread);
    double nextLength = job.board.getStatistics().traces.totalWeightedLength;
    LengthBudgetSnapshot nextLen =
        new LengthBudgetSnapshot(beforeLength, nextLength, unitsPerMm, null, null);
    CompositeScore nextScore =
        CompositeObjective.evaluate(nextSummary, nextLen, weights, policy, job.thread);
    ComparisonResult comparison = CompositeObjective.compare(state.score, nextScore);
    boolean regressed =
        !comparison.comparable()
            || comparison.hotSpotRegressed()
            || !Double.isFinite(nextScore.totalScore())
            || nextScore.totalScore() > state.score.totalScore() + 1e-9;
    if (regressed) {
      journal.rollbackTo(waveMark);
      telemetry.recordRolledBack();
      return new WaveResult(outcome, true, outcome.cancelled());
    }
    state.structural = nextStructural;
    state.summary = nextSummary;
    state.score = nextScore;
    state.totalAccepted += outcome.accepted();
    return new WaveResult(outcome, false, outcome.cancelled());
  }
}
