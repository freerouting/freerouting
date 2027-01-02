package app.freerouting.cli.daemon;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.cli.NdjsonProgressListener;
import app.freerouting.constants.Constants;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.facade.HeadlessRoutingCheckpoint;
import app.freerouting.core.facade.HeadlessRoutingResult;
import app.freerouting.core.facade.RoutingScope;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.FileFormat;
import app.freerouting.io.kicad.KiCadDrcReport;
import app.freerouting.io.kicad.KiCadJsonWriter;
import app.freerouting.io.specctra.SesReader;
import app.freerouting.settings.RouterSettings;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Bidirectional NDJSON protocol v1 parser and serializer for the {@code freerouting-cli} daemon.
 *
 * <p>Uses explicit {@link JsonObject} / {@link JsonParser} handling for envelopes so protocol
 * framing remains free of extra GraalVM Native Image reflection registrations.
 */
public final class DaemonProtocol {

  public static final int PROTOCOL_VERSION = 1;
  private static final String SETTINGS_SCHEMA_RESOURCE =
      "META-INF/freerouting/router-settings-schema.json";
  private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();

  private DaemonProtocol() {}

  /** In-memory input payload decoded from {@code content_utf8} or {@code content_base64}. */
  public record BlobInput(String name, byte[] bytes) {}

  /** Routing output and streaming options for a {@code route} request. */
  public record RouteOptions(
      String outputFormat,
      String checkpointFormat,
      String encoding,
      boolean runDrc,
      boolean emitProgress,
      boolean emitCheckpoints) {

    public static RouteOptions defaults() {
      return new RouteOptions("auto", "auto", "utf8", true, true, true);
    }
  }

  /** Parsed incoming daemon command. */
  public sealed interface Command
      permits PingCommand,
          GetSchemaCommand,
          RouteCommand,
          DrcCommand,
          CancelCommand,
          PauseCommand,
          ResumeCommand,
          ShutdownCommand {
    String id();
  }

  public record PingCommand(String id) implements Command {}

  public record GetSchemaCommand(String id) implements Command {}

  public record PauseCommand(String id, String targetId) implements Command {}

  public record ResumeCommand(String id, String targetId) implements Command {}

  public record RouteCommand(
      String id,
      BlobInput design,
      BlobInput rules,
      BlobInput session,
      BlobInput kicadProject,
      BlobInput kicadDesignRules,
      BlobInput kicadBoard,
      RouterSettings settings,
      RoutingScope routingScope,
      RouteOptions options,
      String pluginCommit)
      implements Command {}

  public record DrcCommand(
      String id,
      BlobInput design,
      BlobInput rules,
      BlobInput session,
      BlobInput kicadProject,
      BlobInput kicadDesignRules,
      BlobInput kicadBoard,
      RouterSettings settings,
      String coordinateUnit)
      implements Command {}

  public record CancelCommand(String id, String targetId, boolean hard) implements Command {}

  public record ShutdownCommand(String id, boolean hardCancel) implements Command {}

  /** Checked exception carrying a structured protocol error code and optional request id. */
  public static final class ProtocolException extends Exception {
    private final String requestId;
    private final String code;

    public ProtocolException(String requestId, String code, String message) {
      super(message);
      this.requestId = requestId;
      this.code = code;
    }

    public String requestId() {
      return requestId;
    }

    public String code() {
      return code;
    }
  }

  /** Parses one NDJSON line into a validated {@link Command}. */
  public static Command parseCommand(String jsonLine) throws ProtocolException {
    if (jsonLine == null || jsonLine.isBlank()) {
      throw new ProtocolException(null, "INVALID_JSON", "Empty request frame");
    }

    JsonObject root;
    try {
      JsonElement element = JsonParser.parseString(jsonLine);
      if (!element.isJsonObject()) {
        throw new ProtocolException(null, "INVALID_JSON", "Request frame must be a JSON object");
      }
      root = element.getAsJsonObject();
    } catch (JsonSyntaxException e) {
      throw new ProtocolException(null, "INVALID_JSON", "Malformed JSON: " + e.getMessage());
    }

    String id = optionalString(root, "id");
    String type = optionalString(root, "type");
    if (type == null || type.isBlank()) {
      throw new ProtocolException(id, "INVALID_REQUEST", "Missing required 'type' field");
    }

    return switch (type.trim().toLowerCase(Locale.ROOT)) {
      case "ping" -> new PingCommand(id);
      case "get_schema" -> new GetSchemaCommand(id);
      case "pause" -> new PauseCommand(id, optionalString(root, "target_id"));
      case "resume" -> new ResumeCommand(id, optionalString(root, "target_id"));
      case "soft_cancel" -> new CancelCommand(id, optionalString(root, "target_id"), false);
      case "hard_cancel" -> new CancelCommand(id, optionalString(root, "target_id"), true);
      case "shutdown" -> {
        String cancelMode = optionalString(root, "cancel_mode");
        boolean hard = cancelMode == null || !"soft".equalsIgnoreCase(cancelMode.trim());
        yield new ShutdownCommand(id, hard);
      }
      case "route" -> parseRouteCommand(id, root);
      case "drc" -> parseDrcCommand(id, root);
      default ->
          throw new ProtocolException(
              id, "UNKNOWN_COMMAND", "Unsupported command type: '" + type + "'");
    };
  }

  private static RouteCommand parseRouteCommand(String id, JsonObject root)
      throws ProtocolException {
    BlobInput design = parseRequiredBlob(id, root, "design", "design.dsn");
    BlobInput rules = parseOptionalBlob(id, root, "rules", "rules.rules");
    BlobInput session = parseOptionalBlob(id, root, "session", "session.ses");
    BlobInput kicadProject = parseOptionalBlob(id, root, "kicad_project", "board.kicad_pro");
    BlobInput kicadDru = parseOptionalBlob(id, root, "kicad_design_rules", "board.kicad_dru");
    BlobInput kicadBoard = parseOptionalBlob(id, root, "kicad_board", "board.kicad_pcb");
    RouterSettings settings = parseOptionalSettings(id, root);
    RoutingScope scope = parseOptionalScope(id, root);
    RouteOptions options = parseRouteOptions(id, root);
    String pluginCommit = optionalString(root, "plugin_commit");

    return new RouteCommand(
        id,
        design,
        rules,
        session,
        kicadProject,
        kicadDru,
        kicadBoard,
        settings,
        scope,
        options,
        pluginCommit);
  }

  private static DrcCommand parseDrcCommand(String id, JsonObject root) throws ProtocolException {
    BlobInput design = parseRequiredBlob(id, root, "design", "design.dsn");
    BlobInput rules = parseOptionalBlob(id, root, "rules", "rules.rules");
    BlobInput session = parseOptionalBlob(id, root, "session", "session.ses");
    BlobInput kicadProject = parseOptionalBlob(id, root, "kicad_project", "board.kicad_pro");
    BlobInput kicadDru = parseOptionalBlob(id, root, "kicad_design_rules", "board.kicad_dru");
    BlobInput kicadBoard = parseOptionalBlob(id, root, "kicad_board", "board.kicad_pcb");
    RouterSettings settings = parseOptionalSettings(id, root);
    String unit = optionalString(root, "coordinate_unit");
    if (unit == null || unit.isBlank()) {
      unit = "mm";
    }
    return new DrcCommand(
        id, design, rules, session, kicadProject, kicadDru, kicadBoard, settings, unit);
  }

  private static BlobInput parseRequiredBlob(
      String id, JsonObject root, String fieldName, String defaultName) throws ProtocolException {
    if (!root.has(fieldName) || root.get(fieldName).isJsonNull()) {
      throw new ProtocolException(
          id, "INVALID_REQUEST", "Missing required '" + fieldName + "' object");
    }
    return parseBlobObject(id, root.get(fieldName), fieldName, defaultName);
  }

  private static BlobInput parseOptionalBlob(
      String id, JsonObject root, String fieldName, String defaultName) throws ProtocolException {
    if (!root.has(fieldName) || root.get(fieldName).isJsonNull()) {
      return null;
    }
    return parseBlobObject(id, root.get(fieldName), fieldName, defaultName);
  }

  private static BlobInput parseBlobObject(
      String id, JsonElement element, String fieldName, String defaultName)
      throws ProtocolException {
    if (!element.isJsonObject()) {
      throw new ProtocolException(
          id, "INVALID_REQUEST", "'" + fieldName + "' must be a JSON object");
    }
    JsonObject obj = element.getAsJsonObject();
    String name = optionalString(obj, "name");
    if (name == null || name.isBlank()) {
      name = defaultName;
    }

    String utf8 = optionalString(obj, "content_utf8");
    String b64 = optionalString(obj, "content_base64");
    if (utf8 != null && b64 != null) {
      throw new ProtocolException(
          id,
          "INVALID_REQUEST",
          "'" + fieldName + "' must specify either content_utf8 or content_base64, not both");
    }
    if (utf8 == null && b64 == null) {
      throw new ProtocolException(
          id, "INVALID_REQUEST", "'" + fieldName + "' must specify content_utf8 or content_base64");
    }

    byte[] bytes;
    if (utf8 != null) {
      bytes = utf8.getBytes(StandardCharsets.UTF_8);
    } else {
      try {
        bytes = Base64.getDecoder().decode(b64);
      } catch (IllegalArgumentException e) {
        throw new ProtocolException(
            id, "INVALID_REQUEST", "Invalid base64 in '" + fieldName + "': " + e.getMessage());
      }
    }
    return new BlobInput(name, bytes);
  }

  private static RouterSettings parseOptionalSettings(String id, JsonObject root)
      throws ProtocolException {
    if (!root.has("settings") || root.get("settings").isJsonNull()) {
      return null;
    }
    JsonElement settingsEl = root.get("settings");
    if (!settingsEl.isJsonObject()) {
      throw new ProtocolException(id, "INVALID_REQUEST", "'settings' must be a JSON object");
    }
    try {
      return GsonProvider.GSON.fromJson(settingsEl, RouterSettings.class);
    } catch (Exception e) {
      throw new ProtocolException(
          id, "INVALID_REQUEST", "Invalid 'settings' payload: " + e.getMessage());
    }
  }

  private static RoutingScope parseOptionalScope(String id, JsonObject root)
      throws ProtocolException {
    if (!root.has("routing_scope") || root.get("routing_scope").isJsonNull()) {
      return null;
    }
    JsonElement scopeEl = root.get("routing_scope");
    if (!scopeEl.isJsonObject()) {
      throw new ProtocolException(id, "INVALID_REQUEST", "'routing_scope' must be a JSON object");
    }
    JsonObject obj = scopeEl.getAsJsonObject();
    Set<String> nets = parseStringSet(id, obj, "include_net_names");
    Set<String> comps = parseStringSet(id, obj, "include_component_refs");
    boolean lockUnscoped =
        !obj.has("lock_unscoped_traces")
            || obj.get("lock_unscoped_traces").isJsonNull()
            || obj.get("lock_unscoped_traces").getAsBoolean();
    return new RoutingScope(nets, comps, lockUnscoped);
  }

  private static Set<String> parseStringSet(String id, JsonObject obj, String field)
      throws ProtocolException {
    if (!obj.has(field) || obj.get(field).isJsonNull()) {
      return Set.of();
    }
    JsonElement el = obj.get(field);
    if (!el.isJsonArray()) {
      throw new ProtocolException(id, "INVALID_REQUEST", "'" + field + "' must be a JSON array");
    }
    Set<String> result = new LinkedHashSet<>();
    JsonArray array = el.getAsJsonArray();
    for (JsonElement item : array) {
      if (item != null && item.isJsonPrimitive()) {
        String s = item.getAsString();
        if (!s.isBlank()) {
          result.add(s.trim());
        }
      }
    }
    return result;
  }

  private static RouteOptions parseRouteOptions(String id, JsonObject root)
      throws ProtocolException {
    if (!root.has("options") || root.get("options").isJsonNull()) {
      return RouteOptions.defaults();
    }
    JsonElement optEl = root.get("options");
    if (!optEl.isJsonObject()) {
      throw new ProtocolException(id, "INVALID_REQUEST", "'options' must be a JSON object");
    }
    JsonObject obj = optEl.getAsJsonObject();
    String outputFormat = optionalString(obj, "output_format");
    if (outputFormat == null || outputFormat.isBlank()) {
      outputFormat = "auto";
    } else {
      outputFormat = outputFormat.trim().toLowerCase(Locale.ROOT);
      if (!Set.of("auto", "ses", "kicad_json", "fusion_scr", "both", "none")
          .contains(outputFormat)) {
        throw new ProtocolException(
            id, "INVALID_REQUEST", "Unsupported options.output_format: '" + outputFormat + "'");
      }
    }

    String checkpointFormat = optionalString(obj, "checkpoint_format");
    if (checkpointFormat == null || checkpointFormat.isBlank()) {
      checkpointFormat = "auto";
    } else {
      checkpointFormat = checkpointFormat.trim().toLowerCase(Locale.ROOT);
      if (!Set.of("auto", "ses", "kicad_json").contains(checkpointFormat)) {
        throw new ProtocolException(
            id,
            "INVALID_REQUEST",
            "Unsupported options.checkpoint_format: '" + checkpointFormat + "'");
      }
    }

    String encoding = optionalString(obj, "encoding");
    if (encoding == null || encoding.isBlank()) {
      encoding = "utf8";
    } else {
      encoding = encoding.trim().toLowerCase(Locale.ROOT);
      if (!Set.of("utf8", "base64").contains(encoding)) {
        throw new ProtocolException(
            id, "INVALID_REQUEST", "Unsupported options.encoding: '" + encoding + "'");
      }
    }

    boolean runDrc = optionalBoolean(obj, "run_drc", true);
    boolean emitProgress = optionalBoolean(obj, "emit_progress", true);
    boolean emitCheckpoints = optionalBoolean(obj, "emit_checkpoints", true);
    return new RouteOptions(
        outputFormat, checkpointFormat, encoding, runDrc, emitProgress, emitCheckpoints);
  }

  private static String optionalString(JsonObject obj, String key) {
    if (!obj.has(key) || obj.get(key).isJsonNull()) {
      return null;
    }
    JsonElement el = obj.get(key);
    return el.isJsonPrimitive() ? el.getAsString() : null;
  }

  private static boolean optionalBoolean(JsonObject obj, String key, boolean defaultValue) {
    if (!obj.has(key) || obj.get(key).isJsonNull()) {
      return defaultValue;
    }
    JsonElement el = obj.get(key);
    return el.isJsonPrimitive() ? el.getAsBoolean() : defaultValue;
  }

  /** Serializes the initial {@code ready} handshake banner. */
  public static String readyFrame(String transportName) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "ready");
    obj.addProperty("protocol_version", PROTOCOL_VERSION);
    obj.addProperty("freerouting_version", Constants.FREEROUTING_VERSION);
    obj.addProperty("jar_commit", app.freerouting.core.JobBuildIdentity.jarCommit());
    obj.addProperty("jar_path", app.freerouting.core.JobBuildIdentity.jarPath());
    obj.addProperty("transport", transportName);
    JsonArray caps = new JsonArray();
    caps.add("route");
    caps.add("drc");
    caps.add("pause");
    caps.add("resume");
    caps.add("soft_cancel");
    caps.add("hard_cancel");
    caps.add("checkpoints");
    caps.add("routing_scope");
    caps.add("ses");
    caps.add("kicad_json");
    caps.add("fusion_scr");
    caps.add("schema");
    caps.add("update_check");
    obj.add("capabilities", caps);
    return COMPACT_GSON.toJson(obj);
  }

  /** Serializes a {@code schema} response from the build-time generated schema resource. */
  public static String schemaFrame(String id) {
    JsonObject schemaBundle = loadSchemaBundle();
    if (schemaBundle == null) {
      return errorFrame(
          id, "SCHEMA_UNAVAILABLE", "Embedded settings schema resource could not be loaded.");
    }
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "schema");
    if (id != null) {
      obj.addProperty("id", id);
    }
    obj.addProperty("protocol_version", PROTOCOL_VERSION);
    obj.addProperty("freerouting_version", Constants.FREEROUTING_VERSION);
    for (String key : schemaBundle.keySet()) {
      obj.add(key, schemaBundle.get(key));
    }
    return COMPACT_GSON.toJson(obj);
  }

  /** Serializes an asynchronous {@code update_available} notification. */
  public static String updateAvailableFrame(
      String currentVersion, String latestVersion, String releaseUrl) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "update_available");
    obj.addProperty("current_version", currentVersion);
    obj.addProperty("latest_version", latestVersion);
    if (releaseUrl != null && !releaseUrl.isBlank()) {
      obj.addProperty("release_url", releaseUrl);
    }
    return COMPACT_GSON.toJson(obj);
  }

  private static JsonObject loadSchemaBundle() {
    return SchemaBundleHolder.BUNDLE;
  }

  private static final class SchemaBundleHolder {
    static final JsonObject BUNDLE = readBundle();

    private static JsonObject readBundle() {
      ClassLoader cl = DaemonProtocol.class.getClassLoader();
      try (InputStream stream = cl.getResourceAsStream(SETTINGS_SCHEMA_RESOURCE)) {
        if (stream == null) {
          return null;
        }
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
          JsonElement parsed = JsonParser.parseReader(reader);
          return parsed != null && parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        }
      } catch (Exception _) {
        return null;
      }
    }
  }

  /** Serializes a {@code pong} response. */
  public static String pongFrame(String id, boolean busy, boolean paused, String activeJobId) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "pong");
    if (id != null) {
      obj.addProperty("id", id);
    }
    obj.addProperty("busy", busy);
    obj.addProperty("paused", paused);
    if (activeJobId != null) {
      obj.addProperty("active_job_id", activeJobId);
    }
    return COMPACT_GSON.toJson(obj);
  }

  /** Serializes an {@code ack} response for control commands ({@code soft_cancel}, etc.). */
  public static String ackFrame(
      String id, String command, String targetId, boolean accepted, String reason) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "ack");
    if (id != null) {
      obj.addProperty("id", id);
    }
    obj.addProperty("command", command);
    if (targetId != null) {
      obj.addProperty("target_id", targetId);
    }
    obj.addProperty("accepted", accepted);
    if (reason != null) {
      obj.addProperty("reason", reason);
    }
    return COMPACT_GSON.toJson(obj);
  }

  /** Serializes an {@code error} frame. */
  public static String errorFrame(String id, String code, String message) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "error");
    if (id != null) {
      obj.addProperty("id", id);
    }
    obj.addProperty("code", code);
    obj.addProperty("message", message != null ? message : "");
    return COMPACT_GSON.toJson(obj);
  }

  /** Serializes a {@code progress} frame wrapping {@link NdjsonProgressListener.ProgressEvent}. */
  public static String progressFrame(String id, NdjsonProgressListener.ProgressEvent event) {
    JsonObject obj = COMPACT_GSON.toJsonTree(event).getAsJsonObject();
    obj.addProperty("type", "progress");
    if (id != null) {
      obj.addProperty("id", id);
    }
    return COMPACT_GSON.toJson(obj);
  }

  /** Serializes a pass-boundary {@code checkpoint} frame. */
  public static String checkpointFrame(
      String id,
      HeadlessRoutingCheckpoint checkpoint,
      RouterSettings routerSettings,
      String encoding) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "checkpoint");
    if (id != null) {
      obj.addProperty("id", id);
    }
    obj.addProperty(
        "stage",
        checkpoint.stage() != null
            ? checkpoint.stage().name().toLowerCase(Locale.ROOT)
            : "unknown");
    obj.addProperty("pass", checkpoint.passNumber());
    obj.addProperty("unrouted", checkpoint.unroutedConnections());

    BoardStatistics stats = checkpoint.statistics();
    if (stats != null && stats.clearanceViolations != null) {
      obj.addProperty("clearance_violations", stats.clearanceViolations.totalCount);
    }
    if (stats != null && stats.vias != null && stats.vias.totalCount != null) {
      obj.addProperty("vias", stats.vias.totalCount);
    }
    if (stats != null
        && stats.traces != null
        && stats.traces.totalLengthMm != null
        && Float.isFinite(stats.traces.totalLengthMm)) {
      obj.addProperty("trace_length_mm", Math.round(stats.traces.totalLengthMm * 100.0) / 100.0);
    }
    if (stats != null && routerSettings != null) {
      float rawScore = stats.getRouterScore(routerSettings);
      if (Float.isFinite(rawScore)) {
        obj.addProperty("board_score", Math.round(rawScore * 100.0) / 100.0);
      }
    }

    byte[] kicadBytes = checkpoint.kicadJsonBytes();
    byte[] payloadBytes;
    if (kicadBytes.length > 0) {
      obj.addProperty("format", "kicad_json");
      payloadBytes = kicadBytes;
    } else {
      obj.addProperty("format", "ses");
      payloadBytes = checkpoint.sesBytes();
    }
    if ("base64".equals(encoding)) {
      obj.addProperty("encoding", "base64");
      obj.addProperty("content_base64", Base64.getEncoder().encodeToString(payloadBytes));
    } else {
      obj.addProperty("encoding", "utf8");
      obj.addProperty("content_utf8", new String(payloadBytes, StandardCharsets.UTF_8));
    }
    return COMPACT_GSON.toJson(obj);
  }

  /** Serializes the final {@code result} frame for a {@code route} command. */
  public static String routeResultFrame(
      String id,
      RoutingJob job,
      HeadlessRoutingResult result,
      String cancelMode,
      RouteOptions options,
      String designName) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "result");
    if (id != null) {
      obj.addProperty("id", id);
    }
    obj.addProperty("command", "route");

    String status;
    if (result.isCancelled()) {
      status = "cancelled";
    } else if (job != null && job.state == app.freerouting.core.RoutingJobState.TIMED_OUT) {
      status = "timed_out";
    } else if (!result.isSuccess()) {
      status = "failed";
    } else if (result.isCompleted()) {
      status = "completed";
    } else {
      status = "incomplete";
    }
    obj.addProperty("status", status);
    if (cancelMode != null) {
      obj.addProperty("cancel_mode", cancelMode);
    }
    obj.addProperty("completed", result.isCompleted());
    obj.addProperty("drc_clean", result.isDrcClean());
    obj.addProperty("unrouted_connections", result.unroutedConnections());
    obj.addProperty("clearance_violation_count", result.clearanceViolations().size());
    obj.addProperty("execution_time_ms", result.executionTimeMillis());

    RoutingBoard board = result.board();
    RouterSettings routerSettings = job != null ? job.routerSettings : null;
    BoardStatistics stats = result.statistics();
    if (stats != null) {
      if (stats.vias != null && stats.vias.totalCount != null) {
        obj.addProperty("vias", stats.vias.totalCount);
      }
      if (stats.traces != null
          && stats.traces.totalLengthMm != null
          && Float.isFinite(stats.traces.totalLengthMm)) {
        obj.addProperty("trace_length_mm", Math.round(stats.traces.totalLengthMm * 100.0) / 100.0);
      }
    }
    if (stats != null && routerSettings != null) {
      float routerScore = stats.getRouterScore(routerSettings);
      if (Float.isFinite(routerScore)) {
        obj.addProperty("board_score", Math.round(routerScore * 100.0) / 100.0);
      }
      float optimizerScore = stats.getOptimizerScore(routerSettings);
      if (Float.isFinite(optimizerScore)) {
        obj.addProperty("optimizer_score", Math.round(optimizerScore * 100.0) / 100.0);
      }
    }

    if (board != null) {
      NdjsonProgressListener.FailureSummary failureSummary =
          NdjsonProgressListener.buildFailureSummary(board.failureLog);
      if (failureSummary != null) {
        obj.add("failures", COMPACT_GSON.toJsonTree(failureSummary));
      }
    }

    boolean hardCancelled = "hard".equals(cancelMode);
    if (!hardCancelled && !"none".equals(options.outputFormat())) {
      JsonObject outputs = buildOutputs(job, result, options, designName);
      if (outputs.size() > 0) {
        obj.add("outputs", outputs);
      }
    }

    if (result.errorMessage() != null) {
      obj.addProperty("error", result.errorMessage());
    }
    return COMPACT_GSON.toJson(obj);
  }

  private static JsonObject buildOutputs(
      RoutingJob job, HeadlessRoutingResult result, RouteOptions options, String designName) {
    JsonObject outputs = new JsonObject();
    boolean isKiCadInput =
        job != null && job.input != null && job.input.format == FileFormat.KICAD_DESIGN_JSON;
    String fmt = options.outputFormat();
    boolean wantSes =
        "ses".equals(fmt) || "both".equals(fmt) || ("auto".equals(fmt) && !isKiCadInput);
    boolean wantKiCad =
        "kicad_json".equals(fmt) || "both".equals(fmt) || ("auto".equals(fmt) && isKiCadInput);
    boolean wantFusionScr = "fusion_scr".equals(fmt);

    if (wantSes) {
      byte[] sesBytes = result.sesBytes();
      if (sesBytes != null && sesBytes.length > 0) {
        outputs.add("ses", encodeOutputBlob(sesBytes, options.encoding()));
      }
    }
    if (wantFusionScr && result.board() != null) {
      byte[] sesBytes = result.sesBytes();
      if (sesBytes != null && sesBytes.length > 0) {
        ByteArrayOutputStream scrOut = new ByteArrayOutputStream();
        boolean ok =
            SesReader.saveSpecctraSessionSesAsFusionScriptScr(
                new ByteArrayInputStream(sesBytes), scrOut, result.board());
        byte[] scrBytes = scrOut.toByteArray();
        if (ok && scrBytes.length > 0) {
          outputs.add("fusion_scr", encodeOutputBlob(scrBytes, options.encoding()));
        }
      }
    }
    if (wantKiCad && result.board() != null) {
      String json = KiCadJsonWriter.write(result.board(), designName);
      if (json != null && !json.isEmpty()) {
        outputs.add(
            "kicad_json",
            encodeOutputBlob(json.getBytes(StandardCharsets.UTF_8), options.encoding()));
      }
    }
    return outputs;
  }

  private static JsonObject encodeOutputBlob(byte[] bytes, String encoding) {
    JsonObject blob = new JsonObject();
    if ("base64".equals(encoding)) {
      blob.addProperty("encoding", "base64");
      blob.addProperty("content_base64", Base64.getEncoder().encodeToString(bytes));
    } else {
      blob.addProperty("encoding", "utf8");
      blob.addProperty("content_utf8", new String(bytes, StandardCharsets.UTF_8));
    }
    return blob;
  }

  /** Serializes a {@code drc} result frame. */
  public static String drcResultFrame(String id, long executionTimeMs, KiCadDrcReport report) {
    JsonObject obj = new JsonObject();
    obj.addProperty("type", "result");
    if (id != null) {
      obj.addProperty("id", id);
    }
    obj.addProperty("command", "drc");
    obj.addProperty("status", "completed");
    obj.addProperty("execution_time_ms", executionTimeMs);
    obj.add("report", GsonProvider.GSON.toJsonTree(report));
    return COMPACT_GSON.toJson(obj);
  }
}
