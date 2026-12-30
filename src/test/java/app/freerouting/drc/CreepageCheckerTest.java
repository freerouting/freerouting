package app.freerouting.drc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.drc.CreepageChecker.CreepageViolation;
import app.freerouting.drc.CreepageChecker.Pair;
import app.freerouting.drc.CreepageChecker.Slot;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for slot-aware surface creepage evaluation in {@link CreepageChecker}. */
class CreepageCheckerTest {

  @Test
  void straightLineWhenNoSlotBlocks() {
    assertEquals(10.0, CreepageChecker.surfaceDistance(0, 0, 10, 0, List.of()), 1e-6);
  }

  @Test
  void routesAroundMillingSlotAndIncreasesCreepage() {
    // Vertical slot spanning x in [4, 6], y in [-5, 5]
    Slot slot = new Slot(new double[] {4, 6, 6, 4}, new double[] {-5, -5, 5, 5});

    double d = CreepageChecker.surfaceDistance(0, 0, 10, 0, List.of(slot));
    double expected = Math.hypot(4, 5) + 2.0 + Math.hypot(4, 5);
    assertEquals(expected, d, 1e-6);
    assertTrue(d > 10.0);

    List<CreepageViolation> violations =
        CreepageChecker.checkPairs(
            List.of(
                new Pair("HV", "LV", 0, 0, 10, 0, 12.0), new Pair("HV2", "LV2", 0, 0, 10, 0, 16.0)),
            List.of(slot));
    assertEquals(1, violations.size());
    assertEquals("HV2", violations.getFirst().labelA());
  }
}
