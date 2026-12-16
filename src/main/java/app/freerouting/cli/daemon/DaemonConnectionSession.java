package app.freerouting.cli.daemon;

import app.freerouting.cli.daemon.transport.FrameTooLargeException;
import app.freerouting.cli.daemon.transport.IpcChannel;
import app.freerouting.constants.Constants;
import app.freerouting.core.facade.CancellationToken;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.util.VersionChecker;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Handles one connected {@link IpcChannel} lifecycle: emits {@code ready}, reads NDJSON commands,
 * executes at most one active {@code route}/{@code drc} job on a background worker thread, and
 * dispatches {@code ping}, {@code soft_cancel}, {@code hard_cancel}, and {@code shutdown}
 * immediately on the reader thread.
 */
public final class DaemonConnectionSession {

  private static final long CANCEL_WAIT_MS = 5000L;

  private record ActiveJob(
      String jobId,
      CancellationToken.Controllable token,
      boolean cancellable,
      AtomicReference<Future<?>> futureRef) {}

  private final GlobalSettings globalSettings;
  private final IpcChannel channel;
  private final String transportName;
  private final int maxFrameBytes;
  private final AtomicReference<ActiveJob> activeJob = new AtomicReference<>();

  /** Creates a connection session bound to {@code channel}. */
  public DaemonConnectionSession(
      GlobalSettings globalSettings, IpcChannel channel, String transportName, int maxFrameBytes) {
    this.globalSettings = Objects.requireNonNull(globalSettings);
    this.channel = Objects.requireNonNull(channel);
    this.transportName = Objects.requireNonNull(transportName);
    this.maxFrameBytes = maxFrameBytes > 0 ? maxFrameBytes : 64 * 1024 * 1024;
  }

  /**
   * Runs the blocking reader/control loop until client EOF, transport close, or {@code shutdown}.
   *
   * @return {@code true} if a {@code shutdown} command was explicitly received, {@code false} if
   *     the client disconnected/EOF occurred
   */
  public boolean run() {
    ExecutorService worker =
        Executors.newSingleThreadExecutor(
            r -> {
              Thread t = new Thread(r, "cli-daemon-worker");
              t.setDaemon(true);
              return t;
            });

    boolean explicitShutdown = false;
    AtomicBoolean sessionOpen = new AtomicBoolean(true);
    try {
      channel.writeLine(DaemonProtocol.readyFrame(transportName));
      startAsyncUpdateCheckIfEnabled(sessionOpen);

      while (true) {
        String line;
        try {
          line = channel.readLine(maxFrameBytes);
        } catch (FrameTooLargeException e) {
          DaemonJobRunner.safeWrite(
              channel, DaemonProtocol.errorFrame(null, "FRAME_TOO_LARGE", e.getMessage()));
          continue;
        }

        if (line == null) {
          break;
        }
        if (line.isBlank()) {
          continue;
        }

        DaemonProtocol.Command cmd;
        try {
          cmd = DaemonProtocol.parseCommand(line);
        } catch (DaemonProtocol.ProtocolException e) {
          DaemonJobRunner.safeWrite(
              channel, DaemonProtocol.errorFrame(e.requestId(), e.code(), e.getMessage()));
          continue;
        }

        switch (cmd) {
          case DaemonProtocol.PingCommand ping -> handlePing(ping);
          case DaemonProtocol.GetSchemaCommand getSchema -> handleGetSchema(getSchema);
          case DaemonProtocol.PauseCommand pause -> handlePause(pause);
          case DaemonProtocol.ResumeCommand resume -> handleResume(resume);
          case DaemonProtocol.CancelCommand cancel -> handleCancel(cancel);
          case DaemonProtocol.ShutdownCommand shutdown -> {
            handleShutdown(shutdown);
            explicitShutdown = true;
          }
          case DaemonProtocol.RouteCommand route -> submitRoute(worker, route);
          case DaemonProtocol.DrcCommand drc -> submitDrc(worker, drc);
        }

        if (explicitShutdown) {
          break;
        }
      }
    } catch (IOException e) {
      FRLogger.debug("Daemon connection read/write ended: " + e.getMessage());
    } finally {
      sessionOpen.set(false);
      cancelActiveAndWait(true);
      worker.shutdownNow();
    }
    return explicitShutdown;
  }

  private void startAsyncUpdateCheckIfEnabled(AtomicBoolean sessionOpen) {
    if (!globalSettings.pluginSettings.checkForUpdates) {
      return;
    }
    VersionChecker checker =
        new VersionChecker(
            Constants.FREEROUTING_VERSION,
            info -> {
              if (!sessionOpen.get()) {
                return;
              }
              DaemonJobRunner.safeWrite(
                  channel,
                  DaemonProtocol.updateAvailableFrame(
                      info.currentVersion(), info.latestVersion(), info.releaseUrl()));
            });
    Thread updateThread = new Thread(checker, "cli-daemon-version-check");
    updateThread.setDaemon(true);
    updateThread.start();
  }

  private void handleGetSchema(DaemonProtocol.GetSchemaCommand getSchema) {
    DaemonJobRunner.safeWrite(channel, DaemonProtocol.schemaFrame(getSchema.id()));
  }

  /** Requests immediate hard cancellation of any active job (e.g. on JVM shutdown). */
  public void requestHardCancelActive() {
    ActiveJob job = activeJob.get();
    if (job != null) {
      job.token().cancel();
    }
  }

  private void handlePing(DaemonProtocol.PingCommand ping) {
    ActiveJob job = activeJob.get();
    DaemonJobRunner.safeWrite(
        channel,
        DaemonProtocol.pongFrame(
            ping.id(),
            job != null,
            job != null && job.token().isPaused(),
            job != null ? job.jobId() : null));
  }

  private void handlePause(DaemonProtocol.PauseCommand pause) {
    ActiveJob job = activeJob.get();
    if (job == null) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              pause.id(), "pause", pause.targetId(), false, "No active job is running"));
      return;
    }
    if (pause.targetId() != null && !pause.targetId().equals(job.jobId())) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              pause.id(),
              "pause",
              pause.targetId(),
              false,
              "Active job id is '" + job.jobId() + "'"));
      return;
    }
    if (!job.cancellable()) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              pause.id(), "pause", job.jobId(), false, "DRC jobs do not support pause"));
      return;
    }
    boolean paused = job.token().pause();
    DaemonJobRunner.safeWrite(
        channel,
        DaemonProtocol.ackFrame(
            pause.id(),
            "pause",
            job.jobId(),
            paused,
            paused ? null : "Job is already paused or cancelled"));
  }

  private void handleResume(DaemonProtocol.ResumeCommand resume) {
    ActiveJob job = activeJob.get();
    if (job == null) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              resume.id(), "resume", resume.targetId(), false, "No active job is running"));
      return;
    }
    if (resume.targetId() != null && !resume.targetId().equals(job.jobId())) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              resume.id(),
              "resume",
              resume.targetId(),
              false,
              "Active job id is '" + job.jobId() + "'"));
      return;
    }
    if (!job.cancellable()) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              resume.id(), "resume", job.jobId(), false, "DRC jobs do not support resume"));
      return;
    }
    boolean resumed = job.token().resume();
    DaemonJobRunner.safeWrite(
        channel,
        DaemonProtocol.ackFrame(
            resume.id(),
            "resume",
            job.jobId(),
            resumed,
            resumed ? null : "Job is not currently paused"));
  }

  private void handleCancel(DaemonProtocol.CancelCommand cancel) {
    String commandName = cancel.hard() ? "hard_cancel" : "soft_cancel";
    ActiveJob job = activeJob.get();
    if (job == null) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              cancel.id(), commandName, cancel.targetId(), false, "No active job is running"));
      return;
    }
    if (cancel.targetId() != null && !cancel.targetId().equals(job.jobId())) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              cancel.id(),
              commandName,
              cancel.targetId(),
              false,
              "Active job id is '" + job.jobId() + "'"));
      return;
    }

    if (!job.cancellable()) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.ackFrame(
              cancel.id(),
              commandName,
              job.jobId(),
              false,
              "DRC jobs do not support cancellation"));
      return;
    }

    if (cancel.hard()) {
      job.token().cancel();
    } else {
      job.token().softCancel();
    }
    DaemonJobRunner.safeWrite(
        channel, DaemonProtocol.ackFrame(cancel.id(), commandName, job.jobId(), true, null));
  }

  private void handleShutdown(DaemonProtocol.ShutdownCommand shutdown) {
    cancelActiveAndWait(shutdown.hardCancel());
    DaemonJobRunner.safeWrite(
        channel, DaemonProtocol.ackFrame(shutdown.id(), "shutdown", null, true, null));
  }

  private void submitRoute(ExecutorService worker, DaemonProtocol.RouteCommand route) {
    String jobId =
        route.id() != null && !route.id().isBlank() ? route.id() : UUID.randomUUID().toString();
    CancellationToken.Controllable token = CancellationToken.create();
    ActiveJob newJob = new ActiveJob(jobId, token, true, new AtomicReference<>());
    if (!activeJob.compareAndSet(null, newJob)) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.errorFrame(route.id(), "BUSY", "A routing or DRC job is already running"));
      return;
    }

    Future<?> future =
        worker.submit(
            () -> {
              try {
                DaemonJobRunner.executeRoute(
                    globalSettings,
                    jobId,
                    route,
                    token,
                    channel,
                    () -> activeJob.compareAndSet(newJob, null));
              } catch (Throwable t) {
                FRLogger.error("Unhandled error in daemon route worker", t);
                DaemonJobRunner.safeWrite(
                    channel,
                    DaemonProtocol.errorFrame(
                        jobId, "INTERNAL_ERROR", "Internal error: " + t.getMessage()));
              } finally {
                activeJob.compareAndSet(newJob, null);
              }
            });
    newJob.futureRef().set(future);
  }

  private void submitDrc(ExecutorService worker, DaemonProtocol.DrcCommand drc) {
    String jobId =
        drc.id() != null && !drc.id().isBlank() ? drc.id() : UUID.randomUUID().toString();
    CancellationToken.Controllable token = CancellationToken.create();
    ActiveJob newJob = new ActiveJob(jobId, token, false, new AtomicReference<>());
    if (!activeJob.compareAndSet(null, newJob)) {
      DaemonJobRunner.safeWrite(
          channel,
          DaemonProtocol.errorFrame(drc.id(), "BUSY", "A routing or DRC job is already running"));
      return;
    }

    Future<?> future =
        worker.submit(
            () -> {
              try {
                DaemonJobRunner.executeDrc(
                    globalSettings,
                    jobId,
                    drc,
                    channel,
                    () -> activeJob.compareAndSet(newJob, null));
              } catch (Throwable t) {
                FRLogger.error("Unhandled error in daemon DRC worker", t);
                DaemonJobRunner.safeWrite(
                    channel,
                    DaemonProtocol.errorFrame(
                        jobId, "INTERNAL_ERROR", "Internal error: " + t.getMessage()));
              } finally {
                activeJob.compareAndSet(newJob, null);
              }
            });
    newJob.futureRef().set(future);
  }

  private void cancelActiveAndWait(boolean hardCancel) {
    ActiveJob job = activeJob.get();
    if (job == null) {
      return;
    }
    if (hardCancel) {
      job.token().cancel();
    } else {
      job.token().softCancel();
    }
    Future<?> future = job.futureRef().get();
    if (future != null) {
      try {
        future.get(CANCEL_WAIT_MS, TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } catch (ExecutionException | TimeoutException e) {
        FRLogger.debug(
            "Timed out or failed waiting for active daemon job to unwind: " + e.getMessage());
      }
    }
  }
}
