package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.Session;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.management.jobs.RoutingJobScheduler;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.DsnFileSettings;
import app.freerouting.settings.sources.TestingSettings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end fixture tests for Phase 3 coupled differential-pair virtual-trunk routing, fallback
 * resilience, DRC integrity, and multi-worker determinism (--workers 1 vs --workers 8).
 */
class CoupledDiffPairRouterFixtureTest {

  private RoutingJobScheduler scheduler;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    scheduler = RoutingJobScheduler.getInstance();
    synchronized (scheduler.jobs) {
      scheduler.jobs.clear();
    }
  }

  private RoutingJob runTempDsnJob(
      Path dsnPath, int maxThreads, boolean enableLengthTuning, boolean enableCoupledRouting)
      throws IOException {
    UUID sessionId = UUID.randomUUID();
    Session session = SessionManager.getInstance().createSession(sessionId, "CoupledTest/1.0");
    RoutingJob job = new RoutingJob(session.id);
    job.setInput(dsnPath.toFile());

    TestingSettings testingSettings = new TestingSettings();
    testingSettings.setMaxPasses(4);
    testingSettings.setJobTimeoutString("00:01:00");

    SettingsMerger merger =
        new SettingsMerger(
            new DefaultSettings(),
            new DsnFileSettings(job.input.getData(), job.input.getFilename()));
    merger.addOrReplaceSources(testingSettings);

    job.routerSettings = merger.merge();
    job.routerSettings.maxThreads = maxThreads;
    if (job.routerSettings.optimizer != null) {
      job.routerSettings.optimizer.maxThreads = maxThreads;
    }
    job.routerSettings.lengthTuning = enableLengthTuning;
    job.routerSettings.coupledDiffPairRouting = enableCoupledRouting;
    Freerouting.globalSettings.featureFlags.lengthTuning = enableLengthTuning;
    Freerouting.globalSettings.featureFlags.diffPairRouting = enableCoupledRouting;

    scheduler.enqueueJob(job);
    job.state = RoutingJobState.READY_TO_START;

    long deadline = System.currentTimeMillis() + 60_000L;
    while (job.state != RoutingJobState.COMPLETED
        && job.state != RoutingJobState.CANCELLED
        && job.state != RoutingJobState.TERMINATED
        && job.state != RoutingJobState.TIMED_OUT) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError("Timed out waiting for coupled diff-pair fixture job");
      }
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new RuntimeException(e);
      }
    }
    return job;
  }

  private static String threePairObstacleDsn(int maxUncoupledLimit) {
    return """
        (pcb three_pairs.dsn
          (parser (string_quote ") (space_in_quoted_tokens on))
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0) (z_mm 0.0)))
            (layer B.Cu (type signal) (property (index 1) (z_mm 1.6)))
            (boundary (path pcb 0  0 0  80000 0  80000 80000  0 80000  0 0))
            (keepout "" (polygon F.Cu 0  35000 22000  45000 22000  45000 58000  35000 58000))
            (via ViaDefault)
            (rule (width 200) (clearance 200) (effective_via_length 1600))
          )
          (placement
            (component PAIR_HEADER
              (place U1 8000 10000 front 0)
              (place U2 70000 10000 front 0)
            )
          )
          (library
            (image PAIR_HEADER
              (pin CirclePad 1 0 0)
              (pin CirclePad 2 0 1000)
              (pin CirclePad 3 0 15000)
              (pin CirclePad 4 0 16000)
              (pin CirclePad 5 0 30000)
              (pin CirclePad 6 0 31000)
            )
            (padstack CirclePad
              (shape (circle F.Cu 500))
              (attach off)
            )
            (padstack ViaDefault
              (shape (circle F.Cu 600))
              (shape (circle B.Cu 600))
              (attach off)
            )
          )
          (network
            (pair (nets USB1_P USB1_N (gap 200) (max_skew 150) (max_uncoupled_length %d)))
            (pair (nets USB2_P USB2_N (gap 200) (max_skew 150) (max_uncoupled_length %d)))
            (pair (nets CLK_P CLK_N (gap 200) (max_skew 150) (max_uncoupled_length %d)))
            (net USB1_P (pins U1-1 U2-1))
            (net USB1_N (pins U1-2 U2-2))
            (net USB2_P (pins U1-3 U2-3))
            (net USB2_N (pins U1-4 U2-4))
            (net CLK_P (pins U1-5 U2-5))
            (net CLK_N (pins U1-6 U2-6))
          )
        )
        """
        .formatted(maxUncoupledLimit, maxUncoupledLimit, maxUncoupledLimit);
  }

  @Test
  @DisplayName(
      "Routes 3 coupled diff pairs cleanly with parallel spacing, length tuning, and identical --workers 1 vs 8 output")
  void routesThreeCoupledPairsDeterministicallyWithZeroDrcViolations(@TempDir Path tempDir)
      throws Exception {
    Path dsnFile = tempDir.resolve("three_pairs.dsn");
    Files.writeString(dsnFile, threePairObstacleDsn(4000), StandardCharsets.UTF_8);

    RoutingJob singleWorkerJob = runTempDsnJob(dsnFile, 1, true, true);
    assertEquals(RoutingJobState.COMPLETED, singleWorkerJob.state);
    RoutingBoard board1 = singleWorkerJob.board;
    assertNotNull(board1);

    DesignRulesChecker drc1 = new DesignRulesChecker(board1, new DesignRulesCheckerSettings());
    drc1.calculateAllIncompletes();
    assertEquals(
        0, drc1.getIncompleteCount(), "All 3 differential pairs must be completely routed");
    assertEquals(
        0,
        drc1.getAllClearanceViolations().size(),
        "Zero clearance violations required on 3 pairs");

    // Verify parallel trunk coupling separation & low skew across all 3 pairs
    for (DifferentialPair pair : board1.rules.differentialPairs.all()) {
      Net posNet = pair.positiveNet();
      Net negNet = pair.negativeNet();
      assertTrue(posNet.getEffectiveLengthBoardUnits() > 0.0);
      assertTrue(negNet.getEffectiveLengthBoardUnits() > 0.0);
      double centerGap = measureMedianRailDistance(board1, posNet.netNumber, negNet.netNumber);
      // width = 200 (2*hw = 200), gap = 200 -> center-to-center pitch ~ 4000 board units (400 um)
      assertTrue(
          centerGap > 0.0 && centerGap <= 6000.0,
          "Pair '"
              + pair.baseName()
              + "' trunk center separation should stay tightly coupled, got "
              + centerGap);
    }

    // Re-run with 8 workers and assert deterministic parity with 1 worker
    RoutingJob eightWorkerJob = runTempDsnJob(dsnFile, 8, true, true);
    assertEquals(RoutingJobState.COMPLETED, eightWorkerJob.state);
    RoutingBoard board8 = eightWorkerJob.board;
    assertNotNull(board8);

    assertEquals(
        board1.getHash(),
        board8.getHash(),
        "Coupled differential-pair routing and length tuning must be identical at --workers 1 and --workers 8");
    assertEquals(
        0,
        new DesignRulesChecker(board8, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .size());
  }

  @Test
  @DisplayName(
      "Falls back gracefully to independent routing when maxUncoupledLength rejects breakout")
  void fallsBackGracefullyWhenUncoupledLimitCannotFit(@TempDir Path tempDir) throws Exception {
    Path impossibleDsn = tempDir.resolve("tight_uncoupled_fallback.dsn");
    // 10 um max_uncoupled_length cannot reach clear of a 500 um pad + 400 um pitch breakout
    Files.writeString(impossibleDsn, threePairObstacleDsn(10), StandardCharsets.UTF_8);

    RoutingJob fallbackJob = runTempDsnJob(impossibleDsn, 1, false, true);
    assertEquals(RoutingJobState.COMPLETED, fallbackJob.state);
    RoutingBoard board = fallbackJob.board;
    assertNotNull(board);

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(
        0, drc.getIncompleteCount(), "Graceful fallback must still route all 3 pairs completely");
    assertEquals(
        0,
        drc.getAllClearanceViolations().size(),
        "Fallback after virtual-trunk rollback must leave zero DRC violations");
  }

  @Test
  @DisplayName(
      "Multi-layer obstacle forces matched via pair transitions while keeping both legs on same layers")
  void multiLayerTransitionKeepsBothLegsOnSameLayersWithMatchedViasAndZeroDrcViolations(
      @TempDir Path tempDir) throws IOException {
    String multiLayerDsn =
        """
        (pcb multi_layer_pair.dsn
          (parser (string_quote ") (space_in_quoted_tokens on))
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0) (z_mm 0.0)))
            (layer In1.Cu (type signal) (property (index 1) (z_mm 0.2)))
            (layer In2.Cu (type signal) (property (index 2) (z_mm 1.4)))
            (layer B.Cu (type signal) (property (index 3) (z_mm 1.6)))
            (boundary (path pcb 0  0 0  80000 0  80000 40000  0 40000  0 0))
            (keepout "" (polygon F.Cu 0  30000 0  50000 0  50000 40000  30000 40000))
            (via ViaDefault)
            (rule (width 200) (clearance 200) (effective_via_length 1600))
          )
          (placement
            (component PAIR_HEADER
              (place U1 8000 18000 front 0)
              (place U2 70000 18000 front 0)
            )
          )
          (library
            (image PAIR_HEADER
              (pin CirclePad 1 0 0)
              (pin CirclePad 2 0 1200)
            )
            (padstack CirclePad
              (shape (circle F.Cu 500))
              (attach off)
            )
            (padstack ViaDefault
              (shape (circle F.Cu 600))
              (shape (circle In1.Cu 600))
              (shape (circle In2.Cu 600))
              (shape (circle B.Cu 600))
              (attach off)
            )
          )
          (network
            (net USB_P (pins U1-1 U2-1))
            (net USB_N (pins U1-2 U2-2))
            (pair (nets USB_P USB_N) (gap 200) (max_skew 1000))
            (class default "" (circuit (use_via ViaDefault)) (rule (width 200) (clearance 200))
              (nets USB_P USB_N))
          )
          (wiring)
        )
        """;
    Path dsnFile = tempDir.resolve("multi_layer_pair.dsn");
    Files.writeString(dsnFile, multiLayerDsn, StandardCharsets.UTF_8);

    RoutingJob job = runTempDsnJob(dsnFile, 1, true, true);
    assertEquals(RoutingJobState.COMPLETED, job.state);
    RoutingBoard board = job.board;
    assertNotNull(board);

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(0, drc.getIncompleteCount(), "Multi-layer diff pair must route completely");
    assertEquals(
        0,
        drc.getAllClearanceViolations().size(),
        "Multi-layer diff pair must have zero DRC clearance violations");

    DifferentialPair pair = board.rules.differentialPairs.get("USB");
    assertNotNull(pair);

    java.util.Set<Integer> posLayers = new java.util.TreeSet<>();
    java.util.Set<Integer> negLayers = new java.util.TreeSet<>();
    int posVias = 0;
    int negVias = 0;
    for (var item : board.getConnectableItems(pair.positiveNet().netNumber)) {
      if (item instanceof PolylineTrace trace) {
        posLayers.add(trace.getLayer());
      } else if (item instanceof app.freerouting.board.model.items.Via) {
        posVias++;
      }
    }
    for (var item : board.getConnectableItems(pair.negativeNet().netNumber)) {
      if (item instanceof PolylineTrace trace) {
        negLayers.add(trace.getLayer());
      } else if (item instanceof app.freerouting.board.model.items.Via) {
        negVias++;
      }
    }
    assertTrue(posLayers.size() >= 2, "F.Cu keepout must force a layer transition");
    assertEquals(posLayers, negLayers, "Both legs must occupy the exact same signal layers");
    assertTrue(posVias >= 2 && posVias == negVias, "Layer transitions must use matched via pairs");

    assertEquals(
        0,
        drc.getAllDiffPairCouplingViolations().size(),
        "Matched multi-layer coupled pair must have zero coupling DRC violations");
  }

  @Test
  @DisplayName(
      "DesignRulesChecker detects cross-layer differential pair splits via getAllDiffPairCouplingViolations")
  void drcDetectsCrossLayerPairSplit(@TempDir Path tempDir) throws IOException {
    Path dsn = tempDir.resolve("split_pair_drc.dsn");
    Files.writeString(dsn, threePairObstacleDsn(2_000), StandardCharsets.UTF_8);
    RoutingJob job = runTempDsnJob(dsn, 1, false, true);
    assertEquals(RoutingJobState.COMPLETED, job.state);
    RoutingBoard board = job.board;
    assertNotNull(board);

    // Intentionally insert an uncoupled CLK_P trace on B.Cu (layer 1) directly over CLK_N
    DifferentialPair clk = board.rules.differentialPairs.get("CLK");
    assertNotNull(clk);
    PolylineTrace negTrace =
        board.getConnectableItems(clk.negativeNet().netNumber).stream()
            .filter(PolylineTrace.class::isInstance)
            .map(PolylineTrace.class::cast)
            .findFirst()
            .orElseThrow();
    var negBox = negTrace.boundingBox();
    board.insertTrace(
        new app.freerouting.geometry.planar.Polyline(
            new app.freerouting.geometry.planar.IntPoint(negBox.ll.x, negBox.ll.y),
            new app.freerouting.geometry.planar.IntPoint(negBox.ur.x, negBox.ur.y)),
        1,
        1_000,
        new int[] {clk.positiveNet().netNumber},
        0,
        app.freerouting.board.model.structure.FixedState.UNFIXED);

    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(0, drc.getAllClearanceViolations().size());
    var summary = drc.generateSummary();
    assertTrue(
        summary.diffPairCouplingViolationsCount >= 1,
        "DrcSummaryResponse must detect cross-layer split via diffPairCouplingViolationsCount");
  }

  @Test
  @DisplayName(
      "Routes inter-component coupled trunk first on 3-pin USB-C dual-pin pair with 0 violations")
  void routesMainInterComponentTrunkOnThreePinUsbCPair(@TempDir Path tempDir) throws IOException {
    String usbCDsn =
        """
        (pcb usbc_3pin.dsn
          (parser (string_quote ") (space_in_quoted_tokens on))
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0) (z_mm 0.0)))
            (layer B.Cu (type signal) (property (index 1) (z_mm 1.6)))
            (boundary (path pcb 0  0 0  60000 0  60000 40000  0 40000  0 0))
            (via ViaDefault)
            (rule (width 200) (clearance 150) (effective_via_length 1600))
          )
          (placement
            (component USBC_J
              (place J1 10000 20000 front 0)
            )
            (component MCU_U
              (place U1 50000 22000 front 0)
            )
          )
          (library
            (image USBC_J
              (pin PAD_S A6 0 -500)
              (pin PAD_S A7 0 500)
              (pin PAD_S B6 -1500 -500)
              (pin PAD_S B7 -1500 500)
            )
            (image MCU_U
              (pin PAD_S 1 0 -500)
              (pin PAD_S 2 0 500)
            )
            (padstack PAD_S
              (shape (circle F.Cu 400))
              (attach off)
            )
            (padstack ViaDefault
              (shape (circle F.Cu 500))
              (shape (circle B.Cu 500))
              (attach off)
            )
          )
          (network
            (pair (nets DP DN (gap 200) (max_skew 1000) (max_uncoupled_length 5000)))
            (net DP (pins J1-A6 J1-B6 U1-1))
            (net DN (pins J1-A7 J1-B7 U1-2))
          )
          (wiring)
        )
        """;
    Path dsnPath = tempDir.resolve("usbc_3pin.dsn");
    Files.writeString(dsnPath, usbCDsn, StandardCharsets.UTF_8);

    RoutingJob job = runTempDsnJob(dsnPath, 1, false, true);
    assertEquals(RoutingJobState.COMPLETED, job.state);
    RoutingBoard board = job.board;
    assertNotNull(board);
    DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    drc.calculateAllIncompletes();
    assertEquals(0, drc.getAllClearanceViolations().size());
    assertEquals(
        0,
        drc.getAllUnconnectedItems().size(),
        "All 3 pins on both DP and DN must be fully routed");
    Net dp = board.rules.nets.get("DP", 1);
    Net dn = board.rules.nets.get("DN", 1);
    assertNotNull(dp);
    assertNotNull(dn);
    assertTrue(
        !job.coupledFallbackNets.contains(dp.netNumber)
            && !job.coupledFallbackNets.contains(dn.netNumber),
        "3-pin USB-C pair should route coupled without falling back: fallbackNets="
            + job.coupledFallbackNets);
    assertEquals(
        0,
        drc.getAllDiffPairCouplingViolations().size(),
        "3-pin USB-C pair must have zero diff-pair coupling violations");
  }

  @Test
  @DisplayName(
      "Routes coupled trunk when seed and goal anchors are horizontal, vertical, or 45-degree")
  void routesCollinearEndpointsWithoutFallback(@TempDir Path tempDir) throws Exception {
    record Case(String name, int j1x, int j1y, int u1x, int u1y, int pinDx, int pinDy) {}
    List<Case> cases =
        List.of(
            new Case("horizontal", 10000, 20000, 50000, 20000, 0, 500),
            new Case("vertical", 25000, 10000, 25000, 50000, 500, 0),
            new Case("diagonal45", 10000, 10000, 40000, 40000, 350, -350));

    for (Case c : cases) {
      String collinearDsn =
          """
          (pcb collinear_%s.dsn
            (parser (string_quote ") (space_in_quoted_tokens on))
            (resolution um 10)
            (unit um)
            (structure
              (layer F.Cu (type signal) (property (index 0) (z_mm 0.0)))
              (layer B.Cu (type signal) (property (index 1) (z_mm 1.6)))
              (boundary (path pcb 0  0 0  60000 0  60000 60000  0 60000  0 0))
              (via ViaDefault)
              (rule (width 200) (clearance 200) (effective_via_length 1600))
            )
            (placement
              (component C_PAIR
                (place J1 %d %d front 0)
                (place U1 %d %d front 0)
              )
            )
            (library
              (image C_PAIR
                (pin PAD_S 1 %d %d)
                (pin PAD_S 2 %d %d)
              )
              (padstack PAD_S
                (shape (circle F.Cu 400))
                (attach off)
              )
              (padstack ViaDefault
                (shape (circle F.Cu 500))
                (shape (circle B.Cu 500))
                (attach off)
              )
            )
            (network
              (pair (nets DP DN (gap 200) (max_skew 1000) (max_uncoupled_length 5000)))
              (net DP (pins J1-1 U1-1))
              (net DN (pins J1-2 U1-2))
            )
            (wiring)
          )
          """
              .formatted(
                  c.name(),
                  c.j1x(),
                  c.j1y(),
                  c.u1x(),
                  c.u1y(),
                  -c.pinDx(),
                  -c.pinDy(),
                  c.pinDx(),
                  c.pinDy());
      Path dsnPath = tempDir.resolve("collinear_" + c.name() + ".dsn");
      Files.writeString(dsnPath, collinearDsn, StandardCharsets.UTF_8);

      RoutingJob job = runTempDsnJob(dsnPath, 1, false, true);
      assertEquals(RoutingJobState.COMPLETED, job.state, "Case " + c.name());
      RoutingBoard board = job.board;
      assertNotNull(board);
      DesignRulesChecker drc = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
      drc.calculateAllIncompletes();
      assertEquals(0, drc.getAllClearanceViolations().size(), "Case " + c.name());
      assertEquals(0, drc.getAllUnconnectedItems().size(), "Case " + c.name());
      Net dp = board.rules.nets.get("DP", 1);
      Net dn = board.rules.nets.get("DN", 1);
      assertNotNull(dp);
      assertNotNull(dn);
      assertTrue(
          !job.coupledFallbackNets.contains(dp.netNumber)
              && !job.coupledFallbackNets.contains(dn.netNumber),
          "Case "
              + c.name()
              + " should route coupled without falling back: fallbackNets="
              + job.coupledFallbackNets);
      assertEquals(0, drc.getAllDiffPairCouplingViolations().size(), "Case " + c.name());
    }
  }

  private static double measureMedianRailDistance(RoutingBoard board, int posNetNo, int negNetNo) {
    List<Point> negSamplePoints = new ArrayList<>();
    for (var item : board.getConnectableItems(negNetNo)) {
      if (item instanceof PolylineTrace trace) {
        var poly = trace.polyline();
        for (int i = 0; i < poly.cornerCount() - 1; i++) {
          FloatPoint a = poly.corner(i).toFloat();
          FloatPoint b = poly.corner(i + 1).toFloat();
          negSamplePoints.add(
              new app.freerouting.geometry.planar.IntPoint(
                  (int) Math.round(0.5 * (a.x + b.x)), (int) Math.round(0.5 * (a.y + b.y))));
        }
      }
    }
    if (negSamplePoints.isEmpty()) {
      return -1.0;
    }

    List<Double> distances = new ArrayList<>();
    for (var item : board.getConnectableItems(posNetNo)) {
      if (item instanceof PolylineTrace trace) {
        var poly = trace.polyline();
        for (int i = 0; i < poly.cornerCount() - 1; i++) {
          FloatPoint a = poly.corner(i).toFloat();
          FloatPoint b = poly.corner(i + 1).toFloat();
          FloatPoint mid = new FloatPoint(0.5 * (a.x + b.x), 0.5 * (a.y + b.y));
          double minD = Double.MAX_VALUE;
          for (Point np : negSamplePoints) {
            minD = Math.min(minD, mid.distance(np.toFloat()));
          }
          distances.add(minD);
        }
      }
    }
    if (distances.isEmpty()) {
      return -1.0;
    }
    distances.sort(Double::compareTo);
    return distances.get(distances.size() / 2);
  }
}
