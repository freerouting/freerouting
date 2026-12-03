package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import app.freerouting.autoroute.pipeline.BatchOptimizer;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.StoppableThread;
import app.freerouting.settings.OptimizerPatience;
import app.freerouting.settings.sources.TestingSettings;
import org.junit.jupiter.api.Test;

/**
 * With an improvement threshold of zero ({@link OptimizerPatience#EXHAUSTIVE}), a pass without gain
 * never met the stop rule. Each such pass restarts from the same incumbent, and only its preferred
 * directions, which alternate, tell it apart from the one before: the optimizer cycled between two
 * candidates until its timeout or {@code max_passes} (ZX81 board of discussion #508, passes 5 to 8:
 * -246.03, -256.56, -246.03, -256.56).
 */
class OptimizerExhaustiveRepeatTest extends RoutingFixtureTest {

  private static final String FIXTURE = "LED_port-status-CA-pour-only-areas-skipped.dsn";

  @Test
  void exhaustiveOptimizerStopsAfterTwoPassesWithoutGainWithNormalRipupCosts() {
    TestingSettings routeSettings = new TestingSettings();
    routeSettings.setJobTimeoutString("00:01:00");
    RoutingJob routedJob = getRoutingJob(FIXTURE, routeSettings);
    assertNotNull(routedJob);
    routedJob.routerSettings.setRunOptimizer(false);
    runRoutingJob(routedJob);
    assertNotNull(routedJob.board);
    assertEquals(0, routedJob.board.getStatistics().connections.incompleteCount);

    // Pass 1 has the increased ripup costs, and hands over to the normal ones without gain;
    // passes 2 and 3 have the normal ripup costs and both preferred directions, without gain.
    assertEquals(3, passesWithoutAnyGain(routedJob.board.deepCopy(), 10));
  }

  private int passesWithoutAnyGain(RoutingBoard board, int maxPasses) {
    TestingSettings settings = new TestingSettings();
    settings.setJobTimeoutString("00:01:00");
    RoutingJob job = getRoutingJob(FIXTURE, settings);
    assertNotNull(job);
    job.board = board;
    job.thread = new NoOpStoppableThread();
    job.routerSettings.setOptimizerPatience(OptimizerPatience.EXHAUSTIVE);
    job.routerSettings.optimizer.enablePreflightGuards = false;
    job.routerSettings.optimizer.maxPasses = maxPasses;
    job.routerSettings.optimizer.maxThreads = 1;

    BatchOptimizer optimizer = new BatchOptimizer(job);
    optimizer.setCandidateTaskFactory(
        (itemId, withPreferredDirections, baselineMetrics) ->
            () -> BatchOptimizer.unimprovedCandidate(itemId));
    optimizer.runBatchLoop();

    assertNotNull(job.resultPhaseMetrics.optimizer);
    return job.resultPhaseMetrics.optimizer.passesCompleted;
  }

  private static final class NoOpStoppableThread extends StoppableThread {
    @Override
    protected void threadAction() {}
  }
}
