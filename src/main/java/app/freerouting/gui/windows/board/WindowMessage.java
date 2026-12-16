package app.freerouting.gui.windows.board;

import app.freerouting.analytics.FRTelemetry;
import app.freerouting.gui.a11y.A11y;
import app.freerouting.gui.a11y.GuiLocators;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.Timer;
import javax.swing.UIManager;

/** Startup window visible when the program is loading. */
public final class WindowMessage extends WindowBase {

  /** Creates a new instance of WindowMessage. */
  private WindowMessage(String[] messageArr) {
    super(300, 100);

    this.add(createContent(messageArr));
    this.pack();
    this.setLocation(500, 400);
    this.setVisible(true);
  }

  /**
   * Builds the message labels without constructing a top-level window.
   *
   * <p>The returned panel is the same content used by {@link #show(String)} and {@link
   * #show(String[])}, making legacy window content testable in forced-headless component tests.
   *
   * @param messageArr messages to display
   * @return a reusable message content panel
   */
  public static JPanel createContent(String[] messageArr) {
    final JPanel mainPanel = new JPanel();
    final GridBagLayout gridbag = new GridBagLayout();
    mainPanel.setLayout(gridbag);
    A11y.tag(mainPanel, GuiLocators.WINDOW_MESSAGE_CONTENT);
    A11y.describe(mainPanel, "Message content", null);

    final GridBagConstraints gridbagConstraints = new GridBagConstraints();
    gridbagConstraints.insets = new Insets(40, 40, 40, 40);
    gridbagConstraints.gridwidth = GridBagConstraints.REMAINDER;
    for (int i = 0; i < messageArr.length; i++) {
      final JLabel messageLabel = new JLabel();
      messageLabel.setText(messageArr[i]);
      A11y.tag(messageLabel, GuiLocators.windowMessageLabel(i));
      A11y.describe(messageLabel, messageArr[i], null);

      gridbag.setConstraints(messageLabel, gridbagConstraints);
      mainPanel.add(messageLabel, gridbagConstraints);
    }
    return mainPanel;
  }

  /** Displays a window with the input message at the center of the screen. */
  public static WindowMessage show(String message) {
    String[] messageArr = new String[1];
    messageArr[0] = message;
    return new WindowMessage(messageArr);
  }

  /** Displays a window with the input messages at the center of the screen. */
  public static WindowMessage show(String[] messages) {
    return new WindowMessage(messages);
  }

  /**
   * Calls a confirm dialog. Returns true, if the user confirmed the action or if message is null.
   */
  public static boolean confirm(String message) {
    return confirm(message, JOptionPane.YES_OPTION);
  }

  /**
   * Calls a confirm dialog with a default option. Returns true, if the user confirmed the action or
   * if message is null.
   */
  public static boolean confirm(String message, int defaultOption) {
    return confirm(message, defaultOption, -1);
  }

  /**
   * Calls a confirm dialog with a default option and an optional timeout in seconds.
   *
   * <p>When {@code timeoutSeconds == 0}, the default option is selected immediately without showing
   * a dialog. When {@code timeoutSeconds > 0}, a countdown timer updates the default button and
   * automatically selects it when the timer expires. Negative values disable the timeout.
   */
  public static boolean confirm(String message, int defaultOption, int timeoutSeconds) {
    if (message == null) {
      return true;
    }
    int defaultIndex = (defaultOption == JOptionPane.NO_OPTION) ? 1 : 0;
    boolean defaultConfirmed = (defaultIndex == 0);
    if (timeoutSeconds == 0) {
      FRTelemetry.buttonClicked(defaultConfirmed ? "dialog_yes" : "dialog_no", message);
      return defaultConfirmed;
    }

    ConfirmDialogModel model = createConfirmDialogModel(message, defaultOption, timeoutSeconds);
    if (model.timedButton != null) {
      JDialog dialog = model.optionPane.createDialog(null, "");
      Timer timer = createCountdownTimer(model, timeoutSeconds);
      timer.start();
      dialog.setVisible(true);
      dialog.dispose();
      timer.stop();
    } else {
      model.optionPane.createDialog(null, "").setVisible(true);
    }

    boolean confirmed = isConfirmedSelection(model);
    FRTelemetry.buttonClicked(confirmed ? "dialog_yes" : "dialog_no", message);
    return confirmed;
  }

  static ConfirmDialogModel createConfirmDialogModel(
      String message, int defaultOption, int timeoutSeconds) {
    int defaultIndex = (defaultOption == JOptionPane.NO_OPTION) ? 1 : 0;
    boolean defaultConfirmed = (defaultIndex == 0);

    String yesText = UIManager.getString("OptionPane.yesButtonText");
    if (yesText == null) {
      yesText = "Yes";
    }
    String noText = UIManager.getString("OptionPane.noButtonText");
    if (noText == null) {
      noText = "No";
    }

    Object[] options;
    JButton timedButton = null;
    String defaultLabel = defaultConfirmed ? yesText : noText;
    if (timeoutSeconds > 0) {
      timedButton = new JButton(defaultLabel + " (" + timeoutSeconds + ")");
      options =
          defaultConfirmed
              ? new Object[] {timedButton, noText}
              : new Object[] {yesText, timedButton};
    } else {
      options = new Object[] {yesText, noText};
    }

    JOptionPane optionPane =
        new JOptionPane(
            message,
            JOptionPane.QUESTION_MESSAGE,
            JOptionPane.YES_NO_OPTION,
            null,
            options,
            options[defaultIndex]);

    Object defaultOptionValue = options[defaultIndex];
    if (timedButton != null) {
      timedButton.addActionListener(_ -> optionPane.setValue(defaultOptionValue));
    }

    return new ConfirmDialogModel(
        optionPane, options[0], defaultOptionValue, timedButton, defaultLabel);
  }

  static Timer createCountdownTimer(ConfirmDialogModel model, int timeoutSeconds) {
    return new Timer(
        1000,
        new java.awt.event.ActionListener() {
          private int secondsLeft = timeoutSeconds;

          @Override
          public void actionPerformed(java.awt.event.ActionEvent e) {
            if (--secondsLeft > 0) {
              model.timedButton.setText(model.defaultLabel + " (" + secondsLeft + ")");
            } else {
              model.optionPane.setValue(model.defaultOptionValue);
            }
          }
        });
  }

  static boolean isConfirmedSelection(ConfirmDialogModel model) {
    return model.yesOptionValue.equals(model.optionPane.getValue());
  }

  static final class ConfirmDialogModel {
    final JOptionPane optionPane;
    final Object yesOptionValue;
    final Object defaultOptionValue;
    final JButton timedButton;
    final String defaultLabel;

    ConfirmDialogModel(
        JOptionPane optionPane,
        Object yesOptionValue,
        Object defaultOptionValue,
        JButton timedButton,
        String defaultLabel) {
      this.optionPane = optionPane;
      this.yesOptionValue = yesOptionValue;
      this.defaultOptionValue = defaultOptionValue;
      this.timedButton = timedButton;
      this.defaultLabel = defaultLabel;
    }
  }

  /** Calls a dialog with an ok-button. */
  public static void ok(String message) {
    JOptionPane.showMessageDialog(null, message);
  }
}
