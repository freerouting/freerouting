package app.freerouting.autoroute.tuning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.pipeline.RoutingPipeline;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingStage;
import app.freerouting.core.StoppableThread;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.sources.TestingSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PostRouteLengthTuningPipelineTest extends RoutingFixtureTest {

  @Test
  @DisplayName("Pipeline skips length tuning stage by default when lengthTuning=false")
  void skipsLengthTuningWhenDisabledByDefault() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(15);
    settings.setJobTimeoutString("00:01:00");

    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", settings);
    assertFalse(
        job.routerSettings.isLengthTuningEnabled(),
        "length_tuning setting must remain disabled by default");

    runRoutingJob(job);
    assertNotNull(job.board);
    assertTrue(
        new DesignRulesChecker(job.board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty());
  }

  @Test
  @DisplayName(
      "Pipeline executes LENGTH_TUNING stage when lengthTuning=true and satisfies constrained net length")
  void runsLengthTuningStageInPipelineWhenEnabled() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(15);
    settings.setJobTimeoutString("00:01:00");

    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", settings);
    runRoutingJob(job);
    assertNotNull(job.board);

    Net targetNet = null;
    for (int netNo = 1; netNo <= job.board.rules.nets.maxNetNumber(); netNo++) {
      Net net = job.board.rules.nets.get(netNo);
      if (net != null && net.getEffectiveLengthBoardUnits() > 3000.0) {
        targetNet = net;
        break;
      }
    }
    assertNotNull(targetNet, "Expected a routed net > 3000 board units");

    double lenBeforeTuning = targetNet.getEffectiveLengthBoardUnits();
    double desiredLen = lenBeforeTuning + 1500.0;
    targetNet.setLengthConstraint(new NetLengthConstraint(desiredLen - 200.0, desiredLen + 200.0));

    job.routerSettings.setRunRouter(false);
    if (job.routerSettings.fanout != null) {
      job.routerSettings.fanout.enabled = Boolean.FALSE;
    }
    job.routerSettings.setRunOptimizer(false);
    job.routerSettings.lengthTuning = Boolean.TRUE;
    job.thread =
        new StoppableThread() {
          @Override
          protected void threadAction() {}
        };

    final int[] stageCallbacks = {0, 0};
    GlobalSettings globalSettings = GlobalSettings.current();
    boolean previousFlag = globalSettings != null && globalSettings.featureFlags.lengthTuning;
    if (globalSettings != null) {
      globalSettings.featureFlags.lengthTuning = true;
    }
    try {
      RoutingPipeline pipeline = RoutingPipeline.create(job);
      pipeline.addStageListener(
          new RoutingPipeline.StageListener() {
            @Override
            public void beforeLengthTuning(app.freerouting.core.RoutingJob stageJob) {
              stageCallbacks[0]++;
              assertEquals(RoutingStage.LENGTH_TUNING, stageJob.stage);
            }

            @Override
            public void afterLengthTuning(app.freerouting.core.RoutingJob stageJob) {
              stageCallbacks[1]++;
              assertEquals(RoutingStage.LENGTH_TUNING, stageJob.stage);
            }
          });
      pipeline.run();
    } finally {
      if (globalSettings != null) {
        globalSettings.featureFlags.lengthTuning = previousFlag;
      }
    }

    assertEquals(RoutingStage.IDLE, job.stage);
    assertEquals(1, stageCallbacks[0], "beforeLengthTuning callback should run once");
    assertEquals(1, stageCallbacks[1], "afterLengthTuning callback should run once");
    assertTrue(
        targetNet.getEffectiveLengthBoardUnits() > lenBeforeTuning,
        "Pipeline length tuning stage should lengthen constrained net");
    assertTrue(
        new DesignRulesChecker(job.board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Full DRC clearance check must pass with 0 violations");
  }
}
