package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.operators.CollectiveRibbonOperator;
import app.freerouting.board.signalintegrity.operators.MoveOutcome;
import app.freerouting.board.signalintegrity.operators.OperatorContext;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.scoring.ObjectiveWeights;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.GroupKind;
import app.freerouting.board.signalintegrity.structure.StructuralContext.NetGroupClassification;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.datastructures.ShapeTree.TreeEntry;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link CollectiveRibbonOperator} and foreign drill repulsion. */
class CollectiveRibbonOperatorTest {

  private static RoutingBoard createBoard() {
    LayerStructure ls =
        new LayerStructure(new Layer[] {new Layer("Top", true), new Layer("Bot", true)});
    BoardRules rules = new BoardRules(ls, ClearanceMatrix.getDefaultInstance(ls, 100));
    Communication base = new Communication();
    Communication comm =
        new Communication(
            Unit.MM,
            1000,
            base.specctraParserInfo,
            new CoordinateTransform(1000, 0, 0),
            base.idGenerator,
            base.observers);
    IntBox box = new IntBox(0, 0, 30_000, 30_000);
    RoutingBoard board = new RoutingBoard(box, ls, new PolylineShape[] {box}, 0, rules, comm);
    board.library.padstacks = new Padstacks(ls);
    return board;
  }

  private static PolylineTrace insertUShape(
      RoutingBoard board, int netNo, int x1, int x2, int yBase, int yRun, FixedState fixed) {
    return board.insertTraceWithoutCleaning(
        new Polyline(
            new Point[] {
              new IntPoint(x1, yBase),
              new IntPoint(x1, yRun),
              new IntPoint(x2, yRun),
              new IntPoint(x2, yBase)
            }),
        0,
        100,
        new int[] {netNo},
        1,
        fixed);
  }

  @Test
  void shiftsParallelRibbonAwayFromForeignViaWithZeroDrcViolations() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("N1", 1, false);
    board.rules.nets.add("N2", 1, false);
    board.rules.nets.add("VIA_NET", 1, false);

    insertUShape(board, 1, 2800, 9200, 2000, 6000, FixedState.UNFIXED);
    insertUShape(board, 2, 2000, 10_000, 2000, 6800, FixedState.UNFIXED);

    // Foreign via placed just below trace 1 to repel the ribbon upward
    IntBox pad = new IntBox(-200, -200, 200, 200);
    Padstack stack = board.library.padstacks.add("via", new IntBox[] {pad, pad}, true, true);
    board.insertItem(
        new Via(
            stack,
            new IntPoint(6000, 5200),
            new int[] {3},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board));

    List<TreeEntry> scratch = new ArrayList<>();
    int[] scratchIgnoreNet = new int[1];
    double eNear =
        CollectiveRibbonOperator.foreignDrillRepulsion(
            board.searchTreeManager.getDefaultTree(),
            scratch,
            scratchIgnoreNet,
            0,
            1,
            2000,
            6000,
            10_000,
            6000,
            4000);
    double eFar =
        CollectiveRibbonOperator.foreignDrillRepulsion(
            board.searchTreeManager.getDefaultTree(),
            scratch,
            scratchIgnoreNet,
            0,
            1,
            2000,
            7500,
            10_000,
            7500,
            4000);
    assertTrue(eNear > eFar, "Foreign drill repulsion must decay with distance");

    BoardDeltaJournal journal = new BoardDeltaJournal(board);
    MoveTelemetry telemetry = new MoveTelemetry();
    OperatorContext ctx =
        new OperatorContext(
            board,
            null,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            journal,
            telemetry,
            null,
            AngleRestriction.NINETY_DEGREE);

    CollectiveRibbonOperator op = new CollectiveRibbonOperator(500, 4);
    MoveOutcome outcome = op.apply(ctx);
    assertFalse(outcome.cancelled());
    assertTrue(outcome.accepted() >= 1);
    assertEquals(2, journal.size()); // both traces moved atomically
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());

    // Rollback restores exact pre-operator state
    assertEquals(2, journal.rollback());
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());
  }

  @Test
  void respectsLockedTracesConfirmedHintAndInterruptCancellation() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("DP_P", 1, false);
    board.rules.nets.add("OTHER", 1, false);

    PolylineTrace fixed = insertUShape(board, 1, 2000, 8000, 2000, 6000, FixedState.SHOVE_FIXED);
    PolylineTrace other = insertUShape(board, 2, 2000, 8000, 2000, 6800, FixedState.UNFIXED);

    StructuralContext lockedCtx =
        new StructuralContext(
            board.getRevision(),
            0L,
            null,
            null,
            new NetGroupClassification[] {
              new NetGroupClassification(
                  1, GroupKind.CONFIRMED_HINT, new int[] {1, 99}, 0.0, 0.0, 0.0, 0.0)
            },
            null,
            null,
            null,
            null);

    BoardDeltaJournal journal = new BoardDeltaJournal(board);
    OperatorContext ctx =
        new OperatorContext(
            board,
            lockedCtx,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            journal,
            new MoveTelemetry(),
            null,
            AngleRestriction.NINETY_DEGREE);

    CollectiveRibbonOperator op = new CollectiveRibbonOperator(500, 4);
    MoveOutcome outcome = op.apply(ctx);
    assertEquals(0, outcome.accepted());
    assertNotNull(board.getItem(fixed.getId()));
    assertNotNull(board.getItem(other.getId()));

    // Thread interrupt aborts cleanly without mutating the board
    Thread.currentThread().interrupt();
    try {
      MoveOutcome cancelled = op.apply(ctx);
      assertTrue(cancelled.cancelled());
      assertEquals(0, cancelled.accepted());
    } finally {
      Thread.interrupted();
    }
  }
}
