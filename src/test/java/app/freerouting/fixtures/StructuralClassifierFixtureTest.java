package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.signalintegrity.adapter.BasicBoardPhysicsAdapter;
import app.freerouting.board.signalintegrity.structure.StructuralClassifier;
import app.freerouting.board.signalintegrity.structure.StructuralContext;
import app.freerouting.board.signalintegrity.structure.StructuralContext.NetGroupClassification;
import app.freerouting.board.signalintegrity.structure.StructuralContext.PlaneCandidate;
import app.freerouting.board.signalintegrity.structure.StructuralContext.PlaneStatus;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.rules.Net;
import app.freerouting.settings.sources.TestingSettings;
import app.freerouting.util.RuntimeTelemetryProvider;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Real-fixture verification of {@link StructuralClassifier} on a 2-layer pour-free board ({@code
 * Issue508-DAC2020_bm01.dsn}) and 4-layer pour-bearing boards ({@code
 * Fanout-blind-via-plane-garland-4layer.dsn} and {@code Issue1133-sbc_sbc.dsn}).
 */
class StructuralClassifierFixtureTest extends RoutingFixtureTest {

  private static TestingSettings fastBoundedSettings(int maxItems) {
    TestingSettings ts = new TestingSettings();
    ts.setMaxPasses(1);
    ts.setMaxItems(maxItems);
    ts.setOptimizerEnabled(false);
    return ts;
  }

  @Test
  void classifiesTwoLayerPourFreeAndFourLayerPourBearingFixturesDeterministically() {
    RuntimeTelemetryProvider telemetry = RuntimeTelemetryProvider.get();

    // 1. 2-layer pour-free fixture (with warmup pass before timing)
    RoutingJob twoLayer =
        runRoutingJob(getRoutingJob("Issue508-DAC2020_bm01.dsn", fastBoundedSettings(50)));
    BasicBoardPhysicsAdapter twoAdapter = BasicBoardPhysicsAdapter.fromBoard(twoLayer.board);
    StructuralClassifier.analyze(twoLayer.board, twoAdapter.netGroups(), null, false); // warmup
    float beforeHeap2L = telemetry.currentHeapUsageMb();
    StructuralContext ctx2L =
        StructuralClassifier.analyze(twoLayer.board, twoAdapter.netGroups(), null, false);
    float afterHeap2L = telemetry.currentHeapUsageMb();

    assertEquals(2, ctx2L.planesByLayer().length);
    for (PlaneCandidate pc : ctx2L.planesByLayer()) {
      assertEquals(PlaneStatus.NONE, pc.status());
      assertEquals(0, pc.pourCount());
    }
    assertEquals(0, ctx2L.antipadWalls().length);
    assertEquals(
        0, new DesignRulesChecker(twoLayer.board, null).getAllClearanceViolations().size());
    System.out.printf(
        "Tier1 [2L Issue508-DAC2020_bm01]: build=%.3f ms, traces=%d, vias=%d, groups=%d,"
            + " heap=%.1f->%.1f MB%n",
        ctx2L.buildNanos() / 1_000_000.0,
        twoLayer.board.getTraces().size(),
        ctx2L.vias().length,
        ctx2L.netGroups().length,
        beforeHeap2L,
        afterHeap2L);
    for (NetGroupClassification g : ctx2L.netGroups()) {
      String[] names =
          Arrays.stream(g.netNumbers())
              .mapToObj(
                  n -> {
                    Net net = twoLayer.board.rules.nets.get(n);
                    return net != null ? net.name : ("#" + n);
                  })
              .toArray(String[]::new);
      System.out.printf(
          "  group id=%d kind=%s nets=%s meanGap=%.1f cv=%.3f overlap=%.1f skew=%.3f%n",
          g.groupId(),
          g.kind(),
          Arrays.toString(names),
          g.meanGapUnits(),
          g.gapCv(),
          g.totalOverlapUnits(),
          g.lengthSkewRatio());
    }

    // 2. 4-layer pour-bearing fixture with blind vias
    RoutingJob fourLayer =
        runRoutingJob(
            getRoutingJob("Fanout-blind-via-plane-garland-4layer.dsn", fastBoundedSettings(50)));
    BasicBoardPhysicsAdapter fourAdapter = BasicBoardPhysicsAdapter.fromBoard(fourLayer.board);
    StructuralClassifier.analyze(fourLayer.board, fourAdapter.netGroups(), null, false); // warmup
    float beforeHeap4L = telemetry.currentHeapUsageMb();
    StructuralContext ctx4L =
        StructuralClassifier.analyze(fourLayer.board, fourAdapter.netGroups(), null, false);
    StructuralContext ctx4LRepeat =
        StructuralClassifier.analyze(fourLayer.board, fourAdapter.netGroups(), null, false);
    float afterHeap4L = telemetry.currentHeapUsageMb();

    assertEquals(4, ctx4L.planesByLayer().length);
    assertTrue(Arrays.stream(ctx4L.planesByLayer()).anyMatch(pc -> pc.pourCount() > 0));
    assertEquals(ctx4L.vias().length, ctx4LRepeat.vias().length);
    assertEquals(ctx4L.antipadWalls().length, ctx4LRepeat.antipadWalls().length);
    assertEquals(
        0, new DesignRulesChecker(fourLayer.board, null).getAllClearanceViolations().size());
    System.out.printf(
        "Tier1 [4L Fanout-blind-via-plane-garland-4layer]: build=%.3f ms, traces=%d, vias=%d,"
            + " pours=%d, antipadWalls=%d, heap=%.1f->%.1f MB%n",
        ctx4L.buildNanos() / 1_000_000.0,
        fourLayer.board.getTraces().size(),
        ctx4L.vias().length,
        fourLayer.board.getConductionAreas().size(),
        ctx4L.antipadWalls().length,
        beforeHeap4L,
        afterHeap4L);
    for (PlaneCandidate pc : ctx4L.planesByLayer()) {
      System.out.printf(
          "  layer=%d status=%s pours=%d coverage=%.3f traceDensity=%.3f maxIslands=%d"
              + " confidence=%.3f%n",
          pc.layer(),
          pc.status(),
          pc.pourCount(),
          pc.coverageRatio(),
          pc.traceDensity(),
          pc.maxIslandCount(),
          pc.confidence());
    }

    // 3. Fast 4-layer pour-bearing stitching-via board (Issue1161-plane-stitching-via.dsn)
    RoutingJob sbc =
        runRoutingJob(getRoutingJob("Issue1161-plane-stitching-via.dsn", fastBoundedSettings(50)));
    BasicBoardPhysicsAdapter sbcAdapter = BasicBoardPhysicsAdapter.fromBoard(sbc.board);
    StructuralClassifier.analyze(sbc.board, sbcAdapter.netGroups(), null, false); // warmup
    float beforeHeapSbc = telemetry.currentHeapUsageMb();
    StructuralContext ctxSbc =
        StructuralClassifier.analyze(sbc.board, sbcAdapter.netGroups(), null, false);
    float afterHeapSbc = telemetry.currentHeapUsageMb();
    System.out.printf(
        "Tier1 [4L Issue1133-sbc_sbc]: build=%.3f ms, traces=%d, vias=%d, pours=%d,"
            + " antipadWalls=%d, transitions=%d, groups=%d, heap=%.1f->%.1f MB%n",
        ctxSbc.buildNanos() / 1_000_000.0,
        sbc.board.getTraces().size(),
        ctxSbc.vias().length,
        sbc.board.getConductionAreas().size(),
        ctxSbc.antipadWalls().length,
        ctxSbc.layerTransitions().length,
        ctxSbc.netGroups().length,
        beforeHeapSbc,
        afterHeapSbc);
    for (PlaneCandidate pc : ctxSbc.planesByLayer()) {
      System.out.printf(
          "  layer=%d status=%s pours=%d coverage=%.3f traceDensity=%.3f%n",
          pc.layer(), pc.status(), pc.pourCount(), pc.coverageRatio(), pc.traceDensity());
    }
  }
}
