package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.Freerouting;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.optimize.StepSlider;
import app.freerouting.board.optimize.ViaNudger;
import app.freerouting.board.optimize.ViaOptimizer;
import app.freerouting.core.library.Padstack;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.Polyline;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.Net;
import app.freerouting.settings.GlobalSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsMerger;
import app.freerouting.settings.sources.CliSettings;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Unit tests for coupled differential-pair routing configuration, indexing, and guards. */
class DifferentialPairRouteOrderTest {

  @BeforeEach
  void setUp() {
    Freerouting.globalSettings = new GlobalSettings();
  }

  @Test
  @DisplayName(
      "coupledDiffPairRouting keeps RouterSettings nullable invariant and honors CLI override")
  void coupledDiffPairRoutingSettingFollowsNullabilityAndCliOverride() {
    RouterSettings emptySource = new RouterSettings();
    assertNull(
        emptySource.coupledDiffPairRouting,
        "RouterSettings.coupledDiffPairRouting must remain nullable with no inline initializer");

    CliSettings cliDisable =
        new CliSettings(new String[] {"--router.coupled_diff_pair_routing=false"});

    SettingsMerger merger = new SettingsMerger(new DefaultSettings(), cliDisable);
    RouterSettings merged = merger.merge();
    assertFalse(merged.isCoupledDiffPairRoutingEnabled());

    RouterSettings defaults = new DefaultSettings().getSettings();
    assertTrue(defaults.isCoupledDiffPairRoutingEnabled());
  }

  @Test
  @DisplayName(
      "isCoupledNet and optimizer guards protect coupled diff-pair geometry while sparing unconstrained pairs")
  void coupledDiffPairGuardsProtectTracesAndVias() {
    String dsn =
        """
        (pcb guard_test.dsn
          (parser (string_quote ") (space_in_quoted_tokens on))
          (resolution um 10)
          (unit um)
          (structure
            (layer F.Cu (type signal) (property (index 0) (z_mm 0.0)))
            (layer B.Cu (type signal) (property (index 1) (z_mm 1.6)))
            (boundary (path pcb 0  0 0  40000 0  40000 40000  0 40000  0 0))
            (via ViaDefault)
            (rule (width 200) (clearance 200))
          )
          (placement
            (component PAD
              (place U1 5000 10000 front 0)
              (place U2 25000 10000 front 0)
            )
          )
          (library
            (image PAD
              (pin CirclePad 1 0 0)
              (pin CirclePad 2 0 1000)
            )
            (padstack CirclePad
              (shape (circle F.Cu 600))
              (attach off)
            )
            (padstack ViaDefault
              (shape (circle F.Cu 500))
              (shape (circle B.Cu 500))
              (attach off)
            )
          )
          (network
            (pair (nets USB_P USB_N (gap 200)))
            (net USB_P (pins U1-1 U2-1))
            (net USB_N (pins U1-2 U2-2))
            (net SINGLE_A (pins U1-1))
          )
        )
        """;

    var in = new ByteArrayInputStream(dsn.getBytes(StandardCharsets.UTF_8));
    BoardReadResult readResult = DsnReader.readBoard(in, null, null);
    RoutingBoard board = (RoutingBoard) ((BoardReadResult.Success) readResult).board();

    Net usbPos = board.rules.nets.get("USB_P").iterator().next();
    Net single = board.rules.nets.get("SINGLE_A").iterator().next();
    assertTrue(board.rules.differentialPairs.isCoupledNet(usbPos.netNumber));
    assertFalse(board.rules.differentialPairs.isCoupledNet(single.netNumber));

    // Verify unconstrained check on isolated net returns false
    assertFalse(board.rules.differentialPairs.isCoupledNet(single.netNumber));

    // Insert a staircased UNFIXED coupled trace and an intermediate via on USB_P
    Polyline stair =
        new Polyline(
            new Point[] {
              new IntPoint(5000, 10000),
              new IntPoint(12000, 10000),
              new IntPoint(13000, 11000),
              new IntPoint(20000, 11000)
            });
    board.insertTrace(stair, 0, 100, new int[] {usbPos.netNumber}, 1, FixedState.UNFIXED);

    Padstack viaPadstack = board.library.getViaPadstack(0);
    Via insertedVia =
        board.insertVia(
            viaPadstack,
            new IntPoint(20000, 11000),
            new int[] {usbPos.netNumber},
            1,
            FixedState.UNFIXED,
            false);

    double lengthBefore = usbPos.getTraceLength();

    // Run StepSlider, ViaNudger, optChangedArea, and ViaOptimizer: coupled USB_P must stay
    // untouched
    StepSlider.Result sliderRes = StepSlider.run(board, 200, null);
    ViaNudger.Result nudgerRes = ViaNudger.run(board, 200, null);
    board.startMarkingChangedArea();
    board.optChangedArea(new int[0], null, 200, null, null);

    assertEquals(0, sliderRes.acceptedMoves(), "StepSlider must not slide coupled diff pairs");
    assertEquals(0, nudgerRes.acceptedMoves(), "ViaNudger must not move coupled diff-pair vias");
    assertFalse(
        ViaOptimizer.optViaLocation(board, insertedVia, null, 200, 5),
        "ViaOptimizer must not relocate coupled diff-pair vias independently");
    assertEquals(lengthBefore, usbPos.getTraceLength(), 1e-6);
  }
}
