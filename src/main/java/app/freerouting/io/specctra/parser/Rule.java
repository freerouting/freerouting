package app.freerouting.io.specctra.parser;

import app.freerouting.datastructures.IdentifierType;
import app.freerouting.datastructures.IndentFileWriter;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.CornerStyle;
import app.freerouting.rules.MeanderPatternType;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.NetMeanderConstraint;
import java.io.IOException;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Objects;

/** Class for reading and writing rule scopes from dsn-files. */
@SuppressWarnings({
  "checkstyle:MissingJavadocMethod",
  "checkstyle:MissingJavadocType",
  "checkstyle:VariableDeclarationUsageDistance"
})
public abstract class Rule {

  /** Returns a collection of objects of class Rule. */
  public static Collection<Rule> readScope(IJFlexScanner scanner) {
    Collection<Rule> result = new LinkedList<>();
    Object currentToken = null;
    Circuit.MeanderDescriptorBuilder meanderBuilder = new Circuit.MeanderDescriptorBuilder();
    for (; ; ) {
      Object prevToken = currentToken;
      try {
        currentToken = scanner.nextToken();
      } catch (IOException e) {
        FRLogger.error("Rule.read_scope: IO error scanning file", e);
        return null;
      }
      if (currentToken == null) {
        FRLogger.warn(
            "Rule.read_scope: unexpected end of file at '" + scanner.getScopeIdentifier() + "'");
        return null;
      }
      if (currentToken == Keyword.CLOSED_BRACKET) {
        // end of scope
        break;
      }

      if (prevToken == Keyword.OPEN_BRACKET) {
        // every rule starts with a "("
        Rule currentRule = null;
        if (meanderBuilder.readDescriptor(currentToken, scanner)) {
          // Handled meander descriptor — accumulated into meanderBuilder
        } else if (currentToken == Keyword.WIDTH) {
          // this is a "(width" rule
          currentRule = readWidthRule(scanner);
        } else if (currentToken == Keyword.CLEARANCE) {
          // this is a "(clear" rule
          currentRule = readClearanceRule(scanner);
        } else if (Keyword.matches(currentToken, Keyword.LENGTH)
            || Keyword.matches(currentToken, Keyword.LENGTH_LIMIT)) {
          // this is a "(length" or "(length_limit" rule
          Circuit.LengthMatchingRule lengthResult = Circuit.readLengthScope(scanner);
          if (lengthResult != null) {
            currentRule =
                new LengthRule(
                    lengthResult.maxLength, lengthResult.minLength, lengthResult.isRatio);
          }
        } else if (Keyword.matches(currentToken, Keyword.MATCH_NET_LENGTH)) {
          Circuit.MatchNetLengthRule matchResult = Circuit.readMatchNetLengthScope(scanner);
          if (matchResult != null) {
            currentRule =
                new MatchNetLengthRule(
                    matchResult.enabled, matchResult.tolerance, matchResult.ratioTolerance);
          }
        } else if (Keyword.matches(currentToken, Keyword.EFFECTIVE_VIA_LENGTH)) {
          Double viaLen = Circuit.readNumberScope(scanner);
          if (viaLen != null) {
            currentRule = new EffectiveViaLengthRule(viaLen);
          }
        } else if (Keyword.matches(currentToken, Keyword.TIME_LENGTH_FACTOR)) {
          Double factor = Circuit.readNumberScope(scanner);
          if (factor != null) {
            currentRule = new TimeLengthFactorRule(factor);
          }
        } else {
          ScopeKeyword.skipScope(scanner);
        }

        if (currentRule != null) {
          result.add(currentRule);
        }
      }
    }
    if (meanderBuilder.hasAttributes()) {
      result.add(meanderBuilder.toMeanderRule());
    }
    return result;
  }

  /** Reads a LayerRule from dsn-file. */
  public static LayerRule readLayerRuleScope(IJFlexScanner scanner) {
    try {
      Collection<String> layerNames = new LinkedList<>();
      Collection<Rule> ruleList = new LinkedList<>();
      for (; ; ) {
        scanner.yybegin(SpecctraDsnStreamReader.LAYER_NAME);
        Object nextToken = scanner.nextToken();
        if (nextToken == Keyword.OPEN_BRACKET) {
          break;
        }
        if (!(nextToken instanceof String)) {

          FRLogger.warn(
              "Rule.read_layer_rule_scope: string expected at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }
        layerNames.add((String) nextToken);
      }
      for (; ; ) {
        Object nextToken = scanner.nextToken();
        if (nextToken == Keyword.CLOSED_BRACKET) {
          break;
        }
        if (nextToken != Keyword.RULE) {

          FRLogger.warn(
              "Rule.read_layer_rule_scope: rule expected at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }
        ruleList.addAll(readScope(scanner));
      }
      return new LayerRule(layerNames, ruleList);
    } catch (IOException e) {
      FRLogger.error("Rule.read_layer_rule_scope: IO error scanning file", e);
      return null;
    }
  }

  public static WidthRule readWidthRule(IJFlexScanner scanner) {
    double value = scanner.nextDouble();

    if (!scanner.nextClosingBracket()) {
      return null;
    }

    return new WidthRule(value);
  }

  public static void writeScope(NetClass netClass, WriteScopeParameter scopeParameter)
      throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("rule");

    // write the trace width
    int defaultTraceHalfWidth = netClass.getTraceHalfWidth(0);
    double traceWidth = 2 * scopeParameter.coordinateTransform.boardToDsn(defaultTraceHalfWidth);
    scopeParameter.file.newLine();
    scopeParameter.file.write("(width ");
    scopeParameter.file.write(String.valueOf(traceWidth));
    scopeParameter.file.write(")");
    scopeParameter.file.endScope();
    for (int i = 1; i < scopeParameter.board.layerStructure.layers.length; i++) {
      if (netClass.getTraceHalfWidth(i) != defaultTraceHalfWidth) {
        writeLayerRule(netClass, i, scopeParameter);
      }
    }
  }

  private static void writeLayerRule(
      NetClass netClass, int layerIndex, WriteScopeParameter scopeParameter) throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("layer_rule ");

    app.freerouting.board.model.structure.Layer currentBoardLayer =
        scopeParameter.board.layerStructure.layers[layerIndex];

    scopeParameter.file.write(currentBoardLayer.name);
    scopeParameter.file.startScope();
    scopeParameter.file.write("rule ");

    int currentTraceHalfWidth = netClass.getTraceHalfWidth(layerIndex);

    // write the trace width
    double traceWidth = 2 * scopeParameter.coordinateTransform.boardToDsn(currentTraceHalfWidth);
    scopeParameter.file.newLine();
    scopeParameter.file.write("(width ");
    scopeParameter.file.write(String.valueOf(traceWidth));
    scopeParameter.file.write(") ");
    scopeParameter.file.endScope();
    scopeParameter.file.endScope();
  }

  /** Writes the default rule as a scope to an output dsn-file. */
  public static void writeDefaultRule(WriteScopeParameter scopeParameter, int layer)
      throws IOException {
    scopeParameter.file.startScope();
    scopeParameter.file.write("rule");
    // write the trace width
    double traceWidth =
        2
            * scopeParameter.coordinateTransform.boardToDsn(
                scopeParameter.board.rules.getDefaultNetClass().getTraceHalfWidth(0));
    scopeParameter.file.newLine();
    scopeParameter.file.write("(width ");
    scopeParameter.file.write(String.valueOf(traceWidth));
    scopeParameter.file.write(")");
    // write the default clearance rule
    int defaultClNo = BoardRules.defaultClearanceClass();
    int defaultBoardClearance =
        scopeParameter.board.rules.clearanceMatrix.getValue(defaultClNo, defaultClNo, layer, false);
    double defaultClearance = scopeParameter.coordinateTransform.boardToDsn(defaultBoardClearance);
    scopeParameter.file.newLine();
    // write the default clearance
    scopeParameter.file.write("(clearance ");
    scopeParameter.file.write(String.valueOf(defaultClearance));
    scopeParameter.file.write(")");
    // write the smd_to_turn_gap
    double smdToTurnDist =
        scopeParameter.coordinateTransform.boardToDsn(
            scopeParameter.board.rules.getPinEdgeToTurnDist());
    scopeParameter.file.newLine();
    scopeParameter.file.write("(clearance ");
    scopeParameter.file.write(String.valueOf(smdToTurnDist));
    scopeParameter.file.write(" (type smd_to_turn_gap))");

    // write the named clearance rules from the clearance matrix
    writeNamedClearanceRules(scopeParameter, layer);
    // write_non_default_clearance_rules(scopeParameter, layer, defaultBoardClearance);
    double effViaLen = scopeParameter.board.rules.getEffectiveViaLength();
    if (effViaLen > 0.0) {
      scopeParameter.file.newLine();
      scopeParameter.file.write("(effective_via_length ");
      scopeParameter.file.write(
          String.valueOf(scopeParameter.coordinateTransform.boardToDsn(effViaLen)));
      scopeParameter.file.write(")");
    }
    if (scopeParameter.board.rules.hasExplicitMeanderConstraint(MeanderPatternType.SINGLE_TRACK)) {
      Net.writeMeanderProperties(
          scopeParameter.board.rules.getDefaultMeanderConstraint(MeanderPatternType.SINGLE_TRACK),
          scopeParameter);
    }

    scopeParameter.file.endScope();
  }

  private static boolean isInternalRfClearance(String name) {
    return name != null && name.startsWith("fr_rf_v_");
  }

  /** Write the clearance rules, which are different from the default clearance. */
  private static void writeNonDefaultClearanceRules(
      WriteScopeParameter scopeParameter, int layer, int defaultClearance) throws IOException {

    ClearanceMatrix clMatrix = scopeParameter.board.rules.clearanceMatrix;
    int clCount = scopeParameter.board.rules.clearanceMatrix.getClassCount();

    for (int i = 1; i <= clCount; i++) {
      for (int j = i; j < clCount; j++) {
        int currentBoardClearance = clMatrix.getValue(i, j, layer, false);

        if (currentBoardClearance == defaultClearance) {
          continue;
        }
        String nameI = scopeParameter.board.rules.clearanceClassExportName(i);
        String nameJ = scopeParameter.board.rules.clearanceClassExportName(j);
        if (isInternalRfClearance(clMatrix.getName(i))
            || isInternalRfClearance(clMatrix.getName(j))) {
          continue;
        }

        double currentClearance =
            scopeParameter.coordinateTransform.boardToDsn(currentBoardClearance);
        scopeParameter.file.newLine();
        scopeParameter.file.write("(clearance ");
        scopeParameter.file.write(String.valueOf(currentClearance));
        scopeParameter.file.write(" (type ");
        scopeParameter.identifierType.write(nameI, scopeParameter.file);
        scopeParameter.file.write(DsnFile.CLASS_CLEARANCE_SEPARATOR);
        scopeParameter.identifierType.write(nameJ, scopeParameter.file);
        scopeParameter.file.write("))");
      }
    }
  }

  /** Write the clearance rules for the named classes in the clearance matrix. */
  private static void writeNamedClearanceRules(WriteScopeParameter scopeParameter, int layer)
      throws IOException {

    ClearanceMatrix clMatrix = scopeParameter.board.rules.clearanceMatrix;
    int clCount = scopeParameter.board.rules.clearanceMatrix.getClassCount();

    for (int i = 1; i < clCount; i++) {
      if (Objects.equals(clMatrix.getName(i), "default")
          || isInternalRfClearance(clMatrix.getName(i))) {
        continue;
      }

      int currentBoardClearance = clMatrix.getValue(i, i, layer, false);
      double currentClearance =
          scopeParameter.coordinateTransform.boardToDsn(currentBoardClearance);

      scopeParameter.file.newLine();
      scopeParameter.file.write("(clearance ");
      scopeParameter.file.write(String.valueOf(currentClearance));
      scopeParameter.file.write(" (type ");
      scopeParameter.identifierType.write(
          scopeParameter.board.rules.clearanceClassExportName(i), scopeParameter.file);
      scopeParameter.file.write("))");
    }
  }

  public static ClearanceRule readClearanceRule(IJFlexScanner scanner) {
    try {
      double value = scanner.nextDouble();

      Collection<String> classPairs = new LinkedList<>();
      Object nextToken = scanner.nextToken();
      if (nextToken != Keyword.CLOSED_BRACKET) {
        // look for "(type"
        if (nextToken != Keyword.OPEN_BRACKET) {
          FRLogger.warn(
              "Rule.read_clearance_rule: ( expected at '" + scanner.getScopeIdentifier() + "'");
          return null;
        }
        nextToken = scanner.nextToken();
        if (nextToken != Keyword.TYPE) {
          FRLogger.warn(
              "Rule.read_clearance_rule: type expected at '" + scanner.getScopeIdentifier() + "'");
          return null;
        }

        classPairs.addAll(List.of(scanner.nextStringList(DsnFile.CLASS_CLEARANCE_SEPARATOR)));

        // check the closing ")" of "(type"
        if (!scanner.nextClosingBracket()) {
          FRLogger.warn(
              "Rule.read_clearance_rule: closing bracket expected at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }

        // check the closing ")" of "(clear"
        if (!scanner.nextClosingBracket()) {
          FRLogger.warn(
              "Rule.read_clearance_rule: closing bracket expected at '"
                  + scanner.getScopeIdentifier()
                  + "'");
          return null;
        }
      }

      return new ClearanceRule(value, classPairs);
    } catch (IOException e) {
      FRLogger.error("Rule.read_clearance_rule: IO error scanning file", e);
      return null;
    }
  }

  public static void writeItemClearanceClass(
      String name, IndentFileWriter file, IdentifierType identifierType) throws IOException {
    file.newLine();
    file.write("(clearance_class ");
    identifierType.write(name, file);
    file.write(")");
  }

  public static class WidthRule extends Rule {

    public final double value;

    public WidthRule(double value) {
      this.value = value;
    }
  }

  public static class TimeLengthFactorRule extends Rule {

    public final double value;

    public TimeLengthFactorRule(double value) {
      this.value = value;
    }
  }

  public static class ClearanceRule extends Rule {

    final double value;
    final Collection<String> clearanceClassPairs;

    public ClearanceRule(double value, Collection<String> classPairs) {
      this.value = value;
      clearanceClassPairs = classPairs;
    }
  }

  public static class LengthRule extends Rule {

    public final double maxLength;
    public final double minLength;
    public final boolean isRatio;

    public LengthRule(double maxLength, double minLength) {
      this(maxLength, minLength, false);
    }

    public LengthRule(double maxLength, double minLength, boolean isRatio) {
      this.maxLength = maxLength;
      this.minLength = minLength;
      this.isRatio = isRatio;
    }
  }

  public static class MatchNetLengthRule extends Rule {

    public final boolean enabled;
    public final Double tolerance;
    public final Double ratioTolerance;

    public MatchNetLengthRule(boolean enabled, Double tolerance, Double ratioTolerance) {
      this.enabled = enabled;
      this.tolerance = tolerance;
      this.ratioTolerance = ratioTolerance;
    }
  }

  public static class EffectiveViaLengthRule extends Rule {

    public final double value;

    public EffectiveViaLengthRule(double value) {
      this.value = value;
    }
  }

  public static class MeanderRule extends Rule {

    public final Double minAmplitude;
    public final Double maxAmplitude;
    public final Double spacing;
    public final CornerStyle cornerStyle;
    public final Double radiusPercentage;
    public final Boolean singleSided;
    public final MeanderPatternType patternType;

    public MeanderRule(
        Double minAmplitude,
        Double maxAmplitude,
        Double spacing,
        CornerStyle cornerStyle,
        Double radiusPercentage,
        Boolean singleSided,
        MeanderPatternType patternType) {
      this.minAmplitude = minAmplitude;
      this.maxAmplitude = maxAmplitude;
      this.spacing = spacing;
      this.cornerStyle = cornerStyle;
      this.radiusPercentage = radiusPercentage;
      this.singleSided = singleSided;
      this.patternType = patternType;
    }

    public NetMeanderConstraint applyTo(
        NetMeanderConstraint existing, app.freerouting.io.CoordinateTransform transform) {
      NetMeanderConstraint base =
          (existing != null)
              ? existing
              : NetMeanderConstraint.createDefaultPreset(
                  (this.patternType != null) ? this.patternType : MeanderPatternType.SINGLE_TRACK,
                  1.0);
      return NetMeanderConstraint.fromDsn(
          this.minAmplitude,
          this.maxAmplitude,
          this.spacing,
          this.cornerStyle,
          this.radiusPercentage,
          this.singleSided,
          transform,
          base);
    }

    public NetMeanderConstraint toMeanderConstraint(
        MeanderPatternType defaultType, app.freerouting.io.CoordinateTransform transform) {
      MeanderPatternType type = (this.patternType != null) ? this.patternType : defaultType;
      NetMeanderConstraint preset = NetMeanderConstraint.createDefaultPreset(type, 1.0);
      return NetMeanderConstraint.fromDsn(
          this.minAmplitude,
          this.maxAmplitude,
          this.spacing,
          this.cornerStyle,
          this.radiusPercentage,
          this.singleSided,
          transform,
          preset);
    }

    public NetMeanderConstraint toMeanderConstraint(
        app.freerouting.io.CoordinateTransform transform) {
      return toMeanderConstraint(MeanderPatternType.SINGLE_TRACK, transform);
    }
  }

  public static class LayerRule {

    final Collection<String> layerNames;
    final Collection<Rule> rules;

    LayerRule(Collection<String> layerNames, Collection<Rule> rules) {
      this.layerNames = layerNames;
      this.rules = rules;
    }
  }
}
