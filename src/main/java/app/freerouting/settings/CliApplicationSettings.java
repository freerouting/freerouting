package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import java.io.Serializable;
import java.util.Locale;

/** Settings for headless CLI execution and progress output formatting. */
public class CliApplicationSettings implements Serializable {

  /** Supported progress output formats for headless CLI runs. */
  public enum ProgressFormat {
    /** Disable structured progress output (default; human-readable logs only). */
    NONE,
    /** Emit one single-line JSON object per routing pass/stage event (NDJSON). */
    NDJSON;

    /**
     * Parses a CLI/environment string value into a {@link ProgressFormat}.
     *
     * @param value raw option value (case-insensitive)
     * @return parsed format, or {@code null} if unrecognized
     */
    public static ProgressFormat parseOrNull(String value) {
      if (value == null) {
        return null;
      }
      String normalized = value.trim().toLowerCase(Locale.ROOT);
      return switch (normalized) {
        case "", "none" -> NONE;
        case "ndjson" -> NDJSON;
        default -> null;
      };
    }
  }

  @SerializedName("progress_format")
  public ProgressFormat progressFormat = ProgressFormat.NONE;

  /** Creates CLI settings with default values. */
  public CliApplicationSettings() {}
}
