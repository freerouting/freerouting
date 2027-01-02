package app.freerouting.autoroute.tuning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.rules.TrackPropagation;
import app.freerouting.rules.TuningProfile;
import app.freerouting.rules.TuningProfileType;
import app.freerouting.settings.DesignRulesCheckerSettings;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Unit tests for Workstream 3 length, skew, and phase-matching improvements. */
class Workstream3TuningTest {

  private static RoutingBoard createBoard() {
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
  @DisplayName("Falls back past a blocked first bend to compensate skew on an open segment")
  void fallsBackPastBlockedFirstBendToOpenSegment() {
    RoutingBoard board = createBoard();
    board.rules.setDefaultMeanderConstraint(
        MeanderPatternType.DIFF_PAIR_SKEW,
        new NetMeanderConstraint(2_000.0, 40_000.0, 6_000.0, CornerStyle.CHAMFER, 80.0, true));

    Net posNet = board.rules.nets.add("MB_P", 1, false);
    Net negNet = board.rules.nets.add("MB_N", 1, false);
    Net blocker = board.rules.nets.add("BLOCKER", 1, false);

    // First horizontal leg (x = 50k..150k, y = 200k) is boxed in on both sides by blocker traces.
    // Second horizontal leg (x = 200k..450k, y = 250k) has open space above and below.
    Polyline negPoly =
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 200_000),
              new IntPoint(150_000, 200_000),
              new IntPoint(200_000, 250_000),
              new IntPoint(450_000, 250_000)
            });
    Polyline posPoly =
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 320_000),
              new IntPoint(450_000, 320_000),
              new IntPoint(500_000, 370_000)
            });
    board.insertTrace(posPoly, 0, 1_000, new int[] {posNet.netNumber}, 0, FixedState.UNFIXED);
    board.insertTrace(negPoly, 0, 1_000, new int[] {negNet.netNumber}, 0, FixedState.UNFIXED);

    // Surround the first bend at (150k, 200k) tightly so the primary bend corridor fails,
    // without intersecting negPoly's diagonal leg (150k,200k)->(200k,250k).
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 195_000), new IntPoint(148_000, 195_000)),
        0,
        1_000,
        new int[] {blocker.netNumber},
        0,
        FixedState.USER_FIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 205_000), new IntPoint(145_000, 205_000)),
        0,
        1_000,
        new int[] {blocker.netNumber},
        0,
        FixedState.USER_FIXED);

    board.rules.differentialPairs.add(
        new DifferentialPair(posNet, negNet, "MB_PAIR", 2_000.0, 500.0));

    double skewBefore =
        Math.abs(posNet.getEffectiveLengthBoardUnits() - negNet.getEffectiveLengthBoardUnits());
    DifferentialPairSkewTuner.SkewTuningReport report = DifferentialPairSkewTuner.tune(board);
    double skewAfter =
        Math.abs(posNet.getEffectiveLengthBoardUnits() - negNet.getEffectiveLengthBoardUnits());

    assertEquals(1, report.pairsAttempted());
    assertTrue(report.bumpsInserted() > 0, "Expected tuner to fall back past blocked first bend");
    assertTrue(skewAfter < skewBefore, "Expected skew to decrease after fallback bump");
    assertTrue(
        new DesignRulesChecker(board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Clearance violations must remain 0");
  }

  @Test
  @DisplayName("Distributes large skew across multiple shorter corridors when amplitude is capped")
  void distributesSkewAcrossMultipleCorridors() {
    RoutingBoard board = createBoard();
    // Cap maxAmplitude to 12,000 (1.2 mm) so one short segment cannot absorb the entire 5 mm skew.
    board.rules.setDefaultMeanderConstraint(
        MeanderPatternType.DIFF_PAIR_SKEW,
        new NetMeanderConstraint(2_000.0, 12_000.0, 6_000.0, CornerStyle.CHAMFER, 80.0, true));

    Net posNet = board.rules.nets.add("MS_P", 1, false);
    Net negNet = board.rules.nets.add("MS_N", 1, false);

    // Shorter leg has three short straight segments (each 25,000 units long) separated by jogs,
    // so each corridor can hold only ~1 small bump at maxAmp = 12,000 and spacing = 6,000.
    Polyline negPoly =
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 200_000),
              new IntPoint(75_000, 200_000),
              new IntPoint(95_000, 220_000),
              new IntPoint(120_000, 220_000),
              new IntPoint(140_000, 240_000),
              new IntPoint(165_000, 240_000)
            });
    // Longer leg has ~50,000 units (5 mm) more length than negPoly (~131,568 units).
    Polyline posPoly =
        new Polyline(new Point[] {new IntPoint(50_000, 400_000), new IntPoint(232_000, 400_000)});

    board.insertTrace(posPoly, 0, 1_000, new int[] {posNet.netNumber}, 0, FixedState.UNFIXED);
    board.insertTrace(negPoly, 0, 1_000, new int[] {negNet.netNumber}, 0, FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        new DifferentialPair(posNet, negNet, "MS_PAIR", 2_000.0, 1_000.0));

    double skewBefore =
        Math.abs(posNet.getEffectiveLengthBoardUnits() - negNet.getEffectiveLengthBoardUnits());
    DifferentialPairSkewTuner.SkewTuningReport report = DifferentialPairSkewTuner.tune(board);
    double skewAfter =
        Math.abs(posNet.getEffectiveLengthBoardUnits() - negNet.getEffectiveLengthBoardUnits());

    assertEquals(1, report.pairsAttempted());
    assertTrue(
        report.bumpsInserted() >= 2, "Expected bumps distributed across multiple passes/corridors");
    assertTrue(
        skewAfter < skewBefore * 0.5, "Expected substantial skew reduction across corridors");
    assertTrue(
        new DesignRulesChecker(board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Clearance violations must remain 0");
  }

  @Test
  @DisplayName("Tunes time-domain-only maxSkewPs pair and skips when delay model is absent")
  void tunesMaxSkewPsPairAndSkipsWithoutDelayModel() {
    RoutingBoard board = createBoard();
    board.rules.setDefaultMeanderConstraint(
        MeanderPatternType.DIFF_PAIR_SKEW,
        new NetMeanderConstraint(2_000.0, 40_000.0, 6_000.0, CornerStyle.FILLET, 80.0, true));

    TuningProfile profile =
        new TuningProfile(
            "PS_65",
            TuningProfileType.SINGLE,
            100.0,
            true,
            List.of(new TrackPropagation("F.Cu", "B.Cu", null, 200.0, 65.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(profile);
    NetClass psClass = board.rules.appendNetClass("PS_CLASS");
    psClass.setTuningProfileName("PS_65");

    Net posNet = board.rules.nets.add("PS_P", 1, false);
    Net negNet = board.rules.nets.add("PS_N", 1, false);
    posNet.setClass(psClass);
    negNet.setClass(psClass);

    // 30 mm vs 25 mm -> 5 mm -> 32.5 ps skew; limit = 5.0 ps
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 150_000), new IntPoint(350_000, 150_000)),
        0,
        1_000,
        new int[] {posNet.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 300_000), new IntPoint(300_000, 300_000)),
        0,
        1_000,
        new int[] {negNet.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(
        new DifferentialPair(posNet, negNet, "PS_PAIR", 2_000.0, 0.0, 0.0, 5.0));

    // Also add a time-domain-only pair without a delay model; it must be skipped cleanly.
    NetClass noModelClass = board.rules.appendNetClass("NO_MODEL_CLASS");
    Net noModelP = board.rules.nets.add("NOMOD_P", 1, false);
    Net noModelN = board.rules.nets.add("NOMOD_N", 1, false);
    noModelP.setClass(noModelClass);
    noModelN.setClass(noModelClass);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 500_000), new IntPoint(350_000, 500_000)),
        0,
        1_000,
        new int[] {noModelP.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 600_000), new IntPoint(300_000, 600_000)),
        0,
        1_000,
        new int[] {noModelN.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        new DifferentialPair(noModelP, noModelN, "NOMOD_PAIR", 2_000.0, 0.0, 0.0, 5.0));

    DifferentialPairSkewTuner.SkewTuningReport report = DifferentialPairSkewTuner.tune(board);

    assertEquals(1, report.pairsAttempted(), "Only the pair with a delay model should be tuned");
    assertTrue(report.bumpsInserted() > 0, "Expected bumps inserted on maxSkewPs pair");
    double skewAfterPs = Math.abs(posNet.getEffectiveDelayPs() - negNet.getEffectiveDelayPs());
    assertTrue(skewAfterPs <= 5.0, "Expected time-domain skew <= 5.0 ps, got " + skewAfterPs);
    assertTrue(
        new DesignRulesChecker(board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Clearance violations must remain 0");
  }

  @Test
  @DisplayName(
      "Collectively meanders both legs of a differential pair inside a matched-length group")
  void collectivelyMeandersDiffPairInMatchedGroup() {
    RoutingBoard board = createBoard();
    board.rules.setDefaultMeanderConstraint(
        MeanderPatternType.SINGLE_TRACK,
        new NetMeanderConstraint(2_000.0, 50_000.0, 6_000.0, CornerStyle.FILLET, 80.0, false));
    board.rules.setDefaultMeanderConstraint(
        MeanderPatternType.DIFF_PAIR,
        new NetMeanderConstraint(2_000.0, 50_000.0, 6_000.0, CornerStyle.FILLET, 80.0, false));
    board.rules.setDefaultMeanderConstraint(
        MeanderPatternType.DIFF_PAIR_SKEW,
        new NetMeanderConstraint(2_000.0, 40_000.0, 6_000.0, CornerStyle.CHAMFER, 80.0, true));

    Net dpP = board.rules.nets.add("GRP_DP_P", 1, false);
    Net dpN = board.rules.nets.add("GRP_DP_N", 1, false);
    Net ref = board.rules.nets.add("GRP_REF", 1, false);

    // Pair legs are both 25 mm; reference net is 33 mm.
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 150_000), new IntPoint(300_000, 150_000)),
        0,
        1_000,
        new int[] {dpP.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 300_000), new IntPoint(300_000, 300_000)),
        0,
        1_000,
        new int[] {dpN.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 450_000), new IntPoint(380_000, 450_000)),
        0,
        1_000,
        new int[] {ref.netNumber},
        0,
        FixedState.UNFIXED);

    board.rules.differentialPairs.add(new DifferentialPair(dpP, dpN, "GRP_DP", 2_000.0, 2_000.0));
    board.rules.matchedLengthGroups.add(
        new MatchedLengthGroup(
            "PAIR_WITH_REF", List.of("GRP_DP_P", "GRP_DP_N", "GRP_REF"), 250_000L, 0.0, 0L, 3.0));

    MatchedGroupTuner.GroupTuningReport report = MatchedGroupTuner.tune(board);

    assertEquals(1, report.groupsAttempted());
    assertEquals(1, report.groupsMatched());
    assertTrue(report.totalMeandersInserted() >= 2);

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(0, drc.getAllClearanceViolations().size());
    assertEquals(0, drc.getAllMatchedGroupViolations().size());
    assertEquals(0, drc.getAllDiffPairSkewViolations().size());
  }

  @Test
  @DisplayName(
      "Tunes maxSkewPs when physical maxSkew is also set and uses corridor layer delay factor")
  void tunesMaxSkewPsWithCombinedLimitAndLayerSpecificFactor() {
    RoutingBoard board = createBoard();
    board.rules.setDefaultMeanderConstraint(
        MeanderPatternType.DIFF_PAIR_SKEW,
        new NetMeanderConstraint(2_000.0, 40_000.0, 6_000.0, CornerStyle.FILLET, 80.0, true));

    // Different propagation delays on F.Cu (65 ps/cm) vs B.Cu (100 ps/cm)
    TuningProfile mixedProfile =
        new TuningProfile(
            "MIXED_65_100",
            TuningProfileType.SINGLE,
            100.0,
            true,
            List.of(
                new TrackPropagation("F.Cu", "F.Cu", null, 200.0, 65.0),
                new TrackPropagation("B.Cu", "B.Cu", null, 200.0, 100.0)),
            50.0,
            List.of());
    board.rules.tuningProfiles.add(mixedProfile);
    NetClass mixedClass = board.rules.appendNetClass("MIXED_CLASS");
    mixedClass.setTuningProfileName("MIXED_65_100");

    Net posNet = board.rules.nets.add("MIX_P", 1, false);
    Net negNet = board.rules.nets.add("MIX_N", 1, false);
    posNet.setClass(mixedClass);
    negNet.setClass(mixedClass);

    // Verify layer-specific conversion: 100 ps on F.Cu (65 ps/cm) vs B.Cu (100 ps/cm)
    double fCuBoard = MatchedGroupTuner.deficitPsToBoard(board, negNet, 0, 100.0);
    double bCuBoard = MatchedGroupTuner.deficitPsToBoard(board, negNet, 1, 100.0);
    assertTrue(
        fCuBoard > bCuBoard * 1.4,
        "F.Cu (65 ps/cm) must require more length than B.Cu (100 ps/cm) for the same ps deficit");

    // Equal physical length (25 mm each), but posNet is on B.Cu (250 ps) and negNet is on F.Cu
    // (162.5 ps) -> physical skew = 0 mm, time-domain skew = 87.5 ps!
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 150_000), new IntPoint(300_000, 150_000)),
        1,
        1_000,
        new int[] {posNet.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 300_000), new IntPoint(300_000, 300_000)),
        0,
        1_000,
        new int[] {negNet.netNumber},
        0,
        FixedState.UNFIXED);

    // Both maxSkew (100 mm, already satisfied!) and maxSkewPs (10 ps, violated!) are configured.
    board.rules.differentialPairs.add(
        new DifferentialPair(posNet, negNet, "MIX_PAIR", 2_000.0, 1_000_000.0, 0.0, 10.0));

    DifferentialPairSkewTuner.SkewTuningReport report = DifferentialPairSkewTuner.tune(board);

    assertEquals(1, report.pairsAttempted());
    assertTrue(report.bumpsInserted() > 0);
    double skewAfterPs = Math.abs(posNet.getEffectiveDelayPs() - negNet.getEffectiveDelayPs());
    assertTrue(skewAfterPs <= 10.0, "Expected time-domain skew <= 10.0 ps, got " + skewAfterPs);
    assertTrue(
        new DesignRulesChecker(board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Clearance violations must remain 0");
  }
}
