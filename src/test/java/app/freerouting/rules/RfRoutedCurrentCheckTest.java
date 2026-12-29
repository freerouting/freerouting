package app.freerouting.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class RfRoutedCurrentCheckTest {

  @Test
  void narrowRoutedTraceWarnsAndLeavesTheClassWidthUnchanged() {
    RoutingBoard board = load(boardDsn());
    board.rules.setPhysicalStackup(
        new BoardPhysicalStackup(
            java.util.List.of(
                new BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            java.util.List.of(
                new BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "core",
                    java.util.List.of(
                        new BoardPhysicalStackup.DielectricSublayer(1600.0, "FR4", 4.4, 0.02))))));
    RfBoardSetup.apply(board, true, 20.0, null, false);
    Net net = board.rules.nets.get("ANT", 1);
    double classWidth =
        PhysicalLengthUnits.boardToMm(
                2.0 * net.getNetClass().getTraceHalfWidth(0), board.communication)
            * 1000.0;
    int half = Math.max(1, (int) Math.round(board.communication.physicalToBoard(50.0, Unit.UM)));
    PolylineTrace trace =
        board.insertTraceWithoutCleaning(
            new Polyline(new IntPoint[] {point(board, 2000, 5000), point(board, 8000, 5000)}),
            0,
            half,
            new int[] {net.netNumber},
            net.getNetClass().getTraceClearanceClass(),
            FixedState.UNFIXED);
    assertNotNull(trace);

    RfRoutedCurrentCheck.Result routed =
        RfRoutedCurrentCheck.narrowest(board, board.rules.getRfNetResults().get(0), 20.0, null);
    assertNotNull(routed);
    assertEquals(100.0, routed.narrowestWidthUm(), 5.0);
    assertTrue(routed.limitAmpere() < board.rules.getRfNetResults().get(0).currentAmpere());
    RfRoutedCurrentCheck.report(board, 20.0, null);
    assertEquals(
        classWidth,
        PhysicalLengthUnits.boardToMm(
                2.0 * net.getNetClass().getTraceHalfWidth(0), board.communication)
            * 1000.0,
        1e-6);
  }

  @Test
  void snapshotDropsRfResultsAndRestoreBringsThemBack() {
    RoutingBoard board = load(boardDsn());
    RfBoardSetup.apply(board, true, 20.0, null, false);
    java.util.List<RfNetResult> saved = board.rules.getRfNetResults();
    assertFalse(saved.isEmpty());
    RoutingBoard restored =
        (RoutingBoard) app.freerouting.board.facade.BasicBoard.deserialize(board.serialize(false));
    assertTrue(restored.rules.getRfNetResults().isEmpty());
    RfBoardSetup.restoreResultsIfMissing(restored, saved);
    assertEquals(saved.size(), restored.rules.getRfNetResults().size());
    assertEquals("ANT", restored.rules.getRfNetResults().get(0).netName());
  }

  @Test
  void routingKeepsRfResultsOnTheReturnedBoard() throws Exception {
    app.freerouting.settings.RouterSettings settings =
        new app.freerouting.settings.sources.DefaultSettings().getSettings();
    settings.autorouter.maxPasses = 2;
    settings.setOptimizerEnabled(false);
    app.freerouting.core.facade.HeadlessRoutingSession session =
        app.freerouting.core.facade.HeadlessRoutingSession.builder()
            .designBytes(boardDsn().getBytes(StandardCharsets.UTF_8))
            .designName("rf.dsn")
            .settings(settings)
            .prepare();
    assertFalse(session.board().rules.getRfNetResults().isEmpty());
    app.freerouting.core.facade.HeadlessRoutingResult result =
        session.route(null, null, false, false);
    assertNotNull(result.board());
    assertFalse(result.board().rules.getRfNetResults().isEmpty());
    assertEquals("ANT", result.board().rules.getRfNetResults().get(0).netName());
  }

  private static IntPoint point(RoutingBoard board, double xUm, double yUm) {
    int x = (int) Math.round(board.communication.physicalToBoard(xUm, Unit.UM));
    int y = (int) Math.round(board.communication.physicalToBoard(yUm, Unit.UM));
    return new IntPoint(x, y);
  }

  private static RoutingBoard load(String dsn) {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8)), null, null);
    assertTrue(result instanceof BoardReadResult.Success);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }

  private static String boardDsn() {
    return """
    (pcb rf.dsn
      (parser
        (string_quote ")
        (space_in_quoted_tokens on)
      )
      (resolution um 10)
      (unit um)
      (structure
        (layer F.Cu
          (type signal)
          (property
            (index 0)
          )
        )
        (boundary
          (path pcb 0  0 0  10000 0  10000 10000  0 10000  0 0)
        )
        (rule
          (width 250)
          (clearance 200)
        )
      )
      (placement
        (component PAD
          (place U1 2000 5000 front 0)
          (place U2 8000 5000 front 0)
        )
      )
      (library
        (image PAD
          (pin CirclePad_F_800_um 1 0 0)
        )
        (padstack CirclePad_F_800_um
          (shape (circle F.Cu 800))
          (attach off)
        )
      )
      (network
        (net ANT (pins U1-1 U2-1))
        (class RF_145MHz_100R_3A7 ANT
        )
      )
    )
    """;
  }
}
