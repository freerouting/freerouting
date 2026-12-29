package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RfCurrentEstimatorTest {

  @Test
  void skinDepthAt145MhzIsAbout5Point48Micrometers() {
    assertEquals(5.48, RfCurrentEstimator.skinDepthUm(145.0e6), 0.02);
  }

  @Test
  void thirtyFiveMicronTraceAt145MhzMatchesTheReferenceEstimate() {
    RfCurrentEstimator.Estimate estimate =
        RfCurrentEstimator.estimate(634.0, 35.0, 145.0e6, 20.0, 3.7);
    assertEquals(2.33, estimate.dcLimitAmpere(), 0.02);
    assertEquals(0.92, estimate.rfLimitAmpere(), 0.02);
    assertEquals(4300.0, estimate.minimumWidthUm(), 150.0);
    assertTrue(estimate.skinEffectIncluded());
    assertTrue(estimate.detail().contains("estimate"));
    assertTrue(estimate.detail().contains("dielectric loss"));
  }

  @Test
  void seventyMicronCopperNeedsAbout3Point5Millimeters() {
    RfCurrentEstimator.Estimate estimate =
        RfCurrentEstimator.estimate(634.0, 70.0, 145.0e6, 20.0, 3.7);
    assertEquals(3500.0, estimate.minimumWidthUm(), 150.0);
  }

  @Test
  void missingFrequencyUsesTheDcLimit() {
    RfCurrentEstimator.Estimate estimate =
        RfCurrentEstimator.estimate(634.0, 35.0, null, 20.0, 3.7);
    assertFalse(estimate.skinEffectIncluded());
    assertEquals(estimate.dcLimitAmpere(), estimate.rfLimitAmpere(), 1e-9);
    assertTrue(estimate.detail().contains("skin effect was not included"));
  }
}
