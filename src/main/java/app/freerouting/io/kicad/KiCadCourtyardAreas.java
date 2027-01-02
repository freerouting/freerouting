package app.freerouting.io.kicad;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.model.structure.Unit;
import app.freerouting.board.state.Communication;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.io.kicad.KiCadDesignRules.ConstraintBounds;
import app.freerouting.io.kicad.KiCadRuleCondition.Courtyard;
import app.freerouting.io.kicad.KiCadRuleCondition.Item;
import app.freerouting.io.kicad.KiCadRuleCondition.ItemType;
import app.freerouting.io.kicad.KiCadRuleCondition.Tri;
import app.freerouting.rules.AreaTraceRules;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Turns the {@code track_width} and {@code clearance} rules scoped by {@code intersectsCourtyard()}
 * into {@link AreaTraceRules}. The courtyards that every rule selects alike form a group; the rules
 * are evaluated for a trace outside every group and inside each one.
 */
final class KiCadCourtyardAreas {

  /** A track width rule. */
  record WidthRule(
      String name, boolean[] layers, KiCadRuleCondition condition, ConstraintBounds bounds) {}

  /** The half widths of a trace: 0 where no rule sets one. */
  record Widths(int min, int preferred, int max) {
    static final Widths NONE = new Widths(0, 0, 0);

    boolean isSet() {
      return min > 0 || preferred > 0 || max > 0;
    }
  }

  /** Courtyard sides that every rule selects alike. */
  static final class Group {
    final List<Courtyard> touched;
    final List<AreaTraceRules.Area> areas = new ArrayList<>();
    final Set<Integer> components = new LinkedHashSet<>();

    Group(Courtyard representative) {
      this.touched = List.of(representative);
    }
  }

  /** The reduced clearance of a net inside a group. */
  record Clearance(int clearanceClass, int baseClass, int[] saving) {}

  private final BasicBoard board;
  private final List<WidthRule> widthRules;
  private final List<String> warnings;
  final List<Group> groups = new ArrayList<>();
  private final AreaTraceRules result = new AreaTraceRules();

  /** The KiCad class name of each net before the translation split net classes. */
  private final Map<Integer, String> classNames = new LinkedHashMap<>();

  private final Map<Integer, Map<Integer, Clearance>> clearances = new HashMap<>();

  KiCadCourtyardAreas(
      BasicBoard board,
      KiCadCourtyards courtyards,
      List<WidthRule> widthRules,
      List<KiCadRuleCondition> clearanceConditions,
      Function<Net, String> className,
      List<String> warnings) {
    this.board = board;
    this.widthRules = widthRules;
    this.warnings = warnings;
    for (int n = 1; n <= board.rules.nets.maxNetNumber(); n++) {
      Net net = board.rules.nets.get(n);
      if (net != null && net.getNetClass() != null) {
        classNames.put(n, className.apply(net));
      }
    }
    Set<String> selectors = new LinkedHashSet<>();
    for (WidthRule rule : widthRules) {
      if (rule.condition() != null) {
        selectors.addAll(rule.condition().courtyardSelectors());
      }
    }
    for (KiCadRuleCondition condition : clearanceConditions) {
      selectors.addAll(condition.courtyardSelectors());
    }
    Map<String, Component> components = new HashMap<>();
    Set<String> duplicates = new HashSet<>();
    for (Component component : board.components.getAll()) {
      if (component != null
          && component.name != null
          && components.putIfAbsent(component.name, component) != null) {
        duplicates.add(component.name);
      }
    }
    Map<String, Integer> references = new HashMap<>();
    for (KiCadCourtyards.Footprint footprint : courtyards.footprints()) {
      references.merge(footprint.reference(), 1, Integer::sum);
    }
    Map<String, Group> bySignature = new LinkedHashMap<>();
    Set<String> matched = new HashSet<>();
    for (KiCadCourtyards.Footprint footprint : courtyards.footprints()) {
      String ref = footprint.reference();
      Component component =
          duplicates.contains(ref) || references.get(ref) > 1 ? null : components.get(ref);
      for (int side = 0; side < 2; side++) {
        KiCadCourtyards.Side shapes = side == 0 ? footprint.front() : footprint.back();
        if (shapes.outlines() == null || shapes.outlines().isEmpty()) {
          continue;
        }
        Courtyard touched =
            new Courtyard(
                ref,
                footprint.libraryId(),
                side == 0 ? Tri.TRUE : Tri.FALSE,
                side == 1 ? Tri.TRUE : Tri.FALSE);
        StringBuilder signature = new StringBuilder();
        boolean any = false;
        for (String selector : selectors) {
          boolean selected = KiCadRuleCondition.selects(selector, touched) == Tri.TRUE;
          if (selected) {
            matched.add(selector);
          }
          any |= selected;
          signature.append(selected ? '1' : '0');
        }
        if (!any) {
          continue;
        }
        Group group = bySignature.computeIfAbsent(signature.toString(), s -> new Group(touched));
        int id = component == null ? 0 : component.id;
        if (id > 0) {
          group.components.add(id);
        }
        for (KiCadCourtyards.Outline outline : shapes.outlines()) {
          group.areas.add(result.addArea(area(id, outline)));
        }
      }
    }
    groups.addAll(bySignature.values());
    for (WidthRule rule : widthRules) {
      if (rule.condition() == null) {
        continue;
      }
      for (String selector : rule.condition().courtyardSelectors()) {
        if (!matched.contains(selector)) {
          warnings.add(
              "rule '"
                  + rule.name()
                  + "': '"
                  + selector.substring(1)
                  + "' names no usable courtyard of the KiCad board");
        }
      }
    }
  }

  private AreaTraceRules.Area area(int componentId, KiCadCourtyards.Outline outline) {
    Communication communication = board.communication;
    int n = outline.xUm().length;
    double[] x = new double[n];
    double[] y = new double[n];
    for (int i = 0; i < n; i++) {
      FloatPoint p =
          communication.coordinateTransform.dsnToBoard(
              new double[] {
                Unit.scale(outline.xUm()[i], Unit.UM, communication.unit),
                Unit.scale(-outline.yUm()[i], Unit.UM, communication.unit)
              });
      x[i] = p.x;
      y[i] = p.y;
    }
    return new AreaTraceRules.Area(board, componentId, x, y);
  }

  /** Whether the net may get a reduced clearance: with width rules, only the nets they govern. */
  boolean clearanceAllowed(int net) {
    Widths[] out = outside.get(net);
    if (out == null) {
      return true;
    }
    for (Widths w : out) {
      if (w.isSet()) {
        return true;
      }
    }
    Net n = board.rules.nets.get(net);
    for (Group group : groups) {
      Item item = trace(n, group.touched);
      for (int layer = 0; layer < out.length; layer++) {
        if (widths(item, layer, cache, null, null).isSet()) {
          return true;
        }
      }
    }
    return false;
  }

  void setClearance(int net, int group, Clearance clearance) {
    clearances.computeIfAbsent(net, k -> new HashMap<>()).put(group, clearance);
  }

  /** The outside widths of each net by layer, computed before net classes change. */
  private final Map<Integer, Widths[]> outside = new LinkedHashMap<>();

  private final Map<String, Widths> cache = new HashMap<>();

  /** Evaluates the outside widths and returns, per net, the half widths to route at. */
  Map<Integer, int[]> outsideHalfWidths() {
    Map<Integer, int[]> targets = new LinkedHashMap<>();
    if (widthRules.isEmpty()) {
      return targets;
    }
    Set<WidthRule> used = new HashSet<>();
    Set<WidthRule> unknown = new HashSet<>();
    List<Item> items = new ArrayList<>();
    int layers = board.getLayerCount();
    for (Map.Entry<Integer, String> entry : classNames.entrySet()) {
      Net net = board.rules.nets.get(entry.getKey());
      Item item = trace(net, List.of());
      items.add(item);
      Widths[] widths = new Widths[layers];
      int[] target = new int[layers];
      for (int layer = 0; layer < layers; layer++) {
        widths[layer] = widths(item, layer, cache, used, unknown);
        int current = net.getNetClass().getTraceHalfWidth(layer);
        Widths w = widths[layer];
        int value = w.preferred() > 0 ? w.preferred() : current;
        value = Math.max(value, w.min());
        if (w.max() > 0) {
          value = Math.max(w.min(), Math.min(value, w.max()));
        }
        target[layer] = value;
      }
      outside.put(entry.getKey(), widths);
      targets.put(entry.getKey(), target);
    }
    for (int g = 0; g < groups.size(); g++) {
      for (int n : classNames.keySet()) {
        Item item = trace(board.rules.nets.get(n), groups.get(g).touched);
        for (int layer = 0; layer < layers; layer++) {
          widths(item, layer, cache, used, unknown);
        }
      }
    }
    for (WidthRule rule : widthRules) {
      String prefix = "rule '" + rule.name() + "': ";
      if (rule.condition() != null) {
        for (String part : rule.condition().namesMatchingNothing(items)) {
          warnings.add(
              prefix + part + " matches no net class or net of the design (misspelt or renamed?)");
        }
      }
      if (unknown.contains(rule)) {
        warnings.add(
            prefix
                + "condition cannot be evaluated for a single track: its minimum width applies"
                + " wherever the rule may match");
      } else if (!used.contains(rule)
          && rule.condition() != null
          && rule.condition().testsTheCourtyard()) {
        warnings.add(prefix + "constraint track_width matches no track of the design");
      }
    }
    return targets;
  }

  private Item trace(Net net, List<Courtyard> touched) {
    return new Item(
        ItemType.TRACK,
        net.name,
        classNames.get(net.netNumber),
        null,
        null,
        false,
        null,
        null,
        touched);
  }

  private Widths widths(
      Item item, int layer, Map<String, Widths> memo, Set<WidthRule> used, Set<WidthRule> unknown) {
    StringBuilder key = new StringBuilder();
    for (WidthRule rule : widthRules) {
      if (!rule.layers()[layer]) {
        key.append('-');
        continue;
      }
      Tri match = rule.condition() == null ? Tri.TRUE : rule.condition().evaluate(item);
      key.append(match.ordinal());
      if (used != null && match == Tri.TRUE) {
        used.add(rule);
      } else if (unknown != null && match == Tri.UNKNOWN) {
        unknown.add(rule);
      }
    }
    return memo.computeIfAbsent(key.toString(), k -> evaluate(k));
  }

  private Widths evaluate(String matches) {
    Widths w = Widths.NONE;
    for (int i = 0; i < matches.length(); i++) {
      char m = matches.charAt(i);
      if (m == '-') {
        continue;
      }
      Tri match = Tri.values()[m - '0'];
      ConstraintBounds b = widthRules.get(i).bounds();
      int min = b.minimumUm() == null ? 0 : halfUp(b.minimumUm());
      int opt = b.optUm() == null ? 0 : halfUp(b.optUm());
      int max = b.maxUm() == null ? 0 : halfDown(b.maxUm());
      if (match == Tri.TRUE) {
        // KiCad overrides each bound on its own
        w =
            new Widths(
                min > 0 ? min : w.min(), opt > 0 ? opt : w.preferred(), max > 0 ? max : w.max());
      } else if (match == Tri.UNKNOWN && min > w.min()) {
        w = new Widths(min, w.preferred(), w.max());
      }
    }
    if (w.preferred() > 0) {
      int preferred = Math.max(w.preferred(), w.min());
      if (w.max() > 0) {
        preferred = Math.max(w.min(), Math.min(preferred, w.max()));
      }
      w = new Widths(w.min(), preferred, w.max());
    }
    return w;
  }

  private int halfUp(double um) {
    return (int) Math.ceil(board.communication.physicalToBoard(um, Unit.UM) / 2 - 1e-6);
  }

  private int halfDown(double um) {
    return Math.max(
        1, (int) Math.floor(board.communication.physicalToBoard(um, Unit.UM) / 2 + 1e-6));
  }

  /** Stores the rules on the board, once the net classes have their outside widths. */
  void finish() {
    int layers = board.getLayerCount();
    for (int n : classNames.keySet()) {
      Net net = board.rules.nets.get(n);
      Widths[] out = outside.get(n);
      Map<Integer, Clearance> reduced = clearances.getOrDefault(n, Map.of());
      AreaTraceRules.LayerRule[] rules = new AreaTraceRules.LayerRule[layers];
      boolean any = false;
      for (int layer = 0; layer < layers; layer++) {
        Widths o = out == null ? Widths.NONE : out[layer];
        int full = net.getNetClass().getTraceHalfWidth(layer);
        List<AreaTraceRules.Zone> zones = new ArrayList<>();
        for (int g = 0; g < groups.size(); g++) {
          int preferred = 0;
          int min = 0;
          if (out != null) {
            Widths in = widths(trace(net, groups.get(g).touched), layer, cache, null, null);
            if (!in.equals(o)) {
              int floor = in.min() > 0 ? in.min() : in.preferred();
              int target = in.preferred() > 0 ? in.preferred() : floor;
              if (floor > 0 && floor < full) {
                min = floor;
                preferred = Math.min(target, full);
              }
            }
          }
          // With courtyard width rules, the reduced clearance serves the nets they govern.
          Clearance c = out != null && !o.isSet() && min == 0 ? null : reduced.get(g);
          if (min > 0 || c != null) {
            zones.add(
                new AreaTraceRules.Zone(
                    groups.get(g).areas,
                    preferred,
                    min,
                    c == null ? -1 : c.clearanceClass(),
                    c == null ? -1 : c.baseClass(),
                    c == null ? 0 : c.saving()[layer]));
          }
        }
        if (o.min() > 0 || !zones.isEmpty()) {
          rules[layer] = new AreaTraceRules.LayerRule(o.min(), zones);
          any = true;
        }
      }
      if (any) {
        result.put(n, rules);
      }
    }
    if (!result.isEmpty()) {
      board.rules.setAreaTraceRules(result);
    }
  }
}
