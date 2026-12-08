package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.settings.sources.TestingSettings;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression fixture for Issue #1133: dense BGA fanout on {@code sbc_sbc} (4-layer, 525 SMD pins).
 *
 * <p>Runs the fanout stage only (autorouter and optimizer disabled) so the test stays bounded while
 * exercising multi-pass BGA escape behaviour and verifying zero DRC violations.
 */
class Issue1133DenseBgaFanoutTest extends RoutingFixtureTest {

  private static final String FIXTURE = "Issue1133-sbc_sbc.dsn";

  @Test
  @Tag("slow")
  void testSbcSbcFanoutCompletesWithoutViolations() {
    TestingSettings settings = new TestingSettings();
    settings.setJobTimeoutString("00:03:00");
    settings.setMaxPasses(100);
    settings.setMaxItems(0);
    settings.setFanoutEnabled(true);
    settings.setRouterEnabled(false);
    settings.setOptimizerEnabled(false);

    RoutingJob job = getRoutingJob(FIXTURE, settings);
    runRoutingJob(job);

    assertEquals(RoutingJobState.COMPLETED, job.state, "Fanout job should complete");

    BoardStatistics stats = getBoardStatistics(job);
    assertTrue(
        stats.fanout.escapedCount >= 450,
        "Expected at least 450 escaped SMD pins on sbc_sbc, got "
            + stats.fanout.escapedCount
            + " / "
            + stats.fanout.totalSmdPins);

    assertRoutingResult(job, FIXTURE).exactClearanceViolations(0).check();
  }
}
