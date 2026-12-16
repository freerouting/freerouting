package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.constants.Constants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for command line argument parsing in GlobalSettings. Covers the -de argument (multiple file
 * types) and the general --key=value mechanism including string-array fields like
 * api_server.endpoints.
 */
class GlobalSettingsCommandLineTest {

  private GlobalSettings settings;

  @BeforeEach
  void setUp() {
    settings = new GlobalSettings();
  }

  @Test
  void versionIsRequestedByTheLongFlagOnly() {
    assertTrue(GlobalSettings.isVersionRequested(new String[] {"--version"}));
    assertTrue(GlobalSettings.isVersionRequested(new String[] {"-de", "board.dsn", "--version"}));
    assertFalse(GlobalSettings.isVersionRequested(new String[] {}));
    assertFalse(GlobalSettings.isVersionRequested(null));
    assertFalse(GlobalSettings.isVersionRequested(new String[] {"-v"}));
    assertFalse(GlobalSettings.isVersionRequested(new String[] {"--version=1.0"}));
    assertFalse(GlobalSettings.isVersionRequested(new String[] {"-de", "board.dsn"}));
  }

  @Test
  void versionLineNamesTheProductAndTheVersion() {
    assertEquals("Freerouting " + Constants.FREEROUTING_VERSION, GlobalSettings.getVersionLine());
  }

  @Test
  void versionFlagIsIgnoredWhileOtherArgumentsAreParsed() {
    String versionBefore = settings.version;
    settings.applyCommandLineArguments(new String[] {"--version", "-de", "myboard.dsn"});

    assertEquals(versionBefore, settings.version);
    assertFalse(settings.showHelpOption);
    assertEquals("myboard.dsn", settings.initialInputFile);
  }

  @Test
  void singleDsnFile() {
    String[] args = {"-de", "myboard.dsn"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertNull(settings.designSessionFilename);
    assertNull(settings.initialRulesFile);
  }

  @Test
  void dsnAndSesWithPlusSeparator() {
    String[] args = {"-de", "myboard.dsn+myboard.ses"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.ses", settings.designSessionFilename);
    assertNull(settings.initialRulesFile);
  }

  @Test
  void dsnAndRulesWithPlusSeparator() {
    String[] args = {"-de", "myboard.dsn+myboard.rules"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertNull(settings.designSessionFilename);
    assertEquals("myboard.rules", settings.initialRulesFile);
  }

  @Test
  void allThreeFilesWithPlusSeparator() {
    String[] args = {"-de", "myboard.dsn+myboard.ses+myboard.rules"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.ses", settings.designSessionFilename);
    assertEquals("myboard.rules", settings.initialRulesFile);
  }

  @Test
  void kicadDesignRulesFileWithTheDesign() {
    settings.applyCommandLineArguments(new String[] {"-de", "myboard.dsn+myboard.kicad_dru"});
    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.kicad_dru", settings.initialKiCadDesignRulesFile);
    assertNull(settings.initialRulesFile);

    settings = new GlobalSettings();
    settings.applyCommandLineArguments(new String[] {"-de", "myboard.dsn", "myboard.kicad_dru"});
    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.kicad_dru", settings.initialKiCadDesignRulesFile);
  }

  @Test
  void kicadProjectFileWithTheDesign() {
    settings.applyCommandLineArguments(
        new String[] {"-de", "myboard.dsn+myboard.kicad_dru+myboard.kicad_pro"});
    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.kicad_dru", settings.initialKiCadDesignRulesFile);
    assertEquals("myboard.kicad_pro", settings.initialKiCadProjectFile);

    GlobalSettings separate = new GlobalSettings();
    separate.applyCommandLineArguments(new String[] {"-de", "myboard.dsn", "myboard.kicad_pro"});
    assertEquals("myboard.dsn", separate.initialInputFile);
    assertEquals("myboard.kicad_pro", separate.initialKiCadProjectFile);
  }

  @Test
  void kicadBoardFileWithTheDesign() {
    settings.applyCommandLineArguments(new String[] {"-de", "myboard.dsn+myboard.kicad_pcb"});
    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.kicad_pcb", settings.initialKiCadBoardFile);

    GlobalSettings separate = new GlobalSettings();
    separate.applyCommandLineArguments(new String[] {"-de", "myboard.dsn", "myboard.kicad_pcb"});
    assertEquals("myboard.dsn", separate.initialInputFile);
    assertEquals("myboard.kicad_pcb", separate.initialKiCadBoardFile);
  }

  @Test
  void filesInDifferentOrder() {
    String[] args = {"-de", "myboard.rules+myboard.dsn+myboard.ses"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.ses", settings.designSessionFilename);
    assertEquals("myboard.rules", settings.initialRulesFile);
  }

  @Test
  void spaceSeparatedFiles() {
    String[] args = {"-de", "myboard.dsn", "myboard.ses", "myboard.rules"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.ses", settings.designSessionFilename);
    assertEquals("myboard.rules", settings.initialRulesFile);
  }

  @Test
  void filenameWithSpaces() {
    String[] args = {"-de", "sonde xilinx.dsn"};
    settings.applyCommandLineArguments(args);

    assertEquals("sonde xilinx.dsn", settings.initialInputFile);
    assertNull(settings.designSessionFilename);
    assertNull(settings.initialRulesFile);
  }

  @Test
  void mixedSeparators() {
    String[] args = {"-de", "myboard.dsn+myboard.ses", "myboard.rules"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.ses", settings.designSessionFilename);
    assertEquals("myboard.rules", settings.initialRulesFile);
  }

  @Test
  void filesWithPaths() {
    String[] args = {"-de", "/path/to/myboard.dsn+/path/to/myboard.ses"};
    settings.applyCommandLineArguments(args);

    assertEquals("/path/to/myboard.dsn", settings.initialInputFile);
    assertEquals("/path/to/myboard.ses", settings.designSessionFilename);
  }

  @Test
  void caseInsensitiveExtensions() {
    String[] args = {"-de", "myboard.DSN+myboard.SES+myboard.RULES"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.DSN", settings.initialInputFile);
    assertEquals("myboard.SES", settings.designSessionFilename);
    assertEquals("myboard.RULES", settings.initialRulesFile);
  }

  @Test
  void multipleDsnFilesUsesLast() {
    String[] args = {"-de", "board1.dsn+board2.dsn"};
    settings.applyCommandLineArguments(args);

    // Should use the last DSN file
    assertEquals("board2.dsn", settings.initialInputFile);
  }

  @Test
  void onlySesFile() {
    String[] args = {"-de", "myboard.ses"};
    settings.applyCommandLineArguments(args);

    assertNull(settings.initialInputFile);
    assertEquals("myboard.ses", settings.designSessionFilename);
  }

  @Test
  void onlyRulesFile() {
    String[] args = {"-de", "myboard.rules"};
    settings.applyCommandLineArguments(args);

    assertNull(settings.initialInputFile);
    assertNull(settings.designSessionFilename);
    assertEquals("myboard.rules", settings.initialRulesFile);
  }

  @Test
  void emptyArgument() {
    String[] args = {"-de"};
    settings.applyCommandLineArguments(args);

    assertNull(settings.initialInputFile);
    assertNull(settings.designSessionFilename);
    assertNull(settings.initialRulesFile);
  }

  @Test
  void withOtherArguments() {
    String[] args = {"-de", "myboard.dsn+myboard.ses", "-do", "output.ses", "-mp", "10"};
    settings.applyCommandLineArguments(args);

    assertEquals("myboard.dsn", settings.initialInputFile);
    assertEquals("myboard.ses", settings.designSessionFilename);
    assertEquals("output.ses", settings.initialOutputFile);
    assertEquals(10, settings.getMaxPasses());
  }

  @Test
  void outputFileWithPlusInNameNotSplit() {
    String[] args = {"-do", "scripts/benchmark/outputs/mechkeys_MF68+10--unrouted--2.5.0-RC5.ses"};
    settings.applyCommandLineArguments(args);

    assertEquals(
        "scripts/benchmark/outputs/mechkeys_MF68+10--unrouted--2.5.0-RC5.ses",
        settings.initialOutputFile);
    assertTrue(settings.additionalOutputFiles.isEmpty());
  }

  @Test
  void outputFileWithTrailingPlusNotSplit() {
    String[] args = {
      "-do", "scripts/benchmark/outputs/perfplusplus_Ard-perf++--unrouted--2.5.0-RC5.ses"
    };
    settings.applyCommandLineArguments(args);

    assertEquals(
        "scripts/benchmark/outputs/perfplusplus_Ard-perf++--unrouted--2.5.0-RC5.ses",
        settings.initialOutputFile);
    assertTrue(settings.additionalOutputFiles.isEmpty());
  }

  @Test
  void multiFileOutputWithPlusSplit() {
    String[] args = {"-do", "output.ses+output.kicad_pcb"};
    settings.applyCommandLineArguments(args);

    assertEquals("output.ses", settings.initialOutputFile);
    assertEquals(1, settings.additionalOutputFiles.size());
    assertEquals("output.kicad_pcb", settings.additionalOutputFiles.get(0));
  }

  @Test
  void fileWithDotAndPlusInNameNotSplit() {
    String[] args = {"-do", "board.v1+final.dsn"};
    settings.applyCommandLineArguments(args);

    assertEquals("board.v1+final.dsn", settings.initialOutputFile);
    assertTrue(settings.additionalOutputFiles.isEmpty());

    GlobalSettings gsDe = new GlobalSettings();
    gsDe.applyCommandLineArguments(new String[] {"-de", "board.v1+final.dsn"});
    assertEquals("board.v1+final.dsn", gsDe.initialInputFile);
    assertNull(gsDe.designSessionFilename);
  }

  // -------------------------------------------------------------------------
  // Tests for string-array settings via the --key=value mechanism
  // -------------------------------------------------------------------------

  @Test
  void apiServerEndpointsSingleValue() {
    // Reproduces the Docker bug: --api_server-endpoints=http://0.0.0.0:37864
    // must be accepted and stored as a single-element String[] array.
    String[] args = {"--api_server-endpoints=http://0.0.0.0:37864"};
    settings.applyCommandLineArguments(args);

    String[] endpoints = settings.apiServerSettings.endpoints;
    assertNotNull(endpoints, "endpoints must not be null");
    assertEquals(1, endpoints.length, "expected exactly one endpoint");
    assertEquals("http://0.0.0.0:37864", endpoints[0]);
  }

  @Test
  void apiServerEndpointsMultipleValues() {
    // Multiple endpoints expressed as a comma-separated list.
    String[] args = {"--api_server-endpoints=http://0.0.0.0:37864,http://127.0.0.1:37865"};
    settings.applyCommandLineArguments(args);

    String[] endpoints = settings.apiServerSettings.endpoints;
    assertNotNull(endpoints, "endpoints must not be null");
    assertEquals(2, endpoints.length, "expected two endpoints");
    assertEquals("http://0.0.0.0:37864", endpoints[0]);
    assertEquals("http://127.0.0.1:37865", endpoints[1]);
  }

  @Test
  void apiServerEndpointsDotNotation() {
    // Verify that the dot notation also works alongside the dash notation.
    String[] args = {"--api_server.endpoints=http://0.0.0.0:37864"};
    settings.applyCommandLineArguments(args);

    String[] endpoints = settings.apiServerSettings.endpoints;
    assertNotNull(endpoints, "endpoints must not be null");
    assertEquals(1, endpoints.length);
    assertEquals("http://0.0.0.0:37864", endpoints[0]);
  }

  @Test
  void apiServerEndpointsWithSpacesAroundCommas() {
    // Leading/trailing whitespace around comma-separated tokens must be stripped.
    String[] args = {"--api_server-endpoints=http://0.0.0.0:37864 , http://127.0.0.1:37865"};
    settings.applyCommandLineArguments(args);

    String[] endpoints = settings.apiServerSettings.endpoints;
    assertNotNull(endpoints);
    assertEquals(2, endpoints.length);
    assertEquals("http://0.0.0.0:37864", endpoints[0]);
    assertEquals("http://127.0.0.1:37865", endpoints[1]);
  }

  @Test
  void valueContainingEqualSignIsNotTruncated() {
    // If a value contained a '=' (e.g. a URL query param), split("=", 2) must
    // preserve everything after the first '=' as the value.  Use a setting
    // whose value is a String to keep the assertion simple.
    String[] args = {"--api_server.corsOrigins=https://example.com?foo=bar"};
    settings.applyCommandLineArguments(args);

    assertEquals("https://example.com?foo=bar", settings.apiServerSettings.corsOrigins);
  }

  @Test
  void apiAndMcpRateLimitSettingsViaCli() {
    String[] args = {
      "--api_server.rate_limit.enabled=true",
      "--api_server.rate_limit.requests_per_window=15",
      "--api_server.rate_limit.window_seconds=20",
      "--mcp_server.rate_limit.enabled=true",
      "--mcp_server.rate_limit.requests_per_window=5",
      "--mcp_server.rate_limit.window_seconds=12"
    };

    settings.applyCommandLineArguments(args);

    assertTrue(settings.apiServerSettings.rateLimit.enabled);
    assertEquals(15, settings.apiServerSettings.rateLimit.requestsPerWindow);
    assertEquals(20, settings.apiServerSettings.rateLimit.windowSeconds);

    assertTrue(settings.mcpServerSettings.rateLimit.enabled);
    assertEquals(5, settings.mcpServerSettings.rateLimit.requestsPerWindow);
    assertEquals(12, settings.mcpServerSettings.rateLimit.windowSeconds);
  }

  @Test
  void newLanguagesViaCommandLineArgument() {
    String[][] languageTests = {
      {"sk", "sk", "Zrušiť (Esc)"},
      {"da", "da", "Annuller (Esc)"},
      {"hr", "hr", "Odustani (Esc)"},
      {"nb", "nb", "Avbryt (Esc)"},
      {"fi", "fi", "Peruuta (Esc)"},
      {"sl", "sl", "Prekliči (Esc)"},
      {"el", "el", "Ακύρωση (Esc)"},
      {"he", "he", "ביטול (Esc)"},
      {"ca", "ca", "Cancel·la (Esc)"},
      {"lt", "lt", "Atšaukti (Esc)"}
    };

    for (String[] testCase : languageTests) {
      String cliArg = testCase[0];
      String expectedLanguage = testCase[1];
      String expectedCancelText = testCase[2];

      GlobalSettings gs = new GlobalSettings();
      gs.applyCommandLineArguments(new String[] {"-l", cliArg});

      assertEquals(
          expectedLanguage,
          gs.currentLocale.getLanguage(),
          "Expected language " + expectedLanguage + " for CLI argument -l " + cliArg);

      app.freerouting.util.TextManager tm =
          new app.freerouting.util.TextManager(
              app.freerouting.gui.board.BoardFrame.class, gs.currentLocale);
      assertEquals(
          expectedCancelText,
          tm.getText("cancel"),
          "Expected translated cancel text in " + expectedLanguage);
    }
  }

  @Test
  void apiServerMaxParallelJobsViaCli() {
    String[] args = {"--api_server.max_parallel_jobs=8"};
    settings.applyCommandLineArguments(args);

    assertEquals(8, settings.apiServerSettings.maxParallelJobs);
  }
}
