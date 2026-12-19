package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.core.scoring.BoardScoreBreakdown;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.kicad.KiCadProject;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.KiCadProjectSettings;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlindViaSettingsPrecedenceTest {

  @Test
  void freshRouterSettingsFieldsMustRemainNullable() {
    RouterSettings empty = new RouterSettings();
    assertNull(empty.autorouter.blindViasAllowed);
    assertNull(empty.autorouter.autoGenerateBlindVias);
    assertNull(empty.scoring.blindViaCosts);
  }

  @Test
  void defaultSettingsPopulateBlindViaDefaults() {
    RouterSettings defaults = new DefaultSettings().getSettings();
    assertEquals(DefaultSettings.DEFAULT_BLIND_VIAS_ALLOWED, defaults.autorouter.blindViasAllowed);
    assertEquals(
        DefaultSettings.DEFAULT_AUTO_GENERATE_BLIND_VIAS,
        defaults.autorouter.autoGenerateBlindVias);
    assertEquals(DefaultSettings.DEFAULT_BLIND_VIA_COSTS, defaults.scoring.blindViaCosts);
  }

  @Test
  void priorityLadderOverridesBlindViasIndependentlyOfBuriedVias() {
    RouterSettings dsn = new RouterSettings();
    dsn.setBlindViasAllowed(true);
    dsn.setBuriedViasAllowed(true);
    SettingsSource dsnSource = fixedSource("DSN", 20, dsn);

    String json =
        """
        {
          "board": {
            "design_settings": {
              "rules": {
                "allow_blind_buried_vias": false
              }
            }
          }
        }
        """;
    KiCadProject parsed = KiCadProject.parse(json, "test.kicad_pro");
    assertEquals(Boolean.FALSE, parsed.allowBlindBuriedVias());
    KiCadProjectSettings kiCadSource = new KiCadProjectSettings(parsed);

    SettingsMerger merger = new SettingsMerger();
    merger.addOrReplaceSources(new DefaultSettings());
    merger.addOrReplaceSources(dsnSource);
    merger.addOrReplaceSources(kiCadSource);

    // KiCadProjectSettings (priority 25) overrides DSN (priority 20) for both blind & buried
    RouterSettings afterKiCad = merger.merge();
    assertFalse(afterKiCad.getBlindViasAllowed());
    assertFalse(afterKiCad.getBuriedViasAllowed());

    // RulesFileSettings (priority 40) overrides KiCad (25) for blind without enabling buried
    RouterSettings rules = new RouterSettings();
    rules.setBlindViasAllowed(true);
    merger.addOrReplaceSources(fixedSource("Rules", 40, rules));
    RouterSettings afterRules = merger.merge();
    assertTrue(afterRules.getBlindViasAllowed());
    assertFalse(afterRules.getBuriedViasAllowed());

    // CliSettings (priority 60) overrides Rules (40)
    CliSettings cli =
        new CliSettings(
            new String[] {
              "--router.autorouter.blind_vias_allowed=false",
              "--router.autorouter.auto_generate_blind_vias=true",
              "--router.scoring.blind_via_costs=110"
            });
    merger.addOrReplaceSources(cli);
    RouterSettings afterCli = merger.merge();
    assertFalse(afterCli.getBlindViasAllowed());
    assertTrue(afterCli.getAutoGenerateBlindVias());
    assertEquals(110, afterCli.getBlindViaCosts());
    assertFalse(afterCli.getBuriedViasAllowed());
  }

  @Test
  void applyNewValuesFromDoesNotFireBlindEventsForPartialNullSources() {
    RouterSettings target = new DefaultSettings().getSettings();
    List<String> firedProperties = new ArrayList<>();
    target.addPropertyChangeListener(evt -> firedProperties.add(evt.getPropertyName()));

    RouterSettings partialSource = new RouterSettings();
    partialSource.setMaxPasses(5);
    target.applyNewValuesFrom(partialSource);

    assertFalse(firedProperties.contains("autorouter.blindViasAllowed"));
    assertFalse(firedProperties.contains("scoring.blindViaCosts"));

    RouterSettings blindSource = new RouterSettings();
    blindSource.setBlindViasAllowed(false);
    blindSource.setBlindViaCosts(90);
    target.applyNewValuesFrom(blindSource);

    assertTrue(firedProperties.contains("autorouter.blindViasAllowed"));
    assertTrue(firedProperties.contains("scoring.blindViaCosts"));
  }

  @Test
  void boardScoreAppliesNullSafeBlindViaDifferential() {
    BoardStatistics stats = new BoardStatistics();
    stats.connections.maximumCount = 10;
    stats.connections.incompleteCount = 0;
    stats.bends.totalCount = 0;
    stats.traces.totalLength = 0f;
    stats.traces.totalLengthMm = 0f;
    stats.vias.totalCount = 5;
    stats.vias.blindCount = 2;
    stats.vias.buriedCount = 1;

    RoutingCostSettings weights = new RoutingCostSettings();
    weights.unroutedNetPenalty = 1000f;
    weights.clearanceViolationPenalty = 100f;
    weights.bendPenalty = 1f;
    weights.defaultPreferredDirectionTraceCost = 1.0;
    weights.viaCosts = 50;
    weights.blindViaCosts = 65;
    weights.buriedViaCosts = 75;

    // 5 total vias at 50 + 2 blind * (65 - 50) + 1 buried * (75 - 50) = 250 + 30 + 25 = 305
    BoardScoreBreakdown breakdown = BoardScoreBreakdown.of(stats, weights);
    assertEquals(305f, breakdown.viasCost, 0.001f);
    assertEquals(stats.calculateScore(weights), breakdown.rawScore, 0.001f);

    // Omitted blindViaCosts falls back to viaCosts (250 + 25 = 275) without throwing
    weights.blindViaCosts = null;
    BoardScoreBreakdown fallback = BoardScoreBreakdown.of(stats, weights);
    assertEquals(275f, fallback.viasCost, 0.001f);
    assertEquals(stats.calculateScore(weights), fallback.rawScore, 0.001f);
  }

  private static SettingsSource fixedSource(String name, int priority, RouterSettings settings) {
    return new SettingsSource() {
      @Override
      public RouterSettings getSettings() {
        return settings;
      }

      @Override
      public String getSourceName() {
        return name;
      }

      @Override
      public int getPriority() {
        return priority;
      }
    };
  }
}
