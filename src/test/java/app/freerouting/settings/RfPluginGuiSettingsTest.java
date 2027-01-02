package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * The plugin GUI reads RF controls from the generated schema and sends the chosen values as nested
 * {@code rf} settings. These tests check that mapping, the defaults, and the CLI path.
 */
class RfPluginGuiSettingsTest {

  private static final String RESOURCE_PATH = "META-INF/freerouting/router-settings-schema.json";

  @Test
  void pluginJsonMapsRfFeatureAndNeuralPlacementChoices() {
    RouterSettings parsed =
        GsonProvider.GSON.fromJson(
            """
            {
              "rf": {
                "enabled": false,
                "derive_widths_from_stackup": true,
                "apply_voltage_clearance": true,
                "neural_routing": true,
                "neural_placement": true,
                "layout_suggestion": true
              }
            }
            """,
            RouterSettings.class);

    assertEquals(Boolean.FALSE, parsed.rf.enabled);
    assertEquals(Boolean.TRUE, parsed.rf.deriveWidthsFromStackup);
    assertEquals(Boolean.TRUE, parsed.rf.applyVoltageClearance);
    assertEquals(Boolean.TRUE, parsed.rf.neuralRouting);
    assertEquals(Boolean.TRUE, parsed.rf.neuralPlacement);
    assertEquals(Boolean.TRUE, parsed.rf.layoutSuggestion);
    assertFalse(parsed.rf.featuresEnabled());
    assertFalse(parsed.rf.neuralPlacementEnabled());
    assertFalse(parsed.rf.neuralRoutingEnabled());

    RouterSettings merged = new DefaultSettings().getSettings();
    merged.applyNewValuesFrom(parsed);
    assertEquals(Boolean.FALSE, merged.rf.enabled);
    assertEquals(Boolean.TRUE, merged.rf.neuralPlacement);
    assertFalse(merged.rf.featuresEnabled());
    assertFalse(merged.rf.neuralPlacementEnabled());
  }

  @Test
  void omittedPluginRfFieldsKeepTheCurrentDefaults() {
    RouterSettings parsed =
        GsonProvider.GSON.fromJson("{\"rf\": {\"neural_placement\": true}}", RouterSettings.class);
    RouterSettings merged = new DefaultSettings().getSettings();
    merged.applyNewValuesFrom(parsed);

    assertEquals(Boolean.TRUE, merged.rf.enabled);
    assertTrue(merged.rf.featuresEnabled());
    assertEquals(Boolean.TRUE, merged.rf.neuralPlacement);
    assertTrue(merged.rf.neuralPlacementEnabled());
    assertFalse(merged.rf.deriveWidthsFromStackup);
    assertFalse(merged.rf.applyVoltageClearance);
    assertFalse(merged.rf.neuralRouting);
  }

  @Test
  void cliFlagsMapTheSameRfPluginSettings() {
    CliSettings cli =
        new CliSettings(
            new String[] {
              "--router.rf.enabled=false",
              "--router.rf.neural_placement=true",
              "--router.rf.derive_widths_from_stackup=true",
              "--router.rf.apply_voltage_clearance=true"
            });
    RouterSettings settings = new DefaultSettings().getSettings();
    settings.applyNewValuesFrom(cli.getSettings());

    assertEquals(Boolean.FALSE, settings.rf.enabled);
    assertEquals(Boolean.TRUE, settings.rf.neuralPlacement);
    assertEquals(Boolean.TRUE, settings.rf.deriveWidthsFromStackup);
    assertEquals(Boolean.TRUE, settings.rf.applyVoltageClearance);
    assertFalse(settings.rf.featuresEnabled());
  }

  @Test
  void generatedSchemaExposesBasicRfPluginControls() throws Exception {
    JsonObject bundle;
    try (InputStream stream = getClass().getClassLoader().getResourceAsStream(RESOURCE_PATH)) {
      assertNotNull(stream, "Missing generated schema resource: " + RESOURCE_PATH);
      try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
        bundle = JsonParser.parseReader(reader).getAsJsonObject();
      }
    }

    JsonObject rf =
        bundle
            .getAsJsonObject("router_settings_schema")
            .getAsJsonObject("properties")
            .getAsJsonObject("rf")
            .getAsJsonObject("properties");

    assertBasicRfField(rf, "enabled", "RF Features");
    assertBasicRfField(rf, "neural_placement", "Neural RF Placement");
    assertBasicRfField(rf, "derive_widths_from_stackup", "Derive RF Widths From Stackup");
    assertBasicRfField(rf, "apply_voltage_clearance", "Apply RF Voltage Clearance");
    assertBasicRfField(rf, "neural_routing", "Neural RF Routing");
    assertBasicRfField(rf, "layout_suggestion", "RF Layout Suggestion");
    assertBasicRfField(rf, "omit_rf_cans", "Omit RF Cans");
    assertBasicRfField(rf, "layout_page_together", "Keep Parts From The Same Page Together");
    assertBasicRfField(rf, "layout_place_in_cans", "Place Parts Inside The Page RF Can");
    assertBasicRfLabel(rf, "layout_rotation_step", "Rotation Step");
    assertBasicRfLabel(rf, "layout_spacing", "Routing Room");
    assertBasicRfLabel(rf, "layout_can_assignments", "RF Can Assignments");

    JsonObject defaults = bundle.getAsJsonObject("router_settings_defaults").getAsJsonObject("rf");
    assertTrue(defaults.get("enabled").getAsBoolean());
    assertFalse(defaults.get("neural_placement").getAsBoolean());
    assertFalse(defaults.get("derive_widths_from_stackup").getAsBoolean());
    assertFalse(defaults.get("apply_voltage_clearance").getAsBoolean());
    assertFalse(defaults.get("neural_routing").getAsBoolean());
    assertFalse(defaults.get("layout_suggestion").getAsBoolean());
    assertFalse(defaults.get("omit_rf_cans").getAsBoolean());
    assertTrue(defaults.get("layout_page_together").getAsBoolean());
    assertFalse(defaults.get("layout_place_in_cans").getAsBoolean());
    assertEquals(90, defaults.get("layout_rotation_step").getAsInt());
    assertEquals(2.0, defaults.get("layout_spacing").getAsDouble());
    assertEquals(4.0, defaults.get("layout_rf_weight").getAsDouble());
    assertEquals(0.15, defaults.get("layout_supply_weight").getAsDouble());
    assertEquals(3.0, defaults.get("layout_decoupling_weight").getAsDouble());
    assertEquals(4.0, defaults.get("layout_page_weight").getAsDouble());
    assertEquals(10.0, defaults.get("layout_rf_separation_mm").getAsDouble());
  }

  private static void assertBasicRfLabel(JsonObject rf, String name, String label) {
    JsonObject field = rf.getAsJsonObject(name);
    assertNotNull(field, "Missing schema field rf." + name);
    JsonObject ui = field.getAsJsonObject("x-ui");
    assertEquals("basic", ui.get("tier").getAsString());
    assertEquals("rf", ui.get("group").getAsString());
    assertEquals(label, ui.get("label").getAsString());
  }

  private static void assertBasicRfField(JsonObject rf, String name, String label) {
    JsonObject field = rf.getAsJsonObject(name);
    assertNotNull(field, "Missing schema field rf." + name);
    assertEquals("boolean", field.get("type").getAsString());
    JsonObject ui = field.getAsJsonObject("x-ui");
    assertEquals("basic", ui.get("tier").getAsString());
    assertEquals("rf", ui.get("group").getAsString());
    assertEquals(label, ui.get("label").getAsString());
  }
}
