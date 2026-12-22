package app.freerouting.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.freerouting.board.model.structure.Unit;
import app.freerouting.gui.a11y.GuiA11yHarness;
import app.freerouting.gui.a11y.GuiLocators;
import app.freerouting.gui.windows.board.WindowRoutingSummary;
import app.freerouting.gui.workspace.progress.RoutingSummaryData;
import app.freerouting.settings.GlobalSettings;
import java.awt.Component;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.accessibility.AccessibleRole;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Accessibility and component behavior test for WindowRoutingSummary. */
@Tag("gui")
class WindowRoutingSummaryA11yTest {

  @Test
  void englishRoutingSummaryPanelIsAccessible() {
    GlobalSettings settings = new GlobalSettings();
    RoutingSummaryData data =
        new RoutingSummaryData(24, 0, 0, 0.0, 12, 142.5, Unit.MM, 8.4, 998.5f, false);
    AtomicBoolean closed = new AtomicBoolean(false);

    JPanel panel =
        GuiA11yHarness.onEdt(
            () ->
                WindowRoutingSummary.createPanel(
                    data, settings, Locale.ENGLISH, () -> closed.set(true)));

    GuiA11yHarness.onEdt(
        () -> {
          Component root = GuiA11yHarness.findByLocator(panel, GuiLocators.ROUTING_SUMMARY_DIALOG);
          assertNotNull(root);
          GuiA11yHarness.requireAccessibleName(root, GuiLocators.ROUTING_SUMMARY_DIALOG);

          Component donateBtn =
              GuiA11yHarness.findByLocator(panel, GuiLocators.ROUTING_SUMMARY_DONATE_BUTTON);
          GuiA11yHarness.requireRole(
              donateBtn, GuiLocators.ROUTING_SUMMARY_DONATE_BUTTON, AccessibleRole.PUSH_BUTTON);

          Component closeBtn =
              GuiA11yHarness.findByLocator(panel, GuiLocators.ROUTING_SUMMARY_CLOSE_BUTTON);
          GuiA11yHarness.requireRole(
              closeBtn, GuiLocators.ROUTING_SUMMARY_CLOSE_BUTTON, AccessibleRole.PUSH_BUTTON);

          Component showCheckbox =
              GuiA11yHarness.findByLocator(panel, GuiLocators.ROUTING_SUMMARY_SHOW_CHECKBOX);
          GuiA11yHarness.requireRole(
              showCheckbox, GuiLocators.ROUTING_SUMMARY_SHOW_CHECKBOX, AccessibleRole.CHECK_BOX);
          assertTrue(((JCheckBox) showCheckbox).isSelected());

          ((JButton) closeBtn).doClick();
          assertTrue(closed.get());

          GuiA11yHarness.requireNoLeakedGuiResources();
        });
  }

  @Test
  void hungarianRoutingSummaryPanelKeepsStableLocators() {
    GlobalSettings settings = new GlobalSettings();
    RoutingSummaryData data =
        new RoutingSummaryData(10, 2, 1, 0.15, 5, 55.2, Unit.MM, 3.1, 950.0f, true);

    JPanel panel =
        GuiA11yHarness.onEdt(
            () -> WindowRoutingSummary.createPanel(data, settings, Locale.of("hu"), () -> {}));

    GuiA11yHarness.onEdt(
        () -> {
          Component root = GuiA11yHarness.findByLocator(panel, GuiLocators.ROUTING_SUMMARY_DIALOG);
          assertNotNull(root);
          assertEquals("Nyomvonalvezetési összegzés", GuiA11yHarness.accessibleName(root));
          GuiA11yHarness.requireNoLeakedGuiResources();
        });
  }

  @Test
  void formatsTotalTraceLengthWithThousandSeparator() {
    GlobalSettings settings = new GlobalSettings();
    RoutingSummaryData data =
        new RoutingSummaryData(38, 2, 10, 59.5, 25, 538060.42, Unit.UM, 24.8, 959.18f, false);

    JPanel panel =
        GuiA11yHarness.onEdt(
            () -> WindowRoutingSummary.createPanel(data, settings, Locale.US, () -> {}));

    GuiA11yHarness.onEdt(
        () -> {
          boolean found = false;
          for (Component comp : panel.getComponents()) {
            if (comp instanceof JLabel label && "538,060.42 um".equals(label.getText())) {
              found = true;
              break;
            }
          }
          assertTrue(found, "Expected label with thousand separator '538,060.42 um'");
          GuiA11yHarness.requireNoLeakedGuiResources();
        });
  }

  @Test
  void formatsDecouplingSummaryMetrics() {
    GlobalSettings settings = new GlobalSettings();
    RoutingSummaryData.DecouplingSummaryItem decouplingItem =
        new RoutingSummaryData.DecouplingSummaryItem(8, 6, 0, 12, 10, 2, 0, 12.45);
    RoutingSummaryData data =
        new RoutingSummaryData(
            38, 0, 0, 0.0, 25, 500.0, Unit.MM, 15.2, 980.0f, false, decouplingItem);

    JPanel panel =
        GuiA11yHarness.onEdt(
            () -> WindowRoutingSummary.createPanel(data, settings, Locale.US, () -> {}));

    GuiA11yHarness.onEdt(
        () -> {
          boolean foundStraps = false;
          boolean foundVias = false;
          for (Component comp : panel.getComponents()) {
            if (comp instanceof JLabel label) {
              if ("6 (12.45 mm)".equals(label.getText())) {
                foundStraps = true;
              }
              if ("12 (10 coupled, 2 fallback)".equals(label.getText())) {
                foundVias = true;
              }
            }
          }
          assertTrue(foundStraps, "Expected decoupling straps label '6 (12.45 mm)'");
          assertTrue(foundVias, "Expected decoupling vias label '12 (10 coupled, 2 fallback)'");
          GuiA11yHarness.requireNoLeakedGuiResources();
        });
  }

  @Test
  void buildDonateUriIncludesAttributionAndLanguage() {
    assertEquals(
        "https://www.freerouting.app/donate.html?utm_source=app&utm_medium=routing_summary&lang=zh",
        WindowRoutingSummary.buildDonateUri("routing_summary", Locale.SIMPLIFIED_CHINESE)
            .toString());
    assertEquals(
        "https://www.freerouting.app/donate.html?utm_source=app&utm_medium=help_menu&lang=en",
        WindowRoutingSummary.buildDonateUri("help_menu", null).toString());
  }
}
