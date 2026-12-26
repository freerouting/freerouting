package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import app.freerouting.board.signalintegrity.adapter.BasicBoardPhysicsAdapter;
import app.freerouting.board.signalintegrity.models.ParasiticModelEngine;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.models.ParasiticSummary.DataFidelity;
import app.freerouting.board.signalintegrity.structure.StructuralClassifier;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.settings.sources.TestingSettings;
import app.freerouting.util.RuntimeTelemetryProvider;
import org.junit.jupiter.api.Test;

/**
 * Real-fixture verification of {@link ParasiticModelEngine} on 2-layer and 4-layer boards with JVM
 * warmup, stage heap readout, and authoritative DRC checks.
 */
class ParasiticModelEngineFixtureTest extends RoutingFixtureTest {

  private static TestingSettings fastBounded(int maxItems) {
    TestingSettings ts = new TestingSettings();
    ts.setMaxPasses(1);
    ts.setMaxItems(maxItems);
    ts.setOptimizerEnabled(false);
    return ts;
  }

  @Test
  void evaluatesTwoLayerAndFourLayerFixturesDeterministicallyWithZeroDrcViolations() {
    runFixture("Issue508-DAC2020_bm01.dsn", 50);
    runFixture("Fanout-blind-via-plane-garland-4layer.dsn", 50);
    runFixture("Issue1161-plane-stitching-via.dsn", 50);
  }

  private void runFixture(String filename, int maxItems) {
    RoutingJob job = runRoutingJob(getRoutingJob(filename, fastBounded(maxItems)));
    BasicBoardPhysicsAdapter adapter = BasicBoardPhysicsAdapter.fromBoard(job.board);
    StructuralContext ctx =
        StructuralClassifier.analyze(job.board, adapter.netGroups(), null, false);

    // Warmup pass before timing
    ParasiticModelEngine.analyze(job.board, ctx, adapter.stackup(), null);

    RuntimeTelemetryProvider telemetry = RuntimeTelemetryProvider.get();
    float beforeHeapMb = telemetry.currentHeapUsageMb();
    ParasiticSummary summary =
        ParasiticModelEngine.analyze(job.board, ctx, adapter.stackup(), null);
    float afterHeapMb = telemetry.currentHeapUsageMb();

    assertNotNull(summary);
    assertEquals(DataFidelity.RELATIVE_FALLBACK, summary.overallFidelity());
    assertEquals(0, new DesignRulesChecker(job.board, null).getAllClearanceViolations().size());

    System.out.printf(
        "Tier2 [%s]: build=%.3f ms, couplings=%d, risks=%d, vias=%d, disc=%d,"
            + " densityMax=%.3f, heap=%.1f->%.1f MB%n",
        filename,
        summary.buildNanos() / 1_000_000.0,
        summary.couplings().length,
        summary.returnPathRisks().length,
        summary.viaModels().length,
        summary.discontinuities().length,
        summary.densityField().maxDensity(),
        beforeHeapMb,
        afterHeapMb);
  }
}
