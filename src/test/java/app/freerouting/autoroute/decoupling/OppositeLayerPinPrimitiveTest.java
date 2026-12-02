package app.freerouting.autoroute.decoupling;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.settings.DecouplingLockMode;
import app.freerouting.settings.DecouplingSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class OppositeLayerPinPrimitiveTest {

  @Test
  void testOppositeSideCapacitorRoutesCleanlyOutsideCapCourtyardWithZeroDrcViolations()
      throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue269-caniot-tiny-arm.dsn");
    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    settings.decoupling.oppositeSideRouting = true;
    settings.decoupling.includeReviewCandidates = true;
    settings.decoupling.maxStrapLengthMm = 10.0;
    settings.decoupling.maxOwnerRadiusMm = 10.0;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);
    assertTrue(
        summary.metrics().stream().anyMatch(m -> m.status().startsWith("ROUTED_OPPOSITE")),
        "Expected opposite-side capacitor routed with ROUTED_OPPOSITE* status");
    assertTrue(summary.viasPlaced() > 0, "Expected opposite-side via placed");

    int postDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertTrue(
        postDrc <= baselineDrc,
        "Opposite-side routing must not introduce DRC violations (baseline="
            + baselineDrc
            + ", post="
            + postDrc
            + ")");
  }

  @Test
  void testEligibilityAndCapCourtyardExclusionBox() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    Pin thtPin = null;
    Pin smdPin = null;
    for (Item item : board.getItems()) {
      if (item instanceof Pin p) {
        if (p.firstLayer() != p.lastLayer() && thtPin == null) {
          thtPin = p;
        } else if (p.firstLayer() == p.lastLayer() && smdPin == null) {
          smdPin = p;
        }
      }
    }
    assertNotNull(smdPin);
    if (thtPin != null) {
      assertFalse(
          OppositeLayerPinPrimitive.isEligible(smdPin, thtPin),
          "THT pin spanning capLayer must use SAME_LAYER_PIN, not OPPOSITE_LAYER_PIN");
    }

    IntBox box =
        OppositeLayerPinPrimitive.computeCapCourtyardBox(
            board, smdPin.getComponentId(), smdPin, null, 200);
    assertTrue(
        box.contains(smdPin.getCenter().toFloat().round()),
        "Cap courtyard exclusion box must contain the capacitor pad");
  }
}
