package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RfLineCalculatorTest {

  @Test
  void tableCurrentsAndPeakVoltages() {
    assertLine(1400.0, 100.0, 1.0, 3.74, 529.0);
    assertLine(1400.0, 100.0, 3.0, 5.61, 794.0);
    assertLine(1400.0, 50.0, 1.0, 5.29, 374.0);
    assertLine(1400.0, 50.0, 2.0, 7.06, 499.0);
  }

  @Test
  void missingSwrAssumesAMatchedLoad() {
    RfLineCalculator.Result result =
        RfLineCalculator.calculate("ANT", new RfNetSpec(null, 50.0, null, 1400.0, null, null));
    assertTrue(result.matchedLoadAssumed());
    assertEquals(1.0, result.swrUsed(), 1e-9);
    assertTrue(result.warnings().stream().anyMatch(text -> text.contains("matched load")));
  }

  @Test
  void enteredCurrentWinsAndWarnsWhenLower() {
    RfLineCalculator.Result result =
        RfLineCalculator.calculate("ANT", new RfNetSpec(null, 100.0, 1.0, 1400.0, 1.0, null));
    assertEquals(1.0, result.currentAmpere(), 1e-9);
    assertTrue(
        result.warnings().stream()
            .anyMatch(text -> text.contains("1.000 A") && text.contains("3.742 A")));
  }

  @Test
  void enteredVoltageWinsAndWarnsWhenLower() {
    RfLineCalculator.Result result =
        RfLineCalculator.calculate("ANT", new RfNetSpec(null, 100.0, null, 1400.0, 1.0, 100.0));
    assertEquals(100.0, result.peakVoltageVolt(), 1e-9);
    assertTrue(
        result.warnings().stream()
            .anyMatch(text -> text.contains("100.000 V") && text.contains("529.")));
  }

  @Test
  void enteredCurrentWithoutPowerCalculatesVoltageWithoutApplyingSwrAgain() {
    RfLineCalculator.Result result =
        RfLineCalculator.calculate("ANT", new RfNetSpec(null, 50.0, 2.0, null, 3.0, null));
    assertEquals(2.0, result.currentAmpere(), 1e-9);
    assertEquals(Math.sqrt(2.0) * 2.0 * 50.0, result.peakVoltageVolt(), 1e-6);
    assertTrue(result.voltageCalculated());
  }

  private static void assertLine(
      double power, double impedance, double swr, double current, double voltage) {
    RfLineCalculator.Result result =
        RfLineCalculator.calculate("ANT", new RfNetSpec(null, impedance, null, power, swr, null));
    assertEquals(current, result.currentAmpere(), 0.01);
    assertEquals(voltage, result.peakVoltageVolt(), 1.0);
  }
}
