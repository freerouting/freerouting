package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.PlacementTestBoard.Pad;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.core.RoutingJob;
import app.freerouting.settings.PlacementEffort;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

/** Guards that iterative placement and its networks really run. */
class RfPlacementProofTest {

  private static final List<String> NETWORKS =
      List.of(RfPlacementStats.LAYOUT_NET, RfPlacementStats.GRAPH_NET, RfPlacementStats.RF_NET);

  @TempDir Path dir;

  private static void verify(RfPlacementStats stats, List<String> networks) {
    assertNotNull(stats, "placement did not run");
    assertTrue(stats.triedChanges() > 0, "no change was tried after the first layout");
    assertTrue(stats.row(RfPlacementStats.TURNS).tried > 0, "no turn was tried");
    for (String network : networks) {
      assertTrue(stats.networkCalls.getOrDefault(network, 0L) > 0, network + " was never called");
      assertTrue(stats.row(network).tried > 0, network + " was never tried");
    }
    assertTrue(
        stats.finalScore <= stats.firstScore + 1.0e-6, "the final layout is worse than the first");
  }

  private RoutingJob withNetworks(PlacementEffort effort) throws Exception {
    RoutingJob job = RfPlacementNetworksTest.rfJob(RfPlacementNetworksTest.rfBoard());
    job.routerSettings.rf.layoutModel = RfPlacementNetworksTest.layoutModel();
    job.routerSettings.rf.layoutGraphModel = RfPlacementNetworksTest.graphModel(dir);
    job.routerSettings.rf.layoutEffort = effort;
    RfLayoutPlacement.run(job);
    return job;
  }

  @Test
  void placementTriesChangesCallsEveryNetworkAndImproves() throws Exception {
    for (PlacementEffort effort : List.of(PlacementEffort.FAST, PlacementEffort.NORMAL)) {
      RfPlacementStats stats = withNetworks(effort).placementStats;
      verify(stats, NETWORKS);
      assertEquals("first layout", stats.curve.get(0).phase());
      assertEquals("final", stats.curve.get(stats.curve.size() - 1).phase());
      assertTrue(stats.curve.size() > 3);
      assertEquals(PlacementEffort.FAST == effort ? 4000 : 50000, stats.steps);
    }
  }

  @Test
  void networksOnAndOffUseTheSameNumberOfSteps() throws Exception {
    RoutingJob off = RfPlacementNetworksTest.rfBoard().dsnJob(null);
    RfLayoutPlacement.run(off);
    verify(off.placementStats, List.of());
    assertTrue(off.placementStats.networkCalls.isEmpty());
    assertEquals(off.placementStats.steps, withNetworks(PlacementEffort.FAST).placementStats.steps);
  }

  @Test
  void guardFailsForEachMissingProof() {
    assertThrows(AssertionFailedError.class, () -> verify(new RfPlacementStats(), List.of()));
    RfPlacementStats stats = new RfPlacementStats();
    stats.row(RfPlacementStats.MOVES).tried = 1;
    assertThrows(AssertionFailedError.class, () -> verify(stats, List.of()));
    stats.row(RfPlacementStats.TURNS).tried = 1;
    verify(stats, List.of());
    stats.networkCalls.put(RfPlacementStats.LAYOUT_NET, 0L);
    assertThrows(
        AssertionFailedError.class, () -> verify(stats, List.of(RfPlacementStats.LAYOUT_NET)));
    stats.firstScore = 10;
    stats.finalScore = 11;
    assertThrows(AssertionFailedError.class, () -> verify(stats, List.of()));
  }

  @Test
  void findsTheKnownBestLayoutThatNeedsAMoveAndATurn() {
    // R1 starts flat in a corner. The best place is upright on the line between J1 and J2.
    PlacementTestBoard board = new PlacementTestBoard(30, 30);
    board.part("J1", 15, 5, true, new Pad("1", 0, 0, "A"));
    board.part("J2", 15, 25, true, new Pad("1", 0, 0, "B"));
    board.part("R1", 4, 26, false, new Pad("1", -2, 0, "A"), new Pad("2", 2, 0, "B"));
    // R2 is already in the right place and only needs a quarter turn.
    board.part("J3", 25, 5, true, new Pad("1", 0, 0, "C"));
    board.part("J4", 25, 25, true, new Pad("1", 0, 0, "D"));
    board.part("R2", 25, 15, false, new Pad("1", -2, 0, "C"), new Pad("2", 2, 0, "D"));
    RoutingJob job = board.dsnJob(null);
    RfPlacementModel model = PlacementTestBoard.givenModel(job);
    RfCircuitPlacement.addTerms(model);
    model.room.finish();
    RfPlacementStats stats =
        new RfPlacementSearch(model, new RfPlacementNetworks()).improveOnly(20_000);
    verify(stats, List.of());
    Part part = model.partOf(job.board.components.get("R1"));
    assertEquals(15.0, part.centreX(), 0.5);
    assertTrue(part.centreY() < -5 && part.centreY() > -25);
    // Pad 1 must point up toward J1.
    assertTrue(part.padAtY(part.pads.get(0)) > part.padAtY(part.pads.get(1)) + 3.9);
    Part second = model.partOf(job.board.components.get("R2"));
    assertEquals(25.0, second.centreX(), 0.5);
    assertTrue(second.padAtY(second.pads.get(0)) > second.padAtY(second.pads.get(1)) + 3.9);
    // Twice 20 mm between the connectors minus the 4 mm spanned by each resistor.
    assertEquals(32.0, stats.finalScore, 0.3);
    assertTrue(stats.row(RfPlacementStats.MOVES).kept > 0);
    assertTrue(stats.row(RfPlacementStats.TURNS).kept > 0);
    assertTrue(model.legal(part));
  }
}
