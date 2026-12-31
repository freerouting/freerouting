package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Layer;
import app.freerouting.board.model.structure.LayerStructure;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.board.state.Communication;
import app.freerouting.core.library.Packages;
import app.freerouting.core.library.Padstack;
import app.freerouting.core.library.Padstacks;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.Net;
import app.freerouting.settings.GlobalSettings;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Unit tests for deterministic post-route ground via stitching (#1251). */
class GroundViaStitcherTest {

  @Test
  void stitchesBothSidesAndSkipsBlockedCandidates() {
    LayerStructure layers =
        new LayerStructure(new Layer[] {new Layer("F.Cu", true), new Layer("B.Cu", true)});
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
    board.library.padstacks = new Padstacks(layers);
    board.library.packages = new Packages(board.library.padstacks);
    ConvexShape[] shapes =
        new ConvexShape[] {
          TileShape.getInstance(-150, -150, 150, 150), TileShape.getInstance(-150, -150, 150, 150)
        };
    Padstack viaPadstack = board.library.padstacks.add("StitchVia", shapes, true, false);

    Net gnd = board.rules.nets.add("GND", 1, true);
    Net rf = board.rules.nets.add("RF_IN", 1, false);
    Net blocker = board.rules.nets.add("SPI_CLK", 1, false);

    // RF trace from x = 4000 to x = 14000 at y = 10000
    board.insertTrace(
        new Polyline(new IntPoint[] {new IntPoint(4000, 10000), new IntPoint(14000, 10000)}),
        0,
        150,
        new int[] {rf.netNumber},
        0,
        FixedState.UNFIXED);

    // Blocking trace passing along the positive-side row at y = 11000
    board.insertTrace(
        new Polyline(new IntPoint[] {new IntPoint(6000, 11000), new IntPoint(10000, 11000)}),
        0,
        150,
        new int[] {blocker.netNumber},
        0,
        FixedState.UNFIXED);

    GroundViaStitcher.Report report =
        GroundViaStitcher.stitch(
            board, Set.of(rf.netNumber), gnd.netNumber, viaPadstack, 0, 2000.0, 1000.0);

    // 6 stations along 10 mm at 2 mm pitch -> 12 candidates total; blocker skips positive-side
    // stations at x = 6000, 8000, 10000.
    assertTrue(report.viasPlaced() >= 6, "expected fence vias placed, got " + report.viasPlaced());
    assertTrue(
        report.candidatesSkipped() >= 2,
        "expected blocked candidates skipped, got " + report.candidatesSkipped());
    assertEquals(report.candidatesSkipped(), report.gaps().size());
    assertTrue(report.formatSummary().contains("via(s) placed"));
  }

  @Test
  void groundViaStitchingFlagDefaultsToFalse() {
    assertFalse(new GlobalSettings().featureFlags.groundViaStitching);
  }
}
