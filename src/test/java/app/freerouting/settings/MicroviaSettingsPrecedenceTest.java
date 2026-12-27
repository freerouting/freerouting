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

class MicroviaSettingsPrecedenceTest {

  @Test
  void freshRouterSettingsFieldsMustRemainNullable() {
    RouterSettings empty = new RouterSettings();
    assertNull(empty.autorouter.microviasAllowed);
    assertNull(empty.autorouter.autoGenerateMicrovias);
    assertNull(empty.autorouter.stackedMicroviasAllowed);
    assertNull(empty.autorouter.microviaDiameterUm);
    assertNull(empty.autorouter.microviaDrillUm);
    assertNull(empty.scoring.microviaCosts);
  }

  @Test
  void defaultSettingsPopulateMicroviaDefaults() {
    RouterSettings defaults = new DefaultSettings().getSettings();
    assertEquals(DefaultSettings.DEFAULT_MICROVIAS_ALLOWED, defaults.autorouter.microviasAllowed);
    assertEquals(
        DefaultSettings.DEFAULT_AUTO_GENERATE_MICROVIAS, defaults.autorouter.autoGenerateMicrovias);
    assertEquals(
        DefaultSettings.DEFAULT_STACKED_MICROVIAS_ALLOWED,
        defaults.autorouter.stackedMicroviasAllowed);
    assertEquals(
        DefaultSettings.DEFAULT_MICROVIA_DIAMETER_UM, defaults.autorouter.microviaDiameterUm);
    assertEquals(DefaultSettings.DEFAULT_MICROVIA_DRILL_UM, defaults.autorouter.microviaDrillUm);
    assertEquals(DefaultSettings.DEFAULT_MICROVIA_COSTS, defaults.scoring.microviaCosts);
  }

  @Test
  void kiCadProjectMicroviaDimensionsAndCliPrecedenceWork() {
    String json =
        """
        {
          "board": {
            "design_settings": {
              "rules": {
                "microvia_size": 0.22,
                "microvia_drill": 0.11
              }
            }
          }
        }
        """;
    KiCadProject parsed = KiCadProject.parse(json, "hdi.kicad_pro");
    assertEquals(220.0, parsed.microviaSizeUm(), 0.001);
    assertEquals(110.0, parsed.microviaDrillUm(), 0.001);

    SettingsMerger merger = new SettingsMerger();
    merger.addOrReplaceSources(new DefaultSettings());
    merger.addOrReplaceSources(new KiCadProjectSettings(parsed));

    RouterSettings afterKiCad = merger.merge();
    assertEquals(220.0, afterKiCad.getMicroviaDiameterUm(), 0.001);
    assertEquals(110.0, afterKiCad.getMicroviaDrillUm(), 0.001);

    CliSettings cli =
        new CliSettings(
            new String[] {
              "--router.autorouter.microvias_allowed=false",
              "--router.autorouter.auto_generate_microvias=true",
              "--router.autorouter.stacked_microvias_allowed=true",
              "--router.scoring.microvia_costs=42"
            });
    merger.addOrReplaceSources(cli);
    RouterSettings afterCli = merger.merge();
    assertFalse(afterCli.getMicroviasAllowed());
    assertTrue(afterCli.getAutoGenerateMicrovias());
    assertTrue(afterCli.getStackedMicroviasAllowed());
    assertEquals(42, afterCli.getMicroviaCosts());
  }

  @Test
  void applyNewValuesFromDoesNotFireMicroviaEventsForPartialNullSources() {
    RouterSettings target = new DefaultSettings().getSettings();
    List<String> firedProperties = new ArrayList<>();
    target.addPropertyChangeListener(evt -> firedProperties.add(evt.getPropertyName()));

    RouterSettings partialSource = new RouterSettings();
    partialSource.setMaxPasses(5);
    target.applyNewValuesFrom(partialSource);

    assertFalse(firedProperties.contains("autorouter.microviasAllowed"));
    assertFalse(firedProperties.contains("autorouter.stackedMicroviasAllowed"));
    assertFalse(firedProperties.contains("scoring.microviaCosts"));

    RouterSettings microviaSource = new RouterSettings();
    microviaSource.setMicroviasAllowed(false);
    microviaSource.setStackedMicroviasAllowed(true);
    microviaSource.setMicroviaCosts(60);
    target.applyNewValuesFrom(microviaSource);

    assertTrue(firedProperties.contains("autorouter.microviasAllowed"));
    assertTrue(firedProperties.contains("autorouter.stackedMicroviasAllowed"));
    assertTrue(firedProperties.contains("scoring.microviaCosts"));
  }

  @Test
  void boardScoreAppliesNullSafeMicroviaDifferential() {
    BoardStatistics stats = new BoardStatistics();
    stats.connections.maximumCount = 10;
    stats.connections.incompleteCount = 0;
    stats.bends.totalCount = 0;
    stats.traces.totalLength = 0f;
    stats.traces.totalLengthMm = 0f;
    stats.vias.totalCount = 5;
    stats.vias.blindCount = 0;
    stats.vias.buriedCount = 0;
    stats.vias.microviaCount = 3;

    RoutingCostSettings weights = new RoutingCostSettings();
    weights.unroutedNetPenalty = 1000f;
    weights.clearanceViolationPenalty = 100f;
    weights.bendPenalty = 1f;
    weights.defaultPreferredDirectionTraceCost = 1.0;
    weights.viaCosts = 50;
    weights.microviaCosts = 60;

    // 5 total vias at 50 + 3 microvias * (60 - 50) = 250 + 30 = 280
    BoardScoreBreakdown breakdown = BoardScoreBreakdown.of(stats, weights);
    assertEquals(280f, breakdown.viasCost, 0.001f);
    assertEquals(stats.calculateScore(weights), breakdown.rawScore, 0.001f);

    weights.microviaCosts = null;
    BoardScoreBreakdown fallback = BoardScoreBreakdown.of(stats, weights);
    assertEquals(250f, fallback.viasCost, 0.001f);
    assertEquals(stats.calculateScore(weights), fallback.rawScore, 0.001f);
  }
}
