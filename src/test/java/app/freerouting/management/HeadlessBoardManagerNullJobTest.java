package app.freerouting.management;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.actions.ItemIdGenerator;
import app.freerouting.board.state.BoardObserverAdaptor;
import app.freerouting.io.BoardReadResult;
import app.freerouting.logger.AllowErrorLogs;
import app.freerouting.logger.FRLogger;
import java.io.InputStream;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HeadlessBoardManagerNullJobTest {

  @BeforeEach
  void setUp() {
    FRLogger.getLogEntries().clear();
  }

  @Test
  @AllowErrorLogs("Exercises fallback FRLogger.error when routingJob is null during DSN read")
  void loadFromSpecctraDsnWithNullRoutingJobReturnsIoErrorInsteadOfNpeOnException() {
    HeadlessBoardManager manager = new HeadlessBoardManager(null);
    InputStream failingStream =
        new InputStream() {
          @Override
          public int read() {
            throw new IllegalStateException("boom");
          }
        };

    BoardReadResult result =
        manager.loadFromSpecctraDsn(
            failingStream, new BoardObserverAdaptor(), new ItemIdGenerator());

    assertInstanceOf(BoardReadResult.IoError.class, result);
    assertTrue(
        Arrays.stream(FRLogger.getLogEntries().get())
            .anyMatch(s -> s.contains("There was an error while reading DSN file.")),
        "Should fall back to FRLogger.error when routingJob is null");
  }
}
