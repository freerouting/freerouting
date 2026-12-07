package app.freerouting.gui.rendering;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link GraphicsContext#getAwtArea} subtracts the union of the cutouts of a pour once instead of
 * each cutout in turn. The resulting shape must be the one of the one-by-one subtraction.
 */
class GraphicsContextCutoutUnionTest {

  /** Area overloads equals(Area) instead of overriding equals(Object), so compare explicitly. */
  private static void assertSameShape(Area expected, Area actual) {
    assertTrue(
        expected.equals(actual), "areas differ: expected " + expected + " but was " + actual);
  }

  private static Area pour() {
    return new Area(new Rectangle2D.Double(0, 0, 1000, 1000));
  }

  private static List<Area> circularCutouts(int count) {
    List<Area> cutouts = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      double x = 10 + (i % 20) * 45;
      double y = 10 + (i / 20) * 45;
      cutouts.add(new Area(new Ellipse2D.Double(x, y, 20, 20)));
    }
    return cutouts;
  }

  private static Area subtractOneByOne(Area area, List<Area> cutouts) {
    for (Area cutout : cutouts) {
      area.subtract(cutout);
    }
    return area;
  }

  @Test
  void disjointCutoutsLeaveTheShapeOfTheOneByOneSubtraction() {
    Area expected = subtractOneByOne(pour(), circularCutouts(201));

    Area actual = pour();
    actual.subtract(GraphicsContext.unionAll(circularCutouts(201)));

    assertSameShape(expected, actual);
  }

  @Test
  void overlappingCutoutsLeaveTheShapeOfTheOneByOneSubtraction() {
    List<Area> cutouts =
        List.of(
            new Area(new Rectangle2D.Double(0, 0, 600, 600)),
            new Area(new Rectangle2D.Double(400, 400, 600, 600)),
            new Area(new Rectangle2D.Double(500, 0, 100, 1000)));
    Area expected = subtractOneByOne(pour(), cutouts);

    Area actual = pour();
    actual.subtract(
        GraphicsContext.unionAll(
            List.of(
                new Area(new Rectangle2D.Double(0, 0, 600, 600)),
                new Area(new Rectangle2D.Double(400, 400, 600, 600)),
                new Area(new Rectangle2D.Double(500, 0, 100, 1000)))));

    assertSameShape(expected, actual);
  }

  @Test
  void theUnionOfOneCutoutIsThatCutout() {
    assertSameShape(
        new Area(new Rectangle2D.Double(1, 2, 3, 4)),
        GraphicsContext.unionAll(List.of(new Area(new Rectangle2D.Double(1, 2, 3, 4)))));
  }
}
