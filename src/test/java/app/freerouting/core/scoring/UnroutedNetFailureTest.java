package app.freerouting.core.scoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.BoardFileDetails;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.results.RoutingResultManifest;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.management.jobs.RoutingJobOutputWriter;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Unit and integration tests for {@link UnroutedNetFailure} exposure on {@link BoardStatistics}.
 */
class UnroutedNetFailureTest extends RoutingFixtureTest {

  private static final String UNROUTABLE_BARRIER_DSN =
      """
      (pcb unroutable_barrier
        (resolution um 10) (unit um)
        (structure
          (layer F.Cu (type signal) (property (index 0)))
          (boundary (path pcb 0 0 0 20000 0 20000 -10000 0 -10000 0 0))
          (keepout "" (rect F.Cu 9000 -10000 11000 0))
          (rule (width 250) (clearance 200)))
        (placement
          (component Pad800
            (place A 2000 -3000 front 0)
            (place B 18000 -3000 front 0)
            (place C 2000 -7000 front 0)
            (place D 18000 -7000 front 0)))
        (library
          (image Pad800 (pin Smd800 1 0 0))
          (padstack Smd800 (shape (rect F.Cu -400 -400 400 400)) (attach off)))
        (network
          (net Z_NET (pins A-1 B-1))
          (net A_NET (pins C-1 D-1))
          (class default Z_NET A_NET (rule (width 250) (clearance 200)))))
      """;

  @Test
  void gsonSerializesAndDeserializesWireFieldsAndOmitsWhenNull() {
    BoardStatistics clean = new BoardStatistics();
    String cleanJson = GsonProvider.GSON.toJson(clean);
    JsonObject cleanObj = JsonParser.parseString(cleanJson).getAsJsonObject();
    assertFalse(
        cleanObj.has("unrouted_net_failures"), "unrouted_net_failures must be omitted when null");

    UnroutedNetFailure failure =
        UnroutedNetFailure.fromFailureReason(
            "NET_CLK",
            new FailureReason(
                FailureReason.FailureType.LAYER_RESTRICTION_CONFLICT,
                "Net restricted to F.Cu but destination is on B.Cu."));

    BoardStatistics withFailure = new BoardStatistics();
    withFailure.unroutedNetFailures = List.of(failure);

    String json = GsonProvider.GSON.toJson(withFailure);
    JsonObject root = JsonParser.parseString(json).getAsJsonObject();
    assertTrue(root.has("unrouted_net_failures"));
    JsonArray array = root.getAsJsonArray("unrouted_net_failures");
    assertEquals(1, array.size());

    JsonObject entry = array.get(0).getAsJsonObject();
    assertEquals("NET_CLK", entry.get("net_name").getAsString());
    assertEquals("LAYER_RESTRICTION_CONFLICT", entry.get("failure_type").getAsString());
    assertEquals("RULES", entry.get("category").getAsString());
    assertFalse(entry.get("retryable").getAsBoolean());
    assertTrue(entry.get("permanent_blocker").getAsBoolean());
    assertEquals(
        "Net restricted to F.Cu but destination is on B.Cu.",
        entry.get("description").getAsString());

    BoardStatistics roundTrip = GsonProvider.GSON.fromJson(json, BoardStatistics.class);
    assertNotNull(roundTrip.unroutedNetFailures);
    assertEquals(List.of(failure), roundTrip.unroutedNetFailures);
  }

  @Test
  void legacyBoardFileDataUpdatePreservesFailureSummaries() {
    UnroutedNetFailure failure =
        new UnroutedNetFailure(
            "NET_CLK", "DESIGN_BLOCKED", "DESIGN", false, true, "Blocked by the board design");
    BoardFileDetails output = new BoardFileDetails();
    byte[] data = "routing-output".getBytes(StandardCharsets.UTF_8);

    output.setData(data, List.of(failure));
    output.setData(data);
    assertEquals(List.of(failure), output.statistics.unroutedNetFailures);

    output.setData(data, null);
    assertNull(output.statistics.unroutedNetFailures);
  }

  @Test
  void extractUnroutedNetFailuresIsDeterministicallySortedAndFiltersToIncompleteNets()
      throws Exception {
    BoardReadResult readResult =
        DsnReader.readBoard(DsnTestFixtures.openResource("routing-without-vias.dsn"), null, null);
    assertTrue(readResult instanceof BoardReadResult.Success);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) readResult).board();

    // No failures recorded yet -> null (omitted on wire)
    assertNull(new BoardStatistics(board).unroutedNetFailures);

    // Record failures out of alphabetical order, plus a net that is not an incomplete net
    board.failureLog.recordNetFailure(
        "SIG2",
        new FailureReason(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "Via blocked on SIG2."));
    board.failureLog.recordNetFailure(
        "ROUTED_OR_UNKNOWN",
        new FailureReason(FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, "Stale entry."));
    board.failureLog.recordNetFailure(
        "SIG1",
        new FailureReason(FailureReason.FailureType.DESIGN_BLOCKED, "Pad blocked on SIG1."));

    BoardStatistics stats = new BoardStatistics(board);
    assertNotNull(stats.unroutedNetFailures);
    assertEquals(2, stats.unroutedNetFailures.size());
    assertEquals("SIG1", stats.unroutedNetFailures.get(0).netName);
    assertEquals("DESIGN_BLOCKED", stats.unroutedNetFailures.get(0).failureType);
    assertEquals("DESIGN", stats.unroutedNetFailures.get(0).category);
    assertFalse(stats.unroutedNetFailures.get(0).retryable);
    assertTrue(stats.unroutedNetFailures.get(0).permanentBlocker);

    assertEquals("SIG2", stats.unroutedNetFailures.get(1).netName);
    assertEquals("VIA_PLACEMENT_BLOCKED", stats.unroutedNetFailures.get(1).failureType);
    assertEquals("CONGESTION", stats.unroutedNetFailures.get(1).category);
    assertTrue(stats.unroutedNetFailures.get(1).retryable);
    assertFalse(stats.unroutedNetFailures.get(1).permanentBlocker);
  }

  @Test
  void unroutableBoardPopulatesFailuresOnStatisticsJobOutputCompactJsonAndManifest()
      throws Exception {
    byte[] dsnBytes = UNROUTABLE_BARRIER_DSN.getBytes(StandardCharsets.UTF_8);
    BoardReadResult readResult =
        DsnReader.readBoard(new ByteArrayInputStream(dsnBytes), null, null);
    assertTrue(readResult instanceof BoardReadResult.Success);

    var session = SessionManager.getInstance().createSession(UUID.randomUUID(), "Test/1.0");
    RoutingJob job = new RoutingJob(session.id);
    job.userId = session.userId;
    job.name = "unroutable_barrier";
    job.setInput(dsnBytes);
    job.routerSettings = new DefaultSettings().getSettings();
    job.routerSettings.setMaxPasses(2);
    job.routerSettings.optimizer.enabled = false;
    job.routerSettings.jobTimeoutString = "00:01:00";

    runRoutingJob(job);

    assertEquals(RoutingJobState.COMPLETED, job.state);
    assertNotNull(job.board);
    assertTrue(job.board.routingLedger().incompleteCount() > 0);

    // 1. BoardStatistics directly from board
    BoardStatistics stats = new BoardStatistics(job.board);
    assertNotNull(stats.unroutedNetFailures);
    assertEquals(2, stats.unroutedNetFailures.size());
    assertEquals("A_NET", stats.unroutedNetFailures.get(0).netName);
    assertEquals("Z_NET", stats.unroutedNetFailures.get(1).netName);
    for (UnroutedNetFailure failure : stats.unroutedNetFailures) {
      assertNotNull(failure.failureType);
      assertFalse(failure.failureType.isBlank());
      assertNotNull(failure.category);
      assertFalse(failure.category.isBlank());
      assertNotNull(failure.description);
    }

    // 2. RoutingJobOutputWriter -> job.output.statistics
    assertTrue(RoutingJobOutputWriter.write(job));
    assertNotNull(job.output);
    assertNotNull(job.output.statistics);
    assertEquals(stats.unroutedNetFailures, job.output.statistics.unroutedNetFailures);

    // 3. RoutingJob.toCompactJsonObject()
    JsonObject compact = job.toCompactJsonObject();
    JsonObject compactStats = compact.getAsJsonObject("statistics");
    assertNotNull(compactStats);
    JsonArray compactFailures = compactStats.getAsJsonArray("unrouted_net_failures");
    assertNotNull(compactFailures);
    assertEquals(2, compactFailures.size());
    assertEquals("A_NET", compactFailures.get(0).getAsJsonObject().get("net_name").getAsString());
    assertEquals("Z_NET", compactFailures.get(1).getAsJsonObject().get("net_name").getAsString());

    // 4. Headless CLI RoutingResultManifest
    RoutingResultManifest manifest = RoutingResultManifest.fromJob(job, null, true, 0);
    assertNotNull(manifest.boardStatistics);
    assertEquals(stats.unroutedNetFailures, manifest.boardStatistics.unroutedNetFailures);
  }
}
