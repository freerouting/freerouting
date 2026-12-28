package app.freerouting.gui.windows.routing;

import app.freerouting.board.model.items.Item;
import app.freerouting.board.state.CoordinateTransform;
import app.freerouting.gui.board.BoardFrame;
import app.freerouting.gui.windows.board.WindowObjectListWithFilter;
import app.freerouting.gui.workspace.GuiBoardManager;
import app.freerouting.gui.workspace.progress.RatsNest;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetLengthConstraint;
import app.freerouting.rules.Nets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/** Displays nets and differential pairs whose routed lengths or skew violate their rules. */
public class WindowLengthViolations extends WindowObjectListWithFilter {

  /** Creates a new instance of WindowLengthViolations. */
  public WindowLengthViolations(BoardFrame boardFrame) {
    super(boardFrame);
    setLanguage(boardFrame.getLocale());

    this.setTitle(tm.getText("title"));
    this.listEmptyMessage.setText(tm.getText("listEmpty"));
  }

  @Override
  protected void fillList() {
    RatsNest ratsnest = this.boardFrame.boardPanel.boardHandling.getRatsnest();
    var board = this.boardFrame.boardPanel.boardHandling.getRoutingBoard();
    Nets netList = board.rules.nets;
    CoordinateTransform coordinateTransform =
        this.boardFrame.boardPanel.boardHandling.coordinateTransform;
    SortedSet<LengthViolation> lengthViolations = new TreeSet<>();
    Set<Integer> reportedNetNumbers = new HashSet<>();

    for (int netIndex = 1; netIndex <= netList.maxNetNumber(); netIndex++) {
      double currentViolationLength = ratsnest.getLengthViolation(netIndex);
      if (currentViolationLength != 0) {
        Net net = netList.get(netIndex);
        NetLengthConstraint constraint = net.getLengthConstraint();
        float length = (float) coordinateTransform.boardToUser(net.getEffectiveLengthBoardUnits());
        double maxLimit =
            constraint.hasMax()
                ? constraint.maxLength()
                : net.getNetClass().getMaximumTraceLength();
        double minLimit =
            constraint.hasMin()
                ? constraint.minLength()
                : net.getNetClass().getMinimumTraceLength();
        String message =
            currentViolationLength > 0
                ? tm.getText(
                    "length_violation_max_message",
                    net.name,
                    String.valueOf(length),
                    String.valueOf((float) coordinateTransform.boardToUser(maxLimit)))
                : tm.getText(
                    "length_violation_min_message",
                    net.name,
                    String.valueOf(length),
                    String.valueOf((float) coordinateTransform.boardToUser(minLimit)));
        lengthViolations.add(new LengthViolation(net.name, List.of(net), message));
        reportedNetNumbers.add(netIndex);
      }
    }

    for (int netNo = 1; netNo <= netList.maxNetNumber(); netNo++) {
      if (reportedNetNumbers.contains(netNo)) {
        continue;
      }
      Net net = netList.get(netNo);
      if (net == null) {
        continue;
      }
      NetLengthConstraint constraint = net.getExplicitLengthConstraint();
      if (constraint == null || !constraint.isConstrained()) {
        continue;
      }
      double effectiveLength = net.getEffectiveLengthBoardUnits();
      if (effectiveLength > 0 && !constraint.isSatisfied(effectiveLength)) {
        float length = (float) coordinateTransform.boardToUser(effectiveLength);
        boolean tooLong = constraint.hasMax() && effectiveLength > constraint.maxLength();
        float limit =
            (float)
                coordinateTransform.boardToUser(
                    tooLong ? constraint.maxLength() : constraint.minLength());
        String key = tooLong ? "length_violation_max_message" : "length_violation_min_message";
        lengthViolations.add(
            new LengthViolation(
                net.name,
                List.of(net),
                tm.getText(key, net.name, String.valueOf(length), String.valueOf(limit))));
      }
    }

    if (board.rules.differentialPairs != null) {
      for (DifferentialPair pair : board.rules.differentialPairs.all()) {
        if (!pair.hasMaxSkew()) {
          continue;
        }
        Net posNet = pair.positiveNet();
        Net negNet = pair.negativeNet();
        double posLen = posNet.getEffectiveLengthBoardUnits();
        double negLen = negNet.getEffectiveLengthBoardUnits();
        double skew = Math.abs(posLen - negLen);
        if (posLen > 0 && negLen > 0 && skew > pair.maxSkew()) {
          float skewUser = (float) coordinateTransform.boardToUser(skew);
          float allowedUser = (float) coordinateTransform.boardToUser(pair.maxSkew());
          lengthViolations.add(
              new LengthViolation(
                  "diff:" + pair.baseName(),
                  List.of(posNet, negNet),
                  tm.getText(
                      "diff_pair_skew_violation_message",
                      pair.baseName(),
                      String.valueOf(skewUser),
                      String.valueOf(allowedUser))));
        }
      }
    }

    for (LengthViolation currentViolation : lengthViolations) {
      this.addToList(currentViolation);
    }
    this.list.setVisibleRowCount(Math.min(lengthViolations.size(), DEFAULT_TABLE_SIZE));
  }

  @Override
  protected void selectInstances() {
    List<Object> selectedViolations = list.getSelectedValuesList();
    if (selectedViolations.isEmpty()) {
      return;
    }
    Set<Item> selectedItems = new TreeSet<>();
    for (Object selected : selectedViolations) {
      LengthViolation currentViolation = (LengthViolation) selected;
      for (Net net : currentViolation.nets) {
        selectedItems.addAll(net.getItems());
      }
    }
    GuiBoardManager boardHandling = boardFrame.boardPanel.boardHandling;
    boardHandling.selectItems(selectedItems);
    boardHandling.zoomSelection();
  }

  private static class LengthViolation implements Comparable<LengthViolation> {

    final String sortKey;
    final List<Net> nets;
    final String message;

    LengthViolation(String sortKey, List<Net> nets, String message) {
      this.sortKey = sortKey;
      this.nets = nets;
      this.message = message;
    }

    @Override
    public int compareTo(LengthViolation other) {
      return this.sortKey.compareToIgnoreCase(other.sortKey);
    }

    @Override
    public String toString() {
      return this.message;
    }
  }
}
