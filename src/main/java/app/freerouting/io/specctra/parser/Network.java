package app.freerouting.io.specctra.parser;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.structure.BoardOutline;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.core.library.LogicalPart;
import app.freerouting.core.library.Package;
import app.freerouting.core.library.Padstack;
import app.freerouting.datastructures.IdentifierType;
import app.freerouting.datastructures.IndentFileWriter;
import app.freerouting.geometry.planar.Area;
import app.freerouting.geometry.planar.ConvexShape;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Point;
import app.freerouting.geometry.planar.PolylineArea;
import app.freerouting.geometry.planar.PolylineShape;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.Vector;
import app.freerouting.io.CoordinateTransform;
import app.freerouting.io.KiCadNetClassNames;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DefaultItemClearanceClasses;
import app.freerouting.rules.DefaultItemClearanceClasses.ItemClass;
import app.freerouting.rules.DifferentialPair;
import app.freerouting.rules.DifferentialPairDetector;
import app.freerouting.rules.MatchedLengthGroup;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Class for reading and writing net network from dsn-files. */
@SuppressWarnings({
  "checkstyle:MissingJavadocMethod",
  "checkstyle:MissingJavadocType",
  "checkstyle:VariableDeclarationUsageDistance"
})
public class Network extends ScopeKeyword {

  /** The Specctra item classes that can get a clearance class separate from the wires. */
  private static final List<String> NON_WIRE_ITEM_CLASS_NAMES =
      List.of("via", "smd", "pin", "area");

  /** Creates a new instance of Network. */
  public Network() {
    super("network");
  }

  public static void writeScope(WriteScopeParameter scopeParameter) throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("network");
    Collection<Pin> boardPins = scopeParameter.board.getPins();
    for (int i = 1; i <= scopeParameter.board.rules.nets.maxNetNumber(); i++) {
      Net.writeScope(scopeParameter, scopeParameter.board.rules.nets.get(i), boardPins);
    }
    writeViaInfos(scopeParameter.board.rules, scopeParameter.file, scopeParameter.identifierType);
    writeViaRules(scopeParameter.board.rules, scopeParameter.file, scopeParameter.identifierType);
    writeTuningProfiles(scopeParameter);
    writeNetClasses(scopeParameter);
    writeDifferentialPairs(scopeParameter);
    writeMatchedLengthGroups(scopeParameter);
    scopeParameter.file.endScope();
  }

  public static void writeTuningProfiles(WriteScopeParameter scopeParameter) throws IOException {
    if (scopeParameter.compatMode || scopeParameter.board.rules.tuningProfiles == null) {
      return;
    }
    for (app.freerouting.rules.TuningProfile profile :
        scopeParameter.board.rules.tuningProfiles.getAll()) {
      TuningProfileParser.writeScope(
          profile,
          scopeParameter.file,
          scopeParameter.identifierType,
          scopeParameter.coordinateTransform);
    }
  }

  /** Writes registered differential pairs in Specctra {@code (pair ...)} syntax. */
  public static void writeDifferentialPairs(WriteScopeParameter scopeParameter) throws IOException {
    if (scopeParameter.compatMode
        || scopeParameter.board.rules.differentialPairs == null
        || scopeParameter.board.rules.differentialPairs.isEmpty()) {
      return;
    }
    for (DifferentialPair pair : scopeParameter.board.rules.differentialPairs.all()) {
      if (pair == null || pair.positiveNet() == null || pair.negativeNet() == null) {
        continue;
      }
      scopeParameter.file.startScope();
      scopeParameter.file.write("pair");
      scopeParameter.file.newLine();
      scopeParameter.file.startScope();
      scopeParameter.file.write("nets ");
      scopeParameter.identifierType.write(pair.positiveNet().name, scopeParameter.file);
      scopeParameter.file.write(" ");
      scopeParameter.identifierType.write(pair.negativeNet().name, scopeParameter.file);
      if (pair.hasCoupledSpacing()) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(gap ");
        scopeParameter.file.write(
            String.valueOf(scopeParameter.coordinateTransform.boardToDsn(pair.coupledSpacing())));
        scopeParameter.file.write(")");
      }
      if (pair.hasMaxSkew()) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(max_skew ");
        scopeParameter.file.write(
            String.valueOf(scopeParameter.coordinateTransform.boardToDsn(pair.maxSkew())));
        scopeParameter.file.write(")");
      }
      if (pair.hasMaxUncoupledLength()) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(max_uncoupled_length ");
        scopeParameter.file.write(
            String.valueOf(
                scopeParameter.coordinateTransform.boardToDsn(pair.maxUncoupledLength())));
        scopeParameter.file.write(")");
      }
      if (pair.hasMaxSkewPs()) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(max_skew_ps ");
        scopeParameter.file.write(String.valueOf(pair.maxSkewPs()));
        scopeParameter.file.write(")");
      }
      scopeParameter.file.endScope();
      scopeParameter.file.endScope();
    }
  }

  /**
   * Writes standalone or extended {@link MatchedLengthGroup} definitions so custom multi-net groups
   * and time-domain/target fields round-trip losslessly across {@code .dsn} and {@code .rules}.
   */
  public static void writeMatchedLengthGroups(WriteScopeParameter scopeParameter)
      throws IOException {
    if (scopeParameter.compatMode
        || scopeParameter.board.rules.matchedLengthGroups == null
        || scopeParameter.board.rules.matchedLengthGroups.isEmpty()) {
      return;
    }
    for (MatchedLengthGroup group : scopeParameter.board.rules.matchedLengthGroups.all()) {
      if (group == null) {
        continue;
      }
      boolean matchesNetClass = scopeParameter.board.rules.netClasses.get(group.name()) != null;
      boolean hasExtendedFields =
          group.targetLengthNm() > 0L
              || (group.minSelfSpacingFactor() > 0.0
                  && Math.abs(group.minSelfSpacingFactor() - 3.0) > 1e-6)
              || group.targetDelayPs() > 0.0
              || group.tolerancePs() > 0.0
              || group.phaseFrequencyHz() > 0.0
              || (group.toleranceNm() > 0L && group.ratioTolerance() > 0.0);
      if (matchesNetClass && !hasExtendedFields) {
        continue;
      }
      scopeParameter.file.startScope();
      scopeParameter.file.write("matched_length_group ");
      scopeParameter.identifierType.write(group.name(), scopeParameter.file);
      if (!group.netNames().isEmpty()) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(nets");
        for (String netName : group.netNames()) {
          scopeParameter.file.write(" ");
          scopeParameter.identifierType.write(netName, scopeParameter.file);
        }
        scopeParameter.file.write(")");
      }
      if (group.toleranceNm() > 0L) {
        double tolBoard =
            PhysicalLengthUnits.nmToBoard(group.toleranceNm(), scopeParameter.board.communication);
        scopeParameter.file.newLine();
        scopeParameter.file.write("(tolerance ");
        scopeParameter.file.write(
            String.valueOf(scopeParameter.coordinateTransform.boardToDsn(tolBoard)));
        scopeParameter.file.write(")");
      }
      if (group.ratioTolerance() > 0.0) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(ratio_tolerance ");
        scopeParameter.file.write(String.valueOf(group.ratioTolerance()));
        scopeParameter.file.write(")");
      }
      if (group.targetLengthNm() > 0L) {
        double targetBoard =
            PhysicalLengthUnits.nmToBoard(
                group.targetLengthNm(), scopeParameter.board.communication);
        scopeParameter.file.newLine();
        scopeParameter.file.write("(target_length ");
        scopeParameter.file.write(
            String.valueOf(scopeParameter.coordinateTransform.boardToDsn(targetBoard)));
        scopeParameter.file.write(")");
      }
      if (group.minSelfSpacingFactor() > 0.0) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(min_self_spacing_factor ");
        scopeParameter.file.write(String.valueOf(group.minSelfSpacingFactor()));
        scopeParameter.file.write(")");
      }
      if (group.targetDelayPs() > 0.0) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(target_delay_ps ");
        scopeParameter.file.write(String.valueOf(group.targetDelayPs()));
        scopeParameter.file.write(")");
      }
      if (group.tolerancePs() > 0.0) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(tolerance_ps ");
        scopeParameter.file.write(String.valueOf(group.tolerancePs()));
        scopeParameter.file.write(")");
      }
      if (group.phaseFrequencyHz() > 0.0) {
        scopeParameter.file.newLine();
        scopeParameter.file.write("(phase_frequency_hz ");
        scopeParameter.file.write(String.valueOf(group.phaseFrequencyHz()));
        scopeParameter.file.write(")");
      }
      scopeParameter.file.endScope();
    }
  }

  /**
   * Writes explicit per-net length and meander constraints for {@code .rules} export so single-net
   * overrides survive rules save/load.
   */
  public static void writeNetLengthAndMeanderConstraints(WriteScopeParameter scopeParameter)
      throws IOException {
    if (scopeParameter.compatMode || scopeParameter.board.rules.nets == null) {
      return;
    }
    int maxNetNo = scopeParameter.board.rules.nets.maxNetNumber();
    java.util.Set<String> writtenNames = new java.util.HashSet<>();
    for (int i = 1; i <= maxNetNo; i++) {
      app.freerouting.rules.Net net = scopeParameter.board.rules.nets.get(i);
      if (net == null
          || net.name == null
          || (!net.hasExplicitLengthConstraint() && !net.hasExplicitMeanderConstraint())) {
        continue;
      }
      if (!writtenNames.add(net.name)) {
        continue;
      }
      scopeParameter.file.startScope();
      scopeParameter.file.write("net ");
      scopeParameter.identifierType.write(net.name, scopeParameter.file);
      Net.writeCircuit(net, scopeParameter);
      scopeParameter.file.endScope();
    }
  }

  /** Reads a {@code (matched_length_group ...)} scope and registers it on {@code board}. */
  public static void readMatchedLengthGroupScope(
      IJFlexScanner scanner, BasicBoard board, CoordinateTransform coordinateTransform) {
    if (board == null || board.rules == null) {
      skipScope(scanner);
      return;
    }
    try {
      String groupName = scanner.nextString();
      List<String> netNames = new ArrayList<>();
      long toleranceNm = 0L;
      double ratioTolerance = 0.0;
      long targetLengthNm = 0L;
      double minSelfSpacingFactor = 0.0;
      double targetDelayPs = 0.0;
      double tolerancePs = 0.0;
      double phaseFrequencyHz = 0.0;

      Object nextToken = null;
      for (; ; ) {
        Object prevToken = nextToken;
        nextToken = scanner.nextToken();
        if (nextToken == null || nextToken == CLOSED_BRACKET) {
          break;
        }
        if (prevToken == OPEN_BRACKET) {
          if (Keyword.matches(nextToken, Keyword.NETS)) {
            readStringListUntilClose(scanner, netNames);
          } else {
            String key =
                nextToken instanceof Keyword kw
                    ? kw.getName()
                    : (nextToken instanceof String s ? s : null);
            String lower = key != null ? key.toLowerCase(java.util.Locale.ROOT) : "";
            switch (lower) {
              case "tolerance",
                  "ratio_tolerance",
                  "target_length",
                  "min_self_spacing_factor",
                  "target_delay_ps",
                  "tolerance_ps",
                  "phase_frequency_hz" -> {
                Double val = Circuit.readNumberScope(scanner);
                if (val != null && Double.isFinite(val) && val > 0.0) {
                  switch (lower) {
                    case "tolerance" ->
                        toleranceNm =
                            PhysicalLengthUnits.boardToNm(
                                coordinateTransform != null
                                    ? coordinateTransform.dsnToBoard(val)
                                    : val,
                                board.communication);
                    case "ratio_tolerance" -> ratioTolerance = val;
                    case "target_length" ->
                        targetLengthNm =
                            PhysicalLengthUnits.boardToNm(
                                coordinateTransform != null
                                    ? coordinateTransform.dsnToBoard(val)
                                    : val,
                                board.communication);
                    case "min_self_spacing_factor" -> minSelfSpacingFactor = val;
                    case "target_delay_ps" -> targetDelayPs = val;
                    case "tolerance_ps" -> tolerancePs = val;
                    case "phase_frequency_hz" -> phaseFrequencyHz = val;
                    default -> {}
                  }
                }
              }
              default -> skipScope(scanner);
            }
          }
        }
      }
      if (groupName != null && !groupName.isBlank()) {
        if (board.rules.matchedLengthGroups == null) {
          board.rules.matchedLengthGroups = new app.freerouting.rules.MatchedLengthGroups();
        }
        board.rules.matchedLengthGroups.add(
            new MatchedLengthGroup(
                groupName,
                netNames,
                toleranceNm,
                ratioTolerance,
                targetLengthNm,
                minSelfSpacingFactor,
                targetDelayPs,
                tolerancePs,
                phaseFrequencyHz));
      }
    } catch (IOException e) {
      FRLogger.error("Network.readMatchedLengthGroupScope: IO error scanning file", e);
    }
  }

  /**
   * Reads a {@code (pair ...)} or {@code (diff_pair ...)} scope from a {@code .rules} file and
   * registers resolved pairs on {@code board}.
   */
  public static void readPairScopeAndRegister(
      IJFlexScanner scanner,
      BasicBoard board,
      CoordinateTransform coordinateTransform,
      boolean isDiffPairScope) {
    List<PairSpec> pairSpecs = new ArrayList<>();
    if (isDiffPairScope) {
      readDiffPairScope(scanner, pairSpecs);
    } else {
      readPairScope(scanner, pairSpecs);
    }
    if (board instanceof RoutingBoard routingBoard) {
      resolvePairSpecs(pairSpecs, routingBoard, coordinateTransform);
    }
  }

  /**
   * Reads a {@code (net <name> (circuit ...))} constraint override from a {@code .rules} file and
   * applies it to all matching subnets on {@code board}.
   */
  public static void readNetConstraintsScope(
      IJFlexScanner scanner, BasicBoard board, CoordinateTransform coordinateTransform) {
    if (board == null || board.rules == null || board.rules.nets == null) {
      skipScope(scanner);
      return;
    }
    try {
      String netName = scanner.nextString();
      Circuit.ReadScopeResult netCircuit = null;
      Object nextToken = null;
      for (; ; ) {
        Object prevToken = nextToken;
        nextToken = scanner.nextToken();
        if (nextToken == null || nextToken == CLOSED_BRACKET) {
          break;
        }
        if (prevToken == OPEN_BRACKET) {
          if (Keyword.matches(nextToken, Keyword.CIRCUIT)) {
            Circuit.ReadScopeResult parsed = Circuit.readScope(scanner);
            if (parsed != null) {
              netCircuit = parsed;
            }
          } else {
            skipScope(scanner);
          }
        }
      }
      if (netName == null || netName.isBlank() || netCircuit == null) {
        return;
      }
      Collection<app.freerouting.rules.Net> subnets = board.rules.nets.get(netName);
      if (subnets == null || subnets.isEmpty()) {
        return;
      }
      app.freerouting.rules.NetLengthConstraint lc =
          !netCircuit.lengthIsRatio
              ? app.freerouting.rules.NetLengthConstraint.fromDsn(
                  netCircuit.maxLength,
                  netCircuit.minLength,
                  coordinateTransform != null ? coordinateTransform::dsnToBoard : null)
              : null;
      app.freerouting.rules.NetMeanderConstraint mc =
          netCircuit.hasMeanderConstraint()
              ? netCircuit.toMeanderConstraint(
                  app.freerouting.rules.MeanderPatternType.SINGLE_TRACK, coordinateTransform)
              : null;
      for (app.freerouting.rules.Net sub : subnets) {
        if (lc != null && lc.isConstrained()) {
          sub.setLengthConstraint(lc);
        }
        if (mc != null && mc.hasAnyConstraint()) {
          sub.setMeanderConstraint(mc);
        }
      }
    } catch (IOException e) {
      FRLogger.error("Network.readNetConstraintsScope: IO error scanning file", e);
    }
  }

  private static void readStringListUntilClose(IJFlexScanner scanner, List<String> out)
      throws IOException {
    for (; ; ) {
      Object token = scanner.nextToken();
      if (token == null || token == CLOSED_BRACKET) {
        break;
      }
      if (token == OPEN_BRACKET) {
        skipScope(scanner);
      } else if (token instanceof String s && !s.isBlank()) {
        out.add(s);
      } else if (token instanceof Keyword kw && !kw.getName().isBlank()) {
        out.add(kw.getName());
      }
    }
  }

  public static void writeViaInfos(
      BoardRules rules, IndentFileWriter file, IdentifierType identifierType) throws IOException {
    for (int i = 0; i < rules.viaInfos.count(); i++) {
      final ViaInfo currentVia = rules.viaInfos.get(i);
      file.startScope();
      file.write("via ");
      file.newLine();
      identifierType.write(currentVia.getName(), file);
      file.write(" ");
      identifierType.write(currentVia.getPadstack().name, file);
      file.write(" ");
      identifierType.write(
          rules.clearanceMatrix.getName(currentVia.getClearanceClassIndex()), file);
      if (currentVia.attachSmdAllowed()) {
        file.write(" attach");
      }
      file.endScope();
    }
  }

  public static void writeViaRules(
      BoardRules rules, IndentFileWriter file, IdentifierType identifierType) throws IOException {
    for (ViaRule currentRule : rules.viaRules) {
      file.startScope();
      file.write("viaRule");
      file.newLine();
      identifierType.write(currentRule.name, file);
      for (int i = 0; i < currentRule.viaCount(); i++) {
        file.write(" ");
        identifierType.write(currentRule.getVia(i).getName(), file);
      }
      file.endScope();
    }
  }

  public static void writeNetClasses(WriteScopeParameter scopeParameter) throws IOException {
    for (int i = 0; i < scopeParameter.board.rules.netClasses.count(); i++) {
      writeNetClass(scopeParameter.board.rules.netClasses.get(i), scopeParameter);
    }
  }

  public static void writeNetClass(
      app.freerouting.rules.NetClass netClass, WriteScopeParameter scopeParameter)
      throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("class ");
    scopeParameter.identifierType.write(netClass.getName(), scopeParameter.file);
    final int netsPerRow = 8;
    int netCounter = 0;
    Set<String> writtenNetNames = new LinkedHashSet<>();
    for (int i = 1; i <= scopeParameter.board.rules.nets.maxNetNumber(); i++) {
      app.freerouting.rules.Net net = scopeParameter.board.rules.nets.get(i);
      if (net != null && net.getNetClass() == netClass && writtenNetNames.add(net.name)) {
        if (netCounter % netsPerRow == 0) {
          scopeParameter.file.newLine();
        } else {
          scopeParameter.file.write(" ");
        }
        scopeParameter.identifierType.write(net.name, scopeParameter.file);
        ++netCounter;
      }
    }

    // write the trace clearance class
    Rule.writeItemClearanceClass(
        scopeParameter.board.rules.clearanceMatrix.getName(netClass.getTraceClearanceClass()),
        scopeParameter.file,
        scopeParameter.identifierType);

    if (netClass.getViaRule() != null) {
      // write the via rule
      scopeParameter.file.newLine();
      scopeParameter.file.write("(via_rule ");
      scopeParameter.identifierType.write(netClass.getViaRule().name, scopeParameter.file);
      scopeParameter.file.write(")");
    }

    if (!scopeParameter.compatMode && netClass.getTuningProfileName() != null) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(tuning_profile ");
      scopeParameter.identifierType.write(netClass.getTuningProfileName(), scopeParameter.file);
      scopeParameter.file.write(")");
    }

    // write the rules, if they are different from the default rule.
    Rule.writeScope(netClass, scopeParameter);

    writeCircuit(netClass, scopeParameter);

    if (!netClass.getPullTight()) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(pull_tight off)");
    }

    if (netClass.isShoveFixed()) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(shove_fixed on)");
    }

    scopeParameter.file.endScope();
  }

  private static void writeCircuit(
      app.freerouting.rules.NetClass netClass, WriteScopeParameter scopeParameter)
      throws IOException {
    final double minTraceLength = netClass.getMinimumTraceLength();
    final double maxTraceLength = netClass.getMaximumTraceLength();
    scopeParameter.file.startScope();
    scopeParameter.file.write("circuit ");
    scopeParameter.file.newLine();
    scopeParameter.file.write("(use_layer");
    int layerCount = netClass.layerCount();
    for (int i = 0; i < layerCount; i++) {
      if (netClass.isActiveRoutingLayer(i)) {
        scopeParameter.file.write(" ");
        scopeParameter.file.write(scopeParameter.board.layerStructure.layers[i].name);
      }
    }
    scopeParameter.file.write(")");
    if (minTraceLength > 0 || maxTraceLength > 0) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(length ");
      double transformedMaxLength;
      if (maxTraceLength <= 0) {
        transformedMaxLength = -1;
      } else {
        transformedMaxLength = scopeParameter.coordinateTransform.boardToDsn(maxTraceLength);
      }
      scopeParameter.file.write(String.valueOf(transformedMaxLength));
      scopeParameter.file.write(" ");
      double transformedMinLength;
      if (minTraceLength <= 0) {
        transformedMinLength = 0;
      } else {
        transformedMinLength = scopeParameter.coordinateTransform.boardToDsn(minTraceLength);
      }
      scopeParameter.file.write(String.valueOf(transformedMinLength));
      scopeParameter.file.write(")");
    }
    if (netClass.hasMeanderConstraint()) {
      Net.writeMeanderProperties(netClass.getMeanderConstraint(), scopeParameter);
    }
    MatchedLengthGroup matchedGroup =
        scopeParameter.board.rules.matchedLengthGroups.get(netClass.getName());
    if (matchedGroup != null) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(match_net_length on");
      if (matchedGroup.toleranceNm() > 0L) {
        double tolBoard =
            PhysicalLengthUnits.nmToBoard(
                matchedGroup.toleranceNm(), scopeParameter.board.communication);
        scopeParameter.file.write(" (tolerance ");
        scopeParameter.file.write(
            String.valueOf(scopeParameter.coordinateTransform.boardToDsn(tolBoard)));
        scopeParameter.file.write(")");
      }
      if (matchedGroup.ratioTolerance() > 0.0) {
        scopeParameter.file.write(" (ratio_tolerance ");
        scopeParameter.file.write(String.valueOf(matchedGroup.ratioTolerance()));
        scopeParameter.file.write(")");
      }
      scopeParameter.file.write(")");
    }
    scopeParameter.file.endScope();
  }

  /** Creates a sequence of subnets with 2 pins from pinList. */
  private static Collection<Collection<Net.Pin>> createOrderedSubnets(Collection<Net.Pin> pinList) {
    Collection<Collection<Net.Pin>> result = new LinkedList<>();
    if (pinList.isEmpty()) {
      return result;
    }

    Iterator<Net.Pin> it = pinList.iterator();
    Net.Pin prevPin = it.next();
    while (it.hasNext()) {
      Net.Pin nextPin = it.next();
      Set<Net.Pin> currentSubnetPinList = new TreeSet<>();
      currentSubnetPinList.add(prevPin);
      currentSubnetPinList.add(nextPin);
      result.add(currentSubnetPinList);
      prevPin = nextPin;
    }
    return result;
  }

  private static boolean readNetPins(IJFlexScanner scanner, Collection<Net.Pin> pinList) {
    Object nextToken;
    String componentName;
    String pinName;
    while (!(componentName = ((SpecctraDsnStreamReader) scanner).nextString(true, '-')).isEmpty()) {

      try {
        scanner.yybegin(SpecctraDsnStreamReader.SPEC_CHAR);
        nextToken = scanner.nextToken(); // overread the hyphen
      } catch (IOException e) {
        FRLogger.error("Network.read_net_pins: IO error while scanning file", e);
        return false;
      }

      pinName = scanner.nextString(true);
      Net.Pin currentEntry = new Net.Pin(componentName, pinName);
      pinList.add(currentEntry);
    }

    try {
      nextToken = scanner.nextToken();
    } catch (IOException e) {
      FRLogger.error("Network.read_net_pins: IO error scanning file", e);
      return false;
    }
    if (nextToken == null) {
      FRLogger.warn(
          "Network.read_net_pins: unexpected end of file at '"
              + scanner.getScopeIdentifier()
              + "'");
      return false;
    }
    if (nextToken != CLOSED_BRACKET) {
      // not end of scope
      FRLogger.warn(
          "Network.read_net_pins: expected closed bracket is missing at '"
              + scanner.getScopeIdentifier()
              + "'");
    }

    return true;
  }

  public static ViaInfo readViaInfo(IJFlexScanner scanner, BasicBoard board) {
    try {
      scanner.yybegin(SpecctraDsnStreamReader.NAME);
      Object nextToken = scanner.nextToken();
      if (!(nextToken instanceof String name)) {
        FRLogger.warn(
            "Network.read_via_info: string expected at '" + scanner.getScopeIdentifier() + "'");
        return null;
      }
      scanner.yybegin(SpecctraDsnStreamReader.NAME);
      nextToken = scanner.nextToken();
      if (!(nextToken instanceof String padstackName)) {
        FRLogger.warn(
            "Network.read_via_info: string expected at '" + scanner.getScopeIdentifier() + "'");
        return null;
      }
      scanner.setScopeIdentifier(padstackName);
      Padstack viaPadstack = board.library.getViaPadstack(padstackName);
      if (viaPadstack == null) {
        viaPadstack = board.library.getViaPadstack(padstackName.replaceAll("\\.\\d+", ""));
      }
      if (viaPadstack == null) {
        // The padstack may not yet be inserted into the list of via padstacks
        viaPadstack = board.library.padstacks.get(padstackName);
        if (viaPadstack == null) {
          viaPadstack = board.library.padstacks.get(padstackName.replaceAll("\\.\\d+", ""));
        }
        if (viaPadstack == null) {
          FRLogger.warn(
              "Network.read_via_info: padstack not found at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }
        board.library.addViaPadstack(viaPadstack);
      }
      scanner.yybegin(SpecctraDsnStreamReader.NAME);
      nextToken = scanner.nextToken();
      if (!(nextToken instanceof String)) {
        FRLogger.warn(
            "Network.read_via_info: string expected at '" + scanner.getScopeIdentifier() + "'");
        return null;
      }
      int clearanceClass = board.rules.clearanceMatrix.getNo((String) nextToken);
      if (clearanceClass < 0) {
        // Clearance class not stored, because it is identical to the default clearance netClass.
        clearanceClass = BoardRules.defaultClearanceClass();
      }
      boolean attachAllowed = false;
      nextToken = scanner.nextToken();
      if (nextToken != Keyword.CLOSED_BRACKET) {
        if (nextToken != Keyword.ATTACH) {
          FRLogger.warn(
              "Network.read_via_info: Keyword.ATTACH expected at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }
        attachAllowed = true;
        nextToken = scanner.nextToken();
        if (nextToken != Keyword.CLOSED_BRACKET) {
          FRLogger.warn(
              "Network.read_via_info: closing bracket expected at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }
      }
      return new ViaInfo(name, viaPadstack, clearanceClass, attachAllowed, board.rules);
    } catch (IOException e) {
      FRLogger.error("Network.read_via_info: IO error while scanning file", e);
      return null;
    }
  }

  public static Collection<String> readViaRule(IJFlexScanner scanner, BasicBoard board) {
    try {
      Collection<String> result = new LinkedList<>();
      for (; ; ) {
        scanner.yybegin(SpecctraDsnStreamReader.NAME);
        Object nextToken = scanner.nextToken();
        if (nextToken == Keyword.CLOSED_BRACKET) {
          break;
        }
        if (!(nextToken instanceof String)) {
          FRLogger.warn(
              "Network.read_via_rule: string expected at '" + scanner.getScopeIdentifier() + "'");
          return null;
        }
        result.add((String) nextToken);
      }
      return result;
    } catch (IOException e) {
      FRLogger.error("Network.read_via_rule: IO error while scanning file", e);
      return null;
    }
  }

  private static void insertViaInfos(
      Collection<ViaInfo> viaInfos, RoutingBoard board, boolean attachAllowed) {
    if (!viaInfos.isEmpty()) {
      for (ViaInfo currentInfo : viaInfos) {
        board.rules.viaInfos.add(currentInfo);
      }
    } else {
      // No via infos found; create default via infos from the via padstacks.
      createDefaultViaInfos(board, board.rules.getDefaultNetClass(), attachAllowed);
    }
  }

  private static void createDefaultViaInfos(
      BasicBoard board, app.freerouting.rules.NetClass netClass, boolean attachAllowed) {
    int clearanceClassIndex =
        netClass.defaultItemClearanceClasses.get(DefaultItemClearanceClasses.ItemClass.VIA);
    boolean isDefaultClass = netClass == board.rules.getDefaultNetClass();
    for (int i = 0; i < board.library.viaPadstackCount(); i++) {
      Padstack currentPadstack = board.library.getViaPadstack(i);
      boolean viaAttachAllowed = attachAllowed && currentPadstack.attachAllowed;
      String viaName;
      if (isDefaultClass) {
        viaName = currentPadstack.name;
      } else {
        viaName = currentPadstack.name + DsnFile.CLASS_CLEARANCE_SEPARATOR + netClass.getName();
      }
      ViaInfo foundViaInfo =
          new ViaInfo(viaName, currentPadstack, clearanceClassIndex, viaAttachAllowed, board.rules);
      board.rules.viaInfos.add(foundViaInfo);
    }
  }

  private static void insertViaRules(Collection<Collection<String>> viaRules, BasicBoard board) {
    boolean ruleFound = false;
    for (Collection<String> currentList : viaRules) {
      if (currentList.size() < 2) {
        continue;
      }
      if (addViaRule(currentList, board)) {
        ruleFound = true;
      }
    }
    if (!ruleFound) {
      board.rules.createDefaultViaRule(board.rules.getDefaultNetClass(), "default");
    }
    for (int i = 0; i < board.rules.netClasses.count(); i++) {
      board.rules.netClasses.get(i).setViaRule(board.rules.getDefaultViaRule());
    }
  }

  /** Inserts a via rule into the board. Replaces an already existing via rule with the same */
  public static boolean addViaRule(Collection<String> nameList, BasicBoard board) {
    Iterator<String> it = nameList.iterator();
    String ruleName = it.next();
    ViaRule existingRule = board.rules.getViaRule(ruleName);
    ViaRule currentRule = new ViaRule(ruleName);
    boolean ruleOk = true;
    while (it.hasNext()) {
      final ViaInfo currentVia = board.rules.viaInfos.get(it.next());
      if (currentVia != null) {
        currentRule.appendVia(currentVia);
      } else {
        FRLogger.warn("Network.insert_via_rules: viaInfo not found");
        ruleOk = false;
      }
    }
    if (ruleOk) {
      if (existingRule != null) {
        // Replace already existing rule.
        board.rules.viaRules.remove(existingRule);
      }
      board.rules.viaRules.add(currentRule);
    }
    return ruleOk;
  }

  private static void insertNetClasses(
      Collection<NetClass> netClasses, ReadScopeParameter scopeParameter) {
    BasicBoard routingBoard = scopeParameter.boardHandling.getRoutingBoard();
    for (NetClass currentClass : netClasses) {
      insertNetClass(
          currentClass,
          scopeParameter.layerStructure,
          routingBoard,
          scopeParameter.coordinateTransform,
          scopeParameter.viaAtSmdAllowed);
    }
  }

  public static void insertNetClass(
      NetClass netClass,
      LayerStructure layerStructure,
      BasicBoard board,
      CoordinateTransform coordinateTransform,
      boolean viaAtSmdAllowed) {
    app.freerouting.rules.NetClass boardNetClass =
        KiCadNetClassNames.isKiCadDefaultNetClassName(netClass.name)
            ? board.rules.getDefaultNetClass()
            : board.rules.appendNetClass(netClass.name);
    if (netClass.traceClearanceClass != null) {
      int traceClearanceClass = board.rules.clearanceMatrix.getNo(netClass.traceClearanceClass);
      if (traceClearanceClass >= 0) {
        boardNetClass.setTraceClearanceClass(traceClearanceClass);
      } else {
        FRLogger.warn(
            "Network.insert_net_class: clearance class not found at '"
                + boardNetClass.getName()
                + "'");
      }
    }
    if (netClass.viaRule != null) {
      ViaRule viaRule = board.rules.getViaRule(netClass.viaRule);
      if (viaRule != null) {
        boardNetClass.setViaRule(viaRule);
      } else {
        FRLogger.warn(
            "Network.insert_net_class: via rule not found at '" + boardNetClass.getName() + "'");
      }
    }
    if (netClass.maxTraceLength > 0) {
      boardNetClass.setMaximumTraceLength(coordinateTransform.dsnToBoard(netClass.maxTraceLength));
    }
    if (netClass.tuningProfile != null) {
      boardNetClass.setTuningProfileName(netClass.tuningProfile);
    }
    if (netClass.minTraceLength > 0) {
      boardNetClass.setMinimumTraceLength(coordinateTransform.dsnToBoard(netClass.minTraceLength));
    }
    if (netClass.maxTraceLength > 0
        && netClass.minTraceLength > 0
        && netClass.maxTraceLength < netClass.minTraceLength) {
      boardNetClass.setMaximumTraceLength(0.0);
    }
    for (String currentNetName : netClass.netList) {
      Collection<app.freerouting.rules.Net> currentNetList = board.rules.nets.get(currentNetName);
      for (app.freerouting.rules.Net currentNet : currentNetList) {
        currentNet.setClass(boardNetClass);
      }
    }

    // read the trace width and clearance rules.

    boolean clearanceRuleFound = false;

    for (Rule currentRule : netClass.rules) {
      if (currentRule instanceof Rule.WidthRule rule1) {
        int traceHalfwidth = (int) Math.round(coordinateTransform.dsnToBoard(rule1.value / 2));
        boardNetClass.setTraceHalfWidth(traceHalfwidth);
      } else if (currentRule instanceof Rule.ClearanceRule rule) {
        addClearanceRule(board.rules, boardNetClass, rule, -1, coordinateTransform);
        clearanceRuleFound = true;
      } else if (currentRule instanceof Rule.LengthRule rule) {
        if (!rule.isRatio) {
          app.freerouting.rules.NetLengthConstraint lc =
              app.freerouting.rules.NetLengthConstraint.fromDsn(
                  rule.maxLength,
                  rule.minLength,
                  coordinateTransform != null ? coordinateTransform::dsnToBoard : null);
          if (lc.hasMax()) {
            boardNetClass.setMaximumTraceLength(lc.maxLength());
          }
          if (lc.hasMin()) {
            boardNetClass.setMinimumTraceLength(lc.minLength());
          }
        }
      } else if (currentRule instanceof Rule.MatchNetLengthRule rule) {
        registerMatchedLengthGroup(
            board,
            boardNetClass.getName(),
            netClass.netList,
            rule.enabled,
            rule.tolerance,
            rule.ratioTolerance,
            coordinateTransform);
      } else if (currentRule instanceof Rule.MeanderRule rule) {
        boardNetClass.setMeanderConstraint(
            rule.applyTo(boardNetClass.getMeanderConstraint(), coordinateTransform));
      } else {
        FRLogger.warn(
            "Network.insert_net_class: rule type not yet implemented at '"
                + boardNetClass.getName()
                + "'");
      }
    }

    // read the layer dependent rules.

    for (Rule.LayerRule currentLayerRule : netClass.layerRules) {
      for (String currentLayerName : currentLayerRule.layerNames) {
        int layerIndex = board.layerStructure.getNo(currentLayerName);
        if (layerIndex < 0) {
          FRLogger.warn(
              "Network.insert_net_class: layer not found at '" + boardNetClass.getName() + "'");
          continue;
        }
        for (Rule currentRule : currentLayerRule.rules) {
          if (currentRule instanceof Rule.WidthRule rule1) {
            int traceHalfwidth = (int) Math.round(coordinateTransform.dsnToBoard(rule1.value / 2));
            boardNetClass.setTraceHalfWidth(layerIndex, traceHalfwidth);
          } else if (currentRule instanceof Rule.ClearanceRule rule) {
            addClearanceRule(board.rules, boardNetClass, rule, layerIndex, coordinateTransform);
            clearanceRuleFound = true;
          } else {
            FRLogger.warn(
                "Network.insert_net_class: layer rule type not yet implemented at '"
                    + boardNetClass.getName()
                    + "'");
          }
        }
      }
    }

    boardNetClass.setPullTight(netClass.pullTight);
    boardNetClass.setShoveFixed(netClass.shoveFixed);
    if (netClass.circuit != null && netClass.circuit.hasMeanderConstraint()) {
      boardNetClass.setMeanderConstraint(
          netClass.circuit.toMeanderConstraint(
              app.freerouting.rules.MeanderPatternType.SINGLE_TRACK, coordinateTransform));
    }
    if (netClass.circuit != null && netClass.circuit.matchNetLength != null) {
      registerMatchedLengthGroup(
          board,
          boardNetClass.getName(),
          netClass.netList,
          netClass.circuit.matchNetLength.enabled,
          netClass.circuit.matchNetLength.tolerance,
          netClass.circuit.matchNetLength.ratioTolerance,
          coordinateTransform);
    }
    boolean viaInfosCreated = false;

    if (clearanceRuleFound && boardNetClass != board.rules.getDefaultNetClass()) {
      createDefaultViaInfos(board, boardNetClass, viaAtSmdAllowed);
      viaInfosCreated = true;
    }

    if (!netClass.useVia.isEmpty()) {
      createViaRule(netClass.useVia, boardNetClass, board, viaAtSmdAllowed);
    } else if (viaInfosCreated) {
      board.rules.createDefaultViaRule(boardNetClass, boardNetClass.getName());
    }
    if (!netClass.useLayer.isEmpty()) {
      createActiveTraceLayers(netClass.useLayer, layerStructure, boardNetClass);
    }
  }

  private static void insertClassPairs(
      Collection<NetClass.ClassClass> classClasses, ReadScopeParameter scopeParameter) {
    BasicBoard routingBoard = scopeParameter.boardHandling.getRoutingBoard();
    // Localize all participants before writing any pair. Otherwise an inherited item entry can
    // change unrelated net classes, or a later split can lose an earlier pair's clearance.
    Set<app.freerouting.rules.NetClass> preparedClasses = new LinkedHashSet<>();
    for (NetClass.ClassClass classClass : classClasses) {
      for (String name : classClass.classNames) {
        var netClass = KiCadNetClassNames.resolveNetClass(routingBoard.rules, name);
        if (netClass != null && preparedClasses.add(netClass)) {
          prepareClassPairClearances(routingBoard, netClass);
        }
      }
    }
    List<ClassPairRule> pairRules = new ArrayList<>();
    for (NetClass.ClassClass currentClassClass : classClasses) {
      List<app.freerouting.rules.NetClass> classes = new ArrayList<>();
      for (String name : currentClassClass.classNames) {
        app.freerouting.rules.NetClass netClass =
            KiCadNetClassNames.resolveNetClass(routingBoard.rules, name);
        if (netClass != null) {
          classes.add(netClass);
        } else {
          FRLogger.warn("Network.insert_class_pairs: class '" + name + "' not found");
        }
      }
      for (int i = 0; i < classes.size(); i++) {
        for (int j = i + 1; j < classes.size(); j++) {
          collectClassPairRules(
              currentClassClass, classes.get(i), classes.get(j), routingBoard, pairRules);
        }
      }
    }
    // Repeated declarations for the same pair share a scope. Apply more specific rules last,
    // retaining source order among rules of equal specificity, including overlapping class lists.
    pairRules.sort(Comparator.comparingInt(ClassPairRule::specificity));
    for (ClassPairRule rule : pairRules) {
      addMixedClearanceRule(
          routingBoard.rules.clearanceMatrix,
          rule.firstClass(),
          rule.secondClass(),
          rule.clearance(),
          rule.layerIndex(),
          scopeParameter.coordinateTransform);
    }
    // Structure creates planes before the network assigns net classes. Keep inherited plane
    // clearances aligned with the same effective entries used by pads and newly imported wiring.
    for (var plane : scopeParameter.planesWithInheritedClearance) {
      var netClass = routingBoard.rules.nets.get(plane.getNetNumber(0)).getNetClass();
      plane.changeClearanceClassIndex(netClass.defaultItemClearanceClasses.get(ItemClass.AREA));
    }
  }

  private static void prepareClassPairClearances(
      BasicBoard board, app.freerouting.rules.NetClass netClass) {
    ClearanceMatrix matrix = board.rules.clearanceMatrix;
    int oldViaClass = netClass.defaultItemClearanceClasses.get(ItemClass.VIA);
    for (ItemClass type : ItemClass.values()) {
      if (type == ItemClass.NONE) {
        continue;
      }
      int source =
          type == ItemClass.TRACE
              ? netClass.getTraceClearanceClass()
              : netClass.defaultItemClearanceClasses.get(type);
      String suffix = type == ItemClass.TRACE ? "wire" : type.name().toLowerCase(Locale.ROOT);
      int localized =
          copyPrivateClearanceClass(
              matrix, netClass.getName() + DsnFile.CLASS_CLEARANCE_SEPARATOR + suffix, source);
      netClass.defaultItemClearanceClasses.set(type, localized);
      if (type == ItemClass.TRACE) {
        netClass.setTraceClearanceClass(localized);
      }
    }

    // Selected vias can use a different clearance from the net class's default VIA entry.
    // Copy every selected source row rather than silently collapsing explicit via rules.
    ViaRule oldRule = netClass.getViaRule();
    if (oldRule == null) {
      return;
    }
    Map<Integer, Integer> viaClasses = new LinkedHashMap<>();
    viaClasses.put(oldViaClass, netClass.defaultItemClearanceClasses.get(ItemClass.VIA));
    String ruleName = netClass.getName() + "_class_class";
    while (board.rules.getViaRule(ruleName) != null) {
      ruleName += "_";
    }
    ViaRule newRule = new ViaRule(ruleName);
    for (int i = 0; i < oldRule.viaCount(); i++) {
      ViaInfo via = oldRule.getVia(i);
      int localized =
          viaClasses.computeIfAbsent(
              via.getClearanceClassIndex(),
              source ->
                  copyPrivateClearanceClass(
                      matrix,
                      netClass.getName() + DsnFile.CLASS_CLEARANCE_SEPARATOR + "via",
                      source));
      String viaName = via.getName() + "_" + ruleName;
      while (board.rules.viaInfos.nameExists(viaName)) {
        viaName += "_";
      }
      via = new ViaInfo(viaName, via.getPadstack(), localized, via.attachSmdAllowed(), board.rules);
      board.rules.viaInfos.add(via);
      newRule.appendVia(via);
    }
    board.rules.viaRules.add(newRule);
    netClass.setViaRule(newRule);
  }

  private static int copyPrivateClearanceClass(ClearanceMatrix matrix, String name, int source) {
    while (matrix.getNo(name) >= 0) {
      name += "_";
    }
    return copyClearanceClass(matrix, name, source);
  }

  private static int copyClearanceClass(ClearanceMatrix matrix, String name, int source) {
    if (!matrix.appendClass(name)) {
      return matrix.getNo(name);
    }
    int result = matrix.getNo(name);
    for (int layer = 0; layer < matrix.getLayerCount(); layer++) {
      for (int other = 1; other < result; other++) {
        int value = matrix.getValue(source, other, layer, false);
        matrix.setValue(result, other, layer, value);
        matrix.setValue(other, result, layer, value);
      }
      matrix.setValue(result, result, layer, matrix.getValue(source, source, layer, false));
    }
    return result;
  }

  private record ClassPairRule(
      app.freerouting.rules.NetClass firstClass,
      app.freerouting.rules.NetClass secondClass,
      Rule.ClearanceRule clearance,
      int layerIndex) {
    int specificity() {
      return (layerIndex < 0 ? 0 : 2) + (clearance.clearanceClassPairs.isEmpty() ? 0 : 1);
    }
  }

  private static void collectClassPairRules(
      NetClass.ClassClass classClass,
      app.freerouting.rules.NetClass firstClass,
      app.freerouting.rules.NetClass secondClass,
      BasicBoard board,
      List<ClassPairRule> rules) {
    for (Rule currentRule : classClass.rules) {
      if (currentRule instanceof Rule.ClearanceRule clearance) {
        rules.add(new ClassPairRule(firstClass, secondClass, clearance, -1));
      } else {
        FRLogger.warn("Network.insert_class_pair_info: unexpected rule");
      }
    }
    for (Rule.LayerRule layerRule : classClass.layerRules) {
      for (String layerName : layerRule.layerNames) {
        int layerIndex = board.layerStructure.getNo(layerName);
        if (layerIndex < 0) {
          FRLogger.warn("Network.insert_class_pair_info: layer not found at '" + layerName + "'");
          continue;
        }
        for (Rule currentRule : layerRule.rules) {
          if (currentRule instanceof Rule.ClearanceRule clearance) {
            rules.add(new ClassPairRule(firstClass, secondClass, clearance, layerIndex));
          } else {
            FRLogger.warn("Network.insert_class_pair_info: unexpected layer rule type");
          }
        }
      }
    }
  }

  private static Set<Integer> effectiveClearanceClasses(
      app.freerouting.rules.NetClass netClass, ItemClass type) {
    Set<Integer> result = new LinkedHashSet<>();
    if (type == null) {
      for (ItemClass item : ItemClass.values()) {
        if (item != ItemClass.NONE) {
          result.add(netClass.defaultItemClearanceClasses.get(item));
        }
      }
    } else {
      result.add(netClass.defaultItemClearanceClasses.get(type));
    }
    if ((type == null || type == ItemClass.VIA) && netClass.getViaRule() != null) {
      for (int i = 0; i < netClass.getViaRule().viaCount(); i++) {
        result.add(netClass.getViaRule().getVia(i).getClearanceClassIndex());
      }
    }
    return result;
  }

  private static Set<Integer> mixedClearanceClasses(
      ClearanceMatrix matrix, app.freerouting.rules.NetClass netClass, String itemName) {
    ItemClass type =
        switch (itemName) {
          case "wire" -> ItemClass.TRACE;
          case "smd" -> ItemClass.SMD;
          case "pin" -> ItemClass.PIN;
          case "via" -> ItemClass.VIA;
          case "area" -> ItemClass.AREA;
          default -> null;
        };
    return type == null
        ? Set.of(getClearanceClass(matrix, netClass, itemName))
        : effectiveClearanceClasses(netClass, type);
  }

  private static void setMixedClearance(
      ClearanceMatrix matrix,
      Set<Integer> firstClasses,
      Set<Integer> secondClasses,
      int layer,
      int value) {
    for (int first : firstClasses) {
      for (int second : secondClasses) {
        if (layer < 0) {
          matrix.setValue(first, second, value);
          matrix.setValue(second, first, value);
        } else {
          matrix.setValue(first, second, layer, value);
          matrix.setValue(second, first, layer, value);
        }
      }
    }
  }

  private static void addMixedClearanceRule(
      ClearanceMatrix clearanceMatrix,
      app.freerouting.rules.NetClass firstClass,
      app.freerouting.rules.NetClass secondClass,
      Rule.ClearanceRule clearanceRule,
      int layerIndex,
      CoordinateTransform coordinateTransform) {
    int currentClearance = (int) Math.round(coordinateTransform.dsnToBoard(clearanceRule.value));
    if (clearanceRule.clearanceClassPairs.isEmpty()) {
      setMixedClearance(
          clearanceMatrix,
          effectiveClearanceClasses(firstClass, null),
          effectiveClearanceClasses(secondClass, null),
          layerIndex,
          currentClearance);
      return;
    }
    for (String pairName : clearanceRule.clearanceClassPairs) {
      String[] pair = pairName.split("_");
      if (pair.length != 2) {
        continue;
      }
      setMixedClearance(
          clearanceMatrix,
          mixedClearanceClasses(clearanceMatrix, firstClass, pair[0]),
          mixedClearanceClasses(clearanceMatrix, secondClass, pair[1]),
          layerIndex,
          currentClearance);
      setMixedClearance(
          clearanceMatrix,
          mixedClearanceClasses(clearanceMatrix, secondClass, pair[0]),
          mixedClearanceClasses(clearanceMatrix, firstClass, pair[1]),
          layerIndex,
          currentClearance);
    }
  }

  private static void createDefaultClearanceClasses(
      app.freerouting.rules.NetClass netClass, ClearanceMatrix clearanceMatrix) {
    for (String itemClassName : NON_WIRE_ITEM_CLASS_NAMES) {
      getClearanceClass(clearanceMatrix, netClass, itemClassName);
    }
  }

  private static void createViaRule(
      Collection<String> useVia,
      app.freerouting.rules.NetClass netClass,
      BasicBoard board,
      boolean attachAllowed) {
    ViaRule newViaRule = new ViaRule(netClass.getName());
    int defaultViaClClass =
        netClass.defaultItemClearanceClasses.get(DefaultItemClearanceClasses.ItemClass.VIA);
    for (String currentViaName : useVia) {
      String cleanedViaName =
          currentViaName != null ? currentViaName.replaceAll("\\.\\d+", "") : null;
      for (int i = 0; i < board.rules.viaInfos.count(); i++) {
        ViaInfo currentViaInfo = board.rules.viaInfos.get(i);
        if (currentViaInfo.getClearanceClassIndex() == defaultViaClClass) {
          if (currentViaInfo.getPadstack().name.equals(currentViaName)
              || (cleanedViaName != null
                  && currentViaInfo.getPadstack().name.equals(cleanedViaName))) {
            newViaRule.appendVia(currentViaInfo);
          }
        }
      }
    }
    board.rules.viaRules.add(newViaRule);
    netClass.setViaRule(newViaRule);
  }

  private static void createActiveTraceLayers(
      Collection<String> useLayer,
      LayerStructure layerStructure,
      app.freerouting.rules.NetClass netClass) {
    for (int i = 0; i < layerStructure.layers.length; i++) {
      netClass.setActiveRoutingLayer(i, false);
    }
    for (String curLayerName : useLayer) {
      int currentNo = layerStructure.getNo(curLayerName);
      netClass.setActiveRoutingLayer(currentNo, true);
    }
    // currently all inactive layers have tracewidth 0.
    for (int i = 0; i < layerStructure.layers.length; i++) {
      if (!netClass.isActiveRoutingLayer(i)) {
        netClass.setTraceHalfWidth(i, 0);
      }
    }
  }

  private static void addClearanceRule(
      BoardRules rules,
      app.freerouting.rules.NetClass netClass,
      Rule.ClearanceRule rule,
      int layerIndex,
      CoordinateTransform coordinateTransform) {
    ClearanceMatrix clearanceMatrix = rules.clearanceMatrix;
    int currentClearance = (int) Math.round(coordinateTransform.dsnToBoard(rule.value));
    final String className = netClass.getName();
    int classNo = clearanceMatrix.getNo(className);
    boolean isNewClass = classNo < 0;
    if (isNewClass) {
      // class not yet existing, create a new class
      clearanceMatrix.appendClass(className);
      classNo = clearanceMatrix.getNo(className);
      netClass.defaultItemClearanceClasses.setAll(classNo);
    }
    netClass.setTraceClearanceClass(classNo);
    if (rule.clearanceClassPairs.isEmpty()) {
      if (layerIndex < 0) {
        clearanceMatrix.setValue(classNo, classNo, currentClearance);
      } else {
        clearanceMatrix.setValue(classNo, classNo, layerIndex, currentClearance);
      }
      // Against the clearance class of another net class, the larger of the two net class
      // clearances applies, as in KiCad. Against any other class, the new class gets the maximum
      // of its own effective clearance and the default value that appendClass copied in.
      Set<Integer> netClassClearanceClasses = new LinkedHashSet<>();
      for (int i = 0; i < rules.netClasses.count(); i++) {
        netClassClearanceClasses.add(rules.netClasses.get(i).getTraceClearanceClass());
      }
      int startLayer = (layerIndex < 0 || isNewClass) ? 0 : layerIndex;
      int endLayer =
          (layerIndex < 0 || isNewClass) ? clearanceMatrix.getLayerCount() : layerIndex + 1;
      for (int i = 1; i < clearanceMatrix.getClassCount(); i++) {
        if (i == classNo) {
          continue;
        }
        boolean otherNetClass = netClassClearanceClasses.contains(i);
        if (!otherNetClass && !isNewClass) {
          continue;
        }
        for (int j = startLayer; j < endLayer; j++) {
          int ownValue = clearanceMatrix.getValue(classNo, classNo, j, false);
          int otherValue =
              otherNetClass
                  ? clearanceMatrix.getValue(i, i, j, false)
                  : clearanceMatrix.getValue(classNo, i, j, false);
          int currentValue = Math.max(otherValue, ownValue);
          clearanceMatrix.setValue(classNo, i, j, currentValue);
          clearanceMatrix.setValue(i, classNo, j, currentValue);
        }
      }
      return;
    }
    if (Structure.containsWireClearancePair(rule.clearanceClassPairs)) {
      createDefaultClearanceClasses(netClass, clearanceMatrix);
    }
    for (String currentString : rule.clearanceClassPairs) {
      String[] currentPair = currentString.split("_");
      if (currentPair.length != 2) {
        continue;
      }

      int firstClassNo = getClearanceClass(clearanceMatrix, netClass, currentPair[0]);
      int secondClassNo = getClearanceClass(clearanceMatrix, netClass, currentPair[1]);

      if (layerIndex < 0) {
        clearanceMatrix.setValue(firstClassNo, secondClassNo, currentClearance);
        clearanceMatrix.setValue(secondClassNo, firstClassNo, currentClearance);
      } else {
        clearanceMatrix.setValue(firstClassNo, secondClassNo, layerIndex, currentClearance);
        clearanceMatrix.setValue(secondClassNo, firstClassNo, layerIndex, currentClearance);
      }
    }
  }

  /**
   * Gets the number of the clearance class with name combined of netClassName and itemClassName.
   * Creates a new class, if that class is not yet existing.
   */
  private static int getClearanceClass(
      ClearanceMatrix clearanceMatrix,
      app.freerouting.rules.NetClass netClass,
      String itemClassName) {
    if ("wire".equals(itemClassName)) {
      return netClass.getTraceClearanceClass();
    }
    ItemClass itemClass =
        switch (itemClassName) {
          case "via" -> ItemClass.VIA;
          case "pin" -> ItemClass.PIN;
          case "smd" -> ItemClass.SMD;
          case "area" -> ItemClass.AREA;
          default -> null;
        };
    String name = netClass.getName() + DsnFile.CLASS_CLEARANCE_SEPARATOR + itemClassName;
    int source =
        itemClass == null
            ? netClass.getTraceClearanceClass()
            : netClass.defaultItemClearanceClasses.get(itemClass);
    int result = copyClearanceClass(clearanceMatrix, name, source);
    if (itemClass != null) {
      netClass.defaultItemClearanceClasses.set(itemClass, result);
    }
    return result;
  }

  private static void insertComponents(ReadScopeParameter scopeParameter) {
    record PlacedComponent(String libraryName, ComponentPlacement.ComponentLocation location) {}

    List<PlacedComponent> components = new ArrayList<>();
    for (ComponentPlacement nextLibComponent : scopeParameter.placementList) {
      for (ComponentPlacement.ComponentLocation nextComponent : nextLibComponent.locations) {
        components.add(new PlacedComponent(nextLibComponent.libName, nextComponent));
      }
    }
    // Allocation order determines item IDs and connected-set representatives before routing.
    // Stable sorting preserves the existing first-match behavior of duplicate reference names.
    if (scopeParameter.canonicalPlacementOrder) {
      components.sort(
          Comparator.comparing(
              component -> component.location().name,
              Comparator.nullsLast(Comparator.naturalOrder())));
    }
    for (PlacedComponent component : components) {
      insertComponent(component.location(), component.libraryName(), scopeParameter);
    }
  }

  /**
   * Create the part library on the board. Can be called after the components are inserted. Returns
   * false, if an error occurred.
   */
  private static boolean insertLogicalParts(ReadScopeParameter scopeParameter) {
    BasicBoard routingBoard = scopeParameter.boardHandling.getRoutingBoard();
    for (PartLibrary.LogicalPart nextPart : scopeParameter.logicalParts) {
      Package libPackage =
          searchLibPackage(nextPart.name, scopeParameter.logicalPartMappings, routingBoard);
      if (libPackage == null) {
        return false;
      }
      LogicalPart.PartPin[] boardPartPins = new LogicalPart.PartPin[nextPart.partPins.size()];
      int currentIndex = 0;
      for (PartLibrary.PartPin currentPartPin : nextPart.partPins) {
        int pinIndex = libPackage.getPinIndex(currentPartPin.pinName);
        if (pinIndex < 0) {
          FRLogger.warn(
              "Network.insert_logical_parts: package pin not found at '"
                  + currentPartPin.pinName
                  + "'");
          return false;
        }
        boardPartPins[currentIndex] =
            new LogicalPart.PartPin(
                pinIndex,
                currentPartPin.pinName,
                currentPartPin.gateName,
                currentPartPin.gateSwapCode,
                currentPartPin.gatePinName,
                currentPartPin.gatePinSwapCode);
        ++currentIndex;
      }
      routingBoard.library.logicalParts.add(nextPart.name, boardPartPins);
    }

    for (PartLibrary.LogicalPartMapping nextMapping : scopeParameter.logicalPartMappings) {
      LogicalPart currentLogicalPart = routingBoard.library.logicalParts.get(nextMapping.name);
      {
        if (currentLogicalPart == null) {
          FRLogger.warn(
              "Network.insert_logical_parts: logical part not found at '" + nextMapping.name + "'");
        }
      }
      for (String currentCmpName : nextMapping.components) {
        app.freerouting.board.model.structure.Component currentComponent =
            routingBoard.components.get(currentCmpName);
        if (currentComponent != null) {
          currentComponent.setLogicalPart(currentLogicalPart);
        } else {
          FRLogger.warn(
              "Network.insert_logical_parts: board component not found at '"
                  + currentCmpName
                  + "'");
        }
      }
    }
    return true;
  }

  /**
   * Calculates the library package belonging to the logical part with name partName. Returns null,
   * if the package was not found.
   */
  private static Package searchLibPackage(
      String partName,
      Collection<PartLibrary.LogicalPartMapping> logicalPartMappings,
      BasicBoard board) {
    for (PartLibrary.LogicalPartMapping currentMapping : logicalPartMappings) {
      if (currentMapping.name.equals(partName)) {
        if (currentMapping.components.isEmpty()) {
          FRLogger.warn("Network.search_lib_package: component list empty at '" + partName + "'");
          return null;
        }
        String componentName = currentMapping.components.getFirst();
        if (componentName == null) {
          FRLogger.warn("Network.search_lib_package: component list empty at '" + partName + "'");
          return null;
        }
        app.freerouting.board.model.structure.Component currentComponent =
            board.components.get(componentName);
        if (currentComponent == null) {
          FRLogger.warn(
              "Network.search_lib_package: component not found at '" + componentName + "'");
          return null;
        }
        return currentComponent.getPackage();
      }
    }
    FRLogger.warn("Network.search_lib_package: library package '" + partName + "' not found");
    return null;
  }

  /** Inserts all board components belonging to the input library component. */
  private static void insertComponent(
      ComponentPlacement.ComponentLocation location,
      String libKey,
      ReadScopeParameter scopeParameter) {
    RoutingBoard routingBoard = scopeParameter.boardHandling.getRoutingBoard();
    Package currentFrontPackage = routingBoard.library.packages.get(libKey, true);
    Package currentBackPackage = routingBoard.library.packages.get(libKey, false);
    if (currentFrontPackage == null || currentBackPackage == null) {
      FRLogger.warn(
          "Network.insert_component: component package not found at '"
              + scopeParameter.scanner.getScopeIdentifier()
              + "'");
      return;
    }

    FloatPoint exactLocation;
    if (location.coor != null) {
      exactLocation = scopeParameter.coordinateTransform.dsnToBoard(location.coor);
    } else {
      exactLocation = null;
    }
    double rotationInDegree = location.rotation;

    app.freerouting.board.model.structure.Component newComponent =
        routingBoard.components.addPrecise(
            location.name,
            exactLocation,
            rotationInDegree,
            location.isFront,
            currentFrontPackage,
            currentBackPackage,
            location.positionFixed,
            location.partNumber);

    if (!newComponent.isPlaced()) {
      return; // component is not yet placed.
    }
    Vector componentTranslation = newComponent.getLocation().differenceBy(Point.ZERO);
    FixedState fixedState;
    if (location.positionFixed) {
      fixedState = FixedState.SYSTEM_FIXED;
    } else {
      fixedState = FixedState.UNFIXED;
    }
    Package currentPackage = newComponent.getPackage();
    for (int i = 0; i < currentPackage.pinCount(); i++) {
      Package.Pin currentPin = currentPackage.getPin(i);
      Padstack currentPadstack = routingBoard.library.padstacks.get(currentPin.padstackId);
      if (currentPadstack == null) {
        FRLogger.warn(
            "Network.insert_component: pin padstack not found at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        return;
      }
      Collection<Net> pinNets = scopeParameter.netlist.getNets(location.name, currentPin.name);
      Collection<Integer> pinNetNumbers = new LinkedList<>();
      for (Net currentPinNet : pinNets) {
        app.freerouting.rules.Net currentBoardNet =
            routingBoard.rules.nets.get(currentPinNet.id.name, currentPinNet.id.subnetNumber);
        if (currentBoardNet == null) {
          FRLogger.warn(
              "Network.insert_component: board net not found at '"
                  + scopeParameter.scanner.getScopeIdentifier()
                  + "'");
        } else {
          pinNetNumbers.add(currentBoardNet.netNumber);
        }
      }
      int[] netNumberArray = new int[pinNetNumbers.size()];
      int netIndex = 0;
      for (Integer currentNetNumber : pinNetNumbers) {
        netNumberArray[netIndex] = currentNetNumber;
        ++netIndex;
      }
      app.freerouting.rules.NetClass netClass;
      app.freerouting.rules.Net boardNet;
      if (netNumberArray.length > 0) {
        boardNet = routingBoard.rules.nets.get(netNumberArray[0]);
      } else {
        boardNet = null;
      }
      if (boardNet != null) {
        netClass = boardNet.getNetClass();
      } else {
        netClass = routingBoard.rules.getDefaultNetClass();
      }
      int clearanceClass = -1;
      ComponentPlacement.ItemClearanceInfo pinInfo = location.pin_infos.get(currentPin.name);
      if (pinInfo != null) {
        clearanceClass = routingBoard.rules.clearanceMatrix.getNo(pinInfo.clearanceClass);
      }
      if (clearanceClass < 0) {
        if (currentPadstack.fromLayer() == currentPadstack.toLayer()) {
          clearanceClass =
              netClass.defaultItemClearanceClasses.get(DefaultItemClearanceClasses.ItemClass.SMD);
        } else {
          clearanceClass =
              netClass.defaultItemClearanceClasses.get(DefaultItemClearanceClasses.ItemClass.PIN);
        }
      }
      Pin newPin =
          routingBoard.insertPin(newComponent.id, i, netNumberArray, clearanceClass, fixedState);
      if (currentPadstack.hasAuxiliaryShapes()) {
        for (int padLayer = 0; padLayer < currentPadstack.boardLayerCount(); padLayer++) {
          ConvexShape[] auxShapes = currentPadstack.getAuxiliaryShapes(padLayer);
          if (auxShapes == null || auxShapes.length == 0) {
            continue;
          }
          int boardLayer;
          if (newComponent.placedOnFront() || currentPadstack.placedAbsolute) {
            boardLayer = padLayer;
          } else {
            boardLayer = currentPadstack.boardLayerCount() - padLayer - 1;
          }
          if (boardLayer < 0 || boardLayer >= routingBoard.getLayerCount()) {
            continue;
          }
          for (ConvexShape aux : auxShapes) {
            Shape transformedAux = newPin.transformToBoard(aux);
            Area auxArea = null;
            if (transformedAux instanceof PolylineShape polyShape) {
              auxArea = new PolylineArea(polyShape, new PolylineShape[0]);
            } else if (transformedAux != null) {
              auxArea = transformedAux;
            }
            if (auxArea != null && !auxArea.isEmpty()) {
              routingBoard.insertObstacle(
                  auxArea,
                  boardLayer,
                  netNumberArray,
                  clearanceClass,
                  newComponent.id,
                  currentPin.name + "_aux",
                  fixedState);
            }
          }
        }
      }
    }

    // insert the keepouts belonging to the package (k = 1 for via keepouts)
    for (int k = 0; k <= 2; k++) {
      Package.Keepout[] keepouts;
      Map<String, ComponentPlacement.ItemClearanceInfo> currentKeepoutInfos;
      if (k == 0) {
        keepouts = currentPackage.keepouts;
        currentKeepoutInfos = location.keepout_infos;
      } else if (k == 1) {
        keepouts = currentPackage.viaKeepouts;
        currentKeepoutInfos = location.via_keepout_infos;
      } else {
        keepouts = currentPackage.placeKeepoutArr;
        currentKeepoutInfos = location.place_keepout_infos;
      }
      for (int i = 0; i < keepouts.length; i++) {
        Package.Keepout currentKeepout = keepouts[i];
        int layer = currentKeepout.layer;
        if (layer >= routingBoard.getLayerCount()) {
          FRLogger.warn(
              "Network.insert_component: keepout layer is to big at '"
                  + scopeParameter.scanner.getScopeIdentifier()
                  + "'");
          continue;
        }
        if (layer >= 0 && !location.isFront) {
          layer = routingBoard.getLayerCount() - currentKeepout.layer - 1;
        }
        int clearanceClass =
            routingBoard
                .rules
                .getDefaultNetClass()
                .defaultItemClearanceClasses
                .get(DefaultItemClearanceClasses.ItemClass.AREA);
        ComponentPlacement.ItemClearanceInfo keepoutInfo =
            currentKeepoutInfos.get(currentKeepout.name);
        if (keepoutInfo != null) {
          int currentClearanceClass =
              routingBoard.rules.clearanceMatrix.getNo(keepoutInfo.clearanceClass);
          if (currentClearanceClass > 0) {
            clearanceClass = currentClearanceClass;
          }
        }
        if (layer >= 0) {
          if (k == 0) {
            routingBoard.insertObstacle(
                currentKeepout.area,
                layer,
                componentTranslation,
                rotationInDegree,
                !location.isFront,
                clearanceClass,
                newComponent.id,
                currentKeepout.name,
                fixedState);
          } else if (k == 1) {
            routingBoard.insertViaObstacle(
                currentKeepout.area,
                layer,
                componentTranslation,
                rotationInDegree,
                !location.isFront,
                clearanceClass,
                newComponent.id,
                currentKeepout.name,
                fixedState);
          } else {
            routingBoard.insertComponentObstacle(
                currentKeepout.area,
                layer,
                componentTranslation,
                rotationInDegree,
                !location.isFront,
                clearanceClass,
                newComponent.id,
                currentKeepout.name,
                fixedState);
          }
        } else {
          // insert the obstacle on all signal layers
          for (int j = 0; j < routingBoard.layerStructure.layers.length; j++) {
            if (routingBoard.layerStructure.layers[j].isSignal) {
              if (k == 0) {
                routingBoard.insertObstacle(
                    currentKeepout.area,
                    j,
                    componentTranslation,
                    rotationInDegree,
                    !location.isFront,
                    clearanceClass,
                    newComponent.id,
                    currentKeepout.name,
                    fixedState);
              } else if (k == 1) {
                routingBoard.insertViaObstacle(
                    currentKeepout.area,
                    j,
                    componentTranslation,
                    rotationInDegree,
                    !location.isFront,
                    clearanceClass,
                    newComponent.id,
                    currentKeepout.name,
                    fixedState);
              } else {
                routingBoard.insertComponentObstacle(
                    currentKeepout.area,
                    j,
                    componentTranslation,
                    rotationInDegree,
                    !location.isFront,
                    clearanceClass,
                    newComponent.id,
                    currentKeepout.name,
                    fixedState);
              }
            }
          }
        }
      }
    }
    // insert the outline as component keepout
    int courtyardIdx = -1;
    if (currentPackage.outline != null && currentPackage.outline.length > 1) {
      double maxArea = -1;
      for (int i = 0; i < currentPackage.outline.length; i++) {
        if (currentPackage.outline[i] != null && currentPackage.outline[i].boundingBox() != null) {
          double area = currentPackage.outline[i].boundingBox().area();
          if (area > maxArea) {
            maxArea = area;
            courtyardIdx = i;
          }
        }
      }
    }
    if (currentPackage.outline != null) {
      for (int i = 0; i < currentPackage.outline.length; i++) {
        boolean isCourtyard = i == courtyardIdx;
        if (currentPackage.outlineWidths != null && i < currentPackage.outlineWidths.length) {
          if (currentPackage.outlineWidths[i] == 0.0) {
            isCourtyard = true;
          }
        }
        boolean isFabrication = false;
        if (!isCourtyard
            && currentPackage.outlineWidths != null
            && i < currentPackage.outlineWidths.length) {
          if (currentPackage.outlineWidths[i] <= 110.0) {
            isFabrication = true;
          }
        }
        boolean isClosed = false;
        if (currentPackage.outlineIsClosed != null && i < currentPackage.outlineIsClosed.length) {
          isClosed = currentPackage.outlineIsClosed[i];
        }
        routingBoard.insertComponentOutline(
            currentPackage.outline[i],
            location.isFront,
            componentTranslation,
            rotationInDegree,
            newComponent.id,
            isCourtyard,
            isFabrication,
            isClosed,
            fixedState);
      }
    }
  }

  private record PairSpec(
      String baseName,
      String netPatternA,
      String netPatternB,
      Double gapDsn,
      Double maxSkewDsn,
      Double maxUncoupledDsn,
      Double maxSkewPs) {}

  private record RatioLengthSpec(app.freerouting.rules.Net net, double maxRatio, double minRatio) {}

  private static void registerMatchedLengthGroup(
      BasicBoard board,
      String groupName,
      Collection<String> netNames,
      boolean enabled,
      Double toleranceDsn,
      Double ratioTolerance,
      CoordinateTransform coordinateTransform) {
    if (board == null || board.rules == null || groupName == null || groupName.isBlank()) {
      return;
    }
    if (!enabled) {
      board.rules.matchedLengthGroups.remove(groupName);
      return;
    }
    long tolNm = 0L;
    if (toleranceDsn != null && toleranceDsn > 0.0) {
      double tolBoard =
          coordinateTransform != null ? coordinateTransform.dsnToBoard(toleranceDsn) : toleranceDsn;
      tolNm = PhysicalLengthUnits.boardToNm(tolBoard, board.communication);
    }
    double ratio = (ratioTolerance != null && ratioTolerance > 0.0) ? ratioTolerance : 0.0;
    if (tolNm <= 0L && ratio <= 0.0) {
      // Specctra v10 default match_net_length tolerance is 1 inch (25.4 mm).
      tolNm = 25_400_000L;
    }
    List<String> names = (netNames != null) ? List.copyOf(netNames) : List.of();
    board.rules.matchedLengthGroups.add(
        new MatchedLengthGroup(groupName, names, tolNm, ratio, 0L, 3.0));
  }

  @Override
  public boolean readScope(ReadScopeParameter scopeParameter) {
    Collection<NetClass> classes = new LinkedList<>();
    Collection<NetClass.ClassClass> classClassList = new LinkedList<>();
    Collection<ViaInfo> viaInfos = new LinkedList<>();
    Collection<Collection<String>> viaRules = new LinkedList<>();
    List<PairSpec> pairSpecs = new ArrayList<>();
    List<RatioLengthSpec> ratioLengthSpecs = new ArrayList<>();
    Object nextToken = null;
    for (; ; ) {
      Object prevToken = nextToken;
      try {
        nextToken = scopeParameter.scanner.nextToken();
      } catch (IOException e) {
        FRLogger.error("Network.read_scope: IO error scanning file", e);
        return false;
      }
      if (nextToken == null) {
        FRLogger.warn(
            "Network.read_scope: unexpected end of file at '"
                + scopeParameter.scanner.getScopeIdentifier()
                + "'");
        return false;
      }
      if (nextToken == CLOSED_BRACKET) {
        // end of scope
        break;
      }
      if (prevToken == OPEN_BRACKET) {
        if (nextToken == Keyword.NET) {
          readNetScope(
              scopeParameter.scanner,
              scopeParameter.netlist,
              scopeParameter.boardHandling.getRoutingBoard(),
              scopeParameter.coordinateTransform,
              scopeParameter.layerStructure,
              ratioLengthSpecs);
        } else if (Keyword.matches(nextToken, Keyword.PAIR)) {
          readPairScope(scopeParameter.scanner, pairSpecs);
        } else if (Keyword.matches(nextToken, Keyword.DIFF_PAIR)) {
          readDiffPairScope(scopeParameter.scanner, pairSpecs);
        } else if (nextToken == Keyword.VIA) {
          ViaInfo currentViaInfo =
              readViaInfo(scopeParameter.scanner, scopeParameter.boardHandling.getRoutingBoard());
          if (currentViaInfo == null) {
            return false;
          }
          viaInfos.add(currentViaInfo);
        } else if (nextToken == Keyword.VIA_RULE) {
          Collection<String> currentViaRule =
              readViaRule(scopeParameter.scanner, scopeParameter.boardHandling.getRoutingBoard());
          if (currentViaRule == null) {
            return false;
          }
          viaRules.add(currentViaRule);
        } else if (nextToken == Keyword.CLASS) {
          NetClass currentClass = NetClass.readScope(scopeParameter.scanner);
          if (currentClass == null) {
            return false;
          }
          classes.add(currentClass);
        } else if (nextToken == Keyword.CLASS_CLASS) {
          NetClass.ClassClass currentClassClass =
              NetClass.readClassClassScope(scopeParameter.scanner);
          if (currentClassClass == null) {
            return false;
          }
          classClassList.add(currentClassClass);
        } else if (Keyword.matches(nextToken, Keyword.TUNING_PROFILE)) {
          app.freerouting.rules.TuningProfile profile =
              TuningProfileParser.readScope(
                  scopeParameter.scanner, scopeParameter.coordinateTransform);
          if (profile != null) {
            scopeParameter.boardHandling.getRoutingBoard().rules.tuningProfiles.add(profile);
          }
        } else if (Keyword.matches(nextToken, Keyword.TUNING_PROFILES)) {
          List<app.freerouting.rules.TuningProfile> profileList =
              TuningProfileParser.readMultipleProfilesScope(
                  scopeParameter.scanner, scopeParameter.coordinateTransform);
          for (app.freerouting.rules.TuningProfile profile : profileList) {
            scopeParameter.boardHandling.getRoutingBoard().rules.tuningProfiles.add(profile);
          }
        } else if (Keyword.matches(nextToken, Keyword.MATCHED_LENGTH_GROUP)) {
          readMatchedLengthGroupScope(
              scopeParameter.scanner,
              scopeParameter.boardHandling.getRoutingBoard(),
              scopeParameter.coordinateTransform);
        } else {
          skipScope(scopeParameter.scanner);
        }
      }
    }

    // Add any vias defined in the Netclasses to the list of vias to be instantiated
    for (NetClass n : classes) {
      if (scopeParameter.viaPadstackNames != null) {
        scopeParameter.viaPadstackNames.addAll(n.useVia);
      } else {
        scopeParameter.viaPadstackNames = new ArrayList<>(n.useVia);
      }
    }

    RoutingBoard board = scopeParameter.boardHandling.getRoutingBoard();

    // Set the via padstacks after network parsing, so that named vias from both structure and
    // network DSN sections are properly instantiated .
    if (scopeParameter.viaPadstackNames != null) {
      Padstack[] viaPadstacks = new Padstack[scopeParameter.viaPadstackNames.size()];
      Iterator<String> it = scopeParameter.viaPadstackNames.iterator();
      int foundPadstackCount = 0;
      for (int i = 0; i < viaPadstacks.length; i++) {
        String currentPadstackName = it.next();
        Padstack currentPadstack = board.library.padstacks.get(currentPadstackName);
        if (currentPadstack == null && currentPadstackName != null) {
          currentPadstack =
              board.library.padstacks.get(currentPadstackName.replaceAll("\\.\\d+", ""));
        }
        if (currentPadstack != null) {
          viaPadstacks[foundPadstackCount] = currentPadstack;
          ++foundPadstackCount;
        } else {
          FRLogger.warn(
              "Library.read_scope: via padstack with name '"
                  + currentPadstackName
                  + " not found at '"
                  + scopeParameter.scanner.getScopeIdentifier()
                  + "'");
        }
      }
      if (foundPadstackCount != viaPadstacks.length) {
        // Some via padstacks were not found in the padstacks scope of the dsn-file.
        Padstack[] correctedPadstacks = new Padstack[foundPadstackCount];
        System.arraycopy(viaPadstacks, 0, correctedPadstacks, 0, foundPadstackCount);
        viaPadstacks = correctedPadstacks;
      }
      board.library.setViaPadstacks(viaPadstacks);
    }

    insertViaInfos(
        viaInfos, scopeParameter.boardHandling.getRoutingBoard(), scopeParameter.viaAtSmdAllowed);
    insertViaRules(viaRules, scopeParameter.boardHandling.getRoutingBoard());
    insertNetClasses(classes, scopeParameter);
    insertClassPairs(classClassList, scopeParameter);
    insertComponents(scopeParameter);
    insertLogicalParts(scopeParameter);
    resolveRatioLengthSpecs(ratioLengthSpecs);
    resolvePairSpecs(pairSpecs, board, scopeParameter.coordinateTransform);
    // The outline was cut before the net classes existed; a narrower class needs finer slices.
    BoardOutline outline = scopeParameter.boardHandling.getRoutingBoard().getOutline();
    if (outline != null) {
      outline.updateSlicesToTraceWidths();
    }
    return true;
  }

  private static void readPairScope(IJFlexScanner scanner, List<PairSpec> pairSpecs) {
    try {
      Object nextToken = null;
      for (; ; ) {
        Object prevToken = nextToken;
        nextToken = scanner.nextToken();
        if (nextToken == null || nextToken == CLOSED_BRACKET) {
          break;
        }
        if (prevToken == OPEN_BRACKET) {
          if (Keyword.matches(nextToken, Keyword.NETS)) {
            PairSpec spec = readNetPairDescriptor(scanner, null);
            if (spec != null) {
              pairSpecs.add(spec);
            }
          } else {
            skipScope(scanner);
          }
        }
      }
    } catch (IOException e) {
      FRLogger.error("Network.readPairScope: IO error scanning file", e);
    }
  }

  private static void readDiffPairScope(IJFlexScanner scanner, List<PairSpec> pairSpecs) {
    try {
      String baseName = null;
      String netA = null;
      String netB = null;
      Double gap = null;
      Double maxSkew = null;
      Double maxUncoupled = null;
      Double maxSkewPs = null;
      Object nextToken = null;
      for (; ; ) {
        Object prevToken = nextToken;
        nextToken = scanner.nextToken();
        if (nextToken == null || nextToken == CLOSED_BRACKET) {
          break;
        }
        if (prevToken == OPEN_BRACKET) {
          if (Keyword.matches(nextToken, Keyword.NETS)) {
            PairSpec spec = readNetPairDescriptor(scanner, baseName);
            if (spec != null) {
              netA = spec.netPatternA();
              netB = spec.netPatternB();
              if (spec.gapDsn() != null) {
                gap = spec.gapDsn();
              }
              if (spec.maxSkewDsn() != null) {
                maxSkew = spec.maxSkewDsn();
              }
              if (spec.maxUncoupledDsn() != null) {
                maxUncoupled = spec.maxUncoupledDsn();
              }
              if (spec.maxSkewPs() != null) {
                maxSkewPs = spec.maxSkewPs();
              }
            }
          } else if (Keyword.matches(nextToken, Keyword.GAP)) {
            gap = Circuit.readNumberScope(scanner);
          } else if (Keyword.matches(nextToken, Keyword.MAX_SKEW)
              || Keyword.matches(nextToken, Keyword.DIFF_PAIR_SKEW)) {
            maxSkew = Circuit.readNumberScope(scanner);
          } else if (Keyword.matches(nextToken, Keyword.MAX_UNCOUPLED_LENGTH)) {
            maxUncoupled = Circuit.readNumberScope(scanner);
          } else if (Keyword.matches(nextToken, Keyword.MAX_SKEW_PS)) {
            maxSkewPs = Circuit.readNumberScope(scanner);
          } else {
            skipScope(scanner);
          }
        } else if (nextToken instanceof String str && baseName == null) {
          baseName = str;
        }
      }
      if (netA != null && netB != null) {
        pairSpecs.add(new PairSpec(baseName, netA, netB, gap, maxSkew, maxUncoupled, maxSkewPs));
      }
    } catch (IOException e) {
      FRLogger.error("Network.readDiffPairScope: IO error scanning file", e);
    }
  }

  private static PairSpec readNetPairDescriptor(IJFlexScanner scanner, String baseName)
      throws IOException {
    String netA = null;
    String netB = null;
    Double gap = null;
    Double maxSkew = null;
    Double maxUncoupled = null;
    Double maxSkewPs = null;
    Object nextToken = null;
    for (; ; ) {
      Object prevToken = nextToken;
      nextToken = scanner.nextToken();
      if (nextToken == null || nextToken == CLOSED_BRACKET) {
        break;
      }
      if (prevToken == OPEN_BRACKET) {
        if (Keyword.matches(nextToken, Keyword.GAP)) {
          gap = readGapNumber(scanner);
        } else if (Keyword.matches(nextToken, Keyword.MAX_SKEW)
            || Keyword.matches(nextToken, Keyword.DIFF_PAIR_SKEW)) {
          maxSkew = Circuit.readNumberScope(scanner);
        } else if (Keyword.matches(nextToken, Keyword.MAX_UNCOUPLED_LENGTH)) {
          maxUncoupled = Circuit.readNumberScope(scanner);
        } else if (Keyword.matches(nextToken, Keyword.MAX_SKEW_PS)) {
          maxSkewPs = Circuit.readNumberScope(scanner);
        } else {
          skipScope(scanner);
        }
      } else if (nextToken instanceof String str) {
        if (netA == null) {
          netA = str;
        } else if (netB == null) {
          netB = str;
        }
      }
    }
    return (netA != null && netB != null)
        ? new PairSpec(baseName, netA, netB, gap, maxSkew, maxUncoupled, maxSkewPs)
        : null;
  }

  private static Double readGapNumber(IJFlexScanner scanner) throws IOException {
    Double gap = null;
    Object nextToken = null;
    for (; ; ) {
      Object prevToken = nextToken;
      nextToken = scanner.nextToken();
      if (nextToken == null || nextToken == CLOSED_BRACKET) {
        break;
      }
      if (prevToken == OPEN_BRACKET) {
        skipScope(scanner);
      } else if (gap == null) {
        gap = Circuit.parseDouble(nextToken);
      }
    }
    return gap;
  }

  private static void resolvePairSpecs(
      List<PairSpec> pairSpecs, RoutingBoard board, CoordinateTransform transform) {
    if (pairSpecs.isEmpty() || board == null || board.rules == null) {
      return;
    }
    for (PairSpec spec : pairSpecs) {
      double gapBoard =
          (spec.gapDsn() != null && spec.gapDsn() > 0.0)
              ? (transform != null ? transform.dsnToBoard(spec.gapDsn()) : spec.gapDsn())
              : 0.0;
      double skewBoard =
          (spec.maxSkewDsn() != null && spec.maxSkewDsn() > 0.0)
              ? (transform != null ? transform.dsnToBoard(spec.maxSkewDsn()) : spec.maxSkewDsn())
              : 0.0;
      double uncoupledBoard =
          (spec.maxUncoupledDsn() != null && spec.maxUncoupledDsn() > 0.0)
              ? (transform != null
                  ? transform.dsnToBoard(spec.maxUncoupledDsn())
                  : spec.maxUncoupledDsn())
              : 0.0;
      double maxSkewPs =
          (spec.maxSkewPs() != null && spec.maxSkewPs() > 0.0) ? spec.maxSkewPs() : 0.0;

      String patA = spec.netPatternA();
      String patB = spec.netPatternB();
      if (patA.indexOf('?') >= 0 && patB.indexOf('?') >= 0) {
        int queryIndexA = patA.indexOf('?');
        int queryIndexB = patB.indexOf('?');
        String prefixA = patA.substring(0, queryIndexA);
        String suffixA = patA.substring(queryIndexA + 1);
        String prefixB = patB.substring(0, queryIndexB);
        String suffixB = patB.substring(queryIndexB + 1);
        for (int netNo = 1; netNo <= board.rules.nets.maxNetNumber(); netNo++) {
          app.freerouting.rules.Net netA = board.rules.nets.get(netNo);
          if (netA == null || !netA.name.startsWith(prefixA) || !netA.name.endsWith(suffixA)) {
            continue;
          }
          String wildcard =
              netA.name.substring(prefixA.length(), netA.name.length() - suffixA.length());
          if (wildcard.length() != 1) {
            continue;
          }
          String targetB = prefixB + wildcard + suffixB;
          registerSinglePair(
              board,
              spec.baseName(),
              netA.name,
              targetB,
              gapBoard,
              skewBoard,
              uncoupledBoard,
              maxSkewPs);
        }
      } else {
        registerSinglePair(
            board, spec.baseName(), patA, patB, gapBoard, skewBoard, uncoupledBoard, maxSkewPs);
      }
    }
  }

  private static void registerSinglePair(
      RoutingBoard board,
      String explicitBaseName,
      String netNameA,
      String netNameB,
      double gapBoard,
      double skewBoard,
      double uncoupledBoard,
      double maxSkewPs) {
    Collection<app.freerouting.rules.Net> netsA = board.rules.nets.get(netNameA);
    Collection<app.freerouting.rules.Net> netsB = board.rules.nets.get(netNameB);
    if (netsA.isEmpty() || netsB.isEmpty()) {
      return;
    }
    app.freerouting.rules.Net netA = netsA.iterator().next();
    app.freerouting.rules.Net netB = netsB.iterator().next();
    if (netA.equals(netB)) {
      return;
    }
    var infoA = DifferentialPairDetector.extract(netA.name);
    app.freerouting.rules.Net pos =
        (infoA != null && infoA.polarity() == DifferentialPairDetector.Polarity.NEGATIVE)
            ? netB
            : netA;
    app.freerouting.rules.Net neg = (pos == netA) ? netB : netA;
    String baseName =
        (explicitBaseName != null && !explicitBaseName.isBlank())
            ? explicitBaseName.trim()
            : (infoA != null ? infoA.baseName() : derivePairBaseName(netA.name, netB.name));
    if (board.rules.differentialPairs.findForNet(pos) != null
        || board.rules.differentialPairs.findForNet(neg) != null) {
      return;
    }
    board.rules.differentialPairs.add(
        new DifferentialPair(pos, neg, baseName, gapBoard, skewBoard, uncoupledBoard, maxSkewPs));
  }

  private static String derivePairBaseName(String nameA, String nameB) {
    int minLen = Math.min(nameA.length(), nameB.length());
    int prefixEnd = 0;
    while (prefixEnd < minLen
        && Character.toLowerCase(nameA.charAt(prefixEnd))
            == Character.toLowerCase(nameB.charAt(prefixEnd))) {
      prefixEnd++;
    }
    while (prefixEnd > 0
        && (nameA.charAt(prefixEnd - 1) == '_'
            || nameA.charAt(prefixEnd - 1) == '-'
            || nameA.charAt(prefixEnd - 1) == '.')) {
      prefixEnd--;
    }
    return prefixEnd > 0 ? nameA.substring(0, prefixEnd) : (nameA + "_" + nameB);
  }

  private static void resolveRatioLengthSpecs(List<RatioLengthSpec> specs) {
    for (RatioLengthSpec spec : specs) {
      Collection<app.freerouting.board.model.items.Item> terminals = spec.net().getTerminalItems();
      if (terminals.size() < 2) {
        continue;
      }
      double minX = Double.POSITIVE_INFINITY;
      double minY = Double.POSITIVE_INFINITY;
      double maxX = Double.NEGATIVE_INFINITY;
      double maxY = Double.NEGATIVE_INFINITY;
      for (app.freerouting.board.model.items.Item item : terminals) {
        if (item instanceof Pin pin) {
          FloatPoint center = pin.getCenter().toFloat();
          minX = Math.min(minX, center.x);
          minY = Math.min(minY, center.y);
          maxX = Math.max(maxX, center.x);
          maxY = Math.max(maxY, center.y);
        }
      }
      double manhattan = (maxX - minX) + (maxY - minY);
      if (manhattan > 0.0 && Double.isFinite(manhattan)) {
        double maxBoard = (spec.maxRatio() > 0.0) ? spec.maxRatio() * manhattan : 0.0;
        double minBoard = (spec.minRatio() > 0.0) ? spec.minRatio() * manhattan : 0.0;
        if (maxBoard > 0.0 && minBoard > 0.0 && maxBoard < minBoard) {
          maxBoard = 0.0;
        }
        if (maxBoard > 0.0 || minBoard > 0.0) {
          spec.net()
              .setLengthConstraint(
                  new app.freerouting.rules.NetLengthConstraint(minBoard, maxBoard));
        }
      }
    }
  }

  private boolean readNetScope(
      IJFlexScanner scanner,
      NetList netList,
      RoutingBoard board,
      CoordinateTransform coordinateTransform,
      LayerStructure layerStructure,
      List<RatioLengthSpec> ratioLengthSpecs) {
    // read the net name
    final String netName = scanner.nextString();

    Object nextToken;
    int subnetNumber = 1;
    try {
      nextToken = scanner.nextToken();
    } catch (IOException e) {
      FRLogger.error("Network.read_net_scope: IO error while scanning file", e);
      return false;
    }
    boolean scopeIsEmpty = nextToken == CLOSED_BRACKET;
    if (nextToken instanceof Integer integer) {
      subnetNumber = integer;
    }
    boolean pinOrderFound = false;
    Collection<Net.Pin> pinList = new LinkedList<>();
    Collection<Rule> netRules = new LinkedList<>();
    Circuit.ReadScopeResult netCircuit = null;
    Collection<Collection<Net.Pin>> subnetPinLists = new LinkedList<>();
    if (!scopeIsEmpty) {
      for (; ; ) {
        Object prevToken = nextToken;
        try {
          nextToken = scanner.nextToken();
        } catch (IOException e) {
          FRLogger.error("Network.read_net_scope: IO error scanning file", e);
          return false;
        }
        if (nextToken == null) {
          FRLogger.warn(
              "Network.read_net_scope: unexpected end of file at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return false;
        }
        if (nextToken == CLOSED_BRACKET) {
          // end of scope
          break;
        }
        if (prevToken == OPEN_BRACKET) {
          if (nextToken == Keyword.PINS) {
            if (!readNetPins(scanner, pinList)) {
              return false;
            }
          } else if (nextToken == Keyword.ORDER) {
            pinOrderFound = true;
            if (!readNetPins(scanner, pinList)) {
              return false;
            }
          } else if (nextToken == Keyword.FROMTO) {
            Set<Net.Pin> currentSubnetPinList = new TreeSet<>();
            if (!readNetPins(scanner, currentSubnetPinList)) {
              return false;
            }
            subnetPinLists.add(currentSubnetPinList);
          } else if (nextToken == Keyword.RULE) {
            netRules.addAll(Rule.readScope(scanner));
          } else if (nextToken == Keyword.CIRCUIT) {
            Circuit.ReadScopeResult circuitResult = Circuit.readScope(scanner);
            if (circuitResult != null) {
              netCircuit = circuitResult;
            }
          } else if (nextToken == Keyword.LAYER_RULE) {
            FRLogger.warn(
                "Network.read_net_scope: layer_rule not yet implemented at '"
                    + scanner.getScopeIdentifier()
                    + "'");
            skipScope(scanner);
          } else {
            skipScope(scanner);
          }
        }
      }
    }
    if (subnetPinLists.isEmpty()) {
      if (pinOrderFound) {
        subnetPinLists = createOrderedSubnets(pinList);
      } else {
        subnetPinLists.add(pinList);
      }
    }
    for (Collection<Net.Pin> currentPinList : subnetPinLists) {
      Net.Id netId = new Net.Id(netName, subnetNumber);
      if (!netList.contains(netId)) {
        Net newNet = netList.addNet(netId);
        boolean containsPlane = layerStructure.containsPlane(netName);
        if (newNet != null) {
          board.rules.nets.add(newNet.id.name, newNet.id.subnetNumber, containsPlane);
        }
      }
      Net currentSubnet = netList.getNet(netId);
      if (currentSubnet == null) {
        FRLogger.warn(
            "Network.read_net_scope: net not found in netlist at '"
                + scanner.getScopeIdentifier()
                + "'");
        return false;
      }
      currentSubnet.setPins(currentPinList);
      app.freerouting.rules.Net boardNet =
          board.rules.nets.get(currentSubnet.id.name, currentSubnet.id.subnetNumber);
      if (boardNet != null && netCircuit != null) {
        if (netCircuit.lengthIsRatio) {
          if (netCircuit.maxLength > 0 || netCircuit.minLength > 0) {
            ratioLengthSpecs.add(
                new RatioLengthSpec(boardNet, netCircuit.maxLength, netCircuit.minLength));
          }
        } else {
          app.freerouting.rules.NetLengthConstraint lc =
              app.freerouting.rules.NetLengthConstraint.fromDsn(
                  netCircuit.maxLength,
                  netCircuit.minLength,
                  coordinateTransform != null ? coordinateTransform::dsnToBoard : null);
          if (lc.isConstrained()) {
            boardNet.setLengthConstraint(lc);
          }
        }
        if (netCircuit.hasMeanderConstraint()) {
          boardNet.setMeanderConstraint(
              netCircuit.toMeanderConstraint(
                  app.freerouting.rules.MeanderPatternType.SINGLE_TRACK, coordinateTransform));
        }
      }
      if (!netRules.isEmpty()) {
        // Evaluate the net rules.
        if (boardNet == null) {
          FRLogger.warn(
              "Network.read_net_scope: board net not found at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return false;
        }
        for (Rule currentObject : netRules) {
          if (currentObject instanceof Rule.WidthRule rule) {
            app.freerouting.rules.NetClass defaultNetRule = board.rules.getDefaultNetClass();
            final double wireWidth = rule.value;
            int traceHalfwidth = (int) Math.round(coordinateTransform.dsnToBoard(wireWidth) / 2);
            app.freerouting.rules.NetClass netRule =
                board.rules.netClasses.find(
                    traceHalfwidth,
                    defaultNetRule.getTraceClearanceClass(),
                    defaultNetRule.getViaRule());
            if (netRule == null) {
              // create a new net rule
              netRule = board.rules.getNewNetClass();
            }
            netRule.setTraceHalfWidth(traceHalfwidth);
            boardNet.setClass(netRule);
          } else if (currentObject instanceof Rule.LengthRule rule) {
            if (rule.isRatio) {
              if (rule.maxLength > 0 || rule.minLength > 0) {
                ratioLengthSpecs.add(new RatioLengthSpec(boardNet, rule.maxLength, rule.minLength));
              }
            } else {
              app.freerouting.rules.NetLengthConstraint lc =
                  app.freerouting.rules.NetLengthConstraint.fromDsn(
                      rule.maxLength,
                      rule.minLength,
                      coordinateTransform != null ? coordinateTransform::dsnToBoard : null);
              if (lc.isConstrained()) {
                boardNet.setLengthConstraint(lc);
              }
            }
          } else if (currentObject instanceof Rule.MeanderRule rule) {
            boardNet.setMeanderConstraint(
                rule.applyTo(boardNet.getMeanderConstraint(), coordinateTransform));
          } else {
            FRLogger.warn(
                "Network.read_net_scope: Rule not yet implemented at '"
                    + scanner.getScopeIdentifier()
                    + "'");
          }
        }
      }
      ++subnetNumber;
    }
    return true;
  }
}
