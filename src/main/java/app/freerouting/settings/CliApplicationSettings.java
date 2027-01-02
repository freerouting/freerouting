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
        case "none" -> NONE;
        case "ndjson" -> NDJSON;
        default -> null;
      };
    }
  }

  /** Supported persistent daemon / IPC transport modes for {@code freerouting-cli}. */
  public enum DaemonMode {
    /** Disable daemon mode (default; one-shot CLI execution). */
    NONE,
    /** Communicate via NDJSON over standard input/output ({@code stdin}/{@code stdout}). */
    STDIO,
    /** Communicate via NDJSON over a Windows Named Pipe ({@code \\.\pipe\<name>}). */
    PIPE;

    /**
     * Parses a CLI/environment string value into a {@link DaemonMode}.
     *
     * @param value raw option value (case-insensitive)
     * @return parsed mode, or {@code null} if unrecognized
     */
    public static DaemonMode parseOrNull(String value) {
      if (value == null) {
        return null;
      }
      String normalized = value.trim().toLowerCase(Locale.ROOT);
      return switch (normalized) {
        case "none" -> NONE;
        case "stdio" -> STDIO;
        case "pipe" -> PIPE;
        default -> null;
      };
    }
  }

  /** Default Windows Named Pipe name when {@code --cli.daemon=pipe} is used without an override. */
  public static final String DEFAULT_DAEMON_PIPE_NAME = "freerouting-cli";

  /** Default maximum allowed single-frame size in bytes (64 MiB). */
  public static final int DEFAULT_DAEMON_MAX_FRAME_BYTES = 64 * 1024 * 1024;

  @SerializedName("progress_format")
  public ProgressFormat progressFormat = ProgressFormat.NONE;

  @SerializedName("daemon")
  public DaemonMode daemon = DaemonMode.NONE;

  @SerializedName("daemon_pipe")
  public String daemonPipe = DEFAULT_DAEMON_PIPE_NAME;

  @SerializedName("daemon_max_frame_bytes")
  public int daemonMaxFrameBytes = DEFAULT_DAEMON_MAX_FRAME_BYTES;

  @SerializedName("daemon_parent_pid")
  public long daemonParentPid = 0L;

  @SerializedName("daemon_idle_timeout_seconds")
  public int daemonIdleTimeoutSeconds = 0;

  /** Creates CLI settings with default values. */
  public CliApplicationSettings() {}
}
