package app.freerouting.gui.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.core.RoutingJob;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.DefaultSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A DSN design opened from the GUI gets the KiCad files lying next to it with {@code
 * feature_flags.load_adjacent_files}, and never keeps those of the previous design.
 */
class AdjacentKiCadFilesPromptTest {

  private static final String PROJECT =
      "{\"board\": {\"design_settings\": {\"rules\": {\"min_track_width\": 0.2}}}}";

  @TempDir Path dir;

  @Test
  void withTheFlagTheAdjacentProjectIsLoadedWithoutAsking() throws Exception {
    GlobalSettings settings = new GlobalSettings();
    settings.featureFlags.loadAdjacentFiles = true;
    Path project = dir.resolve("board.kicad_pro");

    assertTrue(AdjacentKiCadFilesPrompt.shouldLoad(List.of(project), settings));
    assertFalse(AdjacentKiCadFilesPrompt.shouldLoad(List.of(), settings));
  }

  @Test
  void theFilesOfThePreviousDesignAreDropped() throws Exception {
    GlobalSettings settings = new GlobalSettings();
    settings.featureFlags.loadAdjacentFiles = true;
    SettingsMerger merger = new SettingsMerger(new DefaultSettings());
    RoutingJob job = new RoutingJob();

    Path board = Files.writeString(dir.resolve("board.dsn"), "(pcb board)");
    Files.writeString(dir.resolve("board.kicad_pro"), PROJECT);
    AdjacentKiCadFilesPrompt.prepareOpenedDesign(job, board.toFile(), settings, merger);
    assertNotNull(job.kicadProject);
    assertEquals(200.0, merger.merge().getNeckWidthUm(), 1e-9);

    // another design, with nothing next to it: no dialog, and nothing of the first one is kept
    Path other = Files.writeString(dir.resolve("other.dsn"), "(pcb other)");
    AdjacentKiCadFilesPrompt.prepareOpenedDesign(job, other.toFile(), settings, merger);
    assertNull(job.kicadProject);
    assertEquals(0.0, merger.merge().getNeckWidthUm(), 1e-9);
  }
}
