package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.io.CoordinateTransform;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for nanometer physical rules, pair exclusions, matched groups, and via-Z length. */
class PhysicalLengthRulesTest {

  private static RoutingBoard createFourLayerBoard(double[] layerZPositionsMm) {
    Layer[] layers = {
      new Layer("F.Cu", true, layerZPositionsMm != null ? layerZPositionsMm[0] : null),
      new Layer("In1.Cu", true, layerZPositionsMm != null ? layerZPositionsMm[1] : null),
      new Layer("In2.Cu", true, layerZPositionsMm != null ? layerZPositionsMm[2] : null),
      new Layer("B.Cu", true, layerZPositionsMm != null ? layerZPositionsMm[3] : null)
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    ClearanceMatrix matrix = ClearanceMatrix.getDefaultInstance(layerStructure, 100);
    BoardRules rules = new BoardRules(layerStructure, matrix);
    // 1 um resolution = 10 board units per um (0.1 um / board unit, 1 mm = 10,000 board units)
    Communication comm =
        new Communication(
            Unit.MM,
            10_000,
            new Communication.SpecctraParserInfo("\"", null, null, null, null, false),
            new CoordinateTransform(10_000, 0, 0),
            new app.freerouting.board.actions.ItemIdGenerator(),
            new app.freerouting.board.state.BoardObserverAdaptor());
    IntBox box = new IntBox(-100_000, -100_000, 500_000, 500_000);
    RoutingBoard board =
        new RoutingBoard(box, layerStructure, new PolylineShape[0], 0, rules, comm);
    board.library.padstacks = new app.freerouting.core.library.Padstacks(layerStructure);
    return board;
  }

  @Test
  void testPhysicalLengthUnitsAndNanometerRuleFactories() {
    RoutingBoard board = createFourLayerBoard(null);
    Communication comm = board.communication;

    assertEquals(10_000.0, PhysicalLengthUnits.nmToBoard(1_000_000L, comm), 1e-6);
    assertEquals(1_000_000L, PhysicalLengthUnits.boardToNm(10_000.0, comm));
    assertEquals(2.5, PhysicalLengthUnits.nmToMm(2_500_000L), 1e-9);
    assertEquals(2_500_000L, PhysicalLengthUnits.mmToNm(2.5));

    NetLengthConstraint lc = NetLengthConstraint.fromNanometers(10_000_000L, 12_000_000L, comm);
    assertEquals(10_000_000L, lc.minLengthNm(comm));
    assertEquals(12_000_000L, lc.maxLengthNm(comm));
    assertEquals(11_000_000L, lc.targetLengthNm(comm));

    // Specctra rule: if 0 < max < min, max is ignored
    NetLengthConstraint normalized =
        NetLengthConstraint.fromNanometers(10_000_000L, 5_000_000L, comm);
    assertEquals(10_000_000L, normalized.minLengthNm(comm));
    assertFalse(normalized.hasMax());

    NetMeanderConstraint mc =
        NetMeanderConstraint.fromNanometers(
            200_000L, 1_000_000L, 600_000L, CornerStyle.CHAMFER, 75.0, true, comm);
    assertEquals(200_000L, mc.minAmplitudeNm(comm));
    assertEquals(1_000_000L, mc.maxAmplitudeNm(comm));
    assertEquals(600_000L, mc.spacingNm(comm));
    assertTrue(mc.hasExplicitStyleOverride());
    assertTrue(mc.hasAnyConstraint());
  }

  @Test
  void testEffectiveLengthIncludesViaVerticalAndFallback() {
    double[] layerZPositionsMm = {0.0175, 0.2175, 1.3825, 1.5825};
    RoutingBoard board = createFourLayerBoard(layerZPositionsMm);

    Net net = board.rules.nets.add("SIG_Z", 1, false);
    int[] nets = {net.netNumber};

    // 10 mm horizontal trace on F.Cu
    board.insertTrace(
        new Polyline(new IntPoint(0, 0), new IntPoint(100_000, 0)),
        0,
        1_000,
        nets,
        0,
        app.freerouting.board.model.structure.FixedState.UNFIXED);

    // Through-hole via F.Cu (0) -> B.Cu (3): Z span = 1.565 mm
    app.freerouting.geometry.planar.ConvexShape[] shapes =
        new app.freerouting.geometry.planar.ConvexShape[4];
    for (int i = 0; i < 4; i++) {
      shapes[i] = new Circle(IntPoint.ZERO, 2_000);
    }
    var padstack = board.library.padstacks.add("VIA_TH", shapes, true, true);
    board.insertVia(
        padstack,
        new IntPoint(100_000, 0),
        nets,
        0,
        app.freerouting.board.model.structure.FixedState.UNFIXED,
        false);

    assertEquals(
        10.0, PhysicalLengthUnits.boardToMm(net.getTraceLength(), board.communication), 1e-6);
    assertEquals(11.565, net.getEffectiveLengthMm(), 1e-4);
    assertEquals(11_565_000L, net.getEffectiveLengthNm(), 500L);

    // Without Z data, Specctra effective_via_length fallback applies
    RoutingBoard noZBoard = createFourLayerBoard(null);
    noZBoard.rules.setEffectiveViaLength(
        PhysicalLengthUnits.mmToBoard(1.2, noZBoard.communication));
    Net fallbackNet = noZBoard.rules.nets.add("SIG_FALLBACK", 1, false);
    int[] fallbackNets = {fallbackNet.netNumber};
    noZBoard.insertTrace(
        new Polyline(new IntPoint(0, 0), new IntPoint(50_000, 0)),
        0,
        1_000,
        fallbackNets,
        0,
        app.freerouting.board.model.structure.FixedState.UNFIXED);
    var fallbackPadstack = noZBoard.library.padstacks.add("VIA_TH", shapes, true, true);
    noZBoard.insertVia(
        fallbackPadstack,
        new IntPoint(50_000, 0),
        fallbackNets,
        0,
        app.freerouting.board.model.structure.FixedState.UNFIXED,
        false);
    assertEquals(6.2, fallbackNet.getEffectiveLengthMm(), 1e-4);
  }

  @Test
  void testDiffPairUncoupledLimitExclusionAndMatchedGroups() {
    RoutingBoard board = createFourLayerBoard(null);
    Net p = board.rules.nets.add("USB_P", 1, false);
    Net n = board.rules.nets.add("USB_N", 2, false);

    DifferentialPair pair =
        DifferentialPair.fromNanometers(
            p, n, "USB", 150_000L, 50_000L, 2_000_000L, board.communication);
    assertEquals(150_000L, pair.coupledSpacingNm(board.communication));
    assertEquals(50_000L, pair.maxSkewNm(board.communication));
    assertEquals(2_000_000L, pair.maxUncoupledLengthNm(board.communication));

    board.rules.differentialPairs.add(pair);
    assertTrue(board.rules.differentialPairs.remove(pair));
    assertTrue(board.rules.differentialPairs.isExcluded("usb", p, n));
    // Auto-detector must not resurrect excluded pair
    assertTrue(DifferentialPairDetector.detectAndRegister(board.rules).isEmpty());

    MatchedLengthGroup group =
        new MatchedLengthGroup("DDR_DQ", List.of("DQ0", "DQ1"), 100_000L, 0.0, 0L, 3.0);
    board.rules.matchedLengthGroups.add(group);
    assertNotNull(board.rules.matchedLengthGroups.get("ddr_dq"));
    assertEquals(100_000L, board.rules.matchedLengthGroups.get("DDR_DQ").effectiveToleranceNm(0L));
  }

  @Test
  void testTimeDomainConversionsAndNetEffectiveDelayPs() {
    assertEquals(10_000_000L, PhysicalLengthUnits.psToNm(60.0, 60.0));
    assertEquals(60.0, PhysicalLengthUnits.nmToPs(10_000_000L, 60.0), 1e-9);
    assertEquals(30.0, PhysicalLengthUnits.mmToPs(5.0, 60.0), 1e-9);
    assertEquals(5.0, PhysicalLengthUnits.psToMm(30.0, 60.0), 1e-9);

    // Zero, negative, and non-finite guards
    assertEquals(0L, PhysicalLengthUnits.psToNm(10.0, 0.0));
    assertEquals(0L, PhysicalLengthUnits.psToNm(10.0, Double.NaN));
    assertEquals(0L, PhysicalLengthUnits.psToNm(-5.0, 60.0));
    assertEquals(0.0, PhysicalLengthUnits.nmToPs(1000L, 0.0), 1e-9);
    assertEquals(0.0, PhysicalLengthUnits.mmToPs(5.0, Double.POSITIVE_INFINITY), 1e-9);

    RoutingBoard board = createFourLayerBoard(new double[] {0.0, 0.2, 1.4, 1.6});
    Net net = board.rules.nets.add("HS_CLK", 1, false);
    assertNull(net.getEffectiveDelayPs());

    // 10 mm trace on F.Cu + 1.6 mm via F.Cu->B.Cu
    int tenMm = (int) Math.round(PhysicalLengthUnits.mmToBoard(10.0, board.communication));
    board.insertTrace(
        new Polyline(new IntPoint(0, 0), new IntPoint(tenMm, 0)),
        0,
        100,
        new int[] {1},
        0,
        app.freerouting.board.model.structure.FixedState.UNFIXED);
    app.freerouting.geometry.planar.ConvexShape[] shapes = {
      new Circle(IntPoint.ZERO, 200),
      new Circle(IntPoint.ZERO, 200),
      new Circle(IntPoint.ZERO, 200),
      new Circle(IntPoint.ZERO, 200)
    };
    var padstack = board.library.padstacks.add("VIA_TH_DELAY", shapes, true, true);
    board.insertVia(
        padstack,
        new IntPoint(tenMm, 0),
        new int[] {1},
        0,
        app.freerouting.board.model.structure.FixedState.UNFIXED,
        false);

    TuningProfile profile =
        new TuningProfile(
            "DDR_50",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "In1.Cu", null, 100.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass netClass = board.rules.appendNetClass("HS_CLASS");
    netClass.setTuningProfileName("DDR_50");
    net.setClass(netClass);

    // 10 mm @ 65 ps/cm = 65.0 ps; 1.6 mm via @ 50 ps/cm = 8.0 ps => 73.0 ps
    Double delayPs = net.getEffectiveDelayPs();
    assertNotNull(delayPs);
    assertEquals(73.0, delayPs, 1e-3);

    // copySettingsFrom must preserve tuningProfileName
    NetClass cloned = board.rules.appendNetClass("HS_CLONE");
    cloned.copySettingsFrom(netClass);
    assertEquals("DDR_50", cloned.getTuningProfileName());

    // Phase-to-delay and delay-to-phase conversions (5.8 GHz, 90 deg = 43.1034 ps)
    double ps90 = PhysicalLengthUnits.phaseDegToPs(90.0, 5.8e9);
    assertEquals(43.1034, ps90, 1e-3);
    assertEquals(90.0, PhysicalLengthUnits.psToPhaseDeg(ps90, 5.8e9), 1e-6);
    assertEquals(0.0, PhysicalLengthUnits.phaseDegToPs(0.0, 5.8e9), 1e-9);
    assertEquals(0.0, PhysicalLengthUnits.phaseDegToPs(90.0, -1.0), 1e-9);

    MatchedLengthGroup phaseGroup =
        new MatchedLengthGroup(
            "RF_ARRAY", List.of("CH0", "CH1"), 0L, 0.0, 0L, 3.5, 250.0, ps90, 5.8e9);
    assertEquals(ps90, phaseGroup.effectiveTolerancePs(250.0), 1e-9);
    assertNotNull(net.getLogicalEffectiveDelayPs());
    assertEquals(73.0, net.getLogicalEffectiveDelayPs(), 1e-3);
  }
}
