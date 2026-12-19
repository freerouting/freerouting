package app.freerouting.board.facade;

import app.freerouting.autoroute.AutorouteAttemptResult;
import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.expansion.CompleteFreeSpaceExpansionRoom;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.autoroute.maze.AutorouteControl.ExpansionCostFactor;
import app.freerouting.autoroute.maze.AutorouteEngine;
import app.freerouting.board.actions.DrillItemMover;
import app.freerouting.board.actions.ForcedViaInserter;
import app.freerouting.board.actions.ItemSelectionFilter;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Connectable;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.ShapeEntrySide;
import app.freerouting.board.optimize.ShoveCheckCache;
import app.freerouting.board.optimize.TraceShover;
import app.freerouting.board.optimize.TraceTightener;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.board.state.ChangedArea;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.datastructures.Stoppable;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.datastructures.UndoableObjects;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.LineSegment;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.Net;
import app.freerouting.rules.ViaInfo;
import app.freerouting.settings.RouterSettings;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The class that represents the board that is being routed. It contains all the data for the board
 * and the methods to manipulate it.
 */
public class RoutingBoard extends BasicBoard implements Serializable {

  private static final long serialVersionUID = 2787095021839108160L;

  public transient app.freerouting.autoroute.RoutingFailureLog failureLog;

  /** The area marked for optimizing the route. */
  public transient ChangedArea changedArea;

  /** Contains the database for the auto-route algorithm. */
  private transient AutorouteEngine autorouteEngine;

  private transient Item shoveFailingObstacle;
  private transient int shoveFailingLayer = -1;
  private transient long shoveFailingObstacleWrites;
  private transient long shoveFailingLayerWrites;
  private transient List<Item> shoveCacheObstacles;
  private transient RoutingBoardOperations operations;
  private transient RoutingBoardSearchFacade searchFacade;
  private transient RoutingBoardUndoFacade undoFacade;

  /**
   * Creates a new instance of a routing Board with surrounding box boundingBox Rules contains the
   * restrictions to obey when inserting items. Among other things it may contain a clearance
   * matrix.
   */
  public RoutingBoard(
      IntBox boundingBox,
      LayerStructure layerStructure,
      PolylineShape[] outlineShapes,
      int outlineClClassNo,
      BoardRules rules,
      Communication boardCommunication) {
    super(boundingBox, layerStructure, outlineShapes, outlineClClassNo, rules, boardCommunication);
    this.failureLog = new app.freerouting.autoroute.RoutingFailureLog();
  }

  /** Maintains the auto-router database after item is inserted, changed, or deleted. */
  @Override
  public void additionalUpdateAfterChange(Item item) {
    if (item == null) {
      return;
    }
    if (this.autorouteEngine == null || !this.autorouteEngine.maintainDatabase) {
      return;
    }
    // Invalidate the free space expansion rooms touching a shape of item.
    int shapeCount = item.treeShapeCount(this.autorouteEngine.autorouteSearchTree);
    for (int i = 0; i < shapeCount; i++) {
      TileShape currentShape = item.getTreeShape(this.autorouteEngine.autorouteSearchTree, i);
      this.autorouteEngine.invalidateDrillPages(currentShape);
      int currentLayer = item.shapeLayer(i);
      Collection<SearchTreeObject> overlaps =
          this.autorouteEngine.autorouteSearchTree.overlappingObjects(currentShape, currentLayer);
      for (SearchTreeObject currentObject : overlaps) {
        if (currentObject instanceof CompleteFreeSpaceExpansionRoom room) {
          this.autorouteEngine.removeCompleteExpansionRoom(room);
        }
      }
    }
    item.clearAutorouteInfo();
  }

  /**
   * Removes the items in itemList and pulls the nearby rubber traces tight. Returns false, if some
   * items could not be removed, because they were fixed.
   */
  public boolean removeItemsAndPullTight(
      Collection<Item> itemList, int tidyWidth, int pullTightAccuracy) {
    return getOperations().removeItemsAndPullTight(itemList, tidyWidth, pullTightAccuracy);
  }

  /** Starts marking the changed areas for optimizing traces. */
  public void startMarkingChangedArea() {
    getOperations().startMarkingChangedArea();
  }

  /** Enlarges the changed area on layer, so that it contains point. */
  public void joinChangedArea(FloatPoint point, int layer) {
    getOperations().joinChangedArea(point, layer);
  }

  /** Marks the whole board as changed. */
  public void markAllChangedArea() {
    getOperations().markAllChangedArea();
  }

  /**
   * Optimizes the route in the internally marked area without a time limit, so that the result does
   * not depend on the speed or load of the machine. The autorouter uses this; the parameters are
   * those of {@link #optChangedArea(int[], IntOctagon, int, ExpansionCostFactor[], Stoppable,
   * int)}.
   */
  public void optChangedArea(
      int[] onlyNetNoArr,
      IntOctagon clipShape,
      int accuracy,
      ExpansionCostFactor[] traceCosts,
      Stoppable stoppableThread) {
    optChangedArea(onlyNetNoArr, clipShape, accuracy, traceCosts, stoppableThread, 0);
  }

  /**
   * Optimizes the route in the internally marked area. If netNumber {@literal >} 0, only traces
   * with net number netNumber are optimized. If clipShape != null the optimizing is restricted to
   * clipShape. traceCosts is used for optimizing vias and may be null. If stoppableThread != null,
   * the algorithm can be requested to be stopped. If timeLimit {@literal >} 0; the algorithm will
   * be stopped after timeLimit Milliseconds.
   */
  public void optChangedArea(
      int[] onlyNetNoArr,
      IntOctagon clipShape,
      int accuracy,
      ExpansionCostFactor[] traceCosts,
      Stoppable stoppableThread,
      int timeLimit) {
    getOperations()
        .optChangedArea(
            onlyNetNoArr, clipShape, accuracy, traceCosts, stoppableThread, timeLimit, null, 0);
  }

  /**
   * Optimizes the route in the internally marked area. If netNumber {@literal >} 0, only traces
   * with net number netNumber are optimized. If clipShape != null the optimizing is restricted to
   * clipShape. traceCosts is used for optimizing vias and may be null. If stoppableThread != null,
   * the algorithm can be requested to be stopped. If timeLimit {@literal >} 0; the algorithm will
   * be stopped after timeLimit Milliseconds. If keepPoint != null, traces on layer keepPointLayer
   * containing keepPoint will also contain this point after optimizing.
   */
  public void optChangedArea(
      int[] onlyNetNoArr,
      IntOctagon clipShape,
      int accuracy,
      ExpansionCostFactor[] traceCosts,
      Stoppable stoppableThread,
      int timeLimit,
      Point keepPoint,
      int keepPointLayer) {
    getOperations()
        .optChangedArea(
            onlyNetNoArr,
            clipShape,
            accuracy,
            traceCosts,
            stoppableThread,
            timeLimit,
            keepPoint,
            keepPointLayer);
  }

  /**
   * Checks if a rectangular boxed trace line segment with the input parameters can be inserted
   * without conflict. If a conflict exists, The result length is the maximal line length from
   * line.a to line.b, which can be inserted without conflict (Integer.MAX_VALUE, if no conflict
   * exists). If onlyNotShovableObstacles, unfixed traces and vias are ignored.
   */
  public double checkTraceSegment(
      Point fromPoint,
      Point toPoint,
      int layer,
      int[] netNumbers,
      int traceHalfWidth,
      int clClassNo,
      boolean onlyNotShovableObstacles) {
    return getSearchFacade()
        .checkTraceSegment(
            fromPoint,
            toPoint,
            layer,
            netNumbers,
            traceHalfWidth,
            clClassNo,
            onlyNotShovableObstacles);
  }

  /**
   * Checks if a trace shape around the input parameters can be inserted without conflict. If a
   * conflict exists, The result length is the maximal line length from line.a to line.b, which can
   * be inserted without conflict (Integer.MAX_VALUE, if no conflict exists). If
   * onlyNotShovableObstacles, unfixed traces and vias are ignored.
   */
  public double checkTraceSegment(
      LineSegment lineSegment,
      int layer,
      int[] netNumbers,
      int traceHalfWidth,
      int clClassNo,
      boolean onlyNotShovableObstacles) {
    return getSearchFacade()
        .checkTraceSegment(
            lineSegment, layer, netNumbers, traceHalfWidth, clClassNo, onlyNotShovableObstacles);
  }

  /**
   * Checks, if item can be translated by vector without producing overlaps or clearance violations.
   */
  public boolean checkMoveItem(Item item, Vector vector, Collection<Item> ignoreItems) {
    return getSearchFacade().checkMoveItem(item, vector, ignoreItems);
  }

  /** Checks, if the net number of item can be changed without producing clearance violations. */
  public boolean checkChangeNet(Item item, int newNetNo) {
    return getSearchFacade().checkChangeNet(item, newNetNo);
  }

  /**
   * Translates drillItem by vector and shoves obstacle traces aside. Returns false, if that was not
   * possible without creating clearance violations. In this case the database may be damaged, so
   * that an undo becomes necessary.
   */
  public boolean moveDrillItem(
      DrillItem drillItem,
      Vector vector,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      int tidyWidth,
      int pullTightAccuracy,
      int pullTightTimeLimit) {
    clearShoveFailingObstacle();
    // unfix the connected shove fixed traces.
    Collection<Item> contactList = drillItem.getNormalContacts();
    for (Item currentContact : contactList) {
      if (currentContact.getFixedState() == FixedState.SHOVE_FIXED) {
        currentContact.setFixedState(FixedState.UNFIXED);
      }
    }

    IntOctagon[] tidyRegion = new IntOctagon[1];
    boolean calculateTidyRegion;
    if (tidyWidth < Integer.MAX_VALUE) {
      tidyRegion[0] = IntOctagon.EMPTY;
      calculateTidyRegion = tidyWidth > 0;
    } else {
      tidyRegion[0] = null;
      calculateTidyRegion = false;
    }
    startMarkingChangedArea();
    if (!DrillItemMover.insertJoiningTidyRegion(
        drillItem, vector, maxRecursionDepth, maxViaRecursionDepth, tidyRegion, this)) {
      return false;
    }
    IntOctagon finalTidyRegion = tidyRegion[0];
    if (calculateTidyRegion && finalTidyRegion != null) {
      finalTidyRegion = finalTidyRegion.enlarge(tidyWidth);
    }
    int[] optNetNoArr;
    if (maxRecursionDepth <= 0) {
      int[] netNumbers = drillItem.netNumbers;
      optNetNoArr = netNumbers;
    } else {
      optNetNoArr = new int[0];
    }
    optChangedArea(optNetNoArr, finalTidyRegion, pullTightAccuracy, null, null, pullTightTimeLimit);
    return true;
  }

  /**
   * Checks, if there is an item nearby sharing a net with netNumbers, from where a routing can
   * start, or where the routing can connect to. If fromItem != null, items, which are connected to
   * fromItem, are ignored. Returns null, if no item is found, If layer {@literal <} 0, the layer is
   * ignored
   */
  public Item pickNearestRoutingItem(Point location, int layer, Item fromItem) {
    return getSearchFacade().pickNearestRoutingItem(location, layer, fromItem);
  }

  /**
   * Shoves aside traces, so that a via with the input parameters can be inserted without clearance
   * violations. If the shove failed, the database may be damaged, so that an undo becomes
   * necessary. Returns false, if the forced via failed.
   */
  public boolean forcedVia(
      ViaInfo viaInfo,
      Point location,
      int[] netNumbers,
      int traceClearanceClassIndex,
      int[] tracePenHalfwidthArr,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      int tidyWidth,
      int pullTightAccuracy,
      int pullTightTimeLimit) {
    clearShoveFailingObstacle();
    this.startMarkingChangedArea();
    boolean result =
        ForcedViaInserter.insert(
            viaInfo,
            location,
            netNumbers,
            traceClearanceClassIndex,
            tracePenHalfwidthArr,
            maxRecursionDepth,
            maxViaRecursionDepth,
            this);
    if (result) {
      IntOctagon tidyClipShape;
      if (tidyWidth < Integer.MAX_VALUE) {
        tidyClipShape = location.surroundingOctagon().enlarge(tidyWidth);
      } else {
        tidyClipShape = null;
      }
      int[] optNetNoArr;
      if (maxRecursionDepth <= 0) {
        optNetNoArr = netNumbers;
      } else {
        optNetNoArr = new int[0];
      }
      this.optChangedArea(
          optNetNoArr, tidyClipShape, pullTightAccuracy, null, null, pullTightTimeLimit);
    }
    return result;
  }

  /**
   * Tries to insert a trace line with the input parameters from fromCorner to toCorner while
   * shoving aside obstacle traces and vias. Returns the last point between fromCorner and toCorner,
   * to which the shove succeeded. Returns null, if the check was inaccurate and an error occurred
   * while inserting, so that the database may be damaged and an undo necessary. searchTree is the
   * shape search tree used in the algorithm.
   */
  public Point insertForcedTraceSegment(
      Point fromCorner,
      Point toCorner,
      int halfWidth,
      int layer,
      int[] netNumbers,
      int clearanceClassIndex,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      int maxSpringOverRecursionDepth,
      int tidyWidth,
      int pullTightAccuracy,
      boolean withCheck,
      TimeLimit timeLimit) {
    if (fromCorner.equals(toCorner)) {
      return toCorner;
    }
    Polyline insertPolyline = new Polyline(fromCorner, toCorner);
    Point okPoint =
        insertForcedTracePolyline(
            insertPolyline,
            halfWidth,
            layer,
            netNumbers,
            clearanceClassIndex,
            maxRecursionDepth,
            maxViaRecursionDepth,
            maxSpringOverRecursionDepth,
            tidyWidth,
            pullTightAccuracy,
            withCheck,
            timeLimit);
    Point result;
    if (okPoint == insertPolyline.firstCorner()) {
      result = fromCorner;
    } else if (okPoint == insertPolyline.lastCorner()) {
      result = toCorner;
    } else {
      result = okPoint;
    }
    return result;
  }

  /**
   * Checks, if a trace polyline with the input parameters can be inserted while shoving aside
   * obstacle traces and vias.
   */
  public boolean checkForcedTracePolyline(
      Polyline polyline,
      int halfWidth,
      int layer,
      int[] netNumbers,
      int clearanceClassIndex,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      int maxSpringOverRecursionDepth) {
    ShapeSearchTree searchTree = searchTreeManager.getDefaultTree();
    int compensatedHalfWidth =
        halfWidth + searchTree.clearanceCompensationValue(clearanceClassIndex, layer);
    TileShape[] traceShapes =
        polyline.offsetShapes(compensatedHalfWidth, 0, polyline.lines.length - 1);
    boolean orthogonalMode = rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE;
    TraceShover shoveTraceAlgo = new TraceShover(this);
    for (int i = 0; i < traceShapes.length; i++) {
      TileShape currentTraceShape = traceShapes[i];
      if (orthogonalMode) {
        currentTraceShape = currentTraceShape.boundingBox();
      }
      ShapeEntrySide fromSide = new ShapeEntrySide(polyline, i + 1, currentTraceShape);

      boolean checkShoveOk =
          shoveTraceAlgo.check(
              currentTraceShape,
              fromSide,
              null,
              layer,
              netNumbers,
              clearanceClassIndex,
              maxRecursionDepth,
              maxViaRecursionDepth,
              maxSpringOverRecursionDepth,
              null);
      if (!checkShoveOk) {
        return false;
      }
    }
    return true;
  }

  /**
   * Tries to insert a trace polyline with the input parameters from while shoving aside obstacle
   * traces and vias. Returns the last corner on the polyline, to which the shove succeeded. Returns
   * null, if the check was inaccurate and an error occurred while inserting, so that the database
   * may be damaged and an undo necessary.
   */
  public Point insertForcedTracePolyline(
      Polyline polyline,
      int halfWidth,
      int layer,
      int[] netNumbers,
      int clearanceClassIndex,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      int maxSpringOverRecursionDepth,
      int tidyWidth,
      int pullTightAccuracy,
      boolean withCheck,
      TimeLimit timeLimit) {
    clearShoveFailingObstacle();
    Point fromCorner = polyline.firstCorner();
    Point toCorner = polyline.lastCorner();
    if (fromCorner == null || toCorner == null) {
      // A degenerate polyline (parallel/near-parallel lines produced while shoving against
      // fixed multi-layer copper) has no well-defined first/last corner -- corner(i) returns
      // null. The trace cannot be inserted; return null so the caller treats this segment as
      // not inserted and reroutes, instead of dereferencing a null corner (NPE at .equals).
      FRLogger.trace(
          "RoutingBoard.insert_forced_trace_polyline: degenerate polyline (null corner), skipping");
      return null;
    }
    if (fromCorner.equals(toCorner)) {
      return toCorner;
    }
    if (!(fromCorner instanceof IntPoint && toCorner instanceof IntPoint)) {
      FRLogger.warn("RoutingBoard.insert_forced_trace_segment: only implemented for IntPoints");
      return fromCorner;
    }
    startMarkingChangedArea();
    // Check, if there ends an item of the same net at fromCorner.
    // If so, its geometry will be used to cut off dog ears of the check shape.
    Trace pickedTrace = null;
    ItemSelectionFilter filter =
        new ItemSelectionFilter(ItemSelectionFilter.SelectableChoices.TRACES);
    Set<Item> pickedItems = this.pickItems(fromCorner, layer, filter);
    if (netNumbers != null && netNumbers.length > 0) {
      FRLogger.trace(
          "compare_trace_insert_forced_sub net="
              + netNumbers[0]
              + ", step=start, pickedSize="
              + pickedItems.size()
              + ", from="
              + fromCorner
              + ", to="
              + toCorner
              + ", idMax="
              + communication.idGenerator.maxGeneratedId());
    }
    if (pickedItems.size() == 1) {
      Trace currentPickedTrace = (Trace) pickedItems.iterator().next();
      if (currentPickedTrace.netsEqual(netNumbers)
          && currentPickedTrace.getHalfWidth() == halfWidth
          && currentPickedTrace.clearanceClassIndex() == clearanceClassIndex
          && (currentPickedTrace instanceof PolylineTrace)) {
        // can combine with the picked trace
        pickedTrace = currentPickedTrace;
      }
    }
    ShapeSearchTree searchTree = searchTreeManager.getDefaultTree();
    int compensatedHalfWidth =
        halfWidth + searchTree.clearanceCompensationValue(clearanceClassIndex, layer);
    TraceShover shoveTraceAlgo = new TraceShover(this);
    Polyline newPolyline =
        shoveTraceAlgo.springOverObstacles(
            polyline, compensatedHalfWidth, layer, netNumbers, clearanceClassIndex, null);
    if (newPolyline == null) {
      if (netNumbers != null && netNumbers.length > 0 && netNumbers[0] == 94) {
        FRLogger.trace(
            "RoutingBoard.insert_forced_trace_polyline",
            "compare_trace_insert_forced_fail",
            "spring_over_obstacles returned null",
            "Net #" + netNumbers[0] + ",Layer #" + layer,
            new Point[] {fromCorner, toCorner});
      }
      return fromCorner;
    }
    Polyline combinedPolyline;
    if (pickedTrace == null) {
      combinedPolyline = newPolyline;
    } else {
      PolylineTrace combineTrace = (PolylineTrace) pickedTrace;
      combinedPolyline = newPolyline.combine(combineTrace.polyline());
    }
    if (combinedPolyline.lines.length < 3) {
      if (netNumbers != null && netNumbers.length > 0 && netNumbers[0] == 94) {
        FRLogger.trace(
            "RoutingBoard.insert_forced_trace_polyline",
            "compare_trace_insert_forced_fail",
            "combinedPolyline.lines.length < 3",
            "Net #" + netNumbers[0] + ",Layer #" + layer,
            new Point[] {fromCorner, toCorner});
      }
      return fromCorner;
    }
    int startShapeNo = combinedPolyline.lines.length - newPolyline.lines.length;
    // calculate the last shapes of combinedPolyline for checking
    TileShape[] traceShapes =
        combinedPolyline.offsetShapes(
            compensatedHalfWidth, startShapeNo, combinedPolyline.lines.length - 1);
    int lastShapeNo = traceShapes.length;
    boolean orthogonalMode = rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE;
    int idBeforeShoveLoop = communication.idGenerator.maxGeneratedId();
    for (int i = 0; i < traceShapes.length; i++) {
      TileShape currentTraceShape = traceShapes[i];
      if (orthogonalMode) {
        currentTraceShape = currentTraceShape.boundingBox();
      }
      ShapeEntrySide fromSide =
          new ShapeEntrySide(
              combinedPolyline,
              combinedPolyline.cornerCount() - traceShapes.length - 1 + i,
              currentTraceShape);
      if (withCheck) {
        boolean checkShoveOk =
            shoveTraceAlgo.check(
                currentTraceShape,
                fromSide,
                null,
                layer,
                netNumbers,
                clearanceClassIndex,
                maxRecursionDepth,
                maxViaRecursionDepth,
                maxSpringOverRecursionDepth,
                timeLimit);
        if (!checkShoveOk) {
          lastShapeNo = i;
          break;
        }
      }
      int idBeforeShove = communication.idGenerator.maxGeneratedId();
      boolean insertOk =
          shoveTraceAlgo.insert(
              currentTraceShape,
              fromSide,
              layer,
              netNumbers,
              clearanceClassIndex,
              null,
              maxRecursionDepth,
              maxViaRecursionDepth,
              maxSpringOverRecursionDepth);
      int idAfterShove = communication.idGenerator.maxGeneratedId();
      if (netNumbers != null && netNumbers.length > 0) {
        FRLogger.trace(
            "compare_trace_shove_shape net="
                + netNumbers[0]
                + ", shapeIdx="
                + i
                + ", idBefore="
                + idBeforeShove
                + ", idAfter="
                + idAfterShove
                + ", delta="
                + (idAfterShove - idBeforeShove));
      }
      if (!insertOk) {
        return null;
      }
    }
    Point newCorner = toCorner;
    if (netNumbers != null && netNumbers.length > 0) {
      FRLogger.trace(
          "compare_trace_insert_forced_sub net="
              + netNumbers[0]
              + ", step=after_shove_loop, shoveLoopDelta="
              + (communication.idGenerator.maxGeneratedId() - idBeforeShoveLoop)
              + ", lastShapeNo="
              + lastShapeNo
              + ", traceShapes.length="
              + traceShapes.length
              + ", idMax="
              + communication.idGenerator.maxGeneratedId());
    }
    if (lastShapeNo < traceShapes.length) {
      // the shove with index lastShapeNo failed.
      // Sample the shove line to a shorter shove distance and try again.
      TileShape lastTraceShape = traceShapes[lastShapeNo];
      if (orthogonalMode) {
        lastTraceShape = lastTraceShape.boundingBox();
      }
      int sampleWidth = 2 * this.getMinTraceHalfWidth();
      FloatPoint lastCorner = newPolyline.cornerApprox(lastShapeNo + 1);
      FloatPoint prevLastCorner = newPolyline.cornerApprox(lastShapeNo);
      double lastSegmentLength = lastCorner.distance(prevLastCorner);
      if (lastSegmentLength > 100 * sampleWidth) {
        // to many cycles to sample
        if (netNumbers != null && netNumbers.length > 0 && netNumbers[0] == 94) {
          FRLogger.trace(
              "RoutingBoard.insert_forced_trace_polyline",
              "compare_trace_insert_forced_fail",
              "too many cycles to sample",
              "Net #" + netNumbers[0] + ",Layer #" + layer,
              new Point[] {fromCorner, toCorner});
        }
        return fromCorner;
      }
      int shapeIndex = combinedPolyline.cornerCount() - traceShapes.length - 1 + lastShapeNo;
      if (lastSegmentLength > sampleWidth) {
        newPolyline =
            newPolyline.shorten(
                newPolyline.lines.length - (traceShapes.length - lastShapeNo - 1), sampleWidth);
        Point currentLastCorner = newPolyline.lastCorner();
        if (!(currentLastCorner instanceof IntPoint)) {
          FRLogger.trace("RoutingBoard.insert_forced_trace_polyline: IntPoint expected");
          if (netNumbers != null && netNumbers.length > 0 && netNumbers[0] == 94) {
            FRLogger.trace(
                "RoutingBoard.insert_forced_trace_polyline",
                "compare_trace_insert_forced_fail",
                "currentLastCorner is not an IntPoint",
                "Net #" + netNumbers[0] + ",Layer #" + layer,
                new Point[] {fromCorner, toCorner});
          }
          return fromCorner;
        }
        newCorner = currentLastCorner;
        if (pickedTrace == null) {
          combinedPolyline = newPolyline;
        } else {
          PolylineTrace combineTrace = (PolylineTrace) pickedTrace;
          combinedPolyline = newPolyline.combine(combineTrace.polyline());
        }
        if (combinedPolyline.lines.length < 3) {
          return newCorner;
        }
        shapeIndex = combinedPolyline.lines.length - 3;
        lastTraceShape = combinedPolyline.offsetShape(compensatedHalfWidth, shapeIndex);
        if (orthogonalMode) {
          lastTraceShape = lastTraceShape.boundingBox();
        }
      }
      ShapeEntrySide fromSide = new ShapeEntrySide(combinedPolyline, shapeIndex, lastTraceShape);
      boolean checkShoveOk =
          shoveTraceAlgo.check(
              lastTraceShape,
              fromSide,
              null,
              layer,
              netNumbers,
              clearanceClassIndex,
              maxRecursionDepth,
              maxViaRecursionDepth,
              maxSpringOverRecursionDepth,
              timeLimit);
      if (!checkShoveOk) {
        if (netNumbers != null && netNumbers.length > 0 && netNumbers[0] == 94) {
          Item shoveFailingObstacle = this.getShoveFailingObstacle();
          FRLogger.trace(
              "RoutingBoard.insert_forced_trace_polyline",
              "compare_trace_insert_forced_fail",
              "checkShoveOk returned false",
              "Net #" + netNumbers[0] + ",Layer #" + layer,
              new Point[] {fromCorner, toCorner});
          FRLogger.trace(
              "RoutingBoard.insert_forced_trace_polyline",
              "compare_trace_insert_forced_obstacle",
              "failing obstacle=" + shoveFailingObstacle,
              "Net #"
                  + netNumbers[0]
                  + ",Layer #"
                  + layer
                  + ",Obstacle="
                  + (shoveFailingObstacle == null
                      ? "null"
                      : shoveFailingObstacle.getClass().getSimpleName()
                          + "#"
                          + shoveFailingObstacle.getId()),
              new Point[] {fromCorner, toCorner});
        }
        return fromCorner;
      }
      boolean insertOk =
          shoveTraceAlgo.insert(
              lastTraceShape,
              fromSide,
              layer,
              netNumbers,
              clearanceClassIndex,
              null,
              maxRecursionDepth,
              maxViaRecursionDepth,
              maxSpringOverRecursionDepth);
      if (!insertOk) {
        FRLogger.trace("RoutingBoard.insert_forced_trace_polyline: shove trace failed");
        return null;
      }
    }
    // insert the new trace segment
    for (int i = 0; i < newPolyline.cornerCount(); i++) {
      joinChangedArea(newPolyline.cornerApprox(i), layer);
    }
    int idBeforeInsert = communication.idGenerator.maxGeneratedId();
    PolylineTrace newTrace =
        insertTraceWithoutCleaning(
            newPolyline, layer, halfWidth, netNumbers, clearanceClassIndex, FixedState.UNFIXED);
    int idAfterInsert = communication.idGenerator.maxGeneratedId();
    boolean combineResult = newTrace.combine();
    int idAfterCombine = communication.idGenerator.maxGeneratedId();
    if (netNumbers != null && netNumbers.length > 0) {
      FRLogger.trace(
          "compare_trace_insert_forced_sub net="
              + netNumbers[0]
              + ", step=insert_and_combine"
              + ", insertDelta="
              + (idAfterInsert - idBeforeInsert)
              + ", combineDelta="
              + (idAfterCombine - idAfterInsert)
              + ", combined="
              + combineResult
              + ", idMax="
              + idAfterCombine);
    }

    IntOctagon tidyRegion = null;
    if (tidyWidth < Integer.MAX_VALUE) {
      tidyRegion = newCorner.surroundingOctagon().enlarge(tidyWidth);
    }
    int[] optNetNoArr;
    if (maxRecursionDepth <= 0) {
      optNetNoArr = netNumbers;
    } else {
      optNetNoArr = new int[0];
    }
    TraceTightener pullTightAlgo =
        TraceTightener.getInstance(
            this, optNetNoArr, tidyRegion, pullTightAccuracy, null, -1, newCorner, layer);

    try {
      // Remove evtl. generated cycles because otherwise pullTight may not work
      // correctly.
      int idBeforeNorm = communication.idGenerator.maxGeneratedId();
      boolean normalizeResult = newTrace != null && newTrace.normalize(changedArea.getArea(layer));
      int idAfterNorm = communication.idGenerator.maxGeneratedId();
      if (netNumbers != null && netNumbers.length > 0) {
        FRLogger.trace(
            "compare_trace_insert_forced_sub net="
                + netNumbers[0]
                + ", step=normalize, result="
                + normalizeResult
                + ", idBefore="
                + idBeforeNorm
                + ", idAfter="
                + idAfterNorm
                + ", delta="
                + (idAfterNorm - idBeforeNorm));
      }
      if (normalizeResult) {

        int idBeforeSplit = communication.idGenerator.maxGeneratedId();
        pullTightAlgo.splitTracesAtKeepPoint();
        int idAfterSplit = communication.idGenerator.maxGeneratedId();
        if (netNumbers != null && netNumbers.length > 0) {
          FRLogger.trace(
              "compare_trace_insert_forced_sub net="
                  + netNumbers[0]
                  + ", step=split_at_keep, idBefore="
                  + idBeforeSplit
                  + ", idAfter="
                  + idAfterSplit
                  + ", delta="
                  + (idAfterSplit - idBeforeSplit));
        }
        // otherwise the new corner may no more be contained in the new trace after
        // optimizing
        ItemSelectionFilter itemFilter =
            new ItemSelectionFilter(ItemSelectionFilter.SelectableChoices.TRACES);
        Set<Item> currentPickedItems = this.pickItems(newCorner, layer, itemFilter);
        newTrace = null;
        if (!currentPickedItems.isEmpty()) {
          Item foundTrace = currentPickedItems.iterator().next();
          if (foundTrace instanceof PolylineTrace trace) {
            newTrace = trace;
          }
        }
      }
    } catch (Exception e) {
      // Max normalization depth is hit for geometrically complex or degenerate trace segments.
      // The router skips the segment and continues; affected connections may remain unrouted.
      FRLogger.trace(
          "RoutingBoard.insert_forced_trace_polyline: A trace could not be normalized"
              + " and was skipped. Cause: "
              + e.getMessage());
    }

    // To avoid, that a separate handling for moving backwards in the own trace line
    // becomes necessary, pull tight is called here.
    if (netNumbers != null && netNumbers.length > 0) {
      ItemSelectionFilter dbgFilter =
          new ItemSelectionFilter(ItemSelectionFilter.SelectableChoices.TRACES);
      Set<Item> dbgBefore = this.pickItems(newCorner, layer, dbgFilter);
      FRLogger.trace(
          "compare_trace_insert_forced_sub net="
              + netNumbers[0]
              + ", step=before_pull_tight, pickedAtEndCorner="
              + dbgBefore.size()
              + ", new_trace_null="
              + (newTrace == null)
              + ", newCorner="
              + newCorner);
    }
    if (tidyWidth > 0 && newTrace != null) {
      newTrace.pullTight(pullTightAlgo);
    }
    if (netNumbers != null && netNumbers.length > 0) {
      ItemSelectionFilter dbgFilter =
          new ItemSelectionFilter(ItemSelectionFilter.SelectableChoices.TRACES);
      Set<Item> dbgAfter = this.pickItems(newCorner, layer, dbgFilter);
      FRLogger.trace(
          "compare_trace_insert_forced_sub net="
              + netNumbers[0]
              + ", step=after_pull_tight, pickedAtEndCorner="
              + dbgAfter.size()
              + ", newCorner="
              + newCorner);
    }
    return newCorner;
  }

  /**
   * Initialises the auto-route database for routing a connection. If retainAutorouteDatabase, the
   * auto-route database is retained and maintained after the algorithm for performance reasons.
   */
  public AutorouteEngine initAutoroute(
      int netNumber,
      int traceClearanceClassIndex,
      Stoppable stoppableThread,
      TimeLimit timeLimit,
      boolean retainAutorouteDatabase) {
    if (this.autorouteEngine == null
        || !retainAutorouteDatabase
        || this.autorouteEngine.autorouteSearchTree.compensatedClearanceClassNo
            != traceClearanceClassIndex) {
      this.autorouteEngine =
          new AutorouteEngine(this, traceClearanceClassIndex, retainAutorouteDatabase);
    }
    this.autorouteEngine.initConnection(netNumber, stoppableThread, timeLimit);
    return this.autorouteEngine;
  }

  /** Clears the auto-route database in case it was retained. */
  public void finishAutoroute() {
    if (this.autorouteEngine != null) {
      this.autorouteEngine.clear();
    }
    this.autorouteEngine = null;
  }

  /**
   * Drops maze/search scratch that snapshot undo does not restore. Optimizer worker-board reuse
   * must call this after each candidate so later items are not evaluated against a leftover engine.
   */
  public void clearTransientAutorouteState() {
    finishAutoroute();
    clearAllItemTemporaryAutorouteData();
    changedArea = null;
    shoveFailingObstacle = null;
    shoveFailingLayer = -1;
  }

  /**
   * Routes automatically item to another item of the same net, to which it is not yet electrically
   * connected. Returns an enum of type AutorouteAttemptState
   */
  public AutorouteAttemptResult autoroute(
      Item item,
      RouterSettings routerSettings,
      int viaCosts,
      Stoppable stoppableThread,
      TimeLimit timeLimit) {
    if (!(item instanceof Connectable) || item.netCount() == 0) {
      return new AutorouteAttemptResult(
          AutorouteAttemptState.NO_CONNECTIONS, "The item '" + item + "' is not connectable.");
    }
    if (item.netCount() > 1) {
      FRLogger.warn("RoutingBoard.autoroute: netCount > 1 not yet implemented");
    }
    int routeNetNo = item.getNetNumber(0);
    AutorouteControl ctrlSettings =
        new AutorouteControl(
            this, routeNetNo, routerSettings, viaCosts, routerSettings.getTraceCosts());
    ctrlSettings.removeUnconnectedVias = false;
    Set<Item> routeStartSet = item.getConnectedSet(routeNetNo);
    Net routeNet = rules.nets.get(routeNetNo);
    Set<Item> routeDestSet = item.getUnconnectedSet(routeNetNo);
    if (routeNet != null
        && routeNet.containsPlane()
        && ConductionArea.coversAllPlanesOfNet(routeStartSet, routeDestSet, routeNetNo)) {
      return new AutorouteAttemptResult(
          AutorouteAttemptState.CONNECTED_TO_PLANE,
          "The item '" + item + "' is connected to every plane of its net.");
    }
    if (routeDestSet.isEmpty()) {
      return new AutorouteAttemptResult(
          AutorouteAttemptState.ALREADY_CONNECTED, "The item '" + item + "' is already connected.");
    }
    SortedSet<Item> rippedItemList = new TreeSet<>();
    AutorouteEngine currentAutorouteEngine =
        initAutoroute(
            item.getNetNumber(0),
            ctrlSettings.traceClearanceClassIndex,
            stoppableThread,
            timeLimit,
            false);
    AutorouteAttemptResult result =
        currentAutorouteEngine.autorouteConnection(
            routeStartSet,
            routeDestSet,
            ctrlSettings,
            rippedItemList,
            null); // null: costs not needed here
    if (result.state == AutorouteAttemptState.ROUTED) {
      optChangedArea(
          new int[] {routeNetNo},
          null,
          routerSettings.tracePullTightAccuracy,
          ctrlSettings.traceCosts,
          stoppableThread);
    }
    return result;
  }

  /**
   * Autoroutes from the input pin until the first via, in case the pin and its connected set has
   * only 1 layer. Ripup is allowed if ripupCosts is {@literal >}= 0. Returns an enum of type
   * AutorouteEngine.AutorouteResult
   */
  public AutorouteAttemptResult fanout(
      Pin pin,
      RouterSettings routerSettings,
      int ripupCosts,
      Stoppable stoppableThread,
      TimeLimit timeLimit) {
    if (pin.firstLayer() != pin.lastLayer() || pin.netCount() != 1) {
      return new AutorouteAttemptResult(
          AutorouteAttemptState.ALREADY_CONNECTED, "The pin '" + pin + "' is already connected.");
    }
    if (pin.hasIgnoredNets()) {
      return new AutorouteAttemptResult(
          AutorouteAttemptState.SKIPPED, "The pin '" + pin + "' belongs to an ignored net class.");
    }
    int pinNetNo = pin.getNetNumber(0);
    int pinLayer = pin.firstLayer();
    Set<Item> pinConnectedSet = pin.getConnectedSet(pinNetNo);
    for (Item currentItem : pinConnectedSet) {
      if (currentItem.firstLayer() != pinLayer || currentItem.lastLayer() != pinLayer) {
        return new AutorouteAttemptResult(
            AutorouteAttemptState.ALREADY_CONNECTED, "The pin '" + pin + "' is already connected.");
      }
    }
    Set<Item> unconnectedSet = pin.getUnconnectedSet(pinNetNo);
    if (unconnectedSet.isEmpty()) {
      return new AutorouteAttemptResult(
          AutorouteAttemptState.NO_UNCONNECTED_NETS, "The pin '" + pin + "' is already connected.");
    }
    app.freerouting.geometry.planar.FloatPoint pinCenter = pin.getCenter().toFloat();
    java.util.List<Item> sortedUnconnectedList = new java.util.ArrayList<>(unconnectedSet);
    sortedUnconnectedList.sort(
        (item1, item2) -> {
          app.freerouting.geometry.planar.IntBox box1 = item1.boundingBox();
          double cx1 = (box1.ll.x + box1.ur.x) / 2.0;
          double cy1 = (box1.ll.y + box1.ur.y) / 2.0;
          double dx1 = cx1 - pinCenter.x;
          double dy1 = cy1 - pinCenter.y;
          double distSq1 = dx1 * dx1 + dy1 * dy1;

          app.freerouting.geometry.planar.IntBox box2 = item2.boundingBox();
          double cx2 = (box2.ll.x + box2.ur.x) / 2.0;
          double cy2 = (box2.ll.y + box2.ur.y) / 2.0;
          double dx2 = cx2 - pinCenter.x;
          double dy2 = cy2 - pinCenter.y;
          double distSq2 = dx2 * dx2 + dy2 * dy2;

          return Double.compare(distSq1, distSq2);
        });

    // A pin of a plane net escapes into its plane: the plane is the first target, and the via
    // that drops into it is priced as a plane via, not as a signal layer change. Sorting by the
    // centre of the bounding box would otherwise always prefer a neighbouring pin of the net,
    // since the centre of a plane is the centre of the board.
    Net pinNet = this.rules.nets.get(pinNetNo);
    boolean planeNet = pinNet != null && pinNet.containsPlane();
    if (planeNet) {
      sortedUnconnectedList.sort(
          (item1, item2) ->
              Boolean.compare(isPlaneOnPowerLayer(item2), isPlaneOnPowerLayer(item1)));
    }
    boolean routedFirst = pinNet != null && pinNet.isRoutedFirst();
    int fanoutViaCosts =
        planeNet
            ? routerSettings.getPlaneViaCosts()
            : (routedFirst ? routerSettings.getPriorityViaCosts() : routerSettings.getViaCosts());
    AutorouteControl ctrlSettings =
        new AutorouteControl(
            this, pinNetNo, routerSettings, fanoutViaCosts, routerSettings.getTraceCosts());
    ctrlSettings.isFanout = true;
    if (routerSettings.fanout != null
        && Boolean.TRUE.equals(routerSettings.fanout.fallbackToBoardVias)
        && ctrlSettings.viaRule != null
        && (pinNet == null
            || pinNet.getNetClass() == null
            || !pinNet.getNetClass().areViasForbidden())) {
      app.freerouting.rules.NetClass pinNetClass =
          this.rules.nets.get(pinNetNo) != null
              ? this.rules.nets.get(pinNetNo).getNetClass()
              : null;
      Integer netViaClearance =
          pinNetClass != null
              ? pinNetClass.defaultItemClearanceClasses.get(
                  app.freerouting.rules.DefaultItemClearanceClasses.ItemClass.VIA)
              : null;
      app.freerouting.rules.ViaRule boardDefaultViaRule =
          !this.rules.viaRules.isEmpty() ? this.rules.viaRules.firstElement() : null;
      ctrlSettings.viaRule =
          fanoutFallbackViaRule(
              ctrlSettings.viaRule,
              boardDefaultViaRule,
              netViaClearance,
              this.rules,
              ctrlSettings.viaPolicy());
      ctrlSettings.rebuildViaInfo(this, fanoutViaCosts, pinNetNo);
    }
    Component pinComponent = this.components.get(pin.getComponentId());
    if (pinComponent != null && pin.name() != null) {
      ctrlSettings.fanoutStartPinName = pinComponent.name + "-" + pin.name();
    } else {
      ctrlSettings.fanoutStartPinName = pin.toString();
    }
    ctrlSettings.fanoutStartPinCenter = pin.getCenter();
    ctrlSettings.fanoutStartPinLayer = pin.firstLayer();
    ctrlSettings.removeUnconnectedVias = false;
    if (ripupCosts >= 0) {
      ctrlSettings.ripupAllowed = true;
      ctrlSettings.ripupCosts = ripupCosts;
    }
    SortedSet<Item> rippedItemList = new TreeSet<>();
    AutorouteEngine currentAutorouteEngine =
        initAutoroute(
            pinNetNo, ctrlSettings.traceClearanceClassIndex, stoppableThread, timeLimit, false);

    AutorouteAttemptResult result = null;
    // plane_as_priority: the pin first drops into its plane through a via of its own; the fanout
    // targets below (closest item, or the whole net at once on a large net) would join it to the
    // nearest pad of the net, typically its decoupling capacitor.
    if (planeNet
        && routerSettings.autorouter != null
        && Boolean.TRUE.equals(routerSettings.autorouter.planeAsPriority)) {
      Set<Item> planes = new java.util.HashSet<>();
      for (Item target : unconnectedSet) {
        if (isPlaneOnPowerLayer(target)) {
          planes.add(target);
        }
      }
      if (!planes.isEmpty()) {
        Set<Item> obstacles = planeEscapeObstacles(pin, pinNetNo, pinConnectedSet, planes);
        obstacles.forEach(obstacle -> obstacle.setPlaneEscapeObstacle(true));
        try {
          result =
              currentAutorouteEngine.autorouteConnection(
                  pinConnectedSet, planes, ctrlSettings, rippedItemList, null);
        } finally {
          obstacles.forEach(obstacle -> obstacle.setPlaneEscapeObstacle(false));
        }
        if (result.state == AutorouteAttemptState.ROUTED) {
          optChangedArea(
              new int[] {pinNetNo},
              null,
              routerSettings.tracePullTightAccuracy,
              ctrlSettings.traceCosts,
              stoppableThread);
          return result;
        }
        if (result.state == AutorouteAttemptState.ALREADY_CONNECTED) {
          return result;
        }
        result = null;
        // rooms and drill pages of the search above saw the obstacles
        currentAutorouteEngine =
            initAutoroute(
                pinNetNo, ctrlSettings.traceClearanceClassIndex, stoppableThread, timeLimit, false);
      }
    }
    if (sortedUnconnectedList.size() <= 4) {
      if (!sortedUnconnectedList.isEmpty()) {
        // 1. Try to route to the closest target first
        Item closestTarget = sortedUnconnectedList.get(0);
        result =
            currentAutorouteEngine.autorouteConnection(
                pinConnectedSet,
                Set.of(closestTarget),
                ctrlSettings,
                rippedItemList,
                null); // null: costs not needed here

        // 2. If that fails and we have other targets, fall back to searching the entire unconnected
        // set at once
        if (result.state != AutorouteAttemptState.ROUTED
            && result.state != AutorouteAttemptState.ALREADY_CONNECTED
            && sortedUnconnectedList.size() > 1) {
          result =
              currentAutorouteEngine.autorouteConnection(
                  pinConnectedSet, unconnectedSet, ctrlSettings, rippedItemList, null);
        }
      }
    } else {
      // For large nets (e.g. power/ground/buses), route to the entire unconnected set at once to
      // avoid CPU thrashing
      result =
          currentAutorouteEngine.autorouteConnection(
              pinConnectedSet, unconnectedSet, ctrlSettings, rippedItemList, null);
    }
    if (result != null
        && result.state == AutorouteAttemptState.FAILED
        && routerSettings.fanout != null
        && Boolean.TRUE.equals(routerSettings.fanout.retryWithoutEscapeWindow)) {
      ctrlSettings.ignoreEscapeWindow = true;
      result =
          currentAutorouteEngine.autorouteConnection(
              pinConnectedSet, unconnectedSet, ctrlSettings, rippedItemList, null);
    }
    if (result == null) {
      result =
          new AutorouteAttemptResult(
              AutorouteAttemptState.FAILED,
              "No target items to route connection.",
              new FailureReason(
                  FailureReason.FailureType.NO_VALID_DESTINATION_ITEMS,
                  "No target items to route connection (net #" + pinNetNo + ")."));
    }

    if (result.state == AutorouteAttemptState.ROUTED) {
      optChangedArea(
          new int[] {pinNetNo},
          null,
          routerSettings.tracePullTightAccuracy,
          ctrlSettings.traceCosts,
          stoppableThread);
    }
    return result;
  }

  /**
   * The copper of its net a plane pad must not reach its plane through, while it searches its own
   * way in ({@code plane_as_priority}): the pads of other packages and everything joined to them.
   * The maze would otherwise cross them as free space, a short trace to a neighbour's via costing
   * less than a via. The pad's own package stays open (pins of one QFN may share a via), and so do
   * the destinations and the pads joined to a destination pad.
   */
  public Set<Item> planeEscapeObstacles(
      Pin pin, int netNo, Set<Item> connectedSet, Set<Item> destinations) {
    Set<Item> open = new java.util.HashSet<>(connectedSet);
    open.addAll(destinations);
    for (Item destination : destinations) {
      if (destination instanceof Pin sharedPin) {
        open.addAll(sharedPin.getConnectedSet(netNo, true));
      }
    }
    for (Pin other : getPins()) {
      if (other.getComponentId() == pin.getComponentId() && other.containsNet(netNo)) {
        open.addAll(other.getConnectedSet(netNo, true));
      }
    }
    Set<Item> obstacles = new java.util.HashSet<>();
    for (Item other : getItems()) {
      if (other.containsNet(netNo) && !(other instanceof ConductionArea) && !open.contains(other)) {
        obstacles.add(other);
      }
    }
    return obstacles;
  }

  private boolean isPlaneOnPowerLayer(Item item) {
    return item instanceof ConductionArea
        && !this.layerStructure.layers[item.firstLayer()].isSignal;
  }

  public static app.freerouting.rules.ViaRule fanoutFallbackViaRule(
      app.freerouting.rules.ViaRule netRule,
      app.freerouting.rules.ViaRule boardRule,
      Integer netViaClearance,
      app.freerouting.rules.BoardRules rules) {
    return fanoutFallbackViaRule(netRule, boardRule, netViaClearance, rules, true, true);
  }

  public static app.freerouting.rules.ViaRule fanoutFallbackViaRule(
      app.freerouting.rules.ViaRule netRule,
      app.freerouting.rules.ViaRule boardRule,
      Integer netViaClearance,
      app.freerouting.rules.BoardRules rules,
      boolean blindViasAllowed,
      boolean buriedViasAllowed) {
    return fanoutFallbackViaRule(
        netRule,
        boardRule,
        netViaClearance,
        rules,
        new app.freerouting.rules.ViaPolicy(
            blindViasAllowed, buriedViasAllowed, true, false, Integer.MAX_VALUE));
  }

  public static app.freerouting.rules.ViaRule fanoutFallbackViaRule(
      app.freerouting.rules.ViaRule netRule,
      app.freerouting.rules.ViaRule boardRule,
      Integer netViaClearance,
      app.freerouting.rules.BoardRules rules,
      app.freerouting.rules.ViaPolicy viaPolicy) {
    app.freerouting.rules.ViaRule combined =
        new app.freerouting.rules.ViaRule(netRule.name + "_fallback");
    for (int i = 0; i < netRule.viaCount(); i++) {
      app.freerouting.rules.ViaInfo via = netRule.getVia(i);
      app.freerouting.core.library.Padstack padstack = via.getPadstack();
      int effectiveLayers =
          viaPolicy.layerCount() == Integer.MAX_VALUE
              ? padstack.boardLayerCount()
              : viaPolicy.layerCount();
      app.freerouting.rules.ViaPolicy rowPolicy =
          effectiveLayers == viaPolicy.layerCount()
              ? viaPolicy
              : new app.freerouting.rules.ViaPolicy(
                  viaPolicy.blindViasAllowed(),
                  viaPolicy.buriedViasAllowed(),
                  viaPolicy.microviasAllowed(),
                  viaPolicy.stackedMicroviasAllowed(),
                  effectiveLayers);
      if (app.freerouting.rules.ViaKind.classify(padstack).isAllowed(rowPolicy)) {
        combined.appendVia(via);
      }
    }
    if (boardRule == null) {
      return combined;
    }
    for (int i = 0; i < boardRule.viaCount(); i++) {
      app.freerouting.rules.ViaInfo boardVia = boardRule.getVia(i);
      app.freerouting.core.library.Padstack boardPadstack = boardVia.getPadstack();
      int effectiveLayers =
          viaPolicy.layerCount() == Integer.MAX_VALUE
              ? boardPadstack.boardLayerCount()
              : viaPolicy.layerCount();
      app.freerouting.rules.ViaPolicy rowPolicy =
          effectiveLayers == viaPolicy.layerCount()
              ? viaPolicy
              : new app.freerouting.rules.ViaPolicy(
                  viaPolicy.blindViasAllowed(),
                  viaPolicy.buriedViasAllowed(),
                  viaPolicy.microviasAllowed(),
                  viaPolicy.stackedMicroviasAllowed(),
                  effectiveLayers);
      if (!app.freerouting.rules.ViaKind.classify(boardPadstack).isAllowed(rowPolicy)) {
        continue;
      }
      if (netViaClearance != null && netViaClearance != boardVia.getClearanceClassIndex()) {
        boolean present = false;
        for (int j = 0; j < combined.viaCount(); j++) {
          app.freerouting.rules.ViaInfo existing = combined.getVia(j);
          if (existing.getPadstack() == boardVia.getPadstack()
              && existing.getClearanceClassIndex() == netViaClearance) {
            present = true;
            break;
          }
        }
        if (!present) {
          combined.appendVia(
              new app.freerouting.rules.ViaInfo(
                  boardVia.getName(),
                  boardVia.getPadstack(),
                  netViaClearance,
                  boardVia.attachSmdAllowed(),
                  rules));
        }
      } else if (!combined.contains(boardVia)) {
        combined.appendVia(boardVia);
      }
    }
    return combined;
  }

  /**
   * Inserts a trace from fromPoint to the nearest point on toTrace. Returns false, if that is not
   * possible without clearance violation.
   */
  public boolean connectToTrace(
      IntPoint fromPoint, Trace toTrace, int penHalfWidth, int clearanceClassIndex) {

    if (!(toTrace instanceof PolylineTrace polylineTrace)) {
      return false; // not yet implemented
    }

    if (polylineTrace.polyline().contains(fromPoint)) {
      // no connection line necessary
      return true;
    }
    LineSegment projectionLine = polylineTrace.polyline().projectionLine(fromPoint);
    if (projectionLine == null) {
      return false;
    }
    Polyline connectionLine = projectionLine.toPolyline();
    if (connectionLine == null || connectionLine.lines.length != 3) {
      return false;
    }
    int traceLayer = toTrace.getLayer();
    if (!this.checkPolylineTrace(
        connectionLine, traceLayer, penHalfWidth, toTrace.netNumbers, clearanceClassIndex)) {
      return false;
    }
    if (this.changedArea != null) {
      for (int i = 0; i < connectionLine.cornerCount(); i++) {
        this.changedArea.join(connectionLine.cornerApprox(i), traceLayer);
      }
    }

    this.insertTrace(
        connectionLine,
        traceLayer,
        penHalfWidth,
        toTrace.netNumbers,
        clearanceClassIndex,
        FixedState.UNFIXED);

    Point firstCorner = toTrace.firstCorner();
    Point lastCorner = toTrace.lastCorner();
    int[] netNumbers = toTrace.netNumbers;
    if (!fromPoint.equals(firstCorner)) {
      Trace tail = this.getTraceTail(firstCorner, traceLayer, netNumbers);
      if (tail != null && !tail.isUserFixed()) {
        this.removeItem(tail);
      }
    }
    if (!fromPoint.equals(lastCorner)) {
      Trace tail = this.getTraceTail(lastCorner, traceLayer, netNumbers);
      if (tail != null && !tail.isUserFixed()) {
        this.removeItem(tail);
      }
    }
    return true;
  }

  /**
   * Checks, if the list items contains traces, which have no contact at their start or end point.
   * Trace with net number exceptNetNo are ignored.
   */
  public boolean containsTraceTails(Collection<Item> items, int[] exceptNetNoArr) {
    for (Item currentObject : items) {
      if (currentObject instanceof Trace currentTrace) {
        if (!currentTrace.netsEqual(exceptNetNoArr)) {
          if (currentTrace.isTail()) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /**
   * Removes all trace tails of the input net. If netNumber {@literal <}= 0, the tails of all nets
   * are removed. Returns true, if something was removed.
   */
  public boolean removeTraceTails(int netNumber, Item.StopConnectionOption stopConnectionOption) {
    SortedSet<Item> stubSet = new TreeSet<>();
    Collection<Item> boardItems = this.getItems();
    for (Item currentItem : boardItems) {
      if (!currentItem.isRoutable()) {
        continue;
      }
      if (currentItem.netCount() != 1) {
        continue;
      }
      if (netNumber > 0 && currentItem.getNetNumber(0) != netNumber) {
        continue;
      }
      if (currentItem.isTail()) {
        // A dangling endpoint is a DRC finding, not permission to delete an entire junction.
        if (currentItem instanceof Trace trace && trace.hasInteriorContacts()) {
          continue;
        }
        if (currentItem instanceof Via) {
          if (stopConnectionOption == Item.StopConnectionOption.VIA) {
            continue;
          }
          if (stopConnectionOption == Item.StopConnectionOption.FANOUT_VIA) {
            if (currentItem.isFanoutVia(null)) {
              continue;
            }
          }
        }
        stubSet.add(currentItem);
      }
    }
    SortedSet<Item> stubConnections = new TreeSet<>();
    for (Item currentItem : stubSet) {
      int itemContactCount = currentItem.getNormalContacts().size();
      if (itemContactCount == 1) {
        stubConnections.addAll(currentItem.getConnectionItems(stopConnectionOption));
      } else {
        // the connected items are no stubs for example if a via is only connected on 1
        // layer,
        // but to several traces.
        stubConnections.add(currentItem);
      }
    }
    if (stubConnections.isEmpty()) {
      return false;
    }
    this.removeItems(stubConnections);
    this.combineTraces(netNumber);
    return true;
  }

  /** Clear all item temporary autoroute data. */
  public void clearAllItemTemporaryAutorouteData() {
    Iterator<UndoableObjects.UndoableObjectNode> it = this.itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      currentItem.clearAutorouteInfo();
    }
  }

  /**
   * Sets, if all conduction areas (power planes) on the board are obstacles for route of foreign
   * nets.
   */
  public void changePlaneAsObstacle(boolean value) {
    boolean targetIgnore = !value;
    boolean somethingChanged = false;
    // Change the isObstacle property of all conduction areas of the board.
    Iterator<UndoableObjects.UndoableObjectNode> it = itemList.startReadObject();
    for (; ; ) {
      Item currentItem = (Item) itemList.readObject(it);
      if (currentItem == null) {
        break;
      }
      if (currentItem instanceof ConductionArea currentConductionArea) {
        Layer currentLayer = layerStructure.layers[currentConductionArea.getLayer()];
        if (currentLayer.isSignal && currentConductionArea.getIsObstacle() != value) {
          currentConductionArea.setIsObstacle(value);
          somethingChanged = true;
        }
      }
    }
    if (this.rules.getIgnoreConduction() != targetIgnore) {
      this.rules.setIgnoreConduction(targetIgnore);
      somethingChanged = true;
    }
    if (somethingChanged) {
      Iterator<UndoableObjects.UndoableObjectNode> clearIt = itemList.startReadObject();
      for (; ; ) {
        Item currentItem = (Item) itemList.readObject(clearIt);
        if (currentItem == null) {
          break;
        }
        if (currentItem instanceof ConductionArea ca) {
          ca.clearDerivedData();
        }
      }
      this.searchTreeManager.reinsertTreeItems();
    }
  }

  /**
   * Sets, if all conduction areas on the board are obstacles for route of foreign nets.
   *
   * @deprecated Use {@link #changePlaneAsObstacle(boolean)} instead.
   */
  @Deprecated
  public void changeConductionIsObstacle(boolean value) {
    changePlaneAsObstacle(value);
  }

  /**
   * Tries to educe the nets of traces and vias, so that the nets are a subset of the nets of the
   * contact items. This is applied to traces and vias with more than 1 net connected to tie pins.
   * Returns true, if the nets of some items were reduced.
   */
  public boolean reduceNetsOfRouteItems() {
    boolean result = false;
    boolean somethingChanged = true;
    while (somethingChanged) {
      somethingChanged = false;
      Iterator<UndoableObjects.UndoableObjectNode> it = itemList.startReadObject();
      for (; ; ) {
        UndoableObjects.Storable currentObject = itemList.readObject(it);
        if (currentObject == null) {
          break;
        }
        Item currentItem = (Item) currentObject;
        if (currentItem.netNumbers.length <= 1 || currentItem.getFixedState().isFix()) {
          continue;
        }
        if (currentObject instanceof Via) {
          Collection<Item> contacts = currentItem.getNormalContacts();
          for (int currentNetNumber : currentItem.netNumbers) {
            for (Item currentContact : contacts) {
              if (!currentContact.containsNet(currentNetNumber)) {
                currentItem.removeFromNet(currentNetNumber);
                somethingChanged = true;
                break;
              }
            }
            if (somethingChanged) {
              break;
            }
          }

        } else if (currentObject instanceof Trace currentTrace) {
          Collection<Item> contacts = currentTrace.getStartContacts();
          for (int i = 0; i < 2; i++) {
            for (int currentNetNumber : currentItem.netNumbers) {
              boolean pinFound = false;
              for (Item currentContact : contacts) {
                if (currentContact instanceof Pin) {
                  pinFound = true;
                  if (!currentContact.containsNet(currentNetNumber)) {
                    currentItem.removeFromNet(currentNetNumber);
                    somethingChanged = true;
                    break;
                  }
                }
              }
              if (!pinFound) { // at tie pins traces may have different nets
                for (Item currentContact : contacts) {
                  if (!(currentContact instanceof Pin)
                      && !currentContact.containsNet(currentNetNumber)) {
                    currentItem.removeFromNet(currentNetNumber);
                    somethingChanged = true;
                    break;
                  }
                }
              }
            }
            if (somethingChanged) {
              break;
            }
            contacts = currentTrace.getEndContacts();
          }
          if (somethingChanged) {
            break;
          }
        }
        if (somethingChanged) {
          result = true;
          break;
        }
      }
    }
    return result;
  }

  /**
   * Erik Gavriluk (freerouting.net): connects netless pads to their footprints' net (FR-102). A
   * netless pad whose copper overlaps a netted pad takes that pad's net. One overlapping pads of
   * several nets is a net tie: it carries every one of those nets, the tie pin the DSN reader
   * builds from a pin the netlist lists under several nets.
   *
   * @param tiePadsOut optional output array where tiePadsOut[0] receives count of tie pads.
   * @return how many pads were assigned.
   */
  public int connectNetlessPadsToTheirFootprintsNet(int[] tiePadsOut) {
    int assigned = 0;
    int tiePads = 0;
    for (Pin pin : new ArrayList<>(getPins())) {
      if (pin.netCount() != 0) {
        continue;
      }
      Set<Integer> nets = new TreeSet<>();
      boolean ownFootprint = true;
      for (Pin other : pin.overlappingNettedPins()) {
        ownFootprint &= (other.getComponentId() == pin.getComponentId());
        for (int i = 0; i < other.netCount(); i++) {
          nets.add(other.getNetNumber(i));
        }
      }
      if (nets.isEmpty()) {
        continue;
      }
      if (nets.size() == 1) {
        pin.assignNetNo(nets.iterator().next());
      } else if (ownFootprint) {
        int[] netArr = nets.stream().mapToInt(Integer::intValue).toArray();
        pin.assignNetNumbers(netArr);
        tiePads++;
      } else {
        continue;
      }
      assigned++;
    }
    if (tiePadsOut != null && tiePadsOut.length > 0) {
      tiePadsOut[0] = tiePads;
    }
    return assigned;
  }

  /** Erik Gavriluk (freerouting.net): connects netless pads to their footprints' net (FR-102). */
  public int connectNetlessPadsToTheirFootprintsNet() {
    return connectNetlessPadsToTheirFootprintsNet(new int[1]);
  }

  /**
   * Erik Gavriluk (freerouting.net): connects netless pads as the input specifies. A board read
   * from KiCad keeps its netless pads netless unless fix_kicad_footprints is set. With
   * fix_kicad_footprints, a group of overlapping netless pads touching pads of one net, all of one
   * footprint, takes that net.
   *
   * @param kicadBoard whether the board is a KiCad board
   * @param fixKicadFootprints whether to fix KiCad footprints by giving netless pads their net
   * @param tiePadsOut optional output array where tiePadsOut[0] receives count of tie pads
   * @return how many pads were assigned
   */
  public int connectNetlessPads(boolean kicadBoard, boolean fixKicadFootprints, int[] tiePadsOut) {
    if (!kicadBoard) {
      return connectNetlessPadsToTheirFootprintsNet(tiePadsOut);
    }
    if (tiePadsOut != null && tiePadsOut.length > 0) {
      tiePadsOut[0] = 0;
    }
    if (!fixKicadFootprints) {
      return 0;
    }
    List<Pin> netless = new ArrayList<>();
    for (Pin p : getPins()) {
      if (p.netCount() == 0) {
        netless.add(p);
      }
    }
    Map<Pin, Integer> index = new IdentityHashMap<>();
    for (int i = 0; i < netless.size(); i++) {
      index.put(netless.get(i), i);
    }
    int[] parent = new int[netless.size()];
    for (int i = 0; i < parent.length; i++) {
      parent[i] = i;
    }
    for (int i = 0; i < netless.size(); i++) {
      for (Pin other : netless.get(i).copperOverlappingPins(o -> o.netCount() == 0)) {
        Integer otherIdx = index.get(other);
        if (otherIdx != null) {
          int rootI = findRoot(parent, i);
          int rootOther = findRoot(parent, otherIdx);
          parent[rootI] = rootOther;
        }
      }
    }
    Map<Integer, List<Pin>> groups = new HashMap<>();
    for (int i = 0; i < netless.size(); i++) {
      int root = findRoot(parent, i);
      groups.computeIfAbsent(root, k -> new ArrayList<>()).add(netless.get(i));
    }
    record PinNetAssignment(Pin pin, int net) {}
    List<PinNetAssignment> assignments = new ArrayList<>();
    for (List<Pin> members : groups.values()) {
      int component = members.getFirst().getComponentId();
      boolean mismatchComponent = false;
      for (Pin m : members) {
        if (m.getComponentId() != component) {
          mismatchComponent = true;
          break;
        }
      }
      if (mismatchComponent) {
        continue;
      }
      List<Pin> netted = new ArrayList<>();
      for (Pin m : members) {
        netted.addAll(m.copperOverlappingPins(o -> o.netCount() != 0));
      }
      if (netted.isEmpty()) {
        continue;
      }
      boolean valid = true;
      int firstNet = netted.getFirst().getNetNumber(0);
      for (Pin o : netted) {
        if (o.getComponentId() != component || o.netCount() != 1 || o.getNetNumber(0) != firstNet) {
          valid = false;
          break;
        }
      }
      if (valid) {
        for (Pin m : members) {
          assignments.add(new PinNetAssignment(m, firstNet));
        }
      }
    }
    for (PinNetAssignment a : assignments) {
      a.pin().assignNetNo(a.net());
    }
    return assignments.size();
  }

  private static int findRoot(int[] parent, int i) {
    if (parent[i] == i) {
      return i;
    }
    return parent[i] = findRoot(parent, parent[i]);
  }

  /**
   * Identifies physically overlapping pins within each footprint and clusters them into net-ties.
   *
   * <p>Pins sharing physical copper on a common layer within the same component (footprint) are
   * assigned a shared positive {@code netTieClusterId}. This enables O(1) clearance exemption and
   * maze routing escape corridors across distinct nets without repeated spatial intersection
   * checks.
   *
   * @return the total number of multi-pin net-tie clusters identified on the board.
   */
  public int clusterNetTies() {
    // 1. Group pins by component ID (excluding board pins with componentId <= 0)
    Map<Integer, List<Pin>> pinsByComponent = new HashMap<>();
    for (Pin pin : getPins()) {
      if (pin.getComponentId() > 0) {
        pinsByComponent.computeIfAbsent(pin.getComponentId(), _ -> new ArrayList<>()).add(pin);
      }
    }

    int nextClusterId = 1;
    int multiPinClusters = 0;

    for (List<Pin> compPins : pinsByComponent.values()) {
      int count = compPins.size();
      if (count <= 1) {
        continue;
      }

      int[] parent = new int[count];
      for (int i = 0; i < count; i++) {
        parent[i] = i;
      }

      // Check pairwise physical copper overlap between pins of the same component
      for (int i = 0; i < count; i++) {
        Pin p1 = compPins.get(i);
        IntBox b1 = p1.boundingBox();
        for (int j = i + 1; j < count; j++) {
          Pin p2 = compPins.get(j);
          if (!p1.sharesLayer(p2) || !b1.intersects(p2.boundingBox())) {
            continue;
          }
          if (pinsOverlapCopper(p1, p2)) {
            int rootI = findRoot(parent, i);
            int rootJ = findRoot(parent, j);
            if (rootI != rootJ) {
              parent[rootI] = rootJ;
            }
          }
        }
      }

      // Group pin indices by their root representative
      Map<Integer, List<Pin>> groups = new HashMap<>();
      for (int i = 0; i < count; i++) {
        int root = findRoot(parent, i);
        groups.computeIfAbsent(root, _ -> new ArrayList<>()).add(compPins.get(i));
      }

      for (List<Pin> cluster : groups.values()) {
        if (cluster.size() > 1) {
          int clusterId = nextClusterId++;
          for (Pin pin : cluster) {
            pin.setNetTieClusterId(clusterId);
          }
          multiPinClusters++;
        }
      }
    }

    return multiPinClusters;
  }

  private static boolean pinsOverlapCopper(Pin p1, Pin p2) {
    for (int i = 0; i < p1.tileShapeCount(); i++) {
      Shape s1 = p1.getShape(i);
      if (s1 == null) {
        continue;
      }
      int layer1 = p1.shapeLayer(i);
      for (int j = 0; j < p2.tileShapeCount(); j++) {
        if (layer1 == p2.shapeLayer(j)) {
          Shape s2 = p2.getShape(j);
          if (s2 != null && s1.intersects(s2)) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /** Returns the obstacle responsible for the last shove to fail. */
  public Item getShoveFailingObstacle() {
    return shoveFailingObstacle;
  }

  public void setShoveFailingObstacle(Item item) {
    shoveFailingObstacle = item;
    shoveFailingObstacleWrites++;
  }

  public int getShoveFailingLayer() {
    return shoveFailingLayer;
  }

  public void setShoveFailingLayer(int layer) {
    shoveFailingLayer = layer;
    shoveFailingLayerWrites++;
  }

  private void clearShoveFailingObstacle() {
    shoveFailingObstacle = null;
    shoveFailingLayer = -1;
    shoveFailingObstacleWrites++;
    shoveFailingLayerWrites++;
  }

  public long getShoveFailingObstacleWrites() {
    return shoveFailingObstacleWrites;
  }

  public long getShoveFailingLayerWrites() {
    return shoveFailingLayerWrites;
  }

  public List<Item> getShoveCacheObstacles() {
    if (shoveCacheObstacles == null) {
      shoveCacheObstacles = new java.util.ArrayList<>();
    }
    return shoveCacheObstacles;
  }

  public ShoveCheckCache getShoveChecks() {
    return ShoveCheckCache.forThread();
  }

  /**
   * Returns, if the auto-route database is maintained outside the auto-route algorithm while
   * changing items on rhe board.
   */
  boolean isMaintainingAutorouteDatabase() {
    return this.autorouteEngine != null;
  }

  /**
   * Sets, if the auto-route database has to be maintained outside the auto-route algorithm while
   * changing items on rhe board.
   */
  void setMaintainingAutorouteDatabase(boolean value) {
    if (value) {

    } else {
      this.autorouteEngine = null;
    }
  }

  @Override
  public boolean undo(Set<Integer> changedNets) {
    return getUndoFacade().undo(changedNets);
  }

  @Override
  public boolean redo(Set<Integer> changedNets) {
    return getUndoFacade().redo(changedNets);
  }

  public BoardStatistics getStatistics() {
    return new BoardStatistics(this);
  }

  public BoardStatistics getStatistics(app.freerouting.settings.RouterSettings settings) {
    boolean blindAllowed = settings == null || settings.getBlindViasAllowed();
    boolean buriedAllowed = settings == null || settings.getBuriedViasAllowed();
    boolean microviaAllowed = settings == null || settings.getMicroviasAllowed();
    return new BoardStatistics(this, blindAllowed, buriedAllowed, microviaAllowed);
  }

  /**
   * Create a deep copy of the routing board. This method is similar to the BasicBoard.clone method,
   * but it copies the routing related values as well.
   */
  public RoutingBoard deepCopy() {
    return getUndoFacade().deepCopy();
  }

  private RoutingBoardOperations getOperations() {
    if (operations == null) {
      operations = new RoutingBoardOperations(this);
    }
    return operations;
  }

  private RoutingBoardSearchFacade getSearchFacade() {
    if (searchFacade == null) {
      searchFacade = new RoutingBoardSearchFacade(this);
    }
    return searchFacade;
  }

  private RoutingBoardUndoFacade getUndoFacade() {
    if (undoFacade == null) {
      undoFacade = new RoutingBoardUndoFacade(this);
    }
    return undoFacade;
  }

  private void readObject(ObjectInputStream stream) throws IOException, ClassNotFoundException {
    stream.defaultReadObject();
    this.failureLog = new app.freerouting.autoroute.RoutingFailureLog();
  }
}
