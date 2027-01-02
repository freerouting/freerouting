package app.freerouting.rules;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Kind of a component for rule-based placement. Footprint and value decide first, then pin data,
 * and the reference designator only when those say nothing. The trained networks keep using {@link
 * RfLayoutKind}, whose rules match their training data.
 */
public final class RfPartKind {

  private static final String START = "(?<![a-z0-9])";
  private static final String END = "(?![a-z])";

  private static final Pattern THERMISTOR =
      Pattern.compile("thermistor|" + START + "(ntc|ptc)" + END);
  private static final Pattern THERMISTOR_REF = Pattern.compile("^(th|rt|ntc)\\d.*");
  private static final Pattern FERRITE = Pattern.compile("ferrite|" + START + "bead" + END);
  private static final Pattern CAN = Pattern.compile("shield|" + START + "rf[ _-]?can" + END);
  private static final Pattern NOT_CAN =
      Pattern.compile("shielded|unshield|non[-_ ]?shield|connector|conn_|jack|usb|receptacle");
  private static final Pattern CAN_REF = Pattern.compile("^sh\\d.*");

  private static final Pattern CAPACITANCE =
      Pattern.compile("^\\d+(?:[.,]\\d+)?\\s*[pnuµmμ]\\d*f(?![a-z]).*");
  private static final Pattern INDUCTANCE =
      Pattern.compile("^\\d+(?:[.,]\\d+)?\\s*[pnuµmμ]\\d*h(?![a-z]).*");
  private static final Pattern RESISTANCE =
      Pattern.compile("^\\d+(?:[.,]\\d+)?\\s*(?:[rkm]\\d*|[km]?\\s*(?:ohms?|ω|Ω))(?:[ /_,].*)?");
  private static final Pattern FREQUENCY = Pattern.compile("^\\d+(?:[.,]\\d+)?\\s*[km]hz.*");

  private static final Rule[] FOOTPRINTS = {
    rule("mechanical", "mounting|testpoint|test_point|fiducial|" + START + "logo|net_?tie"),
    rule(
        "connector",
        "connector|"
            + START
            + "(conn|pinheader|pinsocket|header|terminalblock|terminal_block|receptacle|jack"
            + "|coax|coaxial|u\\.?fl|usb|rj45|ffc|fpc|bnc|mmcx|mcx|ipex|jst|molex)"
            + END
            + "|"
            + START
            + "(?<!d_)sma"
            + END),
    rule("switch", "button|^switch|[_:]sw_|switch_(smd|tht|tactile|push|slide)|" + START + "sw_"),
    rule("ferrite", "ferrite"),
    rule("capacitor", "capacitor|" + START + "cp?_\\d|" + START + "cp?_elec|" + START + "cap_"),
    rule("inductor", "inductor|" + START + "l_\\d|" + START + "l_[a-z]"),
    rule("resistor", "resistor|" + START + "r_\\d|" + START + "r_array"),
    rule("crystal", "crystal|oscillator|resonator"),
    rule("filter", "filter"),
    rule("diode", "diode|" + START + "(led|sod)" + END + "|" + START + "d_(sod|sma|smb|smc)"),
    rule("transistor", "transistor|mosfet|" + START + "to-?(92|220|247|252|263)"),
    rule(
        "ic",
        "package_(dfn|qfn|so|qfp|bga|csp|dip|lga|son|sip)|"
            + START
            + "[a-z]{0,3}(qfn|dfn|soic|sop|ssop|qfp|bga|lga|wlcsp|csp|dip|son|mlf|mlp)[a-z]?"
            + "(?=[^a-z]|$)")
  };

  private static final Rule[] VALUES = {
    rule("connector", "conn_|connector|coax"),
    rule("switch", "^sw_|push.?button|tactile"),
    rule("crystal", "crystal|oscillator|" + START + "[vt]?t?cxo"),
    rule("mechanical", "mounting|testpoint|fiducial"),
    rule("diode", "^led" + END + "|diode"),
    rule("transistor", "mosfet|transistor|" + START + "(npn|pnp)" + END)
  };

  private static final Rule[] REFERENCES = {
    rule("connector", "^(conn|cn|sma)\\d*"),
    rule("ic", "^ic\\d"),
    rule("diode", "^led\\d"),
    rule("resistor", "^(th|rt|ntc|rn)\\d")
  };

  private record Rule(Pattern pattern, String kind) {}

  private RfPartKind() {}

  private static Rule rule(String kind, String regex) {
    return new Rule(Pattern.compile(regex), kind);
  }

  private static String lower(String text) {
    return text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
  }

  private static String find(Rule[] rules, String text) {
    if (text.isEmpty()) {
      return null;
    }
    for (Rule rule : rules) {
      if (rule.pattern.matcher(text).find()) {
        return rule.kind;
      }
    }
    return null;
  }

  /**
   * Returns one of {@link RfLayoutKind#KINDS}. {@code pins} is the number of pads, or a negative
   * number when unknown. {@code powered} tells whether the schematic gives the part a power pin.
   */
  public static String of(
      String reference, String footprint, String value, int pins, boolean powered) {
    String ref = lower(reference);
    String pack = lower(footprint);
    String text = lower(value);
    String byRef = byReference(ref);
    if (FERRITE.matcher(text).find()) {
      return "ferrite";
    }
    if (THERMISTOR.matcher(pack).find() || THERMISTOR.matcher(text).find()) {
      return "resistor";
    }
    String kind = find(FOOTPRINTS, pack);
    if (kind != null) {
      // Some footprints are shared by several kinds of parts. There the reference decides.
      boolean shared =
          switch (kind) {
            case "inductor", "resistor" -> "ferrite".equals(byRef);
            case "connector" -> "switch".equals(byRef);
            case "mechanical" -> "connector".equals(byRef);
            case "transistor" -> "ic".equals(byRef) || "diode".equals(byRef);
            default -> false;
          };
      return shared ? byRef : kind;
    }
    if (pins < 0 || pins == 2) {
      if (CAPACITANCE.matcher(text).matches()) {
        return "capacitor";
      }
      if (INDUCTANCE.matcher(text).matches()) {
        return "inductor";
      }
      if (pins == 2 && RESISTANCE.matcher(text).matches()) {
        return "ferrite".equals(byRef) ? byRef : "resistor";
      }
    }
    if ((pins < 0 || pins <= 6) && FREQUENCY.matcher(text).matches()) {
      return "crystal";
    }
    kind = find(VALUES, text);
    if (kind != null) {
      return kind;
    }
    if ("other".equals(byRef) && powered && pins >= 3) {
      return "ic";
    }
    if (!"other".equals(byRef)) {
      return byRef;
    }
    return pins >= 8 ? "ic" : "other";
  }

  private static String byReference(String ref) {
    String kind = find(REFERENCES, ref);
    return kind != null ? kind : RfLayoutKind.of(ref, "", "");
  }

  /** Whether the part is a thermistor. */
  public static boolean isThermistor(
      String reference, String footprint, String value, String description) {
    return THERMISTOR.matcher(lower(footprint)).find()
        || THERMISTOR.matcher(lower(value)).find()
        || THERMISTOR.matcher(lower(description)).find()
        || THERMISTOR_REF.matcher(lower(reference)).matches();
  }

  /** Whether the part is an RF shield can. Shielded connectors and inductors are not. */
  public static boolean isCan(String reference, String footprint, String value) {
    String text = lower(footprint) + " " + lower(value);
    if (CAN.matcher(text).find() && !NOT_CAN.matcher(text).find()) {
      return true;
    }
    return CAN_REF.matcher(lower(reference)).matches();
  }
}
