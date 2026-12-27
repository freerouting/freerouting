package app.freerouting.autoroute.decoupling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.pipeline.RoutingPipeline;
import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.settings.DecouplingLockMode;
import app.freerouting.settings.DecouplingSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class Stage7PreRoutedAndLockingTest {

  @Test
  void testPartialPreRoutedLockedUserCopperRoutesOnlyMissingLeg() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    double mmResolution = board.communication.getResolution(Unit.MM);
    IdentifierConfig config = IdentifierConfig.defaultConfig();
    IdentificationResult idResult = DecouplingIdentifier.identify(board, config);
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

    Pin supplyPin = (Pin) board.getItem(baseTask.supplyPinId());
    Pin groundPin = (Pin) board.getItem(baseTask.groundPinId());
    Pin ownerPin = (Pin) board.getItem(baseTask.targetSupplyItemId());
    assertNotNull(supplyPin);
    assertNotNull(groundPin);
    assertNotNull(ownerPin);

    int railNetNo = baseTask.candidate().railNetNumber();
    int layer = supplyPin.firstLayer();
    IntPoint p1 = supplyPin.getCenter().toFloat().round();
    IntPoint p2 = ownerPin.getCenter().toFloat().round();
    PolylineTrace userLockedTrace =
        board.insertTraceWithoutCleaning(
            new Polyline(p1, p2),
            layer,
            board.rules.getTraceHalfWidth(railNetNo, layer),
            new int[] {railNetNo},
            supplyPin.clearanceClassIndex(),
            FixedState.USER_FIXED);
    assertNotNull(userLockedTrace);
    int userTraceId = userLockedTrace.getId();

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    settings.decoupling.maxStrapLengthMm = 8.0;
    settings.decoupling.maxOwnerRadiusMm = 8.0;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);

    Item preserved = board.getItem(userTraceId);
    assertNotNull(preserved, "User-locked trace must remain on the board");
    assertEquals(FixedState.USER_FIXED, preserved.getFixedState());
    assertTrue(
        preserved.isDecouplingProtected(),
        "User-locked pre-routed leg must be marked decoupling-protected");

    // Verify the missing ground leg was routed cleanly
    int gndNetNo = baseTask.candidate().groundNetNumber();
    assertTrue(
        groundPin.getConnectedSet(gndNetNo).size() > 1,
        "Missing ground leg must be routed when supply leg is already user-locked");
  }

  @Test
  void testFullBoardAutoroutePreservesLockedDecouplingLoops() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");

    RoutingJob job = new RoutingJob();
    job.board = board;
    job.thread =
        new StoppableThread() {
          @Override
          protected void threadAction() {}
        };

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.autorouter.maxPasses = 5;
    settings.autorouter.maxItems = 50;
    settings.setRunOptimizer(false);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    job.routerSettings = settings;

    RoutingPipeline.create(job).run();

    int postDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertEquals(0, postDrc, "Full-board autoroute with decoupling must have 0 DRC violations");

    int lockedCopperCount = 0;
    for (Item item : board.getItems()) {
      if ((item instanceof Trace || item instanceof Via) && item.isDecouplingProtected()) {
        assertTrue(
            item.getFixedState() == FixedState.SYSTEM_FIXED
                || item.getFixedState().isPreservedRoute(),
            "HARD-locked decoupling copper must remain fixed after RoutingPipeline");
        lockedCopperCount++;
      }
    }
    assertTrue(lockedCopperCount > 0, "Expected locked decoupling copper to survive autorouting");
  }

  @Test
  void testSoftLockModeProtectsDuringDecouplingAndUnfixesAfterAutoroute() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.SOFT;

    // Immediately after decoupling pass (before autoroute), SOFT items must be SYSTEM_FIXED
    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);
    int protectedFixedCount = 0;
    for (Item item : board.getItems()) {
      if ((item instanceof Trace || item instanceof Via) && item.isDecouplingProtected()) {
        assertTrue(
            item.getFixedState() == FixedState.SYSTEM_FIXED
                || item.getFixedState().isPreservedRoute(),
            "SOFT-locked decoupling copper must be SYSTEM_FIXED through fanout");
        protectedFixedCount++;
      }
    }
    assertTrue(protectedFixedCount > 0, "Expected SOFT-locked decoupling copper after pre-route");

    // After RoutingPipeline autoroute, SOFT items transition to UNFIXED while retaining protection
    RoutingBoard board2 = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    RoutingJob job = new RoutingJob();
    job.board = board2;
    job.thread =
        new StoppableThread() {
          @Override
          protected void threadAction() {}
        };
    RouterSettings settings2 = new DefaultSettings().getSettings();
    settings2.setLayerCount(board2.getLayerCount());
    settings2.applyBoardSpecificOptimizations(board2);
    settings2.autorouter.maxPasses = 1;
    settings2.autorouter.maxItems = 10;
    settings2.setRunOptimizer(false);
    settings2.decoupling = new DecouplingSettings();
    settings2.decoupling.enabled = true;
    settings2.decoupling.lockMode = DecouplingLockMode.SOFT;
    job.routerSettings = settings2;

    RoutingPipeline.create(job).run();

    int unfixedProtectedCount = 0;
    for (Item item : board2.getItems()) {
      if ((item instanceof Trace || item instanceof Via)
          && item.isDecouplingProtected()
          && item.getFixedState() == FixedState.UNFIXED) {
        unfixedProtectedCount++;
      }
    }
    assertTrue(
        unfixedProtectedCount > 0,
        "SOFT-locked decoupling copper must transition to UNFIXED for autorouting while staying"
            + " decoupling-protected");
  }

  @Test
  void testNoneLockModeDoesNotProtectOrFixItems() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.NONE;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);
    assertTrue(summary.strapsRouted() > 0, "Expected straps routed in NONE lock mode");

    for (Item item : board.getItems()) {
      assertFalse(
          item.isDecouplingProtected(),
          "NONE lock mode must not mark any item as decoupling-protected");
    }
  }

  @Test
  void testDecouplingFlagsSurviveBoardSerializationRoundTrip() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue508-DAC2020_bm01.dsn");
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    settings.applyBoardSpecificOptimizations(board);
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);
    assertNotNull(summary);

    long protectedBefore = board.getItems().stream().filter(Item::isDecouplingProtected).count();
    assertTrue(protectedBefore > 0, "Expected decoupling-protected items before serialization");

    byte[] serialized = board.serialize(false);
    RoutingBoard restored = (RoutingBoard) BasicBoard.deserialize(serialized);
    assertNotNull(restored);

    long protectedAfter = restored.getItems().stream().filter(Item::isDecouplingProtected).count();
    assertEquals(
        protectedBefore,
        protectedAfter,
        "Item.decouplingFlags must survive board serialization round-trip");
  }
}
