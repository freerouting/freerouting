package app.freerouting.core.facade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.ClearanceViolation;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.rules.Net;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.ApiSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.RuntimeTelemetryProvider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** Comprehensive test suite for {@link FreeroutingHeadlessEngine}. */
class FreeroutingHeadlessEngineTest {

  private static final String FIXTURE = "Issue508-DAC2020_bm01.dsn";

  @Test
  void testSuccessfulRoutingInMemory() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 10;
    overrides.setRunOptimizer(false);

    List<HeadlessRoutingProgress> progressEvents = new ArrayList<>();

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .designName(FIXTURE)
            .settings(overrides)
            .runDrc(true)
            .computeSes(true)
            .progressListener(progressEvents::add)
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isSuccess(), "Routing should report success");
    assertFalse(result.isCancelled(), "Routing should not be cancelled");
    assertNotNull(result.board(), "Board should be populated");
    assertNotNull(result.statistics(), "Statistics should be populated");
    assertTrue(result.sesBytes().length > 0, "SES bytes should be non-empty");
    assertTrue(result.sesContent().contains("(session"), "SES content should have session header");
    assertTrue(result.executionTimeMillis() >= 0, "Execution time should be non-negative");
    assertFalse(progressEvents.isEmpty(), "Progress listener should receive events");
  }

  @Test
  void testCancellationBeforeStart() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder().dsnBytes(dsnBytes).cancellationToken(() -> true).build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isCancelled(), "Result should be cancelled");
    assertFalse(result.isCompleted(), "Result should not be completed");
    assertFalse(result.isSuccess(), "Result should not report success");
  }

  @Test
  void testCancellationDuringExecution() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.autorouter.maxPasses = 10;
    overrides.setRunOptimizer(false);

    AtomicBoolean stopRequested = new AtomicBoolean(false);

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .settings(overrides)
            .cancellationToken(stopRequested::get)
            .progressListener(
                progress -> {
                  // Cancel after the first update
                  stopRequested.set(true);
                })
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isCancelled(), "Result should be marked cancelled");
    assertNotNull(result.board(), "Partial board should be preserved");
  }

  @Test
  void testInvalidDsnReturnsFailureResult() {
    byte[] invalidDsn = "invalid non-dsn text".getBytes(StandardCharsets.UTF_8);

    HeadlessRoutingRequest request = HeadlessRoutingRequest.of(invalidDsn);
    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertFalse(result.isSuccess(), "Invalid DSN should not succeed");
    assertFalse(result.isCancelled(), "Should not be marked cancelled");
    assertNotNull(result.errorMessage(), "Error message should describe the failure");
  }

  @Test
  void testValidationGuards() {
    assertThrows(
        IllegalArgumentException.class,
        () -> FreeroutingHeadlessEngine.route((HeadlessRoutingRequest) null),
        "Null request must be rejected");

    assertThrows(
        IllegalArgumentException.class,
        () -> HeadlessRoutingRequest.builder().dsnBytes(null).build(),
        "Null dsnBytes must be rejected");

    assertThrows(
        IllegalArgumentException.class,
        () -> HeadlessRoutingRequest.builder().dsnBytes(new byte[0]).build(),
        "Empty dsnBytes must be rejected");
  }

  @Test
  void testConvenienceOverloads() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    // Direct DRC check from DSN bytes
    Collection<ClearanceViolation> violations = FreeroutingHeadlessEngine.checkDrc(dsnBytes);
    assertNotNull(violations, "DRC violations should not be null");

    // Route from InputStream
    HeadlessRoutingRequest streamRequest =
        HeadlessRoutingRequest.of(new ByteArrayInputStream(dsnBytes));
    assertEquals("design.dsn", streamRequest.designName());
    assertEquals(dsnBytes.length, streamRequest.dsnBytes().length);
  }

  @Test
  void testRoutingWithOptimizerAndSesValidation() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 3;
    overrides.optimizer.maxPasses = 1;
    overrides.setRunOptimizer(true);

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .designName(FIXTURE)
            .settings(overrides)
            .runDrc(true)
            .computeSes(true)
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isSuccess(), "Routing with optimizer should succeed");
    assertTrue(result.isDrcClean(), "DRC should be clean with 0 clearance violations");
    assertNotNull(result.statistics(), "Statistics should not be null");
    assertTrue(result.sesContent().contains("(session"), "SES content should contain (session");
    assertTrue(result.sesContent().contains("(routes"), "SES content should contain (routes");
  }

  @Test
  void testRoutingFromDsnString() throws IOException {
    String dsnString;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnString = new String(is.readAllBytes(), StandardCharsets.UTF_8);
    }

    RouterSettings overrides = new RouterSettings();
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 2;
    overrides.setRunOptimizer(false);

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnContent(dsnString)
            .designName("string_test.dsn")
            .settings(overrides)
            .computeSes(true)
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isSuccess(), "String-based routing should succeed");
    assertNotNull(result.board(), "Board should be present");
    assertTrue(result.sesBytes().length > 0, "SES bytes should be produced");
  }

  @Test
  void testRoutingWithoutDrcAndWithoutSes() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 2;
    overrides.setRunOptimizer(false);

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .settings(overrides)
            .runDrc(false)
            .computeSes(false)
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isSuccess(), "Routing should succeed");
    assertTrue(result.clearanceViolations().isEmpty(), "Clearance violations should be empty");
    assertEquals(0, result.sesBytes().length, "SES bytes should be empty when disabled");
  }

  @Test
  void testFaultyProgressListenerDoesNotAbortRouting() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 2;
    overrides.setRunOptimizer(false);

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .settings(overrides)
            .progressListener(
                progress -> {
                  throw new RuntimeException("Simulated exception in consumer progress listener");
                })
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isSuccess(), "Routing should succeed despite faulty listener");
    assertNotNull(result.board(), "Board should be present");
  }

  @Test
  void testRequestAndResultEqualsAndHashCode() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    HeadlessRoutingRequest req1 = HeadlessRoutingRequest.of(dsnBytes);
    HeadlessRoutingRequest req2 = HeadlessRoutingRequest.of(dsnBytes.clone());

    assertEquals(req1, req2, "Requests with identical bytes should be equal");
    assertEquals(req1.hashCode(), req2.hashCode(), "Hash codes should match for equal requests");

    HeadlessRoutingResult res1 = HeadlessRoutingResult.failure("error", 100);
    HeadlessRoutingResult res2 = HeadlessRoutingResult.failure("error", 100);

    assertEquals(res1, res2, "Results with identical data should be equal");
    assertEquals(res1.hashCode(), res2.hashCode(), "Hash codes should match for equal results");
  }

  @Test
  void testDefensiveByteArrayImmutability() {
    byte[] input = "(pcb test)".getBytes(StandardCharsets.UTF_8);
    byte[] originalCopy = input.clone();

    HeadlessRoutingRequest request = HeadlessRoutingRequest.of(input);
    input[0] = 'X';
    assertEquals(
        new String(originalCopy, StandardCharsets.UTF_8),
        new String(request.dsnBytes(), StandardCharsets.UTF_8),
        "Mutating caller array must not mutate request");

    byte[] returned = request.dsnBytes();
    returned[0] = 'Y';
    assertEquals(
        new String(originalCopy, StandardCharsets.UTF_8),
        new String(request.dsnBytes(), StandardCharsets.UTF_8),
        "Mutating accessor array must not mutate request");
  }

  @Test
  void testDeterministicRoutingOutput() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 5;
    overrides.setRunOptimizer(false);

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .designName(FIXTURE)
            .settings(overrides)
            .runDrc(true)
            .computeSes(true)
            .build();

    HeadlessRoutingResult first = FreeroutingHeadlessEngine.route(request);
    HeadlessRoutingResult second = FreeroutingHeadlessEngine.route(request);

    assertTrue(first.isSuccess());
    assertTrue(second.isSuccess());
    assertEquals(first.unroutedConnections(), second.unroutedConnections());
    assertEquals(first.clearanceViolations().size(), second.clearanceViolations().size());
    assertEquals(first.sesContent(), second.sesContent());
  }

  @Test
  void testResourceUsageSamplingPopulatesJobMetricsWithoutLeakingMonitorThreads()
      throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    BoardReadResult readResult = DsnReader.readBoard(dsnBytes, null, null, FIXTURE);
    assertTrue(readResult instanceof BoardReadResult.Success);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) readResult).board();

    RouterSettings overrides = new RouterSettings();
    overrides.fanout.enabled = false;
    overrides.autorouter.maxPasses = 1;
    overrides.autorouter.maxItems = 20;
    overrides.optimizer.maxPasses = 1;
    overrides.setRunOptimizer(true);

    SettingsMerger merger = new SettingsMerger(new DefaultSettings(), new ApiSettings(overrides));
    RouterSettings resolved = merger.merge();
    resolved.setLayerCount(board.getLayerCount());

    RoutingJob job = new RoutingJob();
    job.board = board;
    job.routerSettings = resolved;
    job.name = FIXTURE;

    HeadlessRoutingResult result =
        FreeroutingHeadlessEngine.route(job, CancellationToken.none(), null, false, false);

    assertTrue(result.isSuccess(), "Routing should succeed");
    RuntimeTelemetryProvider telemetry = RuntimeTelemetryProvider.get();
    if (telemetry.currentThreadCpuNanos() >= 0L) {
      assertTrue(
          job.resourceUsage.cpuTimeUsed > 0.0f,
          "RoutingJob.resourceUsage.cpuTimeUsed should be > 0 after headless routing");
    }
    assertTrue(
        job.resourceUsage.peakMemoryUsed > 0.0f,
        "RoutingJob.resourceUsage.peakMemoryUsed should be > 0 after headless routing");
    if (telemetry.currentThreadAllocatedBytes() >= 0L) {
      assertTrue(
          job.resourceUsage.maxMemoryUsed > 0.0f,
          "RoutingJob.resourceUsage.maxMemoryUsed should be > 0 after headless routing");
    }

    boolean monitorThreadLeaked =
        Thread.getAllStackTraces().keySet().stream()
            .anyMatch(t -> t.getName().contains("freerouting-job-monitor-" + job.id));
    assertFalse(monitorThreadLeaked, "Headless engine must not spawn leaking monitor threads");
  }

  @Test
  void testSoftCancelSerializesPartialCheckpointOutputWhileHardCancelSkipsIt() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.fanout.enabled = false;
    overrides.autorouter.maxPasses = 5;
    overrides.setRunOptimizer(false);

    // 1. Soft-cancel after the first checkpoint improvement -> must serialize partial SES
    CancellationToken.Controllable softToken = CancellationToken.create();
    HeadlessRoutingRequest softRequest =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .designName(FIXTURE)
            .settings(overrides)
            .cancellationToken(softToken)
            .checkpointListener(checkpoint -> softToken.softCancel())
            .runDrc(true)
            .computeSes(true)
            .build();

    HeadlessRoutingResult softResult = FreeroutingHeadlessEngine.route(softRequest);

    assertTrue(softResult.isCancelled(), "Soft-cancelled result should be marked cancelled");
    assertFalse(softResult.isCompleted(), "Soft-cancelled result should not be marked completed");
    assertNotNull(softResult.board(), "Soft-cancelled result should preserve board");
    assertTrue(
        softResult.sesBytes().length > 0,
        "Soft-cancel must still serialize the best routed checkpoint SES");
    assertTrue(
        softResult.sesContent().contains("(session"),
        "Soft-cancel SES output must contain a valid Specctra session header");

    // 2. Hard-cancel after first progress update -> must abort without SES serialization
    CancellationToken.Controllable hardToken = CancellationToken.create();
    HeadlessRoutingRequest hardRequest =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .designName(FIXTURE)
            .settings(overrides)
            .cancellationToken(hardToken)
            .progressListener(progress -> hardToken.cancel())
            .runDrc(true)
            .computeSes(true)
            .build();

    HeadlessRoutingResult hardResult = FreeroutingHeadlessEngine.route(hardRequest);

    assertTrue(hardResult.isCancelled(), "Hard-cancelled result should be marked cancelled");
    assertEquals(
        0,
        hardResult.sesBytes().length,
        "Hard-cancel must abort immediately without serializing SES");
  }

  @Test
  void testCheckpointListenerFiresOnPassImprovementsWithValidSes() throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    RouterSettings overrides = new RouterSettings();
    overrides.fanout.enabled = false;
    overrides.autorouter.maxPasses = 2;
    overrides.autorouter.maxItems = 30;
    overrides.setRunOptimizer(false);

    List<HeadlessRoutingCheckpoint> checkpoints = new ArrayList<>();

    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .designName(FIXTURE)
            .settings(overrides)
            .checkpointListener(checkpoints::add)
            .runDrc(false)
            .computeSes(true)
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isSuccess(), "Routing should succeed");
    assertFalse(checkpoints.isEmpty(), "Checkpoint listener should fire on pass improvements");

    int prevUnrouted = Integer.MAX_VALUE;
    for (HeadlessRoutingCheckpoint cp : checkpoints) {
      assertTrue(
          cp.unroutedConnections() < prevUnrouted,
          "Each checkpoint should strictly improve unrouted connection count");
      prevUnrouted = cp.unroutedConnections();
      assertNotNull(cp.statistics(), "Checkpoint statistics should be populated");
      assertTrue(cp.sesBytes().length > 0, "Checkpoint SES bytes should be non-empty");
      assertTrue(
          cp.sesContent().contains("(session"),
          "Checkpoint SES content should contain a valid Specctra session header");
    }
  }

  @Test
  void testGranularRoutingScopeRoutesOnlySelectedNetsAndLeavesUnscopedUntouched()
      throws IOException {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    // Inspect board to pick 2 real nets with multiple pins
    BoardReadResult readResult = DsnReader.readBoard(dsnBytes, null, null, FIXTURE);
    assertTrue(readResult instanceof BoardReadResult.Success);
    RoutingBoard inspectionBoard = (RoutingBoard) ((BoardReadResult.Success) readResult).board();

    List<String> selectedNets = new ArrayList<>();
    for (int i = 1;
        i <= inspectionBoard.rules.nets.maxNetNumber() && selectedNets.size() < 2;
        i++) {
      Net net = inspectionBoard.rules.nets.get(i);
      if (net != null && net.getPins().size() >= 2) {
        selectedNets.add(net.name);
      }
    }
    assertEquals(2, selectedNets.size(), "Fixture should have at least 2 multi-pin nets");

    RouterSettings overrides = new RouterSettings();
    overrides.fanout.enabled = false;
    overrides.autorouter.maxPasses = 3;
    overrides.setRunOptimizer(false);

    RoutingScope scope = RoutingScope.forNets(selectedNets);
    HeadlessRoutingRequest request =
        HeadlessRoutingRequest.builder()
            .dsnBytes(dsnBytes)
            .designName(FIXTURE)
            .settings(overrides)
            .routingScope(scope)
            .runDrc(true)
            .computeSes(true)
            .build();

    HeadlessRoutingResult result = FreeroutingHeadlessEngine.route(request);

    assertTrue(result.isSuccess(), "Scoped routing should succeed");
    assertTrue(result.isDrcClean(), "Scoped routing must remain DRC-clean");
    assertNotNull(result.board(), "Result board should be present");

    Set<Integer> scopedNetNumbers = new HashSet<>();
    for (int i = 1; i <= result.board().rules.nets.maxNetNumber(); i++) {
      Net net = result.board().rules.nets.get(i);
      if (net == null) {
        continue;
      }
      if (selectedNets.contains(net.name)) {
        scopedNetNumbers.add(net.netNumber);
        assertFalse(
            net.isIgnoredByAutorouter(), "Scoped net '" + net.name + "' must not be ignored");
      } else {
        assertTrue(net.isIgnoredByAutorouter(), "Unscoped net '" + net.name + "' must be ignored");
      }
    }

    int scopedRouteItems = 0;
    int unscopedRouteItems = 0;
    for (Item item : result.board().getItems()) {
      if ((item instanceof Trace || item instanceof Via) && item.netCount() > 0) {
        boolean inScope = false;
        for (int netNo : item.netNumbers) {
          if (scopedNetNumbers.contains(netNo)) {
            inScope = true;
            break;
          }
        }
        if (inScope) {
          scopedRouteItems++;
        } else {
          unscopedRouteItems++;
        }
      }
    }

    assertTrue(scopedRouteItems > 0, "Scoped nets should have routed traces/vias");
    assertEquals(
        0, unscopedRouteItems, "Unscoped nets must remain untouched with zero routed traces/vias");
  }

  @Test
  void testGranularRoutingScopeByComponentRefIncludesConnectedNets() throws Exception {
    byte[] dsnBytes;
    try (var is = DsnTestFixtures.openResource(FIXTURE)) {
      dsnBytes = is.readAllBytes();
    }

    BoardReadResult readResult = DsnReader.readBoard(dsnBytes, null, null, FIXTURE);
    assertTrue(readResult instanceof BoardReadResult.Success);
    RoutingBoard inspectionBoard = (RoutingBoard) ((BoardReadResult.Success) readResult).board();

    Component targetComp = null;
    Set<Integer> expectedNetNumbers = new HashSet<>();
    for (int i = 1; i <= inspectionBoard.components.count(); i++) {
      Component comp = inspectionBoard.components.get(i);
      if (comp == null || comp.name == null || comp.name.isBlank()) {
        continue;
      }
      Set<Integer> nets = new HashSet<>();
      for (Pin pin : inspectionBoard.getPins()) {
        if (pin.getComponentId() == comp.id) {
          for (int netNo : pin.netNumbers) {
            if (netNo > 0) {
              nets.add(netNo);
            }
          }
        }
      }
      if (!nets.isEmpty() && nets.size() < inspectionBoard.rules.nets.maxNetNumber()) {
        targetComp = comp;
        expectedNetNumbers = nets;
        break;
      }
    }
    assertNotNull(targetComp, "Fixture should have a component with connected nets");

    HeadlessRoutingSession session =
        HeadlessRoutingSession.builder()
            .designBytes(dsnBytes)
            .designName(FIXTURE)
            .routingScope(RoutingScope.forComponents(targetComp.name))
            .prepare();

    for (int i = 1; i <= session.board().rules.nets.maxNetNumber(); i++) {
      Net net = session.board().rules.nets.get(i);
      if (net == null) {
        continue;
      }
      if (expectedNetNumbers.contains(net.netNumber)) {
        assertFalse(
            net.isIgnoredByAutorouter(),
            "Net connected to scoped component '" + targetComp.name + "' must not be ignored");
      } else {
        assertTrue(
            net.isIgnoredByAutorouter(),
            "Net not connected to scoped component '" + targetComp.name + "' must be ignored");
      }
    }
  }
}
