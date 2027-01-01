package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.autoroute.RfPlacementGeometry;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.sources.TestingSettings;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RfCircuitPlacementTest extends RoutingFixtureTest {

  @Test
  void connectedPartsMoveCloserTogether() throws Exception {
    RoutingBoard start = readBoard();
    double before = componentDistanceMm(start, "R1", "R2");
    RoutingJob job = place();
    double after = componentDistanceMm(job.board, "R1", "R2");
    assertTrue(after < before - 2.0, "R1 and R2 stayed far apart: " + after + " mm");
  }

  @Test
  void lockedPartDoesNotMove() throws Exception {
    RoutingBoard start = readBoard();
    Component original = start.components.get("J1");
    double x = mm(start, original.getExactLocation().x);
    double y = mm(start, original.getExactLocation().y);
    double rotation = original.getRotationInDegree();
    RoutingJob job = place();
    Component locked = job.board.components.get("J1");
    assertEquals(x, mm(job.board, locked.getExactLocation().x), 1.0e-6);
    assertEquals(y, mm(job.board, locked.getExactLocation().y), 1.0e-6);
    assertEquals(rotation, locked.getRotationInDegree(), 1.0e-9);
  }

  @Test
  void unlockedPartFollowsLockedConnector() throws Exception {
    RoutingBoard start = readBoard();
    double before = componentDistanceMm(start, "R1", "J1");
    RoutingJob job = place();
    Component locked = job.board.components.get("J1");
    Component original = start.components.get("J1");
    assertEquals(
        mm(start, original.getExactLocation().x),
        mm(job.board, locked.getExactLocation().x),
        1.0e-6);
    double after = componentDistanceMm(job.board, "R1", "J1");
    assertTrue(after < before, "R1 did not follow locked J1: " + after + " mm");
  }

  @Test
  void courtyardOverlapIsRemoved() throws Exception {
    RoutingJob started = load();
    started.board = readBoard();
    started.layoutCourtyardOrigins = RfPlacementGeometry.snapshotPoses(started.board);
    assertTrue(
        RfPlacementGeometry.overlapCount(started, started.layoutCourtyardOrigins) > 0,
        "fixture courtyards of C10 and C11 should start overlapped");
    runPlace(started);
    started.layoutCourtyardOrigins = RfPlacementGeometry.snapshotPoses(readBoard());
    assertEquals(
        0,
        RfPlacementGeometry.overlapCount(started, started.layoutCourtyardOrigins),
        "courtyards still overlap after placement");
  }

  @Test
  void decouplingCapacitorMovesTowardItsSupplyPin() throws Exception {
    RoutingBoard start = readBoard();
    double before = supplyDistanceMm(start);
    RoutingJob job = place();
    double after = supplyDistanceMm(job.board);
    assertTrue(after < before, "C2 stayed far from the U1 supply pin: " + after + " mm");
  }

  @Test
  void twoIdenticalRunsGiveTheSamePlacement() throws Exception {
    RoutingJob first = place();
    RoutingJob second = place();
    assertEquals(poses(first), poses(second));
  }

  @Test
  void placementKeepsOnlyNinetyDegreeRotationSteps() throws Exception {
    RoutingBoard start = readBoard();
    RoutingJob job = place();
    for (int i = 1; i <= job.board.components.count(); i++) {
      Component placed = job.board.components.get(i);
      Component original = start.components.get(placed.name);
      assertTrue(
          app.freerouting.autoroute.RfPlacementGeometry.isNinetyDegreeStep(
              placed.getRotationInDegree(), original.getRotationInDegree()),
          placed.name + " rotated off a 90-degree step");
    }
  }

  private RoutingJob place() throws Exception {
    RoutingJob job = load();
    runPlace(job);
    return job;
  }

  private RoutingJob load() throws Exception {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob("rf-circuit-place.dsn", settings);
    job.routerSettings.maxThreads = 1;
    job.routerSettings.rf.enabled = true;
    job.routerSettings.rf.layoutSuggestion = true;
    job.routerSettings.rf.layoutCircuitFollow = true;
    job.routerSettings.rf.layoutPlaceSeed = 1;
    job.routerSettings.rf.layoutPlaceTimeout = "00:00:20";
    job.routerSettings.setRunRouter(false);
    job.routerSettings.fanout.enabled = false;
    job.routerSettings.setRunOptimizer(false);
    assertTrue(
        job.loadKiCadBoardZones(TestFixtures.resolvePath("rf-circuit-place.kicad_pcb").toString()));
    return job;
  }

  private void runPlace(RoutingJob job) {
    runRoutingJob(job);
    assertEquals(RoutingJobState.COMPLETED, job.state);
  }

  private static RoutingBoard readBoard() throws Exception {
    try (FileInputStream input =
        new FileInputStream(TestFixtures.resolveFile("rf-circuit-place.dsn"))) {
      BoardReadResult result = DsnReader.readBoard(input, null, null, "rf-circuit-place.dsn");
      return switch (result) {
        case BoardReadResult.Success success -> (RoutingBoard) success.board();
        case BoardReadResult.OutlineMissing missing -> (RoutingBoard) missing.board();
        default ->
            throw new IllegalStateException("Could not read rf-circuit-place.dsn: " + result);
      };
    }
  }

  private static double componentDistanceMm(RoutingBoard board, String a, String b) {
    Component ca = board.components.get(a);
    Component cb = board.components.get(b);
    return PhysicalLengthUnits.boardToMm(
        ca.getExactLocation().distance(cb.getExactLocation()), board.communication);
  }

  private static double supplyDistanceMm(RoutingBoard board) {
    Pin supply = null;
    Pin cap = null;
    int vcc = board.rules.nets.get("VCC", 1).netNumber;
    for (Pin pin : board.getComponentPins(board.components.get("U1").id)) {
      if (pin.containsNet(vcc)) {
        supply = pin;
        break;
      }
    }
    for (Pin pin : board.getComponentPins(board.components.get("C2").id)) {
      if (pin.containsNet(vcc)) {
        cap = pin;
      }
    }
    FloatPoint a = cap.getCenter().toFloat();
    FloatPoint b = supply.getCenter().toFloat();
    return PhysicalLengthUnits.boardToMm(a.distance(b), board.communication);
  }

  private static List<String> poses(RoutingJob job) {
    List<String> result = new ArrayList<>();
    for (int i = 1; i <= job.board.components.count(); i++) {
      Component component = job.board.components.get(i);
      result.add(
          component.name
              + ":"
              + mm(job.board, component.getExactLocation().x)
              + ","
              + mm(job.board, component.getExactLocation().y)
              + ","
              + component.getRotationInDegree());
    }
    return result;
  }

  private static double mm(RoutingBoard board, double boardUnits) {
    return PhysicalLengthUnits.boardToMm(boardUnits, board.communication);
  }
}
