package app.freerouting.autoroute.drill;

import app.freerouting.autoroute.AutorouteDiagnostic;
import app.freerouting.autoroute.expansion.CompleteExpansionRoom;
import app.freerouting.autoroute.expansion.ExpandableObject;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.autoroute.maze.AutorouteEngine;
import app.freerouting.autoroute.maze.MazeSearchElement;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.searchtree.ShapeSearchTree;
import app.freerouting.core.library.Padstack;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolylineArea;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.Net;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedList;

public class DrillPage implements ExpandableObject {

  /** The shape of the page. */
  public final IntBox shape;

  private final MazeSearchElement[] mazeSearchElements;
  private final RoutingBoard board;

  /** The list of expansion drills on this page. Null, if not yet calculated. */
  private Collection<ExpansionDrill> drills;

  /** The number of the net, for which the drills are calculated. */
  private int netNumber = -1;

  private boolean attachSmdCached;
  private boolean centreOfGravityCandidateCached;
  private AutorouteControl.ViaSpan[] cachedActiveDrillSpans;
  private boolean[] cachedLayerActive;
  private boolean[] cachedNetPlaneLayers;

  /** Creates a new instance of DrillPage. */
  public DrillPage(IntBox shape, RoutingBoard board) {
    this.shape = shape;
    this.board = board;
    mazeSearchElements = new MazeSearchElement[board.getLayerCount()];
    for (int i = 0; i < mazeSearchElements.length; i++) {
      mazeSearchElements[i] = new MazeSearchElement();
    }
  }

  /**
   * Looks if drillShape contains the center of a drillable Pin on layer. Returns null if no. such
   * Pin was found.
   */
  private static Point calcPinCenterInDrill(TileShape drillShape, int layer, RoutingBoard board) {
    Collection<Item> overlappingItems = board.overlappingItems(drillShape, layer);
    Point result = null;
    for (Item currentItem : overlappingItems) {
      if (currentItem instanceof Pin currentPin) {
        if (currentPin.drillAllowed() && drillShape.containsInside(currentPin.getCenter())) {
          result = currentPin.getCenter();
        }
      }
    }
    return result;
  }

  /**
   * For a net with a plane, offers in a free piece the via location nearest to each SMD pin of the
   * net on this page, so that a plane pad finds a via next to itself. The centre of gravity of a
   * large piece is often far from the pad, and the via of a neighbouring pad of the net was then
   * the nearest drill, chaining the pads instead of dropping each into its plane.
   */
  private void addPlanePinCandidates(
      AutorouteEngine autorouteEngine,
      TileShape drillShape,
      Collection<Pin> planePins,
      Net net,
      int spanFrom,
      int spanTo,
      AutorouteControl ctrl) {
    if (planePins.isEmpty() || net.getNetClass() == null) {
      return;
    }
    ViaRule viaRule = net.getNetClass().getViaRule();
    if (viaRule == null || viaRule.viaCount() == 0) {
      return;
    }
    for (Pin pin : planePins) {
      int pinLayer = pin.firstLayer();
      if (pinLayer < spanFrom || pinLayer > spanTo) {
        continue;
      }
      if (!hasReachablePlaneTargetLayer(ctrl, pinLayer, spanFrom, spanTo)) {
        continue;
      }
      ConvexShape viaShape = findViaShapeForLayer(viaRule, spanFrom, spanTo, pinLayer, ctrl);
      if (viaShape == null) {
        continue;
      }
      ConvexShape shrunk = drillShape.shrink(0.5 * viaShape.maxWidth());
      if (!(shrunk instanceof TileShape inner) || inner.isEmpty()) {
        continue;
      }
      Point location = inner.nearestPointApprox(pin.getCenter().toFloat()).round();
      if (!drillShape.contains(location)) {
        continue;
      }
      ExpansionDrill drill = new ExpansionDrill(drillShape, location, spanFrom, spanTo);
      if (drill.calculateExpansionRooms(autorouteEngine)) {
        this.drills.add(drill);
      }
    }
  }

  private boolean hasReachablePlaneTargetLayer(
      AutorouteControl ctrl, int pinLayer, int spanFrom, int spanTo) {
    if (ctrl == null) {
      return true;
    }
    int minLayer = Math.max(0, spanFrom);
    int maxLayer = Math.min(this.board.getLayerCount() - 1, spanTo);
    for (int layer = minLayer; layer <= maxLayer; layer++) {
      if (layer != pinLayer
          && ((ctrl.activeNetPlaneLayers != null && ctrl.activeNetPlaneLayers[layer])
              || ctrl.layerActive[layer])) {
        return true;
      }
    }
    return false;
  }

  private static ConvexShape findViaShapeForLayer(
      ViaRule viaRule, int spanFrom, int spanTo, int layer, AutorouteControl ctrl) {
    for (int i = 0; i < viaRule.viaCount(); i++) {
      ViaInfo viaInfo = viaRule.getVia(i);
      if (viaInfo == null || viaInfo.getPadstack() == null) {
        continue;
      }
      Padstack padstack = viaInfo.getPadstack();
      if (ctrl != null && !ctrl.isViaPadstackAllowed(padstack)) {
        continue;
      }
      if (padstack.fromLayer() == spanFrom && padstack.toLayer() == spanTo) {
        ConvexShape shape = padstack.getShape(layer);
        if (shape != null) {
          return shape;
        }
      }
    }
    for (int i = 0; i < viaRule.viaCount(); i++) {
      ViaInfo viaInfo = viaRule.getVia(i);
      if (viaInfo == null || viaInfo.getPadstack() == null) {
        continue;
      }
      Padstack padstack = viaInfo.getPadstack();
      if (ctrl != null && !ctrl.isViaPadstackAllowed(padstack)) {
        continue;
      }
      if (padstack.fromLayer() <= layer && padstack.toLayer() >= layer) {
        ConvexShape shape = padstack.getShape(layer);
        if (shape != null) {
          return shape;
        }
      }
    }
    return null;
  }

  /** Returns the drills on this page. If attachSmd, drilling to smd pins is allowed. */
  public Collection<ExpansionDrill> getDrills(AutorouteEngine autorouteEngine, boolean attachSmd) {
    return getDrills(autorouteEngine, attachSmd, true, null);
  }

  /**
   * Returns the drills on this page. If attachSmd, drilling to smd pins is allowed. With {@code
   * centreOfGravityCandidate}, free pieces containing an SMD pad also offer their centre of gravity
   * as a via candidate.
   */
  public Collection<ExpansionDrill> getDrills(
      AutorouteEngine autorouteEngine, boolean attachSmd, boolean centreOfGravityCandidate) {
    return getDrills(autorouteEngine, attachSmd, centreOfGravityCandidate, null);
  }

  /**
   * Returns the drills on this page, bucketed by {@code ctrl.activeDrillSpans} when partial-span
   * (buried or blind) vias are enabled, or executing the zero-overhead full-board fast path when
   * only full-span vias are active.
   */
  public Collection<ExpansionDrill> getDrills(
      AutorouteEngine autorouteEngine,
      boolean attachSmd,
      boolean centreOfGravityCandidate,
      AutorouteControl ctrl) {
    AutorouteControl.ViaSpan[] activeSpans = ctrl != null ? ctrl.activeDrillSpans : null;
    boolean[] layerActive = ctrl != null ? ctrl.layerActive : null;
    boolean[] netPlaneLayers = ctrl != null ? ctrl.activeNetPlaneLayers : null;
    if (this.drills == null
        || autorouteEngine.getNetNumber() != this.netNumber
        || this.attachSmdCached != attachSmd
        || this.centreOfGravityCandidateCached != centreOfGravityCandidate
        || !Arrays.equals(this.cachedActiveDrillSpans, activeSpans)
        || !Arrays.equals(this.cachedLayerActive, layerActive)
        || !Arrays.equals(this.cachedNetPlaneLayers, netPlaneLayers)) {
      this.netNumber = autorouteEngine.getNetNumber();
      this.attachSmdCached = attachSmd;
      this.centreOfGravityCandidateCached = centreOfGravityCandidate;
      this.cachedActiveDrillSpans = activeSpans != null ? activeSpans.clone() : null;
      this.cachedLayerActive = layerActive != null ? layerActive.clone() : null;
      this.cachedNetPlaneLayers = netPlaneLayers != null ? netPlaneLayers.clone() : null;
      this.drills = new LinkedList<>();
      if (activeSpans != null && activeSpans.length == 0) {
        return this.drills;
      }

      int fullFrom = 0;
      int fullTo = this.board.getLayerCount() - 1;
      boolean singleFullSpanFastPath =
          activeSpans == null
              || (activeSpans.length == 1
                  && activeSpans[0].fromLayer() == fullFrom
                  && activeSpans[0].toLayer() == fullTo);

      ShapeSearchTree searchTree = autorouteEngine.autorouteSearchTree;
      Collection<TreeEntry> overlaps = new LinkedList<>();
      searchTree.overlappingTreeEntries(this.shape, -1, overlaps);
      Net net = this.board.rules.nets.get(this.netNumber);
      boolean planeNet = net != null && net.containsPlane();
      Collection<Pin> planePins = new LinkedList<>();
      for (TreeEntry currentEntry : overlaps) {
        if (planeNet
            && currentEntry.object instanceof Pin planePin
            && planePin.firstLayer() == planePin.lastLayer()
            && planePin.containsNet(this.netNumber)
            && !planePins.contains(planePin)) {
          planePins.add(planePin);
        }
      }

      if (singleFullSpanFastPath) {
        buildDrillsForSpan(
            autorouteEngine,
            searchTree,
            overlaps,
            planePins,
            net,
            attachSmd,
            centreOfGravityCandidate,
            fullFrom,
            fullTo,
            false,
            ctrl);
      } else {
        for (AutorouteControl.ViaSpan span : activeSpans) {
          if (autorouteEngine.stoppableThread != null
              && autorouteEngine.stoppableThread.isStopRequested()) {
            return this.drills;
          }
          buildDrillsForSpan(
              autorouteEngine,
              searchTree,
              overlaps,
              planePins,
              net,
              attachSmd,
              centreOfGravityCandidate,
              span.fromLayer(),
              span.toLayer(),
              true,
              ctrl);
        }
      }
    }
    return this.drills;
  }

  private void buildDrillsForSpan(
      AutorouteEngine autorouteEngine,
      ShapeSearchTree searchTree,
      Collection<TreeEntry> overlaps,
      Collection<Pin> planePins,
      Net net,
      boolean attachSmd,
      boolean centreOfGravityCandidate,
      int spanFrom,
      int spanTo,
      boolean filterBySpan,
      AutorouteControl ctrl) {
    Collection<TileShape> cutoutShapes = new LinkedList<>();
    // drills on top of existing vias are used in the ripup algorithm
    TileShape prevObstacleShape = IntBox.EMPTY;
    for (TreeEntry currentEntry : overlaps) {
      if (!(currentEntry.object instanceof Item currentItem)) {
        continue;
      }
      if (filterBySpan) {
        int entryLayer = currentItem.shapeLayer(currentEntry.shapeIndexInObject);
        if (entryLayer < spanFrom || entryLayer > spanTo) {
          continue;
        }
      }
      if (currentItem.isDrillable(this.netNumber)) {
        continue;
      }
      if (currentItem instanceof Pin pin) {
        if (attachSmd
            && pin.drillAllowed()
            && pin.containsNet(this.netNumber)
            && !pin.isPlaneEscapeObstacle()) {
          continue;
        }
      }
      TileShape currentObstacleShape =
          currentItem.getTreeShape(searchTree, currentEntry.shapeIndexInObject);
      if (!prevObstacleShape.contains(currentObstacleShape)) {
        // Checked to avoid multiple cutout for example for vias with the same shape on all
        // layers.
        TileShape currentCutoutShape = currentObstacleShape.intersection(this.shape);
        if (currentCutoutShape.dimension() == 2) {
          cutoutShapes.add(currentCutoutShape);
        }
      }
      prevObstacleShape = currentObstacleShape;
    }
    TileShape[] holes = new TileShape[cutoutShapes.size()];
    Iterator<TileShape> it = cutoutShapes.iterator();
    for (int i = 0; i < holes.length; i++) {
      holes[i] = it.next();
    }
    PolylineArea shapeWithHoles = new PolylineArea(this.shape, holes);
    TileShape[] drillShapes = shapeWithHoles.splitToConvex(autorouteEngine.stoppableThread);
    if (drillShapes == null) {
      return;
    }

    // Use the center points of these drill shapes to try making a via.
    for (TileShape currentDrillShape : drillShapes) {
      Point pinCenter = null;
      if (attachSmd) {
        pinCenter = calcPinCenterInDrill(currentDrillShape, spanFrom, autorouteEngine.board);
        if (pinCenter == null) {
          pinCenter = calcPinCenterInDrill(currentDrillShape, spanTo, autorouteEngine.board);
        }
      }
      Point currentDrillLocation = pinCenter;
      if (currentDrillLocation == null) {
        currentDrillLocation = currentDrillShape.centreOfGravity().round();
      }
      ExpansionDrill newDrill =
          new ExpansionDrill(currentDrillShape, currentDrillLocation, spanFrom, spanTo);
      if (newDrill.calculateExpansionRooms(autorouteEngine)) {
        this.drills.add(newDrill);
      }
      addPlanePinCandidates(
          autorouteEngine, currentDrillShape, planePins, net, spanFrom, spanTo, ctrl);
      if (centreOfGravityCandidate && pinCenter != null) {
        Point centreOfGravity = currentDrillShape.centreOfGravity().round();
        if (!centreOfGravity.equals(pinCenter)) {
          ExpansionDrill cogDrill =
              new ExpansionDrill(currentDrillShape, centreOfGravity, spanFrom, spanTo);
          if (cogDrill.calculateExpansionRooms(autorouteEngine)) {
            this.drills.add(cogDrill);
          }
        }
      }
    }
  }

  @Override
  public TileShape getShape() {
    return this.shape;
  }

  @Override
  public int getDimension() {
    return 2;
  }

  @Override
  public int mazeSearchElementCount() {
    return this.mazeSearchElements.length;
  }

  @Override
  public MazeSearchElement getMazeSearchElement(int index) {
    return this.mazeSearchElements[index];
  }

  /** Resets all drills of this page for autorouting the next connection. */
  @Override
  public void reset() {
    if (this.drills != null) {
      for (ExpansionDrill currentDrill : this.drills) {
        currentDrill.reset();
      }
    }
    for (MazeSearchElement currentInfo : mazeSearchElements) {
      currentInfo.reset();
    }
  }

  /**
   * Invalidates the drills of this page so that they are recalculated at the next call of
   * getDrills().
   */
  public void invalidate() {
    this.drills = null;
  }

  /** Emits optional diagnostics for the drills on this page. */
  public void emitDiagnostics(AutorouteDiagnostic.Sink sink, double intensity) {
    if (sink == null || intensity <= 0 || drills == null) {
      return;
    }
    for (ExpansionDrill currentDrill : drills) {
      currentDrill.emitDiagnostic(sink, intensity);
    }
  }

  @Override
  public CompleteExpansionRoom otherRoom(CompleteExpansionRoom room) {
    return null;
  }

  @Override
  public int getId() {
    // Stable hash of shape and netNumber
    return 31 * shape.getId() + netNumber;
  }
}
