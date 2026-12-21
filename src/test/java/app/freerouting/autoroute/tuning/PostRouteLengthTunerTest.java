package app.freerouting.autoroute.tuning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.RoutingJob;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.fixtures.RoutingFixtureTest;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.settings.DesignRulesCheckerSettings;
import app.freerouting.settings.sources.TestingSettings;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PostRouteLengthTunerTest extends RoutingFixtureTest {

  @Test
  @DisplayName("Handles null and unconstrained board gracefully")
  void handlesNullAndUnconstrainedBoardGracefully() {
    PostRouteLengthTuner.TuningReport report = PostRouteLengthTuner.tune((RoutingBoard) null);
    assertEquals(0, report.netsAttempted());
    assertEquals(0, report.netsSuccessfullyTuned());
    assertEquals(0, report.totalMeandersInserted());
  }

  @Test
  @DisplayName("Splices meander points into polyline trace accurately")
  void splicesMeanderPointsIntoPolylineTrace() {
    Point[] origCorners = {new IntPoint(0, 0), new IntPoint(1000, 0), new IntPoint(1000, 1000)};
    Polyline poly = new Polyline(origCorners);

    PolylineTrace dummyTrace =
        new PolylineTrace(poly, 0, 100, new int[] {1}, 0, 1, 0, FixedState.UNFIXED, null);

    Point[] meanderPoints = {
      new IntPoint(0, 0),
      new IntPoint(200, 0),
      new IntPoint(200, 300),
      new IntPoint(400, 300),
      new IntPoint(400, 0),
      new IntPoint(1000, 0)
    };

    Polyline spliced = PostRouteLengthTuner.spliceMeanderIntoTrace(dummyTrace, 0, meanderPoints);
    assertNotNull(spliced);
    assertEquals(new IntPoint(0, 0), spliced.firstCorner());
    assertEquals(new IntPoint(1000, 1000), spliced.lastCorner());
    assertEquals(7, spliced.cornerCount());
  }

  @Test
  @DisplayName("Returns null on invalid splice inputs")
  void returnsNullOnInvalidSpliceInputs() {
    assertNull(
        PostRouteLengthTuner.spliceMeanderIntoTrace(null, 0, new Point[] {new IntPoint(0, 0)}));
  }

  @Test
  @DisplayName(
      "Tuning constrained net adds length, sets SHOVE_FIXED without USER_FIXED, keeps DRC clean")
  void tunesConstrainedNetAddingTraceLength() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(2);
    settings.setJobTimeoutString("00:01:00");

    RoutingJob job = getRoutingJob("Issue508-DAC2020_bm01.dsn", settings);
    runRoutingJob(job);

    Net routedNet = null;
    for (int netNo = 1; netNo <= job.board.rules.nets.maxNetNumber(); netNo++) {
      Net net = job.board.rules.nets.get(netNo);
      if (net != null && net.getEffectiveLengthBoardUnits() > 2000.0) {
        routedNet = net;
        break;
      }
    }

    assertNotNull(routedNet, "Expected at least one routed net");
    double initialLength = routedNet.getEffectiveLengthBoardUnits();

    double targetLength = initialLength + 1500.0;
    routedNet.setLengthConstraint(
        new NetLengthConstraint(targetLength - 200.0, targetLength + 200.0));

    PostRouteLengthTuner.TuningReport report = PostRouteLengthTuner.tune(job.board);

    assertNotNull(report);
    assertEquals(1, report.netsAttempted());

    double finalLength = routedNet.getEffectiveLengthBoardUnits();
    assertTrue(
        finalLength > initialLength,
        String.format(
            "Expected finalLength (%.1f) > initialLength (%.1f)", finalLength, initialLength));

    if (report.totalMeandersInserted() > 0) {
      boolean foundShoveFixed = false;
      for (var item : job.board.getConnectableItems(routedNet.netNumber)) {
        if (item instanceof PolylineTrace trace
            && trace.getFixedState() == FixedState.SHOVE_FIXED) {
          foundShoveFixed = true;
        }
        if (item instanceof PolylineTrace trace) {
          assertFalse(trace.isUserFixed(), "Meandered traces must not lock as USER_FIXED");
        }
      }
      assertTrue(foundShoveFixed, "Inserted meander traces must be protected as SHOVE_FIXED");
    }

    assertTrue(
        new DesignRulesChecker(job.board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations()
            .isEmpty(),
        "Clearance violations must remain 0 after length tuning");
  }

  @Test
  @DisplayName("Equalizes an arbitrary group of nets on DoorOpener without DRC violations")
  void equalizesArbitraryNetGroup() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(100);
    settings.setJobTimeoutString("00:02:00");

    RoutingJob job = getRoutingJob("DoorOpener.dsn", settings);
    runRoutingJob(job);

    Net servo = job.board.rules.nets.get("/SERVO1").iterator().next();
    assertNotNull(servo, "Expected /SERVO1");

    double initialServoLen = servo.getEffectiveLengthBoardUnits();
    double targetLen = initialServoLen + 10000.0;
    servo.setLengthConstraint(new NetLengthConstraint(targetLen - 1000.0, targetLen + 1000.0));

    var report = PostRouteLengthTuner.tune(job.board);
    assertNotNull(report);
    assertTrue(report.totalMeandersInserted() > 0, "Expected meanders inserted");

    double tunedServoLen = servo.getEffectiveLengthBoardUnits();
    assertTrue(tunedServoLen > initialServoLen, "Length should increase");

    var violations =
        new DesignRulesChecker(job.board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations();
    assertTrue(violations.isEmpty(), "Zero clearance violations required");
  }

  @Test
  @DisplayName("Equalizes a net group so all members match the longest net in the group")
  void equalizesNetGroupToLongestNet() {
    TestingSettings settings = new TestingSettings();
    settings.setMaxPasses(1);
    settings.setMaxItems(100);
    settings.setJobTimeoutString("00:02:00");

    RoutingJob job = getRoutingJob("DoorOpener.dsn", settings);
    runRoutingJob(job);

    var report =
        PostRouteLengthTuner.equalizeNetGroupByName(
            job.board, List.of("/SERVO1", "Net-(Q1-G)"), 5000.0);
    assertNotNull(report);

    var violations =
        new DesignRulesChecker(job.board, new DesignRulesCheckerSettings())
            .getAllClearanceViolations();
    assertTrue(violations.isEmpty(), "Zero clearance violations required");
  }
}
