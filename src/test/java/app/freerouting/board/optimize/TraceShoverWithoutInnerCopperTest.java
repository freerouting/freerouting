package app.freerouting.board.optimize;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.ShapeEntrySide;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.Direction;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TraceShoverWithoutInnerCopperTest {

  private static final int HOLE_CLEARANCE = 2500;
  private static final int TRACE_HALF_WIDTH = 125;

  @Test
  void checkDoesNotThrowWhenTheViaHasNoCopperOnTheLayer() {
    RoutingBoard board = boardWithInnerHoleVia();
    Via via = board.getVias().iterator().next();
    IntBox trace = new IntBox(4000, 4500, 6000, 5500);
    assertTrue(overlaps(board, trace, via));

    new TraceShover(board)
        .check(
            trace,
            ShapeEntrySide.NOT_CALCULATED,
            Direction.RIGHT,
            1,
            new int[] {2},
            1,
            5,
            5,
            0,
            null);
    assertTrue(via.isOnTheBoard());
  }

  @Test
  void checkFailsWhenTheViaHasNeitherCopperNorKnownHole() {
    RoutingBoard board = boardWithInnerHoleVia();
    Via via = board.getVias().iterator().next();
    IntBox trace = new IntBox(4000, 4500, 6000, 5500);
    assertTrue(overlaps(board, trace, via));

    via.getPadstack().setExplicitDrillRadius(0.0);
    assertNull(via.getShapeOnLayer(1));
    assertNull(via.getCopperOrHoleOnLayer(1));
    assertNotNull(via.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), 1));

    Point center = via.getCenter();
    boolean shoved =
        new TraceShover(board)
            .check(
                trace,
                ShapeEntrySide.NOT_CALCULATED,
                Direction.RIGHT,
                1,
                new int[] {2},
                1,
                5,
                5,
                0,
                null);
    assertFalse(shoved);
    assertEquals(center, via.getCenter());
    assertTrue(via.isOnTheBoard());
  }

  @Test
  void completedShoveKeepsHoleClearanceOnTheInnerLayer() {
    RoutingBoard board = boardWithInnerHoleVia(dsn(40000), new IntPoint(20000, 20000));
    Via via = board.getVias().iterator().next();
    Point start = via.getCenter();
    int violationsBefore = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    IntBox traceShape =
        new IntBox(12000, 20000 - TRACE_HALF_WIDTH, 28000, 20000 + TRACE_HALF_WIDTH);
    TraceShover shover = new TraceShover(board);
    assertTrue(
        shover.check(
            traceShape,
            ShapeEntrySide.NOT_CALCULATED,
            Direction.RIGHT,
            1,
            new int[] {2},
            1,
            5,
            5,
            0,
            null));
    assertTrue(
        shover.insert(
            traceShape, ShapeEntrySide.NOT_CALCULATED, 1, new int[] {2}, 1, null, 5, 5, 0));
    assertNotEquals(start, via.getCenter());
    assertTrue(via.isOnTheBoard());

    PolylineTrace trace =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(12000, 20000), new IntPoint(28000, 20000)}),
            1,
            TRACE_HALF_WIDTH,
            new int[] {2},
            1,
            FixedState.UNFIXED);
    assertNotNull(trace);
    TileShape copper = trace.getTileShape(0);
    assertNotNull(copper);
    double holeRadius = via.getPadstack().getDrillRadius();
    double gap = copper.distance(via.getCenter().toFloat()) - holeRadius;
    assertTrue(
        gap + 1.0e-6 >= HOLE_CLEARANCE,
        "trace copper must stay at least the hole clearance from the drill hole, gap=" + gap);

    int violationsAfter = new DesignRulesChecker(board, null).getAllClearanceViolations().size();
    assertEquals(violationsBefore, violationsAfter);
  }

  private static RoutingBoard boardWithInnerHoleVia() {
    return boardWithInnerHoleVia(dsn(20000), new IntPoint(5000, 5000));
  }

  private static RoutingBoard boardWithInnerHoleVia(String dsn, IntPoint center) {
    RoutingBoard board = load(dsn);
    board.rules.setHoleClearance(HOLE_CLEARANCE);
    board.searchTreeManager.reinsertTreeItems();
    Via via =
        board.insertVia(
            board.library.padstacks.get("Via[0-2]_600:300_um"),
            center,
            new int[] {1},
            1,
            FixedState.UNFIXED,
            false);
    assertNotNull(via);
    assertNull(via.getShapeOnLayer(1));
    assertNotNull(via.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), 1));
    return board;
  }

  private static boolean overlaps(RoutingBoard board, IntBox obstacle, Via via) {
    Set<Item> obstacles =
        board
            .searchTreeManager
            .getDefaultTree()
            .overlappingItemsWithClearance(obstacle, 1, new int[0], 1);
    return obstacles.contains(via);
  }

  private static RoutingBoard load(String dsn) {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertTrue(result instanceof BoardReadResult.Success);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static String dsn(int size) {
    return """
        (pcb via.dsn
          (parser
            (string_quote ")
            (space_in_quoted_tokens on)
          )
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal))
            (layer In1.Cu (type signal))
            (layer B.Cu (type signal))
            (boundary
              (path pcb 0  0 0  %d 0  %d %d  0 %d  0 0)
            )
            (via "Via[0-2]_600:300_um")
            (rule
              (width 250)
              (clearance 200)
            )
          )
          (placement)
          (library
            (padstack "Via[0-2]_600:300_um"
              (shape (circle F.Cu 600))
              (shape (circle B.Cu 600))
              (attach off)
            )
          )
          (network
            (net A (pins))
            (net B (pins))
            (class default A B)
          )
        )
        """
        .formatted(size, size, size, size);
  }
}
