package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RfPlacementGeometryTest {

  @Test
  void freeModelAnglesSnapToTheNearestNinetyDegreeStep() {
    assertEquals(0.0, RfPlacementGeometry.snapRotationDegrees(2.8, 0.0), 1.0e-9);
    assertEquals(0.0, RfPlacementGeometry.snapRotationDegrees(18.3, 0.0), 1.0e-9);
    assertEquals(90.0, RfPlacementGeometry.snapRotationDegrees(50.0, 0.0), 1.0e-9);
    assertEquals(270.0, RfPlacementGeometry.snapRotationDegrees(-80.0, 0.0), 1.0e-9);
  }

  @Test
  void snapKeepsNinetyDegreeStepsRelativeToAFortyFiveDegreeStart() {
    assertEquals(45.0, RfPlacementGeometry.snapRotationDegrees(18.3, 45.0), 1.0e-9);
    assertEquals(135.0, RfPlacementGeometry.snapRotationDegrees(100.0, 45.0), 1.0e-9);
    assertTrue(RfPlacementGeometry.isNinetyDegreeStep(135.0, 45.0));
    assertFalse(RfPlacementGeometry.isNinetyDegreeStep(18.3, 0.0));
  }
}
