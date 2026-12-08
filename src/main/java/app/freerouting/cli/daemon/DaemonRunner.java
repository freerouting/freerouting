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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Entry point for running {@code freerouting-cli} in persistent daemon / IPC mode. */
public final class DaemonRunner {

  private static final long SHUTDOWN_WAIT_MS = 5000L;

  private DaemonRunner() {}

  /**
   * Starts the configured daemon transport and runs the accept/session loop until {@code shutdown},
   * EOF (in {@code stdio} mode), or JVM termination.
   *
   * @return process exit code ({@code 0} on clean exit, {@code 1} on startup/transport error)
   */
  public static int run(GlobalSettings globalSettings, InputStream stdioIn, PrintStream stdioOut) {
    CliApplicationSettings cli = globalSettings.cliSettings;
    IpcServerTransport transport;
    try {
      transport = createTransport(cli, stdioIn, stdioOut);
    } catch (Exception e) {
      FRLogger.error("Failed to initialize CLI daemon transport: " + e.getMessage(), e);
      return 1;
    }

    AtomicReference<DaemonConnectionSession> currentSession = new AtomicReference<>();
    CountDownLatch loopFinished = new CountDownLatch(1);
    Thread shutdownHook =
        new Thread(
            () -> {
              DaemonConnectionSession session = currentSession.get();
              if (session != null) {
                session.requestHardCancelActive();
              }
              transport.requestShutdown();
              try {
                loopFinished.await(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS);
              } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
              }
            },
            "cli-daemon-shutdown-hook");
    Runtime.getRuntime().addShutdownHook(shutdownHook);

    try (transport) {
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
    } catch (Exception e) {
      FRLogger.error("CLI daemon transport error: " + e.getMessage(), e);
      return 1;
    } finally {
      loopFinished.countDown();
      try {
        Runtime.getRuntime().removeShutdownHook(shutdownHook);
      } catch (IllegalStateException _) {
        // JVM is already shutting down
      }
    }
  }

  private static IpcServerTransport createTransport(
      CliApplicationSettings cli, InputStream stdioIn, PrintStream stdioOut) throws IOException {
    return switch (cli.daemon) {
      case STDIO -> new StdioServerTransport(stdioIn, stdioOut);
      case PIPE -> {
        String pipeName =
            cli.daemonPipe != null && !cli.daemonPipe.isBlank()
                ? cli.daemonPipe
                : CliApplicationSettings.DEFAULT_DAEMON_PIPE_NAME;
        yield new WindowsNamedPipeServerTransport(pipeName);
      }
      case NONE -> throw new IllegalStateException("Daemon mode is NONE");
    };
  }
}
