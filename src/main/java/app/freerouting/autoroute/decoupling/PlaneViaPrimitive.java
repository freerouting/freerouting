package app.freerouting.autoroute.decoupling;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.StoppableThread;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Primitive 2 ({@code PLANE_VIA}): Queries {@code ShapeSearchTree} for real overlapping {@link
 * ConductionArea} copper on a target plane layer (other than the pad's own layer), checks for an
 * existing local stitching via within {@value #LOCAL_STITCH_RADIUS_MM} mm, and otherwise inserts a
 * deterministic outward via and short stub directly outside the IC courtyard and keepouts.
 *
 * <p>Stateless and thread-safe.
 */
public final class PlaneViaPrimitive {

  /** Radius within which an existing plane-reaching via counts as a local stitching via. */
  public static final double LOCAL_STITCH_RADIUS_MM = 1.5;

  private static final double[] CANDIDATE_RADII_MM = {0.55, 0.80, 1.10, 1.40};

  private PlaneViaPrimitive() {}

  /**
   * Queries {@code ShapeSearchTree} to confirm whether real {@link ConductionArea} copper for
   * {@code netNo} exists on any layer other than {@code pad.firstLayer()} within {@value
   * #LOCAL_STITCH_RADIUS_MM} mm of the pad. Ignores unfilled zones and cutouts.
   */
  public static boolean hasTargetPlaneCopper(RoutingBoard board, Pin pad, int netNo) {
    if (board == null || pad == null || netNo <= 0 || board.searchTreeManager == null) {
      return false;
    }
    double mmResolution =
        board.communication.getResolution(app.freerouting.board.model.structure.Unit.MM);
    int probeRadius = (int) Math.ceil(LOCAL_STITCH_RADIUS_MM * mmResolution);
    IntBox probeBox = pad.boundingBox().offset(probeRadius);
    int padLayer = pad.firstLayer();
    int layerCount = board.getLayerCount();
    var tree = board.searchTreeManager.getDefaultTree();

    for (int layer = 0; layer < layerCount; layer++) {
      if (layer == padLayer) {
        continue;
      }
      Set<SearchTreeObject> objs = tree.overlappingObjects(probeBox, layer);
      for (SearchTreeObject obj : objs) {
        if (obj instanceof ConductionArea ca
            && ca.containsNet(netNo)
            && ca.getArea() != null
            && ca.getArea().boundingBox().intersects(probeBox)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Returns the first plane layer ({@code != padLayer}) whose {@link ConductionArea} copper on
   * {@code netNo} actually contains {@code point}, or {@code -1} if none (e.g. cutout / unfilled).
   */
  static int findOverlappingPlaneLayerAtPoint(
      RoutingBoard board, Point point, int padLayer, int netNo) {
    if (board == null || point == null || netNo <= 0 || board.searchTreeManager == null) {
      return -1;
    }
    IntPoint ip = point.toFloat().round();
    IntBox ptBox = new IntBox(ip, ip);
    int layerCount = board.getLayerCount();
    var tree = board.searchTreeManager.getDefaultTree();

    for (int layer = 0; layer < layerCount; layer++) {
      if (layer == padLayer) {
        continue;
      }
      Set<SearchTreeObject> objs = tree.overlappingObjects(ptBox, layer);
      for (SearchTreeObject obj : objs) {
        if (obj instanceof ConductionArea ca
            && ca.containsNet(netNo)
            && ca.getArea() != null
            && ca.getArea().contains(point)) {
          return layer;
        }
      }
    }
    return -1;
  }

  /**
   * Returns {@code true} if {@code via} reaches at least one plane layer ({@code != padLayer})
   * whose {@link ConductionArea} copper on {@code netNo} contains {@code via.getCenter()}.
   */
  static boolean viaReachesAnyPlaneLayer(RoutingBoard board, Via via, int padLayer, int netNo) {
    if (board == null || via == null || netNo <= 0 || board.searchTreeManager == null) {
      return false;
    }
    Point center = via.getCenter();
    IntPoint ip = center.toFloat().round();
    IntBox ptBox = new IntBox(ip, ip);
    int layerCount = board.getLayerCount();
    var tree = board.searchTreeManager.getDefaultTree();

    for (int layer = 0; layer < layerCount; layer++) {
      if (layer == padLayer || !via.isOnLayer(layer)) {
        continue;
      }
      Set<SearchTreeObject> objs = tree.overlappingObjects(ptBox, layer);
      for (SearchTreeObject obj : objs) {
        if (obj instanceof ConductionArea ca
            && ca.containsNet(netNo)
            && ca.getArea() != null
            && ca.getArea().contains(center)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Queries {@code ShapeSearchTree} within {@code radiusMm} of {@code pad} for an existing {@link
   * Via} on {@code netNo} that connects {@code pad.firstLayer()} to a real target plane layer.
   */
  public static Via findLocalStitchingVia(
      RoutingBoard board, Pin pad, int netNo, double radiusMm, double mmResolution) {
    if (board == null || pad == null || netNo <= 0 || board.searchTreeManager == null) {
      return null;
    }
    int padLayer = pad.firstLayer();
    int radiusUnits = (int) Math.ceil(radiusMm * mmResolution);
    IntBox searchBox = pad.boundingBox().offset(radiusUnits);
    FloatPoint padCenter = pad.getCenter().toFloat();
    Set<SearchTreeObject> objs =
        board.searchTreeManager.getDefaultTree().overlappingObjects(searchBox, padLayer);

    Via bestVia = null;
    double bestDist = Double.MAX_VALUE;
    for (SearchTreeObject obj : objs) {
      if (obj instanceof Via via && via.containsNet(netNo) && via.isOnLayer(padLayer)) {
        double dist = via.getCenter().toFloat().distance(padCenter);
        if (dist <= radiusUnits
            && viaReachesAnyPlaneLayer(board, via, padLayer, netNo)
            && (dist < bestDist || (dist == bestDist && via.getId() < bestVia.getId()))) {
          bestDist = dist;
          bestVia = via;
        }
      }
    }
    return bestVia;
  }

  /**
   * Routes a {@code PLANE_VIA} leg from {@code pad} to an overlapping inner/other-layer plane on
   * {@code netNo}. Even if {@code pad} sits inside a same-layer {@link ConductionArea} pour,
   * requires a local stitching via within {@value #LOCAL_STITCH_RADIUS_MM} mm reaching the target
   * plane layer—reusing an existing one if present, or inserting a deterministic outward via and
   * short stub directly.
   */
  public static BatchDecouplingRouter.LegRouteOutcome route(
      RoutingBoard board,
      Pin pad,
      Pin siblingPin,
      int netNo,
      int otherNetNo,
      int ownerCompId,
      int capCompId,
      double maxStubLengthMm,
      double mmResolution,
      IntBox forbiddenCourtyardBox,
      FloatPoint primaryTarget,
      FloatPoint secondaryTarget,
      StoppableThread thread) {
    if (board == null || pad == null || netNo <= 0) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "PLANE_VIA_INVALID_INPUT", List.of(), 0.0, null);
    }

    int padLayer = pad.firstLayer();
    // 1. Through-hole pad already spans a real plane layer?
    if (pad.firstLayer() != pad.lastLayer()) {
      int planeLayer = findOverlappingPlaneLayerAtPoint(board, pad.getCenter(), padLayer, netNo);
      if (planeLayer >= 0 && pad.isOnLayer(planeLayer)) {
        return new BatchDecouplingRouter.LegRouteOutcome(
            true, "ALREADY_CONNECTED", List.of(), 0.0, null);
      }
    }

    // 2. Check for an existing local stitching via within 1.5 mm reaching a real target plane layer
    double stitchRadiusMm = Math.min(LOCAL_STITCH_RADIUS_MM, maxStubLengthMm);
    Via existingStitchVia = findLocalStitchingVia(board, pad, netNo, stitchRadiusMm, mmResolution);
    if (existingStitchVia != null) {
      if (pad.getConnectedSet(netNo).contains(existingStitchVia)) {
        return new BatchDecouplingRouter.LegRouteOutcome(
            true, "ALREADY_CONNECTED", List.of(), 0.0, existingStitchVia);
      }
      // Route/insert a short direct stub to the existing stitching via
      BatchDecouplingRouter.LegRouteOutcome stubToExisting =
          tryInsertStubToExistingVia(
              board,
              pad,
              existingStitchVia,
              netNo,
              otherNetNo,
              ownerCompId,
              capCompId,
              mmResolution,
              thread);
      if (stubToExisting.success()) {
        return stubToExisting;
      }
    }

    // 3. Confirm real plane copper exists on another layer within stub reach
    if (!hasTargetPlaneCopper(board, pad, netNo)) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "NO_GROUND_PLANE", List.of(), 0.0, null);
    }

    // 4. Resolve via padstack and clearance class for netNo
    ViaSpec viaSpec = resolveViaSpec(board, pad, netNo);
    if (viaSpec == null || viaSpec.padstack() == null) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "PLANE_VIA_NO_PADSTACK", List.of(), 0.0, null);
    }

    int halfWidth = Math.max(1, board.rules.getTraceHalfWidth(netNo, padLayer));
    int traceClearanceClass = resolveTraceClearanceClass(board, pad, netNo);

    // 5. Generate deterministic candidate via spots outside courtyard, outline, and keepouts
    List<IntPoint> candidates =
        generateCandidateViaSpots(
            pad, siblingPin, maxStubLengthMm, mmResolution, primaryTarget, secondaryTarget);

    for (IntPoint viaCenter : candidates) {
      if ((thread != null && (thread.isStopRequested() || thread.isStopAutoRouterRequested()))
          || Thread.currentThread().isInterrupted()) {
        break;
      }
      if (!board.getBoundingBox().contains(viaCenter)) {
        continue;
      }
      if (forbiddenCourtyardBox != null && forbiddenCourtyardBox.contains(viaCenter)) {
        continue;
      }
      int targetPlaneLayer = findOverlappingPlaneLayerAtPoint(board, viaCenter, padLayer, netNo);
      if (targetPlaneLayer < 0) {
        continue;
      }
      if (isBlockedByKeepout(board, viaCenter, padLayer, targetPlaneLayer, netNo)
          || isTooCloseToOwnerPins(board, viaCenter, viaSpec.padstack(), padLayer, ownerCompId)) {
        continue;
      }

      int checkPad = (int) Math.max(100, Math.round(0.25 * mmResolution));
      IntBox checkBox = pad.boundingBox().union(new IntBox(viaCenter, viaCenter)).offset(checkPad);
      DecouplingRouteCheckpoint checkpoint =
          DecouplingRouteCheckpoint.capture(board, checkBox, -1, Set.of(netNo));

      Via placedVia =
          board.insertVia(
              viaSpec.padstack(),
              viaCenter,
              new int[] {netNo},
              viaSpec.clearanceClassIndex(),
              FixedState.UNFIXED,
              false);

      IntPoint padCenter = pad.getCenter().toFloat().round();
      PolylineTrace stub =
          board.insertTraceWithoutCleaning(
              new Polyline(padCenter, viaCenter),
              padLayer,
              halfWidth,
              new int[] {netNo},
              traceClearanceClass,
              FixedState.UNFIXED);

      if (placedVia == null
          || stub == null
          || !placedVia.isOnLayer(targetPlaneLayer)
          || hasAnyClearanceViolation(board, checkBox, placedVia, stub)) {
        checkpoint.rollback(board);
        continue;
      }

      IntBox probeBox = checkBox;
      if (!CourtyardEscapeProbe.isEscapePossible(
          board, ownerCompId, capCompId, probeBox, padLayer, netNo, otherNetNo, thread)) {
        checkpoint.rollback(board);
        continue;
      }

      double stubLenMm = stub.getLength() / mmResolution;
      return new BatchDecouplingRouter.LegRouteOutcome(
          true, "ROUTED_PLANE_VIA", checkpoint.collectNewItems(board), stubLenMm, placedVia);
    }

    // Tier 3 bank fallback: if new via placement was blocked (e.g. drill-to-drill DRC in a tight
    // parallel capacitor bank), share an existing same-net plane-reaching via within 3.5 mm.
    Via bankShareVia = findLocalStitchingVia(board, pad, netNo, 3.5, mmResolution);
    if (bankShareVia != null && !bankShareVia.equals(existingStitchVia)) {
      if (pad.getConnectedSet(netNo).contains(bankShareVia)) {
        return new BatchDecouplingRouter.LegRouteOutcome(
            true, "ALREADY_CONNECTED", List.of(), 0.0, bankShareVia);
      }
      BatchDecouplingRouter.LegRouteOutcome sharedOutcome =
          tryInsertStubToExistingVia(
              board,
              pad,
              bankShareVia,
              netNo,
              otherNetNo,
              ownerCompId,
              capCompId,
              mmResolution,
              thread);
      if (sharedOutcome.success()) {
        return sharedOutcome;
      }
    }

    return new BatchDecouplingRouter.LegRouteOutcome(
        false, "PLANE_VIA_FAILED", List.of(), 0.0, null);
  }

  private static BatchDecouplingRouter.LegRouteOutcome tryInsertStubToExistingVia(
      RoutingBoard board,
      Pin pad,
      Via existingVia,
      int netNo,
      int otherNetNo,
      int ownerCompId,
      int capCompId,
      double mmResolution,
      StoppableThread thread) {
    int padLayer = pad.firstLayer();
    IntPoint padCenter = pad.getCenter().toFloat().round();
    IntPoint viaCenter = existingVia.getCenter().toFloat().round();
    if (padCenter.equals(viaCenter)) {
      return new BatchDecouplingRouter.LegRouteOutcome(
          true, "ALREADY_CONNECTED", List.of(), 0.0, existingVia);
    }

    int halfWidth = Math.max(1, board.rules.getTraceHalfWidth(netNo, padLayer));
    int traceClearanceClass = resolveTraceClearanceClass(board, pad, netNo);
    IntBox checkBox = pad.boundingBox().union(existingVia.boundingBox()).offset(2000);
    DecouplingRouteCheckpoint checkpoint =
        DecouplingRouteCheckpoint.capture(board, checkBox, padLayer, Set.of(netNo));

    PolylineTrace stub =
        board.insertTraceWithoutCleaning(
            new Polyline(padCenter, viaCenter),
            padLayer,
            halfWidth,
            new int[] {netNo},
            traceClearanceClass,
            FixedState.UNFIXED);

    if (stub == null
        || !stub.clearanceViolations().isEmpty()
        || !pad.getConnectedSet(netNo).contains(existingVia)
        || !CourtyardEscapeProbe.isEscapePossible(
            board, ownerCompId, capCompId, checkBox, padLayer, netNo, otherNetNo, thread)) {
      checkpoint.rollback(board);
      return new BatchDecouplingRouter.LegRouteOutcome(
          false, "STITCH_STUB_FAILED", List.of(), 0.0, null);
    }

    return new BatchDecouplingRouter.LegRouteOutcome(
        true,
        "ROUTED_SHARED_PLANE_VIA",
        checkpoint.collectNewItems(board),
        stub.getLength() / mmResolution,
        existingVia);
  }

  private static List<IntPoint> generateCandidateViaSpots(
      Pin pad,
      Pin siblingPin,
      double maxStubLengthMm,
      double mmResolution,
      FloatPoint primaryTarget,
      FloatPoint secondaryTarget) {
    FloatPoint padCenter = pad.getCenter().toFloat();
    List<FloatPoint> unitDirs = new ArrayList<>(8);

    // 1. Preferred flank directions if provided
    addNormalizedDir(unitDirs, padCenter, primaryTarget);
    addNormalizedDir(unitDirs, padCenter, secondaryTarget);

    // 2. Axial outward direction away from sibling pad
    if (siblingPin != null) {
      FloatPoint sibCenter = siblingPin.getCenter().toFloat();
      double ax = padCenter.x - sibCenter.x;
      double ay = padCenter.y - sibCenter.y;
      double len = Math.hypot(ax, ay);
      if (len > 1.0) {
        double ux = ax / len;
        double uy = ay / len;
        addUniqueDir(unitDirs, ux, uy);
        // 45-degree outward flanks
        double cos45 = 0.70710678;
        addUniqueDir(unitDirs, (ux - uy) * cos45, (ux + uy) * cos45);
        addUniqueDir(unitDirs, (ux + uy) * cos45, (-ux + uy) * cos45);
      }
    }

    // 3. Cardinal and diagonal fallbacks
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
    for (double[] d : cardinals) {
      addUniqueDir(unitDirs, d[0], d[1]);
    }

    List<IntPoint> spots = new ArrayList<>();
    for (double radiusMm : CANDIDATE_RADII_MM) {
      if (radiusMm > maxStubLengthMm) {
        continue;
      }
      double radiusUnits = radiusMm * mmResolution;
      for (FloatPoint dir : unitDirs) {
        IntPoint candidate =
            new FloatPoint(padCenter.x + dir.x * radiusUnits, padCenter.y + dir.y * radiusUnits)
                .round();
        if (!spots.contains(candidate)) {
          spots.add(candidate);
        }
      }
    }
    return spots;
  }

  private static void addNormalizedDir(
      List<FloatPoint> dirs, FloatPoint origin, FloatPoint target) {
    if (origin == null || target == null) {
      return;
    }
    double dx = target.x - origin.x;
    double dy = target.y - origin.y;
    double len = Math.hypot(dx, dy);
    if (len > 1.0) {
      addUniqueDir(dirs, dx / len, dy / len);
    }
  }

  private static void addUniqueDir(List<FloatPoint> dirs, double ux, double uy) {
    for (FloatPoint existing : dirs) {
      if (existing.x * ux + existing.y * uy > 0.96) {
        return;
      }
    }
    dirs.add(new FloatPoint(ux, uy));
  }

  private static boolean isBlockedByKeepout(
      RoutingBoard board, IntPoint viaCenter, int padLayer, int planeLayer, int netNo) {
    IntBox ptBox = new IntBox(viaCenter, viaCenter);
    var tree = board.searchTreeManager.getDefaultTree();
    for (int layer : new int[] {padLayer, planeLayer}) {
      for (SearchTreeObject obj : tree.overlappingObjects(ptBox, layer)) {
        if ((obj instanceof ViaObstacleArea || obj instanceof ObstacleArea)
            && obj instanceof Item item
            && !item.containsNet(netNo)) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean isTooCloseToOwnerPins(
      RoutingBoard board, IntPoint viaCenter, Padstack viaPadstack, int padLayer, int ownerCompId) {
    if (ownerCompId <= 0) {
      return false;
    }
    Collection<Pin> ownerPins = board.getComponentPins(ownerCompId);
    if (ownerPins == null) {
      return false;
    }
    int viaWidth =
        viaPadstack.getShape(padLayer) != null
            ? viaPadstack.getShape(padLayer).boundingBox().width()
            : 0;
    FloatPoint vc = viaCenter.toFloat();
    for (Pin p : ownerPins) {
      double minSafeDist = (viaWidth + p.boundingBox().width()) / 2.0;
      if (vc.distance(p.getCenter().toFloat()) < minSafeDist) {
        return true;
      }
    }
    return false;
  }

  static boolean hasAnyClearanceViolation(
      RoutingBoard board, IntBox checkBox, Item via, Item stub) {
    if ((via != null && !via.clearanceViolations().isEmpty())
        || (stub != null && !stub.clearanceViolations().isEmpty())) {
      return true;
    }
    int maxClearance = 0;
    for (int l = 0; l < board.getLayerCount(); l++) {
      maxClearance = Math.max(maxClearance, board.rules.clearanceMatrix.maxValue(l));
    }
    IntBox queryBox = checkBox.offset(maxClearance);
    for (SearchTreeObject obj :
        board.searchTreeManager.getDefaultTree().overlappingObjects(queryBox, -1)) {
      if (obj instanceof Item item && item != via && item != stub) {
        for (var v : item.clearanceViolations()) {
          if (v.firstItem == via
              || v.secondItem == via
              || v.firstItem == stub
              || v.secondItem == stub) {
            return true;
          }
        }
      }
    }
    return false;
  }

  record ViaSpec(Padstack padstack, int clearanceClassIndex) {}

  static ViaSpec resolveViaSpec(RoutingBoard board, Pin pad, int netNo) {
    Net net = board.rules.nets.get(netNo);
    NetClass netClass = net != null ? net.getNetClass() : board.rules.getDefaultNetClass();
    if (netClass != null) {
      ViaRule viaRule = netClass.getViaRule();
      if (viaRule != null && viaRule.viaCount() > 0) {
        ViaInfo info = viaRule.getVia(0);
        if (info != null && info.getPadstack() != null) {
          return new ViaSpec(info.getPadstack(), info.getClearanceClassIndex());
        }
      }
    }
    Padstack fallback = board.library.getViaPadstack(0);
    return fallback != null ? new ViaSpec(fallback, pad.clearanceClassIndex()) : null;
  }

  static int resolveTraceClearanceClass(RoutingBoard board, Pin pad, int netNo) {
    Net net = board.rules.nets.get(netNo);
    NetClass netClass = net != null ? net.getNetClass() : board.rules.getDefaultNetClass();
    if (netClass != null && netClass.getTraceClearanceClass() > 0) {
      return netClass.getTraceClearanceClass();
    }
    return pad.clearanceClassIndex();
  }
}
