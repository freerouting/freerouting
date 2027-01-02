package app.freerouting.io.kicad;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.ObstacleArea;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.FixedState;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.geometry.planar.Circle;
import app.freerouting.io.kicad.KiCadRuleCondition.ItemType;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import app.freerouting.rules.ClearanceMatrix;
import app.freerouting.rules.DefaultItemClearanceClasses.ItemClass;
import app.freerouting.rules.Net;
import app.freerouting.rules.NetClass;
import app.freerouting.rules.ViaInfo;
import app.freerouting.rules.ViaRule;
import app.freerouting.settings.FeatureFlagsSettings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies the clearance rules of a KiCad {@code .kicad_dru} file to a board loaded from a Specctra
 * design that KiCad exported without them.
 *
 * <p>The copper items of the board (pins, and per net its traces, vias and conduction areas) are
 * sorted into groups that every rule condition treats alike. For each pair of groups and each
 * layer, the rules are applied as KiCad applies them: the last matching rule sets the clearance,
 * and without a matching rule the clearance of the design (net classes) stays. KiCad keeps one rule
 * list per constraint type, so the creepage is evaluated the same way on its own (the last matching
 * rule that sets a creepage) and the larger of the two is used: a later rule that sets only a
 * clearance does not lower the creepage of an earlier one. Between two pads the creepage is left to
 * KiCad: Freerouting neither moves pads nor models the slots that lengthen the creepage path
 * between them, so the straight-line creepage would only report pads that KiCad accepts. A group
 * whose clearances change gets its own clearance class, a copy of the class it had; a net class
 * whose nets end up in different groups is split, with copies of its via rule. Groups that behave
 * the same share one class.
 *
 * <p>A {@code via_count} rule with a maximum of 0 (an RF or other net that must stay on one layer)
 * takes the vias away from the nets it applies to: their net class, or a copy of it holding only
 * them, gets a via rule without vias, and the router leaves unrouted what it cannot connect on one
 * layer. KiCad counts the vias that match the rule, so the condition is evaluated for a via of each
 * net, and the last matching rule sets the limit. A maximum above 0 is not translated.
 *
 * <p>Where a condition cannot be evaluated (see {@link KiCadRuleCondition}), the rule is taken as
 * matching wherever it may match and the largest of the possible clearances is used: the board is
 * never less strict than KiCad, only more. Everything that is not translated is reported in {@link
 * Result#warnings()}.
 *
 * <p>Given the courtyards of the KiCad board ({@link KiCadCourtyards}), the courtyard functions
 * ({@code intersectsCourtyard()} and its variants) are evaluated for the copper the router leaves
 * where it is: the pins, the zones, and the traces and vias the design fixes. The courtyards such
 * an item touches join the group it falls in, so that a fixed trace inside a courtyard can get a
 * clearance class of its own. For the traces and vias the router may add, move or remove, they stay
 * unknown, except that traces the router adds inside a courtyard may get the lower clearance the
 * rules allow there ({@link app.freerouting.rules.AreaTraceRules}).
 *
 * <p>When a {@code track_width} rule tests a courtyard, the track width rules are translated too:
 * the net classes get the width outside the courtyards, and the router may narrow traces inside
 * them.
 */
public final class KiCadDesignRulesTranslator {

  /** Name suffix of the clearance classes, via infos and via rules made by the translation. */
  public static final String SUFFIX = "#dru";

  /**
   * What the translation did.
   *
   * @param translatedRules the clearance rules applied to the board
   * @param addedClearanceClasses the number of clearance classes added
   * @param splitNetClasses for each split net class, the names of its parts
   * @param netClassesWithoutVias the net classes whose vias a {@code via_count} rule took away
   * @param warnings what is not translated, or translated more strictly than written
   */
  public record Result(
      int translatedRules,
      int addedClearanceClasses,
      Map<String, List<String>> splitNetClasses,
      List<String> netClassesWithoutVias,
      List<String> warnings,
      int translatedHighSpeedRules,
      int translatedWidthRules) {

    /** Backward-compatible constructor without track width rule count. */
    public Result(
        int translatedRules,
        int addedClearanceClasses,
        Map<String, List<String>> splitNetClasses,
        List<String> netClassesWithoutVias,
        List<String> warnings,
        int translatedHighSpeedRules) {
      this(
          translatedRules,
          addedClearanceClasses,
          splitNetClasses,
          netClassesWithoutVias,
          warnings,
          translatedHighSpeedRules,
          0);
    }

    /** Backward-compatible constructor without high-speed rule count. */
    public Result(
        int translatedRules,
        int addedClearanceClasses,
        Map<String, List<String>> splitNetClasses,
        List<String> netClassesWithoutVias,
        List<String> warnings) {
      this(
          translatedRules,
          addedClearanceClasses,
          splitNetClasses,
          netClassesWithoutVias,
          warnings,
          0);
    }

    /** Backward-compatible constructor without netClassesWithoutVias or high-speed rule count. */
    public Result(
        int translatedRules,
        int addedClearanceClasses,
        Map<String, List<String>> splitNetClasses,
        List<String> warnings) {
      this(translatedRules, addedClearanceClasses, splitNetClasses, List.of(), warnings, 0);
    }
  }

  private enum Kind {
    TRACE,
    VIA,
    PIN,
    AREA,
    /** A pad without net that the KiCad export wrote as a round keepout of its footprint. */
    PAD_KEEPOUT
  }

  /**
   * A set of copper items with the same kind, net, clearance class and KiCad attributes: {@code
   * owner} is the item id of a pin, the component id of a pad keepout, else 0; {@code courtyards}
   * those the items may touch, null where unknown.
   */
  private record EntityKey(
      Kind kind,
      int net,
      int clearanceClass,
      int owner,
      List<KiCadRuleCondition.Courtyard> courtyards) {}

  private record Entity(EntityKey key, KiCadRuleCondition.Item item) {}

  /**
   * A minimum clearance or creepage of a rule, in board units. The rules of each type are evaluated
   * on their own, as KiCad does: a rule that sets both gives one of each.
   */
  private record ClearanceRule(
      String name, boolean[] layers, KiCadRuleCondition condition, int value, boolean creepage) {}

  /** A via count rule: {@code noVia} if it allows no via, as translated. */
  private record ViaCountRule(String name, KiCadRuleCondition condition, boolean noVia) {}

  /** The via count rules, in file order. */
  private final List<ViaCountRule> viaCountRules = new ArrayList<>();

  /** The {@code disallow via} rules, evaluated independently from {@code viaCountRules}. */
  private final List<ViaCountRule> disallowViaRules = new ArrayList<>();

  /** The components with a pad exported as a keepout, in the order found. */
  private final Set<String> padKeepoutComponents = new LinkedHashSet<>();

  /** The components the KiCad export may have renamed, with the reference they may have had. */
  private final Map<String, String> renamed;

  private final BasicBoard board;
  private final ClearanceMatrix matrix;
  private final int layerCount;
  private final List<String> warnings = new ArrayList<>();

  /** The number of KiCad rules translated: a rule may give a clearance and a creepage. */
  private int translatedRules;

  /** The creepage rules that would have raised the clearance between two pads, by name. */
  private final Set<String> padCreepageRules = new TreeSet<>();

  /** The courtyards of the KiCad board, null without them. */
  private final KiCadCourtyards courtyards;

  private final KiCadLayerNames layerNames;

  /** The courtyards the items touch, null unless the courtyards are known and a rule tests one. */
  private KiCadCourtyardContacts contacts;

  /** The courtyard areas for routed traces, null without them. */
  private KiCadCourtyardAreas areas;

  private final List<KiCadCourtyardAreas.WidthRule> widthRules = new ArrayList<>();
  private int translatedWidthRules;
  private boolean areaWidths;
  private Map<Integer, int[]> outsideHalfWidths = Map.of();

  private KiCadDesignRulesTranslator(
      BasicBoard board, KiCadCourtyards courtyards, KiCadLayerNames layerNames) {
    this.board = board;
    this.matrix = board.rules.clearanceMatrix;
    this.layerCount = matrix.getLayerCount();
    this.courtyards = courtyards;
    this.layerNames = layerNames == null ? KiCadLayerNames.empty() : layerNames;
    List<String> names = new ArrayList<>();
    for (Component component : board.components.getAll()) {
      if (component != null && component.name != null) {
        names.add(component.name);
      }
    }
    this.renamed = possiblyRenamed(names);
  }

  private static final Pattern RENAMED = Pattern.compile("(.+)_\\d+");

  /**
   * The components whose name may not be their KiCad reference, with the reference they may have.
   * The KiCad DSN export makes component names unique, ignoring case, by appending {@code _1},
   * {@code _2}... to a reference already taken ({@code specctra_export.cpp}): a component {@code
   * P1_1} on a board that also has a {@code P1} may be a second {@code P1}, or a real {@code P1_1}.
   */
  static Map<String, String> possiblyRenamed(Iterable<String> componentNames) {
    Set<String> taken = new HashSet<>();
    for (String name : componentNames) {
      taken.add(name.toLowerCase(Locale.ROOT));
    }
    Map<String, String> result = new LinkedHashMap<>();
    for (String name : componentNames) {
      Matcher matcher = RENAMED.matcher(name);
      if (matcher.matches() && taken.contains(matcher.group(1).toLowerCase(Locale.ROOT))) {
        result.put(name, matcher.group(1));
      }
    }
    return result;
  }

  /** Applies the clearance rules to the board, without the courtyards of the KiCad board. */
  public static Result apply(BasicBoard board, KiCadDesignRules designRules) {
    return apply(board, designRules, null);
  }

  /**
   * Applies the clearance rules to the board.
   *
   * @param courtyards the courtyards of the footprints of the KiCad board, against which the
   *     courtyard functions are evaluated for the copper whose place the router does not change;
   *     null if unknown
   */
  public static Result apply(
      BasicBoard board, KiCadDesignRules designRules, KiCadCourtyards courtyards) {
    return apply(board, designRules, courtyards, KiCadLayerNames.empty());
  }

  /**
   * Applies the clearance rules to the board. {@code layerNames} maps a layer named in the rule
   * file to the name of that layer in the design.
   */
  public static Result apply(
      BasicBoard board,
      KiCadDesignRules designRules,
      KiCadCourtyards courtyards,
      KiCadLayerNames layerNames) {
    return new KiCadDesignRulesTranslator(board, courtyards, layerNames).run(designRules);
  }

  private Result run(KiCadDesignRules designRules) {
    String source = designRules.sourceName();
    for (String warning : designRules.warnings()) {
      warnings.add(source + ": " + warning);
    }
    areaWidths =
        courtyards != null
            && designRules.rules().stream()
                .anyMatch(
                    r ->
                        r.trackWidth() != null
                            && !r.ignored()
                            && r.condition() != null
                            && r.condition().testsTheCourtyard());
    List<ClearanceRule> rules = clearanceRules(designRules);
    if (courtyards != null
        && (areaWidths
            || rules.stream()
                .anyMatch(r -> r.condition() != null && r.condition().testsTheCourtyard()))) {
      contacts = new KiCadCourtyardContacts(board, courtyards);
      List<String> unused = contacts.unusedCourtyards();
      if (!unused.isEmpty()) {
        warnings.add(
            courtyards.sourceName()
                + ": the courtyards of "
                + String.join(", ", unused)
                + " do not close into outlines, or have a Bézier curve or a hole: the courtyard"
                + " functions are unknown for them");
      }
    }
    if (contacts != null) {
      List<KiCadRuleCondition> scoped = new ArrayList<>();
      for (ClearanceRule rule : rules) {
        if (rule.condition() != null && rule.condition().testsTheCourtyard()) {
          scoped.add(rule.condition());
        }
      }
      areas =
          new KiCadCourtyardAreas(
              board,
              courtyards,
              widthRules,
              scoped,
              net -> kicadClassName(net.getNetClass()),
              warnings);
      outsideHalfWidths = areas.outsideHalfWidths();
    }
    // before the clearances may split the net classes, which the conditions name
    List<Net> netsWithoutVias = netsWithoutVias();
    int translatedHighSpeed =
        KiCadHighSpeedRulesTranslator.apply(board, designRules, warnings, layerNames);
    resetSmdToSmdClearance();
    warnImageKeepouts();
    warnDuplicateReferences();
    if (rules.isEmpty()) {
      List<String> withoutVias = takeVias(netsWithoutVias);
      finishAreas();
      return new Result(
          0,
          0,
          Map.of(),
          withoutVias,
          List.copyOf(warnings),
          translatedHighSpeed,
          translatedWidthRules);
    }
    if (!renamed.isEmpty()
        && rules.stream()
            .anyMatch(r -> r.condition() != null && r.condition().testsTheFootprint())) {
      warnings.add(
          source
              + ": "
              + String.join(", ", renamed.keySet())
              + " may be duplicate references renamed by the KiCad export: the rules that test the"
              + " footprint are applied to them wherever they may match");
    }

    // 1. The copper items, by entity
    Map<EntityKey, Entity> entities = new LinkedHashMap<>();
    Map<Item, EntityKey> itemEntities = new LinkedHashMap<>();
    collectEntities(entities, itemEntities);
    warnNamesMatchingNothing(rules, designRules.rules(), entities.values());

    // 2. Cells: entities that every condition treats alike, with the same clearance class; with
    // creepage rules, the pads apart from the other copper (see customClearance)
    boolean creepageRules = rules.stream().anyMatch(ClearanceRule::creepage);
    List<Entity> entityList = new ArrayList<>(entities.values());
    Map<String, Integer> cellOfSignature = new LinkedHashMap<>();
    List<Entity> cellRepresentatives = new ArrayList<>();
    Map<EntityKey, Integer> cellOfEntity = new HashMap<>();
    for (Entity entity : entityList) {
      StringBuilder signature = new StringBuilder().append(entity.key().clearanceClass());
      if (creepageRules) {
        signature.append(isPad(entity.key().kind()) ? 'P' : 'C');
      }
      for (ClearanceRule rule : rules) {
        signature.append('|');
        if (rule.condition() != null) {
          signature.append(rule.condition().signature(entity.item()));
        }
      }
      int cell =
          cellOfSignature.computeIfAbsent(
              signature.toString(),
              s -> {
                cellRepresentatives.add(entity);
                return cellRepresentatives.size() - 1;
              });
      cellOfEntity.put(entity.key(), cell);
    }

    // 3. The clearance KiCad requires between two cells, where it differs from the design
    int cells = cellRepresentatives.size();
    int[][][] custom = new int[cells][cells][];
    for (int i = 0; i < cells; i++) {
      for (int j = i; j < cells; j++) {
        int[] values =
            customClearance(rules, cellRepresentatives.get(i), cellRepresentatives.get(j));
        custom[i][j] = values;
        custom[j][i] = values;
      }
    }

    Map<List<Integer>, int[][]> inside =
        areas == null || areas.groups.isEmpty()
            ? Map.of()
            : insideClearances(rules, entityList, cellOfEntity, cellRepresentatives, custom);

    // 4. Groups of cells with the same clearance class and the same clearances to every cell
    Map<String, Integer> groupOfSignature = new LinkedHashMap<>();
    int[] groupOfCell = new int[cells];
    List<Integer> groupFirstCell = new ArrayList<>();
    for (int i = 0; i < cells; i++) {
      StringBuilder signature =
          new StringBuilder().append(cellRepresentatives.get(i).key().clearanceClass());
      for (int j = 0; j < cells; j++) {
        signature.append('|').append(custom[i][j] == null ? "" : Arrays.toString(custom[i][j]));
      }
      final int cell = i;
      groupOfCell[i] =
          groupOfSignature.computeIfAbsent(
              signature.toString(),
              s -> {
                groupFirstCell.add(cell);
                return groupFirstCell.size() - 1;
              });
    }

    // 5. A new clearance class for each group whose clearances change
    int groups = groupFirstCell.size();
    int[] classOfGroup = new int[groups];
    int added = 0;
    for (int g = 0; g < groups; g++) {
      int cell = groupFirstCell.get(g);
      int base = cellRepresentatives.get(cell).key().clearanceClass();
      boolean changed = false;
      for (int j = 0; j < cells && !changed; j++) {
        changed = custom[cell][j] != null;
      }
      classOfGroup[g] = changed ? copyClass(base) : base;
      added += changed ? 1 : 0;
    }
    for (int g = 0; g < groups; g++) {
      for (int h = g; h < groups; h++) {
        int[] values = custom[groupFirstCell.get(g)][groupFirstCell.get(h)];
        if (values == null) {
          continue;
        }
        for (int layer = 0; layer < layerCount; layer++) {
          if (values[layer] >= 0) {
            matrix.setValue(classOfGroup[g], classOfGroup[h], layer, values[layer]);
            matrix.setValue(classOfGroup[h], classOfGroup[g], layer, values[layer]);
          }
        }
      }
    }
    Map<EntityKey, Integer> newClass = new HashMap<>();
    for (Map.Entry<EntityKey, Integer> entry : cellOfEntity.entrySet()) {
      newClass.put(entry.getKey(), classOfGroup[groupOfCell[entry.getValue()]]);
    }

    // 6. The items, and the net classes for the items the router will add
    for (Map.Entry<Item, EntityKey> entry : itemEntities.entrySet()) {
      int target = newClass.get(entry.getValue());
      if (entry.getKey().clearanceClassIndex() != target) {
        entry.getKey().setClearanceClassIndex(target);
      }
    }
    if (!padKeepoutComponents.isEmpty()) {
      List<String> names = new ArrayList<>(padKeepoutComponents);
      String listed =
          names.size() <= 10
              ? String.join(", ", names)
              : String.join(", ", names.subList(0, 10)) + " and " + (names.size() - 10) + " more";
      warnings.add(
          source
              + ": pads without net exported as keepouts in "
              + listed
              + ": the rules apply to these keepouts as to pads without net of unknown number and"
              + " plating, from the keepout edge, which includes the hole clearance");
    }
    if (!inside.isEmpty()) {
      added +=
          addInsideClasses(
              inside,
              entityList,
              cellOfEntity,
              itemEntities,
              classOfGroup,
              groupOfCell,
              rules,
              cellRepresentatives);
    }
    Map<String, List<String>> split = updateNetClasses(newClass);
    List<String> withoutVias = takeVias(netsWithoutVias);
    finishAreas();
    if (added > 0) {
      board.searchTreeManager.reinsertTreeItems();
    }
    for (String name : padCreepageRules) {
      warnings.add(
          "rule '"
              + name
              + "': creepage not applied between two pads, where it exceeds their clearance"
              + " (the pads are not moved, and the slots between them are not modelled:"
              + " KiCad checks it)");
    }
    return new Result(
        translatedRules,
        added,
        split,
        withoutVias,
        List.copyOf(warnings),
        translatedHighSpeed,
        translatedWidthRules);
  }

  /**
   * The clearances of routed traces inside each courtyard group, by {cell, group}: per other cell
   * and layer the value KiCad requires there, or null where it is nowhere lower.
   */
  private Map<List<Integer>, int[][]> insideClearances(
      List<ClearanceRule> rules,
      List<Entity> entities,
      Map<EntityKey, Integer> cellOfEntity,
      List<Entity> cells,
      int[][][] custom) {
    Map<List<Integer>, int[][]> result = new LinkedHashMap<>();
    Set<Integer> seen = new HashSet<>();
    for (Entity entity : entities) {
      if (entity.key().kind() != Kind.TRACE || entity.key().courtyards() != null) {
        continue;
      }
      int cell = cellOfEntity.get(entity.key());
      if (seen.contains(cell) || !areas.clearanceAllowed(entity.key().net()) || !seen.add(cell)) {
        continue;
      }
      Entity self = cells.get(cell);
      for (int g = 0; g < areas.groups.size(); g++) {
        Entity in = insideEntity(self, g);
        int[][] values = new int[cells.size()][];
        boolean lower = false;
        for (int j = 0; j < cells.size(); j++) {
          Entity other = cells.get(j);
          int[] v = effectiveClearance(rules, in, other);
          int[] out = custom[cell][j];
          for (int layer = 0; layer < layerCount; layer++) {
            int base =
                out != null && out[layer] >= 0
                    ? out[layer]
                    : matrix.getValue(
                        self.key().clearanceClass(), other.key().clearanceClass(), layer, false);
            if (v[layer] < base) {
              lower = true;
            } else {
              v[layer] = base;
            }
          }
          values[j] = v;
        }
        if (lower) {
          result.put(List.of(cell, g), values);
        }
      }
    }
    return result;
  }

  private Entity insideEntity(Entity entity, int group) {
    KiCadRuleCondition.Item i = entity.item();
    List<KiCadRuleCondition.Courtyard> touched = areas.groups.get(group).touched;
    EntityKey k = entity.key();
    return new Entity(
        new EntityKey(k.kind(), k.net(), k.clearanceClass(), k.owner(), touched),
        new KiCadRuleCondition.Item(
            i.type(),
            i.netName(),
            i.netClass(),
            i.footprint(),
            i.padNumber(),
            i.smd(),
            i.libraryId(),
            i.renamedFrom(),
            i.inDiffPair(),
            touched));
  }

  private int[] effectiveClearance(List<ClearanceRule> rules, Entity a, Entity b) {
    int[] custom = customClearance(rules, a, b);
    int[] result = new int[layerCount];
    for (int layer = 0; layer < layerCount; layer++) {
      result[layer] =
          custom != null && custom[layer] >= 0
              ? custom[layer]
              : matrix.getValue(a.key().clearanceClass(), b.key().clearanceClass(), layer, false);
    }
    return result;
  }

  /** Adds a clearance class for the routed traces inside the courtyards. */
  private int addInsideClasses(
      Map<List<Integer>, int[][]> inside,
      List<Entity> entities,
      Map<EntityKey, Integer> cellOfEntity,
      Map<Item, EntityKey> itemEntities,
      int[] classOfGroup,
      int[] groupOfCell,
      List<ClearanceRule> rules,
      List<Entity> cells) {
    int added = 0;
    Map<String, Integer> classOfSignature = new HashMap<>();
    Map<List<Integer>, Integer> classOfInside = new LinkedHashMap<>();
    List<Set<Integer>> usedByGroup = new ArrayList<>();
    for (KiCadCourtyardAreas.Group group : areas.groups) {
      Set<Integer> used = new TreeSet<>();
      for (Item item : itemEntities.keySet()) {
        if (item instanceof Pin && group.components.contains(item.getComponentId())) {
          used.add(item.clearanceClassIndex());
        }
      }
      usedByGroup.add(used);
    }
    for (Map.Entry<List<Integer>, int[][]> entry : inside.entrySet()) {
      int cell = entry.getKey().get(0);
      int g = entry.getKey().get(1);
      int base = classOfGroup[groupOfCell[cell]];
      Map<Integer, int[]> row = new LinkedHashMap<>();
      for (int j = 0; j < entry.getValue().length; j++) {
        int other = classOfGroup[groupOfCell[j]];
        int[] values = entry.getValue()[j].clone();
        row.merge(other, values, KiCadDesignRulesTranslator::larger);
      }
      // two traces inside the same group
      Entity in = insideEntity(cells.get(cell), g);
      int[] self = effectiveClearance(rules, in, in);
      for (int layer = 0; layer < layerCount; layer++) {
        self[layer] = Math.min(self[layer], matrix.getValue(base, base, layer, false));
      }
      String signature = base + "|" + g + "|" + Arrays.toString(self) + describeRow(row);
      Integer target = classOfSignature.get(signature);
      if (target == null) {
        target = copyClass(base);
        added++;
        classOfSignature.put(signature, target);
        for (Map.Entry<Integer, int[]> column : row.entrySet()) {
          for (int layer = 0; layer < layerCount; layer++) {
            matrix.setValue(target, column.getKey(), layer, column.getValue()[layer]);
            matrix.setValue(column.getKey(), target, layer, column.getValue()[layer]);
          }
        }
        for (int layer = 0; layer < layerCount; layer++) {
          matrix.setValue(target, target, layer, self[layer]);
        }
      }
      classOfInside.put(entry.getKey(), target);
    }
    // between two inside classes of the same group
    List<List<Integer>> keys = new ArrayList<>(classOfInside.keySet());
    Map<List<Integer>, int[]> pairs = new LinkedHashMap<>();
    for (int a = 0; a < keys.size(); a++) {
      for (int b = a + 1; b < keys.size(); b++) {
        List<Integer> ka = keys.get(a);
        List<Integer> kb = keys.get(b);
        int ca = classOfInside.get(ka);
        int cb = classOfInside.get(kb);
        if (ca == cb || !ka.get(1).equals(kb.get(1))) {
          continue;
        }
        int[] v =
            effectiveClearance(
                rules,
                insideEntity(cells.get(ka.get(0)), ka.get(1)),
                insideEntity(cells.get(kb.get(0)), kb.get(1)));
        for (int layer = 0; layer < layerCount; layer++) {
          v[layer] = Math.min(v[layer], matrix.getValue(ca, cb, layer, false));
        }
        pairs.merge(
            List.of(Math.min(ca, cb), Math.max(ca, cb)), v, KiCadDesignRulesTranslator::larger);
      }
    }
    for (Map.Entry<List<Integer>, int[]> pair : pairs.entrySet()) {
      for (int layer = 0; layer < layerCount; layer++) {
        matrix.setValue(pair.getKey().get(0), pair.getKey().get(1), layer, pair.getValue()[layer]);
        matrix.setValue(pair.getKey().get(1), pair.getKey().get(0), layer, pair.getValue()[layer]);
      }
    }
    for (Entity entity : entities) {
      if (entity.key().kind() != Kind.TRACE || entity.key().courtyards() != null) {
        continue;
      }
      Net net = board.rules.nets.get(entity.key().net());
      if (net == null
          || net.getNetClass() == null
          || net.getNetClass().getTraceClearanceClass() != entity.key().clearanceClass()
          || !areas.clearanceAllowed(net.netNumber)) {
        continue;
      }
      int cell = cellOfEntity.get(entity.key());
      int base = classOfGroup[groupOfCell[cell]];
      for (int g = 0; g < areas.groups.size(); g++) {
        Integer target = classOfInside.get(List.of(cell, g));
        if (target == null) {
          continue;
        }
        int[] saving = new int[layerCount];
        for (int layer = 0; layer < layerCount; layer++) {
          int least = Integer.MAX_VALUE;
          for (int other : usedByGroup.get(g)) {
            least =
                Math.min(
                    least,
                    matrix.getValue(base, other, layer, false)
                        - matrix.getValue(target, other, layer, false));
          }
          if (least == Integer.MAX_VALUE) {
            least =
                matrix.getValue(base, base, layer, false)
                    - matrix.getValue(target, target, layer, false);
          }
          saving[layer] = Math.max(0, least);
        }
        areas.setClearance(
            net.netNumber, g, new KiCadCourtyardAreas.Clearance(target, base, saving));
      }
    }
    return added;
  }

  private static int[] larger(int[] a, int[] b) {
    for (int i = 0; i < a.length; i++) {
      a[i] = Math.max(a[i], b[i]);
    }
    return a;
  }

  private static String describeRow(Map<Integer, int[]> row) {
    StringBuilder text = new StringBuilder();
    for (Map.Entry<Integer, int[]> e : row.entrySet()) {
      text.append('|').append(e.getKey()).append('=').append(Arrays.toString(e.getValue()));
    }
    return text.toString();
  }

  /** Gives the net classes their outside widths and stores the area rules on the board. */
  private void finishAreas() {
    if (areas == null) {
      return;
    }
    Map<NetClass, Map<List<Integer>, List<Net>>> parts = new LinkedHashMap<>();
    for (int n = 1; n <= board.rules.nets.maxNetNumber(); n++) {
      Net net = board.rules.nets.get(n);
      if (net == null || net.getNetClass() == null || !outsideHalfWidths.containsKey(n)) {
        continue;
      }
      List<Integer> widths = Arrays.stream(outsideHalfWidths.get(n)).boxed().toList();
      parts
          .computeIfAbsent(net.getNetClass(), c -> new LinkedHashMap<>())
          .computeIfAbsent(widths, c -> new ArrayList<>())
          .add(net);
    }
    for (Map.Entry<NetClass, Map<List<Integer>, List<Net>>> entry : parts.entrySet()) {
      NetClass original = entry.getKey();
      int part = 0;
      for (Map.Entry<List<Integer>, List<Net>> nets : entry.getValue().entrySet()) {
        NetClass target = original;
        if (part++ > 0) {
          String name = original.getName() + "_w" + part;
          while (board.rules.netClasses.get(name) != null) {
            name += "_";
          }
          target =
              board.rules.netClasses.append(
                  name, board.layerStructure, matrix, original.isIgnoredByAutorouter);
          target.copySettingsFrom(original);
          for (Net net : nets.getValue()) {
            net.setClass(target);
          }
        }
        for (int layer = 0; layer < nets.getKey().size(); layer++) {
          target.setTraceHalfWidth(layer, nets.getKey().get(layer));
        }
      }
    }
    areas.finish();
  }

  // ------------------------------------------------------------------------------------------

  private List<ClearanceRule> clearanceRules(KiCadDesignRules designRules) {
    List<ClearanceRule> result = new ArrayList<>();
    for (KiCadDesignRules.Rule rule : designRules.rules()) {
      String prefix = "rule '" + rule.name() + "': ";
      for (String warning : rule.warnings()) {
        warnings.add(prefix + warning);
      }
      boolean widthTaken = areaWidths && rule.trackWidth() != null && addWidthRule(rule, prefix);
      for (String constraint : rule.otherConstraints()) {
        if (widthTaken && constraint.startsWith("track_width")) {
          continue;
        }
        if (courtyards == null
            && rule.trackWidth() != null
            && constraint.startsWith("track_width")
            && rule.condition() != null
            && rule.condition().testsTheCourtyard()) {
          warnings.add(
              prefix
                  + "constraint "
                  + constraint
                  + " not translated: the courtyards are not known without the KiCad board"
                  + " (.kicad_pcb)");
          continue;
        }
        warnings.add(
            prefix
                + "constraint "
                + constraint
                + " not translated (only clearances, creepage, via counts, diff_pair_gap,"
                + " diff_pair_uncoupled, skew, and length are translated)");
      }
      if (rule.maxVias() != null) {
        addViaCountRule(rule, prefix);
      }
      if (!rule.disallowed().isEmpty()) {
        if (FeatureFlagsSettings.isIsolationRulesEnabled() && rule.disallows("via")) {
          addDisallowViaRule(rule, prefix);
        }
        List<String> unsupportedDisallow = new ArrayList<>();
        for (String target : rule.disallowed()) {
          if (!FeatureFlagsSettings.isIsolationRulesEnabled() || !"via".equals(target)) {
            unsupportedDisallow.add(target);
          }
        }
        if (!unsupportedDisallow.isEmpty()) {
          warnings.add(
              prefix
                  + "constraint disallow "
                  + String.join(" ", unsupportedDisallow)
                  + " not yet enforced by routing engine");
        }
      }
      if (rule.condition() != null && rule.condition().testsTheArea()) {
        warnings.add(
            prefix
                + "intersectsArea/within spatial rule-area predicate evaluated as UNKNOWN"
                + " (rule-area geometry not attached to translator);"
                + " the rule may apply conservatively");
      }
      if (rule.clearanceUm() == null && rule.creepageUm() == null) {
        continue;
      }
      if (rule.ignored()) {
        warnings.add(prefix + "severity ignore: the clearance is not relaxed, the rule is skipped");
        continue;
      }
      if (rule.creepageUm() != null) {
        warnings.add(
            prefix
                + "constraint creepage "
                + KiCadDesignRules.formatMm(rule.creepageUm())
                + " applied conservatively as routing clearance"
                + " (slots and milling cutouts are not modelled)");
      }
      boolean[] layers = ruleLayers(rule, prefix);
      if (layers == null) {
        continue;
      }
      if (rule.condition() != null && !rule.condition().unsupportedParts().isEmpty()) {
        warnings.add(
            prefix
                + String.join(", ", rule.condition().unsupportedParts())
                + " cannot be evaluated: the rule is applied wherever it may match");
      }
      if (rule.condition() != null && rule.condition().testsTheCourtyard()) {
        warnings.add(
            prefix
                + (courtyards == null
                    ? "the courtyards are not known without the KiCad board (.kicad_pcb): the rule"
                        + " is applied wherever it may match"
                    : "the courtyards are tested for the pins, the zones and the fixed traces and"
                        + " vias: for the copper the router adds, the rule is applied wherever it"
                        + " may match, except that traces inside a courtyard may use a lower"
                        + " clearance"));
      }
      translatedRules++;
      if (rule.clearanceUm() != null) {
        result.add(
            new ClearanceRule(
                rule.name(), layers, rule.condition(), toBoard(rule.clearanceUm()), false));
      }
      if (rule.creepageUm() != null) {
        result.add(
            new ClearanceRule(
                rule.name(), layers, rule.condition(), toBoard(rule.creepageUm()), true));
      }
    }
    return result;
  }

  /** The layers a rule applies to, or null (with a warning) if its layer is unknown. */
  private boolean[] ruleLayers(KiCadDesignRules.Rule rule, String prefix) {
    boolean[] layers = new boolean[layerCount];
    if (rule.layer() == null) {
      Arrays.fill(layers, true);
    } else if ("outer".equalsIgnoreCase(rule.layer())) {
      layers[0] = true;
      layers[layerCount - 1] = true;
    } else if ("inner".equalsIgnoreCase(rule.layer())) {
      for (int layer = 1; layer < layerCount - 1; layer++) {
        layers[layer] = true;
      }
    } else {
      Pattern pattern = KiCadRuleCondition.wildcard(rule.layer());
      boolean any = false;
      for (int layer = 0; layer < layerCount; layer++) {
        String boardName = board.layerStructure.layers[layer].name;
        String canonical = layerNames.canonicalName(boardName);
        layers[layer] =
            pattern.matcher(boardName).matches()
                || (canonical != null && pattern.matcher(canonical).matches());
        any |= layers[layer];
      }
      if (!any) {
        warnings.add(
            prefix + "layer '" + rule.layer() + "' is not a copper layer of the design, skipped");
        return null;
      }
    }
    return layers;
  }

  /** Keeps a track width rule, or warns why it is skipped. Always true: the rule is handled. */
  private boolean addWidthRule(KiCadDesignRules.Rule rule, String prefix) {
    boolean scoped = rule.condition() != null && rule.condition().testsTheCourtyard();
    if (rule.ignored()) {
      warnings.add(prefix + "severity ignore: the track width is not limited, the rule is skipped");
      return true;
    }
    if (rule.condition() != null && !rule.condition().unsupportedParts().isEmpty()) {
      warnings.add(
          prefix
              + String.join(", ", rule.condition().unsupportedParts())
              + " cannot be evaluated: constraint track_width not translated");
      return true;
    }
    if (rule.condition() != null
        && rule.condition().expression().toUpperCase(Locale.ROOT).contains("${CLASS:")) {
      warnings.add(
          prefix + "component classes cannot be evaluated: constraint track_width not translated");
      return true;
    }
    boolean[] layers = ruleLayers(rule, prefix);
    if (layers != null) {
      widthRules.add(
          new KiCadCourtyardAreas.WidthRule(
              rule.name(), layers, rule.condition(), rule.trackWidth()));
      if (scoped) {
        translatedWidthRules++;
      }
    }
    return true;
  }

  /**
   * Keeps a via count rule. A rule that leaves the vias (a maximum above 0, or severity ignore) is
   * kept too: where it is the last to match, it overrides an earlier maximum of 0, as in KiCad.
   */
  private void addViaCountRule(KiCadDesignRules.Rule rule, String prefix) {
    boolean noVia = rule.maxVias() == 0 && !rule.ignored();
    viaCountRules.add(new ViaCountRule(rule.name(), rule.condition(), noVia));
    if (rule.ignored()) {
      warnings.add(prefix + "severity ignore: the via count is not limited");
      return;
    }
    if (!noVia) {
      warnings.add(
          prefix
              + "constraint via_count max "
              + rule.maxVias()
              + " not translated (only a maximum of 0 is translated, by taking the vias away)");
      return;
    }
    warnViaRestriction(rule, prefix, "the via count");
  }

  private void addDisallowViaRule(KiCadDesignRules.Rule rule, String prefix) {
    boolean noVia = !rule.ignored();
    disallowViaRules.add(new ViaCountRule(rule.name(), rule.condition(), noVia));
    if (!noVia) {
      warnings.add(prefix + "severity ignore: disallow via is not enforced");
      return;
    }
    warnViaRestriction(rule, prefix, "disallow via");
  }

  private void warnViaRestriction(KiCadDesignRules.Rule rule, String prefix, String label) {
    if (rule.layer() != null) {
      warnings.add(
          prefix
              + "layer '"
              + rule.layer()
              + "' not applied to "
              + label
              + ": the vias are taken away on every layer");
    }
    if (rule.condition() != null && !rule.condition().unsupportedParts().isEmpty()) {
      warnings.add(
          prefix
              + String.join(", ", rule.condition().unsupportedParts())
              + " cannot be evaluated: the vias are taken away wherever the rule may match");
    }
  }

  /**
   * The nets that may have no via: {@code via_count} and {@code disallow via} rules are evaluated
   * independently, so a later {@code via_count max > 0} does not override an earlier {@code
   * disallow via}.
   */
  private List<Net> netsWithoutVias() {
    List<Net> result = new ArrayList<>();
    boolean hasViaCount = viaCountRules.stream().anyMatch(ViaCountRule::noVia);
    boolean hasDisallowVia = disallowViaRules.stream().anyMatch(ViaCountRule::noVia);
    if (!hasViaCount && !hasDisallowVia) {
      return result;
    }
    Set<ViaCountRule> matching = new HashSet<>();
    Set<ViaCountRule> unknown = new HashSet<>();
    for (int netNo = 1; netNo <= board.rules.nets.maxNetNumber(); netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net == null || net.getNetClass() == null) {
        continue;
      }
      KiCadRuleCondition.Item via =
          new KiCadRuleCondition.Item(
              ItemType.VIA, net.name, kicadClassName(net.getNetClass()), null, null, false);
      boolean noViaCount = evaluateNoVia(via, viaCountRules, matching, unknown);
      boolean noDisallowVia = evaluateNoVia(via, disallowViaRules, matching, unknown);
      if (noViaCount || noDisallowVia) {
        result.add(net);
      }
    }
    for (ViaCountRule rule : viaCountRules) {
      warnUnmatchedViaRule(rule, "constraint via_count", matching, unknown);
    }
    for (ViaCountRule rule : disallowViaRules) {
      warnUnmatchedViaRule(rule, "disallow via", matching, unknown);
    }
    return result;
  }

  private static boolean evaluateNoVia(
      KiCadRuleCondition.Item via,
      List<ViaCountRule> rules,
      Set<ViaCountRule> matching,
      Set<ViaCountRule> unknown) {
    boolean noVia = false;
    for (ViaCountRule rule : rules) {
      Tri match = rule.condition() == null ? Tri.TRUE : rule.condition().evaluate(via);
      if (match == Tri.TRUE) {
        noVia = rule.noVia();
      } else if (match == Tri.UNKNOWN) {
        noVia |= rule.noVia();
        unknown.add(rule);
      }
      if (match != Tri.FALSE) {
        matching.add(rule);
      }
    }
    return noVia;
  }

  private void warnUnmatchedViaRule(
      ViaCountRule rule, String label, Set<ViaCountRule> matching, Set<ViaCountRule> unknown) {
    if (rule.noVia() && !matching.contains(rule)) {
      warnings.add("rule '" + rule.name() + "': " + label + " matches no net of the design");
    } else if (rule.noVia()
        && unknown.contains(rule)
        && rule.condition().unsupportedParts().isEmpty()) {
      warnings.add(
          "rule '"
              + rule.name()
              + "': condition cannot be evaluated for a single via: the vias are taken away"
              + " wherever the rule may match");
    }
  }

  /**
   * Gives the nets a via rule without vias: their net class, when it has no other net, else a copy
   * of it holding them. Returns the names of these net classes.
   */
  private List<String> takeVias(List<Net> nets) {
    if (nets.isEmpty()) {
      return List.of();
    }
    Map<NetClass, List<Net>> netsOfClass = new LinkedHashMap<>();
    for (Net net : nets) {
      netsOfClass.computeIfAbsent(net.getNetClass(), c -> new ArrayList<>()).add(net);
    }
    String ruleName = "no_via" + SUFFIX;
    while (board.rules.getViaRule(ruleName) != null) {
      ruleName += "_";
    }
    ViaRule noVias = new ViaRule(ruleName);
    board.rules.viaRules.add(noVias);
    List<String> result = new ArrayList<>();
    for (Map.Entry<NetClass, List<Net>> entry : netsOfClass.entrySet()) {
      NetClass original = entry.getKey();
      NetClass target = original;
      if (entry.getValue().size() < netCount(original)) {
        String name = original.getName() + "_no_via";
        while (board.rules.netClasses.get(name) != null) {
          name += "_";
        }
        target =
            board.rules.netClasses.append(
                name, board.layerStructure, matrix, original.isIgnoredByAutorouter);
        target.copySettingsFrom(original);
        for (Net net : entry.getValue()) {
          net.setClass(target);
        }
      }
      target.setViaRule(noVias);
      target.setViasForbidden(true);
      result.add(target.getName());
    }
    warnExistingVias(nets);
    return result;
  }

  private int netCount(NetClass netClass) {
    int count = 0;
    for (int netNo = 1; netNo <= board.rules.nets.maxNetNumber(); netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net != null && net.getNetClass() == netClass) {
        count++;
      }
    }
    return count;
  }

  /** Reports the vias the design already has on nets that may have none: they are kept. */
  private void warnExistingVias(List<Net> nets) {
    Map<Integer, Integer> viasOfNet = new HashMap<>();
    for (Item item : board.getItems()) {
      if (item instanceof Via) {
        for (int i = 0; i < item.netCount(); i++) {
          viasOfNet.merge(item.getNetNumber(i), 1, Integer::sum);
        }
      }
    }
    for (Net net : nets) {
      Integer count = viasOfNet.get(net.netNumber);
      if (count != null) {
        warnings.add(
            "net '"
                + net.name
                + "' may have no via (via_count max 0 / disallow via), but the design already has "
                + count
                + ": they are kept");
      }
    }
  }

  private int toBoard(double micrometres) {
    return (int) Math.ceil(board.communication.physicalToBoard(micrometres, Unit.UM));
  }

  /**
   * Resets KiCad's reduced {@code smd_smd} clearance back to the regular default clearance when
   * custom {@code .kicad_dru} rules are loaded, so Freerouting's DRC does not hide pad-to-pad
   * violations that KiCad DRC reports.
   */
  private void resetSmdToSmdClearance() {
    int smdClass = matrix.getNo("smd");
    int defaultClass = matrix.getNo("default");
    if (smdClass <= 0 || defaultClass <= 0) {
      return;
    }
    for (int layer = 0; layer < layerCount; layer++) {
      int defaultValue = matrix.getValue(defaultClass, defaultClass, layer, false);
      if (matrix.getValue(smdClass, smdClass, layer, false) < defaultValue) {
        matrix.setValue(smdClass, smdClass, layer, defaultValue);
      }
    }
  }

  /**
   * Warns when the board contains unsupported footprint image keepouts (such as polygonal rule
   * areas), since {@code .kicad_dru} rules are only applied to pins, traces, vias, planes, and
   * circular netless pad keepouts.
   */
  private void warnImageKeepouts() {
    if (FeatureFlagsSettings.isIsolationRulesEnabled()) {
      return;
    }
    int keepoutCount = 0;
    for (Item item : board.getItems()) {
      if (item instanceof ObstacleArea && item.getComponentId() > 0 && !isPadKeepout(item)) {
        keepoutCount++;
      }
    }
    if (keepoutCount > 0) {
      warnings.add(
          "board has "
              + keepoutCount
              + " unsupported footprint image keepout(s);"
              + " .kicad_dru clearance rules are not applied to them");
    }
  }

  /**
   * Warns when the board contains components whose names follow KiCad's duplicate-reference DSN
   * renaming ({@code <ref>_<n>} alongside {@code <ref>}, case-insensitively), which can cause
   * {@code memberOfFootprint} rules to miss renamed duplicates.
   */
  private void warnDuplicateReferences() {
    for (Map.Entry<String, String> entry : renamed.entrySet()) {
      String name = entry.getKey();
      String base = entry.getValue();
      warnings.add(
          "component '"
              + name
              + "' appears to be a KiCad-renamed duplicate of '"
              + base
              + "'; memberOfFootprint rules for '"
              + base
              + "' may not match it");
    }
  }

  /**
   * Reports the net classes, nets and footprints named by a condition that exist nowhere in the
   * design: a misspelt or renamed name leaves the rule without effect, and nothing else says so.
   */
  private void warnNamesMatchingNothing(
      List<ClearanceRule> rules,
      List<KiCadDesignRules.Rule> allRules,
      Collection<Entity> entities) {
    List<KiCadRuleCondition.Item> items = new ArrayList<>();
    for (Entity entity : entities) {
      items.add(entity.item());
    }
    for (int i = 0; i < rules.size(); i++) {
      ClearanceRule rule = rules.get(i);
      if (rule.condition() == null || (i > 0 && rules.get(i - 1).condition() == rule.condition())) {
        continue;
      }
      for (String part : rule.condition().namesMatchingNothing(items)) {
        warnings.add(
            "rule '"
                + rule.name()
                + "': "
                + part
                + " matches no net class, net or footprint of the design (misspelt or renamed?)");
      }
    }
    for (KiCadDesignRules.Rule rule : allRules) {
      if (rule.highSpeedConstraints().isEmpty() || rule.condition() == null) {
        continue;
      }
      for (String part : rule.condition().namesMatchingNothing(items)) {
        warnings.add(
            "rule '"
                + rule.name()
                + "': "
                + part
                + " matches no net class, net or footprint of the design (misspelt or renamed?)");
      }
    }
  }

  /**
   * KiCad's name of a net class of the design: KiCad exports its Default class as kicad_default.
   */
  private static String kicadClassName(NetClass netClass) {
    if (netClass == null || "kicad_default".equals(netClass.getName())) {
      return "Default";
    }
    return netClass.getName();
  }

  /**
   * Whether an item is a pad without net that the KiCad export wrote as a keepout of its footprint
   * image: a round keepout ({@code isRoundKeepout} in {@code specctra_export.cpp}). The KiCad DRC
   * applies the clearance rules to that pad; its keepout, a circle of the hole enlarged by the hole
   * clearance, gets them here.
   */
  private static boolean isPadKeepout(Item item) {
    return item.getClass() == ObstacleArea.class
        && item.getComponentId() > 0
        && item.netCount() == 0
        && ((ObstacleArea) item).getRelativeArea() instanceof Circle;
  }

  private void collectEntities(Map<EntityKey, Entity> entities, Map<Item, EntityKey> items) {
    // The traces and vias the router may still add: the classes of the net classes
    for (int netNo = 1; netNo <= board.rules.nets.maxNetNumber(); netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net == null || net.getNetClass() == null) {
        continue;
      }
      NetClass netClass = net.getNetClass();
      addEntity(entities, Kind.TRACE, net, netClass.getTraceClearanceClass(), null, null);
      addEntity(
          entities,
          Kind.VIA,
          net,
          netClass.defaultItemClearanceClasses.get(ItemClass.VIA),
          null,
          null);
      ViaRule viaRule = netClass.getViaRule();
      for (int i = 0; viaRule != null && i < viaRule.viaCount(); i++) {
        addEntity(entities, Kind.VIA, net, viaRule.getVia(i).getClearanceClassIndex(), null, null);
      }
    }
    // The items of the board
    for (Item item : board.getItems()) {
      Kind kind;
      if (item instanceof Pin) {
        kind = Kind.PIN;
      } else if (item instanceof Trace) {
        kind = Kind.TRACE;
      } else if (item instanceof Via) {
        kind = Kind.VIA;
      } else if (item instanceof ConductionArea && item.netCount() > 0) {
        kind = Kind.AREA;
      } else if (isPadKeepout(item)
          || (FeatureFlagsSettings.isIsolationRulesEnabled()
              && item instanceof ObstacleArea
              && item.getComponentId() > 0)) {
        kind = Kind.PAD_KEEPOUT;
        Component component = board.components.get(item.getComponentId());
        if (component != null) {
          padKeepoutComponents.add(component.name);
        }
      } else {
        continue;
      }
      Net net = item.netCount() > 0 ? board.rules.nets.get(item.getNetNumber(0)) : null;
      if (kind != Kind.PIN && kind != Kind.PAD_KEEPOUT && net == null) {
        continue;
      }
      List<KiCadRuleCondition.Courtyard> courtyards =
          contacts != null && placeIsFixed(kind, item) ? contacts.of(item) : null;
      items.put(item, addEntity(entities, kind, net, item.clearanceClassIndex(), item, courtyards));
    }
  }

  /**
   * Whether the router leaves the copper of an item where it is: a pin, a copper area (never
   * routable), or a trace or via fixed by the design ({@code (type fix)}). The courtyards it
   * touches are known for such items alone; for the others, their place may change while routing.
   */
  private static boolean placeIsFixed(Kind kind, Item item) {
    return switch (kind) {
      case PIN, AREA -> true;
      case TRACE, VIA -> item.getFixedState() == FixedState.INPUT_FIXED;
      default -> false;
    };
  }

  private EntityKey addEntity(
      Map<EntityKey, Entity> entities,
      Kind kind,
      Net net,
      int clearanceClass,
      Item pinItem,
      List<KiCadRuleCondition.Courtyard> courtyards) {
    int netNo = net == null ? 0 : net.netNumber;
    int owner =
        switch (kind) {
          case PIN -> pinItem.getId();
          case PAD_KEEPOUT -> pinItem.getComponentId();
          default -> 0;
        };
    EntityKey key = new EntityKey(kind, netNo, clearanceClass, owner, courtyards);
    entities.computeIfAbsent(key, k -> new Entity(k, describe(kind, net, pinItem, courtyards)));
    return key;
  }

  private KiCadRuleCondition.Item describe(
      Kind kind, Net net, Item pinItem, List<KiCadRuleCondition.Courtyard> courtyards) {
    String netName = net == null ? "" : net.name;
    String netClass = kicadClassName(net == null ? null : net.getNetClass());
    if (kind == Kind.PAD_KEEPOUT) {
      Component component = board.components.get(pinItem.getComponentId());
      String componentName = component == null ? null : component.name;
      return new KiCadRuleCondition.Item(
          ItemType.PAD,
          netName,
          netClass,
          componentName,
          null, // number and plating unknown
          false,
          libraryId(component),
          componentName == null ? null : renamed.get(componentName));
    }
    if (kind != Kind.PIN) {
      ItemType type =
          switch (kind) {
            case TRACE -> ItemType.TRACK;
            case VIA -> ItemType.VIA;
            default -> ItemType.ZONE;
          };
      return new KiCadRuleCondition.Item(
          type, netName, netClass, null, null, false, null, null, courtyards);
    }
    Pin pin = (Pin) pinItem;
    Component component = board.components.get(pin.getComponentId());
    String padNumber = pin.name();
    if (padNumber != null && padNumber.indexOf('@') > 0) {
      padNumber = padNumber.substring(0, padNumber.indexOf('@')); // duplicated pad numbers
    }
    return new KiCadRuleCondition.Item(
        ItemType.PAD,
        netName,
        netClass,
        component == null ? null : component.name,
        padNumber,
        pin.firstLayer() == pin.lastLayer(),
        libraryId(component),
        component == null ? null : renamed.get(component.name),
        courtyards);
  }

  /**
   * The KiCad library identifier of a component, null if unknown: the name of its Specctra image,
   * less the suffix ({@code ::1}, {@code ::2}...) the KiCad export gives to footprint variants.
   */
  static String libraryId(Component component) {
    if (component == null || component.getPackage() == null) {
      return null;
    }
    String name = component.getPackage().name;
    int variant = name.lastIndexOf("::");
    if (variant > 0 && variant + 2 < name.length()) {
      boolean digits = true;
      for (int i = variant + 2; i < name.length(); i++) {
        digits &= Character.isDigit(name.charAt(i));
      }
      if (digits) {
        name = name.substring(0, variant);
      }
    }
    return name;
  }

  /**
   * The clearance per layer between two cells after the rules, or null where it does not differ
   * from the clearance of their classes; -1 on the layers where it does not.
   *
   * <p>Between two pads, only the clearance rules count. The creepage is applied as a straight-line
   * clearance, which is conservative for the copper the router adds, but the router never moves a
   * pad, and a slot between two pads (the usual way to meet a mains creepage, as under a relay)
   * lengthens their creepage path where Freerouting cannot see it: the creepage between two pads
   * would only report as unfixable violations pads that KiCad accepts. KiCad checks it.
   */
  private static boolean isPad(Kind kind) {
    return kind == Kind.PIN || kind == Kind.PAD_KEEPOUT;
  }

  private int[] customClearance(List<ClearanceRule> rules, Entity a, Entity b) {
    int classA = a.key().clearanceClass();
    int classB = b.key().clearanceClass();
    boolean padToPad = isPad(a.key().kind()) && isPad(b.key().kind());
    int[] result = null;
    Tri[] matches = new Tri[rules.size()];
    for (int r = 0; r < rules.size(); r++) {
      ClearanceRule rule = rules.get(r);
      matches[r] =
          rule.condition() == null ? Tri.TRUE : rule.condition().evaluate(a.item(), b.item());
    }
    for (int layer = 0; layer < layerCount; layer++) {
      int base = matrix.getValue(classA, classB, layer, false);
      // The possible outcomes of the clearance rules on this layer: the clearance of the design,
      // unless a rule surely matches, and the value of every rule that may match after it. The
      // creepage rules likewise, on their own and without a value from the design.
      boolean designPossible = true;
      int best = -1;
      int bestCreepage = -1;
      String creepageRule = null;
      for (int r = 0; r < rules.size(); r++) {
        ClearanceRule rule = rules.get(r);
        if (!rule.layers()[layer]) {
          continue;
        }
        Tri match = matches[r];
        if (rule.creepage()) {
          if (match == Tri.TRUE) {
            bestCreepage = rule.value();
            creepageRule = rule.name();
          } else if (match == Tri.UNKNOWN && rule.value() > bestCreepage) {
            bestCreepage = rule.value();
            creepageRule = rule.name();
          }
        } else if (match == Tri.TRUE) {
          designPossible = false;
          best = rule.value();
        } else if (match == Tri.UNKNOWN) {
          best = Math.max(best, rule.value());
        }
      }
      int clearance = designPossible ? Math.max(best, base) : best;
      if (padToPad && !FeatureFlagsSettings.isIsolationRulesEnabled()) {
        if (bestCreepage > clearance) {
          padCreepageRules.add(creepageRule);
        }
        bestCreepage = -1;
      }
      if (best < 0 && bestCreepage < 0) {
        continue;
      }
      int value = Math.max(clearance, bestCreepage);
      // the matrix stores even values, rounded up
      if ((value + 1) / 2 * 2 == base) {
        continue;
      }
      if (result == null) {
        result = new int[layerCount];
        Arrays.fill(result, -1);
      }
      result[layer] = value;
    }
    return result;
  }

  private int copyClass(int source) {
    String baseName = matrix.getName(source) + SUFFIX;
    int index = 1;
    while (matrix.getNo(baseName + index) >= 0) {
      index++;
    }
    String name = baseName + index;
    matrix.appendClass(name);
    int result = matrix.getNo(name);
    for (int layer = 0; layer < layerCount; layer++) {
      for (int other = 1; other < result; other++) {
        int value = matrix.getValue(source, other, layer, false);
        matrix.setValue(result, other, layer, value);
        matrix.setValue(other, result, layer, value);
      }
      matrix.setValue(result, result, layer, matrix.getValue(source, source, layer, false));
    }
    return result;
  }

  /** Points the net classes at the new classes, splitting those whose nets now differ. */
  private Map<String, List<String>> updateNetClasses(Map<EntityKey, Integer> newClass) {
    Map<String, List<String>> split = new LinkedHashMap<>();
    Map<NetClass, Map<List<Integer>, List<Net>>> partsOfClass = new LinkedHashMap<>();
    for (int netNo = 1; netNo <= board.rules.nets.maxNetNumber(); netNo++) {
      Net net = board.rules.nets.get(netNo);
      if (net == null || net.getNetClass() == null) {
        continue;
      }
      NetClass netClass = net.getNetClass();
      List<Integer> classes = new ArrayList<>();
      classes.add(newClass.get(key(Kind.TRACE, net, netClass.getTraceClearanceClass())));
      classes.add(
          newClass.get(
              key(Kind.VIA, net, netClass.defaultItemClearanceClasses.get(ItemClass.VIA))));
      ViaRule viaRule = netClass.getViaRule();
      for (int i = 0; viaRule != null && i < viaRule.viaCount(); i++) {
        classes.add(newClass.get(key(Kind.VIA, net, viaRule.getVia(i).getClearanceClassIndex())));
      }
      partsOfClass
          .computeIfAbsent(netClass, c -> new LinkedHashMap<>())
          .computeIfAbsent(classes, c -> new ArrayList<>())
          .add(net);
    }
    for (Map.Entry<NetClass, Map<List<Integer>, List<Net>>> entry : partsOfClass.entrySet()) {
      NetClass original = entry.getKey();
      List<String> names = new ArrayList<>();
      int part = 0;
      for (Map.Entry<List<Integer>, List<Net>> netsOfPart : entry.getValue().entrySet()) {
        List<Integer> classes = netsOfPart.getKey();
        NetClass target = original;
        if (part > 0) {
          String name = original.getName() + "_" + (part + 1);
          while (board.rules.netClasses.get(name) != null) {
            name += "_";
          }
          target =
              board.rules.netClasses.append(
                  name, board.layerStructure, matrix, original.isIgnoredByAutorouter);
          target.copySettingsFrom(original);
        }
        names.add(target.getName());
        applyClasses(original, target, classes);
        if (target != original) {
          for (Net net : netsOfPart.getValue()) {
            net.setClass(target);
          }
        }
        part++;
      }
      if (names.size() > 1) {
        split.put(original.getName(), names);
      }
    }
    return split;
  }

  private static EntityKey key(Kind kind, Net net, int clearanceClass) {
    return new EntityKey(kind, net.netNumber, clearanceClass, 0, null);
  }

  /** Sets the trace and via classes of a part of a net class (classes as in updateNetClasses). */
  private void applyClasses(NetClass original, NetClass target, List<Integer> classes) {
    target.setTraceClearanceClass(classes.get(0));
    target.defaultItemClearanceClasses.set(ItemClass.TRACE, classes.get(0));
    target.defaultItemClearanceClasses.set(ItemClass.VIA, classes.get(1));
    ViaRule viaRule = original.getViaRule();
    if (viaRule == null) {
      return;
    }
    boolean changed = false;
    for (int i = 0; i < viaRule.viaCount(); i++) {
      changed |= viaRule.getVia(i).getClearanceClassIndex() != classes.get(i + 2);
    }
    if (!changed) {
      target.setViaRule(viaRule);
      return;
    }
    String ruleName = viaRule.name + SUFFIX + "_" + target.getName();
    while (board.rules.getViaRule(ruleName) != null) {
      ruleName += "_";
    }
    ViaRule newRule = new ViaRule(ruleName);
    for (int i = 0; i < viaRule.viaCount(); i++) {
      ViaInfo via = viaRule.getVia(i);
      int clearanceClass = classes.get(i + 2);
      if (via.getClearanceClassIndex() != clearanceClass) {
        String viaName = via.getName() + SUFFIX + "_" + matrix.getName(clearanceClass);
        while (board.rules.viaInfos.nameExists(viaName)) {
          viaName += "_";
        }
        via =
            new ViaInfo(
                viaName, via.getPadstack(), clearanceClass, via.attachSmdAllowed(), board.rules);
        board.rules.viaInfos.add(via);
      }
      newRule.appendVia(via);
    }
    board.rules.viaRules.add(newRule);
    target.setViaRule(newRule);
  }

  /** A short description of the result, for the log. */
  public static String summary(Result result, String sourceName) {
    StringBuilder text =
        new StringBuilder(
            String.format(
                Locale.ROOT,
                "KiCad design rules '%s': %d clearance rule(s) applied, %d clearance class(es)"
                    + " added",
                sourceName,
                result.translatedRules(),
                result.addedClearanceClasses()));
    if (result.translatedHighSpeedRules() > 0) {
      text.append(", ")
          .append(result.translatedHighSpeedRules())
          .append(" high-speed rule(s) applied");
    }
    if (result.translatedWidthRules() > 0) {
      text.append(", ")
          .append(result.translatedWidthRules())
          .append(" courtyard track width rule(s) applied");
    }
    for (Map.Entry<String, List<String>> entry : result.splitNetClasses().entrySet()) {
      text.append(", net class '")
          .append(entry.getKey())
          .append("' split into ")
          .append(entry.getValue());
    }
    if (!result.netClassesWithoutVias().isEmpty()) {
      text.append(", no via in net class(es) ").append(result.netClassesWithoutVias());
    }
    if (!result.warnings().isEmpty()) {
      text.append(", ").append(result.warnings().size()).append(" warning(s)");
    }
    return text.append('.').toString();
  }
}
