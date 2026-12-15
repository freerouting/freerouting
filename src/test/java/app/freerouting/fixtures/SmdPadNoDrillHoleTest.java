package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.model.items.Pin;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.library.Padstack;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Point;
import app.freerouting.settings.sources.TestingSettings;
import org.junit.jupiter.api.Test;

/**
 * An SMD pad has copper on a single layer and no hole. {@code Padstack.getDrillRadius()} used to
 * infer one from the pad size anyway, so with a hole clearance set (the {@code min_hole_clearance}
 * of a KiCad project, or {@code --router.hole_clearance_um}) narrow SMD pads were inflated in the
 * search tree. On DAC2020 bm05 that reported two pin-to-pin violations at U27 on the unrouted
 * board, which KiCad's DRC does not report.
 */
class SmdPadNoDrillHoleTest extends RoutingFixtureTest {

  private RoutingJob loadBm05WithHoleClearance() {
    var testingSettings = new TestingSettings();
    testingSettings.setHoleClearanceUm(250.0);
    // Load-only: this test is about the board as read, not about routing.
    testingSettings.setFanoutEnabled(false);
    testingSettings.setRouterEnabled(false);
    testingSettings.setOptimizerEnabled(false);
    testingSettings.setJobTimeoutString("00:02:00");
    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm05-kicad10.dsn", testingSettings);
    return runRoutingJob(job);
  }

  @Test
  void smdPadsHaveNoDrillHole() {
    RoutingJob job = loadBm05WithHoleClearance();
    assertTrue(job.board.rules.getHoleClearance() > 0, "the hole clearance must be set");

    int smdPins = 0;
    for (Pin pin : job.board.getPins()) {
      Padstack padstack = pin.getPadstack();
      if (padstack.fromLayer() != padstack.toLayer()) {
        continue;
      }
      smdPins++;
      assertEquals(
          0.0,
          padstack.getDrillRadius(),
          "SMD pad " + pin.componentName() + "-" + pin.name() + " must have no drill hole");
    }
    assertTrue(smdPins > 0, "fixture must contain SMD pads");
  }

  @Test
  void holeClearanceDoesNotInflateSmdPadsInTheSearchTree() {
    RoutingJob job = loadBm05WithHoleClearance();
    ShapeSearchTree tree = job.board.searchTreeManager.getUncompensatedTree();

    int checked = 0;
    for (Pin pin : job.board.getPins()) {
      if (!"U27".equals(pin.componentName())) {
        continue;
      }
      for (int i = 0; i < pin.treeShapeCount(tree); i++) {
        IntBox inTree = pin.getTreeShape(tree, i).boundingBox();
        IntBox copper = pin.getShape(i).boundingBox();
        String what = "U27-" + pin.name() + " must sit in the tree with its copper size";
        assertEquals(copper.width(), inTree.width(), what);
        assertEquals(copper.height(), inTree.height(), what);
        assertEquals(0, tree.drillHoleClearanceDelta(pin, pin.getShape(i), pin.shapeLayer(i)));
        checked++;
      }
    }
    assertTrue(checked > 0, "fixture must contain the pads of U27");
  }

  @Test
  void unroutedBoardHasNoClearanceViolation() {
    RoutingJob job = loadBm05WithHoleClearance();

    assertEquals(0, new DesignRulesChecker(job.board, null).getAllClearanceViolations().size());
  }

  @Test
  void singleLayerPadWithNameEncodedDrillKeepsDrillRadius() {
    RoutingJob job = loadBm05WithHoleClearance();
    ConvexShape[] shapes = new ConvexShape[] {new Circle(Point.ZERO, 5000), null};
    Padstack padstack =
        job.board.library.padstacks.add("Round[T]Pad_1000:500_um", shapes, null, true, false);
    assertEquals(2500.0, padstack.getDrillRadius(), 1e-6);
  }
}
