package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.searchtree.ExactCopper;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.kicad.KiCadJsonWriter;
import app.freerouting.io.specctra.DsnWriter;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.rules.Net;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class RfNetClassRoutingTest extends RoutingFixtureTest {

  @Test
  void settingOffKeepsTheSameRoutingResultAsThePlainBoard() {
    RoutingJob plain = route("scoring-perfect-two-pin.dsn", false);
    RoutingJob rf = route("rf-two-pin.dsn", false);

    assertEquals(
        getBoardStatistics(plain).connections.incompleteCount,
        getBoardStatistics(rf).connections.incompleteCount);
    assertEquals(traceWidthUm(plain.board), traceWidthUm(rf.board), 1e-6);
    assertEquals(250.0, traceWidthUm(rf.board), 1e-6);
  }

  @Test
  void settingOnRoutesTheCalculatedWidthAndKeepsExportedClassNames() throws Exception {
    RoutingJob job = route("rf-two-pin.dsn", true);
    RoutingBoard board = job.board;
    Net net = board.rules.nets.get("PERFECT", 1);
    assertEquals("RF_145MHz_100R", net.getNetClass().getExportName());
    double width = traceWidthUm(board);
    assertTrue(width > 300.0, "calculated width should replace the 250 um class width");

    ByteArrayOutputStream dsn = new ByteArrayOutputStream();
    DsnWriter.write(board, dsn, "rf-two-pin", false);
    String dsnText = dsn.toString(StandardCharsets.UTF_8);
    assertTrue(dsnText.contains("RF_145MHz_100R"));
    assertFalse(dsnText.contains("fr_rf_"));

    ByteArrayOutputStream ses = new ByteArrayOutputStream();
    SesWriter.write(board, ses, "rf-two-pin.dsn");
    assertFalse(ses.toString(StandardCharsets.UTF_8).contains("fr_rf_"));

    String json = KiCadJsonWriter.write(board, "rf-two-pin");
    assertTrue(json.contains("RF_145MHz_100R"));
    assertFalse(json.contains("fr_rf_"));
  }

  @Test
  void voltageSettingOffKeepsTheSameRoutingAsThePlainBoard() {
    RoutingJob plain = routeNamed("rf-voltage-route-plain.dsn", false);
    RoutingJob rf = routeNamed("rf-voltage-route.dsn", false);
    assertEquals(
        getBoardStatistics(plain).connections.incompleteCount,
        getBoardStatistics(rf).connections.incompleteCount);
    assertEquals(traceSignature(plain.board), traceSignature(rf.board));
  }

  @Test
  void voltageSettingOffKeepsTheDac2020Result() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(2);
    settings.setJobTimeoutString("00:01:00");
    settings.getSettings().rf.applyVoltageClearance = false;
    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", settings);
    runRoutingJob(job);
    assertRoutingResult(job, "Issue508-DAC2020_bm01.dsn").maxIncompleteConnections(194).check();
  }

  @Test
  void voltageSettingOnRoutesWithTheRequiredSpacing() throws Exception {
    RoutingJob job = routeNamed("rf-voltage-route.dsn", true);
    RoutingBoard board = job.board;
    DesignRulesChecker checker = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    assertTrue(checker.getAllClearanceViolations().isEmpty());
    assertTrue(minimumRfGapMm(board) + 1.0e-3 >= 0.6);
    ByteArrayOutputStream dsn = new ByteArrayOutputStream();
    DsnWriter.write(board, dsn, "rf-voltage-route", false);
    String dsnText = dsn.toString(StandardCharsets.UTF_8);
    assertTrue(dsnText.contains("RF_50V"));
    assertFalse(dsnText.contains("fr_rf_"));
    String json = KiCadJsonWriter.write(board, "rf-voltage-route");
    assertTrue(json.contains("RF_50V"));
    assertFalse(json.contains("fr_rf_"));
  }

  private RoutingJob routeNamed(String fixture, boolean applyVoltage) {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(4);
    settings.setJobTimeoutString("00:01:00");
    settings.getSettings().rf.applyVoltageClearance = applyVoltage;
    RoutingJob job = getRoutingJob(fixture, settings);
    return runRoutingJob(job);
  }

  private static String traceSignature(RoutingBoard board) {
    StringBuilder text = new StringBuilder();
    for (Item item : board.getItems()) {
      if (item instanceof Trace trace) {
        text.append(trace.getLayer())
            .append(':')
            .append(trace.firstCorner())
            .append('-')
            .append(trace.lastCorner())
            .append(':')
            .append(trace.getHalfWidth())
            .append(';');
      }
    }
    return text.toString();
  }

  private static double minimumRfGapMm(RoutingBoard board) {
    Net rf = board.rules.nets.get("ANT", 1);
    double minimum = Double.POSITIVE_INFINITY;
    for (Item first : board.getItems()) {
      if (!first.containsNet(rf.netNumber)) {
        continue;
      }
      for (Item second : board.getItems()) {
        if (second == first || second.containsNet(rf.netNumber) || second.netCount() == 0) {
          continue;
        }
        for (int i = 0; i < first.tileShapeCount(); i++) {
          TileShape shapeA = first.getTileShape(i);
          ExactCopper copperA = ExactCopper.of(shapeA);
          if (copperA == null) {
            continue;
          }
          for (int j = 0; j < second.tileShapeCount(); j++) {
            TileShape shapeB = second.getTileShape(j);
            ExactCopper copperB = ExactCopper.of(shapeB);
            if (copperB == null) {
              continue;
            }
            double gap =
                PhysicalLengthUnits.boardToMm(
                    ExactCopper.distance(copperA, copperB), board.communication);
            minimum = Math.min(minimum, gap);
          }
        }
      }
    }
    return minimum;
  }

  private RoutingJob route(String fixture, boolean deriveWidths) {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(4);
    settings.setJobTimeoutString("00:01:00");
    if (deriveWidths) {
      settings.getSettings().rf.deriveWidthsFromStackup = true;
    }
    RoutingJob job = getRoutingJob(fixture, settings);
    return runRoutingJob(job);
  }

  private static double traceWidthUm(RoutingBoard board) {
    for (var item : board.getItems()) {
      if (item instanceof Trace trace) {
        return PhysicalLengthUnits.boardToMm(2.0 * trace.getHalfWidth(), board.communication)
            * 1000.0;
      }
    }
    Net net = board.rules.nets.get(1);
    return PhysicalLengthUnits.boardToMm(
            2.0 * net.getNetClass().getTraceHalfWidth(0), board.communication)
        * 1000.0;
  }
}
