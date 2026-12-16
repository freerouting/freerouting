package app.freerouting.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.searchtree.SearchTreeObject;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.settings.GlobalSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies that narrowing {@link Trace#getNormalContacts()} to per-segment bounding octagons
 * preserves exact contact sets and reduces search-tree overlap candidates on multi-segment and
 * parallel diagonal traces (#995).
 */
class TraceNormalContactsBoundsTest {

  private static final int HALF_WIDTH = 50;
  private RoutingBoard board;
  private Padstack viaPadstack;

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
    LayerStructure layers =
        new LayerStructure(new Layer[] {new Layer("Top", true), new Layer("Bottom", true)});
    BoardRules rules = new BoardRules(layers, ClearanceMatrix.getDefaultInstance(layers, 10));
    rules.createDefaultNetClass();
    board =
        new RoutingBoard(
            new IntBox(-50000, -50000, 50000, 50000),
            layers,
            new PolylineShape[0],
            0,
            rules,
            new Communication());
    board.rules.nets.add("Net1", 1, false);
    board.rules.nets.add("Net2", 2, false);
    board.library.padstacks = new Padstacks(board.layerStructure);
    viaPadstack =
        board.library.padstacks.add(
            "ViaPad",
            new ConvexShape[] {new IntBox(-100, -100, 100, 100), new IntBox(-100, -100, 100, 100)},
            true,
            false);
  }

  @Test
  void matchesExhaustiveContactsOnStraightDiagonalBentAndTJunctionTraces() {
    // Insert interior via before straight trace so insertVia does not split straight into two
    // traces
    Via internalVia =
        board.insertVia(
            viaPadstack, new IntPoint(1000, 0), new int[] {1}, 0, FixedState.UNFIXED, false);

    // Straight horizontal trace with T-junction branch and internal via
    PolylineTrace straight = insertTrace(new int[] {1}, new IntPoint(0, 0), new IntPoint(4000, 0));
    PolylineTrace straightBranch =
        insertTrace(new int[] {1}, new IntPoint(2000, 0), new IntPoint(2000, 1500));

    // 2-segment diagonal trace
    PolylineTrace diagonal =
        insertTrace(new int[] {1}, new IntPoint(-4000, -4000), new IntPoint(-1000, -1000));
    PolylineTrace diagonalBranch =
        insertTrace(new int[] {1}, new IntPoint(-2500, -2500), new IntPoint(-1500, -3500));

    // Multi-segment bent trace (U/L shape) with branches at internal bend and segment interior
    PolylineTrace bent =
        insertTrace(
            new int[] {1},
            new IntPoint(5000, 0),
            new IntPoint(10000, 0),
            new IntPoint(10000, 5000),
            new IntPoint(5000, 5000));
    PolylineTrace bendBranch =
        insertTrace(new int[] {1}, new IntPoint(10000, 0), new IntPoint(12000, -1000));
    PolylineTrace interiorBentBranch =
        insertTrace(new int[] {1}, new IntPoint(10000, 2500), new IntPoint(12000, 2500));

    // Same-net trace inside bent trace's global bounding box that does NOT touch bent trace
    PolylineTrace isolatedInsideU =
        insertTrace(new int[] {1}, new IntPoint(6500, 1500), new IntPoint(8500, 3500));

    // Different-net trace touching straight trace coordinates (must not be a normal contact)
    PolylineTrace otherNet =
        insertTrace(new int[] {2}, new IntPoint(3000, 0), new IntPoint(3000, -1500));

    for (Trace trace : board.getTraces()) {
      Set<Item> actual = trace.getNormalContacts();
      Set<Item> expected = exhaustiveNormalContacts(trace);
      assertEquals(expected, actual, "Mismatch for trace " + trace.getId());
      assertTrue(actual instanceof TreeSet, "Normal contacts must preserve TreeSet ordering");
      for (Item contact : actual) {
        assertTrue(
            contact.getNormalContacts().contains(trace),
            "Contact symmetry failed between " + trace.getId() + " and " + contact.getId());
      }
    }

    assertEquals(Set.of(straightBranch, internalVia), straight.getNormalContacts());
    assertEquals(Set.of(diagonalBranch), diagonal.getNormalContacts());
    assertEquals(Set.of(bendBranch, interiorBentBranch), bent.getNormalContacts());
    assertTrue(isolatedInsideU.getNormalContacts().isEmpty());
    assertTrue(otherNet.getNormalContacts().isEmpty());
  }

  @Test
  void parallelMultiSegmentDiagonalsReduceTreeOverlapsAndPreserveExactContacts() {
    int count = 120;
    List<PolylineTrace> traces = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      int offset = i * 300;
      // 3-corner (2-segment) bent diagonal trace: global octagon spans a wide swath across
      // neighboring parallel traces, whereas per-segment octagons stay tight.
      traces.add(
          insertTrace(
              new int[] {1},
              new IntPoint(-10000, -10000 + offset),
              new IntPoint(0, 0 + offset),
              new IntPoint(10000, -10000 + offset)));
    }

    // Add a T-junction branch on the middle trace's second segment
    PolylineTrace middle = traces.get(count / 2);
    int midOffset = (count / 2) * 300;
    PolylineTrace middleBranch =
        insertTrace(
            new int[] {1},
            new IntPoint(5000, -5000 + midOffset),
            new IntPoint(5000, -3000 + midOffset));

    // Verify exactness against exhaustive check for every trace
    for (int i = 0; i < count; i++) {
      PolylineTrace trace = traces.get(i);
      assertEquals(exhaustiveNormalContacts(trace), trace.getNormalContacts());
    }
    assertEquals(Set.of(middleBranch), middle.getNormalContacts());
    assertEquals(Set.of(middle), middleBranch.getNormalContacts());

    // Observe search-tree overlap candidate reduction on the middle multi-segment trace
    Polyline polyline = middle.polyline();
    TileShape wholeBounds =
        polyline.boundingOctagon(0, middle.cornerCount() - 1).offset(middle.getHalfWidth());
    int wholeOverlapCount = board.overlappingObjects(wholeBounds, middle.getLayer()).size();

    Set<SearchTreeObject> perSegmentCandidates = new HashSet<>();
    for (int s = 0; s < middle.cornerCount() - 1; s++) {
      TileShape segBounds = polyline.boundingOctagon(s, s + 1).offset(middle.getHalfWidth());
      perSegmentCandidates.addAll(board.overlappingObjects(segBounds, middle.getLayer()));
    }

    assertTrue(
        perSegmentCandidates.size() < wholeOverlapCount / 2,
        "Expected per-segment bounds to overlap far fewer candidates than whole-polyline bounds"
            + " (perSegment="
            + perSegmentCandidates.size()
            + ", whole="
            + wholeOverlapCount
            + ")");
  }

  private PolylineTrace insertTrace(int[] netNumbers, IntPoint... corners) {
    return board.insertTraceWithoutCleaning(
        new Polyline(corners), 0, HALF_WIDTH, netNumbers, 0, FixedState.UNFIXED);
  }

  private Set<Item> exhaustiveNormalContacts(Trace target) {
    Set<Item> expected = new TreeSet<>();
    Point start = target.firstCorner();
    Point end = target.lastCorner();
    for (Item item : board.getItems()) {
      if (item == target || !item.sharesNet(target) || !item.sharesLayer(target)) {
        continue;
      }
      if (item instanceof Trace other) {
        Point p1 = other.firstCorner();
        Point p2 = other.lastCorner();
        if ((start != null && other.isConnectionPoint(start))
            || (end != null && other.isConnectionPoint(end))
            || (p1 != null && target.centreLineContains(p1))
            || (p2 != null && target.centreLineContains(p2))) {
          expected.add(other);
        }
      } else if (item instanceof DrillItem drill) {
        Point center = drill.getCenter();
        if (center != null
            && (center.equals(start) || center.equals(end) || target.centreLineContains(center))) {
          expected.add(drill);
        }
      }
    }
    return expected;
  }
}
