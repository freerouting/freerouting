package app.freerouting.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.kicad.KiCadBoardStackup;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.StackupProfile;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class BoardSettingsApplierStackupTest {

  private static RoutingBoard createBoardWithoutZ() {
    Layer[] layers = {
      new Layer("F.Cu", true),
      new Layer("In1.Cu", false),
      new Layer("In2.Cu", false),
      new Layer("B.Cu", true)
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 1500);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    boardRules.createDefaultNetClass();
    return new RoutingBoard(
        new IntBox(0, 0, 2000000, 2000000),
        layerStructure,
        new PolylineShape[] {TileShape.getInstance(0, 0, 2000000, 2000000)},
        1,
        boardRules,
        new Communication());
  }

  @Test
  void stackupIsAppliedBeforeImpedanceResolution() {
    RoutingBoard board = createBoardWithoutZ();
    RoutingJob job = new RoutingJob();
    job.kicadBoardStackup =
        KiCadBoardStackup.parse(
            """
            (kicad_pcb (setup (stackup
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "prepreg") (thickness 0.18)
                (material "FR4") (epsilon_r 4.1) (loss_tangent 0.02))
              (layer "In1.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 2" (type "core") (thickness 1.0)
                (material "FR4") (epsilon_r 4.5) (loss_tangent 0.02))
              (layer "In2.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 3" (type "prepreg") (thickness 0.18)
                (material "FR4") (epsilon_r 4.1) (loss_tangent 0.02))
              (layer "B.Cu" (type "copper") (thickness 0.035))
            )))
            """,
            "board.kicad_pcb");

    new BoardSettingsApplier().applyPhysicalStackup(board, job);
    assertNotNull(board.rules.getPhysicalStackup());
    assertEquals(0.0, board.layerStructure.layers[0].zMm, 1e-6);
    assertEquals(0.215, board.layerStructure.layers[1].zMm, 1e-6);

    StackupProfile fromBoard = BoardSettingsApplier.resolveStackupProfile("auto", board);
    assertEquals(180.0, fromBoard.dielectricHeightUm(), 1e-6);
    assertEquals(4.1, fromBoard.er(), 1e-6);

    StackupProfile preset = BoardSettingsApplier.resolveStackupProfile("4layer", board);
    assertEquals(StackupProfile.FOUR_LAYER_FR4.dielectricHeightUm(), preset.dielectricHeightUm());
  }

  @Test
  void missingOrPartialStackupFallsBackWithoutException() {
    RoutingBoard board = createBoardWithoutZ();
    FRLogger.getLogEntries().clear();
    StackupProfile inferred = BoardSettingsApplier.resolveStackupProfile("auto", board);
    assertNotNull(inferred);
    assertEquals(4.4, inferred.er(), 1e-9);
    assertTrue(
        Arrays.stream(FRLogger.getLogEntries().get())
            .anyMatch(
                entry ->
                    entry.contains("Impedance calculation assumes") && entry.contains("er=4.40")));

    RoutingJob job = new RoutingJob();
    job.kicadBoardStackup =
        KiCadBoardStackup.parse(
            """
            (kicad_pcb (setup (stackup
              (layer "F.Cu" (type "copper") (thickness 0.035))
              (layer "dielectric 1" (type "core") (material "FR4"))
              (layer "B.Cu" (type "copper") (thickness 0.035))
            )))
            """,
            "partial.kicad_pcb");
    new BoardSettingsApplier().applyPhysicalStackup(board, job);
    FRLogger.getLogEntries().clear();
    StackupProfile fallback = BoardSettingsApplier.resolveStackupProfile("auto", board);
    assertNotNull(fallback);
    assertNull(board.rules.getPhysicalStackup().profileForLayer("F.Cu").profile());
    assertTrue(
        Arrays.stream(FRLogger.getLogEntries().get())
            .anyMatch(entry -> entry.contains("falling back to inferred default")));
  }
}
