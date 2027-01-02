package app.freerouting.io.kicad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import org.junit.jupiter.api.Test;

class KiCadBoardStackupTest {

  @Test
  void parsesFourLayerStackupAndAppliesZPositionsToLayerStructure() {
    String pcb =
        """
        (kicad_pcb (version 20240108)
          (setup
            (stackup
              (layer "F.SilkS" (type "Top Silk Screen"))
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "prepreg") (thickness 0.2) (material "FR4") (epsilon_r 4.5) (loss_tangent 0.02))
              (layer "In1.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 2" (type "core") (thickness 1.065) (material "FR4") (epsilon_r 4.6) (loss_tangent 0.02))
              (layer "In2.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 3" (type "prepreg") (thickness 0.2) (material "FR4") (epsilon_r 4.5) (loss_tangent 0.02))
              (layer "B.Cu" (type "copper") (thickness 0.035))
              (copper_finish "None")
            )
          )
        )
        """;

    KiCadBoardStackup stackup = KiCadBoardStackup.parse(pcb, "four_layer.kicad_pcb");
    assertTrue(stackup.isPresent());
    assertEquals(4, stackup.copperLayers().size());
    assertEquals(3, stackup.dielectricLayers().size());
    assertEquals(0.0, stackup.zMmForLayer("F.Cu"), 1e-6);
    assertEquals(0.235, stackup.zMmForLayer("In1.Cu"), 1e-6);
    assertEquals(1.335, stackup.zMmForLayer("In2.Cu"), 1e-6);
    assertEquals(1.570, stackup.zMmForLayer("B.Cu"), 1e-6);
    assertEquals(1.605, stackup.totalThicknessMm(), 1e-6);
    assertEquals(4.5, stackup.dielectricLayers().get(0).epsilonR(), 1e-6);
    assertEquals(0.02, stackup.dielectricLayers().get(0).lossTangent(), 1e-6);
    assertNull(stackup.zMmForLayer("In9.Cu"));

    LayerStructure raw =
        new LayerStructure(
            new Layer[] {
              new Layer("F.Cu", true),
              new Layer("In1.Cu", false),
              new Layer("In2.Cu", false),
              new Layer("B.Cu", true),
            });
    assertEquals(0.0, raw.viaLengthMm(0, 3), 1e-6);

    LayerStructure enriched = raw.withLayerZPositions(stackup.layerZPositionsMm());
    assertEquals(1.570, enriched.viaLengthMm(0, 3), 1e-6);
    assertEquals(0.235, enriched.viaLengthMm(0, 1), 1e-6);

    int applied = raw.applyLayerZPositions(stackup.layerZPositionsMm());
    assertEquals(4, applied);
    assertEquals(1.570, raw.viaLengthMm(0, 3), 1e-6);
    assertEquals(0, raw.applyLayerZPositions(stackup.layerZPositionsMm()));
  }

  @Test
  void matchesStackupThroughKiCadUserLayerNames() {
    String pcb =
        """
        (kicad_pcb (version 20240108)
          (layers
            (0 "F.Cu" signal "Top")
            (4 "In1.Cu" signal "GND plane")
            (6 "In2.Cu" signal "Power plane")
            (2 "B.Cu" signal "Bottom")
          )
          (setup
            (stackup
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "prepreg") (thickness 0.2104) (material "FR4") (epsilon_r 4.3))
              (layer "In1.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 2" (type "core") (thickness 1.065) (material "FR4") (epsilon_r 4.3))
              (layer "In2.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 3" (type "prepreg") (thickness 0.2104) (material "FR4") (epsilon_r 4.3))
              (layer "B.Cu" (type "copper") (thickness 0.035))
            )
          )
        )
        """;
    KiCadBoardStackup stackup = KiCadBoardStackup.parse(pcb, "renamed.kicad_pcb");
    String[] boardNames = {"Top", "GND plane", "Power plane", "Bottom"};
    assertEquals(
        stackup.zMmForLayer("F.Cu"), stackup.layerZPositionsForBoard(boardNames).get("Top"), 1e-6);
    assertEquals(
        stackup.zMmForLayer("B.Cu"),
        stackup.layerZPositionsForBoard(boardNames).get("Bottom"),
        1e-6);
    assertEquals("Top", stackup.toPhysicalStackupForBoard(boardNames).copperLayers().get(0).name());
    assertEquals(
        "Bottom", stackup.toPhysicalStackupForBoard(boardNames).copperLayers().get(3).name());
    assertNotNull(stackup.toPhysicalStackupForBoard(boardNames).profileForLayer("Top").profile());
  }

  @Test
  void parsesDielectricSublayersAndUsesTheirTotalThicknessForZ() {
    String pcb =
        """
        (kicad_pcb (version 20240108)
          (setup
            (stackup
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "core") (thickness 0.1) (material "Rogers4350B")
                (epsilon_r 3.66) (loss_tangent 0.0037)
                addsublayer (thickness 0.2) (material "FR4") (epsilon_r 4.5) (loss_tangent 0.02))
              (layer "B.Cu" (type "copper") (thickness 0.035))
            )
          )
        )
        """;

    KiCadBoardStackup stackup = KiCadBoardStackup.parse(pcb, "sublayers.kicad_pcb");
    assertTrue(stackup.isPresent());
    assertEquals(1, stackup.dielectricLayers().size());
    KiCadBoardStackup.DielectricLayerEntry dielectric = stackup.dielectricLayers().get(0);
    assertEquals(2, dielectric.sublayers().size());
    assertEquals(0.1, dielectric.sublayers().get(0).thicknessMm(), 1e-9);
    assertEquals(3.66, dielectric.sublayers().get(0).epsilonR(), 1e-9);
    assertEquals(0.2, dielectric.sublayers().get(1).thicknessMm(), 1e-9);
    assertEquals(4.5, dielectric.sublayers().get(1).epsilonR(), 1e-9);
    assertEquals(0.3, dielectric.thicknessMm(), 1e-9);
    assertEquals(0.335, stackup.zMmForLayer("B.Cu"), 1e-6);

    var physical = stackup.toPhysicalStackup();
    var profile = physical.profileForLayer("F.Cu");
    assertEquals(app.freerouting.rules.BoardPhysicalStackup.LineKind.MICROSTRIP, profile.kind());
    assertEquals(300.0, profile.profile().dielectricHeightUm(), 1e-6);
    assertEquals(4.180203, profile.profile().er(), 1e-5);
  }

  @Test
  void returnsEmptyStackupWhenMissingOrMalformed() {
    KiCadBoardStackup missing =
        KiCadBoardStackup.parse("(kicad_pcb (setup (pad_to_mask_clearance 0)))", "none.kicad_pcb");
    assertFalse(missing.isPresent());
    assertTrue(missing.copperLayers().isEmpty());
    assertTrue(missing.dielectricLayers().isEmpty());
    assertEquals(0.0, missing.totalThicknessMm(), 1e-9);

    KiCadBoardStackup empty = KiCadBoardStackup.parse("", "empty.kicad_pcb");
    assertNotNull(empty);
    assertFalse(empty.isPresent());
  }

  @Test
  void appliesStackupZPositionsThroughHeadlessBoardManager() {
    String pcb =
        """
        (kicad_pcb (version 20240108)
          (setup
            (stackup
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "core") (thickness 1.53) (material "FR4") (epsilon_r 4.5))
              (layer "B.Cu" (type "copper") (thickness 0.035))
            )
          )
        )
        """;
    app.freerouting.core.RoutingJob job = new app.freerouting.core.RoutingJob();
    job.kicadBoardStackup = KiCadBoardStackup.parse(pcb, "two_layer.kicad_pcb");

    LayerStructure ls =
        new LayerStructure(new Layer[] {new Layer("F.Cu", true), new Layer("B.Cu", true)});
    app.freerouting.rules.BoardRules rules =
        new app.freerouting.rules.BoardRules(
            ls, app.freerouting.rules.ClearanceMatrix.getDefaultInstance(ls, 100));
    app.freerouting.board.state.Communication comm =
        new app.freerouting.board.state.Communication(
            app.freerouting.board.model.structure.Unit.MM,
            1000,
            new app.freerouting.board.state.Communication.SpecctraParserInfo(
                "\"", null, null, null, null, false),
            new app.freerouting.io.CoordinateTransform(1000, 0, 0),
            new app.freerouting.board.actions.ItemIdGenerator(),
            new app.freerouting.board.state.BoardObserverAdaptor());
    app.freerouting.management.HeadlessBoardManager manager =
        new app.freerouting.management.HeadlessBoardManager(job);
    manager.createBoard(
        new app.freerouting.geometry.planar.IntBox(0, 0, 10000, 10000),
        ls,
        new app.freerouting.geometry.planar.PolylineShape[0],
        null,
        rules,
        comm);
    assertEquals(0.0, manager.getRoutingBoard().layerStructure.viaLengthMm(0, 1), 1e-6);

    manager.applyKiCadBoardStackup();
    assertEquals(1.565, manager.getRoutingBoard().layerStructure.viaLengthMm(0, 1), 1e-6);
  }
}
