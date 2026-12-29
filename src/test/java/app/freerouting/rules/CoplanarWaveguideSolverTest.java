package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

class CoplanarWaveguideSolverTest {

  private static final double COPPER_UM = 35.0;

  @Test
  void matchesTheFieldCalculationWithinThreePercent() {
    double[][] rows = {
      {356, 250, 210.4, 4.3, 48.9},
      {400, 250, 210.4, 4.3, 46.0},
      {3004, 250, 1600, 4.4, 35.8},
      {3004, 500, 1600, 4.4, 40.8},
      {3004, 1000, 1600, 4.4, 45.4},
      {3004, 3200, 1600, 4.4, 49.4},
      {634, 250, 1600, 4.4, 61.9},
      {634, 1000, 1600, 4.4, 88.6},
      {634, 3200, 1600, 4.4, 99.8},
      {1054, 250, 508, 3.66, 43.6},
    };
    for (double[] row : rows) {
      OptionalDouble z =
          CoplanarWaveguideSolver.impedanceOhm(row[0], row[1], row[2], row[3], COPPER_UM);
      assertTrue(z.isPresent(), "impedance should be calculated for w=" + row[0]);
      double error = Math.abs(z.getAsDouble() - row[4]) / row[4];
      assertTrue(
          error <= 0.03,
          "w="
              + row[0]
              + " g="
              + row[1]
              + " calculated "
              + z.getAsDouble()
              + " ohm, reference "
              + row[4]
              + " ohm");
    }
  }

  @Test
  void solvesTheExpectedWidthsWithinFivePercent() {
    double[][] rows = {
      {50, 250, 210.4, 4.3, 341},
      {50, 250, 1600, 4.4, 1250},
      {50, 500, 1600, 4.4, 1950},
      {50, 1000, 1600, 4.4, 2510},
      {100, 1000, 1600, 4.4, 430},
    };
    for (double[] row : rows) {
      OptionalDouble width =
          CoplanarWaveguideSolver.widthForImpedance(
              row[0], row[1], row[2], row[3], COPPER_UM, 25.0, 20000.0);
      assertTrue(width.isPresent(), "width should be solved for gap " + row[1]);
      double error = Math.abs(width.getAsDouble() - row[4]) / row[4];
      assertTrue(
          error <= 0.05,
          "target "
              + row[0]
              + " gap "
              + row[1]
              + " width "
              + width.getAsDouble()
              + " um, expected "
              + row[4]
              + " um");
      OptionalDouble z =
          CoplanarWaveguideSolver.impedanceOhm(
              width.getAsDouble(), row[1], row[2], row[3], COPPER_UM);
      assertEquals(row[0], z.orElseThrow(), 0.05);
    }
  }

  @Test
  void rejectsAGapThatTheThicknessCorrectionCloses() {
    OptionalDouble z = CoplanarWaveguideSolver.impedanceOhm(356, 10, 210.4, 4.3, COPPER_UM);
    assertTrue(z.isEmpty());
  }

  @Test
  void wideGapDoesNotExceedTheMicrostripImpedance() {
    double microstrip = CoplanarWaveguideSolver.microstripImpedance(634, 1600, 4.4, COPPER_UM);
    OptionalDouble z = CoplanarWaveguideSolver.impedanceOhm(634, 3200, 1600, 4.4, COPPER_UM);
    assertTrue(z.isPresent());
    assertTrue(z.getAsDouble() <= microstrip + 1.0e-9);
  }
}
