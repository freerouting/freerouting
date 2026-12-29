package app.freerouting.io.specctra;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.core.scoring.BoardStatistics;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.io.BoardReadResult;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.GlobalSettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * End-to-end tests for Specctra (pair ...), (length_limit ...), (match_net_length ...), and DRC.
 */
class DsnPairAndLengthRoundTripTest {

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  private static RoutingBoard loadBoard(String dsn) {
    var in = new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8));
    BoardReadResult result = DsnReader.readBoard(in, null, null);
    assertInstanceOf(BoardReadResult.Success.class, result, "DSN read must succeed");
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  @Test
  void testSpecctraPairLengthLimitMatchGroupAndDrcRoundTrip() throws Exception {
    String dsn =
        """
        (pcb test_pair_length.dsn
          (parser
            (string_quote ")
            (space_in_quoted_tokens on)
          )
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0) (z_mm 0.0)))
            (layer B.Cu (type signal) (property (index 1) (z_mm 1.6)))
            (boundary
              (path pcb 0  0 0  50000 0  50000 50000  0 50000  0 0)
            )
            (rule (width 200) (clearance 200) (effective_via_length 1600))
          )
          (placement
            (component PAD
              (place U1 1000 1000 front 0)
              (place U2 11000 1000 front 0)
              (place U3 1000 5000 front 0)
              (place U4 11000 5000 front 0)
            )
          )
          (library
            (image PAD
              (pin CirclePad 1 0 0)
              (pin CirclePad 2 0 1000)
            )
            (padstack CirclePad
              (shape (circle F.Cu 600))
              (attach off)
            )
          )
          (network
            (pair (nets USB_P USB_N (gap 150) (max_skew 100) (max_uncoupled_length 500)))
            (pair (nets D?P D?N (gap 120)))
            (net USB_P (pins U1-1 U2-1))
            (net USB_N (pins U1-2 U2-2))
            (net D1P (pins U3-1 U4-1) (circuit (length_limit 15000 12000)))
            (net D1N (pins U3-2 U4-2) (circuit (single_sided on)))
            (net R1 (pins U1-1 U2-1) (circuit (length 2.0 1.2 (type ratio))))
            (class BUS D1P D1N
              (circuit (match_net_length on (tolerance 250)))
            )
          )
        )
        """;

    RoutingBoard board = loadBoard(dsn);

    // Explicit pair + wildcard pair parsed
    DifferentialPair usb = board.rules.differentialPairs.get("USB");
    assertNotNull(usb);
    assertEquals(150_000L, usb.coupledSpacingNm(board.communication), 1000L);
    assertEquals(100_000L, usb.maxSkewNm(board.communication), 1000L);
    assertEquals(500_000L, usb.maxUncoupledLengthNm(board.communication), 1000L);

    DifferentialPair d1 = board.rules.differentialPairs.get("D1");
    assertNotNull(d1);
    assertEquals(120_000L, d1.coupledSpacingNm(board.communication), 1000L);

    // length_limit parsed
    Net d1p = board.rules.nets.get("D1P").iterator().next();
    assertEquals(12_000_000L, d1p.getLengthConstraint().minLengthNm(board.communication), 1000L);
    assertEquals(15_000_000L, d1p.getLengthConstraint().maxLengthNm(board.communication), 1000L);

    // Style-only override preserved
    Net d1n = board.rules.nets.get("D1N").iterator().next();
    assertTrue(d1n.hasExplicitMeanderConstraint());
    assertTrue(d1n.getExplicitMeanderConstraint().singleSided());

    // Ratio length rule resolved against pin Manhattan span (10 mm)
    Net r1 = board.rules.nets.get("R1").iterator().next();
    assertEquals(12_000_000L, r1.getLengthConstraint().minLengthNm(board.communication), 5000L);
    assertEquals(20_000_000L, r1.getLengthConstraint().maxLengthNm(board.communication), 5000L);

    // Matched length group parsed from (class BUS ...)
    MatchedLengthGroup busGroup = board.rules.matchedLengthGroups.get("BUS");
    assertNotNull(busGroup);
    assertEquals(250_000L, busGroup.toleranceNm(), 1000L);

    // Effective via length fallback parsed
    assertEquals(
        1_600_000L,
        PhysicalLengthUnits.boardToNm(board.rules.getEffectiveViaLength(), board.communication),
        1000L);

    // Round-trip DSN export & re-import
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    DsnWriter.write(board, out, "test_pair_length", false);
    String exported = out.toString(StandardCharsets.UTF_8);
    assertTrue(exported.contains("(pair"));
    assertTrue(exported.contains("(match_net_length on"));
    assertTrue(exported.contains("(effective_via_length"));

    RoutingBoard reloaded = loadBoard(exported);
    assertNotNull(reloaded.rules.differentialPairs.get("USB"));
    assertNotNull(reloaded.rules.matchedLengthGroups.get("BUS"));

    // Route USB_P and USB_N unevenly and check DRC + BoardStatistics reporting
    int[] pNet = {usb.positiveNet().netNumber};
    int[] nNet = {usb.negativeNet().netNumber};
    board.insertTrace(
        new Polyline(new IntPoint(10_000, 10_000), new IntPoint(110_000, 10_000)),
        0,
        1_000,
        pNet,
        0,
        FixedState.UNFIXED);
    board.insertTrace(
        new Polyline(
            new Point[] {
              new IntPoint(10_000, 20_000),
              new IntPoint(110_000, 20_000),
              new IntPoint(110_000, 30_000)
            }),
        0,
        1_000,
        nNet,
        0,
        FixedState.UNFIXED);

    DesignRulesChecker drc = new DesignRulesChecker(board, null);
    assertFalse(drc.getAllDiffPairSkewViolations().isEmpty());
    var summary = drc.generateSummary();
    assertTrue(summary.diffPairSkewViolationsCount > 0);
    var stats = new BoardStatistics(board);
    org.junit.jupiter.api.Assertions.assertNull(
        stats.nets.lengthViolationsCount, "BoardStatistics snapshots must defer length DRC scans");
    org.junit.jupiter.api.Assertions.assertNull(
        stats.nets.diffPairSkewViolationsCount,
        "BoardStatistics snapshots must defer diff-pair skew DRC scans");
    org.junit.jupiter.api.Assertions.assertNull(
        stats.nets.diffPairCouplingViolationsCount,
        "BoardStatistics snapshots must defer diff-pair coupling DRC scans");
    org.junit.jupiter.api.Assertions.assertNull(
        stats.nets.matchedGroupViolationsCount,
        "BoardStatistics snapshots must defer matched-group DRC scans");
  }

  @Test
  void roundTripsMaxSkewPsInDsnPairScope() throws Exception {
    String dsn =
        """
        (pcb max_skew_ps_rt.dsn
          (parser (string_quote ") (space_in_quoted_tokens on))
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0)))
            (boundary (path pcb 0 0 0 20000 0 20000 20000 0 20000 0 0))
            (rule (width 200) (clearance 150))
          )
          (placement)
          (library)
          (network
            (net CLK_P)
            (net CLK_N)
            (pair (nets CLK_P CLK_N (gap 150) (max_skew 100) (max_uncoupled_length 500) (max_skew_ps 12.5)))
            (class default CLK_P CLK_N (rule (width 200) (clearance 150)))
          )
          (wiring)
        )
        """;
    RoutingBoard board = loadBoard(dsn);
    DifferentialPair imported = board.rules.differentialPairs.all().iterator().next();
    assertTrue(imported.hasMaxSkewPs());
    assertEquals(12.5, imported.maxSkewPs(), 1e-6);

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    DsnWriter.write(board, out, "max_skew_ps_rt", false);
    String exported = out.toString(StandardCharsets.UTF_8);
    assertTrue(exported.contains("(max_skew_ps 12.5)"), "Exported DSN must include max_skew_ps");

    RoutingBoard reimportedBoard = loadBoard(exported);
    DifferentialPair reimported = reimportedBoard.rules.differentialPairs.all().iterator().next();
    assertTrue(reimported.hasMaxSkewPs());
    assertEquals(12.5, reimported.maxSkewPs(), 1e-6);
  }
}
