package app.freerouting.architecture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.cli.NdjsonProgressListener;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.kicad.KiCadBoardJson;
import app.freerouting.io.kicad.KiCadDrcPosition;
import app.freerouting.io.kicad.KiCadDrcReport;
import app.freerouting.io.kicad.KiCadDrcViolation;
import app.freerouting.io.kicad.KiCadDrcViolationItem;
import app.freerouting.settings.AutorouterSettings;
import app.freerouting.settings.FeatureFlagsSettings;
import app.freerouting.settings.RouterSettings;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Ensures Gson-serialized and deserialized DTOs reachable from the native CLI and daemon have
 * complete field, constructor, and enum-constant metadata in {@code reachability-metadata.json}.
 *
 * <p>Regression test for Issue #1401: prevents silent {@code UnsafeAllocator} fallback and empty
 * {@code NullPointerException} messages when deserializing KiCad JSON or daemon settings in a
 * GraalVM native executable.
 */
class NativeImageGsonMetadataArchTest {

  private static final String METADATA_RESOURCE =
      "META-INF/native-image/reachability-metadata.json";

  @Test
  @DisplayName(
      "Deserialized Gson DTOs must register all fields, no-arg constructors, and enum constants")
  void deserializedGsonDtosAreFullyRegistered() throws Exception {
    Map<String, JsonObject> entries = loadReflectionEntries();
    assertFalse(entries.isEmpty(), "Reachability metadata must contain reflection entries");

    List<Class<?>> dtoClasses = new ArrayList<>();
    dtoClasses.add(KiCadBoardJson.class);
    dtoClasses.addAll(List.of(KiCadBoardJson.class.getDeclaredClasses()));
    dtoClasses.add(RouterSettings.class);
    dtoClasses.add(AutorouterSettings.class);
    dtoClasses.add(FeatureFlagsSettings.class);

    List<String> violations = new ArrayList<>();
    for (Class<?> dto : dtoClasses) {
      checkTypeMetadata(dto, entries, true, violations);
    }

    assertTrue(
        violations.isEmpty(),
        "Deserialized Gson DTO metadata drift detected in "
            + METADATA_RESOURCE
            + ":\n  - "
            + String.join("\n  - ", violations));
  }

  @Test
  @DisplayName("Serialized-only Gson DTOs must register all declared fields")
  void serializedGsonDtosRegisterAllFields() throws Exception {
    Map<String, JsonObject> entries = loadReflectionEntries();

    List<Class<?>> dtoClasses = new ArrayList<>();
    dtoClasses.add(KiCadDrcPosition.class);
    dtoClasses.add(KiCadDrcReport.class);
    dtoClasses.add(KiCadDrcViolation.class);
    dtoClasses.add(KiCadDrcViolationItem.class);
    dtoClasses.add(NdjsonProgressListener.FailureSummary.class);
    dtoClasses.add(NdjsonProgressListener.ProgressEvent.class);
    dtoClasses.add(BoardStatistics.class);
    dtoClasses.add(RoutingResultManifest.class);
    dtoClasses.addAll(List.of(RoutingResultManifest.class.getDeclaredClasses()));

    List<String> violations = new ArrayList<>();
    for (Class<?> dto : dtoClasses) {
      if (dto.isInterface() || Modifier.isAbstract(dto.getModifiers())) {
        continue;
      }
      checkTypeMetadata(dto, entries, false, violations);
    }

    assertTrue(
        violations.isEmpty(),
        "Serialized Gson DTO metadata drift detected in "
            + METADATA_RESOURCE
            + ":\n  - "
            + String.join("\n  - ", violations));
  }

  private void checkTypeMetadata(
      Class<?> type,
      Map<String, JsonObject> entries,
      boolean requireNoArgConstructor,
      List<String> violations) {
    String name = type.getName();
    JsonObject entry = entries.get(name);
    if (entry == null) {
      violations.add(name + " is missing from reachability-metadata.json");
      return;
    }

    Set<String> registeredFields = new HashSet<>();
    if (entry.has("fields")) {
      for (JsonElement el : entry.getAsJsonArray("fields")) {
        registeredFields.add(el.getAsJsonObject().get("name").getAsString());
      }
    }

    if (type.isEnum()) {
      for (Object constant : type.getEnumConstants()) {
        String constName = ((Enum<?>) constant).name();
        if (!registeredFields.contains(constName)) {
          violations.add(name + " missing enum constant field '" + constName + "'");
        }
      }
      return;
    }

    for (Field field : type.getDeclaredFields()) {
      int mods = field.getModifiers();
      if (Modifier.isStatic(mods) || Modifier.isTransient(mods) || field.isSynthetic()) {
        continue;
      }
      if (!registeredFields.contains(field.getName())) {
        violations.add(name + " missing field '" + field.getName() + "'");
      }
    }

    if (requireNoArgConstructor && !hasNoArgConstructor(entry)) {
      violations.add(name + " missing no-arg constructor <init>() in 'methods'");
    }
  }

  private boolean hasNoArgConstructor(JsonObject entry) {
    if (!entry.has("methods")) {
      return false;
    }
    for (JsonElement el : entry.getAsJsonArray("methods")) {
      JsonObject method = el.getAsJsonObject();
      if ("<init>".equals(method.get("name").getAsString())
          && method.has("parameterTypes")
          && method.getAsJsonArray("parameterTypes").isEmpty()) {
        return true;
      }
    }
    return false;
  }

  private Map<String, JsonObject> loadReflectionEntries() throws Exception {
    InputStream stream = getClass().getClassLoader().getResourceAsStream(METADATA_RESOURCE);
    assertNotNull(stream, "Reachability metadata resource not found: " + METADATA_RESOURCE);

    Map<String, JsonObject> entries = new HashMap<>();
    try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
      JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
      JsonArray reflection = root.getAsJsonArray("reflection");
      if (reflection != null) {
        for (JsonElement element : reflection) {
          JsonObject entry = element.getAsJsonObject();
          if (entry.has("type")) {
            entries.put(entry.get("type").getAsString(), entry);
          }
        }
      }
    }
    return entries;
  }
}
