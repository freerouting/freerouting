package app.freerouting.gui.windows.board;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.JOptionPane;
import org.junit.jupiter.api.Test;

class WindowMessageConfirmTimeoutTest {

  @Test
  void zeroTimeoutReturnsDefaultOptionWithoutBlocking() {
    assertTrue(WindowMessage.confirm("Load adjacent files?", JOptionPane.YES_OPTION, 0));
    assertFalse(WindowMessage.confirm("Save rules?", JOptionPane.NO_OPTION, 0));
  }

  @Test
  void nullMessageAlwaysConfirms() {
    assertTrue(WindowMessage.confirm(null, JOptionPane.NO_OPTION, 5));
    assertTrue(WindowMessage.confirm(null, JOptionPane.NO_OPTION, 0));
  }
}
