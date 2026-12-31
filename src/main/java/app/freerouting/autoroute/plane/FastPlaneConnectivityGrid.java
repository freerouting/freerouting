package app.freerouting.autoroute.plane;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.PadPlaneConnection;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.PlaneFractureInfo;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;

/**
 * High-performance, constant-memory 2D occupancy grid for evaluating copper pour topological
 * connectivity and detecting zone fracturing in sub-5ms time.
 *
 * <p>Unlike expensive Constructive Solid Geometry (CSG) polygon clipping (which allocates thousands
 * of {@code java.awt.geom.Area} objects and performs \(O(N \cdot V^2)\) clipping), this class uses
 * a bounded, flat primitive {@code long[]} bitset buffer (~31 KB RAM) with zero heap garbage
 * collection overhead.
 */
public class FastPlaneConnectivityGrid {

  /** Maximum dimension of the grid in either axis (512 * 512 = 256K cells). */
  public static final int MAX_GRID_DIM = 512;

  /** Minimum cell size in internal board units (e.g. 10 um at 10 units/um resolution). */
  public static final int MIN_CELL_SIZE = 100;

  /** Default cell size in internal board units (e.g. 100 um at 10 units/um resolution). */
  public static final int DEFAULT_CELL_SIZE = 1_000;

  private int originX;
  private int originY;
  private int cellSize;
  private int cols;
  private int rows;
  private int wordsPerRow;

  private long[] copperMask;
  private long[] obstacleMask;
  private long[] visitedMask;
  private short[] cellIslandMap;

  private int[] queue;

  private boolean partitionBuffersReady;

  /**
   * The number of points per cell and axis at which the obstacles are sampled ({@link #fineMask}).
   */
  private static final int FINE = 8;

  /**
   * The obstacles at {@link #FINE} times the resolution of the cells, when the fill rules of the
   * design are known: a cell is then free of fill only if all its sample points are. A passage
   * narrower than a cell is kept this way.
   */
  private long[] fineMask = new long[0];

  private boolean[] partialCell = new boolean[0];

  /**
   * The obstacles at the resolution of {@link #fineMask}, at their exact distance, while {@link
   * #fineMask} takes them one sample spacing closer: the sample points between the two lie in a
   * passage narrower than the spacing, or at the edge of the fill, and are told apart by {@link
   * #closeNarrowPassages}.
   */
  private long[] exactMask = new long[0];

  /**
   * The sample points that {@link #closeNarrowPassages} found no fill at, though they lie less than
   * one spacing within the reach of an obstacle: the fill may come closer to an item than the
   * nearest free sample point, up to the exact edge of the fill beside them ({@link
   * #exactFillPoint}).
   */
  private long[] edgeMask = new long[0];

  private static final int KEEPOUT_BUCKET = 32;

  /**
   * For each bucket of sample points, the obstacles of {@link #keepoutCorners} reaching into it.
   */
  private List<List<Integer>> buckets;

  private int bucketCols;

  /** The corners of each obstacle rasterized into {@link #exactMask}, and its reach. */
  private final List<FloatPoint[]> keepoutCorners = new ArrayList<>();

  private final List<Double> keepoutReaches = new ArrayList<>();

  /** The box around the corners of each obstacle of {@link #keepoutCorners}. */
  private final List<double[]> keepoutBoxes = new ArrayList<>();

  private int fineCols;
  private int fineRows;
  private int fineWordsPerRow;

  /** Result container holding partitioned same-net items per isolated copper island. */
  public static class PlaneFractureResult implements PlaneFractureInfo {
    /** Whether the conduction area has fractured into multiple disconnected islands with pins. */
    public final boolean isFractured;

    /** Map of island ID (0-based) to list of same-net items residing in that island. */
    public final Map<Integer, List<Item>> islandItems;

    /** Total count of distinct islands containing electrical contact items. */
    public final int islandCount;

    /**
     * The box outside of which nothing on the layer of the area changes this result, or null when
     * it is not known: the result then holds for one revision of the board only.
     */
    public final IntBox dependencyBox;

    /**
     * For each trace of the net: the islands that its first corner ({@code [0]}) and its last
     * corner ({@code [1]}) touch. A trace is in the item list of each island it touches, at its
     * ends or on its way, without joining them into one: the plane joins the two ends of a trace
     * only if they touch a common island, so that a trace that bridges a cut of the plane is not
     * taken for a cycle with it.
     */
    public final Map<Item, int[][]> traceEndIslands;

    /**
     * Reverse index from each item in {@link #islandItems} to the sorted island IDs it belongs to,
     * enabling O(1) island lookup during connectivity and cycle traversals.
     */
    private final Map<Item, int[]> itemToIslands;

    /**
     * Creates a new fracture result.
     *
     * @param islandItems mapping from island ID to items in that island
     */
    public PlaneFractureResult(Map<Integer, List<Item>> islandItems) {
      this(islandItems, null);
    }

    /**
     * Creates a new fracture result that holds as long as nothing changes inside the box.
     *
     * @param islandItems mapping from island ID to items in that island
     * @param dependencyBox the box on the layer of the area that the result depends on, or null
     */
    public PlaneFractureResult(Map<Integer, List<Item>> islandItems, IntBox dependencyBox) {
      this(islandItems, dependencyBox, Collections.emptyMap());
    }

    /**
     * Creates a new fracture result that holds as long as nothing changes inside the box.
     *
     * @param islandItems mapping from island ID to items in that island
     * @param dependencyBox the box on the layer of the area that the result depends on, or null
     * @param traceEndIslands the islands each end of each trace of the net touches
     */
    public PlaneFractureResult(
        Map<Integer, List<Item>> islandItems,
        IntBox dependencyBox,
        Map<Item, int[][]> traceEndIslands) {
      this.islandItems = islandItems != null ? islandItems : Collections.emptyMap();
      this.traceEndIslands = traceEndIslands != null ? traceEndIslands : Collections.emptyMap();
      this.islandCount = this.islandItems.size();
      this.isFractured = this.islandCount > 1;
      this.dependencyBox = dependencyBox;
      this.itemToIslands = buildItemToIslandsIndex(this.islandItems);
    }

    private static Map<Item, int[]> buildItemToIslandsIndex(Map<Integer, List<Item>> islandItems) {
      if (islandItems.isEmpty()) {
        return Collections.emptyMap();
      }
      Map<Item, int[]> index = new IdentityHashMap<>();
      for (Map.Entry<Integer, List<Item>> entry : islandItems.entrySet()) {
        int islandId = entry.getKey();
        for (Item item : entry.getValue()) {
          int[] existing = index.get(item);
          if (existing == null) {
            index.put(item, new int[] {islandId});
          } else {
            int[] expanded = Arrays.copyOf(existing, existing.length + 1);
            expanded[existing.length] = islandId;
            index.put(item, expanded);
          }
        }
      }
      for (int[] islands : index.values()) {
        if (islands.length > 1) {
          Arrays.sort(islands);
        }
      }
      return index;
    }

    @Override
    public boolean isFractured() {
      return isFractured;
    }

    @Override
    public int islandCount() {
      return islandCount;
    }

    @Override
    public List<Item> islandItems(int islandId) {
      return islandItems.get(islandId);
    }

    /**
     * Returns the island IDs that {@code item} belongs to in this result, or {@code null} if the
     * item is not present in any island.
     */
    @Override
    public int[] islandsFor(Item item) {
      return itemToIslands.get(item);
    }

    /**
     * The islands that one end of a trace touches, or null if the trace is not known to this result
     * (it was placed in the island of one of its ends).
     */
    @Override
    public int[] endIslands(Item trace, boolean first) {
      int[][] ends = traceEndIslands.get(trace);
      return ends == null ? null : ends[first ? 0 : 1];
    }

    @Override
    public boolean hasTraceEndIslands(Item item) {
      return traceEndIslands.containsKey(item);
    }
  }

  /**
   * What a conduction area keeps between two fracture evaluations, so that a board change that
   * leaves its inputs alone costs no rasterization or flood fill.
   *
   * <p>The copper mask of an area depends only on its (immutable) {@link Area} and on the grid
   * geometry, so it is reused as long as both are the same. The island partition depends only on
   * the grid geometry, the copper and obstacle masks and the contact items with their locations, so
   * the previous result is returned when all of them are equal. Both checks compare the actual
   * inputs: the memo cannot go stale, it can only miss.
   */
  public static final class FractureMemo {
    private Area copperArea;
    private int copperOriginX;
    private int copperOriginY;
    private int copperCellSize;
    private int copperCols;
    private int copperRows;
    private long[] copperWords;

    private int areasOriginX;
    private int areasOriginY;
    private int areasCellSize;
    private int areasCols;
    private int areasRows;
    private Item[] areasItems;
    private int[] areasShapeIndices;
    private TileShape[] areasShapes;
    private double[] areasClearances;
    private long[] areasWords;

    private Area partitionArea;
    private int partitionOriginX;
    private int partitionOriginY;
    private int partitionCellSize;
    private int partitionCols;
    private int partitionRows;
    private long[] partitionObstacleWords;
    private Item[] partitionItems;
    private IntPoint[] partitionLocations;
    private PlaneFractureResult partitionResult;

    /** Copies the cached copper mask into the grid; returns false if it was not computed for it. */
    synchronized boolean restoreCopper(FastPlaneConnectivityGrid grid, Area area) {
      if (copperWords == null
          || area == null
          || area != copperArea
          || grid.originX != copperOriginX
          || grid.originY != copperOriginY
          || grid.cellSize != copperCellSize
          || grid.cols != copperCols
          || grid.rows != copperRows) {
        return false;
      }
      System.arraycopy(copperWords, 0, grid.copperMask, 0, copperWords.length);
      return true;
    }

    synchronized void storeCopper(FastPlaneConnectivityGrid grid, Area area) {
      if (area == null) {
        return;
      }
      copperArea = area;
      copperOriginX = grid.originX;
      copperOriginY = grid.originY;
      copperCellSize = grid.cellSize;
      copperCols = grid.cols;
      copperRows = grid.rows;
      copperWords = Arrays.copyOf(grid.copperMask, grid.rows * grid.wordsPerRow);
    }

    /**
     * Returns the raster of these obstacle area shapes (tile shapes are immutable, so the same
     * references with the same clearances give the same raster) if it is cached for this grid.
     */
    synchronized long[] lookupObstacleAreas(
        FastPlaneConnectivityGrid grid, TileShape[] shapes, double[] clearances) {
      if (areasWords == null
          || grid.originX != areasOriginX
          || grid.originY != areasOriginY
          || grid.cellSize != areasCellSize
          || grid.cols != areasCols
          || grid.rows != areasRows
          || shapes.length != areasShapes.length
          || !Arrays.equals(clearances, areasClearances)) {
        return null;
      }
      for (int i = 0; i < shapes.length; i++) {
        if (shapes[i] != areasShapes[i]) {
          return null;
        }
      }
      return areasWords;
    }

    synchronized void storeObstacleAreas(
        FastPlaneConnectivityGrid grid,
        Item[] items,
        int[] shapeIndices,
        TileShape[] shapes,
        double[] clearances,
        long[] words) {
      areasItems = items;
      areasShapeIndices = shapeIndices;
      areasOriginX = grid.originX;
      areasOriginY = grid.originY;
      areasCellSize = grid.cellSize;
      areasCols = grid.cols;
      areasRows = grid.rows;
      areasShapes = shapes;
      areasClearances = clearances;
      areasWords = words;
    }

    /** Returns the previous partition if it was computed from exactly these inputs, else null. */
    synchronized PlaneFractureResult lookupPartition(
        FastPlaneConnectivityGrid grid, Area area, Item[] items, IntPoint[] locations) {
      if (partitionResult == null
          || area == null
          || area != partitionArea
          || grid.originX != partitionOriginX
          || grid.originY != partitionOriginY
          || grid.cellSize != partitionCellSize
          || grid.cols != partitionCols
          || grid.rows != partitionRows
          || items.length != partitionItems.length) {
        return null;
      }
      for (int i = 0; i < items.length; i++) {
        if (items[i] != partitionItems[i]) {
          return null;
        }
      }
      if (!Arrays.equals(locations, partitionLocations)) {
        return null;
      }
      int words = grid.rows * grid.wordsPerRow;
      if (!Arrays.equals(grid.obstacleMask, 0, words, partitionObstacleWords, 0, words)) {
        return null;
      }
      return partitionResult;
    }

    /**
     * Returns what a copy of the conduction area can reuse of this memo, detached from the area it
     * was computed for, or null if nothing is valid for {@code currentArea} (the area of the
     * conduction area now). The board must not change while this runs.
     */
    public synchronized FractureMemo detach(Area currentArea) {
      if (currentArea == null) {
        return null;
      }
      FractureMemo detached = new FractureMemo();
      boolean any = false;
      if (copperWords != null && copperArea == currentArea) {
        detached.copperOriginX = copperOriginX;
        detached.copperOriginY = copperOriginY;
        detached.copperCellSize = copperCellSize;
        detached.copperCols = copperCols;
        detached.copperRows = copperRows;
        // never written after it is stored, so it can be shared
        detached.copperWords = copperWords;
        any = true;
      }
      if (areasWords != null && areaShapesAreCurrent()) {
        detached.areasOriginX = areasOriginX;
        detached.areasOriginY = areasOriginY;
        detached.areasCellSize = areasCellSize;
        detached.areasCols = areasCols;
        detached.areasRows = areasRows;
        detached.areasItems = areasItems;
        detached.areasShapeIndices = areasShapeIndices;
        detached.areasShapes = areasShapes;
        detached.areasClearances = areasClearances;
        detached.areasWords = areasWords;
        any = true;
      }
      if (partitionResult != null && partitionArea == currentArea) {
        detached.partitionOriginX = partitionOriginX;
        detached.partitionOriginY = partitionOriginY;
        detached.partitionCellSize = partitionCellSize;
        detached.partitionCols = partitionCols;
        detached.partitionRows = partitionRows;
        detached.partitionObstacleWords = partitionObstacleWords;
        detached.partitionItems = partitionItems;
        detached.partitionLocations = partitionLocations;
        detached.partitionResult = partitionResult;
        any = true;
      }
      return any ? detached : null;
    }

    /** Returns true if every cached obstacle area shape is still the shape of its item. */
    private boolean areaShapesAreCurrent() {
      for (int i = 0; i < areasItems.length; i++) {
        Item item = areasItems[i];
        int index = areasShapeIndices[i];
        if (index >= item.tileShapeCount() || item.getTileShape(index) != areasShapes[i]) {
          return false;
        }
      }
      return true;
    }

    /**
     * Returns this detached memo bound to the copy of its conduction area: {@code copyArea} is the
     * area of the copy, and {@code copyItemById} gives the copy of an item by its id. Every cached
     * input is still compared at lookup, so a copy that differs from its original only misses.
     */
    public FractureMemo attach(Area copyArea, IntFunction<Item> copyItemById) {
      if (copyArea == null) {
        return null;
      }
      FractureMemo attached = new FractureMemo();
      if (copperWords != null) {
        attached.copperArea = copyArea;
        attached.copperOriginX = copperOriginX;
        attached.copperOriginY = copperOriginY;
        attached.copperCellSize = copperCellSize;
        attached.copperCols = copperCols;
        attached.copperRows = copperRows;
        attached.copperWords = copperWords;
      }
      if (areasWords != null) {
        TileShape[] copiedShapes = new TileShape[areasShapes.length];
        Item[] copiedAreaItems = new Item[areasItems.length];
        boolean complete = true;
        for (int i = 0; i < areasItems.length && complete; i++) {
          Item copy = copyItemById.apply(areasItems[i].getId());
          int index = areasShapeIndices[i];
          if (copy == null
              || copy.getClass() != areasItems[i].getClass()
              || index >= copy.tileShapeCount()) {
            complete = false;
          } else {
            copiedAreaItems[i] = copy;
            copiedShapes[i] = copy.getTileShape(index);
          }
        }
        if (complete) {
          attached.areasOriginX = areasOriginX;
          attached.areasOriginY = areasOriginY;
          attached.areasCellSize = areasCellSize;
          attached.areasCols = areasCols;
          attached.areasRows = areasRows;
          attached.areasItems = copiedAreaItems;
          attached.areasShapeIndices = areasShapeIndices;
          attached.areasShapes = copiedShapes;
          attached.areasClearances = areasClearances;
          attached.areasWords = areasWords;
        }
      }
      if (partitionResult != null) {
        Map<Item, Item> copies = new IdentityHashMap<>();
        Item[] copiedItems = new Item[partitionItems.length];
        boolean complete = true;
        for (int i = 0; i < partitionItems.length && complete; i++) {
          Item copy = copyItemById.apply(partitionItems[i].getId());
          if (copy == null || copy.getClass() != partitionItems[i].getClass()) {
            complete = false;
          } else {
            copiedItems[i] = copy;
            copies.put(partitionItems[i], copy);
          }
        }
        Map<Integer, List<Item>> copiedIslands = new HashMap<>();
        for (Map.Entry<Integer, List<Item>> island : partitionResult.islandItems.entrySet()) {
          if (!complete) {
            break;
          }
          List<Item> copiedIsland = new ArrayList<>(island.getValue().size());
          for (Item item : island.getValue()) {
            Item copy = copies.get(item);
            if (copy == null) {
              complete = false;
              break;
            }
            copiedIsland.add(copy);
          }
          copiedIslands.put(island.getKey(), copiedIsland);
        }
        if (complete) {
          attached.partitionArea = copyArea;
          attached.partitionOriginX = partitionOriginX;
          attached.partitionOriginY = partitionOriginY;
          attached.partitionCellSize = partitionCellSize;
          attached.partitionCols = partitionCols;
          attached.partitionRows = partitionRows;
          attached.partitionObstacleWords = partitionObstacleWords;
          attached.partitionItems = copiedItems;
          attached.partitionLocations = partitionLocations;
          attached.partitionResult = new PlaneFractureResult(copiedIslands);
        }
      }
      return attached;
    }

    synchronized void storePartition(
        FastPlaneConnectivityGrid grid,
        Area area,
        Item[] items,
        IntPoint[] locations,
        PlaneFractureResult result) {
      if (area == null) {
        return;
      }
      partitionArea = area;
      partitionOriginX = grid.originX;
      partitionOriginY = grid.originY;
      partitionCellSize = grid.cellSize;
      partitionCols = grid.cols;
      partitionRows = grid.rows;
      partitionObstacleWords = Arrays.copyOf(grid.obstacleMask, grid.rows * grid.wordsPerRow);
      partitionItems = items;
      partitionLocations = locations;
      partitionResult = result;
    }
  }

  /** Creates a new uninitialized connectivity grid. */
  public FastPlaneConnectivityGrid() {
    this.copperMask = new long[0];
    this.obstacleMask = new long[0];
    this.visitedMask = new long[0];
    this.cellIslandMap = new short[0];
    this.queue = new int[0];
  }

  /**
   * Initializes the grid geometry for the given bounding box and desired cell size.
   *
   * @param bbox the bounding box of the conduction area
   * @param requestedCellSize desired cell resolution in board units
   */
  public void init(IntBox bbox, int requestedCellSize) {
    if (bbox == null) {
      throw new IllegalArgumentException("Bounding box must not be null");
    }
    this.originX = bbox.ll.x;
    this.originY = bbox.ll.y;

    int width = Math.max(1, bbox.ur.x - bbox.ll.x);
    int height = Math.max(1, bbox.ur.y - bbox.ll.y);

    int maxAllowedCell = Math.max(1, Math.min(width, height) / 2);
    int calculatedCellSize = Math.max(1, Math.min(requestedCellSize, maxAllowedCell));
    int c = (width + calculatedCellSize - 1) / calculatedCellSize + 1;
    int r = (height + calculatedCellSize - 1) / calculatedCellSize + 1;

    // Scale cell size up if grid would exceed MAX_GRID_DIM
    if (c > MAX_GRID_DIM || r > MAX_GRID_DIM) {
      double maxDim = Math.max(width, height);
      calculatedCellSize = (int) Math.ceil(maxDim / (MAX_GRID_DIM - 2));
      c = (width + calculatedCellSize - 1) / calculatedCellSize + 1;
      r = (height + calculatedCellSize - 1) / calculatedCellSize + 1;
    }

    this.cellSize = calculatedCellSize;
    this.cols = Math.min(MAX_GRID_DIM, c);
    this.rows = Math.min(MAX_GRID_DIM, r);
    this.wordsPerRow = (this.cols + 63) / 64;

    int totalWords = this.rows * this.wordsPerRow;
    if (this.copperMask.length < totalWords) {
      this.copperMask = new long[totalWords];
      this.obstacleMask = new long[totalWords];
      this.visitedMask = new long[totalWords];
    } else {
      Arrays.fill(this.copperMask, 0, totalWords, 0L);
      Arrays.fill(this.obstacleMask, 0, totalWords, 0L);
      Arrays.fill(this.visitedMask, 0, totalWords, 0L);
    }

    this.partitionBuffersReady = false;
  }

  /**
   * Prepares the island map and the flood-fill queue. Only a partition needs them, and they are the
   * largest buffers of the grid, so an evaluation that ends before the partition never allocates
   * them.
   */
  private void preparePartitionBuffers() {
    if (this.partitionBuffersReady) {
      return;
    }
    int totalCells = this.cols * this.rows;
    if (this.cellIslandMap.length < totalCells) {
      this.cellIslandMap = new short[totalCells];
    }
    Arrays.fill(this.cellIslandMap, 0, totalCells, (short) -1);

    int maxQueueSize = this.cols * this.rows;
    if (this.queue.length < maxQueueSize) {
      this.queue = new int[maxQueueSize];
    }
    this.partitionBuffersReady = true;
  }

  /**
   * Evaluates the topological connectivity of a conduction area against foreign routing obstacles.
   *
   * @param ca the conduction area to inspect
   * @param board the routing board context
   * @param sameNetItems same-net items (pins, vias) to verify for unbroken plane connectivity
   * @return analysis result detailing whether the plane is fractured and grouping items by island
   */
  public PlaneFractureResult evaluateFracture(
      ConductionArea ca, BasicBoard board, Collection<? extends Item> sameNetItems) {
    return evaluateFracture(ca, board, sameNetItems, null);
  }

  /**
   * Same as {@link #evaluateFracture(ConductionArea, BasicBoard, Collection)}, reusing what {@code
   * memo} kept from the previous evaluation of the same conduction area when its inputs are
   * unchanged. The result is the one a fresh evaluation would return.
   *
   * @param memo the memo of {@code ca}, or null to evaluate from scratch
   */
  public PlaneFractureResult evaluateFracture(
      ConductionArea ca,
      BasicBoard board,
      Collection<? extends Item> sameNetItems,
      FractureMemo memo) {
    if (ca == null || board == null || sameNetItems == null || sameNetItems.isEmpty()) {
      return new PlaneFractureResult(Collections.emptyMap());
    }

    if (sameNetItems.size() <= 1) {
      Map<Integer, List<Item>> singleIsland = new HashMap<>();
      singleIsland.put(0, new ArrayList<>(sameNetItems));
      return new PlaneFractureResult(singleIsland);
    }

    IntBox bbox = ca.boundingBox();
    int netClassNo = ca.netCount() > 0 ? ca.getNetNumber(0) : 0;
    int clearanceClass = ca.clearanceClassIndex();
    int layer = ca.getLayer();

    double baseClearance = board.clearanceValue(clearanceClass, clearanceClass, layer);
    if (baseClearance <= 0) {
      baseClearance = DEFAULT_CELL_SIZE;
    }
    double maxClearance = baseClearance;
    if (board.rules != null && board.rules.clearanceMatrix != null) {
      maxClearance =
          Math.max(maxClearance, board.rules.clearanceMatrix.maxValue(clearanceClass, layer));
    }
    // the fill of the zone may keep further away than the clearance classes say
    int clearanceInflate = (int) Math.ceil(ca.fillKeepout(maxClearance));
    IntBox queryBbox =
        new IntBox(
            new IntPoint(bbox.ll.x - clearanceInflate, bbox.ll.y - clearanceInflate),
            new IntPoint(bbox.ur.x + clearanceInflate, bbox.ur.y + clearanceInflate));

    int maxDim = Math.max(bbox.width(), bbox.height());
    int desiredCell = (int) Math.max(MIN_CELL_SIZE, Math.round(baseClearance / 2.0));
    if (maxDim > 0 && maxDim / 64 < desiredCell) {
      desiredCell = Math.max(MIN_CELL_SIZE, maxDim / 64);
    }
    init(bbox, desiredCell);

    // 1. Rasterize conduction area boundary
    Area area = ca.getArea();
    if (memo == null || !memo.restoreCopper(this, area)) {
      rasterizeConductionArea(ca);
      if (memo != null) {
        memo.storeCopper(this, area);
      }
    }

    // 2. Query spatial index for obstacles overlapping conduction area
    // The box holds the tiles of the area itself and of the other planes of the layer: the items
    // that the loop below passes over are left out before their tiles are tested against the box.
    Set<SearchTreeObject> overlaps =
        board
            .searchTreeManager
            .getDefaultTree()
            .overlappingObjects(
                queryBbox,
                layer,
                ob ->
                    ob instanceof Item item
                        && item != ca
                        && item.sharesLayer(ca)
                        && !item.sharesNet(ca)
                        && !(item instanceof ConductionArea plane && !plane.getIsObstacle()));
    boolean hasForeignObstacles = false;
    List<Item> areaItems = new ArrayList<>();
    List<Integer> areaShapeIndices = new ArrayList<>();
    List<TileShape> areaShapes = new ArrayList<>();
    List<Double> areaClearances = new ArrayList<>();
    // With the fill rules of the design, a cell stands for the centre of a disc of fill as wide as
    // the minimum width: it is free when that centre keeps its distance to the foreign copper,
    // without the margin of half a cell that would close the narrow passages the fill keeps.
    boolean exact = ca.getPadConnection() != null;
    if (exact) {
      initFineMask();
    }
    for (SearchTreeObject ob : overlaps) {
      if (!(ob instanceof Item item) || item == ca || !item.sharesLayer(ca)) {
        continue;
      }

      // Foreign traces, vias, and blocking obstacles are obstacles
      boolean isForeign = !item.sharesNet(ca);
      if (isForeign) {
        if (item instanceof ConductionArea foreignCa && !foreignCa.getIsObstacle()) {
          continue;
        }
        hasForeignObstacles = true;
        int itemClearanceClass = item.clearanceClassIndex();
        double clearance =
            ca.fillKeepout(board.clearanceValue(clearanceClass, itemClearanceClass, layer));

        if (exact) {
          double leniency = pruneSlack(board);
          if (item instanceof BoardOutline outline && ca.getFillEdgeClearance() > 0) {
            // the fill keeps its own distance to the edge of the board
            rasterizeOutline(
                outline, ca.getFillEdgeClearance() + ca.getFillMinWidth() / 2.0 - leniency);
          } else {
            double exactKeepout =
                ca.fillKeepout(fillClearance(board, clearanceClass, itemClearanceClass, layer));
            if (!rasterizeHoleKeepout(item, ca, leniency)) {
              rasterizeForeignItem(item, layer, exactKeepout - leniency);
            }
          }
        } else if (item instanceof Trace trace) {
          int radius = (int) Math.round(trace.getHalfWidth() + clearance);
          if (trace instanceof PolylineTrace polylineTrace) {
            Point[] corners = polylineTrace.polyline().corners();
            for (int i = 0; i < corners.length - 1; i++) {
              IntPoint p1 = toIntPoint(corners[i]);
              IntPoint p2 = toIntPoint(corners[i + 1]);
              rasterizeThickSegment(p1.x, p1.y, p2.x, p2.y, radius);
            }
          } else {
            IntPoint p1 = toIntPoint(trace.firstCorner());
            IntPoint p2 = toIntPoint(trace.lastCorner());
            rasterizeThickSegment(p1.x, p1.y, p2.x, p2.y, radius);
          }
        } else if (item instanceof DrillItem drillItem) {
          IntPoint center = toIntPoint(drillItem.getCenter());
          IntBox itemBbox = drillItem.boundingBox();
          int radius =
              (int) Math.round(Math.max(itemBbox.width(), itemBbox.height()) / 2.0 + clearance);
          rasterizeThickSegment(center.x, center.y, center.x, center.y, radius);
        } else if (item instanceof BoardOutline) {
          // the fill stops at the edge of the board: a plane drawn past the outline (an L-shaped
          // board under a rectangular zone) does not join its pieces outside the board
          double edgeKeepout =
              board.clearanceValue(clearanceClass, itemClearanceClass, layer)
                  + ca.getFillMinWidth() / 2.0;
          for (int i = 0; i < item.tileShapeCount(); i++) {
            if (item.shapeLayer(i) == layer) {
              TileShape tileShape = item.getTileShape(i);
              if (tileShape != null) {
                rasterizeObstacleShape(tileShape.enlarge(edgeKeepout + (cellSize + 1.0) / 2.0));
              }
            }
          }
        } else if (item instanceof ObstacleArea) {
          int shapeCount = item.tileShapeCount();
          for (int i = 0; i < shapeCount; i++) {
            if (item.shapeLayer(i) == layer) {
              TileShape tileShape = item.getTileShape(i);
              if (tileShape != null) {
                areaItems.add(item);
                areaShapeIndices.add(i);
                areaShapes.add(tileShape);
                areaClearances.add(clearance + (cellSize + 1.0) / 2.0);
              }
            }
          }
        }
      }
    }
    // The enlarged area shapes are the costly obstacles, and they rarely change: their raster is
    // kept apart, then merged into the obstacle mask (a union, so the order does not matter).
    rasterizeObstacleAreas(areaItems, areaShapeIndices, areaShapes, areaClearances, memo);

    if (ca.getPadConnection() != null) {
      // The design says how each pad is connected to the fill: a pad can be cut off the plane
      // without any foreign copper cutting the plane itself.
      return partitionItemsByPadConnection(ca, board, sameNetItems);
    }

    // Without foreign obstacles, only the area's own holes can split it: an area given as an
    // outline minus windows (KiCad exports filled zones this way) can already be several islands.
    if (!hasForeignObstacles && (ca.getArea() == null || ca.getArea().getHoles().length == 0)) {
      Map<Integer, List<Item>> singleIsland = new HashMap<>();
      singleIsland.put(0, new ArrayList<>(sameNetItems));
      return new PlaneFractureResult(singleIsland);
    }

    // 3. Partition same-net items into connected islands using bitwise BFS
    if (memo == null) {
      return partitionItemsByIsland(ca, sameNetItems);
    }
    Item[] items = sameNetItems.toArray(new Item[0]);
    IntPoint[] locations = new IntPoint[items.length];
    for (int i = 0; i < items.length; i++) {
      locations[i] = getItemLocation(items[i], ca);
    }
    PlaneFractureResult previous = memo.lookupPartition(this, area, items, locations);
    if (previous != null) {
      return previous;
    }
    PlaneFractureResult result = partitionItemsByIsland(ca, sameNetItems, items, locations);
    memo.storePartition(this, area, items, locations, result);
    return result;
  }

  /**
   * Partitions the items of the net when the design says how the pads are connected to the fill
   * ({@link ConductionArea#setPadConnectionRules}). The grid gives the pieces of the fill. A pad is
   * then attached to them the way the zone filler of KiCad connects it:
   *
   * <ul>
   *   <li>solid connection: to every piece that reaches the copper of the pad;
   *   <li>thermal relief: through each spoke that foreign copper, kept at the clearance of the
   *       fill, leaves at least as wide as the minimum width of the fill, to the piece its far end
   *       lies in. A spoke whose end lies in the relief of a neighbouring pad of the net is kept
   *       when the spoke of that pad ends in it in turn: the two pads are then connected to each
   *       other. One spoke is enough for a connection; a pad with fewer spokes than the design
   *       rules ask for is a rule violation, not an open;
   *   <li>no connection: to no piece.
   * </ul>
   *
   * <p>The fill stops at the thermal gap of a pad with a thermal relief and at the clearance of a
   * pad it does not connect, as it stops at foreign copper, and at its own distance from the edge
   * of the board. A pad attached to nothing is alone on an island; a pad attached to two pieces
   * joins them. A via or a pad without a known connection is attached to every piece whose copper
   * reaches it, and to none where the fill leaves it out. A trace is placed once the islands are
   * known ({@link #attachTraces}): in each island it touches, without joining them.
   */
  private PlaneFractureResult partitionItemsByPadConnection(
      ConductionArea ca, BasicBoard board, Collection<? extends Item> sameNetItems) {
    int layer = ca.getLayer();
    List<Item> items = new ArrayList<>(sameNetItems);
    Map<Item, Integer> indexOfItem = new HashMap<>();
    for (int i = 0; i < items.size(); i++) {
      indexOfItem.put(items.get(i), i);
    }

    double minWidth = ca.getFillMinWidth();
    // the far end of a spoke lies 5 um beyond the relief and half the minimum width (the maximum
    // error of the arc approximation of KiCad, at its default)
    double endSlack = board.communication.getResolution(Unit.UM) * 5.0;
    PadPlaneConnection.Mode[] modes = new PadPlaneConnection.Mode[items.size()];
    PadPlaneConnection.Spoke[][] spokes = new PadPlaneConnection.Spoke[items.size()][];
    double maxGap = ca.getThermalGap();
    for (int i = 0; i < items.size(); i++) {
      if (items.get(i) instanceof Pin pin && pin.getPlaneConnection() != null) {
        PadPlaneConnection connection = pin.getPlaneConnection();
        modes[i] = connection.resolve(ca.getPadConnection());
        if (modes[i] == PadPlaneConnection.Mode.THERMAL) {
          spokes[i] =
              connection.spokes(ca.getThermalGap(), ca.getThermalSpokeWidth(), minWidth, endSlack);
          maxGap = Math.max(maxGap, connection.gapOn(ca.getThermalGap()));
        }
      }
    }
    double maxKeepout = ca.fillKeepout(maxClearanceOf(ca, board));

    // The fill stops at the thermal gap of a pad of the net, and at the clearance of a pad it does
    // not connect: a row of such pads can close a passage as foreign copper does.
    for (int i = 0; i < items.size(); i++) {
      if (modes[i] != PadPlaneConnection.Mode.THERMAL && modes[i] != PadPlaneConnection.Mode.NONE) {
        continue;
      }
      Pin pin = (Pin) items.get(i);
      TileShape padShape = pin.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), layer);
      if (padShape == null) {
        continue;
      }
      double relief =
          modes[i] == PadPlaneConnection.Mode.THERMAL
              ? pin.getPlaneConnection().gapOn(ca.getThermalGap()) + minWidth / 2.0
              : ca.fillKeepout(
                  fillClearance(board, ca.clearanceClassIndex(), pin.clearanceClassIndex(), layer));
      rasterizeCopper(pin, layer, relief - pruneSlack(board), padShape);
    }

    // The fill keeps half its minimum width inside the outline of the zone, as from any copper,
    // and follows the outline with its corners smoothed.
    rasterizeOutsideOf(ca.getFillOutline(), minWidth / 2.0 - pruneSlack(board));

    closeNarrowPassages(minWidth, board.communication.getResolution(Unit.UM));
    foldFineMask();
    keptSpokes.clear();
    int[] pieceOfCell = new int[cols * rows];
    int pieceCount = labelPieces(pieceOfCell).length;
    // nodes: the pieces of the fill, then the items
    int[] parent = new int[pieceCount + items.size()];
    for (int i = 0; i < parent.length; i++) {
      parent[i] = i;
    }
    for (int i = 0; i < items.size(); i++) {
      Item item = items.get(i);
      int node = pieceCount + i;
      if (modes[i] == PadPlaneConnection.Mode.NONE) {
        continue;
      }
      if (modes[i] == PadPlaneConnection.Mode.SOLID) {
        attachSolidPad(ca, (Pin) item, board, maxKeepout, pieceOfCell, parent, node);
        continue;
      }
      if (modes[i] == PadPlaneConnection.Mode.THERMAL) {
        attachThermalPad(
            ca,
            board,
            items,
            indexOfItem,
            modes,
            spokes,
            i,
            maxGap,
            maxKeepout,
            pieceOfCell,
            parent,
            pieceCount);
        continue;
      }
      // A via is covered by the fill: it is attached to every piece whose copper reaches it, and
      // to none if the fill leaves it out. A trace is placed once the islands are known.
      if (item instanceof DrillItem drillItem) {
        IntBox box = drillItem.boundingBox();
        TileShape shape =
            drillItem.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), layer);
        if (shape != null) {
          box = shape.boundingBox();
        }
        double reach = Math.min(box.width(), box.height()) / 2.0 + minWidth / 2.0;
        attachPiecesNear(drillItem.getCenter().toFloat(), reach, pieceOfCell, parent, node);
      }
    }
    // A via on a spoke that the fill keeps is joined with its pad through the copper of the spoke.
    for (int i = 0; i < items.size(); i++) {
      if (!(items.get(i) instanceof DrillItem via)
          || via instanceof Pin
          || modes[i] == PadPlaneConnection.Mode.NONE) {
        continue;
      }
      for (KeptSpoke kept : keptSpokes) {
        if (drillItemTouchesSpoke(via, layer, kept)) {
          union(parent, pieceCount + i, kept.node());
        }
      }
    }

    // islands: the groups of items other than traces, the largest first, then in the order of the
    // items
    Map<Integer, List<Item>> groups = new java.util.LinkedHashMap<>();
    List<Trace> traces = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      if (items.get(i) instanceof Trace trace) {
        traces.add(trace);
        continue;
      }
      groups
          .computeIfAbsent(find(parent, pieceCount + i), k -> new ArrayList<>())
          .add(items.get(i));
    }
    List<Integer> roots = new ArrayList<>(groups.keySet());
    int largest = 0;
    for (int i = 1; i < roots.size(); i++) {
      if (groups.get(roots.get(i)).size() > groups.get(roots.get(largest)).size()) {
        largest = i;
      }
    }
    Map<Integer, List<Item>> islands = new HashMap<>();
    Map<Integer, Integer> islandOfRoot = new HashMap<>();
    if (!roots.isEmpty()) {
      islandOfRoot.put(roots.get(largest), islands.size());
      islands.put(islands.size(), groups.get(roots.get(largest)));
    }
    for (int i = 0; i < roots.size(); i++) {
      if (i != largest) {
        islandOfRoot.put(roots.get(i), islands.size());
        islands.put(islands.size(), groups.get(roots.get(i)));
      }
    }
    // a piece of fill that no pad or via holds is an island of its own once a trace reaches it
    IntUnaryOperator islandOfPiece =
        piece ->
            islandOfRoot.computeIfAbsent(
                find(parent, piece),
                root -> {
                  int id = islands.size();
                  islands.put(id, new ArrayList<>());
                  return id;
                });
    Map<Item, int[][]> traceEnds =
        attachTraces(
            ca,
            traces,
            islands,
            (trace, end) ->
                islandsOf(
                    piecesNear(end.toFloat(), trace.getHalfWidth() + minWidth / 2.0, pieceOfCell),
                    islandOfPiece),
            trace -> islandsOf(piecesAlong(trace, minWidth, pieceOfCell), islandOfPiece));
    // Everything read above lies within the area, its foreign copper and the reliefs and spokes of
    // the pads of the net, with the copper around them: the result holds while nothing changes
    // there.
    int reach =
        (int) Math.ceil(2.0 * maxKeepout + 2.0 * maxGap + 2.0 * minWidth + 2.0 * cellSize) + 1;
    IntBox box = ca.boundingBox();
    for (Item item : items) {
      box = box.union(item.boundingBox());
    }
    IntBox dependencyBox =
        new IntBox(
            new IntPoint(box.ll.x - reach, box.ll.y - reach),
            new IntPoint(box.ur.x + reach, box.ur.y + reach));
    return new PlaneFractureResult(islands, dependencyBox, traceEnds);
  }

  /** The largest clearance the fill of the area keeps to any item on its layer. */
  private static double maxClearanceOf(ConductionArea ca, BasicBoard board) {
    int clearanceClass = ca.clearanceClassIndex();
    double result = board.clearanceValue(clearanceClass, clearanceClass, ca.getLayer());
    if (board.rules != null && board.rules.clearanceMatrix != null) {
      result =
          Math.max(result, board.rules.clearanceMatrix.maxValue(clearanceClass, ca.getLayer()));
    }
    return result;
  }

  /**
   * Numbers the connected pieces of the fill: writes the piece of each conductive cell into
   * pieceOfCell (-1 elsewhere) and returns the number of cells of each piece.
   */
  private int[] labelPieces(int[] pieceOfCell) {
    preparePartitionBuffers();
    // -1: fill not yet numbered, -2: no fill
    for (int row = 0; row < rows; row++) {
      for (int col = 0; col < cols; col++) {
        pieceOfCell[row * cols + col] = isConductive(col, row) ? -1 : -2;
      }
    }
    // cells none of whose sample points is marked: two of them that are neighbours always touch
    boolean[] partial = partialCells();
    List<Integer> sizes = new ArrayList<>();
    // diagonal neighbours too: what separates two pieces is much thicker than a cell
    int[] dc = {1, -1, 0, 0, 1, 1, -1, -1};
    int[] dr = {0, 0, 1, -1, 1, -1, 1, -1};
    for (int start = 0; start < cols * rows; start++) {
      if (pieceOfCell[start] != -1) {
        continue;
      }
      int piece = sizes.size();
      int head = 0;
      int tail = 0;
      queue[tail++] = start;
      pieceOfCell[start] = piece;
      while (head < tail) {
        int cell = queue[head++];
        int r = cell / cols;
        int c = cell - r * cols;
        for (int i = 0; i < dc.length; i++) {
          int nc = c + dc[i];
          int nr = r + dr[i];
          if (nc < 0 || nc >= cols || nr < 0 || nr >= rows) {
            continue;
          }
          int neighbour = nr * cols + nc;
          if (pieceOfCell[neighbour] == -1
              && ((!partial[cell] && !partial[neighbour]) || cellsTouch(r, c, dr[i], dc[i]))) {
            pieceOfCell[neighbour] = piece;
            queue[tail++] = neighbour;
          }
        }
      }
      sizes.add(tail);
    }
    for (int cell = 0; cell < cols * rows; cell++) {
      if (pieceOfCell[cell] == -2) {
        pieceOfCell[cell] = -1;
      }
    }
    int[] result = new int[sizes.size()];
    for (int i = 0; i < result.length; i++) {
      result[i] = sizes.get(i);
    }
    return result;
  }

  /** For each cell, whether one of its sample points is marked free of fill. */
  private boolean[] partialCells() {
    if (partialCell.length < cols * rows) {
      partialCell = new boolean[cols * rows];
    } else {
      Arrays.fill(partialCell, 0, cols * rows, false);
    }
    for (int row = 0; row < rows; row++) {
      for (int word = 0; word < fineWordsPerRow; word++) {
        long any = 0L;
        for (int k = 0; k < FINE; k++) {
          any |= fineMask[(FINE * row + k) * fineWordsPerRow + word];
        }
        if (any == 0L) {
          continue;
        }
        for (int col = word * 64 / FINE; col < (word + 1) * 64 / FINE && col < cols; col++) {
          if ((any & (((1L << FINE) - 1) << ((col * FINE) & 63))) != 0L) {
            partialCell[row * cols + col] = true;
          }
        }
      }
    }
    return partialCell;
  }

  /**
   * Whether the fill passes from a cell to its neighbour in the direction (dr, dc): a free sample
   * point of the cell next to a free sample point of the neighbour, across their common border. Two
   * cells that each hold a free point, with no free point where they meet, are on the two sides of
   * a passage that the fill does not cross.
   */
  private boolean cellsTouch(int row, int col, int dr, int dc) {
    if (dr != 0 && dc != 0) {
      int fineRow = dr > 0 ? FINE * row + FINE - 1 : FINE * row;
      int fineCol = dc > 0 ? FINE * col + FINE - 1 : FINE * col;
      return !isFineSet(fineRow, fineCol) && !isFineSet(fineRow + dr, fineCol + dc);
    }
    for (int k = 0; k < FINE; k++) {
      // the sample point of the cell on the border, and the three of the neighbour next to it
      int fineRow = dr == 0 ? FINE * row + k : (dr > 0 ? FINE * row + FINE - 1 : FINE * row);
      int fineCol = dc == 0 ? FINE * col + k : (dc > 0 ? FINE * col + FINE - 1 : FINE * col);
      if (isFineSet(fineRow, fineCol)) {
        continue;
      }
      for (int m = -1; m <= 1; m++) {
        int otherRow = dr == 0 ? fineRow + m : fineRow + dr;
        int otherCol = dc == 0 ? fineCol + m : fineCol + dc;
        // only the points of the neighbour itself
        if (dr == 0 && (otherRow < FINE * row || otherRow >= FINE * row + FINE)) {
          continue;
        }
        if (dc == 0 && (otherCol < FINE * col || otherCol >= FINE * col + FINE)) {
          continue;
        }
        if (!isFineSet(otherRow, otherCol)) {
          return true;
        }
      }
    }
    return false;
  }

  private static int find(int[] parent, int node) {
    while (parent[node] != node) {
      parent[node] = parent[parent[node]];
      node = parent[node];
    }
    return node;
  }

  private static void union(int[] parent, int a, int b) {
    int rootA = find(parent, a);
    int rootB = find(parent, b);
    if (rootA != rootB) {
      // the smaller index is the root, so that the result does not depend on the order of calls
      parent[Math.max(rootA, rootB)] = Math.min(rootA, rootB);
    }
  }

  /**
   * Attaches a solidly connected pad to every piece of the fill that reaches its copper. A cell of
   * fill is free of foreign copper over a disc of half a cell around its centre; it reaches the pad
   * when its centre is no further from the pad than the half diagonal of a cell.
   *
   * <p>Around a small pad between close neighbours the cells are too coarse to tell. When no cell
   * reaches the pad, the border of the pad is walked instead: the fill touches the pad where a disc
   * as wide as the minimum width of the fill fits against the border, at the clearance of the fill
   * from any foreign copper, on a point of the fill. The pad is then attached to the piece of that
   * point.
   */
  private void attachSolidPad(
      ConductionArea ca,
      Pin pin,
      BasicBoard board,
      double maxKeepout,
      int[] pieceOfCell,
      int[] parent,
      int node) {
    int layer = ca.getLayer();
    TileShape padShape = pin.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), layer);
    if (padShape == null) {
      return;
    }
    double reach = cellSize * Math.sqrt(0.5) + 1.0;
    IntBox box = padShape.boundingBox();
    int startCol = Math.max(0, (box.ll.x - originX) / cellSize - 1);
    int endCol = Math.min(cols - 1, (box.ur.x - originX) / cellSize + 1);
    int startRow = Math.max(0, (box.ll.y - originY) / cellSize - 1);
    int endRow = Math.min(rows - 1, (box.ur.y - originY) / cellSize + 1);
    boolean attached = false;
    for (int row = startRow; row <= endRow; row++) {
      for (int col = startCol; col <= endCol; col++) {
        int piece = pieceOfCell[row * cols + col];
        if (piece < 0) {
          continue;
        }
        if (find(parent, piece) == find(parent, node)) {
          attached = true;
          continue;
        }
        FloatPoint centre =
            new FloatPoint(
                originX + col * cellSize + cellSize / 2.0,
                originY + row * cellSize + cellSize / 2.0);
        if (copperDistance(pin, layer, centre, padShape) <= reach) {
          union(parent, node, piece);
          attached = true;
        }
      }
    }
    if (attached) {
      return;
    }

    double minWidth = ca.getFillMinWidth();
    double margin = maxKeepout + minWidth + 1.0;
    IntBox query =
        new IntBox(
            new IntPoint((int) Math.floor(box.ll.x - margin), (int) Math.floor(box.ll.y - margin)),
            new IntPoint((int) Math.ceil(box.ur.x + margin), (int) Math.ceil(box.ur.y + margin)));
    List<TileShape> foreignShapes = new ArrayList<>();
    List<double[]> foreignClearances = new ArrayList<>();
    collectForeignCopper(ca, board, query, foreignShapes, foreignClearances, null, null, null, -1);
    List<FloatPoint> perimeterSamples = solidPadPerimeterSamples(pin, layer, padShape, minWidth);
    for (FloatPoint centre : perimeterSamples) {
      // the centre of the disc must be a point of the fill: inside the outline as the fill
      // follows it, clear of the reliefs of the net and of foreign copper
      double fine = (double) cellSize / FINE;
      int fineCol = (int) Math.floor((centre.x - originX) / fine);
      int fineRow = (int) Math.floor((centre.y - originY) / fine);
      if (fineCol < 0
          || fineRow < 0
          || fineCol >= fineCols
          || fineRow >= fineRows
          || isFineSet(fineRow, fineCol)
          || !isFree(centre, centre, 0, foreignShapes, foreignClearances)) {
        continue;
      }
      int piece = pieceOfCell[(fineRow / FINE) * cols + fineCol / FINE];
      if (piece >= 0) {
        union(parent, node, piece);
      }
    }
  }

  /**
   * Collects the copper of other nets on the layer of the area that overlaps the box, each shape
   * with the distance the fill keeps free around it. With netPads, also the pads of the net of the
   * area that carry a thermal relief or no connection, as indices of items.
   */
  private static void collectForeignCopper(
      ConductionArea ca,
      BasicBoard board,
      IntBox query,
      List<TileShape> foreignShapes,
      List<double[]> foreignClearances,
      List<Integer> netPads,
      Map<Item, Integer> indexOfItem,
      PadPlaneConnection.Mode[] modes,
      int ownIndex) {
    int layer = ca.getLayer();
    int clearanceClass = ca.clearanceClassIndex();
    for (SearchTreeObject object : board.overlappingObjects(query, layer)) {
      if (!(object instanceof Item item) || item == ca || !item.sharesLayer(ca)) {
        continue;
      }
      if (item.sharesNet(ca)) {
        if (netPads != null) {
          Integer other = indexOfItem.get(item);
          if (other != null
              && other != ownIndex
              && (modes[other] == PadPlaneConnection.Mode.THERMAL
                  || modes[other] == PadPlaneConnection.Mode.NONE)) {
            netPads.add(other);
          }
        }
        continue;
      }
      if (item instanceof ConductionArea foreignCa && !foreignCa.getIsObstacle()) {
        continue;
      }
      if (!(item instanceof Trace || item instanceof DrillItem || item instanceof ObstacleArea)) {
        continue;
      }
      double clearance = board.clearanceValue(clearanceClass, item.clearanceClassIndex(), layer);
      double[] distances = {ca.fillKeepout(clearance)};
      for (int i = 0; i < item.tileShapeCount(); i++) {
        if (item.shapeLayer(i) == layer && item.getTileShape(i) != null) {
          foreignShapes.add(item.getTileShape(i));
          foreignClearances.add(distances);
        }
      }
    }
    if (netPads != null) {
      // the same order on every run
      netPads.sort(null);
    }
  }

  /** Attaches a pad with a thermal relief through the spokes that the fill keeps. */
  private void attachThermalPad(
      ConductionArea ca,
      BasicBoard board,
      List<Item> items,
      Map<Item, Integer> indexOfItem,
      PadPlaneConnection.Mode[] modes,
      PadPlaneConnection.Spoke[][] spokes,
      int index,
      double maxGap,
      double maxKeepout,
      int[] pieceOfCell,
      int[] parent,
      int pieceCount) {
    PadPlaneConnection.Spoke[] own = spokes[index];
    if (own == null || own.length == 0) {
      return;
    }
    int layer = ca.getLayer();
    int clearanceClass = ca.clearanceClassIndex();
    double minWidth = ca.getFillMinWidth();

    // one query for the four spokes: the foreign copper and the pads of the net around them
    double minX = Double.MAX_VALUE;
    double minY = Double.MAX_VALUE;
    double maxX = -Double.MAX_VALUE;
    double maxY = -Double.MAX_VALUE;
    for (PadPlaneConnection.Spoke spoke : own) {
      minX = Math.min(minX, Math.min(spoke.startX(), spoke.endX()));
      minY = Math.min(minY, Math.min(spoke.startY(), spoke.endY()));
      maxX = Math.max(maxX, Math.max(spoke.startX(), spoke.endX()));
      maxY = Math.max(maxY, Math.max(spoke.startY(), spoke.endY()));
    }
    double margin = Math.max(maxKeepout, maxGap) + own[0].halfWidth() + 1.0;
    IntBox query =
        new IntBox(
            new IntPoint((int) Math.floor(minX - margin), (int) Math.floor(minY - margin)),
            new IntPoint((int) Math.ceil(maxX + margin), (int) Math.ceil(maxY + margin)));
    List<TileShape> foreignShapes = new ArrayList<>();
    List<double[]> foreignClearances = new ArrayList<>();
    List<Integer> netPads = new ArrayList<>();
    collectForeignCopper(
        ca, board, query, foreignShapes, foreignClearances, netPads, indexOfItem, modes, index);

    Pin ownPin = (Pin) items.get(index);
    PadPlaneConnection.Spoke[] ownWhole = wholeSpokes(ownPin, own);
    TileShape ownShape =
        ownPin.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), layer);
    double ownGap = ownPin.getPlaneConnection().gapOn(ca.getThermalGap());
    for (int k = 0; k < own.length; k++) {
      PadPlaneConnection.Spoke spoke = own[k];
      FloatPoint start = new FloatPoint(spoke.startX(), spoke.startY());
      FloatPoint end = new FloatPoint(spoke.endX(), spoke.endY());

      // the relief of another pad of the net leaves no fill at the end of the spoke
      int inReliefOf = -1;
      for (int other : netPads) {
        Pin otherPin = (Pin) items.get(other);
        TileShape otherShape =
            otherPin.getTreeShapeOnLayer(board.searchTreeManager.getDefaultTree(), layer);
        if (otherShape == null) {
          continue;
        }
        double relief =
            modes[other] == PadPlaneConnection.Mode.THERMAL
                ? otherPin.getPlaneConnection().gapOn(ca.getThermalGap())
                : Math.max(
                    board.clearanceValue(clearanceClass, otherPin.clearanceClassIndex(), layer),
                    ca.getFillClearance());
        if (otherShape.distance(end) < relief) {
          inReliefOf = other;
          break;
        }
      }
      if (inReliefOf >= 0) {
        // Kept if a spoke of that pad ends in this spoke, and this one in that spoke. The two
        // spokes then join the two pads where they meet, if foreign copper leaves them that far.
        PadPlaneConnection.Spoke[] theirs = spokes[inReliefOf];
        if (theirs == null) {
          continue;
        }
        PadPlaneConnection.Spoke[] theirWhole = wholeSpokes((Pin) items.get(inReliefOf), theirs);
        for (int m = 0; m < theirs.length; m++) {
          if (isInSpoke(theirWhole[m], end.x, end.y)
              && isInSpoke(ownWhole[k], theirWhole[m].endX(), theirWhole[m].endY())) {
            if (spokesMeet(spoke, theirs[m], minWidth, foreignShapes, foreignClearances)) {
              union(parent, pieceCount + index, pieceCount + inReliefOf);
            }
            break;
          }
        }
        continue;
      }
      // A spoke whose far end lies in a spoke of another pad of the net, which in turn ends in it,
      // is kept by the zone filler wherever it ends (its hit test of a spoke against the others):
      // the two join their pads where they meet, if foreign copper leaves them that far.
      for (int other : netPads) {
        PadPlaneConnection.Spoke[] theirs = spokes[other];
        if (theirs == null || modes[other] != PadPlaneConnection.Mode.THERMAL) {
          continue;
        }
        PadPlaneConnection.Spoke[] theirWhole = wholeSpokes((Pin) items.get(other), theirs);
        for (int m = 0; m < theirs.length; m++) {
          if (isInSpoke(theirWhole[m], end.x, end.y)
              && isInSpoke(ownWhole[k], theirWhole[m].endX(), theirWhole[m].endY())
              && spokesMeet(spoke, theirs[m], minWidth, foreignShapes, foreignClearances)) {
            union(parent, pieceCount + index, pieceCount + other);
          }
        }
      }
      // the end first: it costs less to tell
      if (!isEndInFill(start, end, minWidth, ownShape, ownGap, foreignShapes, foreignClearances)
          || !isStripFree(
              start,
              end,
              spoke.halfWidth(),
              minWidth,
              ownShape,
              ownGap,
              foreignShapes,
              foreignClearances)) {
        continue;
      }
      IntPoint endPoint = end.round();
      if (ca.getArea() == null || !ca.getArea().contains(endPoint)) {
        continue;
      }
      keptSpokes.add(
          new KeptSpoke(
              new FloatPoint(ownWhole[k].startX(), ownWhole[k].startY()),
              end,
              spoke.halfWidth(),
              pieceCount + index));
      // the piece of the fill the end lies in; a piece too small for the grid connects nothing
      attachPiecesNear(
          end,
          minWidth / 2.0 + SPOKE_END_LENIENCY * minWidth,
          pieceOfCell,
          parent,
          pieceCount + index);
    }
  }

  /**
   * Joins the node with every piece of the fill that has a free sample point no further than reach
   * from the point: the centre of a disc of fill.
   */
  private void attachPiecesNear(
      FloatPoint point, double reach, int[] pieceOfCell, int[] parent, int node) {
    double fine = (double) cellSize / FINE;
    // the sample points are that far apart
    double limit = reach + fine * 0.75;
    int startCol = Math.max(0, (int) Math.floor((point.x - limit - originX) / cellSize));
    int endCol = Math.min(cols - 1, (int) Math.floor((point.x + limit - originX) / cellSize));
    int startRow = Math.max(0, (int) Math.floor((point.y - limit - originY) / cellSize));
    int endRow = Math.min(rows - 1, (int) Math.floor((point.y + limit - originY) / cellSize));
    int root = find(parent, node);
    for (int row = startRow; row <= endRow; row++) {
      for (int col = startCol; col <= endCol; col++) {
        int piece = pieceOfCell[row * cols + col];
        // a piece the node is already joined with needs no second look
        if (piece >= 0
            && find(parent, piece) != root
            && hasFreeSampleNear(row, col, point, limit, fine)) {
          union(parent, node, piece);
          root = find(parent, node);
        }
      }
    }
  }

  /** Whether the cell has a free sample point no further than limit from the point. */
  private boolean hasFreeSampleNear(int row, int col, FloatPoint point, double limit, double fine) {
    for (int fineRow = FINE * row; fineRow < FINE * row + FINE; fineRow++) {
      double dy = originY + (fineRow + 0.5) * fine - point.y;
      for (int fineCol = FINE * col; fineCol < FINE * col + FINE; fineCol++) {
        double dx = originX + (fineCol + 0.5) * fine - point.x;
        if (dx * dx + dy * dy > (limit + fine) * (limit + fine)) {
          continue;
        }
        if (!isFineSet(fineRow, fineCol)) {
          if (dx * dx + dy * dy <= limit * limit) {
            return true;
          }
          continue;
        }
        FloatPoint edge = exactFillPoint(fineRow, fineCol);
        if (edge != null && edge.distance(point) <= limit) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Places each trace of the net in the islands it touches, and returns the islands of each of its
   * ends. An end on a pad or a via of the net (at its centre, or else on its copper on the layer of
   * the area) touches the islands of that item; elsewhere, it touches the pieces of fill whose
   * copper reaches it ({@link #piecesNear}), none in the clearance band of foreign copper. With the
   * fill rules of the design, a trace is also in every island that its copper touches on its way
   * ({@link #piecesAlong}). A trace whose ends touch two islands joins them, but it is not merged
   * into one island with them: the plane joins the two ends of a trace only if they touch a common
   * island, so that a trace that bridges a cut of the plane is not taken for a cycle with it.
   *
   * @param endIslands the islands that the copper at an end of a trace, away from pads and vias,
   *     touches
   * @param wayIslands the islands that the copper of a trace touches on its way
   */
  private static Map<Item, int[][]> attachTraces(
      ConductionArea ca,
      List<Trace> traces,
      Map<Integer, List<Item>> islands,
      BiFunction<Trace, Point, Set<Integer>> endIslands,
      Function<Trace, Set<Integer>> wayIslands) {
    if (traces.isEmpty()) {
      return Collections.emptyMap();
    }
    Map<Item, List<Integer>> islandsOfItem = islandsOfItems(islands);
    Map<Item, int[][]> result = new HashMap<>();
    for (Trace trace : traces) {
      int[][] ends = new int[2][];
      TreeSet<Integer> all = new TreeSet<>();
      for (int e = 0; e < 2; e++) {
        Point end = e == 0 ? trace.firstCorner() : trace.lastCorner();
        TreeSet<Integer> touched = new TreeSet<>();
        if (end != null && ca.getArea() != null && ca.getArea().contains(end)) {
          DrillItem drill = drillItemAt(end, ca.getLayer(), islandsOfItem.keySet());
          if (drill != null) {
            touched.addAll(islandsOfItem.get(drill));
          } else {
            touched.addAll(endIslands.apply(trace, end));
          }
        }
        ends[e] = touched.stream().mapToInt(Integer::intValue).toArray();
        all.addAll(touched);
      }
      all.addAll(wayIslands.apply(trace));
      for (int island : all) {
        islands.get(island).add(trace);
      }
      result.put(trace, ends);
    }
    return result;
  }

  /** The islands of these pieces of fill, in increasing order. */
  private static Set<Integer> islandsOf(Set<Integer> pieces, IntUnaryOperator islandOfPiece) {
    TreeSet<Integer> result = new TreeSet<>();
    for (int piece : pieces) {
      result.add(islandOfPiece.applyAsInt(piece));
    }
    return result;
  }

  /** For each item, the islands it is in. */
  private static Map<Item, List<Integer>> islandsOfItems(Map<Integer, List<Item>> islands) {
    Map<Item, List<Integer>> result = new HashMap<>();
    for (Map.Entry<Integer, List<Item>> entry : islands.entrySet()) {
      for (Item item : entry.getValue()) {
        result.computeIfAbsent(item, k -> new ArrayList<>()).add(entry.getKey());
      }
    }
    return result;
  }

  /**
   * The pad or via of the net centred on {@code point}, or else whose copper on the layer contains
   * it, if any; the lowest id wins. The box of a round or oblong pad reaches beyond its copper: a
   * trace that ends there, in the thermal gap of the pad, does not touch it.
   */
  private static DrillItem drillItemAt(Point point, int layer, Collection<Item> items) {
    DrillItem centred = null;
    DrillItem containing = null;
    for (Item item : items) {
      if (!(item instanceof DrillItem drill)) {
        continue;
      }
      if (point.equals(drill.getCenter())) {
        if (centred == null || drill.getId() < centred.getId()) {
          centred = drill;
        }
      } else if (drill.containsCopper(point, layer)
          && (containing == null || drill.getId() < containing.getId())) {
        containing = drill;
      }
    }
    return centred != null ? centred : containing;
  }

  /**
   * The pieces of the fill that have a free sample point no further than reach from the point: the
   * centre of a disc of fill.
   */
  private TreeSet<Integer> piecesNear(FloatPoint point, double reach, int[] pieceOfCell) {
    double fine = (double) cellSize / FINE;
    // the sample points are that far apart
    double limit = reach + fine * 0.75;
    int startCol = Math.max(0, (int) Math.floor((point.x - limit - originX) / cellSize));
    int endCol = Math.min(cols - 1, (int) Math.floor((point.x + limit - originX) / cellSize));
    int startRow = Math.max(0, (int) Math.floor((point.y - limit - originY) / cellSize));
    int endRow = Math.min(rows - 1, (int) Math.floor((point.y + limit - originY) / cellSize));
    TreeSet<Integer> result = new TreeSet<>();
    for (int row = startRow; row <= endRow; row++) {
      for (int col = startCol; col <= endCol; col++) {
        int piece = pieceOfCell[row * cols + col];
        if (piece >= 0
            && !result.contains(piece)
            && hasFreeSampleNear(row, col, point, limit, fine)) {
          result.add(piece);
        }
      }
    }
    return result;
  }

  /**
   * The pieces of the fill that the copper of a trace of the net touches on its way: a trace is
   * covered by the fill wherever the fill reaches it, not only at its ends. The fill reaches the
   * trace where the centre of a disc of fill, a free sample point, is no further from its centre
   * line than its half width and half the minimum width.
   */
  private TreeSet<Integer> piecesAlong(Trace trace, double minWidth, int[] pieceOfCell) {
    Point[] corners =
        trace instanceof PolylineTrace polylineTrace
            ? polylineTrace.polyline().corners()
            : new Point[] {trace.firstCorner(), trace.lastCorner()};
    double fine = (double) cellSize / FINE;
    // the sample points are that far apart
    double limit = trace.getHalfWidth() + minWidth / 2.0 + fine * 0.75;
    double halfDiagonal = cellSize * Math.sqrt(0.5);
    TreeSet<Integer> result = new TreeSet<>();
    for (int i = 0; i < Math.max(1, corners.length - 1); i++) {
      FloatPoint from = corners[i].toFloat();
      FloatPoint to = corners[Math.min(i + 1, corners.length - 1)].toFloat();
      int startCol =
          Math.max(0, (int) Math.floor((Math.min(from.x, to.x) - limit - originX) / cellSize));
      int endCol =
          Math.min(
              cols - 1, (int) Math.floor((Math.max(from.x, to.x) + limit - originX) / cellSize));
      int startRow =
          Math.max(0, (int) Math.floor((Math.min(from.y, to.y) - limit - originY) / cellSize));
      int endRow =
          Math.min(
              rows - 1, (int) Math.floor((Math.max(from.y, to.y) + limit - originY) / cellSize));
      for (int r = startRow; r <= endRow; r++) {
        for (int c = startCol; c <= endCol; c++) {
          int piece = pieceOfCell[r * cols + c];
          if (piece < 0 || result.contains(piece)) {
            continue;
          }
          FloatPoint centre =
              new FloatPoint(originX + (c + 0.5) * cellSize, originY + (r + 0.5) * cellSize);
          if (pointSegmentDistance(centre, from, to) > limit + halfDiagonal
              || !hasFreeSampleNearSegment(r, c, from, to, limit, fine)) {
            continue;
          }
          result.add(piece);
        }
      }
    }
    return result;
  }

  /** Whether the cell has a free sample point no further than limit from the segment. */
  private boolean hasFreeSampleNearSegment(
      int row, int col, FloatPoint from, FloatPoint to, double limit, double fine) {
    for (int fineRow = FINE * row; fineRow < FINE * row + FINE; fineRow++) {
      double y = originY + (fineRow + 0.5) * fine;
      for (int fineCol = FINE * col; fineCol < FINE * col + FINE; fineCol++) {
        FloatPoint sample = new FloatPoint(originX + (fineCol + 0.5) * fine, y);
        if (isFineSet(fineRow, fineCol)) {
          FloatPoint edge = exactFillPoint(fineRow, fineCol);
          if (edge != null && pointSegmentDistance(edge, from, to) <= limit) {
            return true;
          }
          continue;
        }
        if (pointSegmentDistance(sample, from, to) <= limit) {
          return true;
        }
      }
    }
    return false;
  }

  /** Clears the obstacles at the resolution of the sample points. */
  private void initFineMask() {
    this.fineCols = FINE * this.cols;
    this.fineRows = FINE * this.rows;
    this.fineWordsPerRow = (this.fineCols + 63) / 64;
    int words = this.fineRows * this.fineWordsPerRow;
    if (this.fineMask.length < words) {
      this.fineMask = new long[words];
    } else {
      Arrays.fill(this.fineMask, 0, words, 0L);
    }
    if (this.exactMask.length < words) {
      this.exactMask = new long[words];
      this.edgeMask = new long[words];
    } else {
      Arrays.fill(this.exactMask, 0, words, 0L);
      Arrays.fill(this.edgeMask, 0, words, 0L);
    }
    this.buckets = null;
    keepoutCorners.clear();
    keepoutBoxes.clear();
    keepoutReaches.clear();
  }

  /**
   * Marks as free of fill the sample points outside the area and those inside closer than reach to
   * its border or to one of its holes.
   */
  private void rasterizeOutsideOf(app.freerouting.geometry.planar.Area area, double reach) {
    if (area == null) {
      return;
    }
    TileShape[] tiles = area.splitToConvex();
    if (tiles == null) {
      return;
    }
    long[] inside = new long[fineRows * fineWordsPerRow];
    for (TileShape tile : tiles) {
      FloatPoint[] corners = tile == null ? null : tile.cornerApproxArr();
      if (corners != null && corners.length > 2) {
        rasterizeConvex(corners, 0.0, inside);
      }
    }
    for (int word = 0; word < inside.length; word++) {
      fineMask[word] |= ~inside[word];
      exactMask[word] |= ~inside[word];
    }
    if (reach <= 0) {
      return;
    }
    List<Shape> rims = new ArrayList<>();
    rims.add(area.getBorder());
    rims.addAll(Arrays.asList(area.getHoles()));
    for (Shape rim : rims) {
      if (!(rim instanceof app.freerouting.geometry.planar.PolylineShape polylineShape)) {
        continue;
      }
      FloatPoint[] corners = polylineShape.cornerApproxArr();
      for (int k = 0; corners != null && k < corners.length; k++) {
        rasterizeSegment(corners[k], corners[(k + 1) % corners.length], reach);
      }
    }
  }

  /** Marks the sample points of a row from startCol to endCol as free of fill. */
  private void setFineSpan(int row, int startCol, int endCol) {
    setFineSpan(fineMask, row, startCol, endCol);
  }

  /** Sets the bits of the sample points of a row from startCol to endCol in the mask. */
  private void setFineSpan(long[] mask, int row, int startCol, int endCol) {
    if (row < 0 || row >= fineRows) {
      return;
    }
    int from = Math.max(0, startCol);
    int to = Math.min(fineCols - 1, endCol);
    if (from > to) {
      return;
    }
    int startWord = row * fineWordsPerRow + (from >> 6);
    int endWord = row * fineWordsPerRow + (to >> 6);
    long startBits = ~0L << (from & 63);
    long endBits = ~0L >>> (63 - (to & 63));
    if (startWord == endWord) {
      mask[startWord] |= startBits & endBits;
      return;
    }
    mask[startWord] |= startBits;
    for (int word = startWord + 1; word < endWord; word++) {
      mask[word] = ~0L;
    }
    mask[endWord] |= endBits;
  }

  /**
   * Decides the sample points that the obstacles leave free only when taken one sample spacing
   * closer ({@link #exactMask}): the passages narrower than the spacing, which the samples alone
   * cannot tell open from closed. A neck exactly as wide as the minimum width, between two rows of
   * pads drawn on a grid, leaves a line of fill centres a fraction of a um wide; a neck a few um
   * narrower leaves none, unless the filler joins its two sides again. Such a point stands for fill
   * when {@link #holdsFillCentre} says so; else it is no fill, and is kept in {@link #edgeMask}.
   */
  private void closeNarrowPassages(double minWidth, double micron) {
    double spacing = (double) cellSize / FINE;
    rejoinWidth = minWidth;
    rejoinShrink = minWidth / 2.0 - micron;
    arcError = KICAD_MAX_ERROR_UM * micron;
    rejoined.clear();
    int count = keepoutCorners.size();
    if (count == 0) {
      return;
    }
    // buckets of 64 sample points per side, each with the obstacles that reach into it
    int bucket = KEEPOUT_BUCKET;
    bucketCols = (fineCols + bucket - 1) / bucket;
    int bucketRows = (fineRows + bucket - 1) / bucket;
    buckets = new ArrayList<>(bucketCols * bucketRows);
    for (int i = 0; i < bucketCols * bucketRows; i++) {
      buckets.add(null);
    }
    for (int k = 0; k < count; k++) {
      double reach = keepoutReaches.get(k) + 2.0 * spacing;
      double minX = Double.MAX_VALUE;
      double minY = Double.MAX_VALUE;
      double maxX = -Double.MAX_VALUE;
      double maxY = -Double.MAX_VALUE;
      for (FloatPoint corner : keepoutCorners.get(k)) {
        minX = Math.min(minX, corner.x);
        minY = Math.min(minY, corner.y);
        maxX = Math.max(maxX, corner.x);
        maxY = Math.max(maxY, corner.y);
      }
      int c0 = Math.max(0, (int) Math.floor((minX - reach - originX) / spacing) / bucket);
      int c1 =
          Math.min(bucketCols - 1, (int) Math.floor((maxX + reach - originX) / spacing) / bucket);
      int r0 = Math.max(0, (int) Math.floor((minY - reach - originY) / spacing) / bucket);
      int r1 =
          Math.min(bucketRows - 1, (int) Math.floor((maxY + reach - originY) / spacing) / bucket);
      for (int r = r0; r <= r1; r++) {
        for (int c = c0; c <= c1; c++) {
          List<Integer> list = buckets.get(r * bucketCols + c);
          if (list == null) {
            list = new ArrayList<>();
            buckets.set(r * bucketCols + c, list);
          }
          list.add(k);
        }
      }
    }
    for (int row = 0; row < fineRows; row++) {
      for (int word = 0; word < fineWordsPerRow; word++) {
        int index = row * fineWordsPerRow + word;
        long doubtful = exactMask[index] & ~fineMask[index];
        while (doubtful != 0L) {
          int bit = Long.numberOfTrailingZeros(doubtful);
          doubtful &= doubtful - 1;
          int col = word * 64 + bit;
          if (col >= fineCols) {
            continue;
          }
          List<Integer> near = buckets.get((row / bucket) * bucketCols + col / bucket);
          FloatPoint point =
              new FloatPoint(originX + (col + 0.5) * spacing, originY + (row + 0.5) * spacing);
          if (near == null || !holdsFillCentre(point, near, spacing)) {
            fineMask[index] |= 1L << bit;
            edgeMask[index] |= 1L << bit;
          }
        }
      }
    }
  }

  /**
   * Whether a sample point less than one spacing within the reach of an obstacle stands for fill:
   * when a point of the fill lies within half a diagonal of it (the samples then follow any passage
   * the fill keeps, even a line), or when it lies in a neck between two obstacles on opposite sides
   * that the zone filler closes and joins again ({@link #rejoins}).
   */
  private boolean holdsFillCentre(FloatPoint point, List<Integer> near, double spacing) {
    if (nearestFillPoint(point, near, spacing * Math.sqrt(0.5)) != null) {
      return true;
    }
    int first = -1;
    double firstMargin = Double.MAX_VALUE;
    FloatPoint firstNearest = null;
    FloatPoint[] nearest = new FloatPoint[near.size()];
    double[] margins = new double[near.size()];
    for (int i = 0; i < near.size(); i++) {
      int k = near.get(i);
      if (beyondBox(k, point, keepoutReaches.get(k) + spacing)) {
        margins[i] = Double.MAX_VALUE;
        continue;
      }
      nearest[i] = nearestOnConvex(keepoutCorners.get(k), point);
      margins[i] = nearest[i].distance(point) - keepoutReaches.get(k);
      if (margins[i] < firstMargin) {
        firstMargin = margins[i];
        first = i;
        firstNearest = nearest[i];
      }
    }
    if (first < 0 || firstMargin < -spacing) {
      return false;
    }
    double ax = firstNearest.x - point.x;
    double ay = firstNearest.y - point.y;
    if (ax == 0 && ay == 0) {
      return false;
    }
    double firstReach = keepoutReaches.get(near.get(first));
    for (int i = 0; i < near.size(); i++) {
      if (i == first || margins[i] >= spacing) {
        continue;
      }
      double bx = nearest[i].x - point.x;
      double by = nearest[i].y - point.y;
      if (ax * bx + ay * by < 0
          && firstNearest.distance(nearest[i]) < firstReach + keepoutReaches.get(near.get(i))
          && rejoins(near.get(first), near.get(i))) {
        return true;
      }
    }
    return false;
  }

  /**
   * The centre of fill nearest to the point, a point at least as far from every obstacle as its
   * reach, if it lies no further than limit: the point itself, its projection on the edge of an
   * obstacle it lies in, or a corner where the edges of two obstacles cross (the edge of an
   * obstacle is the side of its polygon pushed out by its reach, or the circle of that reach around
   * one of its corners). Null if there is none that close.
   */
  private FloatPoint nearestFillPoint(FloatPoint point, List<Integer> near, double limit) {
    List<Integer> close = new ArrayList<>();
    List<double[]> edges = new ArrayList<>();
    boolean inside = false;
    for (int k : near) {
      double reach = keepoutReaches.get(k);
      if (beyondBox(k, point, reach + limit)) {
        continue;
      }
      FloatPoint[] corners = keepoutCorners.get(k);
      FloatPoint nearest = nearestOnConvex(corners, point);
      double distance = nearest.distance(point);
      if (distance - reach >= limit) {
        continue;
      }
      close.add(k);
      if (distance - reach < -0.5) {
        inside = true;
      }
      if (distance <= 0) {
        continue;
      }
      boolean atCorner = false;
      for (FloatPoint corner : corners) {
        if (corner.distance(nearest) < 1.0) {
          atCorner = true;
          break;
        }
      }
      double nx = (point.x - nearest.x) / distance;
      double ny = (point.y - nearest.y) / distance;
      edges.add(
          atCorner
              ? new double[] {0, nearest.x, nearest.y, reach}
              : new double[] {1, nearest.x + nx * reach, nearest.y + ny * reach, -ny, nx});
    }
    if (!inside) {
      return point;
    }
    List<FloatPoint> candidates = new ArrayList<>();
    for (double[] edge : edges) {
      candidates.add(projectOnEdge(edge, point));
    }
    for (int i = 0; i < edges.size(); i++) {
      for (int j = i + 1; j < edges.size(); j++) {
        edgeCrossings(edges.get(i), edges.get(j), candidates);
      }
    }
    FloatPoint best = null;
    double bestDistance = limit;
    for (FloatPoint candidate : candidates) {
      double distance = candidate.distance(point);
      if (distance > bestDistance || !isFillCentre(candidate, close)) {
        continue;
      }
      best = candidate;
      bestDistance = distance;
    }
    return best;
  }

  /** Whether the point keeps the reach of every obstacle, to half a unit. */
  private boolean isFillCentre(FloatPoint point, List<Integer> obstacles) {
    for (int k : obstacles) {
      double reach = keepoutReaches.get(k);
      if (!beyondBox(k, point, reach)
          && nearestOnConvex(keepoutCorners.get(k), point).distance(point) < reach - 0.5) {
        return false;
      }
    }
    return true;
  }

  /** The point of an edge (a circle {0, x, y, r} or a line {1, x, y, dx, dy}) nearest to p. */
  private static FloatPoint projectOnEdge(double[] edge, FloatPoint p) {
    if (edge[0] == 0) {
      double dx = p.x - edge[1];
      double dy = p.y - edge[2];
      double length = Math.hypot(dx, dy);
      if (length <= 0) {
        return new FloatPoint(edge[1] + edge[3], edge[2]);
      }
      return new FloatPoint(edge[1] + dx / length * edge[3], edge[2] + dy / length * edge[3]);
    }
    double t = (p.x - edge[1]) * edge[3] + (p.y - edge[2]) * edge[4];
    return new FloatPoint(edge[1] + t * edge[3], edge[2] + t * edge[4]);
  }

  /** Adds the points where two edges cross (see {@link #projectOnEdge}). */
  private static void edgeCrossings(double[] a, double[] b, List<FloatPoint> result) {
    if (a[0] == 1 && b[0] == 1) {
      double denominator = a[3] * b[4] - a[4] * b[3];
      if (Math.abs(denominator) < 1e-12) {
        return;
      }
      double t = ((b[1] - a[1]) * b[4] - (b[2] - a[2]) * b[3]) / denominator;
      result.add(new FloatPoint(a[1] + t * a[3], a[2] + t * a[4]));
      return;
    }
    if (a[0] == 1) {
      edgeCrossings(b, a, result);
      return;
    }
    if (b[0] == 1) {
      // circle a, line b
      double fx = b[1] - a[1];
      double fy = b[2] - a[2];
      double along = fx * b[3] + fy * b[4];
      double square = along * along - (fx * fx + fy * fy - a[3] * a[3]);
      if (square < 0) {
        return;
      }
      double root = Math.sqrt(square);
      for (double t : new double[] {-along - root, -along + root}) {
        result.add(new FloatPoint(b[1] + t * b[3], b[2] + t * b[4]));
      }
      return;
    }
    double dx = b[1] - a[1];
    double dy = b[2] - a[2];
    double d = Math.hypot(dx, dy);
    if (d <= 0 || d > a[3] + b[3] || d < Math.abs(a[3] - b[3])) {
      return;
    }
    double along = (a[3] * a[3] - b[3] * b[3] + d * d) / (2 * d);
    double h = Math.sqrt(Math.max(0, a[3] * a[3] - along * along));
    double mx = a[1] + dx * along / d;
    double my = a[2] + dy * along / d;
    result.add(new FloatPoint(mx - dy * h / d, my + dx * h / d));
    result.add(new FloatPoint(mx + dy * h / d, my - dx * h / d));
  }

  /** A spoke that the fill keeps, from the centre of its pad, and the node of its pad. */
  private record KeptSpoke(FloatPoint start, FloatPoint end, double halfWidth, int node) {}

  private final List<KeptSpoke> keptSpokes = new ArrayList<>();

  /** The maximum error of the arcs of the zone filler of KiCad, at its default. */
  private static final double KICAD_MAX_ERROR_UM = 5.0;

  private double rejoinWidth;
  private double rejoinShrink;
  private double arcError;
  private final Map<Long, Boolean> rejoined = new HashMap<>();

  /**
   * Whether the zone filler of KiCad joins again the two sides of a neck between two obstacles that
   * its shrinking by half the minimum width closes. It joins two shrunk pieces whose corners lie
   * closer than the minimum width ({@code connect_nearby_polys}). The pieces end where the outlines
   * of the two obstacles, grown by their reach, cross: these outlines are polygons, the arcs of
   * which the filler cuts into sides as long as its maximum error allows, the sides of a circle
   * centred on the axes and the diagonals. Two flat sides facing each other cross far apart, a
   * corner in front of a side close together: the same overlap is joined or not.
   */
  private boolean rejoins(int a, int b) {
    long key = a < b ? ((long) a << 32) | b : ((long) b << 32) | a;
    Boolean known = rejoined.get(key);
    if (known != null) {
      return known;
    }
    List<FloatPoint> crossings =
        outlineCrossings(
            filledOutline(keepoutCorners.get(a), keepoutReaches.get(a)),
            filledOutline(keepoutCorners.get(b), keepoutReaches.get(b)));
    // a crossing inside a third obstacle is no end of the neck: the obstacle goes on there (the
    // next segment of a track, the pad a track leaves)
    double spacing = (double) cellSize / FINE;
    crossings.removeIf(
        crossing -> {
          int col = (int) Math.floor((crossing.x - originX) / spacing);
          int row = (int) Math.floor((crossing.y - originY) / spacing);
          if (buckets == null || col < 0 || row < 0 || col >= fineCols || row >= fineRows) {
            return false;
          }
          List<Integer> around =
              buckets.get((row / KEEPOUT_BUCKET) * bucketCols + col / KEEPOUT_BUCKET);
          if (around == null) {
            return false;
          }
          for (int k : around) {
            if (k != a
                && k != b
                && nearestOnConvex(keepoutCorners.get(k), crossing).distance(crossing)
                    < keepoutReaches.get(k) - 0.5) {
              return true;
            }
          }
          return false;
        });
    double widest = 0;
    for (int i = 0; i < crossings.size(); i++) {
      for (int j = i + 1; j < crossings.size(); j++) {
        widest = Math.max(widest, crossings.get(i).distance(crossings.get(j)));
      }
    }
    boolean result = crossings.size() >= 2 && widest < rejoinWidth;
    rejoined.put(key, result);
    return result;
  }

  /**
   * The outline of an obstacle grown by its reach as the zone filler of KiCad draws it, a convex
   * polygon: around each corner, the polygon of a circle as wide as the clearance hole, with as
   * many sides as its maximum error asks for, rounded up to a multiple of 8, its sides centred on
   * the axes of the shape, pushed out by the shrinking of the fill.
   */
  private FloatPoint[] filledOutline(FloatPoint[] corners, double reach) {
    double hole = Math.max(reach - rejoinShrink, 1.0);
    double increment = 2.0 * Math.acos(Math.max(-1.0, 1.0 - arcError / hole));
    increment = Math.min(Math.PI / 4.0, increment);
    int sides = Math.max(2, (int) Math.round(2.0 * Math.PI / increment));
    sides = (sides + 7) / 8 * 8;
    double vertexRadius = reach / Math.cos(Math.PI / sides);
    // the sides of the arcs are centred on the axes of the shape: the axes of the board for a
    // circle, the direction of a track for its round ends, of a side of a pad for its corners
    double base =
        corners.length > 1
            ? Math.atan2(corners[1].y - corners[0].y, corners[1].x - corners[0].x)
            : 0;
    List<FloatPoint> points = new ArrayList<>(corners.length * sides);
    for (FloatPoint corner : corners) {
      for (int k = 0; k < sides; k++) {
        double angle = base + (k + 0.5) * 2.0 * Math.PI / sides;
        points.add(
            new FloatPoint(
                corner.x + vertexRadius * Math.cos(angle),
                corner.y + vertexRadius * Math.sin(angle)));
      }
    }
    return convexHull(points);
  }

  /** The convex hull of the points, counter-clockwise (monotone chain). */
  private static FloatPoint[] convexHull(List<FloatPoint> points) {
    List<FloatPoint> sorted = new ArrayList<>(points);
    sorted.sort((p, q) -> p.x != q.x ? Double.compare(p.x, q.x) : Double.compare(p.y, q.y));
    int n = sorted.size();
    FloatPoint[] hull = new FloatPoint[2 * n];
    int k = 0;
    for (int i = 0; i < n; i++) {
      while (k >= 2 && cross(hull[k - 2], hull[k - 1], sorted.get(i)) <= 0) {
        k--;
      }
      hull[k++] = sorted.get(i);
    }
    for (int i = n - 2, lower = k + 1; i >= 0; i--) {
      while (k >= lower && cross(hull[k - 2], hull[k - 1], sorted.get(i)) <= 0) {
        k--;
      }
      hull[k++] = sorted.get(i);
    }
    return Arrays.copyOf(hull, Math.max(0, k - 1));
  }

  /** The points where the outlines of two convex polygons cross. */
  private static List<FloatPoint> outlineCrossings(FloatPoint[] first, FloatPoint[] second) {
    List<FloatPoint> result = new ArrayList<>();
    for (int i = 0; i < first.length; i++) {
      FloatPoint a = first[i];
      FloatPoint b = first[(i + 1) % first.length];
      for (int j = 0; j < second.length; j++) {
        FloatPoint c = second[j];
        FloatPoint d = second[(j + 1) % second.length];
        double denominator = (b.x - a.x) * (d.y - c.y) - (b.y - a.y) * (d.x - c.x);
        if (denominator == 0) {
          continue;
        }
        double t = ((c.x - a.x) * (d.y - c.y) - (c.y - a.y) * (d.x - c.x)) / denominator;
        double u = ((c.x - a.x) * (b.y - a.y) - (c.y - a.y) * (b.x - a.x)) / denominator;
        if (t >= 0 && t <= 1 && u >= 0 && u <= 1) {
          result.add(new FloatPoint(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y)));
        }
      }
    }
    return result;
  }

  /** Whether the point lies at least as far as the distance from the box of the obstacle. */
  private boolean beyondBox(int k, FloatPoint p, double distance) {
    double[] box = keepoutBoxes.get(k);
    double dx = Math.max(0, Math.max(box[0] - p.x, p.x - box[2]));
    double dy = Math.max(0, Math.max(box[1] - p.y, p.y - box[3]));
    return dx * dx + dy * dy >= distance * distance;
  }

  /**
   * The point of the convex polygon (a segment with two corners, a point with one) nearest to p.
   */
  private static FloatPoint nearestOnConvex(FloatPoint[] corners, FloatPoint p) {
    if (corners.length == 1) {
      return corners[0];
    }
    if (corners.length > 2) {
      boolean inside = true;
      double sign = 0;
      for (int i = 0; i < corners.length && inside; i++) {
        FloatPoint a = corners[i];
        FloatPoint b = corners[(i + 1) % corners.length];
        double cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x);
        if (cross != 0) {
          if (sign == 0) {
            sign = Math.signum(cross);
          } else if (Math.signum(cross) != sign) {
            inside = false;
          }
        }
      }
      if (inside) {
        return p;
      }
    }
    FloatPoint best = corners[0];
    double bestDistance = Double.MAX_VALUE;
    int sides = corners.length > 2 ? corners.length : 1;
    for (int i = 0; i < sides; i++) {
      FloatPoint a = corners[i];
      FloatPoint b = corners[(i + 1) % corners.length];
      double dx = b.x - a.x;
      double dy = b.y - a.y;
      double lengthSquare = dx * dx + dy * dy;
      double t = lengthSquare > 0 ? ((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSquare : 0;
      t = Math.max(0, Math.min(1, t));
      FloatPoint q = new FloatPoint(a.x + t * dx, a.y + t * dy);
      double distance = q.distance(p);
      if (distance < bestDistance) {
        bestDistance = distance;
        best = q;
      }
    }
    return best;
  }

  /**
   * For a sample point at the edge of the fill ({@link #edgeMask}), the point of the fill next to
   * it: the sample point moved out of the obstacle it lies in, to the exact distance of that
   * obstacle; null if another obstacle keeps the fill from there, or if the point is not such a
   * sample.
   */
  private FloatPoint exactFillPoint(int fineRow, int fineCol) {
    if (buckets == null
        || (edgeMask[fineRow * fineWordsPerRow + (fineCol >> 6)] & (1L << (fineCol & 63))) == 0L) {
      return null;
    }
    List<Integer> near =
        buckets.get((fineRow / KEEPOUT_BUCKET) * bucketCols + fineCol / KEEPOUT_BUCKET);
    if (near == null) {
      return null;
    }
    double spacing = (double) cellSize / FINE;
    FloatPoint sample =
        new FloatPoint(originX + (fineCol + 0.5) * spacing, originY + (fineRow + 0.5) * spacing);
    return nearestFillPoint(sample, near, 2.0 * spacing);
  }

  private boolean isFineSet(int row, int col) {
    return (fineMask[row * fineWordsPerRow + (col >> 6)] & (1L << (col & 63))) != 0L;
  }

  /** Marks as free of fill the cells whose sample points all are. */
  private void foldFineMask() {
    for (int row = 0; row < rows; row++) {
      for (int word = 0; word < fineWordsPerRow; word++) {
        long all = ~0L;
        for (int k = 0; k < FINE; k++) {
          all &= fineMask[(FINE * row + k) * fineWordsPerRow + word];
        }
        if (all == 0L) {
          continue;
        }
        for (int col = word * 64 / FINE; col < (word + 1) * 64 / FINE && col < cols; col++) {
          long cell = ((1L << FINE) - 1) << ((col * FINE) & 63);
          if ((all & cell) == cell) {
            setBit(obstacleMask, row, col);
          }
        }
      }
    }
  }

  /**
   * Marks as free of fill the sample points that are closer than distance to the copper of a
   * foreign item on the layer: to the centre line of a trace less its half width, to the shapes of
   * any other item.
   */
  private void rasterizeForeignItem(Item item, int layer, double distance) {
    if (item instanceof PolylineTrace trace) {
      double reach = trace.getHalfWidth() + distance;
      Point[] corners = trace.polyline().corners();
      for (int i = 0; i < corners.length - 1; i++) {
        rasterizeSegment(corners[i].toFloat(), corners[i + 1].toFloat(), reach);
      }
      return;
    }
    if (item instanceof DrillItem drillItem) {
      rasterizeCopper(drillItem, layer, distance, null);
      return;
    }
    for (int i = 0; i < item.tileShapeCount(); i++) {
      if (item.shapeLayer(i) == layer && item.getTileShape(i) != null) {
        rasterizeKeepout(item.getTileShape(i), distance);
      }
    }
  }

  /**
   * Marks as free of fill the sample points that are closer than distance to the pad of the item on
   * the layer, if that pad is round: as a circle, not as the octagon that stands for it in the
   * search tree and reaches further out at its corners. Returns false for any other pad.
   */
  private boolean rasterizeRoundPad(DrillItem drillItem, int layer, double distance) {
    if (drillItem.getShapeOnLayer(layer) instanceof Circle circle) {
      rasterizeConvex(new FloatPoint[] {circle.center.toFloat()}, circle.radius + distance);
      return true;
    }
    return false;
  }

  /**
   * The clearance between two classes as the design states it, without the safety margin that the
   * router adds to it ({@link app.freerouting.rules.ClearanceMatrix#clearance_safety_margin}): the
   * zone filler keeps exactly the design clearance.
   */
  private static double fillClearance(BasicBoard board, int class1, int class2, int layer) {
    if (board.rules == null || board.rules.clearanceMatrix == null) {
      return 0;
    }
    return board.rules.clearanceMatrix.getValue(class1, class2, layer, false);
  }

  /**
   * Marks the keepout of a hole without copper that KiCad exports: a circle as wide as the drill
   * plus twice the hole clearance of the board, for a pad whose drill swallows its copper
   * (specctra_export.cpp, {@code isRoundKeepout}). The zone filler does not flash such a hole
   * ({@code PAD::FlashLayer}) and keeps from it only the hole clearance (zone_filler.cpp, {@code
   * knockoutPadClearance}): the circle itself. A hole with copper is exported as a pad and keeps
   * the clearance of the zone as any pad does. Returns false for any other item.
   */
  private boolean rasterizeHoleKeepout(Item item, ConductionArea ca, double slack) {
    if (item.getClass() != ObstacleArea.class
        || ((ObstacleArea) item).getComponentId() <= 0
        || item.netCount() != 0
        || !(((ObstacleArea) item).getArea() instanceof Circle circle)) {
      return false;
    }
    rasterizeConvex(
        new FloatPoint[] {circle.center.toFloat()},
        circle.radius + ca.getFillMinWidth() / 2.0 - slack);
    return true;
  }

  /**
   * Marks as free of fill the sample points closer than distance to the copper of a pad or a via on
   * the layer: a circle, an oval (a segment with round ends), its own convex shape, or else the
   * octagon that stands for it in the search tree, or {@code fallback}.
   */
  private void rasterizeCopper(
      DrillItem drillItem, int layer, double distance, TileShape fallback) {
    if (rasterizeRoundPad(drillItem, layer, distance)) {
      return;
    }
    if (drillItem instanceof Pin pin && pin.isOnLayer(layer)) {
      app.freerouting.core.library.PadOval oval = pin.getPlacedOval(layer - pin.firstLayer());
      if (oval != null) {
        FloatPoint[] ends =
            oval.start().distance(oval.end()) > 0
                ? new FloatPoint[] {oval.start(), oval.end()}
                : new FloatPoint[] {oval.start()};
        rasterizeConvex(ends, oval.radius() + distance);
        return;
      }
    }
    TileShape copper = copperShape(drillItem, layer);
    if (copper == null) {
      copper = fallback;
    }
    if (copper != null) {
      rasterizeKeepout(copper, distance);
    }
  }

  /**
   * The copper of a pad or a via on the layer as a convex shape: its own shape when it is one (a
   * rectangle turned by any angle stays a rectangle), else the shape that stands for it in the
   * search tree, an octagon around it. Null if it has none on the layer.
   */
  private TileShape copperShape(DrillItem drillItem, int layer) {
    if (!drillItem.isOnLayer(layer)) {
      return null;
    }
    if (drillItem.getShapeOnLayer(layer) instanceof TileShape tile && !tile.isEmpty()) {
      return tile;
    }
    return drillItem.getTileShapeOnLayer(layer);
  }

  /**
   * Distance from {@code point} to the exact copper of {@code drillItem} on {@code layer} (circle,
   * oval, or convex shape), matching {@link #rasterizeCopper}.
   */
  private double copperDistance(
      DrillItem drillItem, int layer, FloatPoint point, TileShape fallback) {
    if (drillItem.getShapeOnLayer(layer) instanceof Circle circle) {
      return Math.max(0.0, circle.center.toFloat().distance(point) - circle.radius);
    }
    if (drillItem instanceof Pin pin && pin.isOnLayer(layer)) {
      app.freerouting.core.library.PadOval oval = pin.getPlacedOval(layer - pin.firstLayer());
      if (oval != null) {
        return Math.max(0.0, pointSegmentDistance(point, oval.start(), oval.end()) - oval.radius());
      }
    }
    TileShape copper = copperShape(drillItem, layer);
    if (copper == null) {
      copper = fallback;
    }
    return copper != null ? copper.distance(point) : Double.MAX_VALUE;
  }

  /**
   * Whether the copper of {@code drillItem} on {@code layer} touches {@code kept} (within {@code
   * kept.halfWidth()} of its centre line).
   */
  private boolean drillItemTouchesSpoke(DrillItem drillItem, int layer, KeptSpoke kept) {
    if (drillItem.getShapeOnLayer(layer) instanceof Circle circle) {
      return pointSegmentDistance(circle.center.toFloat(), kept.start(), kept.end())
          <= circle.radius + kept.halfWidth();
    }
    TileShape copper = copperShape(drillItem, layer);
    if (copper != null) {
      FloatPoint[] corners = copper.cornerApproxArr();
      if (corners != null && corners.length > 0) {
        return segmentPolygonDistance(kept.start(), kept.end(), corners) <= kept.halfWidth();
      }
    }
    return pointSegmentDistance(drillItem.getCenter().toFloat(), kept.start(), kept.end())
        <= kept.halfWidth();
  }

  /** Minimum distance between segment {@code (a, b)} and the convex polygon {@code corners}. */
  private static double segmentPolygonDistance(FloatPoint a, FloatPoint b, FloatPoint[] corners) {
    if (nearestOnConvex(corners, a).distance(a) == 0
        || nearestOnConvex(corners, b).distance(b) == 0) {
      return 0;
    }
    for (int i = 0; i < corners.length; i++) {
      FloatPoint p = corners[i];
      FloatPoint q = corners[(i + 1) % corners.length];
      if (segmentsIntersect(a, b, p, q)) {
        return 0;
      }
    }
    double best =
        Math.min(nearestOnConvex(corners, a).distance(a), nearestOnConvex(corners, b).distance(b));
    for (FloatPoint corner : corners) {
      best = Math.min(best, pointSegmentDistance(corner, a, b));
    }
    return best;
  }

  private static boolean segmentsIntersect(FloatPoint a, FloatPoint b, FloatPoint c, FloatPoint d) {
    double abx = b.x - a.x;
    double aby = b.y - a.y;
    double cdx = d.x - c.x;
    double cdy = d.y - c.y;
    double denom = abx * cdy - aby * cdx;
    if (Math.abs(denom) < 1e-12) {
      return false;
    }
    double acx = c.x - a.x;
    double acy = c.y - a.y;
    double t = (acx * cdy - acy * cdx) / denom;
    double u = (acx * aby - acy * abx) / denom;
    return t >= 0 && t <= 1 && u >= 0 && u <= 1;
  }

  /**
   * Sample points at {@code minWidth / 2} outside the exact copper perimeter of a solid pad, used
   * when no coarse grid cell near the pad was already unioned.
   */
  private List<FloatPoint> solidPadPerimeterSamples(
      Pin pin, int layer, TileShape fallback, double minWidth) {
    List<FloatPoint> samples = new ArrayList<>();
    double offset = minWidth / 2.0;
    if (pin.getShapeOnLayer(layer) instanceof Circle circle) {
      sampleArc(samples, circle.center.toFloat(), circle.radius + offset, 0, 2.0 * Math.PI, 32);
      return samples;
    }
    if (pin.isOnLayer(layer)) {
      app.freerouting.core.library.PadOval oval = pin.getPlacedOval(layer - pin.firstLayer());
      if (oval != null) {
        double reach = oval.radius() + offset;
        double dx = oval.end().x - oval.start().x;
        double dy = oval.end().y - oval.start().y;
        double length = Math.hypot(dx, dy);
        if (length <= 0) {
          sampleArc(samples, oval.start(), reach, 0, 2.0 * Math.PI, 32);
          return samples;
        }
        double nx = -dy / length;
        double ny = dx / length;
        double step = Math.max(offset, 1.0);
        int sideCount = Math.max(1, (int) Math.ceil(length / step));
        for (int k = 0; k <= sideCount; k++) {
          double t = (double) k / sideCount;
          double px = oval.start().x + t * dx;
          double py = oval.start().y + t * dy;
          samples.add(new FloatPoint(px + nx * reach, py + ny * reach));
          samples.add(new FloatPoint(px - nx * reach, py - ny * reach));
        }
        double baseAngle = Math.atan2(dy, dx);
        sampleArc(samples, oval.end(), reach, baseAngle - Math.PI / 2.0, Math.PI, 16);
        sampleArc(samples, oval.start(), reach, baseAngle + Math.PI / 2.0, Math.PI, 16);
        return samples;
      }
    }
    TileShape copper = copperShape(pin, layer);
    if (copper == null) {
      copper = fallback;
    }
    FloatPoint[] corners = copper != null ? copper.cornerApproxArr() : null;
    if (corners == null || corners.length < 2) {
      return samples;
    }
    FloatPoint inside = copper.centreOfGravity();
    double perimeter = 0;
    for (int i = 0; i < corners.length; i++) {
      perimeter += corners[i].distance(corners[(i + 1) % corners.length]);
    }
    double step = Math.max(Math.max(offset, perimeter / 64.0), 1.0);
    for (int i = 0; i < corners.length; i++) {
      FloatPoint from = corners[i];
      FloatPoint to = corners[(i + 1) % corners.length];
      double length = from.distance(to);
      if (length <= 0) {
        continue;
      }
      double outX = -(to.y - from.y) / length;
      double outY = (to.x - from.x) / length;
      if (outX * (inside.x - from.x) + outY * (inside.y - from.y) > 0) {
        outX = -outX;
        outY = -outY;
      }
      int count = (int) Math.ceil(length / step);
      for (int k = 0; k <= count; k++) {
        double t = (double) k / count;
        samples.add(
            new FloatPoint(
                from.x + t * (to.x - from.x) + outX * offset,
                from.y + t * (to.y - from.y) + outY * offset));
      }
    }
    return samples;
  }

  private static void sampleArc(
      List<FloatPoint> samples,
      FloatPoint center,
      double radius,
      double startAngle,
      double sweepAngle,
      int steps) {
    for (int k = 0; k < steps; k++) {
      double angle = startAngle + (sweepAngle * k) / steps;
      samples.add(
          new FloatPoint(center.x + radius * Math.cos(angle), center.y + radius * Math.sin(angle)));
    }
  }

  /** Marks as free of fill the sample points that are closer than distance to the board edge. */
  private void rasterizeOutline(BoardOutline outline, double distance) {
    for (int i = 0; i < outline.shapeCount(); i++) {
      FloatPoint[] corners = outline.getShape(i).cornerApproxArr();
      if (corners == null) {
        continue;
      }
      for (int k = 0; k < corners.length; k++) {
        rasterizeSegment(corners[k], corners[(k + 1) % corners.length], distance);
      }
    }
  }

  /**
   * Marks as free of fill the sample points that are closer than reach to the segment, row by row:
   * what a row cuts out of the two discs around the ends and of the band between them.
   */
  private void rasterizeSegment(FloatPoint from, FloatPoint to, double reach) {
    rasterizeConvex(new FloatPoint[] {from, to}, reach);
  }

  /** Marks as free of fill the sample points that are closer to the shape than distance. */
  private void rasterizeKeepout(TileShape shape, double distance) {
    FloatPoint[] corners = shape.cornerApproxArr();
    if (corners == null || corners.length == 0) {
      return;
    }
    rasterizeConvex(corners, distance);
  }

  /**
   * Marks as free of fill the sample points that are closer than reach to the convex polygon with
   * these corners (a segment with two, a point with one), row by row. The points within reach of a
   * convex shape form a convex shape, of which a row cuts one span: from the leftmost to the
   * rightmost point that the row cuts out of the surroundings of the sides.
   */
  private void rasterizeConvex(FloatPoint[] corners, double reach) {
    double spacing = (double) cellSize / FINE;
    rasterizeConvex(corners, Math.max(0.0, reach - spacing), fineMask);
    rasterizeConvex(corners, reach, exactMask);
    keepoutCorners.add(corners);
    keepoutReaches.add(reach);
    double[] box = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
    for (FloatPoint corner : corners) {
      box[0] = Math.min(box[0], corner.x);
      box[1] = Math.min(box[1], corner.y);
      box[2] = Math.max(box[2], corner.x);
      box[3] = Math.max(box[3], corner.y);
    }
    keepoutBoxes.add(box);
  }

  /** Sets in the mask the sample points closer than reach to the convex polygon, or inside it. */
  private void rasterizeConvex(FloatPoint[] corners, double reach, long[] mask) {
    double fine = (double) cellSize / FINE;
    double minY = Double.MAX_VALUE;
    double maxY = -Double.MAX_VALUE;
    for (FloatPoint corner : corners) {
      minY = Math.min(minY, corner.y);
      maxY = Math.max(maxY, corner.y);
    }
    int startRow = Math.max(0, (int) Math.floor((minY - reach - originY) / fine));
    int endRow = Math.min(fineRows - 1, (int) Math.floor((maxY + reach - originY) / fine));
    int sides = corners.length > 2 ? corners.length : corners.length - 1;
    // the corners of the band around each side
    double[][] bandX = new double[Math.max(sides, 0)][4];
    double[][] bandY = new double[Math.max(sides, 0)][4];
    boolean[] hasBand = new boolean[Math.max(sides, 0)];
    for (int i = 0; i < sides; i++) {
      FloatPoint from = corners[i];
      FloatPoint to = corners[(i + 1) % corners.length];
      double dx = to.x - from.x;
      double dy = to.y - from.y;
      double length = Math.hypot(dx, dy);
      if (length <= 0) {
        continue;
      }
      hasBand[i] = true;
      double offsetX = -dy / length * reach;
      double offsetY = dx / length * reach;
      bandX[i][0] = from.x + offsetX;
      bandY[i][0] = from.y + offsetY;
      bandX[i][1] = to.x + offsetX;
      bandY[i][1] = to.y + offsetY;
      bandX[i][2] = to.x - offsetX;
      bandY[i][2] = to.y - offsetY;
      bandX[i][3] = from.x - offsetX;
      bandY[i][3] = from.y - offsetY;
    }
    for (int row = startRow; row <= endRow; row++) {
      double y = originY + (row + 0.5) * fine;
      double low = Double.MAX_VALUE;
      double high = -Double.MAX_VALUE;
      for (FloatPoint corner : corners) {
        double offset = y - corner.y;
        if (Math.abs(offset) < reach) {
          double halfChord = Math.sqrt(reach * reach - offset * offset);
          low = Math.min(low, corner.x - halfChord);
          high = Math.max(high, corner.x + halfChord);
        }
      }
      for (int i = 0; i < sides; i++) {
        if (!hasBand[i]) {
          continue;
        }
        for (int k = 0; k < 4; k++) {
          double y1 = bandY[i][k];
          double y2 = bandY[i][(k + 1) % 4];
          if ((y1 - y) * (y2 - y) <= 0 && y1 != y2) {
            double x = bandX[i][k] + (y - y1) * (bandX[i][(k + 1) % 4] - bandX[i][k]) / (y2 - y1);
            low = Math.min(low, x);
            high = Math.max(high, x);
          }
        }
      }
      if (low < high) {
        setFineSpan(
            mask,
            row,
            (int) Math.ceil((low - originX) / fine - 0.5),
            (int) Math.floor((high - originX) / fine - 0.5));
      }
    }
  }

  /**
   * Whether two spokes that end in each other are joined by fill. Of each spoke, foreign copper
   * must leave a strip as wide as the minimum width of the fill from the edge of its pad to the
   * point where the two strips cross, or to the middle between the pads when the spokes face each
   * other. The strips are tried in the middle and along each side of their spokes.
   */
  private static boolean spokesMeet(
      PadPlaneConnection.Spoke own,
      PadPlaneConnection.Spoke their,
      double minWidth,
      List<TileShape> foreignShapes,
      List<double[]> foreignClearances) {
    if (facingStripsMeet(own, their, minWidth, foreignShapes, foreignClearances)) {
      return true;
    }
    double[] ownOffsets = stripOffsets(own.halfWidth(), minWidth);
    double[] theirOffsets = stripOffsets(their.halfWidth(), minWidth);
    for (double ownOffset : ownOffsets) {
      FloatPoint[] a = shifted(own, ownOffset);
      for (double theirOffset : theirOffsets) {
        FloatPoint[] b = shifted(their, theirOffset);
        double dx = a[1].x - a[0].x;
        double dy = a[1].y - a[0].y;
        double ex = b[1].x - b[0].x;
        double ey = b[1].y - b[0].y;
        double denominator = dx * ey - dy * ex;
        FloatPoint meet;
        if (Math.abs(denominator) > 1e-6 * Math.hypot(dx, dy) * Math.hypot(ex, ey)) {
          double qx = b[0].x - a[0].x;
          double qy = b[0].y - a[0].y;
          double t = (qx * ey - qy * ex) / denominator;
          double u = (qx * dy - qy * dx) / denominator;
          if (t > 1 || u > 1) {
            continue;
          }
          // a crossing under a pad: the strips already touch at the edges of the pads
          t = Math.max(0, t);
          meet = new FloatPoint(a[0].x + t * dx, a[0].y + t * dy);
        } else {
          meet = new FloatPoint((a[0].x + b[0].x) / 2.0, (a[0].y + b[0].y) / 2.0);
          double length = Math.hypot(dx, dy);
          double across =
              length > 0 ? Math.abs((meet.x - a[0].x) * dy - (meet.y - a[0].y) * dx) / length : 0;
          if (across > 1.0) {
            // parallel strips that are not on one line
            continue;
          }
        }
        if (isFree(a[0], meet, 0, foreignShapes, foreignClearances)
            && isFree(b[0], meet, 0, foreignShapes, foreignClearances)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Whether two spokes that face each other, on lines a little apart (pads not quite aligned), are
   * joined by fill: their copper overlaps over a band at least as wide as the minimum width, and
   * foreign copper leaves a strip in the middle of that band from each pad to the middle between
   * them.
   */
  private static boolean facingStripsMeet(
      PadPlaneConnection.Spoke own,
      PadPlaneConnection.Spoke their,
      double minWidth,
      List<TileShape> foreignShapes,
      List<double[]> foreignClearances) {
    double dx = own.endX() - own.startX();
    double dy = own.endY() - own.startY();
    double ex = their.endX() - their.startX();
    double ey = their.endY() - their.startY();
    double ownLength = Math.hypot(dx, dy);
    double theirLength = Math.hypot(ex, ey);
    if (ownLength <= 0 || theirLength <= 0) {
      return false;
    }
    double cross = (dx * ey - dy * ex) / (ownLength * theirLength);
    double dot = (dx * ex + dy * ey) / (ownLength * theirLength);
    if (Math.abs(cross) > 1e-6 || dot >= 0) {
      return false;
    }
    // where the centre line of their spoke lies across ours
    double across =
        ((their.startX() - own.startX()) * -dy + (their.startY() - own.startY()) * dx) / ownLength;
    double ownSide = own.halfWidth() - minWidth / 2.0;
    double theirSide = their.halfWidth() - minWidth / 2.0;
    double low = Math.max(-ownSide, across - theirSide);
    double high = Math.min(ownSide, across + theirSide);
    if (low > high) {
      return false;
    }
    double middle = Math.max(low, Math.min(high, across / 2.0));
    FloatPoint[] a = shifted(own, middle);
    FloatPoint[] b = shifted(their, across - middle);
    FloatPoint meet = new FloatPoint((a[0].x + b[0].x) / 2.0, (a[0].y + b[0].y) / 2.0);
    return isFree(a[0], meet, 0, foreignShapes, foreignClearances)
        && isFree(b[0], meet, 0, foreignShapes, foreignClearances);
  }

  /** The positions of a strip as wide as the minimum width across a spoke: middle, both sides. */
  private static double[] stripOffsets(double halfWidth, double minWidth) {
    double side = Math.max(0, halfWidth - minWidth / 2.0);
    return side > 0 ? new double[] {0, side, -side} : new double[] {0};
  }

  /** The centre line of a spoke from the edge of the pad to its end, moved sideways by offset. */
  private static FloatPoint[] shifted(PadPlaneConnection.Spoke spoke, double offset) {
    double dx = spoke.endX() - spoke.startX();
    double dy = spoke.endY() - spoke.startY();
    double length = Math.hypot(dx, dy);
    double shiftX = length > 0 ? -dy / length * offset : 0;
    double shiftY = length > 0 ? dx / length * offset : 0;
    return new FloatPoint[] {
      new FloatPoint(spoke.startX() + shiftX, spoke.startY() + shiftY),
      new FloatPoint(spoke.endX() + shiftX, spoke.endY() + shiftY)
    };
  }

  /** The spokes from the centre of the pad instead of its edge, as the fill draws them. */
  private static PadPlaneConnection.Spoke[] wholeSpokes(
      Pin pin, PadPlaneConnection.Spoke[] fromEdge) {
    PadPlaneConnection connection = pin.getPlaneConnection();
    PadPlaneConnection.Spoke[] result = new PadPlaneConnection.Spoke[fromEdge.length];
    for (int i = 0; i < fromEdge.length; i++) {
      result[i] =
          new PadPlaneConnection.Spoke(
              connection.centerX(),
              connection.centerY(),
              fromEdge[i].endX(),
              fromEdge[i].endY(),
              fromEdge[i].halfWidth());
    }
    return result;
  }

  /** Whether the point lies in the rectangle of the spoke, with a tolerance of one unit. */
  private static boolean isInSpoke(PadPlaneConnection.Spoke spoke, double x, double y) {
    double dx = spoke.endX() - spoke.startX();
    double dy = spoke.endY() - spoke.startY();
    double length = Math.hypot(dx, dy);
    if (length <= 0) {
      return false;
    }
    double along = ((x - spoke.startX()) * dx + (y - spoke.startY()) * dy) / length;
    double across = Math.abs((x - spoke.startX()) * dy - (y - spoke.startY()) * dx) / length;
    return along >= -1.0 && along <= length + 1.0 && across <= spoke.halfWidth() + 1.0;
  }

  /**
   * The share of the minimum width by which the zone filler of KiCad 10.0.8 is more lenient than
   * the exact distance (clearance plus half the minimum width) when it decides whether the far end
   * of a spoke lies in fill: measured with a via in front of a spoke, moved in steps of 10 um. The
   * filler tests the end against a fill of its own, shrunk by half the minimum width and grown
   * back. It only says whether a spoke is kept: the pieces of the fill are told apart without it
   * ({@link #pruneSlack}). A spoke itself is cut exactly.
   */
  private static final double SPOKE_END_LENIENCY = 0.06;

  /**
   * By how much the zone filler of KiCad 10.0.8 keeps fill closer to copper than the clearance plus
   * half the minimum width, when it removes the parts of the fill narrower than the minimum width:
   * it shrinks the fill by half the minimum width less 1 um (zone_filler.cpp, {@code epsilon}), so
   * that a neck exactly as wide as the minimum width is kept, and it cuts the clearance holes 0.5
   * um wider than the clearance ({@code ExtraClearance} of the advanced configuration). That is
   * all: a neck narrower than the minimum width less 2 um is gone, whatever the minimum width,
   * unless the filler joins the two sides of the neck again ({@link #rejoins}).
   */
  private static double pruneSlack(BasicBoard board) {
    return board.communication.getResolution(Unit.UM) * (1.0 - 0.5);
  }

  /**
   * Whether foreign copper leaves a part of the spoke between two points of its centre line that
   * the fill keeps: a strip as wide as the minimum width of the fill, whose centre line stays at
   * the clearance of the fill plus half the minimum width from any foreign copper. Three straight
   * strips are tried first: in the middle of the spoke and along each side. Foreign copper that
   * cuts a corner of the spoke can leave a strip that moves from one side to the other, or that
   * joins the fill beside the spoke: the centre line is then searched among the points of a small
   * grid over the spoke.
   */
  private static boolean isStripFree(
      FloatPoint start,
      FloatPoint end,
      double halfWidth,
      double minWidth,
      TileShape padShape,
      double gap,
      List<TileShape> foreignShapes,
      List<double[]> foreignClearances) {
    if (foreignShapes.isEmpty()) {
      return true;
    }
    double length = start.distance(end);
    for (double offset : stripOffsets(halfWidth, minWidth)) {
      double shiftX = length > 0 ? -(end.y - start.y) / length * offset : 0;
      double shiftY = length > 0 ? (end.x - start.x) / length * offset : 0;
      FloatPoint from = new FloatPoint(start.x + shiftX, start.y + shiftY);
      FloatPoint to = new FloatPoint(end.x + shiftX, end.y + shiftY);
      if (isFree(from, to, 0, foreignShapes, foreignClearances)) {
        return true;
      }
    }
    double side = halfWidth - minWidth / 2.0;
    if (side < 0 || length <= 0 || minWidth <= 0 || padShape == null) {
      return false;
    }
    // Points every eighth of the minimum width, as centres of a disc of that width. Within the
    // spoke the disc must stay between its sides; past the relief of the pad it is a disc of the
    // fill around the spoke. The spoke holds if such discs lead from the edge of the pad into the
    // fill.
    double step = minWidth / 8.0;
    int half = (int) Math.ceil((side + minWidth / 2.0) / step);
    int across = 2 * half + 1;
    int along = (int) Math.ceil((length + minWidth / 2.0) / step) + 1;
    double alongX = (end.x - start.x) / length;
    double alongY = (end.y - start.y) / length;
    double fillDistance = gap + minWidth / 2.0 - 1.0;
    // only the foreign copper that can reach one of these points
    FloatPoint farEnd =
        new FloatPoint(
            start.x + alongX * (along - 1) * step, start.y + alongY * (along - 1) * step);
    List<TileShape> nearShapes = new ArrayList<>();
    List<double[]> nearClearances = new ArrayList<>();
    for (int i = 0; i < foreignShapes.size(); i++) {
      if (distance(start, farEnd, foreignShapes.get(i))
          < foreignClearances.get(i)[0] + half * step) {
        nearShapes.add(foreignShapes.get(i));
        nearClearances.add(foreignClearances.get(i));
      }
    }
    boolean[] reached = new boolean[across];
    for (int m = 0; m < along; m++) {
      double distance = m * step;
      boolean[] free = new boolean[across];
      boolean[] inFill = new boolean[across];
      for (int n = 0; n < across; n++) {
        double offset = (n - half) * step;
        FloatPoint point =
            new FloatPoint(
                start.x + alongX * distance - alongY * offset,
                start.y + alongY * distance + alongX * offset);
        inFill[n] = padShape.distance(point) >= fillDistance;
        free[n] =
            (inFill[n] || Math.abs(offset) <= side + 1e-6)
                && isFree(point, point, 0, nearShapes, nearClearances);
      }
      boolean[] next = new boolean[across];
      for (int n = 0; n < across; n++) {
        next[n] =
            free[n]
                && (m == 0
                    || reached[n]
                    || (n > 0 && reached[n - 1])
                    || (n < across - 1 && reached[n + 1]));
      }
      for (int n = 1; n < across; n++) {
        next[n] = next[n] || (free[n] && next[n - 1]);
      }
      for (int n = across - 2; n >= 0; n--) {
        next[n] = next[n] || (free[n] && next[n + 1]);
      }
      boolean any = false;
      for (int n = 0; n < across; n++) {
        if (next[n] && inFill[n]) {
          return true;
        }
        any = any || next[n];
      }
      if (!any) {
        return false;
      }
      reached = next;
    }
    return false;
  }

  /**
   * Whether the far end of a spoke lies in fill, which KiCad asks of a spoke to keep it. The fill
   * there is what is left between the relief of the pad and the foreign copper, without the parts
   * narrower than the minimum width: the end lies in it when a disc of that width fits around it,
   * outside the relief of the pad and at the clearance of the fill from any foreign copper. The end
   * of the spoke is half the minimum width away from the relief, so the disc can only slide along
   * it.
   */
  private static boolean isEndInFill(
      FloatPoint start,
      FloatPoint end,
      double minWidth,
      TileShape padShape,
      double gap,
      List<TileShape> foreignShapes,
      List<double[]> foreignClearances) {
    if (foreignShapes.isEmpty()) {
      return true;
    }
    double length = start.distance(end);
    double[] slides =
        length > 0 && minWidth > 0
            ? new double[] {0, minWidth / 4.0, -minWidth / 4.0, minWidth / 2.0, -minWidth / 2.0}
            : new double[] {0};
    for (double slide : slides) {
      FloatPoint centre = end;
      if (slide != 0) {
        centre =
            new FloatPoint(
                end.x - (end.y - start.y) / length * slide,
                end.y + (end.x - start.x) / length * slide);
        if (padShape != null
            && padShape.distance(centre) < gap + minWidth / 2.0 - SPOKE_END_LENIENCY * minWidth) {
          continue;
        }
      }
      if (isFree(centre, centre, SPOKE_END_LENIENCY * minWidth, foreignShapes, foreignClearances)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether the segment keeps the clearance of the fill plus half its minimum width, less the
   * leniency.
   */
  private static boolean isFree(
      FloatPoint from,
      FloatPoint to,
      double leniency,
      List<TileShape> foreignShapes,
      List<double[]> foreignClearances) {
    for (int i = 0; i < foreignShapes.size(); i++) {
      if (distance(from, to, foreignShapes.get(i)) < foreignClearances.get(i)[0] - leniency) {
        return false;
      }
    }
    return true;
  }

  /** The distance between the segment from-to and a convex shape; 0 if they meet. */
  static double distance(FloatPoint from, FloatPoint to, TileShape shape) {
    if (shape.contains(from) || shape.contains(to)) {
      return 0;
    }
    FloatPoint[] corners = shape.cornerApproxArr();
    if (corners == null || corners.length == 0) {
      return Double.MAX_VALUE;
    }
    double result = Double.MAX_VALUE;
    for (int i = 0; i < corners.length; i++) {
      FloatPoint a = corners[i];
      FloatPoint b = corners[(i + 1) % corners.length];
      result = Math.min(result, segmentDistance(from, to, a, b));
      if (result <= 0) {
        return 0;
      }
    }
    return result;
  }

  private static double segmentDistance(
      FloatPoint p1, FloatPoint p2, FloatPoint q1, FloatPoint q2) {
    if (segmentsCross(p1, p2, q1, q2)) {
      return 0;
    }
    return Math.min(
        Math.min(pointSegmentDistance(p1, q1, q2), pointSegmentDistance(p2, q1, q2)),
        Math.min(pointSegmentDistance(q1, p1, p2), pointSegmentDistance(q2, p1, p2)));
  }

  private static boolean segmentsCross(FloatPoint p1, FloatPoint p2, FloatPoint q1, FloatPoint q2) {
    double d1 = cross(q1, q2, p1);
    double d2 = cross(q1, q2, p2);
    double d3 = cross(p1, p2, q1);
    double d4 = cross(p1, p2, q2);
    return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
  }

  private static double cross(FloatPoint a, FloatPoint b, FloatPoint c) {
    return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
  }

  private static double pointSegmentDistance(FloatPoint p, FloatPoint a, FloatPoint b) {
    double dx = b.x - a.x;
    double dy = b.y - a.y;
    double lengthSquare = dx * dx + dy * dy;
    double t = lengthSquare > 0 ? ((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSquare : 0;
    t = Math.max(0, Math.min(1, t));
    return Math.hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy));
  }

  /** Rasterizes the convex tile shapes of a conduction area into the copper mask. */
  public void rasterizeConductionArea(ConductionArea ca) {
    if (ca == null || ca.getArea() == null) {
      return;
    }
    TileShape[] pieces = ca.getArea().splitToConvex();
    if (pieces == null) {
      return;
    }
    for (TileShape tile : pieces) {
      if (tile == null) {
        continue;
      }
      IntBox box = tile.boundingBox();
      int startCol = Math.max(0, (box.ll.x - originX) / cellSize);
      int endCol = Math.min(cols - 1, (box.ur.x - originX) / cellSize);
      int startRow = Math.max(0, (box.ll.y - originY) / cellSize);
      int endRow = Math.min(rows - 1, (box.ur.y - originY) / cellSize);

      if (startCol > endCol || startRow > endRow) {
        continue;
      }

      boolean tileMarked = false;
      if (tile.isIntBox()) {
        for (int r = startRow; r <= endRow; r++) {
          setRowSpan(copperMask, r, startCol, endCol);
          tileMarked = true;
        }
      } else {
        // Precise point-in-convex-tile test along cell centers
        for (int r = startRow; r <= endRow; r++) {
          int cellY = originY + r * cellSize + cellSize / 2;
          int spanStart = -1;
          for (int c = startCol; c <= endCol; c++) {
            int cellX = originX + c * cellSize + cellSize / 2;
            if (tile.contains(new IntPoint(cellX, cellY))) {
              if (spanStart == -1) {
                spanStart = c;
              }
            } else if (spanStart != -1) {
              setRowSpan(copperMask, r, spanStart, c - 1);
              spanStart = -1;
              tileMarked = true;
            }
          }
          if (spanStart != -1) {
            setRowSpan(copperMask, r, spanStart, endCol);
            tileMarked = true;
          }
        }
      }

      // Fallback for thin or tiny features whose cell centers fall outside the shape:
      // mark the cells containing the tile corners and center of gravity
      if (!tileMarked) {
        app.freerouting.geometry.planar.FloatPoint[] corners = tile.cornerApproxArr();
        if (corners != null) {
          for (app.freerouting.geometry.planar.FloatPoint corner : corners) {
            int c =
                Math.max(
                    0,
                    Math.min(cols - 1, (int) Math.floor((corner.x - originX) / (double) cellSize)));
            int r =
                Math.max(
                    0,
                    Math.min(rows - 1, (int) Math.floor((corner.y - originY) / (double) cellSize)));
            setBit(copperMask, r, c);
          }
        }
        app.freerouting.geometry.planar.FloatPoint cog = tile.centreOfGravity();
        if (cog != null) {
          int c =
              Math.max(
                  0, Math.min(cols - 1, (int) Math.floor((cog.x - originX) / (double) cellSize)));
          int r =
              Math.max(
                  0, Math.min(rows - 1, (int) Math.floor((cog.y - originY) / (double) cellSize)));
          setBit(copperMask, r, c);
        }
      }
    }
  }

  /**
   * Rasterizes the tile shapes of foreign obstacle areas, each enlarged by its clearance, into the
   * obstacle mask. The raster of exactly these shapes and clearances is taken from {@code memo}
   * when it has it.
   */
  private void rasterizeObstacleAreas(
      List<Item> items,
      List<Integer> shapeIndices,
      List<TileShape> shapes,
      List<Double> clearances,
      FractureMemo memo) {
    if (shapes.isEmpty()) {
      return;
    }
    if (memo == null) {
      for (int i = 0; i < shapes.size(); i++) {
        rasterizeObstacleShape(shapes.get(i).enlarge(clearances.get(i)), obstacleMask);
      }
      return;
    }
    TileShape[] shapeArr = shapes.toArray(new TileShape[0]);
    double[] clearanceArr = new double[clearances.size()];
    for (int i = 0; i < clearanceArr.length; i++) {
      clearanceArr[i] = clearances.get(i);
    }
    int words = rows * wordsPerRow;
    long[] areaWords = memo.lookupObstacleAreas(this, shapeArr, clearanceArr);
    if (areaWords == null) {
      areaWords = new long[words];
      for (int i = 0; i < shapeArr.length; i++) {
        rasterizeObstacleShape(shapeArr[i].enlarge(clearanceArr[i]), areaWords);
      }
      int[] indexArr = new int[shapeIndices.size()];
      for (int i = 0; i < indexArr.length; i++) {
        indexArr[i] = shapeIndices.get(i);
      }
      memo.storeObstacleAreas(
          this, items.toArray(new Item[0]), indexArr, shapeArr, clearanceArr, areaWords);
    }
    for (int w = 0; w < words; w++) {
      obstacleMask[w] |= areaWords[w];
    }
  }

  /** Rasterizes an obstacle shape into the obstacle mask. */
  public void rasterizeObstacleShape(Shape shape) {
    rasterizeObstacleShape(shape, obstacleMask);
  }

  private void rasterizeObstacleShape(Shape shape, long[] mask) {
    if (shape == null || shape.isEmpty()) {
      return;
    }
    IntBox box = shape.boundingBox();
    int startCol = Math.max(0, (box.ll.x - originX) / cellSize);
    int endCol = Math.min(cols - 1, (box.ur.x - originX) / cellSize);
    int startRow = Math.max(0, (box.ll.y - originY) / cellSize);
    int endRow = Math.min(rows - 1, (box.ur.y - originY) / cellSize);

    if (startCol > endCol || startRow > endRow) {
      return;
    }

    if (shape instanceof IntBox) {
      for (int r = startRow; r <= endRow; r++) {
        setRowSpan(mask, r, startCol, endCol);
      }
    } else {
      for (int r = startRow; r <= endRow; r++) {
        int cellY = originY + r * cellSize + cellSize / 2;
        int spanStart = -1;
        for (int c = startCol; c <= endCol; c++) {
          int cellX = originX + c * cellSize + cellSize / 2;
          if (shape.contains(new IntPoint(cellX, cellY))) {
            if (spanStart == -1) {
              spanStart = c;
            }
          } else if (spanStart != -1) {
            setRowSpan(mask, r, spanStart, c - 1);
            spanStart = -1;
          }
        }
        if (spanStart != -1) {
          setRowSpan(mask, r, spanStart, endCol);
        }
      }
    }
  }

  /**
   * Rasterizes a thick line segment (capsule) into the obstacle mask.
   *
   * @param x1 start X in board units
   * @param y1 start Y in board units
   * @param x2 end X in board units
   * @param y2 end Y in board units
   * @param radius total obstacle clearance radius in board units
   */
  public void rasterizeThickSegment(int x1, int y1, int x2, int y2, int radius) {
    // Conservative dilation: include cell half-diagonal so any cell touching the obstacle is marked
    int dilatedRadius = radius + (cellSize + 1) / 2;
    int minX = Math.min(x1, x2) - dilatedRadius;
    int maxX = Math.max(x1, x2) + dilatedRadius;
    int minY = Math.min(y1, y2) - dilatedRadius;
    int maxY = Math.max(y1, y2) + dilatedRadius;

    int startCol = Math.max(0, (minX - originX) / cellSize);
    int endCol = Math.min(cols - 1, (maxX - originX) / cellSize);
    int startRow = Math.max(0, (minY - originY) / cellSize);
    int endRow = Math.min(rows - 1, (maxY - originY) / cellSize);

    if (startCol > endCol || startRow > endRow) {
      return;
    }

    long radiusSq = (long) dilatedRadius * dilatedRadius;
    long dx = x2 - x1;
    long dy = y2 - y1;

    // Fast-path: Horizontal line segment or point (dx arbitrary, dy == 0)
    if (dy == 0) {
      int segMinX = Math.min(x1, x2);
      int segMaxX = Math.max(x1, x2);
      for (int r = startRow; r <= endRow; r++) {
        int cellY = originY + r * cellSize + cellSize / 2;
        long distY = Math.abs(cellY - y1);
        if (distY <= dilatedRadius) {
          int deltaX = (int) Math.sqrt(radiusSq - distY * distY);
          int spanStartCol = Math.max(startCol, (segMinX - deltaX - originX) / cellSize);
          int spanEndCol = Math.min(endCol, (segMaxX + deltaX - originX) / cellSize);
          if (spanStartCol <= spanEndCol) {
            setRowSpan(obstacleMask, r, spanStartCol, spanEndCol);
          }
        }
      }
      return;
    }

    // Fast-path: Vertical line segment (dx == 0, dy != 0)
    if (dx == 0) {
      int segMinY = Math.min(y1, y2);
      int segMaxY = Math.max(y1, y2);
      for (int r = startRow; r <= endRow; r++) {
        int cellY = originY + r * cellSize + cellSize / 2;
        int clampedY = Math.max(segMinY, Math.min(segMaxY, cellY));
        long distY = Math.abs(cellY - clampedY);
        if (distY <= dilatedRadius) {
          int deltaX = (int) Math.sqrt(radiusSq - distY * distY);
          int sCol = Math.max(startCol, (x1 - deltaX - originX) / cellSize);
          int eCol = Math.min(endCol, (x1 + deltaX - originX) / cellSize);
          if (sCol <= eCol) {
            setRowSpan(obstacleMask, r, sCol, eCol);
          }
        }
      }
      return;
    }

    long lenSq = dx * dx + dy * dy;

    for (int r = startRow; r <= endRow; r++) {
      int cellY = originY + r * cellSize + cellSize / 2;
      int spanStart = -1;
      int spanEnd = -1;

      for (int c = startCol; c <= endCol; c++) {
        int cellX = originX + c * cellSize + cellSize / 2;

        // Distance from (cellX, cellY) to segment (x1, y1)-(x2, y2)
        boolean inside;
        if (lenSq == 0) {
          long ddx = cellX - x1;
          long ddy = cellY - y1;
          inside = (ddx * ddx + ddy * ddy) <= radiusSq;
        } else {
          long dot = (long) (cellX - x1) * dx + (long) (cellY - y1) * dy;
          if (dot <= 0) {
            long ddx = cellX - x1;
            long ddy = cellY - y1;
            inside = (ddx * ddx + ddy * ddy) <= radiusSq;
          } else if (dot >= lenSq) {
            long ddx = cellX - x2;
            long ddy = cellY - y2;
            inside = (ddx * ddx + ddy * ddy) <= radiusSq;
          } else {
            // Perpendicular projection
            double t = (double) dot / lenSq;
            double projX = x1 + t * dx;
            double projY = y1 + t * dy;
            double distSq = (cellX - projX) * (cellX - projX) + (cellY - projY) * (cellY - projY);
            inside = distSq <= radiusSq;
          }
        }

        if (inside) {
          if (spanStart == -1) {
            spanStart = c;
          }
          spanEnd = c;
        } else if (spanStart != -1) {
          setRowSpan(obstacleMask, r, spanStart, spanEnd);
          spanStart = -1;
          spanEnd = -1;
        }
      }
      if (spanStart != -1) {
        setRowSpan(obstacleMask, r, spanStart, spanEnd);
      }
    }
  }

  /**
   * Partitions items into isolated connected components using BFS flood fill.
   *
   * @param ca conduction area whose pour contains or touches the items
   * @param items same-net items to cluster
   * @return fracture result containing items grouped per island
   */
  private PlaneFractureResult partitionItemsByIsland(
      ConductionArea ca, Collection<? extends Item> items) {
    Item[] itemArr = items.toArray(new Item[0]);
    IntPoint[] locations = new IntPoint[itemArr.length];
    for (int i = 0; i < itemArr.length; i++) {
      locations[i] = getItemLocation(itemArr[i], ca);
    }
    return partitionItemsByIsland(ca, items, itemArr, locations);
  }

  /**
   * Partitions items into islands, given their locations ({@code locations[i]} is {@link
   * #getItemLocation} of {@code itemArr[i]}). The location and the seed cell of an item do not
   * change while the masks stay the same, so both are computed once per item instead of once per
   * island.
   */
  private PlaneFractureResult partitionItemsByIsland(
      ConductionArea ca, Collection<? extends Item> items, Item[] itemArr, IntPoint[] locations) {
    preparePartitionBuffers();
    Map<Integer, List<Item>> islands = new HashMap<>();
    Map<Item, Integer> itemIslandMap = new HashMap<>();
    List<Item> unseededItems = new ArrayList<>();
    Set<Item> unseededSet = new HashSet<>();
    // seed cell index of each item: SEED_UNKNOWN until computed, SEED_NONE if there is none
    int[] seeds = new int[itemArr.length];
    Arrays.fill(seeds, SEED_UNKNOWN);
    int nextIslandId = 0;

    List<Trace> traces = new ArrayList<>();
    for (int i = 0; i < itemArr.length; i++) {
      Item item = itemArr[i];
      if (item instanceof Trace trace) {
        // a trace is placed by its ends once the islands are known (attachTraces)
        traces.add(trace);
        continue;
      }
      if (itemIslandMap.containsKey(item)) {
        continue;
      }

      if (locations[i] == null) {
        unseededItems.add(item);
        unseededSet.add(item);
        continue;
      }

      int seedIndex = seedCell(seeds, i, locations[i]);
      if (seedIndex == SEED_NONE) {
        unseededItems.add(item);
        unseededSet.add(item);
        continue;
      }

      int existingIsland = cellIslandMap[seedIndex];
      if (existingIsland >= 0) {
        islands.computeIfAbsent(existingIsland, k -> new ArrayList<>()).add(item);
        itemIslandMap.put(item, existingIsland);
        continue;
      }

      // Start new BFS flood fill for this island
      int currentIslandId = nextIslandId++;
      islands.computeIfAbsent(currentIslandId, k -> new ArrayList<>()).add(item);
      itemIslandMap.put(item, currentIslandId);

      runFloodFill(seedIndex % cols, seedIndex / cols, (short) currentIslandId);

      // Check remaining unassigned items to see if they are reached by this flood fill
      for (int j = 0; j < itemArr.length; j++) {
        Item other = itemArr[j];
        if (!(other instanceof Trace)
            && !itemIslandMap.containsKey(other)
            && !unseededSet.contains(other)) {
          if (locations[j] != null) {
            int otherIndex = seedCell(seeds, j, locations[j]);
            if (otherIndex != SEED_NONE && cellIslandMap[otherIndex] == currentIslandId) {
              islands.get(currentIslandId).add(other);
              itemIslandMap.put(other, currentIslandId);
            }
          }
        }
      }
    }

    if (nextIslandId == 0 && traces.isEmpty()) {
      Map<Integer, List<Item>> single = new HashMap<>();
      single.put(0, new ArrayList<>(items));
      return new PlaneFractureResult(single);
    }
    int[] islandCounter = {nextIslandId};

    // The copper at the end of a trace touches the cells of fill whose centre is no further from
    // the end than the half width of the trace and half a cell. A piece of fill that no pad or via
    // holds is an island of its own once a trace reaches it.
    Map<Item, int[][]> traceEnds =
        attachTraces(
            ca,
            traces,
            islands,
            (trace, end) -> {
              TreeSet<Integer> result = new TreeSet<>();
              for (int cell : fillCellsAround(toIntPoint(end), trace.getHalfWidth())) {
                if (cellIslandMap[cell] < 0) {
                  int id = islandCounter[0]++;
                  islands.put(id, new ArrayList<>());
                  runFloodFill(cell % cols, cell / cols, (short) id);
                }
                result.add((int) cellIslandMap[cell]);
              }
              return result;
            },
            trace -> Collections.emptySet());

    if (islandCounter[0] == 0) {
      Map<Integer, List<Item>> single = new HashMap<>();
      single.put(0, new ArrayList<>(items));
      return new PlaneFractureResult(single, null, traceEnds);
    }

    for (Item unseeded : unseededItems) {
      if (itemIslandMap.containsKey(unseeded)) {
        continue;
      }
      IntPoint pt = getItemLocation(unseeded, ca);
      int assignedIsland = 0;
      if (pt != null) {
        int targetCol = (pt.x - originX) / cellSize;
        int targetRow = (pt.y - originY) / cellSize;
        int nearestIsland = findNearestMappedIsland(targetCol, targetRow, 10);
        if (nearestIsland >= 0) {
          assignedIsland = nearestIsland;
        }
      }
      islands.computeIfAbsent(assignedIsland, k -> new ArrayList<>()).add(unseeded);
      itemIslandMap.put(unseeded, assignedIsland);
    }

    return new PlaneFractureResult(islands, null, traceEnds);
  }

  /**
   * The conductive cells whose centre is no further from {@code point} than {@code halfWidth} and
   * half a cell, in row-major order.
   */
  private List<Integer> fillCellsAround(IntPoint point, double halfWidth) {
    double reach = halfWidth + cellSize / 2.0;
    int minCol = Math.max(0, (int) Math.floor((point.x - reach - originX) / (double) cellSize));
    int maxCol =
        Math.min(cols - 1, (int) Math.floor((point.x + reach - originX) / (double) cellSize));
    int minRow = Math.max(0, (int) Math.floor((point.y - reach - originY) / (double) cellSize));
    int maxRow =
        Math.min(rows - 1, (int) Math.floor((point.y + reach - originY) / (double) cellSize));
    List<Integer> result = new ArrayList<>();
    for (int row = minRow; row <= maxRow; row++) {
      double cellY = originY + row * (double) cellSize + cellSize / 2.0;
      for (int col = minCol; col <= maxCol; col++) {
        double cellX = originX + col * (double) cellSize + cellSize / 2.0;
        if (Math.hypot(cellX - point.x, cellY - point.y) <= reach && isConductive(col, row)) {
          result.add(row * cols + col);
        }
      }
    }
    return result;
  }

  private static final int SEED_UNKNOWN = -2;
  private static final int SEED_NONE = -1;

  /** Returns the seed cell index of the item at {@code index}, computing it on first use. */
  private int seedCell(int[] seeds, int index, IntPoint location) {
    if (seeds[index] == SEED_UNKNOWN) {
      int[] seed =
          findNearestConductiveCell(
              (location.x - originX) / cellSize, (location.y - originY) / cellSize);
      seeds[index] = seed == null ? SEED_NONE : seed[1] * cols + seed[0];
    }
    return seeds[index];
  }

  /**
   * Labels with {@code islandId} every conductive, not yet visited cell 4-connected to the start
   * cell.
   */
  private void runFloodFill(int startCol, int startRow, short islandId) {
    int head = 0;
    int tail = 0;

    int startCell = startRow * cols + startCol;
    queue[tail++] = startCell;
    setBit(visitedMask, startRow, startCol);
    cellIslandMap[startCell] = islandId;

    while (head < tail) {
      int cell = queue[head++];
      int r = cell / cols;
      int c = cell - r * cols;
      if (c + 1 < cols) {
        tail = visitCell(r, c + 1, cell + 1, islandId, tail);
      }
      if (c > 0) {
        tail = visitCell(r, c - 1, cell - 1, islandId, tail);
      }
      if (r + 1 < rows) {
        tail = visitCell(r + 1, c, cell + cols, islandId, tail);
      }
      if (r > 0) {
        tail = visitCell(r - 1, c, cell - cols, islandId, tail);
      }
    }
  }

  /** Visits one in-grid neighbour of the flood fill; returns the new queue tail. */
  private int visitCell(int r, int c, int cell, short islandId, int tail) {
    int wordIdx = r * wordsPerRow + (c >> 6);
    long bit = 1L << (c & 63);
    if ((visitedMask[wordIdx] & bit) == 0L
        && (copperMask[wordIdx] & bit) != 0L
        && (obstacleMask[wordIdx] & bit) == 0L) {
      visitedMask[wordIdx] |= bit;
      cellIslandMap[cell] = islandId;
      queue[tail] = cell;
      return tail + 1;
    }
    return tail;
  }

  private int[] findNearestConductiveCell(int col, int row) {
    // Search expanding neighborhood up to radius 4
    return findNearestConductiveCell(col, row, 4);
  }

  private int[] findNearestConductiveCell(int col, int row, int maxRadius) {
    if (col >= 0 && col < cols && row >= 0 && row < rows && isConductive(col, row)) {
      return new int[] {col, row};
    }
    for (int radius = 1; radius <= maxRadius; radius++) {
      for (int dr = -radius; dr <= radius; dr++) {
        for (int dc = -radius; dc <= radius; dc++) {
          int nc = col + dc;
          int nr = row + dr;
          if (nc >= 0 && nc < cols && nr >= 0 && nr < rows && isConductive(nc, nr)) {
            return new int[] {nc, nr};
          }
        }
      }
    }
    return null;
  }

  private int findNearestMappedIsland(int col, int row, int maxRadius) {
    for (int r = 1; r <= maxRadius; r++) {
      for (int dr = -r; dr <= r; dr++) {
        for (int dc = -r; dc <= r; dc++) {
          int nc = col + dc;
          int nr = row + dr;
          if (nc >= 0 && nc < cols && nr >= 0 && nr < rows) {
            int island = cellIslandMap[nr * cols + nc];
            if (island >= 0) {
              return island;
            }
          }
        }
      }
    }
    return -1;
  }

  private static IntPoint toIntPoint(Point p) {
    if (p instanceof IntPoint ip) {
      return ip;
    }
    return p.toFloat().round();
  }

  private static IntPoint getItemLocation(Item item, ConductionArea ca) {
    if (item instanceof DrillItem drillItem) {
      IntPoint center = toIntPoint(drillItem.getCenter());
      if (ca != null && ca.getArea() != null && !ca.getArea().contains(center)) {
        IntBox box = drillItem.boundingBox();
        if (box != null) {
          IntPoint[] corners = {
            box.ll, box.ur, new IntPoint(box.ll.x, box.ur.y), new IntPoint(box.ur.x, box.ll.y)
          };
          for (IntPoint cp : corners) {
            if (ca.getArea().contains(cp)) {
              return cp;
            }
          }
        }
      }
      return center;
    } else if (item instanceof Trace trace) {
      if (ca != null && ca.getArea() != null) {
        if (ca.getArea().contains(trace.firstCorner())) {
          return toIntPoint(trace.firstCorner());
        }
        if (ca.getArea().contains(trace.lastCorner())) {
          return toIntPoint(trace.lastCorner());
        }
        if (trace instanceof PolylineTrace polylineTrace) {
          Point[] corners = polylineTrace.polyline().corners();
          for (Point c : corners) {
            if (ca.getArea().contains(c)) {
              return toIntPoint(c);
            }
          }
        }
      }
      return toIntPoint(trace.firstCorner());
    }
    return null;
  }

  /**
   * Returns true if the cell contains conductive copper (inside pour and not blocked by obstacle).
   */
  public boolean isConductive(int col, int row) {
    if (col < 0 || col >= cols || row < 0 || row >= rows) {
      return false;
    }
    int wordIdx = row * wordsPerRow + (col >> 6);
    long bit = 1L << (col & 63);
    return (copperMask[wordIdx] & bit) != 0L && (obstacleMask[wordIdx] & bit) == 0L;
  }

  private boolean isBitSet(long[] mask, int row, int col) {
    if (col < 0 || col >= cols || row < 0 || row >= rows) {
      return false;
    }
    int wordIdx = row * wordsPerRow + (col >> 6);
    return (mask[wordIdx] & (1L << (col & 63))) != 0L;
  }

  private void setBit(long[] mask, int row, int col) {
    if (col >= 0 && col < cols && row >= 0 && row < rows) {
      int wordIdx = row * wordsPerRow + (col >> 6);
      mask[wordIdx] |= (1L << (col & 63));
    }
  }

  private void setRowSpan(long[] mask, int row, int startCol, int endCol) {
    if (row < 0 || row >= rows || startCol > endCol || startCol >= cols || endCol < 0) {
      return;
    }
    int s = Math.max(0, startCol);
    int e = Math.min(cols - 1, endCol);

    int startWord = row * wordsPerRow + (s >> 6);
    int endWord = row * wordsPerRow + (e >> 6);

    int startBit = s & 63;
    int endBit = e & 63;

    if (startWord == endWord) {
      long range = ((~0L) >>> (63 - (endBit - startBit))) << startBit;
      mask[startWord] |= range;
    } else {
      mask[startWord] |= ((~0L) << startBit);
      for (int w = startWord + 1; w < endWord; w++) {
        mask[w] = ~0L;
      }
      mask[endWord] |= ((~0L) >>> (63 - endBit));
    }
  }

  /** Returns current grid column count. */
  public int getCols() {
    return cols;
  }

  /** Returns current grid row count. */
  public int getRows() {
    return rows;
  }

  /** Returns current cell size in board units. */
  public int getCellSize() {
    return cellSize;
  }

  /** Returns grid origin X coordinate in board units. */
  public int getOriginX() {
    return originX;
  }

  /** Returns grid origin Y coordinate in board units. */
  public int getOriginY() {
    return originY;
  }

  /** Returns true if conductive reference copper exists at the given board coordinates. */
  public boolean hasCopperAt(double worldX, double worldY) {
    if (cellSize <= 0) {
      return false;
    }
    int col = (int) Math.floor((worldX - originX) / cellSize);
    int row = (int) Math.floor((worldY - originY) / cellSize);
    return isConductive(col, row);
  }

  /**
   * Computes the fraction {@code [0.0, 1.0]} of sampled points along a segment (including optional
   * perpendicular lateral margins) that are backed by conductive reference copper.
   */
  public double segmentCoverageFraction(
      double ax, double ay, double bx, double by, double lateralMargin) {
    if (cellSize <= 0) {
      return 0.0;
    }
    double dx = bx - ax;
    double dy = by - ay;
    double len = Math.hypot(dx, dy);
    double step = Math.max(1.0, cellSize * 0.5);
    int steps = Math.max(1, (int) Math.ceil(len / step));
    double nx = len > 0 ? -dy / len : 0.0;
    double ny = len > 0 ? dx / len : 0.0;
    double margin = Math.max(0.0, lateralMargin);
    int total = 0;
    int covered = 0;
    for (int i = 0; i <= steps; i++) {
      double t = (double) i / steps;
      double px = ax + t * dx;
      double py = ay + t * dy;
      total++;
      if (hasCopperAt(px, py)) {
        covered++;
      }
      if (margin > 0.0) {
        total += 2;
        if (hasCopperAt(px + nx * margin, py + ny * margin)) {
          covered++;
        }
        if (hasCopperAt(px - nx * margin, py - ny * margin)) {
          covered++;
        }
      }
    }
    return total == 0 ? 0.0 : (double) covered / total;
  }
}
