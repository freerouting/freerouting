package app.freerouting.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.FailureReason.FailureType;
import app.freerouting.autoroute.RoutingFailureLog;
import app.freerouting.core.RoutingStage;
import app.freerouting.core.facade.HeadlessRoutingProgress;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.settings.CliApplicationSettings.ProgressFormat;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link NdjsonProgressListener} and {@code --cli.progress_format} parsing. */
class NdjsonProgressListenerTest {

  @Test
  void testCliProgressFormatArgumentParsing() {
    GlobalSettings settings = new GlobalSettings();
    assertEquals(ProgressFormat.NONE, settings.cliSettings.progressFormat);

    settings.applyCommandLineArguments(new String[] {"--cli.progress_format=ndjson"});
    assertEquals(ProgressFormat.NDJSON, settings.cliSettings.progressFormat);

    settings.applyCommandLineArguments(new String[] {"--cli.progress_format=NONE"});
    assertEquals(ProgressFormat.NONE, settings.cliSettings.progressFormat);

    settings.applyCommandLineArguments(new String[] {"--cli.progress_format=NDJSON"});
    assertEquals(ProgressFormat.NDJSON, settings.cliSettings.progressFormat);
  }

  @Test
  void testInvalidCliProgressFormatIsRejectedAndKeepsPreviousValue() {
    GlobalSettings settings = new GlobalSettings();
    assertEquals(ProgressFormat.NONE, settings.cliSettings.progressFormat);

    assertFalse(settings.setValue("cli.progress_format", "xml"));
    assertFalse(settings.setValue("cli.progress_format", ""));
    assertFalse(settings.setValue("cli.progress_format", "   "));
    assertEquals(ProgressFormat.NONE, settings.cliSettings.progressFormat);

    settings.applyCommandLineArguments(new String[] {"--cli.progress_format=ndjson"});
    assertEquals(ProgressFormat.NDJSON, settings.cliSettings.progressFormat);

    settings.applyCommandLineArguments(new String[] {"--cli.progress_format=invalid_format"});
    assertEquals(ProgressFormat.NDJSON, settings.cliSettings.progressFormat);

    settings.applyCommandLineArguments(new String[] {"--cli.progress_format="});
    assertEquals(ProgressFormat.NDJSON, settings.cliSettings.progressFormat);
  }

  @Test
  void testNdjsonEventSchemaAndFailureSummaryDeterminism() {
    RoutingFailureLog failureLog = new RoutingFailureLog();
    failureLog.recordNetFailure(
        "NET_Z", new FailureReason(FailureType.VIA_PLACEMENT_BLOCKED, "via blocked"));
    failureLog.recordNetFailure(
        "NET_A", new FailureReason(FailureType.CLEARANCE_WALKED_EXHAUSTED, "exhausted"));
    failureLog.recordNetFailure(
        "NET_B", new FailureReason(FailureType.LAYER_RESTRICTION_CONFLICT, "layer conflict"));
    failureLog.recordNetFailure(
        "NET_C", new FailureReason(FailureType.CLEARANCE_WALKED_EXHAUSTED, "exhausted again"));

    BoardStatistics stats = new BoardStatistics();
    stats.connections.incompleteCount = 4;
    stats.clearanceViolations.totalCount = 2;

    RouterSettings routerSettings = new DefaultSettings().getSettings();
    AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(baos, true, StandardCharsets.UTF_8);

    NdjsonProgressListener listener =
        new NdjsonProgressListener(() -> failureLog, routerSettings, out, clockNanos::get);

    clockNanos.addAndGet(1_250_000_000L);
    listener.onProgress(
        new HeadlessRoutingProgress(RoutingStage.ROUTING, 3, 4, stats, "Routing stage finished"));

    String raw = baos.toString(StandardCharsets.UTF_8).trim();
    assertFalse(raw.contains("\n"), "NDJSON output must be a single line per event");

    JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
    assertEquals("routing_finished", obj.get("event").getAsString());
    assertEquals("routing", obj.get("stage").getAsString());
    assertEquals(3, obj.get("pass").getAsInt());
    assertEquals(4, obj.get("unrouted").getAsInt());
    assertEquals(2, obj.get("clearance_violations").getAsInt());
    assertTrue(obj.has("board_score"), "board_score should be populated when stats are present");
    assertEquals(1.25, obj.get("elapsed_seconds").getAsDouble(), 0.001);
    assertEquals("Routing stage finished", obj.get("message").getAsString());

    JsonObject failures = obj.getAsJsonObject("failures");
    assertNotNull(failures, "failures summary should be present when failure log is non-empty");
    assertEquals(4, failures.get("total_nets").getAsInt());

    JsonObject byType = failures.getAsJsonObject("by_type");
    assertEquals(
        List.of(
            "CLEARANCE_WALKED_EXHAUSTED", "LAYER_RESTRICTION_CONFLICT", "VIA_PLACEMENT_BLOCKED"),
        new ArrayList<>(byType.keySet()),
        "by_type keys must be deterministically sorted");
    assertEquals(2, byType.get("CLEARANCE_WALKED_EXHAUSTED").getAsInt());
    assertEquals(1, byType.get("LAYER_RESTRICTION_CONFLICT").getAsInt());
    assertEquals(1, byType.get("VIA_PLACEMENT_BLOCKED").getAsInt());

    JsonObject byCategory = failures.getAsJsonObject("by_category");
    assertEquals(
        List.of("CONGESTION", "RULES"),
        new ArrayList<>(byCategory.keySet()),
        "by_category keys must be deterministically sorted");
    assertEquals(3, byCategory.get("CONGESTION").getAsInt());
    assertEquals(1, byCategory.get("RULES").getAsInt());
  }

  @Test
  void testNdjsonOmitsFailuresAndStatsWhenUnavailable() {
    RoutingFailureLog emptyLog = new RoutingFailureLog();
    AtomicLong clockNanos = new AtomicLong(5_000_000_000L);
    ByteArrayOutputStream baos = new ByteArrayOutputStream();
    PrintStream out = new PrintStream(baos, true, StandardCharsets.UTF_8);

    NdjsonProgressListener listener =
        new NdjsonProgressListener(() -> emptyLog, null, out, clockNanos::get);

    clockNanos.addAndGet(500_000_000L);
    listener.onProgress(
        new HeadlessRoutingProgress(RoutingStage.ROUTING, 1, -1, null, "Task state: RUNNING"));

    String raw = baos.toString(StandardCharsets.UTF_8).trim();
    JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
    assertEquals("pass_started", obj.get("event").getAsString());
    assertEquals("routing", obj.get("stage").getAsString());
    assertEquals(1, obj.get("pass").getAsInt());
    assertNull(obj.get("unrouted"), "unrouted should be omitted when unknown (-1)");
    assertNull(obj.get("clearance_violations"));
    assertNull(obj.get("board_score"));
    assertNull(obj.get("failures"), "failures should be omitted when failure log is empty");
    assertEquals(0.5, obj.get("elapsed_seconds").getAsDouble(), 0.001);
  }

  @Test
  void testClassifyEventTypeMappings() {
    assertEquals("task_started", NdjsonProgressListener.classifyEventType("Task state: STARTED"));
    assertEquals("pass_started", NdjsonProgressListener.classifyEventType("Task state: RUNNING"));
    assertEquals("task_finished", NdjsonProgressListener.classifyEventType("Task state: FINISHED"));
    assertEquals(
        "task_cancelled", NdjsonProgressListener.classifyEventType("Task state: CANCELLED"));
    assertEquals(
        "task_timed_out", NdjsonProgressListener.classifyEventType("Task state: TIMED_OUT"));
    assertEquals("board_updated", NdjsonProgressListener.classifyEventType("Board updated"));
    assertEquals(
        "routing_finished", NdjsonProgressListener.classifyEventType("Routing stage finished"));
    assertEquals(
        "optimization_started",
        NdjsonProgressListener.classifyEventType("Optimization stage started"));
    assertEquals(
        "optimization_finished",
        NdjsonProgressListener.classifyEventType("Optimization stage finished"));
    assertEquals("progress", NdjsonProgressListener.classifyEventType("Custom status"));
    assertEquals("progress", NdjsonProgressListener.classifyEventType(null));
  }
}
