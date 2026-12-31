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

  @Test
  @DisplayName(
      "Recovers the longest open sub-corridor when localized obstacles pinch both sides at opposite ends")
  void recoversLongestOpenSubCorridorAroundLocalizedObstacle() {
    app.freerouting.board.model.structure.Layer[] layers = {
      new app.freerouting.board.model.structure.Layer("F.Cu", true, 0.0)
    };
    app.freerouting.board.model.structure.LayerStructure layerStructure =
        new app.freerouting.board.model.structure.LayerStructure(layers);
    app.freerouting.rules.ClearanceMatrix matrix =
        app.freerouting.rules.ClearanceMatrix.getDefaultInstance(layerStructure, 1_500);
    app.freerouting.rules.BoardRules rules =
        new app.freerouting.rules.BoardRules(layerStructure, matrix);
    app.freerouting.board.state.Communication comm =
        new app.freerouting.board.state.Communication(
            app.freerouting.board.model.structure.Unit.MM,
            10_000,
            new app.freerouting.board.state.Communication.SpecctraParserInfo(
                "\"", null, null, null, null, false),
            new app.freerouting.io.CoordinateTransform(10_000, 0, 0),
            new app.freerouting.board.actions.ItemIdGenerator(),
            new app.freerouting.board.state.BoardObserverAdaptor());
    app.freerouting.board.facade.RoutingBoard board =
        new app.freerouting.board.facade.RoutingBoard(
            new app.freerouting.geometry.planar.IntBox(0, 0, 500_000, 200_000),
            layerStructure,
            new app.freerouting.geometry.planar.PolylineShape[0],
            0,
            rules,
            comm);

    Net target = board.rules.nets.add("TARGET", 1, false);
    Net blocker = board.rules.nets.add("BLOCKER", 1, false);

    // Long straight trace from x=50k to x=450k at y=100k (40 mm long).
    board.insertTrace(
        new Polyline(new IntPoint(50_000, 100_000), new IntPoint(450_000, 100_000)),
        0,
        1_000,
        new int[] {target.netNumber},
        0,
        FixedState.UNFIXED);

    // Localized obstacle pinching the left/top side near the start (x=60k..90k, y=104k).
    board.insertTrace(
        new Polyline(new IntPoint(60_000, 104_000), new IntPoint(90_000, 104_000)),
        0,
        1_000,
        new int[] {blocker.netNumber},
        0,
        FixedState.USER_FIXED);

    // Localized obstacle pinching the right/bottom side near the end (x=410k..440k, y=96k).
    board.insertTrace(
        new Polyline(new IntPoint(410_000, 96_000), new IntPoint(440_000, 96_000)),
        0,
        1_000,
        new int[] {blocker.netNumber},
        0,
        FixedState.USER_FIXED);

    List<TraceCorridorScanner.CandidateCorridor> corridors =
        TraceCorridorScanner.scanCorridors(board, target, 100_000.0, 20_000.0, 40_000.0);

    assertFalse(
        corridors.isEmpty(),
        "Expected scanner to recover an open sub-corridor instead of rejecting the entire segment");
    TraceCorridorScanner.CandidateCorridor recovered = corridors.get(0);
    // Obstacles occupy x=60k..90k (left) and x=410k..440k (right), so either side stays clear for
    // at least 300,000 units (far longer than the 100,000-unit minimum).
    assertTrue(
        recovered.length() >= 300_000.0,
        "Expected longest open sub-corridor (>= 300,000), got " + recovered.length());
    assertTrue(recovered.maxClearDepth() >= 20_000.0);
    assertTrue(
        new Polyline(recovered.startPoint(), recovered.endPoint()).isMultipleOf45Degree(),
        "Recovered sub-corridor must stay octilinear");
  }
}
