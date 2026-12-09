package app.freerouting.geometry.planar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;

/**
 * {@link PolygonShape#isOutside(Point)} and {@link PolygonShape#containsOnBorder(Point)} reject the
 * points outside a box before the exact tests. The answers must stay those of the convex pieces and
 * of the edge walk, for integer and rational points, inside, outside and on the border.
 */
class PolygonShapeIsOutsideTest {

  /** A concave U shape, split into several convex pieces, with oblique edges. */
  private static PolygonShape concaveShape() {
    return new PolygonShape(
        new Point[] {
          new IntPoint(0, 0),
          new IntPoint(90, 0),
          new IntPoint(100, 40),
          new IntPoint(100, 100),
          new IntPoint(70, 100),
          new IntPoint(70, 30),
          new IntPoint(30, 30),
          new IntPoint(30, 100),
          new IntPoint(0, 100)
        });
  }

  private static boolean outsideEveryPiece(TileShape[] pieces, Point point) {
    for (TileShape piece : pieces) {
      if (!piece.isOutside(point)) {
        return false;
      }
    }
    return true;
  }

  @Test
  void integerPointsMatchTheConvexPieces() {
    PolygonShape shape = concaveShape();
    TileShape[] pieces = shape.splitToConvex();
    assertNotNull(pieces);
    for (int x = -5; x <= 105; x++) {
      for (int y = -5; y <= 105; y++) {
        Point point = new IntPoint(x, y);
        assertEquals(outsideEveryPiece(pieces, point), shape.isOutside(point), "at " + point);
      }
    }
  }

  /** The edge walk of {@link PolygonShape#containsOnBorder(Point)} without the box pre-test. */
  private static boolean onSomeEdge(PolygonShape shape, Point point) {
    Point[] corners = shape.corners;
    for (int i = 0; i < corners.length; i++) {
      Point a = corners[i];
      Point b = corners[(i + 1) % corners.length];
      if (point.equals(a)) {
        return true;
      }
      if (point.sideOf(a, b) == Side.COLLINEAR
          && point.compareX(a) * point.compareX(b) <= 0
          && point.compareY(a) * point.compareY(b) <= 0) {
        return true;
      }
    }
    return false;
  }

  @Test
  void borderPointsMatchTheEdgeWalk() {
    PolygonShape shape = concaveShape();
    int onBorder = 0;
    for (int x = -5; x <= 105; x++) {
      for (int y = -5; y <= 105; y++) {
        Point point = new IntPoint(x, y);
        boolean expected = onSomeEdge(shape, point);
        assertEquals(expected, shape.containsOnBorder(point), "at " + point);
        onBorder += expected ? 1 : 0;
      }
    }
    BigInteger denominator = BigInteger.valueOf(2);
    for (int x = -10; x <= 210; x++) {
      Point point = new RationalPoint(BigInteger.valueOf(x), BigInteger.ZERO, denominator);
      assertEquals(onSomeEdge(shape, point), shape.containsOnBorder(point), "at " + point);
    }
    assertTrue(onBorder > 0, "some points lie on the border");
  }

  @Test
  void rationalPointsMatchTheConvexPieces() {
    PolygonShape shape = concaveShape();
    TileShape[] pieces = shape.splitToConvex();
    BigInteger denominator = BigInteger.valueOf(3);
    for (int x = -10; x <= 310; x += 7) {
      for (int y = -10; y <= 310; y += 7) {
        Point point = new RationalPoint(BigInteger.valueOf(x), BigInteger.valueOf(y), denominator);
        assertEquals(outsideEveryPiece(pieces, point), shape.isOutside(point), "at " + point);
      }
    }
  }
}
