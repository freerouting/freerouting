package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.HoleSpacing;
import app.freerouting.rules.ViaKind;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BuriedViaRoutingTest extends RoutingFixtureTest {

  private static TestingSettings boundedRouting(boolean buriedViasAllowed, int maxThreads) {
    TestingSettings settings = new TestingSettings();
    settings.setJobTimeoutString("00:01:00");
    settings.setMaxPasses(10);
    settings.setMaxItems(50);
    settings.setFanoutEnabled(false);
    settings.setRouterEnabled(true);
    settings.setOptimizerEnabled(true);
    settings.getSettings().setMaxThreads(maxThreads);
    settings.setBuriedViasAllowed(buriedViasAllowed);
    return settings;
  }

  @Test
  void routesInnerLayerConnectionUsingBuriedViaWhenOuterLayersAreKeepoutBlocked() {
    RoutingJob job = getRoutingJob("Buried-via-4layer.dsn", boundedRouting(true, 4));
    runRoutingJob(job);

    assertEquals(RoutingJobState.COMPLETED, job.state);
    BoardStatistics stats = new BoardStatistics(job.board, true);
    assertEquals(0, stats.connections.incompleteCount);
    assertTrue(
        stats.vias.buriedCount != null && stats.vias.buriedCount >= 1,
        "Expected at least one buried via when F.Cu and B.Cu have via_keepout");
    assertEquals(0, stats.vias.throughHoleCount);

    for (Via via : job.board.getVias()) {
      assertEquals(
          ViaKind.BURIED,
          ViaKind.classify(via.firstLayer(), via.lastLayer(), job.board.getLayerCount()));
    }
    DesignRulesChecker drc = new DesignRulesChecker(job.board, null);
    assertTrue(
        drc.getAllClearanceViolations().isEmpty(),
        "Buried-via route must have 0 authoritative DRC violations");
  }

  @Test
  void placesZeroBuriedViasWhenBuriedViasAllowedIsFalse() {
    RoutingJob job = getRoutingJob("Buried-via-4layer.dsn", boundedRouting(false, 1));
    runRoutingJob(job);

    BoardStatistics stats = new BoardStatistics(job.board, false);
    assertEquals(0, stats.vias.buriedCount);
  }

  @Test
  void holeSpacingAllowsDisjointStackedBuriedViasAndEnforcesBoundaryTouchingVias() {
    String dsn =
        """
        (pcb six-layer-buried-stack
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal))
            (layer In1.Cu (type signal))
            (layer In2.Cu (type signal))
            (layer In3.Cu (type signal))
            (layer In4.Cu (type signal))
            (layer B.Cu (type signal))
            (boundary (rect pcb 0 0 10000 10000))
            (via V12 V34 V23)
            (rule (width 200) (clearance 200)))
          (placement
            (component C1 (place C1 2000 5000 front 0)))
          (library
            (image C1 (pin P1 1 0 0))
            (padstack P1 (shape (circle In1.Cu 400)) (attach off))
            (padstack V12 (shape (circle In1.Cu 400)) (shape (circle In2.Cu 400)) (attach off))
            (padstack V34 (shape (circle In3.Cu 400)) (shape (circle In4.Cu 400)) (attach off))
            (padstack V23 (shape (circle In2.Cu 400)) (shape (circle In3.Cu 400)) (attach off)))
          (network (net N1 (pins C1-1))))
        """;
    BoardReadResult read =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertInstanceOf(BoardReadResult.Success.class, read);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) read).board();
    board.rules.setMinHoleToHole(2500);

    Padstack lowerBuried = board.library.padstacks.get("V12");
    lowerBuried.setExplicitDrillRadius(500.0);
    Padstack disjointUpperBuried = board.library.padstacks.get("V34");
    disjointUpperBuried.setExplicitDrillRadius(500.0);
    Padstack touchingBuried = board.library.padstacks.get("V23");
    touchingBuried.setExplicitDrillRadius(500.0);

    IntPoint center = new IntPoint(50000, 50000);
    board.insertVia(lowerBuried, center, new int[] {1}, 1, FixedState.UNFIXED, false);

    // Disjoint [3, 4] at identical (x, y) is permitted
    assertTrue(HoleSpacing.clear(board, disjointUpperBuried, center));
    // Boundary-touching [2, 3] at identical (x, y) violates minHoleToHole
    assertFalse(HoleSpacing.clear(board, touchingBuried, center));
  }
}
