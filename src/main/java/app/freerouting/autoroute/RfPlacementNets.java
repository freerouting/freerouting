package app.freerouting.autoroute;

import app.freerouting.autoroute.RfPlacementModel.NetLink;
import app.freerouting.autoroute.RfPlacementModel.Pad;
import app.freerouting.autoroute.RfPlacementModel.Part;
import app.freerouting.autoroute.decoupling.CapacitorCandidate;
import app.freerouting.autoroute.decoupling.DecouplingIdentifier;
import app.freerouting.autoroute.decoupling.Verdict;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.rules.Net;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Decides which nets are ground, supply and RF for layout placement. Pin types, copper planes and
 * connections decide first. Net names only help where those say nothing.
 */
final class RfPlacementNets {

  /**
   * Copper zones of one net must cover this share of the board to count as a plane. Smaller zones
   * are local pours that tie a few pads together, so their nets stay ordinary connections.
   */
  static final double PLANE_SHARE = 0.1;

  // Without pin types, this many capacitors to ground on one net mark it as a supply.
  private static final int SUPPLY_CAPACITORS = 3;

  private static final Pattern GROUND_NAME =
      Pattern.compile("(.*[_.-])?[ADPSC]?GND\\d*([_.-].*)?|GROUND|EARTH|[AD]?VSS\\d*");
  private static final Pattern GROUND_PIN =
      Pattern.compile("[ADPIO]*[0-9]?(GND|VSS|GROUND)[A-Z0-9_{}.-]*");
  private static final Pattern SUPPLY_NAME =
      Pattern.compile(
          "[+-].*|.*V(CC|DD).*|V(IN|OUT|BUS|BAT|BATT|SYS|PWR|SUPPLY|MAIN)([_0-9].*)?|V_.*"
              + "|\\d+V\\d*(V)?([_.-].*)?|\\d+\\.\\d+V.*|.*[_-]\\d+V\\d*");
  // Names of control and sense signals that mention a supply.
  private static final Pattern CONTROL_NAME =
      Pattern.compile(
          ".*[_ .-](EN|ENABLE|ON|OFF|REQ|PG|PGOOD|GOOD|OK|DET|DETECT|SENSE|SNS|MON|CTRL|CTL|FLT"
              + "|FAULT|STAT|ALERT|SEL)([_ .-].*|\\d*)");
  private static final Pattern RF_CLASS = Pattern.compile("RF([_ .-].*|\\d.*)?");

  private final RfPlacementModel model;
  private final List<Pattern> chosenRf = new ArrayList<>();
  private final Map<Integer, Double> planeShare = new HashMap<>();
  private final Map<Long, Double> layerShare = new HashMap<>();

  RfPlacementNets(RfPlacementModel model) {
    this.model = model;
    String[] chosen = model.job.routerSettings.rf.layoutRfNets;
    if (chosen != null) {
      for (String entry : chosen) {
        if (entry != null && !entry.isBlank()) {
          chosenRf.add(glob(entry.strip()));
        }
      }
    }
    double board = 0.0;
    for (double[][] polygon : model.outline) {
      double area = 0.0;
      for (int i = 0; i < polygon.length; i++) {
        double[] a = polygon[i];
        double[] b = polygon[(i + 1) % polygon.length];
        area += a[0] * b[1] - b[0] * a[1];
      }
      board += Math.abs(area) / 2.0;
    }
    for (ConductionArea area : model.job.board.getConductionAreas()) {
      if (area.getArea() == null || area.getComponentId() > 0 || board <= 0.0) {
        continue;
      }
      FloatPoint[] corners = area.getArea().cornerApproxArr();
      double sum = 0.0;
      for (int i = 0; corners != null && i < corners.length; i++) {
        FloatPoint a = corners[i];
        FloatPoint b = corners[(i + 1) % corners.length];
        sum += a.x * b.y - b.x * a.y;
      }
      double share = Math.abs(sum) / 2.0 / (model.scale * model.scale) / board;
      for (int i = 0; i < area.netCount(); i++) {
        planeShare.merge(area.getNetNumber(i), share, Double::sum);
        layerShare.merge(layerKey(area.getNetNumber(i), area.getLayer()), share, Double::sum);
      }
    }
  }

  private static Pattern glob(String text) {
    StringBuilder regex = new StringBuilder();
    for (String piece : text.split("\\*", -1)) {
      if (regex.length() > 0) {
        regex.append(".*");
      }
      regex.append(Pattern.quote(piece));
    }
    return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE);
  }

  private static String leaf(String name) {
    String upper = name == null ? "" : name.toUpperCase(Locale.ROOT);
    return upper.substring(upper.lastIndexOf('/') + 1);
  }

  private static String className(Net net) {
    return net.getNetClass() == null || net.getNetClass().getExportName() == null
        ? ""
        : net.getNetClass().getExportName();
  }

  /** Whether the net has a copper plane large enough to carry it across the board. */
  boolean plane(Net net) {
    Double share = planeShare.get(net.netNumber);
    // A plane flag without any zone was set on purpose by the user or the input file.
    return share == null ? net.containsPlane() : share >= PLANE_SHARE;
  }

  private static long layerKey(int net, int layer) {
    return ((long) net << 32) | layer;
  }

  /** Whether the net has a plane on this layer. A small pour beside a plane elsewhere is none. */
  boolean planeOn(Net net, int layer) {
    return plane(net)
        && layerShare.getOrDefault(layerKey(net.netNumber, layer), 0.0) >= PLANE_SHARE;
  }

  /** RF by value, by the documented class rule, or by the user's list. */
  boolean rf(Net net) {
    if (net.getEffectiveRfSpec() != null) {
      return true;
    }
    String name = net.name == null ? "" : net.name;
    String shortName = name.substring(name.lastIndexOf('/') + 1);
    for (Pattern pattern : chosenRf) {
      if (pattern.matcher(name).matches() || pattern.matcher(shortName).matches()) {
        return true;
      }
    }
    for (String part : className(net).split(",")) {
      String one = part.strip();
      if (RF_CLASS.matcher(one.toUpperCase(Locale.ROOT)).matches()) {
        return true;
      }
      for (Pattern pattern : chosenRf) {
        if (pattern.matcher(one).matches()) {
          return true;
        }
      }
    }
    return false;
  }

  static boolean groundName(String name) {
    return GROUND_NAME.matcher(leaf(name)).matches();
  }

  static boolean supplyName(String name) {
    String text = leaf(name);
    return SUPPLY_NAME.matcher(text).matches() && !CONTROL_NAME.matcher(text).matches();
  }

  /** Fills in the role of every net. */
  void classify(List<NetLink> links, Map<NetLink, Net> source) {
    boolean pinTypes = false;
    for (NetLink link : links) {
      Net net = source.get(link);
      link.rf = rf(net);
      link.plane = plane(net);
      String netClass = className(net).toUpperCase(Locale.ROOT);
      link.power = netClass.contains("POWER") || netClass.contains("PWR");
      int powered = 0;
      int grounded = 0;
      for (Pad pad : link.pads) {
        if (pad.power) {
          pinTypes = true;
          powered++;
          if (GROUND_PIN.matcher(pad.function.toUpperCase(Locale.ROOT)).matches()) {
            grounded++;
          }
        }
      }
      link.powered = powered > 0;
      link.ground = !link.rf && ((powered > 0 && grounded * 2 >= powered) || groundName(net.name));
    }
    findUnnamedGround(links);
    Set<Integer> rails = identifiedRails();
    for (NetLink link : links) {
      if (link.rf || link.ground) {
        continue;
      }
      boolean named = supplyName(link.name);
      if (link.powered || link.plane) {
        link.supply = true;
        continue;
      }
      int capacitors = shuntCapacitors(link);
      boolean served = link.parts.stream().anyMatch(p -> p.isIc() && p.pads.size() >= 3);
      if (!pinTypes && served && capacitors >= SUPPLY_CAPACITORS && rails.contains(link.number)) {
        link.supply = true;
      } else if (link.power && !CONTROL_NAME.matcher(leaf(link.name)).matches()) {
        // A power class alone may also hold switched loads, so it needs a hint of a rail.
        link.supply = named || capacitors > 0;
      } else {
        link.supply = named && (!pinTypes || capacitors > 0 || !hasSignalPins(link));
      }
    }
  }

  private static boolean hasSignalPins(NetLink link) {
    for (Pad pad : link.pads) {
      if (pad.part.isIc() && pad.typed && !pad.passive) {
        return true;
      }
    }
    return false;
  }

  /**
   * When no net is known as ground, the plane or powered net that joins the most parts is taken,
   * provided it joins clearly more parts than any other net.
   */
  private static void findUnnamedGround(List<NetLink> links) {
    NetLink first = null;
    int second = 0;
    for (NetLink link : links) {
      if (link.ground) {
        return;
      }
      if (first == null || link.parts.size() > first.parts.size()) {
        second = first == null ? 0 : first.parts.size();
        first = link;
      } else {
        second = Math.max(second, link.parts.size());
      }
    }
    if (first != null
        && !first.rf
        && (first.plane || first.powered)
        && !supplyName(first.name)
        && first.parts.size() >= 8
        && first.parts.size() >= 2 * second) {
      first.ground = true;
    }
  }

  private static int shuntCapacitors(NetLink link) {
    int count = 0;
    for (Part part : link.parts) {
      if (part.pads.size() == 2 && "capacitor".equals(part.kind)) {
        NetLink a = part.pads.get(0).net;
        NetLink b = part.pads.get(1).net;
        NetLink other = a == link ? b : a;
        if (other != null && other.ground) {
          count++;
        }
      }
    }
    return count;
  }

  private Set<Integer> identifiedRails() {
    Set<Integer> rails = new HashSet<>();
    try {
      for (CapacitorCandidate candidate :
          DecouplingIdentifier.identify(model.job.board).candidates()) {
        if (candidate.verdict() == Verdict.DECOUPLING || candidate.verdict() == Verdict.REVIEW) {
          model.decoupling.put(candidate.componentId(), candidate.railNetNumber());
          if (candidate.verdict() == Verdict.DECOUPLING) {
            rails.add(candidate.railNetNumber());
          }
        }
      }
    } catch (RuntimeException e) {
      model.job.logWarning(
          "Decoupling capacitors were found by pin type and net name only: " + e.getMessage());
    }
    return rails;
  }
}
