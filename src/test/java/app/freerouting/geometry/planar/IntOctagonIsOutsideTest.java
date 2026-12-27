package app.freerouting.geometry.planar;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** {@link IntOctagon#isOutside(Point)} must answer like {@link TileShape#isOutside(Point)}. */
class IntOctagonIsOutsideTest {

  private static boolean genericIsOutside(IntOctagon octagon, Point point) {
    for (int i = 0; i < octagon.borderLineCount(); i++) {
      if (octagon.borderLine(i).sideOf(point) == Side.ON_THE_LEFT) {
        return true;
      }
    }
    return false;
  }

  @Test
  void matchesGenericTestForIntegerPoints() {
    var rnd = new Random(20261219L);
    for (int i = 0; i < 20_000; i++) {
      boolean small = i % 2 == 0;
      int range = small ? 20 : 3_000_000;
      int lx = rnd.nextInt(2 * range + 1) - range;
      int ly = rnd.nextInt(2 * range + 1) - range;
      int w = rnd.nextInt(range + 1);
      int h = rnd.nextInt(range + 1);
      var octagon =
          i % 50 == 0
              ? IntOctagon.EMPTY
              : new IntOctagon(
                      lx,
                      ly,
                      lx + w,
                      ly + h,
                      lx - ly - h + rnd.nextInt(w / 2 + h / 2 + 1),
                      lx + w - ly - rnd.nextInt(w / 2 + h / 2 + 1),
                      lx + ly + rnd.nextInt(w / 2 + h / 2 + 1),
                      lx + w + ly + h - rnd.nextInt(w / 2 + h / 2 + 1))
                  .normalize();
      for (int k = 0; k < 8; k++) {
        var point =
            new IntPoint(
                lx + rnd.nextInt(w + 3) - 1 - (k == 0 ? range : 0), ly + rnd.nextInt(h + 3) - 1);
        assertEquals(
            genericIsOutside(octagon, point), octagon.isOutside(point), octagon + " " + point);
        assertEquals(!genericIsOutside(octagon, point), octagon.contains(point));
      }
      if (!octagon.isEmpty()) {
        for (int c = 0; c < 8; c++) {
          var corner = octagon.corner(c);
          assertEquals(genericIsOutside(octagon, corner), octagon.isOutside(corner));
        }
      }
    }
  }

  @Test
  void rationalPointsUseGenericTest() {
    var octagon = new IntOctagon(0, 0, 10, 10, -6, 6, 4, 16);
    var point = new RationalPoint(new IntPoint(1, 1)).translateBy(new IntVector(2, 3));
    assertEquals(genericIsOutside(octagon, point), octagon.isOutside(point));
  }
}
