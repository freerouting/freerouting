package app.freerouting.autoroute.decoupling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.rules.Net;
import app.freerouting.settings.DecouplingLockMode;
import app.freerouting.settings.DecouplingSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class Stage6MultiCapRulesTest {

  @Test
  void testParallelCapacitorBankSharesExistingGroundViaCleanly() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Plane-via-adc-decoupling-4layer.dsn");
    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    settings.decoupling.maxStrapLengthMm = 10.0;
    settings.decoupling.maxOwnerRadiusMm = 12.0;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);
    assertTrue(summary.candidatesTotal() > 0, "Expected parallel ADC decoupling candidates");
    assertTrue(
        summary.strapsRouted() + summary.alreadyConnected() > 0,
        "Expected at least one decoupling candidate routed or connected");

    int postDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertTrue(
        postDrc <= baselineDrc,
        "Parallel capacitor bank must not introduce drill-to-drill DRC violations (baseline="
            + baselineDrc
            + ", post="
            + postDrc
            + ")");
  }

  @Test
  void testBankFallbackSharesProtectedViaWhenNewViaSpotsBlocked() throws IOException {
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
    int padLayer = groundPin.firstLayer();

    // Place a decoupling-protected ground via 2.2 mm away (outside 1.5 mm stitch radius, inside
    // 3.5 mm bank share radius)
    IntPoint gndCenter = groundPin.getCenter().toFloat().round();
    IntPoint sharedViaPt =
        new IntPoint(gndCenter.x + (int) Math.round(2.2 * mmResolution), gndCenter.y);
    Via protectedBankVia =
        board.insertVia(
            board.library.getViaPadstack(0),
            sharedViaPt,
            new int[] {gndNet},
            groundPin.clearanceClassIndex(),
            FixedState.SYSTEM_FIXED,
            false);
    assertNotNull(protectedBankVia);
    protectedBankVia.setDecouplingProtected(true);

    // Block immediate 0.4..1.4 mm ring around groundPin with a via keepout so Tier 3 bank share
    // must trigger
    var keepoutArea =
        groundPin.boundingBox().offset((int) Math.round(1.6 * mmResolution)).toSimplex();
    board.insertItem(
        new app.freerouting.board.model.items.ViaObstacleArea(
            keepoutArea,
            padLayer,
            Vector.ZERO,
            0.0,
            false,
            0,
            board.communication.idGenerator.newId(),
            0,
            "BANK_TEST_KEEPOUT",
            FixedState.SYSTEM_FIXED,
            board));

    BatchDecouplingRouter.LegRouteOutcome outcome =
        PlaneViaPrimitive.route(
            board,
            groundPin,
            supplyPin,
            gndNet,
            cap.railNetNumber(),
            -1,
            cap.componentId(),
            3.5,
            mmResolution,
            null,
            null,
            null,
            null);

    assertTrue(
        outcome.success(),
        "Tier 3 bank fallback must share protected same-net via; got " + outcome.status());
    assertEquals("ROUTED_SHARED_PLANE_VIA", outcome.status());
    assertEquals(protectedBankVia.getId(), outcome.placedVia().getId());
  }

  @Test
  void testFilteredIslandCapacitorNeverDropsViaIntoUpstreamPowerPlane() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    double mmResolution = board.communication.getResolution(Unit.MM);
    IdentifierConfig config = IdentifierConfig.defaultConfig();
    IdentificationResult idResult = DecouplingIdentifier.identify(board, config);
    // Pick a primary same-layer task within 4.0 mm on DAC2020_bm01
    var tasks = DecouplingAssignmentPlanner.plan(board, idResult.candidates(), 8.0, false);
    DecouplingRouteTask baseTask =
        tasks.stream()
            .filter(
                t -> {
                  if (!t.isPrimary() || t.targetSupplyItemId() <= 0) {
                    return false;
                  }
                  Pin s = (Pin) board.getItem(t.supplyPinId());
                  Pin o = (Pin) board.getItem(t.targetSupplyItemId());
                  return s != null
                      && o != null
                      && SameLayerPinPrimitive.isEligible(s, o)
                      && s.getCenter().toFloat().distance(o.getCenter().toFloat())
                          <= 4.0 * mmResolution;
                })
            .findFirst()
            .orElseThrow();
    CapacitorCandidate base = baseTask.candidate();

    // Mark the rail net as having an upstream plane, and tag candidate as FILTERED_ISLAND
    Net railNet = board.rules.nets.get(base.railNetNumber());
    assertNotNull(railNet);
    railNet.setContainsPlane(true);

    CapacitorCandidate filteredCap =
        new CapacitorCandidate(
            base.componentId(),
            base.pinIdA(),
            base.pinIdB(),
            base.netNumberA(),
            base.netNumberB(),
            base.railNetNumber(),
            base.groundNetNumber(),
            base.layer(),
            base.padAreaA(),
            base.padAreaB(),
            base.score(),
            Verdict.DECOUPLING,
            base.reasonMask() | ReasonCode.FILTERED_ISLAND.mask(),
            base.audit(),
            base.owners());

    int supplyPinId = baseTask.supplyPinId();
    int groundPinId = baseTask.groundPinId();
    Pin supplyPin = (Pin) board.getItem(supplyPinId);
    Pin groundPin = (Pin) board.getItem(groundPinId);
    Pin ownerPin = (Pin) board.getItem(baseTask.targetSupplyItemId());
    assertNotNull(supplyPin);
    assertNotNull(groundPin);
    assertNotNull(ownerPin);

    DecouplingRouteTask task =
        new DecouplingRouteTask(
            filteredCap,
            supplyPinId,
            groundPinId,
            ownerPin.getId(),
            baseTask.targetGroundItemId(),
            TaskRole.PRIMARY_IC_STRAP,
            0);

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;

    BatchDecouplingRouter.PairRouteResult result =
        BatchDecouplingRouter.routeDecouplingPair(
            board,
            supplyPin,
            groundPin,
            ownerPin,
            supplyPin.firstLayer(),
            filteredCap.railNetNumber(),
            filteredCap.groundNetNumber(),
            ownerPin.getComponentId(),
            filteredCap,
            task,
            1.0,
            8.0,
            mmResolution,
            null,
            settings,
            null,
            DecouplingLockMode.HARD,
            null,
            null);

    assertTrue(
        result.success(),
        "Filtered island capacitor should route point-to-point, got " + result.status());
    for (Item item : result.newItems()) {
      if (item.containsNet(filteredCap.railNetNumber())) {
        assertFalse(
            item instanceof Via,
            "Filtered island supply rail must never drop a via into the upstream power plane");
        assertTrue(
            item.isFilteredIslandNonFeeder(), "Filtered island items must be tagged as non-feeder");
      }
    }
  }

  @Test
  void testPlaneBackedRailBeyondStrapReachRoutesViaPlaneInsteadOfDistanceExceeded()
      throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Plane-via-garland-4layer.dsn");
    double mmResolution = board.communication.getResolution(Unit.MM);
    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    var idResult = DecouplingIdentifier.identify(board, IdentifierConfig.defaultConfig());
    var tasks = DecouplingAssignmentPlanner.plan(board, idResult.candidates(), 20.0, false);
    DecouplingRouteTask task =
        tasks.stream()
            .filter(t -> t.isPrimary() && t.targetSupplyItemId() > 0)
            .findFirst()
            .orElseThrow();
    CapacitorCandidate cap = task.candidate();

    Pin supplyPin = (Pin) board.getItem(task.supplyPinId());
    Pin groundPin = (Pin) board.getItem(task.groundPinId());
    Pin ownerPin = (Pin) board.getItem(task.targetSupplyItemId());
    assertNotNull(supplyPin);
    assertNotNull(groundPin);
    assertNotNull(ownerPin);

    // Add a full-board ConductionArea plane on layer 2 (inner power plane) for the supply rail net
    int innerLayer = Math.min(2, board.getLayerCount() - 1);
    IntBox planeBox = board.getBoundingBox().offset(-(int) Math.round(2.0 * mmResolution));
    board.insertConductionArea(
        planeBox, innerLayer, new int[] {cap.railNetNumber()}, 0, false, FixedState.SYSTEM_FIXED);

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;

    // Force maxStrapLengthMm smaller than the cap-to-owner lateral distance so surface strap hits
    // the reach limit and must fall back to the plane copper on railNetNumber.
    double lateralDistMm =
        supplyPin.getCenter().toFloat().distance(ownerPin.getCenter().toFloat()) / mmResolution;
    double tightStrapLimitMm = Math.max(0.5, lateralDistMm * 0.5);

    BatchDecouplingRouter.PairRouteResult result =
        BatchDecouplingRouter.routeDecouplingPair(
            board,
            supplyPin,
            groundPin,
            ownerPin,
            supplyPin.firstLayer(),
            cap.railNetNumber(),
            cap.groundNetNumber(),
            ownerPin.getComponentId(),
            cap,
            task,
            1.0,
            tightStrapLimitMm,
            mmResolution,
            null,
            settings,
            null,
            DecouplingLockMode.HARD,
            null,
            null);

    assertTrue(
        result.success(),
        "Plane-backed supply rail exceeding surface strap reach should route via plane instead of"
            + " DISTANCE_EXCEEDED, got "
            + result.status());
    int postDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertTrue(postDrc <= baselineDrc, "Zero new clearance violations expected");
  }
}
