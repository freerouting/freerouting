package app.freerouting.io.kicad;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The custom design rules of a KiCad board, read from its {@code .kicad_dru} file.
 *
 * <p>KiCad writes only the net class clearances into a Specctra design: the custom rules (a larger
 * clearance between a mains class and the rest of the board, a smaller one under a fine-pitch
 * part...) are lost on the way. This class reads them back; {@link KiCadDesignRulesTranslator}
 * turns their clearance constraints into clearance classes of the loaded board, and their {@code
 * via_count} limits of zero into net classes without vias.
 *
 * <p>Only the rules matter here, in file order (a later matching rule overrides an earlier one, as
 * in KiCad). What is read but not translated (constraints other than a minimum clearance, a
 * creepage or a via count, the severity) is kept, so that the translator can report it.
 */
public final class KiCadDesignRules {

  /** High-speed constraint types translated from {@code .kicad_dru} rules. */
  public static final Set<String> HIGH_SPEED_CONSTRAINT_TYPES =
      Set.of("diff_pair_gap", "diff_pair_uncoupled", "skew", "length");

  /**
   * Length bounds of a {@code (constraint ...)} clause in micrometres ({@code null} when omitted).
   *
   * @param minimumUm minimum bound in micrometres, or null
   * @param optUm optimum/target bound in micrometres, or null
   * @param maxUm maximum bound in micrometres, or null
   */
  public record ConstraintBounds(Double minimumUm, Double optUm, Double maxUm) {

    /** Returns true if no bound was parsed. */
    public boolean isEmpty() {
      return minimumUm == null && optUm == null && maxUm == null;
    }

    /** Merges another bounds specification, preferring non-null values from {@code next}. */
    public ConstraintBounds mergeWith(ConstraintBounds next) {
      if (next == null) {
        return this;
      }
      return new ConstraintBounds(
          next.minimumUm != null ? next.minimumUm : minimumUm,
          next.optUm != null ? next.optUm : optUm,
          next.maxUm != null ? next.maxUm : maxUm);
    }
  }

  /**
   * One {@code (rule ...)} of the file.
   *
   * @param name the rule name
   * @param layer the argument of its {@code (layer ...)} clause, or null for all layers
   * @param condition its condition, or null if it has none (it then applies to every pair)
   * @param clearanceUm its minimum clearance in micrometres, or null if it sets none
   * @param creepageUm its minimum creepage in micrometres, or null if it sets none
   * @param maxVias the maximum of its {@code via_count} constraint, or null if it sets none
   * @param ignored true for {@code (severity ignore)}: KiCad then reports nothing
   * @param otherConstraints the constraints Freerouting does not translate, as written
   * @param warnings what could not be read in the rule
   * @param highSpeedConstraints parsed high-speed constraint bounds keyed by constraint type
   * @param trackWidth the bounds of its {@code track_width} constraint, or null; the constraint is
   *     also listed in {@code otherConstraints}
   * @param disallowed targets listed by {@code (constraint disallow ...)} in lowercase
   */
  public record Rule(
      String name,
      String layer,
      KiCadRuleCondition condition,
      Double clearanceUm,
      Double creepageUm,
      Integer maxVias,
      boolean ignored,
      List<String> otherConstraints,
      List<String> warnings,
      Map<String, ConstraintBounds> highSpeedConstraints,
      Set<String> disallowed,
      ConstraintBounds trackWidth) {
    /** Backward-compatible constructor without {@code disallowed} constraints. */
    public Rule(
        String name,
        String layer,
        KiCadRuleCondition condition,
        Double clearanceUm,
        Double creepageUm,
        Integer maxVias,
        boolean ignored,
        List<String> otherConstraints,
        List<String> warnings,
        Map<String, ConstraintBounds> highSpeedConstraints) {
      this(
          name,
          layer,
          condition,
          clearanceUm,
          creepageUm,
          maxVias,
          ignored,
          otherConstraints,
          warnings,
          highSpeedConstraints,
          Set.of(),
          null);
    }

    /** Backward-compatible constructor without high-speed or {@code disallowed} constraints. */
    public Rule(
        String name,
        String layer,
        KiCadRuleCondition condition,
        Double clearanceUm,
        Double creepageUm,
        boolean ignored,
        List<String> otherConstraints,
        List<String> warnings) {
      this(
          name,
          layer,
          condition,
          clearanceUm,
          creepageUm,
          null,
          ignored,
          otherConstraints,
          warnings,
          Map.of(),
          Set.of(),
          null);
    }

    /** Returns true if this rule disallows the given target (case-insensitive). */
    public boolean disallows(String target) {
      return target != null && disallowed.contains(target.toLowerCase(Locale.ROOT));
    }
  }

  private final String sourceName;
  private final List<Rule> rules;
  private final List<String> warnings;

  private KiCadDesignRules(String sourceName, List<Rule> rules, List<String> warnings) {
    this.sourceName = sourceName;
    this.rules = List.copyOf(rules);
    this.warnings = List.copyOf(warnings);
  }

  /** The file name, for messages. */
  public String sourceName() {
    return sourceName;
  }

  /** The rules, in file order. */
  public List<Rule> rules() {
    return rules;
  }

  /** What could not be read outside of the rules. */
  public List<String> warnings() {
    return warnings;
  }

  /** Reads a {@code .kicad_dru} file. */
  public static KiCadDesignRules read(Path path) throws IOException {
    return parse(Files.readString(path, StandardCharsets.UTF_8), path.getFileName().toString());
  }

  /**
   * Parses the text of a {@code .kicad_dru} file.
   *
   * @throws IllegalArgumentException if the text is not a list of S-expressions
   */
  public static KiCadDesignRules parse(String text, String sourceName) {
    List<Object> expressions = new SexprReader(text).readAll();
    List<Rule> rules = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    for (Object expression : expressions) {
      if (!(expression instanceof List<?> list) || list.isEmpty()) {
        warnings.add("unexpected '" + expression + "' at top level, ignored");
        continue;
      }
      String head = String.valueOf(list.getFirst());
      if ("version".equals(head)) {
        continue;
      }
      if (!"rule".equals(head)) {
        warnings.add("'(" + head + " ...)' is not a rule and is not translated");
        continue;
      }
      rules.add(parseRule(list));
    }
    return new KiCadDesignRules(sourceName, rules, warnings);
  }

  private static Rule parseRule(List<?> list) {
    String name = list.size() > 1 ? String.valueOf(list.get(1)) : "";
    String layer = null;
    KiCadRuleCondition condition = null;
    Double clearance = null;
    Double creepage = null;
    Integer maxVias = null;
    ConstraintBounds trackWidth = null;
    boolean ignored = false;
    List<String> other = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    Map<String, ConstraintBounds> highSpeed = new LinkedHashMap<>();
    Set<String> disallowed = new LinkedHashSet<>();
    for (Object element : list.subList(Math.min(2, list.size()), list.size())) {
      if (!(element instanceof List<?> clause) || clause.isEmpty()) {
        warnings.add("unexpected '" + element + "'");
        continue;
      }
      String keyword = String.valueOf(clause.getFirst());
      switch (keyword) {
        case "condition" ->
            condition =
                KiCadRuleCondition.parse(clause.size() > 1 ? String.valueOf(clause.get(1)) : "");
        case "layer" -> layer = clause.size() > 1 ? String.valueOf(clause.get(1)) : null;
        case "severity" ->
            ignored = clause.size() > 1 && "ignore".equals(String.valueOf(clause.get(1)));
        case "constraint" -> {
          String type = clause.size() > 1 ? String.valueOf(clause.get(1)) : "";
          if ("via_count".equals(type)) {
            Integer max = maximumCount(clause, warnings);
            if (max != null) {
              maxVias = maxVias == null ? max : Math.min(maxVias, max);
            } else {
              other.add(type);
            }
            continue;
          }
          if ("disallow".equals(type)) {
            for (Object arg : clause.subList(Math.min(2, clause.size()), clause.size())) {
              if (arg instanceof String s && !s.isBlank()) {
                disallowed.add(s.toLowerCase(Locale.ROOT));
              }
            }
            continue;
          }
          int warningsBefore = warnings.size();
          ConstraintBounds bounds = parseBounds(type, clause, warnings);
          if ("clearance".equals(type) && bounds.minimumUm() != null) {
            clearance =
                clearance == null ? bounds.minimumUm() : Math.max(clearance, bounds.minimumUm());
          } else if ("creepage".equals(type) && bounds.minimumUm() != null) {
            creepage =
                creepage == null ? bounds.minimumUm() : Math.max(creepage, bounds.minimumUm());
          } else if (HIGH_SPEED_CONSTRAINT_TYPES.contains(type)) {
            if (!bounds.isEmpty()) {
              highSpeed.merge(type, bounds, ConstraintBounds::mergeWith);
            } else if (warnings.size() == warningsBefore) {
              warnings.add("constraint " + type + " has no min, opt, or max length");
            }
          } else {
            if ("track_width".equals(type) && !bounds.isEmpty()) {
              trackWidth = trackWidth == null ? bounds : trackWidth.mergeWith(bounds);
            }
            other.add(
                type + (bounds.minimumUm() != null ? " " + formatMm(bounds.minimumUm()) : ""));
          }
        }
        default -> warnings.add("clause '" + keyword + "' not read");
      }
    }
    return new Rule(
        name,
        layer,
        condition,
        clearance,
        creepage,
        maxVias,
        ignored,
        other,
        warnings,
        Collections.unmodifiableMap(highSpeed),
        Collections.unmodifiableSet(disallowed),
        trackWidth);
  }

  private static ConstraintBounds parseBounds(String type, List<?> clause, List<String> warnings) {
    Double min = null;
    Double opt = null;
    Double max = null;
    for (Object argument : clause.subList(Math.min(2, clause.size()), clause.size())) {
      if (!(argument instanceof List<?> arg) || arg.size() <= 1) {
        continue;
      }
      String key = String.valueOf(arg.getFirst());
      String rawValue = String.valueOf(arg.get(1));
      switch (key) {
        case "min" -> {
          min = KiCadRuleCondition.parseLength(rawValue, warnings);
          if (min == null) {
            warnings.add("minimum '" + rawValue + "' of constraint " + type + " not read");
          }
        }
        case "opt" -> {
          opt = KiCadRuleCondition.parseLength(rawValue, warnings);
          if (opt == null) {
            warnings.add("optimum '" + rawValue + "' of constraint " + type + " not read");
          }
        }
        case "max" -> {
          max = KiCadRuleCondition.parseLength(rawValue, warnings);
          if (max == null) {
            warnings.add("maximum '" + rawValue + "' of constraint " + type + " not read");
          }
        }
        default -> {}
      }
    }
    return new ConstraintBounds(min, opt, max);
  }

  /**
   * The {@code (max N)} of a count constraint such as {@code via_count}, or null if it has none.
   */
  private static Integer maximumCount(List<?> clause, List<String> warnings) {
    Integer max = null;
    for (Object argument : clause.subList(Math.min(2, clause.size()), clause.size())) {
      if (argument instanceof List<?> arg
          && arg.size() > 1
          && "max".equals(String.valueOf(arg.getFirst()))) {
        try {
          max = Integer.parseInt(String.valueOf(arg.get(1)));
        } catch (NumberFormatException e) {
          max = null;
        }
        if (max == null || max < 0) {
          warnings.add("maximum '" + arg.get(1) + "' of constraint " + clause.get(1) + " not read");
          max = null;
        }
      }
    }
    return max;
  }

  /** A length in micrometres, written in millimetres for messages. */
  static String formatMm(double um) {
    return String.format(Locale.ROOT, "%.4g mm", um / 1000.0);
  }

  /** A minimal S-expression reader: lists, symbols and double-quoted strings, # comments. */
  private static final class SexprReader {
    private final String text;
    private int pos;

    SexprReader(String text) {
      this.text = text;
    }

    List<Object> readAll() {
      List<Object> result = new ArrayList<>();
      while (true) {
        skip();
        if (pos >= text.length()) {
          return result;
        }
        result.add(read());
      }
    }

    private void skip() {
      while (pos < text.length()) {
        char c = text.charAt(pos);
        if (Character.isWhitespace(c)) {
          pos++;
        } else if (c == '#') {
          while (pos < text.length() && text.charAt(pos) != '\n') {
            pos++;
          }
        } else {
          return;
        }
      }
    }

    private Object read() {
      skip();
      if (pos >= text.length()) {
        throw new IllegalArgumentException("unexpected end of the rules file");
      }
      char c = text.charAt(pos);
      if (c == '(') {
        pos++;
        List<Object> list = new ArrayList<>();
        while (true) {
          skip();
          if (pos >= text.length()) {
            throw new IllegalArgumentException("missing ')' in the rules file");
          }
          if (text.charAt(pos) == ')') {
            pos++;
            return list;
          }
          list.add(read());
        }
      }
      if (c == ')') {
        throw new IllegalArgumentException("unexpected ')' in the rules file");
      }
      if (c == '"') {
        pos++;
        StringBuilder result = new StringBuilder();
        while (pos < text.length() && text.charAt(pos) != '"') {
          char current = text.charAt(pos++);
          if (current == '\\' && pos < text.length()) {
            current = text.charAt(pos++);
          }
          result.append(current);
        }
        if (pos >= text.length()) {
          throw new IllegalArgumentException("unterminated string in the rules file");
        }
        pos++;
        return result.toString();
      }
      int start = pos;
      while (pos < text.length()
          && !Character.isWhitespace(text.charAt(pos))
          && text.charAt(pos) != '('
          && text.charAt(pos) != ')') {
        pos++;
      }
      return text.substring(start, pos);
    }
  }
}
