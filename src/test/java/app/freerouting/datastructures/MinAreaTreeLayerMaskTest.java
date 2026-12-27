package app.freerouting.datastructures;

import static app.freerouting.datastructures.ShapeTree.ALL_LAYERS;
import static app.freerouting.datastructures.ShapeTree.layerBit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.datastructures.ShapeTree.InnerNode;
import app.freerouting.datastructures.ShapeTree.Leaf;
import app.freerouting.datastructures.ShapeTree.Storable;
import app.freerouting.datastructures.ShapeTree.TreeNode;
import app.freerouting.geometry.planar.FortyfiveDegreeBoundingDirections;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.RegularTileShape;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests the layer bits of the nodes of a {@link MinAreaTree} and the walks that use them. */
class MinAreaTreeLayerMaskTest {

  private static final int LAYER_COUNT = 4;

  private final Random random = new Random(42);
  private final LayeredTree tree = new LayeredTree();

  /** Inserts boxes on random layers and removes a third of them again, interleaved. */
  @BeforeEach
  void fillTree() {
    var leaves = new ArrayList<Leaf>();
    for (var id = 0; id < 3_000; id++) {
      if (leaves.isEmpty() || random.nextInt(3) > 0) {
        leaves.add(tree.insert(new Box(id, random.nextInt(LAYER_COUNT), randomShape()), 0));
      } else {
        tree.removeLeaf(leaves.remove(random.nextInt(leaves.size())));
      }
    }
  }

  @Test
  void layerBitMapsHighAndNegativeLayers() {
    assertEquals(1L, layerBit(0));
    assertEquals(1L << 5, layerBit(5));
    assertEquals(Long.MIN_VALUE, layerBit(63));
    assertEquals(Long.MIN_VALUE, layerBit(200));
    assertEquals(ALL_LAYERS, layerBit(-1));
  }

  @Test
  void layersStayExactThroughInsertsAndRemovals() {
    assertLayersExact(tree.root);
  }

  @Test
  void layerWalksFindTheBoxesOfTheFullWalkVisitingFewerNodes() {
    var fullWalkVisits = 0;
    var layerWalkVisits = 0;
    for (var query = 0; query < 400; query++) {
      // Every other query is a batched one with two shapes.
      var shapes =
          Stream.generate(this::randomShape).limit(1 + query % 2).toArray(RegularTileShape[]::new);
      tree.visitedNodes = 0;
      var all = tree.collect(ALL_LAYERS, shapes);
      // One full walk for each layer walk.
      fullWalkVisits += LAYER_COUNT * tree.visitedNodes;
      tree.visitedNodes = 0;
      for (var layer = 0; layer < LAYER_COUNT; layer++) {
        assertEquals(onLayer(all, layer), tree.collect(layerBit(layer), shapes));
      }
      layerWalkVisits += tree.visitedNodes;
    }
    assertTrue(layerWalkVisits < fullWalkVisits, layerWalkVisits + " < " + fullWalkVisits);
  }

  private IntBox randomShape() {
    var x = random.nextInt(10_000);
    var y = random.nextInt(10_000);
    return new IntBox(x, y, x + 1 + random.nextInt(800), y + 1 + random.nextInt(800));
  }

  /** Asserts that the bits of node and of all nodes below it are exact, and returns them. */
  private static long assertLayersExact(TreeNode node) {
    var expected =
        node instanceof InnerNode inner
            ? assertLayersExact(inner.firstChild) | assertLayersExact(inner.secondChild)
            : layerBit(((Box) ((Leaf) node).object).layer());
    assertEquals(expected, node.layers);
    return expected;
  }

  private static List<Box> onLayer(List<Box> boxes, int layer) {
    return boxes.stream().filter(box -> box.layer() == layer).toList();
  }

  private record Box(int id, int layer, IntBox shape) implements Storable {

    @Override
    public int compareTo(Object other) {
      return Integer.compare(id, ((Box) other).id);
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

  private static final class LayeredTree extends MinAreaTree {
    int visitedNodes;

    LayeredTree() {
      super(FortyfiveDegreeBoundingDirections.INSTANCE);
    }

    @Override
    protected long layerBits(Storable object, int index) {
      return layerBit(((Box) object).layer());
    }

    @Override
    protected void onNodeVisited() {
      visitedNodes++;
    }

    /** Returns the boxes on layers overlapping one of shapes, in walk order. */
    List<Box> collect(long layers, RegularTileShape... shapes) {
      var bounds = Stream.of(shapes).reduce(RegularTileShape::union).orElseThrow();
      var leaves = new ArrayList<Leaf>();
      collectOverlapsUnlocked(bounds, shapes, layers, leaves);
      return leaves.stream().map(leaf -> (Box) leaf.object).toList();
    }
  }
}
