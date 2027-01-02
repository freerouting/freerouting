package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.annotations.SerializedName;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * Drift guard ensuring the build-time {@code META-INF/freerouting/router-settings-schema.json}
 * stays in sync with every {@code @SerializedName} field on {@link RouterSettings}, its nested
 * settings classes, and {@link PluginSettings}.
 */
class RouterSettingsSchemaDriftTest {

  private static final String RESOURCE_PATH = "META-INF/freerouting/router-settings-schema.json";

  @Test
  void generatedSchemaCoversEverySerializedSettingsField() throws Exception {
    JsonObject bundle;
    try (InputStream stream = getClass().getClassLoader().getResourceAsStream(RESOURCE_PATH)) {
      assertNotNull(stream, "Missing generated schema resource: " + RESOURCE_PATH);
      try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
        bundle = JsonParser.parseReader(reader).getAsJsonObject();
      }
    }

    assertEquals(1, bundle.get("schema_version").getAsInt());
    assertTrue(bundle.has("router_settings_defaults"));
    assertTrue(bundle.has("plugin_settings_defaults"));

    JsonObject routerSchema = bundle.getAsJsonObject("router_settings_schema");
    assertSchemaMatchesClass(RouterSettings.class, routerSchema);

    JsonObject routerProps = routerSchema.getAsJsonObject("properties");
    assertSchemaMatchesClass(AutorouterSettings.class, routerProps.getAsJsonObject("autorouter"));
    assertSchemaMatchesClass(RfSettings.class, routerProps.getAsJsonObject("rf"));
    assertSchemaMatchesClass(FanoutSettings.class, routerProps.getAsJsonObject("fanout"));
    assertSchemaMatchesClass(OptimizerSettings.class, routerProps.getAsJsonObject("optimizer"));
    assertSchemaMatchesClass(DecouplingSettings.class, routerProps.getAsJsonObject("decoupling"));
    assertSchemaMatchesClass(RoutingCostSettings.class, routerProps.getAsJsonObject("scoring"));
    assertSchemaMatchesClass(
        RouterScoreSettings.class, routerProps.getAsJsonObject("router_scoring"));
    assertSchemaMatchesClass(
        OptimizerScoreSettings.class, routerProps.getAsJsonObject("optimizer_scoring"));
    assertSchemaMatchesClass(
        LayerSettings.class, routerProps.getAsJsonObject("layers").getAsJsonObject("items"));

    JsonObject pluginSchema = bundle.getAsJsonObject("plugin_settings_schema");
    assertSchemaMatchesClass(PluginSettings.class, pluginSchema);
  }

  private static void assertSchemaMatchesClass(Class<?> clazz, JsonObject objectSchema) {
    assertNotNull(objectSchema, "Missing schema object for " + clazz.getSimpleName());
    JsonObject properties = objectSchema.getAsJsonObject("properties");
    assertNotNull(properties, "Missing properties map for " + clazz.getSimpleName());

    for (Field field : clazz.getFields()) {
      if (Modifier.isStatic(field.getModifiers())) {
        continue;
      }
      boolean isRouterLayers = clazz == RouterSettings.class && "layers".equals(field.getName());
      if (Modifier.isTransient(field.getModifiers()) && !isRouterLayers) {
        continue;
      }
      SerializedName serializedName = field.getAnnotation(SerializedName.class);
      if (serializedName == null) {
        continue;
      }
      String key = serializedName.value();
      assertTrue(
          properties.has(key),
          "Field '" + clazz.getSimpleName() + "." + key + "' is missing from generated schema");
      JsonObject prop = properties.getAsJsonObject(key);
      assertTrue(
          prop.has("x-ui"),
          "Field '" + clazz.getSimpleName() + "." + key + "' is missing x-ui metadata");
    }
  }
}
