package app.freerouting.board.optimize;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.autoroute.path.Connection;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.structure.AngleRestriction;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.settings.GlobalSettings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Regression tests for GitHub issue #993: preserving interior junctions when unlocked trunks are
 * cleaned, tightened, or grouped into connections.
 */
class UnlockedTrunkJunctionTest {

  private RoutingBoard board;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    LayerStructure layers = new LayerStructure(new Layer[] {new Layer("Top", true)});
    BoardRules rules = new BoardRules(layers, ClearanceMatrix.getDefaultInstance(layers, 10));
    rules.createDefaultNetClass();
    board =
        new RoutingBoard(
            new IntBox(-100000, -100000, 100000, 100000),
            layers,
            new PolylineShape[0],
            0,
            rules,
            new Communication());
    board.rules.nets.add("Net1", 1, false);
  }

  /**
   * Issue #993 Reproduction A: Unlocking a trunk with two interior branches and running {@code
   * removeTraceTails} must preserve the central bridge connecting the two branches.
   */
  @ParameterizedTest
  @CsvSource({"true", "false"})
  void cleanupAfterUnlockPreservesCentralBridge(boolean useUnfix) {
    PolylineTrace trunk =
        insertTrace(
            List.of(new IntPoint(10000, 10000), new IntPoint(50000, 10000)),
            false,
            FixedState.USER_FIXED);
    for (int x : new int[] {20000, 40000}) {
      insertTrace(
          List.of(new IntPoint(x, 20000), new IntPoint(x, 30000)), false, FixedState.USER_FIXED);
      insertTrace(
          List.of(new IntPoint(x, 20000), new IntPoint(x, 10000)), false, FixedState.UNFIXED);
    }

    assertEquals(1, board.getConnectedSets(1).size());
    assertFalse(board.removeTraceTails(1, Item.StopConnectionOption.NONE));
    assertTrue(trunk.isOnTheBoard());

    if (useUnfix) {
      trunk.unfix();
      assertTrue(board.removeTraceTails(1, Item.StopConnectionOption.NONE));
    } else {
      trunk.setFixedState(FixedState.UNFIXED);
      board.removeTraceTails(1, Item.StopConnectionOption.NONE);
    }

    assertEquals(1, board.getConnectedSets(1).size(), "Central bridge must remain connected");
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());
    assertTrue(hasTraceCovering(new IntPoint(20000, 10000), new IntPoint(40000, 10000)));
  }

  /**
   * Issue #993 Reproduction B: Unlocking a bent trunk via {@code setFixedState(UNFIXED)} and
   * calling {@code pullTight} must not move the trunk off a fixed interior branch.
   */
  @ParameterizedTest
  @CsvSource({
    "FORTYFIVE_DEGREE, false, false",
    "FORTYFIVE_DEGREE, false, true",
    "FORTYFIVE_DEGREE, true, false",
    "FORTYFIVE_DEGREE, true, true",
    "NONE, false, false",
    "NONE, false, true",
    "NONE, true, false",
    "NONE, true, true"
  })
  void pullTightAfterSetFixedStatePreservesInteriorJunction(
      AngleRestriction restriction, boolean reverseTrunk, boolean reverseBranch) {
    board.rules.setTraceAngleRestriction(restriction);
    PolylineTrace trunk =
        insertTrace(
            List.of(
                new IntPoint(10000, 10000),
                new IntPoint(40000, 10000),
                new IntPoint(50000, 20000),
                new IntPoint(50000, 50000)),
            reverseTrunk,
            FixedState.USER_FIXED);
    PolylineTrace branch =
        insertTrace(
            List.of(new IntPoint(30000, 10000), new IntPoint(20000, 0)),
            reverseBranch,
            FixedState.USER_FIXED);

    assertEquals(1, board.getConnectedSets(1).size());
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());

    trunk.setFixedState(FixedState.UNFIXED);
    trunk.pullTight(true, 100, null);

    assertTrue(branch.isOnTheBoard());
    assertEquals(1, board.getConnectedSets(1).size(), "Tightening must not disconnect branch");
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());
    assertTrue(
        hasTraceAt(new IntPoint(30000, 10000)), "Junction point must still be covered by copper");
  }

  /**
   * Active production path: {@link TraceTightener#optChangedArea} must preserve interior junctions
   * when an unlocked trunk lies in the changed area.
   */
  @Test
  void optChangedAreaPreservesUnlockedInteriorJunction() {
    board.rules.setTraceAngleRestriction(AngleRestriction.FORTYFIVE_DEGREE);
    PolylineTrace trunk =
        insertTrace(
            List.of(
                new IntPoint(10000, 10000),
                new IntPoint(40000, 10000),
                new IntPoint(50000, 20000),
                new IntPoint(50000, 50000)),
            false,
            FixedState.USER_FIXED);
    insertTrace(
        List.of(new IntPoint(30000, 10000), new IntPoint(20000, 0)), false, FixedState.USER_FIXED);

    board.startMarkingChangedArea();
    trunk.setFixedState(FixedState.UNFIXED);
    board.changedArea.join(trunk.boundingBox(), 0);
    TraceTightener.getInstance(board, new int[] {1}, null, 100, null, -1, null, -1)
        .optChangedArea(null);

    assertEquals(1, board.getConnectedSets(1).size());
    assertEquals(0, new DesignRulesChecker(board, null).getAllClearanceViolations().size());
  }

  /** Fixed trunks (USER_FIXED and SYSTEM_FIXED) must not be mutated by pullTight. */
  @ParameterizedTest
  @CsvSource({"USER_FIXED", "SYSTEM_FIXED"})
  void fixedTrunkIsNotMutatedByPullTight(FixedState fixedState) {
    PolylineTrace trunk =
        insertTrace(
            List.of(
                new IntPoint(10000, 10000),
                new IntPoint(40000, 10000),
                new IntPoint(50000, 20000),
                new IntPoint(50000, 50000)),
            false,
            fixedState);
    insertTrace(
        List.of(new IntPoint(30000, 10000), new IntPoint(20000, 0)), false, FixedState.USER_FIXED);

    assertFalse(trunk.pullTight(true, 100, null));
    assertTrue(trunk.isOnTheBoard());
    assertEquals(fixedState, trunk.getFixedState());
    assertEquals(4, trunk.cornerCount());
  }

  /**
   * Connection grouping and ripup boundaries must treat an unsplit interior junction as a fork
   * regardless of whether the trunk or the branch is queried first.
   */
  @ParameterizedTest
  @CsvSource({"true", "false"})
  void connectionGroupingRespectsInteriorJunctionRegardlessOfLookupOrder(boolean queryBranchFirst) {
    PolylineTrace end1 =
        insertTrace(
            List.of(new IntPoint(10000, 10000), new IntPoint(10000, 20000)),
            false,
            FixedState.UNFIXED);
    PolylineTrace trunk =
        insertTrace(
            List.of(new IntPoint(10000, 10000), new IntPoint(50000, 10000)),
            false,
            FixedState.UNFIXED);
    PolylineTrace branch =
        insertTrace(
            List.of(new IntPoint(30000, 10000), new IntPoint(30000, 0)), false, FixedState.UNFIXED);

    assertTrue(trunk.hasInteriorContacts());
    assertTrue(trunk.getConnectionItems().isEmpty());
    assertEquals(Set.of(branch), branch.getConnectionItems());
    assertEquals(Set.of(end1), end1.getConnectionItems());

    Connection branchConn;
    Connection trunkConn;
    if (queryBranchFirst) {
      branchConn = Connection.get(branch);
      trunkConn = Connection.get(trunk);
    } else {
      trunkConn = Connection.get(trunk);
      branchConn = Connection.get(branch);
    }

    assertNull(trunkConn, "Trunk with unsplit interior junction must not form a single Connection");
    assertNotNull(branchConn);
    assertEquals(Set.of(branch), branchConn.itemList);
  }

  private PolylineTrace insertTrace(List<Point> points, boolean reverse, FixedState fixedState) {
    List<Point> ordered = new ArrayList<>(points);
    if (reverse) {
      Collections.reverse(ordered);
    }
    return board.insertTraceWithoutCleaning(
        new Polyline(ordered.toArray(Point[]::new)), 0, 100, new int[] {1}, 1, fixedState);
  }

  private boolean hasTraceAt(Point point) {
    return board.getTraces().stream()
        .anyMatch(t -> t.containsNet(1) && t.centreLineContains(point));
  }

  private boolean hasTraceCovering(Point a, Point b) {
    return board.getTraces().stream()
        .anyMatch(t -> t.containsNet(1) && t.centreLineContains(a) && t.centreLineContains(b));
  }
}
