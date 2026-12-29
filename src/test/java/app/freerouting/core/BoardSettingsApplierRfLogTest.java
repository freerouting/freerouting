package app.freerouting.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.logger.FRLogger;
import app.freerouting.logger.LogEntry;
import app.freerouting.settings.sources.DefaultSettings;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
}
