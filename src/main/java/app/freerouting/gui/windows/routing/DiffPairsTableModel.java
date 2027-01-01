package app.freerouting.gui.windows.routing;

import java.util.ArrayList;
import java.util.List;
import javax.swing.table.AbstractTableModel;

/**
 * Inline-editable table model displaying differential pairs in {@link WindowLengthTuning}. Clicking
 * {@code Zdiff Target}, {@code Width}, {@code Gap}, or {@code Max Skew} edits directly in place.
 */
public final class DiffPairsTableModel extends AbstractTableModel {

  public static final int COL_BASE_NAME = 0;
  public static final int COL_NETS = 1;
  public static final int COL_ZDIFF_TARGET = 2;
  public static final int COL_ZDIFF_EST = 3;
  public static final int COL_WIDTH = 4;
  public static final int COL_GAP = 5;
  public static final int COL_MAX_SKEW = 6;
  public static final int COL_STATUS = 7;

  /** Callback invoked when a user commits an inline edit. */
  @FunctionalInterface
  public interface EditListener {
    void onEdit(LengthTuningUiController.PairRow row, int column, Object value);
  }

  private String[] columnNames;
  private String unitLabel;
  private List<LengthTuningUiController.PairRow> rows = new ArrayList<>();
  private EditListener editListener;
  private boolean editable = true;

  public DiffPairsTableModel(String unitLabel) {
    this.unitLabel = unitLabel;
    this.columnNames = buildColumns(unitLabel);
  }

  private static String[] buildColumns(String unit) {
    return new String[] {
      "Base Name",
      "P / N Nets",
      "Zdiff Target (Ω)",
      "Zdiff Est. (Ω)",
      "Width (" + unit + ")",
      "Gap (" + unit + ")",
      "Max Skew (" + unit + ")",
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

  public void setRows(List<LengthTuningUiController.PairRow> newRows) {
    this.rows = newRows != null ? List.copyOf(newRows) : List.of();
    fireTableDataChanged();
  }

  public LengthTuningUiController.PairRow getRow(int modelRow) {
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
    return col == COL_ZDIFF_TARGET || col == COL_WIDTH || col == COL_GAP || col == COL_MAX_SKEW;
  }

  @Override
  public Object getValueAt(int row, int col) {
    LengthTuningUiController.PairRow r = rows.get(row);
    return switch (col) {
      case COL_BASE_NAME -> r.baseName();
      case COL_NETS -> r.posNetName() + " / " + r.negNetName();
      case COL_ZDIFF_TARGET ->
          r.targetZdiffOhms() != null ? LengthUiUnits.formatOhms(r.targetZdiffOhms()) : "";
      case COL_ZDIFF_EST -> LengthUiUnits.formatOhms(r.estimatedZdiffOhms());
      case COL_WIDTH -> LengthUiUnits.formatEditable(r.widthUser());
      case COL_GAP -> r.coupled() ? LengthUiUnits.formatEditable(r.gapUser()) : "";
      case COL_MAX_SKEW -> LengthUiUnits.formatEditable(r.maxSkewUser());
      case COL_STATUS -> r.status();
      default -> "";
    };
  }

  /** Numeric value for proper sorting on numeric columns. */
  public double getSortValue(int row, int col) {
    LengthTuningUiController.PairRow r = rows.get(row);
    return switch (col) {
      case COL_ZDIFF_TARGET -> r.targetZdiffOhms() != null ? r.targetZdiffOhms() : -1.0;
      case COL_ZDIFF_EST -> r.estimatedZdiffOhms();
      case COL_WIDTH -> r.widthUser();
      case COL_GAP -> r.coupled() ? r.gapUser() : -1.0;
      case COL_MAX_SKEW -> r.maxSkewUser();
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
