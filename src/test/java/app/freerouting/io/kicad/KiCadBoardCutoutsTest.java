package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;

import app.freerouting.drc.CreepageChecker.Slot;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link KiCadBoardCutouts}. */
class KiCadBoardCutoutsTest {

  @Test
  void extractsInnerSlotsAndExcludesOuterOutline() {
    List<Slot> slots =
        KiCadBoardCutouts.parse(
            "(kicad_pcb (version 20240108)\n"
                + " (gr_rect (start 0 0) (end 100 100) (layer \"Edge.Cuts\"))\n"
                + " (gr_rect (start 40 20) (end 42 80) (layer \"Edge.Cuts\"))\n"
                + " (gr_poly (pts (xy 60 20) (xy 62 20) (xy 62 50) (xy 60 50))"
                + " (layer \"Edge.Cuts\"))\n"
                + " (gr_rect (start 10 10) (end 20 20) (layer \"F.SilkS\")))");

    assertEquals(2, slots.size());
    assertEquals(4, slots.get(0).vertexCount());
    assertEquals(40000.0, slots.get(0).x()[0], 1e-6);
    assertEquals(60000.0, slots.get(1).x()[0], 1e-6);
  }

  @Test
  void retainsSlotWhenOuterOutlineUsesGrLineSegments() {
    List<Slot> slots =
        KiCadBoardCutouts.parse(
            "(kicad_pcb (version 20240108)\n"
                + " (gr_line (start 0 0) (end 100 0) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 100 0) (end 100 100) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 100 100) (end 0 100) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 0 100) (end 0 0) (layer \"Edge.Cuts\"))\n"
                + " (gr_rect (start 40 20) (end 42 80) (layer \"Edge.Cuts\")))");

    assertEquals(1, slots.size());
    assertEquals(40000.0, slots.getFirst().x()[0], 1e-6);
  }

  @Test
  void doesNotMisclassifyOuterDiamondPolyWhenInnerDiamondUsesGrLine() {
    // Outer diamond gr_poly area = 5000 mm^2; inner diamond gr_line area = 4050 mm^2
    // (its bounding box would be 8100 mm^2, larger than the outer polygon's true area).
    List<Slot> slots =
        KiCadBoardCutouts.parse(
            "(kicad_pcb (version 20240108)\n"
                + " (gr_poly (pts (xy 0 50) (xy 50 0) (xy 100 50) (xy 50 100))"
                + " (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 50 5) (end 95 50) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 95 50) (end 50 95) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 50 95) (end 5 50) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 5 50) (end 50 5) (layer \"Edge.Cuts\")))");

    assertEquals(0, slots.size());
  }

  @Test
  void retainsSlotWhenOuterOutlineMixesGrLineAndGrArc() {
    List<Slot> slots =
        KiCadBoardCutouts.parse(
            "(kicad_pcb (version 20240108)\n"
                + " (gr_line (start 10 0) (end 90 0) (layer \"Edge.Cuts\"))\n"
                + " (gr_arc (start 90 0) (mid 97 3) (end 100 10) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 100 10) (end 100 90) (layer \"Edge.Cuts\"))\n"
                + " (gr_arc (start 100 90) (mid 97 97) (end 90 100) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 90 100) (end 10 100) (layer \"Edge.Cuts\"))\n"
                + " (gr_arc (start 10 100) (mid 3 97) (end 0 90) (layer \"Edge.Cuts\"))\n"
                + " (gr_line (start 0 90) (end 0 10) (layer \"Edge.Cuts\"))\n"
                + " (gr_arc (start 0 10) (mid 3 3) (end 10 0) (layer \"Edge.Cuts\"))\n"
                + " (gr_rect (start 40 20) (end 42 80) (layer \"Edge.Cuts\")))");

    assertEquals(1, slots.size());
    assertEquals(40000.0, slots.getFirst().x()[0], 1e-6);
  }
}
