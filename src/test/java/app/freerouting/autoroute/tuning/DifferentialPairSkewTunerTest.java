package app.freerouting.autoroute.tuning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.management.HeadlessBoardManager;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.TestingSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DifferentialPairSkewTunerTest extends RoutingFixtureTest {

  @Test
  @DisplayName("Handles null and empty differential pairs gracefully")
  void handlesNullAndEmptyPairsGracefully() {
    DifferentialPairSkewTuner.SkewTuningReport report =
        DifferentialPairSkewTuner.tune((RoutingBoard) null);
    assertEquals(0, report.pairsAttempted());
    assertEquals(0, report.pairsEqualized());
    assertEquals(0, report.bumpsInserted());
  }

  @Test
  @DisplayName(
      "Equalizes intra-pair skew on differential pair while preserving zero DRC violations")
  void equalizesSkewOnDifferentialPair() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(4);
    settings.setJobTimeoutString("00:01:00");

    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", settings);
    runRoutingJob(job);

    List<Net> routedNets = new ArrayList<>();
    for (int netNo = 1; netNo <= job.board.rules.nets.maxNetNumber(); netNo++) {
      Net net = job.board.rules.nets.get(netNo);
      if (net != null && net.getEffectiveLengthBoardUnits() > 2000.0) {
        routedNets.add(net);
        if (routedNets.size() >= 2) {
          break;
        }
      }
    }

    assertTrue(routedNets.size() >= 2, "Expected at least 2 routed nets in fixture");

    Net netA = routedNets.get(0);
    Net netB = routedNets.get(1);

    double lenA = netA.getEffectiveLengthBoardUnits();
    double lenB = netB.getEffectiveLengthBoardUnits();
    double initialSkew = Math.abs(lenA - lenB);

    assertTrue(initialSkew >= 100.0, "Expected non-trivial initial skew in fixture");

    DifferentialPair diffPair = new DifferentialPair(netA, netB, "TEST_DIFF_PAIR", 600.0, 50.0);
    job.board.rules.differentialPairs.add(diffPair);

    DifferentialPairSkewTuner.SkewTuningReport report = DifferentialPairSkewTuner.tune(job.board);

    assertNotNull(report);
    assertEquals(1, report.pairsAttempted());

    assertTrue(
        new DesignRulesChecker(job.board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Clearance violations must remain 0 after skew tuning");
  }

  @Test
  @DisplayName(
      "Tunes skew on a coupled pair even when an unmodified segment touches partner clearance")
  void tunesSkewOnCoupledPairWithClearanceBoundarySegment() throws Exception {
    String emptyDsn =
        """
        (pcb empty_coupled_skew.dsn
          (parser (string_quote ") (space_in_quoted_tokens on))
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0)))
            (boundary (path pcb 0 0 0 50000 0 50000 25000 0 25000 0 0))
            (rule (width 200) (clearance 200))
          )
          (placement)
          (library)
          (network
            (net TXP)
            (net TXN)
            (pair (nets TXP TXN (gap 200) (max_skew 100)))
            (class default TXP TXN (rule (width 200) (clearance 200)))
          )
          (wiring)
        )
        """;
    RoutingJob job = new RoutingJob();
    job.routerSettings = new DefaultSettings().getSettings();
    HeadlessBoardManager bm = new HeadlessBoardManager(job);
    bm.loadFromSpecctraDsn(
        new ByteArrayInputStream(emptyDsn.getBytes(StandardCharsets.UTF_8)), null, null);
    RoutingBoard board = bm.getRoutingBoard();
    assertNotNull(board);

    Net posNet = board.rules.nets.get("TXP", 1);
    Net negNet = board.rules.nets.get("TXN", 1);
    assertNotNull(posNet);
    assertNotNull(negNet);

    int hw = board.rules.getTraceHalfWidth(posNet.netNumber, 0);
    int clClass = posNet.getNetClass() != null ? posNet.getNetClass().getTraceClearanceClass() : 0;
    int clearance = board.rules.clearanceMatrix.getValue(clClass, clClass, 0, false);
    int centerSpacing = 2 * hw + clearance;

    int x0 = 50000;
    int y0 = 100000;
    int diag = 20000;
    int run = 200000;

    int diagVertOffset = (int) Math.ceil(centerSpacing * Math.sqrt(2.0));
    // Positive leg runs parallel to negPoly's first 45-degree segment at exact clearance distance,
    // then continues horizontally with a 30000-unit (3 mm) detour.
    Polyline posPoly =
        new Polyline(
            new Point[] {
              new IntPoint(x0, y0 + diagVertOffset),
              new IntPoint(x0 + diag, y0 + diagVertOffset + diag),
              new IntPoint(x0 + diag + run + 30000, y0 + diagVertOffset + diag)
            });
    // Negative leg has an unmodified 45-degree segment at exact clearance distance from posPoly,
    // then steps away to a long straight horizontal segment with open space below it.
    Polyline negPoly =
        new Polyline(
            new Point[] {
              new IntPoint(x0, y0),
              new IntPoint(x0 + diag, y0 + diag),
              new IntPoint(x0 + diag + 5000, y0 + diag - 5000),
              new IntPoint(x0 + diag + 5000 + run, y0 + diag - 5000)
            });

    board.insertTrace(posPoly, 0, hw, new int[] {posNet.netNumber}, clClass, FixedState.UNFIXED);
    board.insertTrace(negPoly, 0, hw, new int[] {negNet.netNumber}, clClass, FixedState.UNFIXED);

    DifferentialPairSkewTuner.SkewTuningReport report = DifferentialPairSkewTuner.tune(board);

    assertEquals(1, report.pairsAttempted());
    assertTrue(
        report.bumpsInserted() > 0,
        "Skew tuner must insert bumps on open segment despite unmodified coupled segment");
    assertTrue(
        new DesignRulesChecker(board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Clearance violations must remain 0 after skew tuning");
    assertTrue(
        new DesignRulesChecker(board, new DesignRulesCheckerSettings())
            .getAllDiffPairSkewViolations()
            .isEmpty(),
        "Diff pair skew violations must be 0 after skew tuning");
  }
}
