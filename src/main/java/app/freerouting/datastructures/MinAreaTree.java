package app.freerouting.datastructures;

import app.freerouting.geometry.planar.RegularTileShape;
import app.freerouting.geometry.planar.ShapeBoundingDirections;
import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.Lock;

/**
 * Binary search tree for shapes in the plane. The shapes are stored in the leaves of the tree. The
 * algorithm for storing a new shape is as following. Starting from the root go to the child, so
 * that the increase of the bounding shape of that child is minimal after adding the new shape,
 * until you reach a leaf. The use of ShapeDirections to calculate the bounding shape is for
 * historical reasons (coming from a Kd-Tree). Instead, any algorithm to calculate a bounding shape
 * of two input shapes can be used. The algorithm would of course also work for higher dimensions.
 */
public class MinAreaTree extends ShapeTree {

  /** Reusable traversal stack pool for overlap queries, isolated per caller thread. */
  private static final ThreadLocal<ThreadScratchStacks> SCRATCH_STACKS =
      ThreadLocal.withInitial(ThreadScratchStacks::new);

  /**
   * Thread-local scratch stack pool supporting re-entrant tree queries on the same thread without
   * cross-query stack corruption or memory retention across queries.
   */
  private static final class ThreadScratchStacks {
    private static final int INITIAL_STACK_CAPACITY = 1024;
    private final List<ArrayStack<TreeNode>> stacks = new ArrayList<>(2);
    private int activeDepth = 0;

    ArrayStack<TreeNode> acquire() {
      if (activeDepth == stacks.size()) {
        stacks.add(new ArrayStack<>(INITIAL_STACK_CAPACITY));
      }
      ArrayStack<TreeNode> stack = stacks.get(activeDepth++);
      stack.reset();
      return stack;
    }

    void release(ArrayStack<TreeNode> stack) {
      stack.reset();
      if (activeDepth > 0) {
        activeDepth--;
      }
    }
  }

  /**
   * Acquires a thread-local scratch stack for tree traversal. Must be released via {@link
   * #releaseScratchStack(ArrayStack)} in a finally block.
   */
  protected static ArrayStack<TreeNode> acquireScratchStack() {
    return SCRATCH_STACKS.get().acquire();
  }

  /** Releases a thread-local scratch stack, clearing all node references. */
  protected static void releaseScratchStack(ArrayStack<TreeNode> stack) {
    SCRATCH_STACKS.get().release(stack);
  }

  /** Constructor with a fixed set of directions defining the keys and the surrounding shapes. */
  public MinAreaTree(ShapeBoundingDirections directions) {
    super(directions);
  }

  /** Calculates the objects in this tree, which overlap with shape, in {@link Leaf} order. */
  public List<Leaf> overlaps(RegularTileShape shape) {
    Lock lock = readLock();
    lock.lock();
    try {
      return overlapsUnlocked(shape);
    } finally {
      lock.unlock();
    }
  }

  /** Calculates overlaps into {@code result} in {@link Leaf} order. */
  public void overlaps(RegularTileShape shape, List<Leaf> result) {
    Lock lock = readLock();
    lock.lock();
    try {
      overlapsUnlocked(shape, result);
    } finally {
      lock.unlock();
    }
  }

  /** Calculates overlaps while the read lock is already held by the caller. */
  protected final List<Leaf> overlapsUnlocked(RegularTileShape shape) {
    List<Leaf> foundOverlaps = new ArrayList<>();
    overlapsUnlocked(shape, foundOverlaps);
    return foundOverlaps;
  }

  /** Appends overlapping leaves into {@code result} while read lock is held. */
  protected final void overlapsUnlocked(RegularTileShape shape, List<Leaf> result) {
    int first = result.size();
    collectOverlapsUnlocked(shape, result);
    if (first == 0) {
      Collections.sort(result);
    } else {
      result.subList(first, result.size()).sort(null);
    }
  }

  /**
   * Appends overlapping leaves into {@code result} in traversal order, without sorting them, while
   * the read lock is held. A caller that drops some of the leaves can sort only the ones it keeps
   * and get the same order as {@link #overlapsUnlocked(RegularTileShape, List)}.
   */
  protected final void collectOverlapsUnlocked(RegularTileShape shape, List<Leaf> result) {
    collectOverlapsUnlocked(shape, ALL_LAYERS, result);
  }

  /**
   * Like {@link #collectOverlapsUnlocked(RegularTileShape, List)}, but skips the subtrees without a
   * shape on one of layers, see {@link TreeNode#layers}.
   */
  protected final void collectOverlapsUnlocked(
      RegularTileShape shape, long layers, List<Leaf> result) {
    if (this.root == null) {
      return;
    }
    ArrayStack<TreeNode> stack = acquireScratchStack();
    try {
      stack.push(this.root);
      TreeNode currentNode;
      while ((currentNode = stack.pop()) != null) {
        onNodeVisited();
        if (currentNode.hasShapesOn(layers) && currentNode.getBoundingShape().intersects(shape)) {
          if (currentNode instanceof Leaf leaf) {
            result.add(leaf);
          } else {
            stack.push(((InnerNode) currentNode).firstChild);
            stack.push(((InnerNode) currentNode).secondChild);
          }
        }
      }
    } finally {
      releaseScratchStack(stack);
    }
  }

  /**
   * Appends leaves overlapping at least one shape in {@code shapes} within {@code overallBounds}
   * into {@code result} in traversal order, while the read lock is held.
   *
   * <p>Active query shapes are partitioned per tree branch via a 64-bit mask (using up to 64
   * contiguous shape buckets when {@code shapes.length > 64}) so subtrees only test shapes that
   * intersected their ancestors.
   */
  protected final void collectOverlapsUnlocked(
      RegularTileShape overallBounds, RegularTileShape[] shapes, List<Leaf> result) {
    collectOverlapsUnlocked(overallBounds, shapes, ALL_LAYERS, result);
  }

  /**
   * Like {@link #collectOverlapsUnlocked(RegularTileShape, RegularTileShape[], List)}, but skips
   * the subtrees without a shape on one of layers, see {@link TreeNode#layers}.
   */
  protected final void collectOverlapsUnlocked(
      RegularTileShape overallBounds, RegularTileShape[] shapes, long layers, List<Leaf> result) {
    if (this.root == null || shapes == null || shapes.length == 0) {
      return;
    }
    if (shapes.length == 1) {
      collectOverlapsUnlocked(shapes[0], layers, result);
      return;
    }
    final int numBuckets;
    final RegularTileShape[] bucketBounds;
    final int[] bucketStarts;
    if (shapes.length <= Long.SIZE) {
      numBuckets = shapes.length;
      bucketBounds = shapes;
      bucketStarts = null;
    } else {
      numBuckets = Long.SIZE;
      bucketBounds = new RegularTileShape[numBuckets];
      bucketStarts = new int[numBuckets + 1];
      for (int b = 0; b < numBuckets; b++) {
        int start = (int) (((long) b * shapes.length) / numBuckets);
        int end = (int) (((long) (b + 1) * shapes.length) / numBuckets);
        bucketStarts[b] = start;
        RegularTileShape union = null;
        for (int i = start; i < end; i++) {
          if (shapes[i] != null) {
            union = union == null ? shapes[i] : union.union(shapes[i]);
          }
        }
        bucketBounds[b] = union;
      }
      bucketStarts[numBuckets] = shapes.length;
    }

    long initialMask = 0L;
    for (int b = 0; b < numBuckets; b++) {
      if (bucketBounds[b] != null) {
        initialMask |= (1L << b);
      }
    }
    if (initialMask == 0L) {
      return;
    }

    TreeNode[] nodeStack = new TreeNode[64];
    long[] maskStack = new long[64];
    int top = 0;
    nodeStack[top] = this.root;
    maskStack[top] = initialMask;
    top++;
    while (top > 0) {
      top--;
      TreeNode currentNode = nodeStack[top];
      long parentMask = maskStack[top];
      onNodeVisited();
      if (currentNode == null
          || !currentNode.hasShapesOn(layers)
          || !currentNode.getBoundingShape().intersects(overallBounds)) {
        continue;
      }
      long activeMask = 0L;
      long m = parentMask;
      while (m != 0L) {
        int b = Long.numberOfTrailingZeros(m);
        m &= m - 1L;
        if (currentNode.getBoundingShape().intersects(bucketBounds[b])) {
          activeMask |= (1L << b);
        }
      }
      if (activeMask == 0L) {
        continue;
      }
      if (currentNode instanceof Leaf leaf) {
        if (bucketStarts == null) {
          result.add(leaf);
        } else {
          long lm = activeMask;
          boolean matched = false;
          while (lm != 0L && !matched) {
            int b = Long.numberOfTrailingZeros(lm);
            lm &= lm - 1L;
            for (int i = bucketStarts[b]; i < bucketStarts[b + 1]; i++) {
              if (shapes[i] != null && leaf.getBoundingShape().intersects(shapes[i])) {
                result.add(leaf);
                matched = true;
                break;
              }
            }
          }
        }
      } else {
        InnerNode inner = (InnerNode) currentNode;
        if (top + 2 > nodeStack.length) {
          int newCapacity = nodeStack.length * 2;
          nodeStack = Arrays.copyOf(nodeStack, newCapacity);
          maskStack = Arrays.copyOf(maskStack, newCapacity);
        }
        nodeStack[top] = inner.firstChild;
        maskStack[top] = activeMask;
        top++;
        nodeStack[top] = inner.secondChild;
        maskStack[top] = activeMask;
        top++;
      }
    }
  }

  /** Extension hook for testing and instrumentation during tree traversal. */
  protected void onNodeVisited() {}

  @Override
  void insert(Leaf leaf) {
    Lock lock = writeLock();
    lock.lock();
    try {
      insertUnlocked(leaf);
    } finally {
      lock.unlock();
    }
  }

  /** Inserts a leaf while the write lock is already held. */
  private void insertUnlocked(Leaf leaf) {
    ++this.leafCount;

    // Tree is empty - just insert the new leaf
    if (root == null) {
      root = leaf;
      return;
    }

    // Non-empty tree - do a recursive location for leaf replacement
    Leaf leafToReplace = positionLocate(root, leaf);

    // Construct a new node - whenever a leaf is added so is a new node
    RegularTileShape newBounds = leaf.getBoundingShape().union(leafToReplace.getBoundingShape());
    InnerNode currentParent = leafToReplace.parent;
    InnerNode newNode = new InnerNode(newBounds, currentParent);
    newNode.layers = leaf.layers | leafToReplace.layers;

    if (leafToReplace.parent != null) {
      // Replace the pointer from the parent to the leaf with our new node
      if (leafToReplace == currentParent.firstChild) {
        currentParent.firstChild = newNode;
      } else {
        currentParent.secondChild = newNode;
      }
    }
    // Update the parent pointers of the old leaf and new leaf to point to new node
    leafToReplace.parent = newNode;
    leaf.parent = newNode;

    // Insert the children in any order.
    newNode.firstChild = leafToReplace;
    newNode.secondChild = leaf;

    if (root == leafToReplace) {
      root = newNode;
    }
  }

  private Leaf positionLocate(TreeNode currentNode, Leaf leafToInsert) {
    TreeNode node = currentNode;

    while (!(node instanceof Leaf)) {
      InnerNode currentInnerNode = (InnerNode) node;
      currentInnerNode.setBoundingShape(
          leafToInsert.getBoundingShape().union(currentInnerNode.getBoundingShape()));
      currentInnerNode.layers |= leafToInsert.layers;

      // Choose the child, so that the area increase of that child after taking the union
      // with the shape of leafToInsert is minimal.

      RegularTileShape firstChildShape = currentInnerNode.firstChild.getBoundingShape();
      RegularTileShape unionWithFirstChildShape =
          leafToInsert.getBoundingShape().union(firstChildShape);
      double firstAreaIncrease = unionWithFirstChildShape.area() - firstChildShape.area();

      RegularTileShape secondChildShape = currentInnerNode.secondChild.getBoundingShape();
      RegularTileShape unionWithSecondChildShape =
          leafToInsert.getBoundingShape().union(secondChildShape);
      double secondAreaIncrease = unionWithSecondChildShape.area() - secondChildShape.area();

      if (firstAreaIncrease <= secondAreaIncrease) {
        node = currentInnerNode.firstChild;
      } else {
        node = currentInnerNode.secondChild;
      }
    }
    return (Leaf) node;
  }

  /** Removes an entry from this tree. */
  @Override
  public void removeLeaf(Leaf leaf) {
    Lock lock = writeLock();
    lock.lock();
    try {
      removeLeafUnlocked(leaf);
    } finally {
      lock.unlock();
    }
  }

  /** Removes a leaf while the write lock is already held. */
  private void removeLeafUnlocked(Leaf leaf) {
    if (leaf == null) {
      return;
    }
    if (leaf.parent == null && root != leaf) {
      return;
    }
    // remove the leaf node
    InnerNode parent = leaf.parent;
    // Keep payload fields valid for callers that retained this Leaf from an earlier query; only
    // structural ownership is cleared by detaching the leaf.
    leaf.parent = null;
    --this.leafCount;
    if (parent == null) {
      // tree gets empty
      root = null;
      return;
    }
    // find the other leaf of the parent
    TreeNode otherLeaf;
    if (parent.secondChild == leaf) {
      otherLeaf = parent.firstChild;
    } else if (parent.firstChild == leaf) {
      otherLeaf = parent.secondChild;
    } else {
      FRLogger.warn("MinAreaTree.remove_leaf: parent inconsistent");
      otherLeaf = null;
    }
    // link the other leaf to the grandParent and remove the parent node
    InnerNode grandParent = parent.parent;
    otherLeaf.parent = grandParent;
    if (grandParent == null) {
      // only one leaf left in the tree
      root = otherLeaf;
    } else {
      if (grandParent.secondChild == parent) {
        grandParent.secondChild = otherLeaf;
      } else if (grandParent.firstChild == parent) {
        grandParent.firstChild = otherLeaf;
      } else {
        FRLogger.warn("MinAreaTree.remove_leaf: grandParent inconsistent");
      }
    }
    parent.parent = null;
    parent.firstChild = null;
    parent.secondChild = null;
    parent.setBoundingShape(null);

    // recalculate the layers of the ancestors as long as they change
    for (var node = grandParent; node != null; node = node.parent) {
      var layers = node.firstChild.layers | node.secondChild.layers;
      if (layers == node.layers) {
        break;
      }
      node.layers = layers;
    }

    // recalculate the bounding shapes of the ancestors
    // as long as it gets smaller after removing leaf
    InnerNode nodeToRecalculate = grandParent;
    while (nodeToRecalculate != null) {
      RegularTileShape newBounds =
          nodeToRecalculate
              .secondChild
              .getBoundingShape()
              .union(nodeToRecalculate.firstChild.getBoundingShape());
      if (newBounds.contains(nodeToRecalculate.getBoundingShape())) {
        // the new bounds are not smaller, no further recalculate necessary
        break;
      }
      nodeToRecalculate.setBoundingShape(newBounds);
      nodeToRecalculate = nodeToRecalculate.parent;
    }
  }
}
