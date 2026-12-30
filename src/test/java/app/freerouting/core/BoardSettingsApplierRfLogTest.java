package app.freerouting.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.kicad.KiCadBoardZones;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.logger.FRLogger;
import app.freerouting.logger.LogEntry;
import app.freerouting.rules.BoardPhysicalStackup;
import app.freerouting.rules.Net;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class BoardSettingsApplierRfLogTest {

  @Test
  void rfSetupMessagesAreLoggedOnceAcrossTwoPasses() {
    RoutingBoard board = load(boardDsn());
    RoutingJob job = new RoutingJob();
    job.routerSettings = new DefaultSettings().getSettings();
    BoardSettingsApplier applier = new BoardSettingsApplier();
    FRLogger.getLogEntries().clear();
    Instant start = Instant.now().minusMillis(1);
    applier.applyAll(board, job);
    int afterFirst = countClassSummaries(start);
    applier.applyRfNetSettings(board, job);
    assertEquals(1, afterFirst);
    assertEquals(1, countClassSummaries(start));
    assertTrue(board.rules.isRfSetupLogging());
  }

  @Test
  void disabledRfFeaturesSkipRfSetup() {
    RoutingBoard board = load(boardDsn());
    RoutingJob job = new RoutingJob();
    job.routerSettings = new DefaultSettings().getSettings();
    job.routerSettings.rf.enabled = false;
    new BoardSettingsApplier().applyRfNetSettings(board, job);
    assertTrue(board.rules.getRfNetResults().isEmpty());
  }

  @Test
  void defaultSettingsUseTheCoplanarWidth() {
    RoutingBoard board = twoLayerBoard();
    RoutingJob job = groundedJob();
    job.routerSettings.rf.deriveWidthsFromStackup = true;
    new BoardSettingsApplier().applyRfNetSettings(board, job);
    double width = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);
    assertEquals(341.0, width, 341.0 * 0.05);
  }

  @Test
  void missingGroundBesideTraceActsAsIgnore() {
    RoutingBoard board = twoLayerBoard();
    RoutingJob job = groundedJob();
    job.routerSettings.rf.deriveWidthsFromStackup = true;
    job.routerSettings.rf.groundBesideTrace = null;
    new BoardSettingsApplier().applyRfNetSettings(board, job);
    double width = classWidthUm(board, board.rules.nets.get("ANT", 1), 0);
    assertEquals(356.0, width, 8.0);
    assertTrue(
        board.rules.getRfNetResults().get(0).warnings().stream()
            .anyMatch(text -> text.contains("KiCad fill clearance")));
  }

  private static int countClassSummaries(Instant start) {
    int count = 0;
    for (LogEntry entry : FRLogger.getLogEntries().getEntries(start, null)) {
      if (entry.getMessage() != null
          && entry.getMessage().contains("RF class 'RF_50R'")
          && entry.getMessage().contains("net(s) with impedance")) {
        count++;
      }
    }
    return count;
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
            (class RF_50R ANT
            )
          )
        )
        """;
  }

  private static RoutingJob groundedJob() {
    RoutingJob job = new RoutingJob();
    job.routerSettings = new DefaultSettings().getSettings();
    job.kicadBoardZones =
        KiCadBoardZones.parse(
            "(kicad_pcb (version 20260206) (generator \"pcbnew\")\n"
                + " (zone (net \"GND\") (layer \"F.Cu\") (uuid \"a\") (hatch edge 0.5)\n"
                + "  (connect_pads yes (clearance 0.25)) (min_thickness 0.25)\n"
                + "  (fill yes (thermal_gap 0.5) (thermal_bridge_width 0.5))\n"
                + "  (polygon (pts (xy 0 0) (xy 10 0) (xy 10 10) (xy 0 10))))\n"
                + " (zone (net \"GND\") (layer \"B.Cu\") (uuid \"b\") (hatch edge 0.5)\n"
                + "  (connect_pads yes (clearance 0.25)) (min_thickness 0.25)\n"
                + "  (fill yes (thermal_gap 0.5) (thermal_bridge_width 0.5))\n"
                + "  (polygon (pts (xy 0 0) (xy 10 0) (xy 10 10) (xy 0 10)))))",
            "board.kicad_pcb");
    return job;
  }

  private static RoutingBoard twoLayerBoard() {
    String dsn =
        """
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
            (layer B.Cu
              (type signal)
              (property
                (index 1)
              )
            )
            (boundary
              (path pcb 0  0 0  10000 0  10000 10000  0 10000  0 0)
            )
            (rule
              (width 250)
              (clearance 250)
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
            (net GND)
            (class RF_145MHz_50R ANT
            )
          )
        )
        """;
    RoutingBoard board = load(dsn);
    board.rules.setPhysicalStackup(
        new BoardPhysicalStackup(
            List.of(
                new BoardPhysicalStackup.CopperLayer("F.Cu", 35.0),
                new BoardPhysicalStackup.CopperLayer("B.Cu", 35.0)),
            List.of(
                new BoardPhysicalStackup.DielectricLayer(
                    "dielectric 1",
                    "core",
                    List.of(
                        new BoardPhysicalStackup.DielectricSublayer(210.4, "FR4", 4.3, 0.02))))));
    return board;
  }

  private static double classWidthUm(RoutingBoard board, Net net, int layer) {
    int half = net.getNetClass().getTraceHalfWidth(layer);
    return PhysicalLengthUnits.boardToMm(2.0 * half, board.communication) * 1000.0;
  }
}
