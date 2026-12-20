package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The courtyards of the footprints read from a KiCad board file. */
class KiCadCourtyardsTest {

  private static final String LINE = " (stroke (width 0.05) (type solid)) (layer \"F.CrtYd\"))\n";

  private static KiCadCourtyards.Footprint only(String footprints) {
    List<KiCadCourtyards.Footprint> result =
        KiCadCourtyards.parse(
                "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n" + footprints + ")",
                "board.kicad_pcb")
            .footprints();
    assertEquals(1, result.size());
    return result.getFirst();
  }

  private static String footprint(String body) {
    return " (footprint \"Lib:FP\" (layer \"F.Cu\") (at 0 0)\n"
        + "  (property \"Reference\" \"U1\" (at 0 0) (layer \"F.SilkS\"))\n"
        + body
        + " )\n";
  }

  @Test
  void chainsTheLinesOfACourtyardAndPlacesThemWithTheFootprint() {
    KiCadCourtyards.Footprint footprint =
        only(
            " (footprint \"Package_SO:SOIC-8\" (layer \"F.Cu\") (at 10 20 90)\n"
                + "  (property \"Reference\" \"U1\" (at 0 0) (layer \"F.SilkS\"))\n"
                // out of order, one reversed, the last one ending 0.01 mm from the first
                + "  (fp_line (start -1 -2) (end 1 -2)"
                + LINE
                + "  (fp_line (start 1 2) (end -1 2)"
                + LINE
                + "  (fp_line (start 1 2) (end 1 -2)"
                + LINE
                + "  (fp_line (start -1 2) (end -1 -1.99)"
                + LINE
                + "  (fp_rect (start -3 -3) (end 3 3) (stroke (width 0.05) (type solid))"
                + " (fill no) (layer \"B.CrtYd\")))\n");

    assertEquals("U1", footprint.reference());
    assertEquals("Package_SO:SOIC-8", footprint.libraryId());
    assertEquals(1, footprint.front().outlines().size());
    KiCadCourtyards.Outline outline = footprint.front().outlines().getFirst();
    // turned by 90 degrees counter-clockwise on screen (the y axis points down)
    assertArrayEquals(new double[] {8000, 8000, 12000, 12000}, outline.xUm(), 1e-6);
    assertArrayEquals(new double[] {21000, 19000, 19000, 21000}, outline.yUm(), 1e-6);
    assertEquals(0, footprint.front().errorUm());
    assertEquals(1, footprint.back().outlines().size());
    assertEquals(4, footprint.back().outlines().getFirst().xUm().length);
  }

  @Test
  void theFrontCourtyardOfAFootprintOnTheBottomIsItsCourtyardOnBCrtYd() {
    KiCadCourtyards.Footprint footprint =
        only(
            " (footprint \"Lib:FP\" (layer \"B.Cu\") (at 0 0)\n"
                + "  (property \"Reference\" \"U1\" (at 0 0) (layer \"B.SilkS\"))\n"
                + "  (fp_rect (start -1 -1) (end 1 1) (stroke (width 0.05) (type solid))"
                + " (fill no) (layer \"B.CrtYd\")))\n");

    assertEquals(1, footprint.front().outlines().size());
    assertEquals(List.of(), footprint.back().outlines());
  }

  @Test
  void readsAKiCad6CourtyardWithItsCircleAndArcSagitta() {
    KiCadCourtyards.Footprint footprint =
        only(
            " (footprint \"Capacitor_THT:C_Radial\" locked (layer \"F.Cu\") (at 5 5)\n"
                + "  (fp_text reference \"C9\" (at 0 0) (layer \"F.SilkS\"))\n"
                + "  (fp_circle (center 0 0) (end 2 0) (layer \"F.CrtYd\") (width 0.05)))\n");

    assertEquals("C9", footprint.reference());
    assertEquals("Capacitor_THT:C_Radial", footprint.libraryId());
    assertEquals(36, footprint.front().outlines().getFirst().xUm().length);
    // segments of 10 degrees on a circle of 2 mm
    assertEquals(2000 * (1 - Math.cos(Math.toRadians(5))), footprint.front().errorUm(), 1e-9);
    assertEquals(List.of(), footprint.back().outlines());
  }

  @Test
  void aCourtyardThatIsNotOneClosedOutlineIsNotUsed() {
    // a gap of 0.05 mm
    assertNull(
        only(footprint(
                "  (fp_line (start 0 0) (end 1 0)"
                    + LINE
                    + "  (fp_line (start 1 0) (end 1 1)"
                    + LINE
                    + "  (fp_line (start 1 1) (end 0.05 0)"
                    + LINE))
            .front()
            .outlines());
    // two squares sharing a corner: the chain can go on two ways there
    assertNull(
        only(footprint(
                "  (fp_line (start 0 0) (end 1 0)"
                    + LINE
                    + "  (fp_line (start 1 0) (end 1 1)"
                    + LINE
                    + "  (fp_line (start 1 1) (end 0 1)"
                    + LINE
                    + "  (fp_line (start 0 1) (end 0 0)"
                    + LINE
                    + "  (fp_line (start 1 1) (end 2 1)"
                    + LINE
                    + "  (fp_line (start 2 1) (end 2 2)"
                    + LINE
                    + "  (fp_line (start 2 2) (end 1 2)"
                    + LINE
                    + "  (fp_line (start 1 2) (end 1 1)"
                    + LINE))
            .front()
            .outlines());
    // a hole
    assertNull(
        only(footprint(
                "  (fp_rect (start 0 0) (end 4 4)"
                    + LINE
                    + "  (fp_rect (start 1 1) (end 2 2)"
                    + LINE))
            .front()
            .outlines());
    // a curve
    assertNull(
        only(footprint("  (fp_curve (pts (xy 0 0) (xy 1 1) (xy 2 1) (xy 3 0))" + LINE))
            .front()
            .outlines());
    // no courtyard at all
    assertEquals(List.of(), only(footprint("")).front().outlines());
  }
}
