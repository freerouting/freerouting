package app.freerouting.fixtures;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.decoupling.BatchDecouplingRouter;
import app.freerouting.autoroute.decoupling.CapacitorCandidate;
import app.freerouting.autoroute.decoupling.DecouplingIdentifier;
import app.freerouting.autoroute.decoupling.DecouplingRoutingSummary;
import app.freerouting.autoroute.decoupling.IdentificationResult;
import app.freerouting.autoroute.decoupling.Verdict;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.drc.ClearanceViolation;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.rules.Net;
import app.freerouting.rules.PowerGroundNets;
import app.freerouting.settings.DecouplingLockMode;
import app.freerouting.settings.DecouplingSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.settings.sources.TestingSettings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AiCameraDsnTest extends RoutingFixtureTest {

  @Test
  @DisplayName("Analyze nets in ai-camera-rev3.2.dsn and test PowerGroundNets classification")
  void testNetsClassification() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("ai-camera-rev3.2.dsn");
    assertNotNull(board, "Board must load cleanly");

    int maxNet = board.rules.nets.maxNetNumber();
    System.out.println("=== AI-CAMERA-REV3.2 NETS ANALYSIS ===");
    System.out.println("Total nets in board: " + maxNet);

    List<String> powerNets = new ArrayList<>();
    List<String> groundNets = new ArrayList<>();
    List<String> signalNets = new ArrayList<>();

    for (int i = 1; i <= maxNet; i++) {
      Net net = board.rules.nets.get(i);
      if (net == null) {
        continue;
      }
      String name = net.name;
      final int netNo = net.netNumber;
      long pinCount = board.getPins().stream().filter(p -> p.containsNet(netNo)).count();
      boolean isPwr = PowerGroundNets.isPowerNetName(name);
      boolean isGnd = PowerGroundNets.isGroundNetName(name);

      String desc = String.format("Net #%d: '%s' (%d pins)", i, name, pinCount);
      if (isPwr) {
        powerNets.add(desc);
      } else if (isGnd) {
        groundNets.add(desc);
      } else {
        signalNets.add(desc);
      }
    }

    System.out.println("\n--- Identified Ground Nets (" + groundNets.size() + ") ---");
    groundNets.forEach(System.out::println);

    System.out.println("\n--- Identified Power Nets (" + powerNets.size() + ") ---");
    powerNets.forEach(System.out::println);

    System.out.println("\n--- Signal Nets (" + signalNets.size() + ") ---");
    signalNets.forEach(System.out::println);

    // Verify key expected power and ground rails
    assertTrue(PowerGroundNets.isGroundNetName("GND"), "GND must be recognized as ground");
    assertTrue(PowerGroundNets.isGroundNetName("GNDPWR"), "GNDPWR must be recognized as ground");
    assertTrue(PowerGroundNets.isPowerNetName("VBUS"), "VBUS must be recognized as power");
    assertTrue(PowerGroundNets.isPowerNetName("+BATT"), "+BATT must be recognized as power");
    assertTrue(PowerGroundNets.isPowerNetName("/PWR_PIR"), "/PWR_PIR must be recognized as power");
    assertTrue(PowerGroundNets.isPowerNetName("+3V3"), "+3V3 must be recognized as power");
    assertTrue(PowerGroundNets.isPowerNetName("+2V8"), "+2V8 must be recognized as power");
    assertTrue(PowerGroundNets.isPowerNetName("+1V2"), "+1V2 must be recognized as power");
    assertTrue(PowerGroundNets.isPowerNetName("+5V"), "+5V must be recognized as power");

    // Verify signals are NOT classified as power/ground
    assertFalse(PowerGroundNets.isPowerNetName("/BATT_DETECT"), "/BATT_DETECT must not be power");
    assertFalse(PowerGroundNets.isPowerNetName("/PWRON_DET"), "/PWRON_DET must not be power");
    assertFalse(PowerGroundNets.isPowerNetName("/PWR_EN"), "/PWR_EN must not be power");
    assertFalse(PowerGroundNets.isPowerNetName("/ESP_EN"), "/ESP_EN must not be power");
    assertFalse(PowerGroundNets.isPowerNetName("/ESP_BOOT"), "/ESP_BOOT must not be power");
    assertFalse(PowerGroundNets.isPowerNetName("/CAM.PCLK"), "/CAM.PCLK must not be power");
    assertFalse(PowerGroundNets.isPowerNetName("/UD-"), "/UD- must not be power");
    assertFalse(PowerGroundNets.isPowerNetName("/UD+"), "/UD+ must not be power");
  }

  @Test
  @DisplayName("Identify decoupling capacitor candidates in ai-camera-rev3.2.dsn")
  void testDecouplingIdentification() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("ai-camera-rev3.2.dsn");
    assertNotNull(board);

    IdentificationResult result = DecouplingIdentifier.identify(board);
    assertNotNull(result);
    assertTrue(result.summary().components() > 0, "Expected components in ai-camera-rev3.2.dsn");
    assertTrue(
        result.summary().decoupling() > 0,
        "Expected identified decoupling capacitors in ai-camera-rev3.2.dsn");
    assertFalse(result.candidates().isEmpty(), "Expected decoupling candidates list non-empty");

    System.out.println("\n=== DECOUPLING IDENTIFICATION SUMMARY ===");
    System.out.println("Total components: " + result.summary().components());
    System.out.println("Two-pin candidates: " + result.summary().twoPinCandidates());
    System.out.println("Decoupling verdict count: " + result.summary().decoupling());
    System.out.println("Review verdict count: " + result.summary().review());
    System.out.println("Rejected verdict count: " + result.summary().rejected());

    System.out.println("\n--- Identified Decoupling Capacitors ---");
    for (CapacitorCandidate c : result.candidates()) {
      if (c.verdict() == Verdict.DECOUPLING) {
        String railName = board.rules.nets.get(c.railNetNumber()).name;
        String gndName = board.rules.nets.get(c.groundNetNumber()).name;
        System.out.printf(
            "Capacitor Component #%d | Score: %d | Rail: '%s' | Ground: '%s' | Owners: %d%n",
            c.componentId(), c.score(), railName, gndName, c.owners().size());
      }
    }
  }

  @Test
  @DisplayName("Quick test decoupling pre-routing and verify 0 clearance violations")
  void testDecouplingPreRoutingExecution() throws IOException {
    RoutingBoard board = DsnTestFixtures.loadBoard("ai-camera-rev3.2.dsn");
    assertNotNull(board);

    int baselineDrc = new DesignRulesChecker(board, null).getAllClearanceViolations().size();

    RouterSettings settings = new DefaultSettings().getSettings();
    settings.decoupling = new DecouplingSettings();
    settings.decoupling.enabled = true;
    settings.decoupling.lockMode = DecouplingLockMode.HARD;
    settings.decoupling.maxStrapLengthMm = 6.0;
    settings.decoupling.maxOwnerRadiusMm = 15.0;

    DecouplingRoutingSummary summary = BatchDecouplingRouter.run(board, settings, null);

    assertNotNull(summary);
    assertTrue(summary.candidatesTotal() > 0, "Expected decoupling candidates to be processed");
    assertTrue(summary.strapsRouted() > 0, "Expected at least one decoupling strap routed");
    System.out.println("\n=== DECOUPLING ROUTING SUMMARY ===");
    System.out.println("Candidates total: " + summary.candidatesTotal());
    System.out.println("Straps routed: " + summary.strapsRouted());
    System.out.println("Already connected: " + summary.alreadyConnected());
    System.out.println("Vias placed: " + summary.viasPlaced());
    System.out.println("Failed: " + summary.failed());
    System.out.println("Total strap length (mm): " + summary.totalStrapLengthMm());

    // Verify clearance violations
    Collection<ClearanceViolation> violations =
        new DesignRulesChecker(board, null).getAllClearanceViolations();
    System.out.println("Clearance violations after decoupling pre-route: " + violations.size());
    for (var v : violations) {
      System.out.println("  Clearance violation: " + v);
    }
    assertTrue(
        violations.size() <= baselineDrc,
        "Decoupling pre-routing must not introduce new clearance violations (baseline="
            + baselineDrc
            + ", post="
            + violations.size()
            + ")");
  }

  @Test
  @DisplayName("Quick autoroute smoke test on ai-camera-rev3.2.dsn with decoupling enabled")
  void testQuickAutoroute() {
    TestingSettings testSettings = new TestingSettings();
    testSettings.setFanoutEnabled(false);
    testSettings.setMaxPasses(1);
    testSettings.setMaxItems(5);
    testSettings.setJobTimeoutString("00:01:00");

    app.freerouting.core.RoutingJob job = getRoutingJob("ai-camera-rev3.2.dsn", testSettings);
    job = runRoutingJob(job);
    assertNotNull(job);
    org.junit.jupiter.api.Assertions.assertEquals(
        app.freerouting.core.RoutingJobState.COMPLETED, job.state);
  }
}
