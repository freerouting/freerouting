package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RfPlacementGeometryTest {

  @Test
  void freeModelAnglesSnapToTheNearestNinetyDegreeStep() {
    assertEquals(0.0, RfPlacementGeometry.snapRotationDegrees(2.8), 1.0e-9);
    assertEquals(0.0, RfPlacementGeometry.snapRotationDegrees(18.3), 1.0e-9);
    assertEquals(90.0, RfPlacementGeometry.snapRotationDegrees(50.0), 1.0e-9);
    assertEquals(270.0, RfPlacementGeometry.snapRotationDegrees(-80.0), 1.0e-9);
    assertEquals(0.0, RfPlacementGeometry.snapRotationDegrees(350.0), 1.0e-9);
  }

  @Test
  void fortyFiveDegreesSnapsToAnAbsoluteStep() {
    assertEquals(90.0, RfPlacementGeometry.snapRotationDegrees(45.0), 1.0e-9);
    assertFalse(RfPlacementGeometry.isNinetyDegreeStep(135.0));
    assertFalse(RfPlacementGeometry.isNinetyDegreeStep(18.3));
    assertTrue(RfPlacementGeometry.isNinetyDegreeStep(-90.0));
  }

  @Test
  void otherAnglesAreAllowedOnlyWithChosenStep() {
    assertEquals(45.0, RfPlacementGeometry.snapRotationDegrees(50.0, 45.0), 1.0e-9);
    assertArrayEquals(
        new double[] {0.0, 90.0, 180.0, 270.0}, RfPlacementGeometry.allowedRotations(90.0));
    assertEquals(8, RfPlacementGeometry.allowedRotations(45.0).length);
  }
}
