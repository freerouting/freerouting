package app.freerouting.gui.windows.routing;

import app.freerouting.gui.controls.PlaceholderTextField;
import app.freerouting.rules.MatchedLengthGroup;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Compact modal dialogs for reviewing auto-detected pairs/buses, creating matched groups via
 * wildcard/regex patterns, and adding single-net or differential-pair constraints without scrolling
 * giant flat net lists.
 */
public final class PatternNetPickerDialog {

  private static final int SEARCH_RESULT_LIMIT = 100;

  private PatternNetPickerDialog() {}

  /**
   * Shows a single checklist modal (replacing silent auto-mutation and sequential popup loops).
   * Returns the selected indices, or {@code null} if cancelled.
   */
  public static List<Integer> showChecklistDialog(
      Window owner,
      String title,
      String headerText,
      List<String> itemLabels,
      boolean defaultChecked,
      String confirmLabel) {
    if (itemLabels == null || itemLabels.isEmpty()) {
      return List.of();
    }
    JDialog dialog = new JDialog(owner, title, JDialog.ModalityType.APPLICATION_MODAL);
    dialog.setLayout(new BorderLayout(8, 8));
    ((JPanel) dialog.getContentPane()).setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

    JPanel top = new JPanel(new BorderLayout(6, 4));
    top.add(new JLabel(headerText), BorderLayout.NORTH);
    JPanel selectRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
    JButton allBtn = new JButton("Select All");
    JButton noneBtn = new JButton("Select None");
    selectRow.add(allBtn);
    selectRow.add(noneBtn);
    top.add(selectRow, BorderLayout.SOUTH);

    JPanel listPanel = new JPanel();
    listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
    List<JCheckBox> boxes = new ArrayList<>(itemLabels.size());
    for (String label : itemLabels) {
      JCheckBox cb = new JCheckBox(label, defaultChecked);
      cb.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));
      boxes.add(cb);
      listPanel.add(cb);
    }
    allBtn.addActionListener(_ -> boxes.forEach(b -> b.setSelected(true)));
    noneBtn.addActionListener(_ -> boxes.forEach(b -> b.setSelected(false)));

    JScrollPane scroll = new JScrollPane(listPanel);
    scroll.setPreferredSize(new Dimension(520, Math.min(320, Math.max(120, boxes.size() * 26))));

    List<Integer> accepted = new ArrayList<>();
    final boolean[] confirmed = {false};
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    JButton cancelBtn = new JButton("Cancel");
    cancelBtn.addActionListener(_ -> dialog.dispose());
    JButton okBtn = new JButton(confirmLabel);
    okBtn.addActionListener(
        _ -> {
          for (int i = 0; i < boxes.size(); i++) {
            if (boxes.get(i).isSelected()) {
              accepted.add(i);
            }
          }
          confirmed[0] = true;
          dialog.dispose();
        });
    buttons.add(cancelBtn);
    buttons.add(okBtn);
    dialog.getRootPane().setDefaultButton(okBtn);

    dialog.add(top, BorderLayout.NORTH);
    dialog.add(scroll, BorderLayout.CENTER);
    dialog.add(buttons, BorderLayout.SOUTH);
    dialog.pack();
    dialog.setLocationRelativeTo(owner);
    dialog.setVisible(true);
    return confirmed[0] ? accepted : null;
  }

  /** Shows a dialog to create or edit a {@link MatchedLengthGroup} using pattern matching. */
  public static boolean showGroupDialog(
      Window owner, LengthTuningUiController controller, MatchedLengthGroup existing) {
    String unit = controller.userUnitLabel();
    boolean isDelayMode =
        existing != null
            && (existing.targetDelayPs() > 0.0
                || existing.tolerancePs() > 0.0
                || existing.phaseFrequencyHz() > 0.0);

    JDialog dialog =
        new JDialog(
            owner,
            existing == null ? "New Matched Length Group" : "Edit Group: " + existing.name(),
            JDialog.ModalityType.APPLICATION_MODAL);
    dialog.setLayout(new BorderLayout(8, 8));
    ((JPanel) dialog.getContentPane()).setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

    JPanel form = new JPanel(new GridBagLayout());
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.insets = new Insets(4, 4, 4, 4);
    gbc.anchor = GridBagConstraints.WEST;
    gbc.fill = GridBagConstraints.HORIZONTAL;

    JTextField nameField = new JTextField(existing != null ? existing.name() : "", 22);
    PlaceholderTextField patternField =
        new PlaceholderTextField("Pattern e.g. DDR_D*, DQ[0-7], or /regex/");
    JTextField toleranceField =
        new JTextField(
            isDelayMode
                ? (existing.tolerancePs() > 0.0 ? String.valueOf(existing.tolerancePs()) : "")
                : (existing != null && existing.toleranceNm() > 0L
                    ? LengthUiUnits.formatEditable(
                        LengthUiUnits.nmToUser(
                            existing.toleranceNm(),
                            controller.communication(),
                            controller.transform()))
                    : (existing == null ? "0.500" : "")),
            10);
    JTextField targetField =
        new JTextField(
            isDelayMode
                ? (existing.targetDelayPs() > 0.0 ? String.valueOf(existing.targetDelayPs()) : "")
                : (existing != null && existing.targetLengthNm() > 0L
                    ? LengthUiUnits.formatEditable(
                        LengthUiUnits.nmToUser(
                            existing.targetLengthNm(),
                            controller.communication(),
                            controller.transform()))
                    : ""),
            10);

    addRow(form, gbc, 0, "Group name:", nameField);
    addRow(form, gbc, 1, "Match pattern:", patternField);
    addRow(
        form,
        gbc,
        2,
        isDelayMode ? "Tolerance (ps):" : "Tolerance (" + unit + "):",
        toleranceField);
    addRow(
        form,
        gbc,
        3,
        isDelayMode
            ? "Target delay (ps, blank = slowest):"
            : "Target (" + unit + ", blank = longest):",
        targetField);

    DefaultListModel<String> previewModel = new DefaultListModel<>();
    JList<String> previewList = new JList<>(previewModel);
    JLabel matchCountLabel = new JLabel();
    JButton saveBtn = new JButton("Save Group");
    JButton resetMembersBtn = new JButton("Restore Original Members");
    resetMembersBtn.setVisible(existing != null);

    Runnable restoreOriginal =
        () -> {
          previewModel.clear();
          if (existing != null) {
            for (String member : existing.netNames()) {
              previewModel.addElement(member);
            }
            matchCountLabel.setForeground(Color.DARK_GRAY);
            matchCountLabel.setText(existing.netNames().size() + " existing member net(s)");
          } else {
            matchCountLabel.setForeground(Color.DARK_GRAY);
            matchCountLabel.setText("Type a pattern to preview matching nets");
          }
          saveBtn.setEnabled(true);
        };
    restoreOriginal.run();
    resetMembersBtn.addActionListener(
        _ -> {
          patternField.setText("");
          restoreOriginal.run();
        });

    Runnable updatePreview =
        () -> {
          String pattern = patternField.getText();
          if (pattern == null || pattern.isBlank()) {
            restoreOriginal.run();
            return;
          }
          LengthTuningUiController.PatternCompileResult compiled =
              LengthTuningUiController.compilePatternDetailed(pattern.trim());
          if (!compiled.isValid()) {
            previewModel.clear();
            matchCountLabel.setForeground(new Color(160, 40, 20));
            matchCountLabel.setText(compiled.error());
            saveBtn.setEnabled(false);
            return;
          }
          List<String> matched = controller.findMatchingNetNames(pattern);
          previewModel.clear();
          for (String m : matched) {
            previewModel.addElement(m);
          }
          matchCountLabel.setForeground(Color.DARK_GRAY);
          matchCountLabel.setText(matched.size() + " net(s) matched by '" + pattern.trim() + "'");
          saveBtn.setEnabled(true);
        };
    patternField
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                updatePreview.run();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                updatePreview.run();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                updatePreview.run();
              }
            });

    JPanel centerTop = new JPanel(new BorderLayout(4, 0));
    centerTop.add(matchCountLabel, BorderLayout.WEST);
    centerTop.add(resetMembersBtn, BorderLayout.EAST);

    JPanel center = new JPanel(new BorderLayout(4, 4));
    center.add(centerTop, BorderLayout.NORTH);
    JScrollPane scroll = new JScrollPane(previewList);
    scroll.setPreferredSize(new Dimension(420, 160));
    center.add(scroll, BorderLayout.CENTER);

    final boolean[] saved = {false};
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    JButton cancelBtn = new JButton("Cancel");
    cancelBtn.addActionListener(_ -> dialog.dispose());
    saveBtn.addActionListener(
        _ -> {
          String groupName = nameField.getText().trim();
          if (groupName.isEmpty()) {
            JOptionPane.showMessageDialog(
                dialog, "Enter a group name.", "Validation", JOptionPane.WARNING_MESSAGE);
            return;
          }
          List<String> members = Collections.list(previewModel.elements());
          if (members.size() < 2) {
            JOptionPane.showMessageDialog(
                dialog,
                "A matched group needs at least 2 member nets.",
                "Validation",
                JOptionPane.WARNING_MESSAGE);
            return;
          }
          Double tol =
              isDelayMode
                  ? LengthUiUnits.parseNonNegative(toleranceField.getText())
                  : LengthUiUnits.parseNonNegativeLength(
                      toleranceField.getText(), controller.communication(), controller.transform());
          Double target =
              isDelayMode
                  ? LengthUiUnits.parseNonNegative(targetField.getText())
                  : LengthUiUnits.parseNonNegativeLength(
                      targetField.getText(), controller.communication(), controller.transform());
          if (tol == null || target == null) {
            JOptionPane.showMessageDialog(
                dialog,
                "Tolerance and target must be valid non-negative numbers.",
                "Validation",
                JOptionPane.WARNING_MESSAGE);
            return;
          }
          // Handle rename cleanly without leaving duplicate groups behind.
          if (existing != null && !existing.name().equalsIgnoreCase(groupName)) {
            controller.removeGroup(existing.name());
          }
          if (isDelayMode) {
            controller.saveGroupRawNm(
                groupName,
                members,
                existing.toleranceNm(),
                existing.targetLengthNm(),
                existing.ratioTolerance(),
                existing.minSelfSpacingFactor(),
                target,
                tol,
                existing.phaseFrequencyHz());
          } else {
            controller.saveGroup(
                groupName,
                members,
                tol,
                target,
                existing != null ? existing.ratioTolerance() : 0.0,
                existing != null ? existing.minSelfSpacingFactor() : 0.0,
                0.0,
                0.0,
                0.0);
          }
          saved[0] = true;
          dialog.dispose();
        });
    buttons.add(cancelBtn);
    buttons.add(saveBtn);
    dialog.getRootPane().setDefaultButton(saveBtn);

    dialog.add(form, BorderLayout.NORTH);
    dialog.add(center, BorderLayout.CENTER);
    dialog.add(buttons, BorderLayout.SOUTH);
    dialog.pack();
    dialog.setLocationRelativeTo(owner);
    dialog.setVisible(true);
    return saved[0];
  }

  /** Shows a fast searchable picker to add a single-net length constraint (sorted, capped). */
  public static String showSingleNetSearchDialog(
      Window owner, LengthTuningUiController controller) {
    JDialog dialog =
        new JDialog(
            owner, "Add Single-Net Length Constraint", JDialog.ModalityType.APPLICATION_MODAL);
    dialog.setLayout(new BorderLayout(8, 8));
    ((JPanel) dialog.getContentPane()).setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

    PlaceholderTextField searchField = new PlaceholderTextField("Search net name or net class...");
    JLabel countLabel = new JLabel();
    DefaultListModel<LengthTuningUiController.NetSearchHit> model = new DefaultListModel<>();
    JList<LengthTuningUiController.NetSearchHit> list = new JList<>(model);
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    String unit = controller.userUnitLabel();
    list.setCellRenderer(
        (jList, value, index, isSelected, cellHasFocus) -> {
          JLabel lbl =
              new JLabel(
                  value.netName()
                      + "  ["
                      + value.netClassName()
                      + "]  routed "
                      + LengthUiUnits.formatLengthOrZero(value.routedUser())
                      + " "
                      + unit
                      + (value.flightUser() > 0.0
                          ? ", flight "
                              + LengthUiUnits.formatLength(value.flightUser())
                              + " "
                              + unit
                          : "")
                      + (value.isPair() ? " (diff pair)" : ""));
          lbl.setOpaque(true);
          lbl.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
          if (isSelected) {
            lbl.setBackground(jList.getSelectionBackground());
            lbl.setForeground(jList.getSelectionForeground());
          } else {
            lbl.setBackground(jList.getBackground());
            lbl.setForeground(jList.getForeground());
          }
          return lbl;
        });

    Runnable refresh =
        () -> {
          LengthTuningUiController.SearchResult result =
              controller.searchNetsDetailed(searchField.getText(), SEARCH_RESULT_LIMIT);
          model.clear();
          for (LengthTuningUiController.NetSearchHit hit : result.hits()) {
            model.addElement(hit);
          }
          if (!model.isEmpty()) {
            list.setSelectedIndex(0);
          }
          if (result.totalMatches() > result.hits().size()) {
            countLabel.setText(
                "Showing first "
                    + result.hits().size()
                    + " of "
                    + result.totalMatches()
                    + " matching nets — refine your search.");
          } else {
            countLabel.setText(result.totalMatches() + " matching net(s)");
          }
        };
    searchField
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                refresh.run();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                refresh.run();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                refresh.run();
              }
            });
    refresh.run();

    final String[] selected = {null};
    Runnable accept =
        () -> {
          var hit = list.getSelectedValue();
          if (hit != null) {
            selected[0] = hit.netName();
            dialog.dispose();
          }
        };
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2) {
              accept.run();
            }
          }
        });

    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    JButton cancelBtn = new JButton("Cancel");
    cancelBtn.addActionListener(_ -> dialog.dispose());
    JButton okBtn = new JButton("Add Constraint");
    okBtn.addActionListener(_ -> accept.run());
    buttons.add(cancelBtn);
    buttons.add(okBtn);
    dialog.getRootPane().setDefaultButton(okBtn);

    JPanel top = new JPanel(new BorderLayout(4, 4));
    top.add(searchField, BorderLayout.NORTH);
    top.add(countLabel, BorderLayout.SOUTH);

    JScrollPane scroll = new JScrollPane(list);
    scroll.setPreferredSize(new Dimension(460, 220));
    dialog.add(top, BorderLayout.NORTH);
    dialog.add(scroll, BorderLayout.CENTER);
    dialog.add(buttons, BorderLayout.SOUTH);
    dialog.pack();
    dialog.setLocationRelativeTo(owner);
    dialog.setVisible(true);
    return selected[0];
  }

  /** Shows a dialog to manually register a differential pair from two nets. */
  public static boolean showAddPairDialog(
      Window owner, LengthTuningUiController controller, String stackupKey) {
    JDialog dialog =
        new JDialog(owner, "Add Differential Pair", JDialog.ModalityType.APPLICATION_MODAL);
    dialog.setLayout(new BorderLayout(8, 8));
    ((JPanel) dialog.getContentPane()).setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));

    JPanel form = new JPanel(new GridBagLayout());
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.insets = new Insets(4, 4, 4, 4);
    gbc.anchor = GridBagConstraints.WEST;
    gbc.fill = GridBagConstraints.HORIZONTAL;

    PlaceholderTextField baseNameField = new PlaceholderTextField("e.g. USB0 or ETH_TX");
    List<String> netNames = controller.getAllLogicalNetNames();
    JComboBox<String> posCombo = new JComboBox<>(netNames.toArray(new String[0]));
    JComboBox<String> negCombo = new JComboBox<>(netNames.toArray(new String[0]));
    posCombo.setEditable(true);
    negCombo.setEditable(true);

    addRow(form, gbc, 0, "Base name:", baseNameField);
    addRow(form, gbc, 1, "Positive net (P/+):", posCombo);
    addRow(form, gbc, 2, "Negative net (N/-):", negCombo);

    final boolean[] saved = {false};
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
    JButton cancelBtn = new JButton("Cancel");
    cancelBtn.addActionListener(_ -> dialog.dispose());
    JButton addBtn = new JButton("Add Pair");
    addBtn.addActionListener(
        _ -> {
          String pos = Objects.toString(posCombo.getSelectedItem(), "").trim();
          String neg = Objects.toString(negCombo.getSelectedItem(), "").trim();
          try {
            controller.addManualPair(baseNameField.getText(), pos, neg, stackupKey);
            saved[0] = true;
            dialog.dispose();
          } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(
                dialog, ex.getMessage(), "Cannot Add Pair", JOptionPane.WARNING_MESSAGE);
          }
        });
    buttons.add(cancelBtn);
    buttons.add(addBtn);
    dialog.getRootPane().setDefaultButton(addBtn);

    dialog.add(form, BorderLayout.CENTER);
    dialog.add(buttons, BorderLayout.SOUTH);
    dialog.pack();
    dialog.setLocationRelativeTo(owner);
    dialog.setVisible(true);
    return saved[0];
  }

  private static void addRow(
      JPanel panel, GridBagConstraints gbc, int row, String label, java.awt.Component comp) {
    gbc.gridx = 0;
    gbc.gridy = row;
    gbc.weightx = 0.0;
    panel.add(new JLabel(label), gbc);
    gbc.gridx = 1;
    gbc.weightx = 1.0;
    panel.add(comp, gbc);
  }
}
