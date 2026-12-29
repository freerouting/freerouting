package app.freerouting.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.SesReader;
import app.freerouting.rules.RfBoardSetup;
import app.freerouting.rules.RfRoutedSummary;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.gson.GsonProvider;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The command-line result manifest reports the RF values that the written SES contains. */
class CliRfResultManifestTest {

  @Test
  void commandLineResultMatchesTheSesOfTheSmallRfBoard(@TempDir Path tempDir) throws Exception {
    Path dsn = tempDir.resolve("rf-voltage-route.dsn");
    Files.copy(
        TestFixtures.resolvePath("rf-voltage-route.dsn"), dsn, StandardCopyOption.REPLACE_EXISTING);
    Path ses = tempDir.resolve("rf-voltage-route.ses");
    Path manifestFile = tempDir.resolve("result.json");

    GlobalSettings settings = new GlobalSettings();
    settings.initialInputFile = dsn.toString();
    settings.initialOutputFile = ses.toString();
    String[] cliArgs =
        new String[] {
          "--router.fanout.enabled=false",
          "--router.autorouter.max_passes=4",
          "--router.optimizer.enabled=false",
          "--router.result_json=" + manifestFile
        };
    settings.settingsMergerProtype =
        new SettingsMerger(new DefaultSettings(), new CliSettings(cliArgs));

    assertTrue(CliRunner.initializeCli(settings), "the command-line run should succeed");
    assertEquals(0, settings.cliExitCode);
    assertTrue(Files.exists(ses), "SES output should be written");
    assertTrue(Files.exists(manifestFile), "result manifest should be written");

    RoutingResultManifest manifest =
        GsonProvider.GSON.fromJson(Files.readString(manifestFile), RoutingResultManifest.class);
    assertNotNull(manifest.rfNets);
    assertEquals(1, manifest.rfNets.size());
    RoutingResultManifest.RfNetManifest reported = manifest.rfNets.get(0);
    assertEquals("ANT", reported.netName);

    SesMeasure measured = measureSes(ses, "ANT");
    assertEquals(measured.widthUm, reported.narrowestRoutedWidthUm, 0.05);
    assertEquals(measured.layers, reported.layersUsed);
    assertEquals(measured.viaCount, reported.viaCount);
    assertFalse(reported.layersUsed.isEmpty());
    assertTrue(reported.narrowestRoutedWidthUm > 0.0);

    Double distance = distanceFromSes(dsn, ses, "ANT");
    assertNotNull(distance);
    assertEquals(round2(distance), reported.smallestDistanceToOtherNetsMm, 1.0e-9);
  }

  /** Reads width, layers and via count from the SES text. */
  private static SesMeasure measureSes(Path ses, String netName) throws Exception {
    String text = Files.readString(ses);
    String block = netBlock(text, netName);
    double resolution = resolutionPerUm(text);
    Double widthUm = null;
    LinkedHashSet<String> layers = new LinkedHashSet<>();
    Matcher paths = Pattern.compile("\\(path\\s+(\\S+)\\s+(\\d+)").matcher(block);
    while (paths.find()) {
      layers.add(paths.group(1));
      double width = Double.parseDouble(paths.group(2)) / resolution;
      if (widthUm == null || width < widthUm) {
        widthUm = width;
      }
    }
    int vias = 0;
    Matcher via = Pattern.compile("\\(via\\b").matcher(block);
    while (via.find()) {
      vias++;
    }
    if (widthUm == null) {
      throw new AssertionError("SES net " + netName + " has no routed wire");
    }
    return new SesMeasure(widthUm, List.copyOf(layers), vias);
  }

  private static String netBlock(String ses, String netName) {
    for (String marker : new String[] {"(net " + netName + "\n", "(net \"" + netName + "\"\n"}) {
      int start = ses.indexOf(marker);
      if (start >= 0) {
        int end = ses.indexOf("\n      (net ", start + marker.length());
        return end < 0 ? ses.substring(start) : ses.substring(start, end);
      }
    }
    throw new AssertionError("SES has no net " + netName);
  }

  private static double resolutionPerUm(String ses) {
    Matcher matcher = Pattern.compile("\\(resolution\\s+um\\s+(\\d+)\\)").matcher(ses);
    if (!matcher.find()) {
      throw new AssertionError("SES has no um resolution");
    }
    return Double.parseDouble(matcher.group(1));
  }

  /** Copper gap after the SES is applied to a fresh copy of the design. */
  private static Double distanceFromSes(Path dsn, Path ses, String netName) throws Exception {
    BoardReadResult read;
    try (InputStream in = Files.newInputStream(dsn)) {
      read = DsnReader.readBoard(in, null, null, dsn.getFileName().toString());
    }
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) read).board();
    try (InputStream in = Files.newInputStream(ses)) {
      SesReader.read(in, board);
    }
    RfBoardSetup.apply(board, false, 20.0, null, false);
    for (RfRoutedSummary.NetSummary summary : RfRoutedSummary.of(board)) {
      if (netName.equals(summary.netName())) {
        return summary.smallestDistanceToOtherNetsMm();
      }
    }
    return null;
  }

  private static double round2(double value) {
    return Math.round(value * 100.0) / 100.0;
  }

  private record SesMeasure(double widthUm, List<String> layers, int viaCount) {}
}
