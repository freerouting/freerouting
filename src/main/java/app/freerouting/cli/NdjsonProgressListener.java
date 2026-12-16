package app.freerouting.cli;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.RoutingFailureLog;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingStage;
import app.freerouting.core.facade.HeadlessRoutingProgress;
import app.freerouting.core.facade.HeadlessRoutingProgressListener;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.settings.RouterSettings;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;
import java.io.PrintStream;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * {@link HeadlessRoutingProgressListener} implementation that emits one deterministic, single-line
 * JSON object per routing progress event (Newline-Delimited JSON / NDJSON).
 */
public final class NdjsonProgressListener implements HeadlessRoutingProgressListener {

  private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();

  private final Supplier<RoutingFailureLog> failureLogSupplier;
  private final RouterSettings routerSettings;
  private final PrintStream out;
  private final LongSupplier nanoTimeSource;
  private final long startNanos;

  /**
   * Creates an NDJSON progress listener bound to a {@link RoutingJob}.
   *
   * @param routingJob the active routing job providing board failure logs and router settings
   * @param out the output stream to write NDJSON lines to (typically {@code System.out})
   */
  public NdjsonProgressListener(RoutingJob routingJob, PrintStream out) {
    this(routingJob, out, System::nanoTime);
  }

  NdjsonProgressListener(RoutingJob routingJob, PrintStream out, LongSupplier nanoTimeSource) {
    this(
        () -> {
          if (routingJob == null) {
            return null;
          }
          RoutingBoard board = routingJob.board;
          return board != null ? board.failureLog : null;
        },
        routingJob != null ? routingJob.routerSettings : null,
        out,
        nanoTimeSource);
  }

  NdjsonProgressListener(
      Supplier<RoutingFailureLog> failureLogSupplier,
      RouterSettings routerSettings,
      PrintStream out,
      LongSupplier nanoTimeSource) {
    this.failureLogSupplier = failureLogSupplier;
    this.routerSettings = routerSettings;
    this.out = Objects.requireNonNull(out, "out must not be null");
    this.nanoTimeSource = Objects.requireNonNull(nanoTimeSource, "nanoTimeSource must not be null");
    this.startNanos = nanoTimeSource.getAsLong();
  }

  @Override
  public void onProgress(HeadlessRoutingProgress progress) {
    if (progress == null) {
      return;
    }

    ProgressEvent event = buildEvent(progress);
    String line = COMPACT_GSON.toJson(event);
    synchronized (out) {
      out.println(line);
      out.flush();
    }
  }

  /**
   * Builds an immutable {@link ProgressEvent} snapshot for the given progress update.
   *
   * @param progress headless routing progress payload
   * @return structured NDJSON progress event
   */
  public ProgressEvent buildEvent(HeadlessRoutingProgress progress) {
    String eventType = classifyEventType(progress.message());
    String stage = formatStage(progress.stage());
    BoardStatistics stats = progress.statistics();

    Integer unrouted = null;
    if (progress.unroutedCount() >= 0) {
      unrouted = progress.unroutedCount();
    } else if (stats != null && stats.connections != null) {
      unrouted = stats.connections.incompleteCount;
    }

    Integer clearanceViolations =
        stats != null && stats.clearanceViolations != null
            ? stats.clearanceViolations.totalCount
            : null;

    Integer vias = stats != null && stats.vias != null ? stats.vias.totalCount : null;

    Double traceLengthMm = null;
    if (stats != null
        && stats.traces != null
        && stats.traces.totalLengthMm != null
        && Float.isFinite(stats.traces.totalLengthMm)) {
      traceLengthMm = Math.round(stats.traces.totalLengthMm * 100.0) / 100.0;
    }

    Double boardScore = null;
    if (stats != null && routerSettings != null) {
      float rawScore = stats.getRouterScore(routerSettings);
      if (Float.isFinite(rawScore)) {
        boardScore = Math.round(rawScore * 100.0) / 100.0;
      }
    }

    long elapsedNanos = Math.max(0L, nanoTimeSource.getAsLong() - startNanos);
    double elapsedSeconds = Math.round(elapsedNanos / 1_000_000.0) / 1000.0;

    FailureSummary failures = buildFailureSummary();

    return new ProgressEvent(
        eventType,
        stage,
        progress.passNumber(),
        unrouted,
        clearanceViolations,
        vias,
        traceLengthMm,
        boardScore,
        elapsedSeconds,
        progress.message(),
        failures);
  }

  private FailureSummary buildFailureSummary() {
    RoutingFailureLog failureLog = failureLogSupplier != null ? failureLogSupplier.get() : null;
    return buildFailureSummary(failureLog);
  }

  /**
   * Builds a deterministic {@link FailureSummary} from a {@link RoutingFailureLog}, or returns
   * {@code null} if no net failures are recorded.
   */
  public static FailureSummary buildFailureSummary(RoutingFailureLog failureLog) {
    if (failureLog == null) {
      return null;
    }
    Map<String, FailureReason> netReasons = failureLog.getNetFailureReasons();
    if (netReasons == null || netReasons.isEmpty()) {
      return null;
    }

    Map<String, Integer> byType = new TreeMap<>();
    Map<String, Integer> byCategory = new TreeMap<>();
    for (FailureReason reason : netReasons.values()) {
      if (reason == null || reason.type() == null) {
        continue;
      }
      byType.merge(reason.type().name(), 1, Integer::sum);
      if (reason.type().category() != null) {
        byCategory.merge(reason.type().category().name(), 1, Integer::sum);
      }
    }
    if (byType.isEmpty()) {
      return null;
    }
    return new FailureSummary(netReasons.size(), byType, byCategory);
  }

  static String classifyEventType(String message) {
    if (message == null || message.isBlank()) {
      return "progress";
    }
    return switch (message) {
      case "Task state: STARTED" -> "task_started";
      case "Task state: RUNNING" -> "pass_started";
      case "Task state: FINISHED" -> "task_finished";
      case "Task state: CANCELLED" -> "task_cancelled";
      case "Task state: TIMED_OUT" -> "task_timed_out";
      case "Board updated" -> "board_updated";
      case "Routing stage finished" -> "routing_finished";
      case "Optimization stage started" -> "optimization_started";
      case "Optimization stage finished" -> "optimization_finished";
      default -> "progress";
    };
  }

  private static String formatStage(RoutingStage stage) {
    return stage != null ? stage.name().toLowerCase(Locale.ROOT) : "unknown";
  }

  /** Single-line NDJSON telemetry event emitted for each routing pass or stage transition. */
  public static final class ProgressEvent {

    @SerializedName("event")
    public final String event;

    @SerializedName("stage")
    public final String stage;

    @SerializedName("pass")
    public final int pass;

    @SerializedName("unrouted")
    public final Integer unrouted;

    @SerializedName("clearance_violations")
    public final Integer clearanceViolations;

    @SerializedName("vias")
    public final Integer vias;

    @SerializedName("trace_length_mm")
    public final Double traceLengthMm;

    @SerializedName("board_score")
    public final Double boardScore;

    @SerializedName("elapsed_seconds")
    public final double elapsedSeconds;

    @SerializedName("message")
    public final String message;

    @SerializedName("failures")
    public final FailureSummary failures;

    /** Creates an immutable progress event payload. */
    public ProgressEvent(
        String event,
        String stage,
        int pass,
        Integer unrouted,
        Integer clearanceViolations,
        Double boardScore,
        double elapsedSeconds,
        String message,
        FailureSummary failures) {
      this(
          event,
          stage,
          pass,
          unrouted,
          clearanceViolations,
          null,
          null,
          boardScore,
          elapsedSeconds,
          message,
          failures);
    }

    /** Creates an immutable progress event payload including via count and trace length. */
    public ProgressEvent(
        String event,
        String stage,
        int pass,
        Integer unrouted,
        Integer clearanceViolations,
        Integer vias,
        Double traceLengthMm,
        Double boardScore,
        double elapsedSeconds,
        String message,
        FailureSummary failures) {
      this.event = event;
      this.stage = stage;
      this.pass = pass;
      this.unrouted = unrouted;
      this.clearanceViolations = clearanceViolations;
      this.vias = vias;
      this.traceLengthMm = traceLengthMm;
      this.boardScore = boardScore;
      this.elapsedSeconds = elapsedSeconds;
      this.message = message;
      this.failures = failures;
    }
  }

  /** Deterministic summary of structured routing failures from {@link RoutingFailureLog}. */
  public static final class FailureSummary {

    @SerializedName("total_nets")
    public final int totalNets;

    @SerializedName("by_type")
    public final Map<String, Integer> byType;

    @SerializedName("by_category")
    public final Map<String, Integer> byCategory;

    /** Creates an immutable structured failure summary. */
    public FailureSummary(
        int totalNets, Map<String, Integer> byType, Map<String, Integer> byCategory) {
      this.totalNets = totalNets;
      this.byType = byType;
      this.byCategory = byCategory;
    }
  }
}
