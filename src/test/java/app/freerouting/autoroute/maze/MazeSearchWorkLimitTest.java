package app.freerouting.autoroute.maze;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.core.StoppableThread;
import app.freerouting.datastructures.WorkLimit;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.IOException;
import java.util.Collection;
import java.util.Iterator;
import org.junit.jupiter.api.Test;

/** A maze search with a {@link WorkLimit} stops after the same step on every run. */
class MazeSearchWorkLimitTest {

  private static final String FIXTURE = "Issue143-rpi_splitter.dsn";

  @Test
  void stopsExactlyWhenTheStepsRunOut() throws IOException {
    WorkLimit unlimited = new WorkLimit(Long.MAX_VALUE);
    assertNotNull(search(unlimited).findConnection(), "the connection must be found");
    long stepsNeeded = unlimited.steps();
    assertTrue(stepsNeeded > 10, "the search must take more than a few steps: " + stepsNeeded);

    WorkLimit enough = new WorkLimit(stepsNeeded);
    assertNotNull(search(enough).findConnection());
    assertEquals(stepsNeeded, enough.steps());

    WorkLimit oneShort = new WorkLimit(stepsNeeded - 1);
    MazeSearchEngine stopped = search(oneShort);
    assertNull(stopped.findConnection());
    assertEquals(stepsNeeded - 1, oneShort.steps());
    assertEquals(FailureReason.FailureType.TIME_LIMIT_EXCEEDED, stopped.getFailureReason().type());
  }

  /** Sets up the search for the first unconnected pair of items of the fixture board. */
  private static MazeSearchEngine search(WorkLimit limit) throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard(FIXTURE);
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.setLayerCount(board.getLayerCount());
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
      AutorouteEngine engine =
          board.initAutoroute(
              netNo, ctrl.traceClearanceClassIndex, (StoppableThread) null, limit, false);
      MazeSearchEngine candidate =
          MazeSearchEngine.create(
              first.getConnectedSet(netNo), second.getConnectedSet(netNo), engine, ctrl);
      if (candidate.isInitialized()) {
        return candidate;
      }
    }
    throw new AssertionError(FIXTURE + " must have an unconnected pair the search can start on");
  }
}
