package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.operators.DegreeTwoViaNudgingOperator;
import app.freerouting.board.signalintegrity.operators.MoveOutcome;
import app.freerouting.board.signalintegrity.operators.OperatorContext;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.scoring.ObjectiveWeights;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.AntipadWall;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ForeignViaPair;
import app.freerouting.board.signalintegrity.structure.StructuralContext.GroupKind;
import app.freerouting.board.signalintegrity.structure.StructuralContext.NetGroupClassification;
import app.freerouting.board.state.Communication;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link DegreeTwoViaNudgingOperator}. */
class DegreeTwoViaNudgingOperatorTest {

  private static RoutingBoard createBoard() {
    LayerStructure ls =
        new LayerStructure(
            new Layer[] {new Layer("Top", true), new Layer("In1", true), new Layer("Bot", true)});
    BoardRules rules = new BoardRules(ls, ClearanceMatrix.getDefaultInstance(ls, 100));
    IntBox box = new IntBox(0, 0, 30_000, 30_000);
    RoutingBoard board =
        new RoutingBoard(box, ls, new PolylineShape[] {box}, 0, rules, new Communication());
    board.library.padstacks = new Padstacks(ls);
    return board;
  }

  @Test
  void nudgesDegreeTwoViaAwayFromForeignViaAndRollsBackCleanly() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("SIG1", 1, false);
    board.rules.nets.add("SIG2", 1, false);

    IntBox pad = new IntBox(-200, -200, 200, 200);
    Padstack stack = board.library.padstacks.add("via", new IntBox[] {pad, pad, pad}, true, true);

    Via v1 =
        new Via(
            stack,
            new IntPoint(10_000, 10_000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via v2 =
        new Via(
            stack,
            new IntPoint(11_000, 10_000),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(v1);
    board.insertItem(v2);

    // Attach exactly 2 traces to v1 (layer 0 left, layer 2 right)
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(5000, 5000), new IntPoint(10_000, 10_000)}),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(10_000, 10_000), new IntPoint(15_000, 15_000)}),
        2,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);

    StructuralContext structural =
        new StructuralContext(
            board.getRevision(),
            0L,
            null,
            null,
            null,
            null,
            new ForeignViaPair[] {new ForeignViaPair(v1.getId(), v2.getId(), 1, 2, 0, 2, 1000.0)},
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
            AngleRestriction.NONE);

    MoveOutcome outcome = new DegreeTwoViaNudgingOperator(500, 4).apply(ctx);
    assertEquals(1, outcome.accepted());
    assertNull(board.getItem(v1.getId()));
    assertEquals(3, journal.size()); // 1 via + 2 re-attached traces
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());

    // Confirm moved via increased distance from v2 and kept both traces attached
    Via moved = null;
    for (Via v : board.getVias()) {
      if (v.getId() != v2.getId()) {
        moved = v;
      }
    }
    assertNotNull(moved);
    IntPoint movedCenter = (IntPoint) moved.getCenter();
    double movedDist = Math.hypot(movedCenter.x - 11_000, movedCenter.y - 10_000);
    assertTrue(movedDist > 1000.0, "Expected distance from v2 to increase, got " + movedDist);
    assertEquals(2, moved.getNormalContacts().size());

    // Exact rollback restores original via + traces
    assertEquals(3, journal.rollback());
    assertNotNull(board.getItem(v1.getId()));
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());
  }

  @Test
  void respectsAngleRestrictionLockedNetsFixedAndEscapeViaGuards() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("SIG1", 1, false);
    board.rules.nets.add("SIG2", 1, false);

    IntBox pad = new IntBox(-200, -200, 200, 200);
    Padstack stack = board.library.padstacks.add("via", new IntBox[] {pad, pad, pad}, true, true);

    Via v1 =
        new Via(
            stack,
            new IntPoint(10_000, 10_000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via v2 =
        new Via(
            stack,
            new IntPoint(11_000, 10_000),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(v1);
    board.insertItem(v2);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(5000, 5000), new IntPoint(10_000, 10_000)}),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(10_000, 10_000), new IntPoint(15_000, 15_000)}),
        2,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);

    StructuralContext baseCtx =
        new StructuralContext(
            board.getRevision(),
            0L,
            null,
            null,
            null,
            null,
            new ForeignViaPair[] {new ForeignViaPair(v1.getId(), v2.getId(), 1, 2, 0, 2, 1000.0)},
            null,
            null);

    // 1. NINETY_DEGREE rejects diagonal reattachments
    MoveTelemetry angleTelemetry = new MoveTelemetry();
    OperatorContext orthoCtx =
        new OperatorContext(
            board,
            baseCtx,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            new BoardDeltaJournal(board),
            angleTelemetry,
            null,
            AngleRestriction.NINETY_DEGREE);
    assertEquals(0, new DegreeTwoViaNudgingOperator(500, 4).apply(orthoCtx).accepted());
    assertTrue(angleTelemetry.rejectedAngle() > 0);
    assertNotNull(board.getItem(v1.getId()));

    // 2. Locked CONFIRMED_HINT group refuses to nudge via
    StructuralContext lockedCtx =
        new StructuralContext(
            board.getRevision(),
            0L,
            null,
            null,
            new NetGroupClassification[] {
              new NetGroupClassification(
                  1, GroupKind.CONFIRMED_HINT, new int[] {1}, 0.0, 0.0, 0.0, 0.0)
            },
            null,
            new ForeignViaPair[] {new ForeignViaPair(v1.getId(), v2.getId(), 1, 2, 0, 2, 1000.0)},
            null,
            null);
    OperatorContext lockedOpCtx =
        new OperatorContext(
            board,
            lockedCtx,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            new BoardDeltaJournal(board),
            new MoveTelemetry(),
            null,
            AngleRestriction.NONE);
    assertEquals(0, new DegreeTwoViaNudgingOperator(500, 4).apply(lockedOpCtx).accepted());
    assertNotNull(board.getItem(v1.getId()));

    // 3. Escape via flag refuses to nudge
    v1.isEscapeVia = true;
    OperatorContext escapeOpCtx =
        new OperatorContext(
            board,
            baseCtx,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            new BoardDeltaJournal(board),
            new MoveTelemetry(),
            null,
            AngleRestriction.NONE);
    assertEquals(0, new DegreeTwoViaNudgingOperator(500, 4).apply(escapeOpCtx).accepted());
    v1.isEscapeVia = false;

    // 4. SHOVE_FIXED refuses to nudge
    v1.setFixedState(FixedState.SHOVE_FIXED);
    assertEquals(0, new DegreeTwoViaNudgingOperator(500, 4).apply(escapeOpCtx).accepted());
    assertNotNull(board.getItem(v1.getId()));
  }

  @Test
  void nudgesAwayFromAntipadWallAndRestoresOnBlockedClearance() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("SIG1", 1, false);
    board.rules.nets.add("SIG2", 1, false);

    IntBox pad = new IntBox(-200, -200, 200, 200);
    Padstack stack = board.library.padstacks.add("via", new IntBox[] {pad, pad, pad}, true, true);
    Via v1 =
        new Via(
            stack,
            new IntPoint(10_000, 10_000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(v1);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(15_000, 10_000), new IntPoint(10_000, 10_000)}),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(10_000, 10_000), new IntPoint(15_000, 10_000)}),
        2,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);

    // Block (-x), (+y), (-y) so only (+x) would move away from wall centered at (9000, 10000)
    Via blockLeft =
        new Via(
            stack,
            new IntPoint(9500, 10_000),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via blockUp =
        new Via(
            stack,
            new IntPoint(10_000, 10_500),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via blockDown =
        new Via(
            stack,
            new IntPoint(10_000, 9500),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(blockLeft);
    board.insertItem(blockUp);
    board.insertItem(blockDown);

    StructuralContext wallCtx =
        new StructuralContext(
            board.getRevision(),
            0L,
            null,
            new AntipadWall[] {
              new AntipadWall(0, 1, new int[] {v1.getId()}, 8500, 9500, 9500, 10_500, 1)
            },
            null,
            null,
            null,
            null,
            null);

    BoardDeltaJournal journal = new BoardDeltaJournal(board);
    OperatorContext opCtx =
        new OperatorContext(
            board,
            wallCtx,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            journal,
            new MoveTelemetry(),
            null,
            AngleRestriction.NONE);

    MoveOutcome outcome = new DegreeTwoViaNudgingOperator(500, 4).apply(opCtx);
    assertEquals(1, outcome.accepted());
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());
    assertEquals(3, journal.size());
  }

  @Test
  void refusesToNudgeStackedDisjointLayerVia() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("SIG1", 1, false);
    board.rules.nets.add("SIG2", 1, false);

    IntBox pad = new IntBox(-200, -200, 200, 200);
    // Disjoint layer spans: [0, 0] and [2, 2] at the same center
    Padstack topStack =
        board.library.padstacks.add("top", new IntBox[] {pad, null, null}, true, true);
    Padstack botStack =
        board.library.padstacks.add("bot", new IntBox[] {null, null, pad}, true, true);
    Via vTop =
        new Via(
            topStack,
            new IntPoint(10_000, 10_000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via vBot =
        new Via(
            botStack,
            new IntPoint(10_000, 10_000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via other =
        new Via(
            topStack,
            new IntPoint(11_000, 10_000),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(vTop);
    board.insertItem(vBot);
    board.insertItem(other);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(5000, 10_000), new IntPoint(10_000, 10_000)}),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(10_000, 10_000), new IntPoint(10_000, 15_000)}),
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
            null,
            null,
            null,
            new ForeignViaPair[] {
              new ForeignViaPair(vTop.getId(), other.getId(), 1, 2, 0, 0, 1000.0)
            },
            null,
            null);
    OperatorContext opCtx =
        new OperatorContext(
            board,
            structural,
            null,
            ObjectiveWeights.defaults(),
            RulePolicy.defaults(),
            null,
            new BoardDeltaJournal(board),
            new MoveTelemetry(),
            null,
            AngleRestriction.NONE);

    assertEquals(0, new DegreeTwoViaNudgingOperator(500, 4).apply(opCtx).accepted());
    assertNotNull(board.getItem(vTop.getId()));
  }

  @Test
  void refusesToNudgeThreeBranchTViaAndHandlesInterrupt() {
    RoutingBoard board = createBoard();
    board.rules.nets.add("SIG1", 1, false);
    board.rules.nets.add("SIG2", 1, false);

    IntBox pad = new IntBox(-200, -200, 200, 200);
    Padstack stack = board.library.padstacks.add("via", new IntBox[] {pad, pad, pad}, true, true);
    Via tVia =
        new Via(
            stack,
            new IntPoint(10_000, 10_000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via other =
        new Via(
            stack,
            new IntPoint(11_000, 10_000),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(tVia);
    board.insertItem(other);

    for (int l = 0; l <= 2; l++) {
      board.insertTraceWithoutCleaning(
          new Polyline(new Point[] {new IntPoint(5000, 10_000), new IntPoint(10_000, 10_000)}),
          l,
          100,
          new int[] {1},
          1,
          FixedState.UNFIXED);
    }

    StructuralContext structural =
        new StructuralContext(
            board.getRevision(),
            0L,
            null,
            null,
            null,
            null,
            new ForeignViaPair[] {
              new ForeignViaPair(tVia.getId(), other.getId(), 1, 2, 0, 2, 1000.0)
            },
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
            AngleRestriction.NONE);

    assertEquals(0, new DegreeTwoViaNudgingOperator(500, 4).apply(ctx).accepted());
    assertNotNull(board.getItem(tVia.getId()));

    Thread.currentThread().interrupt();
    try {
      assertTrue(new DegreeTwoViaNudgingOperator(500, 4).apply(ctx).cancelled());
    } finally {
      Thread.interrupted();
    }
  }
}
