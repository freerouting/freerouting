package app.freerouting.autoroute.decoupling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.pipeline.BatchAutorouter;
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
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    job.routerSettings = settings;

    BatchAutorouter router = new BatchAutorouter(job);
    router.runBatchLoop();

    int postDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertEquals(0, postDrc, "Full-board autoroute with decoupling must have 0 DRC violations");

    int lockedCopperCount = 0;
    for (Item item : board.getItems()) {
      if ((item instanceof Trace || item instanceof Via) && item.isDecouplingProtected()) {
        assertTrue(
            item.getFixedState() == FixedState.SYSTEM_FIXED
                || item.getFixedState().isPreservedRoute(),
            "HARD-locked decoupling copper must remain fixed after BatchAutorouter");
        lockedCopperCount++;
      }
    }
    assertTrue(lockedCopperCount > 0, "Expected locked decoupling copper to survive autorouting");
  }
}
