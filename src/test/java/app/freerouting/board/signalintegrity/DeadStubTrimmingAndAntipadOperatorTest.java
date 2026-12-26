package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.operators.AntipadAvoidanceOperator;
import app.freerouting.board.signalintegrity.operators.DeadStubTrimmingOperator;
import app.freerouting.board.signalintegrity.operators.MoveOutcome;
import app.freerouting.board.signalintegrity.operators.OperatorContext;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.scoring.ObjectiveWeights;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.AntipadWall;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link DeadStubTrimmingOperator} and {@link AntipadAvoidanceOperator}. */
class DeadStubTrimmingAndAntipadOperatorTest {

  private static RoutingBoard createBoard() {
    LayerStructure ls =
        new LayerStructure(
            new Layer[] {new Layer("Top", true), new Layer("GND", false), new Layer("Bot", true)});
    BoardRules rules = new BoardRules(ls, ClearanceMatrix.getDefaultInstance(ls, 100));
    IntBox box = new IntBox(0, 0, 30_000, 30_000);
    return new RoutingBoard(box, ls, new PolylineShape[] {box}, 0, rules, new Communication());
  }

  @Test
  void trimsUnfixedDanglingStubAndRollsBackCleanly() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("N1", 1, false);
    board.rules.nets.add("LOCKED", 1, false);

    // Unfixed dead floating stub + locked stub
    PolylineTrace stub =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 1000), new IntPoint(4000, 1000)}),
            0,
            100,
            new int[] {1},
            1,
            FixedState.UNFIXED);
    PolylineTrace fixedStub =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 5000), new IntPoint(4000, 5000)}),
            0,
            100,
            new int[] {2},
            1,
            FixedState.SHOVE_FIXED);

    BoardDeltaJournal journal = new BoardDeltaJournal(board);
    OperatorContext ctx =
        new OperatorContext(
            board,
            null,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            journal,
            new MoveTelemetry(),
            null,
            AngleRestriction.NINETY_DEGREE);

    MoveOutcome outcome = new DeadStubTrimmingOperator(8).apply(ctx);
    assertEquals(1, outcome.accepted());
    assertNull(board.getItem(stub.getId()));
    assertNotNull(board.getItem(fixedStub.getId()));
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());

    // Rollback restores exact removed stub
    assertEquals(1, journal.rollback());
    assertNotNull(board.getItem(stub.getId()));
  }

  @Test
  void slidesTraceAwayFromAdjacentLayerAntipadWallWithZeroDrcViolations() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("SIG", 1, false);

    PolylineTrace trace =
        board.insertTraceWithoutCleaning(
            new Polyline(
                new Point[] {
                  new IntPoint(2000, 2000),
                  new IntPoint(2000, 6000),
                  new IntPoint(10_000, 6000),
                  new IntPoint(10_000, 2000)
                }),
            0,
            100,
            new int[] {1},
            1,
            FixedState.UNFIXED);

    StructuralContext structural =
        new StructuralContext(
            board.getRevision(),
            0L,
            null,
            new AntipadWall[] {
              new AntipadWall(1, 0, new int[] {10, 11}, 4000, 5600, 8000, 6200, 2)
            },
            null,
            null,
            null,
            null,
            null);

    BoardDeltaJournal journal = new BoardDeltaJournal(board);
    OperatorContext ctx =
        new OperatorContext(
            board,
            structural,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            journal,
            new MoveTelemetry(),
            null,
            AngleRestriction.NINETY_DEGREE);

    MoveOutcome outcome = new AntipadAvoidanceOperator(500, 4).apply(ctx);
    assertEquals(1, outcome.accepted());
    assertNull(board.getItem(trace.getId()));
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());

    // Thread interrupt aborts cleanly
    Thread.currentThread().interrupt();
    try {
      MoveOutcome cancelled = new AntipadAvoidanceOperator(500, 4).apply(ctx);
      assertTrue(cancelled.cancelled());
    } finally {
      Thread.interrupted();
    }
  }
}
