package app.freerouting.autoroute.maze;

import app.freerouting.autoroute.expansion.ExpansionDoor;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.rules.AreaTraceRules;
import app.freerouting.rules.AreaTraceRules.LayerRule;
import app.freerouting.rules.AreaTraceRules.Zone;
import java.util.IdentityHashMap;
import java.util.Map;

/** The area-dependent trace widths and clearances of one net during one connection search. */
public final class AreaRouting {

  private final AutorouteControl ctrl;
  private final LayerRule[] rules;
  private final int[] fullHalfWidth;
  private final int minAllowed;
  private final Map<ExpansionDoor, Integer> doorSavings = new IdentityHashMap<>();
  private boolean narrowest;

  private AreaRouting(AutorouteControl ctrl, LayerRule[] rules, int minAllowed) {
    this.ctrl = ctrl;
    this.rules = rules;
    this.fullHalfWidth = ctrl.traceHalfWidth.clone();
    this.minAllowed = minAllowed;
  }

  /** The area routing of the net of {@code ctrl}, or null if the net has no area rules. */
  static AreaRouting create(AutorouteControl ctrl, RoutingBoard board) {
    AreaTraceRules all = board.rules.getAreaTraceRules();
    LayerRule[] rules = all == null ? null : all.forNet(ctrl.netNumber);
    return rules == null
        ? null
        : new AreaRouting(ctrl, rules, board.rules.getMinAllowedTraceHalfWidth());
  }

  /** The rule on {@code layer}, or null; none while coupled differential pairs are searched. */
  public LayerRule rule(int layer) {
    return ctrl.coupledPartnerNetNumber >= 0 || layer < 0 || layer >= rules.length
        ? null
        : rules[layer];
  }

  /** Whether the generic neckdown of the router may narrow traces on {@code layer}. */
  public boolean genericNeckdownAllowed(int layer) {
    LayerRule rule = rule(layer);
    return rule == null || (rule.outsideMinHalfWidth <= 0 && !hasNarrowerZone(rule));
  }

  private static boolean hasNarrowerZone(LayerRule rule) {
    for (Zone zone : rule.zones) {
      if (zone.minHalfWidth > 0) {
        return true;
      }
    }
    return false;
  }

  /** Whether some zone allows a width below its preferred one. */
  boolean canNarrowFurther() {
    for (int layer = 0; layer < rules.length; layer++) {
      LayerRule rule = rule(layer);
      if (rule == null || !ctrl.layerActive[layer]) {
        continue;
      }
      for (Zone zone : rule.zones) {
        if (zone.minHalfWidth > 0 && minHalfWidth(zone, layer) < preferredHalfWidth(zone, layer)) {
          return true;
        }
      }
    }
    return false;
  }

  void setNarrowest(boolean value) {
    narrowest = value;
    doorSavings.clear();
  }

  /** Restores the outside minimum width where a caller narrowed the whole connection. */
  void enforceOutsideMinimum(RoutingBoard board) {
    doorSavings.clear();
    for (int layer = 0; layer < rules.length; layer++) {
      LayerRule rule = rule(layer);
      if (rule == null) {
        continue;
      }
      int floor = Math.min(rule.outsideMinHalfWidth, fullHalfWidth[layer]);
      if (ctrl.traceHalfWidth[layer] < floor) {
        int compensation = ctrl.compensatedTraceHalfWidth[layer] - ctrl.traceHalfWidth[layer];
        ctrl.traceHalfWidth[layer] = floor;
        ctrl.compensatedTraceHalfWidth[layer] = floor + compensation;
        ctrl.updateTraceClearanceOffset(layer, board);
      }
    }
  }

  /** The preferred half width inside {@code zone}. */
  public int preferredHalfWidth(Zone zone, int layer) {
    int full = ctrl.traceHalfWidth[layer];
    return zone.preferredHalfWidth <= 0
        ? full
        : Math.min(full, Math.max(zone.preferredHalfWidth, minAllowed));
  }

  /** The narrowest half width inside {@code zone}. */
  public int minHalfWidth(Zone zone, int layer) {
    int full = ctrl.traceHalfWidth[layer];
    return zone.minHalfWidth <= 0 ? full : Math.min(full, Math.max(zone.minHalfWidth, minAllowed));
  }

  /** The half width the search uses inside {@code zone}. */
  public int searchHalfWidth(Zone zone, int layer) {
    return narrowest ? minHalfWidth(zone, layer) : preferredHalfWidth(zone, layer);
  }

  /** The clearance class inside {@code zone}. */
  public int clearanceClass(Zone zone) {
    return zone != null
            && zone.clearanceClass >= 0
            && zone.baseClearanceClass == ctrl.traceClearanceClassIndex
        ? zone.clearanceClass
        : ctrl.traceClearanceClassIndex;
  }

  /** The zone at a point, or just outside one where a narrowed trace may still reach. */
  public Zone zoneAt(int layer, FloatPoint p) {
    LayerRule rule = rule(layer);
    if (rule == null || rule.zones.length == 0 || p == null) {
      return null;
    }
    Zone zone = rule.zoneAt(p.x, p.y);
    if (zone != null) {
      return zone;
    }
    zone = rule.zoneNear(p.x, p.y, AreaTraceRules.extension(ctrl.traceHalfWidth[layer]));
    return zone != null && zone.minHalfWidth > 0 ? zone : null;
  }

  /** How much less than the full compensated half width a trace needs at {@code p}. */
  public int saving(int layer, FloatPoint p) {
    Zone zone = zoneAt(layer, p);
    if (zone == null) {
      return 0;
    }
    int saving = ctrl.traceHalfWidth[layer] - searchHalfWidth(zone, layer);
    if (clearanceClass(zone) != ctrl.traceClearanceClassIndex) {
      saving += zone.clearanceSaving;
    }
    return Math.max(0, Math.min(saving, ctrl.compensatedTraceHalfWidth[layer] - 1));
  }

  /** The saving at the centre of a shape. */
  public int saving(int layer, TileShape shape) {
    if (shape == null || shape.isEmpty() || rule(layer) == null) {
      return 0;
    }
    IntBox box = shape.boundingBox();
    return saving(
        layer,
        new FloatPoint((box.ll.x + (double) box.ur.x) / 2, (box.ll.y + (double) box.ur.y) / 2));
  }

  /**
   * The compensated half width that divides {@code door} into sections. It depends on the door
   * alone, so that the sections stay the same during one search.
   */
  public int doorHalfWidth(ExpansionDoor door, int layer) {
    Integer saving = doorSavings.get(door);
    if (saving == null) {
      saving = saving(layer, door.getShape());
      doorSavings.put(door, saving);
    }
    return ctrl.compensatedTraceHalfWidth[layer] - saving;
  }

  /** The compensated half width at {@code p}. */
  public int halfWidthAt(int layer, FloatPoint p) {
    return ctrl.compensatedTraceHalfWidth[layer] - saving(layer, p);
  }
}
