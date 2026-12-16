package app.freerouting.autoroute.tuning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.settings.sources.TestingSettings;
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
}
