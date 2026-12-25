package app.freerouting.autoroute.pipeline;

import app.freerouting.board.signalintegrity.TraceSpreadingOptimizer;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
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

      if (result.acceptedMoves() == 0) {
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
          (settings.maxLengthOverheadRatio != null
                  && Double.isFinite(settings.maxLengthOverheadRatio)
                  && settings.maxLengthOverheadRatio >= 0.0)
              ? settings.maxLengthOverheadRatio
              : DEFAULT_MAX_LENGTH_OVERHEAD_RATIO;
      double maxAllowedLength =
          beforeLength > 0.0 ? beforeLength * (1.0 + overheadRatio) : Double.POSITIVE_INFINITY;

      boolean regressed =
          afterIncomplete > beforeIncomplete
              || afterViolations > beforeViolations
              || result.finalEnergy() > result.initialEnergy() + 1e-9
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
}
