package app.freerouting.autoroute.decoupling;

import app.freerouting.autoroute.AutorouteAttemptResult;
import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ComponentOutline;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.StoppableThread;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.settings.RouterSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Primitive 3 ({@code OPPOSITE_LAYER_PIN}): Routes capacitors placed on the opposite outer layer
 * beneath an IC when the target IC pin is SMD and lacks a plane. Drops one via near the IC pin
 * outside the opposite-side capacitor's pads and courtyard to bring the net to the capacitor's
 * layer, then routes point-to-point on the capacitor's layer.
 *
 * <p>Stateless and thread-safe.
 */
public final class OppositeLayerPinPrimitive {

  private static final double[] VIA_RADII_MM = {0.50, 0.75, 1.05, 1.35};

  private OppositeLayerPinPrimitive() {}

  /**
   * Returns {@code true} if {@code sourcePin} and {@code targetPin} are on opposite layers and
   * {@code targetPin} does not already span {@code sourcePin.firstLayer()}.
   */
  public static boolean isEligible(Pin sourcePin, Pin targetPin) {
    if (sourcePin == null || targetPin == null) {
      return false;
    }
    return !targetPin.isOnLayer(sourcePin.firstLayer());
  }

  /**
   * Routes an opposite-layer leg from {@code sourcePin} (on {@code capLayer}) to {@code targetPin}
   * (on {@code ownerLayer}).
   */
  public static BatchDecouplingRouter.LegRouteOutcome route(
      RoutingBoard board,
      RouterSettings settings,
      StoppableThread thread,
      Pin sourcePin,
      Pin targetPin,
      Pin siblingPin,
      int netNo,
      int otherNetNo,
      int ownerCompId,
      int capCompId,
      double traceWidthScale,
      double maxStrapLengthMm,
      double mmResolution) {
    if (!isEligible(sourcePin, targetPin)) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "LAYER_MISMATCH", List.of(), 0.0, null);
    }

    boolean oppositeSideEnabled =
        settings.decoupling == null
            || settings.decoupling.oppositeSideRouting == null
            || Boolean.TRUE.equals(settings.decoupling.oppositeSideRouting);
    if (!oppositeSideEnabled) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "OPPOSITE_SIDE_DISABLED", List.of(), 0.0, null);
    }

    int capLayer = sourcePin.firstLayer();
    int ownerLayer = targetPin.firstLayer();
    AutorouteControl control = new AutorouteControl(board, netNo, settings);
    if (capLayer < 0
        || capLayer >= control.layerCount
        || ownerLayer < 0
        || ownerLayer >= control.layerCount
        || !control.layerActive[capLayer]
        || !control.layerActive[ownerLayer]) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "LAYER_DISABLED", List.of(), 0.0, null);
    }

    if (sourcePin.getConnectedSet(netNo).contains(targetPin)) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          true, "ALREADY_CONNECTED", List.of(), 0.0, null);
    }

    int maxClearance =
        Math.max(
            board.rules.clearanceMatrix.maxValue(capLayer),
            board.rules.clearanceMatrix.maxValue(ownerLayer));
    IntBox capCourtyardBox =
        computeCapCourtyardBox(board, capCompId, sourcePin, siblingPin, maxClearance);

    // Step 1: Drop one via near the target IC pin (outside the opposite-side cap's pads &
    // courtyard) and route point-to-point on capLayer.
    PlaneViaPrimitive.ViaSpec viaSpec = PlaneViaPrimitive.resolveViaSpec(board, targetPin, netNo);
    if (viaSpec != null && viaSpec.padstack() != null) {
      List<Integer> halfWidths =
          SameLayerPinPrimitive.computeHalfWidthCandidates(
              board, settings, netNo, capLayer, traceWidthScale, mmResolution);
      List<IntPoint> viaSpots =
          generateNearPinViaSpots(board, targetPin, sourcePin, ownerCompId, mmResolution);

      for (IntPoint viaCenter : viaSpots) {
        if ((thread != null && (thread.isStopRequested() || thread.isStopAutoRouterRequested()))
            || Thread.currentThread().isInterrupted()) {
          break;
        }
        if (!board.getBoundingBox().contains(viaCenter)) {
          continue;
        }
        if (capCourtyardBox != null && capCourtyardBox.contains(viaCenter)) {
          continue;
        }
        if (isBlockedNearPin(
            board, viaCenter, capLayer, ownerLayer, netNo, targetPin, mmResolution)) {
          continue;
        }

        for (int capHalfWidth : halfWidths) {
          BatchDecouplingRouter.LegRouteOutcome outcome =
              tryViaAndSurfaceRoute(
                  board,
                  settings,
                  thread,
                  sourcePin,
                  targetPin,
                  viaCenter,
                  viaSpec,
                  capLayer,
                  ownerLayer,
                  netNo,
                  otherNetNo,
                  ownerCompId,
                  capCompId,
                  capHalfWidth,
                  maxStrapLengthMm,
                  mmResolution);
          if (outcome.success()) {
            return outcome;
          }
        }
      }
    }

    // Step 2: Fallback to cross-layer AutorouteEngine with courtyard constraints
    control.viasAllowed = true;
    control.ripupAllowed = false;
    control.removeUnconnectedVias = false;
    if (settings.decoupling != null && settings.decoupling.maxDoorExpansions != null) {
      control.maxDoorExpansions = settings.decoupling.maxDoorExpansions;
    }
    for (int i = 0; i < control.layerCount; i++) {
      control.layerActive[i] = (i == capLayer || i == ownerLayer);
    }

    double[] scalesToTry =
        (traceWidthScale > 1.0) ? new double[] {traceWidthScale, 1.0} : new double[] {1.0};
    BatchDecouplingRouter.StrapAttemptOutcome fallbackOutcome = null;
    for (double scale : scalesToTry) {
      fallbackOutcome =
          BatchDecouplingRouter.tryRouteStrap(
              board,
              settings,
              thread,
              control,
              sourcePin,
              targetPin,
              Set.of(sourcePin),
              Set.of(targetPin),
              capLayer,
              ownerLayer,
              netNo,
              otherNetNo,
              ownerCompId,
              capCompId,
              scale,
              maxStrapLengthMm,
              mmResolution);
      if (fallbackOutcome.success()) {
        break;
      }
    }

    if (fallbackOutcome != null && fallbackOutcome.success()) {
      Via placedVia = null;
      for (Item it : fallbackOutcome.newItems()) {
        if (it instanceof Via v) {
          if (capCourtyardBox != null && capCourtyardBox.contains(v.getCenter())) {
            for (Item added : fallbackOutcome.newItems()) {
              added.setFixedState(FixedState.UNFIXED);
              added.assignComponentId(0);
              board.removeItem(added);
            }
            return new BatchDecouplingRouter.LegRouteOutcome(
                false, "VIA_INSIDE_CAP_COURTYARD_ROLLBACK", List.of(), 0.0, null);
          }
          placedVia = v;
        }
      }
      return new BatchDecouplingRouter.LegRouteOutcome(
          true,
          "ROUTED_OPPOSITE_FEEDTHROUGH_VIA",
          fallbackOutcome.newItems(),
          fallbackOutcome.lengthMm(),
          placedVia);
    }

    return new BatchDecouplingRouter.LegRouteOutcome(
        false,
        fallbackOutcome != null ? fallbackOutcome.status() : "NO_ROUTE_FOUND",
        List.of(),
        0.0,
        null);
  }

  private static BatchDecouplingRouter.LegRouteOutcome tryViaAndSurfaceRoute(
      RoutingBoard board,
      RouterSettings settings,
      StoppableThread thread,
      Pin sourcePin,
      Pin targetPin,
      IntPoint viaCenter,
      PlaneViaPrimitive.ViaSpec viaSpec,
      int capLayer,
      int ownerLayer,
      int netNo,
      int otherNetNo,
      int ownerCompId,
      int capCompId,
      int capHalfWidth,
      double maxStrapLengthMm,
      double mmResolution) {
    int maxClearance =
        Math.max(
            board.rules.clearanceMatrix.maxValue(capLayer),
            board.rules.clearanceMatrix.maxValue(ownerLayer));
    IntBox padUnion =
        sourcePin
            .boundingBox()
            .union(targetPin.boundingBox())
            .union(new IntBox(viaCenter, viaCenter));
    int searchRadius = (int) Math.ceil(maxStrapLengthMm * mmResolution) + maxClearance;
    DecouplingRouteCheckpoint checkpoint =
        DecouplingRouteCheckpoint.capture(board, padUnion.offset(searchRadius), -1, Set.of(netNo));

    Via placedVia =
        board.insertVia(
            viaSpec.padstack(),
            viaCenter,
            new int[] {netNo},
            viaSpec.clearanceClassIndex(),
            FixedState.UNFIXED,
            false);

    IntPoint icPinCenter = targetPin.getCenter().toFloat().round();
    int ownerHalfWidth = Math.max(1, board.rules.getTraceHalfWidth(netNo, ownerLayer));
    int traceClearanceClass = PlaneViaPrimitive.resolveTraceClearanceClass(board, targetPin, netNo);
    PolylineTrace ownerStub =
        board.insertTraceWithoutCleaning(
            new Polyline(icPinCenter, viaCenter),
            ownerLayer,
            ownerHalfWidth,
            new int[] {netNo},
            traceClearanceClass,
            FixedState.UNFIXED);

    if (placedVia == null
        || ownerStub == null
        || !placedVia.isOnLayer(capLayer)
        || !placedVia.isOnLayer(ownerLayer)
        || PlaneViaPrimitive.hasAnyClearanceViolation(board, padUnion, placedVia, ownerStub)) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.LegRouteOutcome(false, "VIA_BLOCKED", List.of(), 0.0, null);
    }

    // Route point-to-point on capLayer from sourcePin to placedVia
    AutorouteControl capControl = new AutorouteControl(board, netNo, settings);
    capControl.viasAllowed = false;
    capControl.ripupAllowed = false;
    capControl.removeUnconnectedVias = false;
    if (settings.decoupling != null && settings.decoupling.maxDoorExpansions != null) {
      capControl.maxDoorExpansions = settings.decoupling.maxDoorExpansions;
    }
    for (int i = 0; i < capControl.layerCount; i++) {
      capControl.layerActive[i] = (i == capLayer);
    }
    SameLayerPinPrimitive.applyExactHalfWidth(capControl, capLayer, capHalfWidth, board);

    var engine =
        board.initAutoroute(netNo, capControl.traceClearanceClassIndex, thread, (TimeLimit) null);
    AutorouteAttemptResult attempt =
        engine.autorouteConnection(
            Set.of(sourcePin), Set.of(placedVia), capControl, new TreeSet<>(), null);

    if (attempt.state != AutorouteAttemptState.ROUTED) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "NO_ROUTE_FOUND", List.of(), 0.0, null);
    }

    int accuracy = settings.tracePullTightAccuracy != null ? settings.tracePullTightAccuracy : 500;
    board.optChangedArea(
        new int[] {netNo},
        padUnion.offset(searchRadius).boundingOctagon(),
        accuracy,
        capControl.traceCosts,
        thread,
        0);

    List<Item> newItems = checkpoint.collectNewItems(board);
    if (!sourcePin.getConnectedSet(netNo).contains(targetPin)) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "DISCONNECTED_PIN_ROLLBACK", List.of(), 0.0, null);
    }

    double lengthMm = 0.0;
    for (Item item : newItems) {
      if (item instanceof Trace trace) {
        lengthMm += trace.getLength() / mmResolution;
      }
      if (!item.clearanceViolations().isEmpty()) {
        checkpoint.rollback(board);
        return new BatchDecouplingRouter.LegRouteOutcome(
            false, "DRC_ROLLBACK", List.of(), 0.0, null);
      }
    }

    if (lengthMm > maxStrapLengthMm) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "DISTANCE_EXCEEDED", List.of(), 0.0, null);
    }

    IntBox probeBox = padUnion.offset(2 * Math.max(maxClearance, 1000));
    if (!CourtyardEscapeProbe.isEscapePossible(
            board, ownerCompId, capCompId, probeBox, capLayer, netNo, otherNetNo, thread)
        || !CourtyardEscapeProbe.isEscapePossible(
            board, ownerCompId, capCompId, probeBox, ownerLayer, netNo, otherNetNo, thread)) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "TRAPPED_PIN_ROLLBACK", List.of(), 0.0, null);
    }

    return new BatchDecouplingRouter.LegRouteOutcome(
        true, "ROUTED_OPPOSITE_LAYER_PIN", newItems, lengthMm, placedVia);
  }

  static IntBox computeCapCourtyardBox(
      RoutingBoard board, int capCompId, Pin sourcePin, Pin siblingPin, int clearance) {
    IntBox box = sourcePin.boundingBox();
    if (siblingPin != null) {
      box = box.union(siblingPin.boundingBox());
    }
    if (capCompId > 0 && board != null) {
      for (Item it : board.getItems()) {
        if (it instanceof ComponentOutline co
            && co.getComponentId() == capCompId
            && (co.isCourtyard() || co.isClosed())) {
          box = box.union(co.boundingBox());
        }
      }
    }
    return box.offset(clearance);
  }

  private static List<IntPoint> generateNearPinViaSpots(
      RoutingBoard board, Pin targetPin, Pin sourcePin, int ownerCompId, double mmResolution) {
    FloatPoint pinCenter = targetPin.getCenter().toFloat();
    FloatPoint srcCenter = sourcePin.getCenter().toFloat();
    List<FloatPoint> dirs = new ArrayList<>();

    // Prefer direction toward the opposite-side capacitor, then outward from IC body
    double dx = srcCenter.x - pinCenter.x;
    double dy = srcCenter.y - pinCenter.y;
    double len = Math.hypot(dx, dy);
    if (len > 1.0) {
      dirs.add(new FloatPoint(dx / len, dy / len));
    }
    if (ownerCompId > 0 && board.components.get(ownerCompId) != null) {
      var icLoc = board.components.get(ownerCompId).getLocation();
      if (icLoc != null) {
        FloatPoint icCenter = icLoc.toFloat();
        double ox = pinCenter.x - icCenter.x;
        double oy = pinCenter.y - icCenter.y;
        double olen = Math.hypot(ox, oy);
        if (olen > 1.0) {
          dirs.add(new FloatPoint(ox / olen, oy / olen));
        }
      }
    }
    double[][] cardinals = {
      {1, 0},
      {-1, 0},
      {0, 1},
      {0, -1},
      {0.7071, 0.7071},
      {-0.7071, 0.7071},
      {0.7071, -0.7071},
      {-0.7071, -0.7071}
    };
    for (double[] c : cardinals) {
      dirs.add(new FloatPoint(c[0], c[1]));
    }

    List<IntPoint> spots = new ArrayList<>();
    for (double rMm : VIA_RADII_MM) {
      double rUnits = rMm * mmResolution;
      for (FloatPoint d : dirs) {
        IntPoint pt =
            new FloatPoint(pinCenter.x + d.x * rUnits, pinCenter.y + d.y * rUnits).round();
        if (!spots.contains(pt)) {
          spots.add(pt);
        }
      }
    }
    return spots;
  }

  private static boolean isBlockedNearPin(
      RoutingBoard board,
      IntPoint viaCenter,
      int capLayer,
      int ownerLayer,
      int netNo,
      Pin targetPin,
      double mmResolution) {
    int pad = (int) Math.max(50, Math.round(0.02 * mmResolution));
    IntBox ptBox = new IntBox(viaCenter, viaCenter).offset(pad);
    var tree = board.searchTreeManager.getDefaultTree();
    for (int layer : new int[] {capLayer, ownerLayer}) {
      for (SearchTreeObject obj : tree.overlappingObjects(ptBox, layer)) {
        if ((obj instanceof ViaObstacleArea || obj instanceof ObstacleArea)
            && obj instanceof Item item
            && !item.containsNet(netNo)) {
          return true;
        }
        if (obj instanceof Via) {
          return true;
        }
        if (obj instanceof Pin p && !p.equals(targetPin) && !p.containsNet(netNo)) {
          return true;
        }
      }
    }
    return false;
  }
}
