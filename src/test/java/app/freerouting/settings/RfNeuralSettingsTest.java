package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import app.freerouting.settings.sources.DefaultSettings;
import org.junit.jupiter.api.Test;

class RfNeuralSettingsTest {

  @Test
  void neuralFlagsDefaultOffAndSurrogateModelStaysUnset() {
    RouterSettings settings = new DefaultSettings().getSettings();
    assertEquals(Boolean.TRUE, settings.rf.enabled);
    assertNull(settings.rf.surrogateModel);
    assertFalse(settings.rf.neuralRouting);
    assertFalse(settings.rf.neuralPlacement);
    assertEquals(8, settings.rf.neuralCandidates);
    assertEquals(0.02, settings.rf.neuralIdenticalMm);
    assertEquals(0.02, settings.rf.neuralPerturbationMm);
    assertEquals(20, settings.rf.neuralPerturbationCount);
    assertEquals(0.02, settings.rf.neuralMaxLengthIncrease);
    assertEquals(2.0, settings.rf.placementMaxMoveMm);
    assertEquals(0, settings.rf.placementAllow.length);
    assertFalse(settings.rf.placementAllowAll);
    assertFalse(settings.rf.layoutSuggestion);
    assertNull(settings.rf.layoutModel);
    assertNull(settings.rf.layoutBand);
    assertFalse(settings.rf.omitRfCans);
  }
}
