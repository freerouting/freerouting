package app.freerouting.build;

import app.freerouting.settings.PluginSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Build-time generator for {@code META-INF/freerouting/router-settings-schema.json}.
 *
 * <p>Introspects {@link RouterSettings}, {@link DefaultSettings}, and {@link PluginSettings} at
 * build time so {@code freerouting-cli} can serve a complete, up-to-date JSON Schema and default
 * map via {@code get_schema} with zero runtime reflection or Swagger/Jackson dependencies.
 */
public final class RouterSettingsSchemaGenerator {

  private static final int SCHEMA_VERSION = 1;

  private static final Map<String, double[]> NUMERIC_BOUNDS =
      Map.ofEntries(
          Map.entry("layer_defaults[].bend_cost", new double[] {0.0, 9.9}),
          Map.entry("plugin.preview_max_hz", new double[] {1, 60}),
          Map.entry("max_passes", new double[] {1, 99999}),
          Map.entry("max_items", new double[] {1, Double.NaN}),
          Map.entry("max_threads", new double[] {1, Double.NaN}),
          Map.entry("optimizer.max_threads", new double[] {1, Double.NaN}),
          Map.entry("via_costs", new double[] {0, Double.NaN}),
          Map.entry("plane_via_costs", new double[] {0, Double.NaN}),
          Map.entry("start_ripup_costs", new double[] {0, Double.NaN}),
          Map.entry("copper_to_edge_clearance_um", new double[] {0.0, Double.NaN}),
          Map.entry("rf.layout_spacing", new double[] {0.0, 4.0}),
          Map.entry("hole_to_hole_um", new double[] {0.0, Double.NaN}),
          Map.entry("diff_pair_target_impedance_ohms", new double[] {0.0, Double.NaN}),
          Map.entry("meander_self_spacing_factor", new double[] {0.0, Double.NaN}),
          Map.entry("decoupling.max_owner_radius_mm", new double[] {0.0, Double.NaN}),
          Map.entry("decoupling.max_strap_length_mm", new double[] {0.0, Double.NaN}),
          Map.entry("decoupling.trace_width_scale", new double[] {0.0, Double.NaN}),
          Map.entry("decoupling.ripup_cost_multiplier", new double[] {0.0, Double.NaN}),
          Map.entry("decoupling.max_door_expansions", new double[] {1, Double.NaN}));

  private static final Set<String> BASIC_TIER_PATHS =
      Set.of(
          "max_threads",
          "allowed_via_types",
          "plane_as_obstacle",
          "copper_to_edge_clearance_um",
          "hole_to_hole_um",
          "strict_drc",
          "exact_copper",
          "job_timeout",
          "layers",
          "fanout.enabled",
          "autorouter.enabled",
          "autorouter.max_passes",
          "optimizer.enabled",
          "optimizer.max_passes",
          "optimizer.patience",
          "decoupling.enabled",
          "decoupling.lock_mode",
          "coupled_diff_pair_routing",
          "auto_detect_diff_pairs",
          "diff_pair_target_impedance_ohms",
          "length_tuning",
          "rf.enabled",
          "rf.derive_widths_from_stackup",
          "rf.apply_voltage_clearance",
          "rf.neural_routing",
          "rf.neural_placement",
          "rf.layout_suggestion",
          "rf.omit_rf_cans",
          "rf.layout_circuit_follow",
          "rf.layout_page_together",
          "rf.layout_place_in_cans",
          "rf.layout_rotation_step",
          "rf.layout_spacing",
          "rf.layout_effort",
          "rf.layout_model",
          "rf.layout_graph_model",
          "rf.layout_rf_scoring",
          "rf.surrogate_model",
          "rf.layout_can_assignments");

  private static final Map<String, String> PATH_LABELS =
      Map.ofEntries(
          Map.entry("rf.enabled", "RF Features"),
          Map.entry("rf.derive_widths_from_stackup", "Derive RF Widths From Stackup"),
          Map.entry("rf.apply_voltage_clearance", "Apply RF Voltage Clearance"),
          Map.entry("rf.neural_routing", "Neural RF Routing"),
          Map.entry("rf.neural_placement", "Neural RF Placement"),
          Map.entry("rf.layout_suggestion", "RF Layout Suggestion"),
          Map.entry("rf.omit_rf_cans", "Omit RF Cans"),
          Map.entry("rf.layout_circuit_follow", "Follow Circuit After Layout"),
          Map.entry("rf.layout_page_together", "Keep Parts From The Same Page Together"),
          Map.entry("rf.layout_place_in_cans", "Place Parts Inside The Page RF Can"),
          Map.entry("rf.layout_rotation_step", "Rotation Step"),
          Map.entry("rf.layout_spacing", "Routing Room"),
          Map.entry("rf.layout_effort", "Placement Effort"),
          Map.entry("rf.layout_model", "Layout Network (v22_layout)"),
          Map.entry("rf.layout_graph_model", "Graph Placement Network (v26_2/B)"),
          Map.entry("rf.layout_rf_scoring", "Score Placement With RF Network"),
          Map.entry("rf.surrogate_model", "RF Scoring Network (v23_measured)"),
          Map.entry("rf.layout_can_assignments", "RF Can Assignments"));

  private static final Set<String> READ_ONLY_PATHS = Set.of("validation_warnings");

  private RouterSettingsSchemaGenerator() {}

  /** Generates the schema JSON file at the path passed as {@code args[0]}. */
  public static void main(String[] args) throws IOException {
    if (args.length < 1 || args[0] == null || args[0].isBlank()) {
      throw new IllegalArgumentException("Usage: RouterSettingsSchemaGenerator <output-path>");
    }

    Path outputPath = Path.of(args[0]);
    Files.createDirectories(outputPath.getParent());

    RouterSettings routerDefaults = new DefaultSettings().getSettings();
    PluginSettings pluginDefaults = new PluginSettings();

    JsonElement routerDefaultsTree = GsonProvider.GSON.toJsonTree(routerDefaults);
    JsonElement pluginDefaultsTree = GsonProvider.GSON.toJsonTree(pluginDefaults);

    JsonObject root = new JsonObject();
    root.addProperty("schema_version", SCHEMA_VERSION);
    root.add(
        "router_settings_schema",
        buildObjectSchema(
            RouterSettings.class,
            "RouterSettings",
            "Autorouter, fanout, optimizer, scoring, and layer configuration",
            "",
            routerDefaultsTree.isJsonObject() ? routerDefaultsTree.getAsJsonObject() : null));
    root.add("router_settings_defaults", routerDefaultsTree);
    root.add(
        "plugin_settings_schema",
        buildObjectSchema(
            PluginSettings.class,
            "PluginSettings",
            "Desktop EDA plugin preferences",
            "plugin",
            pluginDefaultsTree.isJsonObject() ? pluginDefaultsTree.getAsJsonObject() : null));
    root.add("plugin_settings_defaults", pluginDefaultsTree);

    Gson prettyGson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    Files.writeString(outputPath, prettyGson.toJson(root) + "\n", StandardCharsets.UTF_8);
  }

  private static JsonObject buildObjectSchema(
      Class<?> clazz, String title, String description, String prefix, JsonObject defaultsObj) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "object");
    if (title != null && !title.isBlank()) {
      obj.addProperty("title", title);
    }
    if (description != null && !description.isBlank()) {
      obj.addProperty("description", description);
    }

    JsonObject properties = new JsonObject();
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

      String jsonName = serializedName.value();
      String path = prefix == null || prefix.isEmpty() ? jsonName : prefix + "." + jsonName;
      JsonElement defaultValue =
          defaultsObj != null && defaultsObj.has(jsonName) ? defaultsObj.get(jsonName) : null;

      JsonObject fieldSchema = buildFieldSchema(field, jsonName, path, defaultValue);
      properties.add(jsonName, fieldSchema);
    }

    obj.add("properties", properties);
    return obj;
  }

  private static JsonObject buildFieldSchema(
      Field field, String jsonName, String path, JsonElement defaultValue) {
    Class<?> type = field.getType();
    Schema schemaAnnotation = field.getAnnotation(Schema.class);
    String description =
        schemaAnnotation != null && !schemaAnnotation.description().isBlank()
            ? schemaAnnotation.description()
            : null;

    JsonObject prop;
    if (isSettingsObject(type)) {
      String title =
          schemaAnnotation != null && !schemaAnnotation.name().isBlank()
              ? schemaAnnotation.name()
              : type.getSimpleName();
      JsonObject nestedDefaults =
          defaultValue != null && defaultValue.isJsonObject()
              ? defaultValue.getAsJsonObject()
              : null;
      prop = buildObjectSchema(type, title, description, path, nestedDefaults);
    } else {
      prop = new JsonObject();
      populateTypeSchema(prop, type, field.getGenericType(), path, description);
      if (defaultValue != null && !defaultValue.isJsonNull()) {
        prop.add("default", defaultValue);
      }
    }

    if (READ_ONLY_PATHS.contains(path)) {
      prop.addProperty("readOnly", true);
    }

    JsonObject ui = new JsonObject();
    ui.addProperty("tier", BASIC_TIER_PATHS.contains(path) ? "basic" : "advanced");
    ui.addProperty("group", inferGroup(path));
    ui.addProperty("label", PATH_LABELS.getOrDefault(path, toHumanLabel(jsonName)));
    String unit = inferUnit(jsonName);
    if (unit != null) {
      ui.addProperty("unit", unit);
    }
    prop.add("x-ui", ui);
    return prop;
  }

  private static void applyNumericBounds(JsonObject prop, String path, boolean isInteger) {
    double[] bounds = NUMERIC_BOUNDS.get(path);
    if (bounds == null) {
      return;
    }
    if (!Double.isNaN(bounds[0])) {
      if (isInteger) {
        prop.addProperty("minimum", (long) bounds[0]);
      } else {
        prop.addProperty("minimum", bounds[0]);
      }
    }
    if (!Double.isNaN(bounds[1])) {
      if (isInteger) {
        prop.addProperty("maximum", (long) bounds[1]);
      } else {
        prop.addProperty("maximum", bounds[1]);
      }
    }
  }

  private static void populateTypeSchema(
      JsonObject prop, Class<?> type, Type genericType, String path, String description) {
    if (description != null) {
      prop.addProperty("description", description);
    }

    if (type == Boolean.class || type == boolean.class) {
      prop.addProperty("type", "boolean");
    } else if (type == Integer.class
        || type == int.class
        || type == Long.class
        || type == long.class) {
      prop.addProperty("type", "integer");
      applyNumericBounds(prop, path, true);
    } else if (type == Double.class
        || type == double.class
        || type == Float.class
        || type == float.class) {
      prop.addProperty("type", "number");
      applyNumericBounds(prop, path, false);
    } else if (type == String.class) {
      prop.addProperty("type", "string");
    } else if (type.isEnum()) {
      prop.addProperty("type", "string");
      JsonArray enumValues = new JsonArray();
      for (Object constant : type.getEnumConstants()) {
        enumValues.add(constant.toString());
      }
      prop.add("enum", enumValues);
    } else if (type.isArray()) {
      prop.addProperty("type", "array");
      Class<?> componentType = type.getComponentType();
      if (isSettingsObject(componentType)) {
        prop.add(
            "items",
            buildObjectSchema(
                componentType,
                componentType.getSimpleName(),
                "Per-layer routing configuration",
                path + "[]",
                null));
      } else {
        JsonObject items = new JsonObject();
        populateTypeSchema(items, componentType, componentType, path + "[]", null);
        prop.add("items", items);
      }
    } else if (List.class.isAssignableFrom(type)) {
      prop.addProperty("type", "array");
      JsonObject items = new JsonObject();
      if (genericType instanceof ParameterizedType pt && pt.getActualTypeArguments().length > 0) {
        Type itemType = pt.getActualTypeArguments()[0];
        if (itemType instanceof Class<?> itemClass) {
          populateTypeSchema(items, itemClass, itemClass, path + "[]", null);
        } else {
          items.addProperty("type", "string");
        }
      } else {
        items.addProperty("type", "string");
      }
      prop.add("items", items);
    } else {
      prop.addProperty("type", "string");
    }
  }

  private static boolean isSettingsObject(Class<?> type) {
    Package pkg = type.getPackage();
    return pkg != null
        && "app.freerouting.settings".equals(pkg.getName())
        && !type.isEnum()
        && !type.isArray();
  }

  private static String inferGroup(String path) {
    int dot = path.indexOf('.');
    if (dot > 0) {
      return path.substring(0, dot);
    }
    if ("layers".equals(path)) {
      return "layers";
    }
    if (path.contains("diff_pair") || "stackup_profile".equals(path)) {
      return "differential_pairs";
    }
    if ("length_tuning".equals(path) || path.startsWith("meander_")) {
      return "length_tuning";
    }
    return "general";
  }

  private static String inferUnit(String jsonName) {
    if (jsonName.endsWith("_um")) {
      return "um";
    }
    if (jsonName.endsWith("_mm")) {
      return "mm";
    }
    if (jsonName.endsWith("_hz")) {
      return "Hz";
    }
    if (jsonName.endsWith("_ohms")) {
      return "ohm";
    }
    return null;
  }

  private static String toHumanLabel(String jsonName) {
    Map<String, String> overrides = new LinkedHashMap<>();
    overrides.put("drc", "DRC");
    overrides.put("smd", "SMD");
    overrides.put("bga", "BGA");
    overrides.put("ui", "UI");
    overrides.put("cli", "CLI");
    overrides.put("um", "(um)");
    overrides.put("mm", "(mm)");
    overrides.put("hz", "(Hz)");
    overrides.put("ohms", "(ohms)");

    String[] parts = jsonName.split("_");
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < parts.length; i++) {
      String part = parts[i].toLowerCase(Locale.ROOT);
      if (part.isEmpty()) {
        continue;
      }
      if (!sb.isEmpty()) {
        sb.append(' ');
      }
      if (overrides.containsKey(part)) {
        sb.append(overrides.get(part));
      } else {
        sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
      }
    }
    return sb.toString();
  }
}
