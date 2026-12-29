package app.freerouting.rules;

import java.util.List;
import java.util.Map;

/**
 * KiCad zone and custom-rule inputs used to estimate the clearance KiCad will keep between an RF
 * net and a copper zone. The data is copied onto the board by the settings applier, so {@code
 * rules} does not read KiCad files.
 */
public final class RfKiCadFillClearance {

  private RfKiCadFillClearance() {}

  /** One copper zone: net, layer names as written, and local clearance in micrometres. */
  public record Zone(String netName, List<String> layers, double clearanceUm) {

    /** Copies the layer list. */
    public Zone {
      layers = layers == null ? List.of() : List.copyOf(layers);
      netName = netName == null ? "" : netName;
    }

    /** Whether this zone is on the board layer or its canonical KiCad name. */
    public boolean isOnLayer(String boardLayer, String canonicalLayer) {
      for (String layer : layers) {
        if (layer.equals(boardLayer)
            || (canonicalLayer != null && layer.equals(canonicalLayer))
            || ("*.Cu".equals(layer)
                && ((boardLayer != null && boardLayer.endsWith(".Cu"))
                    || (canonicalLayer != null && canonicalLayer.endsWith(".Cu"))))
            || ("F&B.Cu".equals(layer)
                && ("F.Cu".equals(boardLayer)
                    || "B.Cu".equals(boardLayer)
                    || "F.Cu".equals(canonicalLayer)
                    || "B.Cu".equals(canonicalLayer)))) {
          return true;
        }
      }
      return false;
    }
  }

  /**
   * A custom clearance rule. {@code condition} returns {@code null} when the condition cannot be
   * decided for the RF trace and the zone.
   */
  public record Rule(
      String layer, PairCondition condition, double clearanceMm, boolean unsupported) {}

  /** Condition of a custom rule for one pair of nets. */
  @FunctionalInterface
  public interface PairCondition {
    /** {@code true} or {@code false} when the condition is known, {@code null} when it is not. */
    Boolean matches(String firstNet, String firstClass, String secondNet, String secondClass);
  }

  /** Inputs copied from a KiCad board and its custom rules. */
  public record Inputs(
      boolean zonesRead,
      List<Zone> zones,
      boolean customRulesRead,
      List<Rule> rules,
      Map<String, String> canonicalByBoardLayer) {

    /** Copies collections. */
    public Inputs {
      zones = zones == null ? List.of() : List.copyOf(zones);
      rules = rules == null ? List.of() : List.copyOf(rules);
      canonicalByBoardLayer =
          canonicalByBoardLayer == null ? Map.of() : Map.copyOf(canonicalByBoardLayer);
    }
  }

  /** Resolved clearance and a note of what was known. */
  public record Resolved(double clearanceMm, String zoneNet, String knownParts, boolean complete) {}

  /**
   * Smallest clearance KiCad will use between {@code rfNet} and a zone on {@code layer}, or {@code
   * null} when zones were read and none is on that layer.
   */
  public static Resolved smallestToZone(RoutingView board, Inputs inputs, Net rfNet, int layer) {
    if (rfNet == null || board == null) {
      return null;
    }
    String boardLayer = board.layerName(layer);
    String canonical = inputs != null ? inputs.canonicalByBoardLayer().get(boardLayer) : null;
    int rfClass = clearanceClass(rfNet);
    String rfClassName = className(rfNet);
    if (inputs == null || !inputs.zonesRead()) {
      double classMm = smallestClassClearanceMm(board, rfClass, rfNet.netNumber, layer);
      String known =
          "The KiCad board file was not read, so zone clearance and custom rules are"
              + " unknown. The check uses the net-class clearance on the board.";
      return new Resolved(classMm, null, known, false);
    }
    Double smallest = null;
    String zoneNet = null;
    boolean partial = false;
    boolean usedCustom = false;
    for (Zone zone : inputs.zones()) {
      if (!zone.isOnLayer(boardLayer, canonical) || zone.netName().equals(rfNet.name)) {
        continue;
      }
      Net other = board.netByName(zone.netName());
      int otherClass = other != null ? clearanceClass(other) : 1;
      String otherClassName = other != null ? className(other) : "Default";
      double resolved = board.clearanceMm(rfClass, otherClass, layer);
      if (inputs.customRulesRead()) {
        RuleMatch match =
            matchingRule(
                inputs.rules(),
                board,
                layer,
                boardLayer,
                canonical,
                rfNet.name,
                rfClassName,
                zone.netName(),
                otherClassName);
        if (match.partial()) {
          partial = true;
        }
        if (match.clearanceMm() != null) {
          resolved = match.clearanceMm();
          usedCustom = true;
        }
      }
      if (zone.clearanceUm() > 0.0) {
        resolved = Math.max(resolved, zone.clearanceUm() / 1000.0);
      }
      if (smallest == null || resolved < smallest) {
        smallest = resolved;
        zoneNet = zone.netName();
      }
    }
    if (smallest == null) {
      return null;
    }
    String known = knownParts(inputs, usedCustom, partial);
    return new Resolved(smallest, zoneNet, known, inputs.customRulesRead() && !partial);
  }

  private static String knownParts(Inputs inputs, boolean usedCustom, boolean partial) {
    if (!inputs.customRulesRead()) {
      return "The clearance uses the zone clearance and the net-class clearance. Custom rules"
          + " were not read.";
    }
    if (partial) {
      return "The clearance uses the zone clearance, the net-class clearance and the custom"
          + " rules that could be evaluated. Some custom rules could not be"
          + " evaluated.";
    }
    if (usedCustom) {
      return "The clearance uses the zone clearance, the net-class clearance and the custom"
          + " rules.";
    }
    return "The clearance uses the zone clearance and the net-class clearance. The custom rules"
        + " that were read do not change it.";
  }

  private record RuleMatch(Double clearanceMm, boolean partial) {}

  private static RuleMatch matchingRule(
      List<Rule> rules,
      RoutingView board,
      int layer,
      String boardLayer,
      String canonical,
      String rfNet,
      String rfClass,
      String zoneNet,
      String zoneClass) {
    Double matched = null;
    boolean partial = false;
    for (Rule rule : rules) {
      if (!layerMatches(rule.layer(), board, layer, boardLayer, canonical)) {
        continue;
      }
      if (rule.unsupported() || rule.condition() == null) {
        if (rule.unsupported()) {
          partial = true;
        } else {
          matched = rule.clearanceMm();
        }
        continue;
      }
      Boolean hit = rule.condition().matches(rfNet, rfClass, zoneNet, zoneClass);
      if (hit == null) {
        partial = true;
        continue;
      }
      if (hit) {
        matched = rule.clearanceMm();
      }
    }
    return new RuleMatch(matched, partial);
  }

  private static boolean layerMatches(
      String ruleLayer, RoutingView board, int layer, String boardLayer, String canonical) {
    if (ruleLayer == null || ruleLayer.isBlank()) {
      return true;
    }
    if ("outer".equals(ruleLayer)) {
      return board.isOuterSignalLayer(layer);
    }
    if ("inner".equals(ruleLayer)) {
      return !board.isOuterSignalLayer(layer);
    }
    return ruleLayer.equals(boardLayer) || ruleLayer.equals(canonical);
  }

  private static double smallestClassClearanceMm(
      RoutingView board, int rfClass, int rfNet, int layer) {
    double smallest = Double.POSITIVE_INFINITY;
    for (int netNumber = 1; netNumber <= board.maxNetNumber(); netNumber++) {
      if (netNumber == rfNet) {
        continue;
      }
      Net other = board.netByNumber(netNumber);
      if (other == null) {
        continue;
      }
      smallest = Math.min(smallest, board.clearanceMm(rfClass, clearanceClass(other), layer));
    }
    return Double.isFinite(smallest) ? smallest : board.clearanceMm(rfClass, rfClass, layer);
  }

  private static int clearanceClass(Net net) {
    return net.getNetClass() != null ? net.getNetClass().getTraceClearanceClass() : 1;
  }

  private static String className(Net net) {
    if (net.getNetClass() == null) {
      return "Default";
    }
    String export = net.getNetClass().getExportName();
    return export == null || export.isBlank() ? "Default" : export;
  }

  /** Board queries used by the clearance estimate, kept free of KiCad types. */
  public interface RoutingView {
    String layerName(int layer);

    boolean isOuterSignalLayer(int layer);

    double clearanceMm(int firstClass, int secondClass, int layer);

    Net netByName(String name);

    Net netByNumber(int netNumber);

    int maxNetNumber();
  }
}
