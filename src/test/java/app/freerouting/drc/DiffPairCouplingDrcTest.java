package app.freerouting.drc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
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
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.settings.DesignRulesCheckerSettings;
import org.junit.jupiter.api.Test;

/** Unit tests for segment-accurate differential-pair coupling DRC. */
class DiffPairCouplingDrcTest {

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
            new ItemIdGenerator(),
            new BoardObserverAdaptor());
    IntBox bounds = new IntBox(0, 0, 1_000_000, 600_000);
    RoutingBoard board =
        new RoutingBoard(bounds, layerStructure, new PolylineShape[0], 0, rules, comm);
    board.library.padstacks = new Padstacks(layerStructure);
    board.library.packages = new Packages(board.library.padstacks);
    return board;
  }

  @Test
  void fullyCoupledPairHasZeroViolations() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("USB_P", 1, false);
    Net neg = board.rules.nets.add("USB_N", 1, false);
    // hw=1000 each, centerDist=3500 -> edgeGap=1500 (150 um)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 103_500), new IntPoint(250_000, 103_500)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "USB", 150_000L, 100_000L, 1_000_000L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertTrue(drc.getAllDiffPairCouplingViolations().isEmpty());
  }

  @Test
  void detectsPartiallyUncoupledMultiSegmentTrace() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("PCI_P", 1, false);
    Net neg = board.rules.nets.add("PCI_N", 1, false);
    // Coupled for 10 mm (x=50k..150k), then P detours far away for 5 mm + 10 mm
    board.insertTrace(
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 100_000),
              new IntPoint(150_000, 100_000),
              new IntPoint(150_000, 150_000),
              new IntPoint(250_000, 150_000)
            }),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new Point[] {new IntPoint(50_000, 103_500), new IntPoint(250_000, 103_500)}),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "PCI", 150_000L, 100_000L, 2_000_000L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var violations = drc.getAllDiffPairCouplingViolations();
    assertEquals(1, violations.size());
    assertFalse(violations.get(0).layerMismatch());
    assertEquals(15.0, violations.get(0).measuredUncoupledMm(), 0.5);
  }

  @Test
  void detectsPartiallyUncoupledSingleLongSegment() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("MIPI_P", 1, false);
    Net neg = board.rules.nets.add("MIPI_N", 1, false);
    // P is a single 20 mm segment; N couples for 10 mm then splits away at 45 deg
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 103_500),
              new IntPoint(150_000, 103_500),
              new IntPoint(250_000, 203_500)
            }),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "MIPI", 150_000L, 100_000L, 2_000_000L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var violations = drc.getAllDiffPairCouplingViolations();
    assertEquals(1, violations.size());
    assertTrue(
        violations.get(0).measuredUncoupledMm() > 8.0,
        "Expected ~10 mm uncoupled on the diverging half, got "
            + violations.get(0).measuredUncoupledMm());
  }

  @Test
  void doesNotExemptEntireLongTraceTouchingPin() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("ETH_P", 1, false);
    Net neg = board.rules.nets.add("ETH_N", 1, false);
    Padstack padstack = board.library.padstacks.add(new Circle(IntPoint.ZERO, 2_000), 0, 0);
    Package pkg =
        board.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", padstack.id, Vector.ZERO, 0)});
    Component pinComp = board.components.add(new IntPoint(50_000, 100_000), 0, true, pkg);
    board.insertPin(pinComp.id, 0, new int[] {pos.netNumber}, 0, FixedState.UNFIXED);

    // First segment (2 mm) touches the pin (breakout); second segment (10 mm) is far from N
    board.insertTrace(
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 100_000),
              new IntPoint(50_000, 120_000),
              new IntPoint(150_000, 120_000)
            }),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 200_000), new IntPoint(150_000, 200_000)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "ETH", 150_000L, 100_000L, 2_000_000L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var violations = drc.getAllDiffPairCouplingViolations();
    assertEquals(1, violations.size());
    assertEquals(10.0, violations.get(0).measuredUncoupledMm(), 0.5);
  }

  @Test
  void allowsSymmetricUncoupledRunWithinMaxUncoupledLength() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("CAN_P", 1, false);
    Net neg = board.rules.nets.add("CAN_N", 1, false);
    // Coupled for 10 mm, then split symmetrically for 1.5 mm each (max_uncoupled = 2.0 mm)
    board.insertTrace(
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 100_000),
              new IntPoint(150_000, 100_000),
              new IntPoint(150_000, 85_000)
            }),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 103_500),
              new IntPoint(150_000, 103_500),
              new IntPoint(150_000, 118_500)
            }),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "CAN", 150_000L, 100_000L, 2_000_000L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertTrue(
        drc.getAllDiffPairCouplingViolations().isEmpty(),
        "Symmetric 1.5 mm uncoupled split must pass a 2.0 mm max_uncoupled_length limit");
  }

  @Test
  void doesNotMaskMissingPartnerWithNonOverlappingEndpointProximity() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("PROX_P", 1, false);
    Net neg = board.rules.nets.add("PROX_N", 1, false);
    // Collinear/end-to-end proximity with zero projection overlap (gap of 0.1 mm between endpoints)
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(60_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(61_000, 103_500), new IntPoint(71_000, 103_500)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    // maxUncoupledLength = 0 -> uses missingSameLayerPartner fallback
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "PROX", 150_000L, 100_000L, 0L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(1, drc.getAllDiffPairCouplingViolations().size());
  }

  @Test
  void reportsBadGapDeviationEvenWhenAnotherSubintervalMatchesTarget() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("DEV_P", 1, false);
    Net neg = board.rules.nets.add("DEV_N", 1, false);
    // P is 20 mm straight; N matches target gap (0.15 mm) for 10 mm then jumps to 0.40 mm gap
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(
            new Point[] {
              new IntPoint(50_000, 103_500),
              new IntPoint(150_000, 103_500),
              new IntPoint(150_000, 106_000),
              new IntPoint(250_000, 106_000)
            }),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "DEV", 150_000L, 100_000L, 0L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var violations = drc.getAllDiffPairCouplingViolations();
    assertEquals(1, violations.size());
    assertTrue(
        violations.get(0).maxGapDeviationMm() > 0.2,
        "Expected bad gap deviation > 0.2 mm, got " + violations.get(0).maxGapDeviationMm());
  }

  @Test
  void detectsCrossingPartnerThatDipsBelowTargetSpacingMidInterval() {
    RoutingBoard board = createBoard();
    Net pos = board.rules.nets.add("CROSS_P", 1, false);
    Net neg = board.rules.nets.add("CROSS_N", 1, false);
    // P horizontal at y=100k; N crosses diagonally from y=103.5k (exact target) to y=96.5k (exact
    // target on opposite side!), dipping to distance 0 right at the midpoint!
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(250_000, 100_000)),
        0,
        1_000,
        new int[] {pos.netNumber},
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 103_500), new IntPoint(250_000, 96_500)),
        0,
        1_000,
        new int[] {neg.netNumber},
        0,
        FixedState.UNFIXED);
    board.rules.differentialPairs.add(
        DifferentialPair.fromNanometers(
            pos, neg, "CROSS", 150_000L, 100_000L, 2_000_000L, board.communication));

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    var violations = drc.getAllDiffPairCouplingViolations();
    assertEquals(1, violations.size());
    assertTrue(
        violations.get(0).measuredUncoupledMm() > 2.0,
        "Crossing partner must report uncoupled middle span > 2.0 mm, got "
            + violations.get(0).measuredUncoupledMm());
  }
}
