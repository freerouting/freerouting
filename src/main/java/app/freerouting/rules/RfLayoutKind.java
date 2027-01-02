package app.freerouting.rules;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Component kind used by the trained layout model. Classification matches the training identities:
 * reference prefix first, then footprint or value text.
 */
public final class RfLayoutKind {

  public static final String[] KINDS = {
    "capacitor",
    "inductor",
    "resistor",
    "ferrite",
    "ic",
    "transistor",
    "diode",
    "connector",
    "filter",
    "crystal",
    "switch",
    "mechanical",
    "other"
  };

  private static final KindRule[] RULES = {
    new KindRule(Pattern.compile("^FB\\d+", Pattern.CASE_INSENSITIVE), "ferrite"),
    new KindRule(Pattern.compile("^FL\\d+", Pattern.CASE_INSENSITIVE), "filter"),
    new KindRule(Pattern.compile("^C\\d+", Pattern.CASE_INSENSITIVE), "capacitor"),
    new KindRule(Pattern.compile("^L\\d+", Pattern.CASE_INSENSITIVE), "inductor"),
    new KindRule(Pattern.compile("^R\\d+", Pattern.CASE_INSENSITIVE), "resistor"),
    new KindRule(Pattern.compile("^U\\d+", Pattern.CASE_INSENSITIVE), "ic"),
    new KindRule(Pattern.compile("^Q\\d+", Pattern.CASE_INSENSITIVE), "transistor"),
    new KindRule(Pattern.compile("^D\\d+", Pattern.CASE_INSENSITIVE), "diode"),
    new KindRule(Pattern.compile("^(J|P)\\d+", Pattern.CASE_INSENSITIVE), "connector"),
    new KindRule(Pattern.compile("^(Y|X)\\d+", Pattern.CASE_INSENSITIVE), "crystal"),
    new KindRule(Pattern.compile("^(SW|S)\\d+", Pattern.CASE_INSENSITIVE), "switch"),
    new KindRule(Pattern.compile("^(H|MH|MK)\\d+", Pattern.CASE_INSENSITIVE), "mechanical"),
    new KindRule(Pattern.compile("^(TP|FID)\\d*", Pattern.CASE_INSENSITIVE), "mechanical")
  };

  private RfLayoutKind() {}

  /** Returns the layout-model kind for one component identity. */
  public static String of(String reference, String footprint, String value) {
    String ref = reference == null ? "" : reference.strip();
    for (KindRule rule : RULES) {
      if (rule.pattern.matcher(ref).find()) {
        return rule.kind;
      }
    }
    String blob =
        ((footprint == null ? "" : footprint) + " " + (value == null ? "" : value))
            .toLowerCase(Locale.ROOT);
    if (blob.contains("capacitor") || blob.startsWith("device:c")) {
      return "capacitor";
    }
    if (blob.contains("inductor") || blob.contains("ferrite")) {
      return "inductor";
    }
    if (blob.contains("resistor") || blob.contains("device:r")) {
      return "resistor";
    }
    if (blob.contains("connector") || blob.contains("sma") || blob.contains("usb")) {
      return "connector";
    }
    if (blob.contains("crystal") || blob.contains("oscillator")) {
      return "crystal";
    }
    if (blob.contains("filter") || blob.contains("saw")) {
      return "filter";
    }
    if (blob.contains("mounting") || blob.contains("hole") || blob.contains("via")) {
      return "mechanical";
    }
    return "other";
  }

  /** Returns {@code true} when the component is an RF shield can. */
  public static boolean isRfCan(String reference, String footprint, String value) {
    String ref = reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT);
    if (ref.startsWith("SH") && ref.length() > 2 && Character.isDigit(ref.charAt(2))) {
      return true;
    }
    String blob =
        ((footprint == null ? "" : footprint) + " " + (value == null ? "" : value))
            .toLowerCase(Locale.ROOT);
    return blob.contains("shield") || blob.contains("rf can") || blob.contains("rf_can");
  }

  private record KindRule(Pattern pattern, String kind) {}
}
