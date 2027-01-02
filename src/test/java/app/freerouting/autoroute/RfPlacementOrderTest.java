package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import app.freerouting.autoroute.PlacementTestBoard.Pad;
import app.freerouting.core.RoutingJob;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RfPlacementOrderTest {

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

  private static Map<String, String> place(RoutingJob job) {
    RfLayoutPlacement.run(job);
    return PlacementTestBoard.poses(job);
  }

  @Test
  void mixedInputOrderAndInputFormatGiveTheSameLayout() {
    PlacementTestBoard board = board();
    Map<String, String> start = PlacementTestBoard.poses(board.jsonJob(null));
    Map<String, String> expected = place(board.jsonJob(null));
    assertNotEquals(start, expected);
    assertEquals(expected, place(board.jsonJob(new Random(7))));
    assertEquals(expected, place(board.jsonJob(new Random(11))));
    assertEquals(expected, place(board.dsnJob(null)));
    assertEquals(expected, place(board.dsnJob(new Random(5))));
  }
}
