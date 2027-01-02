package app.freerouting.autoroute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.PlacementTestBoard.Pad;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.core.RfGraphPlacementModelLoader;
import app.freerouting.core.RoutingJob;
import app.freerouting.rules.RfBoardSetup;
import app.freerouting.rules.RfGraphPlacementModel;
import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Uses tiny synthetic networks only. */
class RfPlacementNetworksTest {

  @TempDir Path dir;

  static String layoutModel() throws Exception {
    return Path.of(
            RfPlacementNetworksTest.class.getClassLoader().getResource("layout-model").toURI())
        .toString();
  }

  private static double[][] matrix(int rows, int columns, double value) {
    double[][] m = new double[rows][columns];
    for (int i = 0; i < rows; i++) {
      for (int j = 0; j < columns; j++) {
        m[i][j] = value * (((i + j) % 3) - 1);
      }
    }
    return m;
  }

  /** Writes a graph network with two hidden units. */
  static String graphModel(Path dir) throws IOException {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("steps", 2);
    json.put("w_in", matrix(RfGraphPlacementModel.FEATURE_COUNT, 2, 0.2));
    json.put("w_msg", matrix(2, 2, 0.3));
    json.put("w_self", matrix(2, 2, 0.3));
    json.put("w_xy", matrix(2, 2, 0.5));
    json.put("b_xy", new double[] {0.0, 0.1});
    json.put("w_rot", matrix(2, 4, 0.4));
    json.put("b_rot", new double[] {0.0, 0.2, 0.0, 0.0});
    json.put("rot_classes", new double[] {0, 90, 180, 270});
    Files.writeString(dir.resolve("gnn_place_test.json"), new Gson().toJson(json));
    return dir.toString();
  }

  static PlacementTestBoard rfBoard() {
    PlacementTestBoard board = new PlacementTestBoard(30, 20);
    board.netClass = "RF_145MHz_50R";
    board.part("J1", 4, 10, true, new Pad("1", 0, 0, "RF_IN"));
    board.two("C1", 12, 16, false, "RF_IN", "RF_MID");
    board.two("C2", 18, 4, false, "RF_MID", "RF_OUT");
    board.part("J2", 26, 10, true, new Pad("1", 0, 0, "RF_OUT"));
    return board;
  }

  static RoutingJob rfJob(PlacementTestBoard board) {
    RoutingJob job = board.dsnJob(null);
    RfBoardSetup.apply(job.board, false, 20.0, null, false);
    job.routerSettings.rf.surrogateModel = "shortest_chain";
    job.routerSettings.rf.layoutRfScoring = true;
    return job;
  }

  private static void assertRefused(RoutingJob job, String network) {
    Map<String, String> before = PlacementTestBoard.poses(job);
    IllegalStateException e =
        assertThrows(IllegalStateException.class, () -> RfLayoutPlacement.run(job));
    assertTrue(
        e.getMessage()
            .startsWith("Layout placement stopped: the " + network + " network is switched on but"),
        e.getMessage());
    assertEquals(before, PlacementTestBoard.poses(job));
  }

  @Test
  void networkThatCannotBeLoadedStopsPlacement() throws IOException {
    String missing = dir.resolve("missing").toString();
    RoutingJob job = rfBoard().dsnJob(null);
    job.routerSettings.rf.layoutModel = missing;
    assertRefused(job, "v22_layout");

    job = rfBoard().dsnJob(null);
    job.routerSettings.rf.layoutGraphModel = missing;
    assertRefused(job, "v26_2/B");

    Path broken = Files.writeString(dir.resolve("broken.json"), "{\"steps\": 2}");
    job = rfBoard().dsnJob(null);
    job.routerSettings.rf.layoutGraphModel = broken.toString();
    assertRefused(job, "v26_2/B");

    job = rfBoard().dsnJob(null);
    job.routerSettings.rf.layoutRfScoring = true;
    assertRefused(job, "v23_measured");

    job = rfBoard().dsnJob(null);
    job.routerSettings.rf.layoutRfScoring = true;
    job.routerSettings.rf.surrogateModel = missing;
    assertRefused(job, "v23_measured");
  }

  @Test
  void rfScoringWithoutRfChainsStopsPlacement() {
    PlacementTestBoard board = rfBoard();
    board.netClass = "kicad_default";
    assertRefused(rfJob(board), "v23_measured");
  }

  @Test
  void networkWithoutCircuitFollowingStopsPlacement() throws IOException {
    RoutingJob job = rfBoard().dsnJob(null);
    job.routerSettings.rf.layoutCircuitFollow = false;
    job.routerSettings.rf.layoutGraphModel = graphModel(dir);
    assertRefused(job, "v26_2/B");
  }

  @Test
  void graphNetworkSuggestsOnlyHiddenParts() throws IOException {
    RfGraphPlacementModel model = RfGraphPlacementModelLoader.load(Path.of(graphModel(dir)));
    assertEquals(1, model.memberCount());
    List<RfGraphPlacementModel.Node> nodes =
        List.of(
            new RfGraphPlacementModel.Node("connector", 3, 3, false, true, false, 2, 5, 5, 0),
            new RfGraphPlacementModel.Node("resistor", 2, 1, false, false, false, 2, 0, 0, 0));
    RfGraphPlacementModel.Pose[] poses =
        model.predict(
            nodes,
            List.of(new RfGraphPlacementModel.Edge(0, 1, 1.0)),
            new boolean[] {false, true},
            new double[] {0, 0, 40, 30},
            false);
    assertTrue(poses[1] != null);
    assertTrue(poses[1].x() >= 0 && poses[1].x() <= 40);
    assertTrue(poses[1].y() >= 0 && poses[1].y() <= 30);
  }

  @Test
  void networksGiveStartingLayoutsAndSuggestions() throws Exception {
    PlacementTestBoard board = rfBoard();
    RoutingJob job = rfJob(board);
    job.routerSettings.rf.layoutModel = layoutModel();
    job.routerSettings.rf.layoutGraphModel = graphModel(dir);
    RfLayoutPlacement.run(job);
    for (String name : List.of("v22_layout", "v26_2/B")) {
      assertTrue(board.log.stream().anyMatch(l -> l.contains("Placement start '" + name + "'")));
      RfPlacementStats.Row row = job.placementStats.row("Suggestions from " + name);
      assertTrue(row.tried > 1, name);
      assertTrue(row.accepted <= row.tried);
    }
    assertTrue(job.placementStats.row(RfPlacementStats.RF_NET).tried >= 2);
    assertTrue(board.log.stream().anyMatch(l -> l.startsWith("Placement choice:")));
    assertTrue(job.board.getTraces().isEmpty(), "the short routing pass must not leave traces");
  }

  @Test
  void worseSuggestionIsNeverKept() {
    PlacementTestBoard board = new PlacementTestBoard(30, 20);
    board.part("J1", 4, 10, true, new Pad("1", 0, 0, "A"));
    board.two("R1", 15, 10, false, "A", "B");
    board.part("J2", 26, 10, true, new Pad("1", 0, 0, "B"));
    RoutingJob job = board.dsnJob(null);
    RfPlacementModel model = PlacementTestBoard.givenModel(job);
    RfCircuitPlacement.addTerms(model);
    model.room.finish();
    RfPlacementNetworks networks = new RfPlacementNetworks();
    RfPlacementSearch search = new RfPlacementSearch(model, networks);
    networks.sources.add(
        new RfPlacementNetworks.Source() {
          @Override
          public String name() {
            return RfPlacementStats.LAYOUT_NET;
          }

          @Override
          public double[][] layout() {
            return new double[model.parts.size()][];
          }

          @Override
          public void refresh(List<Part> movable, java.util.Random random) {}

          @Override
          public double[] suggestion(Part part) {
            return new double[] {15, -2, 2};
          }
        });
    RfPlacementStats stats = search.improveOnly(3000);
    assertTrue(stats.row(RfPlacementStats.LAYOUT_NET).tried > 0);
    assertEquals(0, stats.row(RfPlacementStats.LAYOUT_NET).accepted);
  }

  @Test
  void scoringPrefersTheShorterChainAndVetoesALostOne() {
    PlacementTestBoard board = rfBoard();
    RoutingJob job = rfJob(board);
    RfPlacementModel model = PlacementTestBoard.givenModel(job);
    model.room.finish();
    RfPlacementNetworks networks = RfPlacementNetworks.load(job);
    RfPlacementStats stats = new RfPlacementStats();
    networks.attach(model, stats);
    RfPlacementProbe probe = new RfPlacementProbe(model, networks, stats, 10, () -> false);
    RfPlacementProbe.Result before = probe.run(false);
    assertFalse(before.chains().isEmpty(), "no chain measured");
    model.setCentre(model.partOf(job.board.components.get("C1")), 11, -10, 0);
    model.setCentre(model.partOf(job.board.components.get("C2")), 19, -10, 0);
    RfPlacementProbe.Result after = probe.run(false);
    RfPlacementProbe.RfGain gain = probe.compare(after, before);
    assertTrue(gain.bonus() > 0);
    assertEquals(1, gain.accepted());
    assertTrue(probe.compare(before, after).bonus() < 0);
    RfPlacementProbe.Result lost = new RfPlacementProbe.Result(0, 0, List.of(), Map.of());
    assertTrue(probe.compare(lost, after).vetoed());
  }
}
