package app.freerouting.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.logger.AllowErrorLogs;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.ApiSettings;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.RuntimeTelemetryProvider;
import app.freerouting.util.gson.GsonProvider;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliRunnerRoutingTest {

  private static final String FIXTURE = "fixtures/Issue508-DAC2020_bm01.dsn";

  private static GlobalSettings newFastCliSettings(
      String inputFile, String outputFile, Integer maxPasses) {
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = inputFile;
    settings.initialOutputFile = outputFile;

    RouterSettings overrides = new RouterSettings();
    overrides.fanout.enabled = false;
    if (maxPasses != null) {
      overrides.autorouter.maxPasses = maxPasses;
    }
    overrides.autorouter.maxItems = 10;
    overrides.optimizer.enabled = false;
    settings.settingsMergerProtype.addOrReplaceSources(new ApiSettings(overrides));
    return settings;
  }

  @Test
  void testInitializeCliRoutesBoardSuccessfully(@TempDir Path tempDir) {
    Path outputFile = tempDir.resolve("output.ses");
    GlobalSettings settings = newFastCliSettings(FIXTURE, outputFile.toString(), 1);

    boolean result = CliRunner.initializeCli(settings);

    assertTrue(result, "initializeCli should succeed for valid DSN input");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(outputFile), "SES output file should be written");
    assertTrue(outputFile.toFile().length() > 0, "SES output file should not be empty");
  }

  @Test
  void testSettingsPrecedence(@TempDir Path tempDir) throws Exception {
    Path dsnFile = tempDir.resolve("precedence_board.dsn");
    try (InputStream in = Files.newInputStream(Path.of(FIXTURE))) {
      Files.copy(in, dsnFile, StandardCopyOption.REPLACE_EXISTING);
    }

    Path rulesFile = tempDir.resolve("precedence_board.rules");
    Files.writeString(
        rulesFile,
        "(rules PCB precedence_board (autoroute_settings (autoroute on) (via_costs 77)"
            + " (start_ripup_costs 123)))\n");

    Path outputFile = tempDir.resolve("precedence_out.ses");
    Path manifestFile = tempDir.resolve("manifest.json");
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = dsnFile.toString();
    settings.initialOutputFile = outputFile.toString();

    // CLI args (priority 60) should override .rules (priority 40), while .rules overrides defaults
    String[] cliArgs =
        new String[] {
          "--router.fanout.enabled=false",
          "--router.autorouter.max_passes=1",
          "--router.autorouter.max_items=10",
          "--router.scoring.via_costs=42",
          "--router.optimizer.enabled=false",
          "--router.result_json_path=" + manifestFile
        };
    settings.settingsMergerProtype =
        new SettingsMerger(new DefaultSettings(), new CliSettings(cliArgs));

    boolean result = CliRunner.initializeCli(settings);

    assertTrue(result, "initializeCli should succeed with settings precedence");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(outputFile));
    assertTrue(Files.exists(manifestFile), "Result manifest should be written");

    RoutingResultManifest manifest =
        GsonProvider.GSON.fromJson(Files.readString(manifestFile), RoutingResultManifest.class);
    assertNotNull(manifest.settingsSnapshot);
    assertEquals(
        42,
        manifest.settingsSnapshot.getViaCosts(),
        "CLI --router.scoring.via_costs should override .rules via_costs");
    assertEquals(
        123,
        manifest.settingsSnapshot.getStartRipupCosts(),
        "Adjacent .rules start_ripup_costs should override DefaultSettings");
  }

  @Test
  void testAdjacentRulesDiscovery(@TempDir Path tempDir) throws Exception {
    Path dsnFile = tempDir.resolve("test_board.dsn");
    try (InputStream in = Files.newInputStream(Path.of(FIXTURE))) {
      Files.copy(in, dsnFile, StandardCopyOption.REPLACE_EXISTING);
    }

    Path rulesFile = tempDir.resolve("test_board.rules");
    Files.writeString(
        rulesFile,
        "(rules PCB test_board (autoroute_settings (autoroute on) (start_ripup_costs 135)))\n");

    Path outputFile = tempDir.resolve("adjacent_out.ses");
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = dsnFile.toString();
    settings.initialOutputFile = outputFile.toString();
    settings.initialRulesFile =
        null; // Do not provide explicit rules; auto-discovery should find test_board.rules
    Path manifestFile = tempDir.resolve("adjacent_manifest.json");
    String[] cliArgs =
        new String[] {
          "--router.fanout.enabled=false",
          "--router.autorouter.max_passes=1",
          "--router.autorouter.max_items=10",
          "--router.optimizer.enabled=false",
          "--router.result_json_path=" + manifestFile
        };
    settings.settingsMergerProtype.addOrReplaceSources(new CliSettings(cliArgs));

    boolean result = CliRunner.initializeCli(settings);

    assertTrue(result, "initializeCli should succeed when adjacent rules file is auto-discovered");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(outputFile));
    assertTrue(outputFile.toFile().length() > 0);
    RoutingResultManifest manifest =
        GsonProvider.GSON.fromJson(Files.readString(manifestFile), RoutingResultManifest.class);
    assertEquals(
        135,
        manifest.settingsSnapshot.getStartRipupCosts(),
        "Auto-discovered adjacent .rules file should be applied");
  }

  @Test
  void testCompoundInputWithSession(@TempDir Path tempDir) throws Exception {
    Path dsnFile = tempDir.resolve("session_test.dsn");
    try (InputStream in = Files.newInputStream(Path.of(FIXTURE))) {
      Files.copy(in, dsnFile, StandardCopyOption.REPLACE_EXISTING);
    }

    Path sesFile = tempDir.resolve("existing.ses");
    Files.writeString(
        sesFile,
        "(session existing_session (base_design session_test)"
            + " (placement) (was_is) (routes (library_out)))\n");

    Path outputFile = tempDir.resolve("compound_out.ses");
    GlobalSettings settings = newFastCliSettings(dsnFile.toString(), outputFile.toString(), 1);
    settings.designSessionFilename = sesFile.toString();

    boolean result = CliRunner.initializeCli(settings);

    assertTrue(result, "initializeCli should succeed with compound DSN + SES input");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(outputFile));
  }

  @Test
  void testNonSesOutputFormatScr(@TempDir Path tempDir) {
    Path outputFile = tempDir.resolve("output.scr");
    GlobalSettings settings = newFastCliSettings(FIXTURE, outputFile.toString(), 1);

    boolean result = CliRunner.initializeCli(settings);

    assertTrue(result, "initializeCli should succeed when requested output is .scr");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(outputFile), "SCR output file should be written");
    assertTrue(outputFile.toFile().length() > 0, "SCR output file should not be empty");
  }

  @Test
  @AllowErrorLogs("Missing input file causes an error log")
  void testInitializeCliFailsOnMissingInputFile(@TempDir Path tempDir) {
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = tempDir.resolve("non_existent_input.dsn").toString();
    settings.initialOutputFile = tempDir.resolve("output.ses").toString();

    boolean result = CliRunner.initializeCli(settings);

    assertFalse(result, "initializeCli should fail when input file is missing");
  }

  @Test
  @AllowErrorLogs("Null CLI files trigger error logging")
  void testInitializeCliFailsOnNullFiles() {
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = null;
    settings.initialOutputFile = null;

    boolean result = CliRunner.initializeCli(settings);

    assertFalse(result, "initializeCli should fail when input or output file is null");
  }

  @Test
  void testInitializeCliRejectsUnsupportedInputFormat(@TempDir Path tempDir) throws Exception {
    Path sesInput = tempDir.resolve("input.ses");
    Files.writeString(sesInput, "(session foo (base_design bar))\n");

    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = sesInput.toString();
    settings.initialOutputFile = tempDir.resolve("output.ses").toString();

    boolean result = CliRunner.initializeCli(settings);

    assertFalse(result, "initializeCli should reject unsupported non-DSN/JSON input formats");
    assertEquals(1, settings.cliExitCode);
  }

  @Test
  void testInitializeCliWithKiCadRulesAndProject(@TempDir Path tempDir) throws Exception {
    Path outputFile = tempDir.resolve("kicad_out.ses");
    Path druFile =
        Files.writeString(
            tempDir.resolve("custom.kicad_dru"),
            "(version 1)\n(rule test_clearance (constraint clearance (min 0.2mm)))\n");
    Path proFile =
        Files.writeString(
            tempDir.resolve("custom.kicad_pro"),
            "{\"board\": {\"design_settings\": {\"rules\": {\"min_track_width\": 0.15}}}}");

    GlobalSettings settings = newFastCliSettings(FIXTURE, outputFile.toString(), 1);
    settings.initialKiCadDesignRulesFile = druFile.toString();
    settings.initialKiCadProjectFile = proFile.toString();

    boolean result = CliRunner.initializeCli(settings);

    assertTrue(result, "initializeCli should succeed with KiCad custom rules and project");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(outputFile));
    assertTrue(outputFile.toFile().length() > 0);
  }

  @Test
  void testResourceUsagePopulatedInManifest(@TempDir Path tempDir) throws Exception {
    Path outputFile = tempDir.resolve("resource_usage_out.ses");
    Path manifestFile = tempDir.resolve("resource_usage_manifest.json");
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = FIXTURE;
    settings.initialOutputFile = outputFile.toString();

    String[] cliArgs =
        new String[] {
          "--router.fanout.enabled=false",
          "--router.autorouter.max_passes=1",
          "--router.autorouter.max_items=20",
          "--router.optimizer.enabled=false",
          "--router.result_json_path=" + manifestFile
        };
    settings.settingsMergerProtype =
        new SettingsMerger(new DefaultSettings(), new CliSettings(cliArgs));

    boolean result = CliRunner.initializeCli(settings);

    assertTrue(result, "initializeCli should succeed");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(manifestFile), "Result manifest should be written");

    RoutingResultManifest manifest =
        GsonProvider.GSON.fromJson(Files.readString(manifestFile), RoutingResultManifest.class);
    assertNotNull(manifest.resourceUsage, "Manifest resourceUsage should not be null");
    RuntimeTelemetryProvider telemetry = RuntimeTelemetryProvider.get();
    if (telemetry.currentThreadCpuNanos() >= 0L) {
      assertTrue(
          manifest.resourceUsage.cpuTimeUsed > 0.0f,
          "Manifest resourceUsage.cpuTimeUsed should be > 0 after routing");
    }
    assertTrue(
        manifest.resourceUsage.peakMemoryUsed > 0.0f,
        "Manifest resourceUsage.peakMemoryUsed should be > 0 after routing");
    if (telemetry.currentThreadAllocatedBytes() >= 0L) {
      assertTrue(
          manifest.resourceUsage.maxMemoryUsed > 0.0f,
          "Manifest resourceUsage.maxMemoryUsed should be > 0 after routing");
    }
    assertNotNull(manifest.phases.autorouter.peakHeapMb);
    assertTrue(
        manifest.phases.autorouter.peakHeapMb > 0.0f,
        "Autorouter phase peakHeapMb should be > 0 after routing");
  }
}
