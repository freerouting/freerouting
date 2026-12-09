package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import app.freerouting.settings.sources.DefaultSettings;
import org.junit.jupiter.api.Test;

class AutorouterTryHarderSettingsTest {

  @Test
  void tryHarderEnablesExplorationWithoutClearingUserPatience() {
    RouterSettings settings = new DefaultSettings().getSettings();
    assertFalse(Boolean.TRUE.equals(settings.autorouter.tryHarder));
    settings.autorouter.tryHarder = true;
    settings.autorouter.explorePatience = 0;
    settings.autorouter.fallbackStrategies = "none";
    settings.autorouter.residualRepairMaxOpen = 0;
    settings.validateAgainstBoard(null);
    assertEquals(
        AutorouterSettings.TRY_HARDER_EXPLORE_PATIENCE, settings.autorouter.explorePatience);
    assertEquals(4, settings.autorouter.residualRepairMaxOpen);
    assertEquals(
        DefaultSettings.DEFAULT_FALLBACK_STRATEGIES, settings.autorouter.fallbackStrategies);
  }

  @Test
  void oversizedMaxPassesClampToCapNotUnlimited() {
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.autorouter.maxPasses = 20000;
    settings.validateAgainstBoard(null);
    assertEquals(9999, settings.autorouter.maxPasses);
    settings.autorouter.maxPasses = -3;
    settings.validateAgainstBoard(null);
    assertEquals(0, settings.autorouter.maxPasses);
  }

  @Test
  void tryHarderDoesNotLowerAnExplicitPatience() {
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.autorouter.tryHarder = true;
    settings.autorouter.explorePatience = 12;
    settings.validateAgainstBoard(null);
    assertEquals(12, settings.autorouter.explorePatience);
  }
}
