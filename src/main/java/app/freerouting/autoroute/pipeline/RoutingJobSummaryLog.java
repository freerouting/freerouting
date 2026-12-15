package app.freerouting.autoroute.pipeline;

import app.freerouting.core.RoutingJob;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.logger.FRLogger;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * The summary lines of a routing job in its log: one when the auto-routing stage ends, one when the
 * job ends. The job scheduler (API/queued jobs) and the headless engine (CLI) both write them, so
 * that a log reads the same whichever path ran the job. Scripts and integrations read the unrouted
 * count and the final state from these lines.
 */
public final class RoutingJobSummaryLog {

  private RoutingJobSummaryLog() {}

  /** Returns true, if the job runs the auto-router (and not only the fanout or the optimizer). */
  public static boolean isRouterEnabled(RoutingJob job) {
    return job.routerSettings.getRunRouter()
        && (job.routerSettings.autorouter.maxPasses == null
            || job.routerSettings.autorouter.maxPasses >= 0);
  }

  /**
   * Logs the end of the auto-routing stage with the final score, unrouted count and clearance
   * violations.
   *
   * @param completionStatus "completed:", "completed with timeout:", "cancelled:" or "interrupted:"
   */
  public static void logRoutingStageFinished(
      RoutingJob job,
      BatchAutorouter batchRouter,
      BoardStatistics finalStats,
      String completionStatus) {
    Instant sessionStartTime = batchRouter.getSessionStartTime();
    if (sessionStartTime == null) {
      return;
    }
    double totalTime = Duration.between(sessionStartTime, Instant.now()).toMillis() / 1000.0;
    float normalizedScore = finalStats.getRouterScore(job.routerSettings);
    job.logInfo(
        String.format(
            Locale.US,
            "Auto-routing stage %s started with %d unrouted nets, completed in %.2f "
                + "seconds, final score: %s, using %.2f total CPU seconds, %.2f GB total "
                + "allocated, and %.1f MB peak heap usage.",
            completionStatus,
            batchRouter.getInitialUnroutedCount(),
            totalTime,
            FRLogger.formatScore(
                normalizedScore,
                finalStats.connections.incompleteCount,
                finalStats.clearanceViolations.totalCount),
            job.resourceUsage.cpuTimeUsed,
            job.resourceUsage.maxMemoryUsed / 1024.0f,
            job.resourceUsage.peakMemoryUsed));
  }

  /**
   * Returns the stages of the pipeline that timed out, as " (fanout stage timed out)" and "
   * (optimizer stage timed out)", or an empty string.
   *
   * @param pipeline the pipeline that ran the job, or null if it did not run
   */
  public static String timedOutStages(RoutingPipeline pipeline) {
    StringBuilder details = new StringBuilder();
    if (pipeline != null && pipeline.getAutorouter().isFanoutTimedOut()) {
      details.append(" (fanout stage timed out)");
    }
    if (pipeline != null
        && pipeline.getOptimizer() != null
        && pipeline.getOptimizer().isTimedOut()) {
      details.append(" (optimizer stage timed out)");
    }
    return details.toString();
  }

  /**
   * Logs the final state of the job, with the stages that timed out and the elapsed time.
   *
   * @param pipeline the pipeline that ran the job, or null if it did not run
   */
  public static void logJobFinished(RoutingJob job, RoutingPipeline pipeline, Instant finishedAt) {
    Instant startedAt = job.startedAt != null ? job.startedAt : finishedAt;
    double durationSec = Duration.between(startedAt, finishedAt).toMillis() / 1000.0;
    job.logInfo(
        "Job '"
            + job.shortName
            + "' finished with state: "
            + job.state.toString()
            + timedOutStages(pipeline)
            + " (elapsed: "
            + FRLogger.formatDuration(durationSec)
            + ", finished at UTC: "
            + finishedAt
            + ").");
  }
}
