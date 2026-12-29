package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.searchtree.ExactCopper;
import app.freerouting.drc.ClearanceViolation;
import app.freerouting.drc.DesignRulesChecker;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.logger.FRLogger;
import app.freerouting.settings.DesignRulesCheckerSettings;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Raises clearance between RF nets with a known peak voltage and other copper. Existing larger
 * clearances are kept. Ordinary nets keep their clearances to each other.
 */
public final class RfVoltageClearance {

  static final String CLASS_PREFIX = "fr_rf_v_";
  static final String VIA_PREFIX = "fr_rf_via_";

  private static final String SAFETY_NOTE =
      "The IPC-2221B spacing table is meant for DC and low frequency. Breakdown can happen at"
          + " a lower voltage at RF. This is not a safety certification.";

  private RfVoltageClearance() {}

  /** Spacing and clearance used for one net, plus warnings raised while applying it. */
  public record NetReport(
      Double[] requiredSpacingMmByLayer, Double[] clearanceUsedMmByLayer, List<String> warnings) {

    /** Copies arrays and warnings. */
    public NetReport {
      requiredSpacingMmByLayer =
          requiredSpacingMmByLayer == null ? new Double[0] : requiredSpacingMmByLayer.clone();
      clearanceUsedMmByLayer =
          clearanceUsedMmByLayer == null ? new Double[0] : clearanceUsedMmByLayer.clone();
      warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
  }

  /** Restores clearance classes and the matrix after a previous voltage-clearance apply. */
  public static void restore(RoutingBoard board) {
    if (board == null || board.rules == null) {
      return;
    }
    BoardRules rules = board.rules;
    Map<Integer, Integer> originalItems = rules.getRfOriginalItemClearance();
    Map<String, String> exportNames = rules.getRfClearanceExportNames();
    if ((originalItems == null || originalItems.isEmpty())
        && (exportNames == null || exportNames.isEmpty())
        && rules.getRfClearanceClassCountBeforeVoltage() == null) {
      return;
    }
    List<Item> items = new ArrayList<>(board.getItems());
    for (Item item : items) {
      Integer original = originalItems != null ? originalItems.get(item.getId()) : null;
      if (original == null) {
        original = fallbackOriginalClass(board, item);
      }
      if (original != null && original != item.clearanceClassIndex()) {
        item.changeClearanceClassIndex(original);
      }
    }
    removeDerivedVias(rules);
    Integer before = rules.getRfClearanceClassCountBeforeVoltage();
    if (before != null) {
      for (int index = rules.clearanceMatrix.getClassCount() - 1; index >= before; index--) {
        String name = rules.clearanceMatrix.getName(index);
        if (name != null && name.startsWith(CLASS_PREFIX)) {
          rules.clearanceMatrix.removeClass(index);
        }
      }
    }
    rules.setRfOriginalItemClearance(null);
    rules.setRfClearanceExportNames(null);
    rules.setRfClearanceClassCountBeforeVoltage(null);
    rules.setRfDerivedViaRuleNames(null);
    rules.setRfDerivedViaInfoNames(null);
    rules.setRfOriginalNetClearance(null);
    refreshSearchTrees(board);
  }

  /**
   * Creates one internal clearance class per RF net with a known peak voltage and raises pairwise
   * clearances. Returns one report per such net.
   */
  public static Map<Integer, NetReport> apply(
      RoutingBoard board,
      Map<Integer, Double> peakVoltageByNet,
      Ipc2221Spacing.OuterCoating coating,
      double factor,
      StackupProfile fallbackProfile) {
    Map<Integer, NetReport> reports = new LinkedHashMap<>();
    if (board == null || peakVoltageByNet == null || peakVoltageByNet.isEmpty()) {
      return reports;
    }
    double margin = Double.isFinite(factor) && factor >= 1.0 ? factor : 1.0;
    BoardRules rules = board.rules;
    rules.setRfClearanceClassCountBeforeVoltage(rules.clearanceMatrix.getClassCount());
    Map<Integer, Integer> originalItems = new LinkedHashMap<>();
    Map<String, String> exportNames = new LinkedHashMap<>();
    Map<Integer, Integer> originalNetClearance = new LinkedHashMap<>();
    Map<Integer, Integer> rfClassByNet = new LinkedHashMap<>();
    List<String> derivedViaRules = new ArrayList<>();
    List<String> derivedViaInfos = new ArrayList<>();

    logInfo(board, SAFETY_NOTE);
    logInfo(
        board,
        "Between an RF net and an ordinary net, the ordinary net's voltage is unknown and"
            + " is taken as zero. Between two RF nets, the peak voltages are added, because"
            + " combiner and push-pull nets can be in opposite phase.");
    logInfo(
        board,
        "Voltage through the dielectric between layers is not checked. Parallel vias, GCPW,"
            + " via fencing, creepage along slots and a stripline solver are not part of"
            + " this step.");

    Map<Integer, Integer> originalClassByNet = new LinkedHashMap<>();
    for (Map.Entry<Integer, Double> entry : peakVoltageByNet.entrySet()) {
      Net net = rules.nets.get(entry.getKey());
      if (net == null || entry.getValue() == null) {
        continue;
      }
      NetClass current = net.getNetClass();
      int originalClass =
          current != null
              ? current.getTraceClearanceClass()
              : rules.getDefaultNetClass().getTraceClearanceClass();
      originalClassByNet.put(net.netNumber, originalClass);
    }

    Map<Integer, Boolean> raiseByNet = new LinkedHashMap<>();
    for (Map.Entry<Integer, Integer> entry : originalClassByNet.entrySet()) {
      raiseByNet.put(
          entry.getKey(),
          needsDerivedClass(
              board,
              entry.getKey(),
              entry.getValue(),
              peakVoltageByNet,
              originalClassByNet,
              coating,
              margin));
    }

    for (Map.Entry<Integer, Double> entry : peakVoltageByNet.entrySet()) {
      Net net = rules.nets.get(entry.getKey());
      if (net == null || entry.getValue() == null) {
        continue;
      }
      int originalClass = originalClassByNet.get(net.netNumber);
      if (!Boolean.TRUE.equals(raiseByNet.get(net.netNumber))) {
        rfClassByNet.put(net.netNumber, originalClass);
        continue;
      }
      NetClass target = classForVoltage(board, net);
      originalNetClearance.put(net.netNumber, originalClass);
      String className = CLASS_PREFIX + net.netNumber;
      rules.clearanceMatrix.appendClass(className);
      int rfClass = rules.clearanceMatrix.getNo(className);
      copyClassValues(rules.clearanceMatrix, originalClass, rfClass);
      String originalName = rules.clearanceMatrix.getName(originalClass);
      exportNames.put(className, originalName != null ? originalName : "default");
      assignNetClass(target, rfClass);
      assignViaRule(rules, target, rfClass, net.netNumber, derivedViaRules, derivedViaInfos);
      assignItems(board, net, rfClass, originalItems);
      rfClassByNet.put(net.netNumber, rfClass);
      net.setClass(target);
    }

    boolean raised = !originalNetClearance.isEmpty();
    if (raised) {
      raiseMatrix(
          board,
          peakVoltageByNet,
          rfClassByNet,
          raisedClasses(rfClassByNet, originalNetClearance),
          coating,
          margin);
      rules.setRfOriginalItemClearance(originalItems);
      rules.setRfClearanceExportNames(exportNames);
      rules.setRfOriginalNetClearance(originalNetClearance);
      rules.setRfDerivedViaRuleNames(derivedViaRules);
      rules.setRfDerivedViaInfoNames(derivedViaInfos);
      refreshSearchTrees(board);
    } else {
      rules.setRfClearanceClassCountBeforeVoltage(null);
    }

    Map<Integer, List<String>> extraWarnings = new LinkedHashMap<>();
    reportClosePads(board, peakVoltageByNet, rfClassByNet, extraWarnings);
    reportExistingCopper(board, peakVoltageByNet, extraWarnings);
    if (raised) {
      reportKiCadClearance(board, raisedClasses(rfClassByNet, originalNetClearance), extraWarnings);
    }

    for (Map.Entry<Integer, Integer> entry : rfClassByNet.entrySet()) {
      int layerCount = board.getLayerCount();
      Double[] required = new Double[layerCount];
      Double[] used = new Double[layerCount];
      int rfClass = entry.getValue();
      double voltage = peakVoltageByNet.get(entry.getKey());
      for (int layer = 0; layer < layerCount; layer++) {
        required[layer] = requiredSpacingMm(board, layer, voltage, coating, margin);
        used[layer] = usedClearanceMm(board, rfClass, layer);
      }
      reports.put(
          entry.getKey(),
          new NetReport(required, used, extraWarnings.getOrDefault(entry.getKey(), List.of())));
    }
    return reports;
  }

  /** Required spacing in millimetres from one RF net's peak voltage to an ordinary net. */
  public static double requiredSpacingMm(
      RoutingBoard board,
      int layer,
      double peakVoltageVolt,
      Ipc2221Spacing.OuterCoating coating,
      double factor) {
    boolean inner = !isOuterSignalLayer(board, layer);
    double spacing = Ipc2221Spacing.spacingMm(peakVoltageVolt, inner, coating);
    double margin = Double.isFinite(factor) && factor >= 1.0 ? factor : 1.0;
    return spacing * margin;
  }

  /**
   * A derived class is needed only when the required spacing is larger than the clearance the board
   * already has, on at least one layer and against at least one class.
   */
  private static boolean needsDerivedClass(
      RoutingBoard board,
      int netNumber,
      int originalClass,
      Map<Integer, Double> peakVoltageByNet,
      Map<Integer, Integer> originalClassByNet,
      Ipc2221Spacing.OuterCoating coating,
      double factor) {
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    for (int layer = 0; layer < board.getLayerCount(); layer++) {
      for (int other = 1; other < matrix.getClassCount(); other++) {
        double voltage = peakVoltageByNet.get(netNumber);
        for (Map.Entry<Integer, Integer> otherRf : originalClassByNet.entrySet()) {
          if (otherRf.getKey() != netNumber && otherRf.getValue() == other) {
            voltage =
                Math.max(
                    voltage,
                    peakVoltageByNet.get(netNumber) + peakVoltageByNet.get(otherRf.getKey()));
          }
        }
        int required =
            boardUnitsUp(board, requiredSpacingMm(board, layer, voltage, coating, factor));
        int existing =
            Math.max(
                matrix.getValue(originalClass, other, layer, false),
                matrix.getValue(other, originalClass, layer, false));
        if (required > existing) {
          return true;
        }
      }
    }
    return false;
  }

  private static Map<Integer, Integer> raisedClasses(
      Map<Integer, Integer> rfClassByNet, Map<Integer, Integer> originalNetClearance) {
    Map<Integer, Integer> raised = new LinkedHashMap<>();
    for (Integer netNumber : originalNetClearance.keySet()) {
      raised.put(netNumber, rfClassByNet.get(netNumber));
    }
    return raised;
  }

  private static void raiseMatrix(
      RoutingBoard board,
      Map<Integer, Double> peakVoltageByNet,
      Map<Integer, Integer> rfClassByNet,
      Map<Integer, Integer> raisedClassByNet,
      Ipc2221Spacing.OuterCoating coating,
      double factor) {
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    Map<Integer, Integer> raisedNetByClass = new LinkedHashMap<>();
    for (Map.Entry<Integer, Integer> entry : raisedClassByNet.entrySet()) {
      raisedNetByClass.put(entry.getValue(), entry.getKey());
    }
    int classCount = matrix.getClassCount();
    for (int layer = 0; layer < board.getLayerCount(); layer++) {
      for (int classI = 1; classI < classCount; classI++) {
        Integer netI = raisedNetByClass.get(classI);
        if (netI == null) {
          continue;
        }
        for (int classJ = 1; classJ < classCount; classJ++) {
          Integer netJ = rfNetForClass(rfClassByNet, classJ, netI);
          double voltage = peakVoltageByNet.get(netI);
          if (netJ != null && !netJ.equals(netI)) {
            voltage += peakVoltageByNet.get(netJ);
          } else if (netJ == null) {
            // The ordinary net's own voltage is unknown and is taken as zero.
          } else {
            voltage = peakVoltageByNet.get(netI);
          }
          int required =
              boardUnitsUp(board, requiredSpacingMm(board, layer, voltage, coating, factor));
          int existing =
              Math.max(
                  matrix.getValue(classI, classJ, layer, false),
                  matrix.getValue(classJ, classI, layer, false));
          if (required > existing) {
            matrix.setValue(classI, classJ, layer, required);
            matrix.setValue(classJ, classI, layer, required);
          }
        }
      }
    }
    for (Integer rfClass : raisedClassByNet.values()) {
      for (int layer = 0; layer < board.getLayerCount(); layer++) {
        int max = matrix.getValue(rfClass, rfClass, layer, false);
        for (int other = 1; other < matrix.getClassCount(); other++) {
          max = Math.max(max, matrix.getValue(rfClass, other, layer, false));
        }
        if (max > matrix.getValue(rfClass, rfClass, layer, false)) {
          matrix.setValue(rfClass, rfClass, layer, max);
        }
      }
    }
  }

  private static Integer rfNetForClass(
      Map<Integer, Integer> rfClassByNet, int clearanceClass, int exceptNet) {
    for (Map.Entry<Integer, Integer> entry : rfClassByNet.entrySet()) {
      if (entry.getKey() != exceptNet && entry.getValue() == clearanceClass) {
        return entry.getKey();
      }
    }
    return null;
  }

  private static void copyClassValues(ClearanceMatrix matrix, int fromClass, int toClass) {
    int source = fromClass > 0 ? fromClass : 1;
    for (int other = 0; other < matrix.getClassCount(); other++) {
      for (int layer = 0; layer < matrix.getLayerCount(); layer++) {
        int value = matrix.getValue(source, other, layer, false);
        matrix.setValue(toClass, other, layer, value);
        matrix.setValue(other, toClass, layer, value);
      }
    }
  }

  private static void assignNetClass(NetClass netClass, int rfClass) {
    netClass.setTraceClearanceClass(rfClass);
    for (DefaultItemClearanceClasses.ItemClass itemClass :
        DefaultItemClearanceClasses.ItemClass.values()) {
      if (itemClass != DefaultItemClearanceClasses.ItemClass.NONE) {
        netClass.defaultItemClearanceClasses.set(itemClass, rfClass);
      }
    }
  }

  private static void assignViaRule(
      BoardRules rules,
      NetClass netClass,
      int rfClass,
      int netNumber,
      List<String> derivedViaRules,
      List<String> derivedViaInfos) {
    ViaRule original = netClass.getViaRule();
    if (original == null || original.viaCount() == 0) {
      return;
    }
    String ruleName = VIA_PREFIX + netNumber;
    ViaRule derived = new ViaRule(ruleName);
    for (int i = 0; i < original.viaCount(); i++) {
      ViaInfo info = original.getVia(i);
      String viaName = VIA_PREFIX + netNumber + "_" + i;
      ViaInfo copy =
          new ViaInfo(viaName, info.getPadstack(), rfClass, info.attachSmdAllowed(), rules);
      if (rules.viaInfos.add(copy)) {
        derivedViaInfos.add(viaName);
      }
      ViaInfo stored = rules.viaInfos.get(viaName);
      if (stored != null) {
        derived.appendVia(stored);
      }
    }
    rules.viaRules.add(derived);
    derivedViaRules.add(ruleName);
    netClass.setViaRule(derived);
  }

  private static void assignItems(
      RoutingBoard board, Net net, int rfClass, Map<Integer, Integer> originalItems) {
    for (Item item : new ArrayList<>(board.getItems())) {
      if (!belongsToNet(item, net.netNumber) || !isRoutedCopper(item)) {
        continue;
      }
      originalItems.putIfAbsent(item.getId(), item.clearanceClassIndex());
      if (item.clearanceClassIndex() != rfClass) {
        item.changeClearanceClassIndex(rfClass);
      }
    }
  }

  private static boolean belongsToNet(Item item, int netNumber) {
    for (int i = 0; i < item.netCount(); i++) {
      if (item.getNetNumber(i) == netNumber) {
        return true;
      }
    }
    return false;
  }

  private static boolean isRoutedCopper(Item item) {
    return item instanceof Trace
        || item instanceof Via
        || item instanceof Pin
        || item instanceof ConductionArea;
  }

  private static NetClass classForVoltage(RoutingBoard board, Net net) {
    NetClass current = net.getNetClass();
    if (current != null && current.isInternalDerivedClass()) {
      return current;
    }
    NetClass original = current != null ? current : board.rules.getDefaultNetClass();
    String derivedName = "fr_rf_" + net.netNumber;
    NetClass existing = board.rules.netClasses.get(derivedName);
    if (existing != null) {
      return existing;
    }
    NetClass derived =
        board.rules.netClasses.append(
            derivedName, board.rules.getLayerStructure(), board.rules.clearanceMatrix, false);
    derived.copySettingsFrom(original);
    derived.setExportName(original.getExportName());
    derived.setRfSpec(net.getEffectiveRfSpec());
    return derived;
  }

  private static Integer fallbackOriginalClass(RoutingBoard board, Item item) {
    String name = board.rules.clearanceMatrix.getName(item.clearanceClassIndex());
    if (name == null || !name.startsWith(CLASS_PREFIX)) {
      return null;
    }
    Map<Integer, Integer> originals = board.rules.getRfOriginalNetClearance();
    for (int i = 0; i < item.netCount(); i++) {
      Integer original = originals != null ? originals.get(item.getNetNumber(i)) : null;
      if (original != null) {
        return original;
      }
    }
    return 1;
  }

  private static void removeDerivedVias(BoardRules rules) {
    List<String> ruleNames = rules.getRfDerivedViaRuleNames();
    if (ruleNames != null) {
      rules.viaRules.removeIf(rule -> rule != null && ruleNames.contains(rule.name));
    }
    List<String> viaNames = rules.getRfDerivedViaInfoNames();
    if (viaNames != null) {
      for (String viaName : viaNames) {
        ViaInfo info = rules.viaInfos.get(viaName);
        if (info != null) {
          rules.viaInfos.remove(info);
        }
      }
    }
  }

  private static void reportClosePads(
      RoutingBoard board,
      Map<Integer, Double> peakVoltageByNet,
      Map<Integer, Integer> rfClassByNet,
      Map<Integer, List<String>> warnings) {
    if (board.components == null) {
      return;
    }
    for (Component component : board.components.getAll()) {
      if (component == null) {
        continue;
      }
      int componentId = component.id;
      List<Pin> pins = new ArrayList<>();
      for (Pin pin : board.getPins()) {
        if (pin.getComponentId() == componentId) {
          pins.add(pin);
        }
      }
      for (int i = 0; i < pins.size(); i++) {
        for (int j = i + 1; j < pins.size(); j++) {
          reportPadPair(
              board, component, pins.get(i), pins.get(j), peakVoltageByNet, rfClassByNet, warnings);
        }
      }
    }
  }

  private static void reportPadPair(
      RoutingBoard board,
      Component component,
      Pin first,
      Pin second,
      Map<Integer, Double> peakVoltageByNet,
      Map<Integer, Integer> rfClassByNet,
      Map<Integer, List<String>> warnings) {
    if (first.sharesNet(second)) {
      return;
    }
    Integer rfNet = rfNetOf(first, second, peakVoltageByNet);
    if (rfNet == null) {
      return;
    }
    double available = Double.POSITIVE_INFINITY;
    double required = 0.0;
    boolean measured = false;
    for (int layer = 0; layer < board.getLayerCount(); layer++) {
      Double gapMm = pinGapMm(board, first, second, layer);
      if (gapMm == null) {
        continue;
      }
      measured = true;
      available = Math.min(available, gapMm);
      int classA = first.clearanceClassIndex();
      int classB = second.clearanceClassIndex();
      double used =
          PhysicalLengthUnits.boardToMm(
              board.rules.clearanceMatrix.getValue(classA, classB, layer, false),
              board.communication);
      required = Math.max(required, used);
    }
    if (!measured || available + 1.0e-6 >= required) {
      return;
    }
    String message =
        "Component '"
            + component.name
            + "' pads "
            + first.name()
            + " and "
            + second.name()
            + " are "
            + format(available)
            + " mm apart; the required spacing is "
            + format(required)
            + " mm. Freerouting cannot move the pads and does not lower the clearance."
            + " A connection that needs this gap may stay unrouted.";
    warnings.computeIfAbsent(rfNet, key -> new ArrayList<>()).add(message);
    logWarn(board, message);
  }

  private static Integer rfNetOf(Pin first, Pin second, Map<Integer, Double> peakVoltageByNet) {
    for (int i = 0; i < first.netCount(); i++) {
      if (peakVoltageByNet.containsKey(first.getNetNumber(i))) {
        return first.getNetNumber(i);
      }
    }
    for (int i = 0; i < second.netCount(); i++) {
      if (peakVoltageByNet.containsKey(second.getNetNumber(i))) {
        return second.getNetNumber(i);
      }
    }
    return null;
  }

  private static Double pinGapMm(RoutingBoard board, Pin first, Pin second, int layer) {
    Shape shapeA = first.getShapeOnLayer(layer);
    Shape shapeB = second.getShapeOnLayer(layer);
    ExactCopper copperA = copperOf(first, shapeA, layer);
    ExactCopper copperB = copperOf(second, shapeB, layer);
    if (copperA == null || copperB == null) {
      return null;
    }
    return PhysicalLengthUnits.boardToMm(
        ExactCopper.distance(copperA, copperB), board.communication);
  }

  private static ExactCopper copperOf(Pin pin, Shape shape, int layer) {
    if (shape != null) {
      ExactCopper copper = ExactCopper.of(shape);
      if (copper != null) {
        return copper;
      }
    }
    for (int i = 0; i < pin.tileShapeCount(); i++) {
      if (pin.shapeLayer(i) != layer) {
        continue;
      }
      ExactCopper copper = ExactCopper.of(pin.getTileShape(i));
      if (copper != null) {
        return copper;
      }
    }
    return null;
  }

  private static void reportExistingCopper(
      RoutingBoard board,
      Map<Integer, Double> peakVoltageByNet,
      Map<Integer, List<String>> warnings) {
    DesignRulesChecker checker = new DesignRulesChecker(board, new DesignRulesCheckerSettings());
    Collection<ClearanceViolation> violations = checker.getAllClearanceViolations();
    for (ClearanceViolation violation : violations) {
      Integer rfNet = rfNetOf(violation.firstItem, peakVoltageByNet);
      if (rfNet == null) {
        rfNet = rfNetOf(violation.secondItem, peakVoltageByNet);
      }
      if (rfNet == null) {
        continue;
      }
      String message =
          "Existing copper on RF net '"
              + board.rules.nets.get(rfNet).name
              + "' is closer than the required spacing and is reported, not moved.";
      List<String> list = warnings.computeIfAbsent(rfNet, key -> new ArrayList<>());
      if (!list.contains(message)) {
        list.add(message);
        logWarn(board, message);
      }
    }
  }

  private static Integer rfNetOf(Item item, Map<Integer, Double> peakVoltageByNet) {
    if (item == null) {
      return null;
    }
    for (int i = 0; i < item.netCount(); i++) {
      if (peakVoltageByNet.containsKey(item.getNetNumber(i))) {
        return item.getNetNumber(i);
      }
    }
    return null;
  }

  private static void reportKiCadClearance(
      RoutingBoard board, Map<Integer, Integer> rfClassByNet, Map<Integer, List<String>> warnings) {
    String rule = kiCadRuleText(board, rfClassByNet);
    String message =
        "Without this rule KiCad fills the copper zone too close to the RF trace, and KiCad's"
            + " DRC does not report that fill. Save the rule below as <project>.kicad_dru"
            + " beside the project and refill the zones. The file name must match the"
            + " project. Rules are printed from the smallest clearance to the largest,"
            + " because KiCad uses the last matching rule. A.hasNetclass and B.hasNetclass"
            + " need KiCad 9.0 or later. This rule was checked on KiCad 10.0.9: the zone"
            + " fill changes only after the zones are refilled with the rule file in place."
            + " A clearance check without that refill still measures the old fill. A zone"
            + " clearance smaller than the rule does not override it. Copiable .kicad_dru"
            + " rule:\n"
            + rule;
    logInfo(board, message);
    for (Integer netNumber : rfClassByNet.keySet()) {
      warnings.computeIfAbsent(netNumber, key -> new ArrayList<>()).add(message);
    }
  }

  /**
   * KiCad rule text for the raised RF nets. {@code hasNetclass} names one class, never a joined
   * composite name. A net whose RF values come from the net label is named with {@code NetName}.
   * Rules are ordered from the smallest clearance to the largest.
   */
  static String kiCadRuleText(RoutingBoard board, Map<Integer, Integer> rfClassByNet) {
    boolean sawInner = false;
    for (int layer = 0; layer < board.getLayerCount(); layer++) {
      if (!isOuterSignalLayer(board, layer)) {
        sawInner = true;
      }
    }
    List<PrintedRule> printed = new ArrayList<>();
    Map<String, List<Integer>> anyGroups = new LinkedHashMap<>();
    for (Map.Entry<Integer, Integer> entry : rfClassByNet.entrySet()) {
      double[] clearance = clearanceToOrdinary(board, entry.getValue(), rfClassByNet);
      String key = format(clearance[0]) + "/" + format(clearance[1]);
      anyGroups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry.getKey());
    }
    int anyIndex = 0;
    for (List<Integer> nets : anyGroups.values()) {
      double[] clearance =
          clearanceToOrdinary(board, rfClassByNet.get(nets.getFirst()), rfClassByNet);
      String condition = eitherSide(board, nets);
      addClearanceRules(printed, "RF_to_any_" + anyIndex, condition, clearance, sawInner);
      anyIndex++;
    }
    Map<String, List<int[]>> pairGroups = new LinkedHashMap<>();
    List<Integer> rfNets = new ArrayList<>(rfClassByNet.keySet());
    for (int i = 0; i < rfNets.size(); i++) {
      for (int j = i + 1; j < rfNets.size(); j++) {
        int left = rfNets.get(i);
        int right = rfNets.get(j);
        double[] clearance =
            clearanceBetween(board, rfClassByNet.get(left), rfClassByNet.get(right));
        String key = format(clearance[0]) + "/" + format(clearance[1]);
        pairGroups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new int[] {left, right});
      }
    }
    int pairIndex = 0;
    for (List<int[]> pairs : pairGroups.values()) {
      int[] first = pairs.getFirst();
      double[] clearance =
          clearanceBetween(board, rfClassByNet.get(first[0]), rfClassByNet.get(first[1]));
      String condition = pairCondition(board, pairs);
      addClearanceRules(printed, "RF_to_rf_" + pairIndex, condition, clearance, sawInner);
      pairIndex++;
    }
    printed.sort(
        (left, right) -> {
          int byClearance = Double.compare(left.clearanceMm, right.clearanceMm);
          if (byClearance != 0) {
            return byClearance;
          }
          return Integer.compare(left.order, right.order);
        });
    StringBuilder rule = new StringBuilder("(version 1)\n");
    for (PrintedRule item : printed) {
      appendOneRule(rule, item.name, item.layer, item.condition, item.clearanceMm);
    }
    return rule.toString();
  }

  private static double[] clearanceToOrdinary(
      RoutingBoard board, int rfClass, Map<Integer, Integer> rfClassByNet) {
    double outer = 0.0;
    double inner = 0.0;
    for (int layer = 0; layer < board.getLayerCount(); layer++) {
      boolean outerLayer = isOuterSignalLayer(board, layer);
      for (int other = 1; other < board.rules.clearanceMatrix.getClassCount(); other++) {
        if (rfClassByNet.containsValue(other)
            || isEdgeClearanceClass(board.rules.clearanceMatrix.getName(other))) {
          continue;
        }
        double clearance =
            PhysicalLengthUnits.boardToMm(
                board.rules.clearanceMatrix.getValue(rfClass, other, layer, false),
                board.communication);
        if (outerLayer) {
          outer = Math.max(outer, clearance);
        } else {
          inner = Math.max(inner, clearance);
        }
      }
    }
    return new double[] {outer, inner};
  }

  private static double[] clearanceBetween(RoutingBoard board, int firstClass, int secondClass) {
    double outer = 0.0;
    double inner = 0.0;
    for (int layer = 0; layer < board.getLayerCount(); layer++) {
      double clearance =
          PhysicalLengthUnits.boardToMm(
              board.rules.clearanceMatrix.getValue(firstClass, secondClass, layer, false),
              board.communication);
      if (isOuterSignalLayer(board, layer)) {
        outer = Math.max(outer, clearance);
      } else {
        inner = Math.max(inner, clearance);
      }
    }
    return new double[] {outer, inner};
  }

  private static void addClearanceRules(
      List<PrintedRule> printed,
      String name,
      String condition,
      double[] clearance,
      boolean sawInner) {
    boolean split = sawInner && Math.abs(clearance[0] - clearance[1]) > 1.0e-6;
    if (!split) {
      printed.add(
          new PrintedRule(
              name, null, condition, Math.max(clearance[0], clearance[1]), printed.size()));
      return;
    }
    printed.add(new PrintedRule(name + "_outer", "outer", condition, clearance[0], printed.size()));
    printed.add(new PrintedRule(name + "_inner", "inner", condition, clearance[1], printed.size()));
  }

  private static String eitherSide(RoutingBoard board, List<Integer> nets) {
    String left = sideCondition(board, "A", nets);
    String right = sideCondition(board, "B", nets);
    return left + " || " + right;
  }

  private static String pairCondition(RoutingBoard board, List<int[]> pairs) {
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < pairs.size(); i++) {
      if (i > 0) {
        text.append(" || ");
      }
      int left = pairs.get(i)[0];
      int right = pairs.get(i)[1];
      text.append("(")
          .append(netCondition(board, "A", left))
          .append(" && ")
          .append(netCondition(board, "B", right))
          .append(") || (")
          .append(netCondition(board, "A", right))
          .append(" && ")
          .append(netCondition(board, "B", left))
          .append(")");
    }
    return text.toString();
  }

  private static String sideCondition(RoutingBoard board, String side, List<Integer> nets) {
    if (nets.size() == 1) {
      return netCondition(board, side, nets.getFirst());
    }
    StringBuilder text = new StringBuilder("(");
    for (int i = 0; i < nets.size(); i++) {
      if (i > 0) {
        text.append(" || ");
      }
      text.append(netCondition(board, side, nets.get(i)));
    }
    return text.append(")").toString();
  }

  /**
   * Condition for one RF net. A class that carries the RF values is named by each class besides
   * Default. Otherwise the net label carries the values, and the rule names the net.
   */
  static String netCondition(RoutingBoard board, String side, int netNumber) {
    Net net = board.rules.nets.get(netNumber);
    String exportName =
        net != null && net.getNetClass() != null ? net.getNetClass().getExportName() : "";
    if (RfNameParser.parseClassName(exportName).spec().hasAnyValue()) {
      List<String> classes = ruleClassNames(exportName);
      if (!classes.isEmpty()) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < classes.size(); i++) {
          if (i > 0) {
            text.append(" && ");
          }
          text.append(side).append(".hasNetclass('").append(classes.get(i)).append("')");
        }
        return classes.size() == 1 ? text.toString() : "(" + text + ")";
      }
    }
    String netName = net != null ? net.name : "";
    return side + ".NetName == '" + netName + "'";
  }

  /** Class names KiCad matches one at a time. Default is left out. */
  static List<String> ruleClassNames(String exportName) {
    List<String> names = new ArrayList<>();
    if (exportName == null || exportName.isBlank()) {
      return names;
    }
    for (String part : exportName.split(",", -1)) {
      String trimmed = part.trim();
      if (trimmed.isEmpty()
          || trimmed.equalsIgnoreCase("Default")
          || trimmed.equalsIgnoreCase("kicad_default")) {
        continue;
      }
      names.add(trimmed);
    }
    return names;
  }

  private record PrintedRule(
      String name, String layer, String condition, double clearanceMm, int order) {}

  private static void appendOneRule(
      StringBuilder rule, String name, String layer, String condition, double clearanceMm) {
    rule.append("(rule \"").append(name).append("\"\n");
    if (layer != null) {
      rule.append("    (layer ").append(layer).append(")\n");
    }
    rule.append("    (condition \"").append(condition).append("\")\n");
    rule.append("    (constraint clearance (min ").append(format(clearanceMm)).append("mm)))\n");
  }

  /** Copper-to-edge and hole-edge classes are not copper clearance between nets. */
  private static boolean isEdgeClearanceClass(String name) {
    return "board_edge".equals(name) || "hole_edge".equals(name);
  }

  private static double usedClearanceMm(RoutingBoard board, int rfClass, int layer) {
    int max = 0;
    for (int other = 1; other < board.rules.clearanceMatrix.getClassCount(); other++) {
      max = Math.max(max, board.rules.clearanceMatrix.getValue(rfClass, other, layer, false));
    }
    return PhysicalLengthUnits.boardToMm(max, board.communication);
  }

  private static int boardUnitsUp(RoutingBoard board, double millimeters) {
    double units = PhysicalLengthUnits.mmToBoard(millimeters, board.communication);
    return (int) Math.ceil(units - 1.0e-9);
  }

  private static void refreshSearchTrees(RoutingBoard board) {
    if (board.searchTreeManager == null || !board.searchTreeManager.isClearanceCompensationUsed()) {
      return;
    }
    for (Item item : new ArrayList<>(board.getItems())) {
      if (item.isOnTheBoard()) {
        board.searchTreeManager.remove(item);
        board.searchTreeManager.insert(item);
      }
    }
  }

  static boolean isOuterSignalLayer(RoutingBoard board, int layer) {
    int first = -1;
    int last = -1;
    for (int i = 0; i < board.getLayerCount(); i++) {
      if (board.layerStructure.layers[i] != null && board.layerStructure.layers[i].isSignal) {
        if (first < 0) {
          first = i;
        }
        last = i;
      }
    }
    return layer == first || layer == last;
  }

  private static void logInfo(RoutingBoard board, String message) {
    if (board.rules.isRfSetupLogging()) {
      FRLogger.info(message);
    }
  }

  private static void logWarn(RoutingBoard board, String message) {
    if (board.rules.isRfSetupLogging()) {
      FRLogger.warn(message);
    }
  }

  private static String format(double value) {
    return String.format(Locale.ROOT, "%.3f", value);
  }
}
