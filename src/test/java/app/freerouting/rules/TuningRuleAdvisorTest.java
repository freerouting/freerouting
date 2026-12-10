package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import org.junit.jupiter.api.Test;

class TuningRuleAdvisorTest {

  private static RoutingBoard createBoard() {
    Layer[] layers = {
      new Layer("F.Cu", true, 0.0),
      new Layer("In1.Cu", false, 0.2),
      new Layer("In2.Cu", false, 1.4),
      new Layer("B.Cu", true, 1.6)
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
  void impedanceOverrideCreatesDedicatedPairNetClassAndPropagatesMeanderSpacing() {
    RoutingBoard board = createBoard();
    Net usbP = board.rules.nets.add("USB_P", 1, false);
    Net usbN = board.rules.nets.add("USB_N", 1, false);
    Net reset = board.rules.nets.add("RESET", 1, false);

    NetClass defaultClass = board.rules.getDefaultNetClass();
    int origDefaultHw = defaultClass.getTraceHalfWidth(0);

    DifferentialPair usb = new DifferentialPair(usbP, usbN, "USB");
    board.rules.differentialPairs.add(usb);

    TuningRuleAdvisor.applyPairOverride(
        board.rules, board.communication, usb, StackupProfile.FOUR_LAYER_FR4, 90.0, 160.0, 500.0);

    assertNotSame(defaultClass, usbP.getNetClass());
    assertEquals(usbP.getNetClass(), usbN.getNetClass());
    assertEquals(defaultClass, reset.getNetClass());
    assertEquals(origDefaultHw, defaultClass.getTraceHalfWidth(0));

    DifferentialPair updated = board.rules.differentialPairs.get("USB");
    assertTrue(updated.hasCoupledSpacing());
    assertTrue(
        usbP.getExplicitMeanderConstraint() != null
            && usbP.getExplicitMeanderConstraint().hasSpacing());
  }

  @Test
  void suppressedRemovedPairIsNotResurrectedByDetection() {
    RoutingBoard board = createBoard();
    Net p = board.rules.nets.add("AUX_P", 1, false);
    Net n = board.rules.nets.add("AUX_N", 1, false);
    DifferentialPair aux = new DifferentialPair(p, n, "AUX");
    board.rules.differentialPairs.add(aux);
    board.rules.differentialPairs.remove(aux);

    assertTrue(TuningRuleAdvisor.detectMissingPairs(board.rules).isEmpty());
  }

  @Test
  void detectsImpossibleMinGreaterThanMaxConstraint() {
    RoutingBoard board = createBoard();
    Net clk = board.rules.nets.add("CLK", 1, false);
    TuningRuleAdvisor.LengthAdvice advice =
        TuningRuleAdvisor.evaluateNetLength(
            board.rules, board.communication, clk, null, 50000.0, 10000.0);

    assertEquals(TuningRuleAdvisor.FeasibilityStatus.IMPOSSIBLE_LENGTH, advice.status());
  }
}
