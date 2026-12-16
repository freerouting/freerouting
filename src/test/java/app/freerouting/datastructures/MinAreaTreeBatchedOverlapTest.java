package app.freerouting.datastructures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.geometry.planar.FortyfiveDegreeBoundingDirections;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.RegularTileShape;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Deterministic work-count and equivalence tests for partitioned multi-shape overlap queries. */
class MinAreaTreeBatchedOverlapTest {

  private static final class CountingMinAreaTree extends MinAreaTree {
    int visitedNodes;

    CountingMinAreaTree() {
      super(FortyfiveDegreeBoundingDirections.INSTANCE);
    }

    @Override
    protected void onNodeVisited() {
      visitedNodes++;
    }

    List<Leaf> collectBatched(RegularTileShape overallBounds, RegularTileShape[] shapes) {
      List<Leaf> result = new ArrayList<>();
      collectOverlapsUnlocked(overallBounds, shapes, result);
      return result;
    }
  }

  private static final class BoxStorable implements ShapeTree.Storable {
    private final int id;
    private final IntBox box;

    BoxStorable(int id, IntBox box) {
      this.id = id;
      this.box = box;
    }

    @Override
    public int compareTo(Object other) {
      return Integer.compare(this.id, ((BoxStorable) other).id);
    }

    @Override
    public int treeShapeCount(ShapeTree tree) {
      return 1;
    }

    @Override
    public TileShape getTreeShape(ShapeTree tree, int index) {
      return box;
    }

    @Override
    public void setSearchTreeEntries(ShapeTree.Leaf[] entries, ShapeTree tree) {}
  }

  private static void insertBalancedGrid(
      CountingMinAreaTree tree, int x0, int x1, int y0, int y1, int[] nextId) {
    if (x1 - x0 == 1 && y1 - y0 == 1) {
      int x = x0 * 1000 + 200;
      int y = y0 * 1000 + 200;
      tree.insert(new BoxStorable(nextId[0]++, new IntBox(x, y, x + 400, y + 400)));
      return;
    }
    if (x1 - x0 >= y1 - y0) {
      int xm = (x0 + x1) / 2;
      insertBalancedGrid(tree, x0, xm, y0, y1, nextId);
      insertBalancedGrid(tree, xm, x1, y0, y1, nextId);
    } else {
      int ym = (y0 + y1) / 2;
      insertBalancedGrid(tree, x0, x1, y0, ym, nextId);
      insertBalancedGrid(tree, x0, x1, ym, y1, nextId);
    }
  }

  @Test
  void batchedPartitionedQueryVisitsFewerNodesThanEnvelopeOrPerSegmentQueries() {
    CountingMinAreaTree tree = new CountingMinAreaTree();
    // Populate a dense 16x16 grid (256 items) inside [200, 15600] x [200, 15600]
    insertBalancedGrid(tree, 0, 16, 0, 16, new int[] {1});

    // Large U-shaped trace segments along the outer perimeter of the dense grid
    RegularTileShape[] uSegments =
        new RegularTileShape[] {
          new IntBox(-100, -100, 0, 15800),
          new IntBox(-100, 15800, 15800, 15900),
          new IntBox(15800, -100, 15900, 15900)
        };
    RegularTileShape overallEnvelope = new IntBox(-100, -100, 15900, 15900);

    // 1. Batched partitioned query
    tree.visitedNodes = 0;
    List<ShapeTree.Leaf> batched = tree.collectBatched(overallEnvelope, uSegments);
    int batchedNodes = tree.visitedNodes;

    // 2. Single overall-envelope query (visits entire interior of U-shape)
    tree.visitedNodes = 0;
    List<ShapeTree.Leaf> envelope = tree.overlaps(overallEnvelope);
    int envelopeNodes = tree.visitedNodes;

    // 3. Separate per-segment queries
    tree.visitedNodes = 0;
    Set<ShapeTree.Leaf> perSegmentSet = new HashSet<>();
    for (RegularTileShape seg : uSegments) {
      perSegmentSet.addAll(tree.overlaps(seg));
    }
    int perSegmentNodes = tree.visitedNodes;

    assertEquals(perSegmentSet, new HashSet<>(batched));
    assertTrue(
        batchedNodes < envelopeNodes,
        "Expected batched (" + batchedNodes + ") < envelope (" + envelopeNodes + ")");
    assertTrue(
        batchedNodes < perSegmentNodes,
        "Expected batched (" + batchedNodes + ") < per-segment (" + perSegmentNodes + ")");
    assertTrue(envelope.size() > batched.size());
  }
}
