package app.freerouting.management;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.kicad.KiCadDesignRules;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.InputStream;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

/** The courtyards of the .kicad_pcb given with a job reach the translation of its .kicad_dru. */
class KiCadCourtyardRulesTest {

  private static final String DIR = "Issue283-UnconnectedTracesUnderPads/";

  @Test
  void theCourtyardsOfTheBoardFileReachTheDesignRules() throws Exception {
    RoutingJob job = new RoutingJob();
    job.routerSettings = new DefaultSettings().getSettings();
    job.kicadDesignRules =
        KiCadDesignRules.parse(
            "(version 1)\n"
                + "(rule near_u7 (condition \"A.intersectsCourtyard('U7')\")"
                + " (constraint clearance (min 0.5mm)))\n",
            "courtyard.kicad_dru");
    assertTrue(
        job.loadKiCadBoardZones(
            TestFixtures.resolvePath(DIR + "Natural_Tone_Preamp.kicad_pcb").toString()));
    assertNotNull(job.kicadCourtyards);
    assertNotNull(job.kicadFootprintLocks);
    HeadlessBoardManager manager = new HeadlessBoardManager(job);
    String dsn = DIR + "Natural_Tone_Preamp.dsn";
    try (InputStream input = Files.newInputStream(TestFixtures.resolvePath(dsn))) {
      BoardReadResult result = DsnReader.readBoard(input, null, null, dsn);
      manager.board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    }
    FRLogger.getLogEntries().clear();

    manager.applyRouterSettingsForLoadedBoard();

    String logs = FRLogger.getLogEntries().getAsString();
    assertTrue(logs.contains("rule 'near_u7': the courtyards are tested for the pins"), logs);
  }

  @Test
  void theCourtyardsAreForgottenWithTheOtherKiCadFiles() throws Exception {
    RoutingJob job = new RoutingJob();
    assertTrue(
        job.loadKiCadBoardZones(
            TestFixtures.resolvePath(DIR + "Natural_Tone_Preamp.kicad_pcb").toString()));
    assertNotNull(job.kicadCourtyards);
    assertNotNull(job.kicadFootprintLocks);

    job.clearKiCadFiles();

    assertNull(job.kicadCourtyards);
    assertNull(job.kicadFootprintLocks);
  }
}
