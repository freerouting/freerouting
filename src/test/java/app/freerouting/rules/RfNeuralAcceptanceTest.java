package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RfNeuralAcceptanceTest {

  @Test
  void gainIsTheCandidateScoreMinusTheOriginalScore() {
    assertEquals(0.429, RfNeuralAcceptance.gain(-0.307, -0.736), 1.0e-12);
  }

  @Test
  void bothDirectionsMustAgreeBeforeACandidateIsKept() {
    RfNeuralAcceptance.BidirectionalGain better =
        RfNeuralAcceptance.bidirectional(0.4, -0.736, -0.9, -0.2);
    assertEquals(1.136, better.forward(), 1.0e-12);
    assertEquals(-0.7, better.backward(), 1.0e-12);
    assertEquals(0.918, better.combined(), 1.0e-12);
    assertTrue(better.signsAgree());
    assertTrue(better.accepted(0.3));

    RfNeuralAcceptance.BidirectionalGain disagree =
        RfNeuralAcceptance.bidirectional(0.4, -0.736, -0.1, -0.2);
    assertTrue(disagree.forward() > 0.0);
    assertTrue(disagree.backward() > 0.0);
    assertFalse(disagree.signsAgree());
    assertFalse(disagree.accepted(0.0));
  }

  @Test
  void aChangeBelowTwoHundredthsOfAMillimetreIsIdentical() {
    Map<String, Double> original = layout(24.56, 3.0);
    Map<String, Double> tiny = layout(24.56 + 0.019, 3.0);
    Map<String, Double> real = layout(24.56 + 0.05, 3.0);
    assertTrue(RfNeuralAcceptance.nearlyIdentical(tiny, original, 0.02));
    assertFalse(RfNeuralAcceptance.nearlyIdentical(real, original, 0.02));
  }

  @Test
  void twentyPerturbationsAreRepeatableAndChangeTheLengthInputs() {
    Map<String, Double> candidate = layout(23.8, 2.0);
    Map<String, Double> first = RfNeuralAcceptance.perturb(candidate, 0.02, 0);
    Map<String, Double> again = RfNeuralAcceptance.perturb(candidate, 0.02, 0);
    Map<String, Double> second = RfNeuralAcceptance.perturb(candidate, 0.02, 1);
    assertEquals(first, again);
    assertFalse(first.get("path_length_mm").equals(candidate.get("path_length_mm")));
    assertFalse(first.equals(second));
    double lowest =
        RfNeuralAcceptance.lowestShortestGain(candidate, layout(24.56, 3.0), -24.56, 0.02, 20);
    assertTrue(lowest > 0.0);
    assertTrue(lowest < 24.56 - 23.8);
    RfNeuralAcceptance.BidirectionalGain gains =
        RfNeuralAcceptance.lowestShortestBidirectional(candidate, layout(24.56, 3.0), 0.02, 20);
    assertTrue(gains.signsAgree());
    assertTrue(gains.combined() > 0.0);
    assertTrue(gains.combined() < 24.56 - 23.8);
    assertEquals(gains.combined(), gains.forward(), 0.05);
  }

  private static Map<String, Double> layout(double pathMm, double bends) {
    Map<String, Double> inputs = new LinkedHashMap<>();
    for (String key : RfMeasuredFeatures.LAYOUT_KEYS) {
      inputs.put(key, 0.0);
    }
    inputs.put("path_length_mm", pathMm);
    inputs.put("chain_copper_length_mm", pathMm);
    inputs.put("bend_count", bends);
    inputs.put("path_connected", 1.0);
    return inputs;
  }
}
