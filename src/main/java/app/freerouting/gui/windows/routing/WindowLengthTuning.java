package app.freerouting.gui.windows.routing;

import app.freerouting.analytics.FRTelemetry;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.gui.a11y.A11y;
import app.freerouting.gui.a11y.GuiLocators;
import app.freerouting.gui.board.BoardFrame;
import app.freerouting.gui.board.BoardSavableSubWindow;
import app.freerouting.gui.workspace.GuiBoardManager;
import app.freerouting.rules.MatchedGroupDetector;
import app.freerouting.rules.Net;
import app.freerouting.rules.TuningRuleAdvisor;
import app.freerouting.settings.FeatureFlagsSettings;
import app.freerouting.settings.PropertyChangeEvent;
import app.freerouting.settings.PropertyChangeListener;
import app.freerouting.settings.RouterSettings;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.TableRowSorter;

/**
 * Unified, progressive-disclosure editor for differential pairs, multi-net matched-length/phase
 * groups, and single-net length constraints. Shows only active rules rather than a flat list of all
 * board nets, with inline table editing and a context-sensitive auto-saving Advanced panel.
 */
public final class WindowLengthTuning extends BoardSavableSubWindow {

  private final BoardFrame boardFrame;
  private final PropertyChangeListener settingsListener = this::onSettingsChanged;
  private final LengthTuningUiController controller;

  private RouterSettings boundSettings;
  private DiffPairsTableModel diffPairsModel;
  private MatchedGroupsTableModel matchedGroupsModel;
  private SingleNetLengthTableModel singleNetModel;
  private WindowLengthTuningAdvancedPanel advancedPanel;

  private JComboBox<LengthTuningUiController.StackupOption> stackupCombo;
  private JCheckBox autoDetectOnLoadCheck;
  private JButton resetExclusionsBtn;
  private JLabel summaryLabel;
  private JLabel featureFlagBanner;
  private JLabel inheritedHintLabel;
  private JLabel emptyPairsHint;
  private JLabel emptyGroupsHint;
  private JLabel emptyNetsHint;
  private JTabbedPane tabs;

  private JTable pairsTable;
  private JTable groupsTable;
  private JTable singleNetsTable;
  private JCheckBox advancedToggle;

  private boolean updatingUi;
  private boolean preserveAdvancedStatus;

  /** Creates a new {@link WindowLengthTuning} bound to {@code boardFrame}. */
  public WindowLengthTuning(BoardFrame boardFrame) {
    this.boardFrame = boardFrame;
    GuiBoardManager bm = getBoardHandling();
    this.controller =
        new LengthTuningUiController(
            bm != null ? bm.getRoutingBoard() : null, bm != null ? bm.coordinateTransform : null);

    setLanguage(boardFrame.getLocale());
    setTitle(tm.getText("title"));
    setDefaultCloseOperation(DISPOSE_ON_CLOSE);

    buildLayout();
    refresh();
    pack();
    setMinimumSize(new Dimension(780, 480));
    clampWindowHeight(this, boardFrame);
    rebindSettingsListener();
  }

  private GuiBoardManager getBoardHandling() {
    return (boardFrame != null && boardFrame.boardPanel != null)
        ? boardFrame.boardPanel.boardHandling
        : null;
  }

  private void syncControllerBoard() {
    GuiBoardManager bm = getBoardHandling();
    RoutingBoard board = bm != null ? bm.getRoutingBoard() : null;
    this.controller.updateBoard(board, bm != null ? bm.coordinateTransform : null);
  }

  private void buildLayout() {
    JPanel root = new JPanel(new BorderLayout(8, 8));
    root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
    A11y.tag(root, GuiLocators.LENGTH_TUNING_WINDOW);
    A11y.describe(root, tm.getText("title"), null);

    // 1. Clean Header Bar (Stackup + Summary — routing toggles live in Autorouter Settings)
    JPanel header = new JPanel(new BorderLayout(6, 4));
    JPanel stackupRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));

    stackupRow.add(new JLabel(tm.getText("stackup_label")));
    this.stackupCombo =
        new JComboBox<>(
            LengthTuningUiController.STACKUP_OPTIONS.toArray(
                new LengthTuningUiController.StackupOption[0]));
    this.stackupCombo.setToolTipText(tm.getText("stackup_tooltip"));
    this.stackupCombo.addActionListener(_ -> onStackupChanged());
    stackupRow.add(this.stackupCombo);

    JLabel togglesHint = new JLabel(tm.getText("routing_toggles_location_hint"));
    togglesHint.setForeground(new Color(95, 95, 95));
    stackupRow.add(togglesHint);

    this.summaryLabel = new JLabel();
    this.summaryLabel.setFont(summaryLabel.getFont().deriveFont(Font.BOLD));
    this.summaryLabel.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));

    this.featureFlagBanner = new JLabel();
    this.featureFlagBanner.setForeground(new Color(150, 70, 20));
    this.featureFlagBanner.setBorder(BorderFactory.createEmptyBorder(0, 6, 4, 6));
    this.featureFlagBanner.setVisible(false);

    JPanel statusBlock = new JPanel(new BorderLayout(2, 2));
    statusBlock.add(this.summaryLabel, BorderLayout.NORTH);
    statusBlock.add(this.featureFlagBanner, BorderLayout.SOUTH);

    header.add(stackupRow, BorderLayout.NORTH);
    header.add(statusBlock, BorderLayout.SOUTH);
    root.add(header, BorderLayout.NORTH);

    // 2. Three Focused Tabs (never a massive flat net list)
    this.tabs = new JTabbedPane();
    A11y.tag(this.tabs, GuiLocators.LENGTH_TUNING_TABS);
    this.tabs.addTab(tm.getText("tab_diff_pairs"), buildDiffPairsTab());
    this.tabs.addTab(tm.getText("tab_matched_groups"), buildMatchedGroupsTab());
    this.tabs.addTab(tm.getText("tab_single_nets"), buildSingleNetsTab());
    this.tabs.addChangeListener(
        _ -> {
          advancedPanel.clearStatus();
          syncAdvancedSelection();
        });
    root.add(this.tabs, BorderLayout.CENTER);

    // 3. Footer: Collapsible Context-Sensitive Advanced Panel + Actions
    JPanel south = new JPanel(new BorderLayout(6, 6));
    JPanel footerBar = new JPanel(new BorderLayout());
    JPanel leftFooter = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    this.advancedToggle = new JCheckBox(tm.getText("show_advanced"));
    this.advancedToggle.setToolTipText(tm.getText("show_advanced_tooltip"));
    this.advancedToggle.addActionListener(
        _ -> {
          advancedPanel.setVisible(advancedToggle.isSelected());
          revalidate();
          pack();
          clampWindowHeight(this, boardFrame);
        });
    leftFooter.add(this.advancedToggle);

    JPanel rightFooter = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
    JButton violationsBtn = new JButton(tm.getText("open_violations"));
    violationsBtn.addActionListener(
        _ -> {
          if (boardFrame.lengthViolationsWindow != null) {
            boardFrame.lengthViolationsWindow.setVisible(true);
            boardFrame.lengthViolationsWindow.refresh();
          }
        });
    JButton refreshBtn = new JButton(tm.getText("refresh"));
    refreshBtn.addActionListener(_ -> refresh());
    JButton closeBtn = new JButton(tm.getText("close"));
    closeBtn.addActionListener(_ -> dispose());
    rightFooter.add(violationsBtn);
    rightFooter.add(refreshBtn);
    rightFooter.add(closeBtn);

    footerBar.add(leftFooter, BorderLayout.WEST);
    footerBar.add(rightFooter, BorderLayout.EAST);

    this.advancedPanel =
        new WindowLengthTuningAdvancedPanel(
            controller,
            () -> {
              preserveAdvancedStatus = true;
              try {
                afterRuleMutation();
              } finally {
                preserveAdvancedStatus = false;
              }
            });
    this.advancedPanel.setVisible(false);

    south.add(footerBar, BorderLayout.NORTH);
    south.add(this.advancedPanel, BorderLayout.CENTER);
    root.add(south, BorderLayout.SOUTH);

    getContentPane().add(root);
  }

  private JPanel buildDiffPairsTab() {
    JPanel panel = new JPanel(new BorderLayout(6, 6));
    panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

    this.diffPairsModel = new DiffPairsTableModel(controller.userUnitLabel());
    this.diffPairsModel.setEditListener(this::onInlinePairEdit);
    this.pairsTable =
        new JTable(this.diffPairsModel) {
          @Override
          public String getToolTipText(MouseEvent e) {
            int viewRow = rowAtPoint(e.getPoint());
            int viewCol = columnAtPoint(e.getPoint());
            if (viewRow >= 0 && viewCol >= 0) {
              int modelCol = convertColumnIndexToModel(viewCol);
              var row = diffPairsModel.getRow(convertRowIndexToModel(viewRow));
              if (row != null && modelCol == DiffPairsTableModel.COL_STATUS) {
                return row.detail();
              }
            }
            return super.getToolTipText(e);
          }
        };
    this.pairsTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
    A11y.tag(this.pairsTable, GuiLocators.LENGTH_TUNING_PAIRS_TABLE);
    this.pairsTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
    installPairsSorter();
    setPreferredWidths(this.pairsTable, new int[] {110, 230, 100, 95, 90, 90, 95, 145});
    this.pairsTable
        .getSelectionModel()
        .addListSelectionListener(
            e -> {
              if (!e.getValueIsAdjusting() && !preserveAdvancedStatus) {
                advancedPanel.clearStatus();
                syncAdvancedSelection();
              }
            });

    JScrollPane scroll = new JScrollPane(this.pairsTable);
    scroll.setPreferredSize(new Dimension(960, 230));
    panel.add(scroll, BorderLayout.CENTER);

    this.emptyPairsHint = new JLabel(tm.getText("pairs_hint"));
    panel.add(this.emptyPairsHint, BorderLayout.NORTH);

    JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    JButton scanBtn = new JButton(tm.getText("btn_scan_board"));
    scanBtn.setToolTipText(tm.getText("btn_scan_board_tooltip"));
    scanBtn.addActionListener(_ -> onScanBoardPairs());
    JButton presetBtn = new JButton(tm.getText("btn_apply_preset"));
    presetBtn.addActionListener(_ -> onApplyPairPreset());
    JButton addBtn = new JButton(tm.getText("btn_add_pair"));
    addBtn.addActionListener(_ -> onAddManualPair());
    JButton clearZBtn = new JButton(tm.getText("btn_clear_impedance"));
    clearZBtn.setToolTipText(tm.getText("btn_clear_impedance_tooltip"));
    clearZBtn.addActionListener(_ -> onClearPairImpedance());
    JButton excludeBtn = new JButton(tm.getText("btn_exclude_pair"));
    excludeBtn.setToolTipText(tm.getText("btn_exclude_pair_tooltip"));
    excludeBtn.addActionListener(_ -> onExcludeSelectedPairs());
    this.resetExclusionsBtn = new JButton(tm.getText("btn_reset_exclusions"));
    this.resetExclusionsBtn.setToolTipText(tm.getText("btn_reset_exclusions_tooltip"));
    this.resetExclusionsBtn.addActionListener(_ -> onResetExclusions());
    JButton selectBtn = new JButton(tm.getText("btn_select_on_board"));
    selectBtn.addActionListener(_ -> onSelectSelectedPairOnBoard());

    this.autoDetectOnLoadCheck = new JCheckBox(tm.getText("auto_detect_on_load"));
    this.autoDetectOnLoadCheck.setToolTipText(tm.getText("auto_detect_on_load_tooltip"));
    this.autoDetectOnLoadCheck.addActionListener(_ -> onToggleAutoDetect());

    actions.add(scanBtn);
    actions.add(presetBtn);
    actions.add(addBtn);
    actions.add(clearZBtn);
    actions.add(excludeBtn);
    actions.add(this.resetExclusionsBtn);
    actions.add(selectBtn);
    actions.add(this.autoDetectOnLoadCheck);
    panel.add(actions, BorderLayout.SOUTH);
    return panel;
  }

  private JPanel buildMatchedGroupsTab() {
    JPanel panel = new JPanel(new BorderLayout(6, 6));
    panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

    this.matchedGroupsModel = new MatchedGroupsTableModel(controller.userUnitLabel());
    this.matchedGroupsModel.setEditListener(this::onInlineGroupEdit);
    this.groupsTable = new JTable(this.matchedGroupsModel);
    this.groupsTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
    A11y.tag(this.groupsTable, GuiLocators.LENGTH_TUNING_GROUPS_TABLE);
    this.groupsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    installGroupsSorter();
    installModeEditor();
    setPreferredWidths(this.groupsTable, new int[] {130, 260, 130, 120, 120, 110});
    this.groupsTable.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2) {
              int col = groupsTable.columnAtPoint(e.getPoint());
              if (col == MatchedGroupsTableModel.COL_MEMBERS) {
                onEditGroup();
              }
            }
          }
        });
    this.groupsTable
        .getSelectionModel()
        .addListSelectionListener(
            e -> {
              if (!e.getValueIsAdjusting() && !preserveAdvancedStatus) {
                advancedPanel.clearStatus();
                syncAdvancedSelection();
              }
            });

    JScrollPane scroll = new JScrollPane(this.groupsTable);
    scroll.setPreferredSize(new Dimension(960, 230));
    panel.add(scroll, BorderLayout.CENTER);

    this.emptyGroupsHint = new JLabel(tm.getText("groups_hint"));
    panel.add(this.emptyGroupsHint, BorderLayout.NORTH);

    JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    JButton newBtn = new JButton(tm.getText("btn_new_group"));
    newBtn.addActionListener(_ -> onCreateGroup());
    JButton membersBtn = new JButton(tm.getText("btn_edit_group_members"));
    membersBtn.addActionListener(_ -> onEditGroup());
    JButton suggestBtn = new JButton(tm.getText("btn_suggest_groups"));
    suggestBtn.setToolTipText(tm.getText("btn_suggest_groups_tooltip"));
    suggestBtn.addActionListener(_ -> onSuggestBusGroups());
    JButton removeBtn = new JButton(tm.getText("btn_remove_group"));
    removeBtn.addActionListener(_ -> onRemoveGroup());
    JButton selectBtn = new JButton(tm.getText("btn_select_on_board"));
    selectBtn.addActionListener(_ -> onSelectSelectedGroupOnBoard());

    actions.add(newBtn);
    actions.add(membersBtn);
    actions.add(suggestBtn);
    actions.add(removeBtn);
    actions.add(selectBtn);
    panel.add(actions, BorderLayout.SOUTH);
    return panel;
  }

  private JPanel buildSingleNetsTab() {
    JPanel panel = new JPanel(new BorderLayout(6, 6));
    panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

    this.singleNetModel = new SingleNetLengthTableModel(controller.userUnitLabel());
    this.singleNetModel.setEditListener(this::onInlineNetEdit);
    this.singleNetsTable =
        new JTable(this.singleNetModel) {
          @Override
          public String getToolTipText(MouseEvent e) {
            int viewRow = rowAtPoint(e.getPoint());
            int viewCol = columnAtPoint(e.getPoint());
            if (viewRow >= 0 && viewCol >= 0) {
              int modelCol = convertColumnIndexToModel(viewCol);
              var row = singleNetModel.getRow(convertRowIndexToModel(viewRow));
              if (row != null && modelCol == SingleNetLengthTableModel.COL_STATUS) {
                return row.detail();
              }
            }
            return super.getToolTipText(e);
          }
        };
    this.singleNetsTable.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
    A11y.tag(this.singleNetsTable, GuiLocators.LENGTH_TUNING_NETS_TABLE);
    this.singleNetsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    installSingleNetsSorter();
    setPreferredWidths(this.singleNetsTable, new int[] {200, 120, 105, 105, 105, 105, 110});
    this.singleNetsTable
        .getSelectionModel()
        .addListSelectionListener(
            e -> {
              if (!e.getValueIsAdjusting() && !preserveAdvancedStatus) {
                advancedPanel.clearStatus();
                syncAdvancedSelection();
              }
            });

    JScrollPane scroll = new JScrollPane(this.singleNetsTable);
    scroll.setPreferredSize(new Dimension(960, 230));
    panel.add(scroll, BorderLayout.CENTER);

    JPanel topInfo = new JPanel(new BorderLayout(4, 2));
    this.emptyNetsHint = new JLabel(tm.getText("single_nets_hint"));
    this.inheritedHintLabel = new JLabel();
    topInfo.add(this.emptyNetsHint, BorderLayout.NORTH);
    topInfo.add(this.inheritedHintLabel, BorderLayout.SOUTH);
    panel.add(topInfo, BorderLayout.NORTH);

    JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    JButton addBtn = new JButton(tm.getText("btn_add_net_constraint"));
    addBtn.addActionListener(_ -> onAddSingleNetConstraint());
    JButton removeBtn = new JButton(tm.getText("btn_remove_net_constraint"));
    removeBtn.addActionListener(_ -> onRemoveSingleNetConstraint());
    JButton netClassesBtn = new JButton(tm.getText("btn_open_net_classes"));
    netClassesBtn.addActionListener(
        _ -> {
          if (boardFrame.editNetRulesWindow != null) {
            boardFrame.editNetRulesWindow.setVisible(true);
          }
        });
    JButton selectBtn = new JButton(tm.getText("btn_select_on_board"));
    selectBtn.addActionListener(_ -> onSelectSelectedNetOnBoard());

    actions.add(addBtn);
    actions.add(removeBtn);
    actions.add(netClassesBtn);
    actions.add(selectBtn);
    panel.add(actions, BorderLayout.SOUTH);
    return panel;
  }

  private void installPairsSorter() {
    TableRowSorter<DiffPairsTableModel> sorter = new TableRowSorter<>(this.diffPairsModel);
    Comparator<Object> numCmp = WindowLengthTuning::compareNumericCells;
    for (int col :
        new int[] {
          DiffPairsTableModel.COL_ZDIFF_TARGET,
          DiffPairsTableModel.COL_ZDIFF_EST,
          DiffPairsTableModel.COL_WIDTH,
          DiffPairsTableModel.COL_GAP,
          DiffPairsTableModel.COL_MAX_SKEW
        }) {
      sorter.setComparator(col, numCmp);
    }
    this.pairsTable.setRowSorter(sorter);
  }

  private void installGroupsSorter() {
    TableRowSorter<MatchedGroupsTableModel> sorter = new TableRowSorter<>(this.matchedGroupsModel);
    Comparator<Object> numCmp = WindowLengthTuning::compareNumericCells;
    sorter.setComparator(MatchedGroupsTableModel.COL_TOLERANCE, numCmp);
    sorter.setComparator(MatchedGroupsTableModel.COL_TARGET, numCmp);
    this.groupsTable.setRowSorter(sorter);
  }

  private void installSingleNetsSorter() {
    TableRowSorter<SingleNetLengthTableModel> sorter = new TableRowSorter<>(this.singleNetModel);
    Comparator<Object> numCmp = WindowLengthTuning::compareNumericCells;
    for (int col :
        new int[] {
          SingleNetLengthTableModel.COL_ROUTED,
          SingleNetLengthTableModel.COL_MIN,
          SingleNetLengthTableModel.COL_MAX,
          SingleNetLengthTableModel.COL_FLIGHT
        }) {
      sorter.setComparator(col, numCmp);
    }
    this.singleNetsTable.setRowSorter(sorter);
  }

  private static int compareNumericCells(Object a, Object b) {
    return Double.compare(sortableNumber(a), sortableNumber(b));
  }

  private static double sortableNumber(Object value) {
    if (value == null) {
      return -1.0;
    }
    String text = value.toString().trim();
    if (text.isEmpty()
        || "-".equals(text)
        || text.equalsIgnoreCase("Longest")
        || text.equalsIgnoreCase("Slowest")) {
      return -1.0;
    }
    Double parsed = LengthUiUnits.parseNonNegative(text.replace("%", ""));
    return parsed != null ? parsed : -1.0;
  }

  private void installModeEditor() {
    JComboBox<LengthTuningUiController.GroupMatchMode> modeCombo =
        new JComboBox<>(LengthTuningUiController.GroupMatchMode.values());
    this.groupsTable
        .getColumnModel()
        .getColumn(MatchedGroupsTableModel.COL_MODE)
        .setCellEditor(new DefaultCellEditor(modeCombo));
  }

  @Override
  public void setVisible(boolean visible) {
    if (visible) {
      rebindSettingsListener();
      refresh();
    }
    super.setVisible(visible);
  }

  @Override
  public void refresh() {
    if (getBoardHandling() == null) {
      return;
    }
    this.updatingUi = true;
    try {
      Set<String> selectedPairNames = getSelectedPairNames();
      String selectedGroupName = getSelectedGroupName();
      String selectedNetName = getSelectedNetName();
      boolean editable = isEditAllowed();

      rebindSettingsListener();
      syncControllerBoard();
      String unit = controller.userUnitLabel();
      if (diffPairsModel.updateUnitLabel(unit)) {
        installPairsSorter();
        setPreferredWidths(pairsTable, new int[] {110, 230, 100, 95, 90, 90, 95, 145});
      }
      if (matchedGroupsModel.updateUnitLabel(unit)) {
        installGroupsSorter();
        installModeEditor();
        setPreferredWidths(groupsTable, new int[] {130, 260, 130, 120, 120, 110});
      }
      if (singleNetModel.updateUnitLabel(unit)) {
        installSingleNetsSorter();
        setPreferredWidths(singleNetsTable, new int[] {200, 120, 105, 105, 105, 105, 110});
      }
      if (advancedPanel != null) {
        advancedPanel.updateUnitLabel(unit);
      }

      String stackupKey = getSelectedStackupKey();
      RouterSettings settings = getRouterSettings();
      boolean diffFlag = FeatureFlagsSettings.isDiffPairRoutingEnabled();
      boolean lenFlag = FeatureFlagsSettings.isLengthTuningEnabled();
      if (settings != null) {
        selectStackupKey(settings.getStackupProfile());
        stackupKey = getSelectedStackupKey();
        autoDetectOnLoadCheck.setEnabled(diffFlag && editable);
        autoDetectOnLoadCheck.setSelected(settings.isAutoDetectDiffPairsEnabled());
        autoDetectOnLoadCheck.setToolTipText(
            diffFlag
                ? tm.getText("auto_detect_on_load_tooltip")
                : tm.getText("feature_flag_disabled_tooltip"));
      }
      if (!diffFlag || !lenFlag) {
        String disabledFlags =
            (!diffFlag && !lenFlag)
                ? "diff_pair_routing=false, length_tuning=false"
                : (!diffFlag ? "diff_pair_routing=false" : "length_tuning=false");
        featureFlagBanner.setText(tm.getText("feature_flag_banner", disabledFlags));
        featureFlagBanner.setVisible(true);
      } else {
        featureFlagBanner.setVisible(false);
      }

      List<LengthTuningUiController.PairRow> pairRows = controller.buildPairRows(stackupKey);
      List<LengthTuningUiController.GroupRow> groupRows = controller.buildGroupRows();
      List<LengthTuningUiController.SingleNetRow> netRows = controller.buildSingleNetRows();
      diffPairsModel.setEditable(editable);
      matchedGroupsModel.setEditable(editable);
      singleNetModel.setEditable(editable);
      diffPairsModel.setRows(pairRows);
      matchedGroupsModel.setRows(groupRows);
      singleNetModel.setRows(netRows);
      restorePairSelection(selectedPairNames);
      restoreGroupSelection(selectedGroupName);
      restoreNetSelection(selectedNetName);

      if (resetExclusionsBtn != null) {
        resetExclusionsBtn.setEnabled(editable && controller.hasAnyExclusions());
      }

      emptyPairsHint.setText(
          pairRows.isEmpty() ? tm.getText("pairs_empty") : tm.getText("pairs_hint"));
      emptyGroupsHint.setText(
          groupRows.isEmpty() ? tm.getText("groups_empty") : tm.getText("groups_hint"));
      emptyNetsHint.setText(
          netRows.isEmpty() ? tm.getText("single_nets_empty") : tm.getText("single_nets_hint"));

      int inherited = controller.countInheritedClassConstrainedNets();
      inheritedHintLabel.setText(
          inherited > 0 ? tm.getText("inherited_class_nets_hint", String.valueOf(inherited)) : "");

      TuningRuleAdvisor.DetailedBoardSummary summary = controller.getSummary();
      summaryLabel.setText(
          tm.getText(
              "summary_line",
              String.valueOf(summary.coupledPairs()),
              String.valueOf(summary.unconfiguredPairs()),
              String.valueOf(summary.matchedGroups()),
              String.valueOf(summary.effectiveConstrainedNets()),
              String.valueOf(summary.warningCount())));

      if (advancedPanel != null) {
        advancedPanel.refreshGlobalFields();
      }
      syncAdvancedSelection();
    } finally {
      this.updatingUi = false;
    }
  }

  @Override
  public void dispose() {
    if (boundSettings != null) {
      boundSettings.removePropertyChangeListener(settingsListener);
      boundSettings = null;
    }
    super.dispose();
  }

  private void rebindSettingsListener() {
    RouterSettings current = getRouterSettings();
    if (current == boundSettings) {
      return;
    }
    if (boundSettings != null) {
      boundSettings.removePropertyChangeListener(settingsListener);
    }
    boundSettings = current;
    if (boundSettings != null) {
      boundSettings.addPropertyChangeListener(settingsListener);
    }
  }

  private void onScanBoardPairs() {
    if (!ensureEditable()) {
      return;
    }
    FRTelemetry.buttonClicked("lengthTuningScanBoardPairs", "Scan Board");
    String stackupKey = getSelectedStackupKey();
    List<LengthTuningUiController.PairScanCandidate> candidates =
        controller.scanPairCandidates(stackupKey);
    if (candidates.isEmpty()) {
      JOptionPane.showMessageDialog(
          this,
          tm.getText("no_new_pairs_found"),
          tm.getText("btn_scan_board"),
          JOptionPane.INFORMATION_MESSAGE);
      return;
    }
    List<String> labels =
        candidates.stream().map(LengthTuningUiController.PairScanCandidate::summary).toList();
    List<Integer> acceptedIdx =
        PatternNetPickerDialog.showChecklistDialog(
            this,
            tm.getText("btn_scan_board"),
            tm.getText("scan_board_checklist_header", String.valueOf(candidates.size())),
            labels,
            true,
            tm.getText("btn_apply_selected"));
    if (acceptedIdx == null || acceptedIdx.isEmpty()) {
      return;
    }
    List<LengthTuningUiController.PairScanCandidate> accepted = new ArrayList<>(acceptedIdx.size());
    for (int idx : acceptedIdx) {
      accepted.add(candidates.get(idx));
    }
    controller.applyAcceptedScanCandidates(accepted, stackupKey);
    afterRuleMutation();
  }

  private void onApplyPairPreset() {
    if (!ensureEditable()) {
      return;
    }
    List<LengthTuningUiController.PairRow> selected = getSelectedPairRows();
    if (selected.isEmpty()) {
      JOptionPane.showMessageDialog(
          this,
          tm.getText("select_pair_first"),
          tm.getText("btn_apply_preset"),
          JOptionPane.INFORMATION_MESSAGE);
      return;
    }
    LengthTuningUiController.DiffPairPreset[] presets =
        LengthTuningUiController.DIFF_PAIR_PRESETS.toArray(
            new LengthTuningUiController.DiffPairPreset[0]);
    Object picked =
        JOptionPane.showInputDialog(
            this,
            tm.getText("choose_preset_prompt", String.valueOf(selected.size())),
            tm.getText("btn_apply_preset"),
            JOptionPane.PLAIN_MESSAGE,
            null,
            presets,
            presets[0]);
    if (picked instanceof LengthTuningUiController.DiffPairPreset preset) {
      String stackupKey = getSelectedStackupKey();
      for (LengthTuningUiController.PairRow row : selected) {
        controller.applyPairPreset(row.pair(), preset, stackupKey);
      }
      afterRuleMutation();
    }
  }

  private void onAddManualPair() {
    if (!ensureEditable()) {
      return;
    }
    if (PatternNetPickerDialog.showAddPairDialog(this, controller, getSelectedStackupKey())) {
      afterRuleMutation();
    }
  }

  private void onClearPairImpedance() {
    if (!ensureEditable()) {
      return;
    }
    List<LengthTuningUiController.PairRow> selected = getSelectedPairRows();
    if (selected.isEmpty()) {
      JOptionPane.showMessageDialog(
          this,
          tm.getText("select_pair_first"),
          tm.getText("btn_clear_impedance"),
          JOptionPane.INFORMATION_MESSAGE);
      return;
    }
    for (LengthTuningUiController.PairRow row : selected) {
      controller.clearPairImpedanceOverride(row.pair());
    }
    afterRuleMutation();
  }

  private void onExcludeSelectedPairs() {
    if (!ensureEditable()) {
      return;
    }
    List<LengthTuningUiController.PairRow> selected = getSelectedPairRows();
    if (selected.isEmpty()) {
      JOptionPane.showMessageDialog(
          this,
          tm.getText("select_pair_first"),
          tm.getText("btn_exclude_pair"),
          JOptionPane.INFORMATION_MESSAGE);
      return;
    }
    for (LengthTuningUiController.PairRow row : selected) {
      controller.excludePair(row.pair());
    }
    afterRuleMutation();
  }

  private void onResetExclusions() {
    if (!ensureEditable()) {
      return;
    }
    int choice =
        JOptionPane.showConfirmDialog(
            this,
            tm.getText("reset_exclusions_confirm"),
            tm.getText("btn_reset_exclusions"),
            JOptionPane.YES_NO_OPTION);
    if (choice == JOptionPane.YES_OPTION) {
      controller.clearExclusions();
      afterRuleMutation();
    }
  }

  private void onSelectSelectedPairOnBoard() {
    List<LengthTuningUiController.PairRow> selected = getSelectedPairRows();
    if (selected.isEmpty()) {
      return;
    }
    Set<Item> items = new TreeSet<>();
    for (LengthTuningUiController.PairRow row : selected) {
      items.addAll(row.pair().positiveNet().getItems());
      items.addAll(row.pair().negativeNet().getItems());
    }
    selectAndZoom(items);
  }

  private void onCreateGroup() {
    if (!ensureEditable()) {
      return;
    }
    if (PatternNetPickerDialog.showGroupDialog(this, controller, null)) {
      afterRuleMutation();
    }
  }

  private void onEditGroup() {
    if (!ensureEditable()) {
      return;
    }
    int row = groupsTable.getSelectedRow();
    if (row < 0) {
      return;
    }
    var g = matchedGroupsModel.getRow(groupsTable.convertRowIndexToModel(row));
    if (g != null && PatternNetPickerDialog.showGroupDialog(this, controller, g.group())) {
      afterRuleMutation();
    }
  }

  private void onSuggestBusGroups() {
    if (!ensureEditable()) {
      return;
    }
    List<MatchedGroupDetector.SuggestedGroup> suggestions = controller.suggestBusGroups();
    if (suggestions.isEmpty()) {
      JOptionPane.showMessageDialog(
          this,
          tm.getText("no_bus_suggestions"),
          tm.getText("btn_suggest_groups"),
          JOptionPane.INFORMATION_MESSAGE);
      return;
    }
    String unit = controller.userUnitLabel();
    List<String> labels = new ArrayList<>(suggestions.size());
    for (MatchedGroupDetector.SuggestedGroup s : suggestions) {
      double tolUser =
          LengthUiUnits.nmToUser(
              s.defaultToleranceNm(), controller.communication(), controller.transform());
      int previewCount = Math.min(4, s.netNames().size());
      String preview = String.join(", ", s.netNames().subList(0, previewCount));
      if (s.netNames().size() > previewCount) {
        preview += ", ...";
      }
      labels.add(
          String.format(
              Locale.ROOT,
              "%s  (%d nets: %s) — tol %s %s",
              s.name(),
              s.netNames().size(),
              preview,
              LengthUiUnits.formatLength(tolUser),
              unit));
    }
    List<Integer> accepted =
        PatternNetPickerDialog.showChecklistDialog(
            this,
            tm.getText("btn_suggest_groups"),
            tm.getText("suggest_buses_checklist_header", String.valueOf(suggestions.size())),
            labels,
            true,
            tm.getText("btn_apply_selected"));
    if (accepted == null) {
      return;
    }
    Set<Integer> acceptedSet = new LinkedHashSet<>(accepted);
    for (int i = 0; i < suggestions.size(); i++) {
      if (acceptedSet.contains(i)) {
        controller.acceptSuggestedGroup(suggestions.get(i));
      } else {
        controller.dismissSuggestedGroup(suggestions.get(i).name());
      }
    }
    afterRuleMutation();
  }

  private void onRemoveGroup() {
    if (!ensureEditable()) {
      return;
    }
    int row = groupsTable.getSelectedRow();
    if (row < 0) {
      return;
    }
    var g = matchedGroupsModel.getRow(groupsTable.convertRowIndexToModel(row));
    if (g != null) {
      controller.removeGroup(g.name());
      afterRuleMutation();
    }
  }

  private void onSelectSelectedGroupOnBoard() {
    int row = groupsTable.getSelectedRow();
    if (row < 0) {
      return;
    }
    var g = matchedGroupsModel.getRow(groupsTable.convertRowIndexToModel(row));
    if (g == null) {
      return;
    }
    Set<Item> items = new TreeSet<>();
    for (String name : g.memberNames()) {
      for (Net sub : controller.logicalSubnets(name)) {
        items.addAll(sub.getItems());
      }
    }
    selectAndZoom(items);
  }

  private void onAddSingleNetConstraint() {
    if (!ensureEditable()) {
      return;
    }
    String netName = PatternNetPickerDialog.showSingleNetSearchDialog(this, controller);
    if (netName == null) {
      return;
    }
    promptEditSingleNet(netName, 0.0, 0.0);
  }

  private void promptEditSingleNet(String netName, double currentMin, double currentMax) {
    String unit = controller.userUnitLabel();
    JPanel form = new JPanel(new GridBagLayout());
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.insets = new Insets(4, 4, 4, 4);
    gbc.anchor = GridBagConstraints.WEST;

    JTextField minField = new JTextField(LengthUiUnits.formatEditable(currentMin), 10);
    JTextField maxField = new JTextField(LengthUiUnits.formatEditable(currentMax), 10);
    addDialogRow(form, gbc, 0, "Min length (" + unit + ", blank = none):", minField);
    addDialogRow(form, gbc, 1, "Max length (" + unit + ", blank = none):", maxField);

    int res =
        JOptionPane.showConfirmDialog(
            this,
            form,
            "Length Bounds: " + netName,
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE);
    if (res != JOptionPane.OK_OPTION) {
      return;
    }
    Double minVal =
        LengthUiUnits.parseNonNegativeLength(
            minField.getText(), controller.communication(), controller.transform());
    Double maxVal =
        LengthUiUnits.parseNonNegativeLength(
            maxField.getText(), controller.communication(), controller.transform());
    if (minVal == null || maxVal == null) {
      showValidationLater(tm.getText("invalid_number_message"));
      return;
    }
    if (minVal <= 0.0 && maxVal <= 0.0) {
      showValidationLater(tm.getText("single_net_blank_bounds_message"));
      return;
    }
    try {
      controller.setNetLengthConstraint(netName, minVal, maxVal);
      afterRuleMutation();
    } catch (IllegalArgumentException ex) {
      showValidationLater(ex.getMessage());
    }
  }

  private void onRemoveSingleNetConstraint() {
    if (!ensureEditable()) {
      return;
    }
    int row = singleNetsTable.getSelectedRow();
    if (row < 0) {
      return;
    }
    var r = singleNetModel.getRow(singleNetsTable.convertRowIndexToModel(row));
    if (r != null) {
      controller.clearNetConstraint(r.netName());
      afterRuleMutation();
    }
  }

  private void onSelectSelectedNetOnBoard() {
    int row = singleNetsTable.getSelectedRow();
    if (row < 0) {
      return;
    }
    var r = singleNetModel.getRow(singleNetsTable.convertRowIndexToModel(row));
    if (r == null) {
      return;
    }
    Set<Item> items = new TreeSet<>();
    for (Net sub : controller.logicalSubnets(r.netName())) {
      items.addAll(sub.getItems());
    }
    selectAndZoom(items);
  }

  private void selectAndZoom(Set<Item> items) {
    GuiBoardManager bm = getBoardHandling();
    if (bm == null) {
      return;
    }
    if (items.isEmpty()) {
      JOptionPane.showMessageDialog(
          this,
          tm.getText("no_board_items_to_select"),
          tm.getText("btn_select_on_board"),
          JOptionPane.INFORMATION_MESSAGE);
      return;
    }
    bm.selectItems(items);
    bm.zoomSelection();
  }

  private List<LengthTuningUiController.PairRow> getSelectedPairRows() {
    int[] viewRows = pairsTable.getSelectedRows();
    if (viewRows.length == 0) {
      return List.of();
    }
    List<LengthTuningUiController.PairRow> result = new ArrayList<>(viewRows.length);
    for (int viewRow : viewRows) {
      var r = diffPairsModel.getRow(pairsTable.convertRowIndexToModel(viewRow));
      if (r != null) {
        result.add(r);
      }
    }
    return result;
  }

  private void syncAdvancedSelection() {
    if (advancedPanel == null) {
      return;
    }
    boolean editable = isEditAllowed();
    int tab = tabs.getSelectedIndex();
    if (tab == 0) {
      List<LengthTuningUiController.PairRow> sel = getSelectedPairRows();
      advancedPanel.showPair(sel.isEmpty() ? null : sel.get(0).pair(), editable);
    } else if (tab == 1) {
      int row = groupsTable.getSelectedRow();
      var g = row >= 0 ? matchedGroupsModel.getRow(groupsTable.convertRowIndexToModel(row)) : null;
      advancedPanel.showGroup(g != null ? g.group() : null, editable);
    } else if (tab == 2) {
      int row = singleNetsTable.getSelectedRow();
      var n = row >= 0 ? singleNetModel.getRow(singleNetsTable.convertRowIndexToModel(row)) : null;
      advancedPanel.showNet(n != null ? n.net() : null, editable);
    }
    advancedPanel.setEditEnabled(editable);
  }

  private void afterRuleMutation() {
    GuiBoardManager bm = getBoardHandling();
    if (bm != null) {
      bm.recalculateLengthViolations();
    }
    refresh();
    if (boardFrame.autorouteParameterWindow != null) {
      boardFrame.autorouteParameterWindow.refresh();
    }
    if (boardFrame.lengthViolationsWindow != null
        && boardFrame.lengthViolationsWindow.isVisible()) {
      boardFrame.lengthViolationsWindow.refresh();
    }
    if (boardFrame.boardPanel != null) {
      boardFrame.boardPanel.repaint();
    }
  }

  private void onStackupChanged() {
    if (updatingUi) {
      return;
    }
    String key = getSelectedStackupKey();
    RouterSettings rs = getRouterSettings();
    if (rs != null) {
      rs.setStackupProfile(key);
    }
    GuiBoardManager bm = getBoardHandling();
    if (bm != null && bm.getWorkspaceSettings() != null) {
      bm.getWorkspaceSettings().setStackupProfile(key);
    }
    refresh();
  }

  private void onToggleAutoDetect() {
    if (updatingUi) {
      return;
    }
    boolean val = autoDetectOnLoadCheck.isSelected();
    RouterSettings rs = getRouterSettings();
    if (rs != null) {
      rs.setAutoDetectDiffPairsEnabled(val);
    }
    GuiBoardManager bm = getBoardHandling();
    if (bm != null && bm.getWorkspaceSettings() != null) {
      bm.getWorkspaceSettings().setAutoDetectDiffPairs(val);
    }
  }

  private void onSettingsChanged(PropertyChangeEvent evt) {
    if (updatingUi) {
      return;
    }
    SwingUtilities.invokeLater(this::refresh);
  }

  private boolean isEditAllowed() {
    GuiBoardManager bm = getBoardHandling();
    if (bm == null || bm.getRoutingBoard() == null || bm.isBoardReadOnly()) {
      return false;
    }
    var thread = bm.getPresentationInteractiveActionThread();
    return thread == null || !thread.isAlive();
  }

  private boolean ensureEditable() {
    if (isEditAllowed()) {
      return true;
    }
    showValidationLater(tm.getText("editing_locked_message"));
    return false;
  }

  private RouterSettings getRouterSettings() {
    GuiBoardManager bm = getBoardHandling();
    return bm != null && bm.getCurrentRoutingJob() != null
        ? bm.getCurrentRoutingJob().routerSettings
        : null;
  }

  private String getSelectedStackupKey() {
    return stackupCombo.getSelectedItem() instanceof LengthTuningUiController.StackupOption opt
        ? opt.key()
        : "auto";
  }

  private void selectStackupKey(String key) {
    String target = key != null ? key.trim().toLowerCase(Locale.ROOT) : "auto";
    for (int i = 0; i < stackupCombo.getItemCount(); i++) {
      var opt = stackupCombo.getItemAt(i);
      if (opt != null && opt.key().equalsIgnoreCase(target)) {
        stackupCombo.setSelectedIndex(i);
        return;
      }
    }
    stackupCombo.setSelectedIndex(0);
  }

  private void onInlinePairEdit(LengthTuningUiController.PairRow row, int col, Object value) {
    if (!ensureEditable() || row == null) {
      return;
    }
    String text = value != null ? value.toString().trim() : "";
    try {
      if (col == DiffPairsTableModel.COL_ZDIFF_TARGET) {
        if (text.isEmpty() || "-".equals(text)) {
          controller.applyPairTargetZdiff(row.pair(), null, getSelectedStackupKey());
        } else {
          Double target = LengthUiUnits.parsePositive(text);
          if (target == null) {
            showValidationLater(tm.getText("invalid_number_message"));
            return;
          }
          controller.applyPairTargetZdiff(row.pair(), target, getSelectedStackupKey());
        }
      } else if (col == DiffPairsTableModel.COL_WIDTH) {
        Double width =
            LengthUiUnits.parseNonNegativeLength(
                text, controller.communication(), controller.transform());
        if (width == null || width <= 0.0) {
          showValidationLater(tm.getText("invalid_number_message"));
          return;
        }
        controller.applyPairWidth(row.pair(), width);
      } else if (col == DiffPairsTableModel.COL_GAP) {
        Double gap =
            LengthUiUnits.parseNonNegativeLength(
                text, controller.communication(), controller.transform());
        if (gap == null) {
          showValidationLater(tm.getText("invalid_number_message"));
          return;
        }
        controller.applyPairGap(row.pair(), gap, getSelectedStackupKey());
      } else if (col == DiffPairsTableModel.COL_MAX_SKEW) {
        Double skew =
            LengthUiUnits.parseNonNegativeLength(
                text, controller.communication(), controller.transform());
        if (skew == null) {
          showValidationLater(tm.getText("invalid_number_message"));
          return;
        }
        controller.applyPairMaxSkew(row.pair(), skew);
      }
      afterRuleMutation();
    } catch (IllegalArgumentException ex) {
      showValidationLater(ex.getMessage());
    }
  }

  private void onInlineGroupEdit(LengthTuningUiController.GroupRow row, int col, Object value) {
    if (!ensureEditable() || row == null) {
      return;
    }
    var g = row.group();
    try {
      if (col == MatchedGroupsTableModel.COL_MODE
          && value instanceof LengthTuningUiController.GroupMatchMode mode) {
        controller.setGroupMatchMode(g, mode);
      } else if (col == MatchedGroupsTableModel.COL_TOLERANCE) {
        boolean delayMode = row.mode() == LengthTuningUiController.GroupMatchMode.DELAY_PS;
        String rawText = value != null ? value.toString().trim() : "";
        if (!delayMode && rawText.endsWith("%")) {
          Double pct = LengthUiUnits.parseNonNegative(rawText.substring(0, rawText.length() - 1));
          if (pct == null) {
            showValidationLater(tm.getText("invalid_number_message"));
            return;
          }
          controller.saveGroupRawNm(
              g.name(),
              g.netNames(),
              0L,
              g.targetLengthNm(),
              pct / 100.0,
              g.minSelfSpacingFactor(),
              0.0,
              0.0,
              0.0);
          afterRuleMutation();
          return;
        }
        Double val =
            delayMode
                ? LengthUiUnits.parseNonNegative(value)
                : LengthUiUnits.parseNonNegativeLength(
                    value, controller.communication(), controller.transform());
        if (val == null) {
          showValidationLater(tm.getText("invalid_number_message"));
          return;
        }
        if (delayMode) {
          controller.saveGroupRawNm(
              g.name(),
              g.netNames(),
              g.toleranceNm(),
              g.targetLengthNm(),
              g.ratioTolerance(),
              g.minSelfSpacingFactor(),
              g.targetDelayPs(),
              val,
              g.phaseFrequencyHz());
        } else {
          controller.saveGroupRawNm(
              g.name(),
              g.netNames(),
              val > 0.0
                  ? LengthUiUnits.userToNm(val, controller.communication(), controller.transform())
                  : 0L,
              g.targetLengthNm(),
              g.ratioTolerance(),
              g.minSelfSpacingFactor(),
              0.0,
              0.0,
              0.0);
        }
      } else if (col == MatchedGroupsTableModel.COL_TARGET) {
        boolean delayMode = row.mode() == LengthTuningUiController.GroupMatchMode.DELAY_PS;
        Double val =
            delayMode
                ? LengthUiUnits.parseNonNegative(value)
                : LengthUiUnits.parseNonNegativeLength(
                    value, controller.communication(), controller.transform());
        if (val == null) {
          showValidationLater(tm.getText("invalid_number_message"));
          return;
        }
        if (delayMode) {
          controller.saveGroupRawNm(
              g.name(),
              g.netNames(),
              g.toleranceNm(),
              g.targetLengthNm(),
              g.ratioTolerance(),
              g.minSelfSpacingFactor(),
              val,
              g.tolerancePs(),
              g.phaseFrequencyHz());
        } else {
          controller.saveGroupRawNm(
              g.name(),
              g.netNames(),
              g.toleranceNm(),
              val > 0.0
                  ? LengthUiUnits.userToNm(val, controller.communication(), controller.transform())
                  : 0L,
              g.ratioTolerance(),
              g.minSelfSpacingFactor(),
              0.0,
              0.0,
              0.0);
        }
      }
      afterRuleMutation();
    } catch (IllegalArgumentException ex) {
      showValidationLater(ex.getMessage());
    }
  }

  private void onInlineNetEdit(LengthTuningUiController.SingleNetRow row, int col, Object value) {
    if (!ensureEditable() || row == null) {
      return;
    }
    Double val =
        LengthUiUnits.parseNonNegativeLength(
            value, controller.communication(), controller.transform());
    if (val == null) {
      showValidationLater(tm.getText("invalid_number_message"));
      return;
    }
    double newMin = col == SingleNetLengthTableModel.COL_MIN ? val : row.minUser();
    double newMax = col == SingleNetLengthTableModel.COL_MAX ? val : row.maxUser();
    try {
      controller.setNetLengthConstraint(row.netName(), newMin, newMax);
      afterRuleMutation();
    } catch (IllegalArgumentException ex) {
      showValidationLater(ex.getMessage());
    }
  }

  /** Defers modal validation popups so terminateEditOnFocusLost never deadlocks focus. */
  private void showValidationLater(String message) {
    SwingUtilities.invokeLater(
        () ->
            JOptionPane.showMessageDialog(
                this, message, tm.getText("title"), JOptionPane.WARNING_MESSAGE));
  }

  private Set<String> getSelectedPairNames() {
    Set<String> names = new LinkedHashSet<>();
    if (pairsTable == null) {
      return names;
    }
    for (int viewRow : pairsTable.getSelectedRows()) {
      var row = diffPairsModel.getRow(pairsTable.convertRowIndexToModel(viewRow));
      if (row != null) {
        names.add(row.baseName().toLowerCase(Locale.ROOT));
      }
    }
    return names;
  }

  private String getSelectedGroupName() {
    int r = groupsTable != null ? groupsTable.getSelectedRow() : -1;
    if (r < 0) {
      return null;
    }
    var row = matchedGroupsModel.getRow(groupsTable.convertRowIndexToModel(r));
    return row != null ? row.name() : null;
  }

  private String getSelectedNetName() {
    int r = singleNetsTable != null ? singleNetsTable.getSelectedRow() : -1;
    if (r < 0) {
      return null;
    }
    var row = singleNetModel.getRow(singleNetsTable.convertRowIndexToModel(r));
    return row != null ? row.netName() : null;
  }

  private void restorePairSelection(Set<String> baseNamesLower) {
    if (baseNamesLower == null || baseNamesLower.isEmpty()) {
      return;
    }
    for (int i = 0; i < diffPairsModel.getRowCount(); i++) {
      var r = diffPairsModel.getRow(i);
      if (r != null && baseNamesLower.contains(r.baseName().toLowerCase(Locale.ROOT))) {
        int viewRow = pairsTable.convertRowIndexToView(i);
        if (viewRow >= 0) {
          pairsTable.addRowSelectionInterval(viewRow, viewRow);
        }
      }
    }
  }

  private void restoreGroupSelection(String groupName) {
    if (groupName == null) {
      return;
    }
    for (int i = 0; i < matchedGroupsModel.getRowCount(); i++) {
      var r = matchedGroupsModel.getRow(i);
      if (r != null && groupName.equalsIgnoreCase(r.name())) {
        int viewRow = groupsTable.convertRowIndexToView(i);
        if (viewRow >= 0) {
          groupsTable.setRowSelectionInterval(viewRow, viewRow);
        }
        return;
      }
    }
  }

  private void restoreNetSelection(String netName) {
    if (netName == null) {
      return;
    }
    for (int i = 0; i < singleNetModel.getRowCount(); i++) {
      var r = singleNetModel.getRow(i);
      if (r != null && netName.equalsIgnoreCase(r.netName())) {
        int viewRow = singleNetsTable.convertRowIndexToView(i);
        if (viewRow >= 0) {
          singleNetsTable.setRowSelectionInterval(viewRow, viewRow);
        }
        return;
      }
    }
  }

  private static void setPreferredWidths(JTable table, int[] widths) {
    for (int i = 0; i < widths.length && i < table.getColumnModel().getColumnCount(); i++) {
      table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
    }
  }

  private static void addDialogRow(
      JPanel panel, GridBagConstraints gbc, int row, String label, java.awt.Component comp) {
    gbc.gridx = 0;
    gbc.gridy = row;
    panel.add(new JLabel(label), gbc);
    gbc.gridx = 1;
    panel.add(comp, gbc);
  }
}
