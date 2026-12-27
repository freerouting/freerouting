package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.signalintegrity.adapter.BasicBoardPhysicsAdapter;
import app.freerouting.board.signalintegrity.adapter.BoardDeltaJournal;
import app.freerouting.board.signalintegrity.model.BoardCoordSpace;
import app.freerouting.board.signalintegrity.model.ItemKind;
import app.freerouting.board.signalintegrity.model.LayerSpec;
import app.freerouting.board.signalintegrity.model.LayerStackup;
import app.freerouting.board.signalintegrity.model.SpanRecord;
import app.freerouting.board.signalintegrity.query.MoveTelemetry;
import app.freerouting.board.signalintegrity.query.NetGroupingPort;
import app.freerouting.board.signalintegrity.query.PourContainment;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineArea;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import java.io.ByteArrayInputStream;
import java.io.ObjectInputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for model, stackup, spatial adapter, pour probing, and delta rollback. */
class BoardPhysicsAdapterAndJournalTest {

  private static RoutingBoard createBoard(Layer[] layers, IntBox outline) {
    LayerStructure layerStructure = new LayerStructure(layers);
    ClearanceMatrix clearances = ClearanceMatrix.getDefaultInstance(layerStructure, 100);
    BoardRules rules = new BoardRules(layerStructure, clearances);
    Communication communication = new Communication();
    PolylineShape[] shapes = outline != null ? new PolylineShape[] {outline} : new PolylineShape[0];
    IntBox bounds = outline != null ? outline : IntBox.EMPTY;
    RoutingBoard board = new RoutingBoard(bounds, layerStructure, shapes, 0, rules, communication);
    board.library.padstacks = new Padstacks(layerStructure);
    return board;
  }

  @Test
  void coordSpaceClampsExtremeBoundsWithoutOverflow() {
    assertEquals(Integer.MIN_VALUE, BoardCoordSpace.clampToInt(Long.MIN_VALUE));
    assertEquals(Integer.MAX_VALUE, BoardCoordSpace.clampToInt(Long.MAX_VALUE));
    assertEquals(Integer.MIN_VALUE, BoardCoordSpace.clampToInt(-1e20));
    assertEquals(Integer.MAX_VALUE, BoardCoordSpace.clampToInt(1e20));
    assertEquals(0, BoardCoordSpace.clampToInt(Double.NaN));

    assertTrue(
        BoardCoordSpace.boxesWithinDistance(
            Integer.MAX_VALUE - 200L,
            0,
            Integer.MAX_VALUE - 100L,
            100,
            Integer.MAX_VALUE - 50L,
            0,
            Integer.MAX_VALUE,
            100,
            60.0));
    assertFalse(
        BoardCoordSpace.boxesWithinDistance(
            Integer.MIN_VALUE,
            0,
            Integer.MIN_VALUE + 10L,
            10,
            Integer.MAX_VALUE - 10L,
            0,
            Integer.MAX_VALUE,
            10,
            1000.0));

    assertTrue(BoardCoordSpace.spansOverlap(0, 2, 2, 3));
    assertFalse(BoardCoordSpace.spansOverlap(0, 1, 2, 3));
  }

  @Test
  void layerStackupDistinguishesAbsentAndPresentMetadata() {
    LayerSpec l0 = LayerSpec.geometryOnly(0, true, 0.0);
    LayerSpec l1 = LayerSpec.geometryOnly(1, false, null);
    LayerStackup partial = new LayerStackup(List.of(l0, l1));

    assertFalse(partial.hasCompleteZ());
    assertFalse(partial.hasCompleteDielectric());
    assertNull(partial.verticalDistanceMm(0, 1));
    assertEquals(0.0, partial.verticalDistanceMm(0, 0));

    LayerSpec p0 = new LayerSpec(0, true, 0.0, 35.0, 200.0, 4.2, true);
    LayerSpec p1 = new LayerSpec(1, false, 0.235, 35.0, null, null, false);
    LayerStackup complete = new LayerStackup(List.of(p0, p1));

    assertTrue(complete.hasCompleteZ());
    assertTrue(complete.hasCompleteDielectric());
    assertEquals(0.235, complete.verticalDistanceMm(0, 1), 1e-9);

    assertThrows(
        IllegalArgumentException.class, () -> new LayerSpec(0, true, 0.0, -1.0, 200.0, 4.2, true));
    assertThrows(
        IllegalArgumentException.class,
        () -> new LayerSpec(0, true, Double.NaN, 35.0, 200.0, 4.2, true));
  }

  @Test
  void adapterClassifiesFullTaxonomyAndPartialViaSpans() {
    Layer[] layers = {
      new Layer("Top", true, 0.0),
      new Layer("GND", false, 0.2),
      new Layer("In1", true, 0.8),
      new Layer("Bot", true, 1.6)
    };
    RoutingBoard board = createBoard(layers, new IntBox(-10_000, -10_000, 10_000, 10_000));
    board.rules.nets.add("N1", 1, false);
    board.rules.nets.add("N2", 1, false);
    board.rules.nets.add("GND", 1, true);

    // Trace on layer 0
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(0, 0), new IntPoint(5000, 0)}),
        0,
        150,
        new int[] {1},
        1,
        FixedState.UNFIXED);

    // Blind via spanning layers [0, 1] and buried via spanning [2, 3] stacked at same (x, y)
    IntBox pad = new IntBox(-250, -250, 250, 250);
    Padstack blindStack =
        board.library.padstacks.add("blind_0_1", new IntBox[] {pad, pad, null, null}, true, true);
    Padstack buriedStack =
        board.library.padstacks.add("buried_2_3", new IntBox[] {null, null, pad, pad}, true, true);
    Via blind =
        new Via(
            blindStack,
            new IntPoint(2000, 2000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via buried =
        new Via(
            buriedStack,
            new IntPoint(2000, 2000),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(blind);
    board.insertItem(buried);

    // Concrete ObstacleArea (base class keepout) and ViaObstacleArea
    ObstacleArea baseKeepout =
        new ObstacleArea(
            new IntBox(-5000, -5000, -4000, -4000),
            0,
            Vector.ZERO,
            0.0,
            false,
            1,
            0,
            0,
            "base_keepout",
            FixedState.UNFIXED,
            board);
    ViaObstacleArea viaKeepout =
        new ViaObstacleArea(
            new IntBox(4000, -5000, 5000, -4000),
            0,
            Vector.ZERO,
            0.0,
            false,
            1,
            0,
            0,
            "via_keepout",
            FixedState.UNFIXED,
            board);
    board.insertItem(baseKeepout);
    board.insertItem(viaKeepout);

    // ConductionArea on layer 1 with an interior cutout hole
    PolylineArea pourWithHole =
        new PolylineArea(
            new IntBox(-8000, -8000, 8000, 8000),
            new PolylineShape[] {new IntBox(-1000, -1000, 1000, 1000)});
    ConductionArea pour =
        new ConductionArea(
            pourWithHole,
            1,
            Vector.ZERO,
            0.0,
            false,
            new int[] {3},
            1,
            0,
            0,
            "gnd_pour",
            false,
            FixedState.UNFIXED,
            board);
    board.insertItem(pour);

    NetGroupingPort grouping =
        new NetGroupingPort() {
          @Override
          public int groupIdForNet(int netNo) {
            return (netNo == 1 || netNo == 2) ? 1 : -1;
          }

          @Override
          public boolean areGrouped(int netA, int netB) {
            return (netA == 1 && netB == 2) || (netA == 2 && netB == 1);
          }
        };

    BasicBoardPhysicsAdapter adapter = BasicBoardPhysicsAdapter.fromBoard(board, grouping);
    assertTrue(adapter.stackup().hasCompleteZ());
    assertFalse(adapter.stackup().hasCompleteDielectric());
    assertEquals(0.2, adapter.stackup().verticalDistanceMm(0, 1), 1e-9);
    assertTrue(adapter.netGroups().areGrouped(1, 2));
    assertFalse(adapter.netGroups().areGrouped(1, 3));

    // Only blind via overlaps [0, 1]; only buried via overlaps [2, 3].
    List<SpanRecord> out = new ArrayList<>();
    adapter.querySpanOverlaps(1500, 1500, 2500, 2500, 0, 1, out);
    assertEquals(1, out.size());
    assertEquals(blind.getId(), out.get(0).itemId());
    assertEquals(ItemKind.VIA, out.get(0).kind());

    out.clear();
    adapter.querySpanOverlaps(1500, 1500, 2500, 2500, 2, 3, out);
    assertEquals(1, out.size());
    assertEquals(buried.getId(), out.get(0).itemId());

    // Concrete ObstacleArea and ViaObstacleArea both classify distinctly.
    out.clear();
    adapter.queryVerticalWindow(-6000, -6000, 6000, -3000, 0, 0, out);
    assertTrue(out.stream().anyMatch(r -> r.kind() == ItemKind.KEEPOUT));
    assertTrue(out.stream().anyMatch(r -> r.kind() == ItemKind.VIA_KEEPOUT));

    // Raw ConductionArea probing handles interior copper, hole cutout, edge margin, and outside.
    assertEquals(PourContainment.INSIDE_COPPER, adapter.probePour(4000, 4000, 1, 200));
    assertEquals(PourContainment.INSIDE_HOLE, adapter.probePour(0, 0, 1, 200));
    assertEquals(PourContainment.NEAR_EDGE, adapter.probePour(7900, 0, 1, 200));
    assertEquals(PourContainment.OUTSIDE, adapter.probePour(9500, 9500, 1, 200));
    assertEquals(PourContainment.OUTSIDE, adapter.probePour(4000, 4000, 0, 200));
  }

  @Test
  void deltaJournalRollbackMatchesSerializedBoardSnapshot() throws Exception {
    Layer[] layers = {new Layer("Top", true, 0.0), new Layer("Bot", true, 1.6)};
    RoutingBoard board = createBoard(layers, new IntBox(0, 0, 10_000, 10_000));

    PolylineTrace original =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 1000), new IntPoint(6000, 1000)}),
            0,
            150,
            new int[] {1},
            1,
            FixedState.UNFIXED);

    byte[] serialized = board.serialize(false);
    RoutingBoard reference;
    try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(serialized))) {
      reference = (RoutingBoard) in.readObject();
    }

    int expectedIncomplete = reference.routingLedger().incompleteCount();
    int expectedViolations =
        new DesignRulesChecker(reference, null).getAllClearanceViolations().size();

    BoardDeltaJournal journal = new BoardDeltaJournal(board);
    board.removeItem(original);
    PolylineTrace replacement =
        board.insertTraceWithoutCleaning(
            new Polyline(new Point[] {new IntPoint(1000, 2000), new IntPoint(6000, 2000)}),
            0,
            150,
            new int[] {1},
            1,
            FixedState.UNFIXED);
    journal.recordReplacement(original, replacement);
    assertEquals(1, journal.size());

    assertEquals(1, journal.rollback());
    assertEquals(0, journal.rollback()); // idempotent

    assertEquals(expectedIncomplete, board.routingLedger().incompleteCount());
    assertEquals(
        expectedViolations, new DesignRulesChecker(board, null).getAllClearanceViolations().size());
    assertEquals(1, board.getTraces().size());
    Trace restored = board.getTraces().iterator().next();
    assertEquals(original.getId(), restored.getId());
    assertEquals(original.firstCorner(), restored.firstCorner());
    assertEquals(original.lastCorner(), restored.lastCorner());

    MoveTelemetry telemetry = new MoveTelemetry();
    telemetry.recordAccepted();
    telemetry.recordRolledBack();
    assertEquals(1, telemetry.accepted());
    assertEquals(1, telemetry.rolledBack());
    telemetry.reset();
    assertEquals(0, telemetry.accepted());
  }
}
