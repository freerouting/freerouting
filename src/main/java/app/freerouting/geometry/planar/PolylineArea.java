package app.freerouting.geometry.planar;

import app.freerouting.datastructures.Stoppable;
import app.freerouting.logger.FRLogger;
import java.io.Serializable;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedList;

/**
 * A PolylineArea is an Area, where the outside border curve and the hole borders consist of
 * straight lines.
 */
public class PolylineArea implements Area, Serializable {

  final PolylineShape borderShape;
  final PolylineShape[] holeArr;

  /**
   * Volatile and assigned only when filled: the pieces are shared with the deep copies of a board,
   * which are read back on other threads.
   */
  private transient volatile TileShape[] precalculatedConvexPieces;

  /** Creates a new instance of PolylineShapeWithHoles. */
  public PolylineArea(PolylineShape borderShape, PolylineShape[] holeArr) {
    this.borderShape = borderShape;
    this.holeArr = holeArr;
  }

  private static void cutoutHolePiece(
      TileShape dividePiece, TileShape holePiece, Collection<TileShape> pieces) {
    TileShape[] resultPieces = dividePiece.cutout(holePiece);
    for (int i = 0; i < resultPieces.length; i++) {
      TileShape currentPiece = resultPieces[i];
      if (currentPiece.dimension() == 2) {
        pieces.add(currentPiece);
      }
    }
  }

  @Override
  public int dimension() {
    return borderShape.dimension();
  }

  @Override
  public boolean isBounded() {
    return borderShape.isBounded();
  }

  @Override
  public boolean isEmpty() {
    return borderShape.isEmpty();
  }

  @Override
  public boolean isContainedIn(IntBox box) {
    return borderShape.isContainedIn(box);
  }

  @Override
  public PolylineShape getBorder() {
    return borderShape;
  }

  @Override
  public PolylineShape[] getHoles() {
    return holeArr;
  }

  @Override
  public IntBox boundingBox() {
    return borderShape.boundingBox();
  }

  @Override
  public IntOctagon boundingOctagon() {
    return borderShape.boundingOctagon();
  }

  @Override
  public boolean contains(FloatPoint point) {
    if (!borderShape.contains(point)) {
      return false;
    }
    for (int i = 0; i < holeArr.length; i++) {
      if (holeArr[i].contains(point)) {
        return false;
      }
    }
    return true;
  }

  @Override
  public boolean contains(Point point) {
    if (!borderShape.contains(point)) {
      return false;
    }
    for (int i = 0; i < holeArr.length; i++) {
      if (holeArr[i].containsInside(point)) {
        return false;
      }
    }
    return true;
  }

  @Override
  public FloatPoint nearestPointApprox(FloatPoint fromPoint) {
    double minDist = Double.MAX_VALUE;
    FloatPoint result = null;
    TileShape[] convexShapes = splitToConvex();
    for (int i = 0; i < convexShapes.length; i++) {
      FloatPoint currentNearestPoint = convexShapes[i].nearestPointApprox(fromPoint);
      double currentDistance = currentNearestPoint.distanceSquare(fromPoint);
      if (currentDistance < minDist) {
        minDist = currentDistance;
        result = currentNearestPoint;
      }
    }
    return result;
  }

  @Override
  public PolylineArea translateBy(Vector vector) {
    if (vector.equals(Vector.ZERO)) {
      return this;
    }
    PolylineShape translatedBorder = borderShape.translateBy(vector);
    PolylineShape[] translatedHoles = new PolylineShape[holeArr.length];
    for (int i = 0; i < holeArr.length; i++) {
      translatedHoles[i] = holeArr[i].translateBy(vector);
    }
    return new PolylineArea(translatedBorder, translatedHoles);
  }

  @Override
  public FloatPoint[] cornerApproxArr() {
    int cornerCount = borderShape.borderLineCount();
    for (int i = 0; i < holeArr.length; i++) {
      cornerCount += holeArr[i].borderLineCount();
    }
    FloatPoint[] result = new FloatPoint[cornerCount];
    FloatPoint[] currentCornerArr = borderShape.cornerApproxArr();
    System.arraycopy(currentCornerArr, 0, result, 0, currentCornerArr.length);
    int destPos = currentCornerArr.length;
    for (int i = 0; i < holeArr.length; i++) {
      currentCornerArr = holeArr[i].cornerApproxArr();
      System.arraycopy(currentCornerArr, 0, result, destPos, currentCornerArr.length);
      destPos += currentCornerArr.length;
    }
    return result;
  }

  /**
   * Takes the convex pieces of source, if source is split already and has the same border and
   * holes, so that a copy of an area, read back from bytes, need not be split again. Both areas
   * share the pieces, which are immutable shapes.
   */
  public void reuseConvexPiecesOf(PolylineArea source) {
    TileShape[] sourcePieces = source.precalculatedConvexPieces;
    if (this.precalculatedConvexPieces != null
        || sourcePieces == null
        || this.holeArr.length != source.holeArr.length
        || !sameBorder(this.borderShape, source.borderShape)) {
      return;
    }
    for (int i = 0; i < this.holeArr.length; i++) {
      if (!sameBorder(this.holeArr[i], source.holeArr[i])) {
        return;
      }
    }
    this.precalculatedConvexPieces = sourcePieces;
  }

  private static boolean sameBorder(PolylineShape first, PolylineShape second) {
    if (first.getClass() != second.getClass()
        || first.borderLineCount() != second.borderLineCount()) {
      return false;
    }
    for (int i = 0; i < first.borderLineCount(); i++) {
      if (!first.borderLine(i).equals(second.borderLine(i))) {
        return false;
      }
    }
    return true;
  }

  /**
   * Splits this polygon shape with holes into convex pieces. The result is not exact, because
   * rounded intersections of lines are used in the result pieces. It can be made exact, if
   * Polylines are returned instead of Polygons, so that no intersection points are needed in the
   * result.
   */
  @Override
  public TileShape[] splitToConvex() {
    return splitToConvex(null);
  }

  /**
   * Splits this polygon shape with holes into convex pieces. The result is not exact, because
   * rounded intersections of lines are used in the result pieces. It can be made exact, if
   * Polylines are returned instead of Polygons, so that no intersection points are needed in the
   * result. If stoppableThread != null, this function can be interrupted.
   */
  public TileShape[] splitToConvex(Stoppable stoppableThread) {
    var pieces = precalculatedConvexPieces;
    if (pieces == null) {
      TileShape[] convexBorderPieces = borderShape.splitToConvex();
      if (convexBorderPieces == null) {
        // split failed
        return null;
      }
      Collection<TileShape> currentPieceList = new LinkedList<>(Arrays.asList(convexBorderPieces));
      for (int i = 0; i < holeArr.length; i++) {
        if (holeArr[i].dimension() < 2) {
          FRLogger.warn("PolylineArea. split_to_convex: dimension 2 for hole expected");
          continue;
        }
        TileShape[] convexHolePieces = holeArr[i].splitToConvex();
        if (convexHolePieces == null) {
          return null;
        }
        for (int j = 0; j < convexHolePieces.length; j++) {
          TileShape currentHolePiece = convexHolePieces[j];
          Collection<TileShape> newPieceList = new LinkedList<>();
          for (TileShape currentDividePiece : currentPieceList) {
            if (stoppableThread != null && stoppableThread.isStopRequested()) {
              return null;
            }
            cutoutHolePiece(currentDividePiece, currentHolePiece, newPieceList);
          }
          currentPieceList = newPieceList;
        }
      }
      pieces = new TileShape[currentPieceList.size()];
      Iterator<TileShape> it = currentPieceList.iterator();
      for (int i = 0; i < pieces.length; i++) {
        pieces[i] = it.next();
      }
      precalculatedConvexPieces = pieces;
    }
    return pieces;
  }

  @Override
  public PolylineArea turn90Degree(int factor, IntPoint pole) {
    PolylineShape newBorder = borderShape.turn90Degree(factor, pole);
    PolylineShape[] newHoleArr = new PolylineShape[holeArr.length];
    for (int i = 0; i < newHoleArr.length; i++) {
      newHoleArr[i] = holeArr[i].turn90Degree(factor, pole);
    }
    return new PolylineArea(newBorder, newHoleArr);
  }

  @Override
  public PolylineArea rotateApprox(double angle, FloatPoint pole) {
    PolylineShape newBorder = borderShape.rotateApprox(angle, pole);
    PolylineShape[] newHoleArr = new PolylineShape[holeArr.length];
    for (int i = 0; i < newHoleArr.length; i++) {
      newHoleArr[i] = holeArr[i].rotateApprox(angle, pole);
    }
    return new PolylineArea(newBorder, newHoleArr);
  }

  @Override
  public PolylineArea mirrorVertical(IntPoint pole) {
    PolylineShape newBorder = borderShape.mirrorVertical(pole);
    PolylineShape[] newHoleArr = new PolylineShape[holeArr.length];
    for (int i = 0; i < newHoleArr.length; i++) {
      newHoleArr[i] = holeArr[i].mirrorVertical(pole);
    }
    return new PolylineArea(newBorder, newHoleArr);
  }

  @Override
  public PolylineArea mirrorHorizontal(IntPoint pole) {
    PolylineShape newBorder = borderShape.mirrorHorizontal(pole);
    PolylineShape[] newHoleArr = new PolylineShape[holeArr.length];
    for (int i = 0; i < newHoleArr.length; i++) {
      newHoleArr[i] = holeArr[i].mirrorHorizontal(pole);
    }
    return new PolylineArea(newBorder, newHoleArr);
  }
}
