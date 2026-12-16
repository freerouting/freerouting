package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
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
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class BatchFanoutStagnationTest {

  @Test
  void stopsAfterStagnationLimitConsecutivePassesWithoutBestEscapedImprovement() {
    BatchFanout.StagnationTracker tracker =
        new BatchFanout.StagnationTracker(0, BatchFanout.DEFAULT_STAGNATION_PASS_LIMIT);

    // Pass 1 improves escaped count from 0 -> 40.
    assertTrue(tracker.recordPass(40));
    assertEquals(40, tracker.bestEscapedCount());
    assertEquals(0, tracker.passesWithoutImprovement());
    assertFalse(tracker.isStagnated());

    // Subsequent passes oscillate (40 -> 39 -> 40 -> 39) without strictly improving the best count.
    int[] oscillatingCounts = {40, 39, 40, 39};
    for (int i = 0; i < BatchFanout.DEFAULT_STAGNATION_PASS_LIMIT; i++) {
      assertFalse(tracker.recordPass(oscillatingCounts[i]));
      assertEquals(i + 1, tracker.passesWithoutImprovement());
      if (i + 1 < BatchFanout.DEFAULT_STAGNATION_PASS_LIMIT) {
        assertFalse(tracker.isStagnated());
      }
    }
    assertEquals(40, tracker.bestEscapedCount());
    assertTrue(tracker.isStagnated());
  }

  @Test
  void resetsStagnationCounterWhenBestEscapedCountStrictlyImproves() {
    BatchFanout.StagnationTracker tracker =
        new BatchFanout.StagnationTracker(10, BatchFanout.DEFAULT_STAGNATION_PASS_LIMIT);

    // Non-improving passes below the stagnation limit do not trigger stagnation.
    for (int i = 0; i < BatchFanout.DEFAULT_STAGNATION_PASS_LIMIT - 1; i++) {
      assertFalse(tracker.recordPass(10 - (i % 2)));
      assertFalse(tracker.isStagnated());
    }
    assertEquals(BatchFanout.DEFAULT_STAGNATION_PASS_LIMIT - 1, tracker.passesWithoutImprovement());

    // Strict improvement resets counter and updates bestEscapedCount.
    assertTrue(tracker.recordPass(11));
    assertEquals(11, tracker.bestEscapedCount());
    assertEquals(0, tracker.passesWithoutImprovement());
    assertFalse(tracker.isStagnated());
  }

  @Test
  void fanoutBoardStopsEarlyWhenEscapedCountCannotImprove() {
    Layer layer1 = new Layer("Top", true);
    Layer layer2 = new Layer("Bottom", true);
    LayerStructure layerStructure = new LayerStructure(new Layer[] {layer1, layer2});

    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 100);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    boardRules.createDefaultNetClass();

    Communication communication =
        new Communication(
            Unit.UM,
            1,
            new Communication.SpecctraParserInfo("\"", null, null, null, null, false),
            new CoordinateTransform(1, 0, 0),
            new ItemIdGenerator(),
            new BoardObserverAdaptor());

    RoutingBoard board =
        new RoutingBoard(
            new IntBox(0, 0, 60_000, 60_000),
            layerStructure,
            new PolylineShape[] {TileShape.getInstance(0, 0, 60_000, 60_000)},
            0,
            boardRules,
            communication);

    board.library.padstacks = new Padstacks(layerStructure);
    board.library.packages = new Packages(board.library.padstacks);

    ConvexShape[] viaShapes =
        new ConvexShape[] {new Circle(Point.ZERO, 100), new Circle(Point.ZERO, 100)};
    Padstack viaPadstack = board.library.padstacks.add("DefaultViaPad", viaShapes, true, false);
    ViaInfo viaInfo = new ViaInfo("DefaultVia", viaPadstack, 0, false, boardRules);
    boardRules.viaInfos.add(viaInfo);
    ViaRule viaRule = new ViaRule("DefaultViaRule");
    viaRule.appendVia(viaInfo);
    boardRules.viaRules.add(viaRule);
    boardRules.getDefaultNetClass().setViaRule(viaRule);
    boardRules.getDefaultNetClass().setTraceHalfWidth(50);

    Padstack pad =
        board.library.padstacks.add(new ConvexShape[] {new Circle(Point.ZERO, 150), null});
    List<Package.Pin> pkgPins = new ArrayList<>();
    for (int r = 0; r < 4; r++) {
      for (int c = 0; c < 4; c++) {
        pkgPins.add(
            new Package.Pin("P" + (r * 4 + c), pad.id, new FloatPoint(c * 800, r * 800), 0));
      }
    }
    Package pkg = board.library.packages.add(pkgPins.toArray(new Package.Pin[0]));
    Component comp1 =
        board.components.addPrecise(
            "U1", new FloatPoint(15_000, 25_000), 0.0, true, pkg, pkg, false, null);
    Component comp2 =
        board.components.addPrecise(
            "U2", new FloatPoint(45_000, 25_000), 0.0, true, pkg, pkg, false, null);
    for (int i = 0; i < 16; i++) {
      board.rules.nets.add("N" + i, 1, false);
      board.insertPin(comp1.id, i, new int[] {i + 1}, 1, FixedState.UNFIXED);
      board.insertPin(comp2.id, i, new int[] {i + 1}, 1, FixedState.UNFIXED);
    }

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.applyNewValuesFrom(new RouterSettings(board));
    settings.setFanoutEnabled(true);
    settings.fanout.bgaEscapeEnabled = false;
    settings.fanout.maxPasses = 20;

    List<BatchFanout.FanoutPassStatus> completedStatuses = new ArrayList<>();
    BatchFanout.FanoutRunSummary summary =
        BatchFanout.fanoutBoard(
            board,
            settings,
            null,
            status -> {
              if (status.passCompleted()) {
                completedStatuses.add(status);
              }
            });
    assertNotNull(summary);
    assertFalse(completedStatuses.isEmpty());
    assertTrue(
        completedStatuses.get(0).routedCount() > 0,
        "Pass 1 must route pins so multi-pass fanout is exercised");
    assertTrue(
        summary.completedPassCount() >= 2 && summary.completedPassCount() < 20,
        "Fanout should exercise multiple passes and stop early instead of running all 20; ran "
            + summary.completedPassCount());
  }

  @Test
  void restoresBestSnapshotAndNotifiesListenerWhenLaterPassRegresses() {
    Layer layer1 = new Layer("Top", true);
    Layer layer2 = new Layer("Bottom", true);
    LayerStructure layerStructure = new LayerStructure(new Layer[] {layer1, layer2});

    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 100);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    boardRules.createDefaultNetClass();

    Communication communication =
        new Communication(
            Unit.UM,
            1,
            new Communication.SpecctraParserInfo("\"", null, null, null, null, false),
            new CoordinateTransform(1, 0, 0),
            new ItemIdGenerator(),
            new BoardObserverAdaptor());

    RoutingBoard board =
        new RoutingBoard(
            new IntBox(0, 0, 60_000, 60_000),
            layerStructure,
            new PolylineShape[] {TileShape.getInstance(0, 0, 60_000, 60_000)},
            0,
            boardRules,
            communication);

    board.library.padstacks = new Padstacks(layerStructure);
    board.library.packages = new Packages(board.library.padstacks);

    ConvexShape[] viaShapes =
        new ConvexShape[] {new Circle(Point.ZERO, 100), new Circle(Point.ZERO, 100)};
    Padstack viaPadstack = board.library.padstacks.add("DefaultViaPad", viaShapes, true, false);
    ViaInfo viaInfo = new ViaInfo("DefaultVia", viaPadstack, 0, false, boardRules);
    boardRules.viaInfos.add(viaInfo);
    ViaRule viaRule = new ViaRule("DefaultViaRule");
    viaRule.appendVia(viaInfo);
    boardRules.viaRules.add(viaRule);
    boardRules.getDefaultNetClass().setViaRule(viaRule);
    boardRules.getDefaultNetClass().setTraceHalfWidth(50);

    Padstack pad =
        board.library.padstacks.add(new ConvexShape[] {new Circle(Point.ZERO, 150), null});
    List<Package.Pin> pkgPins = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      pkgPins.add(new Package.Pin("P" + i, pad.id, new FloatPoint(i * 1500, 0), 0));
    }
    Package pkg = board.library.packages.add(pkgPins.toArray(new Package.Pin[0]));
    Component comp1 =
        board.components.addPrecise(
            "U1", new FloatPoint(15_000, 25_000), 0.0, true, pkg, pkg, false, null);
    Component comp2 =
        board.components.addPrecise(
            "U2", new FloatPoint(45_000, 25_000), 0.0, true, pkg, pkg, false, null);
    for (int i = 0; i < 4; i++) {
      board.rules.nets.add("N" + i, 1, false);
      board.insertPin(comp1.id, i, new int[] {i + 1}, 1, FixedState.UNFIXED);
      board.insertPin(comp2.id, i, new int[] {i + 1}, 1, FixedState.UNFIXED);
    }

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.applyNewValuesFrom(new RouterSettings(board));
    settings.setFanoutEnabled(true);
    settings.fanout.bgaEscapeEnabled = false;
    settings.fanout.maxPasses = 1;

    BatchFanout.FanoutRunSummary summary = BatchFanout.fanoutBoard(board, settings, null);
    int bestEscaped = summary.escapeStatistics().escapedCount();
    assertTrue(bestEscaped > 0, "Expected at least one escaped pin in best state");

    // Capture best snapshot, then simulate a later pass regressing by removing all traces/vias.
    board.generateSnapshot();
    List<Item> toRemove = new ArrayList<>();
    toRemove.addAll(board.getTraces());
    toRemove.addAll(board.getVias());
    for (Item item : toRemove) {
      board.removeItem(item);
    }
    int regressedEscaped =
        BatchFanout.EscapeStatistics.fromBoardStatistics(new BoardStatistics(board, null, false))
            .escapedCount();
    assertTrue(regressedEscaped < bestEscaped);

    List<BatchFanout.FanoutPassStatus> listenerUpdates = new ArrayList<>();
    AtomicBoolean snapshotActive = new AtomicBoolean(true);
    boolean restored =
        BatchFanout.restoreBestSnapshotIfRegressed(
            board,
            regressedEscaped,
            bestEscaped,
            snapshotActive,
            listenerUpdates::add,
            2,
            200,
            summary.escapeStatistics().totalSmdPins(),
            0,
            0,
            100L);
    assertTrue(restored);
    assertFalse(snapshotActive.get());
    int finalEscaped =
        BatchFanout.EscapeStatistics.fromBoardStatistics(new BoardStatistics(board, null, false))
            .escapedCount();
    assertEquals(bestEscaped, finalEscaped);
    assertEquals(1, listenerUpdates.size());
    assertFalse(listenerUpdates.get(0).passCompleted());
    assertEquals(bestEscaped, listenerUpdates.get(0).escapeStatistics().escapedCount());
  }
}
