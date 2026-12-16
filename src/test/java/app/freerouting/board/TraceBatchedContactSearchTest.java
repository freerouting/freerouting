package app.freerouting.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.state.Communication;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.core.library.Package;
import app.freerouting.core.library.Packages;
import app.freerouting.core.library.Padstacks;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Line;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.specctra.DsnTestFixtures;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.settings.GlobalSettings;
import java.util.ArrayList;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive-reference verification for {@link Trace#getNormalContacts()} batched contact search
 * (Issue #998).
 */
class TraceBatchedContactSearchTest {

  private RoutingBoard board;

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
    board.library.packages = new Packages(board.library.padstacks);
  }

  private PolylineTrace insertTrace(
      Point[] corners, int layer, int halfWidth, int netNo, FixedState fixedState) {
    return board.insertTraceWithoutCleaning(
        new Polyline(corners), layer, halfWidth, new int[] {netNo}, 1, fixedState);
  }

  private PolylineTrace insertTrace(
      Polyline polyline, int layer, int halfWidth, int netNo, FixedState fixedState) {
    return board.insertTraceWithoutCleaning(
        polyline, layer, halfWidth, new int[] {netNo}, 1, fixedState);
  }

  /**
   * Independent exhaustive reference that enumerates all board items without using the spatial
   * search tree or its bounds, returning contacts in canonical {@link TreeSet} order.
   */
  private static Set<Item> exhaustiveReferenceContacts(RoutingBoard board, Trace trace) {
    Set<Item> expected = new TreeSet<>();
    Point start = trace.firstCorner();
    Point end = trace.lastCorner();
    for (Item other : board.getItems()) {
      if (other == trace || !other.sharesLayer(trace) || !other.sharesNet(trace)) {
        continue;
      }
      if (other instanceof Trace otherTrace) {
        if ((start != null && otherTrace.isConnectionPoint(start))
            || (end != null && otherTrace.isConnectionPoint(end))) {
          expected.add(otherTrace);
          continue;
        }
        Point op1 = otherTrace.firstCorner();
        Point op2 = otherTrace.lastCorner();
        if ((op1 != null && trace.centreLineContains(op1))
            || (op2 != null && trace.centreLineContains(op2))) {
          expected.add(otherTrace);
        }
      } else if (other instanceof DrillItem drillItem) {
        Point center = drillItem.getCenter();
        if (center != null
            && (center.equals(start) || center.equals(end) || trace.centreLineContains(center))) {
          expected.add(drillItem);
        }
      } else if (other instanceof ConductionArea area) {
        if ((start != null && area.getArea().contains(start))
            || (end != null && area.getArea().contains(end))) {
          expected.add(area);
        }
      }
    }
    return expected;
  }

  private static void assertAllTracesMatchExhaustiveReference(RoutingBoard board) {
    for (Item item : board.getItems()) {
      if (item instanceof Trace trace) {
        Set<Item> expected = exhaustiveReferenceContacts(board, trace);
        Set<Item> actual = trace.getNormalContacts();
        assertEquals(
            new ArrayList<>(expected),
            new ArrayList<>(actual),
            "Contact mismatch (and/or ordering) for trace " + trace.getId());
      }
    }
  }

  @Test
  void uShapedWindingDiagonalAndArbitraryAngleTracesMatchReference() {
    // U-shaped trace enclosing an isolated same-net trace and via in its hollow
    PolylineTrace uShape =
        insertTrace(
            new Point[] {
              new IntPoint(0, 0),
              new IntPoint(0, 4000),
              new IntPoint(4000, 4000),
              new IntPoint(4000, 0)
            },
            0,
            100,
            1,
            FixedState.UNFIXED);

    // Same-net trace inside the hollow of the U-shape (copper does not touch)
    PolylineTrace insideHollow =
        insertTrace(
            new Point[] {new IntPoint(1500, 1500), new IntPoint(2500, 2500)},
            0,
            100,
            1,
            FixedState.UNFIXED);

    // 45-degree branch meeting U-shape at internal bend (0, 4000)
    PolylineTrace diagonalBranch =
        insertTrace(
            new Point[] {new IntPoint(-1000, 3000), new IntPoint(0, 4000)},
            0,
            80,
            1,
            FixedState.UNFIXED);

    // Arbitrary-angle trace meeting U-shape interior along segment (0, 4000)-(4000, 4000) at (2000,
    // 4000)
    PolylineTrace arbitraryBranch =
        insertTrace(
            new Point[] {new IntPoint(2000, 4000), new IntPoint(2300, 5700)},
            0,
            75,
            1,
            FixedState.UNFIXED);

    // Collinear extension (does NOT touch U-shape)
    insertTrace(
        new Point[] {new IntPoint(4500, 0), new IntPoint(6000, 0)}, 0, 100, 1, FixedState.UNFIXED);

    // Copper-only overlap without centerline/endpoint contact (parallel trace within halfWidth sum)
    insertTrace(
        new Point[] {new IntPoint(100, 500), new IntPoint(100, 3500)},
        0,
        200,
        1,
        FixedState.UNFIXED);

    // Foreign-net trace crossing at (2000, 4000) and touching (0, 0)
    insertTrace(
        new Point[] {new IntPoint(0, 0), new IntPoint(2000, 4000)}, 0, 100, 2, FixedState.UNFIXED);

    // Other-layer trace at same coordinates on net 1
    insertTrace(
        new Point[] {new IntPoint(0, 0), new IntPoint(0, 4000)}, 1, 100, 1, FixedState.UNFIXED);

    assertAllTracesMatchExhaustiveReference(board);
    assertEquals(Set.of(diagonalBranch, arbitraryBranch), uShape.getNormalContacts());
    assertTrue(insideHollow.getNormalContacts().isEmpty());
  }

  @Test
  void rationalEndpointsDrillsConductionAreasAndReversedTracesMatchReference() {
    // Rational intersection at (0.5, 0.5)
    Line diag = new Line(new IntPoint(0, 0), new IntPoint(2, 2));
    Line cut = new Line(new IntPoint(0, 1), new IntPoint(1, 0));
    Line left = new Line(new IntPoint(-1000, 0), new IntPoint(-1000, 1));
    Line right = new Line(new IntPoint(1000, 0), new IntPoint(1000, 1));
    PolylineTrace first =
        insertTrace(new Polyline(new Line[] {left, diag, cut}), 0, 50, 1, FixedState.UNFIXED);
    PolylineTrace secondReversed =
        insertTrace(
            new Polyline(new Line[] {cut, diag, right}).reverse(), 0, 50, 1, FixedState.UNFIXED);
    assertFalse(first.lastCorner() instanceof IntPoint);

    // Via at interior bend / endpoint
    var viaPadstack =
        board.library.padstacks.add(
            "via_pad",
            new ConvexShape[] {
              new app.freerouting.geometry.planar.Circle(IntPoint.ZERO, 150),
              new app.freerouting.geometry.planar.Circle(IntPoint.ZERO, 150)
            },
            true,
            true);
    board.insertVia(
        viaPadstack, new IntPoint(-1000, 0), new int[] {1}, 1, FixedState.UNFIXED, true);

    // Pin on Top layer
    var pinPad =
        board.library.padstacks.add(
            "pin_pad", new ConvexShape[] {new IntBox(-200, -200, 200, 200), null}, true, false);
    var pkg =
        board.library.packages.add(
            new Package.Pin[] {new Package.Pin("1", pinPad.id, Vector.ZERO, 0)});
    var comp = board.components.add(new IntPoint(1000, 0), 0, true, pkg);
    board.insertPin(comp.id, 0, new int[] {1}, 1, FixedState.UNFIXED);

    // Conduction area on layer 0 covering (1000, 0) but not (-1000, 0)
    board.insertConductionArea(
        new IntBox(800, -500, 1500, 500), 0, new int[] {1}, 1, false, FixedState.UNFIXED);
    // Foreign-net conduction area covering (-1000, 0)
    board.insertConductionArea(
        new IntBox(-1500, -500, -500, 500), 0, new int[] {2}, 1, false, FixedState.UNFIXED);

    assertAllTracesMatchExhaustiveReference(board);
    assertTrue(first.getNormalContacts().contains(secondReversed));
    assertTrue(secondReversed.getNormalContacts().contains(first));
  }

  @Test
  void boardMutationsInsertDeleteSplitMergeMaintainExactContactEquivalence() {
    PolylineTrace trunk =
        insertTrace(
            new Point[] {new IntPoint(0, 0), new IntPoint(2000, 0), new IntPoint(4000, 0)},
            0,
            100,
            1,
            FixedState.UNFIXED);
    PolylineTrace branch =
        insertTrace(
            new Point[] {new IntPoint(2000, 0), new IntPoint(2000, 2000)},
            0,
            100,
            1,
            FixedState.UNFIXED);
    // Tail trace
    insertTrace(
        new Point[] {new IntPoint(4000, 0), new IntPoint(6000, 0)}, 0, 100, 1, FixedState.UNFIXED);
    assertAllTracesMatchExhaustiveReference(board);

    // Split trunk at interior junction (2000, 0)
    Trace[] splitPieces = trunk.split(new IntPoint(2000, 0));
    assertTrue(splitPieces != null && splitPieces.length == 2);
    assertAllTracesMatchExhaustiveReference(board);

    // Combine splitPieces[1] and tail via PolylineTrace.combine()
    if (splitPieces[1] instanceof PolylineTrace p1) {
      p1.combine();
    }
    assertAllTracesMatchExhaustiveReference(board);

    // Delete branch and verify contacts update immediately (no stale state)
    board.removeItem(branch);
    assertAllTracesMatchExhaustiveReference(board);
  }

  @Test
  void unindexedTraceFallbackAndLongTraceBucketsMatchReference() {
    // Indexed traces on the board (including rational-endpoint and arbitrary-angle targets)
    Line diag = new Line(new IntPoint(0, 0), new IntPoint(2, 2));
    Line cut = new Line(new IntPoint(0, 1), new IntPoint(1, 0));
    Line left = new Line(new IntPoint(-1000, 0), new IntPoint(-1000, 1));
    PolylineTrace indexedRational =
        insertTrace(new Polyline(new Line[] {left, diag, cut}), 0, 50, 1, FixedState.UNFIXED);

    PolylineTrace arbitraryTarget =
        insertTrace(
            new Point[] {new IntPoint(2000, 4000), new IntPoint(2300, 5700)},
            0,
            75,
            1,
            FixedState.UNFIXED);

    // Construct an unindexed trace (not inserted into the board's search tree) that shares the
    // rational endpoint (0.5, 0.5) and meets arbitraryTarget at (2000, 4000) along its interior.
    Line right = new Line(new IntPoint(3000, 4000), new IntPoint(3000, 4001));
    Line midSeg = new Line(new IntPoint(0, 0), new IntPoint(2000, 4000));
    Polyline unindexedPolyline =
        new Polyline(
            new Line[] {
              cut, diag, midSeg, new Line(new IntPoint(2000, 4000), new IntPoint(3000, 4000)), right
            });
    PolylineTrace unindexedTrace =
        new PolylineTrace(
            unindexedPolyline, 0, 50, new int[] {1}, 1, 0, 0, FixedState.UNFIXED, board);
    assertEquals(
        null, unindexedTrace.getSearchTreeEntries(board.searchTreeManager.getDefaultTree()));
    assertEquals(Set.of(indexedRational, arbitraryTarget), unindexedTrace.getNormalContacts());
    assertEquals(
        new ArrayList<>(exhaustiveReferenceContacts(board, unindexedTrace)),
        new ArrayList<>(unindexedTrace.getNormalContacts()));

    // Long >64-segment winding trace exercises the 64-bucket partitioning path in MinAreaTree
    Point[] manyCorners = new Point[70];
    for (int i = 0; i < manyCorners.length; i++) {
      int x = i * 200;
      int y = (i % 2 == 0) ? 0 : 1000;
      manyCorners[i] = new IntPoint(x, y);
    }
    PolylineTrace longTrace = insertTrace(manyCorners, 0, 40, 1, FixedState.UNFIXED);
    PolylineTrace branchOnSegment66 =
        insertTrace(
            new Point[] {new IntPoint(66 * 200, 0), new IntPoint(66 * 200, -1000)},
            0,
            40,
            1,
            FixedState.UNFIXED);
    assertTrue(longTrace.getNormalContacts().contains(branchOnSegment66));
    assertEquals(
        new ArrayList<>(exhaustiveReferenceContacts(board, longTrace)),
        new ArrayList<>(longTrace.getNormalContacts()));
  }

  @Test
  void realDsnFixtureTracesMatchExhaustiveReference() throws Exception {
    RoutingBoard fixtureBoard = DsnTestFixtures.loadBoard("Plane-fill-like-kicad-2layer.dsn");
    assertAllTracesMatchExhaustiveReference(fixtureBoard);
  }
}
