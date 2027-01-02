package app.freerouting.cli.daemon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.settings.CliApplicationSettings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.startup.LoggingBootstrap;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DaemonSettingsAndBootstrapTest {

  @Test
  void parsesDaemonModeCaseInsensitively() {
    assertEquals(
        CliApplicationSettings.DaemonMode.NONE,
        CliApplicationSettings.DaemonMode.parseOrNull("none"));
    assertEquals(
        CliApplicationSettings.DaemonMode.STDIO,
        CliApplicationSettings.DaemonMode.parseOrNull("STDIO"));
    assertEquals(
        CliApplicationSettings.DaemonMode.PIPE,
        CliApplicationSettings.DaemonMode.parseOrNull(" pipe "));
    assertNull(CliApplicationSettings.DaemonMode.parseOrNull("tcp"));
    assertNull(CliApplicationSettings.DaemonMode.parseOrNull(null));
  }

  @Test
  void appliesAndValidatesDaemonCliArgumentsInGlobalSettings() {
    GlobalSettings settings = new GlobalSettings();
    assertEquals(CliApplicationSettings.DaemonMode.NONE, settings.cliSettings.daemon);
    assertEquals(CliApplicationSettings.DEFAULT_DAEMON_PIPE_NAME, settings.cliSettings.daemonPipe);
    assertEquals(
        CliApplicationSettings.DEFAULT_DAEMON_MAX_FRAME_BYTES,
        settings.cliSettings.daemonMaxFrameBytes);
    assertEquals(0L, settings.cliSettings.daemonParentPid);
    assertEquals(0, settings.cliSettings.daemonIdleTimeoutSeconds);

    settings.applyCommandLineArguments(
        new String[] {
          "--cli.daemon=stdio",
          "--cli.daemon_pipe=custom-pipe-1",
          "--cli.daemon_max_frame_bytes=2048",
          "--cli.daemon_parent_pid=12345",
          "--cli.daemon_idle_timeout_seconds=60"
        });
    assertEquals(CliApplicationSettings.DaemonMode.STDIO, settings.cliSettings.daemon);
    assertEquals("custom-pipe-1", settings.cliSettings.daemonPipe);
    assertEquals(2048, settings.cliSettings.daemonMaxFrameBytes);
    assertEquals(12345L, settings.cliSettings.daemonParentPid);
    assertEquals(60, settings.cliSettings.daemonIdleTimeoutSeconds);

    assertFalse(settings.setValue("cli.daemon", "socket"));
    assertFalse(settings.setValue("cli.daemon_pipe", "   "));
    assertFalse(settings.setValue("cli.daemon_max_frame_bytes", "-10"));
    assertFalse(settings.setValue("cli.daemon_max_frame_bytes", "abc"));
    assertFalse(settings.setValue("cli.daemon_parent_pid", "-1"));
    assertFalse(settings.setValue("cli.daemon_parent_pid", "abc"));
    assertFalse(settings.setValue("cli.daemon_idle_timeout_seconds", "-5"));
    assertFalse(settings.setValue("cli.daemon_idle_timeout_seconds", "xyz"));
    assertEquals(CliApplicationSettings.DaemonMode.STDIO, settings.cliSettings.daemon);
    assertEquals("custom-pipe-1", settings.cliSettings.daemonPipe);
    assertEquals(2048, settings.cliSettings.daemonMaxFrameBytes);
    assertEquals(12345L, settings.cliSettings.daemonParentPid);
    assertEquals(60, settings.cliSettings.daemonIdleTimeoutSeconds);
  }

  @Test
  void triggersParentWatchdogWhenWatchedProcessExits() throws Exception {
    CountDownLatch exited = new CountDownLatch(1);
    boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    String[] command =
        isWindows
            ? new String[] {"cmd.exe", "/c", "ping -n 6 127.0.0.1 >nul"}
            : new String[] {"sh", "-c", "sleep 5"};
    Process shortLived = new ProcessBuilder(command).start();
    try {
      var future = DaemonRunner.startParentWatchdog(shortLived.pid(), exited::countDown);
      assertFalse(exited.await(150, TimeUnit.MILLISECONDS));
      shortLived.destroyForcibly();
      assertTrue(shortLived.waitFor(5, TimeUnit.SECONDS));
      assertTrue(exited.await(5, TimeUnit.SECONDS));
      if (future != null) {
        future.cancel(false);
      }
    } finally {
      shortLived.destroyForcibly();
    }
  }

  @Test
  void detectsStdioDaemonArgsBeforeLoggingBootstrap() {
    assertTrue(LoggingBootstrap.isStdioDaemonRequested(new String[] {"--cli.daemon=stdio"}));
    assertTrue(LoggingBootstrap.isStdioDaemonRequested(new String[] {"--cli.daemon=STDIO"}));
    assertTrue(LoggingBootstrap.isStdioProtocolRequested(new String[] {"--cli.daemon=stdio"}));
    assertFalse(LoggingBootstrap.isStdioDaemonRequested(new String[] {"--cli.daemon=pipe"}));
    assertFalse(LoggingBootstrap.isStdioDaemonRequested(new String[] {"-de", "board.dsn"}));
  }
}
