package app.freerouting.autoroute.pipeline;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.autoroute.BoardHistory;
import org.junit.jupiter.api.Test;

class AutorouteBatchLoopTest {

  @Test
  void deepRestoreFiresAtHistoryCap() {
    assertFalse(AutorouteBatchLoop.deepRestoreExhausted(BoardHistory.MAX_HISTORY_SIZE - 1));
    assertTrue(AutorouteBatchLoop.deepRestoreExhausted(BoardHistory.MAX_HISTORY_SIZE));
    assertTrue(AutorouteBatchLoop.deepRestoreExhausted(BoardHistory.MAX_HISTORY_SIZE + 1));
    assertFalse(AutorouteBatchLoop.deepRestoreExhausted(-1));
  }
}
