package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.PlacementTestBoard.Pad;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.io.kicad.KiCadFootprintPages;
import app.freerouting.settings.PlacementEffort;
import app.freerouting.settings.sources.DefaultSettings;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RfPlacementSearchTest {

  private static PlacementTestBoard board() {
    PlacementTestBoard board = new PlacementTestBoard(40, 30);
    board.two("J1", 4, 15, true, "A", "GND");
    board.part(
        "U1",
        60,
        10,
        false,
        new Pad("1", -2, -1, "B"),
        new Pad("2", -2, 1, "VCC"),
        new Pad("3", 2, -1, "C"),
        new Pad("4", 2, 1, "D"));
    board.two("R1", 60, 15, false, "A", "B");
    board.two("R2", 60, 20, false, "C", "E");
    board.two("R3", 60, 25, false, "D", "E");
    board.two("R4", 65, 25, false, "E", "F");
    board.two("C1", 65, 20, false, "VCC", "GND");
    board.two("J2", 36, 15, true, "F", "VCC");
    return board;
  }

  @Test
  void effortLevelsHaveFixedSteps() {
    assertEquals(PlacementEffort.NORMAL, new DefaultSettings().getSettings().rf.layoutEffort);
    assertTrue(PlacementEffort.FAST.steps(100) < PlacementEffort.NORMAL.steps(100));
    assertTrue(PlacementEffort.NORMAL.steps(100) < PlacementEffort.THOROUGH.steps(100));
    assertTrue(PlacementEffort.NORMAL.starts() > 1);
    assertTrue(PlacementEffort.THOROUGH.routingRounds() > 0);
    assertEquals(PlacementEffort.THOROUGH.steps(10_000), PlacementEffort.THOROUGH.steps(20_000));
  }

  @Test
  void searchTriesEveryKindOfChangeAndKeepsLockedParts() {
    PlacementTestBoard board = board();
    RoutingJob job = board.dsnJob(null);
    StringBuilder pages = new StringBuilder("(kicad_pcb");
    for (PlacementTestBoard.Part part : board.parts) {
      String page = part.ref().matches("R[234]") ? "b" : "a";
      pages
          .append("(footprint \"x\" (property \"Reference\" \"")
          .append(part.ref())
          .append("\") (path \"/")
          .append(page)
          .append('/')
          .append(part.ref())
          .append("\") (sheetname \"/")
          .append(page)
          .append("/\"))");
    }
    job.kicadFootprintPages = KiCadFootprintPages.parse(pages.append(')').toString());
    Map<String, String> before = PlacementTestBoard.poses(job);
    RfLayoutPlacement.run(job);
    Map<String, String> after = PlacementTestBoard.poses(job);
    assertEquals(before.get("J1"), after.get("J1"));
    assertEquals(before.get("J2"), after.get("J2"));
    RfPlacementStats stats = job.placementStats;
    assertEquals(PlacementEffort.FAST.steps(6), stats.steps);
    for (String kind :
        new String[] {RfPlacementStats.MOVES, RfPlacementStats.TURNS, RfPlacementStats.GROUPS}) {
      assertTrue(stats.row(kind).tried > 0, kind);
    }
    assertTrue(
        board.log.stream()
            .anyMatch(
                l ->
                    l.matches(
                        "Placement progress: round=1; step=\\d+; score=[\\d.]+; missing=n/a;"
                            + " networks=none; phase=final")));
  }

  @Test
  void unplacedPartDoesNotStopTheOthers() {
    PlacementTestBoard board = board();
    board.part("U9", 100, 50, false, new Pad("1", -30, 0, "E"), new Pad("2", 30, 0, "F"));
    RoutingJob job = board.dsnJob(null);
    Map<String, String> before = PlacementTestBoard.poses(job);
    RfLayoutPlacement.run(job);
    Map<String, String> after = PlacementTestBoard.poses(job);
    assertEquals(before.get("U9"), after.get("U9"));
    assertNotEquals(before.get("R1"), after.get("R1"));
    assertTrue(job.placementStats.triedChanges() > 0);
    assertTrue(board.log.stream().anyMatch(l -> l.contains("U9 could not be placed")));
  }

  @Test
  void stopKeepsTheBestLayoutSoFar() {
    PlacementTestBoard board = board();
    RoutingJob job = board.dsnJob(null);
    job.routerSettings.rf.layoutEffort = PlacementEffort.NORMAL;
    job.thread =
        new StoppableThread() {
          @Override
          protected void threadAction() {}
        };
    job.addLogEntryAddedEventListener(
        event -> {
          if (event.getLogEntry().getMessage().endsWith("phase=search")) {
            job.thread.requestStop();
          }
        });
    RfLayoutPlacement.run(job);
    RfPlacementStats stats = job.placementStats;
    assertTrue(stats.stopped);
    assertTrue(stats.steps > 0 && stats.steps < PlacementEffort.NORMAL.steps(6));
    assertTrue(stats.finalScore <= stats.firstScore);
    double x = Double.parseDouble(PlacementTestBoard.poses(job).get("R1").split(" ")[0]);
    assertTrue(x < 40, "the layout was not written to the board");
  }

  @Test
  void thoroughEffortLearnsFromMissingConnections() {
    PlacementTestBoard board = new PlacementTestBoard(30, 20);
    // A wall across the board on both layers cuts the connection between J1 and R1.
    board.keepout =
        "(keepout \"\" (rect F.Cu 9000 -20000 10000 0))"
            + "(keepout \"\" (rect B.Cu 9000 -20000 10000 0))";
    board.part("J1", 5, 10, true, new Pad("1", 0, 0, "A"));
    board.part("J3", 25, 4, true, new Pad("1", 0, 0, "A"));
    board.two("R1", 15, 5, false, "A", "C");
    board.two("R2", 20, 15, false, "C", "D");
    board.part("J2", 25, 10, true, new Pad("1", 0, 0, "D"));
    RoutingJob job = board.dsnJob(null);
    job.routerSettings.rf.layoutSpacing = 1.0;
    job.routerSettings.rf.layoutEffort = PlacementEffort.THOROUGH;
    RfLayoutPlacement.run(job);
    RfPlacementStats stats = job.placementStats;
    assertTrue(stats.missing > 0);
    assertTrue(stats.routingRounds >= 1);
    assertTrue(stats.routingRounds <= PlacementEffort.THOROUGH.routingRounds());
    assertEquals(PlacementEffort.THOROUGH.steps(2), stats.steps);
    assertTrue(job.board.getTraces().isEmpty());
  }

  @Test
  void learnedCrowdingRaisesTheCost() {
    RoutingJob job = board().dsnJob(null);
    job.routerSettings.rf.layoutSpacing = 1.0;
    RfPlacementModel model = RfPlacementModel.build(job);
    model.room.finish();
    Part part = model.partOf(job.board.components.get("R1"));
    part.active = true;
    part.placed = true;
    model.setCentre(part, 20, -15, 0);
    double before = model.totalCost();
    model.room.learn(20, -15, 30, -15);
    assertEquals(before, model.totalCost(), 1.0e-9);
    model.room.steer(true);
    assertTrue(model.room.learnedAt(20, -15) > 0);
    assertTrue(model.totalCost() > before);
  }
}
