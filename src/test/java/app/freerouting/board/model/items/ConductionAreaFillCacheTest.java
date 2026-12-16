package app.freerouting.board.model.items;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.geometry.planar.PlanarArea;
import app.freerouting.io.specctra.DsnTestFixtures;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The detailed fill of a plane is kept across board revisions that do not touch it. A kept fill
 * must equal the fill computed from scratch on the same edited board.
 */
class ConductionAreaFillCacheTest {

  private static final String FIXTURE = "Plane-fill-like-kicad-2layer.dsn";

  @Test
  void keptFillsEqualFreshFillsAfterAnEdit() throws Exception {
    RoutingBoard board = DsnTestFixtures.loadBoard(FIXTURE);
    List<ConductionArea> planes = filledPlanes(board);
    assertFalse(planes.isEmpty(), "the fixture has filled planes");
    final Map<Integer, PlanarArea> before = warmFillsWithJournal(board, planes);

    Via via = firstVia(board);
    assertNotNull(via, "the fixture has a via");
    int viaId = via.getId();
    removeUnfixed(board, via);

    RoutingBoard freshBoard = DsnTestFixtures.loadBoard(FIXTURE);
    removeUnfixed(freshBoard, freshBoard.getItem(viaId));

    int keptWithCutouts = 0;
    int renewed = 0;
    for (ConductionArea plane : planes) {
      PlanarArea previous = before.get(plane.getId());
      PlanarArea cached = plane.getDetailedFillArea();
      if (cached != previous) {
        renewed++;
      } else if (hasCutouts(plane, previous)) {
        // A computed fill with cutouts is a new object: the same object was kept, not recomputed.
        keptWithCutouts++;
      }
      ConductionArea freshPlane = (ConductionArea) freshBoard.getItem(plane.getId());
      assertSameShape(freshPlane.getDetailedFillArea(), cached, plane);
    }
    assertTrue(renewed > 0, "the planes around the removed via are filled again");
    assertTrue(keptWithCutouts > 0, "the planes away from the removed via keep their fill");
  }

  @Test
  void netReassignmentRenewsTheFills() throws Exception {
    RoutingBoard board = DsnTestFixtures.loadBoard(FIXTURE);
    List<ConductionArea> planes = filledPlanes(board);
    Map<Integer, PlanarArea> before = warmFillsWithJournal(board, planes);

    Via via = firstVia(board);
    assertNotNull(via, "the fixture has a via");
    assertTrue(via.removeFromNet(via.getNetNumber(0)));

    int checked = 0;
    for (ConductionArea plane : planes) {
      PlanarArea previous = before.get(plane.getId());
      if (hasCutouts(plane, previous)) {
        // a net change may turn a same-net neighbour into a foreign one, anywhere on the board
        assertNotSame(previous, plane.getDetailedFillArea(), "fill of plane " + plane.getId());
        checked++;
      }
    }
    assertTrue(checked > 0, "the fixture has planes with cutouts");
  }

  /**
   * Computes every fill, then starts the change journal: the first query after a revision does, and
   * renews the fills because the changes before it are not known.
   */
  private static Map<Integer, PlanarArea> warmFillsWithJournal(
      RoutingBoard board, List<ConductionArea> planes) {
    planes.forEach(ConductionArea::getDetailedFillArea);
    board.incrementRevision();
    Map<Integer, PlanarArea> fills = new HashMap<>();
    for (ConductionArea plane : planes) {
      fills.put(plane.getId(), plane.getDetailedFillArea());
    }
    return fills;
  }

  /** The vias of the fixture are protected: unfix the via, as a user would, to delete it. */
  private static void removeUnfixed(RoutingBoard board, Item item) {
    item.setFixedState(FixedState.UNFIXED);
    board.removeItem(item);
    assertNull(board.getItem(item.getId()), "item " + item.getId() + " is removed");
  }

  private static boolean hasCutouts(ConductionArea plane, PlanarArea fill) {
    PlanarArea outline = PlanarArea.fromArea(plane.getArea());
    return outline != null && fill.getArea() < outline.getArea() * (1 - 1e-9);
  }

  private static List<ConductionArea> filledPlanes(RoutingBoard board) {
    List<ConductionArea> planes = new ArrayList<>();
    for (Item item : board.getItems()) {
      if (item instanceof ConductionArea area && area.getIsFilled()) {
        planes.add(area);
      }
    }
    return planes;
  }

  private static Via firstVia(RoutingBoard board) {
    for (Item item : board.getItems()) {
      if (item instanceof Via via) {
        return via;
      }
    }
    return null;
  }

  private static void assertSameShape(
      PlanarArea expected, PlanarArea actual, ConductionArea plane) {
    assertEquals(expected.isEmpty(), actual.isEmpty(), "emptiness of plane " + plane.getId());
    if (expected.isEmpty()) {
      return;
    }
    double difference =
        expected.difference(actual).getArea() + actual.difference(expected).getArea();
    assertEquals(0.0, difference, 1e-6 * expected.getArea(), "fill of plane " + plane.getId());
  }
}
