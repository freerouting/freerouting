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

  @Test
  void twoLayerFr4SingleEndedWidthsMatchPublishedHammerstadRange() {
    StackupProfile stackup = new StackupProfile("test FR-4", 1600.0, 4.4, 35.0);

    ImpedanceSolver.SolvedGeometry fifty = ImpedanceSolver.solveSingleEnded(50.0, stackup, 25.0);
    // Independent Hammerstad-Jensen widths: 3.001 mm, 1.554 mm, 0.644 mm, 8.311 mm.
    // The current solver stays within 2 percent of those published-form values.
    assertEquals(3000.0, fifty.traceWidthUm(), 80.0);
    assertEquals(50.0, fifty.achievedOhms(), 1.0);
    ImpedanceSolver.SolvedGeometry seventy = ImpedanceSolver.solveSingleEnded(70.7, stackup, 25.0);
    assertEquals(1530.0, seventy.traceWidthUm(), 50.0);
    assertEquals(70.7, seventy.achievedOhms(), 1.0);
    ImpedanceSolver.SolvedGeometry hundred = ImpedanceSolver.solveSingleEnded(100.0, stackup, 25.0);
    assertEquals(630.0, hundred.traceWidthUm(), 40.0);
    assertEquals(100.0, hundred.achievedOhms(), 1.0);
    ImpedanceSolver.SolvedGeometry twentyFive =
        ImpedanceSolver.solveSingleEnded(25.0, stackup, 25.0);
    if (twentyFive.targetReachable()) {
      assertEquals(25.0, twentyFive.achievedOhms(), 1.0);
      assertTrue(twentyFive.traceWidthUm() > 5000.0);
    } else {
      assertTrue(twentyFive.achievedOhms() > 25.0);
      assertFalse(twentyFive.clampedToDrc());
    }
  }

  @Test
  void unreachableLowImpedanceIsReportedWithoutCallingItDrcClamping() {
    StackupProfile thin = new StackupProfile("thin", 50.0, 4.4, 35.0);
    ImpedanceSolver.SolvedGeometry solved = ImpedanceSolver.solveSingleEnded(5.0, thin, 25.0);

    assertFalse(solved.targetReachable());
    assertFalse(solved.clampedToDrc());
    assertTrue(solved.achievedOhms() > 5.0);
    assertEquals(ImpedanceSolver.MAX_WIDTH_OVER_HEIGHT * 50.0, solved.traceWidthUm(), 1e-6);
  }
}
