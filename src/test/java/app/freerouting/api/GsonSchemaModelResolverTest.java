package app.freerouting.api;

import static app.freerouting.util.gson.GsonProvider.GSON;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.analytics.dto.Traits;
import app.freerouting.core.RoutingJob;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.converter.ResolvedSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GsonSchemaModelResolverTest {

  @Test
  void routerSettingsSchemaUsesGsonPropertyNames() {
    ResolvedSchema resolved = resolve(RouterSettings.class);
    Map<String, Schema> root = resolved.schema.getProperties();

    assertTrue(root.containsKey("copper_to_edge_clearance_um"), root.keySet()::toString);
    assertTrue(root.containsKey("job_timeout"), root.keySet()::toString);
    assertFalse(root.containsKey("copperToEdgeClearanceUm"), root.keySet()::toString);
    assertFalse(root.containsKey("jobTimeoutString"), root.keySet()::toString);
    // getMaxPasses() is a convenience getter; Gson does not read a top-level maxPasses
    assertFalse(root.containsKey("maxPasses"), root.keySet()::toString);

    Map<String, Schema> autorouter = properties(resolved, root.get("autorouter"));
    assertTrue(autorouter.containsKey("max_passes"), autorouter.keySet()::toString);
    assertFalse(autorouter.containsKey("maxPasses"), autorouter.keySet()::toString);

    // Adapter-emitted transient field must be modeled, while internal transient fields are excluded
    assertTrue(root.containsKey("layers"), root.keySet()::toString);
    assertFalse(root.containsKey("boardSpecificTraceCostsApplied"), root.keySet()::toString);
    assertFalse(root.containsKey("pcs"), root.keySet()::toString);
  }

  @Test
  void routingJobSchemaExcludesTransientRuntimeFields() {
    Map<String, Schema> properties = resolve(RoutingJob.class).schema.getProperties();

    assertNotNull(properties);
    assertFalse(properties.containsKey("apiKeyHash"), properties.keySet()::toString);
    assertFalse(properties.containsKey("board"), properties.keySet()::toString);
    assertFalse(properties.containsKey("thread"), properties.keySet()::toString);
    assertFalse(
        properties.containsKey("settingsUpdatedEventListeners"), properties.keySet()::toString);
  }

  @Test
  void routerSettingsSchemaCoversEveryPropertyGsonWrites() {
    RouterSettings defaults = new DefaultSettings().getSettings();
    ResolvedSchema resolved = resolve(RouterSettings.class);

    List<String> missing = new ArrayList<>();
    collectMissing(resolved, resolved.schema, GSON.toJsonTree(defaults), "", missing);

    assertTrue(missing.isEmpty(), () -> "Gson writes properties the schema lacks: " + missing);
  }

  @Test
  void mapSubclassSchemaDoesNotExposeHashMapInternals() {
    Map<String, Schema> properties = resolve(Traits.class).schema.getProperties();

    if (properties != null) {
      assertFalse(properties.containsKey("threshold"), properties.keySet()::toString);
      assertFalse(properties.containsKey("loadFactor"), properties.keySet()::toString);
    }
  }

  private static ResolvedSchema resolve(Class<?> type) {
    ResolvedSchema resolved =
        ModelConverters.getInstance().resolveAsResolvedSchema(new AnnotatedType(type));
    assertNotNull(resolved.schema, () -> "no schema for " + type);
    return resolved;
  }

  private static Map<String, Schema> properties(ResolvedSchema resolved, Schema schema) {
    if (schema != null && schema.get$ref() != null) {
      String name = schema.get$ref().substring(schema.get$ref().lastIndexOf('/') + 1);
      schema = resolved.referencedSchemas.get(name);
    }
    return schema != null && schema.getProperties() != null ? schema.getProperties() : Map.of();
  }

  private static void collectMissing(
      ResolvedSchema resolved, Schema schema, JsonElement json, String path, List<String> missing) {
    if (!json.isJsonObject()) {
      return;
    }
    Map<String, Schema> properties = properties(resolved, schema);
    if (properties.isEmpty()) {
      return; // free-form object or map
    }
    JsonObject object = json.getAsJsonObject();
    for (String key : object.keySet()) {
      Schema property = properties.get(key);
      if (property == null) {
        missing.add(path + key);
      } else {
        collectMissing(resolved, property, object.get(key), path + key + ".", missing);
      }
    }
  }
}
