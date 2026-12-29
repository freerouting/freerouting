package app.freerouting.board.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.ShapeEntrySide;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DrillItemMoverWithoutInnerCopperTest {

  @Test
  void shoveViasDoesNotThrowWhenTheViaHasNoCopperOnTheLayer() {
    RoutingBoard board = boardWithInnerHoleVia();
    Via via = board.getVias().iterator().next();
    IntBox obstacle = new IntBox(4000, 4500, 6000, 5500);
    assertTrue(overlaps(board, obstacle, via));

    boolean shoved =
        DrillItemMover.shoveVias(
            obstacle,
            ShapeEntrySide.NOT_CALCULATED,
            1,
            new int[] {2},
            1,
            null,
            5,
            5,
            false,
            board,
            obstacle);
    assertTrue(shoved);
    assertTrue(via.isOnTheBoard());
  }

  @Test
  void shoveViasFailsWhenTheViaHasNeitherCopperNorKnownHole() {
    RoutingBoard board = boardWithInnerHoleVia();
    Via via = board.getVias().iterator().next();
    IntBox obstacle = new IntBox(4000, 4500, 6000, 5500);
    assertTrue(overlaps(board, obstacle, via));

    via.getPadstack().setExplicitDrillRadius(0.0);
    assertNull(via.getShapeOnLayer(1));
    assertNull(via.getCopperOrHoleOnLayer(1));
    assertNotNull(via.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), 1));

    Point center = via.getCenter();
    boolean shoved =
        DrillItemMover.shoveVias(
            obstacle,
            ShapeEntrySide.NOT_CALCULATED,
            1,
            new int[] {2},
            1,
            null,
            5,
            5,
            false,
            board,
            obstacle);
    assertFalse(shoved);
    assertEquals(center, via.getCenter());
    assertTrue(via.isOnTheBoard());
  }

  private static RoutingBoard boardWithInnerHoleVia() {
    RoutingBoard board = load(dsn());
    board.rules.setHoleClearance(2500);
    board.searchTreeManager.reinsertTreeItems();
    Via via =
        board.insertVia(
            board.library.padstacks.get("Via[0-2]_600:300_um"),
            new IntPoint(5000, 5000),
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

  private static String dsn() {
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
              (path pcb 0  0 0  20000 0  20000 20000  0 20000  0 0)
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
        """;
  }
}
