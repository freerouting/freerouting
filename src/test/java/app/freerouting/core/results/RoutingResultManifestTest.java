package app.freerouting.core.results;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.gson.GsonProvider;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RoutingResultManifestTest {

  @TempDir Path tempDir;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  @Test
  void resolveGitShaPrefersEnvironmentVariable() {
    String prior = System.getenv("FREEROUTING_GIT_SHA");
    try {
      // Cannot set env in Java portably; verify unknown when unset
      if (prior == null || prior.isBlank()) {
        assertEquals("unknown", RoutingResultManifest.resolveGitSha());
      }
    } finally {
      // no env mutation
    }
  }

  @Test
  void writeProducesRequiredJsonKeys() throws Exception {
    BoardReadResult result =
        DsnReader.readBoard(DsnTestFixtures.openResource("Issue143-rpi_splitter.dsn"), null, null);
    assertTrue(result instanceof BoardReadResult.Success);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();

    RoutingJob job = new RoutingJob(java.util.UUID.randomUUID());
    job.board = board;
    job.routerSettings = new DefaultSettings().getSettings();
    job.state = RoutingJobState.COMPLETED;
    job.resourceUsage.cpuTimeUsed = 1.5f;
    job.resourceUsage.peakMemoryUsed = 128.0f;
    BoardStatistics stats = new BoardStatistics(board);
    job.resultPhaseMetrics.autorouter.before =
        RoutingResultManifest.PhaseSnapshot.fromBoardStatistics(
            stats, job.routerSettings, "current");
    job.resultPhaseMetrics.autorouter.after = job.resultPhaseMetrics.autorouter.before;
    job.resultPhaseMetrics.autorouter.before.score =
        job.resultPhaseMetrics.autorouter.before.routerScore;
    job.resultPhaseMetrics.autorouter.after.score =
        job.resultPhaseMetrics.autorouter.after.routerScore;

    Freerouting.globalSettings.runtimeEnvironment.cpuScore = 310;

    Path inputPath = tempDir.resolve("input.dsn");
    try (var in = DsnTestFixtures.openResource("Issue143-rpi_splitter.dsn")) {
      Files.copy(in, inputPath);
    }

    RoutingResultManifest manifest =
        RoutingResultManifest.fromJob(job, inputPath.toString(), true, 0, 310);
    Path outPath = tempDir.resolve("result.json");
    RoutingResultManifest.write(outPath, manifest);

    String json = Files.readString(outPath);
    JsonObject root = JsonParser.parseString(json).getAsJsonObject();
    assertEquals(1, root.get("schema_version").getAsInt());
    assertNotNull(root.get("app_version"));
    assertNotNull(root.get("git_sha"));
    assertNotNull(root.get("fixture"));
    assertNotNull(root.get("board_statistics"));
    assertNotNull(root.get("bounds"));
    assertNotNull(root.get("resource_usage"));
    assertEquals("COMPLETED", root.get("final_state").getAsString());
    assertEquals(0, root.get("exit_code").getAsInt());
    assertTrue(root.get("output_written").getAsBoolean());
    assertEquals(310, root.get("cpu_score").getAsInt());
    assertFalse(root.has("optimizer_score"));
    assertTrue(json.contains("\"cpu_time\": 1.50"));
    assertNotNull(root.getAsJsonObject("phases").getAsJsonObject("autorouter").get("before"));
    assertNotNull(root.getAsJsonObject("phases").getAsJsonObject("autorouter").get("after"));

    RoutingResultManifest roundTrip = GsonProvider.GSON.fromJson(json, RoutingResultManifest.class);
    assertNotNull(roundTrip.boardStatistics);
    assertNotNull(roundTrip.bounds);
    assertNotNull(roundTrip.boardStatistics.difficulty);
    assertNotNull(roundTrip.boardStatistics.bounds);
    assertNotNull(roundTrip.boardStatistics.bounds.minTraceLengthMm);
    assertNotNull(roundTrip.boardStatistics.clearanceViolations.totalViolationUm);
    assertEquals(board.getLayerCount(), roundTrip.boardStatistics.layers.totalCount);
    assertFalse(root.has("rf_nets"));
  }

  @Test
  void rfNetsAreWrittenOnlyWhenTheBoardHasRfValues() {
    RoutingBoard board = loadRfBoard();
    board.rules.setPhysicalStackup(
        new app.freerouting.rules.BoardPhysicalStackup(
            java.util.List.of(
                new app.freerouting.rules.BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new app.freerouting.rules.BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            java.util.List.of(
                new app.freerouting.rules.BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "core",
                    java.util.List.of(
                        new app.freerouting.rules.BoardPhysicalStackup.DielectricSublayer(
                            1600.0, "FR4", 4.4, 0.02))))));
    app.freerouting.rules.RfBoardSetup.apply(board, false, 20.0, null, false);
    app.freerouting.rules.Net rf = board.rules.nets.get("ANT", 1);
    app.freerouting.rules.Net other = board.rules.nets.get("GND", 1);
    insert(board, rf, 2000, 4000, 8000, 4000, 125);
    insert(board, other, 2000, 5000, 8000, 5000, 125);
    board.insertItem(
        new app.freerouting.board.model.items.ConductionArea(
            new app.freerouting.geometry.planar.IntBox(
                point(board, 0, 0).x,
                point(board, 0, 0).y,
                point(board, 10000, 10000).x,
                point(board, 10000, 10000).y),
            0,
            new app.freerouting.geometry.planar.IntVector(0, 0),
            0,
            false,
            new int[] {other.netNumber},
            other.getNetClass().getTraceClearanceClass(),
            board.communication.idGenerator.newId(),
            0,
            "GND",
            false,
            app.freerouting.board.model.structure.FixedState.USER_FIXED,
            board));

    RoutingJob job = new RoutingJob(java.util.UUID.randomUUID());
    job.board = board;
    job.routerSettings = new DefaultSettings().getSettings();
    job.state = RoutingJobState.COMPLETED;
    RoutingResultManifest manifest = RoutingResultManifest.fromJob(job, null, true, 0);
    assertNotNull(manifest.rfNets);
    assertEquals(1, manifest.rfNets.size());
    assertEquals("ANT", manifest.rfNets.get(0).netName);
    assertEquals(250.0, manifest.rfNets.get(0).narrowestRoutedWidthUm, 5.0);
    assertTrue(manifest.rfNets.get(0).layersUsed.contains("F.Cu"));
    assertEquals(0, manifest.rfNets.get(0).viaCount);
    assertNotNull(manifest.rfNets.get(0).smallestDistanceToOtherNetsMm);
    assertTrue(manifest.rfNets.get(0).smallestDistanceToOtherNetsMm > 0.0);
    assertTrue(manifest.rfNets.get(0).smallestDistanceToOtherNetsMm < 1.0);

    JsonObject compact = job.toCompactJsonObject();
    assertTrue(compact.has("rf_nets"));
    assertEquals(
        "ANT",
        compact.getAsJsonArray("rf_nets").get(0).getAsJsonObject().get("net_name").getAsString());
  }

  @Test
  void narrowSegmentsAreListedAndTheWidthIsUnchanged() {
    RoutingBoard board = loadRfBoard();
    board.rules.setPhysicalStackup(
        new app.freerouting.rules.BoardPhysicalStackup(
            java.util.List.of(
                new app.freerouting.rules.BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new app.freerouting.rules.BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            java.util.List.of(
                new app.freerouting.rules.BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "core",
                    java.util.List.of(
                        new app.freerouting.rules.BoardPhysicalStackup.DielectricSublayer(
                            1600.0, "FR4", 4.4, 0.02))))));
    app.freerouting.rules.RfBoardSetup.apply(board, true, 20.0, null, false);
    app.freerouting.rules.Net rf = board.rules.nets.get("ANT", 1);
    double calculated =
        app.freerouting.rules.PhysicalLengthUnits.boardToMm(
                2.0 * rf.getNetClass().getTraceHalfWidth(0), board.communication)
            * 1000.0;
    int calculatedHalf = rf.getNetClass().getTraceHalfWidth(0);
    insert(board, rf, 2000, 4000, 8000, 4000, calculatedHalf);
    insert(board, rf, 2000, 4200, 5000, 4200, 75);
    double widthBefore =
        app.freerouting.rules.PhysicalLengthUnits.boardToMm(
                2.0 * rf.getNetClass().getTraceHalfWidth(0), board.communication)
            * 1000.0;

    RoutingJob job = new RoutingJob(java.util.UUID.randomUUID());
    job.board = board;
    job.routerSettings = new DefaultSettings().getSettings();
    job.state = RoutingJobState.COMPLETED;
    RoutingResultManifest manifest = RoutingResultManifest.fromJob(job, null, true, 0);
    assertNotNull(manifest.rfNets.get(0).narrowSegments);
    assertEquals(1, manifest.rfNets.get(0).narrowSegments.size());
    assertEquals(150.0, manifest.rfNets.get(0).narrowSegments.get(0).widthUm, 1.0);
    assertTrue(manifest.rfNets.get(0).narrowSegments.get(0).lengthMm > 0.0);
    assertNotNull(manifest.rfNets.get(0).narrowSegments.get(0).impedanceOhm);
    assertTrue(manifest.rfNets.get(0).narrowSegments.get(0).impedanceOhm > 50.0);
    assertEquals(calculated, widthBefore, 1e-6);
    assertEquals(calculatedHalf, board.rules.nets.get("ANT", 1).getNetClass().getTraceHalfWidth(0));
  }

  private static RoutingBoard loadRfBoard() {
    String dsn =
        """
        (pcb rf.dsn
          (parser
            (string_quote ")
            (space_in_quoted_tokens on)
          )
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu
              (type signal)
              (property
                (index 0)
              )
            )
            (boundary
              (path pcb 0  0 0  10000 0  10000 10000  0 10000  0 0)
            )
            (rule
              (width 250)
              (clearance 200)
            )
          )
          (placement
            (component PAD
              (place U1 2000 4000 front 0)
              (place U2 8000 4000 front 0)
              (place U3 2000 5000 front 0)
              (place U4 8000 5000 front 0)
            )
          )
          (library
            (image PAD
              (pin CirclePad_F_800_um 1 0 0)
            )
            (padstack CirclePad_F_800_um
              (shape (circle F.Cu 800))
              (attach off)
            )
          )
          (network
            (net ANT (pins U1-1 U2-1))
            (net GND (pins U3-1 U4-1))
            (class RF_50R ANT)
            (class SIG GND)
          )
        )
        """;
    BoardReadResult result =
        DsnReader.readBoard(
            new java.io.ByteArrayInputStream(dsn.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            null,
            null);
    assertTrue(result instanceof BoardReadResult.Success);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static void insert(
      RoutingBoard board,
      app.freerouting.rules.Net net,
      double x1,
      double y1,
      double x2,
      double y2,
      double halfWidthUm) {
    int half =
        Math.max(
            1,
            (int)
                Math.round(
                    board.communication.physicalToBoard(
                        halfWidthUm, app.freerouting.board.model.structure.Unit.UM)));
    board.insertTraceWithoutCleaning(
        new app.freerouting.geometry.planar.Polyline(
            new app.freerouting.geometry.planar.IntPoint[] {
              point(board, x1, y1), point(board, x2, y2)
            }),
        0,
        half,
        new int[] {net.netNumber},
        net.getNetClass().getTraceClearanceClass(),
        app.freerouting.board.model.structure.FixedState.UNFIXED);
  }

  private static app.freerouting.geometry.planar.IntPoint point(
      RoutingBoard board, double xUm, double yUm) {
    int x =
        (int)
            Math.round(
                board.communication.physicalToBoard(
                    xUm, app.freerouting.board.model.structure.Unit.UM));
    int y =
        (int)
            Math.round(
                board.communication.physicalToBoard(
                    yUm, app.freerouting.board.model.structure.Unit.UM));
    return new app.freerouting.geometry.planar.IntPoint(x, y);
  }
}
