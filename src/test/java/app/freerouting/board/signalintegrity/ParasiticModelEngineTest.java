package app.freerouting.board.signalintegrity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.signalintegrity.model.LayerSpec;
import app.freerouting.board.signalintegrity.model.LayerStackup;
import app.freerouting.board.signalintegrity.models.ParasiticModelEngine;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.CrossSectionResult;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DataFidelity;
import app.freerouting.board.signalintegrity.models.QuasiStaticRlgcCache;
import app.freerouting.board.signalintegrity.query.NetGroupingPort;
import app.freerouting.board.signalintegrity.structure.StructuralClassifier;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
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
import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link QuasiStaticRlgcCache} and {@link ParasiticModelEngine}. */
class ParasiticModelEngineTest {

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
  void rlgcCacheHandlesNullNaNBypassAndExactStubResonance() {
    QuasiStaticRlgcCache cache = new QuasiStaticRlgcCache();

    // First hit computes & caches; second hit returns cached value
    CrossSectionResult first = cache.evaluate(false, 200.0, 350.0, 200.0, 4.2);
    CrossSectionResult second = cache.evaluate(false, 200.0, 350.0, 200.0, 4.2);
    assertEquals(DataFidelity.CALIBRATED, first.fidelity());
    assertTrue(first.z0Ohms() > 20.0 && first.z0Ohms() < 120.0);
    assertEquals(first.z0Ohms(), second.z0Ohms());
    assertEquals(1, cache.misses());
    assertEquals(1, cache.hits());

    // Invalid / non-finite inputs return UNAVAILABLE
    assertEquals(
        DataFidelity.UNAVAILABLE, cache.evaluate(false, 0.0, 350.0, 200.0, 4.2).fidelity());
    assertEquals(
        DataFidelity.UNAVAILABLE, cache.evaluate(false, Double.NaN, 350.0, 200.0, 4.2).fidelity());
    assertEquals(
        DataFidelity.UNAVAILABLE, cache.evaluate(false, 200.0, 350.0, Double.NaN, 4.2).fidelity());

    // Out-of-range dimensions bypass cache rather than saturating into a colliding key
    CrossSectionResult hugeH = cache.evaluate(false, 50_000.0, 350.0, 200.0, 4.2);
    CrossSectionResult hugeW = cache.evaluate(false, 200.0, 80_000.0, 200.0, 4.2);
    assertEquals(DataFidelity.CALIBRATED, hugeH.fidelity());
    assertEquals(DataFidelity.CALIBRATED, hugeW.fidelity());
    assertEquals(5, cache.bypasses());

    // Lorentzian guards: s=0 -> 1.0, extreme s/h -> 0.0, invalid ref -> 0.0
    assertEquals(1.0, QuasiStaticRlgcCache.lorentzianDecay(0.0, 200.0), 1e-12);
    assertEquals(0.0, QuasiStaticRlgcCache.lorentzianDecay(1e12, 1.0), 1e-12);
    assertEquals(0.0, QuasiStaticRlgcCache.lorentzianDecay(Double.NaN, 200.0), 1e-12);
    assertEquals(0.0, QuasiStaticRlgcCache.lorentzianDecay(100.0, 0.0), 1e-12);

    // Quarter-wave stub resonance constant check: L = 1 mm, er = 4 -> 37.474 GHz
    assertEquals(37.47405725, QuasiStaticRlgcCache.stubResonanceGhz(1.0, 4.0), 1e-5);
    assertNull(QuasiStaticRlgcCache.stubResonanceGhz(null, 4.0));
    assertNull(QuasiStaticRlgcCache.stubResonanceGhz(0.0, 4.0));
    assertNull(QuasiStaticRlgcCache.stubResonanceGhz(1.0, 0.0));

    // Adversarial collision check: flooding > MAX_ENTRIES never returns stale cross-key values
    CrossSectionResult refA = cache.evaluate(false, 200.0, 350.0, 200.0, 4.2);
    for (int i = 1; i <= QuasiStaticRlgcCache.MAX_ENTRIES + 64; i++) {
      cache.evaluate(false, 200.0, 100.0 + (i % 500), 100.0 + (i / 500), 4.2);
    }
    CrossSectionResult afterEvict = cache.evaluate(false, 200.0, 350.0, 200.0, 4.2);
    assertEquals(refA.z0Ohms(), afterEvict.z0Ohms(), 1e-12);
    assertEquals(refA.couplingCoeff(), afterEvict.couplingCoeff(), 1e-12);
  }

  @Test
  void engineHandlesNullInputsAndDistinguishesCalibratedVsFallback() {
    assertEquals(
        DataFidelity.UNAVAILABLE,
        ParasiticModelEngine.analyze(null, null, null, null).overallFidelity());

    // Defensive compact constructor on StructuralContext normalizes null arrays
    StructuralContext empty =
        new StructuralContext(0L, 0L, null, null, null, null, null, null, null);
    assertEquals(0, empty.planesByLayer().length);
    assertTrue(!empty.isReferencePlaneLayer(0));

    Layer[] layers = {
      new Layer("Top", true, 0.0),
      new Layer("In1", true, 0.2),
      new Layer("GND", false, 0.8),
      new Layer("Bot", true, 1.6)
    };
    RoutingBoard board = createBoard(layers, new IntBox(0, 0, 20_000, 20_000));
    board.rules.nets.add("N1", 1, false);
    board.rules.nets.add("N2", 1, false);
    board.rules.nets.add("GND", 1, true);

    board.insertItem(
        new ConductionArea(
            new IntBox(500, 500, 19_500, 19_500),
            2,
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
            board));

    // Edge-coupled pair on layer 0 + broadside overlapping net on layer 1
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(1000, 1000), new IntPoint(6000, 1000)}),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(1000, 1400), new IntPoint(6000, 1400)}),
        0,
        100,
        new int[] {2},
        1,
        FixedState.UNFIXED);
    board.insertTraceWithoutCleaning(
        new Polyline(new Point[] {new IntPoint(1000, 1000), new IntPoint(6000, 1000)}),
        1,
        100,
        new int[] {2},
        1,
        FixedState.UNFIXED);

    IntBox pad = new IntBox(-250, -250, 250, 250);
    Padstack th = board.library.padstacks.add("th", new IntBox[] {pad, pad, pad, pad}, true, true);
    board.insertItem(
        new Via(
            th, new IntPoint(1000, 1000), new int[] {1}, 1, 0, 0, FixedState.UNFIXED, true, board));

    StructuralContext ctx = StructuralClassifier.analyze(board, NetGroupingPort.NONE, null, false);

    // Without dielectric stackup -> RELATIVE_FALLBACK (no fabricated ohms/GHz)
    ParasiticSummary fallback = ParasiticModelEngine.analyze(board, ctx, null, null);
    assertEquals(DataFidelity.RELATIVE_FALLBACK, fallback.overallFidelity());
    assertTrue(fallback.couplings().length >= 1);
    assertTrue(fallback.densityField().maxDensity() > 0.0);
    assertNull(fallback.viaModels()[0].stubResonanceGhz());

    // With complete dielectric stackup -> CALIBRATED (physical stub resonance present)
    LayerStackup stackup =
        new LayerStackup(
            List.of(
                new LayerSpec(0, true, 0.0, 35.0, 200.0, 4.2, true),
                new LayerSpec(1, true, 0.2, 35.0, 600.0, 4.2, false),
                new LayerSpec(2, false, 0.8, 35.0, 800.0, 4.2, false),
                new LayerSpec(3, true, 1.6, 35.0, null, null, true)));
    ParasiticSummary calibrated = ParasiticModelEngine.analyze(board, ctx, stackup, null);
    assertEquals(DataFidelity.CALIBRATED, calibrated.overallFidelity());
    assertNotNull(calibrated.viaModels()[0].stubResonanceGhz());

    // Determinism check
    ParasiticSummary calibrated2 = ParasiticModelEngine.analyze(board, ctx, stackup, null);
    assertEquals(calibrated.couplings().length, calibrated2.couplings().length);
    assertEquals(calibrated.viaModels().length, calibrated2.viaModels().length);

    // Clean abort on thread interrupt
    Thread.currentThread().interrupt();
    try {
      assertThrows(
          IllegalStateException.class,
          () -> ParasiticModelEngine.analyze(board, ctx, stackup, null));
    } finally {
      Thread.interrupted();
    }
  }
}
