package app.freerouting.board.facade;

import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.board.actions.ItemSelectionFilter;
import app.freerouting.board.model.items.ComponentObstacleArea;
import app.freerouting.board.model.items.ComponentOutline;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Connectable;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.items.WireObstacleArea;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.Components;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.searchtree.SearchTreeManager;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.board.state.ChangedArea;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.BoardLibrary;
import app.freerouting.core.library.Padstack;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.drc.NetRoutingLedger;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.Arrays;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;

/**
 * Provides basic functionality of a board with geometric items. It contains functions such as
 * inserting, deleting, modifying and picking items and elementary checking functions. A board may
 * have one or several layers.
 */
public class BasicBoard implements Serializable {

  private static final long serialVersionUID = 4469140260760845555L;

  /**
   * The maximum number of outer-loop iterations in {@link #normalizeTraces}. Each legitimate
   * split/combine operation converges the board toward a stable state, so a well-formed net needs
   * at most a small multiple of its trace count. If we exceed this bound we are almost certainly
   * oscillating (split → combine → split …) and must break out.
   */
  private static final int MAX_NORMALIZE_ITERATIONS = 2000;

  /**
   * List of items inserted into this board (e.g. trace classes). Traces are Item classes that
   * implement the Connectable interface.
   */
  public final UndoableObjects itemList;

  /** List of placed components on the board. */
  public final Components components;

  /**
   * Class defining the rules for items to be inserted into this board. Contains for example the
   * clearance matrix.
   */
  public final BoardRules rules;

  /** The library containing padstack masks, packages and other templates used on the board. */
  public final BoardLibrary library;

  /** The layer structure of this board. */
  public final LayerStructure layerStructure;

  /** For communication with a host system or host design file formats. */
  public final Communication communication;

  /** Bounding orthogonal rectangle of this board. */
  public IntBox boundingBox;

  /** Handles the search trees pointing into the items of this board. */
  public transient SearchTreeManager searchTreeManager;

  private transient NetRoutingLedger routingLedger;

  /** Normal contacts by item, valid while the content version of the item list is unchanged. */
  private transient Map<Item, Set<Item>> normalContactCache;

  private transient long normalContactCacheVersion;

  private transient Set<Integer> normalizeSuppressedNetNos = new HashSet<>();
  private transient int revision;

  /**
   * The last changes of the board, one per revision: the layers and the box of the item that
   * changed, or no box when the change is not known. A ring of {@link #CHANGE_JOURNAL_SIZE}.
   */
  private transient int[] changeRevisions;

  private transient IntBox[] changeBoxes;
  private transient int[] changeFirstLayers;
  private transient int[] changeLastLayers;
  private static final int CHANGE_JOURNAL_SIZE = 1024;

  /**
   * The changes of the search trees since the last revision ({@link #noteChange}), merged into the
   * entry of the next one: a trace changed in place counts at the next revision, as before.
   */
  private transient IntBox pendingBox;

  private transient int pendingFirstLayer = Integer.MAX_VALUE;
  private transient int pendingLastLayer = Integer.MIN_VALUE;
  private transient boolean pendingUnknown;

  /**
   * Whether the journal is kept: from the first plane that asks for it ({@link #changedSince}), so
   * that a board without such a plane does not pay for it.
   */
  private transient boolean journalEnabled;

  private transient long netAssignmentChangeCount;
  private transient BoardItemRepository itemRepository;
  private transient BoardConnectivityQueries connectivityQueries;
  private transient BoardSnapshotManager snapshotManager;
  public int preExistingClearanceViolationsCount = 0;
  public transient int unfixableClearanceViolationsCount = 0;
  public transient Set<Integer> ruleBlockedPins;
  public transient Set<Integer> tolerancePins;
  public transient app.freerouting.drc.ClearanceBaseline clearanceBaseline;
  public transient CompletableFuture<Void> postLoadFuture;

  /** The rectangle, where the graphics may be not up-to-date. */
  private transient IntBox updateBox = IntBox.EMPTY;

  /** The biggest half width of all traces on the board. */
  private int maxTraceHalfWidth = 1000;

  /** The smallest half width of all traces on the board. */
  private int minTraceHalfWidth = 10000;

  /**
   * Creates a new instance of a routing Board with surrounding box boundingBox Rules contains the
   * restrictions to obey when inserting items. Among other things it may contain a clearance
   * matrix. observers is used for synchronisation, if the board is generated by a host database,
   * otherwise it is null. If testLevel != RELEASE_VERSION, some features may be used, which are
   * still in experimental state. Warnings for debugging may be printed depending on the size of
   * testLevel.
   */
  public BasicBoard(
      IntBox boundingBox,
      LayerStructure layerStructure,
      PolylineShape[] outlineShapes,
      int outlineClClassNo,
      BoardRules rules,
      Communication communication) {
    this.layerStructure = layerStructure;
    this.rules = rules;
    library = new BoardLibrary();
    itemList = new UndoableObjects();
    components = new Components();
    this.communication = communication;
    this.boundingBox = boundingBox;
    searchTreeManager = new SearchTreeManager(this);
    rules.nets.setBoard(this);
    insertOutline(outlineShapes, outlineClClassNo);
  }

  /** Deserialize. */
  public static BasicBoard deserialize(byte[] objectByteArray) {
    return BoardSnapshotManager.deserialize(objectByteArray);
  }

  /**
   * Incomplete-connection counts maintained across inserts and removals. The counts match {@link
   * app.freerouting.drc.DesignRulesChecker#calculateAllIncompletes()}.
   */
  /**
   * Returns the normal contacts of {@code item}, computed once until an item of the board changes
   * (the content version of the item list moves). The walks over connected items ask for the
   * contacts of the same items again and again; the set returned must not be modified.
   */
  public Set<Item> cachedNormalContacts(Item item) {
    long version = itemList.getContentVersion();
    if (normalContactCache == null || normalContactCacheVersion != version) {
      normalContactCache = new IdentityHashMap<>();
      normalContactCacheVersion = version;
    }
    Set<Item> contacts = normalContactCache.get(item);
    if (contacts == null) {
      contacts = item.getNormalContacts();
      if (contacts != null) {
        normalContactCache.put(item, contacts);
      }
    }
    return contacts;
  }

  public NetRoutingLedger routingLedger() {
    if (routingLedger == null) {
      routingLedger = new NetRoutingLedger(this);
    }
    return routingLedger;
  }

  public int getRevision() {
    return revision;
  }

  /**
   * Increment revision. The change is the one of the search trees since the last revision ({@link
   * #noteChange}); without any, its place on the board is not known.
   */
  public void incrementRevision() {
    revision++;
    if (!journalEnabled) {
      return;
    }
    if (pendingUnknown || pendingBox == null) {
      journalChange(null, 0, -1);
    } else {
      journalChange(pendingBox, pendingFirstLayer, pendingLastLayer);
    }
    pendingBox = null;
    pendingFirstLayer = Integer.MAX_VALUE;
    pendingLastLayer = Integer.MIN_VALUE;
    pendingUnknown = false;
  }

  /** Increment revision, for the insertion, removal or restoration of this item. */
  public void incrementRevision(Item item) {
    noteChange(item);
    incrementRevision();
  }

  /**
   * Notes that the item changes on the board (its entries in the search trees, its geometry, its
   * clearance class): the change counts at the next revision, inside the box of the item as it is
   * now. Called before and after a change in place.
   */
  public void noteChange(Item item) {
    if (!journalEnabled) {
      return;
    }
    IntBox box = item.boundingBox();
    if (box == null) {
      pendingUnknown = true;
      return;
    }
    noteChange(box, item.firstLayer(), item.lastLayer());
  }

  /** Notes a change on these layers inside the box, counted at the next revision. */
  public void noteChange(IntBox box, int firstLayer, int lastLayer) {
    if (!journalEnabled) {
      return;
    }
    pendingBox = pendingBox == null ? box : pendingBox.union(box);
    pendingFirstLayer = Math.min(pendingFirstLayer, firstLayer);
    pendingLastLayer = Math.max(pendingLastLayer, lastLayer);
  }

  /** Notes a change whose place is not known: every cache is renewed at the next revision. */
  public void noteUnknownChange() {
    if (!journalEnabled) {
      return;
    }
    pendingUnknown = true;
  }

  private void journalChange(IntBox box, int firstLayer, int lastLayer) {
    if (changeRevisions == null) {
      changeRevisions = new int[CHANGE_JOURNAL_SIZE];
      Arrays.fill(changeRevisions, Integer.MIN_VALUE);
      changeBoxes = new IntBox[CHANGE_JOURNAL_SIZE];
      changeFirstLayers = new int[CHANGE_JOURNAL_SIZE];
      changeLastLayers = new int[CHANGE_JOURNAL_SIZE];
    }
    int slot = Math.floorMod(revision, CHANGE_JOURNAL_SIZE);
    changeRevisions[slot] = revision;
    changeBoxes[slot] = box;
    changeFirstLayers[slot] = firstLayer;
    changeLastLayers[slot] = lastLayer;
  }

  /**
   * Whether the board may have changed on the layer inside the box since the revision: true if a
   * change after it touches the box on that layer, or is not known, or is too old to be told.
   */
  public boolean changedSince(int sinceRevision, int layer, IntBox box) {
    if (sinceRevision == revision) {
      return false;
    }
    if (!journalEnabled) {
      // the changes so far are not known: from now on they are
      journalEnabled = true;
      return true;
    }
    if (changeRevisions == null
        || sinceRevision > revision
        || revision - sinceRevision > CHANGE_JOURNAL_SIZE) {
      return true;
    }
    for (int r = sinceRevision + 1; r <= revision; r++) {
      int slot = Math.floorMod(r, CHANGE_JOURNAL_SIZE);
      if (changeRevisions[slot] != r || changeBoxes[slot] == null) {
        return true;
      }
      if (layer >= changeFirstLayers[slot]
          && layer <= changeLastLayers[slot]
          && changeBoxes[slot].intersects(box)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Incremented whenever an item's nets change without a search-tree update (e.g. assignNetNo,
   * removeFromNet), for caches of net-dependent queries.
   */
  public long getNetAssignmentChangeCount() {
    return netAssignmentChangeCount;
  }

  public void noteNetAssignmentChanged() {
    netAssignmentChangeCount++;
    itemList.noteContentChange();
    if (routingLedger != null) {
      routingLedger.invalidate();
    }
  }

  /** Serialize. */
  public byte[] serialize(boolean basicProfile) {
    return getSnapshotManager().serialize(basicProfile);
  }

  /** Clone. */
  @Override
  public BasicBoard clone() {
    return BoardSnapshotManager.deserialize(getSnapshotManager().serialize(false));
  }

  /** Returns an MD5 hash of the board trace state. */
  public String getHash() {
    return getSnapshotManager().getHash();
  }

  /** Returns the number of trace ID differences compared to another board. */
  public int diffTraces(BasicBoard compareTo) {
    return getSnapshotManager().diffTraces(compareTo);
  }

  /**
   * Inserts a trace into the board, whose geometry is described by a Polyline. clearanceClass is
   * the index in the clearanceMatrix, which describes the required clearance restrictions to other
   * items. Because no internal cleaning of items is done, the new inserted item can be returned.
   */
  public PolylineTrace insertTraceWithoutCleaning(
      Polyline polyline,
      int layer,
      int halfWidth,
      int[] netNumbers,
      int clearanceClass,
      FixedState fixedState) {
    if (polyline.cornerCount() < 2) {
      return null;
    }
    PolylineTrace newTrace =
        new PolylineTrace(
            polyline, layer, halfWidth, netNumbers, clearanceClass, 0, 0, fixedState, this);
    if (newTrace.firstCorner().equals(newTrace.lastCorner())) {
      if (fixedState.ordinal() < FixedState.USER_FIXED.ordinal()) {
        return null;
      }
    }
    insertItem(newTrace);
    if (newTrace.netsNormal()) {
      maxTraceHalfWidth = Math.max(maxTraceHalfWidth, halfWidth);
      minTraceHalfWidth = Math.min(minTraceHalfWidth, halfWidth);
    }
    return newTrace;
  }

  /**
   * Inserts a trace into the board, whose geometry is described by a Polyline. clearanceClass is
   * the index in the clearanceMatrix, which describes the required clearance restrictions to other
   * items.
   */
  public void insertTrace(
      Polyline polyline,
      int layer,
      int halfWidth,
      int[] netNumbers,
      int clearanceClass,
      FixedState fixedState) {
    PolylineTrace newTrace =
        insertTraceWithoutCleaning(
            polyline, layer, halfWidth, netNumbers, clearanceClass, fixedState);
    if (newTrace == null) {
      return;
    }
    IntOctagon clipShape = null;
    if (this instanceof RoutingBoard board) {
      ChangedArea changedArea = board.changedArea;
      if (changedArea != null) {
        clipShape = changedArea.getArea(layer);
      }
    }

    try {
      newTrace.normalize(clipShape);
    } catch (Exception e) {
      // Normalization can fail for geometrically degenerate trace segments (e.g. caused by
      // malformed input geometry or extreme routing situations). The segment is skipped and
      // the connection may remain unrouted. This is non-critical — other segments will continue.
      FRLogger.warn(
          "A trace segment could not be normalized and was skipped. "
              + "Affected net may have an unrouted connection. Cause: "
              + e.getMessage());
      FRLogger.debug("BasicBoard.insert_trace_segment: normalization exception detail: " + e);
    }
  }

  /**
   * Inserts a trace into the board, whose geometry is described by an array of points, and cleans
   * up the net.
   */
  public void insertTrace(
      Point[] points,
      int layer,
      int halfWidth,
      int[] netNumbers,
      int clearanceClassIndex,
      FixedState fixedState) {
    for (int i = 0; i < points.length; i++) {
      if (!this.boundingBox.contains(points[i])) {
        FRLogger.warn("LayeredBoard.insert_trace: input point out of range");
      }
    }
    Polyline poly = new Polyline(points);
    insertTrace(poly, layer, halfWidth, netNumbers, clearanceClassIndex, fixedState);
  }

  /**
   * Inserts a via into the board. attachAllowed indicates, if the via may overlap with smd pins of
   * the same net.
   */
  public Via insertVia(
      Padstack padstack,
      Point center,
      int[] netNumbers,
      int clearanceClassIndex,
      FixedState fixedState,
      boolean attachAllowed) {
    Via newVia =
        new Via(
            padstack,
            center,
            netNumbers,
            clearanceClassIndex,
            0,
            0,
            fixedState,
            attachAllowed,
            this);
    insertItem(newVia);
    int fromLayer = padstack.fromLayer();
    int toLayer = padstack.toLayer();
    for (int i = fromLayer; i <= toLayer; i++) {
      for (int currentNetNumber : netNumbers) {
        splitTraces(center, i, currentNetNumber);
      }
    }
    return newVia;
  }

  /**
   * Inserts a special escape via into the board for the fanout escalation phase. An escape via sits
   * directly on top of an SMD pin to provide a layer transition to an inner routing layer. On the
   * SMD layer it uses SMD-to-SMD clearance rules (because its copper is inside the SMD pad
   * footprint); on inner layers it uses normal via clearance.
   *
   * @param padstack The padstack describing the via geometry
   * @param center The center point (at the SMD pin center)
   * @param netNumbers The net numbers
   * @param clearanceClassIndex The clearance class index to use
   * @param fixedState The fixed state
   * @param smdLayer The SMD layer where the pin lives (clearance exception layer)
   */
  public Via insertEscapeVia(
      Padstack padstack,
      Point center,
      int[] netNumbers,
      int clearanceClassIndex,
      FixedState fixedState,
      int smdLayer) {
    Via newVia =
        new Via(padstack, center, netNumbers, clearanceClassIndex, 0, 0, fixedState, true, this);
    newVia.isEscapeVia = true;
    newVia.escapeViaSmdLayer = smdLayer;
    insertItem(newVia);
    int fromLayer = padstack.fromLayer();
    int toLayer = padstack.toLayer();
    for (int i = fromLayer; i <= toLayer; i++) {
      for (int currentNetNumber : netNumbers) {
        splitTraces(center, i, currentNetNumber);
      }
    }
    return newVia;
  }

  /**
   * Inserts a pin into the board. pinIndex is the index of this pin in the library package of its
   * component (starting with 0).
   */
  public Pin insertPin(
      int componentId,
      int pinIndex,
      int[] netNumbers,
      int clearanceClassIndex,
      FixedState fixedState) {
    Pin newPin =
        new Pin(componentId, pinIndex, netNumbers, clearanceClassIndex, 0, fixedState, this);
    insertItem(newPin);
    return newPin;
  }

  /**
   * Inserts an obstacle into the board , whose geometry is described by a polygonal shape, which
   * may have holes. If componentNo != 0, the obstacle belongs to a component.
   */
  public ObstacleArea insertObstacle(
      Area area, int layer, int clearanceClassIndex, FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_obstacle: area is null");
      return null;
    }
    ObstacleArea obs =
        new ObstacleArea(
            area, layer, Vector.ZERO, 0, false, clearanceClassIndex, 0, 0, null, fixedState, this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts an obstacle belonging to a component and associated with specific nets into the board.
   */
  public ObstacleArea insertObstacle(
      Area area,
      int layer,
      int[] netNumbers,
      int clearanceClassIndex,
      int componentId,
      String name,
      FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_obstacle: area is null");
      return null;
    }
    ObstacleArea obs =
        new ObstacleArea(
            area,
            layer,
            Vector.ZERO,
            0,
            false,
            netNumbers,
            clearanceClassIndex,
            0,
            componentId,
            name,
            fixedState,
            this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts an obstacle belonging to a component into the board name is to identify the
   * corresponding ObstacleArea in the component package.
   */
  public ObstacleArea insertObstacle(
      Area area,
      int layer,
      Vector translation,
      double rotationInDegree,
      boolean sideChanged,
      int clearanceClassIndex,
      int componentId,
      String name,
      FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_obstacle: area is null");
      return null;
    }
    ObstacleArea obs =
        new ObstacleArea(
            area,
            layer,
            translation,
            rotationInDegree,
            sideChanged,
            clearanceClassIndex,
            0,
            componentId,
            name,
            fixedState,
            this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts a via obstacle area into the board , whose geometry is described by a polygonal shape,
   * which may have holes.
   */
  public ViaObstacleArea insertViaObstacle(
      Area area, int layer, int clearanceClassIndex, FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_via_obstacle: area is null");
      return null;
    }
    ViaObstacleArea obs =
        new ViaObstacleArea(
            area, layer, Vector.ZERO, 0, false, clearanceClassIndex, 0, 0, null, fixedState, this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts a via obstacle belonging to a component into the board name is to identify the
   * corresponding ObstacleArea in the component package.
   */
  public ViaObstacleArea insertViaObstacle(
      Area area,
      int layer,
      Vector translation,
      double rotationInDegree,
      boolean sideChanged,
      int clearanceClassIndex,
      int componentId,
      String name,
      FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_via_obstacle: area is null");
      return null;
    }
    ViaObstacleArea obs =
        new ViaObstacleArea(
            area,
            layer,
            translation,
            rotationInDegree,
            sideChanged,
            clearanceClassIndex,
            0,
            componentId,
            name,
            fixedState,
            this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts a wire obstacle area into the board, whose geometry is described by a polygonal shape,
   * which may have holes. Vias are allowed in wire obstacle areas, but traces are prohibited.
   */
  public WireObstacleArea insertWireObstacle(
      Area area, int layer, int clearanceClassIndex, FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_wire_obstacle: area is null");
      return null;
    }
    WireObstacleArea obs =
        new WireObstacleArea(
            area, layer, Vector.ZERO, 0, false, clearanceClassIndex, 0, 0, null, fixedState, this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts a wire obstacle belonging to a component into the board. Name is to identify the
   * corresponding ObstacleArea in the component package.
   */
  public WireObstacleArea insertWireObstacle(
      Area area,
      int layer,
      Vector translation,
      double rotationInDegree,
      boolean sideChanged,
      int clearanceClassIndex,
      int componentId,
      String name,
      FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_wire_obstacle: area is null");
      return null;
    }
    WireObstacleArea obs =
        new WireObstacleArea(
            area,
            layer,
            translation,
            rotationInDegree,
            sideChanged,
            clearanceClassIndex,
            0,
            componentId,
            name,
            fixedState,
            this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts a component obstacle area into the board , whose geometry is described by a polygonal
   * shape, which may have holes.
   */
  public ComponentObstacleArea insertComponentObstacle(
      Area area, int layer, int clearanceClassIndex, FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_component_obstacle: area is null");
      return null;
    }
    ComponentObstacleArea obs =
        new ComponentObstacleArea(
            area, layer, Vector.ZERO, 0, false, clearanceClassIndex, 0, 0, null, fixedState, this);
    insertItem(obs);
    return obs;
  }

  /**
   * Inserts a component obstacle belonging to a component into the board. name is to identify the
   * corresponding ObstacleArea in the component package.
   */
  public ComponentObstacleArea insertComponentObstacle(
      Area area,
      int layer,
      Vector translation,
      double rotationInDegree,
      boolean sideChanged,
      int clearanceClassIndex,
      int componentId,
      String name,
      FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_component_obstacle: area is null");
      return null;
    }
    ComponentObstacleArea obs =
        new ComponentObstacleArea(
            area,
            layer,
            translation,
            rotationInDegree,
            sideChanged,
            clearanceClassIndex,
            0,
            componentId,
            name,
            fixedState,
            this);
    insertItem(obs);
    return obs;
  }

  /** Inserts a component outline into the board. */
  public ComponentOutline insertComponentOutline(
      Area area,
      boolean isFront,
      Vector translation,
      double rotationInDegree,
      int componentId,
      boolean isCourtyard,
      boolean isFabrication,
      boolean isClosed,
      FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_component_outline: area is null");
      return null;
    }
    if (!area.isBounded()) {
      FRLogger.warn("BasicBoard.insert_component_outline: area is not bounded");
      return null;
    }
    ComponentOutline outline =
        new ComponentOutline(
            area,
            isFront,
            translation,
            rotationInDegree,
            0,
            componentId,
            isCourtyard,
            isFabrication,
            isClosed,
            fixedState,
            this);
    insertItem(outline);
    return outline;
  }

  /**
   * Inserts a conduction area into the board , whose geometry is described by a polygonal shape,
   * which may have holes. If isObstacle is false, it is possible to route through the conduction
   * area with traces and vias of foreign nets.
   */
  public ConductionArea insertConductionArea(
      Area area,
      int layer,
      int[] netNumbers,
      int clearanceClassIndex,
      boolean isObstacle,
      FixedState fixedState) {
    if (area == null) {
      FRLogger.warn("BasicBoard.insert_conduction_area: area is null");
      return null;
    }
    ConductionArea c =
        new ConductionArea(
            area,
            layer,
            Vector.ZERO,
            0,
            false,
            netNumbers,
            clearanceClassIndex,
            0,
            0,
            null,
            isObstacle,
            fixedState,
            this);
    insertItem(c);
    return c;
  }

  /** Inserts an Outline into the board. */
  public BoardOutline insertOutline(PolylineShape[] outlineShapes, int clearanceClassIndex) {
    BoardOutline result = new BoardOutline(outlineShapes, clearanceClassIndex, 0, this);
    insertItem(result);
    return result;
  }

  /**
   * Expands the board's bounding box so that all placed items (pins, obstacles, conduction areas)
   * are fully contained within the routable bounding box, with a minimum margin.
   */
  public void expandBoundingBoxToIncludeAllItems() {
    IntBox bounds = this.boundingBox;
    boolean changed = false;
    for (Item item : getItems()) {
      IntBox itemBox = item.boundingBox();
      if (itemBox != null && !itemBox.isEmpty() && !bounds.contains(itemBox)) {
        bounds = bounds.union(itemBox);
        changed = true;
      }
    }
    if (changed) {
      this.boundingBox = bounds.offset(1000);
      BoardOutline outline = getOutline();
      if (outline != null) {
        outline.invalidateEdgePinNets();
      }
    }
  }

  /** Returns the outline of the board. */
  public BoardOutline getOutline() {
    return getItemRepository().getOutline();
  }

  /** Drops the outline's cached edge-pin net set and refreshes outline slices after a mutation. */
  public void invalidateEdgePinNetCache() {
    BoardOutline outline = getOutline();
    if (outline != null) {
      outline.invalidateEdgePinNets();
      outline.updateSlicesToTraceWidths();
    }
  }

  /** Removes an item from the board. */
  public void removeItem(Item item) {
    getItemRepository().removeItem(item);
    if (item instanceof Pin || item instanceof BoardOutline) {
      invalidateEdgePinNetCache();
    }
  }

  /** Detaches a movable item, including a component pin, within an existing move snapshot. */
  public void detachItemForMove(Item item) {
    getItemRepository().detachItemForMove(item);
    if (item instanceof Pin || item instanceof BoardOutline) {
      invalidateEdgePinNetCache();
    }
  }

  /**
   * Searches for an item with the specified ID on the board.
   *
   * @param id the ID of the item to search for
   * @return the found item, or null if no such item is found
   */
  public Item getItem(int id) {
    return getItemRepository().getItem(id);
  }

  /** Returns the list of all items on the board. */
  public Collection<Item> getItems() {
    return getItemRepository().getItems();
  }

  /** Returns all connectable items on the board containing netNumber. */
  public Collection<Item> getConnectableItems(int netNumber) {
    return getConnectivityQueries().getConnectableItems(netNumber);
  }

  /** Returns the count of connectable items of the net with number netNumber. */
  public int connectableItemCount(int netNumber) {
    return getConnectivityQueries().connectableItemCount(netNumber);
  }

  /** Returns all items with the input component ID. */
  public Collection<Item> getComponentItems(int componentId) {
    return getConnectivityQueries().getComponentItems(componentId);
  }

  /** Returns all pins with the input component ID. */
  public Collection<Pin> getComponentPins(int componentId) {
    return getConnectivityQueries().getComponentPins(componentId);
  }

  /** Returns the pin with the input component ID and pin index, or null, if no such pin exists. */
  public Pin getPin(int componentId, int pinIndex) {
    return getConnectivityQueries().getPin(componentId, pinIndex);
  }

  /**
   * Removes the items in itemList. Returns false, if some items could not be removed, because they
   * are fixed.
   */
  public boolean removeItems(Collection<Item> itemList) {
    boolean result = true;
    for (Item currentItem : itemList) {
      if (currentItem.isDeletionForbidden() || currentItem.isUserFixed()) {
        // We are not allowed to delete this item
        result = false;
      } else {
        removeItem(currentItem);
      }
    }
    return result;
  }

  /** Returns the list of all conduction areas on the board. */
  public Collection<ConductionArea> getConductionAreas() {
    return getItemRepository().getConductionAreas();
  }

  /**
   * Returns the conduction areas among items that are planes on a power layer, the planes a pad of
   * a plane net drops into through a via. A teardrop or a pour on a signal layer is not one of
   * them: it is reached like any other item of its net.
   */
  public Set<Item> powerLayerPlanes(Collection<Item> items) {
    Set<Item> result = new TreeSet<>();
    for (Item item : items) {
      if (item instanceof ConductionArea area
          && area.getComponentId() <= 0
          && !layerStructure.layers[area.getLayer()].isSignal) {
        result.add(area);
      }
    }
    return result;
  }

  /** Returns the list of all pins on the board. */
  public Collection<Pin> getPins() {
    return getItemRepository().getPins();
  }

  /** Returns the count of all pins on the board without collecting them. */
  public int getPinCount() {
    return getItemRepository().getPinCount();
  }

  /** Returns the list of all pins on the board with only 1 layer. */
  public Collection<Pin> getSmdPins() {
    return getItemRepository().getSmdPins();
  }

  /** Returns the list of all vias on the board. */
  public Collection<Via> getVias() {
    return getItemRepository().getVias();
  }

  /** Returns the count of all vias on the board without collecting them. */
  public int getViaCount() {
    return getItemRepository().getViaCount();
  }

  /** Returns the list of all traces on the board. */
  public Collection<Trace> getTraces() {
    return getItemRepository().getTraces();
  }

  /** Returns the cumulative length of all traces on the board. */
  public double cumulativeTraceLength() {
    return getItemRepository().cumulativeTraceLength();
  }

  /**
   * Combines the connected traces of this net, which have only 1 contact at the connection point.
   * if netNumber {@literal <} 0 traces of all nets are combined.
   */
  public boolean combineTraces(int netNumber) {
    boolean result = false;
    boolean somethingChanged = true;
    while (somethingChanged) {
      somethingChanged = false;
      Iterator<UndoableObjects.UndoableObjectNode> it = itemList.startReadObject();
      for (; ; ) {
        Item currentItem = (Item) itemList.readObject(it);
        if (currentItem == null) {
          break;
        }
        if ((netNumber < 0 || currentItem.containsNet(netNumber))
            && currentItem instanceof Trace trace
            && currentItem.isOnTheBoard()) {
          if (trace.combine()) {
            somethingChanged = true;
            result = true;
            break;
          }
        }
      }
    }
    return result;
  }

  /** Normalizes the traces of this net. */
  public boolean normalizeTraces(int netNumber) {
    if (normalizeSuppressedNetNos == null) {
      normalizeSuppressedNetNos = new HashSet<>();
    }
    if (normalizeSuppressedNetNos.contains(netNumber)) {
      String netName =
          rules != null && rules.nets != null && rules.nets.get(netNumber) != null
              ? rules.nets.get(netNumber).name
              : String.valueOf(netNumber);
      FRLogger.debug(
          "BasicBoard.normalizeTraces: skipping net '"
              + netName
              + "' because normalization already hit the oscillation cap on this board candidate.");
      return false;
    }
    boolean result = false;
    boolean somethingChanged = true;
    int iterationCount = 0;
    while (somethingChanged) {
      if (++iterationCount > MAX_NORMALIZE_ITERATIONS) {
        // Safety valve: after this many passes the outer loop has not converged.
        // This can happen when a pair of traces keeps oscillating between a split state
        // and a re-combined state (e.g. a self-intersecting or zero-length segment that
        // the geometry engine cannot cleanly normalise).  Stop here rather than hanging
        // the board-load thread for minutes.
        String netName =
            rules != null && rules.nets != null && rules.nets.get(netNumber) != null
                ? rules.nets.get(netNumber).name
                : String.valueOf(netNumber);
        FRLogger.warn(
            "BasicBoard.normalizeTraces: reached "
                + MAX_NORMALIZE_ITERATIONS
                + " iterations for net '"
                + netName
                + "' — stopping to prevent hang."
                + " The board geometry for this net may be oscillating (split/combine cycle);"
                + " traces are kept as-is and further normalization for this net is suppressed"
                + " on this board candidate.");
        normalizeSuppressedNetNos.add(netNumber);
        break;
      }
      somethingChanged = false;

      // Collect traces for this net on this iteration to avoid ConcurrentModificationException
      // on the board's itemList during iteration, and to avoid scanning the entire board
      // repeatedly.
      java.util.List<PolylineTrace> netTraces = new java.util.ArrayList<>();
      Iterator<UndoableObjects.UndoableObjectNode> it = itemList.startReadObject();
      for (; ; ) {
        Item currentItem;
        try {
          currentItem = (Item) itemList.readObject(it);
        } catch (ConcurrentModificationException _) {
          // If the board's item list was modified during collection (should be rare during
          // collection itself),
          // set somethingChanged to true to retry from a fresh state.
          somethingChanged = true;
          break;
        }
        if (currentItem == null) {
          break;
        }
        if (currentItem.containsNet(netNumber)
            && currentItem instanceof PolylineTrace currentTrace
            && currentItem.isOnTheBoard()) {
          netTraces.add(currentTrace);
        }
      }

      if (somethingChanged) {
        continue;
      }

      for (PolylineTrace currentTrace : netTraces) {
        if (currentTrace.isOnTheBoard()) {
          if (currentTrace.normalize(null)) {
            somethingChanged = true;
            result = true;
          } else if (!currentTrace.isUserFixed() && this.removeIfCycle(currentTrace)) {
            somethingChanged = true;
            result = true;
          }
        }
      }
    }
    return result;
  }

  /** Normalizes the traces of all nets on the board in a single optimized pass. */
  public boolean normalizeAllTraces() {
    boolean result = false;
    // Group all PolylineTrace items by net
    java.util.Map<Integer, java.util.List<PolylineTrace>> tracesByNet = new java.util.HashMap<>();
    Iterator<UndoableObjects.UndoableObjectNode> it = itemList.startReadObject();
    for (; ; ) {
      Item currentItem;
      try {
        currentItem = (Item) itemList.readObject(it);
      } catch (java.util.ConcurrentModificationException _) {
        // Retry collection if modified
        tracesByNet.clear();
        it = itemList.startReadObject();
        continue;
      }
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof PolylineTrace currentTrace && currentItem.isOnTheBoard()) {
        for (int netNumber : currentTrace.netNumbers) {
          tracesByNet
              .computeIfAbsent(netNumber, k -> new java.util.ArrayList<>())
              .add(currentTrace);
        }
      }
    }

    for (java.util.Map.Entry<Integer, java.util.List<PolylineTrace>> entry :
        tracesByNet.entrySet()) {
      int netNumber = entry.getKey();
      java.util.List<PolylineTrace> netTraces = entry.getValue();
      boolean somethingChanged = true;
      int iterationCount = 0;
      while (somethingChanged) {
        if (++iterationCount > MAX_NORMALIZE_ITERATIONS) {
          String netName =
              rules != null && rules.nets != null && rules.nets.get(netNumber) != null
                  ? rules.nets.get(netNumber).name
                  : String.valueOf(netNumber);
          FRLogger.warn(
              "BasicBoard.normalize_all_traces: reached "
                  + MAX_NORMALIZE_ITERATIONS
                  + " iterations for net '"
                  + netName
                  + "' — stopping to prevent hang.");
          break;
        }
        somethingChanged = false;

        for (PolylineTrace currentTrace : netTraces) {
          if (currentTrace.isOnTheBoard()) {
            if (currentTrace.normalize(null)) {
              somethingChanged = true;
              result = true;
            } else if (!currentTrace.isUserFixed() && this.removeIfCycle(currentTrace)) {
              somethingChanged = true;
              result = true;
            }
          }
        }

        // If something changed, collect the traces for this net again
        if (somethingChanged) {
          netTraces.clear();
          Iterator<UndoableObjects.UndoableObjectNode> it2 = itemList.startReadObject();
          for (; ; ) {
            Item currentItem;
            try {
              currentItem = (Item) itemList.readObject(it2);
            } catch (java.util.ConcurrentModificationException _) {
              netTraces.clear();
              it2 = itemList.startReadObject();
              continue;
            }
            if (currentItem == null) {
              break;
            }
            if (currentItem.containsNet(netNumber)
                && currentItem instanceof PolylineTrace currentTrace
                && currentItem.isOnTheBoard()) {
              netTraces.add(currentTrace);
            }
          }
        }
      }
    }
    return result;
  }

  /**
   * Looks for traces of the input net on the input layer, so that location is on the trace polygon,
   * and splits these traces. Returns false, if no trace was split.
   */
  public boolean splitTraces(Point location, int layer, int netNumber) {
    ItemSelectionFilter filter =
        new ItemSelectionFilter(ItemSelectionFilter.SelectableChoices.TRACES);
    Collection<Item> pickedItems = this.pickItems(location, layer, filter);
    IntOctagon locationShape = TileShape.getInstance(location).boundingOctagon();
    boolean traceSplit = false;
    for (Item currentItem : pickedItems) {
      Trace currentTrace = (Trace) currentItem;
      if (currentTrace.containsNet(netNumber)) {
        Collection<PolylineTrace> splitPieces = currentTrace.split(locationShape);
        if (splitPieces.size() != 1) {
          traceSplit = true;
        }
      }
    }
    return traceSplit;
  }

  /** Returns a Collection of Collections of items forming a connected set. */
  public Collection<Collection<Item>> getConnectedSets(int netNumber) {
    return getConnectivityQueries().getConnectedSets(netNumber);
  }

  /**
   * Returns all SearchTreeObjects on layer layer, which overlap with shape. If layer {@literal <}
   * 0, the layer is ignored
   */
  public Set<SearchTreeObject> overlappingObjects(ConvexShape shape, int layer) {
    return this.searchTreeManager.getDefaultTree().overlappingObjects(shape, layer);
  }

  /**
   * Returns items overlapping a shape prepared for the default search tree, including clearance.
   * When the default tree is compensated, shape must already include its compensation (as does
   * Item.getTileShape()). clearanceClass is the index in the clearance matrix, which describes the
   * required clearance restrictions to other items. The function may also return items, which are
   * nearly overlapping, but do not overlap with exact calculation. If layer {@literal <} 0, the
   * layer is ignored.
   */
  public Set<Item> overlappingItemsWithClearance(
      ConvexShape shape, int layer, int[] ignoreNetNos, int clearanceClass) {
    ShapeSearchTree defaultTree = this.searchTreeManager.getDefaultTree();
    return defaultTree.overlappingItemsWithClearance(shape, layer, ignoreNetNos, clearanceClass);
  }

  /**
   * Returns all items on layer layer, which overlap with area. If layer {@literal <} 0, the layer
   * is ignored
   */
  public Set<Item> overlappingItems(Area area, int layer) {
    Set<Item> result = new TreeSet<>();
    TileShape[] tileShapes = area.splitToConvex();
    for (int i = 0; i < tileShapes.length; i++) {
      Set<SearchTreeObject> currentOverlaps = overlappingObjects(tileShapes[i], layer);
      for (SearchTreeObject currentOverlap : currentOverlaps) {
        if (currentOverlap instanceof Item item) {
          result.add(item);
        }
      }
    }
    return result;
  }

  /**
   * Checks, if an object with shape shape and net nos netNumbers and clearance class
   * clearanceClassIndex can be inserted on layer layer without clearance violation.
   */
  public boolean checkShape(Area shape, int layer, int[] netNumbers, int clearanceClassIndex) {
    TileShape[] tiles = shape.splitToConvex();
    ShapeSearchTree defaultTree = this.searchTreeManager.getDefaultTree();
    for (int i = 0; i < tiles.length; i++) {
      TileShape currentShape = tiles[i];
      if (!currentShape.isContainedIn(boundingBox)) {
        return false;
      }
      // Area input is physical geometry, unlike Item.getTileShape(), which is tree-prepared.
      int compensation = defaultTree.clearanceCompensationValue(clearanceClassIndex, layer);
      TileShape queryShape =
          compensation == 0 ? currentShape : (TileShape) currentShape.enlarge(compensation);
      Set<SearchTreeObject> obstacles = new TreeSet<>();
      defaultTree.overlappingObjectsWithClearance(
          queryShape, layer, netNumbers, clearanceClassIndex, obstacles);
      for (SearchTreeObject currentObject : obstacles) {
        boolean isObstacle = true;
        for (int j = 0; j < netNumbers.length; j++) {
          if (!currentObject.isObstacle(netNumbers[j])) {
            isObstacle = false;
          }
        }
        if (isObstacle) {
          return false;
        }
      }
    }
    return true;
  }

  /**
   * Checks, if a trace line with shape shape and net numbers netNumbers and clearance class
   * clearanceClassIndex can be inserted on layer layer without clearance violation. If contactPins
   * != null, all pins not contained in contactPins are regarded as obstacles, even if they are of
   * the own net.
   */
  public boolean checkTraceShape(
      TileShape shape, int layer, int[] netNumbers, int clearanceClassIndex, Set<Pin> contactPins) {
    if (!shape.isContainedIn(boundingBox)) {
      return false;
    }
    ShapeSearchTree defaultTree = this.searchTreeManager.getDefaultTree();
    Collection<TreeEntry> treeEntries = new LinkedList<>();
    int[] ignoreNetNos = new int[0];
    defaultTree.overlappingTreeEntriesWithClearance(
        shape, layer, ignoreNetNos, clearanceClassIndex, treeEntries);
    for (TreeEntry currentTreeEntry : treeEntries) {
      if (!(currentTreeEntry.object instanceof Item currentItem)) {
        continue;
      }
      if (contactPins != null) {
        if (contactPins.contains(currentItem)) {
          continue;
        }
        if (currentItem instanceof Pin) {
          // The contact pins of the trace should be contained in ignoreItems.
          // Other pins are handled as obstacles to avoid acid traps.
          return false;
        }
      }
      boolean isObstacle = true;
      if (currentItem instanceof BoardOutline outline) {
        isObstacle = !outline.exemptsTrace(currentTreeEntry.shapeIndexInObject, netNumbers);
      } else {
        for (int i = 0; i < netNumbers.length; i++) {
          if (!currentItem.isTraceObstacle(netNumbers[i], currentTreeEntry.shapeIndexInObject)) {
            isObstacle = false;
          }
        }
      }
      if (isObstacle && (currentItem instanceof PolylineTrace) && contactPins != null) {
        // check for traces of foreign nets at tie pins, which will be ignored inside
        // the pin shape
        TileShape intersection = null;
        for (Pin currentContactPin : contactPins) {
          if (currentContactPin.netCount() <= 1 || !currentContactPin.sharesNet(currentItem)) {
            continue;
          }
          if (intersection == null) {
            TileShape obstacleTraceShape =
                currentItem.getTileShape(currentTreeEntry.shapeIndexInObject);
            intersection = shape.intersection(obstacleTraceShape);
          }
          TileShape pinShape = currentContactPin.getTileShapeOnLayer(layer);
          if (pinShape.containsApprox(intersection)) {
            isObstacle = false;
            break;
          }
        }
      }
      if (isObstacle) {
        return false;
      }
    }
    return true;
  }

  /**
   * Checks, if a polyline trace with the input parameters can be inserted without clearance
   * violations.
   */
  public boolean checkPolylineTrace(
      Polyline polyline, int layer, int penHalfWidth, int[] netNumbers, int clearanceClassIndex) {
    Trace tmpTrace =
        new PolylineTrace(
            polyline,
            layer,
            penHalfWidth,
            netNumbers,
            clearanceClassIndex,
            0,
            0,
            FixedState.UNFIXED,
            this);
    Set<Pin> contactPins = tmpTrace.touchingPinsAtEndCorners();
    for (int i = 0; i < tmpTrace.tileShapeCount(); i++) {
      if (!this.checkTraceShape(
          tmpTrace.getTileShape(i), layer, netNumbers, clearanceClassIndex, contactPins)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Checks whether a candidate polyline trace can be placed on the board without clearance
   * violations or self-intersection, while ignoring specified trace IDs (typically the trace
   * currently being replaced in a read-only pre-flight check) and same-net traces that join cleanly
   * at the candidate's splice endpoints.
   *
   * @param polyline candidate trace centerline
   * @param layer board layer index
   * @param penHalfWidth trace half-width in board units
   * @param netNumbers owning net numbers
   * @param clearanceClassIndex clearance class index
   * @param ignoreTraceIds optional trace IDs to ignore during search-tree overlap checks
   * @return true if the candidate polyline is clear of foreign obstacles, board outline violations,
   *     unrelated same-net shorts, and self-clearance collisions
   */
  public boolean checkPolylineTraceIgnoring(
      Polyline polyline,
      int layer,
      int penHalfWidth,
      int[] netNumbers,
      int clearanceClassIndex,
      int[] ignoreTraceIds) {
    if (polyline == null || polyline.cornerCount() < 2) {
      return false;
    }
    return checkPolylineTraceSegmentRangeIgnoring(
        polyline,
        layer,
        penHalfWidth,
        netNumbers,
        clearanceClassIndex,
        ignoreTraceIds,
        0,
        polyline.cornerCount() - 2);
  }

  /**
   * Read-only clearance check for a candidate polyline trace, checking external obstacles only on
   * shapes in {@code [fromShapeIndex, toShapeIndex]} while checking self-clearance across the full
   * trace. Useful when splicing a meander/bump into an existing trace whose unmodified coupled
   * segments may already touch a partner's clearance boundary.
   *
   * @return true if the checked segment range is clear of obstacles and the full trace has no
   *     self-clearance collisions
   */
  public boolean checkPolylineTraceSegmentRangeIgnoring(
      Polyline polyline,
      int layer,
      int penHalfWidth,
      int[] netNumbers,
      int clearanceClassIndex,
      int[] ignoreTraceIds,
      int fromShapeIndex,
      int toShapeIndex) {
    if (polyline == null || polyline.cornerCount() < 2) {
      return false;
    }
    PolylineTrace tmpTrace =
        new PolylineTrace(
            polyline,
            layer,
            penHalfWidth,
            netNumbers,
            clearanceClassIndex,
            0,
            0,
            FixedState.UNFIXED,
            this);
    Set<Pin> contactPins = tmpTrace.touchingPinsAtEndCorners();
    int shapeCount = tmpTrace.tileShapeCount();
    if (shapeCount == 0) {
      return false;
    }
    TileShape[] candidateShapes = new TileShape[shapeCount];
    IntBox[] candidateBoxes = new IntBox[shapeCount];
    for (int i = 0; i < shapeCount; i++) {
      candidateShapes[i] = tmpTrace.getTileShape(i);
      candidateBoxes[i] = candidateShapes[i].boundingBox();
    }

    int clampedFrom = Math.max(0, Math.min(fromShapeIndex, shapeCount - 1));
    int clampedTo = Math.max(clampedFrom, Math.min(toShapeIndex, shapeCount - 1));

    Point candidateStart = polyline.firstCorner();
    Point candidateEnd = polyline.lastCorner();
    Collection<TreeEntry> treeEntries = new LinkedList<>();
    for (int i = clampedFrom; i <= clampedTo; i++) {
      treeEntries.clear();
      if (!this.checkTraceShapeIgnoring(
          candidateShapes[i],
          layer,
          netNumbers,
          clearanceClassIndex,
          contactPins,
          ignoreTraceIds,
          candidateStart,
          candidateEnd,
          treeEntries)) {
        return false;
      }
    }

    return checkCandidateSelfClearance(
        polyline,
        candidateShapes,
        candidateBoxes,
        penHalfWidth,
        clearanceValue(clearanceClassIndex, clearanceClassIndex, layer));
  }

  private boolean checkTraceShapeIgnoring(
      TileShape shape,
      int layer,
      int[] netNumbers,
      int clearanceClassIndex,
      Set<Pin> contactPins,
      int[] ignoreTraceIds,
      Point candidateStart,
      Point candidateEnd,
      Collection<TreeEntry> treeEntries) {
    if (!shape.isContainedIn(boundingBox)) {
      return false;
    }
    ShapeSearchTree defaultTree = this.searchTreeManager.getDefaultTree();
    int[] ignoreNetNos = new int[0];
    defaultTree.overlappingTreeEntriesWithClearance(
        shape, layer, ignoreNetNos, clearanceClassIndex, treeEntries);
    for (TreeEntry currentTreeEntry : treeEntries) {
      if (!(currentTreeEntry.object instanceof Item currentItem)) {
        continue;
      }
      if (containsIntId(ignoreTraceIds, currentItem.getId())) {
        continue;
      }
      if (contactPins != null) {
        if (contactPins.contains(currentItem)) {
          continue;
        }
        if (currentItem instanceof Pin) {
          return false;
        }
      }
      boolean isObstacle = true;
      if (currentItem instanceof BoardOutline outline) {
        isObstacle = !outline.exemptsTrace(currentTreeEntry.shapeIndexInObject, netNumbers);
      } else {
        for (int netNo : netNumbers) {
          if (!currentItem.isTraceObstacle(netNo, currentTreeEntry.shapeIndexInObject)) {
            isObstacle = false;
          }
        }
      }
      if (isObstacle && (currentItem instanceof PolylineTrace) && contactPins != null) {
        TileShape intersection = null;
        for (Pin currentContactPin : contactPins) {
          if (currentContactPin.netCount() <= 1 || !currentContactPin.sharesNet(currentItem)) {
            continue;
          }
          if (intersection == null) {
            TileShape obstacleTraceShape =
                currentItem.getTileShape(currentTreeEntry.shapeIndexInObject);
            intersection = shape.intersection(obstacleTraceShape);
          }
          TileShape pinShape = currentContactPin.getTileShapeOnLayer(layer);
          if (pinShape.containsApprox(intersection)) {
            isObstacle = false;
            break;
          }
        }
      }
      if (isObstacle) {
        return false;
      }
      if (currentItem instanceof Trace sameNetTrace) {
        Point otherStart = sameNetTrace.firstCorner();
        Point otherEnd = sameNetTrace.lastCorner();
        Point shared = null;
        if (otherStart.equals(candidateStart) || otherEnd.equals(candidateStart)) {
          shared = candidateStart;
        } else if (otherStart.equals(candidateEnd) || otherEnd.equals(candidateEnd)) {
          shared = candidateEnd;
        }
        if (shared != null
            && shape.distance(shared.toFloat()) <= 4.0 * sameNetTrace.getHalfWidth() + 2.0) {
          continue;
        }
        TileShape otherShape = sameNetTrace.getTileShape(currentTreeEntry.shapeIndexInObject);
        if (otherShape != null
            && shape.intersects(otherShape)
            && !isInsidePin(shape, otherShape, contactPins, layer)) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean isInsidePin(
      TileShape shape, TileShape otherShape, Set<Pin> contactPins, int layer) {
    if (contactPins == null || contactPins.isEmpty()) {
      return false;
    }
    TileShape intersection = shape.intersection(otherShape);
    if (intersection == null || intersection.isEmpty()) {
      return false;
    }
    for (Pin pin : contactPins) {
      if (pin.getTileShapeOnLayer(layer).containsApprox(intersection)) {
        return true;
      }
    }
    return false;
  }

  private static boolean checkCandidateSelfClearance(
      Polyline polyline,
      TileShape[] shapes,
      IntBox[] boxes,
      int penHalfWidth,
      int sameNetClearance) {
    int count = shapes.length;
    if (count < 3) {
      return true;
    }
    double[] cumLen = new double[count + 1];
    double[] segUx = new double[count];
    double[] segUy = new double[count];
    for (int i = 0; i < count; i++) {
      var a = polyline.corner(i).toFloat();
      var b = polyline.corner(i + 1).toFloat();
      double dx = b.x - a.x;
      double dy = b.y - a.y;
      double len = Math.hypot(dx, dy);
      cumLen[i + 1] = cumLen[i] + len;
      if (len > 0.0) {
        segUx[i] = dx / len;
        segUy[i] = dy / len;
      }
    }
    double cornerSpanThreshold = 2.0 * penHalfWidth + Math.max(0, sameNetClearance);
    for (int i = 0; i < count - 2; i++) {
      IntBox expandedBoxI = boxes[i].offset(Math.max(1, sameNetClearance));
      TileShape expandedShapeI = null;
      for (int j = i + 2; j < count; j++) {
        if (!expandedBoxI.intersects(boxes[j])) {
          continue;
        }
        double arcGap = cumLen[j] - cumLen[i + 1];
        double dirDot = segUx[i] * segUx[j] + segUy[i] * segUy[j];
        // Skip closely spaced adjacent corner bevels/chords unless legs actually reverse (hairpin)
        if (arcGap < cornerSpanThreshold && dirDot > -0.5) {
          continue;
        }
        if (expandedShapeI == null) {
          expandedShapeI =
              sameNetClearance > 0 ? (TileShape) shapes[i].offset(sameNetClearance) : shapes[i];
        }
        if (expandedShapeI.intersects(shapes[j])) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean containsIntId(int[] ids, int targetId) {
    if (ids == null) {
      return false;
    }
    for (int id : ids) {
      if (id == targetId) {
        return true;
      }
    }
    return false;
  }

  /** Returns the layer count of this board. */
  public int getLayerCount() {
    return layerStructure.layers.length;
  }

  /**
   * Returns the list of items on the board, whose shape on layer layer contains the point at
   * location. If layer {@literal <} 0, the layer is ignored. If itemSelectionFilter != null, only
   * items of types selected by the filter are picked.
   */
  public Set<Item> pickItems(Point location, int layer, ItemSelectionFilter filter) {
    TileShape pointShape = TileShape.getInstance(location);
    Collection<SearchTreeObject> overlaps = overlappingObjects(pointShape, layer);
    Set<Item> result = new TreeSet<>();
    for (SearchTreeObject currentObject : overlaps) {
      if (currentObject instanceof Item item) {
        result.add(item);
      }
    }
    if (filter != null) {
      result = filter.filter(result);
    }
    return result;
  }

  /** Checks, if point is contained in the bounding box of this board. */
  public boolean contains(Point point) {
    return point.isContainedIn(boundingBox);
  }

  /**
   * Returns the minimum clearance requested between items of clearance class class1 and class2.
   * class1 and class2 are indices in the clearance matrix.
   */
  public int clearanceValue(int class1, int class2, int layer) {
    if (rules == null || rules.clearanceMatrix == null) {
      return 0;
    }
    return rules.clearanceMatrix.getValue(class1, class2, layer, true);
  }

  /** Returns the biggest half width of all traces on the board. */
  public int getMaxTraceHalfWidth() {
    return maxTraceHalfWidth;
  }

  /** Returns the smallest half width of all traces on the board. */
  public int getMinTraceHalfWidth() {
    return minTraceHalfWidth;
  }

  /** Returns a surrounding box of the geometry of this board. */
  public IntBox getBoundingBox() {
    return boundingBox;
  }

  /** Returns a box containing all items in itemList. */
  public IntBox getBoundingBox(Collection<Item> itemList) {
    IntBox result = IntBox.EMPTY;
    for (Item currentItem : itemList) {
      result = result.union(currentItem.boundingBox());
    }
    return result;
  }

  /** Resets the rectangle, where a graphics update is needed. */
  public void resetGraphicsUpdateBox() {
    updateBox = IntBox.EMPTY;
  }

  /** Gets the rectangle, where a graphics update is needed on the screen. */
  public IntBox getGraphicsUpdateBox() {
    return updateBox;
  }

  /** Enlarges the graphics update box, so that it contains box. */
  public void joinGraphicsUpdateBox(IntBox box) {
    if (updateBox == null) {
      resetGraphicsUpdateBox();
    }
    updateBox = updateBox.union(box);
  }

  /** Starts notifying the observers of any change in the objects list. */
  public void startNotifyObservers() {
    if ((communication != null) && (this.communication.observers != null)) {
      communication.observers.activate();
    }
  }

  /** Ends notifying the observers of changes in the objects list. */
  public void endNotifyObservers() {
    if ((communication != null) && (this.communication.observers != null)) {
      communication.observers.deactivate();
    }
  }

  /** Returns, if the observer of the board items is activated. */
  public boolean observersActive() {
    boolean result;
    if ((communication != null) && (this.communication.observers != null)) {
      result = communication.observers.isActive();
    } else {
      result = false;
    }
    return result;
  }

  /**
   * Turns an obstacle area into a conduction area with net number netNumber If it is convex and has
   * no holes, it is turned into a Pin, else into a conduction area.
   */
  public Connectable makeConductive(ObstacleArea area, int netNumber) {
    Item newItem;
    Area currentArea = area.getRelativeArea();
    int layer = area.getLayer();
    FixedState fixedState = area.getFixedState();
    Vector translation = area.getTranslation();
    double rotation = area.getRotationInDegree();
    boolean sideChanged = area.getSideChanged();
    int[] netNumbers = new int[1];
    netNumbers[0] = netNumber;
    newItem =
        new ConductionArea(
            currentArea,
            layer,
            translation,
            rotation,
            sideChanged,
            netNumbers,
            area.clearanceClassIndex(),
            0,
            area.getComponentId(),
            area.name,
            true,
            fixedState,
            this);
    removeItem(area);
    insertItem(newItem);
    return (Connectable) newItem;
  }

  /** Inserts an item into the board database. */
  public void insertItem(Item item) {
    getItemRepository().insertItem(item);
    if (item instanceof Pin pin) {
      BoardOutline outline = getOutline();
      if (outline != null) {
        outline.invalidateEdgePinNets();
        if (outline.needsEdgeWindow(pin)) {
          outline.updateSlicesToTraceWidths();
        }
      }
    } else if (item instanceof BoardOutline) {
      BoardOutline outline = getOutline();
      if (outline != null) {
        outline.invalidateEdgePinNets();
      }
    }
  }

  /**
   * Stub function overwritten in class RoutingBoard to maintain the autorouter database if
   * necessary.
   */
  public void additionalUpdateAfterChange(Item item) {}

  /**
   * Restores the situation at the previous snapshot. Returns false, if no more undo is possible.
   * Puts the numbers of the changed nets into the set changedNets, if changedNets != null
   */
  public boolean undo(Set<Integer> changedNets) {
    this.components.undo(this.communication.observers);
    Collection<UndoableObjects.Storable> cancelledObjects = new LinkedList<>();
    Collection<UndoableObjects.Storable> restoredObjects = new LinkedList<>();
    boolean result = itemList.undo(cancelledObjects, restoredObjects);
    applyUndoRedoSideEffects(cancelledObjects, restoredObjects, changedNets);
    return result;
  }

  /**
   * Restores the situation before the last undo. Returns false, if no more redo is possible. Puts
   * the numbers of the changed nets into the set changedNets, if changedNets != null
   */
  public boolean redo(Set<Integer> changedNets) {
    this.components.redo(this.communication.observers);
    Collection<UndoableObjects.Storable> cancelledObjects = new LinkedList<>();
    Collection<UndoableObjects.Storable> restoredObjects = new LinkedList<>();
    boolean result = itemList.redo(cancelledObjects, restoredObjects);
    applyUndoRedoSideEffects(cancelledObjects, restoredObjects, changedNets);
    return result;
  }

  private void applyUndoRedoSideEffects(
      Collection<UndoableObjects.Storable> cancelledObjects,
      Collection<UndoableObjects.Storable> restoredObjects,
      Set<Integer> changedNets) {
    Iterator<UndoableObjects.Storable> it = cancelledObjects.iterator();
    while (it.hasNext()) {
      Item currentItem = (Item) it.next();
      searchTreeManager.remove(currentItem);
      routingLedger().noteRemoved(currentItem);
      if ((communication != null) && (communication.observers != null)) {
        communication.observers.notifyDeleted(currentItem);
      }
      if (changedNets != null) {
        for (int i = 0; i < currentItem.netCount(); i++) {
          changedNets.add(currentItem.getNetNumber(i));
        }
      }
    }
    it = restoredObjects.iterator();
    while (it.hasNext()) {
      Item currentItem = (Item) it.next();
      currentItem.board = this;
      searchTreeManager.insert(currentItem);
      routingLedger().noteInserted(currentItem);
      currentItem.clearAutorouteInfo();
      if ((communication != null) && (communication.observers != null)) {
        communication.observers.notifyNew(currentItem);
      }
      if (changedNets != null) {
        for (int i = 0; i < currentItem.netCount(); i++) {
          changedNets.add(currentItem.getNetNumber(i));
        }
      }
    }
    invalidateEdgePinNetCache();
  }

  /** Makes the current board situation restorable by undo. */
  public void generateSnapshot() {
    getSnapshotManager().generateSnapshot();
  }

  /**
   * Removes the top snapshot from the undo stack, so that its situation cannot be restored anymore.
   * Returns false, if no more snapshot could be popped.
   */
  public boolean popSnapshot() {
    return getSnapshotManager().popSnapshot();
  }

  /**
   * Looks if at the input position ends a trace with the input net number, which has no normal
   * contact at that position. Returns null, if no tail is found.
   */
  public Trace getTraceTail(Point location, int layer, int[] netNumbers) {
    TileShape pointShape = TileShape.getInstance(location);
    Collection<SearchTreeObject> foundItems = overlappingObjects(pointShape, layer);
    for (SearchTreeObject currentObject : foundItems) {
      if (currentObject instanceof Trace currentTrace) {
        if (!currentTrace.netsEqual(netNumbers) || currentTrace.hasInteriorContacts()) {
          continue;
        }
        if (currentTrace.firstCorner().equals(location)) {
          Collection<Item> contacts = currentTrace.getStartContacts();
          if (contacts.isEmpty()) {
            return currentTrace;
          }
        }
        if (currentTrace.lastCorner().equals(location)) {
          Collection<Item> contacts = currentTrace.getEndContacts();
          if (contacts.isEmpty()) {
            return currentTrace;
          }
        }
      }
    }
    return null;
  }

  /**
   * Checks, if item item is part of a cycle and remove it together with its connection in this
   * case.
   */
  public boolean removeIfCycle(Trace trace) {
    if (!trace.isOnTheBoard() || trace.isDeletionForbidden()) {
      return false;
    }
    if (!trace.isCycle()) {
      return false;
    }
    Set<Item> connectionItems = trace.getConnectionItems();
    if (!connectionItems.contains(trace)) {
      return false;
    }
    keepJunctionVias(connectionItems);
    // Remove tails at the endpoints after removing the cycle,
    // if there was no tail before.
    int currentLayer = trace.getLayer();
    int[] currentNetNumbers = trace.netNumbers;
    Point[] endCorners = new Point[2];
    endCorners[0] = trace.firstCorner();
    endCorners[1] = trace.lastCorner();
    boolean[] tailAtEndpointBefore = new boolean[2];
    for (int i = 0; i < 2; i++) {
      Trace tail = getTraceTail(endCorners[i], currentLayer, currentNetNumbers);
      tailAtEndpointBefore[i] = tail != null;
    }
    this.removeItems(connectionItems);
    for (int i = 0; i < 2; i++) {
      if (!tailAtEndpointBefore[i]) {
        Trace tail = getTraceTail(endCorners[i], currentLayer, currentNetNumbers);
        if (tail != null) {
          Set<Item> tailItems = tail.getConnectionItems();
          keepJunctionVias(tailItems);
          removeItems(tailItems);
        }
      }
    }
    return true;
  }

  /**
   * getConnectionItems also returns the via at a fork that ends the connection. Such a via still
   * joins the other items it touches (other traces, or a plane its drill passes through): it is
   * taken out of connectionItems, or removing the connection cuts them off from each other.
   */
  private static void keepJunctionVias(Set<Item> connectionItems) {
    Set<Item> walked = Set.copyOf(connectionItems);
    connectionItems.removeIf(item -> item instanceof Via via && touchesItemOutside(via, walked));
  }

  private static boolean touchesItemOutside(Via via, Set<Item> items) {
    for (Item contact : via.getNormalContacts()) {
      if (!items.contains(contact)) {
        return true;
      }
    }
    return false;
  }

  private BoardItemRepository getItemRepository() {
    if (itemRepository == null) {
      itemRepository = new BoardItemRepository(this);
    }
    return itemRepository;
  }

  private BoardConnectivityQueries getConnectivityQueries() {
    if (connectivityQueries == null) {
      connectivityQueries = new BoardConnectivityQueries(this);
    }
    return connectivityQueries;
  }

  private BoardSnapshotManager getSnapshotManager() {
    if (snapshotManager == null) {
      snapshotManager = new BoardSnapshotManager(this);
    }
    return snapshotManager;
  }

  private void readObject(ObjectInputStream stream) throws IOException, ClassNotFoundException {
    stream.defaultReadObject();
    if (this.rules != null && this.rules.getMinHoleToHole() <= 0 && this.communication != null) {
      this.rules.setMinHoleToHole(
          (int)
              Math.round(
                  250.0
                      * Math.max(1, this.communication.resolution)
                      / app.freerouting.board.model.structure.Unit.scale(
                          1.0,
                          this.communication.unit,
                          app.freerouting.board.model.structure.Unit.UM)));
    }
    // insert the items on the board into the search trees
    searchTreeManager = new SearchTreeManager(this);
    normalizeSuppressedNetNos = new HashSet<>();
    itemRepository = null;
    connectivityQueries = null;
    snapshotManager = null;
    for (Item currentItem : this.getItems()) {
      currentItem.board = this;
      searchTreeManager.insert(currentItem);
    }
  }

  /** Deletes all traces and vias from the board. */
  public void deleteAllTracksAndVias() {
    Iterator<UndoableObjects.UndoableObjectNode> it = itemList.startReadObject();
    for (; ; ) {
      UndoableObjects.Storable currentItem = itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof Trace) {
        // delete the trace
        itemList.delete(currentItem);
      }
      if (currentItem instanceof Via) {
        // delete the via
        itemList.delete(currentItem);
      }
    }
  }

  /**
   * Unfills all conduction zones on the board, leaving only their definitions (boundaries) visible.
   * This disables them as routing obstacles and prevents connection stubs from being routed to
   * them.
   */
  public void unfillConductionAreas() {
    this.rules.setIgnoreConduction(true);
    Iterator<UndoableObjects.UndoableObjectNode> it = itemList.startReadObject();
    for (; ; ) {
      UndoableObjects.Storable currentItem = itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof ConductionArea currentConductionArea) {
        currentConductionArea.setIsFilled(false);
        currentConductionArea.setIsObstacle(false);
      }
    }
    this.searchTreeManager.reinsertTreeItems();
  }

  /** Logs a warning if connectable items exist on inactive routing layers. */
  public void areThereItemsOnInactiveLayer(AutorouteControl ctrl) {
    if (this.getLayerCount() > 2) {
      boolean hasSomethingOnInactiveLayer = false;
      Iterator<UndoableObjects.UndoableObjectNode> it = this.itemList.startReadObject();
      for (; ; ) {
        UndoableObjects.Storable currentObject = this.itemList.readObject(it);
        if (currentObject == null) {
          break;
        }
        if (currentObject instanceof PolylineTrace currentItem) {
          // This is a connectable item, like PolylineTrace or Pin
          if (!ctrl.layerActive[currentItem.getLayer()]) {
            hasSomethingOnInactiveLayer = true;
            FRLogger.warn("There is an item on an inactive layer.");
            break;
          }
        }
      }
    }
  }

  /** Returns the number of traces that are not multiples of 45 degrees. */
  public int getNon45DegreeTraceCount() {
    int count = 0;
    for (Item currentObject : getItems()) {
      if (currentObject instanceof PolylineTrace currentTrace) {
        if (!currentTrace.polyline().isMultipleOf45Degree()) {
          ++count;
        }
      }
    }
    return count;
  }

  /**
   * Waits for any asynchronous post-load processing (such as initial DRC scans) to complete before
   * accessing or mutating board data.
   */
  public void awaitPostLoad() {
    if (this.postLoadFuture != null) {
      try {
        this.postLoadFuture.join();
      } catch (Exception e) {
        FRLogger.warn("Exception while waiting for post-load processing: " + e.getMessage());
      }
    }
  }

  /**
   * Draws all items of the board on their visible layers. Called in the overwritten paintComponent
   * method of a class derived from JPanel. The value of layerVisibility is expected between 0 and 1
   * for each layer.
   */
  public enum DominantSide {
    FRONT,
    BACK,
    NONE
  }
}
