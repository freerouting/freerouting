package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.pipeline.ViaDemotionStage;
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
import app.freerouting.io.specctra.SesImportSummary;
import app.freerouting.io.specctra.SesReader;
import app.freerouting.io.specctra.SesWriter;
import app.freerouting.rules.HoleSpacing;
import app.freerouting.rules.ViaKind;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;

class MicroviaRoutingTest extends RoutingFixtureTest {

  private static TestingSettings boundedRouting(
      boolean microviasAllowed, boolean stackedMicroviasAllowed, int maxThreads) {
    TestingSettings settings = new TestingSettings();
    settings.setJobTimeoutString("00:01:00");
    settings.setMaxPasses(10);
    settings.setMaxItems(50);
    settings.setFanoutEnabled(false);
    settings.setRouterEnabled(true);
    settings.setOptimizerEnabled(true);
    settings.getSettings().setMaxThreads(maxThreads);
    settings.setMicroviasAllowed(microviasAllowed);
    settings.setStackedMicroviasAllowed(stackedMicroviasAllowed);
    return settings;
  }

  @Test
  void routesMicroviaWhenOppositeOuterLayerHasKeepoutAndRoundTripsSes() throws Exception {
    RoutingJob job = getRoutingJob("Microvia-4layer.dsn", boundedRouting(true, false, 4));
    runRoutingJob(job);

    assertEquals(RoutingJobState.COMPLETED, job.state);
    BoardStatistics stats = new BoardStatistics(job.board, true, true);
    assertEquals(0, stats.connections.incompleteCount);
    assertTrue(
        stats.vias.microviaCount != null && stats.vias.microviaCount >= 1,
        "Expected at least one microvia when B.Cu has via_keepout");
    assertEquals(0, stats.vias.throughHoleCount);

    for (Via via : job.board.getVias()) {
      assertEquals(ViaKind.MICROVIA, ViaKind.classify(via.getPadstack()));
    }
    DesignRulesChecker drc = new DesignRulesChecker(job.board, null);
    assertTrue(
        drc.getAllClearanceViolations().isEmpty(),
        "Microvia route must have 0 authoritative DRC violations");

    ByteArrayOutputStream sesOut = new ByteArrayOutputStream();
    SesWriter.write(job.board, sesOut, job.name);
    RoutingJob reimportJob = getRoutingJob("Microvia-4layer.dsn", boundedRouting(true, false, 1));
    loadBoard(reimportJob);
    SesImportSummary summary =
        SesReader.read(new ByteArrayInputStream(sesOut.toByteArray()), reimportJob.board);
    assertEquals(0, summary.errorsEncountered());
    assertTrue(summary.viasImported() >= 1);
    assertTrue(reimportJob.board.getVias().stream().anyMatch(v -> v.getPadstack().isMicrovia()));
  }

  private static void loadBoard(RoutingJob job) {
    BoardReadResult readResult = DsnReader.readBoard(job.input.getData(), null, null);
    assertTrue(readResult instanceof BoardReadResult.Success);
    job.board = (RoutingBoard) ((BoardReadResult.Success) readResult).board();
  }

  @Test
  void placesZeroMicroviasWhenMicroviasAllowedIsFalse() {
    RoutingJob job = getRoutingJob("Microvia-4layer.dsn", boundedRouting(false, false, 1));
    runRoutingJob(job);

    BoardStatistics stats = new BoardStatistics(job.board, true, true);
    assertEquals(0, stats.vias.microviaCount);
    for (Via via : job.board.getVias()) {
      assertFalse(via.getPadstack().isMicrovia());
    }
  }

  @Test
  void routesStackedSixLayerMicroviaWhenEnabled() {
    RoutingJob job = getRoutingJob("Microvia-stacked-6layer.dsn", boundedRouting(true, true, 1));
    runRoutingJob(job);

    assertEquals(RoutingJobState.COMPLETED, job.state);
    BoardStatistics stats = new BoardStatistics(job.board, true, true);
    assertEquals(0, stats.connections.incompleteCount);
    assertTrue(
        stats.vias.microviaCount != null && stats.vias.microviaCount >= 2,
        "Expected L0-L1 and L1-L2 microvias on 6-layer board with In3..B.Cu keepouts");
    DesignRulesChecker drc = new DesignRulesChecker(job.board, null);
    assertTrue(
        drc.getAllClearanceViolations().isEmpty(),
        "Stacked 6-layer microvia route must have 0 authoritative DRC violations");
  }

  @Test
  void stackedMicroviasAllowedGovernsHoleSpacingAndAuthoritativeDrc() {
    RoutingJob job = getRoutingJob("Microvia-stacked-6layer.dsn", boundedRouting(true, false, 1));
    loadBoard(job);
    Padstack uvia01 = job.board.library.padstacks.get("uVia[0-1]_200:100_um");
    Padstack uvia12 = job.board.library.padstacks.get("uVia[1-2]_200:100_um");
    IntPoint loc = new IntPoint(100000, -50000);
    int[] netNumbers = new int[] {1};
    int viaCl =
        job.board
            .rules
            .getDefaultNetClass()
            .defaultItemClearanceClasses
            .get(app.freerouting.rules.DefaultItemClearanceClasses.ItemClass.VIA);

    job.board.rules.setMinHoleToHole(500);
    job.board.insertVia(uvia01, loc, netNumbers, viaCl, FixedState.UNFIXED, false);

    assertFalse(
        HoleSpacing.clear(job.board, uvia12, loc, null, null, false, netNumbers),
        "Coaxial L1-L2 microvia must be blocked when stacked_microvias_allowed is false");
    assertTrue(
        HoleSpacing.clear(job.board, uvia12, loc, null, null, true, netNumbers),
        "Coaxial L1-L2 microvia must be permitted on same net when stacked_microvias_allowed is true");

    job.board.insertVia(uvia12, loc, netNumbers, viaCl, FixedState.UNFIXED, false);

    job.board.rules.setStackedMicroviasAllowed(false);
    DesignRulesChecker drcDisallowed = new DesignRulesChecker(job.board, null);
    assertFalse(
        drcDisallowed.getAllClearanceViolations().isEmpty(),
        "Coaxial stacked microvias must produce a hole-to-hole DRC violation when disallowed");

    job.board.rules.setStackedMicroviasAllowed(true);
    DesignRulesChecker drcAllowed = new DesignRulesChecker(job.board, null);
    assertTrue(
        drcAllowed.getAllClearanceViolations().isEmpty(),
        "Coaxial stacked microvias on same net must have 0 DRC violations when allowed");
  }

  @Test
  void stage4DemotesMicroviaToCheaperThroughHoleWhenClear() throws Exception {
    String dsn =
        """
        (pcb four-layer-microvia-demote
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal))
            (layer In1.Cu (type signal))
            (layer In2.Cu (type signal))
            (layer B.Cu (type signal))
            (boundary (rect pcb 0 0 20000 10000))
            (via VTH uV01)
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
            (padstack uV01 (shape (circle F.Cu 200)) (shape (circle In1.Cu 200))
              (type microvia) (attach off)))
          (network (net SIG1 (pins C1-1 C2-1))))
        """;
    TestingSettings settings = boundedRouting(true, false, 1);
    settings.setViaCosts(30);
    settings.setMicroviaCosts(55);
    RoutingJob job = getRoutingJob("Microvia-4layer.dsn", settings);
    BoardReadResult read =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            null,
            null);
    assertTrue(read instanceof BoardReadResult.Success);
    job.board = (RoutingBoard) ((BoardReadResult.Success) read).board();

    Padstack uvia01 = job.board.library.padstacks.get("uV01");
    IntPoint loc = new IntPoint(100000, 50000);
    int[] netNumbers = new int[] {1};
    job.board.insertVia(uvia01, loc, netNumbers, 1, FixedState.UNFIXED, false);
    job.board.insertTrace(
        new app.freerouting.geometry.planar.Polyline(
            new app.freerouting.geometry.planar.Point[] {new IntPoint(40000, 50000), loc}),
        0,
        100,
        netNumbers,
        1,
        FixedState.UNFIXED);
    job.board.insertTrace(
        new app.freerouting.geometry.planar.Polyline(
            new app.freerouting.geometry.planar.Point[] {loc, new IntPoint(160000, 50000)}),
        1,
        100,
        netNumbers,
        1,
        FixedState.UNFIXED);

    assertTrue(ViaDemotionStage.run(job));
    assertTrue(job.board.getVias().stream().noneMatch(v -> v.getPadstack().isMicrovia()));
    assertTrue(
        job.board.getVias().stream()
            .anyMatch(v -> ViaKind.classify(v.getPadstack()) == ViaKind.THROUGH_HOLE));
  }

  @Test
  void hoverInfoDisplaysViaTypeLabel() {
    RoutingJob job = getRoutingJob("Microvia-4layer.dsn", boundedRouting(true, false, 1));
    loadBoard(job);
    Padstack throughPad = job.board.library.padstacks.get("Via[0-3]_600:300_um");
    Padstack microviaPad = job.board.library.padstacks.get("uVia[0-1]_200:100_um");

    var pad = new app.freerouting.geometry.planar.Circle(new IntPoint(0, 0), 200);
    Padstack blindPad =
        job.board.library.padstacks.add(
            "Blind_0_1",
            new app.freerouting.geometry.planar.ConvexShape[] {pad, pad, null, null},
            true,
            false);
    Padstack buriedPad =
        job.board.library.padstacks.add(
            "Buried_1_2",
            new app.freerouting.geometry.planar.ConvexShape[] {null, pad, pad, null},
            true,
            false);

    int[] netNumbers = new int[] {1};
    Via throughVia =
        job.board.insertVia(
            throughPad, new IntPoint(50000, -20000), netNumbers, 1, FixedState.UNFIXED, false);
    Via blindVia =
        job.board.insertVia(
            blindPad, new IntPoint(70000, -20000), netNumbers, 1, FixedState.UNFIXED, false);
    Via buriedVia =
        job.board.insertVia(
            buriedPad, new IntPoint(90000, -20000), netNumbers, 1, FixedState.UNFIXED, false);
    Via microVia =
        job.board.insertVia(
            microviaPad, new IntPoint(110000, -20000), netNumbers, 1, FixedState.UNFIXED, false);

    assertTrue(
        throughVia.getHoverInfo(java.util.Locale.ENGLISH).contains("<b>Through-Hole Via</b>"));
    assertTrue(blindVia.getHoverInfo(java.util.Locale.ENGLISH).contains("<b>Blind Via</b>"));
    assertTrue(buriedVia.getHoverInfo(java.util.Locale.ENGLISH).contains("<b>Buried Via</b>"));
    assertTrue(microVia.getHoverInfo(java.util.Locale.ENGLISH).contains("<b>Microvia</b>"));
  }
}
