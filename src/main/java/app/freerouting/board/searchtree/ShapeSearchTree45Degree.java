package app.freerouting.board.searchtree;

import app.freerouting.autoroute.expansion.CompleteFreeSpaceExpansionRoom;
import app.freerouting.autoroute.expansion.IncompleteFreeSpaceExpansionRoom;
import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.datastructures.ArrayStack;
import app.freerouting.geometry.planar.FortyfiveDegreeBoundingDirections;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.Side;
import app.freerouting.geometry.planar.Simplex;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.locks.Lock;

/**
 * A special simple ShapeSearchtree, where the shapes are of class IntOctagon. It is used in the
 * 45-degree autorouter algorithm.
 */
public class ShapeSearchTree45Degree extends ShapeSearchTree {

  /** Reused room-piece lists for completeShape, one pair per thread. */
  private static final ThreadLocal<RoomPieceLists> ROOM_PIECE_LISTS =
      ThreadLocal.withInitial(RoomPieceLists::new);

  /**
   * Two piece lists that completeShape swaps per obstacle instead of allocating a new list. If a
   * thread re-enters completeShape while they are in use, that call gets fresh lists.
   */
  private static final class RoomPieceLists {
    private final ArrayList<IncompleteFreeSpaceExpansionRoom> first = new ArrayList<>();
    private final ArrayList<IncompleteFreeSpaceExpansionRoom> second = new ArrayList<>();
    private final OctagonUnion bounds = new OctagonUnion();
    private boolean inUse;

    static RoomPieceLists acquire() {
      RoomPieceLists lists = ROOM_PIECE_LISTS.get();
      if (lists.inUse) {
        lists = new RoomPieceLists();
      }
      lists.inUse = true;
      return lists;
    }

    void release() {
      first.clear();
      second.clear();
      inUse = false;
    }
  }

  /** Creates a new instance of ShapeSearchTree45Degree. */
  public ShapeSearchTree45Degree(BasicBoard board, int compensatedClearanceClassNo) {
    super(FortyfiveDegreeBoundingDirections.INSTANCE, board, compensatedClearanceClassNo);
  }

  /**
   * The union of several octagons, accumulated in eight ints with the same min/max as {@link
   * IntOctagon#union(IntOctagon)}, starting from {@link IntOctagon#EMPTY}. Only {@link
   * #toOctagon()} allocates.
   */
  static final class OctagonUnion {
    private int leftX;
    private int bottomY;
    private int rightX;
    private int topY;
    private int upperLeftDiagonalX;
    private int lowerRightDiagonalX;
    private int lowerLeftDiagonalX;
    private int upperRightDiagonalX;

    OctagonUnion() {
      reset();
    }

    /** Starts again from the empty octagon. */
    OctagonUnion reset() {
      IntOctagon empty = IntOctagon.EMPTY;
      leftX = empty.leftX;
      bottomY = empty.bottomY;
      rightX = empty.rightX;
      topY = empty.topY;
      upperLeftDiagonalX = empty.upperLeftDiagonalX;
      lowerRightDiagonalX = empty.lowerRightDiagonalX;
      lowerLeftDiagonalX = empty.lowerLeftDiagonalX;
      upperRightDiagonalX = empty.upperRightDiagonalX;
      return this;
    }

    /** Same bounds as {@code union = union.union(other)}. */
    void add(IntOctagon other) {
      leftX = Math.min(leftX, other.leftX);
      bottomY = Math.min(bottomY, other.bottomY);
      rightX = Math.max(rightX, other.rightX);
      topY = Math.max(topY, other.topY);
      upperLeftDiagonalX = Math.min(upperLeftDiagonalX, other.upperLeftDiagonalX);
      lowerRightDiagonalX = Math.max(lowerRightDiagonalX, other.lowerRightDiagonalX);
      lowerLeftDiagonalX = Math.min(lowerLeftDiagonalX, other.lowerLeftDiagonalX);
      upperRightDiagonalX = Math.max(upperRightDiagonalX, other.upperRightDiagonalX);
    }

    IntOctagon toOctagon() {
      return new IntOctagon(
          leftX,
          bottomY,
          rightX,
          topY,
          upperLeftDiagonalX,
          lowerRightDiagonalX,
          lowerLeftDiagonalX,
          upperRightDiagonalX);
    }
  }

  /**
   * Same result as {@code shape.contains(octagon)}. When shape is an IntOctagon, the test runs on
   * the raw bounds instead of allocating corner points and border lines.
   */
  private static boolean containsShape(TileShape shape, IntOctagon octagon) {
    if (shape instanceof IntOctagon shapeOctagon) {
      return shapeOctagon.containsCornersOf(octagon);
    }
    return shape.contains(octagon);
  }

  /**
   * Checks, if the border line segment with index obstacleBorderLineNo intersects with the inside
   * of roomShape.
   */
  private static boolean obstacleSegmentTouchesInside(
      IntOctagon obstacleShape, int obstacleBorderLineNo, IntOctagon roomShape) {
    int currentBorderLineNo = obstacleBorderLineNo;
    int currentObstacleCornerX = obstacleShape.cornerX(obstacleBorderLineNo);
    int currentObstacleCornerY = obstacleShape.cornerY(obstacleBorderLineNo);
    for (int j = 0; j < 5; j++) {

      if (roomShape.sideOfBorderLine(
              currentObstacleCornerX, currentObstacleCornerY, currentBorderLineNo)
          != Side.ON_THE_LEFT) {
        return false;
      }
      currentBorderLineNo = (currentBorderLineNo + 1) % 8;
    }

    int nextObstacleBorderLineNo = (obstacleBorderLineNo + 1) % 8;
    int nextObstacleCornerX = obstacleShape.cornerX(nextObstacleBorderLineNo);
    int nextObstacleCornerY = obstacleShape.cornerY(nextObstacleBorderLineNo);
    currentBorderLineNo = (obstacleBorderLineNo + 5) % 8;
    for (int j = 0; j < 3; j++) {
      if (roomShape.sideOfBorderLine(nextObstacleCornerX, nextObstacleCornerY, currentBorderLineNo)
          != Side.ON_THE_LEFT) {
        return false;
      }
      currentBorderLineNo = (currentBorderLineNo + 1) % 8;
    }
    return true;
  }

  private static double signedLineDistance(
      IntOctagon obstacleShape, int obstacleLineNo, IntOctagon containedShape) {
    return switch (obstacleLineNo) {
      case 0 -> obstacleShape.bottomY - containedShape.topY;
      case 2 -> containedShape.leftX - obstacleShape.rightX;
      case 4 -> containedShape.bottomY - obstacleShape.topY;
      case 6 -> obstacleShape.leftX - containedShape.rightX;

      // factor 0.5 used instead to 1 / sqrt(2) to prefer orthogonal lines slightly to diagonal
      // restraining lines.
      case 1 -> 0.5 * (containedShape.upperLeftDiagonalX - obstacleShape.lowerRightDiagonalX);
      case 3 -> 0.5 * (containedShape.lowerLeftDiagonalX - obstacleShape.upperRightDiagonalX);
      case 5 -> 0.5 * (obstacleShape.upperLeftDiagonalX - containedShape.lowerRightDiagonalX);
      case 7 -> 0.5 * (obstacleShape.lowerLeftDiagonalX - containedShape.upperRightDiagonalX);
      default -> {
        FRLogger.warn("ShapeSearchTree45Degree.signed_line_distance: obstacleLineNo out of range");
        yield 0;
      }
    };
  }

  /**
   * Calculates a new incomplete room with a maximal TileShape contained in the shape of room, which
   * may overlap only with items of the input net on the input layer. room.getContainedShape() will
   * be contained in the shape of the result room. If that is not possible, several rooms are
   * returned with shapes, which intersect with room.getContainedShape(). The result room is not yet
   * complete, because its doors are not yet calculated.
   */
  @Override
  public Collection<IncompleteFreeSpaceExpansionRoom> completeShape(
      IncompleteFreeSpaceExpansionRoom room,
      int netNumber,
      SearchTreeObject ignoreObject,
      TileShape ignoreShape) {
    Lock lock = readLock();
    lock.lock();
    try {
      return completeShapeUnlocked(room, netNumber, ignoreObject, ignoreShape);
    } finally {
      lock.unlock();
    }
  }

  private Collection<IncompleteFreeSpaceExpansionRoom> completeShapeUnlocked(
      IncompleteFreeSpaceExpansionRoom room,
      int netNumber,
      SearchTreeObject ignoreObject,
      TileShape ignoreShape) {
    TileShape containedRaw = room.getContainedShape();
    if (containedRaw == null) {
      FRLogger.warn(
          "ShapeSearchTree45Degree.completeShape: contained shape is null,"
              + " skipping expansion room");
      return new LinkedList<>();
    }
    if (!containedRaw.isIntOctagon()) {
      // The contained shape is not an IntOctagon (e.g. a Simplex from a non-45° trace segment).
      // Use the bounding octagon as a safe conservative approximation so the expansion room is
      // not silently discarded, which was previously causing incomplete routing connections.
      FRLogger.debug(
          "ShapeSearchTree45Degree.completeShape: non-IntOctagon contained shape,"
              + " using bounding octagon approximation");
    }
    IntOctagon shapeToBeContained = containedRaw.boundingOctagon();
    if (shapeToBeContained == null) {
      // boundingOctagon() returned null — this can happen for empty/degenerate shapes (e.g. a
      // zero-length trace segment). Discard the expansion room gracefully rather than throw NPE.
      FRLogger.debug(
          "ShapeSearchTree45Degree.completeShape: boundingOctagon() returned null"
              + " for contained shape of type "
              + containedRaw.getClass().getSimpleName()
              + ", skipping expansion room");
      return new LinkedList<>();
    }

    if (this.root == null) {
      return new LinkedList<>();
    }

    IntOctagon startShape = board.getBoundingBox().boundingOctagon();
    if (room.getShape() != null) {
      if (!(room.getShape() instanceof IntOctagon)) {
        FRLogger.warn(
            "ShapeSearchTree45Degree.complete_shape: startShape of type IntOctagon expected");
        return new LinkedList<>();
      }
      startShape = room.getShape().boundingOctagon().intersection(startShape);
    }

    IntOctagon boundingShape = startShape;
    int roomLayer = room.getLayer();
    var roomLayers = layerBit(roomLayer);
    boolean debugAnchor = isCompleteShapeDebugAnchor(netNumber, roomLayer, startShape);
    int debugStep = 0;
    RoomPieceLists pieceLists = RoomPieceLists.acquire();
    ArrayList<IncompleteFreeSpaceExpansionRoom> result = pieceLists.first;
    ArrayList<IncompleteFreeSpaceExpansionRoom> newResult = pieceLists.second;
    result.add(new IncompleteFreeSpaceExpansionRoom(startShape, roomLayer, shapeToBeContained));
    Collection<IncompleteFreeSpaceExpansionRoom> completed;
    ArrayStack<TreeNode> stack = acquireScratchStack();
    try {
      stack.push(this.root);
      TreeNode currentNode;

      for (; ; ) {
        currentNode = stack.pop();
        if (currentNode == null) {
          break;
        }
        if (currentNode.hasShapesOn(roomLayers)
            && currentNode.getBoundingShape().intersects(boundingShape)) {
          if (currentNode instanceof Leaf currentLeaf) {
            SearchTreeObject currentObject = (SearchTreeObject) currentLeaf.object;
            int shapeIndex = currentLeaf.shapeIndexInObject;
            boolean isObstacle = currentObject.isTraceObstacle(netNumber, shapeIndex);
            int objectLayer = currentObject.shapeLayer(shapeIndex);
            boolean sameLayer = objectLayer == roomLayer;
            boolean ignoredObject = currentObject == ignoreObject;
            if (debugAnchor) {
              traceCompleteShapeFilter(
                  debugStep,
                  netNumber,
                  roomLayer,
                  shapeIndex,
                  objectLayer,
                  isObstacle,
                  sameLayer,
                  ignoredObject,
                  currentObject);
            }
            if (isObstacle && sameLayer && !ignoredObject) {

              IntOctagon currentObjectShape =
                  currentObject.getTreeShape(this, shapeIndex).boundingOctagon();
              if (debugAnchor) {
                traceCompleteShapeCandidate(
                    debugStep, netNumber, roomLayer, currentObject, currentObjectShape);
              }
              if (!debugAnchor) {
                boolean overlapsAny = false;
                for (IncompleteFreeSpaceExpansionRoom roomPiece : result) {
                  if (((IntOctagon) roomPiece.getShape()).overlaps(currentObjectShape)) {
                    overlapsAny = true;
                    break;
                  }
                }
                if (!overlapsAny) {
                  continue;
                }
              }
              newResult.clear();
              // The union of the surviving pieces, kept as eight ints.
              OctagonUnion newBounds = pieceLists.bounds.reset();
              boolean hadRoomsBeforeObstacle = !result.isEmpty();
              for (IncompleteFreeSpaceExpansionRoom currentRoom : result) {
                IntOctagon currentShape = (IntOctagon) currentRoom.getShape();
                boolean overlaps = currentShape.overlaps(currentObjectShape);
                if (overlaps) {
                  if (currentObject instanceof CompleteFreeSpaceExpansionRoom
                      && ignoreShape != null) {
                    IntOctagon intersection = currentShape.intersection(currentObjectShape);
                    if (containsShape(ignoreShape, intersection)) {
                      if (debugAnchor) {
                        traceCompleteShapeDecision(
                            debugStep,
                            netNumber,
                            roomLayer,
                            "SKIP_BY_IGNORE_SHAPE",
                            overlaps,
                            currentShape,
                            currentObjectShape);
                      }
                      // ignore also all objects, whose intersection is contained in the
                      // 2-dim overlap-door with the fromRoom.
                      if (!containsShape(ignoreShape, currentShape)) {
                        newResult.add(currentRoom);
                        newBounds.add(currentShape);
                      }
                      continue;
                    }
                  }
                  if (debugAnchor) {
                    traceCompleteShapeDecision(
                        debugStep,
                        netNumber,
                        roomLayer,
                        "RESTRAIN",
                        overlaps,
                        currentShape,
                        currentObjectShape);
                  }
                  int firstRestrained = newResult.size();
                  restrainShape(currentRoom, currentObjectShape, newResult);
                  for (int i = firstRestrained; i < newResult.size(); i++) {
                    newBounds.add((IntOctagon) newResult.get(i).getShape());
                  }
                } else {
                  if (debugAnchor) {
                    traceCompleteShapeDecision(
                        debugStep,
                        netNumber,
                        roomLayer,
                        "KEEP_NON_OVERLAP",
                        overlaps,
                        currentShape,
                        currentObjectShape);
                  }
                  newResult.add(currentRoom);
                  newBounds.add(currentShape);
                }
              }
              if (hadRoomsBeforeObstacle && newResult.isEmpty()) {
                if (FRLogger.isTraceEnabled()) {
                  FRLogger.trace(
                      "COMPLETE_SHAPE_BLOCKED net="
                          + netNumber
                          + ", layer="
                          + roomLayer
                          + ", contained="
                          + describeBounds(shapeToBeContained.boundingBox())
                          + ", obstacle_type="
                          + currentObject.getClass().getSimpleName()
                          + ", obstacle_id="
                          + obstacleId(currentObject)
                          + ", obstacle_bounds="
                          + describeBounds(currentObjectShape.boundingBox()));
                }
              }
              ArrayList<IncompleteFreeSpaceExpansionRoom> previousResult = result;
              result = newResult;
              newResult = previousResult;
              if (result.isEmpty()) {
                // Erik Gavriluk (freerouting.net): with no piece left, the empty union reaches no
                // node.
                // Stop the walk early rather than continuing to pop and reject remaining nodes.
                break;
              }
              boundingShape = newBounds.toOctagon();
            }
            if (debugAnchor) {
              debugStep++;
            }
          } else {
            TreeNode first = ((InnerNode) currentNode).firstChild;
            TreeNode second = ((InnerNode) currentNode).secondChild;
            if (first != null
                && first.hasShapesOn(roomLayers)
                && first.getBoundingShape().intersects(boundingShape)) {
              stack.push(first);
            }
            if (second != null
                && second.hasShapesOn(roomLayers)
                && second.getBoundingShape().intersects(boundingShape)) {
              stack.push(second);
            }
          }
        }
      }
      // A fresh list for the caller: the piece lists are reused by the next call.
      completed = new ArrayList<>(result);
    } finally {
      releaseScratchStack(stack);
      pieceLists.release();
    }

    completed = divideLargeRoom(completed, board.getBoundingBox());
    // remove rooms with shapes equal to the contained shape to prevent endless loop.
    completed.removeIf(
        expansionRoom -> expansionRoom.getContainedShape().contains(expansionRoom.getShape()));
    return completed;
  }

  /**
   * Makes sure that on each layer there will be more than 1 IncompleteFreeSpaceExpansionRoom, even
   * if there are no objects on the layer. Otherwise, the maze search algorithm gets problems with
   * vias.
   */
  @Override
  protected Collection<IncompleteFreeSpaceExpansionRoom> divideLargeRoom(
      Collection<IncompleteFreeSpaceExpansionRoom> roomList, IntBox boardBoundingBox) {
    Collection<IncompleteFreeSpaceExpansionRoom> result =
        super.divideLargeRoom(roomList, boardBoundingBox);
    for (IncompleteFreeSpaceExpansionRoom currentRoom : result) {
      currentRoom.setShape(currentRoom.getShape().boundingOctagon());
      currentRoom.setContainedShape(currentRoom.getContainedShape().boundingOctagon());
    }
    return result;
  }

  /**
   * Restrains the shape of incompleteRoom to an octagon shape, which does not intersect with the
   * interior of obstacleShape. incompleteRoom.getContainedShape() must be contained in the shape of
   * the result room. The resulting rooms are appended to result, in order.
   */
  static void restrainShape(
      IncompleteFreeSpaceExpansionRoom incompleteRoom,
      IntOctagon obstacleShape,
      List<IncompleteFreeSpaceExpansionRoom> result) {
    // Search the edge line of obstacleShape, so that shapeToBeContained
    // are on the right side of this line, and that the line segment
    // intersects with the interior of shape.
    // If there are more than 1 such lines take the line which is
    // furthest away from the shapeToBeContained
    // Then intersect shape with the halfplane defined by the
    // opposite of this line.

    TileShape containedShape = incompleteRoom.getContainedShape();
    if (containedShape == null || containedShape.isEmpty()) {
      FRLogger.debug("ShapeSearchTree45Degree.restrain_shape: shapeToBeContained is empty");
      return;
    }
    IntOctagon shapeToBeContained;
    if (containedShape.isIntOctagon()) {
      shapeToBeContained = containedShape.boundingOctagon();
    } else if (containedShape instanceof Simplex) {
      shapeToBeContained = containedShape.boundingOctagon();
      if (shapeToBeContained == null) {
        FRLogger.warn("restrain_shape: cannot convert Simplex to IntOctagon");
        return;
      }
    } else {
      FRLogger.warn("restrain_shape: incompatible shape type");
      return;
    }

    IntOctagon roomShape;
    if (incompleteRoom.getShape() instanceof IntOctagon) {
      roomShape = incompleteRoom.getShape().boundingOctagon();
    } else if (incompleteRoom.getShape() instanceof Simplex) {
      roomShape = incompleteRoom.getShape().boundingOctagon();
      if (roomShape == null) {
        FRLogger.warn("restrain_shape: cannot convert room shape Simplex to IntOctagon");
        return;
      }
    } else {
      FRLogger.warn("restrain_shape: unsupported room shape type");
      return;
    }

    double cutLineDistance = -1;
    int restrainingLineNo = -1;

    for (int obstacleLineNo = 0; obstacleLineNo < 8; obstacleLineNo++) {
      double currentDistance =
          signedLineDistance(obstacleShape, obstacleLineNo, shapeToBeContained);
      if (currentDistance > cutLineDistance) {
        if (obstacleSegmentTouchesInside(obstacleShape, obstacleLineNo, roomShape)) {
          cutLineDistance = currentDistance;
          restrainingLineNo = obstacleLineNo;
        }
      }
    }
    if (cutLineDistance >= 0) {
      IntOctagon restrainedShape =
          calcOutsideRestrainedShape(obstacleShape, restrainingLineNo, roomShape);
      result.add(
          new IncompleteFreeSpaceExpansionRoom(
              restrainedShape, incompleteRoom.getLayer(), shapeToBeContained));
      return;
    }

    // There is no cut line, so that all shapeToBeContained is
    // completely on the right side of that line. Search a cut line, so that
    // at least part of shapeToBeContained is on the right side.
    if (shapeToBeContained.dimension() < 1) {
      // There is already a completed expansion room around shapeToBeContained.
      return;
    }

    restrainingLineNo = -1;
    for (int obstacleLineNo = 0; obstacleLineNo < 8; obstacleLineNo++) {
      if (obstacleSegmentTouchesInside(obstacleShape, obstacleLineNo, roomShape)) {
        // Same as shapeToBeContained.sideOf(obstacleShape.borderLine(obstacleLineNo))
        // == Side.COLLINEAR, without allocating the line.
        if (obstacleShape.borderLineCrossesInterior(obstacleLineNo, shapeToBeContained)) {
          // the border line intersects with the interior of shapeToBeContained
          restrainingLineNo = obstacleLineNo;
          break;
        }
      }
    }
    if (restrainingLineNo < 0) {
      // cut line not found, parts or the whole of shape may be already
      // occupied from somewhere else.
      return;
    }
    IntOctagon restrainedShape =
        calcOutsideRestrainedShape(obstacleShape, restrainingLineNo, roomShape);
    if (restrainedShape.dimension() == 2) {
      IntOctagon newShapeToBeContained = shapeToBeContained.intersection(restrainedShape);
      if (newShapeToBeContained.dimension() > 0) {
        result.add(
            new IncompleteFreeSpaceExpansionRoom(
                restrainedShape, incompleteRoom.getLayer(), newShapeToBeContained));
      }
    }

    IntOctagon restPiece = calcInsideRestrainedShape(obstacleShape, restrainingLineNo, roomShape);
    if (restPiece.dimension() >= 2) {
      TileShape restShapeToBeContained = shapeToBeContained.intersection(restPiece);
      if (restShapeToBeContained.dimension() >= 0) {
        IncompleteFreeSpaceExpansionRoom restIncompleteRoom =
            new IncompleteFreeSpaceExpansionRoom(
                restPiece, incompleteRoom.getLayer(), restShapeToBeContained);
        restrainShape(restIncompleteRoom, obstacleShape, result);
      }
    }
  }

  /**
   * Intersects roomShape with the half plane defined by the outside of the borderline with index
   * obstacleLineNo of obstacleShape.
   */
  static IntOctagon calcOutsideRestrainedShape(
      IntOctagon obstacleShape, int obstacleLineNo, IntOctagon roomShape) {
    int lx = roomShape.leftX;
    int ly = roomShape.bottomY;
    int rx = roomShape.rightX;
    int uy = roomShape.topY;
    int ulx = roomShape.upperLeftDiagonalX;
    int lrx = roomShape.lowerRightDiagonalX;
    int llx = roomShape.lowerLeftDiagonalX;
    int urx = roomShape.upperRightDiagonalX;

    switch (obstacleLineNo) {
      case 0 -> uy = obstacleShape.bottomY;
      case 2 -> lx = obstacleShape.rightX;
      case 4 -> ly = obstacleShape.topY;
      case 6 -> rx = obstacleShape.leftX;
      case 1 -> ulx = obstacleShape.lowerRightDiagonalX;
      case 3 -> llx = obstacleShape.upperRightDiagonalX;
      case 5 -> lrx = obstacleShape.upperLeftDiagonalX;
      case 7 -> urx = obstacleShape.lowerLeftDiagonalX;
      default ->
          FRLogger.warn(
              "ShapeSearchTree45Degree.calc_outside_restrained_shape:"
                  + " obstacleLineNo out of range");
    }

    return IntOctagon.normalized(lx, ly, rx, uy, ulx, lrx, llx, urx);
  }

  /**
   * Intersects roomShape with the half plane defined by the inside of the borderline with index
   * obstacleLineNo of obstacleShape.
   */
  static IntOctagon calcInsideRestrainedShape(
      IntOctagon obstacleShape, int obstacleLineNo, IntOctagon roomShape) {
    int lx = roomShape.leftX;
    int ly = roomShape.bottomY;
    int rx = roomShape.rightX;
    int uy = roomShape.topY;
    int ulx = roomShape.upperLeftDiagonalX;
    int lrx = roomShape.lowerRightDiagonalX;
    int llx = roomShape.lowerLeftDiagonalX;
    int urx = roomShape.upperRightDiagonalX;

    switch (obstacleLineNo) {
      case 0 -> ly = obstacleShape.bottomY;
      case 2 -> rx = obstacleShape.rightX;
      case 4 -> uy = obstacleShape.topY;
      case 6 -> lx = obstacleShape.leftX;
      case 1 -> lrx = obstacleShape.lowerRightDiagonalX;
      case 3 -> urx = obstacleShape.upperRightDiagonalX;
      case 5 -> ulx = obstacleShape.upperLeftDiagonalX;
      case 7 -> llx = obstacleShape.lowerLeftDiagonalX;
      default ->
          FRLogger.warn(
              "ShapeSearchTree45Degree.calc_inside_restrained_shape:"
                  + " obstacleLineNo out of range");
    }

    return IntOctagon.normalized(lx, ly, rx, uy, ulx, lrx, llx, urx);
  }

  @Override
  public TileShape[] calculateTreeShapes(DrillItem drillItem) {
    if (this.board == null) {
      return new TileShape[0];
    }
    TileShape[] result = new TileShape[drillItem.tileShapeCount()];
    for (int i = 0; i < result.length; i++) {
      Shape currentShape = drillItem.getShape(i);
      if (currentShape == null) {
        currentShape = drillHoleObstacle(drillItem);
      }
      if (currentShape == null) {
        result[i] = null;
      } else {
        TileShape currentTileShape = currentShape.boundingOctagon();
        if (currentTileShape.isIntBox()) {
          currentTileShape = currentShape.boundingBox();

          // To avoid small corner cutoffs when taking the offset as an octagon.
          // That may complicate the room division in the maze expand algorithm unnecessary.
        }

        int offsetWidth =
            this.clearanceCompensationValue(
                drillItem.clearanceClassIndex(), drillItem.shapeLayer(i));
        offsetWidth += drillHoleClearanceDelta(drillItem, currentShape, drillItem.shapeLayer(i));
        currentTileShape = (TileShape) currentTileShape.offset(offsetWidth);
        result[i] = currentTileShape.boundingOctagon();
      }
    }
    return result;
  }

  @Override
  public TileShape[] calculateTreeShapes(ObstacleArea obstacleArea) {
    TileShape[] result = super.calculateTreeShapes(obstacleArea);
    for (int i = 0; i < result.length; i++) {
      if (result[i] != null) {
        result[i] = result[i].boundingOctagon();
      }
    }
    return result;
  }

  @Override
  public TileShape[] calculateTreeShapes(BoardOutline outline) {
    TileShape[] result = super.calculateTreeShapes(outline);
    for (int i = 0; i < result.length; i++) {
      if (result[i] != null) {
        result[i] = result[i].boundingOctagon();
      }
    }
    return result;
  }

  private static String describeBounds(IntBox bounds) {
    return "[(" + bounds.ll.x + "," + bounds.ll.y + ")..(" + bounds.ur.x + "," + bounds.ur.y + ")]";
  }

  private static boolean isCompleteShapeDebugAnchor(
      int netNumber, int roomLayer, IntOctagon startShape) {
    return netNumber == 77
        && roomLayer == 0
        && startShape.leftX == 1762393
        && startShape.bottomY == -1080137
        && startShape.rightX == 1910447
        && startShape.topY == -1006110;
  }

  private static void traceCompleteShapeFilter(
      int step,
      int netNumber,
      int roomLayer,
      int shapeIndex,
      int objectLayer,
      boolean isObstacle,
      boolean sameLayer,
      boolean ignoredObject,
      SearchTreeObject object) {
    FRLogger.trace(
        "COMPLETE_SHAPE_FILTER"
            + ", step="
            + step
            + ", net="
            + netNumber
            + ", layer="
            + roomLayer
            + ", shapeIndex="
            + shapeIndex
            + ", object_layer="
            + objectLayer
            + ", is_trace_obstacle="
            + isObstacle
            + ", same_layer="
            + sameLayer
            + ", ignored_object="
            + ignoredObject
            + ", accepted="
            + (isObstacle && sameLayer && !ignoredObject)
            + ", obstacle_id="
            + obstacleId(object)
            + ", obstacle_nets="
            + obstacleNets(object)
            + ", obstacle="
            + object);
  }

  private static void traceCompleteShapeCandidate(
      int step, int netNumber, int roomLayer, SearchTreeObject object, IntOctagon obstacleShape) {
    FRLogger.trace(
        "COMPLETE_SHAPE_OBS candidate"
            + ", step="
            + step
            + ", net="
            + netNumber
            + ", layer="
            + roomLayer
            + ", obstacle="
            + object
            + ", obstacle_id="
            + obstacleId(object)
            + ", obstacle_nets="
            + obstacleNets(object)
            + ", obstacle_bounds="
            + describeBounds(obstacleShape.boundingBox()));
  }

  private static void traceCompleteShapeDecision(
      int step,
      int netNumber,
      int roomLayer,
      String action,
      boolean overlap,
      IntOctagon roomShape,
      IntOctagon obstacleShape) {
    FRLogger.trace(
        "COMPLETE_SHAPE_DECISION"
            + ", step="
            + step
            + ", net="
            + netNumber
            + ", layer="
            + roomLayer
            + ", action="
            + action
            + ", overlap="
            + overlap
            + ", room_bounds="
            + describeBounds(roomShape.boundingBox())
            + ", obstacle_bounds="
            + describeBounds(obstacleShape.boundingBox()));
  }

  private static int obstacleId(SearchTreeObject object) {
    return object instanceof Item item ? item.getId() : -1;
  }

  private static String obstacleNets(SearchTreeObject object) {
    return object instanceof Item item ? java.util.Arrays.toString(item.netNumbers) : "[]";
  }
}
