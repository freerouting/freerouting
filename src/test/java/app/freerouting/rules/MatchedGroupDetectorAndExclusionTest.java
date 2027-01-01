package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MatchedGroupDetectorAndExclusionTest {

  private static RoutingBoard createBoard() {
    Layer[] layers = {
      new Layer("F.Cu", true, 0.0),
      new Layer("In1.Cu", true, 0.2),
      new Layer("In2.Cu", false, 1.4),
      new Layer("B.Cu", true, 1.6)
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 1500);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    boardRules.createDefaultNetClass();
    return new RoutingBoard(
        new IntBox(0, 0, 2_000_000, 2_000_000),
        layerStructure,
        new PolylineShape[] {TileShape.getInstance(0, 0, 2_000_000, 2_000_000)},
        1,
        boardRules,
        new Communication());
  }

  @Test
  void excludePairSuppressesUnregisteredPreviewPairs() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("ETH_P", 1, false);
    Net neg = board.rules.nets.add("ETH_N", 1, false);
    DifferentialPair preview = new DifferentialPair(pos, neg, "ETH");

    assertTrue(TuningRuleAdvisor.excludePair(board.rules, preview));
    assertTrue(board.rules.differentialPairs.isExcluded("ETH", pos, neg));
    assertTrue(DifferentialPairDetector.detect(board.rules).isEmpty());
  }

  @Test
  void layerAwareOverrideUpdatesAllSubnetsPreservesInnerWidthAndClearDetachesClass() {
    RoutingBoard board = createBoard();
    Net pos1 = board.rules.nets.add("USB_P", 1, false);
    Net pos2 = board.rules.nets.add("USB_P", 2, false);
    Net neg1 = board.rules.nets.add("USB_N", 1, false);
    Net neg2 = board.rules.nets.add("USB_N", 2, false);

    NetClass defaultClass = board.rules.getDefaultNetClass();
    defaultClass.setTraceHalfWidth(0, 1200);
    defaultClass.setTraceHalfWidth(1, 900);
    defaultClass.setTraceHalfWidth(3, 1200);

    DifferentialPair pair = new DifferentialPair(pos1, neg1, "USB");
    board.rules.differentialPairs.add(pair);

    TuningRuleAdvisor.applyPairOverride(
        board.rules,
        board.communication,
        pair,
        StackupProfile.FOUR_LAYER_FR4,
        90.0,
        200.0,
        250.0,
        0);

    NetClass pairClass = pos1.getNetClass();
    assertNotNull(pairClass);
    assertSame(pairClass, pos2.getNetClass());
    assertSame(pairClass, neg1.getNetClass());
    assertSame(pairClass, neg2.getNetClass());
    assertEquals(900, pairClass.getTraceHalfWidth(1), "Inner-layer width must stay preserved");

    assertTrue(TuningRuleAdvisor.clearDedicatedPairNetClass(board.rules, pair));
    assertSame(defaultClass, pos1.getNetClass());
    assertSame(defaultClass, pos2.getNetClass());
    assertSame(defaultClass, neg1.getNetClass());
    assertSame(defaultClass, neg2.getNetClass());
    assertNull(board.rules.netClasses.get("fr_diff_USB"));
  }

  @Test
  void summarizeEffectiveCountsInheritedAndExplicitAndUnconfiguredPairs() {
    RoutingBoard board = createBoard();
    NetClass busClass = board.rules.appendNetClass("BUS");
    busClass.setMaximumTraceLength(50_000.0);

    Net inheritedNet = board.rules.nets.add("CLK", 1, false);
    inheritedNet.setClass(busClass);
    Net explicitNet = board.rules.nets.add("STROBE", 1, false);
    explicitNet.setLengthConstraint(new NetLengthConstraint(10_000.0, 20_000.0));
    Net pos = board.rules.nets.add("D_P", 1, false);
    Net neg = board.rules.nets.add("D_N", 1, false);
    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "D"));

    var summary = TuningRuleAdvisor.summarizeEffective(board.rules, board.communication);
    assertEquals(1, summary.totalPairs());
    assertEquals(0, summary.coupledPairs());
    assertEquals(1, summary.unconfiguredPairs());
    assertEquals(1, summary.explicitConstrainedNets());
    assertEquals(2, summary.effectiveConstrainedNets());

    // Multi-subnet logical nets must only be counted once.
    Net sub2 = board.rules.nets.add("STROBE", 2, false);
    sub2.setLengthConstraint(new NetLengthConstraint(10_000.0, 20_000.0));
    var summaryMulti = TuningRuleAdvisor.summarizeEffective(board.rules, board.communication);
    assertEquals(1, summaryMulti.explicitConstrainedNets());
    assertEquals(2, summaryMulti.effectiveConstrainedNets());

    // Case-insensitive pair registration must not create duplicate entries.
    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "d", 200.0, 0.0, 0.0));
    assertEquals(1, board.rules.differentialPairs.count());
  }

  @Test
  void matchedGroupDetectorProposesSingleEndedAndDiffPairBusesAndSkipsPower() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("DDR_D0", 1, false);
    board.rules.nets.add("DDR_D1", 1, false);
    board.rules.nets.add("DDR_D2", 1, false);
    board.rules.nets.add("DQ[0]", 1, false);
    board.rules.nets.add("DQ[1]", 1, false);
    board.rules.nets.add("GND0", 1, false);
    board.rules.nets.add("GND1", 1, false);

    Net l0p = board.rules.nets.add("LANE0_P", 1, false);
    Net l0n = board.rules.nets.add("LANE0_N", 1, false);
    Net l1p = board.rules.nets.add("LANE1_P", 1, false);
    Net l1n = board.rules.nets.add("LANE1_N", 1, false);
    board.rules.differentialPairs.add(new DifferentialPair(l0p, l0n, "LANE0"));
    board.rules.differentialPairs.add(new DifferentialPair(l1p, l1n, "LANE1"));

    List<MatchedGroupDetector.SuggestedGroup> proposals =
        MatchedGroupDetector.detectCandidates(board.rules, Set.of("DQ"));
    assertEquals(2, proposals.size());

    var ddr = proposals.stream().filter(g -> g.name().equals("DDR_D")).findFirst().orElseThrow();
    assertFalse(ddr.fromDiffPairs());
    assertEquals(List.of("DDR_D0", "DDR_D1", "DDR_D2"), ddr.netNames());

    var lane = proposals.stream().filter(g -> g.name().equals("LANE")).findFirst().orElseThrow();
    assertTrue(lane.fromDiffPairs());
    assertEquals(4, lane.netNames().size());
  }

  @Test
  void meanderSelfSpacingFactorSurvivesBinarySerialization() throws Exception {
    RoutingBoard board = createBoard();
    board.rules.setMeanderSelfSpacingFactor(4.5);

    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    try (ObjectOutputStream oos = new ObjectOutputStream(baos)) {
      oos.writeObject(board);
    }
    try (ObjectInputStream ois =
        new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
      RoutingBoard restored = (RoutingBoard) ois.readObject();
      assertEquals(4.5, restored.rules.getMeanderSelfSpacingFactor(), 1e-6);
    }
  }
}
