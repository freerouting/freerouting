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
}
