package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.sources.TestingSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class RfPlacementRoomTest extends RoutingFixtureTest {

  private final List<String> log = new CopyOnWriteArrayList<>();

  @Test
  void mixedClearancePairsKeepTheLargerClearance() throws Exception {
    RoutingBoard board = place("rf-place-room", 0.0, false).board;
    for (Pin a : board.getPins()) {
      for (Pin b : board.getPins()) {
        if (a.getComponentId() >= b.getComponentId() || a.sharesNet(b)) {
          continue;
        }
        double need =
            mm(
                board,
                board.rules.clearanceMatrix.getValue(
                    a.clearanceClassIndex(), b.clearanceClassIndex(), 0, false));
        assertTrue(gap(board, a.boundingBox(), b.boundingBox()) >= need - 0.005);
      }
    }
    assertTrue(
        board.rules.clearanceMatrix.getValue(
                board.rules.nets.get("N1", 1).getNetClass().getTraceClearanceClass(), 1, 0, false)
            > board.rules.clearanceMatrix.getValue(1, 1, 0, false));
  }

  @Test
  void moreRoomSpreadsPartsAndReservesPlaneVias() throws Exception {
    double tight = smallestGap(place("rf-place-room", 0.0, false).board);
    assertTrue(log.stream().noneMatch(line -> line.contains("Routing room factor")));
    double wide = smallestGap(place("rf-place-room", 3.0, false).board);
    assertTrue(wide > tight + 0.3, "gap " + tight + " grew only to " + wide);
    assertTrue(
        log.stream().anyMatch(line -> line.matches(".*[1-9]\\d* plane via place.*")),
        String.join("\n", log));
  }

  @Test
  void roomPlacementIsDeterministic() throws Exception {
    assertEquals(
        poses(place("rf-place-room", 1.0, false).board),
        poses(place("rf-place-room", 1.0, false).board));
  }

  @Test
  void blockedCanNamesLockedPartsAndMissingSpace() throws Exception {
    place("rf-place-can-blocked", 1.0, true);
    assertTrue(
        log.stream()
            .anyMatch(
                line ->
                    line.contains("RF can SH1 needs")
                        && line.contains("Locked parts in the way at the least blocked place: U")
                        && line.contains("are missing")),
        String.join("\n", log));
  }

  private RoutingJob place(String stem, double spacing, boolean cans) throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob(stem + ".dsn", settings);
    job.routerSettings.maxThreads = 1;
    job.routerSettings.rf.enabled = true;
    job.routerSettings.rf.layoutSuggestion = true;
    job.routerSettings.rf.layoutEffort = app.freerouting.settings.PlacementEffort.FAST;
    job.routerSettings.rf.layoutCircuitFollow = true;
    job.routerSettings.rf.layoutPageTogether = true;
    job.routerSettings.rf.layoutPlaceInCans = cans;
    job.routerSettings.rf.layoutPlaceSeed = 1;
    job.routerSettings.rf.layoutRotationStep = 90;
    job.routerSettings.rf.layoutSpacing = spacing;
    job.routerSettings.rf.placementAllowAll = true;
    job.routerSettings.setRunRouter(false);
    job.routerSettings.fanout.enabled = false;
    job.routerSettings.setRunOptimizer(false);
    if (cans) {
      assertTrue(job.loadKiCadBoardZones(TestFixtures.resolvePath(stem + ".kicad_pcb").toString()));
    }
    job.addLogEntryAddedEventListener(event -> log.add(event.getLogEntry().getMessage()));
    runRoutingJob(job);
    assertEquals(RoutingJobState.COMPLETED, job.state);
    return job;
  }

  private static double smallestGap(RoutingBoard board) {
    double best = Double.MAX_VALUE;
    for (Pin a : board.getPins()) {
      for (Pin b : board.getPins()) {
        if (a.getComponentId() < b.getComponentId()) {
          best = Math.min(best, gap(board, a.boundingBox(), b.boundingBox()));
        }
      }
    }
    return best;
  }

  private static double gap(RoutingBoard board, IntBox a, IntBox b) {
    double dx = Math.max(0, Math.max(a.ll.x - b.ur.x, b.ll.x - a.ur.x));
    double dy = Math.max(0, Math.max(a.ll.y - b.ur.y, b.ll.y - a.ur.y));
    return mm(board, Math.hypot(dx, dy));
  }

  private static List<String> poses(RoutingBoard board) {
    List<String> result = new ArrayList<>();
    for (int i = 1; i <= board.components.count(); i++) {
      Component c = board.components.get(i);
      result.add(c.name + c.getExactLocation() + c.getRotationInDegree());
    }
    return result;
  }

  private static double mm(RoutingBoard board, double units) {
    return PhysicalLengthUnits.boardToMm(units, board.communication);
  }
}
