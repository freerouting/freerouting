package app.freerouting.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses RF quantities from a net-class name or from the last segment of a net label.
 *
 * <p>The name starts with {@code RF_} in any letter case. Parts are separated by {@code _} and may
 * appear in any order. Parsing uses {@link Locale#ROOT} and accepts only {@code .} as the decimal
 * separator.
 */
public final class RfNameParser {

  private static final Pattern FREQUENCY_UNIT =
      Pattern.compile("^(\\d+(?:\\.\\d+)?)(GHZ|MHZ|KHZ|HZ)$");
  private static final Pattern FREQUENCY_EMBEDDED = Pattern.compile("^(\\d+)G(\\d+)HZ$");
  private static final Pattern IMPEDANCE_DECIMAL = Pattern.compile("^(\\d+(?:\\.\\d+)?)R$");
  private static final Pattern IMPEDANCE_EMBEDDED = Pattern.compile("^(\\d+)R(\\d+)$");
  private static final Pattern CURRENT_MILLI = Pattern.compile("^(\\d+(?:\\.\\d+)?)MA$");
  private static final Pattern CURRENT_DECIMAL = Pattern.compile("^(\\d+(?:\\.\\d+)?)A$");
  private static final Pattern CURRENT_EMBEDDED = Pattern.compile("^(\\d+)A(\\d+)$");
  private static final Pattern POWER_MILLI = Pattern.compile("^(\\d+(?:\\.\\d+)?)MW$");
  private static final Pattern POWER_KILO = Pattern.compile("^(\\d+(?:\\.\\d+)?)KW$");
  private static final Pattern POWER_EMBEDDED = Pattern.compile("^(\\d+)KW(\\d+)$");
  private static final Pattern POWER_WATT = Pattern.compile("^(\\d+(?:\\.\\d+)?)W$");
  private static final Pattern VOLTAGE_KILO = Pattern.compile("^(\\d+(?:\\.\\d+)?)KV$");
  private static final Pattern VOLTAGE_EMBEDDED = Pattern.compile("^(\\d+)KV(\\d+)$");
  private static final Pattern VOLTAGE_VOLT = Pattern.compile("^(\\d+(?:\\.\\d+)?)V$");
  private static final Pattern SWR_DECIMAL = Pattern.compile("^(?:V)?SWR(\\d+(?:\\.\\d+)?)$");
  private static final Pattern SWR_EMBEDDED = Pattern.compile("^(?:V)?SWR(\\d+)R(\\d+)$");
  private static final Pattern SWR_TOKEN = Pattern.compile("^(?:V)?SWR.*");

  private RfNameParser() {}

  /** Result of parsing one name or a comma-separated composite class name. */
  public record ParseResult(RfNetSpec spec, List<String> warnings) {
    /** Copies the warning list. */
    public ParseResult {
      spec = spec != null ? spec : RfNetSpec.EMPTY;
      warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
  }

  /** Returns {@code true} when {@code name} starts with {@code RF_}, ignoring case. */
  public static boolean isRfName(String name) {
    return name != null && name.length() >= 3 && name.regionMatches(true, 0, "RF_", 0, 3);
  }

  /**
   * Parses the last net-name segment after the final {@code /}. A segment that is not an RF name
   * yields an empty spec and no warning.
   */
  public static ParseResult parseNetLabel(String netName) {
    if (netName == null || netName.isBlank()) {
      return new ParseResult(RfNetSpec.EMPTY, List.of());
    }
    int slash = netName.lastIndexOf('/');
    String leaf = slash >= 0 ? netName.substring(slash + 1) : netName;
    if (!isRfName(leaf)) {
      return new ParseResult(RfNetSpec.EMPTY, List.of());
    }
    return parseName(leaf);
  }

  /**
   * Parses a class name. A composite KiCad name is split on commas. Each constituent is parsed on
   * its own, and each quantity is taken from the first constituent that supplies it. KiCad sorts
   * composite constituents by priority number ascending, and a lower number is higher precedence,
   * so the first name is the highest-priority class. Same-priority names are alphabetical.
   */
  public static ParseResult parseClassName(String className) {
    if (className == null || className.isBlank()) {
      return new ParseResult(RfNetSpec.EMPTY, List.of());
    }
    if (!className.contains(",")) {
      return isRfName(className)
          ? parseName(className)
          : new ParseResult(RfNetSpec.EMPTY, List.of());
    }
    RfNetSpec merged = RfNetSpec.EMPTY;
    List<String> warnings = new ArrayList<>();
    for (String part : className.split(",", -1)) {
      String trimmed = part.trim();
      if (!isRfName(trimmed)) {
        continue;
      }
      ParseResult parsed = parseName(trimmed);
      warnings.addAll(parsed.warnings());
      merged = RfNetSpec.prefer(merged, parsed.spec());
    }
    return new ParseResult(merged, warnings);
  }

  /** Parses one {@code RF_} name. */
  public static ParseResult parseName(String name) {
    if (!isRfName(name)) {
      return new ParseResult(RfNetSpec.EMPTY, List.of());
    }
    String[] parts = name.split("_", -1);
    Double frequency = null;
    Double impedance = null;
    Double current = null;
    Double power = null;
    Double swr = null;
    Double voltage = null;
    boolean duplicateFrequency = false;
    boolean duplicateImpedance = false;
    boolean duplicateCurrent = false;
    boolean duplicatePower = false;
    boolean duplicateSwr = false;
    boolean duplicateVoltage = false;
    List<String> invalidDigitParts = new ArrayList<>();
    List<String> warnings = new ArrayList<>();

    for (int i = 1; i < parts.length; i++) {
      String part = parts[i];
      if (part.isEmpty()) {
        continue;
      }
      String upper = part.toUpperCase(Locale.ROOT);
      if (SWR_TOKEN.matcher(upper).matches()) {
        Quantity swrQuantity = readSwr(upper);
        if (swrQuantity == null) {
          if (isInvalidSwr(upper)) {
            invalidDigitParts.add(part);
          }
          continue;
        }
        if (swr != null || duplicateSwr) {
          duplicateSwr = true;
          swr = null;
        } else {
          swr = swrQuantity.value();
        }
        continue;
      }
      char first = part.charAt(0);
      if (Character.isLetter(first)) {
        continue;
      }
      boolean signedNumber = first == '-' || first == '+';
      if (!Character.isDigit(first) && !signedNumber) {
        continue;
      }
      Quantity quantity = signedNumber ? null : readQuantity(part);
      if (quantity == null) {
        invalidDigitParts.add(part);
        continue;
      }
      switch (quantity.kind()) {
        case FREQUENCY -> {
          if (frequency != null || duplicateFrequency) {
            duplicateFrequency = true;
            frequency = null;
          } else {
            frequency = quantity.value();
          }
        }
        case IMPEDANCE -> {
          if (impedance != null || duplicateImpedance) {
            duplicateImpedance = true;
            impedance = null;
          } else {
            impedance = quantity.value();
          }
        }
        case CURRENT -> {
          if (current != null || duplicateCurrent) {
            duplicateCurrent = true;
            current = null;
          } else {
            current = quantity.value();
          }
        }
        case POWER -> {
          if (power != null || duplicatePower) {
            duplicatePower = true;
            power = null;
          } else {
            power = quantity.value();
          }
        }
        case VOLTAGE -> {
          if (voltage != null || duplicateVoltage) {
            duplicateVoltage = true;
            voltage = null;
          } else {
            voltage = quantity.value();
          }
        }
        case SWR -> {
          // SWR is handled before the digit path.
        }
      }
    }

    if (duplicateFrequency) {
      warnings.add("RF name '" + name + "' gives frequency twice; frequency is not used.");
    }
    if (duplicateImpedance) {
      warnings.add("RF name '" + name + "' gives impedance twice; impedance is not used.");
    }
    if (duplicateCurrent) {
      warnings.add("RF name '" + name + "' gives current twice; current is not used.");
    }
    if (duplicatePower) {
      warnings.add("RF name '" + name + "' gives power twice; power is not used.");
    }
    if (duplicateSwr) {
      warnings.add("RF name '" + name + "' gives SWR twice; SWR is not used.");
    }
    if (duplicateVoltage) {
      warnings.add("RF name '" + name + "' gives voltage twice; voltage is not used.");
    }

    RfNetSpec spec = new RfNetSpec(frequency, impedance, current, power, swr, voltage);
    if (spec.hasAnyValue()) {
      for (String invalid : invalidDigitParts) {
        warnings.add(
            "RF name '" + name + "' has unrecognised part '" + invalid + "'; it is ignored.");
      }
    }
    return new ParseResult(spec, warnings);
  }

  private enum Kind {
    FREQUENCY,
    IMPEDANCE,
    CURRENT,
    POWER,
    SWR,
    VOLTAGE
  }

  private record Quantity(Kind kind, double value) {}

  private static Quantity readQuantity(String part) {
    String upper = part.toUpperCase(Locale.ROOT);
    Matcher embeddedFrequency = FREQUENCY_EMBEDDED.matcher(upper);
    if (embeddedFrequency.matches()) {
      return positive(Kind.FREQUENCY, joinEmbedded(embeddedFrequency) * 1.0e9);
    }
    Matcher frequency = FREQUENCY_UNIT.matcher(upper);
    if (frequency.matches()) {
      double value = parseNumber(frequency.group(1));
      double scale =
          switch (frequency.group(2)) {
            case "GHZ" -> 1.0e9;
            case "MHZ" -> 1.0e6;
            case "KHZ" -> 1.0e3;
            default -> 1.0;
          };
      return positive(Kind.FREQUENCY, value * scale);
    }
    Matcher embeddedImpedance = IMPEDANCE_EMBEDDED.matcher(upper);
    if (embeddedImpedance.matches()) {
      return positive(Kind.IMPEDANCE, joinEmbedded(embeddedImpedance));
    }
    Matcher impedance = IMPEDANCE_DECIMAL.matcher(upper);
    if (impedance.matches()) {
      return positive(Kind.IMPEDANCE, parseNumber(impedance.group(1)));
    }
    Matcher milli = CURRENT_MILLI.matcher(upper);
    if (milli.matches()) {
      return positive(Kind.CURRENT, parseNumber(milli.group(1)) / 1000.0);
    }
    Matcher embeddedCurrent = CURRENT_EMBEDDED.matcher(upper);
    if (embeddedCurrent.matches()) {
      return positive(Kind.CURRENT, joinEmbedded(embeddedCurrent));
    }
    Matcher current = CURRENT_DECIMAL.matcher(upper);
    if (current.matches()) {
      return positive(Kind.CURRENT, parseNumber(current.group(1)));
    }
    Matcher milliWatt = POWER_MILLI.matcher(upper);
    if (milliWatt.matches()) {
      return positive(Kind.POWER, parseNumber(milliWatt.group(1)) / 1000.0);
    }
    Matcher embeddedPower = POWER_EMBEDDED.matcher(upper);
    if (embeddedPower.matches()) {
      return positive(Kind.POWER, joinEmbedded(embeddedPower) * 1000.0);
    }
    Matcher kiloWatt = POWER_KILO.matcher(upper);
    if (kiloWatt.matches()) {
      return positive(Kind.POWER, parseNumber(kiloWatt.group(1)) * 1000.0);
    }
    Matcher watt = POWER_WATT.matcher(upper);
    if (watt.matches()) {
      return positive(Kind.POWER, parseNumber(watt.group(1)));
    }
    Matcher embeddedVoltage = VOLTAGE_EMBEDDED.matcher(upper);
    if (embeddedVoltage.matches()) {
      return positive(Kind.VOLTAGE, joinEmbedded(embeddedVoltage) * 1000.0);
    }
    Matcher kiloVolt = VOLTAGE_KILO.matcher(upper);
    if (kiloVolt.matches()) {
      return positive(Kind.VOLTAGE, parseNumber(kiloVolt.group(1)) * 1000.0);
    }
    Matcher volt = VOLTAGE_VOLT.matcher(upper);
    if (volt.matches()) {
      return positive(Kind.VOLTAGE, parseNumber(volt.group(1)));
    }
    return null;
  }

  private static Quantity readSwr(String upper) {
    Matcher embedded = SWR_EMBEDDED.matcher(upper);
    if (embedded.matches()) {
      return swrValue(joinEmbedded(embedded));
    }
    Matcher decimal = SWR_DECIMAL.matcher(upper);
    if (decimal.matches()) {
      return swrValue(parseNumber(decimal.group(1)));
    }
    return null;
  }

  private static boolean isInvalidSwr(String upper) {
    if (readSwr(upper) != null) {
      return false;
    }
    Matcher embedded = SWR_EMBEDDED.matcher(upper);
    Matcher decimal = SWR_DECIMAL.matcher(upper);
    return embedded.matches() || decimal.matches();
  }

  private static Quantity swrValue(double value) {
    if (!Double.isFinite(value) || value < 1.0) {
      return null;
    }
    return new Quantity(Kind.SWR, value);
  }

  private static double joinEmbedded(Matcher matcher) {
    return parseNumber(matcher.group(1) + "." + matcher.group(2));
  }

  private static double parseNumber(String text) {
    try {
      return Double.parseDouble(text);
    } catch (NumberFormatException e) {
      return Double.NaN;
    }
  }

  private static Quantity positive(Kind kind, double value) {
    if (!Double.isFinite(value) || value <= 0.0) {
      return null;
    }
    return new Quantity(kind, value);
  }
}
