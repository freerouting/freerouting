package app.freerouting.gui.windows.routing;

import java.util.ArrayList;
import java.util.List;
import javax.swing.table.AbstractTableModel;

/**
 * Inline-editable table model displaying only explicitly constrained single nets (never the full
 * board netlist or auto-generated diff-pair meander entries) in {@link WindowLengthTuning}.
 */
public final class SingleNetLengthTableModel extends AbstractTableModel {

  public static final int COL_NET = 0;
  public static final int COL_CLASS = 1;
  public static final int COL_ROUTED = 2;
  public static final int COL_MIN = 3;
  public static final int COL_MAX = 4;
  public static final int COL_FLIGHT = 5;
  public static final int COL_STATUS = 6;

  /** Callback invoked when a user commits an inline edit. */
  @FunctionalInterface
  public interface EditListener {
    void onEdit(LengthTuningUiController.SingleNetRow row, int column, Object value);
  }

  private String unitLabel;
  private String[] columnNames;
  private List<LengthTuningUiController.SingleNetRow> rows = new ArrayList<>();
  private EditListener editListener;
  private boolean editable = true;

  public SingleNetLengthTableModel(String unitLabel) {
    this.unitLabel = unitLabel;
    this.columnNames = buildColumns(unitLabel);
  }

  private static String[] buildColumns(String unit) {
    return new String[] {
      "Net",
      "Class",
      "Routed (" + unit + ")",
      "Min (" + unit + ")",
      "Max (" + unit + ")",
      "Flight (" + unit + ")",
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

  public void setRows(List<LengthTuningUiController.SingleNetRow> newRows) {
    this.rows = newRows != null ? List.copyOf(newRows) : List.of();
    fireTableDataChanged();
  }

  public LengthTuningUiController.SingleNetRow getRow(int modelRow) {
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
    return editable && row >= 0 && row < rows.size() && (col == COL_MIN || col == COL_MAX);
  }

  @Override
  public Object getValueAt(int row, int col) {
    LengthTuningUiController.SingleNetRow r = rows.get(row);
    return switch (col) {
      case COL_NET -> r.netName();
      case COL_CLASS -> r.netClassName();
      case COL_ROUTED -> LengthUiUnits.formatLengthOrZero(r.currentUser());
      case COL_MIN -> LengthUiUnits.formatEditable(r.minUser());
      case COL_MAX -> LengthUiUnits.formatEditable(r.maxUser());
      case COL_FLIGHT -> LengthUiUnits.formatEditable(r.flightUser());
      case COL_STATUS -> r.status();
      default -> "";
    };
  }

  /** Numeric value for proper sorting on numeric columns. */
  public double getSortValue(int row, int col) {
    LengthTuningUiController.SingleNetRow r = rows.get(row);
    return switch (col) {
      case COL_ROUTED -> r.currentUser();
      case COL_MIN -> r.minUser();
      case COL_MAX -> r.maxUser();
      case COL_FLIGHT -> r.flightUser();
      default -> 0.0;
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
