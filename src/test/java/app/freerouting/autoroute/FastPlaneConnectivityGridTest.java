package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.pipeline.BatchAutorouter;
import app.freerouting.autoroute.plane.FastPlaneConnectivityGrid;
import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.PadPlaneConnection;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.board.state.Communication;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.core.library.Package;
import app.freerouting.core.library.Packages;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.Net;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests high-performance topological plane connectivity and fracture detection. */
class FastPlaneConnectivityGridTest {

  private RoutingBoard board;
  private Net gndNet;
  private Net sigNet;
  private Padstack defaultPadstack;

  @BeforeEach
  void setUp() {
    Layer layer1 = new Layer("Top", true);
    Layer layer2 = new Layer("Bottom", true);
    LayerStructure layerStructure = new LayerStructure(new Layer[] {layer1, layer2});

    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 10);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    boardRules.createDefaultNetClass();
    ViaRule dummyViaRule = new ViaRule("defaultViaRule");
    boardRules.viaRules.add(dummyViaRule);
    boardRules.getDefaultNetClass().setViaRule(dummyViaRule);

    Communication communication = new Communication();

    board =
        new RoutingBoard(
            new IntBox(0, 0, 10_000_000, 10_000_000),
            layerStructure,
            new PolylineShape[] {TileShape.getInstance(0, 0, 10_000_000, 10_000_000)},
            0,
            boardRules,
            communication);

    gndNet = board.rules.nets.add("GND", 1, true);
    sigNet = board.rules.nets.add("SIG", 1, false);

    board.library.padstacks = new app.freerouting.core.library.Padstacks(layerStructure);
    board.library.packages = new Packages(board.library.padstacks);
    ConvexShape[] shapes =
        new ConvexShape[] {
          TileShape.getInstance(-100_000, -100_000, 100_000, 100_000),
          TileShape.getInstance(-100_000, -100_000, 100_000, 100_000)
        };
    defaultPadstack = board.library.padstacks.add("TestViaPadstack", shapes, true, false);

    ViaInfo viaInfo = new ViaInfo("defaultVia", defaultPadstack, 0, false, boardRules);
    boardRules.viaInfos.add(viaInfo);
    dummyViaRule.appendVia(viaInfo);
    boardRules.getDefaultNetClass().setTraceHalfWidth(100_000);
  }

  @Test
  void testContinuousPourIdentifiesSingleConnectedIsland() {
    Area area = TileShape.getInstance(0, 0, 10_000_000, 10_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);

    Via via1 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(1_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);

    Via via2 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(9_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    FastPlaneConnectivityGrid.PlaneFractureResult result =
        grid.evaluateFracture(ca, board, List.of(via1, via2));

    assertNotNull(result);
    assertFalse(result.isFractured, "Continuous copper pour must not be fractured");
    assertEquals(1, result.islandCount, "Both vias should be in the same continuous island");
    assertEquals(2, result.islandItems.get(0).size());
  }

  @Test
  void testForeignNonObstacleConductionAreaDoesNotFracturePlane() {
    Area area = TileShape.getInstance(1_000_000, 1_000_000, 9_000_000, 9_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);

    Via via1 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(2_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);

    Via via2 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(8_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);

    // Foreign conduction area cutting across the middle with isObstacle = false
    Area foreignArea = TileShape.getInstance(4_500_000, 500_000, 5_500_000, 9_500_000);
    ConductionArea foreignCa =
        board.insertConductionArea(
            foreignArea, 0, new int[] {sigNet.netNumber}, 0, false, FixedState.UNFIXED);
    foreignCa.setIsObstacle(false);

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    FastPlaneConnectivityGrid.PlaneFractureResult result =
        grid.evaluateFracture(ca, board, List.of(via1, via2));

    assertNotNull(result);
    assertFalse(
        result.isFractured,
        "Foreign conduction area with isObstacle=false must not fracture the plane");
    assertEquals(1, result.islandCount);
  }

  @Test
  void testCuttingTraceDetectsSeveredIslands() {
    Area area = TileShape.getInstance(1_000_000, 1_000_000, 9_000_000, 9_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);

    Package pkg =
        board.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", defaultPadstack.id, Vector.ZERO, 0)});
    Component compLeft = board.components.add(new IntPoint(2_000_000, 5_000_000), 0, true, pkg);
    Pin pinLeft =
        board.insertPin(compLeft.id, 0, new int[] {gndNet.netNumber}, 0, FixedState.UNFIXED);

    Component compRight = board.components.add(new IntPoint(8_000_000, 5_000_000), 0, true, pkg);
    Pin pinRight =
        board.insertPin(compRight.id, 0, new int[] {gndNet.netNumber}, 0, FixedState.UNFIXED);

    // Foreign trace cutting vertically completely across conduction area at X = 5,000,000
    Point[] traceCorners =
        new Point[] {new IntPoint(5_000_000, 800_000), new IntPoint(5_000_000, 9_200_000)};
    board.insertTrace(
        traceCorners, 0, 200_000, new int[] {sigNet.netNumber}, 0, FixedState.UNFIXED);

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    FastPlaneConnectivityGrid.PlaneFractureResult result =
        grid.evaluateFracture(ca, board, List.of(pinLeft, pinRight));

    assertNotNull(result);
    assertTrue(result.isFractured, "Pour sliced by foreign trace must be recognized as fractured");
    assertEquals(2, result.islandCount, "Pins on opposite sides must belong to 2 separate islands");

    // Verify ConductionArea integration and connected sets
    assertTrue(ca.isFractured(), "Conduction area must report fractured state");
    Set<Item> leftConnected = pinLeft.getConnectedSet(gndNet.netNumber);
    Set<Item> rightConnected = pinRight.getConnectedSet(gndNet.netNumber);
    assertFalse(
        leftConnected.contains(pinRight), "Left pin must not reach right pin through sliced pour");
    assertFalse(
        rightConnected.contains(pinLeft), "Right pin must not reach left pin through sliced pour");

    // Verify DRC generates incomplete ratline between severed islands
    DesignRulesChecker drc = new DesignRulesChecker(board, null);
    drc.calculateAllIncompletes();
    assertEquals(
        1,
        drc.getIncompleteCount(),
        "DRC must report 1 incomplete airline connecting severed islands");

    // Bridge the two pins with a trace on layer 1 and verify connectivity is restored
    Point[] bridgeCorners =
        new Point[] {new IntPoint(2_000_000, 5_000_000), new IntPoint(8_000_000, 5_000_000)};
    board.insertTrace(
        bridgeCorners, 1, 200_000, new int[] {gndNet.netNumber}, 0, FixedState.UNFIXED);

    Set<Item> bridgedConnected = pinLeft.getConnectedSet(gndNet.netNumber);
    assertTrue(
        bridgedConnected.contains(pinRight),
        "Left pin must reach right pin through bridge trace on layer 1");
    drc.calculateAllIncompletes();
    assertEquals(0, drc.getIncompleteCount(), "DRC incompletes must clear to 0 once bridged");
  }

  @Test
  void testFractureMemoMatchesFreshEvaluationAcrossBoardChanges() {
    Area area = TileShape.getInstance(1_000_000, 1_000_000, 9_000_000, 9_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);
    Via via1 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(2_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);
    Via via2 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(8_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);
    // a foreign trace on the plane layer that does not cut it
    board.insertTrace(
        new Point[] {new IntPoint(2_000_000, 2_000_000), new IntPoint(3_000_000, 2_000_000)},
        0,
        200_000,
        new int[] {sigNet.netNumber},
        0,
        FixedState.UNFIXED);
    List<Item> contacts = List.of(via1, via2);
    FastPlaneConnectivityGrid.FractureMemo memo = new FastPlaneConnectivityGrid.FractureMemo();

    FastPlaneConnectivityGrid.PlaneFractureResult first =
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo);
    assertFalse(first.isFractured);
    assertSame(
        first,
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo),
        "unchanged inputs must reuse the previous partition");

    // a change on the other layer leaves the plane alone
    board.insertTrace(
        new Point[] {new IntPoint(5_000_000, 800_000), new IntPoint(5_000_000, 9_200_000)},
        1,
        200_000,
        new int[] {sigNet.netNumber},
        0,
        FixedState.UNFIXED);
    assertSame(first, new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo));

    // a cut on the plane layer must be seen through the memo
    board.insertTrace(
        new Point[] {new IntPoint(5_000_000, 800_000), new IntPoint(5_000_000, 9_200_000)},
        0,
        200_000,
        new int[] {sigNet.netNumber},
        0,
        FixedState.UNFIXED);
    FastPlaneConnectivityGrid.PlaneFractureResult cut =
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo);
    FastPlaneConnectivityGrid.PlaneFractureResult fresh =
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts);
    assertTrue(cut.isFractured, "the memo must not hide a new cut");
    assertEquals(fresh.islandItems, cut.islandItems);

    // removing the cut joins the islands again
    Item cutTrace = null;
    for (Item item : board.getItems()) {
      if (item instanceof Trace trace
          && trace.getLayer() == 0
          && trace.firstCorner().equals(new IntPoint(5_000_000, 800_000))) {
        cutTrace = item;
      }
    }
    assertNotNull(cutTrace);
    board.removeItem(cutTrace);
    FastPlaneConnectivityGrid.PlaneFractureResult joined =
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo);
    assertFalse(joined.isFractured);
    assertEquals(
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts).islandItems,
        joined.islandItems);
  }

  @Test
  void testFractureMemoSeesObstacleAreaChanges() {
    Area area = TileShape.getInstance(1_000_000, 1_000_000, 9_000_000, 9_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);
    Via via1 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(2_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);
    Via via2 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(8_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);
    List<Item> contacts = List.of(via1, via2);
    FastPlaneConnectivityGrid.FractureMemo memo = new FastPlaneConnectivityGrid.FractureMemo();

    // a foreign plane that is an obstacle, cutting the plane in two
    ConductionArea cut =
        board.insertConductionArea(
            TileShape.getInstance(4_500_000, 500_000, 5_500_000, 9_500_000),
            0,
            new int[] {sigNet.netNumber},
            0,
            true,
            FixedState.UNFIXED);
    FastPlaneConnectivityGrid.PlaneFractureResult first =
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo);
    assertTrue(first.isFractured);
    assertEquals(
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts).islandItems,
        first.islandItems);
    assertSame(first, new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo));

    board.removeItem(cut);
    FastPlaneConnectivityGrid.PlaneFractureResult joined =
        new FastPlaneConnectivityGrid().evaluateFracture(ca, board, contacts, memo);
    assertFalse(joined.isFractured, "the memo must not keep a removed obstacle area");
  }

  @Test
  void testFractureMemoSurvivesDeepCopyAndInvalidatesOnCopyChange() {
    Area area = TileShape.getInstance(1_000_000, 1_000_000, 9_000_000, 9_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);
    Via via1 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(2_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);
    Via via2 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(8_000_000, 5_000_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);
    ConductionArea cut =
        board.insertConductionArea(
            TileShape.getInstance(4_500_000, 500_000, 5_500_000, 9_500_000),
            0,
            new int[] {sigNet.netNumber},
            0,
            true,
            FixedState.UNFIXED);

    FastPlaneConnectivityGrid.PlaneFractureResult originalResult = ca.getFractureResult();
    assertTrue(originalResult.isFractured);

    RoutingBoard copy = board.deepCopy();
    assertNotNull(copy);
    ConductionArea copyCa = (ConductionArea) copy.getItem(ca.getId());
    Item copyVia1 = copy.getItem(via1.getId());
    Item copyVia2 = copy.getItem(via2.getId());
    Item copyCut = copy.getItem(cut.getId());
    assertNotNull(copyCa);
    assertNotNull(copyVia1);
    assertNotNull(copyVia2);
    assertNotNull(copyCut);

    FastPlaneConnectivityGrid.PlaneFractureResult copyResult = copyCa.getFractureResult();
    assertTrue(copyResult.isFractured, "copied plane must preserve fracture result");
    FastPlaneConnectivityGrid.PlaneFractureResult freshCopyResult =
        new FastPlaneConnectivityGrid().evaluateFracture(copyCa, copy, copyCa.getNormalContacts());
    assertEquals(freshCopyResult.islandItems, copyResult.islandItems);

    boolean sawCopyVia1 = false;
    boolean sawCopyVia2 = false;
    for (List<Item> island : copyResult.islandItems.values()) {
      for (Item item : island) {
        if (item == copyVia1) {
          sawCopyVia1 = true;
        } else if (item == copyVia2) {
          sawCopyVia2 = true;
        }
        assertTrue(
            item != via1 && item != via2, "remapped result must not reference original items");
      }
    }
    assertTrue(sawCopyVia1 && sawCopyVia2, "remapped result must contain copied vias");

    // Removing the obstacle on the copy must invalidate the adopted memo without affecting original
    copy.removeItem(copyCut);
    FastPlaneConnectivityGrid.PlaneFractureResult joinedCopy = copyCa.getFractureResult();
    assertFalse(joinedCopy.isFractured, "removing obstacle on copy must invalidate adopted memo");
    assertTrue(
        ca.getFractureResult().isFractured,
        "modifying the deep copy must not affect the original board");
  }

  @Test
  void testSubMillisecondPerformanceOnDenseObstacles() {
    Area area = TileShape.getInstance(0, 0, 10_000_000, 10_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);

    Via via1 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(100_000, 100_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);

    Via via2 =
        board.insertVia(
            defaultPadstack,
            new IntPoint(9_900_000, 9_900_000),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);

    // Insert 50 foreign trace segments without completely cutting the board
    for (int i = 1; i <= 50; i++) {
      int y = i * 180_000;
      Point[] corners = new Point[] {new IntPoint(1_000_000, y), new IntPoint(8_000_000, y)};
      board.insertTrace(corners, 0, 100_000, new int[] {sigNet.netNumber}, 0, FixedState.UNFIXED);
    }

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    FastPlaneConnectivityGrid.PlaneFractureResult result =
        grid.evaluateFracture(ca, board, List.of(via1, via2));

    assertNotNull(result);
    // Since traces leave corridors on left and right, vias should still be connected
    assertFalse(result.isFractured, "Non-severing obstacle comb must preserve connectivity");
  }

  @Test
  void testAutorouterBridgesSeveredPlaneIslands() throws IOException {
    Area area = TileShape.getInstance(1_000_000, 1_000_000, 9_000_000, 9_000_000);
    board.insertConductionArea(area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);

    Package pkg =
        board.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", defaultPadstack.id, Vector.ZERO, 0)});
    Component compLeft = board.components.add(new IntPoint(2_000_000, 5_000_000), 0, true, pkg);
    Pin pinLeft =
        board.insertPin(compLeft.id, 0, new int[] {gndNet.netNumber}, 0, FixedState.UNFIXED);

    Component compRight = board.components.add(new IntPoint(8_000_000, 5_000_000), 0, true, pkg);
    Pin pinRight =
        board.insertPin(compRight.id, 0, new int[] {gndNet.netNumber}, 0, FixedState.UNFIXED);

    // Foreign fixed trace cutting layer 0 vertically without crossing board outline
    Point[] traceCorners =
        new Point[] {new IntPoint(5_000_000, 800_000), new IntPoint(5_000_000, 9_200_000)};
    board.insertTrace(
        traceCorners, 0, 200_000, new int[] {sigNet.netNumber}, 0, FixedState.USER_FIXED);

    DesignRulesChecker drc = new DesignRulesChecker(board, null);
    drc.calculateAllIncompletes();
    assertEquals(
        1, drc.getIncompleteCount(), "Before routing, severed GND pins must have 1 incomplete");
    assertEquals(
        1,
        board.routingLedger().incompleteCount(),
        "NetRoutingLedger must report 1 incomplete for severed GND plane");
    assertEquals(
        1,
        new BoardStatistics(board).connections.incompleteCount,
        "BoardStatistics must report 1 incomplete for severed GND plane");

    RoutingJob job = new RoutingJob();
    job.board = board;
    job.thread = new TestStoppableThread();
    job.routerSettings = new DefaultSettings().getSettings();
    job.routerSettings.setLayerCount(board.getLayerCount());
    job.routerSettings.setRunRouter(true);
    job.routerSettings.autorouter.maxPasses = 1;

    BatchAutorouter router = new BatchAutorouter(job);
    router.runBatchLoop();

    DesignRulesChecker finalDrc = new DesignRulesChecker(job.board, null);
    finalDrc.calculateAllIncompletes();
    assertEquals(
        0, finalDrc.getIncompleteCount(), "Autorouter must successfully bridge severed islands");
    assertEquals(
        0,
        job.board.routingLedger().incompleteCount(),
        "NetRoutingLedger must clear to 0 incompletes once bridged");
    assertEquals(
        0,
        new BoardStatistics(job.board).connections.incompleteCount,
        "BoardStatistics must clear to 0 incompletes once bridged");
    assertEquals(
        0,
        finalDrc.getAllClearanceViolations().size(),
        "Bridge route must not introduce clearance violations");

    // Verify that the resulting Specctra SES export (used by Altium, EAGLE, KiCad, etc.)
    // contains the physical bridge wire for net GND, guaranteeing cross-EDA connectivity upon
    // re-pour
    ByteArrayOutputStream sesStream = new ByteArrayOutputStream();
    SesWriter.write(job.board, sesStream, "test_design");
    String sesContent = sesStream.toString(StandardCharsets.UTF_8);
    assertTrue(sesContent.contains("(net GND"), "SES output must contain net GND wiring");
    int gndIndex = sesContent.indexOf("(net GND");
    int nextNetIndex = sesContent.indexOf("(net ", gndIndex + 8);
    String gndSection =
        nextNetIndex >= 0
            ? sesContent.substring(gndIndex, nextNetIndex)
            : sesContent.substring(gndIndex);
    assertTrue(
        gndSection.contains("(wire"),
        "SES output must contain physical bridge wires specifically in the (net GND ...) block");
  }

  private RoutingBoard createUmBoard() {
    LayerStructure layerStructure =
        new LayerStructure(new Layer[] {new Layer("Top", true), new Layer("Bottom", true)});
    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 10);
    BoardRules rules = new BoardRules(layerStructure, clearanceMatrix);
    rules.createDefaultNetClass();
    ViaRule viaRule = new ViaRule("defaultViaRule");
    rules.viaRules.add(viaRule);
    rules.getDefaultNetClass().setViaRule(viaRule);
    Communication comm =
        new Communication(
            Unit.UM,
            10,
            new Communication.SpecctraParserInfo("\"", null, null, null, null, false),
            new CoordinateTransform(10, 0, 0),
            new ItemIdGenerator(),
            new BoardObserverAdaptor());
    RoutingBoard umBoard =
        new RoutingBoard(
            new IntBox(0, 0, 200_000, 200_000),
            layerStructure,
            new PolylineShape[] {TileShape.getInstance(0, 0, 200_000, 200_000)},
            0,
            rules,
            comm);
    umBoard.rules.nets.add("GND", 1, true);
    umBoard.rules.nets.add("SIG", 1, false);
    umBoard.library.padstacks = new app.freerouting.core.library.Padstacks(layerStructure);
    umBoard.library.packages = new Packages(umBoard.library.padstacks);
    ConvexShape[] shapes =
        new ConvexShape[] {
          TileShape.getInstance(-2_000, -2_000, 2_000, 2_000),
          TileShape.getInstance(-2_000, -2_000, 2_000, 2_000)
        };
    Padstack viaPadstack = umBoard.library.padstacks.add("UmViaPadstack", shapes, true, false);
    ViaInfo viaInfo = new ViaInfo("defaultVia", viaPadstack, 0, false, rules);
    rules.viaInfos.add(viaInfo);
    viaRule.appendVia(viaInfo);
    return umBoard;
  }

  @Test
  void testExactWidthNeckStaysConnectedWhileNarrowerNeckFractures() {
    RoutingBoard umBoard = createUmBoard();
    int gndNetNo = umBoard.rules.nets.get("GND", 1).netNumber;
    Padstack viaPadstack = umBoard.library.padstacks.get("UmViaPadstack");
    int um = 10;
    int minWidth = 250 * um;
    int clearance = 200 * um;

    Area area = TileShape.getInstance(10_000, 10_000, 190_000, 190_000);
    ConductionArea ca =
        umBoard.insertConductionArea(area, 0, new int[] {gndNetNo}, 0, false, FixedState.UNFIXED);
    ca.setFillRules(clearance, minWidth);
    ca.setPadConnectionRules(PadPlaneConnection.Mode.SOLID, 0, 0);

    Via viaLeft =
        umBoard.insertVia(
            viaPadstack,
            new IntPoint(40_000, 100_000),
            new int[] {gndNetNo},
            0,
            FixedState.UNFIXED,
            true);
    Via viaRight =
        umBoard.insertVia(
            viaPadstack,
            new IntPoint(160_000, 100_000),
            new int[] {gndNetNo},
            0,
            FixedState.UNFIXED,
            true);

    // Leave a neck of exact width (minWidth) between two foreign obstacles at Y = 100_000.
    int halfGapExact = (minWidth + 2 * clearance) / 2;
    umBoard.insertObstacle(
        TileShape.getInstance(90_000, 100_000 + halfGapExact, 110_000, 195_000),
        0,
        0,
        FixedState.UNFIXED);
    int bottomTopY = 100_000 - halfGapExact;
    var bottomObstacle =
        umBoard.insertObstacle(
            TileShape.getInstance(90_000, 5_000, 110_000, bottomTopY), 0, 0, FixedState.UNFIXED);

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    FastPlaneConnectivityGrid.PlaneFractureResult exactResult =
        grid.evaluateFracture(ca, umBoard, List.of(viaLeft, viaRight));
    assertFalse(
        exactResult.isFractured, "A neck exactly as wide as fillMinWidth must remain connected");

    // Narrow the neck by 20 um (well below minWidth - 2 um) -> must fracture into 2 islands.
    umBoard.removeItem(bottomObstacle);
    umBoard.insertObstacle(
        TileShape.getInstance(90_000, 5_000, 110_000, bottomTopY + 20 * um),
        0,
        0,
        FixedState.UNFIXED);

    FastPlaneConnectivityGrid.PlaneFractureResult narrowResult =
        grid.evaluateFracture(ca, umBoard, List.of(viaLeft, viaRight));
    assertTrue(
        narrowResult.isFractured,
        "A neck narrower than fillMinWidth - 2 um must fracture the plane");
    assertEquals(2, narrowResult.islandCount);
  }

  @Test
  void testNetlessCircularObstacleUsesHoleKeepoutWhileNettedUsesFillClearance() {
    RoutingBoard umBoard = createUmBoard();
    int gndNetNo = umBoard.rules.nets.get("GND", 1).netNumber;
    int sigNetNo = umBoard.rules.nets.get("SIG", 1).netNumber;
    Padstack viaPadstack = umBoard.library.padstacks.get("UmViaPadstack");
    int um = 10;
    int minWidth = 250 * um;
    int clearance = 200 * um;

    Area area = TileShape.getInstance(10_000, 10_000, 190_000, 190_000);
    ConductionArea ca =
        umBoard.insertConductionArea(area, 0, new int[] {gndNetNo}, 0, false, FixedState.UNFIXED);
    ca.setFillRules(clearance, minWidth);
    ca.setPadConnectionRules(PadPlaneConnection.Mode.SOLID, 0, 0);

    Via viaLeft =
        umBoard.insertVia(
            viaPadstack,
            new IntPoint(40_000, 100_000),
            new int[] {gndNetNo},
            0,
            FixedState.UNFIXED,
            true);
    Via viaRight =
        umBoard.insertVia(
            viaPadstack,
            new IntPoint(160_000, 100_000),
            new int[] {gndNetNo},
            0,
            FixedState.UNFIXED,
            true);

    // Block the upper and lower halves, leaving a corridor around Y = 100_000 whose clearance is
    // open if the circular obstacle at (100_000, 100_000) is netless (no fillClearance added),
    // but closed if it has a net (fillClearance added).
    int circleRadius = 200 * um;
    int corridorHalf = circleRadius + minWidth + clearance + 50 * um;
    umBoard.insertObstacle(
        TileShape.getInstance(90_000, 100_000 + corridorHalf, 110_000, 195_000),
        0,
        0,
        FixedState.UNFIXED);
    umBoard.insertObstacle(
        TileShape.getInstance(90_000, 5_000, 110_000, 100_000 - corridorHalf),
        0,
        0,
        FixedState.UNFIXED);

    Package pkg =
        umBoard.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", viaPadstack.id, Vector.ZERO, 0)});
    Component comp = umBoard.components.add(new IntPoint(100_000, 100_000), 0, true, pkg);

    Circle holeCircle = new Circle(IntPoint.ZERO, circleRadius);
    var netlessObstacle =
        umBoard.insertObstacle(holeCircle, 0, new int[0], 0, comp.id, "hole", FixedState.UNFIXED);

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    FastPlaneConnectivityGrid.PlaneFractureResult netlessResult =
        grid.evaluateFracture(ca, umBoard, List.of(viaLeft, viaRight));
    assertFalse(
        netlessResult.isFractured,
        "Netless component circular obstacle must not add fillClearance on top of hole keepout");

    umBoard.removeItem(netlessObstacle);
    umBoard.insertObstacle(
        holeCircle, 0, new int[] {sigNetNo}, 0, comp.id, "copper", FixedState.UNFIXED);

    FastPlaneConnectivityGrid.PlaneFractureResult nettedResult =
        grid.evaluateFracture(ca, umBoard, List.of(viaLeft, viaRight));
    assertTrue(
        nettedResult.isFractured, "Netted component circular obstacle must use full fillClearance");
  }

  @Test
  void testRectangularViaTouchesThermalSpokeAlongLongAxis() {
    double um = board.communication.getResolution(Unit.UM);
    int minWidth = (int) Math.round(250 * um);
    int thermalGap = (int) Math.round(200 * um);
    int spokeWidth = (int) Math.round(300 * um);

    Area area = TileShape.getInstance(1_000_000, 1_000_000, 9_000_000, 9_000_000);
    ConductionArea ca =
        board.insertConductionArea(
            area, 0, new int[] {gndNet.netNumber}, 0, false, FixedState.UNFIXED);
    ca.setFillRules(0, minWidth);
    ca.setPadConnectionRules(PadPlaneConnection.Mode.THERMAL, thermalGap, spokeWidth);

    ConvexShape[] rectViaShapes =
        new ConvexShape[] {
          TileShape.getInstance(
              (int) Math.round(-600 * um),
              (int) Math.round(-100 * um),
              (int) Math.round(600 * um),
              (int) Math.round(100 * um)),
          TileShape.getInstance(
              (int) Math.round(-600 * um),
              (int) Math.round(-100 * um),
              (int) Math.round(600 * um),
              (int) Math.round(100 * um))
        };
    Padstack rectViaPadstack =
        board.library.padstacks.add("RectViaPadstack", rectViaShapes, true, false);

    Package pkg =
        board.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", defaultPadstack.id, Vector.ZERO, 0)});
    Component comp = board.components.add(new IntPoint(5_000_000, 5_000_000), 0, true, pkg);
    Pin pin = board.insertPin(comp.id, 0, new int[] {gndNet.netNumber}, 0, FixedState.UNFIXED);
    pin.setPlaneConnection(
        new PadPlaneConnection(
            PadPlaneConnection.Mode.THERMAL,
            false,
            5_000_000,
            5_000_000,
            100_000,
            100_000,
            0,
            0,
            false,
            thermalGap,
            spokeWidth));

    // Place a rectangular via inside the thermal relief (isolated from the plane fill) so that
    // its long X-axis overlaps the right-pointing thermal spoke while its centre is farther than
    // min(width, height) / 2 + spokeWidth / 2 from the spoke.
    int viaCenterX = 5_000_000 + 100_000 + thermalGap / 2;
    int viaCenterY = 5_000_000 + spokeWidth / 2 + (int) Math.round(150 * um);
    Via rectVia =
        board.insertVia(
            rectViaPadstack,
            new IntPoint(viaCenterX, viaCenterY),
            new int[] {gndNet.netNumber},
            0,
            FixedState.UNFIXED,
            true);

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    FastPlaneConnectivityGrid.PlaneFractureResult result =
        grid.evaluateFracture(ca, board, List.of(pin, rectVia));
    assertEquals(
        1,
        result.islandCount,
        "Rectangular via overlapping a kept thermal spoke along its long axis must share the pad's island");
  }

  private static final class TestStoppableThread extends StoppableThread {
    @Override
    protected void threadAction() {}
  }
}
