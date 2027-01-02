package app.freerouting.io.kicad;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The condition of a KiCad custom design rule ({@code (condition "A.NetClass == 'HV'")}), reduced
 * to what a Specctra board knows about its items.
 *
 * <p>The evaluation follows KiCad 10 ({@code pcbexpr_evaluator.cpp}, {@code libeval_compiler.cpp},
 * {@code pcbexpr_functions.cpp}): string comparisons ignore case and accept the {@code *} and
 * {@code ?} wildcards, while {@code memberOfFootprint()} and {@code hasNetclass()} match with
 * {@code wxString::Matches}, wildcards too but case-sensitive, {@code A.NetClass == 'X'} also
 * matches a composite class such as {@code X,Default}, a property the item does not have makes both
 * {@code ==} and {@code !=} false, and a condition holds if it holds for (A, B) or for (B, A).
 *
 * <p>The result has three values. A part of the condition that Freerouting cannot evaluate (a
 * geometric function, an unknown property, a numeric comparison of a property...) is {@link
 * Tri#UNKNOWN}, and {@link #unsupportedParts()} names it, so that the caller can apply the rule
 * wherever it may match and warn about it. The courtyard functions ({@code intersectsCourtyard()}
 * and its variants) are evaluated for the items whose {@link Item#courtyards()} are known, and are
 * unknown for the others.
 */
public final class KiCadRuleCondition {

  /** A truth value which may be unknown (Kleene logic). */
  public enum Tri {
    TRUE,
    FALSE,
    UNKNOWN;

    static Tri of(boolean value) {
      return value ? TRUE : FALSE;
    }

    Tri and(Tri other) {
      if (this == FALSE || other == FALSE) {
        return FALSE;
      }
      return this == TRUE && other == TRUE ? TRUE : UNKNOWN;
    }

    Tri or(Tri other) {
      if (this == TRUE || other == TRUE) {
        return TRUE;
      }
      return this == FALSE && other == FALSE ? FALSE : UNKNOWN;
    }

    Tri not() {
      return this == UNKNOWN ? UNKNOWN : of(this == FALSE);
    }
  }

  /** The kind of a board item, as the KiCad {@code Type} property names it. */
  public enum ItemType {
    PAD("Pad"),
    TRACK("Track"),
    VIA("Via"),
    ZONE("Zone");

    final String kicadName;

    ItemType(String kicadName) {
      this.kicadName = kicadName;
    }
  }

  /**
   * What a condition may ask about a copper item of the board.
   *
   * @param type the kind of the item
   * @param netName the name of its net, empty for an item without net
   * @param netClass the KiCad name of the class of its net, {@code Default} without net; a
   *     composite class is named by its constituents joined with commas ({@code HV,Default})
   * @param footprint the reference of the footprint of a pad, else null
   * @param padNumber the number of a pad, else null; null for a pad too when the design does not
   *     give it (a pad without net that the KiCad export wrote as a keepout of its footprint),
   *     whose number and plating are then unknown
   * @param smd for a pad, true if it has copper on a single layer (KiCad {@code SMD} pad; an edge
   *     connector pad cannot be told apart in a Specctra design and is seen as one too)
   * @param libraryId the library identifier of the footprint of a pad ({@code lib:name}, the
   *     Specctra image name without the {@code ::N} suffix KiCad adds to variants), else null
   * @param renamedFrom the other reference the footprint of a pad may have: the KiCad export names
   *     the second footprint {@code P1} {@code P1_1}, so a footprint {@code P1_1} on a board that
   *     has a {@code P1} may be either; else null
   * @param courtyards the courtyards the item may touch, every other courtyard of the board missed
   *     for sure; null where they are unknown: without the courtyards of the board, or for copper
   *     the router may add, move or remove
   * @param areas optional map of rule-area names (lowercase) to intersection and containment
   *     results for {@code intersectsArea()} and {@code within()} evaluation; empty/null when
   *     unknown
   */
  public record Item(
      ItemType type,
      String netName,
      String netClass,
      String footprint,
      String padNumber,
      boolean smd,
      String libraryId,
      String renamedFrom,
      boolean inDiffPair,
      List<Courtyard> courtyards,
      Map<String, AreaRelation> areas) {

    /** Backward-compatible constructor without spatial rule-area map. */
    public Item(
        ItemType type,
        String netName,
        String netClass,
        String footprint,
        String padNumber,
        boolean smd,
        String libraryId,
        String renamedFrom,
        boolean inDiffPair,
        List<Courtyard> courtyards) {
      this(
          type,
          netName,
          netClass,
          footprint,
          padNumber,
          smd,
          libraryId,
          renamedFrom,
          inDiffPair,
          courtyards,
          null);
    }

    /** An item whose courtyards are unknown. */
    public Item(
        ItemType type,
        String netName,
        String netClass,
        String footprint,
        String padNumber,
        boolean smd,
        String libraryId,
        String renamedFrom,
        boolean inDiffPair) {
      this(
          type,
          netName,
          netClass,
          footprint,
          padNumber,
          smd,
          libraryId,
          renamedFrom,
          inDiffPair,
          null);
    }

    /** An item whose diff-pair membership is false. */
    public Item(
        ItemType type,
        String netName,
        String netClass,
        String footprint,
        String padNumber,
        boolean smd,
        String libraryId,
        String renamedFrom,
        List<Courtyard> courtyards) {
      this(
          type,
          netName,
          netClass,
          footprint,
          padNumber,
          smd,
          libraryId,
          renamedFrom,
          false,
          courtyards);
    }

    /** An item whose footprint, if any, has no known library identifier. */
    public Item(
        ItemType type,
        String netName,
        String netClass,
        String footprint,
        String padNumber,
        boolean smd) {
      this(type, netName, netClass, footprint, padNumber, smd, null);
    }

    /** An item whose footprint, if any, has a single possible reference. */
    public Item(
        ItemType type,
        String netName,
        String netClass,
        String footprint,
        String padNumber,
        boolean smd,
        String libraryId) {
      this(type, netName, netClass, footprint, padNumber, smd, libraryId, null, false, null);
    }

    /** An item with a possible renamed footprint reference, not marked as diff-pair. */
    public Item(
        ItemType type,
        String netName,
        String netClass,
        String footprint,
        String padNumber,
        boolean smd,
        String libraryId,
        String renamedFrom) {
      this(type, netName, netClass, footprint, padNumber, smd, libraryId, renamedFrom, false, null);
    }

    /** The item as it would be if its footprint had its other possible reference. */
    Item renamed() {
      return new Item(
          type,
          netName,
          netClass,
          renamedFrom,
          padNumber,
          smd,
          libraryId,
          null,
          inDiffPair,
          courtyards,
          areas);
    }
  }

  /**
   * The courtyard of a footprint that an item may touch.
   *
   * @param reference the reference of the footprint
   * @param libraryId its library identifier ({@code lib:name}), empty if unknown
   * @param front whether the item touches the front courtyard
   * @param back whether the item touches the back courtyard
   */
  public record Courtyard(String reference, String libraryId, Tri front, Tri back) {}

  /**
   * Relation between an item and a named KiCad rule area.
   *
   * @param intersects whether the item intersects the rule area
   * @param within whether the item is wholly contained within the rule area
   */
  public record AreaRelation(Tri intersects, Tri within) {}

  /** Whether a condition asks about the footprint of an item: its reference or library. */
  private static final Pattern FOOTPRINT_TEST =
      Pattern.compile("(?i)memberOfFootprint|\\.\\s*(reference|parent)\\b");

  /** Whether a condition asks about the courtyards an item touches. */
  private static final Pattern COURTYARD_TEST =
      Pattern.compile("(?i)\\b(intersects|inside)(front|back)?courtyard\\s*\\(");

  /** Whether a condition asks about rule areas an item intersects or lies within. */
  private static final Pattern AREA_TEST = Pattern.compile("(?i)\\b(intersectsarea|within)\\s*\\(");

  private static final Set<String> PROPERTIES =
      Set.of("netclass", "netname", "type", "pad_type", "reference", "parent", "pad_number");
  private static final Set<String> FUNCTIONS =
      Set.of(
          "memberoffootprint",
          "hasnetclass",
          "isplated",
          "indiffpair",
          "isdiffpair",
          "intersectscourtyard",
          "intersectsfrontcourtyard",
          "intersectsbackcourtyard",
          "insidecourtyard",
          "insidefrontcourtyard",
          "insidebackcourtyard",
          "intersectsarea",
          "within");

  private final String expression;
  private final Node root;
  private final List<String> unsupportedParts = new ArrayList<>();

  private KiCadRuleCondition(String expression) {
    this.expression = expression;
    Node parsed;
    try {
      Parser parser = new Parser(expression);
      parsed = parser.parseExpression();
      if (!parser.isFinished()) {
        throw new IllegalArgumentException("unexpected '" + parser.rest() + "'");
      }
    } catch (IllegalArgumentException e) {
      unsupportedParts.add("unparsable condition (" + e.getMessage() + ")");
      parsed = new Unknown();
    }
    this.root = parsed;
    root.collectUnsupported(unsupportedParts);
  }

  /** Parses a condition; a condition Freerouting cannot read evaluates to {@link Tri#UNKNOWN}. */
  public static KiCadRuleCondition parse(String expression) {
    return new KiCadRuleCondition(expression == null ? "" : expression.trim());
  }

  /** The text of the condition. */
  public String expression() {
    return expression;
  }

  /** The parts of the condition that always evaluate to {@link Tri#UNKNOWN}, for warnings. */
  public List<String> unsupportedParts() {
    return List.copyOf(unsupportedParts);
  }

  /** True if the condition asks about the footprint of an item (reference, parent, library). */
  public boolean testsTheFootprint() {
    return FOOTPRINT_TEST.matcher(expression).find();
  }

  /**
   * True if the condition asks about the courtyards an item touches ({@code intersectsCourtyard()}
   * and its variants), which are known only for the items whose {@link Item#courtyards()} are set.
   */
  public boolean testsTheCourtyard() {
    return COURTYARD_TEST.matcher(expression).find();
  }

  /** Whether the condition uses {@code intersectsArea()} or {@code within()}. */
  public boolean testsTheArea() {
    return AREA_TEST.matcher(expression).find();
  }

  /**
   * Evaluates the condition for a pair of items in both orders, as KiCad does. For a footprint
   * which may have two references ({@link Item#renamedFrom()}), the result is unknown where the two
   * references give different results.
   */
  public Tri evaluate(Item a, Item b) {
    if (expression.isEmpty()) {
      return Tri.TRUE;
    }
    Tri result = evaluateOnce(a, b);
    if (a.renamedFrom() != null) {
      result = agree(result, evaluateOnce(a.renamed(), b));
    }
    if (b.renamedFrom() != null) {
      result = agree(result, evaluateOnce(a, b.renamed()));
      if (a.renamedFrom() != null) {
        result = agree(result, evaluateOnce(a.renamed(), b.renamed()));
      }
    }
    return result;
  }

  /**
   * Evaluates the condition for a single item, as KiCad does for the constraints of one item (such
   * as {@code via_count}, {@code length}, {@code skew}, or {@code diff_pair_gap}): {@code B} is
   * then no item, and what it is asked about is unknown.
   */
  public Tri evaluate(Item a) {
    if (expression.isEmpty()) {
      return Tri.TRUE;
    }
    Tri result = truth(root.eval(a, null));
    if (a != null && a.renamedFrom() != null) {
      result = agree(result, truth(root.eval(a.renamed(), null)));
    }
    return result;
  }

  /** Alias for {@link #evaluate(Item)} used by high-speed rule translators. */
  public Tri evaluateSingle(Item a) {
    return evaluate(a);
  }

  private Tri evaluateOnce(Item a, Item b) {
    return truth(root.eval(a, b)).or(truth(root.eval(b, a)));
  }

  private static Tri agree(Tri first, Tri second) {
    return first == second ? first : Tri.UNKNOWN;
  }

  /**
   * A key such that two items with the same key give the same result in every evaluation of this
   * condition, whatever the other item is.
   */
  public String signature(Item item) {
    StringBuilder result = new StringBuilder();
    root.signature(item, result);
    if (item.renamedFrom() != null) {
      result.append('\u0002');
      root.signature(item.renamed(), result);
    }
    return result.toString();
  }

  /**
   * The parts of the condition that name a net class, a net or a footprint ({@code NetClass} or
   * {@code NetName} compared with a text, {@code memberOfFootprint()}, {@code hasNetclass()}) and
   * that no item of {@code items} satisfies. Such a name is most often misspelt or renamed: the
   * rule then silently applies nowhere (or, under {@code !=}, everywhere).
   */
  public List<String> namesMatchingNothing(Collection<Item> items) {
    List<Node> tests = new ArrayList<>();
    collectNameTests(root, tests);
    List<String> result = new ArrayList<>();
    for (Node test : tests) {
      boolean found = false;
      for (Item item : items) {
        if (nameTest(test, item) != Tri.FALSE) {
          found = true;
          break;
        }
      }
      if (!found) {
        result.add("'" + (test instanceof Compare c ? c.text() : ((Call) test).text()) + "'");
      }
    }
    return result;
  }

  /** The courtyard selectors of the condition, each with the sides it tests (f, b or both). */
  List<String> courtyardSelectors() {
    List<String> out = new ArrayList<>();
    collectCourtyardSelectors(root, out);
    return out;
  }

  /** Whether {@code selector}, as {@link #courtyardSelectors()} gives it, names the courtyard. */
  static Tri selects(String selector, Courtyard courtyard) {
    char sides = selector.charAt(0);
    Item item = new Item(ItemType.TRACK, "", "", null, null, false, null, null, List.of(courtyard));
    return courtyard(item, selector.substring(1), sides != 'b', sides != 'f');
  }

  private static void collectCourtyardSelectors(Node node, List<String> out) {
    switch (node) {
      case Or(Node left, Node right) -> {
        collectCourtyardSelectors(left, out);
        collectCourtyardSelectors(right, out);
      }
      case And(Node left, Node right) -> {
        collectCourtyardSelectors(left, out);
        collectCourtyardSelectors(right, out);
      }
      case Not(Node operand) -> collectCourtyardSelectors(operand, out);
      case Call c when c.name().endsWith("courtyard") && !c.args().isEmpty() -> {
        char sides = c.name().contains("front") ? 'f' : c.name().contains("back") ? 'b' : 'a';
        String selector = sides + c.args().getFirst();
        if (!out.contains(selector)) {
          out.add(selector);
        }
      }
      default -> {}
    }
  }

  private static void collectNameTests(Node node, List<Node> out) {
    switch (node) {
      case Or(Node left, Node right) -> {
        collectNameTests(left, out);
        collectNameTests(right, out);
      }
      case And(Node left, Node right) -> {
        collectNameTests(left, out);
        collectNameTests(right, out);
      }
      case Not(Node operand) -> collectNameTests(operand, out);
      case Compare c when isNameComparison(c) -> out.add(c);
      case Call c
          when ("memberoffootprint".equals(c.name()) || "hasnetclass".equals(c.name()))
              && !c.args().isEmpty()
              && !c.args().getFirst().startsWith("${") ->
          out.add(c);
      default -> {}
    }
  }

  private static boolean isNameComparison(Compare c) {
    if (!"==".equals(c.op()) && !"!=".equals(c.op())) {
      return false;
    }
    return (isNameProperty(c.left()) && c.right() instanceof Literal(Str _))
        || (isNameProperty(c.right()) && c.left() instanceof Literal(Str _));
  }

  private static boolean isNameProperty(Node node) {
    return node instanceof Member m && ("netclass".equals(m.name()) || "netname".equals(m.name()));
  }

  /** Whether the item has the name a name test asks for (an equality, whatever the operator). */
  private static Tri nameTest(Node test, Item item) {
    if (test instanceof Compare c) {
      return compare("==", c.left().eval(item, item), c.right().eval(item, item));
    }
    return truth(test.eval(item, item));
  }

  // ------------------------------------------------------------------------------------------
  // Values

  private sealed interface Value permits Bool, Str, Num, Prop, Undefined {}

  private record Bool(Tri value) implements Value {}

  private record Str(String value) implements Value {}

  private record Num(double value) implements Value {}

  /** A property of an item, compared with KiCad's own rules for that property. */
  private record Prop(String name, Item item) implements Value {}

  /** A value Freerouting does not know. */
  private record Undefined() implements Value {}

  private static Tri truth(Value value) {
    return switch (value) {
      case Bool b -> b.value();
      case Num n -> Tri.of(n.value() != 0);
      default -> Tri.UNKNOWN;
    };
  }

  /**
   * Whether the item is a pad whose number and plating are unknown: a pad without net that the
   * KiCad export wrote as a keepout of its footprint, not as a pin.
   */
  private static boolean unknownPad(Item item) {
    return item.type() == ItemType.PAD && item.padNumber() == null;
  }

  /**
   * Whether the item touches the front or the back courtyard of a footprint the selector names, as
   * KiCad 10 evaluates {@code intersectsCourtyard()} and its variants ({@code
   * intersectsCourtyardFunc}, {@code searchFootprintsNearItem} and {@code testFootprintSelector} in
   * {@code pcbexpr_functions.cpp}): {@code A} names the first item of the pair and {@code B} the
   * second, a footprint only if that item is one, which a copper item never is; a component class
   * is unknown; any other selector names the footprints whose reference, or with a {@code :} whose
   * library identifier, it matches with {@code wxString::Matches}.
   */
  private static Tri courtyard(Item item, String selector, boolean front, boolean back) {
    if (selector.isEmpty() || "A".equals(selector) || "B".equals(selector)) {
      return Tri.FALSE;
    }
    if (item.courtyards() == null) {
      return Tri.UNKNOWN;
    }
    boolean componentClass = isClassSelector(selector);
    Tri result = Tri.FALSE;
    for (Courtyard courtyard : item.courtyards()) {
      Tri selected =
          componentClass
              ? Tri.UNKNOWN
              : Tri.of(
                  matches(selector, courtyard.reference(), true)
                      || (selector.indexOf(':') >= 0
                          && matches(selector, courtyard.libraryId(), true)));
      Tri touched = (front ? courtyard.front() : Tri.FALSE).or(back ? courtyard.back() : Tri.FALSE);
      result = result.or(selected.and(touched));
    }
    return result;
  }

  /** Whether a footprint selector names a component class: {@code ${CLASS:name}}. */
  private static boolean isClassSelector(String selector) {
    return selector.startsWith("$")
        && selector.endsWith("}")
        && selector.toUpperCase(Locale.ROOT).startsWith("${CLASS:");
  }

  /** Whether the value of a property is unknown for the item. */
  private static boolean unknownProperty(Prop prop) {
    return ("pad_number".equals(prop.name()) || "pad_type".equals(prop.name()))
        && unknownPad(prop.item());
  }

  /** The value of a property for an item; null if the item does not have the property. */
  private static String propertyText(String name, Item item) {
    boolean pad = item.type() == ItemType.PAD;
    return switch (name) {
      case "netclass" -> item.netClass();
      case "netname" -> item.netName();
      case "type" -> item.type().kicadName;
      case "pad_type" -> pad ? (item.smd() ? "SMD" : "Through-hole") : null;
      case "reference", "pad_number" ->
          pad ? ("reference".equals(name) ? item.footprint() : item.padNumber()) : null;
      // the parent of a track is the board, named by its UUID: it never equals a reference
      case "parent" -> pad ? item.footprint() : "\u0000board";
      default -> null;
    };
  }

  /** The compiled wildcard patterns, which come from rules files and are few. */
  private static final Map<String, Pattern> WILDCARDS = new ConcurrentHashMap<>();

  private static final Map<String, Pattern> CASE_SENSITIVE_WILDCARDS = new ConcurrentHashMap<>();

  private static boolean matches(String pattern, String text) {
    return matches(pattern, text, false);
  }

  private static boolean matches(String pattern, String text, boolean caseSensitive) {
    if (pattern.indexOf('*') < 0 && pattern.indexOf('?') < 0) {
      return caseSensitive ? pattern.equals(text) : pattern.equalsIgnoreCase(text);
    }
    Map<String, Pattern> cache = caseSensitive ? CASE_SENSITIVE_WILDCARDS : WILDCARDS;
    return cache
        .computeIfAbsent(pattern, glob -> wildcard(glob, caseSensitive))
        .matcher(text)
        .matches();
  }

  /** A KiCad wildcard ({@code *} and {@code ?}) as a case-insensitive regular expression. */
  static Pattern wildcard(String glob) {
    return wildcard(glob, false);
  }

  /** A KiCad wildcard ({@code *} and {@code ?}) as a regular expression. */
  static Pattern wildcard(String glob, boolean caseSensitive) {
    StringBuilder regex = new StringBuilder();
    for (char c : glob.toCharArray()) {
      switch (c) {
        case '*' -> regex.append(".*");
        case '?' -> regex.append('.');
        default -> regex.append(Pattern.quote(String.valueOf(c)));
      }
    }
    int flags = Pattern.DOTALL | (caseSensitive ? 0 : Pattern.CASE_INSENSITIVE);
    return Pattern.compile(regex.toString(), flags);
  }

  private static List<String> constituents(String netClass) {
    List<String> result = new ArrayList<>();
    for (String part : netClass.split(",")) {
      result.add(part.trim());
    }
    return result;
  }

  /** {@code property == literal}, or null if the item does not have the property. */
  private static Boolean propertyEquals(Prop prop, String literal) {
    String text = propertyText(prop.name(), prop.item());
    if (text == null) {
      return null;
    }
    if ("netclass".equals(prop.name())) {
      for (String constituent : constituents(text)) {
        if (matches(literal, constituent)) {
          return true;
        }
      }
    }
    return matches(literal, text);
  }

  private static Tri compare(String op, Value left, Value right) {
    if (left instanceof Str && right instanceof Prop) {
      return compare(op, right, left);
    }
    boolean equality = "==".equals(op) || "!=".equals(op);
    if (equality
        && ((left instanceof Prop p && unknownProperty(p))
            || (right instanceof Prop q && unknownProperty(q)))) {
      return Tri.UNKNOWN;
    }
    if (left instanceof Prop p && right instanceof Str s && equality) {
      Boolean equal = propertyEquals(p, s.value());
      if (equal == null) {
        return Tri.FALSE; // KiCad: an undefined value is neither equal nor unequal
      }
      return Tri.of(equal == "==".equals(op));
    }
    if (left instanceof Prop p && right instanceof Prop q && equality) {
      String a = propertyText(p.name(), p.item());
      String b = propertyText(q.name(), q.item());
      if (a == null || b == null) {
        return Tri.FALSE;
      }
      return Tri.of(a.equalsIgnoreCase(b) == "==".equals(op));
    }
    if (left instanceof Str a && right instanceof Str b && equality) {
      return Tri.of(matches(b.value(), a.value()) == "==".equals(op));
    }
    if (left instanceof Num a && right instanceof Num b) {
      return Tri.of(
          switch (op) {
            case "==" -> a.value() == b.value();
            case "!=" -> a.value() != b.value();
            case "<" -> a.value() < b.value();
            case ">" -> a.value() > b.value();
            case "<=" -> a.value() <= b.value();
            default -> a.value() >= b.value();
          });
    }
    return Tri.UNKNOWN;
  }

  // ------------------------------------------------------------------------------------------
  // Syntax tree

  private sealed interface Node permits Or, And, Not, Compare, Member, Call, Literal, Unknown {
    Value eval(Item a, Item b);

    default void collectUnsupported(List<String> out) {}

    default void signature(Item item, StringBuilder out) {}
  }

  private record Or(Node left, Node right) implements Node {
    @Override
    public Value eval(Item a, Item b) {
      return new Bool(truth(left.eval(a, b)).or(truth(right.eval(a, b))));
    }

    @Override
    public void collectUnsupported(List<String> out) {
      left.collectUnsupported(out);
      right.collectUnsupported(out);
    }

    @Override
    public void signature(Item item, StringBuilder out) {
      left.signature(item, out);
      right.signature(item, out);
    }
  }

  private record And(Node left, Node right) implements Node {
    @Override
    public Value eval(Item a, Item b) {
      return new Bool(truth(left.eval(a, b)).and(truth(right.eval(a, b))));
    }

    @Override
    public void collectUnsupported(List<String> out) {
      left.collectUnsupported(out);
      right.collectUnsupported(out);
    }

    @Override
    public void signature(Item item, StringBuilder out) {
      left.signature(item, out);
      right.signature(item, out);
    }
  }

  private record Not(Node operand) implements Node {
    @Override
    public Value eval(Item a, Item b) {
      return new Bool(truth(operand.eval(a, b)).not());
    }

    @Override
    public void collectUnsupported(List<String> out) {
      operand.collectUnsupported(out);
    }

    @Override
    public void signature(Item item, StringBuilder out) {
      operand.signature(item, out);
    }
  }

  private record Compare(String op, Node left, Node right, String text) implements Node {
    @Override
    public Value eval(Item a, Item b) {
      return new Bool(compare(op, left.eval(a, b), right.eval(a, b)));
    }

    @Override
    public void collectUnsupported(List<String> out) {
      int before = out.size();
      left.collectUnsupported(out);
      right.collectUnsupported(out);
      boolean equality = "==".equals(op) || "!=".equals(op);
      boolean textual = isText(left) && isText(right);
      boolean numeric = left instanceof Literal(Num _) && right instanceof Literal(Num _);
      if (out.size() == before && !(equality && textual) && !numeric) {
        out.add("'" + text + "' (comparison not known to Freerouting)");
      }
    }

    private static boolean isText(Node node) {
      return node instanceof Member || node instanceof Literal(Str _);
    }

    @Override
    public void signature(Item item, StringBuilder out) {
      // A property compared with a literal gives one result per item; a property compared with
      // a property of the other item needs the value itself.
      if (left instanceof Member m && right instanceof Member n) {
        out.append(m.text(item)).append('\u0001').append(n.text(item)).append('\u0001');
      } else {
        out.append(truth(eval(item, item)).ordinal());
        left.signature(item, out);
        right.signature(item, out);
      }
    }
  }

  /** {@code A.Property} or {@code B.Property}. */
  private record Member(boolean sideA, String name, String text) implements Node {
    @Override
    public Value eval(Item a, Item b) {
      Item item = sideA ? a : b;
      if (item == null || !PROPERTIES.contains(name)) {
        return new Undefined();
      }
      return new Prop(name, item);
    }

    String text(Item item) {
      if (unknownProperty(new Prop(name, item))) {
        return "\u0003";
      }
      String value = PROPERTIES.contains(name) ? propertyText(name, item) : null;
      return value == null ? "\u0000" : value.toLowerCase(Locale.ROOT);
    }

    @Override
    public void collectUnsupported(List<String> out) {
      if (!PROPERTIES.contains(name)) {
        out.add("'" + text + "' (property not known to Freerouting)");
      }
    }
  }

  /** {@code A.function('argument')}. */
  private record Call(boolean sideA, String name, List<String> args, String text) implements Node {
    @Override
    public Value eval(Item a, Item b) {
      Item item = sideA ? a : b;
      if (item == null) {
        return new Undefined();
      }
      boolean pad = item.type() == ItemType.PAD;
      String arg = args.isEmpty() ? "" : args.getFirst();
      return new Bool(
          switch (name) {
            case "memberoffootprint" -> {
              if (arg.startsWith("${")) {
                yield Tri.UNKNOWN; // component class selector
              }
              // KiCad tests the library identifier (case-sensitively) when the selector has a ':',
              // and the reference otherwise, both with wxString::Matches (testFootprintSelector in
              // pcbexpr_functions.cpp)
              if (arg.indexOf(':') >= 0) {
                yield Tri.of(
                    pad && item.libraryId() != null && matches(arg, item.libraryId(), true));
              }
              yield Tri.of(pad && item.footprint() != null && matches(arg, item.footprint(), true));
            }
            case "hasnetclass" -> {
              // NETCLASS::ContainsNetclassWithName: wxString::Matches on each constituent
              boolean found = false;
              for (String constituent : constituents(item.netClass())) {
                found |= matches(arg, constituent, true);
              }
              yield Tri.of(found);
            }
            case "isplated" ->
                unknownPad(item)
                    ? Tri.UNKNOWN
                    : Tri.of(item.type() == ItemType.VIA || (pad && !item.smd()));
            case "indiffpair", "isdiffpair" -> Tri.of(item.inDiffPair());
            // KiCad registers insideCourtyard() and its variants as the same functions
            case "intersectscourtyard", "insidecourtyard" -> courtyard(item, arg, true, true);
            case "intersectsfrontcourtyard", "insidefrontcourtyard" ->
                courtyard(item, arg, true, false);
            case "intersectsbackcourtyard", "insidebackcourtyard" ->
                courtyard(item, arg, false, true);
            case "intersectsarea", "within" -> {
              if (item.areas() == null || item.areas().isEmpty()) {
                yield Tri.UNKNOWN;
              }
              AreaRelation relation = item.areas().get(arg.toLowerCase(Locale.ROOT));
              if (relation == null) {
                yield Tri.UNKNOWN;
              }
              yield "within".equals(name) ? relation.within() : relation.intersects();
            }
            default -> Tri.UNKNOWN;
          });
    }

    @Override
    public void collectUnsupported(List<String> out) {
      if (!FUNCTIONS.contains(name)) {
        out.add("'" + text + "' (function not known to Freerouting)");
      } else if ("memberoffootprint".equals(name)
          && !args.isEmpty()
          && args.getFirst().startsWith("${")) {
        out.add("'" + text + "' (component class selector)");
      } else if (name.endsWith("courtyard")
          && !args.isEmpty()
          && isClassSelector(args.getFirst())) {
        out.add("'" + text + "' (component class selector)");
      }
    }

    @Override
    public void signature(Item item, StringBuilder out) {
      out.append(truth(eval(item, item)).ordinal());
    }
  }

  private record Literal(Value value) implements Node {
    @Override
    public Value eval(Item a, Item b) {
      return value;
    }
  }

  /** A part of the expression Freerouting does not evaluate. */
  private record Unknown() implements Node {
    @Override
    public Value eval(Item a, Item b) {
      return new Undefined();
    }
  }

  // ------------------------------------------------------------------------------------------
  // Parser

  /** Parses a numeric value with a KiCad unit into micrometres; null if it is not one. */
  static Double parseLength(String text, List<String> warnings) {
    Parser parser = new Parser(text);
    try {
      Node node = parser.parseExpression();
      if (parser.isFinished() && node.eval(null, null) instanceof Num n) {
        if (!parser.sawUnit) {
          warnings.add("value '" + text + "' has no unit and is read as millimetres");
        }
        return n.value();
      }
    } catch (IllegalArgumentException | NullPointerException e) {
      // not a constant length
    }
    return null;
  }

  private static final class Parser {
    private final String text;
    private int pos;
    boolean sawUnit;

    Parser(String text) {
      this.text = text;
    }

    boolean isFinished() {
      skipSpaces();
      return pos >= text.length();
    }

    String rest() {
      return text.substring(pos);
    }

    private void skipSpaces() {
      while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
        pos++;
      }
    }

    private boolean accept(String token) {
      skipSpaces();
      if (text.startsWith(token, pos)) {
        pos += token.length();
        return true;
      }
      return false;
    }

    Node parseExpression() {
      Node left = parseAnd();
      while (accept("||")) {
        left = new Or(left, parseAnd());
      }
      return left;
    }

    private Node parseAnd() {
      Node left = parseUnary();
      while (accept("&&")) {
        left = new And(left, parseUnary());
      }
      return left;
    }

    private Node parseUnary() {
      skipSpaces();
      if (pos < text.length() && text.charAt(pos) == '!' && !text.startsWith("!=", pos)) {
        pos++;
        return new Not(parseUnary());
      }
      return parseComparison();
    }

    private Node parseComparison() {
      int start = pos;
      Node left = parseSum();
      for (String op : List.of("==", "!=", "<=", ">=", "<", ">")) {
        if (accept(op)) {
          Node right = parseSum();
          return new Compare(op, left, right, text.substring(start, pos).trim());
        }
      }
      return left;
    }

    private Node parseSum() {
      Node left = parseProduct();
      while (true) {
        skipSpaces();
        if (accept("+")) {
          left = arithmetic(left, parseProduct(), '+');
        } else if (pos < text.length() && text.charAt(pos) == '-') {
          pos++;
          left = arithmetic(left, parseProduct(), '-');
        } else {
          return left;
        }
      }
    }

    private Node parseProduct() {
      Node left = parsePrimary();
      while (true) {
        if (accept("*")) {
          left = arithmetic(left, parsePrimary(), '*');
        } else if (accept("/")) {
          left = arithmetic(left, parsePrimary(), '/');
        } else {
          return left;
        }
      }
    }

    /** Folds arithmetic on constants; anything else is unknown. */
    private static Node arithmetic(Node left, Node right, char op) {
      if (left instanceof Literal(Num a) && right instanceof Literal(Num b)) {
        double value =
            switch (op) {
              case '+' -> a.value() + b.value();
              case '-' -> a.value() - b.value();
              case '*' -> a.value() * b.value();
              default -> a.value() / b.value();
            };
        return new Literal(new Num(value));
      }
      return new Unknown();
    }

    private Node parsePrimary() {
      skipSpaces();
      if (pos >= text.length()) {
        throw new IllegalArgumentException("unexpected end");
      }
      char c = text.charAt(pos);
      if (c == '(') {
        pos++;
        Node inner = parseExpression();
        if (!accept(")")) {
          throw new IllegalArgumentException("missing ')'");
        }
        return inner;
      }
      if (c == '\'' || c == '"') {
        return new Literal(new Str(parseString()));
      }
      if (c == '-') {
        pos++;
        Node operand = parsePrimary();
        return arithmetic(new Literal(new Num(0)), operand, '-');
      }
      if (Character.isDigit(c) || c == '.') {
        return parseNumber();
      }
      if (Character.isLetter(c) || c == '_') {
        int start = pos;
        String object = parseIdentifier();
        if (!accept(".")) {
          return new Unknown(); // a bare identifier (e.g. a layer name)
        }
        String member = parseIdentifier();
        boolean sideA = "A".equals(object) || "AB".equals(object);
        boolean known = sideA || "B".equals(object);
        if (accept("(")) {
          List<String> args = new ArrayList<>();
          if (!accept(")")) {
            do {
              skipSpaces();
              if (pos < text.length() && (text.charAt(pos) == '\'' || text.charAt(pos) == '"')) {
                args.add(parseString());
              } else {
                parseSum();
                args.add("");
              }
            } while (accept(","));
            if (!accept(")")) {
              throw new IllegalArgumentException("missing ')'");
            }
          }
          String callText = text.substring(start, pos);
          String name = known ? member.toLowerCase(Locale.ROOT) : "?" + object;
          return new Call(sideA, name, args, callText);
        }
        String memberText = text.substring(start, pos);
        return new Member(
            sideA, known ? member.toLowerCase(Locale.ROOT) : "?" + object, memberText);
      }
      throw new IllegalArgumentException("unexpected '" + c + "'");
    }

    private String parseIdentifier() {
      skipSpaces();
      int start = pos;
      while (pos < text.length()
          && (Character.isLetterOrDigit(text.charAt(pos)) || text.charAt(pos) == '_')) {
        pos++;
      }
      if (start == pos) {
        throw new IllegalArgumentException("identifier expected");
      }
      return text.substring(start, pos);
    }

    private String parseString() {
      char quote = text.charAt(pos++);
      StringBuilder result = new StringBuilder();
      while (pos < text.length() && text.charAt(pos) != quote) {
        result.append(text.charAt(pos++));
      }
      if (pos >= text.length()) {
        throw new IllegalArgumentException("unterminated string");
      }
      pos++;
      return result.toString();
    }

    /** A number with an optional KiCad length unit, in micrometres (millimetres if none). */
    private Node parseNumber() {
      int start = pos;
      while (pos < text.length()
          && (Character.isDigit(text.charAt(pos)) || text.charAt(pos) == '.')) {
        pos++;
      }
      double value;
      try {
        value = Double.parseDouble(text.substring(start, pos));
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("bad number");
      }
      skipSpaces();
      int unitStart = pos;
      while (pos < text.length() && Character.isLetter(text.charAt(pos))) {
        pos++;
      }
      String unit = text.substring(unitStart, pos).toLowerCase(Locale.ROOT);
      double scale =
          switch (unit) {
            case "", "mm" -> 1000.0;
            case "mil", "mils", "thou" -> 25.4;
            case "in", "inch" -> 25400.0;
            case "um" -> 1.0;
            default -> Double.NaN;
          };
      if (Double.isNaN(scale)) {
        return new Unknown(); // deg, ps, fs...: not a length
      }
      sawUnit |= !unit.isEmpty();
      return new Literal(new Num(value * scale));
    }
  }

  /** The names of the supported properties and functions, for documentation and tests. */
  static Set<String> supportedNames() {
    Set<String> result = new LinkedHashSet<>(PROPERTIES);
    result.addAll(FUNCTIONS);
    return result;
  }
}
