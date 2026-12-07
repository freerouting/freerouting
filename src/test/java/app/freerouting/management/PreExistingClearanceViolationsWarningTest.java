package app.freerouting.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.ClearanceViolation;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PreExistingClearanceViolationsWarningTest {

  private RoutingBoard createTestBoard() {
    Layer layer1 = new Layer("Top", true);
    Layer layer2 = new Layer("Bottom", true);
    Layer[] layers = new Layer[] {layer1, layer2};
    LayerStructure layerStructure = new LayerStructure(layers);

    ClearanceMatrix clearanceMatrix = ClearanceMatrix.getDefaultInstance(layerStructure, 10);
    BoardRules boardRules = new BoardRules(layerStructure, clearanceMatrix);
    Communication communication = new Communication();

    RoutingBoard board =
        new RoutingBoard(
            new IntBox(0, 0, 2000000, 2000000),
            layerStructure,
            new PolylineShape[] {TileShape.getInstance(0, 0, 2000000, 2000000)},
            0,
            boardRules,
            communication);

    board.components.add("U1", Point.ZERO, 0, true, null, null, false, "");
    return board;
  }

  @Test
  void testCategorizedWarningFormatWithUnfixableAndFixableViolations() {
    RoutingBoard board = createTestBoard();
    List<ClearanceViolation> violations = new ArrayList<>();

    // 7 pin-to-pin violations (to verify first 5 + "... and 2 more")
    for (int i = 0; i < 7; i++) {
      Pin p1 = new Pin(1, i, new int[0], 0, 100 + i * 2, FixedState.SYSTEM_FIXED, board);
      Pin p2 = new Pin(1, i + 1, new int[0], 0, 101 + i * 2, FixedState.SYSTEM_FIXED, board);
      violations.add(new ClearanceViolation(p1, p2, null, 0, 100.0, 50.0));
    }

    // 1 pin-to-outline violation
    Pin pOut = new Pin(1, 10, new int[0], 0, 200, FixedState.SYSTEM_FIXED, board);
    BoardOutline outline = mock(BoardOutline.class);
    when(outline.isRoutable()).thenReturn(false);
    violations.add(new ClearanceViolation(pOut, outline, null, 0, 100.0, 50.0));

    // 1 fixed route violation
    Pin pFixed = new Pin(1, 11, new int[0], 0, 201, FixedState.SYSTEM_FIXED, board);
    Trace fixedTrace = mock(Trace.class);
    when(fixedTrace.isRoutable()).thenReturn(false);
    when(fixedTrace.isUserFixed()).thenReturn(true);
    when(fixedTrace.getId()).thenReturn(42);
    violations.add(new ClearanceViolation(pFixed, fixedTrace, null, 0, 100.0, 50.0));

    // 1 potentially fixable violation (unfixed trace)
    Pin pFixable = new Pin(1, 12, new int[0], 0, 202, FixedState.SYSTEM_FIXED, board);
    Trace unfixedTrace = mock(Trace.class);
    when(unfixedTrace.isRoutable()).thenReturn(true);
    when(unfixedTrace.getId()).thenReturn(99);
    violations.add(new ClearanceViolation(pFixable, unfixedTrace, null, 0, 100.0, 50.0));

    String warning =
        HeadlessBoardManager.formatPreExistingClearanceViolationsWarning(board, violations);

    assertNotNull(warning);
    assertTrue(warning.contains("Board has 10 pre-existing clearance violation(s)"));
    assertTrue(warning.contains("9 unfixable violation(s) (cannot be resolved by Freerouting):"));
    assertTrue(warning.contains("7 pin-to-pin clearance violations (first 5 shown):"));
    assertTrue(warning.contains("... and 2 more"));
    assertTrue(warning.contains("1 pin-to-keepout / board-outline clearance violations:"));
    assertTrue(warning.contains("1 fixed trace/via clearance violations:"));
    assertTrue(
        warning.contains("1 potentially fixable violation(s) (involving unfixed traces/vias):"));
    assertTrue(
        warning.contains(
            "Notice: Freerouting does not modify component placement, board outlines, or fixed"
                + " items."));
    assertTrue(
        warning.contains(
            "Resolving these 9 unfixable violation(s) is the responsibility of the board author"
                + " in their EDA tool (e.g. KiCad)."));
  }

  @Test
  void testWarningFormatWhenOnlyPotentiallyFixableViolations() {
    RoutingBoard board = createTestBoard();
    List<ClearanceViolation> violations = new ArrayList<>();

    Pin p = new Pin(1, 1, new int[0], 0, 301, FixedState.SYSTEM_FIXED, board);
    Trace unfixedTrace = mock(Trace.class);
    when(unfixedTrace.isRoutable()).thenReturn(true);
    when(unfixedTrace.getId()).thenReturn(101);
    violations.add(new ClearanceViolation(p, unfixedTrace, null, 0, 100.0, 50.0));

    String warning =
        HeadlessBoardManager.formatPreExistingClearanceViolationsWarning(board, violations);

    assertTrue(warning.contains("Board has 1 pre-existing clearance violation(s)"));
    assertTrue(warning.contains("0 unfixable violation(s)"));
    assertTrue(
        warning.contains("1 potentially fixable violation(s) (involving unfixed traces/vias):"));
    assertTrue(
        warning.contains(
            "Notice: Freerouting will attempt to resolve potentially fixable violations by ripping"
                + " up and rerouting traces/vias."));
  }

  @Test
  void testBoardStatisticsRecordsUnfixableViolationsCount() {
    BoardReadResult result =
        DsnReader.readBoard(
            DsnTestFixtures.openResource(
                "Issue575-drc_BBD_Mars-64_6_track_1_hole_clearance_violations.dsn"),
            null,
            null);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) result).board();

    // When includeClearanceViolations is false, unmeasured count defaults to 0
    BoardStatistics statsWithoutClearance = new BoardStatistics(board, null, false, false);
    assertNotNull(statsWithoutClearance.clearanceViolations);
    assertEquals(0, statsWithoutClearance.clearanceViolations.unfixableCount);
    assertEquals(0, statsWithoutClearance.clearanceViolations.totalCount);

    // When includeClearanceViolations is true, clearance violations are computed via DRC
    BoardStatistics statsWithClearance = new BoardStatistics(board, null, true, false);
    assertNotNull(statsWithClearance.clearanceViolations);
    assertEquals(67, statsWithClearance.clearanceViolations.totalCount);
    assertEquals(67, statsWithClearance.clearanceViolations.unfixableCount);
  }

  /**
   * A fixed via of net GND in the middle of the SMD pad C1.1 (GND) while via-in-pad is not allowed,
   * among six ordinary fixed via clearance violations. The via in the pad gets its own category,
   * listed in full, and every line gives the position of the violation in DSN units.
   */
  private static final String DSN_FIXED_VIA_IN_SMD_PAD =
      """
      (pcb via_in_smd_pad (resolution um 1) (unit um)
        (structure (layer top (type signal)) (layer bottom (type signal))
          (boundary (rect pcb 0 0 30000 20000)) (via V) (rule (width 150) (clearance 200)))
        (placement
          (component CAP (place C1 5000 5000 front 0))
          (component R (place R1 15000 5000 front 0) (place R2 15000 8000 front 0)
            (place R3 15000 11000 front 0) (place R4 15000 14000 front 0)
            (place R5 15000 17000 front 0) (place R6 22000 17000 front 0)))
        (library
          (image CAP (pin P 1 -500 0) (pin P 2 500 0))
          (image R (pin P 1 -500 0) (pin P 2 500 0))
          (padstack P (shape (rect top -300 -300 300 300)) (attach off))
          (padstack V (shape (circle top 600)) (shape (circle bottom 600)) (attach off)))
        (network
          (net GND (pins C1-1 R1-1 R2-1 R3-1 R4-1 R5-1 R6-1))
          (net VCC (pins C1-2 R1-2 R2-2 R3-2 R4-2 R5-2 R6-2)))
        (wiring
          (via V 4500 5000 (net GND) (type fix))
          (via V 15300 5700 (net GND) (type fix))
          (via V 15300 8700 (net GND) (type fix))
          (via V 15300 11700 (net GND) (type fix))
          (via V 15300 14700 (net GND) (type fix))
          (via V 15300 17700 (net GND) (type fix))
          (via V 22300 17700 (net GND) (type fix))))
      """;

  @Test
  void fixedViaInsideAnSmdPadIsListedInItsOwnCategoryWithItsPosition() {
    RoutingJob job = new RoutingJob();
    job.routerSettings = new DefaultSettings().getSettings();
    job.routerSettings.autorouter.viaInPad = false;
    job.routerSettings.autorouter.viaTouchingPad = false;
    HeadlessBoardManager manager = new HeadlessBoardManager(job);
    manager.loadFromSpecctraDsn(
        new ByteArrayInputStream(DSN_FIXED_VIA_IN_SMD_PAD.getBytes(StandardCharsets.UTF_8)),
        null,
        null);
    RoutingBoard board = manager.getRoutingBoard();
    var violations = new DesignRulesChecker(board, null).getAllClearanceViolations();
    assertEquals(7, violations.size());

    String warning =
        HeadlessBoardManager.formatPreExistingClearanceViolationsWarning(board, violations);

    assertTrue(warning.contains("1 fixed vias inside an SMD pad:"), warning);
    assertTrue(warning.contains("[net GND] <-> C1.1 [net GND] at (4500, 5000) um"), warning);
    assertTrue(
        warning.contains("6 fixed trace/via clearance violations (first 5 shown):"), warning);
    // The via in the pad, then the 5 lines shown of the fixed via category.
    assertEquals(
        6,
        warning.lines().filter(line -> line.contains(" at (") && line.endsWith(") um")).count(),
        warning);
  }

  @Test
  void edgeTouchingViaIsNotClassifiedAsViaInSmdPad() {
    // C1-1 (GND) is centered at (4500, 5000) with half-width 300 (left edge x=4200).
    // A fixed VCC via of radius 300 at (3900, 5000) has right edge x=4200: boundary-touching only.
    String dsn =
        """
        (pcb edge_touch_via (resolution um 1) (unit um)
          (structure (layer top (type signal)) (layer bottom (type signal))
            (boundary (rect pcb 0 0 10000 10000)) (via V) (rule (width 150) (clearance 200)))
          (placement (component CAP (place C1 5000 5000 front 0)))
          (library
            (image CAP (pin P 1 -500 0) (pin P 2 500 0))
            (padstack P (shape (rect top -300 -300 300 300)) (attach off))
            (padstack V (shape (circle top 600)) (shape (circle bottom 600)) (attach off)))
          (network
            (net GND (pins C1-1))
            (net VCC (pins C1-2)))
          (wiring
            (via V 3900 5000 (net VCC) (type fix))))
        """;
    RoutingJob job = new RoutingJob();
    job.routerSettings = new DefaultSettings().getSettings();
    job.routerSettings.autorouter.viaInPad = false;
    job.routerSettings.autorouter.viaTouchingPad = false;
    HeadlessBoardManager manager = new HeadlessBoardManager(job);
    manager.loadFromSpecctraDsn(
        new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    RoutingBoard board = manager.getRoutingBoard();
    var violations = new DesignRulesChecker(board, null).getAllClearanceViolations();
    assertEquals(1, violations.size());
    assertEquals(
        ClearanceViolation.Category.FIXED_ROUTE, violations.iterator().next().getCategory());
  }
}
