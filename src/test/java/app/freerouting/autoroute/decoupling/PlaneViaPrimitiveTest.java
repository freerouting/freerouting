package app.freerouting.autoroute.decoupling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.settings.DecouplingLockMode;
import app.freerouting.settings.DecouplingSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class PlaneViaPrimitiveTest {

  @Test
  void testFourLayerBoardPlacesOutwardGroundPlaneViaWithZeroDrcViolations() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Plane-via-garland-4layer.dsn");
    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    settings.decoupling.maxStrapLengthMm = 12.0;
    settings.decoupling.maxOwnerRadiusMm = 12.0;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);
    assertTrue(summary.candidatesTotal() > 0, "Expected decoupling candidates on 4-layer board");
    assertTrue(
        summary.viasPlaced() > 0,
        "Expected outward plane via placed on 4-layer board, metrics=" + summary.metrics());

    int postDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertTrue(postDrc <= baselineDrc, "Plane-via routing must not introduce DRC violations");
  }

  @Test
  void testSameLayerCopperPourStillRequiresLocalStitchingVia() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Plane-via-garland-4layer.dsn");
    double mmResolution = board.communication.getResolution(Unit.MM);

    IdentifierConfig config = IdentifierConfig.defaultConfig();
    IdentificationResult idResult = DecouplingIdentifier.identify(board, config);
    CapacitorCandidate cap =
        idResult.candidates().stream()
            .filter(c -> c.verdict() == Verdict.DECOUPLING && c.groundNetNumber() > 0)
            .findFirst()
            .orElseThrow();

    int gndPinId = (cap.netNumberA() == cap.groundNetNumber()) ? cap.pinIdA() : cap.pinIdB();
    int pwrPinId = (gndPinId == cap.pinIdA()) ? cap.pinIdB() : cap.pinIdA();
    Pin groundPin = (Pin) board.getItem(gndPinId);
    Pin supplyPin = (Pin) board.getItem(pwrPinId);
    assertNotNull(groundPin);
    assertNotNull(supplyPin);

    int gndNet = cap.groundNetNumber();
    int pwrNet = cap.railNetNumber();
    int capLayer = groundPin.firstLayer();

    // Add a same-layer copper pour overlapping groundPin (simulating a B.Cu / F.Cu pour).
    TileShape pourArea = groundPin.boundingBox().offset(800).toSimplex();
    board.insertConductionArea(
        pourArea,
        capLayer,
        new int[] {gndNet},
        groundPin.clearanceClassIndex(),
        false,
        FixedState.UNFIXED);
    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    // Must still place a deterministic local stitching via reaching the inner plane!
    BatchDecouplingRouter.LegRouteOutcome outcome =
        PlaneViaPrimitive.route(
            board,
            groundPin,
            supplyPin,
            gndNet,
            pwrNet,
            cap.owners().isEmpty() ? -1 : cap.owners().getFirst().componentId(),
            cap.componentId(),
            PlaneViaPrimitive.LOCAL_STITCH_RADIUS_MM,
            mmResolution,
            null,
            null,
            null,
            null);

    assertTrue(
        outcome.success(),
        "Same-layer copper pour must not skip PLANE_VIA; got status: " + outcome.status());
    assertNotNull(outcome.placedVia(), "Expected a deterministic stitching via to be placed");
    assertEquals("ROUTED_PLANE_VIA", outcome.status());

    // Subsequent lookup must find the newly placed local stitching via within 1.5 mm
    Via found =
        PlaneViaPrimitive.findLocalStitchingVia(
            board, groundPin, gndNet, PlaneViaPrimitive.LOCAL_STITCH_RADIUS_MM, mmResolution);
    assertNotNull(found, "findLocalStitchingVia must detect the newly inserted stitching via");
    assertEquals(outcome.placedVia().getId(), found.getId());

    var postViolations = new DesignRulesChecker(board, null).getAllClearanceViolations();
    int postDrc = postViolations.size();
    String detail =
        postViolations.stream()
            .map(
                v ->
                    v.firstItem.getClass().getSimpleName()
                        + "#"
                        + v.firstItem.getId()
                        + " vs "
                        + v.secondItem.getClass().getSimpleName()
                        + "#"
                        + v.secondItem.getId()
                        + " L"
                        + v.layer)
            .toList()
            .toString();
    assertTrue(
        postDrc <= baselineDrc,
        "Stitching via + stub must be DRC-clean (baseline="
            + baselineDrc
            + ", post="
            + postDrc
            + ", detail="
            + detail
            + ")");
  }

  @Test
  void testPlaneLessBoardReportsNoTargetPlaneCopper() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    IdentifierConfig config = IdentifierConfig.defaultConfig();
    IdentificationResult idResult = DecouplingIdentifier.identify(board, config);
    CapacitorCandidate cap =
        idResult.candidates().stream()
            .filter(c -> c.verdict() == Verdict.DECOUPLING)
            .findFirst()
            .orElseThrow();
    Pin groundPin = (Pin) board.getItem(cap.pinIdA());
    assertNotNull(groundPin);
    assertFalse(
        PlaneViaPrimitive.hasTargetPlaneCopper(board, groundPin, cap.groundNetNumber()),
        "Plane-less board must report no target plane copper");
  }
}
