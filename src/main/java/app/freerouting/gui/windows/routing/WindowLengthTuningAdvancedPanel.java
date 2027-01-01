package app.freerouting.gui.windows.routing;

import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetMeanderConstraint;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

/**
 * Context-sensitive collapsible advanced panel for {@link WindowLengthTuning}. Shows only the
 * fields relevant to the active tab (Pair, Group, or Single Net) plus a compact Board Defaults row,
 * resets cleanly when switching items, dirty-checks on focus loss so unchanged fields never trigger
 * spurious refreshes, and keeps inline {@code Saved} / validation status visible.
 */
public final class WindowLengthTuningAdvancedPanel extends JPanel {

  private static final String CARD_PAIR = "pair";
  private static final String CARD_GROUP = "group";
  private static final String CARD_NET = "net";

  private final LengthTuningUiController controller;
  private final Runnable onRuleChanged;

  private final JLabel contextLabel = new JLabel("Select a pair, group, or net above.");
  private final JLabel statusLabel = new JLabel(" ");
  private final CardLayout cardLayout = new CardLayout();
  private final JPanel cardPanel = new JPanel(cardLayout);
  private final Map<JTextField, String> focusBaseline = new HashMap<>();

  // Dynamic unit labels
  private final JLabel maxUncoupledLabel = new JLabel();
  private final JLabel pairMinAmpLabel = new JLabel();
  private final JLabel pairMaxAmpLabel = new JLabel();
  private final JLabel pairSpacingLabel = new JLabel();
  private final JLabel netMinAmpLabel = new JLabel();
  private final JLabel netMaxAmpLabel = new JLabel();
  private final JLabel netSpacingLabel = new JLabel();
  private final JLabel effViaLabel = new JLabel();

  // Pair card fields
  private final JTextField maxUncoupledField = new JTextField(8);
  private final JTextField maxSkewPsField = new JTextField(8);
  private final JComboBox<CornerStyle> pairCornerCombo = new JComboBox<>(CornerStyle.values());
  private final JTextField pairRadiusPctField = new JTextField(5);
  private final JTextField pairMinAmpField = new JTextField(7);
  private final JTextField pairMaxAmpField = new JTextField(7);
  private final JTextField pairMeanderSpacingField = new JTextField(7);
  private final JCheckBox pairSingleSidedCheck = new JCheckBox("Single-sided meanders");

  // Group card fields
  private final JTextField groupTargetPsField = new JTextField(8);
  private final JTextField groupTolPsField = new JTextField(8);
  private final JTextField groupPhaseHzField = new JTextField(10);
  private final JTextField groupRatioTolField = new JTextField(7);
  private final JTextField groupSpacingFactorField = new JTextField(6);

  // Single-net card fields
  private final JComboBox<CornerStyle> netCornerCombo = new JComboBox<>(CornerStyle.values());
  private final JTextField netRadiusPctField = new JTextField(5);
  private final JTextField netMinAmpField = new JTextField(7);
  private final JTextField netMaxAmpField = new JTextField(7);
  private final JTextField netMeanderSpacingField = new JTextField(7);
  private final JCheckBox netSingleSidedCheck = new JCheckBox("Single-sided meanders");

  // Global defaults row
  private final JTextField selfSpacingFactorField = new JTextField(6);
  private final JTextField effectiveViaLengthField = new JTextField(8);

  private DifferentialPair selectedPair;
  private MatchedLengthGroup selectedGroup;
  private Net selectedNet;
  private String activeCard = CARD_PAIR;
  private String unitLabel;
  private boolean updating;
  private boolean editEnabled = true;

  public WindowLengthTuningAdvancedPanel(
      LengthTuningUiController controller, Runnable onRuleChanged) {
    this.controller = controller;
    this.onRuleChanged = onRuleChanged;
    this.unitLabel = controller.userUnitLabel();

    setLayout(new BorderLayout(6, 4));
    JPanel header = new JPanel(new BorderLayout(8, 0));
    header.add(contextLabel, BorderLayout.WEST);
    statusLabel.setForeground(new Color(40, 110, 50));
    header.add(statusLabel, BorderLayout.EAST);

    cardPanel.add(buildPairCard(), CARD_PAIR);
    cardPanel.add(buildGroupCard(), CARD_GROUP);
    cardPanel.add(buildNetCard(), CARD_NET);

    JPanel globalRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
    globalRow.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(210, 210, 210)));
    selfSpacingFactorField.setToolTipText(
        "Minimum spacing between parallel meander legs as a multiple of trace width (3.0 = 3W). Lower packs tighter; higher reduces crosstalk.");
    effectiveViaLengthField.setToolTipText(
        "Fallback Z-axis barrel length added per via when layer Z coordinates are unavailable (blank = use layer stackup).");

    globalRow.add(new JLabel("Board defaults:"));
    globalRow.add(new JLabel("Self-spacing (W mult):"));
    globalRow.add(selfSpacingFactorField);
    globalRow.add(effViaLabel);
    globalRow.add(effectiveViaLengthField);

    attachAutoCommit(selfSpacingFactorField, this::commitGlobalChanges);
    attachAutoCommit(effectiveViaLengthField, this::commitGlobalChanges);

    add(header, BorderLayout.NORTH);
    add(cardPanel, BorderLayout.CENTER);
    add(globalRow, BorderLayout.SOUTH);

    applyUnitLabels(this.unitLabel);
    refreshGlobalFields();
  }

  /** Updates border and unit-bearing field labels when the board display unit changes. */
  public void updateUnitLabel(String newUnitLabel) {
    if (newUnitLabel == null) {
      return;
    }
    this.unitLabel = newUnitLabel;
    applyUnitLabels(newUnitLabel);
  }

  private void applyUnitLabels(String unit) {
    setBorder(BorderFactory.createTitledBorder("Advanced (" + unit + ") — changes auto-save"));
    maxUncoupledLabel.setText("Max uncoupled (" + unit + "):");
    pairMinAmpLabel.setText("Min amp (" + unit + "):");
    pairMaxAmpLabel.setText("Max amp (" + unit + "):");
    pairSpacingLabel.setText("Meander spacing (" + unit + "):");
    netMinAmpLabel.setText("Min amp (" + unit + "):");
    netMaxAmpLabel.setText("Max amp (" + unit + "):");
    netSpacingLabel.setText("Meander spacing (" + unit + "):");
    effViaLabel.setText("Eff. via Z (" + unit + "):");
  }

  private JPanel buildPairCard() {
    JPanel p = new JPanel(new GridBagLayout());
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.insets = new Insets(2, 6, 2, 6);
    gbc.anchor = GridBagConstraints.WEST;

    maxUncoupledField.setToolTipText(
        "Maximum allowed length where the P and N legs run apart from their target coupled gap (e.g. near pads/vias).");
    maxSkewPsField.setToolTipText(
        "Requires a Tuning Profile with ps/cm propagation delay. Checked in addition to physical Max Skew when both are set.");
    pairCornerCombo.setToolTipText(
        "Corner shape for skew-bump meanders (fillet = rounded, chamfer = 45-degree).");
    pairRadiusPctField.setToolTipText("Corner rounding/chamfer percentage (0-100%; default 80%).");
    pairMinAmpField.setToolTipText(
        "Minimum excursion height for inserted meanders (blank = default).");
    pairMaxAmpField.setToolTipText(
        "Maximum excursion height for inserted meanders (blank = default).");
    pairMeanderSpacingField.setToolTipText(
        "Spacing between parallel meander legs (typically 3x trace width). Separate from differential coupled Gap. Applies to both P and N legs.");
    pairSingleSidedCheck.setToolTipText(
        "Keep meanders on one side of the trace instead of alternating sides.");

    addField(p, gbc, 0, 0, maxUncoupledLabel, maxUncoupledField);
    addField(p, gbc, 0, 2, new JLabel("Pair max skew (ps):"), maxSkewPsField);
    addField(p, gbc, 0, 4, new JLabel("Meander corner:"), pairCornerCombo);
    addField(p, gbc, 1, 0, pairMinAmpLabel, pairMinAmpField);
    addField(p, gbc, 1, 2, pairMaxAmpLabel, pairMaxAmpField);
    addField(p, gbc, 1, 4, pairSpacingLabel, pairMeanderSpacingField);
    addField(p, gbc, 2, 0, new JLabel("Radius (%):"), pairRadiusPctField);
    gbc.gridx = 2;
    gbc.gridy = 2;
    gbc.gridwidth = 2;
    p.add(pairSingleSidedCheck, gbc);

    Runnable commitLimits = () -> commitPairChanges(false);
    Runnable commitMeander = () -> commitPairChanges(true);
    attachAutoCommit(maxUncoupledField, commitLimits);
    attachAutoCommit(maxSkewPsField, commitLimits);
    attachAutoCommit(pairMinAmpField, commitMeander);
    attachAutoCommit(pairMaxAmpField, commitMeander);
    attachAutoCommit(pairMeanderSpacingField, commitMeander);
    attachAutoCommit(pairRadiusPctField, commitMeander);
    pairCornerCombo.addActionListener(_ -> commitPairChanges(true));
    pairSingleSidedCheck.addActionListener(_ -> commitPairChanges(true));
    return p;
  }

  private JPanel buildGroupCard() {
    JPanel p = new JPanel(new GridBagLayout());
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.insets = new Insets(2, 6, 2, 6);
    gbc.anchor = GridBagConstraints.WEST;

    JLabel note =
        new JLabel(
            "Match by length OR delay (ps). Any positive ps/Hz value switches this group to delay mode (blank self-spacing resets to board default).");
    note.setForeground(new Color(80, 80, 80));
    gbc.gridx = 0;
    gbc.gridy = 0;
    gbc.gridwidth = 6;
    p.add(note, gbc);
    gbc.gridwidth = 1;

    groupTargetPsField.setToolTipText(
        "Explicit target propagation delay in picoseconds (blank = match slowest member).");
    groupTolPsField.setToolTipText(
        "Maximum allowed propagation-delay spread across group members in picoseconds.");
    groupPhaseHzField.setToolTipText("Optional signal frequency (Hz) for phase-matching mode.");
    groupRatioTolField.setToolTipText(
        "Fractional tolerance fallback (e.g. 0.05 = 5% of reference length/delay).");
    groupSpacingFactorField.setToolTipText(
        "Per-group self-spacing multiplier override (blank = use board default).");

    addField(p, gbc, 1, 0, new JLabel("Target delay (ps):"), groupTargetPsField);
    addField(p, gbc, 1, 2, new JLabel("Tolerance (ps):"), groupTolPsField);
    addField(p, gbc, 1, 4, new JLabel("Phase freq (Hz):"), groupPhaseHzField);
    addField(p, gbc, 2, 0, new JLabel("Ratio tol:"), groupRatioTolField);
    addField(p, gbc, 2, 2, new JLabel("Self-spacing (W mult):"), groupSpacingFactorField);

    Runnable commit = this::commitGroupChanges;
    attachAutoCommit(groupTargetPsField, commit);
    attachAutoCommit(groupTolPsField, commit);
    attachAutoCommit(groupPhaseHzField, commit);
    attachAutoCommit(groupRatioTolField, commit);
    attachAutoCommit(groupSpacingFactorField, commit);
    return p;
  }

  private JPanel buildNetCard() {
    JPanel p = new JPanel(new GridBagLayout());
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.insets = new Insets(2, 6, 2, 6);
    gbc.anchor = GridBagConstraints.WEST;

    netCornerCombo.setToolTipText(
        "Corner shape for length-tuning meanders (fillet = rounded, chamfer = 45-degree).");
    netRadiusPctField.setToolTipText("Corner rounding/chamfer percentage (0-100%; default 80%).");
    netMinAmpField.setToolTipText(
        "Minimum excursion height for inserted meanders (blank = default).");
    netMaxAmpField.setToolTipText(
        "Maximum excursion height for inserted meanders (blank = default).");
    netMeanderSpacingField.setToolTipText(
        "Spacing between parallel meander legs (typically 3x trace width).");
    netSingleSidedCheck.setToolTipText(
        "Keep meanders on one side of the trace instead of alternating sides.");

    addField(p, gbc, 0, 0, new JLabel("Meander corner:"), netCornerCombo);
    addField(p, gbc, 0, 2, new JLabel("Radius (%):"), netRadiusPctField);
    addField(p, gbc, 0, 4, netSpacingLabel, netMeanderSpacingField);
    addField(p, gbc, 1, 0, netMinAmpLabel, netMinAmpField);
    addField(p, gbc, 1, 2, netMaxAmpLabel, netMaxAmpField);
    gbc.gridx = 4;
    gbc.gridy = 1;
    gbc.gridwidth = 2;
    p.add(netSingleSidedCheck, gbc);

    Runnable commit = this::commitNetChanges;
    attachAutoCommit(netRadiusPctField, commit);
    attachAutoCommit(netMeanderSpacingField, commit);
    attachAutoCommit(netMinAmpField, commit);
    attachAutoCommit(netMaxAmpField, commit);
    netCornerCombo.addActionListener(_ -> commitNetChanges());
    netSingleSidedCheck.addActionListener(_ -> commitNetChanges());
    return p;
  }

  public void setEditEnabled(boolean enabled) {
    this.editEnabled = enabled;
    boolean hasPair = enabled && selectedPair != null && CARD_PAIR.equals(activeCard);
    boolean hasGroup = enabled && selectedGroup != null && CARD_GROUP.equals(activeCard);
    boolean hasNet = enabled && selectedNet != null && CARD_NET.equals(activeCard);

    maxUncoupledField.setEnabled(hasPair);
    maxSkewPsField.setEnabled(hasPair);
    pairCornerCombo.setEnabled(hasPair);
    pairRadiusPctField.setEnabled(hasPair);
    pairMinAmpField.setEnabled(hasPair);
    pairMaxAmpField.setEnabled(hasPair);
    pairMeanderSpacingField.setEnabled(hasPair);
    pairSingleSidedCheck.setEnabled(hasPair);

    groupTargetPsField.setEnabled(hasGroup);
    groupTolPsField.setEnabled(hasGroup);
    groupPhaseHzField.setEnabled(hasGroup);
    groupRatioTolField.setEnabled(hasGroup);
    groupSpacingFactorField.setEnabled(hasGroup);

    netCornerCombo.setEnabled(hasNet);
    netRadiusPctField.setEnabled(hasNet);
    netMinAmpField.setEnabled(hasNet);
    netMaxAmpField.setEnabled(hasNet);
    netMeanderSpacingField.setEnabled(hasNet);
    netSingleSidedCheck.setEnabled(hasNet);

    selfSpacingFactorField.setEnabled(enabled);
    effectiveViaLengthField.setEnabled(enabled);
  }

  public void showPair(DifferentialPair pair, boolean editable) {
    updating = true;
    try {
      this.activeCard = CARD_PAIR;
      this.selectedPair = pair;
      this.selectedGroup = null;
      this.selectedNet = null;
      cardLayout.show(cardPanel, CARD_PAIR);
      if (pair == null || pair.positiveNet() == null) {
        contextLabel.setText(
            "Select a differential pair above to edit uncoupled length / meander (applies to P & N).");
        maxUncoupledField.setText("");
        maxSkewPsField.setText("");
        loadMeander(
            null,
            pairCornerCombo,
            pairRadiusPctField,
            pairMinAmpField,
            pairMaxAmpField,
            pairMeanderSpacingField,
            pairSingleSidedCheck);
      } else {
        contextLabel.setText("Pair: " + pair.baseName() + " (meander edits apply to both P & N)");
        maxUncoupledField.setText(
            pair.hasMaxUncoupledLength()
                ? LengthUiUnits.formatEditable(
                    LengthUiUnits.boardToUser(pair.maxUncoupledLength(), controller.transform()))
                : "");
        maxSkewPsField.setText(
            pair.hasMaxSkewPs() ? String.format(Locale.ROOT, "%.2f", pair.maxSkewPs()) : "");
        loadMeander(
            pair.positiveNet().getMeanderConstraint(),
            pairCornerCombo,
            pairRadiusPctField,
            pairMinAmpField,
            pairMaxAmpField,
            pairMeanderSpacingField,
            pairSingleSidedCheck);
      }
      setEditEnabled(editable);
      snapshotBaselines();
    } finally {
      updating = false;
    }
  }

  public void showGroup(MatchedLengthGroup group, boolean editable) {
    updating = true;
    try {
      this.activeCard = CARD_GROUP;
      this.selectedPair = null;
      this.selectedGroup = group;
      this.selectedNet = null;
      cardLayout.show(cardPanel, CARD_GROUP);
      if (group == null) {
        contextLabel.setText(
            "Select a matched group above to edit delay (ps/Hz) or ratio tolerance.");
        groupTargetPsField.setText("");
        groupTolPsField.setText("");
        groupPhaseHzField.setText("");
        groupRatioTolField.setText("");
        groupSpacingFactorField.setText("");
      } else {
        contextLabel.setText("Group: " + group.name());
        groupTargetPsField.setText(
            group.targetDelayPs() > 0.0
                ? String.format(Locale.ROOT, "%.2f", group.targetDelayPs())
                : "");
        groupTolPsField.setText(
            group.tolerancePs() > 0.0
                ? String.format(Locale.ROOT, "%.2f", group.tolerancePs())
                : "");
        groupPhaseHzField.setText(
            group.phaseFrequencyHz() > 0.0
                ? String.format(Locale.ROOT, "%.0f", group.phaseFrequencyHz())
                : "");
        groupRatioTolField.setText(
            group.ratioTolerance() > 0.0
                ? String.format(Locale.ROOT, "%.4f", group.ratioTolerance())
                : "");
        groupSpacingFactorField.setText(
            group.minSelfSpacingFactor() > 0.0
                ? String.format(Locale.ROOT, "%.1f", group.minSelfSpacingFactor())
                : "");
      }
      setEditEnabled(editable);
      snapshotBaselines();
    } finally {
      updating = false;
    }
  }

  public void showNet(Net net, boolean editable) {
    updating = true;
    try {
      this.activeCard = CARD_NET;
      this.selectedPair = null;
      this.selectedGroup = null;
      this.selectedNet = net;
      cardLayout.show(cardPanel, CARD_NET);
      if (net == null) {
        contextLabel.setText("Select a single net above to edit custom meander geometry.");
        loadMeander(
            null,
            netCornerCombo,
            netRadiusPctField,
            netMinAmpField,
            netMaxAmpField,
            netMeanderSpacingField,
            netSingleSidedCheck);
      } else {
        contextLabel.setText("Net: " + net.name);
        loadMeander(
            net.getMeanderConstraint(),
            netCornerCombo,
            netRadiusPctField,
            netMinAmpField,
            netMaxAmpField,
            netMeanderSpacingField,
            netSingleSidedCheck);
      }
      setEditEnabled(editable);
      snapshotBaselines();
    } finally {
      updating = false;
    }
  }

  public void refreshGlobalFields() {
    updating = true;
    try {
      var r = controller.rules();
      if (r == null) {
        return;
      }
      selfSpacingFactorField.setText(
          String.format(Locale.ROOT, "%.1f", r.getMeanderSelfSpacingFactor()));
      effectiveViaLengthField.setText(
          r.getEffectiveViaLength() > 0.0
              ? LengthUiUnits.formatEditable(
                  LengthUiUnits.boardToUser(r.getEffectiveViaLength(), controller.transform()))
              : "");
      snapshotBaselines();
    } finally {
      updating = false;
    }
  }

  private void snapshotBaselines() {
    focusBaseline.put(maxUncoupledField, maxUncoupledField.getText());
    focusBaseline.put(maxSkewPsField, maxSkewPsField.getText());
    focusBaseline.put(pairRadiusPctField, pairRadiusPctField.getText());
    focusBaseline.put(pairMinAmpField, pairMinAmpField.getText());
    focusBaseline.put(pairMaxAmpField, pairMaxAmpField.getText());
    focusBaseline.put(pairMeanderSpacingField, pairMeanderSpacingField.getText());
    focusBaseline.put(groupTargetPsField, groupTargetPsField.getText());
    focusBaseline.put(groupTolPsField, groupTolPsField.getText());
    focusBaseline.put(groupPhaseHzField, groupPhaseHzField.getText());
    focusBaseline.put(groupRatioTolField, groupRatioTolField.getText());
    focusBaseline.put(groupSpacingFactorField, groupSpacingFactorField.getText());
    focusBaseline.put(netRadiusPctField, netRadiusPctField.getText());
    focusBaseline.put(netMinAmpField, netMinAmpField.getText());
    focusBaseline.put(netMaxAmpField, netMaxAmpField.getText());
    focusBaseline.put(netMeanderSpacingField, netMeanderSpacingField.getText());
    focusBaseline.put(selfSpacingFactorField, selfSpacingFactorField.getText());
    focusBaseline.put(effectiveViaLengthField, effectiveViaLengthField.getText());
  }

  public void clearStatus() {
    statusLabel.setText(" ");
  }

  private void setStatusOk(String message) {
    statusLabel.setForeground(new Color(40, 110, 50));
    statusLabel.setText(message);
  }

  private void setStatusError(String message) {
    statusLabel.setForeground(new Color(160, 40, 20));
    statusLabel.setText(message);
  }

  private void loadMeander(
      NetMeanderConstraint m,
      JComboBox<CornerStyle> cornerCombo,
      JTextField radiusField,
      JTextField minField,
      JTextField maxField,
      JTextField spacingField,
      JCheckBox singleCheck) {
    if (m == null) {
      cornerCombo.setSelectedItem(NetMeanderConstraint.DEFAULT_CORNER_STYLE);
      radiusField.setText(
          String.format(Locale.ROOT, "%.0f", NetMeanderConstraint.DEFAULT_RADIUS_PERCENTAGE));
      minField.setText("");
      maxField.setText("");
      spacingField.setText("");
      singleCheck.setSelected(NetMeanderConstraint.DEFAULT_SINGLE_SIDED);
      return;
    }
    cornerCombo.setSelectedItem(m.cornerStyle());
    radiusField.setText(String.format(Locale.ROOT, "%.0f", m.radiusPercentage()));
    minField.setText(
        m.minAmplitude() > 0.0
            ? LengthUiUnits.formatEditable(
                LengthUiUnits.boardToUser(m.minAmplitude(), controller.transform()))
            : "");
    maxField.setText(
        m.maxAmplitude() > 0.0
            ? LengthUiUnits.formatEditable(
                LengthUiUnits.boardToUser(m.maxAmplitude(), controller.transform()))
            : "");
    spacingField.setText(
        m.spacing() > 0.0
            ? LengthUiUnits.formatEditable(
                LengthUiUnits.boardToUser(m.spacing(), controller.transform()))
            : "");
    singleCheck.setSelected(m.singleSided());
  }

  private void commitPairChanges(boolean includeMeander) {
    if (updating || !editEnabled || selectedPair == null) {
      return;
    }
    try {
      double uncoupled = parseLengthOrZero(maxUncoupledField.getText(), "Max uncoupled length");
      double skewPs = parseNumberOrZero(maxSkewPsField.getText(), "Pair max skew (ps)");
      controller.setPairAdvanced(selectedPair, uncoupled, skewPs);
      String note = "Saved";
      if (includeMeander
          && selectedPair.positiveNet() != null
          && selectedPair.negativeNet() != null) {
        MeanderResult built =
            buildMeander(
                pairCornerCombo,
                pairRadiusPctField,
                pairMinAmpField,
                pairMaxAmpField,
                pairMeanderSpacingField,
                pairSingleSidedCheck);
        controller.setNetMeanderConstraint(selectedPair.positiveNet().name, built.constraint());
        controller.setNetMeanderConstraint(selectedPair.negativeNet().name, built.constraint());
        if (built.radiusClamped()) {
          note = "Saved (radius clamped to 0-100%)";
        }
      }
      setStatusOk(note);
      notifyChanged();
    } catch (IllegalArgumentException ex) {
      setStatusError(ex.getMessage());
    }
  }

  private void commitGroupChanges() {
    if (updating || !editEnabled || selectedGroup == null) {
      return;
    }
    try {
      double targetPs = parseNumberOrZero(groupTargetPsField.getText(), "Target delay (ps)");
      double tolPs = parseNumberOrZero(groupTolPsField.getText(), "Tolerance (ps)");
      double freqHz = parseNumberOrZero(groupPhaseHzField.getText(), "Phase freq (Hz)");
      double ratioTol = parseNumberOrZero(groupRatioTolField.getText(), "Ratio tolerance");
      double spacingFactor =
          parseNumberOrZero(groupSpacingFactorField.getText(), "Group self-spacing factor");
      // Preserve canonical nanometer bounds directly — no lossy double round-trip.
      controller.saveGroupRawNm(
          selectedGroup.name(),
          selectedGroup.netNames(),
          selectedGroup.toleranceNm(),
          selectedGroup.targetLengthNm(),
          ratioTol,
          spacingFactor,
          targetPs,
          tolPs,
          freqHz);
      setStatusOk("Saved");
      notifyChanged();
    } catch (IllegalArgumentException ex) {
      setStatusError(ex.getMessage());
    }
  }

  private void commitNetChanges() {
    if (updating || !editEnabled || selectedNet == null) {
      return;
    }
    try {
      MeanderResult built =
          buildMeander(
              netCornerCombo,
              netRadiusPctField,
              netMinAmpField,
              netMaxAmpField,
              netMeanderSpacingField,
              netSingleSidedCheck);
      controller.setNetMeanderConstraint(selectedNet.name, built.constraint());
      setStatusOk(built.radiusClamped() ? "Saved (radius clamped to 0-100%)" : "Saved");
      notifyChanged();
    } catch (IllegalArgumentException ex) {
      setStatusError(ex.getMessage());
    }
  }

  private void commitGlobalChanges() {
    if (updating || !editEnabled) {
      return;
    }
    try {
      double factor = parseNumberOrZero(selfSpacingFactorField.getText(), "Self-spacing factor");
      if (factor <= 0.0) {
        throw new IllegalArgumentException("Self-spacing factor must be > 0.");
      }
      double effVia = parseLengthOrZero(effectiveViaLengthField.getText(), "Effective via Z");
      controller.setMeanderSelfSpacingFactor(factor);
      controller.setEffectiveViaLengthUser(effVia);
      setStatusOk("Saved");
      notifyChanged();
    } catch (IllegalArgumentException ex) {
      setStatusError(ex.getMessage());
    }
  }

  private void notifyChanged() {
    if (onRuleChanged != null) {
      onRuleChanged.run();
    }
  }

  private record MeanderResult(NetMeanderConstraint constraint, boolean radiusClamped) {}

  private MeanderResult buildMeander(
      JComboBox<CornerStyle> cornerCombo,
      JTextField radiusField,
      JTextField minField,
      JTextField maxField,
      JTextField spacingField,
      JCheckBox singleCheck) {
    double minAmp =
        LengthUiUnits.userToBoard(
            parseLengthOrZero(minField.getText(), "Min amplitude"), controller.transform());
    double maxAmp =
        LengthUiUnits.userToBoard(
            parseLengthOrZero(maxField.getText(), "Max amplitude"), controller.transform());
    double spacing =
        LengthUiUnits.userToBoard(
            parseLengthOrZero(spacingField.getText(), "Meander spacing"), controller.transform());
    if (maxAmp > 0.0 && minAmp > maxAmp) {
      throw new IllegalArgumentException("Min amplitude cannot exceed max amplitude.");
    }
    String rawRadius = radiusField.getText() != null ? radiusField.getText().trim() : "";
    double radiusPct;
    if (rawRadius.isEmpty()) {
      radiusPct = NetMeanderConstraint.DEFAULT_RADIUS_PERCENTAGE;
    } else {
      Double parsed = LengthUiUnits.parseNonNegative(rawRadius);
      if (parsed == null) {
        throw new IllegalArgumentException("Radius % must be >= 0.");
      }
      radiusPct = parsed;
    }
    boolean clamped = radiusPct > 100.0;
    CornerStyle style =
        cornerCombo.getSelectedItem() instanceof CornerStyle cs
            ? cs
            : NetMeanderConstraint.DEFAULT_CORNER_STYLE;
    return new MeanderResult(
        new NetMeanderConstraint(
            minAmp, maxAmp, spacing, style, radiusPct, singleCheck.isSelected()),
        clamped);
  }

  private void attachAutoCommit(JTextField field, Runnable commit) {
    field.addActionListener(
        _ -> {
          focusBaseline.put(field, field.getText());
          commit.run();
        });
    field.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent e) {
            focusBaseline.put(field, field.getText());
          }

          @Override
          public void focusLost(FocusEvent e) {
            String before = focusBaseline.get(field);
            String now = field.getText();
            if (before == null || before.equals(now)) {
              return;
            }
            focusBaseline.put(field, now);
            commit.run();
          }
        });
  }

  private double parseLengthOrZero(String text, String label) {
    if (text == null || text.isBlank()) {
      return 0.0;
    }
    Double v =
        LengthUiUnits.parseNonNegativeLength(
            text, controller.communication(), controller.transform());
    if (v == null) {
      throw new IllegalArgumentException(label + " must be a valid non-negative length.");
    }
    return v;
  }

  private static double parseNumberOrZero(String text, String label) {
    if (text == null || text.isBlank()) {
      return 0.0;
    }
    Double v = LengthUiUnits.parseNonNegative(text);
    if (v == null) {
      throw new IllegalArgumentException(label + " must be >= 0.");
    }
    return v;
  }

  private static void addField(
      JPanel panel, GridBagConstraints gbc, int row, int col, JLabel label, java.awt.Component c) {
    gbc.gridx = col;
    gbc.gridy = row;
    panel.add(label, gbc);
    gbc.gridx = col + 1;
    panel.add(c, gbc);
  }
}
