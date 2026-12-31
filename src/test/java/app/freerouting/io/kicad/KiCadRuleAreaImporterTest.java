package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ComponentObstacleArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.items.WireObstacleArea;
import app.freerouting.core.RoutingJob;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.management.HeadlessBoardManager;
import app.freerouting.settings.FeatureFlagsSettings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.sources.TestingSettings;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link KiCadRuleAreaImporter} and {@link FeatureFlagsSettings#isolationRules}. */
class KiCadRuleAreaImporterTest extends RoutingFixtureTest {

  @Test
  void insertsWireViaAndComponentObstaclesFromRuleAreas() throws Exception {
    RoutingJob job = getRoutingJob("Netless-copper-garland-4layer.dsn", new TestingSettings());
    HeadlessBoardManager boardManager = new HeadlessBoardManager(job);
    boardManager.loadFromSpecctraDsn(job.input.getData(), null, new ItemIdGenerator());
    RoutingBoard board = boardManager.getRoutingBoard();

    int beforeWire = countOf(board, WireObstacleArea.class);
    int beforeVia = countOf(board, ViaObstacleArea.class);
    int beforeComp = countOf(board, ComponentObstacleArea.class);

    KiCadBoardZones parsed =
        KiCadBoardZones.parse(
            "(kicad_pcb (version 20240108)\n"
                + " (layers (0 \"F.Cu\" signal) (1 \"In1.Cu\" signal)"
                + " (2 \"In2.Cu\" signal) (31 \"B.Cu\" signal))\n"
                + " (zone (net 0) (net_name \"\") (layer \"F.Cu\") (name \"NO_TRACE_VIA\")\n"
                + "  (keepout (tracks not_allowed) (vias not_allowed) (pads allowed)"
                + " (copperpour allowed) (footprints allowed))\n"
                + "  (polygon (pts (xy 15 10) (xy 25 10) (xy 25 20) (xy 15 20))))\n"
                + " (zone (net 0) (net_name \"\") (layers \"F.Cu\" \"B.Cu\") (name \"NO_COMP\")\n"
                + "  (keepout (tracks allowed) (vias allowed) (footprints not_allowed))\n"
                + "  (polygon (pts (xy 30 10) (xy 40 10) (xy 40 20) (xy 30 20))))\n"
                + " (zone (net 0) (net_name \"\") (layer \"F.Cu\") (name \"POUR_ONLY\")\n"
                + "  (keepout (tracks allowed) (vias allowed) (copperpour not_allowed))\n"
                + "  (polygon (pts (xy 45 10) (xy 55 10) (xy 55 20) (xy 45 20)))))",
            "rules.kicad_pcb");

    KiCadRuleAreaImporter.Result result = KiCadRuleAreaImporter.insert(board, parsed);
    assertEquals(2, result.ruleAreas());
    assertEquals(1, result.wireAreas());
    assertEquals(1, result.viaAreas());
    assertEquals(2, result.componentAreas());
    assertEquals(1, result.skipped());

    assertEquals(beforeWire + 1, countOf(board, WireObstacleArea.class));
    assertEquals(beforeVia + 1, countOf(board, ViaObstacleArea.class));
    assertEquals(beforeComp + 2, countOf(board, ComponentObstacleArea.class));
  }

  @Test
  void isolationRulesFeatureFlagDefaultsToFalse() {
    GlobalSettings gs = new GlobalSettings();
    assertFalse(gs.featureFlags.isolationRules);
    gs.featureFlags.isolationRules = true;
    assertTrue(gs.featureFlags.isolationRules);
  }

  private static int countOf(RoutingBoard board, Class<? extends Item> type) {
    int count = 0;
    for (Item item : board.getItems()) {
      if (type.isInstance(item)) {
        count++;
      }
    }
    return count;
  }
}
