package app.freerouting.gui.windows.routing;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.state.CoordinateTransform;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.drc.DesignRulesChecker.DiffPairCouplingViolation;
import app.freerouting.drc.DesignRulesChecker.DiffPairSkewViolation;
import app.freerouting.drc.DesignRulesChecker.MatchedGroupViolation;
import app.freerouting.drc.DesignRulesChecker.NetLengthViolation;
import app.freerouting.gui.board.BoardFrame;
import app.freerouting.gui.windows.board.WindowObjectListWithFilter;
import app.freerouting.gui.workspace.GuiBoardManager;
import app.freerouting.gui.workspace.progress.RatsNest;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.Net;
import app.freerouting.rules.Nets;
import app.freerouting.util.TextManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingWorker;

/**
 * Displays nets, differential pairs, and matched-length groups whose routed lengths, coupling, or
 * skew violate their rules. Reuses {@link RatsNest#drc} off the EDT, caches results so typing in
 * the filter box never re-runs {@code O(S^2)} DRC, and appends the active display unit to messages.
 */
public class WindowLengthViolations extends WindowObjectListWithFilter {

  private final AtomicInteger refreshGeneration = new AtomicInteger();
  private volatile SwingWorker<List<LengthViolation>, Void> activeWorker;
  private List<LengthViolation> cachedViolations;
  private boolean applyingCachedViolations;

  /** Creates a new instance of WindowLengthViolations. */
  public WindowLengthViolations(BoardFrame boardFrame) {
    super(boardFrame);
    setLanguage(boardFrame.getLocale());

    this.setTitle(tm.getText("title"));
    this.listEmptyMessage.setText(tm.getText("listEmpty"));
  }

  @Override
  protected boolean showInfoButton() {
    // LengthViolation does not implement WindowObjectInfo.Printable; prevent ClassCastException.
    return false;
  }

  @Override
  public void refresh() {
    this.cachedViolations = null;
    if (isDisplayable() && isVisible()) {
      recalculate();
    }
  }

  @Override
  public void dispose() {
    refreshGeneration.incrementAndGet();
    SwingWorker<List<LengthViolation>, Void> worker = this.activeWorker;
    if (worker != null) {
      worker.cancel(true);
      this.activeWorker = null;
    }
    super.dispose();
  }

  @Override
  protected void fillList() {
    if (this.applyingCachedViolations || this.cachedViolations != null) {
      List<LengthViolation> violations =
          this.cachedViolations != null ? this.cachedViolations : List.of();
      for (LengthViolation violation : violations) {
        this.addToList(violation);
      }
      this.list.setVisibleRowCount(Math.min(violations.size(), DEFAULT_TABLE_SIZE));
      this.listEmptyMessage.setText(tm.getText("listEmpty"));
      return;
    }

    if (this.boardFrame == null || this.boardFrame.boardPanel == null) {
      return;
    }
    GuiBoardManager bm = this.boardFrame.boardPanel.boardHandling;
    if (bm == null) {
      return;
    }
    RatsNest ratsnest = bm.getRatsnest();
    RoutingBoard board = bm.getRoutingBoard();
    CoordinateTransform transform = bm.coordinateTransform;
    if (ratsnest == null || ratsnest.drc == null || board == null || board.rules == null) {
      this.list.setVisibleRowCount(0);
      this.listEmptyMessage.setText(tm.getText("listEmpty"));
      return;
    }

    int gen = refreshGeneration.incrementAndGet();
    SwingWorker<List<LengthViolation>, Void> prev = this.activeWorker;
    if (prev != null) {
      prev.cancel(true);
    }

    this.list.setVisibleRowCount(0);
    this.listEmptyMessage.setText(tm.getText("list_checking"));
    DesignRulesChecker drc = ratsnest.drc;
    TextManager textManager = this.tm;

    SwingWorker<List<LengthViolation>, Void> worker =
        new SwingWorker<>() {
          @Override
          protected List<LengthViolation> doInBackground() {
            synchronized (board) {
              return collectViolations(drc, board, transform, textManager);
            }
          }

          @Override
          protected void done() {
            if (isCancelled() || !isDisplayable() || refreshGeneration.get() != gen) {
              return;
            }
            activeWorker = null;
            try {
              cachedViolations = get();
            } catch (Exception _) {
              cachedViolations = List.of();
            }
            applyingCachedViolations = true;
            try {
              recalculate();
            } finally {
              applyingCachedViolations = false;
            }
          }
        };
    this.activeWorker = worker;
    worker.execute();
  }

  /**
   * Collects single-net length, differential-pair skew, differential-pair coupling, matched-group,
   * and unevaluable time-domain warnings from an initialized {@link DesignRulesChecker}. Uses a
   * sorted {@link List} rather than a {@link TreeSet} so multiple violations on the same net or
   * pair are never silently deduplicated.
   */
  public static List<LengthViolation> collectViolations(
      DesignRulesChecker drc,
      RoutingBoard board,
      CoordinateTransform transform,
      TextManager textManager) {
    List<LengthViolation> violations = new ArrayList<>();
    if (drc == null || board == null || board.rules == null) {
      return violations;
    }

    String unit = LengthUiUnits.userUnitLabel(transform);
    List<String> unevaluable = new ArrayList<>();
    Map<String, List<Net>> netsByLowerName = buildCaseInsensitiveNetMap(board.rules.nets);

    for (NetLengthViolation lv : drc.getAllLengthViolations()) {
      double lengthUser =
          LengthUiUnits.mmToUser(lv.effectiveLengthMm(), board.communication, transform);
      boolean tooLong = lv.deltaMm() > 0.0;
      double limitMm = tooLong ? lv.maxLengthMm() : lv.minLengthMm();
      double limitUser = LengthUiUnits.mmToUser(limitMm, board.communication, transform);
      String key = tooLong ? "length_violation_max_message" : "length_violation_min_message";
      String msg =
          textManager.getText(
              key,
              lv.net().name,
              formatUserWithUnit(lengthUser, unit),
              formatUserWithUnit(limitUser, unit));
      String sortKey =
          "net:" + lv.net().name + "#" + lv.net().netNumber + (tooLong ? ":max" : ":min");
      violations.add(
          new LengthViolation(sortKey, resolveSubnets(lv.net().name, netsByLowerName), msg));
    }

    for (DiffPairSkewViolation sv : drc.getAllDiffPairSkewViolations(unevaluable)) {
      DifferentialPair pair = sv.pair();
      double skewUser = LengthUiUnits.mmToUser(sv.skewMm(), board.communication, transform);
      double allowedUser = LengthUiUnits.mmToUser(sv.maxSkewMm(), board.communication, transform);
      String msg =
          sv.skewPs() != null && pair.hasMaxSkewPs() && sv.skewPs() > pair.maxSkewPs()
              ? textManager.getText(
                  "diff_pair_skew_ps_violation_message",
                  pair.baseName(),
                  String.format(Locale.ROOT, "%.2f", sv.skewPs()),
                  String.format(Locale.ROOT, "%.2f", pair.maxSkewPs()))
              : textManager.getText(
                  "diff_pair_skew_violation_message",
                  pair.baseName(),
                  formatUserWithUnit(skewUser, unit),
                  formatUserWithUnit(allowedUser, unit));
      violations.add(
          new LengthViolation(
              "diff_skew:" + pair.baseName(), pairNets(pair, netsByLowerName), msg));
    }

    for (DiffPairCouplingViolation cv : drc.getAllDiffPairCouplingViolations()) {
      DifferentialPair pair = cv.pair();
      String msg;
      String kind;
      if (cv.layerMismatch()) {
        kind = "layer";
        msg = textManager.getText("diff_pair_layer_mismatch_message", pair.baseName());
      } else if (cv.maxUncoupledAllowedMm() > 0.0
          && cv.measuredUncoupledMm() > cv.maxUncoupledAllowedMm()) {
        kind = "uncoupled";
        double measuredUser =
            LengthUiUnits.mmToUser(cv.measuredUncoupledMm(), board.communication, transform);
        double allowedUser =
            LengthUiUnits.mmToUser(cv.maxUncoupledAllowedMm(), board.communication, transform);
        msg =
            textManager.getText(
                "diff_pair_uncoupled_violation_message",
                pair.baseName(),
                formatUserWithUnit(measuredUser, unit),
                formatUserWithUnit(allowedUser, unit));
      } else {
        kind = "gap";
        double devUser =
            LengthUiUnits.mmToUser(cv.maxGapDeviationMm(), board.communication, transform);
        double targetUser =
            LengthUiUnits.mmToUser(cv.targetGapMm(), board.communication, transform);
        msg =
            textManager.getText(
                "diff_pair_gap_violation_message",
                pair.baseName(),
                formatUserWithUnit(devUser, unit),
                formatUserWithUnit(targetUser, unit));
      }
      violations.add(
          new LengthViolation(
              "diff_coupling:" + pair.baseName() + ":" + kind,
              pairNets(pair, netsByLowerName),
              msg));
    }

    for (MatchedGroupViolation gv : drc.getAllMatchedGroupViolations(unevaluable)) {
      List<Net> memberNets = new ArrayList<>();
      for (String netName : gv.group().netNames()) {
        memberNets.addAll(resolveSubnets(netName, netsByLowerName));
      }
      String msg;
      if (gv.maxDeltaPs() != null && gv.allowedTolerancePs() != null) {
        msg =
            textManager.getText(
                "matched_group_ps_violation_message",
                gv.group().name(),
                String.format(Locale.ROOT, "%.2f", gv.maxDeltaPs()),
                String.format(Locale.ROOT, "%.2f", gv.allowedTolerancePs()));
      } else {
        double deltaUser = LengthUiUnits.mmToUser(gv.maxDeltaMm(), board.communication, transform);
        double allowedUser =
            LengthUiUnits.mmToUser(gv.allowedToleranceMm(), board.communication, transform);
        msg =
            textManager.getText(
                "matched_group_violation_message",
                gv.group().name(),
                formatUserWithUnit(deltaUser, unit),
                formatUserWithUnit(allowedUser, unit));
      }
      violations.add(new LengthViolation("group:" + gv.group().name(), memberNets, msg));
    }

    for (int i = 0; i < unevaluable.size(); i++) {
      violations.add(
          new LengthViolation(
              "unevaluable:" + i,
              List.of(),
              textManager.getText("unevaluable_rule_message", unevaluable.get(i))));
    }

    violations.sort(Comparator.naturalOrder());
    return violations;
  }

  @Override
  protected void selectInstances() {
    if (this.boardFrame == null || this.boardFrame.boardPanel == null) {
      return;
    }
    GuiBoardManager boardHandling = this.boardFrame.boardPanel.boardHandling;
    if (boardHandling == null) {
      return;
    }
    List<Object> selectedViolations = list.getSelectedValuesList();
    if (selectedViolations.isEmpty()) {
      return;
    }
    Set<Item> selectedItems = new TreeSet<>();
    for (Object selected : selectedViolations) {
      if (selected instanceof LengthViolation currentViolation) {
        for (Net net : currentViolation.nets) {
          selectedItems.addAll(net.getItems());
        }
      }
    }
    if (selectedItems.isEmpty()) {
      return;
    }
    boardHandling.selectItems(selectedItems);
    boardHandling.zoomSelection();
  }

  private static Map<String, List<Net>> buildCaseInsensitiveNetMap(Nets nets) {
    Map<String, List<Net>> map = new HashMap<>();
    if (nets == null) {
      return map;
    }
    int maxNet = nets.maxNetNumber();
    for (int i = 1; i <= maxNet; i++) {
      Net net = nets.get(i);
      if (net != null && net.name != null) {
        map.computeIfAbsent(net.name.toLowerCase(Locale.ROOT), _ -> new ArrayList<>()).add(net);
      }
    }
    return map;
  }

  private static List<Net> resolveSubnets(String name, Map<String, List<Net>> netsByLowerName) {
    if (name == null) {
      return List.of();
    }
    return netsByLowerName.getOrDefault(name.toLowerCase(Locale.ROOT), List.of());
  }

  private static List<Net> pairNets(DifferentialPair pair, Map<String, List<Net>> netsByLowerName) {
    List<Net> result = new ArrayList<>();
    if (pair.positiveNet() != null) {
      result.addAll(resolveSubnets(pair.positiveNet().name, netsByLowerName));
    }
    if (pair.negativeNet() != null) {
      result.addAll(resolveSubnets(pair.negativeNet().name, netsByLowerName));
    }
    return result;
  }

  private static String formatUserWithUnit(double val, String unit) {
    return String.format(Locale.ROOT, "%.3f %s", val, unit);
  }

  /** Immutable list entry displayed in {@link WindowLengthViolations}. */
  public static final class LengthViolation implements Comparable<LengthViolation> {

    final String sortKey;
    final List<Net> nets;
    final String message;

    LengthViolation(String sortKey, List<Net> nets, String message) {
      this.sortKey = sortKey;
      this.nets = List.copyOf(nets);
      this.message = message;
    }

    public List<Net> getNets() {
      return nets;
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
