package app.freerouting.autoroute.tuning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.core.library.Package;
import app.freerouting.core.library.Padstack;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.rules.TrackPropagation;
import app.freerouting.rules.TuningProfile;
import app.freerouting.rules.TuningProfileType;
import app.freerouting.settings.DesignRulesCheckerSettings;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit and integration tests for Phase 4 multi-net and phase-matched group tuning. */
class MatchedGroupTunerTest {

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
            new app.freerouting.board.actions.ItemIdGenerator(),
            new app.freerouting.board.state.BoardObserverAdaptor());
    IntBox bounds = new IntBox(0, 0, 1_200_000, 800_000);
    RoutingBoard board =
        new RoutingBoard(bounds, layerStructure, new PolylineShape[0], 0, rules, comm);
    board.library.padstacks = new app.freerouting.core.library.Padstacks(layerStructure);
    return board;
  }

  @Test
  void equalizesEightChannelPhasedArrayWithinToleranceAndZeroDrcViolations() {
    RoutingBoard board = createTwoLayerBoard();
    List<String> names = new ArrayList<>();
    // Configure 6 mm max amplitude (fits comfortably within 8 mm channel pitch)
    board.rules.setDefaultMeanderConstraint(
        app.freerouting.rules.MeanderPatternType.SINGLE_TRACK,
        new app.freerouting.rules.NetMeanderConstraint(
            2_000.0, 60_000.0, 6_000.0, app.freerouting.rules.CornerStyle.FILLET, 80.0, false));

    // Create 8 channels with lengths from 26 mm to 33 mm (1 mm step), spaced 8 mm apart in Y
    for (int i = 0; i < 8; i++) {
      String name = "CH" + i;
      names.add(name);
      Net net = board.rules.nets.add(name, 1, false);
      int y = 80_000 + i * 80_000;
      int len = 260_000 + i * 10_000;
      board.insertTrace(
          new Polyline(new IntPoint(50_000, y), new IntPoint(50_000 + len, y)),
          0,
          1_000,
          new int[] {net.netNumber},
          0,
          FixedState.UNFIXED);
    }

    // Match all 8 channels within 0.25 mm (250,000 nm) with 3W self-spacing
    board.rules.matchedLengthGroups.add(
        new MatchedLengthGroup("ARRAY_8CH", names, 250_000L, 0.0, 0L, 3.0));

    DesignRulesChecker preDrc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    preDrc.calculateAllIncompletes();
    assertEquals(1, preDrc.getAllMatchedGroupViolations().size());

    MatchedGroupTuner.GroupTuningReport report = MatchedGroupTuner.tune(board);
    assertEquals(1, report.groupsAttempted());
    assertTrue(report.totalMeandersInserted() > 0);
    assertEquals(1, report.groupsMatched());

    DesignRulesChecker postDrc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    postDrc.calculateAllIncompletes();
    assertEquals(0, postDrc.getAllClearanceViolations().size());
    assertEquals(0, postDrc.getAllMatchedGroupViolations().size());
    assertEquals(0, postDrc.generateSummary().matchedGroupViolationsCount);
  }

  @Test
  void equalizesTimeDomainPhaseMatchedGroupAndPreservesDiffPairSkew() {
    RoutingBoard board = createTwoLayerBoard();
    TuningProfile profile =
        new TuningProfile(
            "RF_65",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "B.Cu", null, 200.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass rfClass = board.rules.appendNetClass("RF_ARRAY");
    rfClass.setTuningProfileName("RF_65");

    board.rules.setDefaultMeanderConstraint(
        app.freerouting.rules.MeanderPatternType.SINGLE_TRACK,
        new app.freerouting.rules.NetMeanderConstraint(
            2_000.0, 50_000.0, 6_000.0, app.freerouting.rules.CornerStyle.FILLET, 80.0, false));

    Net ch0 = board.rules.nets.add("RF0", 1, false);
    Net ch1 = board.rules.nets.add("RF1", 1, false);
    ch0.setClass(rfClass);
    ch1.setClass(rfClass);

    // RF0: 25 mm (162.5 ps), RF1: 35 mm (227.5 ps)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 150_000), new IntPoint(300_000, 150_000)),
        0,
        1_000,
        new int[] {ch0.netNumber},
        0,
        FixedState.UNFIXED);

    board.insertTrace(
        new Polyline(new IntPoint(50_000, 300_000), new IntPoint(400_000, 300_000)),
        0,
        1_000,
        new int[] {ch1.netNumber},
        0,
        FixedState.UNFIXED);

    // 10 deg @ 5.8 GHz ~= 4.79 ps tolerance
    double tolPs = PhysicalLengthUnits.phaseDegToPs(10.0, 5.8e9);
    board.rules.matchedLengthGroups.add(
        new MatchedLengthGroup(
            "RF_PHASE", List.of("rf0", "RF1"), 0L, 0.0, 0L, 3.0, 0.0, tolPs, 5.8e9));

    // Also register an unrelated diff pair on separate nets to verify zero interference
    Net dpP = board.rules.nets.add("DP_P", 1, false);
    Net dpN = board.rules.nets.add("DP_N", 1, false);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            dpP, dpN, "DP", 150_000L, 100_000L, 2_000_000L, board.communication));

    MatchedGroupTuner.GroupTuningReport report = MatchedGroupTuner.tune(board);
    assertEquals(1, report.groupsAttempted());
    assertTrue(report.groups().get(0).timeDomain());
    assertEquals(1, report.groupsMatched());

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(0, drc.getAllClearanceViolations().size());
    assertEquals(0, drc.getAllMatchedGroupViolations().size());
    assertEquals(0, drc.getAllDiffPairSkewViolations().size());
  }

  @Test
  void handlesNullEmptyCancelledAndExplicitTargetEdgeCasesCleanly() {
    MatchedGroupTuner.GroupTuningReport nullReport = MatchedGroupTuner.tune((RoutingBoard) null);
    assertEquals(0, nullReport.groupsAttempted());
    assertEquals(0, nullReport.groupsMatched());

    RoutingBoard board = createTwoLayerBoard();
    // Single-member group (<2 routed members) must be skipped cleanly
    Net single = board.rules.nets.add("SOLO", 1, false);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {single.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.matchedLengthGroups.add(
        new MatchedLengthGroup("SOLO_GRP", List.of("SOLO", "MISSING"), 100_000L, 0.0, 0L, 3.0));
    MatchedGroupTuner.GroupTuningReport soloReport = MatchedGroupTuner.tune(board);
    assertEquals(0, soloReport.groupsAttempted());

    // Explicit targetLengthNm > longest member tunes both members up to target
    board.rules.setDefaultMeanderConstraint(
        app.freerouting.rules.MeanderPatternType.SINGLE_TRACK,
        new app.freerouting.rules.NetMeanderConstraint(
            2_000.0, 50_000.0, 6_000.0, app.freerouting.rules.CornerStyle.FILLET, 80.0, false));
    Net a = board.rules.nets.add("BUS_A", 1, false);
    Net b = board.rules.nets.add("BUS_B", 1, false);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 250_000), new IntPoint(250_000, 250_000)),
        0,
        1_000,
        new int[] {a.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 400_000), new IntPoint(270_000, 400_000)),
        0,
        1_000,
        new int[] {b.netNumber},
        0,
        FixedState.UNFIXED);
    // Target = 28 mm (28,000,000 nm), longer than both 20 mm and 22 mm
    board.rules.matchedLengthGroups.add(
        new MatchedLengthGroup(
            "EXPLICIT_TARGET", List.of("BUS_A", "BUS_B"), 250_000L, 0.0, 28_000_000L, 3.0));

    // Cancelled run must exit immediately with 0 meanders
    MatchedGroupTuner.GroupTuningReport cancelled = MatchedGroupTuner.tune(board, () -> true);
    assertEquals(0, cancelled.totalMeandersInserted());

    MatchedGroupTuner.GroupTuningReport tuned = MatchedGroupTuner.tune(board);
    assertEquals(1, tuned.groupsAttempted());
    assertEquals(1, tuned.groupsMatched());
    assertTrue(tuned.totalMeandersInserted() >= 2);
  }

  @Test
  void skipsExplicitTimeDomainGroupWithoutApplicableDelayModel() {
    RoutingBoard board = createTwoLayerBoard();
    // Profile specifies delay only for In9.Cu (absent on this 2-layer board), so delay on F.Cu is
    // unmeasurable and must return null instead of 0.0 ps.
    TuningProfile unrelatedLayerProfile =
        new TuningProfile(
            "UNRELATED",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("In9.Cu", "In10.Cu", null, 200.0, 65.0)),
            0.0,
            List.of());
    board.rules.tuningProfiles.add(unrelatedLayerProfile);
    NetClass cls = board.rules.appendNetClass("NO_DELAY_MODEL");
    cls.setTuningProfileName("UNRELATED");

    Net a = board.rules.nets.add("TD_A", 1, false);
    Net b = board.rules.nets.add("TD_B", 1, false);
    a.setClass(cls);
    b.setClass(cls);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {a.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(450_000, 200_000)),
        0,
        1_000,
        new int[] {b.netNumber},
        0,
        FixedState.UNFIXED);

    assertEquals(
        null,
        a.getLogicalEffectiveDelayPs(),
        "Net with no matching layer velocity model must report null delay, not 0.0 ps");

    board.rules.matchedLengthGroups.add(
        new MatchedLengthGroup(
            "TD_GROUP", List.of("TD_A", "TD_B"), 0L, 5.0, 0L, 3.0, 150.0, 5.0, 0.0));

    MatchedGroupTuner.GroupTuningReport report = MatchedGroupTuner.tune(board);
    assertEquals(
        0,
        report.totalMeandersInserted(),
        "Explicit time-domain group lacking delay models must not fall back to physical tuning");

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    assertEquals(
        0,
        drc.getAllMatchedGroupViolations().size(),
        "Explicit time-domain group lacking delay models must be skipped instead of checked in nm");
    var summary = drc.generateSummary();
    assertEquals(
        1,
        summary.unevaluableHighSpeedRulesCount,
        "Summary must explicitly report unevaluable time-domain rules instead of silent 0");
    assertEquals(1, summary.unevaluableHighSpeedRules.size());
    assertTrue(
        summary.violations.stream()
            .anyMatch(
                v -> "unevaluable_high_speed_rule".equals(v.type) && "warning".equals(v.severity)));
    assertEquals(
        2,
        summary.highSpeedNets.size(),
        "Summary highSpeedNets should include TD_A and TD_B participating in the matched group");
  }

  @Test
  void evaluatesDiffPairSkewAcrossSplitFromToSubnetsAndSuppressesWhenIncomplete() {
    RoutingBoard board = createTwoLayerBoard();
    TuningProfile profile =
        new TuningProfile(
            "DP_SPLIT_65",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "B.Cu", null, 200.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass cls = board.rules.appendNetClass("DP_SPLIT_CLASS");
    cls.setTuningProfileName("DP_SPLIT_65");

    Net posSub1 = board.rules.nets.add("DP_SPLIT_P", 1, false);
    Net posSub2 = board.rules.nets.add("DP_SPLIT_P", 2, false);
    Net negSub1 = board.rules.nets.add("DP_SPLIT_N", 1, false);
    Net negSub2 = board.rules.nets.add("DP_SPLIT_N", 2, false);
    posSub1.setClass(cls);
    posSub2.setClass(cls);
    negSub1.setClass(cls);
    negSub2.setClass(cls);

    // Positive logical net: subnet 1 = 20 mm, subnet 2 = 10 mm (total 30 mm = 195 ps)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {posSub1.netNumber},
        0,
        FixedState.UNFIXED);

    // Two pins on posSub2 with no connecting trace -> incomplete sibling must suppress skew
    board.library.packages = new app.freerouting.core.library.Packages(board.library.padstacks);
    Padstack padstack = board.library.padstacks.add(new Circle(IntPoint.ZERO, 2_000), 0, 0);
    Package pkg =
        board.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", padstack.id, Vector.ZERO, 0)});
    Component p1 = board.components.add(new IntPoint(50_000, 200_000), 0, true, pkg);
    Component p2 = board.components.add(new IntPoint(150_000, 200_000), 0, true, pkg);
    board.insertPin(p1.id, 0, new int[] {posSub2.netNumber}, 0, FixedState.UNFIXED);
    board.insertPin(p2.id, 0, new int[] {posSub2.netNumber}, 0, FixedState.UNFIXED);

    // Negative logical net: subnet 1 = 15 mm, subnet 2 = 5 mm (total 20 mm = 130 ps)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 300_000), new IntPoint(200_000, 300_000)),
        0,
        1_000,
        new int[] {negSub1.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 400_000), new IntPoint(100_000, 400_000)),
        0,
        1_000,
        new int[] {negSub2.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            posSub1, negSub1, "DP_SPLIT", 150_000L, 100_000L, 1_000_000L, board.communication));

    DesignRulesChecker incompleteDrc =
        new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    incompleteDrc.calculateAllIncompletes();
    assertEquals(
        0,
        incompleteDrc.getAllDiffPairSkewViolations().size(),
        "Incomplete sibling subnet must suppress diff-pair skew violation");

    // Route the 10 mm trace connecting posSub2 pins so all subnets are complete
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(150_000, 200_000)),
        0,
        1_000,
        new int[] {posSub2.netNumber},
        0,
        FixedState.UNFIXED);

    DesignRulesChecker completeDrc =
        new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    completeDrc.calculateAllIncompletes();
    var violations = completeDrc.getAllDiffPairSkewViolations();
    assertEquals(1, violations.size());
    var v = violations.get(0);
    assertEquals(30.0, v.positiveLengthMm(), 0.05);
    assertEquals(20.0, v.negativeLengthMm(), 0.05);
    assertEquals(10.0, v.skewMm(), 0.05);
    assertEquals(65.0, v.skewPs(), 0.5);
  }

  @Test
  void evaluatesDiffPairCouplingAcrossSplitFromToSubnets() {
    RoutingBoard board = createTwoLayerBoard();
    Net posSub1 = board.rules.nets.add("DP_COUPLE_P", 1, false);
    Net posSub2 = board.rules.nets.add("DP_COUPLE_P", 2, false);
    Net negSub1 = board.rules.nets.add("DP_COUPLE_N", 1, false);
    Net negSub2 = board.rules.nets.add("DP_COUPLE_N", 2, false);

    // Subnet 1 pair is tightly coupled on layer 0 (hw=1000, centerDist=3500 -> edgeGap=1500=150um)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {posSub1.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 103_500), new IntPoint(250_000, 103_500)),
        0,
        1_000,
        new int[] {negSub1.netNumber},
        0,
        FixedState.UNFIXED);

    // Subnet 2 pair has a cross-layer split (pos on layer 0, neg on layer 1)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 300_000), new IntPoint(200_000, 300_000)),
        0,
        1_000,
        new int[] {posSub2.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 300_000), new IntPoint(200_000, 300_000)),
        1,
        1_000,
        new int[] {negSub2.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            posSub1, negSub1, "DP_COUPLE", 150_000L, 100_000L, 1_000_000L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var couplingViolations = drc.getAllDiffPairCouplingViolations();
    assertEquals(1, couplingViolations.size());
    assertTrue(couplingViolations.get(0).layerMismatch());
  }

  @Test
  void doesNotDoubleCountSharedTraceAcrossSplitSubnets() {
    RoutingBoard board = createTwoLayerBoard();
    TuningProfile profile =
        new TuningProfile(
            "SHARED_65",
            TuningProfileType.SINGLE,
            50.0,
            true,
            List.of(new TrackPropagation("F.Cu", "B.Cu", null, 200.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass cls = board.rules.appendNetClass("SHARED_CLASS");
    cls.setTuningProfileName("SHARED_65");

    Net posSub1 = board.rules.nets.add("SHARED_P", 1, false);
    Net posSub2 = board.rules.nets.add("SHARED_P", 2, false);
    Net negNet = board.rules.nets.add("SHARED_N", 1, false);
    posSub1.setClass(cls);
    posSub2.setClass(cls);
    negNet.setClass(cls);

    // Single 20 mm trace shared by both posSub1 and posSub2 must be counted once (20 mm / 130 ps)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {posSub1.netNumber, posSub2.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(250_000, 200_000)),
        0,
        1_000,
        new int[] {negNet.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            posSub1, negNet, "SHARED_DP", 150_000L, 100_000L, 1_000_000L, board.communication));

    assertEquals(200_000.0, posSub1.getLogicalEffectiveLengthBoardUnits(), 0.5);
    assertEquals(130.0, posSub1.getLogicalEffectiveDelayPs(), 0.5);

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(
        0,
        drc.getAllDiffPairSkewViolations().size(),
        "Shared trace across subnets must not be double-counted into a false skew violation");
  }
}
