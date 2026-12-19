package app.freerouting.board.actions;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.ShapeEntrySide;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Limits;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.Simplex;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.rules.ViaInfo;

/** Class with static functions for checking and inserting forced vias. */
public final class ForcedViaInserter {

  private ForcedViaInserter() {}

  /**
   * Checks, if a Via is possible at the input layer after evtl. shoving aside obstacle traces.
   * roomShape is used for calculating the fromSide.
   */
  public static ForcedPadRouter.CheckDrillResult checkLayer(
      double viaRadius,
      int clearanceClassIndex,
      boolean attachSmdAllowed,
      TileShape roomShape,
      Point location,
      int layer,
      int[] netNumbers,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board,
      int traceHalfWidth,
      int traceClearanceClass) {
    return checkLayer(
        viaRadius,
        clearanceClassIndex,
        attachSmdAllowed,
        roomShape,
        location,
        layer,
        netNumbers,
        maxRecursionDepth,
        maxViaRecursionDepth,
        board,
        traceHalfWidth,
        traceClearanceClass,
        false);
  }

  /**
   * Checks, if a Via is possible at the input layer after evtl. shoving aside obstacle traces.
   * roomShape is used for calculating the fromSide. With {@code circularCopper}, a round via is
   * checked as the circle the insertion checks.
   */
  public static ForcedPadRouter.CheckDrillResult checkLayer(
      double viaRadius,
      int clearanceClassIndex,
      boolean attachSmdAllowed,
      TileShape roomShape,
      Point location,
      int layer,
      int[] netNumbers,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board,
      int traceHalfWidth,
      int traceClearanceClass,
      boolean circularCopper) {
    if (viaRadius <= 0) {
      return ForcedPadRouter.CheckDrillResult.DRILLABLE;
    }
    if (!(location instanceof IntPoint)) {
      return ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE;
    }
    IntPoint intLocation = (IntPoint) location;
    ConvexShape viaShape = new Circle(intLocation, (int) Math.ceil(viaRadius));

    double checkRadius =
        viaRadius
            + 0.5 * board.clearanceValue(clearanceClassIndex, clearanceClassIndex, layer)
            + board.getMinTraceHalfWidth();

    TileShape tileShape;
    boolean is90Degree;
    if (board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
      tileShape = viaShape.boundingBox();
      is90Degree = true;
    } else {
      tileShape = viaShape.boundingOctagon();
      is90Degree = false;
    }

    tileShape = compensatePadShape(tileShape, clearanceClassIndex, layer, board);
    ShapeEntrySide fromSide =
        calculateFromSide(
            location.toFloat(), tileShape, roomShape.toSimplex(), checkRadius, is90Degree);
    if (fromSide == null) {
      return ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE;
    }

    ForcedPadRouter forcedPadRouter = new ForcedPadRouter(board);
    ForcedPadRouter.CheckDrillResult viaResult =
        forcedPadRouter.checkForcedPad(
            tileShape,
            fromSide,
            layer,
            netNumbers,
            clearanceClassIndex,
            attachSmdAllowed,
            null,
            maxRecursionDepth,
            maxViaRecursionDepth,
            false,
            null,
            false,
            circularCopper ? viaShape : null);
    if (viaResult == ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE) {
      return viaResult;
    }

    if (traceHalfWidth <= 0) {
      return viaResult;
    }

    Circle startTraceCircle = new Circle(intLocation, traceHalfWidth);
    TileShape startTraceShape;
    if (board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
      startTraceShape = startTraceCircle.boundingBox();
    } else {
      startTraceShape = startTraceCircle.boundingOctagon();
    }

    startTraceShape = compensatePadShape(startTraceShape, traceClearanceClass, layer, board);
    ForcedPadRouter.CheckDrillResult traceResult =
        forcedPadRouter.checkForcedPad(
            startTraceShape,
            fromSide,
            layer,
            netNumbers,
            traceClearanceClass,
            true,
            null,
            maxRecursionDepth,
            maxViaRecursionDepth,
            false,
            null,
            false,
            startTraceCircle);
    if (traceResult == ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE) {
      return traceResult;
    }
    if (viaResult == ForcedPadRouter.CheckDrillResult.DRILLABLE_WITH_ATTACH_SMD
        || traceResult == ForcedPadRouter.CheckDrillResult.DRILLABLE_WITH_ATTACH_SMD) {
      return ForcedPadRouter.CheckDrillResult.DRILLABLE_WITH_ATTACH_SMD;
    }
    return ForcedPadRouter.CheckDrillResult.DRILLABLE;
  }

  /**
   * Checks, if a Via is possible with the input parameter after evtl. shoving aside obstacle
   * traces.
   */
  public static boolean check(
      ViaInfo viaInfo,
      Point location,
      int[] netNumbers,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board,
      int[] tracePenHalfwidthArr,
      int traceClearanceClassIndex) {
    return check(
        viaInfo,
        location,
        netNumbers,
        maxRecursionDepth,
        maxViaRecursionDepth,
        board,
        tracePenHalfwidthArr,
        traceClearanceClassIndex,
        null);
  }

  /**
   * Checks, if a Via is possible with the input parameter after evtl. shoving aside obstacle
   * traces. {@code attachSmdAllowed} overrides the via rule's flag when non-null.
   */
  public static boolean check(
      ViaInfo viaInfo,
      Point location,
      int[] netNumbers,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board,
      int[] tracePenHalfwidthArr,
      int traceClearanceClassIndex,
      Boolean attachSmdAllowed) {
    return check(
        viaInfo,
        location,
        netNumbers,
        maxRecursionDepth,
        maxViaRecursionDepth,
        board,
        tracePenHalfwidthArr,
        traceClearanceClassIndex,
        attachSmdAllowed,
        false);
  }

  /**
   * Checks, if a Via is possible with the input parameter after evtl. shoving aside obstacle
   * traces. {@code attachSmdAllowed} overrides the via rule's flag when non-null.
   */
  public static boolean check(
      ViaInfo viaInfo,
      Point location,
      int[] netNumbers,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board,
      int[] tracePenHalfwidthArr,
      int traceClearanceClassIndex,
      Boolean attachSmdAllowed,
      boolean stackedMicroviasAllowed) {
    boolean attach = attachSmdAllowed != null ? attachSmdAllowed : viaInfo.attachSmdAllowed();
    Vector translateVector = location.differenceBy(Point.ZERO);
    int calcFromSideOffset = board.getMinTraceHalfWidth();
    ForcedPadRouter forcedPadRouter = new ForcedPadRouter(board);
    Padstack viaPadstack = viaInfo.getPadstack();
    if (!app.freerouting.rules.HoleSpacing.clear(
        board, viaPadstack, location, null, null, stackedMicroviasAllowed, netNumbers)) {
      return false;
    }
    Shape holeShape = holeCheckShape(viaPadstack, location, board);
    for (int i = viaPadstack.fromLayer(); i <= viaPadstack.toLayer(); i++) {
      Shape currentPadShape = viaPadstack.getShape(i);
      int currentClearanceClassIndex = viaInfo.getClearanceClassIndex();
      boolean holeLayer = false;
      if (currentPadShape == null) {
        if (holeShape == null) {
          continue;
        }
        // The drill hole itself must keep hole clearance from copper on this layer.
        currentPadShape = holeShape;
        currentClearanceClassIndex = 0;
        holeLayer = true;
      } else {
        currentPadShape = (Shape) currentPadShape.translateBy(translateVector);
      }
      TileShape tileShape;
      if (board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
        tileShape = currentPadShape.boundingBox();
      } else {
        tileShape = currentPadShape.boundingOctagon();
      }
      tileShape = compensatePadShape(tileShape, currentClearanceClassIndex, i, board);
      ShapeEntrySide fromSide =
          forcedPadRouter.calcFromSide(
              tileShape, location, i, calcFromSideOffset, currentClearanceClassIndex);
      if (forcedPadRouter.checkForcedPad(
              tileShape,
              fromSide,
              i,
              netNumbers,
              currentClearanceClassIndex,
              attach,
              null,
              maxRecursionDepth,
              maxViaRecursionDepth,
              false,
              null,
              holeLayer,
              currentPadShape)
          == ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE) {
        board.setShoveFailingLayer(i);
        return false;
      }
      if (currentClearanceClassIndex != 0 && holeShape != null) {
        // The drill hole must ALSO keep hole clearance from other-net copper on layers where
        // the pad exists — the pad check above only enforces the (smaller) copper clearance.
        TileShape holeTile;
        if (board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
          holeTile = holeShape.boundingBox();
        } else {
          holeTile = holeShape.boundingOctagon();
        }
        if (forcedPadRouter.checkForcedPad(
                holeTile,
                fromSide,
                i,
                netNumbers,
                0,
                attach,
                null,
                maxRecursionDepth,
                maxViaRecursionDepth,
                false,
                null,
                true,
                holeShape)
            == ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE) {
          board.setShoveFailingLayer(i);
          return false;
        }
      }

      if (tracePenHalfwidthArr != null
          && i < tracePenHalfwidthArr.length
          && tracePenHalfwidthArr[i] > 0
          && location instanceof IntPoint tracePoint) {
        Circle startTraceCircle = new Circle(tracePoint, tracePenHalfwidthArr[i]);
        TileShape startTraceShape;
        if (board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
          startTraceShape = startTraceCircle.boundingBox();
        } else {
          startTraceShape = startTraceCircle.boundingOctagon();
        }
        startTraceShape = compensatePadShape(startTraceShape, traceClearanceClassIndex, i, board);
        if (forcedPadRouter.checkForcedPad(
                startTraceShape,
                fromSide,
                i,
                netNumbers,
                traceClearanceClassIndex,
                true,
                null,
                maxRecursionDepth,
                maxViaRecursionDepth,
                false,
                null,
                false,
                startTraceCircle)
            == ForcedPadRouter.CheckDrillResult.NOT_DRILLABLE) {
          board.setShoveFailingLayer(i);
          return false;
        }
      }
    }
    return true;
  }

  /**
   * Shoves aside traces, so that a via with the input parameters can be inserted without clearance
   * violations. If the shove failed, the database may be damaged, so that an undo becomes
   * necessary. traceClearanceClassIndex and tracePenHalfwidthArr is provided to make space for
   * starting a trace in case the trace width is bigger than the via shape. Returns false, if the
   * forced via failed.
   */
  public static boolean insert(
      ViaInfo viaInfo,
      Point location,
      int[] netNumbers,
      int traceClearanceClassIndex,
      int[] tracePenHalfwidthArr,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board) {
    return insert(
        viaInfo,
        location,
        netNumbers,
        traceClearanceClassIndex,
        tracePenHalfwidthArr,
        maxRecursionDepth,
        maxViaRecursionDepth,
        board,
        null);
  }

  /**
   * Shoves aside traces, so that a via with the input parameters can be inserted without clearance
   * violations. {@code attachSmdAllowed} overrides the via rule's flag when non-null.
   */
  public static boolean insert(
      ViaInfo viaInfo,
      Point location,
      int[] netNumbers,
      int traceClearanceClassIndex,
      int[] tracePenHalfwidthArr,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board,
      Boolean attachSmdAllowed) {
    return insert(
        viaInfo,
        location,
        netNumbers,
        traceClearanceClassIndex,
        tracePenHalfwidthArr,
        maxRecursionDepth,
        maxViaRecursionDepth,
        board,
        attachSmdAllowed,
        false);
  }

  /**
   * Shoves aside traces, so that a via with the input parameters can be inserted without clearance
   * violations. {@code attachSmdAllowed} overrides the via rule's flag when non-null.
   */
  public static boolean insert(
      ViaInfo viaInfo,
      Point location,
      int[] netNumbers,
      int traceClearanceClassIndex,
      int[] tracePenHalfwidthArr,
      int maxRecursionDepth,
      int maxViaRecursionDepth,
      RoutingBoard board,
      Boolean attachSmdAllowed,
      boolean stackedMicroviasAllowed) {
    boolean attach = attachSmdAllowed != null ? attachSmdAllowed : viaInfo.attachSmdAllowed();
    Vector translateVector = location.differenceBy(Point.ZERO);
    int calcFromSideOffset = board.getMinTraceHalfWidth();
    ForcedPadRouter forcedPadRouter = new ForcedPadRouter(board);
    Padstack viaPadstack = viaInfo.getPadstack();
    if (!app.freerouting.rules.HoleSpacing.clear(
        board, viaPadstack, location, null, null, stackedMicroviasAllowed, netNumbers)) {
      return false;
    }
    Shape holeShape = holeCheckShape(viaPadstack, location, board);
    for (int i = viaPadstack.fromLayer(); i <= viaPadstack.toLayer(); i++) {
      Shape currentPadShape = viaPadstack.getShape(i);
      int currentClearanceClassIndex = viaInfo.getClearanceClassIndex();
      boolean holeLayer = false;
      if (currentPadShape == null) {
        if (holeShape == null) {
          continue;
        }
        currentPadShape = holeShape;
        currentClearanceClassIndex = 0;
        holeLayer = true;
      } else {
        currentPadShape = (Shape) currentPadShape.translateBy(translateVector);
      }
      TileShape tileShape;
      Circle startTraceCircle;
      if (tracePenHalfwidthArr[i] > 0 && location instanceof IntPoint point) {
        startTraceCircle = new Circle(point, tracePenHalfwidthArr[i]);
      } else {
        startTraceCircle = null;
      }
      TileShape startTraceShape = null;
      if (board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
        tileShape = currentPadShape.boundingBox();
        if (startTraceCircle != null) {
          startTraceShape = startTraceCircle.boundingBox();
        }
      } else {
        tileShape = currentPadShape.boundingOctagon();
        if (startTraceCircle != null) {
          startTraceShape = startTraceCircle.boundingOctagon();
        }
      }
      tileShape = compensatePadShape(tileShape, currentClearanceClassIndex, i, board);
      ShapeEntrySide fromSide =
          forcedPadRouter.calcFromSide(
              tileShape, location, i, calcFromSideOffset, currentClearanceClassIndex);
      if (!forcedPadRouter.forcedPad(
          tileShape,
          fromSide,
          i,
          netNumbers,
          currentClearanceClassIndex,
          attach,
          null,
          maxRecursionDepth,
          maxViaRecursionDepth,
          holeLayer,
          currentPadShape)) {
        board.setShoveFailingLayer(i);
        return false;
      }
      if (currentClearanceClassIndex != 0 && holeShape != null) {
        TileShape holeTile;
        if (board.rules.getTraceAngleRestriction() == AngleRestriction.NINETY_DEGREE) {
          holeTile = holeShape.boundingBox();
        } else {
          holeTile = holeShape.boundingOctagon();
        }
        if (!forcedPadRouter.forcedPad(
            holeTile,
            fromSide,
            i,
            netNumbers,
            0,
            attach,
            null,
            maxRecursionDepth,
            maxViaRecursionDepth,
            true,
            holeShape)) {
          board.setShoveFailingLayer(i);
          return false;
        }
      }
      if (startTraceShape != null) {
        startTraceShape = compensatePadShape(startTraceShape, traceClearanceClassIndex, i, board);
        // necessary in case startTraceShape is bigger than tileShape
        if (!forcedPadRouter.forcedPad(
            startTraceShape,
            fromSide,
            i,
            netNumbers,
            traceClearanceClassIndex,
            true,
            null,
            maxRecursionDepth,
            maxViaRecursionDepth,
            false,
            startTraceCircle)) {
          board.setShoveFailingLayer(i);
          return false;
        }
      }
    }
    board.insertVia(
        viaPadstack,
        location,
        netNumbers,
        viaInfo.getClearanceClassIndex(),
        FixedState.UNFIXED,
        attach);
    return true;
  }

  /**
   * Whether a via of {@code viaPadstack} at {@code location} has its drill hole overlapping an
   * own-net SMD pad.
   */
  public static boolean holeInSmdPad(
      RoutingBoard board, Padstack viaPadstack, Point location, int[] netNumbers) {
    double drillRadius = viaPadstack.getDrillRadius();
    if (drillRadius <= 0 || !(location instanceof IntPoint center)) {
      return false;
    }
    Circle hole = new Circle(center, (int) Math.ceil(drillRadius));
    for (int layer = viaPadstack.fromLayer(); layer <= viaPadstack.toLayer(); layer++) {
      for (SearchTreeObject found : board.overlappingObjects(hole, layer)) {
        if (found instanceof Pin pin
            && pin.drillAllowed()
            && !pin.viaMayAttach()
            && pin.sharesNetNo(netNumbers)) {
          Shape pad = pin.getShapeOnLayer(layer);
          if (pad != null && pad.intersects(hole)) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /** Prepares new pad geometry for the same tree used by ForcedPadRouter and DrillItemMover. */
  private static TileShape compensatePadShape(
      TileShape shape, int clearanceClassIndex, int layer, RoutingBoard board) {
    int compensation =
        board
            .searchTreeManager
            .getDefaultTree()
            .clearanceCompensationValue(clearanceClassIndex, layer);
    if (compensation == 0) {
      return shape;
    }
    // Preserve four-sided geometry: side indices and orthogonal shoving depend on IntBox.
    return shape instanceof IntBox box
        ? box.offset(compensation)
        : (TileShape) shape.enlarge(compensation);
  }

  /**
   * Hole-clearance substitute shape for a copper-less layer of a via padstack: the drill still
   * passes through, so other copper must stay holeClearance away from it. Returns null when the
   * rule is off or no drill radius is known.
   */
  private static Shape holeCheckShape(Padstack padstack, Point location, RoutingBoard board) {
    int holeClearance = board.rules.getHoleClearance();
    if (holeClearance <= 0 || !(location instanceof IntPoint center)) {
      return null;
    }
    double drillRadius = padstack.getDrillRadius();
    if (drillRadius <= 0) {
      return null;
    }
    // Inflate by the hole clearance itself and check with the null clearance class (0), so
    // the requirement is exact hole-to-copper spacing regardless of the neighbor's class.
    return new Circle(center, (int) Math.ceil(drillRadius + holeClearance + 10));
  }

  private static ShapeEntrySide calculateFromSide(
      FloatPoint viaLocation,
      TileShape viaShape,
      Simplex roomShape,
      double dist,
      boolean is90Degree) {
    IntBox viaBox = viaShape.boundingBox();
    for (int i = 0; i < 4; i++) {
      FloatPoint checkPoint;
      double borderX;
      double borderY;
      switch (i) {
        case 0 -> {
          checkPoint = new FloatPoint(viaLocation.x, viaLocation.y - dist);
          borderX = viaLocation.x;
          borderY = viaBox.ll.y;
        }
        case 1 -> {
          checkPoint = new FloatPoint(viaLocation.x + dist, viaLocation.y);
          borderX = viaBox.ur.x;
          borderY = viaLocation.y;
        }
        case 2 -> {
          checkPoint = new FloatPoint(viaLocation.x, viaLocation.y + dist);
          borderX = viaLocation.x;
          borderY = viaBox.ur.y;
        }
        default -> { // i == 3
          checkPoint = new FloatPoint(viaLocation.x - dist, viaLocation.y);
          borderX = viaBox.ll.x;
          borderY = viaLocation.y;
        }
      }
      if (roomShape.contains(checkPoint)) {
        int fromSideIndex;
        if (is90Degree) {
          fromSideIndex = i;
        } else {
          fromSideIndex = 2 * i;
        }
        FloatPoint currentBorderPoint = new FloatPoint(borderX, borderY);
        return new ShapeEntrySide(fromSideIndex, currentBorderPoint);
      }
    }
    if (is90Degree) {
      return null;
    }
    // try the diagonal directions
    dist = dist / Limits.sqrt2;
    double borderDist = viaBox.maxWidth() / (2 * Limits.sqrt2);
    for (int i = 0; i < 4; i++) {
      FloatPoint checkPoint;
      double borderX;
      double borderY;
      switch (i) {
        case 0 -> {
          checkPoint = new FloatPoint(viaLocation.x + dist, viaLocation.y - dist);
          borderX = viaLocation.x + borderDist;
          borderY = viaLocation.y - borderDist;
        }
        case 1 -> {
          checkPoint = new FloatPoint(viaLocation.x + dist, viaLocation.y + dist);
          borderX = viaLocation.x + borderDist;
          borderY = viaLocation.y + borderDist;
        }
        case 2 -> {
          checkPoint = new FloatPoint(viaLocation.x - dist, viaLocation.y + dist);
          borderX = viaLocation.x - borderDist;
          borderY = viaLocation.y + borderDist;
        }
        default -> { // i == 3
          checkPoint = new FloatPoint(viaLocation.x - dist, viaLocation.y - dist);
          borderX = viaLocation.x - borderDist;
          borderY = viaLocation.y - borderDist;
        }
      }
      if (roomShape.contains(checkPoint)) {

        int fromSideIndex = 2 * i + 1;
        FloatPoint currentBorderPoint = new FloatPoint(borderX, borderY);
        return new ShapeEntrySide(fromSideIndex, currentBorderPoint);
      }
    }
    return null;
  }

  /**
   * The fanout's check whether a via of {@code viaPadstack} and class {@code viaClearanceClass} at
   * {@code location} comes inside the clearance (the rule, between the pad's class and {@code
   * viaClearanceClass}) of a pad of net {@code netNumber} on one of its layers. Legal since
   * same-net spacing; the fanout prefers to keep the gap. Exposed pads, where vias may sit ({@link
   * Pin#viaMayAttach()}), do not count.
   */
  public static boolean crowdsOwnPad(
      RoutingBoard board,
      Padstack viaPadstack,
      int viaClearanceClass,
      Point location,
      int netNumber) {
    if (!(location instanceof IntPoint center)) {
      return false;
    }
    for (int layer = viaPadstack.fromLayer(); layer <= viaPadstack.toLayer(); layer++) {
      ConvexShape viaShape = viaPadstack.getShape(layer);
      if (viaShape == null) {
        continue;
      }
      int radius = (int) Math.ceil(0.5 * viaShape.maxWidth());
      int reach = board.rules.clearanceMatrix.maxValue(viaClearanceClass, layer);
      if (reach <= 0) {
        continue;
      }
      for (SearchTreeObject found :
          board.overlappingObjects(new Circle(center, radius + reach), layer)) {
        if (found instanceof Pin pin
            && pin.containsNet(netNumber)
            && !pin.viaMayAttach()
            && pin.getShapeOnLayer(layer) instanceof Shape pad) {
          int clearance =
              board.rules.clearanceMatrix.getValue(
                  pin.clearanceClassIndex(), viaClearanceClass, layer, false);
          if (clearance > 0 && pad.intersects(new Circle(center, radius + clearance))) {
            return true;
          }
        }
      }
    }
    return false;
  }
}
