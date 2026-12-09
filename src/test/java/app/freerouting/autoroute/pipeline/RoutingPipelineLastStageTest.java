package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import org.junit.jupiter.api.Test;

class RoutingPipelineLastStageTest {

  @Test
  void defaultUnlimitedPassesStillRunLastStageDanglingCopper() {
    RouterSettings settings = new DefaultSettings().getSettings();
    assertTrue(settings.autorouter.maxPasses == 0);
    assertTrue(RoutingPipeline.runsLastStageDanglingCopper(settings));
  }

  @Test
  void positivePassCapStillRunsCleanup() {
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.autorouter.maxPasses = 5;
    assertTrue(RoutingPipeline.runsLastStageDanglingCopper(settings));
  }

  @Test
  void nullSettingsDoNotRunCleanup() {
    assertFalse(RoutingPipeline.runsLastStageDanglingCopper(null));
  }
}
