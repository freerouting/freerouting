package app.freerouting.datastructures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.datastructures.ShapeTree.InnerNode;
import app.freerouting.datastructures.ShapeTree.Leaf;
import app.freerouting.datastructures.ShapeTree.Storable;
import app.freerouting.datastructures.ShapeTree.TreeNode;
import app.freerouting.geometry.planar.FortyfiveDegreeBoundingDirections;
import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.geometry.planar.OrthogonalBoundingDirections;
import app.freerouting.geometry.planar.RegularTileShape;
import app.freerouting.geometry.planar.ShapeBoundingDirections;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Tests that the bounds kept inline in the nodes of a {@link MinAreaTree} give the same answers as
 * the bounding shapes they are copied from.
 */
class MinAreaTreeInlineBoundsTest {

  private final Random random = new Random(42);

  /** The 45 degree tree has octagon bounds, the 90 degree tree has boxes and no inline copy. */
  static Stream<ShapeBoundingDirections> directions() {
    return Stream.of(
        FortyfiveDegreeBoundingDirections.INSTANCE, OrthogonalBoundingDirections.INSTANCE);
  }

  @ParameterizedTest
  @MethodSource("directions")
  void inlineBoundsMatchTheBoundingShapesThroughInsertsAndRemovals(
      ShapeBoundingDirections directions) {
    var tree = new MinAreaTree(directions);
    var leaves = new ArrayList<Leaf>();
    var hits = 0;
    var tests = 0;
    for (var id = 0; id < 1_500; id++) {
      if (leaves.isEmpty() || random.nextInt(3) > 0) {
        leaves.add(tree.insert(new Tile(id, randomOctagon()), 0));
      } else {
        tree.removeLeaf(leaves.remove(random.nextInt(leaves.size())));
      }
      if (id % 50 == 0 && tree.root != null) {
        var octagon = randomOctagon();
        var box = octagon.boundingBox();
        for (var node : nodesBelow(tree.root)) {
          var bounds = node.getBoundingShape();
          var expected = bounds.intersects(octagon);
          assertEquals(expected, node.boundsIntersect(octagon));
          assertEquals(expected, node.boundsIntersect((RegularTileShape) octagon));
          assertEquals(bounds.intersects(box), node.boundsIntersect(box));
          hits += expected ? 1 : 0;
          tests++;
        }
      }
    }
    assertTrue(0 < hits && hits < tests, hits + " of " + tests + " nodes hit");
  }

  /** Returns an octagon with cut corners, so that each of its eight sides can decide a test. */
  private IntOctagon randomOctagon() {
    var x = random.nextInt(10_000);
    var y = random.nextInt(10_000);
    var width = 800 + random.nextInt(2_000);
    var height = 800 + random.nextInt(2_000);
    return new IntOctagon(
            x,
            y,
            x + width,
            y + height,
            x - y - height + random.nextInt(600),
            x + width - y - random.nextInt(600),
            x + y + random.nextInt(600),
            x + width + y + height - random.nextInt(600))
        .normalize();
  }

  private static List<TreeNode> nodesBelow(TreeNode node) {
    var result = new ArrayList<TreeNode>();
    result.add(node);
    if (node instanceof InnerNode inner) {
      result.addAll(nodesBelow(inner.firstChild));
      result.addAll(nodesBelow(inner.secondChild));
    }
    return result;
  }

  private record Tile(int id, IntOctagon shape) implements Storable {

    @Override
    public int compareTo(Object other) {
      return Integer.compare(id, ((Tile) other).id);
    }

    @Override
    public int treeShapeCount(ShapeTree tree) {
      return 1;
    }

    @Override
    public TileShape getTreeShape(ShapeTree tree, int index) {
      return shape;
    }

    @Override
    public void setSearchTreeEntries(Leaf[] entries, ShapeTree tree) {}
  }
}
