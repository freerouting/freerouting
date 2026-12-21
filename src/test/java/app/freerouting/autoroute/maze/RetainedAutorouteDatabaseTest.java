package app.freerouting.autoroute.maze;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.expansion.CompleteFreeSpaceExpansionRoom;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.datastructures.TimeLimit;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Tests the autoroute database that is retained between connections. */
class RetainedAutorouteDatabaseTest {

  private static final String DSN =
      """
      (pcb retain (resolution um 1) (unit um)
        (structure (layer top (type signal)) (layer bottom (type signal))
          (boundary (rect pcb 0 0 10000 8000)) (via V) (rule (width 150) (clearance 150)))
        (placement
          (component P (place A 1000 4000 front 0) (place B 9000 4000 front 0)
            (place C 5000 1000 front 0) (place D 5000 7000 front 0)))
        (library
          (image P (pin PAD 1 0 0))
          (padstack PAD (shape (rect top -300 -300 300 300)) (attach off))
          (padstack V (shape (circle top 600)) (shape (circle bottom 600)) (attach off)))
        (network (net N1 (pins A-1 B-1)) (net N2 (pins C-1 D-1))))
      """;

  private static final int NET = 1;
  private static final int CLEARANCE_CLASS = 1;

  private static RoutingBoard readBoard(AngleRestriction angle) {
    var stream = new ByteArrayInputStream(DSN.getBytes(StandardCharsets.UTF_8));
    var result = DsnReader.readBoard(stream, null, null);
    assertInstanceOf(BoardReadResult.Success.class, result);
    var board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    board.rules.setTraceAngleRestriction(angle);
    return board;
  }

  private static AutorouteEngine initRetained(RoutingBoard board) {
    return board.initAutoroute(NET, CLEARANCE_CLASS, null, new TimeLimit(10_000), true);
  }

  /** Completes all free space rooms on the first layer. */
  private static void completeAllRooms(AutorouteEngine engine) {
    engine.addIncompleteExpansionRoom(null, 0, new IntBox(3000, 4000, 3000, 4000));
    for (var room = engine.getFirstIncompleteExpansionRoom();
        room != null;
        room = engine.getFirstIncompleteExpansionRoom()) {
      engine.completeExpansionRoom(room);
    }
  }

  private static List<CompleteFreeSpaceExpansionRoom> rooms(
      AutorouteEngine engine, TileShape shape, int layer) {
    return engine.autorouteSearchTree.overlappingObjects(shape, layer).stream()
        .filter(CompleteFreeSpaceExpansionRoom.class::isInstance)
        .map(CompleteFreeSpaceExpansionRoom.class::cast)
        .toList();
  }

  @ParameterizedTest
  @EnumSource(
      value = AngleRestriction.class,
      names = {"FORTYFIVE_DEGREE", "NINETY_DEGREE"})
  void replacementOfInvalidatedRoomIsCompleted(AngleRestriction angle) {
    var board = readBoard(angle);
    var engine = initRetained(board);
    completeAllRooms(engine);
    var room = rooms(engine, board.getBoundingBox(), 0).getFirst();

    engine.removeCompleteExpansionRoom(room);

    var replacement = engine.getFirstIncompleteExpansionRoom();
    assertNotNull(replacement);
    assertFalse(engine.completeExpansionRoom(replacement).isEmpty());
  }

  @ParameterizedTest
  @EnumSource(
      value = AngleRestriction.class,
      names = {"FORTYFIVE_DEGREE", "NINETY_DEGREE"})
  void replacedRetainedEngineLeavesNoRooms(AngleRestriction angle) {
    var board = readBoard(angle);
    var engine = initRetained(board);
    completeAllRooms(engine);
    assertFalse(rooms(engine, board.getBoundingBox(), -1).isEmpty());

    board.initAutoroute(NET, CLEARANCE_CLASS, null, new TimeLimit(10_000), false);

    assertTrue(rooms(engine, board.getBoundingBox(), -1).isEmpty());
  }

  @ParameterizedTest
  @EnumSource(
      value = AngleRestriction.class,
      names = {"FORTYFIVE_DEGREE", "NINETY_DEGREE"})
  void undoInvalidatesTheRoomsAroundRestoredItems(AngleRestriction angle) {
    var board = readBoard(angle);
    var trace =
        board.insertTraceWithoutCleaning(
            new Polyline(new IntPoint(5000, 1000), new IntPoint(5000, 7000)),
            0,
            75,
            new int[] {2},
            CLEARANCE_CLASS,
            FixedState.UNFIXED);
    var engine = initRetained(board);
    board.generateSnapshot();
    board.removeItem(trace);
    completeAllRooms(engine);

    board.undo(new HashSet<>());

    assertTrue(board.getItems().contains(trace));
    for (int i = 0; i < trace.treeShapeCount(engine.autorouteSearchTree); i++) {
      var shape = trace.getTreeShape(engine.autorouteSearchTree, i);
      assertTrue(rooms(engine, shape, trace.shapeLayer(i)).isEmpty());
    }
  }
}
