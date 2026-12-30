package app.freerouting.management.jobs;

import app.freerouting.analytics.FRTelemetry;
import app.freerouting.analytics.model.JobLifecycleStatus;
import app.freerouting.autoroute.events.BoardUpdatedEventListener;
import app.freerouting.autoroute.pipeline.BatchAutorouter;
import app.freerouting.autoroute.pipeline.BatchOptimizer;
import app.freerouting.autoroute.pipeline.RoutingJobSummaryLog;
import app.freerouting.autoroute.pipeline.RoutingPipeline;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobResourceSampler;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.StoppableThread;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.RfBoardSetup;
import app.freerouting.rules.RfNetResult;
import app.freerouting.rules.RfRoutedCurrentCheck;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.util.TextManager;
import java.time.Instant;
import java.util.List;

/** Runs a stoppable routing action on behalf of the job scheduler. */
public class RoutingJobSchedulerActionThread extends StoppableThread {

  private static final long MAX_TIMEOUT = 24 * 60 * 60; // 24 hours
  private static final int GRACE_PERIOD = 30; // 30 seconds
  private final Object terminalStateLock = new Object();
  RoutingJob job;

  /**
   * Creates a scheduler action thread for a routing job.
   *
   * @param job the job to execute
   */
  public RoutingJobSchedulerActionThread(RoutingJob job) {
    this.job = job;
  }

  @Override
  protected void threadAction() {
    try {
      job.startedAt = Instant.now();
      // Use ISO standard time format
      job.logInfo("Job '" + job.shortName + "' started at " + job.startedAt.toString() + ".");

      // check if we need to check for timeout
      Long timeout = TextManager.parseTimespanString(job.routerSettings.jobTimeoutString);
      if (timeout != null) {
        // maximize the timeout to 24 hours
        if (timeout > MAX_TIMEOUT) {
          timeout = MAX_TIMEOUT;
        }

        job.timeoutAt = job.startedAt.plusSeconds(timeout);
      }

      RoutingJobResourceSampler resourceSampler = RoutingJobResourceSampler.forCurrentThread(job);

      // Start a new thread that will monitor the job thread
      Thread monitorThread =
          new Thread(
              () -> {
                while (job != null
                    && job.thread != null
                    && job.thread.isAlive()
                    && (job.state == RoutingJobState.RUNNING
                        || job.state == RoutingJobState.STOPPING
                        || job.state == RoutingJobState.PAUSED)) {

                  try {
                    Thread.sleep(1000);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                  }

                  if (job.state == RoutingJobState.RUNNING
                      || job.state == RoutingJobState.STOPPING) {
                    // Get the CPU time and memory usage of the job thread
                    resourceSampler.sample();

                    // Check for timeout
                    if (job.timeoutAt != null && !Instant.now().isBefore(job.timeoutAt)) {

                      // signal the job thread to stop, and wait gracefully for up to 30 seconds for
                      // it
                      job.thread.requestStop();
                      while ((job.state == RoutingJobState.RUNNING)
                          && Instant.now().isBefore(job.timeoutAt.plusSeconds(GRACE_PERIOD))) {
                        try {
                          Thread.sleep(1000);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                          return;
                        }
                      }
                      markTimedOutIfStillActive();
                    }
                  }
                }
              },
              "freerouting-job-monitor-" + job.id);
      monitorThread.setDaemon(true);
      monitorThread.start();

      boolean routerEnabled = RoutingJobSummaryLog.isRouterEnabled(job);
      if (routerEnabled) {
        FRTelemetry.autorouterStarted();
      }

      String inputFormat =
          job.input != null && job.input.format != null ? job.input.format.name() : null;
      FRTelemetry.recordJobLifecycle(
          job.id.toString(),
          job.sessionId != null ? job.sessionId.toString() : null,
          JobLifecycleStatus.STARTED,
          FRTelemetry.getCurrentPipeline(),
          FRTelemetry.getCurrentActorType(),
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          job.getDetectedHost(),
          null,
          job.userId,
          job.apiKeyHash,
          inputFormat);

      List<RfNetResult> rfResults =
          job.board != null && job.board.rules != null
              ? job.board.rules.getRfNetResults()
              : List.of();
      RoutingPipeline pipeline = RoutingPipeline.createForHeadless(job);
      // Writes the output from the board: the statistics of the events are not read.
      pipeline.addBoardUpdatedEventListener(
          BoardUpdatedEventListener.ignoringStatistics(event -> RoutingJobOutputWriter.write(job)));
      pipeline.addStageListener(
          new RoutingPipeline.StageListener() {
            @Override
            public void afterRouting(BatchAutorouter batchRouter) {
              if (!routerEnabled) {
                return;
              }

              if (batchRouter.getSessionStartTime() == null) {
                return;
              }

              var finalStats = job.board.getStatistics();
              float normalizedScore = finalStats.getRouterScore(job.routerSettings);
              FRTelemetry.autorouterFinished(
                  finalStats.nets.totalCount,
                  finalStats.connections.incompleteCount,
                  finalStats.clearanceViolations.totalCount,
                  job.board.getHash(),
                  normalizedScore);

              String completionStatus = "completed:";
              boolean isTimedOut =
                  (job.state == RoutingJobState.TIMED_OUT)
                      || ((job.timeoutAt != null)
                          && !Instant.now().isBefore(job.timeoutAt)
                          && job.thread.isStopRequested());

              if (isTimedOut) {
                completionStatus = "completed with timeout:";
              } else if (job.thread.isStopRequested()) {
                completionStatus = job.isCancelledByUser() ? "cancelled:" : "interrupted:";
              }

              resourceSampler.sample();
              RoutingJobSummaryLog.logRoutingStageFinished(
                  job, batchRouter, finalStats, completionStatus);
            }

            @Override
            public void beforeOptimization(BatchOptimizer optimizer) {
              FRTelemetry.routeOptimizerStarted();
            }

            @Override
            public void afterOptimization(BatchOptimizer optimizer) {
              resourceSampler.sample();
              FRTelemetry.routeOptimizerFinished();
            }
          });
      try {
        pipeline.run();
      } finally {
        resourceSampler.sample();
      }
      RfBoardSetup.restoreResultsIfMissing(job.board, rfResults);
      reportRoutedRfCurrent(job);
      boolean outputReady = RoutingJobOutputWriter.write(job);

      String details = RoutingJobSummaryLog.timedOutStages(pipeline);

      job.finishedAt = Instant.now();
      assignTerminalState(outputReady);
      double durationSec =
          java.time.Duration.between(job.startedAt, job.finishedAt).toMillis() / 1000.0;
      RoutingJobSummaryLog.logJobFinished(job, pipeline, job.finishedAt);

      JobLifecycleStatus lifecycleStatus =
          switch (job.state) {
            case COMPLETED -> JobLifecycleStatus.SUCCEEDED;
            case TIMED_OUT -> JobLifecycleStatus.TIMED_OUT;
            case CANCELLED -> JobLifecycleStatus.CANCELLED;
            default -> JobLifecycleStatus.FAILED;
          };

      var finalBoardStats = job.board != null ? job.board.getStatistics() : null;
      Integer netsTotal =
          finalBoardStats != null && finalBoardStats.nets != null
              ? finalBoardStats.nets.totalCount
              : null;
      Integer netsIncomplete =
          finalBoardStats != null && finalBoardStats.connections != null
              ? finalBoardStats.connections.incompleteCount
              : null;
      Integer clearanceViolations =
          finalBoardStats != null && finalBoardStats.clearanceViolations != null
              ? finalBoardStats.clearanceViolations.totalCount
              : null;
      Float normalizedScore =
          finalBoardStats != null && job.routerSettings != null
              ? finalBoardStats.getRouterScore(job.routerSettings)
              : null;

      FRTelemetry.recordJobLifecycle(
          job.id.toString(),
          job.sessionId != null ? job.sessionId.toString() : null,
          lifecycleStatus,
          FRTelemetry.getCurrentPipeline(),
          FRTelemetry.getCurrentActorType(),
          details.isEmpty() ? null : details.trim(),
          netsTotal,
          netsIncomplete,
          clearanceViolations,
          normalizedScore,
          durationSec,
          (double) job.resourceUsage.cpuTimeUsed,
          (double) job.resourceUsage.peakMemoryUsed,
          job.getDetectedHost(),
          null,
          job.userId,
          job.apiKeyHash,
          inputFormat);
    } catch (VirtualMachineError fatal) {
      markTerminatedByFailure(fatal);
      throw fatal;
    } catch (Throwable t) {
      FRLogger.error("Uncaught exception in routing job '" + job.shortName + "'", t);
      job.finishedAt = Instant.now();
      synchronized (terminalStateLock) {
        if (job.state == RoutingJobState.RUNNING || job.state == RoutingJobState.STOPPING) {
          job.state = RoutingJobState.TERMINATED;
        }
      }
      job.logError("Job '" + job.shortName + "' terminated due to an error: " + t.getMessage(), t);
    }
  }

  /**
   * Marks a job that is still active as terminated after a fatal error such as {@link
   * OutOfMemoryError}. The CLI waiter treats that state as finished and exits. Swallowing the error
   * leaves the state at {@link RoutingJobState#RUNNING} while the process makes no further
   * progress.
   */
  void markTerminatedByFailure(Throwable fatal) {
    try {
      job.finishedAt = Instant.now();
    } catch (Throwable ignored) {
      // Allocation can fail again while the heap is exhausted.
    }
    synchronized (terminalStateLock) {
      if (job.state == RoutingJobState.RUNNING
          || job.state == RoutingJobState.STOPPING
          || job.state == RoutingJobState.PAUSED) {
        job.state = RoutingJobState.TERMINATED;
      }
    }
    try {
      job.logError("Job '" + job.shortName + "' terminated due to a fatal error", fatal);
    } catch (Throwable ignored) {
      // Logging allocates. The terminal state above is what lets the process exit.
    }
  }

  /**
   * Marks a job that is still running or stopping as timed out. A job that already reached {@link
   * RoutingJobState#COMPLETED} or another terminal state keeps that state.
   */
  void markTimedOutIfStillActive() {
    synchronized (terminalStateLock) {
      if (job.state == RoutingJobState.RUNNING || job.state == RoutingJobState.STOPPING) {
        job.state = RoutingJobState.TIMED_OUT;
      }
    }
  }

  /**
   * One terminal state for a finished pipeline. A job stopped because {@code timeoutAt} has passed
   * becomes {@link RoutingJobState#TIMED_OUT}. A user cancel stays {@link
   * RoutingJobState#CANCELLED}. Anything already terminal, including a timeout assigned by the
   * monitor, is left as it is.
   */
  void assignTerminalState(boolean outputReady) {
    synchronized (terminalStateLock) {
      if (job.state != RoutingJobState.RUNNING && job.state != RoutingJobState.STOPPING) {
        return;
      }
      if (job.isCancelledByUser()) {
        job.state = RoutingJobState.CANCELLED;
        return;
      }
      if (jobClockExpired()) {
        job.state = RoutingJobState.TIMED_OUT;
        return;
      }
      if (!outputReady) {
        job.state = RoutingJobState.INVALID;
        return;
      }
      job.state = RoutingJobState.COMPLETED;
      GlobalSettings settings = GlobalSettings.current();
      if (settings != null) {
        settings.statistics.incrementJobsCompleted();
      }
    }
  }

  private static void reportRoutedRfCurrent(RoutingJob job) {
    if (job == null || job.board == null) {
      return;
    }
    double rise = 20.0;
    if (job.routerSettings != null
        && job.routerSettings.rf != null
        && job.routerSettings.rf.maxTemperatureRiseC != null
        && Double.isFinite(job.routerSettings.rf.maxTemperatureRiseC)
        && job.routerSettings.rf.maxTemperatureRiseC > 0.0) {
      rise = job.routerSettings.rf.maxTemperatureRiseC;
    }
    RfRoutedCurrentCheck.report(job.board, rise, null);
    app.freerouting.rules.RfRoutedSummary.report(job.board);
    app.freerouting.rules.RfSurrogateModel surrogate = job.loadSurrogateModel();
    if (surrogate != null) {
      app.freerouting.rules.RfSurrogateScorer.report(
          job.board, surrogate, job.rfReportOriginalChainInputs());
    } else if (job.usesShortestChainScorer()) {
      app.freerouting.logger.FRLogger.info(
          "Shortest-chain scorer finished against the original layout.");
    }
  }

  private boolean jobClockExpired() {
    return job.timeoutAt != null && !Instant.now().isBefore(job.timeoutAt);
  }
}
