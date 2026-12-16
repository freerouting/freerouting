package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.logger.FRLogger;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GlobalSettingsTest {

  @BeforeEach
  void setUp() {
    FRLogger.getLogEntries().clear();
  }

  @Test
  void applyCommandLineArgumentsValidArguments() {
    GlobalSettings settings = new GlobalSettings();
    String[] args =
        new String[] {
          "-mp", "10",
          "-di", "/tmp",
          "-dl"
        };

    settings.applyCommandLineArguments(args);

    assertEquals(10, settings.getMaxPasses());
    assertEquals("/tmp", settings.guiSettings.inputDirectory);

    assertFalse(settings.logging.file.enabled);

    // -di and -dl are deprecated in GlobalSettings (-mp warns in CliSettings to avoid duplicates)
    assertEquals(
        2,
        FRLogger.getLogEntries().getWarningCount(),
        "Deprecated -di and -dl should warn in GlobalSettings");
  }

  @Test
  void applyCommandLineArgumentsLogLevel() {
    GlobalSettings settings = new GlobalSettings();
    String[] args = new String[] {"-ll", "DEBUG"};

    settings.applyCommandLineArguments(args);

    assertEquals("DEBUG", settings.logging.console.level);
  }

  @Test
  void applyCommandLineArgumentsUnknownFlag() {
    GlobalSettings settings = new GlobalSettings();
    String[] args = new String[] {"-unknownFlag"};

    settings.applyCommandLineArguments(args);

    // Expect a warning (this will fail until implemented)
    assertEquals(
        1, FRLogger.getLogEntries().getWarningCount(), "Should have 1 warning for unknown flag");
    assertTrue(
        Arrays.stream(FRLogger.getLogEntries().get())
            .anyMatch(s -> s.contains("Unknown command line argument: -unknownFlag")));
  }

  @Test
  void applyCommandLineArgumentsUnknownValue() {
    GlobalSettings settings = new GlobalSettings();
    // "-mp 10" consumes 2 args. "extraValue" is loose.
    String[] args = new String[] {"-mp", "10", "extraValue"};

    settings.applyCommandLineArguments(args);

    // Expect a warning for "extraValue" (-mp warns in CliSettings to avoid duplicate warnings)
    assertEquals(1, FRLogger.getLogEntries().getWarningCount(), "Should warn for the extra value");
    assertTrue(
        Arrays.stream(FRLogger.getLogEntries().get())
            .anyMatch(s -> s.contains("Unknown command line argument: extraValue")));
  }

  @Test
  void applyCommandLineArgumentsValidDoubleHyphen() {
    GlobalSettings settings = new GlobalSettings();
    String[] args = new String[] {"--router.max_passes=20"};

    settings.applyCommandLineArguments(args);

    assertEquals(20, settings.getMaxPasses());
    assertEquals(
        1,
        FRLogger.getLogEntries().getWarningCount(),
        "Deprecated --router.max_passes should warn");
  }

  @Test
  @SuppressWarnings("deprecation") // CLI flags write into the JSON/CLI routerSettings bridge.
  void applyCommandLineArgumentsNestedAutorouterMaxThreads() {
    GlobalSettings settings = new GlobalSettings();
    String[] args =
        new String[] {"--router.autorouter.max_threads=1", "--router.optimizer.max_threads=4"};

    settings.applyCommandLineArguments(args);

    assertEquals(1, settings.routerSettings.autorouter.maxThreads);
    assertEquals(4, settings.routerSettings.optimizer.maxThreads);
    assertEquals(0, FRLogger.getLogEntries().getWarningCount());
  }

  @Test
  void setUnknownProperty() {
    GlobalSettings settings = new GlobalSettings();
    // This should log a warning instead of incorrect stack trace
    settings.setValue("unknown_settings.unknown_field", "true");

    assertEquals(
        1, FRLogger.getLogEntries().getWarningCount(), "Should log a warning for unknown property");
    assertEquals(
        0, FRLogger.getLogEntries().getErrorCount(), "Should NOT log an error with stack trace");
    assertTrue(
        Arrays.stream(FRLogger.getLogEntries().get())
            .anyMatch(
                s -> s.contains("Unknown settings property: unknown_settings.unknown_field")));
  }

  @Test
  void applyCommandLineArgumentsMalformedDoubleHyphen() {
    GlobalSettings settings = new GlobalSettings();
    String[] args = new String[] {"--someflag"};

    settings.applyCommandLineArguments(args);

    assertEquals(
        1,
        FRLogger.getLogEntries().getWarningCount(),
        "Should warn on double-dash arg without equals");
    assertTrue(
        Arrays.stream(FRLogger.getLogEntries().get())
            .anyMatch(s -> s.contains("Unknown command line argument: --someflag")));
  }

  @Test
  void applyNonRouterEnvironmentVariablesSkipsUserDataPathWithoutError() {
    GlobalSettings settings = new GlobalSettings();
    settings.applyNonRouterEnvironmentVariables(
        Map.of("FREEROUTING__USER_DATA_PATH", "/tmp/custom_freerouting_data"));

    assertEquals(
        0,
        FRLogger.getLogEntries().getErrorCount(),
        "FREEROUTING__USER_DATA_PATH must be skipped and not produce reflection errors");
    assertEquals(
        0,
        FRLogger.getLogEntries().getWarningCount(),
        "FREEROUTING__USER_DATA_PATH must be skipped without warnings");
  }

  @Test
  void applyNonRouterEnvironmentVariablesAppliesNonRouterAndSkipsRouter() {
    GlobalSettings settings = new GlobalSettings();
    settings.applyNonRouterEnvironmentVariables(
        Map.of(
            "FREEROUTING__GUI__INPUT_DIRECTORY", "/tmp/test-input",
            "FREEROUTING__ROUTER__MAX_PASSES", "99"));

    assertEquals("/tmp/test-input", settings.guiSettings.inputDirectory);
    assertEquals(
        0,
        FRLogger.getLogEntries().getErrorCount(),
        "Should apply non-router settings without errors");
  }

  @Test
  void loadAdjacentFilesIsSetFromTheCommandLineTheEnvironmentAndTheJsonFile() {
    GlobalSettings cli = new GlobalSettings();
    cli.applyCommandLineArguments(new String[] {"--feature_flags.load_adjacent_files=true"});
    assertTrue(cli.featureFlags.loadAdjacentFiles);

    GlobalSettings environment = new GlobalSettings();
    environment.applyNonRouterEnvironmentVariables(
        Map.of("FREEROUTING__FEATURE_FLAGS__LOAD_ADJACENT_FILES", "true"));
    assertTrue(environment.featureFlags.loadAdjacentFiles);

    GlobalSettings json =
        app.freerouting.util.gson.GsonProvider.GSON.fromJson(
            "{\"feature_flags\": {\"load_adjacent_files\": true}}", GlobalSettings.class);
    assertTrue(json.featureFlags.loadAdjacentFiles);

    assertFalse(new GlobalSettings().featureFlags.loadAdjacentFiles, "off by default");
    assertEquals(0, FRLogger.getLogEntries().getWarningCount());
    assertEquals(0, FRLogger.getLogEntries().getErrorCount());
  }
}
