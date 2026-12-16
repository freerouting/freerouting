package app.freerouting.gui.windows.board;

import app.freerouting.autoroute.FailureReason;
import app.freerouting.autoroute.RoutingFailureLog;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.drc.AirLine;
import app.freerouting.gui.board.BoardFrame;
import app.freerouting.gui.workspace.progress.RatsNest;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** Displays incomplete connections on the current board. */
public class WindowIncompletes extends WindowObjectListWithFilter {

  /** Creates a new instance of IncompletesWindow. */
  public WindowIncompletes(BoardFrame boardFrame) {
    super(boardFrame);
    setLanguage(boardFrame.getLocale());

    this.setTitle(tm.getText("incompletes"));
    this.listEmptyMessage.setText(tm.getText("routeCompleted"));
  }

  /** Fills the list with the board incompletes. */
  @Override
  protected void fillList() {
    RatsNest ratsnest = boardFrame.boardPanel.boardHandling.getRatsnest();
    AirLine[] sortedArr = ratsnest.getAirlines();
    RoutingBoard board = boardFrame.boardPanel.boardHandling.getRoutingBoard();
    RoutingFailureLog failureLog = board != null ? board.failureLog : null;
    Locale locale = boardFrame.getLocale();

    Arrays.sort(sortedArr);
    for (int i = 0; i < sortedArr.length; i++) {
      AirLine airline = sortedArr[i];
      FailureReason reason = null;
      if (failureLog != null && airline != null) {
        String netName = airline.net != null ? airline.net.name : null;
        reason =
            failureLog.resolveConnectionFailureReason(airline.fromItem, airline.toItem, netName);
      }
      this.addToList(new AirLineInfo(airline, reason, locale));
    }
    this.list.setVisibleRowCount(Math.min(sortedArr.length, DEFAULT_TABLE_SIZE));
  }

  @Override
  protected void selectInstances() {
    List<Object> selectedIncompletes = list.getSelectedValuesList();
    if (selectedIncompletes.isEmpty()) {
      return;
    }
    Set<Item> selectedItems = new TreeSet<>();
    for (int i = 0; i < selectedIncompletes.size(); i++) {
      AirLineInfo currentInfo = (AirLineInfo) selectedIncompletes.get(i);
      AirLine currentAirline = currentInfo.airline();
      selectedItems.add(currentAirline.fromItem);
      selectedItems.add(currentAirline.toItem);
    }
    boardFrame.boardPanel.boardHandling.selectItems(selectedItems);
    boardFrame.boardPanel.boardHandling.zoomSelection();
  }
}
