package app.freerouting.autoroute.decoupling;

import app.freerouting.autoroute.AutorouteAttemptResult;
import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.autoroute.maze.AutorouteEngine;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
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
 * Primitive 1 ({@code SAME_LAYER_PIN}): Direct point-to-point surface routing for decoupling legs
 * where the capacitor pad and target IC pin share an outer layer, or where the target IC pin is
 * Through-Hole and spans the capacitor's layer.
 *
 * <p>Supports scaled trace widths with neck-down fallback for thick power net classes, axial
 * pad-end exits, and under-body or flank detours for 180-degree rotated capacitors. Stateless and
 * thread-safe.
 */
public final class SameLayerPinPrimitive {

  private SameLayerPinPrimitive() {}

  /**
   * Checks whether {@code sourcePin} and {@code targetPin} are eligible for same-layer or THT
   * surface routing on {@code sourcePin}'s layer.
   */
  public static boolean isEligible(Pin sourcePin, Pin targetPin) {
    if (sourcePin == null || targetPin == null) {
      return false;
    }
    int capLayer = sourcePin.firstLayer();
    return targetPin.isOnLayer(capLayer);
  }

  /**
   * Routes a single surface leg from {@code sourcePin} to {@code targetPin} on {@code
   * sourcePin.firstLayer()}.
   *
   * @param board routing board
   * @param settings router settings
   * @param thread stoppable thread context
   * @param sourcePin capacitor pad pin
   * @param targetPin target IC pin (same outer layer or Through-Hole)
   * @param siblingPin opposite pad of the same capacitor (used for axial exit / 180-deg detection)
   * @param netNo net number being routed
   * @param otherNetNo the other net on the capacitor (for {@link CourtyardEscapeProbe})
   * @param ownerCompId owner IC component ID
   * @param capCompId capacitor component ID
   * @param widthScale preferred trace width multiplier (e.g. 1.5x)
   * @param maxStrapLengthMm maximum allowed strap length in mm
   * @param mmResolution board units per mm
   * @return outcome of the surface routing attempt
   */
  public static BatchDecouplingRouter.StrapAttemptOutcome route(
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
      double widthScale,
      double maxStrapLengthMm,
      double mmResolution) {
    if (!isEligible(sourcePin, targetPin)) {
      return new BatchDecouplingRouter.StrapAttemptOutcome(false, "LAYER_MISMATCH", 0.0, List.of());
    }

    int capLayer = sourcePin.firstLayer();
    AutorouteControl control = new AutorouteControl(board, netNo, settings);
    if (capLayer < 0 || capLayer >= control.layerCount || !control.layerActive[capLayer]) {
      return new BatchDecouplingRouter.StrapAttemptOutcome(false, "LAYER_DISABLED", 0.0, List.of());
    }

    if (sourcePin.getConnectedSet(netNo).contains(targetPin)) {
      return new BatchDecouplingRouter.StrapAttemptOutcome(
          true, "ALREADY_CONNECTED", 0.0, List.of());
    }

    double maxStrapLengthUnits = maxStrapLengthMm * mmResolution;
    double lateralDistUnits =
        sourcePin.getCenter().toFloat().distance(targetPin.getCenter().toFloat());
    if (lateralDistUnits > maxStrapLengthUnits) {
      return new BatchDecouplingRouter.StrapAttemptOutcome(
          false, "DISTANCE_EXCEEDED", 0.0, List.of());
    }

    control.viasAllowed = false;
    control.ripupAllowed = false;
    control.removeUnconnectedVias = false;
    for (int i = 0; i < control.layerCount; i++) {
      control.layerActive[i] = (i == capLayer);
    }
    int configuredMaxDoors =
        (settings.decoupling != null && settings.decoupling.maxDoorExpansions != null)
            ? settings.decoupling.maxDoorExpansions
            : Integer.MAX_VALUE;

    boolean isRotated180 = isRotated180(sourcePin, targetPin, siblingPin);
    List<Integer> halfWidths =
        computeHalfWidthCandidates(board, settings, netNo, capLayer, widthScale, mmResolution);

    String lastFailureStatus = "NO_ROUTE_FOUND";
    for (int halfWidth : halfWidths) {
      if ((thread != null && (thread.isStopRequested() || thread.isStopAutoRouterRequested()))
          || Thread.currentThread().isInterrupted()) {
        break;
      }

      control.maxDoorExpansions = configuredMaxDoors;
      BatchDecouplingRouter.StrapAttemptOutcome direct =
          attemptSurfaceRoute(
              board,
              settings,
              thread,
              control,
              sourcePin,
              targetPin,
              siblingPin,
              capLayer,
              netNo,
              otherNetNo,
              ownerCompId,
              capCompId,
              halfWidth,
              maxStrapLengthMm,
              mmResolution,
              false);
      if (direct.success()) {
        return direct;
      }
      lastFailureStatus = direct.status();

      // If direct surface route failed (e.g. 180-deg rotated cap needing flank detour or
      // blocked perpendicular pad exit), retry with an explicit axial pad-end exit stub.
      if (siblingPin != null) {
        if (isRotated180 && configuredMaxDoors < Integer.MAX_VALUE / 2) {
          control.maxDoorExpansions = configuredMaxDoors * 2;
        }
        BatchDecouplingRouter.StrapAttemptOutcome axial =
            attemptSurfaceRoute(
                board,
                settings,
                thread,
                control,
                sourcePin,
                targetPin,
                siblingPin,
                capLayer,
                netNo,
                otherNetNo,
                ownerCompId,
                capCompId,
                halfWidth,
                maxStrapLengthMm,
                mmResolution,
                true);
        if (axial.success()) {
          return axial;
        }
        lastFailureStatus = axial.status();
      }
    }

    return new BatchDecouplingRouter.StrapAttemptOutcome(false, lastFailureStatus, 0.0, List.of());
  }

  private static BatchDecouplingRouter.StrapAttemptOutcome attemptSurfaceRoute(
      RoutingBoard board,
      RouterSettings settings,
      StoppableThread thread,
      AutorouteControl control,
      Pin sourcePin,
      Pin targetPin,
      Pin siblingPin,
      int capLayer,
      int netNo,
      int otherNetNo,
      int ownerCompId,
      int capCompId,
      int halfWidth,
      double maxStrapLengthMm,
      double mmResolution,
      boolean forceAxialExit) {
    IntBox padUnion = sourcePin.boundingBox().union(targetPin.boundingBox());
    int maxClearance =
        (capLayer >= 0 && capLayer < board.getLayerCount())
            ? board.rules.clearanceMatrix.maxValue(capLayer)
            : 0;
    int searchRadius = (int) Math.ceil(maxStrapLengthMm * mmResolution) + maxClearance;
    IntBox searchBox = padUnion.offset(searchRadius);

    DecouplingRouteCheckpoint checkpoint =
        DecouplingRouteCheckpoint.capture(board, searchBox, capLayer, Set.of(netNo));

    applyExactHalfWidth(control, capLayer, halfWidth, board);

    Set<Item> maskedSource = Set.of(sourcePin);
    if (forceAxialExit) {
      PolylineTrace axialStub =
          insertAxialExitStub(board, sourcePin, siblingPin, capLayer, halfWidth, netNo, control);
      if (axialStub == null) {
        checkpoint.rollback(board);
        return new BatchDecouplingRouter.StrapAttemptOutcome(
            false, "AXIAL_EXIT_BLOCKED", 0.0, List.of());
      }
      maskedSource = Set.of(sourcePin, axialStub);
    }

    var engine =
        board.initAutoroute(netNo, control.traceClearanceClassIndex, thread, (TimeLimit) null);
    AutorouteAttemptResult attempt =
        engine.autorouteConnection(maskedSource, Set.of(targetPin), control, new TreeSet<>(), null);

    if (attempt.state != AutorouteAttemptState.ROUTED) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.StrapAttemptOutcome(false, "NO_ROUTE_FOUND", 0.0, List.of());
    }

    int accuracy = settings.tracePullTightAccuracy != null ? settings.tracePullTightAccuracy : 500;
    board.optChangedArea(
        new int[] {netNo}, searchBox.boundingOctagon(), accuracy, control.traceCosts, thread, 0);

    List<Item> newItems = checkpoint.collectNewItems(board);
    for (Item newItem : newItems) {
      if (newItem instanceof Via) {
        checkpoint.rollback(board);
        return new BatchDecouplingRouter.StrapAttemptOutcome(
            false, "UNEXPECTED_VIA_IN_SURFACE_STRAP", 0.0, List.of());
      }
      if (newItem instanceof Trace trace) {
        for (Item contact : trace.getNormalContacts()) {
          if (contact instanceof Pin pin
              && pin.firstLayer() == pin.lastLayer()
              && trace.getLayer() != pin.firstLayer()) {
            checkpoint.rollback(board);
            return new BatchDecouplingRouter.StrapAttemptOutcome(
                false, "FALSE_LAYER_PAD_CONTACT_ROLLBACK", 0.0, List.of());
          }
        }
      }
    }

    if (!sourcePin.getConnectedSet(netNo).contains(targetPin)) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.StrapAttemptOutcome(
          false, "DISCONNECTED_PIN_ROLLBACK", 0.0, List.of());
    }

    double lengthMm = 0.0;
    for (Item newItem : newItems) {
      if (newItem instanceof Trace trace) {
        lengthMm += trace.getLength() / mmResolution;
      }
      if (!newItem.clearanceViolations().isEmpty()) {
        checkpoint.rollback(board);
        return new BatchDecouplingRouter.StrapAttemptOutcome(false, "DRC_ROLLBACK", 0.0, List.of());
      }
    }

    if (lengthMm > maxStrapLengthMm) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.StrapAttemptOutcome(
          false, "DISTANCE_EXCEEDED", 0.0, List.of());
    }

    IntBox strapBox = padUnion;
    for (Item newItem : newItems) {
      strapBox = strapBox.union(newItem.boundingBox());
    }
    IntBox probeBox = strapBox.offset(2 * Math.max(maxClearance, 1000));
    boolean escapeSafe =
        CourtyardEscapeProbe.isEscapePossible(
            board, ownerCompId, capCompId, probeBox, capLayer, netNo, otherNetNo, thread);
    if (!escapeSafe) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.StrapAttemptOutcome(
          false, "TRAPPED_PIN_ROLLBACK", 0.0, List.of());
    }

    return new BatchDecouplingRouter.StrapAttemptOutcome(true, "ROUTED", lengthMm, newItems);
  }

  private static PolylineTrace insertAxialExitStub(
      RoutingBoard board,
      Pin sourcePin,
      Pin siblingPin,
      int capLayer,
      int halfWidth,
      int netNo,
      AutorouteControl control) {
    if (siblingPin == null) {
      return null;
    }
    FloatPoint srcCenter = sourcePin.getCenter().toFloat();
    FloatPoint sibCenter = siblingPin.getCenter().toFloat();
    double dx = srcCenter.x - sibCenter.x;
    double dy = srcCenter.y - sibCenter.y;
    double dist = Math.hypot(dx, dy);
    if (dist < 10.0) {
      return null;
    }
    double ux = dx / dist;
    double uy = dy / dist;

    IntBox padBox = sourcePin.boundingBox();
    double padExtent = 0.5 * (Math.abs(ux) * padBox.width() + Math.abs(uy) * padBox.height());
    int clearance =
        board.rules.clearanceMatrix.getValue(
            control.traceClearanceClassIndex, sourcePin.clearanceClassIndex(), capLayer, false);
    double step = padExtent + halfWidth + Math.max(clearance, 100);

    IntPoint start = sourcePin.getCenter().toFloat().round();
    IntPoint exit = new FloatPoint(srcCenter.x + ux * step, srcCenter.y + uy * step).round();
    if (start.equals(exit) || !board.getBoundingBox().contains(exit)) {
      return null;
    }

    Polyline poly = new Polyline(start, exit);
    PolylineTrace stub =
        board.insertTraceWithoutCleaning(
            poly,
            capLayer,
            halfWidth,
            new int[] {netNo},
            control.traceClearanceClassIndex,
            FixedState.UNFIXED);
    if (stub == null || !stub.clearanceViolations().isEmpty()) {
      return null;
    }
    return stub;
  }

  static boolean isRotated180(Pin sourcePin, Pin targetPin, Pin siblingPin) {
    if (sourcePin == null || targetPin == null || siblingPin == null) {
      return false;
    }
    FloatPoint src = sourcePin.getCenter().toFloat();
    FloatPoint tgt = targetPin.getCenter().toFloat();
    FloatPoint sib = siblingPin.getCenter().toFloat();
    double ax = src.x - sib.x;
    double ay = src.y - sib.y;
    double tx = tgt.x - src.x;
    double ty = tgt.y - src.y;
    return (ax * tx + ay * ty) < 0.0;
  }

  static List<Integer> computeHalfWidthCandidates(
      RoutingBoard board,
      RouterSettings settings,
      int netNo,
      int layer,
      double widthScale,
      double mmResolution) {
    int baseHalfWidth = Math.max(1, board.rules.getTraceHalfWidth(netNo, layer));
    int defaultHalfWidth =
        board.rules.getDefaultNetClass() != null
            ? Math.max(1, board.rules.getDefaultNetClass().getTraceHalfWidth(layer))
            : baseHalfWidth;

    double neckWidthUm = settings.getNeckWidthUm();
    int neckHalfWidth =
        (neckWidthUm > 0.0)
            ? (int) Math.max(1, Math.round(neckWidthUm * (mmResolution / 1000.0) / 2.0))
            : Math.min(baseHalfWidth, defaultHalfWidth);

    List<Integer> candidates = new ArrayList<>(3);
    if (widthScale > 1.0) {
      int scaled = (int) Math.max(baseHalfWidth, Math.round(baseHalfWidth * widthScale));
      candidates.add(scaled);
    }
    if (!candidates.contains(baseHalfWidth)) {
      candidates.add(baseHalfWidth);
    }
    if (neckHalfWidth < baseHalfWidth && !candidates.contains(neckHalfWidth)) {
      candidates.add(neckHalfWidth);
    }
    return candidates;
  }

  static void applyExactHalfWidth(
      AutorouteControl control, int layer, int effectiveHalfWidth, RoutingBoard board) {
    control.traceHalfWidth[layer] = effectiveHalfWidth;
    control.compensatedTraceHalfWidth[layer] =
        effectiveHalfWidth
            + board.rules.clearanceMatrix.clearanceCompensationValue(
                control.traceClearanceClassIndex, layer);
    int safetyMargin =
        board.rules.clearanceMatrix.getValue(
                control.traceClearanceClassIndex, control.traceClearanceClassIndex, layer, true)
            - board.rules.clearanceMatrix.getValue(
                control.traceClearanceClassIndex, control.traceClearanceClassIndex, layer, false);
    control.traceClearanceOffset[layer] =
        control.compensatedTraceHalfWidth[layer]
            + AutorouteEngine.TRACE_WIDTH_TOLERANCE
            + safetyMargin;
  }
}
