package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.AutorouteAttemptState;
import app.freerouting.autoroute.FailureReason;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.drc.AirLine;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.io.specctra.DsnTestFixtures;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Unit tests for {@link AutorouteUnroutedReport} failure-reason inclusion. */
class AutorouteUnroutedReportTest {

  private static RoutingBoard loadSampleBoard() {
    try {
      return DsnTestFixtures.loadBoard("Issue143-rpi_splitter.dsn");
    } catch (IOException e) {
      throw new IllegalStateException("Failed to load sample board fixture", e);
    }
  }

  @Test
  void reasonPrintedForKnownNet() {
    RoutingBoard board = loadSampleBoard();
    // Discover an actual unrouted net name from the board itself
    String baseline = AutorouteUnroutedReport.build(board, Map.of());
    java.util.regex.Matcher matcher =
        java.util.regex.Pattern.compile("Net '([^']+)'").matcher(baseline);
    assertTrue(
        matcher.find(),
        () -> "Fixture board must have at least one unrouted net, got:\n" + baseline);
    String netName = matcher.group(1);

    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, "All expansion doors blocked.");
    String report = AutorouteUnroutedReport.build(board, Map.of(netName, reason));
    assertTrue(
        report.contains(
            "Last failure reason (CLEARANCE_WALKED_EXHAUSTED): All expansion doors blocked."),
        () -> "Report should contain the failure reason line, got:\n" + report);
  }

  @Test
  void reasonNotPrintedForUnknownNet() {
    RoutingBoard board = loadSampleBoard();
    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.CLEARANCE_WALKED_EXHAUSTED, "All expansion doors blocked.");
    String report = AutorouteUnroutedReport.build(board, Map.of("net_that_does_not_exist", reason));
    assertFalse(report.contains("Last failure reason"), () -> report);
  }

  @Test
  void reasonNotPrintedWithoutEntry() {
    RoutingBoard board = loadSampleBoard();
    String report = AutorouteUnroutedReport.build(board, Map.of());
    assertFalse(report.contains("Last failure reason"), () -> report);
  }

  @Test
  void legacyOverloadStillWorks() {
    RoutingBoard board = loadSampleBoard();
    String report = AutorouteUnroutedReport.build(board);
    assertFalse(report.contains("Last failure reason"), () -> report);
  }

  @Test
  void reasonPrintedFromBoardFailureLog() {
    RoutingBoard board = loadSampleBoard();
    String baseline = AutorouteUnroutedReport.build(board);
    java.util.regex.Matcher matcher =
        java.util.regex.Pattern.compile("Net '([^']+)'").matcher(baseline);
    assertTrue(
        matcher.find(),
        () -> "Fixture board must have at least one unrouted net, got:\n" + baseline);
    String netName = matcher.group(1);

    FailureReason reason =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Start pin encapsulated.");
    board.failureLog.recordNetFailure(netName, reason);

    String report = AutorouteUnroutedReport.build(board);
    assertTrue(
        report.contains("Last failure reason (START_PIN_ESCAPE_FAILED): Start pin encapsulated."),
        () -> "Report should pull failure reason from board.failureLog, got:\n" + report);
  }

  /**
   * The report pipeline must stay reason-agnostic: every {@link FailureReason.FailureType} —
   * including the newer {@code START_PIN_ESCAPE_FAILED} and {@code VIA_PLACEMENT_BLOCKED} — must
   * round-trip into the printed report line unchanged.
   */
  @ParameterizedTest
  @EnumSource(FailureReason.FailureType.class)
  void everyFailureTypeIsPrintedForKnownNet(FailureReason.FailureType type) {
    RoutingBoard board = loadSampleBoard();
    String baseline = AutorouteUnroutedReport.build(board, Map.of());
    java.util.regex.Matcher matcher =
        java.util.regex.Pattern.compile("Net '([^']+)'").matcher(baseline);
    assertTrue(
        matcher.find(),
        () -> "Fixture board must have at least one unrouted net, got:\n" + baseline);
    String netName = matcher.group(1);

    FailureReason reason = new FailureReason(type, "Test failure description.");
    String report = AutorouteUnroutedReport.build(board, Map.of(netName, reason));
    assertTrue(
        report.contains("Last failure reason (" + type.name() + "): Test failure description."),
        () -> "Report should contain the failure reason line for " + type + ", got:\n" + report);
  }

  @Test
  void multiPinNetReportsDistinctItemLevelReasonsAndHistogram() {
    RoutingBoard board = loadSampleBoard();
    DesignRulesChecker drc = new DesignRulesChecker(board, null);
    drc.calculateAllIncompletes();
    AirLine[] airlines = drc.getAllAirlines();

    Map<String, List<AirLine>> byNet = new LinkedHashMap<>();
    for (AirLine airline : airlines) {
      if (airline.net != null && airline.fromItem != null && airline.toItem != null) {
        byNet.computeIfAbsent(airline.net.name, k -> new ArrayList<>()).add(airline);
      }
    }

    // Find a multi-pin net with at least two unrouted branches that have a non-shared endpoint item
    String multiPinNet = null;
    Item branch1UniqueItem = null;
    Item branch2UniqueItem = null;
    for (Map.Entry<String, List<AirLine>> entry : byNet.entrySet()) {
      List<AirLine> netAirlines = entry.getValue();
      if (netAirlines.size() < 2) {
        continue;
      }
      AirLine first = netAirlines.get(0);
      AirLine second = netAirlines.get(1);
      Item item1 =
          first.fromItem.getId() != second.fromItem.getId()
                  && first.fromItem.getId() != second.toItem.getId()
              ? first.fromItem
              : first.toItem;
      Item item2 =
          second.fromItem.getId() != first.fromItem.getId()
                  && second.fromItem.getId() != first.toItem.getId()
              ? second.fromItem
              : second.toItem;
      if (item1.getId() != item2.getId()) {
        multiPinNet = entry.getKey();
        branch1UniqueItem = item1;
        branch2UniqueItem = item2;
        break;
      }
    }
    assertTrue(
        multiPinNet != null,
        "Sample board fixture must contain a multi-pin net with at least 2 unrouted branches");

    FailureReason escapeReason =
        new FailureReason(
            FailureReason.FailureType.START_PIN_ESCAPE_FAILED, "Branch 1 escape blocked.");
    FailureReason viaReason =
        new FailureReason(FailureReason.FailureType.VIA_PLACEMENT_BLOCKED, "Branch 2 via blocked.");

    board.failureLog.recordFailure(
        branch1UniqueItem, 1, AutorouteAttemptState.FAILED, "Escape", escapeReason, multiPinNet);
    board.failureLog.recordFailure(
        branch2UniqueItem, 1, AutorouteAttemptState.FAILED, "Via", viaReason, multiPinNet);

    String report = AutorouteUnroutedReport.build(board);
    assertTrue(
        report.contains("[START_PIN_ESCAPE_FAILED: Branch 1 escape blocked.]"),
        () -> "Branch 1 should show its item-level reason, got:\n" + report);
    assertTrue(
        report.contains("[VIA_PLACEMENT_BLOCKED: Branch 2 via blocked.]"),
        () -> "Branch 2 should show its item-level reason, got:\n" + report);
    assertTrue(
        report.contains("Failure histogram: START_PIN_ESCAPE_FAILED=1, VIA_PLACEMENT_BLOCKED=1"),
        () -> "Report should include per-net failure histogram, got:\n" + report);

    // Clearing branch 1's stale reason after success causes branch 1 to fall back to net reason
    board.failureLog.recordSuccess(branch1UniqueItem);
    String afterSuccessReport = AutorouteUnroutedReport.build(board);
    assertFalse(
        afterSuccessReport.contains("[START_PIN_ESCAPE_FAILED: Branch 1 escape blocked.]"),
        () ->
            "Cleared item-level reason should no longer appear on branch 1, got:\n"
                + afterSuccessReport);
    assertTrue(
        afterSuccessReport.contains("[VIA_PLACEMENT_BLOCKED: Branch 2 via blocked.]"),
        () ->
            "Branch 2 should still show its active item-level reason, got:\n" + afterSuccessReport);
  }
}
