package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.board.state.Communication;
import app.freerouting.core.library.Package;
import app.freerouting.core.library.Packages;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.settings.DesignRulesCheckerSettings;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for Phase 1 time-domain differential-pair skew DRC and xSignal path length. */
class Phase1TimeSkewAndXSignalTest {

  private static RoutingBoard createTwoLayerBoard() {
    Layer[] layers = {
      new Layer("F.Cu", true, 0.0), new Layer("B.Cu", true, 1.6),
    };
    LayerStructure layerStructure = new LayerStructure(layers);
    ClearanceMatrix matrix = ClearanceMatrix.getDefaultInstance(layerStructure, 1_500);
    BoardRules rules = new BoardRules(layerStructure, matrix);
    // 1 mm = 10,000 board units
    Communication comm =
        new Communication(
            Unit.MM,
            10_000,
            new Communication.SpecctraParserInfo("\"", null, null, null, null, false),
            new CoordinateTransform(10_000, 0, 0),
            new ItemIdGenerator(),
            new BoardObserverAdaptor());
    IntBox bounds = new IntBox(0, 0, 1_000_000, 600_000);
    RoutingBoard board =
        new RoutingBoard(bounds, layerStructure, new PolylineShape[0], 0, rules, comm);
    board.library.padstacks = new Padstacks(layerStructure);
    board.library.packages = new Packages(board.library.padstacks);
    return board;
  }

  private static Pin addPin(RoutingBoard board, Padstack padstack, Net net, int x, int y) {
    Package pkg =
        board.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", padstack.id, Vector.ZERO, 0)});
    Component comp = board.components.add(new IntPoint(x, y), 0, true, pkg);
    return board.insertPin(comp.id, 0, new int[] {net.netNumber}, 0, FixedState.UNFIXED);
  }

  @Test
  void detectsTimeDomainDiffPairSkewViolationWhenPhysicalSkewUnset() {
    RoutingBoard board = createTwoLayerBoard();
    TuningProfile profile =
        new TuningProfile(
            "TD_65",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "B.Cu", null, 200.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass cls = board.rules.appendNetClass("TD_DP_CLASS");
    cls.setTuningProfileName("TD_65");

    Net pos = board.rules.nets.add("CLK_P", 1, false);
    Net neg = board.rules.nets.add("CLK_N", 1, false);
    pos.setClass(cls);
    neg.setClass(cls);

    // 20 mm (130 ps) vs 25 mm (162.5 ps) -> 32.5 ps skew > 10.0 ps maxSkewPs
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(300_000, 200_000)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "CLK", 0.0, 0.0, 0.0, 10.0));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var violations = drc.getAllDiffPairSkewViolations();
    assertEquals(1, violations.size());
    assertEquals(32.5, violations.get(0).skewPs(), 0.5);

    var summary = drc.generateSummary();
    assertEquals(1, summary.diffPairSkewViolationsCount);
    assertTrue(
        summary.violations.stream()
            .anyMatch(
                v -> "diff_pair_skew".equals(v.type) && v.explanation.contains("delay skew")));
  }

  @Test
  void passesTimeDomainDiffPairSkewWhenWithinLimit() {
    RoutingBoard board = createTwoLayerBoard();
    TuningProfile profile =
        new TuningProfile(
            "TD_65",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "B.Cu", null, 200.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass cls = board.rules.appendNetClass("TD_OK_CLASS");
    cls.setTuningProfileName("TD_65");

    Net pos = board.rules.nets.add("OK_P", 1, false);
    Net neg = board.rules.nets.add("OK_N", 1, false);
    pos.setClass(cls);
    neg.setClass(cls);

    // 20 mm (130 ps) vs 21 mm (136.5 ps) -> 6.5 ps skew <= 10.0 ps maxSkewPs
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(260_000, 200_000)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "OK", 0.0, 0.0, 0.0, 10.0));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertTrue(drc.getAllDiffPairSkewViolations().isEmpty());
  }

  @Test
  void reportsUnevaluableTimeDomainDiffPairSkewInsteadOfSilentPass() {
    RoutingBoard board = createTwoLayerBoard();
    TuningProfile missingLayerProfile =
        new TuningProfile(
            "OTHER_LAYER",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("In9.Cu", "In10.Cu", null, 200.0, 65.0)),
            0.0,
            List.of());
    board.rules.tuningProfiles.add(missingLayerProfile);
    NetClass cls = board.rules.appendNetClass("NO_MODEL_DP");
    cls.setTuningProfileName("OTHER_LAYER");

    Net pos = board.rules.nets.add("UM_P", 1, false);
    Net neg = board.rules.nets.add("UM_N", 1, false);
    pos.setClass(cls);
    neg.setClass(cls);

    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(450_000, 200_000)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "UM", 0.0, 0.0, 0.0, 10.0));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    List<String> unevaluable = new ArrayList<>();
    assertTrue(drc.getAllDiffPairSkewViolations(unevaluable).isEmpty());
    assertEquals(1, unevaluable.size());

    var summary = drc.generateSummary();
    assertEquals(1, summary.unevaluableHighSpeedRulesCount);
    assertTrue(
        summary.violations.stream().anyMatch(v -> "unevaluable_high_speed_rule".equals(v.type)));
  }

  @Test
  void computesPinToPinPathLengthOnThreePinStubTopology() {
    RoutingBoard board = createTwoLayerBoard();
    Padstack padstack = board.library.padstacks.add(new Circle(IntPoint.ZERO, 2_000), 0, 0);
    Net net = board.rules.nets.add("T_NET", 1, false);

    Pin pinA = addPin(board, padstack, net, 50_000, 100_000);
    Pin pinB = addPin(board, padstack, net, 250_000, 100_000);
    Pin pinC = addPin(board, padstack, net, 150_000, 150_000);

    // 10 mm left trunk + 10 mm right trunk + 5 mm stub up to pinC (total copper = 25 mm)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(150_000, 100_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(150_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(150_000, 100_000), new IntPoint(150_000, 150_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);

    var summary = NetPathLengthAnalyzer.summarize(net);
    assertEquals(3, summary.pinCount());
    assertEquals(3, summary.connectedPairCount());
    assertEquals(20.0, summary.maxPathMm(), 0.05);
    assertEquals(15.0, summary.minPathMm(), 0.05);
    assertEquals(25.0, summary.totalCopperMm(), 0.05);
    assertEquals(5.0, summary.stubOverheadMm(), 0.05);
    assertEquals(20.0, net.getLongestPinToPinLengthMm(), 0.05);
    assertEquals(
        150_000.0,
        NetPathLengthAnalyzer.pinToPinLengthBoardUnits(net, pinA, pinC).orElseThrow(),
        0.5);
    assertEquals(
        200_000.0,
        NetPathLengthAnalyzer.pinToPinLengthBoardUnits(net, pinA, pinB).orElseThrow(),
        0.5);
  }

  @Test
  void includesViaVerticalLengthInPinToPinPath() {
    RoutingBoard board = createTwoLayerBoard();
    Padstack thruPad = board.library.padstacks.add(new Circle(IntPoint.ZERO, 2_000), 0, 1);
    Net net = board.rules.nets.add("VIA_PATH", 1, false);

    addPin(board, thruPad, net, 50_000, 100_000);
    addPin(board, thruPad, net, 250_000, 100_000);

    // 10 mm on F.Cu -> through via (1.6 mm stackup span) -> 10 mm on B.Cu = 21.6 mm
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(150_000, 100_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertVia(
        thruPad,
        new IntPoint(150_000, 100_000),
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED,
        true);
    board.insertTrace(
        new Polyline(new IntPoint(150_000, 100_000), new IntPoint(250_000, 100_000)),
        1,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);

    assertEquals(21.6, net.getLongestPinToPinLengthMm(), 0.05);
  }

  @Test
  void reportsUnevaluableWhenMixedLayerLegHasUnmodeledLayer() {
    RoutingBoard board = createTwoLayerBoard();
    // Only F.Cu has a propagation delay model; B.Cu is unmodeled
    TuningProfile partialProfile =
        new TuningProfile(
            "FCU_ONLY",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "F.Cu", null, 200.0, 65.0)),
            0.0,
            List.of());
    board.rules.tuningProfiles.add(partialProfile);
    NetClass cls = board.rules.appendNetClass("MIXED_CLASS");
    cls.setTuningProfileName("FCU_ONLY");

    Net pos = board.rules.nets.add("MIX_P", 1, false);
    Net neg = board.rules.nets.add("MIX_N", 1, false);
    pos.setClass(cls);
    neg.setClass(cls);

    // pos has both an F.Cu segment (modeled) and a B.Cu segment (unmodeled)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(150_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(150_000, 100_000), new IntPoint(250_000, 100_000)),
        1,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(300_000, 200_000)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);

    assertEquals(
        null,
        pos.getLogicalEffectiveDelayPs(),
        "Mixed-layer leg with an unmodeled trace layer must report null delay");

    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "MIX", 0.0, 0.0, 0.0, 10.0));
    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    List<String> unevaluable = new ArrayList<>();
    assertTrue(drc.getAllDiffPairSkewViolations(unevaluable).isEmpty());
    assertEquals(1, unevaluable.size());
  }

  @Test
  void reportsActiveMaxSkewPsLimitInDrcReport() {
    RoutingBoard board = createTwoLayerBoard();
    TuningProfile profile =
        new TuningProfile(
            "TD_65_RPT",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "B.Cu", null, 200.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass cls = board.rules.appendNetClass("TD_RPT_CLASS");
    cls.setTuningProfileName("TD_65_RPT");

    Net pos = board.rules.nets.add("RPT_P", 1, false);
    Net neg = board.rules.nets.add("RPT_N", 1, false);
    pos.setClass(cls);
    neg.setClass(cls);

    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(300_000, 200_000)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(new DifferentialPair(pos, neg, "RPT", 0.0, 0.0, 0.0, 10.0));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var report = drc.generateReport("test.dsn", "mm");
    assertTrue(
        report.violations.stream()
            .anyMatch(
                v ->
                    "diff_pair_skew".equals(v.type)
                        && v.description.contains("10.00 ps")
                        && !v.description.contains("exceeds max skew 0.000 mm")),
        "DRC report must show active 10.00 ps limit instead of 0.000 mm");
  }

  @Test
  void splitsTraceAtInteriorPinContact() {
    RoutingBoard board = createTwoLayerBoard();
    Padstack padstack = board.library.padstacks.add(new Circle(IntPoint.ZERO, 2_000), 0, 0);
    Net net = board.rules.nets.add("INTERIOR_T", 1, false);

    Pin pinA = addPin(board, padstack, net, 50_000, 100_000);
    Pin pinB = addPin(board, padstack, net, 250_000, 100_000);
    Pin pinC = addPin(board, padstack, net, 150_000, 150_000);

    // Single unbroken 20 mm trunk; 5 mm branch touches midpoint (150k, 100k)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(150_000, 100_000), new IntPoint(150_000, 150_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);

    assertEquals(
        150_000.0,
        NetPathLengthAnalyzer.pinToPinLengthBoardUnits(net, pinA, pinC).orElseThrow(),
        0.5);
    assertEquals(
        150_000.0,
        NetPathLengthAnalyzer.pinToPinLengthBoardUnits(net, pinB, pinC).orElseThrow(),
        0.5);
    assertEquals(
        200_000.0,
        NetPathLengthAnalyzer.pinToPinLengthBoardUnits(net, pinA, pinB).orElseThrow(),
        0.5);
  }

  @Test
  void chargesZeroViaLengthWhenPathStaysOnSameLayer() {
    RoutingBoard board = createTwoLayerBoard();
    Padstack thruPad = board.library.padstacks.add(new Circle(IntPoint.ZERO, 2_000), 0, 1);
    Net net = board.rules.nets.add("SAME_LAYER_VIA", 1, false);

    Pin pinA = addPin(board, thruPad, net, 50_000, 100_000);
    Pin pinB = addPin(board, thruPad, net, 250_000, 100_000);

    // Two F.Cu segments meet at a through-via at midpoint: total length must be 20.0 mm, NOT 21.6
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(150_000, 100_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertVia(
        thruPad,
        new IntPoint(150_000, 100_000),
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED,
        true);
    board.insertTrace(
        new Polyline(new IntPoint(150_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {net.netNumber},
        0,
        FixedState.UNFIXED);

    assertEquals(
        200_000.0,
        NetPathLengthAnalyzer.pinToPinLengthBoardUnits(net, pinA, pinB).orElseThrow(),
        0.5);
    assertEquals(20.0, net.getLongestPinToPinLengthMm(), 0.05);
  }
}
