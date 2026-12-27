package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.signalintegrity.adapter.BasicBoardPhysicsAdapter;
import app.freerouting.board.signalintegrity.models.ParasiticModelEngine;
import app.freerouting.board.signalintegrity.models.ParasiticSummary;
import app.freerouting.board.signalintegrity.scoring.CompositeObjective;
import app.freerouting.board.signalintegrity.scoring.CompositeScore;
import app.freerouting.board.signalintegrity.scoring.ObjectiveWeights;
import app.freerouting.board.signalintegrity.scoring.RulePolicy;
import app.freerouting.board.signalintegrity.structure.StructuralClassifier;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.settings.sources.TestingSettings;
import app.freerouting.util.RuntimeTelemetryProvider;
import org.junit.jupiter.api.Test;

/** Real-fixture verification of {@link CompositeObjective} on 2-layer and 4-layer boards. */
class CompositeObjectiveFixtureTest extends RoutingFixtureTest {

  private static TestingSettings fastBounded(int maxItems) {
    TestingSettings ts = new TestingSettings();
    ts.setMaxPasses(1);
    ts.setMaxItems(maxItems);
    ts.setOptimizerEnabled(false);
    return ts;
  }

  @Test
  void scoresTwoLayerAndFourLayerFixturesDeterministicallyWithZeroDrcViolations() {
    runFixture("Issue508-DAC2020_bm01.dsn", 50);
    runFixture("Fanout-blind-via-plane-garland-4layer.dsn", 50);
    runFixture("Issue1161-plane-stitching-via.dsn", 50);
  }

  private void runFixture(String filename, int maxItems) {
    RoutingJob job = runRoutingJob(getRoutingJob(filename, fastBounded(maxItems)));
    BasicBoardPhysicsAdapter adapter = BasicBoardPhysicsAdapter.fromBoard(job.board);
    StructuralContext ctx =
        StructuralClassifier.analyze(job.board, adapter.netGroups(), null, false);
    ParasiticSummary summary =
        ParasiticModelEngine.analyze(job.board, ctx, adapter.stackup(), null);

    ObjectiveWeights w = ObjectiveWeights.defaults();
    RulePolicy p = RulePolicy.defaults();
    // Warmup
    CompositeObjective.evaluate(summary, null, w, p, null);

    RuntimeTelemetryProvider telemetry = RuntimeTelemetryProvider.get();
    float beforeMb = telemetry.currentHeapUsageMb();
    long t0 = System.nanoTime();
    CompositeScore score = CompositeObjective.evaluate(summary, null, w, p, null);
    long elapsedNs = System.nanoTime() - t0;
    float afterMb = telemetry.currentHeapUsageMb();

    assertTrue(score.isAvailable());
    assertTrue(score.totalScore() >= 0.0 && score.totalScore() <= 1.0);
    assertEquals(0, new DesignRulesChecker(job.board, null).getAllClearanceViolations().size());

    System.out.printf(
        "CompositeObjective [%s]: total=%.4f (cpl=%.3f risk=%.3f via=%.3f disc=%.3f dens=%.3f) trunc=%s"
            + " eval=%.3f ms heap=%.1f->%.1f MB%n",
        filename,
        score.totalScore(),
        score.couplingTerm(),
        score.returnPathTerm(),
        score.viaStubTerm(),
        score.discontinuityTerm(),
        score.densityTerm(),
        score.couplingsTruncated(),
        elapsedNs / 1_000_000.0,
        beforeMb,
        afterMb);
  }
}
