package app.freerouting.board.searchtree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.io.specctra.DsnTestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The trace tightener and the plane fracture analysis ask the default tree for the objects of a
 * region with a filter, instead of asking for all of them and skipping the others in their loop.
 * They must get the objects they kept before, in the same order.
 */
class ShapeSearchTreeFilteredObjectsTest {

  @ParameterizedTest
  @ValueSource(strings = {"Plane-fill-like-kicad-2layer.dsn", "Issue756-tomu-fpga.dsn"})
  void filteredQueriesReturnWhatTheLoopsKept(String fixture) throws Exception {
    RoutingBoard board = DsnTestFixtures.loadBoard(fixture);
    ShapeSearchTree tree = board.searchTreeManager.getDefaultTree();
    Predicate<SearchTreeObject> tightened =
        object -> object instanceof PolylineTrace || object instanceof Via;
    List<ConductionArea> planes = new ArrayList<>();
    List<ConvexShape> regions = new ArrayList<>();
    for (Item item : board.getItems()) {
      if (item instanceof ConductionArea plane) {
        planes.add(plane);
      }
      IntBox box = item.boundingBox();
      regions.add(box.offset(1000));
      regions.add(box.toIntOctagon().enlarge(5000));
    }
    regions.add(board.getBoundingBox());
    assertTrue(!planes.isEmpty(), "the fixture has planes");

    int nonEmpty = 0;
    for (ConvexShape region : regions) {
      for (int layer = -1; layer < board.getLayerCount(); layer++) {
        nonEmpty += compare(tree, region, layer, tightened);
      }
    }
    for (ConductionArea plane : planes) {
      // the objects that evaluateFracture rasterizes as foreign copper
      Predicate<SearchTreeObject> foreign =
          ob ->
              ob instanceof Item item
                  && item != plane
                  && item.sharesLayer(plane)
                  && !item.sharesNet(plane)
                  && !(item instanceof ConductionArea other && !other.getIsObstacle());
      IntBox box = plane.boundingBox().offset(500);
      nonEmpty += compare(tree, box, plane.getLayer(), foreign);
    }
    assertTrue(nonEmpty > 10, "many queries find objects");
  }

  /** Returns 1 when the query finds objects, 0 otherwise. */
  private static int compare(
      ShapeSearchTree tree, ConvexShape region, int layer, Predicate<SearchTreeObject> accept) {
    List<SearchTreeObject> expected = new ArrayList<>();
    for (SearchTreeObject object : tree.overlappingObjects(region, layer)) {
      if (accept.test(object)) {
        expected.add(object);
      }
    }
    Set<SearchTreeObject> filtered = tree.overlappingObjects(region, layer, accept);
    assertEquals(expected, new ArrayList<>(filtered), region + " on layer " + layer);
    return expected.isEmpty() ? 0 : 1;
  }
}
