package app.freerouting.autoroute.maze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.core.StoppableThread;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import java.util.Collection;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link MazeSearchEngine#classifyExhaustedFailure()}. */
class MazeSearchEngineFailureReasonTest {

  private static MazeSearchEngine createSearchEngine() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue143-rpi_splitter.dsn");
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    AutorouteControl ctrl = new AutorouteControl(board, 1, settings);
    AutorouteEngine engine =
        board.initAutoroute(1, ctrl.traceClearanceClassIndex, (StoppableThread) null, null, false);
    return new MazeSearchEngine(engine, ctrl);
  }

  @Test
  void classifiesViaPlacementBlocked() throws IOException {
    MazeSearchEngine engine = createSearchEngine();
    engine.viaExpansionAttempts = 5;
    engine.viaExpansionSuccesses = 0;

    FailureReason reason = engine.classifyExhaustedFailure();
    assertEquals(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, reason.type());
  }

  @Test
  void classifiesRipupDisallowed() throws IOException {
    MazeSearchEngine engine = createSearchEngine();
    engine.ctrl.ripupAllowed = false;
    engine.obstacleRoomsBlockedByRipupDisabled = 3;
    engine.rippableRoomsAccepted = 0;

    FailureReason reason = engine.classifyExhaustedFailure();
    assertEquals(FailureReason.FailureType.RIPUP_DISALLOWED, reason.type());
  }

  @Test
  void classifiesRipupDisallowedOverViaPlacementBlockedOnTwoLayerBoardWhenRipupDisabled()
      throws IOException {
    MazeSearchEngine engine = createSearchEngine();
    assertTrue(engine.ctrl.layerCount > 1, "Fixture board must have at least 2 layers");
    engine.ctrl.ripupAllowed = false;
    engine.viaExpansionAttempts = 5;
    engine.viaExpansionSuccesses = 0;
    engine.obstacleRoomsBlockedByRipupDisabled = 2;
    engine.rippableRoomsAccepted = 0;

    FailureReason reason = engine.classifyExhaustedFailure();
    assertEquals(FailureReason.FailureType.RIPUP_DISALLOWED, reason.type());
  }

  @Test
  void classifiesViaPlacementBlockedWhenRipupDisabledAndNoObstacleRoomsBlockedByRipup()
      throws IOException {
    MazeSearchEngine engine = createSearchEngine();
    assertTrue(engine.ctrl.layerCount > 1, "Fixture board must have at least 2 layers");
    engine.ctrl.ripupAllowed = false;
    engine.viaExpansionAttempts = 3;
    engine.viaExpansionSuccesses = 0;
    engine.obstacleRoomsBlockedByRipupDisabled = 0;
    engine.rippableRoomsAccepted = 0;

    FailureReason reason = engine.classifyExhaustedFailure();
    assertEquals(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, reason.type());
  }

  @Test
  void classifiesViaPlacementBlockedWhenRipupAllowedEvenIfRipupDisabledCounterNonZero()
      throws IOException {
    MazeSearchEngine engine = createSearchEngine();
    assertTrue(engine.ctrl.layerCount > 1, "Fixture board must have at least 2 layers");
    engine.ctrl.ripupAllowed = true;
    engine.viaExpansionAttempts = 4;
    engine.viaExpansionSuccesses = 0;
    engine.obstacleRoomsBlockedByRipupDisabled = 1;
    engine.rippableRoomsAccepted = 0;

    FailureReason reason = engine.classifyExhaustedFailure();
    assertEquals(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, reason.type());
  }

  @Test
  void classifiesRipupBlocked() throws IOException {
    MazeSearchEngine engine = createSearchEngine();
    engine.obstacleRoomsBlockedByProtectedOrFixed = 4;
    engine.rippableRoomsAccepted = 0;

    FailureReason reason = engine.classifyExhaustedFailure();
    assertEquals(FailureReason.FailureType.RIPUP_BLOCKED, reason.type());
  }

  @Test
  void fallsBackToClearanceWalkedExhaustedWhenRippableRoomsAccepted() throws IOException {
    MazeSearchEngine engine = createSearchEngine();
    engine.obstacleRoomsBlockedByProtectedOrFixed = 4;
    engine.rippableRoomsAccepted = 1;

    FailureReason reason = engine.classifyExhaustedFailure();
    assertEquals(FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, reason.type());
  }

  @Test
  void preservesTimeLimitExceededWhenStopRequestedDuringSearch() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("Issue143-rpi_splitter.dsn");
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
    AtomicBoolean stopRequested = new AtomicBoolean(false);
    StoppableThread stoppable =
        new StoppableThread() {
          @Override
          protected void threadAction() {}

          @Override
          public boolean isStopRequested() {
            return stopRequested.get();
          }
        };

    MazeSearchEngine searchEngine = null;
    for (int netNo = 1; netNo <= board.rules.nets.maxNetNumber(); netNo++) {
      Collection<Item> items = board.getConnectableItems(netNo);
      if (items.size() < 2) {
        continue;
      }
      Iterator<Item> it = items.iterator();
      Item first = it.next();
      Item second = it.next();
      if (first.getConnectedSet(netNo).contains(second)) {
        continue;
      }
      AutorouteControl ctrl = new AutorouteControl(board, netNo, settings);
      AutorouteEngine autorouteEngine =
          board.initAutoroute(netNo, ctrl.traceClearanceClassIndex, stoppable, null, false);
      MazeSearchEngine candidate =
          MazeSearchEngine.create(
              first.getConnectedSet(netNo), second.getConnectedSet(netNo), autorouteEngine, ctrl);
      if (candidate.isInitialized()) {
        searchEngine = candidate;
        break;
      }
    }
    assertNotNull(searchEngine, "Fixture board must have an initializable unconnected net");

    stopRequested.set(true);
    MazeSearchEngine.Result result = searchEngine.findConnection();
    assertNull(result);
    assertNotNull(searchEngine.getFailureReason());
    assertEquals(
        FailureReason.FailureType.TIME_LIMIT_EXCEEDED, searchEngine.getFailureReason().type());
  }
}
