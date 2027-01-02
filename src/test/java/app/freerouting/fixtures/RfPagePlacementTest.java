package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.TestFixtures;
import app.freerouting.autoroute.RfPlacementGeometry;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.sources.TestingSettings;
import java.io.FileInputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class RfPagePlacementTest extends RoutingFixtureTest {

  @Test
  void twoPagesKeepConnectedPartsTogether() throws Exception {
    RoutingBoard start = readBoard("rf-page-two.dsn");
    double beforeA = componentDistanceMm(start, "U1", "R1");
    double beforeB = componentDistanceMm(start, "U2", "R2");
    RoutingJob job = place("rf-page-two");
    assertTrue(componentDistanceMm(job.board, "U1", "R1") < beforeA + 1.0);
    assertTrue(componentDistanceMm(job.board, "U2", "R2") < beforeB + 1.0);
    assertTrue(
        componentDistanceMm(job.board, "U1", "R1") < 20.0,
        "U1 and R1 stayed far apart on the same page");
    assertTrue(
        componentDistanceMm(job.board, "U2", "R2") < 20.0,
        "U2 and R2 stayed far apart on the same page");
  }

  @Test
  void samePageFileUsedTwiceKeepsSeparateInstances() throws Exception {
    RoutingJob job = place("rf-page-reuse");
    assertEquals("/inst-1", job.kicadFootprintPages.page("U1").instance());
    assertEquals("/inst-2", job.kicadFootprintPages.page("U2").instance());
    assertTrue(componentDistanceMm(job.board, "U1", "R1") < 25.0);
    assertTrue(componentDistanceMm(job.board, "U2", "R2") < 25.0);
  }

  @Test
  void nestedPagesKeepParentAndChildApartAsInstances() throws Exception {
    RoutingJob job = place("rf-page-nested");
    assertEquals("/parent", job.kicadFootprintPages.page("U1").instance());
    assertEquals("/parent/child", job.kicadFootprintPages.page("U2").instance());
    assertEquals("/parent", job.kicadFootprintPages.page("U2").parentInstance());
    assertTrue(componentDistanceMm(job.board, "U1", "R1") < 25.0);
    assertTrue(componentDistanceMm(job.board, "U2", "R2") < 25.0);
  }

  @Test
  void globalLabelNetsStillPullConnectedPartsTogether() throws Exception {
    RoutingJob job = place("rf-page-global");
    assertTrue(componentDistanceMm(job.board, "U1", "R1") < 25.0);
    assertTrue(componentDistanceMm(job.board, "U2", "R2") < 25.0);
  }

  @Test
  void lockedPartOnAPageDoesNotMove() throws Exception {
    RoutingBoard start = readBoard("rf-page-locked.dsn");
    Component original = start.components.get("J1");
    RoutingJob job = place("rf-page-locked");
    Component locked = job.board.components.get("J1");
    assertEquals(
        mm(start, original.getExactLocation().x),
        mm(job.board, locked.getExactLocation().x),
        1.0e-6);
    assertEquals(
        mm(start, original.getExactLocation().y),
        mm(job.board, locked.getExactLocation().y),
        1.0e-6);
  }

  @Test
  void decouplingCapacitorMovesTowardItsSupplyPin() throws Exception {
    RoutingBoard start = readBoard("rf-page-decouple.dsn");
    double before = componentDistanceMm(start, "C2", "U1");
    RoutingJob job = place("rf-page-decouple");
    double after = componentDistanceMm(job.board, "C2", "U1");
    assertTrue(after < before, "C2 stayed far from U1: " + after + " mm");
  }

  @Test
  void movedPartsEndOnAbsoluteNinetyDegreeSteps() throws Exception {
    RoutingJob job = place("rf-page-rotate");
    for (int i = 1; i <= job.board.components.count(); i++) {
      Component placed = job.board.components.get(i);
      assertTrue(
          RfPlacementGeometry.isNinetyDegreeStep(placed.getRotationInDegree()),
          placed.name + " rotated off a 90-degree step");
    }
  }

  @Test
  void fortyFiveDegreeStartSnapsOnlyForMovedParts() throws Exception {
    RoutingJob job = place("rf-place-rotate-45");
    assertEquals(45.0, job.board.components.get("U1").getRotationInDegree(), 1.0e-6);
    for (String name : List.of("R1", "R2")) {
      double rotation = job.board.components.get(name).getRotationInDegree();
      assertTrue(RfPlacementGeometry.isNinetyDegreeStep(rotation), name + " at " + rotation);
    }
  }

  @Test
  void chosenRotationStepAllowsOtherAngles() throws Exception {
    RoutingJob job = load("rf-place-rotate-45");
    job.routerSettings.rf.layoutRotationStep = 45;
    runPlace(job);
    double rotation = job.board.components.get("R2").getRotationInDegree();
    assertEquals(RfPlacementGeometry.snapRotationDegrees(rotation, 45.0), rotation, 1.0e-6);
  }

  @Test
  void manyPartsFarOutsideAreAllPlaced() throws Exception {
    for (boolean pages : new boolean[] {false, true}) {
      RoutingJob job = load("rf-place-far-outside");
      job.routerSettings.rf.layoutPageTogether = pages;
      runPlace(job);
      assertEquals(42, job.board.components.count());
      for (int i = 1; i <= job.board.components.count(); i++) {
        Component placed = job.board.components.get(i);
        assertTrue(onBoard(job.board, placed), placed.name + " stayed outside the board");
      }
      assertEquals(0, RfPlacementGeometry.overlapCount(job, job.layoutCourtyardOrigins));
    }
  }

  @Test
  void unplacedPartDoesNotBlockImprovement() throws Exception {
    final RoutingBoard start = readBoard("rf-place-blocked.dsn");
    RoutingJob job = load("rf-place-blocked");
    job.routerSettings.rf.layoutPageTogether = false;
    List<String> log = new CopyOnWriteArrayList<>();
    job.addLogEntryAddedEventListener(event -> log.add(event.getLogEntry().getMessage()));
    runPlace(job);
    Component before = start.components.get("X1");
    Component after = job.board.components.get("X1");
    assertEquals(before.getExactLocation().x, after.getExactLocation().x, 1.0e-6);
    assertEquals(before.getExactLocation().y, after.getExactLocation().y, 1.0e-6);
    assertEquals(45.0, after.getRotationInDegree(), 1.0e-6);
    assertTrue(componentDistanceMm(job.board, "U1", "R1") < 15.0);
    assertTrue(componentDistanceMm(job.board, "R1", "R2") < 15.0);
    assertTrue(
        log.stream().anyMatch(line -> line.contains("Unplaced parts stayed where they were: X1")));
    assertTrue(
        job.placementStats.row(app.freerouting.autoroute.RfPlacementStats.MOVES).accepted > 0,
        "no improving step was accepted");
  }

  @Test
  void unlockedCanOutsideTheBoardMovesInWithItsParts() throws Exception {
    RoutingJob job = load("rf-place-can-outside");
    job.routerSettings.rf.layoutPlaceInCans = true;
    runPlace(job);
    Component can = job.board.components.get("SH1");
    assertTrue(onBoard(job.board, can), "SH1 stayed outside the board");
    for (String name : List.of("U1", "C1", "R1")) {
      assertTrue(
          RfPlacementGeometry.insideCan(
              job, job.board.components.get(name), can, job.layoutCourtyardOrigins),
          name + " was not placed inside SH1");
    }
    assertFalse(
        RfPlacementGeometry.insideCan(
            job, job.board.components.get("U2"), can, job.layoutCourtyardOrigins));
  }

  @Test
  void canWithoutRoomOnTheBoardFailsFast() throws Exception {
    RoutingJob job = load("rf-place-can-blocked");
    job.routerSettings.rf.layoutPlaceInCans = true;
    List<String> log = new CopyOnWriteArrayList<>();
    job.addLogEntryAddedEventListener(event -> log.add(event.getLogEntry().getMessage()));
    assertTimeoutPreemptively(Duration.ofSeconds(30), () -> runPlace(job));
    Component can = job.board.components.get("SH1");
    assertEquals(150.0, mm(job.board, can.getExactLocation().x), 1.0e-6);
    assertTrue(onBoard(job.board, job.board.components.get("C1")));
    assertTrue(log.stream().anyMatch(line -> line.contains("RF can SH1 found no free place")));
  }

  private static boolean onBoard(RoutingBoard board, Component component) {
    double x = mm(board, component.getExactLocation().x);
    double y = -mm(board, component.getExactLocation().y);
    return x > 0.0 && x < 50.0 && y > 0.0 && y < 40.0;
  }

  @Test
  void partsFitInsideThePageCanWhenTheSettingIsOn() throws Exception {
    RoutingJob job = load("rf-page-can-fit");
    job.routerSettings.rf.layoutPlaceInCans = true;
    runPlace(job);
    Component can = job.board.components.get("SH1");
    assertTrue(
        RfPlacementGeometry.insideCan(
            job, job.board.components.get("U1"), can, job.layoutCourtyardOrigins),
        "U1 was not placed inside SH1");
    assertTrue(
        RfPlacementGeometry.insideCan(
            job, job.board.components.get("C1"), can, job.layoutCourtyardOrigins),
        "C1 was not placed inside SH1");
  }

  @Test
  void partsStayOutsideWhenTheCanDoesNotFit() throws Exception {
    RoutingBoard start = readBoard("rf-page-can-nofit.dsn");
    RoutingJob job = load("rf-page-can-nofit");
    job.routerSettings.rf.layoutPlaceInCans = true;
    runPlace(job);
    Component can = job.board.components.get("SH4");
    assertTrue(
        !RfPlacementGeometry.insideCan(
            job, job.board.components.get("U1"), can, job.layoutCourtyardOrigins),
        "U1 was placed inside a can that does not fit");
    assertTrue(
        !RfPlacementGeometry.insideCan(
            job, job.board.components.get("C1"), can, job.layoutCourtyardOrigins),
        "C1 was placed inside a can that does not fit");
    assertTrue(
        !RfPlacementGeometry.insideCan(
            job, job.board.components.get("R1"), can, job.layoutCourtyardOrigins),
        "R1 was placed inside a can that does not fit");
  }

  @Test
  void twoIdenticalRunsGiveTheSamePlacement() throws Exception {
    RoutingJob first = place("rf-page-two");
    RoutingJob second = place("rf-page-two");
    assertEquals(poses(first), poses(second));
  }

  @Test
  void placementOffLeavesTheBoardUnchanged() throws Exception {
    final RoutingBoard start = readBoard("rf-page-two.dsn");
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob("rf-page-two.dsn", settings);
    job.routerSettings.maxThreads = 1;
    job.routerSettings.rf.enabled = true;
    job.routerSettings.rf.layoutSuggestion = false;
    job.routerSettings.setRunRouter(false);
    job.routerSettings.fanout.enabled = false;
    job.routerSettings.setRunOptimizer(false);
    job.loadKiCadBoardZones(TestFixtures.resolvePath("rf-page-two.kicad_pcb").toString());
    runPlace(job);
    for (int i = 1; i <= start.components.count(); i++) {
      Component original = start.components.get(i);
      Component placed = job.board.components.get(original.name);
      assertEquals(
          mm(start, original.getExactLocation().x),
          mm(job.board, placed.getExactLocation().x),
          1.0e-6);
      assertEquals(
          mm(start, original.getExactLocation().y),
          mm(job.board, placed.getExactLocation().y),
          1.0e-6);
    }
  }

  private RoutingJob place(String stem) throws Exception {
    RoutingJob job = load(stem);
    runPlace(job);
    return job;
  }

  private RoutingJob load(String stem) throws Exception {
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
    job.routerSettings.rf.layoutPlaceSeed = 1;
    job.routerSettings.rf.layoutRotationStep = 90;
    job.routerSettings.setRunRouter(false);
    job.routerSettings.fanout.enabled = false;
    job.routerSettings.setRunOptimizer(false);
    assertTrue(job.loadKiCadBoardZones(TestFixtures.resolvePath(stem + ".kicad_pcb").toString()));
    return job;
  }

  private void runPlace(RoutingJob job) {
    runRoutingJob(job);
    assertEquals(RoutingJobState.COMPLETED, job.state);
  }

  private static RoutingBoard readBoard(String filename) throws Exception {
    try (FileInputStream input = new FileInputStream(TestFixtures.resolveFile(filename))) {
      BoardReadResult result = DsnReader.readBoard(input, null, null, filename);
      return switch (result) {
        case BoardReadResult.Success success -> (RoutingBoard) success.board();
        case BoardReadResult.OutlineMissing missing -> (RoutingBoard) missing.board();
        default -> throw new IllegalStateException("Could not read " + filename + ": " + result);
      };
    }
  }

  private static double componentDistanceMm(RoutingBoard board, String a, String b) {
    Component ca = board.components.get(a);
    Component cb = board.components.get(b);
    return PhysicalLengthUnits.boardToMm(
        ca.getExactLocation().distance(cb.getExactLocation()), board.communication);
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
