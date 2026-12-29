package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import org.junit.jupiter.api.Test;

/**
 * KiCad 6 and later keep the fixed copper name in the board file and the name the user gave in the
 * layer table. The Specctra design uses the user name.
 */
class KiCadUserLayerNamesTest {

  private static final String RENAMED_BOARD =
      """
      (kicad_pcb (version 20240108)
        (layers
          (0 "F.Cu" signal "Top")
          (1 "In1.Cu" signal "Inner1")
          (31 "B.Cu" signal "Bottom"))
        (setup
          (stackup
            (layer "F.Cu" (type "copper") (thickness 0.035))
            (layer "dielectric 1" (type "core") (thickness 1.0) (material "FR4") (epsilon_r 4.5))
            (layer "In1.Cu" (type "copper") (thickness 0.035))
            (layer "dielectric 2" (type "core") (thickness 1.0) (material "FR4") (epsilon_r 4.5))
            (layer "B.Cu" (type "copper") (thickness 0.035))))
        (footprint "R" (layer "F.Cu") (at 10 10)
          (pad "1" smd rect (at 0 0) (size 1 1) (layers "F.Cu") (net "GND"))
          (pad "2" thru_hole circle (at 2 0) (size 1.6 1.6) (drill 0.8) (layers "*.Cu") (net "GND")))
        (gr_line (start 0 0) (end 4 0) (stroke (width 0.2) (type solid)) (layer "F.Cu"))
        (zone (net "GND") (layer "F.Cu") (hatch edge 0.5)
          (connect_pads (clearance 0.4)) (min_thickness 0.2)
          (fill yes)
          (polygon (pts (xy 0 0) (xy 20 0) (xy 20 10) (xy 0 10)))))
      """;

  @Test
  void appliesRenamedLayersToZonesPadsAndStackupHeights() {
    KiCadBoardZones zones = KiCadBoardZones.parse(RENAMED_BOARD, "renamed.kicad_pcb");
    assertEquals(1, zones.zones().size());
    assertTrue(zones.zones().getFirst().isOnLayer("Top"));
    assertTrue(zones.pads().get(0).isOnLayer("Top"));
    assertTrue(zones.pads().get(1).isOnLayer("Inner1"));

    KiCadBoardStackup stackup = KiCadBoardStackup.parse(RENAMED_BOARD, "renamed.kicad_pcb");
    LayerStructure layers =
        new LayerStructure(
            new Layer[] {
              new Layer("Top", true), new Layer("Inner1", false), new Layer("Bottom", true),
            });
    int applied = layers.applyLayerZPositions(stackup.layerZPositionsMm());
    assertEquals(3, applied);
    assertNotNull(stackup.zMmForLayer("F.Cu"));
    assertEquals(layers.viaLengthMm(0, 2), 2.07, 1e-6);

    KiCadBoardDrawings drawings = KiCadBoardDrawings.parse(RENAMED_BOARD, "renamed.kicad_pcb");
    assertEquals(1, drawings.netlessCopper().size());
    assertEquals("Top", drawings.layerNames().boardName("F.Cu"));
    assertEquals("F.Cu", drawings.layerNames().canonicalName("Top"));
  }

  @Test
  void acceptsUserLayerNameWrittenOnTheZoneAndThePad() {
    String board =
        RENAMED_BOARD
            .replace("(layer \"F.Cu\")", "(layer \"Top\")")
            .replace("(layers \"F.Cu\")", "(layers \"Top\")");
    KiCadBoardZones zones = KiCadBoardZones.parse(board, "user-names.kicad_pcb");
    assertTrue(zones.zones().getFirst().isOnLayer("Top"));
    assertTrue(zones.pads().getFirst().isOnLayer("Top"));
    assertTrue(zones.zones().getFirst().isOnLayer("F.Cu"));
  }
}
