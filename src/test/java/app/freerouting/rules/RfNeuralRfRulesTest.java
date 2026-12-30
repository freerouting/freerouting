package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RfNeuralRfRulesTest {

  @Test
  void aPathMoreThanTwoPercentLongerIsRejected() {
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 1, 0, 1.0, 5.0);
    RfNeuralRfRules.ChainShape candidate = shape(10.3, 10.0, 1, 0, 1.0, 5.0);
    assertEquals(
        "path longer than 2 percent", RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  @Test
  void chainCopperMoreThanTwoPercentLongerIsRejected() {
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 1, 0, 1.0, 5.0);
    RfNeuralRfRules.ChainShape candidate = shape(10.0, 10.3, 1, 0, 1.0, 5.0);
    assertEquals(
        "chain copper longer than 2 percent",
        RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  @Test
  void moreNinetyDegreeCornersAreRejected() {
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 1, 0, 1.0, 5.0);
    RfNeuralRfRules.ChainShape candidate = shape(10.0, 10.0, 2, 0, 1.0, 5.0);
    assertEquals("more 90-degree corners", RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  @Test
  void moreSignalViasAreRejected() {
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 1, 0, 1.0, 5.0);
    RfNeuralRfRules.ChainShape candidate = shape(10.0, 10.0, 1, 1, 1.0, 5.0);
    assertEquals("more signal vias", RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  @Test
  void moreSideBranchCopperIsRejected() {
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 1, 0, 1.0, 5.0);
    RfNeuralRfRules.ChainShape candidate = shape(10.0, 10.0, 1, 0, 1.2, 5.0);
    assertEquals(
        "more side-branch copper", RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  @Test
  void impedanceFartherFromTheTargetIsRejected() {
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 1, 0, 1.0, 5.0);
    RfNeuralRfRules.ChainShape candidate = shape(10.0, 10.0, 1, 0, 1.0, 6.0);
    assertEquals(
        "impedance farther from target", RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  @Test
  void anotherRfChainThatGetsWorseRejectsTheCandidate() {
    Map<String, RfNeuralRfRules.ChainShape> original = new LinkedHashMap<>();
    original.put("A", shape(10.0, 10.0, 1, 0, 1.0, 5.0));
    original.put("B", shape(8.0, 8.0, 0, 0, 0.5, 2.0));
    Map<String, RfNeuralRfRules.ChainShape> candidate = new LinkedHashMap<>();
    candidate.put("A", shape(9.5, 9.5, 1, 0, 1.0, 5.0));
    candidate.put("B", shape(8.0, 8.0, 1, 0, 0.5, 2.0));
    assertEquals(
        "other RF chain worse: more 90-degree corners",
        RfNeuralRfRules.rejectIfOtherChainWorse(original, candidate, "A", 0.02));
  }

  @Test
  void aNetworkLikedCandidateIsStillRejectedByARule() {
    RfNeuralAcceptance.BidirectionalGain liked =
        RfNeuralAcceptance.bidirectional(0.4, -0.736, -0.9, -0.2);
    assertTrue(liked.accepted(0.3));
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 1, 0, 1.0, 5.0);
    RfNeuralRfRules.ChainShape candidate = shape(10.0, 10.0, 2, 0, 1.0, 5.0);
    assertEquals("more 90-degree corners", RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  @Test
  void aShorterCleanerChainIsAccepted() {
    RfNeuralRfRules.ChainShape original = shape(10.0, 10.0, 2, 1, 1.5, 6.0);
    RfNeuralRfRules.ChainShape candidate = shape(9.8, 9.8, 1, 0, 1.0, 5.0);
    assertNull(RfNeuralRfRules.rejectReason(original, candidate, 0.02));
  }

  private static RfNeuralRfRules.ChainShape shape(
      double path, double copper, int corners, int vias, double side, double impedance) {
    return new RfNeuralRfRules.ChainShape(path, copper, corners, vias, side, impedance, false);
  }
}
