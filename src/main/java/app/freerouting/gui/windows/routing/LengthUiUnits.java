package app.freerouting.gui.windows.routing;

import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.board.state.CoordinateTransform;
import app.freerouting.rules.PhysicalLengthUnits;
import java.util.Locale;

/**
 * Single source of truth for converting and formatting physical lengths and delays between the
 * board's active display unit ({@link CoordinateTransform#userUnit}), millimeters, micrometers,
 * nanometers, and internal board units.
 */
public final class LengthUiUnits {

  /** Upper bound (10 meters in mm) rejecting absurd finite inputs before integer rounding. */
  private static final double MAX_PHYSICAL_MM = 10_000.0;

  private LengthUiUnits() {}

  /** Returns a short unit label for table headers and tooltips (e.g. {@code mm}, {@code µm}). */
  public static String userUnitLabel(CoordinateTransform transform) {
    if (transform == null || transform.userUnit == null) {
      return "mm";
    }
    if (transform.userUnit == Unit.UM) {
      return "µm";
    }
    return transform.userUnit.toString().toLowerCase(Locale.ROOT);
  }

  /** Converts internal board units to the active user display unit. */
  public static double boardToUser(double boardUnits, CoordinateTransform transform) {
    if (transform == null) {
      return boardUnits;
    }
    return transform.boardToUser(boardUnits);
  }

  /** Converts the active user display unit to internal board units. */
  public static double userToBoard(double userValue, CoordinateTransform transform) {
    if (transform == null) {
      return userValue;
    }
    return transform.userToBoard(userValue);
  }

  /** Converts millimeters to the active user display unit. */
  public static double mmToUser(
      double mm, Communication communication, CoordinateTransform transform) {
    double board = PhysicalLengthUnits.mmToBoard(mm, communication);
    return transform != null ? transform.boardToUser(board) : mm;
  }

  /** Converts the active user display unit to millimeters. */
  public static double userToMm(
      double userValue, Communication communication, CoordinateTransform transform) {
    if (transform == null) {
      return userValue;
    }
    double board = transform.userToBoard(userValue);
    return PhysicalLengthUnits.boardToMm(board, communication);
  }

  /** Converts micrometers to the active user display unit. */
  public static double umToUser(
      double um, Communication communication, CoordinateTransform transform) {
    return mmToUser(um / 1000.0, communication, transform);
  }

  /** Converts the active user display unit to micrometers. */
  public static double userToUm(
      double userValue, Communication communication, CoordinateTransform transform) {
    return userToMm(userValue, communication, transform) * 1000.0;
  }

  /** Converts nanometers to the active user display unit. */
  public static double nmToUser(
      long nm, Communication communication, CoordinateTransform transform) {
    return mmToUser(PhysicalLengthUnits.nmToMm(nm), communication, transform);
  }

  /** Converts the active user display unit to nanometers. */
  public static long userToNm(
      double userValue, Communication communication, CoordinateTransform transform) {
    return PhysicalLengthUnits.mmToNm(userToMm(userValue, communication, transform));
  }

  /** Formats a length in active user units using {@link Locale#ROOT}. */
  public static String formatLength(double userValue) {
    if (!Double.isFinite(userValue) || userValue <= 0.0) {
      return "-";
    }
    return String.format(Locale.ROOT, "%.3f", userValue);
  }

  /** Formats a length in active user units, returning empty string when unset/non-positive. */
  public static String formatEditable(double userValue) {
    if (!Double.isFinite(userValue) || userValue <= 0.0) {
      return "";
    }
    return String.format(Locale.ROOT, "%.3f", userValue);
  }

  /** Formats a length in active user units, showing {@code 0.000} when zero. */
  public static String formatLengthOrZero(double userValue) {
    if (!Double.isFinite(userValue) || userValue < 0.0) {
      return "-";
    }
    return String.format(Locale.ROOT, "%.3f", userValue);
  }

  /** Formats an impedance in ohms using {@link Locale#ROOT}. */
  public static String formatOhms(Double ohms) {
    if (ohms == null || !Double.isFinite(ohms) || ohms <= 0.0) {
      return "-";
    }
    return String.format(Locale.ROOT, "%.1f Ω", ohms);
  }

  /** Formats a delay in picoseconds using {@link Locale#ROOT}. */
  public static String formatPs(double ps) {
    if (!Double.isFinite(ps) || ps <= 0.0) {
      return "-";
    }
    return String.format(Locale.ROOT, "%.2f ps", ps);
  }

  /** Parses a positive finite double with physical bounds checking, or {@code null}. */
  public static Double parsePositive(Object raw) {
    Double parsed = parseNonNegative(raw);
    return (parsed != null && parsed > 0.0) ? parsed : null;
  }

  /**
   * Parses a non-negative finite double. Blank input returns {@code 0.0}; lone {@code "-"} or
   * malformed strings return {@code null}. Handles US thousands separators ({@code 1,200.5} or
   * {@code 1,200}) and European decimal commas ({@code 1,25}) unambiguously.
   */
  public static Double parseNonNegative(Object raw) {
    if (raw == null) {
      return 0.0;
    }
    if (raw instanceof Number n) {
      double v = n.doubleValue();
      return isValidPhysicalMagnitude(v) ? v : null;
    }
    String text = raw.toString().trim();
    if (text.isEmpty()) {
      return 0.0;
    }
    if ("-".equals(text)) {
      return null;
    }
    String normalized = normalizeDecimalText(text);
    if (normalized == null) {
      return null;
    }
    try {
      double v = Double.parseDouble(normalized);
      return isValidPhysicalMagnitude(v) ? v : null;
    } catch (NumberFormatException _) {
      return null;
    }
  }

  /** Parses a non-negative physical length and verifies it fits within reasonable board size. */
  public static Double parseNonNegativeLength(
      Object raw, Communication communication, CoordinateTransform transform) {
    Double v = parseNonNegative(raw);
    if (v == null) {
      return null;
    }
    if (v == 0.0) {
      return 0.0;
    }
    double mm = userToMm(v, communication, transform);
    if (!Double.isFinite(mm) || mm < 0.0 || mm > MAX_PHYSICAL_MM) {
      return null;
    }
    return v;
  }

  private static boolean isValidPhysicalMagnitude(double v) {
    return Double.isFinite(v) && v >= 0.0 && v <= 1e12;
  }

  private static String normalizeDecimalText(String raw) {
    String stripped = raw.replace(" ", "").replace("Ω", "").replace("ps", "").trim();
    int lastComma = stripped.lastIndexOf(',');
    int lastDot = stripped.lastIndexOf('.');
    if (lastComma >= 0 && lastDot >= 0) {
      if (lastComma < lastDot) {
        // US format: 1,200.50
        return stripped.replace(",", "");
      }
      // European format: 1.200,50
      return stripped.replace(".", "").replace(',', '.');
    }
    if (lastComma >= 0) {
      int commaCount = stripped.length() - stripped.replace(",", "").length();
      if (commaCount > 1) {
        // Multiple commas: thousands separators (e.g. 1,000,000)
        return stripped.replace(",", "");
      }
      // Single comma only: treat as decimal separator (matches %.3f PCB precision like "0,125"
      // and WindowNetClasses.parseTraceWidthValue).
      return stripped.replace(',', '.');
    }
    return stripped;
  }
}
