package app.freerouting.autoroute.maze;

import app.freerouting.autoroute.AutorouteAttemptResult;
import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.AutorouteDiagnostic;
import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.ItemAutorouteInfo;
import app.freerouting.autoroute.drill.DrillPageArray;
import app.freerouting.autoroute.expansion.CompleteExpansionRoom;
import app.freerouting.autoroute.expansion.CompleteFreeSpaceExpansionRoom;
import app.freerouting.autoroute.expansion.ExpansionDoor;
import app.freerouting.autoroute.expansion.ExpansionRoom;
import app.freerouting.autoroute.expansion.IncompleteFreeSpaceExpansionRoom;
import app.freerouting.autoroute.expansion.ObstacleExpansionRoom;
import app.freerouting.autoroute.expansion.SortedRoomNeighbours;
import app.freerouting.autoroute.expansion.TargetItemExpansionDoor;
import app.freerouting.autoroute.path.FoundConnectionInserter;
import app.freerouting.autoroute.path.FoundConnectionLocator;
import app.freerouting.autoroute.path.PlannedConnection;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.datastructures.Stoppable;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Line;
import app.freerouting.geometry.planar.Simplex;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/** Temporary autoroute data stored on the RoutingBoard. */
public class AutorouteEngine {

  public static final int TRACE_WIDTH_TOLERANCE = 2;

  /**
   * The current search tree used in autorouting. It depends on the trac clearance class used in the
   * autoroute algorithm.
   */
  public final ShapeSearchTree autorouteSearchTree;

  /**
   * If maintainDatabase, the autorouter database is maintained after a connection is completed for
   * performance reasons.
   */
  public final boolean maintainDatabase;

  /** The 2-dimensional array of rectangular pages of ExpansionDrills. */
  final DrillPageArray drillPageArray;

  /** The PCB-board of this autoroute algorithm. */
  public final RoutingBoard board;

  /** To be able to stop the expansion algorithm. */
  public Stoppable stoppableThread;

  /** The net number used for routing in this autoroute algorithm. */
  private int netNumber;

  /** To stop the expansion algorithm after a time limit is exceeded. */
  private TimeLimit timeLimit;

  /** The incomplete expansion rooms on the routing board, in insertion order. */
  private SequencedSet<IncompleteFreeSpaceExpansionRoom> incompleteExpansionRooms;

  /** The list of complete expansion rooms on the routing board. */
  private List<CompleteFreeSpaceExpansionRoom> completeExpansionRooms;

  /** The count of expansion rooms created so far. */
  private int expansionRoomInstanceCount;

  /**
   * Creates a new instance of BoardAutorouteEngine. If maintainDatabase, the autorouter database.
   * is maintained after a connection is completed for performance reasons.
   */
  public AutorouteEngine(
      RoutingBoard board, int traceClearanceClassIndex, boolean maintainDatabase) {
    this.board = board;
    this.maintainDatabase = maintainDatabase;
    this.netNumber = -1;
    this.autorouteSearchTree = board.searchTreeManager.getAutorouteTree(traceClearanceClassIndex);
    int maxDrillPageWidth = (int) (5 * board.rules.getDefaultViaDiameter());
    maxDrillPageWidth = Math.max(maxDrillPageWidth, 10000);
    this.drillPageArray = new DrillPageArray(this.board, maxDrillPageWidth);
    this.stoppableThread = null;
  }

  /** Initializes a connection search for the specified net number. */
  public void initConnection(int netNumber, Stoppable stoppableThread, TimeLimit timeLimit) {
    if (this.maintainDatabase) {
      if (netNumber != this.netNumber) {
        if (this.completeExpansionRooms != null) {
          // invalidate the net dependent complete free space expansion rooms.
          Collection<CompleteFreeSpaceExpansionRoom> roomsToRemove = new ArrayList<>();
          for (CompleteFreeSpaceExpansionRoom currentRoom : completeExpansionRooms) {
            if (currentRoom.isNetDependent()) {
              roomsToRemove.add(currentRoom);
            }
          }
          for (CompleteFreeSpaceExpansionRoom currentRoom : roomsToRemove) {
            this.removeCompleteExpansionRoom(currentRoom);
          }
        }
        // invalidate the neighbour rooms of the items of netNumber
        Collection<Item> itemList = this.board.getItems();
        for (Item currentItem : itemList) {
          if (currentItem.containsNet(netNumber)) {
            this.board.additionalUpdateAfterChange(currentItem);
          }
        }
      }
    }
    this.netNumber = netNumber;
    this.stoppableThread = stoppableThread;
    this.timeLimit = timeLimit;
  }

  /**
   * Auto-routes a connection between startSet and destSet. Returns ALREADY_CONNECTED, ROUTED,
   * NOT_ROUTED, or INSERT_ERROR. ripupCosts is an optional map to receive per-ripped-item ripup
   * costs (may be null).
   */
  public AutorouteAttemptResult autorouteConnection(
      Set<Item> startSet,
      Set<Item> destSet,
      AutorouteControl ctrl,
      SortedSet<Item> rippedItemList,
      Map<Item, Integer> ripupCosts) {
    ConnectionSearchOutcome outcome =
        searchAndBacktrack(startSet, destSet, ctrl, rippedItemList, ripupCosts);
    if (outcome.failureResult != null) {
      return outcome.failureResult;
    }

    // Delete the ripped connections while observers see the insert that follows.
    boolean observersActivated = !this.board.observersActive();
    if (observersActivated) {
      this.board.startNotifyObservers();
    }
    ripConnections(board, rippedItemList, ctrl.removeUnconnectedVias);
    FoundConnectionInserter insertFoundConnectionAlgo =
        FoundConnectionInserter.getInstance(outcome.locator, board, ctrl);

    if (observersActivated) {
      this.board.endNotifyObservers();
    }
    if (insertFoundConnectionAlgo == null) {
      return new AutorouteAttemptResult(
          AutorouteAttemptState.FAILED,
          "Failed to route connection between "
              + describeConnection(startSet, destSet)
              + ", because the new connection could not be inserted.",
          new FailureReason(
              FailureReason.FailureType.CONNECTION_INSERTION_FAILED,
              "The found connection could not be inserted into the board."));
    }

    return new AutorouteAttemptResult(AutorouteAttemptState.ROUTED);
  }

  /**
   * Plans a connection between {@code startSet} and {@code destSet} without modifying board copper
   * or removing {@code rippedItemList}. Returns {@code null} when no connection could be found.
   */
  public PlannedConnection findConnectionPlan(
      Set<Item> startSet,
      Set<Item> destSet,
      AutorouteControl ctrl,
      SortedSet<Item> rippedItemList,
      Map<Item, Integer> ripupCosts) {
    ConnectionSearchOutcome outcome =
        searchAndBacktrack(startSet, destSet, ctrl, rippedItemList, ripupCosts);
    if (outcome.failureResult != null || outcome.locator == null) {
      return null;
    }
    return PlannedConnection.from(ctrl.netNumber, outcome.locator, rippedItemList);
  }

  private record ConnectionSearchOutcome(
      FoundConnectionLocator locator, AutorouteAttemptResult failureResult) {}

  private ConnectionSearchOutcome searchAndBacktrack(
      Set<Item> startSet,
      Set<Item> destSet,
      AutorouteControl ctrl,
      SortedSet<Item> rippedItemList,
      Map<Item, Integer> ripupCosts) {
    MazeSearchEngine mazeSearchAlgo;
    try {
      mazeSearchAlgo = MazeSearchEngine.create(startSet, destSet, this, ctrl);
    } catch (Exception e) {
      FRLogger.error(
          "AutorouteEngine.autoroute_connection: Exception in MazeSearchEngine.get_instance", e);
      mazeSearchAlgo = null;
    }

    if (mazeSearchAlgo == null) {
      return new ConnectionSearchOutcome(
          null,
          new AutorouteAttemptResult(
              AutorouteAttemptState.FAILED,
              "Failed to route connection between "
                  + describeConnection(startSet, destSet)
                  + ", because the maze search algorithm could not be created.",
              new FailureReason(
                  FailureReason.FailureType.INITIALIZATION_FAILED,
                  "MazeSearchEngine.create failed for net #" + ctrl.netNumber)));
    }

    if (!mazeSearchAlgo.isInitialized()) {
      // Init gave up: attach the specific reason recorded during init (e.g. the start pin cannot
      // escape, or no valid destination items), falling back to the generic initialization
      // failure when init was aborted by a stop request without a reason.
      FailureReason reason = mazeSearchAlgo.getFailureReason();
      if (reason == null) {
        reason =
            new FailureReason(
                FailureReason.FailureType.INITIALIZATION_FAILED,
                "Maze search initialization failed for net #" + ctrl.netNumber);
      }
      return new ConnectionSearchOutcome(
          null,
          new AutorouteAttemptResult(
              AutorouteAttemptState.FAILED,
              "Failed to route connection between "
                  + describeConnection(startSet, destSet)
                  + ", because the maze search algorithm could not be initialized.",
              reason));
    }

    MazeSearchEngine.Result searchResult = null;
    try {
      searchResult = mazeSearchAlgo.findConnection();
    } catch (Exception e) {
      FRLogger.error(
          "AutorouteEngine.autoroute_connection: Exception in mazeSearchAlgo.find_connection", e);
    }

    if (searchResult != null
        && (ctrl.netNumber == 33 || ctrl.netNumber == 66 || ctrl.netNumber == 67)
        && FRLogger.isTraceEnabled()) {
      String destinationType =
          searchResult.destinationDoor != null
              ? searchResult.destinationDoor.getClass().getSimpleName()
              : "null";
      FRLogger.trace(
          "compare_trace_maze_result_raw net="
              + ctrl.netNumber
              + ", section="
              + searchResult.sectionNoOfDoor
              + ", destination_type="
              + destinationType);
    }

    FoundConnectionLocator autorouteResult = null;
    if (searchResult != null) {
      try {
        autorouteResult =
            FoundConnectionLocator.getInstance(
                searchResult,
                ctrl,
                this.autorouteSearchTree,
                board.rules.getTraceAngleRestriction(),
                rippedItemList,
                ripupCosts);
      } catch (Exception e) {
        FRLogger.error(
            "AutorouteEngine.autoroute_connection: Exception in "
                + "FoundConnectionLocator.get_instance",
            e);
      }
    }

    // Always clean up expansion rooms from the search tree, regardless of search outcome.
    if (!this.maintainDatabase) {
      this.clear();
    } else {
      this.resetAllDoors();
    }

    if (searchResult == null) {
      FailureReason reason = mazeSearchAlgo.getFailureReason();
      if (reason == null) {
        reason =
            new FailureReason(
                FailureReason.FailureType.UNEXPECTED_EXCEPTION,
                "Maze search returned null without a recorded reason (possible internal error).");
      }
      return new ConnectionSearchOutcome(
          null,
          new AutorouteAttemptResult(
              AutorouteAttemptState.FAILED,
              "Failed to route connection between "
                  + describeConnection(startSet, destSet)
                  + ", because no connection was found between their nets.",
              reason));
    }

    if (autorouteResult == null) {
      return new ConnectionSearchOutcome(
          null,
          new AutorouteAttemptResult(
              AutorouteAttemptState.FAILED,
              "Failed to route connection between " + describeConnection(startSet, destSet) + ".",
              new FailureReason(
                  FailureReason.FailureType.CONNECTION_INSERTION_FAILED,
                  "The maze search found a connection, but it could not be backtracked into board"
                      + " items.")));
    }

    if (isDisabledSignalLayer(ctrl, autorouteResult.startLayer)
        || isDisabledSignalLayer(ctrl, autorouteResult.targetLayer)) {
      return new ConnectionSearchOutcome(
          null,
          new AutorouteAttemptResult(
              AutorouteAttemptState.FAILED,
              "Failed to route connection between "
                  + describeConnection(startSet, destSet)
                  + ", because some of their layers are disabled.",
              new FailureReason(
                  FailureReason.FailureType.LAYER_RESTRICTION_CONFLICT,
                  "The connection endpoints lie on layers that are not active routing layers for"
                      + " this net (net-class layer restriction or non-signal plane layer).")));
    }

    if (autorouteResult.connectionItems == null) {
      FRLogger.debug("AutorouteEngine.autoroute_connection: result_items != null expected");
      return new ConnectionSearchOutcome(
          null,
          new AutorouteAttemptResult(
              AutorouteAttemptState.SKIPPED,
              "No new connections were made between "
                  + describeConnection(startSet, destSet)
                  + "."));
    }

    return new ConnectionSearchOutcome(autorouteResult, null);
  }

  /**
   * Removes the connections of {@code rippedItems} the same way a commit does after the maze.
   * Returns the nets whose tails were removed.
   */
  public static Set<Integer> ripConnections(
      RoutingBoard board, Collection<Item> rippedItems, boolean removeUnconnectedVias) {
    SortedSet<Item> rippedConnections = new TreeSet<>();
    Set<Integer> changedNets = new TreeSet<>();
    Item.StopConnectionOption stopConnectionOption =
        removeUnconnectedVias
            ? Item.StopConnectionOption.NONE
            : Item.StopConnectionOption.FANOUT_VIA;
    if (rippedItems != null) {
      for (Item currentRippedItem : rippedItems) {
        if (currentRippedItem == null || !currentRippedItem.isOnTheBoard()) {
          continue;
        }
        rippedConnections.addAll(currentRippedItem.getConnectionItems(stopConnectionOption));
        for (int i = 0; i < currentRippedItem.netCount(); i++) {
          int netNo = currentRippedItem.getNetNumber(i);
          changedNets.add(netNo);
          addCoupledPartnerConnections(
              board,
              netNo,
              currentRippedItem,
              stopConnectionOption,
              rippedConnections,
              changedNets);
        }
      }
    }
    board.removeItems(rippedConnections);
    for (int currentNetNumber : changedNets) {
      board.removeTraceTails(currentNetNumber, stopConnectionOption);
    }
    return changedNets;
  }

  private static void addCoupledPartnerConnections(
      RoutingBoard board,
      int netNo,
      Item rippedItem,
      Item.StopConnectionOption stopConnectionOption,
      SortedSet<Item> rippedConnections,
      Set<Integer> changedNets) {
    if (board.rules == null || board.rules.differentialPairs == null) {
      return;
    }
    DifferentialPair pair = board.rules.differentialPairs.findForNet(netNo);
    if (pair == null || !pair.hasCoupledSpacing()) {
      return;
    }
    Net routeNet = board.rules.nets.get(netNo);
    Net partnerNet = routeNet != null ? pair.getPartner(routeNet) : null;
    if (partnerNet == null) {
      return;
    }
    int partnerNetNo = partnerNet.netNumber;
    IntBox box = rippedItem.boundingBox();
    int pad = (int) Math.ceil(pair.coupledSpacing() * 4.0) + 100;
    IntBox searchBox = box != null ? box.offset(pad) : null;
    for (Item partnerItem : board.getConnectableItems(partnerNetNo)) {
      if (!(partnerItem instanceof Trace || partnerItem instanceof Via)
          || !partnerItem.isOnTheBoard()
          || rippedConnections.contains(partnerItem)) {
        continue;
      }
      if (searchBox == null
          || (partnerItem.boundingBox() != null
              && partnerItem.boundingBox().intersects(searchBox))) {
        rippedConnections.addAll(partnerItem.getConnectionItems(stopConnectionOption));
        changedNets.add(partnerNetNo);
      }
    }
  }

  /**
   * Returns true if a found connection must not start or end on this layer. A signal layer that is
   * not active for this net is off limits. A power layer is never active for routing (traces are
   * not allowed on it), but a via that drops into a plane on that layer is the normal way to
   * connect a plane net, so a connection that starts or ends there is kept.
   */
  private boolean isDisabledSignalLayer(AutorouteControl ctrl, int layer) {
    return !ctrl.layerActive[layer] && board.layerStructure.layers[layer].isSignal;
  }

  private static String describeConnection(Set<Item> startSet, Set<Item> destSet) {
    return String.join(", ", startSet.stream().map(Item::toString).toList())
        + " and "
        + String.join(", ", destSet.stream().map(Item::toString).toList());
  }

  /** Returns the net number of the current connection to route. */
  public int getNetNumber() {
    return this.netNumber;
  }

  /** Returns if the user has stopped the autorouter. */
  public boolean isStopRequested() {
    if (this.timeLimit != null) {
      if (this.timeLimit.limitExceeded()) {
        return true;
      }
    }
    if (this.stoppableThread == null) {
      return false;
    }
    return this.stoppableThread.isStopRequested();
  }

  /** Clears all temporary data. */
  public void clear() {
    if (completeExpansionRooms != null) {
      for (CompleteFreeSpaceExpansionRoom currentRoom : completeExpansionRooms) {
        currentRoom.removeFromTree(this.autorouteSearchTree);
      }
    }
    completeExpansionRooms = null;
    incompleteExpansionRooms = null;
    expansionRoomInstanceCount = 0;
    board.clearAllItemTemporaryAutorouteData();
  }

  /** Emits optional diagnostics for the expansion rooms created so far. */
  public void emitDiagnostics(AutorouteDiagnostic.Sink sink, double intensity) {
    if (sink == null || intensity <= 0 || completeExpansionRooms == null) {
      return;
    }
    for (CompleteFreeSpaceExpansionRoom currentRoom : completeExpansionRooms) {
      currentRoom.emitDiagnostic(sink, intensity);
    }
    Collection<Item> itemList = this.board.getItems();
    for (Item currentItem : itemList) {
      ItemAutorouteInfo autorouteInfo = currentItem.getAutorouteInfo();
      if (autorouteInfo != null) {
        autorouteInfo.emitDiagnostics(sink, intensity);
      }
    }
  }

  /**
   * Creates a new FreeSpaceExpansionRoom and adds it to the room list. Its shape is normally
   * unbounded at construction time of the room. The final (completed) shape will be a subshape of
   * the start shape, which does not overlap with any obstacle, and it is as big as possible.
   */
  public IncompleteFreeSpaceExpansionRoom addIncompleteExpansionRoom(
      TileShape shape, int layer, TileShape containedShape) {
    IncompleteFreeSpaceExpansionRoom newRoom =
        new IncompleteFreeSpaceExpansionRoom(shape, layer, containedShape);
    if (this.incompleteExpansionRooms == null) {
      this.incompleteExpansionRooms = new LinkedHashSet<>();
    }
    this.incompleteExpansionRooms.add(newRoom);
    return newRoom;
  }

  /**
   * Returns the first element in the list of incomplete expansion rooms or null if the list is
   * empty.
   */
  public IncompleteFreeSpaceExpansionRoom getFirstIncompleteExpansionRoom() {
    if (incompleteExpansionRooms == null) {
      return null;
    }
    if (incompleteExpansionRooms.isEmpty()) {
      return null;
    }
    return incompleteExpansionRooms.getFirst();
  }

  /** Removes an incomplete room from the database. */
  public void removeIncompleteExpansionRoom(IncompleteFreeSpaceExpansionRoom room) {
    this.removeAllDoors(room);
    incompleteExpansionRooms.remove(room);
  }

  /**
   * Removes a complete expansion room from the database and creates new incomplete expansion rooms
   * for the neighbours.
   */
  public void removeCompleteExpansionRoom(CompleteFreeSpaceExpansionRoom room) {
    // create new incomplete expansion rooms for all neighbours
    TileShape roomShape = room.getShape();
    int roomLayer = room.getLayer();
    Collection<ExpansionDoor> roomDoors = room.getDoors();
    for (ExpansionDoor currentDoor : roomDoors) {
      ExpansionRoom currentNeighbour = currentDoor.otherRoom(room);
      if (currentNeighbour == null) {
        continue;
      }
      currentNeighbour.removeDoor(currentDoor);
      TileShape neighbourShape = currentNeighbour.getShape();
      TileShape intersection = roomShape.intersection(neighbourShape);
      if (intersection.dimension() == 1) {
        // add a new incomplete room to currentNeighbour.
        int[] touchingSides = roomShape.touchingSides(neighbourShape);
        Line[] lines = new Line[1];
        lines[0] = neighbourShape.borderLine(touchingSides[1]).opposite();
        Simplex newIncompleteRoomShape = Simplex.getInstance(lines);
        IncompleteFreeSpaceExpansionRoom newIncompleteRoom =
            addIncompleteExpansionRoom(newIncompleteRoomShape, roomLayer, intersection);
        ExpansionDoor newDoor = new ExpansionDoor(currentNeighbour, newIncompleteRoom, 1);
        currentNeighbour.addDoor(newDoor);
        newIncompleteRoom.addDoor(newDoor);
      }
    }
    this.removeAllDoors(room);
    room.removeFromTree(this.autorouteSearchTree);
    if (completeExpansionRooms != null) {
      completeExpansionRooms.remove(room);
    } else {
      FRLogger.warn(
          "AutorouteEngine.remove_complete_expansion_room: this.completeExpansionRooms is null");
    }
    this.drillPageArray.invalidate(roomShape);
  }

  /**
   * Completes the shape of room. Returns the resulting rooms after completing the shape. room will
   * no longer exist after this function.
   */
  public Collection<CompleteFreeSpaceExpansionRoom> completeExpansionRoom(
      IncompleteFreeSpaceExpansionRoom room) {

    try {
      final Collection<CompleteFreeSpaceExpansionRoom> result = new ArrayList<>();
      TileShape fromDoorShape = null;
      SearchTreeObject ignoreObject = null;
      Collection<ExpansionDoor> roomDoors = room.getDoors();
      for (ExpansionDoor currentDoor : roomDoors) {
        ExpansionRoom otherRoom = currentDoor.otherRoom(room);
        if (otherRoom instanceof CompleteFreeSpaceExpansionRoom freeRoom
            && currentDoor.dimension == 2) {
          fromDoorShape = currentDoor.getShape();
          ignoreObject = freeRoom;
          break;
        }
      }
      if (FRLogger.isTraceEnabled()) {
        FRLogger.trace(
            "COMPLETE_ROOM input"
                + ", net="
                + this.netNumber
                + ", layer="
                + room.getLayer()
                + ", room_bounds="
                + describeShapeBounds(room.getShape())
                + ", contained_bounds="
                + describeShapeBounds(room.getContainedShape())
                + ", from_door_bounds="
                + describeShapeBounds(fromDoorShape)
                + ", ignoreObject="
                + (ignoreObject == null ? "null" : ignoreObject.getClass().getSimpleName()));
      }
      Collection<IncompleteFreeSpaceExpansionRoom> completedShapes =
          this.autorouteSearchTree.completeShape(room, this.netNumber, ignoreObject, fromDoorShape);
      int initialCandidateIndex = 0;
      for (IncompleteFreeSpaceExpansionRoom initialCandidate : completedShapes) {
        if (FRLogger.isTraceEnabled()) {
          FRLogger.trace(
              "COMPLETE_ROOM initial_candidate"
                  + ", net="
                  + this.netNumber
                  + ", layer="
                  + initialCandidate.getLayer()
                  + ", index="
                  + initialCandidateIndex
                  + ", dimension="
                  + initialCandidate.getShape().dimension()
                  + ", incomplete_bounds="
                  + describeShapeBounds(initialCandidate.getShape())
                  + ", from_door_bounds="
                  + describeShapeBounds(fromDoorShape));
        }
        ++initialCandidateIndex;
      }
      this.removeIncompleteExpansionRoom(room);
      boolean isFirstCompletedRoom = true;
      for (IncompleteFreeSpaceExpansionRoom currentIncompleteRoom : completedShapes) {
        if (currentIncompleteRoom.getShape().dimension() != 2) {
          continue;
        }
        if (isFirstCompletedRoom) {
          isFirstCompletedRoom = false;
          if (FRLogger.isTraceEnabled()) {
            FRLogger.trace(
                "COMPLETE_ROOM first_candidate"
                    + ", net="
                    + this.netNumber
                    + ", layer="
                    + currentIncompleteRoom.getLayer()
                    + ", incomplete_bounds="
                    + describeShapeBounds(currentIncompleteRoom.getShape())
                    + ", from_door_bounds="
                    + describeShapeBounds(fromDoorShape));
          }
          CompleteFreeSpaceExpansionRoom completedRoom =
              this.addCompleteRoom(currentIncompleteRoom);
          if (completedRoom != null) {
            result.add(completedRoom);
          }
        } else {
          // the shape of the first completed room may have changed and may
          // intersect now with the other shapes. Therefore, the completed shapes
          // have to be recalculated.
          Collection<IncompleteFreeSpaceExpansionRoom> currentCompletedShapes =
              this.autorouteSearchTree.completeShape(
                  currentIncompleteRoom, this.netNumber, ignoreObject, fromDoorShape);
          for (IncompleteFreeSpaceExpansionRoom tmpRoom : currentCompletedShapes) {
            if (FRLogger.isTraceEnabled()) {
              FRLogger.trace(
                  "COMPLETE_ROOM recalc_candidate"
                      + ", net="
                      + this.netNumber
                      + ", layer="
                      + tmpRoom.getLayer()
                      + ", incomplete_bounds="
                      + describeShapeBounds(tmpRoom.getShape())
                      + ", from_door_bounds="
                      + describeShapeBounds(fromDoorShape));
            }
            CompleteFreeSpaceExpansionRoom completedRoom = this.addCompleteRoom(tmpRoom);
            if (completedRoom != null) {
              result.add(completedRoom);
            }
          }
        }
      }
      return result;
    } catch (Exception e) {
      FRLogger.error("AutorouteEngine.complete_expansion_room: ", e);
      return new ArrayList<>();
    }
  }

  /** Calculates the doors and adds the completed room to the room database. */
  private CompleteFreeSpaceExpansionRoom addCompleteRoom(IncompleteFreeSpaceExpansionRoom room) {
    CompleteFreeSpaceExpansionRoom completedRoom =
        (CompleteFreeSpaceExpansionRoom) calculateDoors(room);
    if (completedRoom == null || completedRoom.getShape().dimension() != 2) {
      return null;
    }
    if (completeExpansionRooms == null) {
      completeExpansionRooms = new ArrayList<>();
    }
    completeExpansionRooms.add(completedRoom);
    this.autorouteSearchTree.insert(completedRoom);
    if (FRLogger.isTraceEnabled()) {
      FRLogger.trace(
          "COMPLETE_ROOM added"
              + ", net="
              + this.netNumber
              + ", layer="
              + completedRoom.getLayer()
              + ", bounds="
              + describeShapeBounds(completedRoom.getShape()));
    }
    return completedRoom;
  }

  private static String describeShapeBounds(TileShape shape) {
    if (shape == null) {
      return "null";
    }
    IntBox bounds = shape.boundingBox();
    return "[(" + bounds.ll.x + "," + bounds.ll.y + ")..(" + bounds.ur.x + "," + bounds.ur.y + ")]";
  }

  /**
   * Calculates the neighbours of room and inserts doors to the new created neighbour rooms. The
   * shape of the result room may be different to the shape of room.
   */
  private CompleteExpansionRoom calculateDoors(ExpansionRoom room) {
    return SortedRoomNeighbours.complete(room, this);
  }

  /**
   * Completes the shapes of the neighbour rooms of room, so that the doors of room will not change
   * later on.
   */
  public void completeNeighbourRooms(CompleteExpansionRoom room) {
    if (room.getDoors() == null) {
      return;
    }
    // Keep v1.9 semantics: completing a neighbour can mutate door topology, so
    // restart iteration on the updated door set.
    Iterator<ExpansionDoor> it = room.getDoors().iterator();
    while (it.hasNext()) {
      ExpansionDoor currentDoor = it.next();
      // cast to ExpansionRoom because ExpansionDoor.otherRoom works differently with
      // parameter type CompleteExpansionRoom.
      ExpansionRoom neighbourRoom = currentDoor.otherRoom((ExpansionRoom) room);
      if (neighbourRoom == null) {
        continue;
      }
      if (neighbourRoom instanceof IncompleteFreeSpaceExpansionRoom freeRoom) {
        this.completeExpansionRoom(freeRoom);
        it = room.getDoors().iterator();
      } else if (neighbourRoom instanceof ObstacleExpansionRoom obstacleNeighbourRoom) {
        if (!obstacleNeighbourRoom.allDoorsCalculated()) {
          this.calculateDoors(obstacleNeighbourRoom);
          obstacleNeighbourRoom.setDoorsCalculated(true);
        }
      }
    }
  }

  /**
   * Invalidates all drill pages intersecting with shape so they must be recalculated at the next
   * call of getDrills().
   */
  public void invalidateDrillPages(TileShape shape) {
    this.drillPageArray.invalidate(shape);
  }

  /** Removes all doors from room. */
  public void removeAllDoors(ExpansionRoom room) {
    for (ExpansionDoor currentDoor : room.getDoors()) {
      ExpansionRoom otherRoom = currentDoor.otherRoom(room);
      if (otherRoom == null) {
        continue;
      }
      otherRoom.removeDoor(currentDoor);
      if (otherRoom instanceof IncompleteFreeSpaceExpansionRoom freeRoom) {
        this.removeIncompleteExpansionRoom(freeRoom);
      }
    }
    room.clearDoors();
  }

  /**
   * Returns all complete free space expansion rooms with a target door to an item in the set items.
   */
  Set<CompleteFreeSpaceExpansionRoom> getRoomsWithTargetItems(Set<Item> items) {
    Set<CompleteFreeSpaceExpansionRoom> result = new TreeSet<>();
    if (this.completeExpansionRooms != null) {
      for (CompleteFreeSpaceExpansionRoom currentRoom : this.completeExpansionRooms) {
        Collection<TargetItemExpansionDoor> targetDoorList = currentRoom.getTargetDoors();
        for (TargetItemExpansionDoor currentTargetDoor : targetDoorList) {
          Item currentTargetItem = currentTargetDoor.item;
          if (items.contains(currentTargetItem)) {
            result.add(currentRoom);
          }
        }
      }
    }
    return result;
  }

  /** Checks if the internal datastructure is valid. */
  public boolean validate() {
    if (completeExpansionRooms == null) {
      return true;
    }
    boolean result = true;
    for (CompleteFreeSpaceExpansionRoom currentRoom : completeExpansionRooms) {
      if (!currentRoom.validate(this)) {
        result = false;
      }
    }
    return result;
  }

  /**
   * Resets all doors for autorouting the next connection in case the autorouting database is
   * retained.
   */
  private void resetAllDoors() {
    if (this.completeExpansionRooms != null) {
      for (ExpansionRoom currentRoom : this.completeExpansionRooms) {
        currentRoom.resetDoors();
      }
    }
    Collection<Item> itemList = this.board.getItems();
    for (Item currentItem : itemList) {
      ItemAutorouteInfo currentAutorouteInfo = currentItem.getAutorouteInfoPur();
      if (currentAutorouteInfo != null) {
        currentAutorouteInfo.resetDoors();
        currentAutorouteInfo.setPrecalculatedConnection(null);
      }
    }
    this.drillPageArray.reset();
  }

  /** Returns the next expansion room identifier. */
  public int generateRoomIdNo() {
    return ++expansionRoomInstanceCount;
  }
}
