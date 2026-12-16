package app.freerouting.board.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import org.junit.jupiter.api.Test;

/** Serialization round-trip tests for {@link RoutingBoard}. */
class RoutingBoardSerializationTest {

  private static RoutingBoard createMinimalRoutingBoard() {
    LayerStructure layerStructure =
        new LayerStructure(new Layer[] {new Layer("top", true), new Layer("bottom", true)});
    IntBox bounds = new IntBox(0, 0, 10000, 10000);
    TileShape tile = bounds.toSimplex();
    PolylineShape[] outlineShapes = new PolylineShape[] {tile};
    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 10);
    BoardRules rules = new BoardRules(layerStructure, clearanceMatrix);
    rules.createDefaultNetClass();
    Communication communication = new Communication();
    return new RoutingBoard(bounds, layerStructure, outlineShapes, 0, rules, communication);
  }

  @Test
  void failureLogIsTransientAndReinitializedEmptyAfterDeserialization() throws Exception {
    RoutingBoard board = createMinimalRoutingBoard();
    Item sampleItem = board.getOutline();
    assertNotNull(sampleItem);

    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, "Transient diagnostic");
    board.failureLog.recordFailure(
        sampleItem, 1, AutorouteAttemptState.FAILED, "Blocked", reason, "NET_1");
    assertEquals(1, board.failureLog.getFailureCount(sampleItem));
    assertEquals(reason, board.failureLog.getNetFailureReasons().get("NET_1"));

    ByteArrayOutputStream bytesOut = new ByteArrayOutputStream();
    try (ObjectOutputStream outputStream = new ObjectOutputStream(bytesOut)) {
      outputStream.writeObject(board);
    }

    RoutingBoard deserialized;
    try (ObjectInputStream inputStream =
        new ObjectInputStream(new ByteArrayInputStream(bytesOut.toByteArray()))) {
      deserialized = (RoutingBoard) inputStream.readObject();
    }

    assertNotNull(deserialized.failureLog, "failureLog must be re-initialized on deserialization");
    assertEquals(0, deserialized.failureLog.getFailureCount(sampleItem));
    assertNull(deserialized.failureLog.getItemFailureReason(sampleItem));
    assertTrue(deserialized.failureLog.getNetFailureReasons().isEmpty());
    assertTrue(deserialized.failureLog.getAllNetFailureCounts().isEmpty());
  }
}
