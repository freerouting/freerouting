package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The hole-to-hole check reads only drilled items: vias and pins with a hole. Traces and pads
 * without a hole around the probed location never make it fail, and every drilled item closer than
 * the minimum is reported once.
 */
class HoleSpacingTest {

  // Micrometres: vias 600 across with a 300 drill, through-hole pins with an 800 drill,
  // hole-to-hole 250. Two drills of radius 150 keep the minimum at 550 centre to centre.
  private static final double DRILL_RADIUS = 150;
  private static final double TH_DRILL_RADIUS = 400;
  private static final double HOLE_TO_HOLE = 250;
  private static final double PROBE_X = 20000;
  private static final double PROBE_Y = 15000;
  private static final double TH_X = 10000;
  private static final double TH_Y = 20000;
  private static final double SMD_X = 30000;
  private static final double SMD_Y = 20000;
  private static final double TRACE_HALF_WIDTH = 100;

  private static RoutingBoard createBoard() {
    String dsn =
        """
        (pcb hole-spacing
          (resolution um 10)
          (structure
            (layer top (type signal)) (layer bottom (type signal))
            (boundary (rect pcb 0 0 40000 30000))
            (via V) (rule (width 200) (clearance 200)))
          (placement
            (component S (place S1 30000 20000 front 0))
            (component T (place T1 10000 20000 front 0)))
          (library
            (image S (pin SMD 1 0 0))
            (image T (pin TH 1 0 0))
            (padstack SMD (shape (rect top -500 -300 500 300)) (attach off))
            (padstack TH (shape (circle top 1200)) (shape (circle bottom 1200)) (attach off))
            (padstack V (shape (circle top 600)) (shape (circle bottom 600)) (attach off)))
          (network (net N (pins S1-1 T1-1)) (net M)))
        """;
    ByteArrayInputStream stream = new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8));
    BoardReadResult result = DsnReader.readBoard(stream, null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    getPadstack(board, "V").setExplicitDrillRadius(units(board, DRILL_RADIUS));
    getPadstack(board, "TH").setExplicitDrillRadius(units(board, TH_DRILL_RADIUS));
    board.rules.setMinHoleToHole((int) units(board, HOLE_TO_HOLE));
    return board;
  }

  private static Padstack getPadstack(RoutingBoard board, String name) {
    Padstack padstack = board.library.padstacks.get(name);
    assertNotNull(padstack);
    return padstack;
  }

  private static double units(RoutingBoard board, double um) {
    return board.communication.coordinateTransform.dsnToBoard(um);
  }

  private static IntPoint at(RoutingBoard board, double x, double y) {
    return new IntPoint((int) units(board, x), (int) units(board, y));
  }

  private static int getNet(RoutingBoard board, String name) {
    return board.rules.nets.get(name, 1).netNumber;
  }

  private static Via insertVia(RoutingBoard board, double x, double y) {
    return board.insertVia(
        getPadstack(board, "V"),
        at(board, x, y),
        new int[] {getNet(board, "M")},
        1,
        FixedState.UNFIXED,
        false);
  }

  /** A straight trace of net M from (x1, y1) to (x2, y2) on the given layer. */
  private static PolylineTrace insertTrace(
      RoutingBoard board, int layer, double x1, double y1, double x2, double y2) {
    PolylineTrace trace =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {at(board, x1, y1), at(board, x2, y2)}),
            layer,
            (int) units(board, TRACE_HALF_WIDTH),
            new int[] {getNet(board, "M")},
            1,
            FixedState.UNFIXED);
    assertNotNull(trace);
    return trace;
  }

  /** Traces on both layers through and around the probed location. */
  private static void surroundWithTraces(RoutingBoard board) {
    for (int layer = 0; layer < 2; layer++) {
      insertTrace(board, layer, PROBE_X - 3000, PROBE_Y, PROBE_X + 3000, PROBE_Y);
      insertTrace(board, layer, PROBE_X, PROBE_Y - 3000, PROBE_X, PROBE_Y + 3000);
      insertTrace(board, layer, PROBE_X - 3000, PROBE_Y + 400, PROBE_X + 3000, PROBE_Y + 400);
      insertTrace(board, layer, PROBE_X - 3000, PROBE_Y - 400, PROBE_X + 3000, PROBE_Y - 400);
    }
  }

  private static boolean clearAt(RoutingBoard board, double x, double y) {
    return HoleSpacing.clear(board, getPadstack(board, "V"), at(board, x, y));
  }

  private static List<HoleSpacing.TooCloseItem> tooCloseTo(RoutingBoard board, Via via) {
    return HoleSpacing.tooClose(
        board,
        via.getCenter().toFloat(),
        getPadstack(board, "V").getDrillRadius(),
        via.firstLayer(),
        via.lastLayer(),
        board.rules.getMinHoleToHole(),
        via);
  }

  @Test
  void viaCloserThanTheMinimumIsReported() {
    RoutingBoard board = createBoard();
    insertVia(board, PROBE_X, PROBE_Y);

    // Gap 500 - 150 - 150 = 200 < 250.
    assertFalse(clearAt(board, PROBE_X + 500, PROBE_Y));
    // Gap 600 - 150 - 150 = 300 >= 250.
    assertTrue(clearAt(board, PROBE_X + 600, PROBE_Y));
  }

  @Test
  void tracesAroundTheHoleAreNotDrills() {
    RoutingBoard board = createBoard();
    surroundWithTraces(board);
    // A via just beyond the minimum, among the traces.
    insertVia(board, PROBE_X + 600, PROBE_Y);

    assertTrue(clearAt(board, PROBE_X, PROBE_Y));
  }

  @Test
  void viaAmongTracesIsStillReported() {
    RoutingBoard board = createBoard();
    surroundWithTraces(board);
    insertVia(board, PROBE_X + 500, PROBE_Y);

    assertFalse(clearAt(board, PROBE_X, PROBE_Y));
  }

  @Test
  void throughHolePinCountsAndSmdPadDoesNot() {
    RoutingBoard board = createBoard();

    // Through-hole pin: gap 600 - 150 - 400 = 50 < 250.
    assertFalse(clearAt(board, TH_X + 600, TH_Y));
    // Gap 850 - 150 - 400 = 300 >= 250.
    assertTrue(clearAt(board, TH_X + 850, TH_Y));
    // An SMD pad has no hole, so a via on top of it keeps the hole-to-hole minimum.
    assertTrue(clearAt(board, SMD_X, SMD_Y));
  }

  @Test
  void tooCloseListsEachDrillOnceWithoutSelfOrTraces() {
    RoutingBoard board = createBoard();
    surroundWithTraces(board);
    Via self = insertVia(board, PROBE_X, PROBE_Y);
    Via near = insertVia(board, PROBE_X + 500, PROBE_Y);
    Via nearer = insertVia(board, PROBE_X, PROBE_Y - 450);
    insertVia(board, PROBE_X - 600, PROBE_Y);

    List<HoleSpacing.TooCloseItem> found = tooCloseTo(board, self);

    assertEquals(2, found.size());
    Set<DrillItem> items = found.stream().map(t -> t.item).collect(Collectors.toSet());
    assertEquals(Set.of(near, nearer), items);
    FloatPoint center = self.getCenter().toFloat();
    double radius = getPadstack(board, "V").getDrillRadius();
    for (HoleSpacing.TooCloseItem tooClose : found) {
      double expected =
          HoleSpacing.gap(center, radius, tooClose.item.getCenter().toFloat(), radius);
      assertEquals(expected, tooClose.gap, 1e-9);
    }
  }

  @Test
  void movedViaIgnoresItselfAndTheIgnoredItems() {
    RoutingBoard board = createBoard();
    Via self = insertVia(board, PROBE_X, PROBE_Y);
    Via other = insertVia(board, PROBE_X + 500, PROBE_Y);
    Padstack padstack = getPadstack(board, "V");
    IntPoint location = at(board, PROBE_X, PROBE_Y);

    assertFalse(HoleSpacing.clear(board, padstack, location, self));
    assertTrue(HoleSpacing.clear(board, padstack, location, self, List.of(other)));
    List<HoleSpacing.TooCloseItem> found = tooCloseTo(board, self);
    assertEquals(1, found.size());
    assertSame(other, found.get(0).item);
  }

  @Test
  void noMinimumMeansClear() {
    RoutingBoard board = createBoard();
    insertVia(board, PROBE_X, PROBE_Y);
    board.rules.setMinHoleToHole(0);

    assertTrue(clearAt(board, PROBE_X + 100, PROBE_Y));
  }
}
