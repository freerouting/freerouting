package app.freerouting.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.logger.FRLogger;
import app.freerouting.logger.LogEntry;
import app.freerouting.logger.LogEntryType;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.gson.GsonProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The KiCad files lying next to a DSN design are loaded by a command line run only with {@code
 * feature_flags.load_adjacent_files}; otherwise the run is the same as with the design alone.
 */
class CliAdjacentKiCadFilesTest {

  private static final String DESIGN = "Issue508-DAC2020_bm07-kicad10.dsn";
  private static final String PROJECT = "Issue508-DAC2020_bm07-kicad10.kicad_pro";

  @TempDir Path dir;

  @BeforeEach
  void clearLog() {
    FRLogger.getLogEntries().clear();
  }

  /** Copies the design, and the project if asked, into a folder of its own. */
  private Path folder(String name, boolean withProject) throws Exception {
    Path folder = Files.createDirectory(dir.resolve(name));
    Files.copy(TestFixtures.resolvePath(DESIGN), folder.resolve("board.dsn"));
    if (withProject) {
      Files.copy(TestFixtures.resolvePath(PROJECT), folder.resolve("board.kicad_pro"));
    }
    return folder;
  }

  /** Routes {@code folder/board.dsn} with a few items, and returns the settings of the run. */
  private GlobalSettings route(Path folder, String... extraArguments) {
    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = folder.resolve("board.dsn").toString();
    settings.initialOutputFile = folder.resolve("board.ses").toString();
    String[] routerArguments = {
      "--router.fanout.enabled=false",
      "--router.autorouter.max_passes=1",
      "--router.autorouter.max_items=20",
      "--router.optimizer.enabled=false",
      "--router.result_json_path=" + folder.resolve("manifest.json")
    };
    settings.settingsMergerProtype =
        new SettingsMerger(new DefaultSettings(), new CliSettings(routerArguments));
    settings.applyCommandLineArguments(extraArguments);
    assertTrue(CliRunner.initializeCli(settings), "the run should succeed");
    assertEquals(0, settings.cliExitCode);
    return settings;
  }

  private static double neckWidthUm(Path folder) throws Exception {
    RoutingResultManifest manifest =
        GsonProvider.GSON.fromJson(
            Files.readString(folder.resolve("manifest.json")), RoutingResultManifest.class);
    return manifest.settingsSnapshot.getNeckWidthUm();
  }

  private static byte[] session(Path folder) throws Exception {
    return Files.readAllBytes(folder.resolve("board.ses"));
  }

  private static List<String> log(LogEntryType type, String text) {
    return Arrays.stream(FRLogger.getLogEntries().getEntries(null, null))
        .filter(entry -> entry.getType() == type)
        .map(LogEntry::getMessage)
        .filter(message -> message.contains(text))
        .toList();
  }

  @Test
  void withoutTheFlagTheAdjacentProjectIsNotLoaded() throws Exception {
    Path alone = folder("alone", false);
    route(alone);
    Path adjacent = folder("adjacent", true);
    GlobalSettings settings = route(adjacent);

    assertNull(settings.initialKiCadProjectFile);
    assertEquals(neckWidthUm(alone), neckWidthUm(adjacent), 1e-9);
    assertArrayEquals(session(alone), session(adjacent), "same session as the design alone");
    List<String> warnings = log(LogEntryType.Warning, "board.kicad_pro");
    assertEquals(1, warnings.size(), "one warning names the adjacent project");
    assertTrue(warnings.get(0).contains("--feature_flags.load_adjacent_files=true"));
    assertTrue(log(LogEntryType.Info, "found next to the design").isEmpty());
  }

  @Test
  void withTheFlagTheAdjacentProjectIsLoadedAsIfGivenWithTheDesign() throws Exception {
    Path given = folder("given", true);
    route(given, "-de", given.resolve("board.dsn") + "+" + given.resolve("board.kicad_pro"));
    FRLogger.getLogEntries().clear();

    Path adjacent = folder("adjacent", true);
    GlobalSettings settings = route(adjacent, "--feature_flags.load_adjacent_files=true");

    Path project = adjacent.resolve("board.kicad_pro");
    assertEquals(project.toString(), settings.initialKiCadProjectFile);
    assertEquals(200.0, neckWidthUm(adjacent), 1e-9, "the minimum track width of the project");
    assertEquals(neckWidthUm(given), neckWidthUm(adjacent), 1e-9);
    assertArrayEquals(session(given), session(adjacent), "same session as with -de dsn+kicad_pro");
    assertEquals(
        List.of("Loading '" + project + "', found next to the design and not given with -de."),
        log(LogEntryType.Info, "found next to the design"));
    assertTrue(log(LogEntryType.Warning, "board.kicad_pro").isEmpty(), "no warning");
  }

  @Test
  void aFileGivenWithTheDesignIsNeitherReplacedNorLoadedTwice() throws Exception {
    Path folder = folder("folder", true);
    Path other =
        Files.writeString(
            dir.resolve("other.kicad_pro"),
            "{\"board\": {\"design_settings\": {\"rules\": {\"min_track_width\": 0.3}}}}");

    // the project of another folder, given with -de, wins over the adjacent one
    GlobalSettings settings =
        route(
            folder,
            "-de",
            folder.resolve("board.dsn") + "+" + other,
            "--feature_flags.load_adjacent_files=true");
    assertEquals(other.toString(), settings.initialKiCadProjectFile);
    assertEquals(300.0, neckWidthUm(folder), 1e-9);
    assertTrue(log(LogEntryType.Info, "found next to the design").isEmpty());

    // the adjacent project itself, given with -de, is read once
    FRLogger.getLogEntries().clear();
    Path project = folder.resolve("board.kicad_pro");
    settings =
        route(
            folder,
            "-de",
            folder.resolve("board.dsn") + "+" + project,
            "--feature_flags.load_adjacent_files=true");
    assertEquals(project.toString(), settings.initialKiCadProjectFile);
    assertTrue(log(LogEntryType.Info, "found next to the design").isEmpty());
    assertTrue(settings.loadAdjacentKiCadFiles().isEmpty(), "nothing left to load");
  }

  @Test
  void theFlagIsOffByDefault() {
    assertFalse(new GlobalSettings().featureFlags.loadAdjacentFiles);
  }
}
