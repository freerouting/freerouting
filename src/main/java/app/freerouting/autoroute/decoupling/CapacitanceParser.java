package app.freerouting.autoroute.decoupling;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.structure.Component;
import java.util.Comparator;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses capacitance values from component part-number / value strings and provides a deterministic
 * capacitor priority comparator that falls back to physical pad area (e.g., 0201 -> 0402 -> 0603 ->
 * 0805) when capacitance metadata is absent or unparseable.
 */
public final class CapacitanceParser {

  private static final Pattern CAPACITANCE_PATTERN =
      Pattern.compile("(?<![a-zA-Z0-9.])([0-9]+(?:\\.[0-9]+)?)\\s*(p|n|u|µ|μ|m)f?(?![a-zA-Z0-9])");

  private CapacitanceParser() {}

  /**
   * Parses a capacitance string into picofarads. Supports {@code pF}/{@code p}, {@code nF}/{@code
   * n}, {@code uF}/{@code µF}/{@code u}, and {@code mF}/{@code m}.
   *
   * @param rawPartNumber component part number or value string (may be {@code null} or blank)
   * @return capacitance in picofarads, or empty if absent or unparseable
   */
  public static OptionalDouble parsePicofarads(String rawPartNumber) {
    if (rawPartNumber == null || rawPartNumber.isBlank()) {
      return OptionalDouble.empty();
    }
    String normalized = rawPartNumber.trim().toLowerCase(Locale.ROOT);
    Matcher matcher = CAPACITANCE_PATTERN.matcher(normalized);
    if (!matcher.find()) {
      return OptionalDouble.empty();
    }
    try {
      double value = Double.parseDouble(matcher.group(1));
      if (!Double.isFinite(value) || value <= 0.0) {
        return OptionalDouble.empty();
      }
      String unit = matcher.group(2);
      double multiplier =
          switch (unit) {
            case "p" -> 1.0;
            case "n" -> 1_000.0;
            case "u", "µ", "μ" -> 1_000_000.0;
            case "m" -> 1_000_000_000.0;
            default -> 0.0;
          };
      return multiplier > 0.0 ? OptionalDouble.of(value * multiplier) : OptionalDouble.empty();
    } catch (NumberFormatException ignored) {
      return OptionalDouble.empty();
    }
  }

  /**
   * Resolves the parsed capacitance in picofarads for a component on the board, or empty if the
   * component or its part number has no parseable capacitance.
   */
  public static OptionalDouble parseComponentPicofarads(BasicBoard board, int componentId) {
    if (board == null || componentId <= 0) {
      return OptionalDouble.empty();
    }
    Component comp = board.components.get(componentId);
    return comp != null ? parsePicofarads(comp.getPartNumber()) : OptionalDouble.empty();
  }

  /**
   * Returns a strict-weak-ordering comparator for capacitor candidates:
   *
   * <ol>
   *   <li>Candidates with a parseable capacitance value sort before those without, ordered by
   *       smallest capacitance first.
   *   <li>Ties (or candidates without parseable capacitance) fall back to smallest total pad area
   *       ({@code padAreaA + padAreaB}).
   * </ol>
   */
  public static Comparator<CapacitorCandidate> capacitanceOrPackageComparator(BasicBoard board) {
    return (a, b) -> {
      OptionalDouble capA = parseComponentPicofarads(board, a.componentId());
      OptionalDouble capB = parseComponentPicofarads(board, b.componentId());
      if (capA.isPresent() != capB.isPresent()) {
        return capA.isPresent() ? -1 : 1;
      }
      if (capA.isPresent()) {
        int cmp = Double.compare(capA.getAsDouble(), capB.getAsDouble());
        if (cmp != 0) {
          return cmp;
        }
      }
      return Long.compare(a.padAreaA() + a.padAreaB(), b.padAreaA() + b.padAreaB());
    };
  }
}
