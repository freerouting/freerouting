package app.freerouting.gui.menus;

import app.freerouting.analytics.FRTelemetry;
import app.freerouting.gui.board.BoardFrame;
import app.freerouting.util.TextManager;
import javax.swing.JMenu;
import javax.swing.JMenuItem;

/** Creates the rules menu of a board frame. */
public final class BoardMenuRules extends JMenu {

  private final BoardFrame boardFrame;
  private final TextManager tm;

  /** Creates a new instance of BoardRulesMenu. */
  private BoardMenuRules(BoardFrame boardFrame) {
    this.boardFrame = boardFrame;
    tm = new TextManager(this.getClass(), boardFrame.getLocale());
  }

  /** Returns a new windows menu for the board frame. */
  public static BoardMenuRules getInstance(BoardFrame boardFrame) {
    final BoardMenuRules rulesMenu = new BoardMenuRules(boardFrame);

    rulesMenu.setText(rulesMenu.tm.getText("rules"));

    JMenuItem rulesClearanceMenuitem = new JMenuItem();
    rulesClearanceMenuitem.setText(rulesMenu.tm.getText("clearanceMatrix"));
    rulesClearanceMenuitem.addActionListener(
        _ -> rulesMenu.boardFrame.clearanceMatrixWindow.setVisible(true));
    rulesClearanceMenuitem.addActionListener(
        _ -> FRTelemetry.buttonClicked("rulesClearanceMenuitem", rulesClearanceMenuitem.getText()));
    rulesMenu.add(rulesClearanceMenuitem);

    JMenuItem rulesViasMenuitem = new JMenuItem();
    rulesViasMenuitem.setText(rulesMenu.tm.getText("vias"));
    rulesViasMenuitem.addActionListener(_ -> rulesMenu.boardFrame.viaWindow.setVisible(true));
    rulesViasMenuitem.addActionListener(
        _ -> FRTelemetry.buttonClicked("rulesViasMenuitem", rulesViasMenuitem.getText()));
    rulesMenu.add(rulesViasMenuitem);

    JMenuItem rulesNetsMenuitem = new JMenuItem();
    rulesNetsMenuitem.setText(rulesMenu.tm.getText("nets"));
    rulesNetsMenuitem.addActionListener(_ -> rulesMenu.boardFrame.netInfoWindow.setVisible(true));
    rulesNetsMenuitem.addActionListener(
        _ -> FRTelemetry.buttonClicked("rulesNetsMenuitem", rulesNetsMenuitem.getText()));
    rulesMenu.add(rulesNetsMenuitem);

    JMenuItem rulesNetClassMenuitem = new JMenuItem();
    rulesNetClassMenuitem.setText(rulesMenu.tm.getText("netClasses"));
    rulesNetClassMenuitem.addActionListener(
        _ -> rulesMenu.boardFrame.editNetRulesWindow.setVisible(true));
    rulesNetClassMenuitem.addActionListener(
        _ -> FRTelemetry.buttonClicked("rulesNetClassMenuitem", rulesNetClassMenuitem.getText()));
    rulesMenu.add(rulesNetClassMenuitem);

    JMenuItem rulesLengthTuningMenuitem = new JMenuItem();
    rulesLengthTuningMenuitem.setText(rulesMenu.tm.getText("lengthTuning"));
    rulesLengthTuningMenuitem.addActionListener(
        _ -> {
          if (rulesMenu.boardFrame.lengthTuningWindow != null) {
            rulesMenu.boardFrame.lengthTuningWindow.refresh();
            rulesMenu.boardFrame.lengthTuningWindow.setVisible(true);
          }
        });
    rulesLengthTuningMenuitem.addActionListener(
        _ ->
            FRTelemetry.buttonClicked(
                "rulesLengthTuningMenuitem", rulesLengthTuningMenuitem.getText()));
    rulesMenu.add(rulesLengthTuningMenuitem);

    return rulesMenu;
  }
}
