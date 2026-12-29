package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;

import app.freerouting.rules.RfMeasuredGeometry;
import org.junit.jupiter.api.Test;

/** Reads pad positions from a small KiCad board fragment. */
class KiCadRfGeometryReaderTest {

  @Test
  void rotatedFootprintPadUsesBoardCoordinates() {
    String text =
        """
        (kicad_pcb
          (net 1 "RF")
          (footprint "C"
            (layer "F.Cu")
            (at 134.35 92.45 90)
            (property "Reference" "C1")
            (pad "1" smd rect (at -0.7875 0 90) (size 0.875 0.95) (net 1 "RF"))
          )
          (segment (start 0 0) (end 1 0) (width 0.3) (layer "F.Cu") (net 1))
        )
        """;
    RfMeasuredGeometry.Board board = KiCadRfGeometryReader.parse(text);
    assertEquals(1, board.pads().size());
    assertEquals(134.35, board.pads().get(0).xMm(), 1.0e-9);
    assertEquals(93.2375, board.pads().get(0).yMm(), 1.0e-9);
    assertEquals("RF", board.tracks().get(0).net());
  }

  @Test
  void lockedStackupThicknessIsReadFromTheBoard() {
    String text =
        """
        (kicad_pcb
          (setup
            (stackup
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "core") (thickness 0.1164 locked) (epsilon_r 4.16))
              (layer "In1.Cu" (type "copper") (thickness 0.035))
            )
          )
        )
        """;
    RfMeasuredGeometry.Board board = KiCadRfGeometryReader.parse(text);
    assertEquals(0.1164, board.stackup().dielectricHeightMm(), 1.0e-12);
    assertEquals(4.16, board.stackup().epsilonR(), 1.0e-12);
    assertEquals(0.035, board.stackup().copperThicknessMm(), 1.0e-12);
  }
}
