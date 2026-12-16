package app.freerouting.gui.workspace.progress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.gui.a11y.GuiA11yHarness;
import app.freerouting.gui.a11y.GuiLocators;
import app.freerouting.gui.board.BoardPanelStatus;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("gui")
class ScreenMessagesTest {

  @Test
  void constructorClearsInitialStatusPlaceholderWhilePreservingAccessibleName() {
    BoardPanelStatus statusBar = GuiA11yHarness.onEdt(() -> new BoardPanelStatus(Locale.ENGLISH));

    GuiA11yHarness.onEdt(
        () -> {
          ScreenMessages messages =
              new ScreenMessages(
                  statusBar.errorLabel,
                  statusBar.warningLabel,
                  statusBar.statusMessage,
                  statusBar.additionalMessage,
                  statusBar.currentLayer,
                  statusBar.currentBoardScore,
                  statusBar.mousePosition,
                  statusBar.unitLabel,
                  Locale.ENGLISH);

          assertTrue(
              statusBar.statusMessage.getText().isBlank(),
              "Status bar message should start blank instead of showing placeholder text");
          assertTrue(
              statusBar.additionalMessage.getText().isBlank(),
              "Additional status field should start blank");
          assertEquals(
              "Status line",
              GuiA11yHarness.accessibleName(
                  GuiA11yHarness.findByLocator(statusBar, GuiLocators.STATUS_MESSAGE)),
              "Accessible name for status.message must remain intact");

          messages.setStatusMessage("Autorouter is running");
          assertEquals("Autorouter is running", statusBar.statusMessage.getText());

          messages.setStatusMessage("");
          assertEquals("", statusBar.statusMessage.getText());
        });
  }
}
