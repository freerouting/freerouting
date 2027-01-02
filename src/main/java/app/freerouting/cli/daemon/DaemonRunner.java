package app.freerouting.cli.daemon;

import app.freerouting.cli.daemon.transport.IpcChannel;
import app.freerouting.cli.daemon.transport.IpcServerTransport;
import app.freerouting.cli.daemon.transport.StdioServerTransport;
import app.freerouting.cli.daemon.transport.WindowsNamedPipeServerTransport;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.CliApplicationSettings;
import app.freerouting.settings.GlobalSettings;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Entry point for running {@code freerouting-cli} in persistent daemon / IPC mode. */
public final class DaemonRunner {

  private static final long SHUTDOWN_WAIT_MS = 5000L;

  private DaemonRunner() {}

  /**
   * Starts the configured daemon transport and runs the accept/session loop until {@code shutdown},
   * EOF (in {@code stdio} mode), idle accept timeout, parent process exit, or JVM termination.
   *
   * @return process exit code ({@code 0} on clean exit, {@code 1} on startup/transport error)
   */
  public static int run(GlobalSettings globalSettings, InputStream stdioIn, PrintStream stdioOut) {
    CliApplicationSettings cli = globalSettings.cliSettings;
    if (cli.daemonParentPid > 0L && cli.daemonParentPid == ProcessHandle.current().pid()) {
      FRLogger.warn(
          "Ignoring cli.daemon_parent_pid="
              + cli.daemonParentPid
              + " because it matches the daemon's own PID.");
    } else if (cli.daemonParentPid > 0L && !isParentAlive(cli.daemonParentPid)) {
      FRLogger.info(
          "Parent process " + cli.daemonParentPid + " is no longer running; exiting CLI daemon.");
      return 0;
    }

    IpcServerTransport transport;
    try {
      transport = createTransport(cli, stdioIn, stdioOut);
    } catch (Exception e) {
      FRLogger.error("Failed to initialize CLI daemon transport: " + e.getMessage(), e);
      return 1;
    }

    AtomicReference<DaemonConnectionSession> currentSession = new AtomicReference<>();
    AtomicBoolean shuttingDown = new AtomicBoolean(false);
    CountDownLatch loopFinished = new CountDownLatch(1);
    Runnable triggerShutdown =
        () -> {
          DaemonConnectionSession session = currentSession.get();
          if (session != null) {
            session.requestHardCancelActive();
          }
          transport.requestShutdown();
        };

    long watchedParentPid =
        cli.daemonParentPid == ProcessHandle.current().pid() ? 0L : cli.daemonParentPid;
    CompletableFuture<ProcessHandle> parentExitFuture =
        startParentWatchdog(
            watchedParentPid,
            () -> {
              if (shuttingDown.get()) {
                return;
              }
              FRLogger.info(
                  "Parent process " + watchedParentPid + " exited; shutting down CLI daemon.");
              triggerShutdown.run();
            });

    Thread shutdownHook =
        new Thread(
            () -> {
              if (!shuttingDown.get()) {
                triggerShutdown.run();
              }
              try {
                loopFinished.await(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS);
              } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
              }
            },
            "cli-daemon-shutdown-hook");
    Runtime.getRuntime().addShutdownHook(shutdownHook);

    try (transport) {
      try {
        int maxFrameBytes =
            cli.daemonMaxFrameBytes > 0
                ? cli.daemonMaxFrameBytes
                : CliApplicationSettings.DEFAULT_DAEMON_MAX_FRAME_BYTES;

        while (true) {
          IpcChannel channel = transport.acceptNext();
          if (channel == null) {
            break;
          }
          try (channel) {
            DaemonConnectionSession session =
                new DaemonConnectionSession(
                    globalSettings, channel, transport.transportName(), maxFrameBytes);
            currentSession.set(session);
            boolean explicitShutdown = session.run();
            currentSession.set(null);
            if (explicitShutdown) {
              break;
            }
          }
        }
        return 0;
      } finally {
        shuttingDown.set(true);
        if (parentExitFuture != null) {
          parentExitFuture.cancel(false);
        }
      }
    } catch (Exception e) {
      FRLogger.error("CLI daemon transport error: " + e.getMessage(), e);
      return 1;
    } finally {
      shuttingDown.set(true);
      loopFinished.countDown();
      try {
        Runtime.getRuntime().removeShutdownHook(shutdownHook);
      } catch (IllegalStateException _) {
        // JVM is already shutting down
      }
    }
  }

  static boolean isParentAlive(long parentPid) {
    return ProcessHandle.of(parentPid).map(ProcessHandle::isAlive).orElse(false);
  }

  static CompletableFuture<ProcessHandle> startParentWatchdog(
      long parentPid, Runnable onParentExit) {
    if (parentPid <= 0L) {
      return null;
    }
    Optional<ProcessHandle> handleOpt = ProcessHandle.of(parentPid);
    if (handleOpt.isEmpty() || !handleOpt.get().isAlive()) {
      onParentExit.run();
      return CompletableFuture.completedFuture(null);
    }
    CompletableFuture<ProcessHandle> future = handleOpt.get().onExit();
    future.thenRun(onParentExit);
    return future;
  }

  private static IpcServerTransport createTransport(
      CliApplicationSettings cli, InputStream stdioIn, PrintStream stdioOut) throws IOException {
    return switch (cli.daemon) {
      case STDIO -> {
        if (cli.daemonIdleTimeoutSeconds > 0) {
          FRLogger.warn(
              "cli.daemon_idle_timeout_seconds="
                  + cli.daemonIdleTimeoutSeconds
                  + " is only supported with --cli.daemon=pipe and will be ignored in stdio mode.");
        }
        yield new StdioServerTransport(stdioIn, stdioOut);
      }
      case PIPE -> {
        String pipeName =
            cli.daemonPipe != null && !cli.daemonPipe.isBlank()
                ? cli.daemonPipe
                : CliApplicationSettings.DEFAULT_DAEMON_PIPE_NAME;
        long idleTimeoutMs =
            cli.daemonIdleTimeoutSeconds > 0 ? cli.daemonIdleTimeoutSeconds * 1000L : 0L;
        yield new WindowsNamedPipeServerTransport(pipeName, idleTimeoutMs);
      }
      case NONE -> throw new IllegalStateException("Daemon mode is NONE");
    };
  }
}
