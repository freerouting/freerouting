package app.freerouting.cli.daemon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.settings.CliApplicationSettings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.startup.LoggingBootstrap;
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

    settings.applyCommandLineArguments(
        new String[] {
          "--cli.daemon=stdio",
          "--cli.daemon_pipe=custom-pipe-1",
          "--cli.daemon_max_frame_bytes=2048"
        });
    assertEquals(CliApplicationSettings.DaemonMode.STDIO, settings.cliSettings.daemon);
    assertEquals("custom-pipe-1", settings.cliSettings.daemonPipe);
    assertEquals(2048, settings.cliSettings.daemonMaxFrameBytes);

    assertFalse(settings.setValue("cli.daemon", "socket"));
    assertFalse(settings.setValue("cli.daemon_pipe", "   "));
    assertFalse(settings.setValue("cli.daemon_max_frame_bytes", "-10"));
    assertFalse(settings.setValue("cli.daemon_max_frame_bytes", "abc"));
    assertEquals(CliApplicationSettings.DaemonMode.STDIO, settings.cliSettings.daemon);
    assertEquals("custom-pipe-1", settings.cliSettings.daemonPipe);
    assertEquals(2048, settings.cliSettings.daemonMaxFrameBytes);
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
