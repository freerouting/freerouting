package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.optimize.ViaOptimizer;
import app.freerouting.core.BoardSettingsApplier;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.Session;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.SesImportSummary;
import app.freerouting.io.specctra.SesReader;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.rules.HoleSpacing;
import app.freerouting.rules.ViaKind;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.DsnFileSettings;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlindViaRoutingTest extends RoutingFixtureTest {

  private static TestingSettings boundedRouting(boolean blindViasAllowed, int maxThreads) {
    TestingSettings settings = new TestingSettings();
    settings.setJobTimeoutString("00:01:00");
    settings.setMaxPasses(10);
    settings.setMaxItems(50);
    settings.setFanoutEnabled(false);
    settings.setRouterEnabled(true);
    settings.setOptimizerEnabled(true);
    settings.getSettings().setMaxThreads(maxThreads);
    settings.setBlindViasAllowed(blindViasAllowed);
    return settings;
  }

  private RoutingJob createJobFromDsnString(
      String dsn, TestingSettings testingSettings, Path dsnPath) throws Exception {
    Files.writeString(dsnPath, dsn, StandardCharsets.UTF_8);
    Session session =
        SessionManager.getInstance()
            .createSession(UUID.randomUUID(), "Freerouting/" + Freerouting.VERSION_NUMBER_STRING);
    RoutingJob job = new RoutingJob(session.id);
    job.setInput(dsnPath.toFile());
    SettingsMerger merger =
        new SettingsMerger(
            new DefaultSettings(),
            new DsnFileSettings(job.input.getData(), job.input.getFilename()));
    merger.addOrReplaceSources(testingSettings);
    job.routerSettings = merger.merge();
    return job;
  }

  @Test
  void routesTopBlindViaWhenOppositeOuterLayerHasKeepout() {
    RoutingJob job = getRoutingJob("Blind-via-4layer.dsn", boundedRouting(true, 4));
    runRoutingJob(job);

    assertEquals(RoutingJobState.COMPLETED, job.state);
    BoardStatistics stats = new BoardStatistics(job.board, true, true);
    assertEquals(0, stats.connections.incompleteCount);
    assertTrue(
        stats.vias.blindCount != null && stats.vias.blindCount >= 1,
        "Expected at least one blind via when B.Cu has via_keepout");
    assertEquals(0, stats.vias.throughHoleCount);

    for (Via via : job.board.getVias()) {
      assertEquals(
          ViaKind.BLIND,
          ViaKind.classify(via.firstLayer(), via.lastLayer(), job.board.getLayerCount()));
    }
    DesignRulesChecker drc = new DesignRulesChecker(job.board, null);
    assertTrue(
        drc.getAllClearanceViolations().isEmpty(),
        "Blind-via route must have 0 authoritative DRC violations");
  }

  @Test
  void placesZeroBlindViasWhenBlindViasAllowedIsFalse() {
    RoutingJob job = getRoutingJob("Blind-via-4layer.dsn", boundedRouting(false, 1));
    runRoutingJob(job);

    BoardStatistics stats = new BoardStatistics(job.board, false, true);
    assertEquals(0, stats.vias.blindCount);
  }

  @Test
  void costOrderingPrefersThroughHoleOrBlindDeterministically(@TempDir Path tempDir)
      throws Exception {
    String dsn =
        """
        (pcb four-layer-blind-cost
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal))
            (layer In1.Cu (type signal))
            (layer In2.Cu (type signal))
            (layer B.Cu (type signal))
            (boundary (rect pcb 0 0 20000 10000))
            (via VTH V01)
            (rule (width 200) (clearance 200)))
          (placement
            (component C1 (place C1 4000 5000 front 0))
            (component C2 (place C2 16000 5000 front 0)))
          (library
            (image C1 (pin P1 1 0 0))
            (image C2 (pin P2 1 0 0))
            (padstack P1 (shape (circle F.Cu 1000)) (attach off))
            (padstack P2 (shape (circle In1.Cu 1000)) (attach off))
            (padstack VTH (shape (circle F.Cu 600)) (shape (circle In1.Cu 600))
              (shape (circle In2.Cu 600)) (shape (circle B.Cu 600)) (attach off))
            (padstack V01 (shape (circle F.Cu 400)) (shape (circle In1.Cu 400)) (attach off)))
          (network (net SIG1 (pins C1-1 C2-1))))
        """;

    TestingSettings preferThrough = boundedRouting(true, 1);
    preferThrough.setViaCosts(50);
    preferThrough.setBlindViaCosts(65);
    RoutingJob throughJob =
        createJobFromDsnString(dsn, preferThrough, tempDir.resolve("prefer-through.dsn"));
    runRoutingJob(throughJob);
    BoardStatistics throughStats = new BoardStatistics(throughJob.board, true, true);
    assertEquals(0, throughStats.connections.incompleteCount);
    assertTrue(throughStats.vias.throughHoleCount >= 1);
    assertEquals(0, throughStats.vias.blindCount);

    TestingSettings preferBlind = boundedRouting(true, 1);
    preferBlind.setViaCosts(50);
    preferBlind.setBlindViaCosts(30);
    RoutingJob blindJob =
        createJobFromDsnString(dsn, preferBlind, tempDir.resolve("prefer-blind.dsn"));
    runRoutingJob(blindJob);
    BoardStatistics blindStats = new BoardStatistics(blindJob.board, true, true);
    assertEquals(0, blindStats.connections.incompleteCount);
    assertTrue(blindStats.vias.blindCount >= 1);
    assertEquals(0, blindStats.vias.throughHoleCount);
  }

  @Test
  void holeSpacingAllowsDisjointTopAndBottomBlindViasAndEnforcesTouchingSpans() {
    String dsn =
        """
        (pcb four-layer-blind-stack
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal))
            (layer In1.Cu (type signal))
            (layer In2.Cu (type signal))
            (layer B.Cu (type signal))
            (boundary (rect pcb 0 0 10000 10000))
            (via V01 V23 V12)
            (rule (width 200) (clearance 200)))
          (placement
            (component C1 (place C1 2000 5000 front 0)))
          (library
            (image C1 (pin P1 1 0 0))
            (padstack P1 (shape (circle F.Cu 400)) (attach off))
            (padstack V01 (shape (circle F.Cu 400)) (shape (circle In1.Cu 400)) (attach off))
            (padstack V23 (shape (circle In2.Cu 400)) (shape (circle B.Cu 400)) (attach off))
            (padstack V12 (shape (circle In1.Cu 400)) (shape (circle In2.Cu 400)) (attach off)))
          (network (net N1 (pins C1-1))))
        """;
    BoardReadResult read =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertInstanceOf(BoardReadResult.Success.class, read);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) read).board();
    board.rules.setMinHoleToHole(2500);

    Padstack topBlind = board.library.padstacks.get("V01");
    topBlind.setExplicitDrillRadius(500.0);
    Padstack bottomBlind = board.library.padstacks.get("V23");
    bottomBlind.setExplicitDrillRadius(500.0);
    Padstack touchingBuried = board.library.padstacks.get("V12");
    touchingBuried.setExplicitDrillRadius(500.0);

    IntPoint center = new IntPoint(50000, 50000);
    board.insertVia(topBlind, center, new int[] {1}, 1, FixedState.UNFIXED, false);

    // Disjoint bottom blind [2, 3] at identical (x, y) is permitted
    assertTrue(HoleSpacing.clear(board, bottomBlind, center));
    // Boundary-touching buried [1, 2] at identical (x, y) violates minHoleToHole
    assertFalse(HoleSpacing.clear(board, touchingBuried, center));
  }

  @Test
  void autoGeneratedBlindPadstackRoundTripsThroughSesExportAndImport(@TempDir Path tempDir)
      throws Exception {
    String dsn =
        """
        (pcb four-layer-blind-synth
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal))
            (layer In1.Cu (type signal))
            (layer In2.Cu (type signal))
            (layer B.Cu (type signal))
            (boundary (rect pcb 0 0 20000 10000))
            (via VTH)
            (rule (width 200) (clearance 200)))
          (placement
            (component C1 (place C1 4000 5000 front 0))
            (component C2 (place C2 16000 5000 front 0)))
          (library
            (image C1 (pin P1 1 0 0))
            (image C2 (pin P2 1 0 0))
            (padstack P1 (shape (circle F.Cu 1000)) (attach off))
            (padstack P2 (shape (circle In1.Cu 1000)) (attach off))
            (padstack VTH (shape (circle F.Cu 600)) (shape (circle In1.Cu 600))
              (shape (circle In2.Cu 600)) (shape (circle B.Cu 600)) (attach off)))
          (network (net SIG1 (pins C1-1 C2-1))))
        """;

    TestingSettings settings = boundedRouting(true, 1);
    settings.setAutoGenerateBlindVias(true);
    settings.setViaCosts(80);
    settings.setBlindViaCosts(30);

    Path dsnPath = tempDir.resolve("four-layer-blind-synth.dsn");
    RoutingJob job = createJobFromDsnString(dsn, settings, dsnPath);
    runRoutingJob(job);

    BoardStatistics stats = new BoardStatistics(job.board, true, true);
    assertEquals(0, stats.connections.incompleteCount);
    assertTrue(stats.vias.blindCount >= 1);

    ByteArrayOutputStream sesOut = new ByteArrayOutputStream();
    SesWriter.write(job.board, sesOut, "four-layer-blind-synth");
    String sesText = sesOut.toString(StandardCharsets.UTF_8);
    assertTrue(
        sesText.contains("(via \"blind_VTH_L0_L1\"") || sesText.contains("(via blind_VTH_L0_L1"));

    // Reload clean board with synthesized blind padstacks so SesReader resolves the synthesized
    // name
    RoutingJob reloadedJob = createJobFromDsnString(dsn, settings, dsnPath);
    BoardReadResult readResult = DsnReader.readBoard(reloadedJob.input.getData(), null, null);
    assertInstanceOf(BoardReadResult.Success.class, readResult);
    reloadedJob.board = (RoutingBoard) ((BoardReadResult.Success) readResult).board();
    BoardSettingsApplier.applyBlindViaSynthesis(reloadedJob.board, reloadedJob);
    SesImportSummary summary =
        SesReader.read(new ByteArrayInputStream(sesOut.toByteArray()), reloadedJob.board);
    assertEquals(0, summary.errorsEncountered());
    assertTrue(summary.viasImported() >= 1);
    BoardStatistics reloadedStats = new BoardStatistics(reloadedJob.board, true, true);
    assertTrue(reloadedStats.vias.blindCount >= 1);
  }

  @Test
  void demoteExpensiveViasReplacesBlindWithThroughHoleOnlyWhenStrictlyCheaperAndClear() {
    String dsn =
        """
        (pcb four-layer-demote
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal))
            (layer In1.Cu (type signal))
            (layer In2.Cu (type signal))
            (layer B.Cu (type signal))
            (boundary (rect pcb 0 0 20000 10000))
            (via VTH V01)
            (rule (width 200) (clearance 200)))
          (placement
            (component C1 (place C1 4000 5000 front 0))
            (component C2 (place C2 16000 5000 front 0)))
          (library
            (image C1 (pin P1 1 0 0))
            (image C2 (pin P2 1 0 0))
            (padstack P1 (shape (circle F.Cu 1000)) (attach off))
            (padstack P2 (shape (circle In1.Cu 1000)) (attach off))
            (padstack VTH (shape (circle F.Cu 600)) (shape (circle In1.Cu 600))
              (shape (circle In2.Cu 600)) (shape (circle B.Cu 600)) (attach off))
            (padstack V01 (shape (circle F.Cu 400)) (shape (circle In1.Cu 400)) (attach off)))
          (network (net SIG1 (pins C1-1 C2-1))))
        """;
    BoardReadResult read =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertInstanceOf(BoardReadResult.Success.class, read);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) read).board();

    Padstack blind = board.library.padstacks.get("V01");
    IntPoint center = new IntPoint(100000, 50000);
    board.insertVia(blind, center, new int[] {1}, 1, FixedState.UNFIXED, false);
    board.insertTrace(
        new app.freerouting.geometry.planar.Polyline(
            new app.freerouting.geometry.planar.Point[] {new IntPoint(40000, 50000), center}),
        0,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);
    board.insertTrace(
        new app.freerouting.geometry.planar.Polyline(
            new app.freerouting.geometry.planar.Point[] {center, new IntPoint(160000, 50000)}),
        1,
        100,
        new int[] {1},
        1,
        FixedState.UNFIXED);

    // Equal cost (50 == 50) -> strict inequality (<) must not swap
    assertEquals(0, ViaOptimizer.demoteExpensiveVias(board, true, true, 50, 50, 75));
    assertEquals(1, new BoardStatistics(board, true, true).vias.blindCount);

    // Strictly cheaper through-hole (50 < 65) -> demotes blind to through-hole cleanly
    assertEquals(1, ViaOptimizer.demoteExpensiveVias(board, true, true, 50, 65, 75));
    BoardStatistics after = new BoardStatistics(board, true, true);
    assertEquals(0, after.vias.blindCount);
    assertEquals(1, after.vias.throughHoleCount);
    assertTrue(new DesignRulesChecker(board, null).getAllClearanceViolations().isEmpty());
  }
}
