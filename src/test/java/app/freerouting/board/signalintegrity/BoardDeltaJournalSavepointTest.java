package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.operators.MoveOutcome;
import app.freerouting.board.signalintegrity.operators.OperatorContext;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import org.junit.jupiter.api.Test;

/** Unit tests for savepoint journal, revision guard, and operator contracts. */
class BoardDeltaJournalSavepointTest {

  private static RoutingBoard createBoard() {
    LayerStructure ls =
        new LayerStructure(new Layer[] {new Layer("Top", true), new Layer("Bot", true)});
    BoardRules rules = new BoardRules(ls, ClearanceMatrix.getDefaultInstance(ls, 100));
    IntBox box = new IntBox(0, 0, 20_000, 20_000);
    return new RoutingBoard(box, ls, new PolylineShape[] {box}, 0, rules, new Communication());
  }

  @Test
  void boardDeltaJournalSavepointRollbackPreservesEarlierEdits() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("N1", 1, false);
    board.rules.nets.add("N2", 1, false);

    PolylineTrace t1 =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 1000), new IntPoint(5000, 1000)}),
            0,
            100,
            new int[] {1},
            1,
            FixedState.UNFIXED);
    PolylineTrace t2 =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 5000), new IntPoint(5000, 5000)}),
            0,
            100,
            new int[] {2},
            1,
            FixedState.UNFIXED);

    BoardDeltaJournal journal = new BoardDeltaJournal(board);

    // Edit 1 (to keep)
    board.removeItem(t1);
    PolylineTrace t1New =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 1500), new IntPoint(5000, 1500)}),
            0,
            100,
            new int[] {1},
            1,
            FixedState.UNFIXED);
    journal.recordReplacement(t1, t1New);

    int mark = journal.mark();
    assertEquals(1, mark);

    // Edit 2 (to roll back atomically to mark)
    board.removeItem(t2);
    PolylineTrace t2New =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 5500), new IntPoint(5000, 5500)}),
            0,
            100,
            new int[] {2},
            1,
            FixedState.UNFIXED);
    journal.recordReplacement(t2, t2New);

    assertEquals(1, journal.rollbackTo(mark));
    assertEquals(1, journal.size());
    // Edit 1 remains; edit 2 is restored to original t2
    assertNotNull(board.getItem(t1New.getId()));
    assertNotNull(board.getItem(t2.getId()));
    assertEquals(t2.boundingBox().ll, board.getItem(t2.getId()).boundingBox().ll);
    assertEquals(t2.boundingBox().ur, board.getItem(t2.getId()).boundingBox().ur);

    // Full rollback still works (journal was NOT permanently disabled by rollbackTo!)
    assertEquals(1, journal.rollback());
    assertNotNull(board.getItem(t1.getId()));
  }

  @Test
  void parasiticSummaryRevisionAndOperatorContextNullGuardsWork() {
    ParasiticSummary unavail = ParasiticSummary.unavailable();
    assertFalse(unavail.isCurrentForRevision(0L));
    assertTrue(unavail.isCurrentForRevision(-1L));

    RoutingBoard board = createBoard();
    BoardDeltaJournal journal = new BoardDeltaJournal(board);
    assertThrows(
        NullPointerException.class,
        () -> new OperatorContext(null, null, null, null, null, null, journal, null, null, null));
    assertThrows(
        NullPointerException.class,
        () -> new OperatorContext(board, null, null, null, null, null, null, null, null, null));

    OperatorContext ctx =
        new OperatorContext(board, null, unavail, null, null, null, journal, null, null, null);
    assertNotNull(ctx.weights());
    assertNotNull(ctx.policy());
    assertFalse(ctx.isCancelled());
    assertEquals(0, MoveOutcome.NONE.accepted());
  }
}
