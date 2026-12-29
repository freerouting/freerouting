package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.core.facade.HeadlessRoutingSession;
import java.nio.charset.StandardCharsets;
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
    assertNotNull(stackup.zMmForLayer("Top"));
    assertEquals(2.07, layers.viaLengthMm(0, 2), 1e-6);

    KiCadBoardDrawings drawings = KiCadBoardDrawings.parse(RENAMED_BOARD, "renamed.kicad_pcb");
    assertEquals(1, drawings.netlessCopper().size());
  }

  @Test
  void fixedLayerNameWinsWhenAnotherLayerUsesThatName() {
    String board =
        """
        (kicad_pcb (version 20240108)
          (layers
            (0 "F.Cu" signal)
            (1 "In1.Cu" signal "B.Cu")
            (31 "B.Cu" signal "Bottom"))
          (setup
            (stackup
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "core") (thickness 1.0) (material "FR4") (epsilon_r 4.5))
              (layer "In1.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 2" (type "core") (thickness 1.0) (material "FR4") (epsilon_r 4.5))
              (layer "B.Cu" (type "copper") (thickness 0.035))))
          (zone (net "GND") (layer "B.Cu") (hatch edge 0.5)
            (connect_pads (clearance 0.4)) (min_thickness 0.2)
            (fill yes)
            (polygon (pts (xy 0 0) (xy 20 0) (xy 20 10) (xy 0 10))))
          (zone (net "GND") (layer "In1.Cu") (hatch edge 0.5)
            (connect_pads (clearance 0.4)) (min_thickness 0.2)
            (fill yes)
            (polygon (pts (xy 0 0) (xy 8 0) (xy 8 4) (xy 0 4)))))
        """;
    KiCadLayerNames names = KiCadLayerNames.parse(board);
    assertEquals("Bottom", names.boardName("B.Cu"));
    assertEquals("B.Cu", names.boardName("In1.Cu"));
    assertEquals("Bottom", names.boardName("Bottom"));
    assertEquals("B.Cu", names.canonicalName("B.Cu"));
    assertEquals("In1.Cu", names.canonicalName("In1.Cu"));

    KiCadBoardZones zones = KiCadBoardZones.parse(board, "collision.kicad_pcb");
    assertEquals(2, zones.zones().size());
    assertTrue(zones.zones().get(0).isOnLayer("Bottom"));
    assertTrue(!zones.zones().get(0).isOnLayer("B.Cu"));
    assertTrue(zones.zones().get(1).isOnLayer("B.Cu"));
    assertTrue(zones.zones().get(1).isOnLayer("In1.Cu"));

    KiCadBoardStackup stackup = KiCadBoardStackup.parse(board, "collision.kicad_pcb");
    assertNotNull(stackup.zMmForLayer("Bottom"));
    assertNotNull(stackup.zMmForLayer("B.Cu"));
    assertEquals(stackup.zMmForLayer("In1.Cu"), stackup.zMmForLayer("B.Cu"));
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

  @Test
  void appliesRenamedLayersToDrawingsStackupAndRuleLayerConditions() throws Exception {
    String dsn =
        """
        (pcb renamed.dsn
          (parser
            (string_quote ")
            (space_in_quoted_tokens on)
          )
          (resolution um 10)
          (unit um)
          (structure
            (layer Top
              (type signal)
              (property
                (index 0)
              )
            )
            (layer Inner1
              (type signal)
              (property
                (index 1)
              )
            )
            (layer Bottom
              (type signal)
              (property
                (index 2)
              )
            )
            (boundary
              (path pcb 0  0 0  20000 0  20000 -10000  0 -10000  0 0)
            )
            (rule
              (width 200)
              (clearance 200)
            )
          )
          (placement)
          (library)
          (network
            (net GND
              (pins)
            )
          )
        )
        """;
    String dru =
        """
        (version 1)
        (rule "top_clearance" (layer "F.Cu") (constraint clearance (min 1mm)))
        """;

    HeadlessRoutingSession session =
        HeadlessRoutingSession.builder()
            .designBytes(dsn.getBytes(StandardCharsets.UTF_8))
            .designName("renamed.dsn")
            .kicadBoardContent(RENAMED_BOARD)
            .kicadBoardName("renamed.kicad_pcb")
            .kicadDesignRulesContent(dru)
            .kicadDesignRulesName("renamed.kicad_dru")
            .prepare();

    RoutingBoard board = session.board();
    assertEquals(2.07, board.layerStructure.viaLengthMm(0, 2), 1e-6);

    int topObstacles = 0;
    for (Item item : board.getItems()) {
      if (item instanceof ObstacleArea area && area.getLayer() == 0) {
        topObstacles++;
      }
    }
    assertTrue(topObstacles > 0, "the copper drawing written as F.Cu must land on Top");

    int clearanceClass = board.rules.getDefaultNetClass().getTraceClearanceClass();
    int topClearance =
        board.rules.clearanceMatrix.getValue(clearanceClass, clearanceClass, 0, false);
    int innerClearance =
        board.rules.clearanceMatrix.getValue(clearanceClass, clearanceClass, 1, false);
    assertTrue(
        topClearance > innerClearance,
        "a .kicad_dru rule on F.Cu must apply to the renamed layer Top");
  }
}
