package app.freerouting.board.model.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ForcedViaInserter;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.core.BoardSettingsApplier;
import app.freerouting.core.RoutingJob;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.ViaInfo;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * The default copper-to-edge clearance is capped by the smallest gap between a pin and the board
 * outline. A round pad must be measured by its circle, not by the corners of its bounding box.
 *
 * <p>The outline below has a 45 degree chamfer, x + y = 6 mm. The round pad P1 (4 mm) keeps 0.879
 * mm from it, but the lower left corner of its bounding box is only 0.051 mm away. Measured by that
 * corner, the default 0.25 mm edge clearance of the whole board was capped to 0.051 mm, and a via
 * 0.1 mm from the chamfer, anywhere along it, passed the router's check. On the PCBench board
 * kitspace_f-91w, a 4 mm round pad near a chamfer capped the edge clearance to 0.052 mm in this
 * way, and the router put a GND via 0.079 mm from another chamfer of the outline.
 */
class RoundPadEdgeClearanceCapTest {

  private static final String DSN =
      """
      (pcb round-pad-near-chamfer.dsn
        (parser (string_quote ") (space_in_quoted_tokens on))
        (resolution um 10)
        (unit um)
        (structure
          (layer F.Cu (type signal) (property (index 0)))
          (layer B.Cu (type signal) (property (index 1)))
          (boundary
            (path pcb 0  6000 0  40000 0  40000 30000  0 30000  0 6000  6000 0)
          )
          (via "Via[0-1]_600:400_um")
          (rule (width 200) (clearance 200))
        )
        (placement
          (component Round
            (place P1 5036 5036 front 0)
          )
        )
        (library
          (image Round
            (pin Round[A]Pad_4000_um 1 0 0)
          )
          (padstack Round[A]Pad_4000_um
            (shape (circle F.Cu 4000))
            (shape (circle B.Cu 4000))
            (attach off)
          )
          (padstack "Via[0-1]_600:400_um"
            (shape (circle F.Cu 600))
            (shape (circle B.Cu 600))
            (attach off)
          )
        )
        (network
          (net PAD (pins P1-1))
          (net VIA)
          (class kicad_default PAD VIA
            (circuit (use_via "Via[0-1]_600:400_um"))
            (rule (width 200) (clearance 200))
          )
        )
        (wiring)
      )
      """;

  /** Exact gap of the round pad to the chamfer: (5036 + 5036 - 6000) / sqrt(2) - 2000 um. */
  private static final double PAD_GAP_UM = (5036 + 5036 - 6000) / Math.sqrt(2) - 2000;

  @Test
  void roundPadIsMeasuredByItsCircle() {
    RoutingBoard board = loadBoard();

    double gapUm = board.getOutline().minimumPinGap() / board.communication.resolution;

    assertEquals(PAD_GAP_UM, gapUm, 0.1);
  }

  @Test
  void defaultEdgeClearanceKeepsAViaOffTheChamfer() {
    RoutingBoard board = loadBoard();
    RoutingJob job = new RoutingJob();
    job.routerSettings.copperToEdgeClearanceUm =
        DefaultSettings.DEFAULT_COPPER_TO_EDGE_CLEARANCE_UM;

    new BoardSettingsApplier().applyCopperToEdgeClearanceOverride(board, job);

    int edgeClass = board.rules.clearanceMatrix.getNo("board_edge");
    assertTrue(edgeClass > 0, "board_edge class must exist");
    assertEquals(edgeClass, board.getOutline().clearanceClassIndex());
    // A via whose copper (radius 300 um) is 100 um from the chamfer, far from the pad.
    ViaInfo via = board.rules.viaInfos.get(0);
    int viaNet = board.rules.nets.get("VIA").iterator().next().netNumber;
    int offset = (int) Math.round((300 + 100) * Math.sqrt(2) * 10);
    IntPoint center = new IntPoint(15000, 60000 - 15000 + offset);
    assertNotNull(via);
    assertFalse(
        ForcedViaInserter.check(via, center, new int[] {viaNet}, 10, 2, board, null, 1),
        "a via 0.1 mm from the board edge must not pass the 0.25 mm edge clearance");
    int expected = (int) Math.round(DefaultSettings.DEFAULT_COPPER_TO_EDGE_CLEARANCE_UM * 10);
    assertEquals(
        expected,
        board.rules.clearanceMatrix.getValue(edgeClass, 1, 0, false),
        "the pad keeps more than 0.25 mm from the outline: nothing to cap");
  }

  private static RoutingBoard loadBoard() {
    BoardReadResult result =
        DsnReader.readBoard(
            new ByteArrayInputStream(DSN.getBytes(StandardCharsets.UTF_8)), null, null);
    return (RoutingBoard) ((BoardReadResult.Success) result).board();
  }
}
