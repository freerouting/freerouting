package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ImpedanceSolverTest {

  @Test
  void solvesNinetyOhmUsbPairWithinTwoOhmsOnFourLayerFr4() {
    ImpedanceSolver.SolvedGeometry solved =
        ImpedanceSolver.solveEdgeCoupledDiffPair(90.0, StackupProfile.FOUR_LAYER_FR4, 100.0, 100.0);

    assertFalse(solved.clampedToDrc());
    assertTrue(solved.traceWidthUm() >= 100.0);
    assertTrue(solved.coupledGapUm() >= 100.0);
    assertEquals(90.0, solved.achievedOhms(), 2.0);
  }

  @Test
  void clampsToDrcFloorWhenFourLayerStackupCannotHitHighDiffImpedance() {
    ImpedanceSolver.SolvedGeometry solved =
        ImpedanceSolver.solveEdgeCoupledDiffPair(
            120.0, StackupProfile.FOUR_LAYER_FR4, 250.0, 200.0);

    assertTrue(solved.clampedToDrc());
    assertEquals(250.0, solved.traceWidthUm(), 1e-6);
    assertTrue(solved.coupledGapUm() >= 200.0);
  }

  @Test
  void solvesFiftyOhmSingleEndedMicrostrip() {
    ImpedanceSolver.SolvedGeometry solved =
        ImpedanceSolver.solveSingleEnded(50.0, StackupProfile.FOUR_LAYER_FR4, 100.0);

    assertFalse(solved.clampedToDrc());
    assertEquals(50.0, solved.achievedOhms(), 1.5);
  }

  @Test
  void preservesDrcFloorGapOnThinSixLayerDielectric() {
    ImpedanceSolver.SolvedGeometry solved =
        ImpedanceSolver.solveEdgeCoupledDiffPair(
            120.0, StackupProfile.SIX_LAYER_HIGH_SPEED, 150.0, 300.0);

    assertTrue(solved.coupledGapUm() >= 300.0);
  }
}
