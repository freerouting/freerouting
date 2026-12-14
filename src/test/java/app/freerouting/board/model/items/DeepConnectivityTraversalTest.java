package app.freerouting.board.model.items;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.rules.NetClass;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for iterative {@link ConnectivityTraversal}: verifies that deep chains
 * (&gt;6,000 items) and multi-layer fractured {@link ConductionArea} pours complete without {@link
 * StackOverflowError} and preserve {@code stopAtPlane} and {@code Trace.isCycle()} semantics.
 */
class DeepConnectivityTraversalTest {

  private static final int CHAIN_LENGTH = 6_500;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new app.freerouting.settings.GlobalSettings();
  }

  @Test
  void deepChainConnectedSetAndCycleWithoutStackOverflow() {
    BoardReadResult readResult =
        DsnReader.readBoard(
            DsnTestFixtures.openResource("scoring-perfect-two-pin.dsn"), null, null);
    assertInstanceOf(BoardReadResult.Success.class, readResult);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) readResult).board();

    List<Pin> pins = new ArrayList<>(board.getPins());
    Pin startPin = pins.get(0);
    int netNo = startPin.getNetNumber(0);
    NetClass netClass = board.rules.nets.get(netNo).getNetClass();
    int halfWidth = Math.max(1, netClass.getTraceHalfWidth(0));
    int clearanceClass = netClass.getTraceClearanceClass();

    IntPoint origin = (IntPoint) startPin.getCenter();
    List<Trace> chain = new ArrayList<>(CHAIN_LENGTH);
    Point prev = origin;
    for (int i = 1; i <= CHAIN_LENGTH; i++) {
      // Step in a zig-zag outside any pour so consecutive segments only touch at endpoints.
      int x = origin.x + i * 200;
      int y = origin.y + ((i & 1) == 0 ? 0 : 100);
      Point next = new IntPoint(x, y);
      board.insertTraceWithoutCleaning(
          new Polyline(prev, next),
          0,
          halfWidth,
          new int[] {netNo},
          clearanceClass,
          FixedState.UNFIXED);
      prev = next;
    }

    for (Trace t : board.getTraces()) {
      chain.add(t);
    }
    assertEquals(CHAIN_LENGTH, chain.size());

    Trace firstTrace = chain.get(0);
    Trace lastTrace = chain.get(chain.size() - 1);

    Set<Item> connected = firstTrace.getConnectedSet(netNo);
    assertTrue(connected.contains(startPin));
    assertTrue(connected.containsAll(chain));
    assertTrue(firstTrace.isConnectedTo(lastTrace, netNo));
    assertFalse(firstTrace.isConnectedTo(pins.get(1), netNo));
    assertFalse(firstTrace.isCycle(), "open 6,500-segment chain must not be flagged as a cycle");

    // Closing the loop must be detected as a cycle without stack overflow.
    board.insertTraceWithoutCleaning(
        new Polyline(prev, origin),
        0,
        halfWidth,
        new int[] {netNo},
        clearanceClass,
        FixedState.UNFIXED);
    assertTrue(firstTrace.isCycle(), "closed 6,500-segment loop must be detected as a cycle");
  }

  @Test
  void fracturedMultiLayerPlanesWithDeepChainPreserveStopAtPlaneAndConnectivity() {
    BoardReadResult readResult =
        DsnReader.readBoard(
            DsnTestFixtures.openResource("Plane-islands-joined-on-other-layer.dsn"), null, null);
    assertInstanceOf(BoardReadResult.Success.class, readResult);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) readResult).board();

    Pin j1 =
        board.getPins().stream()
            .filter(
                p ->
                    board.components.get(p.getComponentId()) != null
                        && "J1".equals(board.components.get(p.getComponentId()).name))
            .findFirst()
            .orElseThrow();
    int gnd = j1.getNetNumber(0);
    NetClass netClass = board.rules.nets.get(gnd).getNetClass();
    int halfWidth = Math.max(1, netClass.getTraceHalfWidth(0));
    int clearanceClass = netClass.getTraceClearanceClass();

    // Extend a 6,500-segment chain from J1 far outside the plane bounding box.
    IntPoint origin = (IntPoint) j1.getCenter();
    Point prev = origin;
    int farX = origin.x + 1_000_000;
    Point entry = new IntPoint(farX, origin.y);
    board.insertTraceWithoutCleaning(
        new Polyline(prev, entry),
        0,
        halfWidth,
        new int[] {gnd},
        clearanceClass,
        FixedState.UNFIXED);
    prev = entry;
    for (int i = 1; i <= CHAIN_LENGTH; i++) {
      Point next = new IntPoint(farX + i * 200, origin.y + ((i & 1) == 0 ? 0 : 100));
      board.insertTraceWithoutCleaning(
          new Polyline(prev, next),
          0,
          halfWidth,
          new int[] {gnd},
          clearanceClass,
          FixedState.UNFIXED);
      prev = next;
    }

    // Find the far-end trace.
    Point finalEnd = prev;
    Trace farTrace =
        board.getTraces().stream()
            .filter(t -> t.lastCorner().equals(finalEnd) || t.firstCorner().equals(finalEnd))
            .findFirst()
            .orElseThrow();

    Set<Item> fullSet = farTrace.getConnectedSet(gnd);
    assertTrue(fullSet.contains(j1));
    assertTrue(fullSet.size() > CHAIN_LENGTH);
    for (ConductionArea area : board.getConductionAreas()) {
      assertTrue(fullSet.contains(area), "full walk must include multi-layer conduction areas");
    }
    assertTrue(farTrace.isConnectedTo(j1, gnd));

    Set<Item> stopAtPlaneSet = farTrace.getConnectedSet(gnd, true);
    assertTrue(stopAtPlaneSet.contains(j1));
    for (ConductionArea area : board.getConductionAreas()) {
      if (area.getComponentId() <= 0) {
        assertFalse(
            stopAtPlaneSet.contains(area),
            "stopAtPlane walk must not include non-component conduction areas");
      }
    }

    assertFalse(farTrace.isCycle());
  }
}
