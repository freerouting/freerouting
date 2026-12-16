package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.pipeline.BatchOptimizer;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.settings.OptimizerPatience;
import app.freerouting.settings.sources.TestingSettings;
import org.junit.jupiter.api.Test;

/**
 * The improvement threshold of the optimizer judges its passes with the normal ripup costs. The
 * first passes run with the increased ripup costs of the start, which let them reroute few items.
 * On LED_port-status-CA (PCBench), they all improve the board, the last one by less than the 2.5%
 * of the balanced preset, and the optimizer used to stop there, before any pass with the normal
 * ripup costs.
 */
class OptimizerThresholdAfterIncreasedRipupCostsTest extends RoutingFixtureTest {

  private static final String FIXTURE = "LED_port-status-CA-pour-only-areas-skipped.dsn";

  @Test
  void balancedOptimizerGoesOnWithNormalRipupCostsAfterASmallGain() {
    TestingSettings routeSettings = new TestingSettings();
    routeSettings.setJobTimeoutString("00:01:00");
    RoutingJob routedJob = getRoutingJob(FIXTURE, routeSettings);
    assertNotNull(routedJob);
    routedJob.routerSettings.setRunOptimizer(false);
    runRoutingJob(routedJob);
    assertNotNull(routedJob.board);
    assertEquals(0, routedJob.board.getStatistics().connections.incompleteCount);

    TestingSettings settings = new TestingSettings();
    settings.setJobTimeoutString("00:02:00");
    RoutingJob job = getRoutingJob(FIXTURE, settings);
    assertNotNull(job);
    job.board = routedJob.board.deepCopy();
    job.thread = new NoOpStoppableThread();
    job.routerSettings.setOptimizerPatience(OptimizerPatience.BALANCED);
    job.routerSettings.optimizer.maxThreads = 1;
    assertFalse(job.routerSettings.optimizer.keepIncreasedRipupCosts);

    BatchOptimizer optimizer = new BatchOptimizer(job);
    optimizer.runBatchLoop();

    assertNotNull(job.resultPhaseMetrics.optimizer);
    assertTrue(job.resultPhaseMetrics.optimizer.passesCompleted >= 2);
    assertFalse(
        optimizer.usesIncreasedRipupCosts(),
        "the optimizer stopped before any pass with the normal ripup costs");
  }

  private static final class NoOpStoppableThread extends StoppableThread {
    @Override
    protected void threadAction() {}
  }
}
