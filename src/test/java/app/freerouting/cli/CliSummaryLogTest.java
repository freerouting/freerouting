package app.freerouting.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.logger.FRLogger;
import app.freerouting.logger.LogEntry;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.ApiSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A CLI run logs the same summary lines as a job run by the scheduler: the end of the auto-routing
 * stage with the unrouted count, and the final state of the job. Scripts read both.
 */
class CliSummaryLogTest {

  @Test
  void cliRunLogsRoutingStageAndJobSummary(@TempDir Path tempDir) throws Exception {
    Path dsnFile = tempDir.resolve("board.dsn");
    try (var is = DsnTestFixtures.openResource("Issue508-DAC2020_bm01.dsn")) {
      Files.write(dsnFile, is.readAllBytes());
    }

    RouterSettings overrides = new RouterSettings();
    overrides.fanout.enabled = false;
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 10;
    overrides.optimizer.enabled = false;
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = dsnFile.toString();
    settings.initialOutputFile = tempDir.resolve("board.ses").toString();
    settings.settingsMergerProtype =
        new SettingsMerger(new DefaultSettings(), new ApiSettings(overrides));

    int mark = FRLogger.getLogEntries().getEntries(null, null).length;
    CliRunner.initializeCli(settings);
    LogEntry[] entries = FRLogger.getLogEntries().getEntries(null, null);
    List<String> messages =
        Arrays.stream(entries, Math.min(mark, entries.length), entries.length)
            .map(LogEntry::getMessage)
            .toList();

    assertEquals(
        1,
        messages.stream()
            .filter(m -> m.contains("Auto-routing stage ") && m.contains(" unrouted and "))
            .count(),
        "the end of the auto-routing stage is logged once, with the unrouted count");
    assertTrue(
        messages.stream().anyMatch(m -> m.contains("' finished with state: ")),
        "the final state of the job is logged");
  }
}
