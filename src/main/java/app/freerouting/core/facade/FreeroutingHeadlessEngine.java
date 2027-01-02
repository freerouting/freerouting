package app.freerouting.core.facade;

import app.freerouting.autoroute.events.BoardUpdatedEventListener;
import app.freerouting.autoroute.pipeline.BatchAutorouter;
import app.freerouting.autoroute.pipeline.BatchOptimizer;
import app.freerouting.autoroute.pipeline.RoutingJobSummaryLog;
import app.freerouting.autoroute.pipeline.RoutingPipeline;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobResourceSampler;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.RoutingStage;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.ClearanceViolation;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.RfBoardSetup;
import app.freerouting.rules.RfNetResult;
import app.freerouting.rules.RfRoutedCurrentCheck;
import app.freerouting.settings.RouterSettings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Single-entry, in-memory headless routing facade.
 *
 * <p>Executes board parsing, routing pipeline sequencing (autoroute + optimizer + DRC), and SES
 * serialization synchronously on the calling thread without requiring disk I/O, background
 * schedulers, GUI managers, or cloud telemetry.
 *
 * <p>Designed for embedding in WebAssembly (TeaVM, CheerpJ), Web Workers, CLI pipelines,
 * microservices, and high-throughput unit tests.
 */
public final class FreeroutingHeadlessEngine {

  private FreeroutingHeadlessEngine() {}

  /**
   * Routes a board using the specified in-memory request.
   *
   * @param request configuration and input data for the routing job (must not be {@code null})
   * @return comprehensive routing outcome containing SES output, DRC violations, and statistics
   */
  public static HeadlessRoutingResult route(HeadlessRoutingRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }

    long startTime = System.currentTimeMillis();

    if (request.cancellationToken().isCancelled()
        && !request.cancellationToken().isSoftCancelled()) {
      return HeadlessRoutingResult.cancelled(null, null, System.currentTimeMillis() - startTime);
    }

    HeadlessRoutingSession session;
    try {
      session =
          HeadlessRoutingSession.builder()
              .designBytes(request.dsnBytes())
              .designName(request.designName())
              .rulesBytes(request.rulesBytes())
              .rulesName(request.rulesName())
              .sessionBytes(request.sessionBytes())
              .sessionName(request.sessionName())
              .kicadProjectBytes(request.kicadProjectBytes())
              .kicadProjectName(request.kicadProjectName())
              .kicadDesignRulesBytes(request.kicadDesignRulesBytes())
              .kicadDesignRulesName(request.kicadDesignRulesName())
              .kicadBoardBytes(request.kicadBoardBytes())
              .kicadBoardName(request.kicadBoardName())
              .settings(request.settings())
              .routingScope(request.routingScope())
              .prepare();
    } catch (HeadlessRoutingSession.SessionSetupException e) {
      return HeadlessRoutingResult.failure(e.getMessage(), System.currentTimeMillis() - startTime);
    }

    if (request.cancellationToken().isCancelled()
        && !request.cancellationToken().isSoftCancelled()) {
      return HeadlessRoutingResult.cancelled(
          session.board(),
          new BoardStatistics(session.board(), null, false),
          System.currentTimeMillis() - startTime);
    }

    return session.route(
        request.cancellationToken(),
        request.progressListener(),
        request.checkpointListener(),
        request.runDrc(),
        request.computeSes());
  }

  /**
   * Routes a configured routing job using the in-memory routing engine synchronously on the calling
   * thread.
   *
   * @param job configured routing job containing board and routerSettings (must not be {@code
   *     null})
   * @param cancellationToken cooperative cancellation token (defaults to {@link
   *     CancellationToken#none()} if null)
   * @param progressListener optional progress listener
   * @param runDrc whether to perform authoritative DRC upon completion
   * @param computeSes whether to serialize the final board to Specctra SES format
   * @return comprehensive routing outcome containing violations, statistics, and SES bytes
   */
  public static HeadlessRoutingResult route(
      RoutingJob job,
      CancellationToken cancellationToken,
      HeadlessRoutingProgressListener progressListener,
      boolean runDrc,
      boolean computeSes) {
    return route(job, cancellationToken, progressListener, null, runDrc, computeSes);
  }

  /**
   * Routes a configured routing job using the in-memory routing engine synchronously on the calling
   * thread, with optional pass-improvement checkpoint callbacks and two-stage cancellation support.
   *
   * @param job configured routing job containing board and routerSettings (must not be {@code
   *     null})
   * @param cancellationToken cooperative cancellation token (defaults to {@link
   *     CancellationToken#none()} if null)
   * @param progressListener optional progress listener
   * @param checkpointListener optional checkpoint listener invoked with serialized SES on pass
   *     improvements
   * @param runDrc whether to perform authoritative DRC upon completion
   * @param computeSes whether to serialize the final board to Specctra SES format
   * @return comprehensive routing outcome containing violations, statistics, and SES bytes
   */
  public static HeadlessRoutingResult route(
      RoutingJob job,
      CancellationToken cancellationToken,
      HeadlessRoutingProgressListener progressListener,
      HeadlessCheckpointListener checkpointListener,
      boolean runDrc,
      boolean computeSes) {
    if (job == null || job.board == null) {
      throw new IllegalArgumentException("job and job.board must not be null");
    }
    if (cancellationToken == null) {
      cancellationToken = CancellationToken.none();
    }

    long startTime = System.currentTimeMillis();

    boolean preSoftCancelled = cancellationToken.isSoftCancelled();
    boolean preHardCancelled = cancellationToken.isCancelled() && !preSoftCancelled;
    if (preHardCancelled) {
      job.state = RoutingJobState.CANCELLED;
      RoutingJobSummaryLog.logJobFinished(job, null, Instant.now());
      return HeadlessRoutingResult.cancelled(
          job.board,
          new BoardStatistics(job.board, null, false),
          System.currentTimeMillis() - startTime);
    }
    if (preSoftCancelled) {
      job.state = RoutingJobState.CANCELLED;
      RoutingJobSummaryLog.logJobFinished(job, null, Instant.now());
      BoardStatistics stats = new BoardStatistics(job.board, null, false);
      int unrouted = stats.connections != null ? stats.connections.incompleteCount : 0;
      Collection<ClearanceViolation> violations =
          runDrc ? checkDrc(job.board) : Collections.emptyList();
      byte[] sesBytes = computeSes ? serializeSes(job.board, job.name) : new byte[0];
      return new HeadlessRoutingResult(
          false,
          true,
          unrouted,
          violations,
          stats,
          sesBytes,
          System.currentTimeMillis() - startTime,
          "Routing was cancelled",
          job.board);
    }

    if (job.board.clearanceBaseline == null) {
      HeadlessRoutingSession.captureInitialClearanceBaseline(job.board);
    }

    RouterSettings routerSettings =
        job.routerSettings != null ? job.routerSettings : new RouterSettings();
    Long deadlineMillis = parseDeadlineMillis(startTime, routerSettings.jobTimeoutString);
    HeadlessStoppableThread thread = new HeadlessStoppableThread(cancellationToken, deadlineMillis);
    job.thread = thread;
    job.state = RoutingJobState.RUNNING;

    RoutingJobResourceSampler resourceSampler = RoutingJobResourceSampler.forCurrentThread(job);
    List<RfNetResult> rfResults =
        job.board != null && job.board.rules != null
            ? job.board.rules.getRfNetResults()
            : List.of();
    RoutingPipeline pipeline = RoutingPipeline.createForHeadless(job);

    pipeline.addTaskStateChangedEventListener(event -> resourceSampler.sample());
    pipeline.addBoardUpdatedEventListener(
        BoardUpdatedEventListener.ignoringStatistics(event -> resourceSampler.sample()));
    pipeline.addStageListener(
        new RoutingPipeline.StageListener() {
          @Override
          public void afterRouting(BatchAutorouter autorouter) {
            resourceSampler.sample();
            if (RoutingJobSummaryLog.isRouterEnabled(job)) {
              String completionStatus = "completed:";
              if (thread.isTimedOut()) {
                completionStatus = "completed with timeout:";
              } else if (thread.isStopRequested()) {
                completionStatus = "cancelled:";
              }
              RoutingJobSummaryLog.logRoutingStageFinished(
                  job, autorouter, job.board.getStatistics(), completionStatus);
            }
          }

          @Override
          public void beforeOptimization(BatchOptimizer optimizer) {
            resourceSampler.sample();
          }

          @Override
          public void afterOptimization(BatchOptimizer optimizer) {
            resourceSampler.sample();
          }
        });

    if (progressListener != null) {
      pipeline.addTaskStateChangedEventListener(
          event -> {
            notifyProgress(
                progressListener,
                new HeadlessRoutingProgress(
                    job.stage,
                    event.getPassNumber(),
                    -1,
                    null,
                    "Task state: " + event.getTaskState()));
          });

      pipeline.addBoardUpdatedEventListener(
          event -> {
            BoardStatistics stats = event.getBoardStatistics();
            int unrouted =
                stats != null && stats.connections != null ? stats.connections.incompleteCount : 0;
            notifyProgress(
                progressListener,
                new HeadlessRoutingProgress(
                    job.stage, job.getCurrentPass(), unrouted, stats, "Board updated"));
          });

      pipeline.addStageListener(
          new RoutingPipeline.StageListener() {
            @Override
            public void afterRouting(BatchAutorouter autorouter) {
              BoardStatistics stats = job.board.getStatistics();
              notifyProgress(
                  progressListener,
                  new HeadlessRoutingProgress(
                      RoutingStage.ROUTING,
                      job.getCurrentPass(),
                      stats.connections != null ? stats.connections.incompleteCount : 0,
                      stats,
                      "Routing stage finished"));
            }

            @Override
            public void beforeOptimization(BatchOptimizer optimizer) {
              BoardStatistics stats = job.board.getStatistics();
              int unrouted =
                  stats != null && stats.connections != null
                      ? stats.connections.incompleteCount
                      : 0;
              notifyProgress(
                  progressListener,
                  new HeadlessRoutingProgress(
                      RoutingStage.OPTIMIZATION, 0, unrouted, stats, "Optimization stage started"));
            }

            @Override
            public void afterOptimization(BatchOptimizer optimizer) {
              BoardStatistics stats = job.board.getStatistics();
              int unrouted =
                  stats != null && stats.connections != null
                      ? stats.connections.incompleteCount
                      : 0;
              notifyProgress(
                  progressListener,
                  new HeadlessRoutingProgress(
                      RoutingStage.OPTIMIZATION,
                      0,
                      unrouted,
                      stats,
                      "Optimization stage finished"));
            }
          });
    }

    if (checkpointListener != null) {
      BoardStatistics initialStats = new BoardStatistics(job.board, null, false);
      int initialUnrouted =
          initialStats.connections != null
              ? initialStats.connections.incompleteCount
              : Integer.MAX_VALUE;
      AtomicInteger bestUnrouted = new AtomicInteger(initialUnrouted);
      AtomicInteger lastCheckpointPass = new AtomicInteger(-1);
      pipeline.addBoardUpdatedEventListener(
          event -> {
            BoardStatistics stats = event.getBoardStatistics();
            int unrouted =
                stats != null && stats.connections != null
                    ? stats.connections.incompleteCount
                    : Integer.MAX_VALUE;
            int currentPass = job.getCurrentPass();
            if (unrouted < bestUnrouted.get() && currentPass != lastCheckpointPass.get()) {
              bestUnrouted.set(unrouted);
              lastCheckpointPass.set(currentPass);
              RoutingBoard snapshotBoard = event.getBoard() != null ? event.getBoard() : job.board;
              byte[] checkpointSes =
                  checkpointListener.wantsSes()
                      ? serializeSes(snapshotBoard, job.name)
                      : new byte[0];
              byte[] checkpointKiCad =
                  checkpointListener.wantsKiCadJson()
                      ? serializeKiCadJson(snapshotBoard, job.name)
                      : new byte[0];
              if (checkpointSes.length > 0 || checkpointKiCad.length > 0) {
                notifyCheckpoint(
                    checkpointListener,
                    new HeadlessRoutingCheckpoint(
                        job.stage, currentPass, unrouted, stats, checkpointSes, checkpointKiCad));
              }
            }
          });
    }

    try {
      pipeline.run();
    } catch (Exception e) {
      FRLogger.error("Error during in-memory routing pipeline execution", e);
      job.state = RoutingJobState.TERMINATED;
      RoutingJobSummaryLog.logJobFinished(job, pipeline, Instant.now());
      return HeadlessRoutingResult.failure(
          "Routing pipeline execution failed: " + e.getMessage(),
          System.currentTimeMillis() - startTime);
    } finally {
      resourceSampler.sample();
    }

    // Refresh board reference in case autorouter or optimizer restored a candidate snapshot
    RoutingBoard board = job.board;
    RfBoardSetup.restoreResultsIfMissing(job.board, rfResults);
    reportRoutedRfCurrent(job);

    boolean softCancelled = cancellationToken.isSoftCancelled();
    boolean hardCancelled = cancellationToken.isCancelled() && !softCancelled;
    boolean cancelled = hardCancelled || softCancelled;
    boolean timedOut = !cancelled && thread.isTimedOut();
    if (cancelled) {
      job.state = RoutingJobState.CANCELLED;
    } else if (timedOut) {
      job.state = RoutingJobState.TIMED_OUT;
    } else {
      job.state = RoutingJobState.COMPLETED;
    }
    RoutingJobSummaryLog.logJobFinished(job, pipeline, Instant.now());

    BoardStatistics stats = new BoardStatistics(board, null, false);
    int unrouted = stats.connections != null ? stats.connections.incompleteCount : 0;

    String errorMessage = null;
    if (cancelled) {
      errorMessage = "Routing was cancelled";
    } else if (timedOut) {
      errorMessage = "Routing timed out";
    }

    Collection<ClearanceViolation> violations = Collections.emptyList();
    if (runDrc && !hardCancelled) {
      try {
        violations = new DesignRulesChecker(board, null).getAllClearanceViolations();
      } catch (Exception e) {
        FRLogger.warn("DRC check encountered an error: " + e.getMessage());
        if (errorMessage == null) {
          errorMessage = "DRC check failed: " + e.getMessage();
        }
      }
    }

    byte[] sesBytes = new byte[0];
    if (computeSes && !hardCancelled) {
      try {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        SesWriter.write(board, baos, job.name != null ? job.name : "board.dsn");
        sesBytes = baos.toByteArray();
      } catch (Exception e) {
        FRLogger.error("Failed to serialize SES output", e);
        if (errorMessage == null) {
          errorMessage = "SES serialization failed: " + e.getMessage();
        }
      }
    }

    long executionTimeMillis = System.currentTimeMillis() - startTime;
    boolean completed = !cancelled && errorMessage == null && unrouted == 0 && violations.isEmpty();

    return new HeadlessRoutingResult(
        completed,
        cancelled,
        unrouted,
        violations,
        stats,
        sesBytes,
        executionTimeMillis,
        errorMessage,
        board);
  }

  /** Convenience method: routes a board given raw DSN bytes with default settings. */
  public static HeadlessRoutingResult route(byte[] dsnBytes) {
    return route(HeadlessRoutingRequest.of(dsnBytes));
  }

  /** Convenience method: routes a board given DSN string content with default settings. */
  public static HeadlessRoutingResult route(String dsnContent) {
    return route(HeadlessRoutingRequest.of(dsnContent));
  }

  /** Convenience method: routes a board given a DSN input stream with default settings. */
  public static HeadlessRoutingResult route(InputStream dsnStream) throws IOException {
    return route(HeadlessRoutingRequest.of(dsnStream));
  }

  private static void notifyProgress(
      HeadlessRoutingProgressListener listener, HeadlessRoutingProgress progress) {
    if (listener != null) {
      try {
        listener.onProgress(progress);
      } catch (RuntimeException e) {
        FRLogger.warn("Progress listener threw exception: " + e.getMessage());
      }
    }
  }

  private static void notifyCheckpoint(
      HeadlessCheckpointListener listener, HeadlessRoutingCheckpoint checkpoint) {
    if (listener != null) {
      try {
        listener.onCheckpoint(checkpoint);
      } catch (RuntimeException e) {
        FRLogger.warn("Checkpoint listener threw exception: " + e.getMessage());
      }
    }
  }

  private static byte[] serializeSes(RoutingBoard board, String designName) {
    try {
      ByteArrayOutputStream baos = new ByteArrayOutputStream();
      SesWriter.write(board, baos, designName != null ? designName : "board.dsn");
      return baos.toByteArray();
    } catch (Exception e) {
      FRLogger.warn("Failed to serialize SES checkpoint: " + e.getMessage());
      return new byte[0];
    }
  }

  private static byte[] serializeKiCadJson(RoutingBoard board, String designName) {
    try {
      String json =
          app.freerouting.io.kicad.KiCadJsonWriter.write(
              board, designName != null ? designName : "board.json");
      return json != null ? json.getBytes(java.nio.charset.StandardCharsets.UTF_8) : new byte[0];
    } catch (Exception e) {
      FRLogger.warn("Failed to serialize KiCad JSON checkpoint: " + e.getMessage());
      return new byte[0];
    }
  }

  /** Standalone DRC check for an in-memory routing board. */
  public static Collection<ClearanceViolation> checkDrc(RoutingBoard board) {
    if (board == null) {
      return Collections.emptyList();
    }
    return new DesignRulesChecker(board, null).getAllClearanceViolations();
  }

  /**
   * Standalone DRC check for a board represented by DSN bytes.
   *
   * @throws IllegalArgumentException if {@code dsnBytes} is null, empty, or fails to parse
   * @throws UncheckedIOException if an I/O error occurs while reading the DSN bytes
   */
  public static Collection<ClearanceViolation> checkDrc(byte[] dsnBytes) {
    if (dsnBytes == null || dsnBytes.length == 0) {
      throw new IllegalArgumentException("dsnBytes must not be null or empty");
    }
    BoardReadResult result = DsnReader.readBoard(dsnBytes, null, null, "drc_check.dsn");
    if (result instanceof BoardReadResult.Success s) {
      return checkDrc((RoutingBoard) s.board());
    } else if (result instanceof BoardReadResult.OutlineMissing o) {
      return checkDrc((RoutingBoard) o.board());
    } else if (result instanceof BoardReadResult.ParseError p) {
      throw new IllegalArgumentException(
          "DSN parse error at '" + p.location() + "': " + p.detail());
    } else if (result instanceof BoardReadResult.IoError io) {
      throw new UncheckedIOException("DSN IO error", io.cause());
    }
    throw new IllegalArgumentException("Unknown DSN board read result");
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

  private static Long parseDeadlineMillis(long startTimeMillis, String timeoutString) {
    if (timeoutString == null || timeoutString.isBlank()) {
      return null;
    }
    String[] parts = timeoutString.trim().split(":");
    if (parts.length != 3) {
      return null;
    }
    try {
      long hours = Long.parseLong(parts[0]);
      long minutes = Long.parseLong(parts[1]);
      long seconds = Long.parseLong(parts[2]);
      long totalMillis = ((hours * 3600L) + (minutes * 60L) + seconds) * 1000L;
      return totalMillis > 0 ? startTimeMillis + totalMillis : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
