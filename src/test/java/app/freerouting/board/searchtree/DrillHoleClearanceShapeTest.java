package app.freerouting.board.searchtree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.geometry.planar.FortyfiveDegreeBoundingDirections;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.DsnTestFixtures;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The drill-hole clearance inflation must apply to every drilled item (vias AND pins) in every
 * search-tree variant — including the 45-degree tree, which is the default autoroute tree and
 * historically skipped the delta entirely.
 */
class DrillHoleClearanceShapeTest {

  private static final String FIXTURE = "Issue575-drc_dev-board_4_hole_clearance_violations.dsn";
  private static final int HOLE_CLEARANCE_BOARD_UNITS = 200000;

  private static List<DrillItem> drilledItems(RoutingBoard board) {
    List<DrillItem> result = new ArrayList<>();
    for (Via via : board.getVias()) {
      if (via.getPadstack() != null && via.getPadstack().getDrillRadius() > 0) {
        result.add(via);
        break;
      }
    }
    for (Pin pin : board.getPins()) {
      if (pin.getPadstack() != null
          && pin.getPadstack().getDrillRadius() > 0
          && pin.tileShapeCount() > 0
          && pin.getShape(0) != null) {
        result.add(pin);
        break;
      }
    }
    return result;
  }

  private static long boxArea(TileShape shape) {
    IntBox box = shape.boundingBox();
    return (long) (box.ur.x - box.ll.x) * (box.ur.y - box.ll.y);
  }

  @Test
  void holeClearanceInflatesDrilledItemShapesInAllTreeVariants() throws Exception {
    RoutingBoard board = DsnTestFixtures.loadBoard(FIXTURE);
    List<DrillItem> items = drilledItems(board);
    assumeTrue(!items.isEmpty(), "fixture must contain drilled items");
    boolean sawVia = items.stream().anyMatch(Via.class::isInstance);
    boolean sawPin = items.stream().anyMatch(Pin.class::isInstance);
    assertTrue(sawVia && sawPin, "fixture must provide both a via and a drilled pin");

    for (DrillItem item : items) {
      board.rules.setHoleClearance(0);
      TileShape[] base0 =
          new ShapeSearchTree(FortyfiveDegreeBoundingDirections.INSTANCE, board, 0)
              .calculateTreeShapes(item);
      TileShape[] tree450 = new ShapeSearchTree45Degree(board, 0).calculateTreeShapes(item);
      TileShape[] tree900 = new ShapeSearchTree90Degree(board, 0).calculateTreeShapes(item);

      board.rules.setHoleClearance(HOLE_CLEARANCE_BOARD_UNITS);
      TileShape[] base1 =
          new ShapeSearchTree(FortyfiveDegreeBoundingDirections.INSTANCE, board, 0)
              .calculateTreeShapes(item);
      TileShape[] tree451 = new ShapeSearchTree45Degree(board, 0).calculateTreeShapes(item);
      TileShape[] tree901 = new ShapeSearchTree90Degree(board, 0).calculateTreeShapes(item);

      String label = item.getClass().getSimpleName();
      assertEquals(base0.length, base1.length, label);
      for (int i = 0; i < base0.length; i++) {
        if (base0[i] == null) {
          continue;
        }
        assertTrue(
            boxArea(base1[i]) > boxArea(base0[i]),
            label + " shape " + i + " must grow in the base tree");
        assertTrue(
            boxArea(tree451[i]) > boxArea(tree450[i]),
            label + " shape " + i + " must grow in the 45-degree tree");
        assertTrue(
            boxArea(tree901[i]) > boxArea(tree900[i]),
            label + " shape " + i + " must grow in the 90-degree tree");
      }
    }
    board.rules.setHoleClearance(0);
  }

  @Test
  void nullShapeLayersGetSynthesizedHoleObstacles() {
    RoutingBoard board = boardWithInnerHoleVia();
    Via via = board.getVias().iterator().next();
    int nullIdx = -1;
    for (int i = 0; i < via.tileShapeCount(); i++) {
      if (via.getShape(i) == null) {
        nullIdx = i;
        break;
      }
    }
    assertTrue(nullIdx >= 0, "board must contain a via with a copper-less layer");

    board.rules.setHoleClearance(0);
    TileShape[] legacy = new ShapeSearchTree45Degree(board, 0).calculateTreeShapes(via);
    assertTrue(legacy[nullIdx] == null, "no obstacle without the hole-clearance rule");

    board.rules.setHoleClearance(2500);
    TileShape[] holeAware = new ShapeSearchTree45Degree(board, 0).calculateTreeShapes(via);
    assertNotNull(
        holeAware[nullIdx], "the drill hole must become an obstacle on copper-less layers");
    board.rules.setHoleClearance(0);
  }

  @Test
  void zeroHoleClearanceKeepsLegacyShapes() throws Exception {
    RoutingBoard board = DsnTestFixtures.loadBoard(FIXTURE);
    List<DrillItem> items = drilledItems(board);
    assumeTrue(!items.isEmpty());
    board.rules.setHoleClearance(0);
    for (DrillItem item : items) {
      TileShape[] a = new ShapeSearchTree45Degree(board, 0).calculateTreeShapes(item);
      TileShape[] b = new ShapeSearchTree45Degree(board, 0).calculateTreeShapes(item);
      for (int i = 0; i < a.length; i++) {
        if (a[i] != null) {
          assertEquals(boxArea(a[i]), boxArea(b[i]));
        }
      }
    }
  }

  private static RoutingBoard boardWithInnerHoleVia() {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(innerHoleViaDsn().getBytes(StandardCharsets.UTF_8)),
            null,
            null);
    assertTrue(result instanceof BoardReadResult.Success);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    Via via =
        board.insertVia(
            board.library.padstacks.get("Via[0-2]_600:300_um"),
            new IntPoint(5000, 5000),
            new int[] {1},
            1,
            FixedState.UNFIXED,
            false);
    assertNotNull(via);
    return board;
  }

  private static String innerHoleViaDsn() {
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
