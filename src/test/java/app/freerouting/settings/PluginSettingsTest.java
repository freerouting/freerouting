package app.freerouting.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.util.gson.GsonProvider;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PluginSettingsTest {

  @Test
  void parsesUiModeCaseInsensitively() {
    assertEquals(PluginSettings.UiMode.AUTO, PluginSettings.UiMode.parseOrNull("auto"));
    assertEquals(PluginSettings.UiMode.DOCKED, PluginSettings.UiMode.parseOrNull(" DOCKED "));
    assertEquals(PluginSettings.UiMode.APP_WINDOW, PluginSettings.UiMode.parseOrNull("app_window"));
    assertEquals(PluginSettings.UiMode.APP_WINDOW, PluginSettings.UiMode.parseOrNull("app-window"));
    assertEquals(PluginSettings.UiMode.BROWSER, PluginSettings.UiMode.parseOrNull("Browser"));
    assertNull(PluginSettings.UiMode.parseOrNull("invalid"));
    assertNull(PluginSettings.UiMode.parseOrNull(null));
  }

  @Test
  void appliesPluginCliArgsAndEnvironmentVariablesWithValidation() {
    GlobalSettings settings = new GlobalSettings();
    assertNull(settings.pluginSettings.cliPath);
    assertFalse(settings.pluginSettings.devMode);
    assertEquals(PluginSettings.UiMode.AUTO, settings.pluginSettings.uiMode);
    assertTrue(settings.pluginSettings.checkForUpdates);
    assertTrue(settings.pluginSettings.livePreview);
    assertEquals(PluginSettings.DEFAULT_PREVIEW_MAX_HZ, settings.pluginSettings.previewMaxHz);

    settings.applyCommandLineArguments(
        new String[] {
          "--plugin.cli_path=/opt/freerouting/freerouting-cli",
          "--plugin.dev_mode=true",
          "--plugin.ui_mode=docked",
          "--plugin.check_for_updates=false",
          "--plugin.live_preview=false",
          "--plugin.preview_max_hz=10"
        });

    assertEquals("/opt/freerouting/freerouting-cli", settings.pluginSettings.cliPath);
    assertTrue(settings.pluginSettings.devMode);
    assertEquals(PluginSettings.UiMode.DOCKED, settings.pluginSettings.uiMode);
    assertFalse(settings.pluginSettings.checkForUpdates);
    assertFalse(settings.pluginSettings.livePreview);
    assertEquals(10, settings.pluginSettings.previewMaxHz);

    // Invalid values should be rejected without mutating existing values
    assertFalse(settings.setValue("plugin.ui_mode", "floating"));
    assertFalse(settings.setValue("plugin.preview_max_hz", "0"));
    assertFalse(settings.setValue("plugin.preview_max_hz", "not-a-number"));
    assertEquals(PluginSettings.UiMode.DOCKED, settings.pluginSettings.uiMode);
    assertEquals(10, settings.pluginSettings.previewMaxHz);

    // Environment variable overrides (FREEROUTING__PLUGIN__*)
    GlobalSettings envSettings = new GlobalSettings();
    envSettings.applyNonRouterEnvironmentVariables(
        Map.of(
            "FREEROUTING__PLUGIN__CLI_PATH", "C:\\tools\\freerouting-cli.exe",
            "FREEROUTING__PLUGIN__DEV_MODE", "true",
            "FREEROUTING__PLUGIN__UI_MODE", "app_window",
            "FREEROUTING__PLUGIN__CHECK_FOR_UPDATES", "false",
            "FREEROUTING__PLUGIN__LIVE_PREVIEW", "true",
            "FREEROUTING__PLUGIN__PREVIEW_MAX_HZ", "8"));

    assertEquals("C:\\tools\\freerouting-cli.exe", envSettings.pluginSettings.cliPath);
    assertTrue(envSettings.pluginSettings.devMode);
    assertEquals(PluginSettings.UiMode.APP_WINDOW, envSettings.pluginSettings.uiMode);
    assertFalse(envSettings.pluginSettings.checkForUpdates);
    assertTrue(envSettings.pluginSettings.livePreview);
    assertEquals(8, envSettings.pluginSettings.previewMaxHz);
  }

  @Test
  void roundTripsThroughGsonWithExpectedSnakeCaseKeys() {
    GlobalSettings settings = new GlobalSettings();
    settings.pluginSettings.cliPath = "/usr/local/bin/freerouting-cli";
    settings.pluginSettings.devMode = true;
    settings.pluginSettings.uiMode = PluginSettings.UiMode.BROWSER;
    settings.pluginSettings.checkForUpdates = false;
    settings.pluginSettings.livePreview = false;
    settings.pluginSettings.previewMaxHz = 3;

    String json = GsonProvider.GSON.toJson(settings);
    JsonObject root = JsonParser.parseString(json).getAsJsonObject();
    assertTrue(root.has("plugin"));
    JsonObject pluginObj = root.getAsJsonObject("plugin");
    assertEquals("/usr/local/bin/freerouting-cli", pluginObj.get("cli_path").getAsString());
    assertTrue(pluginObj.get("dev_mode").getAsBoolean());
    assertEquals("BROWSER", pluginObj.get("ui_mode").getAsString());
    assertFalse(pluginObj.get("check_for_updates").getAsBoolean());
    assertFalse(pluginObj.get("live_preview").getAsBoolean());
    assertEquals(3, pluginObj.get("preview_max_hz").getAsInt());

    GlobalSettings restored = GsonProvider.GSON.fromJson(json, GlobalSettings.class);
    assertEquals("/usr/local/bin/freerouting-cli", restored.pluginSettings.cliPath);
    assertTrue(restored.pluginSettings.devMode);
    assertEquals(PluginSettings.UiMode.BROWSER, restored.pluginSettings.uiMode);
    assertFalse(restored.pluginSettings.checkForUpdates);
    assertFalse(restored.pluginSettings.livePreview);
    assertEquals(3, restored.pluginSettings.previewMaxHz);
  }
}
