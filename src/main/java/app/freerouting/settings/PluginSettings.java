package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import java.io.Serializable;
import java.util.Locale;

/**
 * Settings for desktop EDA plugin integrations (KiCad, Autodesk Fusion, Altium Designer).
 *
 * <p>Persisted under the {@code "plugin"} object in {@code freerouting.json} and configurable via
 * {@code --plugin.<property>=<value>} or {@code FREEROUTING__PLUGIN__<PROPERTY>} environment
 * variables.
 */
public class PluginSettings implements Serializable {

  /** Preferred UI hosting mode for the shared plugin web interface. */
  public enum UiMode {
    /** Use the host EDA's native docked panel if available, otherwise a companion app window. */
    AUTO,
    /** Host the web UI inside a native docked EDA panel (e.g., Fusion Palette, Altium WebView2). */
    DOCKED,
    /** Open a frameless companion browser window ({@code --app=...}) with browser fallback. */
    APP_WINDOW,
    /** Open the web UI in a tab of the user's default system browser. */
    BROWSER;

    /**
     * Parses a CLI/environment string value into a {@link UiMode}.
     *
     * @param value raw option value (case-insensitive)
     * @return parsed mode, or {@code null} if unrecognized
     */
    public static UiMode parseOrNull(String value) {
      if (value == null) {
        return null;
      }
      String normalized = value.trim().toLowerCase(Locale.ROOT);
      return switch (normalized) {
        case "auto" -> AUTO;
        case "docked" -> DOCKED;
        case "app_window", "app-window" -> APP_WINDOW;
        case "browser" -> BROWSER;
        default -> null;
      };
    }
  }

  /** Default maximum live canvas preview refresh rate (Hz). */
  public static final int DEFAULT_PREVIEW_MAX_HZ = 5;

  @SerializedName("cli_path")
  public String cliPath;

  @SerializedName("dev_mode")
  public boolean devMode = false;

  @SerializedName("ui_mode")
  public UiMode uiMode = UiMode.AUTO;

  @SerializedName("check_for_updates")
  public boolean checkForUpdates = true;

  @SerializedName("live_preview")
  public boolean livePreview = true;

  @SerializedName("preview_max_hz")
  public int previewMaxHz = DEFAULT_PREVIEW_MAX_HZ;

  /** Creates plugin settings with default values. */
  public PluginSettings() {}
}
