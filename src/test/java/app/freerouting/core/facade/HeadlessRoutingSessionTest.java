package app.freerouting.core.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.cli.CliRunner;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.ApiSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit and parity tests for {@link HeadlessRoutingSession} verifying zero-disk stream setup and
 * parity with file-based {@link CliRunner} execution.
 */
class HeadlessRoutingSessionTest {

  private static final String FIXTURE = "Issue508-DAC2020_bm01.dsn";

  private static final String SAMPLE_RULES =
      "(rules PCB parity_board (autoroute_settings (autoroute on) (via_costs 77)"
          + " (start_ripup_costs 123)))\n";

  private static final String SAMPLE_KICAD_PRO =
      """
      {
        "board": {
          "design_settings": {
            "rules": {
              "min_track_width": 0.25,
              "min_copper_edge_clearance": 0.4,
              "min_hole_clearance": 0.35
            }
          }
        }
      }
      """;

  @Test
  void testStreamSessionLoadsDsnRulesAndKiCadProjectWithoutDisk() throws Exception {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    HeadlessRoutingSession session =
        HeadlessRoutingSession.builder()
            .designStream(new ByteArrayInputStream(dsnBytes))
            .designName("parity_board.dsn")
            .rulesStream(new ByteArrayInputStream(SAMPLE_RULES.getBytes(StandardCharsets.UTF_8)))
            .rulesName("parity_board.rules")
            .kicadProjectStream(
                new ByteArrayInputStream(SAMPLE_KICAD_PRO.getBytes(StandardCharsets.UTF_8)))
            .kicadProjectName("parity_board.kicad_pro")
            .prepare();

    assertNotNull(session.board(), "Board should be constructed from stream");
    assertNotNull(session.routerSettings(), "Merged routerSettings should be populated");
    assertNotNull(session.routingJob().kicadProject, "KiCad project should be parsed in memory");

    // Verify .rules settings (priority 40)
    assertEquals(77, session.routerSettings().scoring.viaCosts);
    assertEquals(123, session.routerSettings().scoring.startRipupCosts);

    // Verify .kicad_pro settings (priority 25)
    assertEquals(250.0, session.routerSettings().neckWidthUm, 1e-6);
    assertEquals(400.0, session.routerSettings().copperToEdgeClearanceUm, 1e-6);
    assertEquals(350.0, session.routerSettings().holeClearanceUm, 1e-6);
    assertTrue(
        session.board().rules.getMinAllowedTraceHalfWidth() > 0,
        "KiCad project min_track_width should constrain board minAllowedTraceHalfWidth");
  }

  @Test
  void testStreamSessionGivesTheCourtyardsOfTheKiCadBoardToTheDesignRules() throws Exception {
    String dir = "Issue283-UnconnectedTracesUnderPads/";
    FRLogger.getLogEntries().clear();

    HeadlessRoutingSession session =
        HeadlessRoutingSession.builder()
            .designBytes(
                Files.readAllBytes(TestFixtures.resolvePath(dir + "Natural_Tone_Preamp.dsn")))
            .designName("Natural_Tone_Preamp.dsn")
            .kicadDesignRulesContent(
                "(version 1)\n"
                    + "(rule near_u7 (condition \"A.intersectsCourtyard('U7')\")"
                    + " (constraint clearance (min 0.5mm)))\n")
            .kicadDesignRulesName("courtyard.kicad_dru")
            .kicadBoardBytes(
                Files.readAllBytes(TestFixtures.resolvePath(dir + "Natural_Tone_Preamp.kicad_pcb")))
            .kicadBoardName("Natural_Tone_Preamp.kicad_pcb")
            .prepare();

    assertNotNull(session.routingJob().kicadCourtyards);
    assertNotNull(session.routingJob().kicadFootprintLocks);
    String logs = FRLogger.getLogEntries().getAsString();
    assertTrue(logs.contains("rule 'near_u7': the courtyards are tested for the pins"), logs);
  }

  @Test
  void testCliFileRunAndInMemoryStreamRequestProduceIdenticalRoutingOutput(@TempDir Path tempDir)
      throws Exception {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    // 1. File-based CLI run with .dsn + .rules + .kicad_pro
    Path dsnFile = tempDir.resolve("parity_board.dsn");
    Path rulesFile = tempDir.resolve("parity_board.rules");
    Path kicadProFile = tempDir.resolve("parity_board.kicad_pro");
    Path cliOutputFile = tempDir.resolve("parity_out.ses");
    Files.write(dsnFile, dsnBytes);
    Files.writeString(rulesFile, SAMPLE_RULES, StandardCharsets.UTF_8);
    Files.writeString(kicadProFile, SAMPLE_KICAD_PRO, StandardCharsets.UTF_8);

    RouterSettings overrides = new RouterSettings();
    overrides.fanout.enabled = false;
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 10;
    overrides.optimizer.enabled = false;

    GlobalSettings cliSettings = new GlobalSettings();
    cliSettings.initialInputFile = dsnFile.toString();
    cliSettings.initialRulesFile = rulesFile.toString();
    cliSettings.initialKiCadProjectFile = kicadProFile.toString();
    cliSettings.initialOutputFile = cliOutputFile.toString();
    cliSettings.settingsMergerProtype =
        new SettingsMerger(new DefaultSettings(), new ApiSettings(overrides));

    boolean cliOk = CliRunner.initializeCli(cliSettings);
    assertTrue(cliOk, "CLI run should succeed");
    assertEquals(0, cliSettings.cliExitCode);
    String cliSes = Files.readString(cliOutputFile, StandardCharsets.UTF_8);
    assertFalse(cliSes.isBlank(), "CLI SES output should not be empty");

    // 2. Pure in-memory stream request via HeadlessRoutingRequest -> FreeroutingHeadlessEngine
    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnStream(new ByteArrayInputStream(dsnBytes))
            .designName("parity_board")
            .rulesContent(SAMPLE_RULES)
            .rulesName("parity_board.rules")
            .kicadProjectStream(
                new ByteArrayInputStream(SAMPLE_KICAD_PRO.getBytes(StandardCharsets.UTF_8)))
            .kicadProjectName("parity_board.kicad_pro")
            .settings(overrides)
            .runDrc(false)
            .computeSes(true)
            .build();

    HeadlessRoutingResult engineResult = FreeroutingHeadlessEngine.route(request);
    assertTrue(engineResult.isSuccess(), "In-memory engine run should succeed");
    String engineSes = engineResult.sesContent();
    assertFalse(engineSes.isBlank(), "Engine SES output should not be empty");

    assertEquals(
        cliSes,
        engineSes,
        "File-based CLI run and in-memory stream request must produce identical SES output");
  }

  @Test
  void testInvalidKiCadProjectThrowsSessionSetupException() throws Exception {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    assertThrows(
        HeadlessRoutingSession.SessionSetupException.class,
        () ->
            HeadlessRoutingSession.builder()
                .designBytes(dsnBytes)
                .designName(FIXTURE)
                .kicadProjectContent("{not valid json")
                .kicadProjectName("broken.kicad_pro")
                .prepare());
  }

  @Test
  void testLargerMinimumConnectionWidthConstrainsBoardMinAllowedTraceHalfWidth() throws Exception {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    String kicadPro =
        """
        {
          "board": {
            "design_settings": {
              "rules": {
                "min_track_width": 0.15,
                "min_connection": 0.25
              }
            }
          }
        }
        """;

    HeadlessRoutingSession session =
        HeadlessRoutingSession.builder()
            .designStream(new ByteArrayInputStream(dsnBytes))
            .designName("min_connection.dsn")
            .kicadProjectContent(kicadPro)
            .kicadProjectName("min_connection.kicad_pro")
            .prepare();

    int expectedMinHalfWidth =
        (int) Math.ceil(session.board().communication.physicalToBoard(250.0, Unit.UM) / 2);
    assertEquals(
        expectedMinHalfWidth,
        session.board().rules.getMinAllowedTraceHalfWidth(),
        "Board minAllowedTraceHalfWidth should reflect the larger min_connection width (250 um)");
  }
}
