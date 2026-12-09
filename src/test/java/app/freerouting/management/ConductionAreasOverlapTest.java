package app.freerouting.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolygonShape;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link HeadlessBoardManager#conductionAreasOverlap} skips the convex pieces whose boxes are
 * disjoint. Its answers must stay those of the test of every pair of pieces.
 */
class ConductionAreasOverlapTest {

  private static RoutingBoard createBoard() {
    LayerStructure layerStructure =
        new LayerStructure(new Layer[] {new Layer("Top", true), new Layer("GND", false)});
    BoardRules boardRules =
        new BoardRules(layerStructure, ClearanceMatrix.getDefaultInstance(layerStructure, 10));
    boardRules.createDefaultNetClass();
    return new RoutingBoard(
        new IntBox(0, 0, 10000, 10000),
        layerStructure,
        new PolylineShape[] {TileShape.getInstance(0, 0, 10000, 10000)},
        0,
        boardRules,
        new Communication());
  }

  /** The test of every pair of convex pieces, without the box pre-tests. */
  private static boolean piecesOverlap(ConductionArea ca1, ConductionArea ca2) {
    TileShape[] pieces1 = ca1.getArea().splitToConvex();
    TileShape[] pieces2 = ca2.getArea().splitToConvex();
    if (pieces1 == null || pieces2 == null) {
      return false;
    }
    for (TileShape p1 : pieces1) {
      for (TileShape p2 : pieces2) {
        if (p1.intersects(p2)) {
          TileShape intersection = p1.intersection(p2);
          if (intersection != null && !intersection.isEmpty() && intersection.dimension() == 2) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /** An L-shaped pour whose notch, the square [500, 1000] x [500, 1000], is empty. */
  private static Area lShape() {
    return new PolygonShape(
        new Point[] {
          new IntPoint(0, 0),
          new IntPoint(1000, 0),
          new IntPoint(1000, 500),
          new IntPoint(500, 500),
          new IntPoint(500, 1000),
          new IntPoint(0, 1000)
        });
  }

  @Test
  void answersMatchThePairwiseTestOfThePieces() {
    RoutingBoard board = createBoard();
    List<Area> shapes = new ArrayList<>();
    shapes.add(lShape());
    shapes.add(TileShape.getInstance(600, 600, 900, 900)); // in the notch of the L
    shapes.add(TileShape.getInstance(400, 400, 900, 900)); // across the inner corner of the L
    shapes.add(TileShape.getInstance(1000, 0, 1500, 500)); // shares an edge with the L
    shapes.add(TileShape.getInstance(1000, 500, 1500, 1000)); // shares a corner with the L
    shapes.add(TileShape.getInstance(3000, 3000, 4000, 4000)); // far from the others
    shapes.add(TileShape.getInstance(3500, 3500, 3501, 3501)); // a tiny pour inside the last one
    List<ConductionArea> pours = new ArrayList<>();
    for (Area shape : shapes) {
      pours.add(board.insertConductionArea(shape, 1, new int[0], 0, false, FixedState.UNFIXED));
    }

    HeadlessBoardManager manager = new HeadlessBoardManager(null);
    manager.board = board;
    int overlapping = 0;
    for (ConductionArea first : pours) {
      for (ConductionArea second : pours) {
        if (first == second) {
          continue;
        }
        boolean expected = piecesOverlap(first, second);
        assertEquals(
            expected,
            manager.conductionAreasOverlap(first, second),
            "pours " + first.getId() + " and " + second.getId());
        overlapping += expected ? 1 : 0;
      }
    }
    assertTrue(overlapping > 0, "some pours overlap");
  }
}
