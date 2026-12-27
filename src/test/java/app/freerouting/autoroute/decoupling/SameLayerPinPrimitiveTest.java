package app.freerouting.autoroute.decoupling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.settings.DecouplingLockMode;
import app.freerouting.settings.DecouplingSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class SameLayerPinPrimitiveTest {

  @Test
  void testNeckDownWidthCandidatesIncludeSmallerNeckWidth() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    double mmResolution = board.communication.getResolution(Unit.MM);
    int netNo = 1;
    int layer = 0;
    int baseHalfWidth = board.rules.getTraceHalfWidth(netNo, layer);

    RouterSettings settings = new DefaultSettings().getSettings();
    // Force a neck width strictly smaller than baseHalfWidth
    double smallerNeckUm = Math.max(25.0, (baseHalfWidth * 0.5) * 2.0 * 1000.0 / mmResolution);
    settings.setNeckWidthUm(smallerNeckUm);

    List<Integer> widths =
        SameLayerPinPrimitive.computeHalfWidthCandidates(
            board, settings, netNo, layer, 1.5, mmResolution);

    assertTrue(widths.size() >= 2, "Expected scaled/base and neck-down candidates");
    assertTrue(
        widths.getLast() < baseHalfWidth,
        "Last candidate must be neck-down width strictly smaller than baseHalfWidth");
  }

  @Test
  void testAlignedSameLayerCapacitorCompletesDrcCleanTwoLeggedLoop() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    settings.decoupling.maxStrapLengthMm = 6.0;
    settings.decoupling.maxOwnerRadiusMm = 8.0;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);
    assertTrue(summary.strapsRouted() > 0, "Expected aligned same-layer straps routed");

    int postDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertTrue(postDrc <= baselineDrc, "Same-layer routing must not introduce DRC violations");
  }

  @Test
  void testRotated180SameLayerCapacitorRoutesCleanlyWithZeroVias() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    double mmResolution = board.communication.getResolution(Unit.MM);
    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    IdentifierConfig config = IdentifierConfig.defaultConfig();
    IdentificationResult idResult = DecouplingIdentifier.identify(board, config);
    // Pick a decoupling candidate whose supplyPin -> ownerPwrPin (or groundPin -> IC gnd pin) is
    // within 8.0 mm and 180-degree rotated
    Pin farPad = null;
    Pin nearPad = null;
    Pin targetPin = null;
    int capCompId = 0;
    for (CapacitorCandidate cand : idResult.candidates()) {
      if (cand.verdict() != Verdict.DECOUPLING || cand.owners().isEmpty()) {
        continue;
      }
      int sId = (cand.netNumberA() == cand.railNetNumber()) ? cand.pinIdA() : cand.pinIdB();
      int gId = (sId == cand.pinIdA()) ? cand.pinIdB() : cand.pinIdA();
      Pin sPin = (Pin) board.getItem(sId);
      Pin gPin = (Pin) board.getItem(gId);
      Pin oPin = (Pin) board.getItem(cand.owners().getFirst().pinId());
      if (sPin != null
          && gPin != null
          && oPin != null
          && SameLayerPinPrimitive.isEligible(sPin, oPin)
          && SameLayerPinPrimitive.isRotated180(sPin, oPin, gPin)
          && sPin.getCenter().toFloat().distance(oPin.getCenter().toFloat())
              <= 8.0 * mmResolution) {
        farPad = sPin;
        nearPad = gPin;
        targetPin = oPin;
        capCompId = cand.componentId();
        break;
      }
    }

    if (farPad != null) {
      int farNet = farPad.getNetNumber(0);
      RouterSettings settings = new DefaultSettings().getSettings();
      settings.setLayerCount(board.getLayerCount());
      settings.applyBoardSpecificOptimizations(board);
      BatchDecouplingRouter.StrapAttemptOutcome outcome =
          SameLayerPinPrimitive.route(
              board,
              settings,
              null,
              farPad,
              targetPin,
              nearPad,
              farNet,
              nearPad.getNetNumber(0),
              targetPin.getComponentId(),
              capCompId,
              1.0,
              8.0,
              mmResolution);

      assertTrue(
          outcome.success(),
          "180-degree rotated same-layer leg should route via under-body or axial flank detour,"
              + " but got status: "
              + outcome.status());
      for (Item it : outcome.newItems()) {
        assertFalse(it instanceof Via, "SAME_LAYER_PIN must not place vias");
      }
      assertEquals(
          baselineDrc,
          new DesignRulesChecker(board, null).getAllClearanceViolations().size(),
          "180-degree rotated route must be DRC-clean");
    }
  }
}
