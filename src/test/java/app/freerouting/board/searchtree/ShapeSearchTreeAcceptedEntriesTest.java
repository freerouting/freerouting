package app.freerouting.board.searchtree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.io.specctra.DsnTestFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * {@link ShapeSearchTree#overlappingTreeEntries(app.freerouting.geometry.planar.ConvexShape, int,
 * Predicate, java.util.Collection)} filters before the exact intersection test. Its entries must be
 * those of the unfiltered query that the filter accepts, in the same order.
 */
class ShapeSearchTreeAcceptedEntriesTest {

  @Test
  void acceptedEntriesAreTheFilteredUnfilteredEntriesInOrder() throws Exception {
    RoutingBoard board = DsnTestFixtures.loadBoard("Plane-fill-like-kicad-2layer.dsn");
    ShapeSearchTree tree = board.searchTreeManager.getDefaultTree();
    IntBox bounds = board.getBoundingBox();
    List<Predicate<SearchTreeObject>> filters =
        List.of(
            object -> object instanceof DrillItem,
            object -> object instanceof ConductionArea,
            object -> !(object instanceof ConductionArea),
            object -> true);
    int nonEmptyQueries = 0;
    for (int step = 0; step < 8; step++) {
      int width = bounds.width() / 4;
      int height = bounds.height() / 2;
      int x = bounds.ll.x + step * bounds.width() / 8;
      IntBox box = new IntBox(x, bounds.ll.y, x + width, bounds.ll.y + height);
      for (int layer = -1; layer < board.getLayerCount(); layer++) {
        List<TreeEntry> all = new ArrayList<>();
        tree.overlappingTreeEntries(box, layer, all);
        for (Predicate<SearchTreeObject> filter : filters) {
          List<String> expected = new ArrayList<>();
          for (TreeEntry entry : all) {
            if (filter.test((SearchTreeObject) entry.object)) {
              expected.add(describe(entry));
            }
          }
          List<TreeEntry> accepted = new ArrayList<>();
          tree.overlappingTreeEntries(box, layer, filter, accepted);
          List<String> actual = new ArrayList<>();
          for (TreeEntry entry : accepted) {
            actual.add(describe(entry));
          }
          assertEquals(expected, actual, "box " + box + " layer " + layer);
          if (!expected.isEmpty()) {
            nonEmptyQueries++;
          }
        }
      }
    }
    assertTrue(nonEmptyQueries > 0, "the queries meet items of the board");
  }

  private static String describe(TreeEntry entry) {
    return System.identityHashCode(entry.object) + "#" + entry.shapeIndexInObject;
  }
}
