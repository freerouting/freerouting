package app.freerouting.util.gson;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.settings.LayerSettings;
import app.freerouting.settings.RouterSettings;
import com.google.gson.JsonSyntaxException;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

class RouterSettingsSerializationTest {

  @Test
  void layersFieldRemainsTransient() throws Exception {
    var field = RouterSettings.class.getField("layers");
    assertTrue(
        Modifier.isTransient(field.getModifiers()), "The layers field MUST remain transient");
  }

  @Test
  void routerSettingsSerializationAndDeserialization() {
    // 1. Setup a RouterSettings object with non-null layers
    RouterSettings original = new RouterSettings();
    original.setLayerCount(2);
    original.layers[0] = new LayerSettings(false, true);
    original.layers[1] = new LayerSettings(true, false);
    original.autorouter.maxPasses = 42;

    // 2. Serialize to JSON using GsonProvider.GSON (contains layers when present)
    String json = GsonProvider.GSON.toJson(original);
    assertNotNull(json);
    assertTrue(json.contains("\"layers\""), "Serialized JSON must contain the 'layers' field");
    assertTrue(json.contains("\"autorouter\""), "Serialized JSON must nest autorouter settings");
    assertTrue(
        json.contains("\"max_passes\""),
        "Serialized JSON must contain other settings like 'max_passes'");

    // 3. Deserialize from the serialized JSON
    RouterSettings deserializedFromLayers = GsonProvider.GSON.fromJson(json, RouterSettings.class);
    assertNotNull(deserializedFromLayers);
    assertEquals(42, deserializedFromLayers.autorouter.maxPasses);
    assertNotNull(deserializedFromLayers.layers, "Layers array should be deserialized");
    assertEquals(2, deserializedFromLayers.layers.length);
    assertFalse(deserializedFromLayers.layers[0].routable);
    assertTrue(deserializedFromLayers.layers[0].preferredDirectionHorizontal);

    // 3b. Verify that when layers is null, it is not emitted
    RouterSettings uninitialized = new RouterSettings();
    String uninitializedJson = GsonProvider.GSON.toJson(uninitialized);
    assertFalse(
        uninitializedJson.contains("\"layers\""),
        "Serialized JSON must NOT contain 'layers' when null");

    // 4. Deserialize from a JSON payload that contains the layers array (simulating API call)
    String apiJson =
        """
        {
          "max_passes": 42,
          "layers": [
            {"routable": false, "preferred_direction_horizontal": true},
            {"routable": true, "preferred_direction_horizontal": false}
          ]
        }
        """;
    RouterSettings deserializedFromApi = GsonProvider.GSON.fromJson(apiJson, RouterSettings.class);
    assertNotNull(deserializedFromApi);
    assertEquals(42, deserializedFromApi.autorouter.maxPasses);
    assertNotNull(
        deserializedFromApi.layers,
        "The transient layers field must be successfully deserialized when present in the JSON");
    assertEquals(2, deserializedFromApi.layers.length);
    assertFalse(deserializedFromApi.layers[0].routable);
    assertTrue(deserializedFromApi.layers[0].preferredDirectionHorizontal);
    assertTrue(deserializedFromApi.layers[1].routable);
    assertFalse(deserializedFromApi.layers[1].preferredDirectionHorizontal);
  }

  @Test
  void nonNumericDoubleThrowsJsonSyntaxException() {
    assertThrows(
        JsonSyntaxException.class,
        () -> GsonProvider.GSON.fromJson("{\"hole_clearance_um\":\"abc\"}", RouterSettings.class));
  }
}
