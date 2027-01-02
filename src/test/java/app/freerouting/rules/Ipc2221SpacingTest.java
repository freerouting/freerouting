package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class Ipc2221SpacingTest {

  @Test
  void tableSpacingsForTheReferenceVoltages() {
    assertSpacing(529.15, 2.65, 0.89, 0.32);
    assertSpacing(793.7, 3.97, 1.70, 0.98);
    assertSpacing(374.2, 2.5, 0.8, 0.25);
    assertSpacing(498.9, 2.5, 0.8, 0.25);
  }

  @Test
  void twoNetsAt529VUseTheSum() {
    double spacing =
        Ipc2221Spacing.spacingMm(529.15 + 529.15, false, Ipc2221Spacing.OuterCoating.NONE);
    assertEquals(5.29, spacing, 0.02);
  }

  @Test
  void exactLimitsAndTheNextHigherRow() {
    assertEquals(
        2.5, Ipc2221Spacing.spacingMm(500.0, false, Ipc2221Spacing.OuterCoating.NONE), 1e-9);
    assertEquals(
        2.5 + 0.005 * 0.1,
        Ipc2221Spacing.spacingMm(500.1, false, Ipc2221Spacing.OuterCoating.NONE),
        1e-9);
    assertEquals(
        0.1, Ipc2221Spacing.spacingMm(30.0, false, Ipc2221Spacing.OuterCoating.NONE), 1e-9);
    assertEquals(
        0.6, Ipc2221Spacing.spacingMm(30.1, false, Ipc2221Spacing.OuterCoating.NONE), 1e-9);
    assertEquals(
        1.25, Ipc2221Spacing.spacingMm(300.0, false, Ipc2221Spacing.OuterCoating.NONE), 1e-9);
    assertEquals(
        0.25, Ipc2221Spacing.spacingMm(500.0, true, Ipc2221Spacing.OuterCoating.NONE), 1e-9);
    assertEquals(
        0.8, Ipc2221Spacing.spacingMm(500.0, false, Ipc2221Spacing.OuterCoating.POLYMER), 1e-9);
  }

  private static void assertSpacing(double voltage, double b2, double b4, double b1) {
    assertEquals(
        b2, Ipc2221Spacing.spacingMm(voltage, false, Ipc2221Spacing.OuterCoating.NONE), 0.02);
    assertEquals(
        b4, Ipc2221Spacing.spacingMm(voltage, false, Ipc2221Spacing.OuterCoating.POLYMER), 0.02);
    assertEquals(
        b1, Ipc2221Spacing.spacingMm(voltage, true, Ipc2221Spacing.OuterCoating.NONE), 0.02);
  }
}
