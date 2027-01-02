package app.freerouting.autoroute.maze;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.ItemAutorouteInfo;
import app.freerouting.autoroute.drill.DrillPage;
import app.freerouting.autoroute.drill.ExpansionDrill;
import app.freerouting.autoroute.expansion.CompleteExpansionRoom;
import app.freerouting.autoroute.expansion.CompleteFreeSpaceExpansionRoom;
import app.freerouting.autoroute.expansion.ExpandableObject;
import app.freerouting.autoroute.expansion.ExpansionDoor;
import app.freerouting.autoroute.expansion.FreeSpaceExpansionRoom;
import app.freerouting.autoroute.expansion.IncompleteFreeSpaceExpansionRoom;
import app.freerouting.autoroute.expansion.ObstacleExpansionRoom;
import app.freerouting.autoroute.expansion.TargetItemExpansionDoor;
import app.freerouting.board.actions.ItemSelectionFilter;
import app.freerouting.board.model.items.Connectable;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatLine;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.logger.FRLogger;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/** Class for auto-routing an incomplete connection via a maze search algorithm. */
public class MazeSearchEngine {

  static final int ALREADY_RIPPED_COSTS = 1;

  /** The autoroute engine of this expansion algorithm. */
  public final AutorouteEngine autorouteEngine;

  final AutorouteControl ctrl;

  /** The queue of expanded elements used in this search algorithm. */
  final SortedSet<MazeListElement> mazeExpansionList;

  /**
   * Used for calculating of a good lower bound for the distance between a new MazeExpansionElement
   * and the destination set of the expansion.
   */
  final DestinationDistance destinationDistance;

  /** The search tree for expanding. It is the tree compensated for the current net. */
  final ShapeSearchTree searchTree;

  final Random randomGenerator = new Random();

  final MazeFanoutDiagnostics fanoutDiagnostics;

  /**
   * In a fanout search, the first drill into another net's plane whose via goes on to a signal
   * layer the net may route on; see {@link #fanoutMayStopAt}.
   */
  private MazeListElement firstPlaneDrill;

  private final MazeExpansionEngine expansionEngine;
  private final MazeRipupResolver ripupResolver;

  /** The destination door found by the expanding algorithm. */
  private ExpandableObject destinationDoor;

  private int sectionNoOfDestinationDoor;

  /**
   * When non-null, explains why {@link #findConnection()} returned null for this attempt. Populated
   * only at give-up time; null on success. Per-instance (not shared) so it is safe in multithreaded
   * routing; the optimizer/batch loop aggregates and deduplicates by net.
   */
  private FailureReason failureReason;

  /** True when {@link #init} completed successfully for this instance. */
  private boolean initialized;

  /**
   * Number of drill-layer via expansion attempts (one per {@code expandToOtherLayers} call) and
   * number of via expansion elements accepted into the maze expansion list. Read at give-up time to
   * distinguish {@link FailureReason.FailureType#VIA_PLACEMENT_BLOCKED} from a plain {@link
   * FailureReason.FailureType#CLEARANCE_WALKED_EXHAUSTED}. Two int counters only — no allocation in
   * the expansion hot loop.
   */
  int viaExpansionAttempts;

  int viaExpansionSuccesses;

  /**
   * Primitive counters for obstacle-room rejections and acceptances during {@link
   * #expandNextElement}. Read only at give-up time to distinguish {@link
   * FailureReason.FailureType#RIPUP_DISALLOWED} and {@link FailureReason.FailureType#RIPUP_BLOCKED}
   * from {@link FailureReason.FailureType#CLEARANCE_WALKED_EXHAUSTED} with zero hot-loop
   * allocation.
   */
  int obstacleRoomsBlockedByRipupDisabled;

  int obstacleRoomsBlockedByProtectedOrFixed;

  int rippableRoomsAccepted;

  int doorExpansions;

  /** Creates a new instance of MazeSearchEngine. */
  MazeSearchEngine(AutorouteEngine autorouteEngine, AutorouteControl ctrl) {
    this.autorouteEngine = autorouteEngine;
    this.ctrl = ctrl;
    this.fanoutDiagnostics = new MazeFanoutDiagnostics(ctrl);
    randomGenerator.setSeed(
        ctrl.ripupCosts); // Keep v1.9 deterministic randomization across passes.
    this.searchTree = autorouteEngine.autorouteSearchTree;
    this.expansionEngine = new MazeExpansionEngine(this);
    this.ripupResolver = new MazeRipupResolver(this);
    mazeExpansionList =
        new TreeSet<>() {
          @Override
          public boolean add(MazeListElement element) {
            if (ctrl.isFanout && !ctrl.ignoreEscapeWindow && ctrl.fanoutStartPinCenter != null) {
              app.freerouting.geometry.planar.FloatPoint pinCenterFloat =
                  ctrl.fanoutStartPinCenter.toFloat();
              boolean onStartLayer =
                  element.nextRoom != null
                      && element.nextRoom.getLayer() == ctrl.fanoutStartPinLayer;
              if (onStartLayer) {
                double maxLen =
                    ctrl.settings.fanout != null && ctrl.settings.fanout.maxEscapeLengthMm != null
                        ? ctrl.settings.fanout.maxEscapeLengthMm * 1000.0
                        : 3000.0;
                double resolution =
                    autorouteEngine.board.communication.getResolution(
                        app.freerouting.board.model.structure.Unit.UM);
                app.freerouting.geometry.planar.FloatPoint entryPoint =
                    element.shapeEntry.a.middlePoint(element.shapeEntry.b);
                double dist = entryPoint.distance(pinCenterFloat);
                if (dist > maxLen * resolution) {
                  return false;
                }
              }
              if (element.door instanceof ExpansionDrill drill) {
                double minLen =
                    ctrl.settings.fanout != null && ctrl.settings.fanout.minEscapeLengthMm != null
                        ? ctrl.settings.fanout.minEscapeLengthMm * 1000.0
                        : 500.0;
                double resolution =
                    autorouteEngine.board.communication.getResolution(
                        app.freerouting.board.model.structure.Unit.UM);
                double drillDist = drill.location.toFloat().distance(pinCenterFloat);
                if (drillDist < minLen * resolution) {
                  return false;
                }
              }
            }
            return super.add(element);
          }
        };
    destinationDistance =
        new DestinationDistance(
            ctrl.traceCosts, ctrl.layerActive, ctrl.minNormalViaCost, ctrl.minCheapViaCost);
  }

  /**
   * Initializes a new instance of MazeSearchEngine for searching a connection between startItems
   * and destinationItems. Returns the instance even when initialisation failed; callers must check
   * {@link #isInitialized()} and read {@link #getFailureReason()}. Use {@link #getInstance} for the
   * legacy contract that returns null when initialisation failed.
   */
  public static MazeSearchEngine create(
      Set<Item> startItems,
      Set<Item> destinationItems,
      AutorouteEngine autorouteDatabase,
      AutorouteControl ctrl) {
    MazeSearchEngine newInstance = new MazeSearchEngine(autorouteDatabase, ctrl);
    newInstance.initialized = newInstance.init(startItems, destinationItems);
    return newInstance;
  }

  /**
   * Initializes a new instance of MazeSearchEngine for searching a connection between startItems
   * and destinationItems. Returns null, if the initialisation failed.
   */
  public static MazeSearchEngine getInstance(
      Set<Item> startItems,
      Set<Item> destinationItems,
      AutorouteEngine autorouteDatabase,
      AutorouteControl ctrl) {
    MazeSearchEngine newInstance = create(startItems, destinationItems, autorouteDatabase, ctrl);
    return newInstance.initialized ? newInstance : null;
  }

  /** Returns true, if {@link #init} completed successfully for this instance. */
  public boolean isInitialized() {
    return this.initialized;
  }

  /**
   * Looks for pins with more than 1 nets and reduces shapes of traces of foreign nets, which are
   * already connected to such a pin, so that the pin center is not blocked for connection.
   */
  private static void reduceTraceShapesAtTiePins(
      Collection<Item> itemList, int ownNetNo, ShapeSearchTree autorouteTree) {
    for (Item currentItem : itemList) {
      if ((currentItem instanceof Pin currentTiePin) && currentItem.netCount() > 1) {
        Collection<Item> pinContacts = currentItem.getNormalContacts();
        for (Item currentContact : pinContacts) {
          if (!(currentContact instanceof PolylineTrace) || currentContact.containsNet(ownNetNo)) {
            continue;
          }
          autorouteTree.reduceTraceShapeAtTiePin(currentTiePin, (PolylineTrace) currentContact);
        }
      }
    }
  }

  /**
   * Returns the perpendicular projection of fromSegment onto toSegment. Returns null, if the
   * projection is empty.
   */
  private static FloatLine segmentProjection(FloatLine fromSegment, FloatLine toSegment) {
    FloatLine checkSegment = fromSegment.adjustDirection(toSegment);
    FloatLine firstProjection = toSegment.segmentProjection(checkSegment);
    FloatLine secondProjection = toSegment.segmentProjection2(checkSegment);
    FloatLine result;
    if (firstProjection != null && secondProjection != null) {
      FloatPoint resultA;
      if (firstProjection.a == toSegment.a || secondProjection.a == toSegment.a) {
        resultA = toSegment.a;
      } else if (firstProjection.a.distanceSquare(toSegment.a)
          <= secondProjection.a.distanceSquare(toSegment.a)) {
        resultA = firstProjection.a;
      } else {
        resultA = secondProjection.a;
      }
      FloatPoint resultB;
      if (firstProjection.b == toSegment.b || secondProjection.b == toSegment.b) {
        resultB = toSegment.b;
      } else if (firstProjection.b.distanceSquare(toSegment.b)
          <= secondProjection.b.distanceSquare(toSegment.b)) {
        resultB = firstProjection.b;
      } else {
        resultB = secondProjection.b;
      }
      result = new FloatLine(resultA, resultB);
    } else if (firstProjection != null) {
      result = firstProjection;
    } else {
      result = secondProjection;
    }
    return result;
  }

  static String describeExpandable(ExpandableObject door) {
    if (door == null) {
      return "null";
    }
    String sectionCount = safeMazeSectionCount(door);
    if (door instanceof TargetItemExpansionDoor targetDoor) {
      return "TargetItemExpansionDoor"
          + "/item="
          + targetDoor.item.getId()
          + "/tree_entry="
          + targetDoor.treeEntryNo
          + "/dim="
          + door.getDimension()
          + "/sections="
          + sectionCount;
    }
    if (door instanceof ExpansionDrill drill) {
      return "ExpansionDrill"
          + "/location="
          + drill.location
          + "/layers="
          + drill.firstLayer
          + "-"
          + drill.lastLayer
          + "/dim="
          + door.getDimension()
          + "/sections="
          + sectionCount;
    }
    IntBox bounds = door.getShape().boundingBox();
    return door.getClass().getSimpleName()
        + "/bounds=[("
        + bounds.ll.x
        + ","
        + bounds.ll.y
        + ")..("
        + bounds.ur.x
        + ","
        + bounds.ur.y
        + ")]"
        + "/dim="
        + door.getDimension()
        + "/sections="
        + sectionCount;
  }

  private static String safeMazeSectionCount(ExpandableObject door) {
    try {
      return Integer.toString(door.mazeSearchElementCount());
    } catch (RuntimeException e) {
      return "uninitialized";
    }
  }

  private static String describeExpandableBounds(ExpandableObject door) {
    if (door == null) {
      return "null";
    }
    IntBox bounds = door.getShape().boundingBox();
    return "[(" + bounds.ll.x + "," + bounds.ll.y + ")..(" + bounds.ur.x + "," + bounds.ur.y + ")]";
  }

  static String describeRoom(CompleteExpansionRoom room) {
    if (room == null) {
      return "null";
    }
    IntBox bounds = room.getShape().boundingBox();
    return room.getClass().getSimpleName()
        + "/layer="
        + room.getLayer()
        + "/bounds=[("
        + bounds.ll.x
        + ","
        + bounds.ll.y
        + ")..("
        + bounds.ur.x
        + ","
        + bounds.ur.y
        + ")]";
  }

  private static Point[] toImpactedPoints(FloatLine shapeEntry) {
    if (shapeEntry == null) {
      return null;
    }
    return new Point[] {shapeEntry.a.round(), shapeEntry.b.round()};
  }

  /**
   * Does a maze search to find a connection route between the start and the destination items. If
   * the algorithm succeeds, the ExpansionDoor and its section number of the found destination is
   * returned, from where the whole found connection can be backtracked. Otherwise, the return value
   * will be null.
   */
  public Result findConnection() {
    while (occupyNextElement()) {
      continue;
    }
    if (this.destinationDoor == null) {
      // Exhausted the expansion list without reaching the destination; preserve any reason
      // already recorded (e.g. TIME_LIMIT_EXCEEDED when a stop was requested).
      if (this.failureReason == null) {
        this.failureReason = classifyExhaustedFailure();
      }
      return null;
    }
    return new Result(this.destinationDoor, this.sectionNoOfDestinationDoor);
  }

  /** Classifies the give-up cause when {@link #findConnection()} exhausts the expansion list. */
  FailureReason classifyExhaustedFailure() {
    if (!this.ctrl.ripupAllowed
        && this.obstacleRoomsBlockedByRipupDisabled > 0
        && this.rippableRoomsAccepted == 0) {
      return new FailureReason(
          FailureReason.FailureType.RIPUP_DISALLOWED,
          "Path blocked by existing traces or vias while rip-up is disabled for net #"
              + ctrl.netNumber
              + ".",
          new FailureReason.FailureContext(
              ctrl.netNumber, null, null, null, this.obstacleRoomsBlockedByRipupDisabled));
    }
    if (this.viaExpansionAttempts > 0
        && this.viaExpansionSuccesses == 0
        && this.ctrl.layerCount > 1) {
      // Vias were attempted during the search, but not a single via expansion element was ever
      // accepted: the dominating cause is blocked via placement, not clearance walls.
      return new FailureReason(
          FailureReason.FailureType.VIA_PLACEMENT_BLOCKED,
          "Via placement exhausted; no via could be placed at any attempted location (all"
              + " candidate via layers failed DRC or via-mask checks).",
          new FailureReason.FailureContext(
              ctrl.netNumber, null, this.viaExpansionAttempts, null, null));
    }
    if (this.obstacleRoomsBlockedByProtectedOrFixed > 0 && this.rippableRoomsAccepted == 0) {
      return new FailureReason(
          FailureReason.FailureType.RIPUP_BLOCKED,
          "Path blocked by unrippable or protected obstacles (fixed items, keepouts, or"
              + " rip-up-protected nets) for net #"
              + ctrl.netNumber
              + ".",
          new FailureReason.FailureContext(
              ctrl.netNumber, null, null, null, this.obstacleRoomsBlockedByProtectedOrFixed));
    }
    return new FailureReason(
        FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED,
        "Maze expansion list exhausted; no DRC-legal path to destination found for net #"
            + ctrl.netNumber,
        new FailureReason.FailureContext(
            ctrl.netNumber,
            null,
            this.viaExpansionAttempts > 0 ? this.viaExpansionAttempts : null,
            null,
            null));
  }

  /**
   * Returns the failure reason captured during {@link #findConnection()}, or null if the search
   * succeeded. Callers should treat a null return as "no failure information available".
   */
  public FailureReason getFailureReason() {
    return this.failureReason;
  }

  /**
   * Expands the next element in the maze expansion list. Returns false, if the expansion list is
   * exhausted or the destination is reached.
   */
  public boolean occupyNextElement() {
    if (this.destinationDoor != null) {
      return false; // destination already reached
    }
    if (this.ctrl.maxDoorExpansions < Integer.MAX_VALUE
        && this.doorExpansions >= this.ctrl.maxDoorExpansions) {
      this.failureReason =
          new FailureReason(
              FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED,
              "Maze door expansion limit ("
                  + this.ctrl.maxDoorExpansions
                  + ") reached for net #"
                  + ctrl.netNumber,
              new FailureReason.FailureContext(
                  ctrl.netNumber, null, null, null, this.doorExpansions));
      return false;
    }
    MazeListElement listElement = null;
    MazeSearchElement currentDoorSection = null;
    // Search the next element, which is not yet expanded.
    boolean nextElementFound = false;
    while (!mazeExpansionList.isEmpty()) {
      if (this.autorouteEngine.isStopRequested()) {
        // The search limit of the connection is reached, or the routing thread requested a stop
        // (user cancel or global timeout).
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.TIME_LIMIT_EXCEEDED,
                "Maze expansion stopped by the search limit or a stop request; net #"
                    + ctrl.netNumber
                    + " did not reach destination",
                new FailureReason.FailureContext(ctrl.netNumber, null, null, null, null));
        return false;
      }

      Iterator<MazeListElement> it = mazeExpansionList.iterator();
      listElement = it.next();
      it.remove();

      int currentSectionNo = listElement.sectionNoOfDoor;
      currentDoorSection = listElement.door.getMazeSearchElement(currentSectionNo);

      if (!currentDoorSection.isOccupied) {
        // A section left unoccupied may already be the backtrack door of elements expanded from
        // it, for example the drill of a via room. Reassigning its backtrack door from one of
        // those descendants would close a cycle in the backtrack chain.
        if (currentDoorSection.backtrackDoor != null
            && closesBacktrackCycle(listElement, currentDoorSection)) {
          continue;
        }
        nextElementFound = true;
        break;
      }
    }
    if (!nextElementFound) {
      if (ctrl.isFanout && firstPlaneDrill != null) {
        // No drill to an active layer was found: the via through the plane is the escape.
        this.destinationDoor = firstPlaneDrill.door;
        this.sectionNoOfDestinationDoor = firstPlaneDrill.sectionNoOfDoor;
      }
      return false;
    }
    currentDoorSection.backtrackDoor = listElement.backtrackDoor;
    currentDoorSection.sectionNoOfBacktrackDoor = listElement.sectionNoOfBacktrackDoor;
    currentDoorSection.roomRipped = listElement.roomRipped;
    currentDoorSection.ripupCost = listElement.ripupCost;
    currentDoorSection.adjustment = listElement.adjustment;
    this.doorExpansions++;

    if (listElement.door instanceof DrillPage) {
      expansionEngine.expandToDrillsOfPage(listElement);
      return true;
    }

    if (listElement.door instanceof TargetItemExpansionDoor currentDoor) {
      boolean reachedDest =
          this.ctrl.coupledPartnerNetNumber > 0
              ? currentDoor.item.getAutorouteInfo().isDestinationInfo()
              : currentDoor.isDestinationDoor();
      if (reachedDest) {
        // The destination is reached.
        this.destinationDoor = currentDoor;
        this.sectionNoOfDestinationDoor = listElement.sectionNoOfDoor;
        return false;
      }
    }
    if (ctrl.isFanout
        && listElement.door instanceof ExpansionDrill
        && listElement.backtrackDoor instanceof ExpansionDrill
        && fanoutMayStopAt(listElement)) {
      // algorithm completed after the first drill;
      MazeListElement end =
          firstPlaneDrill != null && isFarFromFirstPlaneDrill(listElement)
              ? firstPlaneDrill
              : listElement;
      this.destinationDoor = end.door;
      this.sectionNoOfDestinationDoor = end.sectionNoOfDoor;
      return false;
    }
    if (ctrl.viasAllowed
        && listElement.door instanceof ExpansionDrill
        && !(listElement.backtrackDoor instanceof ExpansionDrill)) {
      expansionEngine.expandToOtherLayers(listElement);
    }

    if (listElement.nextRoom != null) {
      if (!expandToRoomDoors(listElement)) {
        return true; // occupation by ripup is delayed or nothing was expanded
        // In case nothing was expanded allow the section to be occupied from
        // somewhere else, if the next room is thin.
      }
    }
    currentDoorSection.isOccupied = true;
    return true;
  }

  /**
   * Whether a fanout search may end at the drill of {@code listElement}. The via is an escape only
   * if the net can use it: the drill leads to a layer the net may route on, or into the net's own
   * plane. Otherwise the search goes on from there instead of ending with a via the net cannot use:
   * a drill to a signal layer the net may not use is dropped afterwards, and a drill that ends in
   * the plane of another net would leave a via that leads nowhere.
   *
   * <p>A drill into another net's plane whose via goes on to a signal layer the net may route on is
   * an escape too, but it does not end the search at once: the first one is kept in {@link
   * #firstPlaneDrill}, and the search goes on to a drill on the active layer, whose sorting value
   * takes the way to the net's other items on that layer into account. When that drill lies farther
   * than the fanout escape length from the first plane drill, or when there is none, the search
   * ends at the plane drill instead.
   *
   * <p>The layers come from the drill and its sections, not from {@code listElement.nextRoom}.
   */
  private boolean fanoutMayStopAt(MazeListElement listElement) {
    ExpansionDrill drill = (ExpansionDrill) listElement.door;
    int layer = drill.firstLayer + listElement.sectionNoOfDoor;
    if (ctrl.layerActive[layer]) {
      return true;
    }
    if (autorouteEngine.board.layerStructure.layers[layer].isSignal) {
      return false;
    }
    ItemSelectionFilter filter =
        new ItemSelectionFilter(ItemSelectionFilter.SelectableChoices.CONDUCTION);
    for (Item item : autorouteEngine.board.pickItems(drill.location, layer, filter)) {
      if (item.containsNet(ctrl.netNumber)) {
        return true;
      }
    }
    ExpansionDrill fromDrill = (ExpansionDrill) listElement.backtrackDoor;
    int fromLayer = fromDrill.firstLayer + listElement.sectionNoOfBacktrackDoor;
    if (firstPlaneDrill == null && everyViaThroughPlaneReachesAnActiveLayer(fromLayer, layer)) {
      firstPlaneDrill = listElement;
    }
    return false;
  }

  /**
   * Whether the drill of {@code listElement} lies farther from the drill of {@link
   * #firstPlaneDrill} than the fanout escape length ({@code fanout.max_escape_length_mm}, 4.5 mm by
   * default).
   */
  private boolean isFarFromFirstPlaneDrill(MazeListElement listElement) {
    if (listElement.door == firstPlaneDrill.door) {
      return false;
    }
    double maxEscapeLengthUm =
        ctrl.settings.fanout != null && ctrl.settings.fanout.maxEscapeLengthMm != null
            ? ctrl.settings.fanout.maxEscapeLengthMm * 1000.0
            : 3000.0;
    double resolution = autorouteEngine.board.communication.getResolution(Unit.UM);
    FloatPoint end = ((ExpansionDrill) listElement.door).location.toFloat();
    FloatPoint plane = ((ExpansionDrill) firstPlaneDrill.door).location.toFloat();
    return end.distance(plane) > maxEscapeLengthUm * resolution;
  }

  /**
   * Whether a via from {@code fromLayer} to the plane layer {@code planeLayer} goes on to a signal
   * layer the net may route on, other than {@code fromLayer}, whatever via of the rule is inserted
   * for it. The inserter takes the first via of the rule that spans both layers and fits at the
   * drill, so every such via must reach that layer: a blind or buried via that ends in the plane is
   * no escape for a net that cannot use the plane.
   */
  private boolean everyViaThroughPlaneReachesAnActiveLayer(int fromLayer, int planeLayer) {
    int low = Math.min(fromLayer, planeLayer);
    int high = Math.max(fromLayer, planeLayer);
    boolean spanningViaFound = false;
    for (AutorouteControl.ViaMask via : ctrl.viaInfos) {
      if (via.fromLayer > low || via.toLayer < high) {
        continue;
      }
      spanningViaFound = true;
      if (!viaReachesActiveLayer(via, fromLayer)) {
        return false;
      }
    }
    return spanningViaFound;
  }

  private boolean viaReachesActiveLayer(AutorouteControl.ViaMask via, int excludedLayer) {
    for (int i = via.fromLayer; i <= via.toLayer; i++) {
      if (i != excludedLayer && ctrl.layerActive[i]) {
        return true;
      }
    }
    return false;
  }

  /**
   * Returns true, if the backtrack chain starting at the backtrack door of {@code listElement}
   * passes through {@code section}, so that occupying {@code section} from {@code listElement}
   * would close a cycle in the backtrack chain.
   */
  static boolean closesBacktrackCycle(MazeListElement listElement, MazeSearchElement section) {
    // Brent's cycle detection
    MazeSearchElement saved = null;
    int power = 1;
    int steps = 0;
    ExpandableObject door = listElement.backtrackDoor;
    int sectionNo = listElement.sectionNoOfBacktrackDoor;
    while (door != null) {
      MazeSearchElement current =
          door.getMazeSearchElement(Math.min(sectionNo, door.mazeSearchElementCount() - 1));
      if (current == section) {
        return true;
      }
      if (current == saved) {
        return false;
      }
      if (++steps == power) {
        saved = current;
        power <<= 1;
        steps = 0;
      }
      door = current.backtrackDoor;
      sectionNo = current.sectionNoOfBacktrackDoor;
    }
    return false;
  }

  /**
   * Expands the other door section of the room. Returns true, if the from door section has to be
   * occupied, and false, if the occupation for is delayed.
   */
  private boolean expandToRoomDoors(MazeListElement listElement) {

    // Complete the neighbour rooms to make sure, that the
    // doors of this room will not change later on.
    int layerIndex = listElement.nextRoom.getLayer();

    boolean layerActive = ctrl.layerActive[layerIndex];
    if (!layerActive) {
      if (autorouteEngine.board.layerStructure.layers[layerIndex].isSignal) {
        return true;
      }
    }

    double halfWidth = ctrl.compensatedTraceHalfWidth[layerIndex];
    if (ctrl.areaRouting != null) {
      halfWidth -=
          ctrl.areaSaving(
              layerIndex, listElement.shapeEntry.a.middlePoint(listElement.shapeEntry.b));
    }
    boolean currentDoorIsSmall = false;
    if (listElement.door instanceof ExpansionDoor currentDoor) {
      double halfWidthAdd = halfWidth + AutorouteEngine.TRACE_WIDTH_TOLERANCE;
      if (ctrl.areaRouting != null) {
        halfWidthAdd =
            ctrl.doorHalfWidth(currentDoor, layerIndex) + AutorouteEngine.TRACE_WIDTH_TOLERANCE;
      }
      if (this.ctrl.neckdownOn(layerIndex)) {
        // try evtl. neckdown at a destination pin
        double neckDownHalfWidth = checkNeckDownAtDestPin(listElement.nextRoom);
        if (neckDownHalfWidth > 0) {
          halfWidthAdd = Math.min(halfWidthAdd, neckDownHalfWidth);
          halfWidth = halfWidthAdd;
        }
      }
      currentDoorIsSmall = doorIsSmall(currentDoor, 2 * halfWidthAdd);
    }

    int doorCountBeforeCompletion = listElement.nextRoom.getDoors().size();
    this.autorouteEngine.completeNeighbourRooms(listElement.nextRoom);
    int doorCountAfterCompletion = listElement.nextRoom.getDoors().size();
    if (FRLogger.isTraceEnabled()) {
      FRLogger.trace(
          "ROOM_COMPLETE_SYNC"
              + ", net="
              + ctrl.netNumber
              + ", layer="
              + layerIndex
              + ", from_section="
              + listElement.sectionNoOfDoor
              + ", backtrack_section="
              + listElement.sectionNoOfBacktrackDoor
              + ", from_door="
              + describeExpandable(listElement.door)
              + ", nextRoom="
              + describeRoom(listElement.nextRoom)
              + ", door_count_before="
              + doorCountBeforeCompletion
              + ", door_count_after="
              + doorCountAfterCompletion);
    }

    FloatPoint shapeEntryMiddle = listElement.shapeEntry.a.middlePoint(listElement.shapeEntry.b);

    if (this.ctrl.neckdownOn(layerIndex)
        && listElement.door instanceof TargetItemExpansionDoor door) {
      // try evtl. neckdown at a start pin
      Item startItem = door.item;
      if (startItem instanceof Pin pin) {
        double neckdownHalfWidth = pin.getTraceNeckdownHalfwidth(layerIndex);
        if (neckdownHalfWidth > 0) {
          halfWidth = Math.min(halfWidth, neckdownHalfWidth);
        }
      }
    }

    boolean nextRoomIsThick = true;
    if (listElement.nextRoom instanceof ObstacleExpansionRoom room) {
      nextRoomIsThick = roomShapeIsThick(room);
    } else {
      TileShape nextRoomShape = listElement.nextRoom.getShape();
      if (nextRoomShape.minWidth() < 2 * halfWidth) {
        nextRoomIsThick = false; // to prevent problems with the opposite side
      } else if (!listElement.alreadyChecked
          && listElement.door.getDimension() == 1
          && !currentDoorIsSmall) {
        // The algorithm below works only, if location is on the border of roomShape.
        // That is only the case for 1 dimensional doors.
        // For small doors the check is done in check_leaving_via below.

        FloatPoint[] nearestPoints = nextRoomShape.nearestBorderPointsApprox(shapeEntryMiddle, 2);
        if (nearestPoints.length < 2) {
          FRLogger.warn(
              "MazeSearchEngine.expand_to_room_doors: nearestPoints.length == 2 expected");
          nextRoomIsThick = false;
        } else {
          double currentDistance = nearestPoints[1].distance(shapeEntryMiddle);
          nextRoomIsThick = currentDistance > halfWidth + 1;
        }
      }
    }
    if (!layerActive && listElement.door instanceof ExpansionDrill drill) {
      // check for drill to a foreign conduction area on split plane.
      Point drillLocation = drill.location;
      ItemSelectionFilter filter =
          new ItemSelectionFilter(ItemSelectionFilter.SelectableChoices.CONDUCTION);
      Set<Item> pickedItems = autorouteEngine.board.pickItems(drillLocation, layerIndex, filter);
      for (Item currentItem : pickedItems) {
        if (!currentItem.containsNet(ctrl.netNumber)) {
          return true;
        }
      }
    }
    boolean somethingExpanded =
        expandToTargetDoors(listElement, nextRoomIsThick, currentDoorIsSmall, shapeEntryMiddle);

    if (!layerActive) {
      return true;
    }

    int ripupCosts = 0;

    if (listElement.nextRoom instanceof FreeSpaceExpansionRoom) {
      if (!listElement.alreadyChecked) {
        if (currentDoorIsSmall) {
          boolean enterThroughSmallDoor = false;
          if (nextRoomIsThick) {
            // check to enter the thick room from a ripped item through a small door (after
            // ripup)
            enterThroughSmallDoor = ripupResolver.checkLeavingRippedItem(listElement);
          }
          if (!enterThroughSmallDoor) {
            return somethingExpanded;
          }
        }
      }
    } else if (listElement.nextRoom instanceof ObstacleExpansionRoom obstacleRoom) {

      if (!listElement.alreadyChecked) {
        boolean roomRippable = false;
        if (this.ctrl.ripupAllowed) {
          ripupCosts =
              ripupResolver.checkRipup(listElement, obstacleRoom.getItem(), currentDoorIsSmall);
          roomRippable = ripupCosts >= 0;
        }

        if (ripupCosts != ALREADY_RIPPED_COSTS && nextRoomIsThick) {
          Item obstacleItem = obstacleRoom.getItem();
          if (!currentDoorIsSmall
              && this.ctrl.maxShoveTraceRecursionDepth > 0
              && obstacleItem instanceof PolylineTrace) {
            boolean shoved = shoveTraceRoom(listElement, obstacleRoom);
            if (!shoved) {
              if (ripupCosts > 0) {
                // delay the occupation by ripup to allow shoving the room by another door
                // sections.
                MazeListElement newElement =
                    new MazeListElement(
                        listElement.door,
                        listElement.sectionNoOfDoor,
                        listElement.backtrackDoor,
                        listElement.sectionNoOfBacktrackDoor,
                        listElement.expansionValue + ripupCosts,
                        listElement.sortingValue + ripupCosts,
                        listElement.nextRoom,
                        listElement.shapeEntry,
                        true,
                        listElement.adjustment,
                        true);
                newElement.ripupCost = (int) ripupCosts;
                this.mazeExpansionList.add(newElement);
              }
              return somethingExpanded;
            }
          }
        }
        if (!roomRippable) {
          if (!this.ctrl.ripupAllowed) {
            this.obstacleRoomsBlockedByRipupDisabled++;
          } else {
            this.obstacleRoomsBlockedByProtectedOrFixed++;
          }
          return true;
        }
        this.rippableRoomsAccepted++;
      }
    }

    List<ExpansionDoor> roomDoorsSnapshot = new LinkedList<>(listElement.nextRoom.getDoors());
    if (FRLogger.isTraceEnabled()) {
      FRLogger.trace(
          "ROOM_DOOR context from_section="
              + listElement.sectionNoOfDoor
              + ", backtrack_section="
              + listElement.sectionNoOfBacktrackDoor
              + ", from_door="
              + describeExpandable(listElement.door)
              + ", nextRoom="
              + describeRoom(listElement.nextRoom)
              + ", net="
              + ctrl.netNumber);
      for (int doorIndex = 0; doorIndex < roomDoorsSnapshot.size(); doorIndex++) {
        ExpansionDoor candidateDoor = roomDoorsSnapshot.get(doorIndex);
        if (FRLogger.isTraceEnabled()) {
          FRLogger.trace(
              "ROOM_DOOR candidate index="
                  + doorIndex
                  + ", from_section="
                  + listElement.sectionNoOfDoor
                  + ", backtrack_section="
                  + listElement.sectionNoOfBacktrackDoor
                  + ", from_door="
                  + describeExpandable(listElement.door)
                  + ", nextRoom="
                  + describeRoom(listElement.nextRoom)
                  + ", candidate="
                  + describeExpandable(candidateDoor)
                  + ", net="
                  + ctrl.netNumber);
        }
      }
    }

    for (ExpansionDoor toDoor : roomDoorsSnapshot) {
      if (toDoor == listElement.door) {
        continue;
      }
      if (expandToDoor(
          toDoor, listElement, ripupCosts, nextRoomIsThick, MazeSearchElement.Adjustment.NONE)) {
        somethingExpanded = true;
      }
    }

    // Expand also the drill pages intersecting the room.
    if (ctrl.viasAllowed && !(listElement.door instanceof ExpansionDrill)) {
      if ((somethingExpanded || nextRoomIsThick)
          && listElement.nextRoom instanceof CompleteFreeSpaceExpansionRoom) {
        // avoid setting somethingExpanded to true when nextRoom is thin to allow
        // occupying by
        // different sections of the door
        Collection<DrillPage> overlappingDrillPages =
            this.autorouteEngine.drillPageArray.overlappingPages(listElement.nextRoom.getShape());
        {
          for (DrillPage toDrillPage : overlappingDrillPages) {
            expansionEngine.expandToDrillPage(toDrillPage, listElement);
            somethingExpanded = true;
          }
        }
      } else if (listElement.nextRoom instanceof ObstacleExpansionRoom room) {
        Item currentObstacleItem = room.getItem();
        if (currentObstacleItem instanceof Via currentVia) {
          ExpansionDrill viaDrillInfo =
              currentVia.getAutorouteDrillInfo(this.autorouteEngine.autorouteSearchTree);
          expansionEngine.expandToDrill(viaDrillInfo, listElement, ripupCosts);
        }
      }
    }

    return somethingExpanded;
  }

  /** Expand the target doors of the room. Returns true, if at least 1 target door was expanded */
  private boolean expandToTargetDoors(
      MazeListElement listElement,
      boolean nextRoomIsThick,
      boolean currentDoorIsSmall,
      FloatPoint shapeEntryMiddle) {
    if (currentDoorIsSmall) {
      boolean enterThroughSmallDoor = false;
      if (listElement.door instanceof ExpansionDoor) {
        CompleteExpansionRoom fromRoom = listElement.door.otherRoom(listElement.nextRoom);
        if (fromRoom instanceof ObstacleExpansionRoom) {
          // otherwise entering through the small door may fail, because it was not
          // checked.
          enterThroughSmallDoor = true;
        }
      }
      if (!enterThroughSmallDoor) {
        return false;
      }
    }
    boolean result = false;
    for (TargetItemExpansionDoor toDoor : listElement.nextRoom.getTargetDoors()) {
      // A target on an inactive signal layer is out of reach; an inactive power layer is a plane
      // the routed net drops into through a via, so its targets stay reachable.
      if (toDoor.room != null
          && !ctrl.layerActive[toDoor.room.getLayer()]
          && autorouteEngine.board.layerStructure.layers[toDoor.room.getLayer()].isSignal) {
        continue;
      }
      if (toDoor == listElement.door) {
        continue;
      }
      TileShape safeTargetShape = getWidthSafeTargetShape(toDoor);
      if (safeTargetShape == null || safeTargetShape.isEmpty()) {
        continue;
      }
      if (!ctrl.layerActive[listElement.nextRoom.getLayer()]
          && !safeTargetShape.contains(shapeEntryMiddle)) {
        // On an inactive power layer the via has to land inside the plane: no trace there.
        continue;
      }
      FloatPoint connectionPoint = safeTargetShape.nearestPointApprox(shapeEntryMiddle);
      if (!nextRoomIsThick) {
        // check the line from shapeEntryMiddle to the nearest point.
        int[] currentNetNumbers = new int[1];
        currentNetNumbers[0] = this.ctrl.netNumber;
        int currentLayer = listElement.nextRoom.getLayer();
        IntPoint[] checkPoints = new IntPoint[2];
        checkPoints[0] = shapeEntryMiddle.round();
        checkPoints[1] = connectionPoint.round();
        if (!checkPoints[0].equals(checkPoints[1])) {
          Polyline checkPolyline = new Polyline(checkPoints);
          int checkHalfWidth = ctrl.traceHalfWidth[currentLayer];
          int checkClass = ctrl.traceClearanceClassIndex;
          if (ctrl.areaRouting != null) {
            var zone = ctrl.areaRouting.zoneAt(currentLayer, connectionPoint);
            if (zone != null) {
              checkHalfWidth = ctrl.areaRouting.searchHalfWidth(zone, currentLayer);
              checkClass = ctrl.areaRouting.clearanceClass(zone);
            }
          }
          boolean checkOk =
              autorouteEngine.board.checkForcedTracePolyline(
                  checkPolyline,
                  checkHalfWidth,
                  currentLayer,
                  currentNetNumbers,
                  checkClass,
                  ctrl.maxShoveTraceRecursionDepth,
                  ctrl.maxShoveViaRecursionDepth,
                  ctrl.maxSpringOverRecursionDepth);
          if (!checkOk) {
            continue;
          }
        }
      }

      FloatLine newShapeEntry = new FloatLine(connectionPoint, connectionPoint);

      if (expandToDoorSection(
          toDoor, 0, newShapeEntry, listElement, 0, MazeSearchElement.Adjustment.NONE)) {
        result = true;
      }
    }
    return result;
  }

  /** Return true, if at least 1 door ection was expanded. */
  private boolean expandToDoor(
      ExpansionDoor toDoor,
      MazeListElement listElement,
      int addCosts,
      boolean nextRoomIsThick,
      MazeSearchElement.Adjustment adjustment) {
    double halfWidth = ctrl.compensatedTraceHalfWidth[listElement.nextRoom.getLayer()];
    boolean somethingExpanded = false;
    if (ctrl.areaRouting != null) {
      halfWidth = ctrl.doorHalfWidth(toDoor, listElement.nextRoom.getLayer());
    }
    FloatLine[] lineSections = toDoor.getSectionSegments(halfWidth);

    for (int i = 0; i < lineSections.length; i++) {
      if (toDoor.sectionArr[i].isOccupied) {
        continue;
      }
      FloatLine newShapeEntry;
      if (nextRoomIsThick) {
        newShapeEntry = lineSections[i];
        if (toDoor.dimension == 1
            && lineSections.length == 1
            && toDoor.firstRoom instanceof CompleteFreeSpaceExpansionRoom
            && toDoor.secondRoom instanceof CompleteFreeSpaceExpansionRoom) {
          // check entering the toDoor at an acute corner of the shape of
          // listElement.nextRoom
          FloatPoint shapeEntryMiddle = newShapeEntry.a.middlePoint(newShapeEntry.b);
          TileShape roomShape = listElement.nextRoom.getShape();
          if (roomShape.minWidth() < 2 * halfWidth) {
            return false;
          }
          FloatPoint[] nearestPoints = roomShape.nearestBorderPointsApprox(shapeEntryMiddle, 2);
          if (nearestPoints.length < 2
              || nearestPoints[1].distance(shapeEntryMiddle) <= halfWidth + 1) {
            return false;
          }
        }
      } else {
        // expand only doors on the opposite side of the room from the shapeEntry.
        if (toDoor.dimension == 1
            && i == 0
            && lineSections[0].b.distanceSquare(lineSections[0].a) < 1) {
          // toDoor is small belonging to a via or thin room
          continue;
        }
        newShapeEntry = segmentProjection(listElement.shapeEntry, lineSections[i]);
        if (newShapeEntry == null) {
          continue;
        }
      }

      if (expandToDoorSection(toDoor, i, newShapeEntry, listElement, addCosts, adjustment)) {
        somethingExpanded = true;
      }
    }
    return somethingExpanded;
  }

  /** Checks, if the width door is big enough for a trace with width traceWidth. */
  private boolean doorIsSmall(ExpansionDoor door, double traceWidth) {
    if (door.dimension == 1
        || door.firstRoom instanceof CompleteFreeSpaceExpansionRoom
            && door.secondRoom instanceof CompleteFreeSpaceExpansionRoom) {
      TileShape doorShape = door.getShape();
      if (doorShape.isEmpty()) {
        if (FRLogger.isTraceEnabled()) {
          FRLogger.trace("MazeSearchEngine:check_door_width doorShape is empty");
        }
        return true;
      }

      double doorLength;
      AngleRestriction angleRestriction = autorouteEngine.board.rules.getTraceAngleRestriction();
      if (angleRestriction == AngleRestriction.NINETY_DEGREE) {
        IntBox doorBox = doorShape.boundingBox();
        doorLength = doorBox.maxWidth();
      } else if (angleRestriction == AngleRestriction.FORTYFIVE_DEGREE) {
        IntOctagon doorOct = doorShape.boundingOctagon();
        doorLength = doorOct.maxWidth();
      } else {
        FloatLine doorLineSegment = doorShape.diagonalCornerSegment();
        doorLength = doorLineSegment.b.distance(doorLineSegment.a);
      }
      return doorLength < traceWidth;
    }
    return false;
  }

  /** Return true, if the door section was successfully expanded. */
  private boolean expandToDoorSection(
      ExpandableObject door,
      int sectionIndex,
      FloatLine shapeEntry,
      MazeListElement fromElement,
      int addCosts,
      MazeSearchElement.Adjustment adjustment) {
    boolean doorSectionOccupied = door.getMazeSearchElement(sectionIndex).isOccupied;
    if (doorSectionOccupied || shapeEntry == null) {
      if (FRLogger.isTraceEnabled()) {
        FRLogger.trace(
            "RAW_SECTION skip selected_section="
                + sectionIndex
                + ", from_section="
                + fromElement.sectionNoOfDoor
                + ", backtrack_section="
                + fromElement.sectionNoOfBacktrackDoor
                + ", occupied="
                + doorSectionOccupied
                + ", shape_entry_null="
                + (shapeEntry == null)
                + ", adjustment="
                + adjustment
                + ", door="
                + describeExpandable(door)
                + ", door_bounds="
                + describeExpandableBounds(door)
                + ", from_door="
                + describeExpandable(fromElement.door)
                + ", from_door_bounds="
                + describeExpandableBounds(fromElement.door)
                + ", net="
                + ctrl.netNumber);
      }
      if (FRLogger.isGranularTraceActive()) {
        FRLogger.trace(
            "MazeSearchEngine.expand_to_door_section",
            "skip_assign_raw",
            "selected_section="
                + sectionIndex
                + ", from_section="
                + fromElement.sectionNoOfDoor
                + ", backtrack_section="
                + fromElement.sectionNoOfBacktrackDoor
                + ", occupied="
                + doorSectionOccupied
                + ", shape_entry_null="
                + (shapeEntry == null)
                + ", adjustment="
                + adjustment,
            "Net #"
                + ctrl.netNumber
                + ", door="
                + describeExpandable(door)
                + ", door_bounds="
                + describeExpandableBounds(door)
                + ", from_door="
                + describeExpandable(fromElement.door)
                + ", from_door_bounds="
                + describeExpandableBounds(fromElement.door),
            toImpactedPoints(shapeEntry));
      }
      return false;
    }
    CompleteExpansionRoom nextRoom = door.otherRoom(fromElement.nextRoom);
    int layer = fromElement.nextRoom.getLayer();
    FloatPoint shapeEntryMiddle = shapeEntry.a.middlePoint(shapeEntry.b);

    double bendCostPenalty = 0.0;
    if (ctrl.bendCosts[layer] > 0.0 && fromElement.backtrackDoor != null) {
      FloatPoint fromMid = fromElement.shapeEntry.a.middlePoint(fromElement.shapeEntry.b);
      // Build vectors prev→current and current→next to detect a direction change.
      FloatPoint backtrackCog = fromElement.backtrackDoor.getShape().centreOfGravity();
      double prevDx = fromMid.x - backtrackCog.x;
      double prevDy = fromMid.y - backtrackCog.y;
      double nextDx = shapeEntryMiddle.x - fromMid.x;
      double nextDy = shapeEntryMiddle.y - fromMid.y;
      double crossProduct = prevDx * nextDy - prevDy * nextDx;
      double sqLenPrev = prevDx * prevDx + prevDy * prevDy;
      double sqLenNext = nextDx * nextDx + nextDy * nextDy;
      // Use a normalized threshold (sin² of angle > 0.01, approx. 5.7°) to be scale-independent.
      if (sqLenPrev > 0.0
          && sqLenNext > 0.0
          && (crossProduct * crossProduct) > 0.01 * sqLenPrev * sqLenNext) {
        bendCostPenalty = ctrl.bendCosts[layer];
      }
    }

    double expansionValue =
        fromElement.expansionValue
            + addCosts
            + bendCostPenalty
            + shapeEntryMiddle.weightedDistance(
                fromElement.shapeEntry.a.middlePoint(fromElement.shapeEntry.b),
                ctrl.traceCosts[layer].horizontal(),
                ctrl.traceCosts[layer].vertical());
    double sortingValue =
        expansionValue + this.destinationDistance.calculate(shapeEntryMiddle, layer);
    boolean roomRipped =
        addCosts > 0 && adjustment == MazeSearchElement.Adjustment.NONE
            || fromElement.alreadyChecked && fromElement.roomRipped;

    MazeListElement newElement =
        new MazeListElement(
            door,
            sectionIndex,
            fromElement.door,
            fromElement.sectionNoOfDoor,
            expansionValue,
            sortingValue,
            nextRoom,
            shapeEntry,
            roomRipped,
            adjustment,
            false);
    // Store the direct ripup cost on this element (non-zero only when this specific door
    // caused a ripup; propagated roomRipped from a parent keeps ripupCost=0).
    if (addCosts > 0 && adjustment == MazeSearchElement.Adjustment.NONE) {
      newElement.ripupCost = (int) addCosts;
    }
    if (FRLogger.isTraceEnabled()) {
      FRLogger.trace(
          "RAW_SECTION assign selected_section="
              + sectionIndex
              + ", from_section="
              + fromElement.sectionNoOfDoor
              + ", backtrack_section="
              + fromElement.sectionNoOfBacktrackDoor
              + ", add_costs="
              + addCosts
              + ", adjustment="
              + adjustment
              + ", roomRipped="
              + roomRipped
              + ", expansionValue="
              + expansionValue
              + ", sortingValue="
              + sortingValue
              + ", door="
              + describeExpandable(door)
              + ", door_bounds="
              + describeExpandableBounds(door)
              + ", from_door="
              + describeExpandable(fromElement.door)
              + ", from_door_bounds="
              + describeExpandableBounds(fromElement.door)
              + ", net="
              + ctrl.netNumber);
    }
    if (FRLogger.isGranularTraceActive()) {
      FRLogger.trace(
          "MazeSearchEngine.expand_to_door_section",
          "assign_raw",
          "selected_section="
              + sectionIndex
              + ", from_section="
              + fromElement.sectionNoOfDoor
              + ", backtrack_section="
              + fromElement.sectionNoOfBacktrackDoor
              + ", add_costs="
              + addCosts
              + ", adjustment="
              + adjustment
              + ", roomRipped="
              + roomRipped
              + ", expansionValue="
              + expansionValue
              + ", sortingValue="
              + sortingValue,
          "Net #"
              + ctrl.netNumber
              + ", door="
              + describeExpandable(door)
              + ", door_bounds="
              + describeExpandableBounds(door)
              + ", from_door="
              + describeExpandable(fromElement.door)
              + ", from_door_bounds="
              + describeExpandableBounds(fromElement.door),
          toImpactedPoints(shapeEntry));
    }
    this.mazeExpansionList.add(newElement);
    return true;
  }

  /** Initializes the maze search algorithm. Returns false if the initialisation failed. */
  private boolean init(Set<Item> startItems, Set<Item> destinationItems) {
    reduceTraceShapesAtTiePins(startItems, this.ctrl.netNumber, this.searchTree);
    reduceTraceShapesAtTiePins(destinationItems, this.ctrl.netNumber, this.searchTree);
    for (Item currentItem : this.autorouteEngine.board.getConnectableItems(this.ctrl.netNumber)) {
      ItemAutorouteInfo currentInfo = currentItem.getAutorouteInfo();
      currentInfo.setStartInfo(false);
      currentInfo.setDestinationInfo(false);
    }
    // process the destination items
    boolean destinationOk = false;
    boolean anyInactiveDest = false;
    int firstInactiveDestLayer = -1;
    for (Item currentItem : destinationItems) {
      if (this.autorouteEngine.isStopRequested()) {
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.TIME_LIMIT_EXCEEDED,
                "Maze initialization stopped by the search limit or a stop request for net #"
                    + ctrl.netNumber
                    + ".",
                new FailureReason.FailureContext(ctrl.netNumber, null, null, null, null));
        return false;
      }
      ItemAutorouteInfo currentInfo = currentItem.getAutorouteInfo();
      currentInfo.setStartInfo(false);
      currentInfo.setDestinationInfo(true);
      boolean anyInactive = false;
      boolean anyActive = false;
      for (int i = 0; i < currentItem.treeShapeCount(this.searchTree); i++) {
        TileShape currentTreeShape = currentItem.getTreeShape(this.searchTree, i);
        if (currentTreeShape != null) {
          destinationDistance.join(currentTreeShape.boundingBox(), currentItem.shapeLayer(i));
        }
        int shapeLayer = currentItem.shapeLayer(i);
        // A plane on an inactive power layer is reached through a via: a valid destination.
        if (this.ctrl.layerActive[shapeLayer]
            || !this.autorouteEngine.board.layerStructure.layers[shapeLayer].isSignal) {
          anyActive = true;
        } else {
          anyInactive = true;
          anyInactiveDest = true;
          if (firstInactiveDestLayer < 0) {
            firstInactiveDestLayer = shapeLayer;
          }
        }
      }
      if (anyActive || !anyInactive) {
        destinationOk = true;
      }
    }
    if (!destinationOk && this.ctrl.isFanout) {
      // destination set is not needed for fanout
      IntBox boardBoundingBox = this.autorouteEngine.board.boundingBox;
      destinationDistance.join(boardBoundingBox, 0);
      destinationDistance.join(boardBoundingBox, this.ctrl.layerCount - 1);
      destinationOk = true;
    }

    if (!destinationOk) {
      if (anyInactiveDest) {
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.LAYER_RESTRICTION_CONFLICT,
                "All destination items lie on inactive routing layers for net #"
                    + ctrl.netNumber
                    + ".",
                new FailureReason.FailureContext(
                    ctrl.netNumber,
                    firstInactiveDestLayer >= 0 ? firstInactiveDestLayer : null,
                    null,
                    null,
                    null));
      } else {
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.NO_VALID_DESTINATION_ITEMS,
                "Destination set has no usable items on active layers; the maze has nothing to aim"
                    + " at.",
                new FailureReason.FailureContext(ctrl.netNumber, null, null, null, null));
      }
      FRLogger.debug(
          "MazeSearchEngine.init: Failed - no valid destination items found"
              + " (dest set size: "
              + destinationItems.size()
              + ", isFanout: "
              + this.ctrl.isFanout
              + ")");
      return false;
    }
    // process the start items
    Collection<IncompleteFreeSpaceExpansionRoom> startRooms = new LinkedList<>();
    for (Item currentItem : startItems) {
      if (this.autorouteEngine.isStopRequested()) {
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.TIME_LIMIT_EXCEEDED,
                "Maze initialization stopped by the search limit or a stop request for net #"
                    + ctrl.netNumber
                    + ".",
                new FailureReason.FailureContext(ctrl.netNumber, null, null, null, null));
        return false;
      }
      ItemAutorouteInfo currentInfo = currentItem.getAutorouteInfo();
      currentInfo.setStartInfo(true);
      currentInfo.setDestinationInfo(false);
      if (currentItem instanceof Connectable connectable) {
        for (int i = 0; i < currentItem.treeShapeCount(searchTree); i++) {
          TileShape containedShape = connectable.getTraceConnectionShape(searchTree, i);
          IncompleteFreeSpaceExpansionRoom newStartRoom =
              autorouteEngine.addIncompleteExpansionRoom(
                  null, currentItem.shapeLayer(i), containedShape);
          startRooms.add(newStartRoom);
        }
      }
    }

    // complete the start rooms
    Collection<CompleteFreeSpaceExpansionRoom> completedStartRooms = new LinkedList<>();

    for (IncompleteFreeSpaceExpansionRoom currentRoom : startRooms) {
      if (this.autorouteEngine.isStopRequested()) {
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.TIME_LIMIT_EXCEEDED,
                "Maze initialization stopped by the search limit or a stop request for net #"
                    + ctrl.netNumber
                    + ".",
                new FailureReason.FailureContext(ctrl.netNumber, null, null, null, null));
        return false;
      }
      Collection<CompleteFreeSpaceExpansionRoom> currentCompletedRooms =
          autorouteEngine.completeExpansionRoom(currentRoom);
      completedStartRooms.addAll(currentCompletedRooms);
    }

    // Put the ItemExpansionDoors of the completed start rooms into
    // the mazeExpansionList.
    boolean startOk = false;
    int expansionDoorsFound = 0;
    int expansionDoorsDestination = 0;
    int startDoorsSeen = 0;
    int widthRejectedStartDoors = 0;
    for (CompleteFreeSpaceExpansionRoom currentRoom : completedStartRooms) {
      for (TargetItemExpansionDoor currentDoor : currentRoom.getTargetDoors()) {
        expansionDoorsFound++;
        if (this.autorouteEngine.isStopRequested()) {
          this.failureReason =
              new FailureReason(
                  FailureReason.FailureType.TIME_LIMIT_EXCEEDED,
                  "Maze initialization stopped by the search limit or a stop request for net #"
                      + ctrl.netNumber
                      + ".",
                  new FailureReason.FailureContext(ctrl.netNumber, null, null, null, null));
          return false;
        }
        boolean isDestDoor =
            this.ctrl.coupledPartnerNetNumber > 0
                ? currentDoor.item.getAutorouteInfo().isDestinationInfo()
                : currentDoor.isDestinationDoor();
        if (isDestDoor) {
          expansionDoorsDestination++;
          continue;
        }
        if (!currentDoor.isStartDoor()) {
          continue;
        }
        startDoorsSeen++;
        TileShape safeConnectionShape = getWidthSafeTargetShape(currentDoor);
        if (safeConnectionShape == null || safeConnectionShape.isEmpty()) {
          widthRejectedStartDoors++;
          continue;
        }
        FloatPoint currentCenter = safeConnectionShape.centreOfGravity();
        FloatLine shapeEntry = new FloatLine(currentCenter, currentCenter);
        double sortingValue =
            this.destinationDistance.calculate(currentCenter, currentRoom.getLayer());
        MazeListElement newListElement =
            new MazeListElement(
                currentDoor,
                0,
                null,
                0,
                0,
                sortingValue,
                currentRoom,
                shapeEntry,
                false,
                MazeSearchElement.Adjustment.NONE,
                false);
        mazeExpansionList.add(newListElement);
        startOk = true;
      }
    }
    if (!startOk) {
      if (startDoorsSeen > 0 && widthRejectedStartDoors == startDoorsSeen) {
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.TRACE_WIDTH_TOO_WIDE,
                "Configured trace width plus clearance is too wide for all "
                    + startDoorsSeen
                    + " start-pin escape door(s) on net #"
                    + ctrl.netNumber
                    + ".",
                new FailureReason.FailureContext(
                    ctrl.netNumber, null, null, widthRejectedStartDoors, null));
      } else {
        this.failureReason =
            new FailureReason(
                FailureReason.FailureType.START_PIN_ESCAPE_FAILED,
                "Start items have no accessible expansion doors; the start pin cannot escape into"
                    + " free space (ripupAllowed="
                    + this.ctrl.ripupAllowed
                    + ").",
                new FailureReason.FailureContext(
                    ctrl.netNumber,
                    null,
                    null,
                    widthRejectedStartDoors > 0 ? widthRejectedStartDoors : null,
                    null));
      }
      FRLogger.debug(
          "MazeSearchEngine.init: Failed - no accessible expansion doors found"
              + " (start items: "
              + startItems.size()
              + ", start rooms: "
              + startRooms.size()
              + ", completed start rooms: "
              + completedStartRooms.size()
              + ", expansion doors found: "
              + expansionDoorsFound
              + ", destination doors: "
              + expansionDoorsDestination
              + ", ripupAllowed: "
              + this.ctrl.ripupAllowed
              + ", ripupCosts: "
              + this.ctrl.ripupCosts
              + ")");
    }
    return startOk;
  }

  private boolean roomShapeIsThick(ObstacleExpansionRoom obstacleRoom) {
    Item obstacleItem = obstacleRoom.getItem();
    int layer = obstacleRoom.getLayer();
    double obstacleHalfWidth;
    if (obstacleItem instanceof Trace trace) {
      obstacleHalfWidth =
          trace.getHalfWidth()
              + this.searchTree.clearanceCompensationValue(
                  obstacleItem.clearanceClassIndex(), layer);

    } else if (obstacleItem instanceof Via via) {
      TileShape viaShape = via.getTreeShapeOnLayer(this.searchTree, layer);
      obstacleHalfWidth = 0.5 * viaShape.maxWidth();
    } else {
      FRLogger.warn("MazeSearchEngine. room_shape_is_thick: unexpected obstacle item");
      obstacleHalfWidth = 0;
    }
    return obstacleHalfWidth
        >= this.ctrl.compensatedTraceHalfWidth[layer]
            - this.ctrl.areaSaving(layer, obstacleRoom.getShape());
  }

  /**
   * Shoves a trace room and expands the corresponding doors. Return false, if no door was expanded.
   * In this case occupation of the door_section by ripup can be delayed to allow shoving the room
   * from a different door section
   */
  private boolean shoveTraceRoom(MazeListElement listElement, ObstacleExpansionRoom obstacleRoom) {
    if (listElement.sectionNoOfDoor != 0
        && listElement.sectionNoOfDoor != listElement.door.mazeSearchElementCount() - 1) {
      // No delay of occupation necessary because inner sections of a door are
      // currently not
      // shoved.
      return true;
    }
    boolean result = false;
    if (listElement.adjustment != MazeSearchElement.Adjustment.RIGHT) {
      Collection<MazeTraceShover.DoorSection> leftToDoorSectionList = new LinkedList<>();

      if (MazeTraceShover.checkShoveTraceLine(
          listElement,
          obstacleRoom,
          this.autorouteEngine.board,
          this.ctrl,
          false,
          leftToDoorSectionList)) {
        result = true;
      }

      for (MazeTraceShover.DoorSection currentLeftDoorSection : leftToDoorSectionList) {
        MazeSearchElement.Adjustment currentAdjustment;
        if (currentLeftDoorSection.door.dimension == 2) {
          // the door is the link door to the next room
          currentAdjustment = MazeSearchElement.Adjustment.LEFT;
        } else {
          currentAdjustment = MazeSearchElement.Adjustment.NONE;
        }

        expandToDoorSection(
            currentLeftDoorSection.door,
            currentLeftDoorSection.sectionIndex,
            currentLeftDoorSection.sectionLine,
            listElement,
            0,
            currentAdjustment);
      }
    }

    if (listElement.adjustment != MazeSearchElement.Adjustment.LEFT) {
      Collection<MazeTraceShover.DoorSection> rightToDoorSectionList = new LinkedList<>();

      if (MazeTraceShover.checkShoveTraceLine(
          listElement,
          obstacleRoom,
          this.autorouteEngine.board,
          this.ctrl,
          true,
          rightToDoorSectionList)) {
        result = true;
      }
      for (MazeTraceShover.DoorSection currentRightDoorSection : rightToDoorSectionList) {
        MazeSearchElement.Adjustment currentAdjustment;
        if (currentRightDoorSection.door.dimension == 2) {
          // the door is the link door to the next room
          currentAdjustment = MazeSearchElement.Adjustment.RIGHT;
        } else {
          currentAdjustment = MazeSearchElement.Adjustment.NONE;
        }
        expandToDoorSection(
            currentRightDoorSection.door,
            currentRightDoorSection.sectionIndex,
            currentRightDoorSection.sectionLine,
            listElement,
            0,
            currentAdjustment);
      }
    }
    return result;
  }

  /**
   * Computes the width-safe connection shape of a target door within its room. Returns null if the
   * target cannot be legally connected in this room at the configured trace width (or legal pin
   * neckdown width).
   */
  TileShape getWidthSafeTargetShape(TargetItemExpansionDoor targetDoor) {
    if (targetDoor == null || targetDoor.room == null || targetDoor.item == null) {
      return null;
    }
    int layer = targetDoor.room.getLayer();
    if (layer < 0 || layer >= this.ctrl.layerCount) {
      return null;
    }
    if (!(targetDoor.item instanceof Connectable connectable)) {
      return null;
    }
    int treeShapeCount = targetDoor.item.treeShapeCount(this.autorouteEngine.autorouteSearchTree);
    if (targetDoor.treeEntryNo < 0 || targetDoor.treeEntryNo >= treeShapeCount) {
      return null;
    }
    TileShape targetShape =
        connectable.getTraceConnectionShape(
            this.autorouteEngine.autorouteSearchTree, targetDoor.treeEntryNo);
    if (targetShape == null || targetShape.isEmpty()) {
      return null;
    }
    if (targetDoor.item instanceof DrillItem) {
      TileShape connectionShape = targetShape.intersection(targetDoor.room.getShape());
      return connectionShape.isEmpty() ? null : connectionShape;
    }

    int shrinkOffset =
        (targetDoor.room instanceof ObstacleExpansionRoom)
            ? this.ctrl.compensatedTraceHalfWidth[layer]
            : this.ctrl.getTraceClearanceOffset(layer);
    if (this.ctrl.areaRouting != null) {
      shrinkOffset -=
          this.ctrl.areaSaving(layer, targetShape.intersection(targetDoor.room.getShape()));
    }

    TileShape safeRoomShape = (TileShape) targetDoor.room.getShape().offset(-shrinkOffset);
    if (!safeRoomShape.isEmpty()) {
      TileShape safeShape = targetShape.intersection(safeRoomShape);
      if (!safeShape.isEmpty()) {
        return safeShape;
      }
    }

    return null;
  }

  /**
   * Checks, if the next room contains a destination pin, where evtl. neckdown is necessary. Return
   * the neck down width in this case, or 0, if no such pin was found,
   */
  private double checkNeckDownAtDestPin(CompleteExpansionRoom room) {
    Collection<TargetItemExpansionDoor> targetDoors = room.getTargetDoors();
    for (TargetItemExpansionDoor currentTargetDoor : targetDoors) {
      if (currentTargetDoor.item instanceof Pin pin) {
        return pin.getTraceNeckdownHalfwidth(room.getLayer());
      }
    }
    return 0;
  }

  /** The result type of MazeSearchEngine.find_connection. */
  public static class Result {

    public final ExpandableObject destinationDoor;
    public final int sectionNoOfDoor;

    Result(ExpandableObject destinationDoor, int sectionNoOfDoor) {
      this.destinationDoor = destinationDoor;
      this.sectionNoOfDoor = sectionNoOfDoor;
    }
  }

  /**
   * Used for the result of MazeShoveViaAlgo.check_shove_via and.
   * MazeShoveThinRoomAlgo.check_shove_thin_room.
   */
  static class ShoveResult {

    /** The opposite door to be expanded. */
    final ExpansionDoor oppositeDoor;

    /** The doors at the adjusted edge of the room shape to be expanded. */
    final Collection<ExpansionDoor> sideDoors;

    /** The passing point of a trace through the from_door after adjustment. */
    final FloatPoint fromDoorPassingPoint;

    /** The passing point of a trace through the opposite door after adjustment. */
    final FloatPoint oppositeDoorPassingPoint;

    ShoveResult(
        ExpansionDoor oppositeDoor,
        Collection<ExpansionDoor> sideDoors,
        FloatPoint fromDoorPassingPoint,
        FloatPoint oppositeDoorPassingPoint) {
      this.oppositeDoor = oppositeDoor;
      this.sideDoors = sideDoors;
      this.fromDoorPassingPoint = fromDoorPassingPoint;
      this.oppositeDoorPassingPoint = oppositeDoorPassingPoint;
    }
  }
}
