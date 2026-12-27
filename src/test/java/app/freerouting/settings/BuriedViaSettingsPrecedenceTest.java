package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.core.scoring.BoardScoreBreakdown;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.kicad.KiCadProject;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.KiCadProjectSettings;
import org.junit.jupiter.api.Test;

class BuriedViaSettingsPrecedenceTest {

  @Test
  void freshRouterSettingsFieldsMustRemainNullable() {
    RouterSettings empty = new RouterSettings();
    assertNull(empty.autorouter.buriedViasAllowed);
    assertNull(empty.autorouter.autoGenerateBuriedVias);
    assertNull(empty.scoring.buriedViaCosts);
  }

  @Test
  void defaultSettingsPopulateBuriedViaDefaults() {
    RouterSettings defaults = new DefaultSettings().getSettings();
    assertEquals(
        DefaultSettings.DEFAULT_BURIED_VIAS_ALLOWED, defaults.autorouter.buriedViasAllowed);
    assertEquals(
        DefaultSettings.DEFAULT_AUTO_GENERATE_BURIED_VIAS,
        defaults.autorouter.autoGenerateBuriedVias);
    assertEquals(DefaultSettings.DEFAULT_BURIED_VIA_COSTS, defaults.scoring.buriedViaCosts);
  }

  @Test
  void kiCadProjectAndCliPrecedenceWorks() {
    KiCadProject legacyProject = KiCadProject.fromBoardSetup("legacy.kicad_pcb", 200.0);
    assertNull(legacyProject.allowBlindBuriedVias());
    assertNull(new KiCadProjectSettings(legacyProject).getSettings().autorouter.buriedViasAllowed);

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

    CliSettings cli =
        new CliSettings(
            new String[] {
              "--router.autorouter.buried_vias_allowed=true",
              "--router.autorouter.auto_generate_buried_vias=true",
              "--router.scoring.buried_via_costs=120"
            });

    SettingsMerger merger = new SettingsMerger();
    merger.addOrReplaceSources(new DefaultSettings());
    merger.addOrReplaceSources(new KiCadProjectSettings(parsed));
    merger.addOrReplaceSources(cli);

    RouterSettings merged = merger.merge();
    assertTrue(merged.getBuriedViasAllowed());
    assertTrue(merged.getAutoGenerateBuriedVias());
    assertEquals(120, merged.getBuriedViaCosts());
  }

  @Test
  void boardScoreAppliesNullSafeBuriedViaDifferential() {
    BoardStatistics stats = new BoardStatistics();
    stats.connections.maximumCount = 10;
    stats.connections.incompleteCount = 0;
    stats.bends.totalCount = 0;
    stats.traces.totalLength = 0f;
    stats.traces.totalLengthMm = 0f;
    stats.vias.totalCount = 5;
    stats.vias.buriedCount = 2;

    RoutingCostSettings weights = new RoutingCostSettings();
    weights.unroutedNetPenalty = 1000f;
    weights.clearanceViolationPenalty = 100f;
    weights.bendPenalty = 1f;
    weights.defaultPreferredDirectionTraceCost = 1.0;
    weights.viaCosts = 50;
    weights.buriedViaCosts = 75;

    // 5 total vias at 50 + 2 buried * (75 - 50) = 250 + 50 = 300
    BoardScoreBreakdown breakdown = BoardScoreBreakdown.of(stats, weights);
    assertEquals(300f, breakdown.viasCost, 0.001f);
    assertEquals(stats.calculateScore(weights), breakdown.rawScore, 0.001f);

    // Omitted buriedViaCosts falls back to viaCosts (250) without throwing
    weights.buriedViaCosts = null;
    BoardScoreBreakdown fallback = BoardScoreBreakdown.of(stats, weights);
    assertEquals(250f, fallback.viasCost, 0.001f);
    assertEquals(stats.calculateScore(weights), fallback.rawScore, 0.001f);
  }
}
