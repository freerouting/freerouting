package app.freerouting.gui.windows.routing;

import java.util.ArrayList;
import java.util.List;
import javax.swing.table.AbstractTableModel;

/**
 * Inline-editable table model displaying matched-length/phase groups in {@link WindowLengthTuning}.
 */
public final class MatchedGroupsTableModel extends AbstractTableModel {

  public static final int COL_GROUP = 0;
  public static final int COL_MEMBERS = 1;
  public static final int COL_MODE = 2;
  public static final int COL_TOLERANCE = 3;
  public static final int COL_TARGET = 4;
  public static final int COL_STATUS = 5;

  /** Callback invoked when a user commits an inline edit. */
  @FunctionalInterface
  public interface EditListener {
    void onEdit(LengthTuningUiController.GroupRow row, int column, Object value);
  }

  private String unitLabel;
  private String[] columnNames;
  private List<LengthTuningUiController.GroupRow> rows = new ArrayList<>();
  private EditListener editListener;
  private boolean editable = true;

  public MatchedGroupsTableModel(String unitLabel) {
    this.unitLabel = unitLabel;
    this.columnNames = buildColumns(unitLabel);
  }

  private static String[] buildColumns(String unit) {
    return new String[] {
      "Group",
      "Members",
      "Match Mode",
      "Tolerance (" + unit + " / ps)",
      "Target (" + unit + " / ps)",
      "Status"
    };
  }

  /** Updates unit-bearing column headers when the board's display unit changes. */
  public boolean updateUnitLabel(String newUnitLabel) {
    if (newUnitLabel == null || newUnitLabel.equals(this.unitLabel)) {
      return false;
    }
    this.unitLabel = newUnitLabel;
    this.columnNames = buildColumns(newUnitLabel);
    fireTableStructureChanged();
    return true;
  }

  public void setEditListener(EditListener listener) {
    this.editListener = listener;
  }

  public void setEditable(boolean editable) {
    this.editable = editable;
  }

  public void setRows(List<LengthTuningUiController.GroupRow> newRows) {
    this.rows = newRows != null ? List.copyOf(newRows) : List.of();
    fireTableDataChanged();
  }

  public LengthTuningUiController.GroupRow getRow(int modelRow) {
    if (modelRow < 0 || modelRow >= rows.size()) {
      return null;
    }
    return rows.get(modelRow);
  }

  @Override
  public int getRowCount() {
    return rows.size();
  }

  @Override
  public int getColumnCount() {
    return columnNames.length;
  }

  @Override
  public String getColumnName(int col) {
    return columnNames[col];
  }

  @Override
  public boolean isCellEditable(int row, int col) {
    if (!editable || row < 0 || row >= rows.size()) {
      return false;
    }
    if (col == COL_MODE || col == COL_TOLERANCE) {
      return true;
    }
    return col == COL_TARGET
        && rows.get(row).mode() != LengthTuningUiController.GroupMatchMode.LENGTH_LONGEST;
  }

  @Override
  public Object getValueAt(int row, int col) {
    LengthTuningUiController.GroupRow r = rows.get(row);
    return switch (col) {
      case COL_GROUP -> r.name();
      case COL_MEMBERS -> r.memberSummary();
      case COL_MODE -> r.mode();
      case COL_TOLERANCE -> {
        if (r.mode() == LengthTuningUiController.GroupMatchMode.DELAY_PS) {
          yield r.tolerancePs() > 0.0 ? LengthUiUnits.formatPs(r.tolerancePs()) : "";
        }
        if (r.toleranceUser() > 0.0) {
          yield LengthUiUnits.formatEditable(r.toleranceUser());
        }
        if (r.group().ratioTolerance() > 0.0) {
          yield String.format(java.util.Locale.ROOT, "%.2f%%", r.group().ratioTolerance() * 100.0);
        }
        yield "";
      }
      case COL_TARGET ->
          switch (r.mode()) {
            case LENGTH_LONGEST -> "Longest";
            case LENGTH_TARGET ->
                r.targetUser() > 0.0 ? LengthUiUnits.formatEditable(r.targetUser()) : "";
            case DELAY_PS ->
                r.targetDelayPs() > 0.0 ? LengthUiUnits.formatPs(r.targetDelayPs()) : "";
          };
      case COL_STATUS -> r.status();
      default -> "";
    };
  }

  @Override
  public void setValueAt(Object value, int row, int col) {
    if (!isCellEditable(row, col) || editListener == null) {
      return;
    }
    editListener.onEdit(rows.get(row), col, value);
  }
}
