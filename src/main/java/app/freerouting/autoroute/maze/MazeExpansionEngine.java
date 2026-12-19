package app.freerouting.autoroute.maze;

import app.freerouting.autoroute.drill.DrillPage;
import app.freerouting.autoroute.drill.ExpansionDrill;
import app.freerouting.autoroute.expansion.CompleteExpansionRoom;
import app.freerouting.autoroute.expansion.ExpandableObject;
import app.freerouting.autoroute.expansion.ObstacleExpansionRoom;
import app.freerouting.board.actions.ForcedPadRouter;
import app.freerouting.board.actions.ForcedViaInserter;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Via;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatLine;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaKind;
import java.util.Collection;

/** Expands drill pages, existing vias, and candidate via layers for a maze search. */
final class MazeExpansionEngine {

  private final MazeSearchEngine search;

  MazeExpansionEngine(MazeSearchEngine search) {
    this.search = search;
  }

  void expandToDrill(ExpansionDrill drill, MazeListElement fromElement, int addCosts) {
    AutorouteControl ctrl = search.ctrl;
    int layer = fromElement.nextRoom.getLayer();
    int traceHalfWidth = ctrl.compensatedTraceHalfWidth[layer];
    boolean roomShapeIsThin = fromElement.nextRoom.getShape().minWidth() < 2 * traceHalfWidth;

    if (roomShapeIsThin
        && (fromElement.backtrackDoor == null
            || !drill.getShape().intersects(fromElement.backtrackDoor.getShape()))) {
      if (search.fanoutDiagnostics.enabled()) {
        search.fanoutDiagnostics.trace(
            "drill_rejected_thin_room_no_backtrack_intersection",
            "drill="
                + MazeSearchEngine.describeExpandable(drill)
                + ", from_door="
                + MazeSearchEngine.describeExpandable(fromElement.door)
                + ", backtrack="
                + MazeSearchEngine.describeExpandable(fromElement.backtrackDoor)
                + ", room="
                + MazeSearchEngine.describeRoom(fromElement.nextRoom));
      }
      return;
    }

    double viaRadius = ctrl.minRadiusOnLayerForSpan(drill.firstLayer, drill.lastLayer, layer);
    ConvexShape shrinkedDrillShape = drill.getShape().shrink(viaRadius);
    FloatPoint compareCorner = fromElement.shapeEntry.a.middlePoint(fromElement.shapeEntry.b);
    if (fromElement.door instanceof DrillPage
        && fromElement.backtrackDoor
            instanceof app.freerouting.autoroute.expansion.TargetItemExpansionDoor door
        && door.item instanceof Pin pin) {
      FloatPoint nearestExitCorner =
          pin.nearestTraceExitCorner(drill.location.toFloat(), traceHalfWidth, layer);
      if (nearestExitCorner != null) {
        compareCorner = nearestExitCorner;
      }
    }
    FloatPoint nearestPoint = shrinkedDrillShape.nearestPointApprox(compareCorner);
    FloatLine shapeEntry = new FloatLine(nearestPoint, nearestPoint);
    int sectionIndex = layer - drill.firstLayer;
    double expansionValue =
        fromElement.expansionValue
            + addCosts
            + nearestPoint.weightedDistance(
                compareCorner,
                ctrl.traceCosts[layer].horizontal(),
                ctrl.traceCosts[layer].vertical());
    ExpandableObject newBacktrackDoor;
    int newSectionNoOfBacktrackDoor;
    if (fromElement.door instanceof DrillPage) {
      newBacktrackDoor = fromElement.backtrackDoor;
      newSectionNoOfBacktrackDoor = fromElement.sectionNoOfBacktrackDoor;
    } else {
      newBacktrackDoor = fromElement.door;
      newSectionNoOfBacktrackDoor = fromElement.sectionNoOfDoor;
      expansionValue += ctrl.minNormalViaCost;
    }
    double sortingValue =
        expansionValue + search.destinationDistance.calculateWithPrepaidVia(nearestPoint, layer);
    MazeListElement newElement =
        new MazeListElement(
            drill,
            sectionIndex,
            newBacktrackDoor,
            newSectionNoOfBacktrackDoor,
            expansionValue,
            sortingValue,
            null,
            shapeEntry,
            fromElement.roomRipped,
            MazeSearchElement.Adjustment.NONE,
            false);
    search.mazeExpansionList.add(newElement);
    if (search.fanoutDiagnostics.enabled()) {
      search.fanoutDiagnostics.trace(
          "drill_accepted",
          "drill="
              + MazeSearchEngine.describeExpandable(drill)
              + ", room="
              + MazeSearchEngine.describeRoom(fromElement.nextRoom)
              + ", nearestPoint="
              + nearestPoint
              + ", expansionValue="
              + expansionValue);
    }
  }

  /** Inserts a drill page between a room and its candidate drills. */
  void expandToDrillPage(DrillPage drillPage, MazeListElement fromElement) {
    AutorouteControl ctrl = search.ctrl;
    int layer = fromElement.nextRoom.getLayer();
    FloatPoint fromElementShapeEntryMiddle =
        fromElement.shapeEntry.a.middlePoint(fromElement.shapeEntry.b);
    FloatPoint nearestPoint = drillPage.shape.nearestPoint(fromElementShapeEntryMiddle);
    double expansionValue = fromElement.expansionValue + ctrl.minNormalViaCost;
    double sortingValue =
        expansionValue
            + nearestPoint.weightedDistance(
                fromElementShapeEntryMiddle,
                ctrl.traceCosts[layer].horizontal(),
                ctrl.traceCosts[layer].vertical())
            + search.destinationDistance.calculateWithPrepaidVia(nearestPoint, layer);
    MazeListElement newElement =
        new MazeListElement(
            drillPage,
            layer,
            fromElement.door,
            fromElement.sectionNoOfDoor,
            expansionValue,
            sortingValue,
            fromElement.nextRoom,
            fromElement.shapeEntry,
            fromElement.roomRipped,
            MazeSearchElement.Adjustment.NONE,
            false);
    search.mazeExpansionList.add(newElement);
  }

  void expandToDrillsOfPage(MazeListElement fromElement) {
    AutorouteControl ctrl = search.ctrl;
    int fromRoomLayer = fromElement.sectionNoOfDoor;
    DrillPage drillPage = (DrillPage) fromElement.door;
    Collection<ExpansionDrill> drillList =
        drillPage.getDrills(
            search.autorouteEngine, ctrl.attachSmdAllowed, ctrl.centreOfGravityViaCandidate, ctrl);
    if (search.fanoutDiagnostics.enabled()) {
      search.fanoutDiagnostics.trace(
          "drill_page_scan",
          "candidate_count="
              + drillList.size()
              + ", attachSmdAllowed="
              + ctrl.attachSmdAllowed
              + ", room="
              + MazeSearchEngine.describeRoom(fromElement.nextRoom)
              + ", from_door="
              + MazeSearchEngine.describeExpandable(fromElement.door));
      if (drillList.isEmpty()) {
        if (search.fanoutDiagnostics.enabled()) {
          search.fanoutDiagnostics.trace("drill_page_empty", "no_candidates=true");
        }
      }
    }
    boolean firstMismatchLogged = false;
    for (ExpansionDrill currentDrill : drillList) {
      int sectionIndex = fromRoomLayer - currentDrill.firstLayer;
      if (sectionIndex < 0 || sectionIndex >= currentDrill.roomArr.length) {
        if (search.fanoutDiagnostics.enabled()) {
          search.fanoutDiagnostics.trace(
              "drill_rejected_section_out_of_range",
              "drill="
                  + MazeSearchEngine.describeExpandable(currentDrill)
                  + ", section="
                  + sectionIndex
                  + ", room_arr_len="
                  + currentDrill.roomArr.length);
        }
        continue;
      }
      if (currentDrill.roomArr[sectionIndex] != fromElement.nextRoom) {
        if (search.fanoutDiagnostics.enabled()) {
          search.fanoutDiagnostics.trace(
              "drill_rejected_room_mismatch",
              "drill="
                  + MazeSearchEngine.describeExpandable(currentDrill)
                  + ", expected_room="
                  + MazeSearchEngine.describeRoom(fromElement.nextRoom)
                  + ", drill_room="
                  + MazeSearchEngine.describeRoom(currentDrill.roomArr[sectionIndex]));
        }
        if (!firstMismatchLogged && search.fanoutDiagnostics.enabled()) {
          firstMismatchLogged = true;
          CompleteExpansionRoom expansionRoom = fromElement.nextRoom;
          CompleteExpansionRoom drillRoom = currentDrill.roomArr[sectionIndex];
          if (FRLogger.isTraceEnabled()) {
            FRLogger.trace(
                "FANOUT_DIAG event=first_room_mismatch_detail"
                    + ", pin="
                    + search.fanoutDiagnostics.labelForLog()
                    + ", net="
                    + ctrl.netNumber
                    + ", drillLocation="
                    + currentDrill.location
                    + ", expansion_room_id="
                    + System.identityHashCode(expansionRoom)
                    + ", expansion_room_bounds="
                    + (expansionRoom != null ? expansionRoom.getShape() : "null")
                    + ", drill_room_id="
                    + System.identityHashCode(drillRoom)
                    + ", drill_room_bounds="
                    + (drillRoom != null ? drillRoom.getShape() : "null")
                    + ", from_door_type="
                    + (fromElement.door != null
                        ? fromElement.door.getClass().getSimpleName()
                        : "null")
                    + ", backtrack_door_type="
                    + (fromElement.backtrackDoor != null
                        ? fromElement.backtrackDoor.getClass().getSimpleName()
                        : "null")
                    + ", sectionIndex="
                    + sectionIndex
                    + ", layer="
                    + fromRoomLayer);
          }
        }
        continue;
      }
      if (currentDrill.getMazeSearchElement(sectionIndex).isOccupied) {
        if (search.fanoutDiagnostics.enabled()) {
          search.fanoutDiagnostics.trace(
              "drill_rejected_section_occupied",
              "drill="
                  + MazeSearchEngine.describeExpandable(currentDrill)
                  + ", section="
                  + sectionIndex);
        }
        continue;
      }
      if (fromElement.backtrackDoor instanceof ExpansionDrill prevDrill
          && prevDrill.location.equals(currentDrill.location)
          && search.autorouteEngine.board.rules.getMinHoleToHole() > 0
          && !(ctrl.stackedMicroviasAllowed
              && canChainStackedMicrovias(ctrl, prevDrill, currentDrill, fromRoomLayer))) {
        continue;
      }
      expandToDrill(currentDrill, fromElement, 0);
    }
  }

  private static boolean canChainStackedMicrovias(
      AutorouteControl ctrl,
      ExpansionDrill prevDrill,
      ExpansionDrill currentDrill,
      int sharedLayer) {
    boolean touchesAtBoundary =
        (prevDrill.lastLayer == sharedLayer && currentDrill.firstLayer == sharedLayer)
            || (currentDrill.lastLayer == sharedLayer && prevDrill.firstLayer == sharedLayer);
    return touchesAtBoundary
        && hasEnabledMicroviaMask(ctrl, prevDrill)
        && hasEnabledMicroviaMask(ctrl, currentDrill);
  }

  private static boolean hasEnabledMicroviaMask(AutorouteControl ctrl, ExpansionDrill drill) {
    if (ctrl.viaInfos == null) {
      return false;
    }
    for (AutorouteControl.ViaMask mask : ctrl.viaInfos) {
      if (ctrl.isViaMaskEnabled(mask)
          && mask.kind == ViaKind.MICROVIA
          && mask.fromLayer == drill.firstLayer
          && mask.toLayer == drill.lastLayer) {
        return true;
      }
    }
    return false;
  }

  void expandToOtherLayers(MazeListElement listElement) {
    AutorouteControl ctrl = search.ctrl;
    int viaLowerBound = 0;
    int viaUpperBound = -1;
    ExpansionDrill currentDrill = (ExpansionDrill) listElement.door;
    int fromLayer = currentDrill.firstLayer + listElement.sectionNoOfDoor;
    boolean smdAttachedOnComponentSide = false;
    boolean smdAttachedOnSolderSide = false;
    boolean roomRipped;
    if (currentDrill.roomArr[listElement.sectionNoOfDoor] instanceof ObstacleExpansionRoom room) {
      if (!ctrl.ripupAllowed) {
        return;
      }
      Item currentObstacleItem = room.getItem();
      if (!(currentObstacleItem instanceof Via)) {
        return;
      }
      if (!ctrl.netsNotToRip.isEmpty()) {
        for (int i = 0; i < currentObstacleItem.netCount(); i++) {
          if (ctrl.netsNotToRip.contains(currentObstacleItem.getNetNumber(i))) {
            return;
          }
        }
      }
      Padstack currentObstaclePadstack = ((Via) currentObstacleItem).getPadstack();
      if (!ctrl.isViaPadstackAllowed(currentObstaclePadstack)
          || !ctrl.viaRule.containsPadstack(currentObstaclePadstack)
          || currentObstacleItem.clearanceClassIndex() != ctrl.viaClearanceClass) {
        return;
      }
      viaLowerBound = currentObstaclePadstack.fromLayer();
      viaUpperBound = currentObstaclePadstack.toLayer();
      roomRipped = true;
      for (int toLayer = viaLowerBound; toLayer <= viaUpperBound; toLayer++) {
        if (toLayer == fromLayer) {
          continue;
        }
        int currentRoomIndex = toLayer - currentDrill.firstLayer;
        if (currentRoomIndex < 0 || currentRoomIndex >= currentDrill.roomArr.length) {
          continue;
        }
        MazeSearchElement currentDrillLayerInfo =
            currentDrill.getMazeSearchElement(currentRoomIndex);
        if (currentDrillLayerInfo.isOccupied) {
          continue;
        }
        double expansionValue =
            listElement.expansionValue + ctrl.addViaCosts[fromLayer].toLayer[toLayer];
        FloatPoint shapeEntryMiddle =
            listElement.shapeEntry.a.middlePoint(listElement.shapeEntry.b);
        double sortingValue =
            expansionValue + search.destinationDistance.calculate(shapeEntryMiddle, toLayer);
        MazeListElement newElement =
            new MazeListElement(
                currentDrill,
                currentRoomIndex,
                currentDrill,
                listElement.sectionNoOfDoor,
                expansionValue,
                sortingValue,
                currentDrill.roomArr[currentRoomIndex],
                listElement.shapeEntry,
                true,
                MazeSearchElement.Adjustment.NONE,
                false);
        if (search.mazeExpansionList.add(newElement)) {
          search.viaExpansionSuccesses++;
        }
      }
      return;
    }

    int[] netNumbers = new int[] {ctrl.netNumber};
    search.viaExpansionAttempts++;
    int[] bestSurcharge = ensureBestLayerSurcharge(ctrl.layerCount);
    java.util.Arrays.fill(bestSurcharge, Integer.MAX_VALUE);

    for (AutorouteControl.ViaMask mask : ctrl.viaInfos) {
      if (!ctrl.isViaMaskEnabled(mask)) {
        continue;
      }
      if (mask.fromLayer != currentDrill.firstLayer || mask.toLayer != currentDrill.lastLayer) {
        continue;
      }
      if (fromLayer < mask.fromLayer || fromLayer > mask.toLayer) {
        continue;
      }
      if (mask.fromLayer < ctrl.viaLowerBound || mask.toLayer > ctrl.viaUpperBound) {
        continue;
      }

      ViaInfo viaInfo = ctrl.viaRule.getVia(mask.viaRuleIndex);
      Padstack viaPadstack = viaInfo.getPadstack();
      if (!app.freerouting.rules.HoleSpacing.clear(
          search.autorouteEngine.board,
          viaPadstack,
          currentDrill.location,
          null,
          null,
          ctrl.stackedMicroviasAllowed,
          netNumbers)) {
        continue;
      }
      if (!ctrl.viaHoleAllowed(
          search.autorouteEngine.board, viaInfo, currentDrill.location, netNumbers)) {
        continue;
      }

      boolean smdAttachedOnTop = false;
      boolean smdAttachedOnBottom = false;
      boolean allLayersDrillable = true;
      for (int layer = mask.fromLayer; layer <= mask.toLayer; layer++) {
        TileShape currentRoomShape =
            currentDrill.roomArr[layer - currentDrill.firstLayer].getShape();
        ForcedPadRouter.CheckDrillResult drillResult =
            checkLayerForViaMask(
                currentDrill, viaInfo, viaPadstack, layer, currentRoomShape, netNumbers);
        if (drillResult == ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE) {
          allLayersDrillable = false;
          break;
        }
        if (drillResult == ForcedPadRouter.CheckDrillResult.DRILLABLE_WITH_ATTACH_SMD) {
          if (layer == 0) {
            smdAttachedOnTop = true;
          } else if (layer == ctrl.layerCount - 1) {
            smdAttachedOnBottom = true;
          }
        }
      }
      if (!allLayersDrillable) {
        continue;
      }
      boolean smdAttachConflict =
          (mask.fromLayer == 0 && smdAttachedOnTop)
              || (mask.toLayer == ctrl.layerCount - 1 && smdAttachedOnBottom);
      if (smdAttachConflict && !ctrl.viaAttachAllowed(viaInfo)) {
        continue;
      }

      for (int toLayer = mask.fromLayer; toLayer <= mask.toLayer; toLayer++) {
        if (toLayer == fromLayer) {
          continue;
        }
        int surcharge = ctrl.maskSurcharge(mask, fromLayer, toLayer);
        if (surcharge < bestSurcharge[toLayer]) {
          bestSurcharge[toLayer] = surcharge;
        }
      }
    }

    FloatPoint shapeEntryMiddle = listElement.shapeEntry.a.middlePoint(listElement.shapeEntry.b);
    for (int toLayer = currentDrill.firstLayer; toLayer <= currentDrill.lastLayer; toLayer++) {
      if (toLayer == fromLayer || bestSurcharge[toLayer] == Integer.MAX_VALUE) {
        continue;
      }
      if (!ctrl.layerActive[toLayer]
          && (ctrl.activeNetPlaneLayers == null || !ctrl.activeNetPlaneLayers[toLayer])) {
        continue;
      }
      int currentRoomIndex = toLayer - currentDrill.firstLayer;
      MazeSearchElement currentDrillLayerInfo = currentDrill.getMazeSearchElement(currentRoomIndex);
      if (currentDrillLayerInfo.isOccupied) {
        continue;
      }
      double expansionValue = listElement.expansionValue + bestSurcharge[toLayer];
      double sortingValue =
          expansionValue + search.destinationDistance.calculate(shapeEntryMiddle, toLayer);
      MazeListElement newElement =
          new MazeListElement(
              currentDrill,
              currentRoomIndex,
              currentDrill,
              listElement.sectionNoOfDoor,
              expansionValue,
              sortingValue,
              currentDrill.roomArr[currentRoomIndex],
              listElement.shapeEntry,
              false,
              MazeSearchElement.Adjustment.NONE,
              false);
      if (search.mazeExpansionList.add(newElement)) {
        search.viaExpansionSuccesses++;
      }
    }
  }

  private int[] bestLayerSurchargeCache;

  private int[] ensureBestLayerSurcharge(int layerCount) {
    if (bestLayerSurchargeCache == null || bestLayerSurchargeCache.length < layerCount) {
      bestLayerSurchargeCache = new int[layerCount];
    }
    return bestLayerSurchargeCache;
  }

  private ForcedPadRouter.CheckDrillResult checkLayerForViaMask(
      ExpansionDrill drill,
      ViaInfo viaInfo,
      Padstack viaPadstack,
      int layer,
      TileShape roomShape,
      int[] netNumbers) {
    AutorouteControl ctrl = search.ctrl;
    ConvexShape viaShape = viaPadstack.getShape(layer);
    double viaRadius = viaShape == null ? 0 : 0.5 * viaShape.maxWidth();
    double requiredRadius = Math.max(viaRadius, ctrl.traceHalfWidth[layer]);
    return ForcedViaInserter.checkLayer(
        requiredRadius,
        viaInfo.getClearanceClassIndex(),
        ctrl.viaAttachAllowed(viaInfo),
        roomShape,
        drill.location,
        layer,
        netNumbers,
        ctrl.maxShoveTraceRecursionDepth,
        0,
        search.autorouteEngine.board,
        ctrl.traceHalfWidth[layer],
        ctrl.traceClearanceClassIndex,
        viaShape instanceof Circle);
  }
}
