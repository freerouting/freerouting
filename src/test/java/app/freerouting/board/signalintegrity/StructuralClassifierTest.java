package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.signalintegrity.query.NetGroupingPort;
import app.freerouting.board.signalintegrity.structure.StructuralClassifier;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.GroupKind;
import app.freerouting.board.signalintegrity.structure.StructuralContext.NetGroupClassification;
import app.freerouting.board.signalintegrity.structure.StructuralContext.PlaneStatus;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ViaClassification;
import app.freerouting.board.signalintegrity.structure.StructuralContext.ViaKind;
import app.freerouting.board.state.Communication;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StructuralClassifier} covering planes, antipads, vias, pairs, and topology.
 */
class StructuralClassifierTest {

  private static RoutingBoard createBoard(Layer[] layers, IntBox outline) {
    LayerStructure ls = new LayerStructure(layers);
    ClearanceMatrix clearances = ClearanceMatrix.getDefaultInstance(ls, 100);
    BoardRules rules = new BoardRules(ls, clearances);
    Communication base = new Communication();
    Communication comm =
        new Communication(
            Unit.MM,
            1000,
            base.specctraParserInfo,
            new CoordinateTransform(1000, 0, 0),
            base.idGenerator,
            base.observers);
    PolylineShape[] shapes = outline != null ? new PolylineShape[] {outline} : new PolylineShape[0];
    IntBox bounds = outline != null ? outline : IntBox.EMPTY;
    RoutingBoard board = new RoutingBoard(bounds, ls, shapes, 0, rules, comm);
    board.library.padstacks = new Padstacks(ls);
    return board;
  }

  @Test
  void twoLayerPourFreeBoardClassifiesAsNoReferencePlanes() {
    Layer[] layers = {new Layer("Top", true), new Layer("Bot", true)};
    RoutingBoard board = createBoard(layers, new IntBox(0, 0, 10_000, 10_000));
    board.rules.nets.add("N1", 1, false);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(1000, 1000), new IntPoint(5000, 1000)}),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);

    StructuralContext ctx = StructuralClassifier.analyze(board, NetGroupingPort.NONE, null, false);
    assertEquals(2, ctx.planesByLayer().length);
    assertEquals(PlaneStatus.NONE, ctx.planesByLayer()[0].status());
    assertEquals(PlaneStatus.NONE, ctx.planesByLayer()[1].status());
    assertFalse(ctx.isReferencePlaneLayer(0));
    assertEquals(0, ctx.antipadWalls().length);
    assertTrue(ctx.isCurrentForRevision(board.getRevision()));
  }

  @Test
  void classifiesPlanesAntipadWallsViaKindsStubsAndStackedChains() {
    Layer[] layers = {
      new Layer("Top", true, 0.0),
      new Layer("GND", false, 0.2),
      new Layer("PWR", false, 1.0),
      new Layer("Bot", true, 1.6)
    };
    RoutingBoard board = createBoard(layers, new IntBox(0, 0, 20_000, 20_000));
    board.rules.nets.add("SIG1", 1, false);
    board.rules.nets.add("SIG2", 1, false);
    board.rules.nets.add("GND", 1, true);

    // Full GND plane on layer 1
    ConductionArea gndPour =
        new ConductionArea(
            new IntBox(500, 500, 19_500, 19_500),
            1,
            Vector.ZERO,
            0.0,
            false,
            new int[] {3},
            1,
            0,
            0,
            "gnd",
            false,
            FixedState.UNFIXED,
            board);
    board.insertItem(gndPour);

    IntBox pad = new IntBox(-250, -250, 250, 250);
    Padstack thStack =
        board.library.padstacks.add("th", new IntBox[] {pad, pad, pad, pad}, true, true);
    Padstack blindStack =
        board.library.padstacks.add("blind", new IntBox[] {pad, pad, pad, null}, true, true);
    Padstack microStack =
        board.library.padstacks.add("micro", new IntBox[] {pad, pad, null, null}, true, true);
    Padstack buriedStack =
        board.library.padstacks.add("buried", new IntBox[] {null, pad, pad, null}, true, true);

    // Two closely spaced through-hole vias on layer 1 forming an antipad wall
    Via v1 =
        new Via(
            thStack,
            new IntPoint(5000, 5000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via v2 =
        new Via(
            thStack,
            new IntPoint(5200, 5000),
            new int[] {2},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    // Blind + buried stacked on net 1
    Via blind =
        new Via(
            blindStack,
            new IntPoint(12_000, 5000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    Via micro =
        new Via(
            microStack,
            new IntPoint(15_000, 5000),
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
            new IntPoint(15_000, 5000),
            new int[] {1},
            1,
            0,
            0,
            FixedState.UNFIXED,
            true,
            board);
    board.insertItem(v1);
    board.insertItem(v2);
    board.insertItem(blind);
    board.insertItem(micro);
    board.insertItem(buried);

    StructuralContext ctx = StructuralClassifier.analyze(board, NetGroupingPort.NONE, null, false);
    assertEquals(PlaneStatus.CANDIDATE, ctx.planesByLayer()[1].status());
    assertTrue(ctx.isReferencePlaneLayer(1));
    assertEquals(-1, ctx.planesByLayer()[1].maxIslandCount());
    assertTrue(ctx.antipadWalls().length >= 1, "Expected merged antipad wall cluster on layer 1");

    ViaClassification c1 = findVia(ctx, v1.getId());
    ViaClassification cBlind = findVia(ctx, blind.getId());
    ViaClassification cMicro = findVia(ctx, micro.getId());
    ViaClassification cBuried = findVia(ctx, buried.getId());
    assertNotNull(c1);
    assertEquals(ViaKind.THROUGH_HOLE, c1.kind());
    assertNotNull(c1.stubLengthMm());
    assertEquals(ViaKind.BLIND, cBlind.kind());
    assertEquals(ViaKind.MICROVIA, cMicro.kind());
    assertEquals(ViaKind.MICROVIA, cBuried.kind()); // spans single adjacent gap [1, 2]
    assertEquals(cMicro.chainId(), cBuried.chainId());
    assertTrue(ctx.sharedSpanViaPairs().length >= 1);

    // Determinism check
    StructuralContext ctx2 = StructuralClassifier.analyze(board, NetGroupingPort.NONE, null, false);
    assertEquals(ctx.antipadWalls().length, ctx2.antipadWalls().length);
    assertEquals(ctx.vias().length, ctx2.vias().length);
    assertEquals(ctx.sharedSpanViaPairs().length, ctx2.sharedSpanViaPairs().length);
  }

  @Test
  void distinguishesConfirmedHintGeometryPairAndParallelBusAndTopology() {
    Layer[] layers = {new Layer("Top", true), new Layer("Bot", true)};
    RoutingBoard board = createBoard(layers, new IntBox(0, 0, 50_000, 50_000));
    board.rules.nets.add("DP_P", 1, false);
    board.rules.nets.add("DP_N", 1, false);
    board.rules.nets.add("GPAIR_A", 1, false);
    board.rules.nets.add("GPAIR_B", 1, false);
    board.rules.nets.add("BUS_0", 1, false);
    board.rules.nets.add("BUS_1", 1, false);
    board.rules.nets.add("BUS_2", 1, false);
    board.rules.nets.add("TOPO", 1, false);

    // Confirmed hint pair (nets 1 & 2)
    insertStraight(board, 1, 1000, 1000, 6000, 1000, 100);
    insertStraight(board, 2, 1000, 1400, 6000, 1400, 100);

    // Geometry-only matched pair (nets 3 & 4)
    insertStraight(board, 3, 1000, 5000, 6000, 5000, 100);
    insertStraight(board, 4, 1000, 5400, 6000, 5400, 100);

    // 3-net parallel bus (nets 5, 6, 7)
    insertStraight(board, 5, 1000, 10_000, 6000, 10_000, 100);
    insertStraight(board, 6, 1000, 10_400, 6000, 10_400, 100);
    insertStraight(board, 7, 1000, 10_800, 6000, 10_800, 100);

    // Topology: acute corner (< 45°) and neck-down trace on net 8
    board.insertTraceWithoutCleaning(
        new Polyline(
            new Point[] {
              new IntPoint(20_000, 20_000),
              new IntPoint(25_000, 20_000),
              new IntPoint(20_000, 21_000)
            }),
        0,
        200,
        new int[] {8},
        1,
        FixedState.UNFIXED);
    insertStraight(board, 8, 25_000, 25_000, 27_000, 25_000, 100);

    NetGroupingPort hint =
        new NetGroupingPort() {
          @Override
          public int groupIdForNet(int netNo) {
            return (netNo == 1 || netNo == 2) ? 99 : -1;
          }

          @Override
          public boolean areGrouped(int netA, int netB) {
            return (netA == 1 && netB == 2) || (netA == 2 && netB == 1);
          }
        };

    StructuralContext ctx = StructuralClassifier.analyze(board, hint, null, false);
    assertTrue(hasGroup(ctx, GroupKind.CONFIRMED_HINT, new int[] {1, 2}));
    assertTrue(hasGroup(ctx, GroupKind.GEOMETRY_PAIR_CANDIDATE, new int[] {3, 4}));
    assertTrue(hasGroup(ctx, GroupKind.PARALLEL_BUS, new int[] {5, 6, 7}));
    assertTrue(ctx.topology().acuteCornerTraceIds().length >= 1);
    assertTrue(ctx.topology().neckDownTraceIds().length >= 1);
    assertTrue(ctx.topology().danglingStubTraceIds().length >= 1);
    assertNull(ctx.vias().length == 0 ? null : ctx.vias()[0].stubLengthMm());
  }

  @Test
  void handlesMultiBranchTViaHoledObstaclePourInterruptAndExtremeCoordinates() {
    // 1. 4-layer board with negative offsets and holed isObstacle=true ConductionArea
    Layer[] layers = {
      new Layer("Top", true, 0.0),
      new Layer("GND", false, 0.2),
      new Layer("In1", true, 0.8),
      new Layer("Bot", true, 1.6)
    };
    RoutingBoard board = createBoard(layers, new IntBox(-100_000, -100_000, 100_000, 100_000));
    board.rules.nets.add("SIG", 1, false);
    board.rules.nets.add("GND", 1, true);

    app.freerouting.geometry.planar.PolylineArea holedPour =
        new app.freerouting.geometry.planar.PolylineArea(
            new IntBox(-90_000, -90_000, 90_000, 90_000),
            new PolylineShape[] {new IntBox(-10_000, -10_000, 10_000, 10_000)});
    ConductionArea obsPour =
        new ConductionArea(
            holedPour,
            1,
            Vector.ZERO,
            0.0,
            false,
            new int[] {2},
            1,
            0,
            0,
            "gnd_obs",
            true,
            FixedState.UNFIXED,
            board);
    board.insertItem(obsPour);

    // Multi-branch T-via connected on layers 0, 1, and 2 (stub only on layer 3)
    IntBox pad = new IntBox(-250, -250, 250, 250);
    Padstack thStack =
        board.library.padstacks.add("th_t", new IntBox[] {pad, pad, pad, pad}, true, true);
    Via tVia =
        new Via(
            thStack, new IntPoint(0, 0), new int[] {1}, 1, 0, 0, FixedState.UNFIXED, true, board);
    board.insertItem(tVia);
    for (int l = 0; l <= 2; l++) {
      board.insertTraceWithoutCleaning(
          new Polyline(new Point[] {new IntPoint(0, 0), new IntPoint(5000, 0)}),
          l,
          100,
          new int[] {1},
          1,
          FixedState.UNFIXED);
    }

    StructuralContext ctx = StructuralClassifier.analyze(board, NetGroupingPort.NONE, null, false);
    assertEquals(PlaneStatus.CANDIDATE, ctx.planesByLayer()[1].status());
    ViaClassification tc = findVia(ctx, tVia.getId());
    assertNotNull(tc);
    assertEquals(0, tc.minActiveLayer());
    assertEquals(2, tc.maxActiveLayer());
    assertEquals(0, tc.upperStubLayers());
    assertEquals(1, tc.lowerStubLayers());
    assertEquals(0.8, tc.stubLengthMm(), 1e-9);

    // 2. Clean abort when current thread is interrupted
    Thread.currentThread().interrupt();
    try {
      org.junit.jupiter.api.Assertions.assertThrows(
          IllegalStateException.class,
          () -> StructuralClassifier.analyze(board, NetGroupingPort.NONE, null, false));
    } finally {
      Thread.interrupted(); // clear flag
    }

    // 3. Extreme coordinates near Integer.MAX_VALUE do not overflow or throw
    RoutingBoard extremeBoard =
        createBoard(
            new Layer[] {new Layer("Top", true), new Layer("Bot", true)},
            new IntBox(Integer.MAX_VALUE - 20_000, -10_000, Integer.MAX_VALUE - 100, 10_000));
    extremeBoard.rules.nets.add("E1", 1, false);
    extremeBoard.insertTraceWithoutCleaning(
        new Polyline(
            new Point[] {
              new IntPoint(Integer.MAX_VALUE - 15_000, 0), new IntPoint(Integer.MAX_VALUE - 500, 0)
            }),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);
    StructuralContext extremeCtx =
        StructuralClassifier.analyze(extremeBoard, NetGroupingPort.NONE, null, false);
    assertEquals(PlaneStatus.NONE, extremeCtx.planesByLayer()[0].status());
  }

  private static void insertStraight(
      RoutingBoard board, int netNo, int x1, int y1, int x2, int y2, int hw) {
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(x1, y1), new IntPoint(x2, y2)}),
        0,
        hw,
        new int[] {netNo},
        1,
        FixedState.UNFIXED);
  }

  private static ViaClassification findVia(StructuralContext ctx, int id) {
    for (ViaClassification v : ctx.vias()) {
      if (v.itemId() == id) {
        return v;
      }
    }
    return null;
  }

  private static boolean hasGroup(StructuralContext ctx, GroupKind kind, int[] expectedNets) {
    for (NetGroupClassification g : ctx.netGroups()) {
      if (g.kind() == kind && Arrays.equals(g.netNumbers(), expectedNets)) {
        return true;
      }
    }
    return false;
  }
}
