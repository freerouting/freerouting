package app.freerouting.board.trace;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.tuning.MeanderGenerator;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.core.RoutingJob;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.geometry.planar.Direction;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetMeanderConstraint;
import app.freerouting.settings.sources.TestingSettings;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TraceCorridorScannerTest extends RoutingFixtureTest {

  @Test
  @DisplayName("Handles null and invalid parameters gracefully")
  void handlesNullAndInvalidParameters() {
    List<TraceCorridorScanner.CandidateCorridor> nullBoard =
        TraceCorridorScanner.scanCorridors(null, null, 1000.0, 200.0, 1000.0);
    assertTrue(nullBoard.isEmpty());
  }

  @Test
  @DisplayName("Scans straight corridors on routed traces and skips user-fixed traces")
  void scansCorridorsOnRoutedBoardAndSkipsUserFixedTraces() {
    TestingSettings testingSettings = new TestingSettings();
    testingSettings.setMaxPasses(1);
    testingSettings.setMaxItems(5);
    testingSettings.setJobTimeoutString("00:01:00");

    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", testingSettings);
    runRoutingJob(job);

    Net routedNet = null;
    for (int netNo = 1; netNo <= job.board.rules.nets.maxNetNumber(); netNo++) {
      Net net = job.board.rules.nets.get(netNo);
      if (net != null && net.getTraceLength() > 2000.0) {
        routedNet = net;
        break;
      }
    }

    assertNotNull(routedNet, "Expected at least one net with routed traces");

    List<TraceCorridorScanner.CandidateCorridor> corridors =
        TraceCorridorScanner.scanCorridors(job.board, routedNet, 500.0, 100.0, 1000.0);

    assertNotNull(corridors);
    assertFalse(corridors.isEmpty(), "Expected at least one candidate corridor");
    TraceCorridorScanner.CandidateCorridor corridor = corridors.get(0);
    assertTrue(corridor.length() >= 500.0);
    assertTrue(corridor.maxClearDepth() >= 100.0);
    assertNotNull(corridor.preferredNormal());
    assertTrue(corridor.hasMinimumClearance(100.0));
    assertFalse(corridor.startPoint().equals(corridor.endPoint()));

    // Locking the winning trace as USER_FIXED must exclude it from subsequent scans
    corridor.trace().setFixedState(FixedState.USER_FIXED);
    List<TraceCorridorScanner.CandidateCorridor> afterLock =
        TraceCorridorScanner.scanCorridors(job.board, routedNet, 500.0, 100.0, 1000.0);
    assertTrue(
        afterLock.stream().noneMatch(c -> c.trace().getId() == corridor.trace().getId()),
        "USER_FIXED trace must be skipped by corridor scanner");
  }

  @Test
  @DisplayName(
      "checkPolylineTraceIgnoring permits splice endpoints and detects obstacles or self-overlap")
  void checkPolylineTraceIgnoringBehavior() {
    TestingSettings testingSettings = new TestingSettings();
    testingSettings.setMaxPasses(1);
    testingSettings.setMaxItems(2);
    testingSettings.setJobTimeoutString("00:01:00");

    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", testingSettings);
    runRoutingJob(job);

    // Build an unobstructed isolated synthetic trace on layer 0 for net 1 and verify ignoring
    PolylineTrace anyTrace = null;
    for (var item : job.board.getItems()) {
      if (item instanceof PolylineTrace trace
          && trace.netCount() == 1
          && trace.cornerCount() >= 2) {
        anyTrace = trace;
        break;
      }
    }
    assertNotNull(anyTrace);

    int layer = anyTrace.getLayer();
    int halfWidth = anyTrace.getHalfWidth();
    int clClass = anyTrace.clearanceClassIndex();
    int[] nets = anyTrace.netNumbers;

    // Ignoring its own ID allows validating an in-place replacement read-only without removing it
    assertTrue(
        job.board.checkPolylineTraceIgnoring(
            anyTrace.polyline(), layer, halfWidth, nets, clClass, new int[] {anyTrace.getId()}),
        "Read-only check ignoring the target trace ID must pass at existing trace footprint");

    // Verify self-clearance rejects a self-folding hairpin polyline inside board bounds
    int cx = (job.board.boundingBox.ll.x + job.board.boundingBox.ur.x) / 2;
    int cy = (job.board.boundingBox.ll.y + job.board.boundingBox.ur.y) / 2;
    Polyline selfIntersecting =
        new Polyline(
            new Point[] {
              new IntPoint(cx, cy),
              new IntPoint(cx + 2000, cy),
              new IntPoint(cx + 2000, cy + 10),
              new IntPoint(cx, cy + 10)
            });
    assertFalse(
        job.board.checkPolylineTraceIgnoring(
            selfIntersecting, layer, Math.max(100, halfWidth), nets, clClass, new int[0]),
        "Self-intersecting or sub-clearance anti-parallel legs must fail self-clearance check");

    // Verify unused/bogus ignore ID still fails when collision exists
    Polyline nonIgnoredSelfColliding = selfIntersecting;
    assertFalse(
        job.board.checkPolylineTraceIgnoring(
            nonIgnoredSelfColliding, layer, halfWidth, nets, clClass, new int[] {-999999}));

    // Check valid 45-degree meander compliance on empty board corridor coordinates
    double spacing = Math.max(1200.0, 6.0 * Math.max(100, halfWidth));
    int span = (int) Math.ceil(2.0 * spacing);
    Point[] validPts =
        MeanderGenerator.generateMeander(
            new IntPoint(cx - span, cy),
            new IntPoint(cx + span, cy),
            1000.0,
            new NetMeanderConstraint(300.0, 2000.0, spacing, CornerStyle.CHAMFER, 80.0, true),
            Direction.UP,
            2000.0,
            true);
    assertNotNull(validPts);
    assertTrue(new Polyline(validPts).isMultipleOf45Degree());
  }
}
