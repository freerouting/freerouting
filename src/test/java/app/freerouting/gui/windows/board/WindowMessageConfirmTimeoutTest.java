package app.freerouting.gui.windows.board;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import javax.swing.JOptionPane;
import javax.swing.Timer;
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

  @Test
  void positiveTimeoutCountsDownAndSelectsYesDefaultOnExpiry() {
    WindowMessage.ConfirmDialogModel model =
        WindowMessage.createConfirmDialogModel("Load?", JOptionPane.YES_OPTION, 2);
    assertNotNull(model.timedButton);
    assertEquals(model.defaultLabel + " (2)", model.timedButton.getText());
    assertFalse(WindowMessage.isConfirmedSelection(model));

    Timer timer = WindowMessage.createCountdownTimer(model, 2);
    ActionListener tick = timer.getActionListeners()[0];
    tick.actionPerformed(new ActionEvent(timer, ActionEvent.ACTION_PERFORMED, "tick"));
    assertEquals(model.defaultLabel + " (1)", model.timedButton.getText());
    assertEquals(JOptionPane.UNINITIALIZED_VALUE, model.optionPane.getValue());

    tick.actionPerformed(new ActionEvent(timer, ActionEvent.ACTION_PERFORMED, "tick"));
    assertTrue(WindowMessage.isConfirmedSelection(model));
  }

  @Test
  void positiveTimeoutCountsDownAndSelectsNoDefaultOnExpiry() {
    WindowMessage.ConfirmDialogModel model =
        WindowMessage.createConfirmDialogModel("Save?", JOptionPane.NO_OPTION, 1);
    assertNotNull(model.timedButton);
    assertEquals(model.defaultLabel + " (1)", model.timedButton.getText());

    Timer timer = WindowMessage.createCountdownTimer(model, 1);
    timer.getActionListeners()[0].actionPerformed(
        new ActionEvent(timer, ActionEvent.ACTION_PERFORMED, "tick"));
    assertEquals(model.defaultOptionValue, model.optionPane.getValue());
    assertFalse(WindowMessage.isConfirmedSelection(model));
  }
}
