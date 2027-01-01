package app.freerouting.datastructures;

import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.geometry.planar.RegularTileShape;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.ShapeBoundingDirections;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.logger.FRLogger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Abstract binary search tree for shapes in the plane. The shapes are stored in the leafs of the
 * tree. Objects to be stored in the tree must implement the interface ShapeTree.Storable.
 */
public abstract class ShapeTree {

  /** The bits of all layers in {@link TreeNode#layers}. */
  protected static final long ALL_LAYERS = -1L;

  /** Fixed directions for calculating bounding regular tile shapes stored in this tree. */
  protected final ShapeBoundingDirections boundingDirections;

  /** Root node - initially null. */
  protected TreeNode root;

  /** The number of entries stored in the tree. */
  protected int leafCount;

  /** Protects the tree structure and the state of Leaves reachable from the tree. */
  private final ReentrantReadWriteLock treeLock = new ReentrantReadWriteLock();

  /** Creates a new instance of ShapeTree. */
  protected ShapeTree(ShapeBoundingDirections directions) {
    boundingDirections = directions;
    root = null;
    leafCount = 0;
  }

  /** Returns the bounding directions used by this tree. */
  public ShapeBoundingDirections getBoundingDirections() {
    return boundingDirections;
  }

  /** Returns the read lock used by this tree hierarchy. */
  protected final Lock readLock() {
    return treeLock.readLock();
  }

  /** Returns the write lock used by this tree hierarchy. */
  protected final Lock writeLock() {
    return treeLock.writeLock();
  }

  /** Inserts all shapes of obj into the tree. */
  public void insert(ShapeTree.Storable obj) {
    Lock lock = writeLock();
    lock.lock();
    try {
      int shapeCount = obj.treeShapeCount(this);
      if (shapeCount <= 0) {
        return;
      }
      Leaf[] leafArr = new Leaf[shapeCount];
      for (int i = 0; i < shapeCount; i++) {
        leafArr[i] = insert(obj, i);
      }
      obj.setSearchTreeEntries(leafArr, this);
    } finally {
      lock.unlock();
    }
  }

  /** Insert a shape - creates a new node with a bounding shape. */
  protected Leaf insert(ShapeTree.Storable object, int index) {
    Lock lock = writeLock();
    lock.lock();
    try {
      Shape objectShape = object.getTreeShape(this, index);
      if (objectShape == null) {
        return null;
      }

      RegularTileShape boundingShape = objectShape.boundingShape(boundingDirections);
      if (boundingShape == null) {
        FRLogger.warn("ShapeTree.insert: bounding shape of TreeObject is null");
        return null;
      }
      // Construct a new KdLeaf and set it up
      Leaf newLeaf = new Leaf(object, index, null, boundingShape);
      newLeaf.layers = layerBits(object, index);
      this.insert(newLeaf);
      return newLeaf;
    } finally {
      lock.unlock();
    }
  }

  abstract void insert(Leaf leaf);

  /**
   * Returns the bits of the layers of the shape with index of object, see {@link TreeNode#layers}.
   * All bits by default, for trees whose objects have no layers.
   */
  protected long layerBits(ShapeTree.Storable object, int index) {
    return ALL_LAYERS;
  }

  /** Returns the bit of layer in {@link TreeNode#layers}, all bits for a negative layer. */
  protected static long layerBit(int layer) {
    return layer < 0 ? ALL_LAYERS : 1L << Math.min(layer, Long.SIZE - 1);
  }

  public abstract void removeLeaf(Leaf leaf);

  /** Inserts the leaves of this tree into an array. */
  public Leaf[] toArray() {
    Lock lock = readLock();
    lock.lock();
    try {
      return toArrayUnlocked();
    } finally {
      lock.unlock();
    }
  }

  /** Inserts the leaves of this tree into an array while the read lock is already held. */
  private Leaf[] toArrayUnlocked() {
    Leaf[] result = new Leaf[this.leafCount];
    if (result.length == 0) {
      return result;
    }
    TreeNode currentNode = this.root;
    int currentIndex = 0;
    for (; ; ) {
      // go down from currentNode to the left most leaf
      while (currentNode instanceof InnerNode) {
        currentNode = ((InnerNode) currentNode).firstChild;
      }
      result[currentIndex] = (Leaf) currentNode;

      ++currentIndex;
      // go up until parent.secondChild != currentNode, which means we came from firstChild
      InnerNode currentParent = currentNode.parent;
      while (currentParent != null && currentParent.secondChild == currentNode) {
        currentNode = currentParent;
        currentParent = currentNode.parent;
      }
      if (currentParent == null) {
        break;
      }
      currentNode = currentParent.secondChild;
    }
    return result;
  }

  /** Removes all entries of obj in the tree. */
  public void remove(Leaf[] entries) {
    Lock lock = writeLock();
    lock.lock();
    try {
      if (entries == null) {
        return;
      }
      for (int i = 0; i < entries.length; i++) {
        removeLeaf(entries[i]);
      }
    } finally {
      lock.unlock();
    }
  }

  /** Returns the number of entries stored in the tree. */
  public int size() {
    Lock lock = readLock();
    lock.lock();
    try {
      return leafCount;
    } finally {
      lock.unlock();
    }
  }

  /** Outputs some statistic information about the tree. */
  public void statistics(String message) {
    Lock lock = readLock();
    lock.lock();
    try {
      Leaf[] leafArr = this.toArrayUnlocked();
      double cumulativeDepth = 0;
      int maximumDepth = 0;
      for (int i = 0; i < leafArr.length; i++) {
        if (leafArr[i] != null) {
          int distanceToRoot = leafArr[i].distanceToRoot();
          cumulativeDepth += distanceToRoot;
          maximumDepth = Math.max(maximumDepth, distanceToRoot);
        }
      }
      double averageDepth = cumulativeDepth / leafArr.length;
      FRLogger.info(
          "MinAreaTree: Entry count: "
              + leafArr.length
              + " log: "
              + Math.round(Math.log(leafArr.length))
              + " Average depth: "
              + Math.round(averageDepth)
              + " "
              + " Maximum depth: "
              + maximumDepth
              + " "
              + message);
    } finally {
      lock.unlock();
    }
  }

  /** Interface, which must be implemented by objects to be stored in a ShapeTree. */
  public interface Storable extends Comparable<Object> {

    /** Number of shapes of an object to store in shapeTree. */
    int treeShapeCount(ShapeTree shapeTree);

    /**
     * Get the Shape of this object with index stored in the ShapeTree with index identification
     * number treeId.
     */
    TileShape getTreeShape(ShapeTree tree, int index);

    /**
     * Stores the entries in the ShapeTrees of this object for better performance while for example
     * deleting tree entries. Called only by insert methods of class ShapeTree.
     */
    void setSearchTreeEntries(Leaf[] entries, ShapeTree tree);
  }

  /** Information of a single object stored in a tree. */
  public static class TreeEntry {

    public final ShapeTree.Storable object;
    public final int shapeIndexInObject;

    /** Creates a tree entry for object and shapeIndexInObject. */
    public TreeEntry(ShapeTree.Storable object, int shapeIndexInObject) {
      this.object = object;
      this.shapeIndexInObject = shapeIndexInObject;
    }
  }

  //////////////////////////////////////////////////////////

  /** Common functionality of inner nodes and leaf nodes. */
  protected static class TreeNode {

    /** Written only by {@link #setBoundingShape}, which keeps the inline octagon in step. */
    private RegularTileShape boundingShape;

    // The bounding octagon inline, so that a walk reads it from the node itself.
    private boolean octagonBounds;
    private int leftX;
    private int rightX;
    private int bottomY;
    private int topY;
    private int lowerLeftDiagonalX;
    private int upperRightDiagonalX;
    private int upperLeftDiagonalX;
    private int lowerRightDiagonalX;

    InnerNode parent;

    /**
     * A bit for each layer with a shape in this subtree, so that a walk for one layer can skip the
     * subtrees without shapes on it. Layers from 63 up share the highest bit.
     */
    public long layers = ALL_LAYERS;

    /** Whether this subtree has a shape on one of layers. */
    public final boolean hasShapesOn(long layers) {
      return (this.layers & layers) != 0;
    }

    /** Returns the bounding shape of the shapes in this subtree. */
    public final RegularTileShape getBoundingShape() {
      return boundingShape;
    }

    final void setBoundingShape(RegularTileShape shape) {
      this.boundingShape = shape;
      this.octagonBounds = shape instanceof IntOctagon;
      if (shape instanceof IntOctagon octagon) {
        leftX = octagon.leftX;
        rightX = octagon.rightX;
        bottomY = octagon.bottomY;
        topY = octagon.topY;
        lowerLeftDiagonalX = octagon.lowerLeftDiagonalX;
        upperRightDiagonalX = octagon.upperRightDiagonalX;
        upperLeftDiagonalX = octagon.upperLeftDiagonalX;
        lowerRightDiagonalX = octagon.lowerRightDiagonalX;
      }
    }

    /** Whether the bounding shape of this node intersects shape. */
    public final boolean boundsIntersect(IntOctagon shape) {
      if (!octagonBounds) {
        return boundingShape.intersects(shape);
      }
      return Math.max(shape.leftX, leftX) <= Math.min(shape.rightX, rightX)
          && Math.max(shape.bottomY, bottomY) <= Math.min(shape.topY, topY)
          && Math.max(shape.lowerLeftDiagonalX, lowerLeftDiagonalX)
              <= Math.min(shape.upperRightDiagonalX, upperRightDiagonalX)
          && Math.max(shape.upperLeftDiagonalX, upperLeftDiagonalX)
              <= Math.min(shape.lowerRightDiagonalX, lowerRightDiagonalX);
    }

    /** Whether the bounding shape of this node intersects shape. */
    public final boolean boundsIntersect(RegularTileShape shape) {
      return shape instanceof IntOctagon octagon
          ? boundsIntersect(octagon)
          : boundingShape.intersects(shape);
    }
  }

  //////////////////////////////////////////////////////////

  /** Description of an inner node of the tree, which implements a fork to its two children. */
  public static class InnerNode extends TreeNode {

    public TreeNode firstChild;
    public TreeNode secondChild;

    /** Creates an inner node with boundingShape and parent. */
    public InnerNode(RegularTileShape boundingShape, InnerNode parent) {
      setBoundingShape(boundingShape);
      this.parent = parent;
      firstChild = null;
      secondChild = null;
    }
  }

  //////////////////////////////////////////////////////////

  /** Description of a leaf of the Tree, where the geometric information is stored. */
  public static class Leaf extends TreeNode implements Comparable<Leaf> {

    /** Actual object stored. */
    public ShapeTree.Storable object;

    /** Index of the shape in the object. */
    public int shapeIndexInObject;

    /** Creates a leaf node for object at index with parent and boundingShape. */
    public Leaf(
        ShapeTree.Storable object, int index, InnerNode parent, RegularTileShape boundingShape) {
      setBoundingShape(boundingShape);
      this.parent = parent;
      this.object = object;
      this.shapeIndexInObject = index;
    }

    @Override
    public int compareTo(Leaf other) {
      int result = this.object.compareTo(other.object);
      if (result == 0) {
        result = shapeIndexInObject - other.shapeIndexInObject;
      }
      return result;
    }

    /** Returns the number of nodes between this leaf and the croot of the tree. */
    public int distanceToRoot() {
      int result = 1;
      InnerNode currentParent = this.parent;
      while (currentParent.parent != null) {
        currentParent = currentParent.parent;
        ++result;
      }
      return result;
    }
  }
}
