package app.freerouting.board.searchtree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.expansion.IncompleteFreeSpaceExpansionRoom;
import app.freerouting.geometry.planar.IntOctagon;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Line;
import app.freerouting.geometry.planar.Side;
import app.freerouting.geometry.planar.TileShape;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Property test for the allocation-free room completion geometry. Runs the reference (pre-change)
 * implementations of normalize/intersection, the bounding union, the border-line side tests and
 * restrainShape, kept below, against the new code on seeded random octagons, and compares every
 * field of every result.
 */
class RoomCompletionGeometryEquivalenceTest {

  private static final long SEED = 0x5eed_0c7a_90e1L;
  private static final int CASES = 200_000;

  // ---------------------------------------------------------------- random octagons

  /** Raw (possibly non-normalized, possibly empty) bounds around a random centre. */
  private static IntOctagon rawOctagon(Random rnd, int range, int maxSize) {
    int cx = rnd.nextInt(2 * range + 1) - range;
    int cy = rnd.nextInt(2 * range + 1) - range;
    int lx = cx - rnd.nextInt(maxSize + 1);
    int rx = cx + rnd.nextInt(maxSize + 1);
    int ly = cy - rnd.nextInt(maxSize + 1);
    int uy = cy + rnd.nextInt(maxSize + 1);
    int d1 = cx - cy;
    int d2 = cx + cy;
    int ulx = d1 - rnd.nextInt(2 * maxSize + 1);
    int lrx = d1 + rnd.nextInt(2 * maxSize + 1);
    int llx = d2 - rnd.nextInt(2 * maxSize + 1);
    int urx = d2 + rnd.nextInt(2 * maxSize + 1);
    if (rnd.nextInt(20) == 0) {
      // occasionally inverted bounds, to exercise the empty paths
      int t = lx;
      lx = rx + rnd.nextInt(3);
      rx = t;
    }
    return new IntOctagon(lx, ly, rx, uy, ulx, lrx, llx, urx);
  }

  private static IntOctagon normalizedOctagon(Random rnd, int range, int maxSize) {
    for (; ; ) {
      IntOctagon o = refNormalize(rawOctagon(rnd, range, maxSize));
      if (o != IntOctagon.EMPTY) {
        return o;
      }
    }
  }

  private static int[] fields(IntOctagon o) {
    return new int[] {
      o.leftX,
      o.bottomY,
      o.rightX,
      o.topY,
      o.upperLeftDiagonalX,
      o.lowerRightDiagonalX,
      o.lowerLeftDiagonalX,
      o.upperRightDiagonalX
    };
  }

  private static void assertSameOctagon(IntOctagon expected, IntOctagon actual, String what) {
    assertEquals(expected == IntOctagon.EMPTY, actual == IntOctagon.EMPTY, what + ": EMPTY");
    assertEquals(
        java.util.Arrays.toString(fields(expected)),
        java.util.Arrays.toString(fields(actual)),
        what);
  }

  // ---------------------------------------------------------------- tests

  @Test
  void normalizeAndIntersectionMatchReference() {
    Random rnd = new Random(SEED);
    for (int i = 0; i < CASES; i++) {
      int range = i % 2 == 0 ? 20 : 1_000_000;
      int size = i % 2 == 0 ? 15 : 800_000;
      IntOctagon a = rawOctagon(rnd, range, size);
      IntOctagon b = rawOctagon(rnd, range, size);
      IntOctagon refA = refNormalize(a);
      IntOctagon newA = a.normalize();
      assertSameOctagon(refA, newA, "normalize " + a);
      assertEquals(refA == a, newA == a, "normalize identity " + a);

      IntOctagon na = refNormalize(a);
      IntOctagon nb = refNormalize(b);
      assertSameOctagon(refIntersection(na, nb), na.intersection(nb), "intersection " + na + nb);
      assertSameOctagon(refIntersection(a, b), a.intersection(b), "raw intersection " + a + b);
      assertSameOctagon(
          refNormalize(
              new IntOctagon(
                  a.leftX,
                  a.bottomY,
                  a.rightX,
                  a.topY,
                  a.upperLeftDiagonalX,
                  a.lowerRightDiagonalX,
                  a.lowerLeftDiagonalX,
                  a.upperRightDiagonalX)),
          IntOctagon.normalized(
              a.leftX,
              a.bottomY,
              a.rightX,
              a.topY,
              a.upperLeftDiagonalX,
              a.lowerRightDiagonalX,
              a.lowerLeftDiagonalX,
              a.upperRightDiagonalX),
          "normalized " + a);
    }
  }

  @Test
  void boundingUnionMatchesReference() {
    Random rnd = new Random(SEED + 1);
    ShapeSearchTree45Degree.OctagonUnion union = new ShapeSearchTree45Degree.OctagonUnion();
    for (int i = 0; i < CASES / 10; i++) {
      int count = 1 + rnd.nextInt(6);
      IntOctagon reference = IntOctagon.EMPTY;
      union.reset();
      for (int k = 0; k < count; k++) {
        IntOctagon piece = normalizedOctagon(rnd, 1_000, 500);
        reference = reference.union(piece);
        union.add(piece);
      }
      assertSameOctagon(reference, union.toOctagon(), "union");
    }
  }

  @Test
  void borderLineSideTestsMatchLineArithmetic() {
    Random rnd = new Random(SEED + 2);
    for (int i = 0; i < CASES; i++) {
      boolean small = i % 2 == 0;
      IntOctagon o =
          i % 50 == 0
              ? IntOctagon.EMPTY
              : rawOctagon(rnd, small ? 10 : 30_000_000, small ? 8 : 3_000_000);
      int x = rnd.nextInt(small ? 41 : 67_108_865) - (small ? 20 : 33_554_432);
      int y = rnd.nextInt(small ? 41 : 67_108_865) - (small ? 20 : 33_554_432);
      for (int no = 0; no < 8; no++) {
        Side side = o.borderLine(no).sideOf(new IntPoint(x, y));
        int expected = side == Side.ON_THE_LEFT ? 1 : side == Side.ON_THE_RIGHT ? -1 : 0;
        assertEquals(expected, o.borderLineSideSign(x, y, no), "side " + o + " " + no);
      }
      IntOctagon other =
          i % 37 == 0 ? IntOctagon.EMPTY : rawOctagon(rnd, small ? 10 : 30_000, small ? 8 : 20_000);
      IntOctagon a = refNormalize(o);
      IntOctagon b = refNormalize(other);
      for (IntOctagon[] pair : new IntOctagon[][] {{o, other}, {a, b}, {b, a}, {a, a}}) {
        assertEquals(
            ((TileShape) pair[0]).contains((TileShape) pair[1]),
            pair[0].containsCornersOf(pair[1]),
            "contains " + pair[0] + pair[1]);
        for (int no = 0; no < 8; no++) {
          assertEquals(
              pair[1].sideOf(pair[0].borderLine(no)) == Side.COLLINEAR,
              pair[0].borderLineCrossesInterior(no, pair[1]),
              "crosses " + pair[0] + pair[1] + no);
        }
      }
    }
  }

  @Test
  void restrainShapeMatchesReference() {
    Random rnd = new Random(SEED + 3);
    int multiPiece = 0;
    int empty = 0;
    for (int i = 0; i < CASES; i++) {
      boolean small = i % 3 != 0;
      int range = small ? 12 : 100_000;
      int size = small ? 10 : 60_000;
      IntOctagon room = normalizedOctagon(rnd, range, size);
      IntOctagon contained;
      switch (rnd.nextInt(4)) {
        case 0 -> {
          int x = room.cornerX(rnd.nextInt(8));
          int y = room.cornerY(rnd.nextInt(8));
          contained = new IntOctagon(x, y, x, y, x - y, x - y, x + y, x + y);
        }
        case 1 -> contained = refIntersection(room, normalizedOctagon(rnd, range, size / 2 + 1));
        default -> contained = normalizedOctagon(rnd, range, size / 3 + 1);
      }
      if (contained == IntOctagon.EMPTY) {
        contained = room;
      }
      IntOctagon obstacle = normalizedOctagon(rnd, range, size);
      int layer = rnd.nextInt(4);

      final Collection<IncompleteFreeSpaceExpansionRoom> expected =
          refRestrainShape(new IncompleteFreeSpaceExpansionRoom(room, layer, contained), obstacle);
      List<IncompleteFreeSpaceExpansionRoom> actual = new ArrayList<>();
      IncompleteFreeSpaceExpansionRoom marker =
          new IncompleteFreeSpaceExpansionRoom(room, layer, contained);
      actual.add(marker); // restrainShape must append after existing entries
      ShapeSearchTree45Degree.restrainShape(
          new IncompleteFreeSpaceExpansionRoom(room, layer, contained), obstacle, actual);
      assertTrue(actual.getFirst() == marker);
      actual.removeFirst();

      String what = "restrain room=" + room + " contained=" + contained + " obstacle=" + obstacle;
      assertEquals(expected.size(), actual.size(), what + " size");
      int k = 0;
      for (IncompleteFreeSpaceExpansionRoom e : expected) {
        IncompleteFreeSpaceExpansionRoom a = actual.get(k++);
        assertEquals(e.getLayer(), a.getLayer(), what);
        assertSameOctagon((IntOctagon) e.getShape(), (IntOctagon) a.getShape(), what + " shape");
        assertSameOctagon(
            (IntOctagon) e.getContainedShape(),
            (IntOctagon) a.getContainedShape(),
            what + " contained");
      }
      if (expected.size() > 1) {
        multiPiece++;
      }
      if (expected.isEmpty()) {
        empty++;
      }
    }
    assertTrue(multiPiece > 1000, "split cases exercised: " + multiPiece);
    assertTrue(empty > 1000, "empty cases exercised: " + empty);
  }

  // ---------------------------------------------------------------- reference implementations
  // Copied from IntOctagon and ShapeSearchTree45Degree before the allocation change.

  private static IntOctagon refIntersection(IntOctagon a, IntOctagon other) {
    IntOctagon result =
        new IntOctagon(
            Math.max(a.leftX, other.leftX),
            Math.max(a.bottomY, other.bottomY),
            Math.min(a.rightX, other.rightX),
            Math.min(a.topY, other.topY),
            Math.max(a.upperLeftDiagonalX, other.upperLeftDiagonalX),
            Math.min(a.lowerRightDiagonalX, other.lowerRightDiagonalX),
            Math.max(a.lowerLeftDiagonalX, other.lowerLeftDiagonalX),
            Math.min(a.upperRightDiagonalX, other.upperRightDiagonalX));
    return refNormalize(result);
  }

  @SuppressWarnings("checkstyle:VariableDeclarationUsageDistance")
  private static IntOctagon refNormalize(IntOctagon o) {
    if (o.leftX > o.rightX
        || o.bottomY > o.topY
        || o.lowerLeftDiagonalX > o.upperRightDiagonalX
        || o.upperLeftDiagonalX > o.lowerRightDiagonalX) {
      return IntOctagon.EMPTY;
    }
    int newLx = o.leftX;
    int newRx = o.rightX;
    int newLy = o.bottomY;
    int newUy = o.topY;
    int newLlx = o.lowerLeftDiagonalX;
    int newUlx = o.upperLeftDiagonalX;
    int newLrx = o.lowerRightDiagonalX;
    int newUrx = o.upperRightDiagonalX;
    if (newLx < newLlx - newUy) {
      newLx = newLlx - newUy;
    }
    if (newLx < newUlx + newLy) {
      newLx = newUlx + newLy;
    }
    if (newRx > newUrx - newLy) {
      newRx = newUrx - newLy;
    }
    if (newRx > newLrx + newUy) {
      newRx = newLrx + newUy;
    }
    if (newLy < newLx - newLrx) {
      newLy = newLx - newLrx;
    }
    if (newLy < newLlx - newRx) {
      newLy = newLlx - newRx;
    }
    if (newUy > newUrx - newLx) {
      newUy = newUrx - newLx;
    }
    if (newUy > newRx - newUlx) {
      newUy = newRx - newUlx;
    }
    if (newLlx - newLx < newLy) {
      newLlx = newLx + newLy;
    }
    if (newRx - newLrx < newLy) {
      newLrx = newRx - newLy;
    }
    if (newUrx - newRx > newUy) {
      newUrx = newUy + newRx;
    }
    if (newLx - newUlx > newUy) {
      newUlx = newLx - newUy;
    }
    int diagUpperY = (int) Math.ceil((newUrx - newUlx) / 2.0);
    if (newUy > diagUpperY) {
      newUy = diagUpperY;
    }
    int diagLowerY = (int) Math.floor((newLlx - newLrx) / 2.0);
    if (newLy < diagLowerY) {
      newLy = diagLowerY;
    }
    int diagRightX = (int) Math.ceil((newUrx + newLrx) / 2.0);
    if (newRx > diagRightX) {
      newRx = diagRightX;
    }
    int diagLeftX = (int) Math.floor((newLlx + newUlx) / 2.0);
    if (newLx < diagLeftX) {
      newLx = diagLeftX;
    }
    if (newLx > newRx || newLy > newUy || newLlx > newUrx || newUlx > newLrx) {
      return IntOctagon.EMPTY;
    }
    if (o.leftX == newLx
        && o.rightX == newRx
        && o.bottomY == newLy
        && o.topY == newUy
        && o.lowerLeftDiagonalX == newLlx
        && o.upperLeftDiagonalX == newUlx
        && o.lowerRightDiagonalX == newLrx
        && o.upperRightDiagonalX == newUrx) {
      return o;
    }
    return new IntOctagon(newLx, newLy, newRx, newUy, newUlx, newLrx, newLlx, newUrx);
  }

  private static boolean refObstacleSegmentTouchesInside(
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

  private static double refSignedLineDistance(
      IntOctagon obstacleShape, int obstacleLineNo, IntOctagon containedShape) {
    return switch (obstacleLineNo) {
      case 0 -> obstacleShape.bottomY - containedShape.topY;
      case 2 -> containedShape.leftX - obstacleShape.rightX;
      case 4 -> containedShape.bottomY - obstacleShape.topY;
      case 6 -> obstacleShape.leftX - containedShape.rightX;
      case 1 -> 0.5 * (containedShape.upperLeftDiagonalX - obstacleShape.lowerRightDiagonalX);
      case 3 -> 0.5 * (containedShape.lowerLeftDiagonalX - obstacleShape.upperRightDiagonalX);
      case 5 -> 0.5 * (obstacleShape.upperLeftDiagonalX - containedShape.lowerRightDiagonalX);
      case 7 -> 0.5 * (obstacleShape.lowerLeftDiagonalX - containedShape.upperRightDiagonalX);
      default -> 0;
    };
  }

  private static Collection<IncompleteFreeSpaceExpansionRoom> refRestrainShape(
      IncompleteFreeSpaceExpansionRoom incompleteRoom, IntOctagon obstacleShape) {
    Collection<IncompleteFreeSpaceExpansionRoom> result = new ArrayList<>();
    TileShape containedShape = incompleteRoom.getContainedShape();
    if (containedShape == null || containedShape.isEmpty()) {
      return result;
    }
    IntOctagon shapeToBeContained = containedShape.boundingOctagon();
    IntOctagon roomShape = incompleteRoom.getShape().boundingOctagon();

    double cutLineDistance = -1;
    int restrainingLineNo = -1;
    for (int obstacleLineNo = 0; obstacleLineNo < 8; obstacleLineNo++) {
      double currentDistance =
          refSignedLineDistance(obstacleShape, obstacleLineNo, shapeToBeContained);
      if (currentDistance > cutLineDistance) {
        if (refObstacleSegmentTouchesInside(obstacleShape, obstacleLineNo, roomShape)) {
          cutLineDistance = currentDistance;
          restrainingLineNo = obstacleLineNo;
        }
      }
    }
    if (cutLineDistance >= 0) {
      IntOctagon restrainedShape =
          refCalcOutsideRestrainedShape(obstacleShape, restrainingLineNo, roomShape);
      result.add(
          new IncompleteFreeSpaceExpansionRoom(
              restrainedShape, incompleteRoom.getLayer(), shapeToBeContained));
      return result;
    }
    if (shapeToBeContained.dimension() < 1) {
      return result;
    }
    restrainingLineNo = -1;
    for (int obstacleLineNo = 0; obstacleLineNo < 8; obstacleLineNo++) {
      if (refObstacleSegmentTouchesInside(obstacleShape, obstacleLineNo, roomShape)) {
        Line currentLine = obstacleShape.borderLine(obstacleLineNo);
        if (shapeToBeContained.sideOf(currentLine) == Side.COLLINEAR) {
          restrainingLineNo = obstacleLineNo;
          break;
        }
      }
    }
    if (restrainingLineNo < 0) {
      return result;
    }
    IntOctagon restrainedShape =
        refCalcOutsideRestrainedShape(obstacleShape, restrainingLineNo, roomShape);
    if (restrainedShape.dimension() == 2) {
      IntOctagon newShapeToBeContained = refIntersection(shapeToBeContained, restrainedShape);
      if (newShapeToBeContained.dimension() > 0) {
        result.add(
            new IncompleteFreeSpaceExpansionRoom(
                restrainedShape, incompleteRoom.getLayer(), newShapeToBeContained));
      }
    }
    IntOctagon restPiece =
        refCalcInsideRestrainedShape(obstacleShape, restrainingLineNo, roomShape);
    if (restPiece.dimension() >= 2) {
      TileShape restShapeToBeContained = refIntersection(shapeToBeContained, restPiece);
      if (restShapeToBeContained.dimension() >= 0) {
        IncompleteFreeSpaceExpansionRoom restIncompleteRoom =
            new IncompleteFreeSpaceExpansionRoom(
                restPiece, incompleteRoom.getLayer(), restShapeToBeContained);
        result.addAll(refRestrainShape(restIncompleteRoom, obstacleShape));
      }
    }
    return result;
  }

  private static IntOctagon refCalcOutsideRestrainedShape(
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
      default -> {}
    }
    return refNormalize(new IntOctagon(lx, ly, rx, uy, ulx, lrx, llx, urx));
  }

  private static IntOctagon refCalcInsideRestrainedShape(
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
      default -> {}
    }
    return refNormalize(new IntOctagon(lx, ly, rx, uy, ulx, lrx, llx, urx));
  }
}
