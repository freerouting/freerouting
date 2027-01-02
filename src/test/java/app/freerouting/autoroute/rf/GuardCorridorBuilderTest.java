package app.freerouting.autoroute.rf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ViaObstacleArea;
import app.freerouting.board.model.items.WireObstacleArea;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.Net;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for two-ring GCPW guard-corridor halos and net-exempt {@link ViaObstacleArea}. */
class GuardCorridorBuilderTest {

  @Test
  void enforcesInnerGapAndOuterShoulderRingsWithGeometry() {
    LayerStructure layers = new LayerStructure(new Layer[] {new Layer("F.Cu", true)});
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
            new IntBox(0, 0, 20_000, 20_000), layers, new PolylineShape[0], 0, rules, comm);

    Net gnd = board.rules.nets.add("GND", 1, true);
    Net rf = board.rules.nets.add("RF_IN", 1, false);
    Net dig = board.rules.nets.add("SPI_CLK", 1, false);

    // Trace centered at y = 10000, halfWidth = 150
    // Gap ring: radius = 150 + 250 = 400 -> y in [9600, 10400]
    // Shoulder ring: radius = 400 + 500 = 900 -> y in [9100, 10900]
    board.insertTrace(
        new Polyline(new IntPoint[] {new IntPoint(2000, 10000), new IntPoint(18000, 10000)}),
        0,
        150,
        new int[] {rf.netNumber},
        0,
        FixedState.UNFIXED);

    GuardCorridorBuilder.Result result =
        GuardCorridorBuilder.insertCorridors(
            board, Set.of(rf.netNumber), Set.of(gnd.netNumber), 250.0, 500.0, 0);
    assertEquals(2, result.wireCorridors());
    assertEquals(2, result.viaCorridors());

    IntPoint inGap = new IntPoint(10000, 10300);
    IntPoint inShoulder = new IntPoint(10000, 10700);
    IntPoint outside = new IntPoint(10000, 11500);

    int checked = 0;
    for (Item item : board.getItems()) {
      if (item instanceof ViaObstacleArea via) {
        if ("GCPW_GAP_VIA".equals(via.name)) {
          assertTrue(via.isDrillable(rf.netNumber));
          assertFalse(via.isDrillable(gnd.netNumber));
          assertFalse(via.isDrillable(dig.netNumber));
          assertTrue(via.getArea().contains(inGap));
          assertFalse(via.getArea().contains(inShoulder));
          checked++;
        } else if ("GCPW_SHOULDER_VIA".equals(via.name)) {
          assertTrue(via.isDrillable(rf.netNumber));
          assertTrue(via.isDrillable(gnd.netNumber));
          assertFalse(via.isDrillable(dig.netNumber));
          assertTrue(via.getArea().contains(inShoulder));
          assertFalse(via.getArea().contains(outside));
          checked++;
        }
      } else if (item instanceof WireObstacleArea wire) {
        if ("GCPW_GAP_WIRE".equals(wire.name)) {
          assertFalse(wire.isTraceObstacle(rf.netNumber));
          assertTrue(wire.isTraceObstacle(gnd.netNumber));
          assertTrue(wire.isTraceObstacle(dig.netNumber));
          assertTrue(wire.getArea().contains(inGap));
          assertFalse(wire.getArea().contains(inShoulder));
          checked++;
        } else if ("GCPW_SHOULDER_WIRE".equals(wire.name)) {
          assertFalse(wire.isTraceObstacle(rf.netNumber));
          assertFalse(wire.isTraceObstacle(gnd.netNumber));
          assertTrue(wire.isTraceObstacle(dig.netNumber));
          checked++;
        }
      }
    }
    assertEquals(4, checked);
  }
}
