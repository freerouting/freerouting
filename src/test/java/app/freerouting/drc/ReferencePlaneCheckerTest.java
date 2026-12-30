package app.freerouting.drc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.plane.FastPlaneConnectivityGrid;
import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.Net;
import app.freerouting.settings.GlobalSettings;
import org.junit.jupiter.api.Test;

/** Unit tests for reference-plane continuity queries (#1249). */
class ReferencePlaneCheckerTest {

  @Test
  void detectsSplitPlaneVoidUnderSegment() {
    LayerStructure layers = new LayerStructure(new Layer[] {new Layer("B.Cu", true)});
    ClearanceMatrix matrix = ClearanceMatrix.getDefaultInstance(layers, 100);
    BoardRules rules = new BoardRules(layers, matrix);
    Communication comm =
        new Communication(
            Unit.UM,
            1000,
            null,
            new CoordinateTransform(1.0, 0.0, 0.0),
            new ItemIdGenerator(),
            new BoardObserverAdaptor());
    RoutingBoard board =
        new RoutingBoard(
            new IntBox(0, 0, 10_000, 10_000), layers, new PolylineShape[0], 0, rules, comm);
    Net gnd = board.rules.nets.add("GND", 1, true);

    ConductionArea ca =
        board.insertConductionArea(
            TileShape.getInstance(0, 0, 10_000, 10_000),
            0,
            new int[] {gnd.netNumber},
            0,
            false,
            FixedState.UNFIXED);

    FastPlaneConnectivityGrid grid = new FastPlaneConnectivityGrid();
    grid.init(new IntBox(0, 0, 10_000, 10_000), 1000);
    grid.rasterizeConductionArea(ca);
    grid.rasterizeObstacleShape(TileShape.getInstance(4000, 0, 6000, 10_000));

    assertTrue(grid.hasCopperAt(1500, 5000));
    assertFalse(grid.hasCopperAt(5000, 5000));
    assertEquals(1.0, grid.segmentCoverageFraction(500, 5000, 3500, 5000, 0.0), 1e-6);

    double crossing = grid.segmentCoverageFraction(500, 5000, 9500, 5000, 0.0);
    assertTrue(crossing < 0.9 && crossing > 0.5, "expected partial coverage, got " + crossing);
  }

  @Test
  void rfPlaneConstraintsFlagDefaultsToFalse() {
    assertFalse(new GlobalSettings().featureFlags.rfPlaneConstraints);
  }
}
