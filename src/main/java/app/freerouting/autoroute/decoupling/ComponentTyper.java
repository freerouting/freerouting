package app.freerouting.autoroute.decoupling;

import app.freerouting.board.model.items.Pin;
import app.freerouting.geometry.planar.IntBox;
import app.freerouting.geometry.planar.IntPoint;
import app.freerouting.geometry.planar.Point;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Classifies a component into structural topological categories based on its pin count, pad
 * geometry, and layer placement.
 */
public final class ComponentTyper {

  private ComponentTyper() {}

  /** Result of typing a component, including any soft topological flags. */
  public record TypingResult(ComponentType type, boolean isXtalLike) {}

  private static final java.util.regex.Pattern XTAL_NAME_PATTERN =
      java.util.regex.Pattern.compile("(?i)^(Y|X|XTAL|OSC)[0-9_].*");

  private static final java.util.regex.Pattern CONNECTOR_NAME_PATTERN =
      java.util.regex.Pattern.compile("(?i)^(J|P|JP|HDR|CN|CONN|PIN)[0-9_].*");

  private static final java.util.regex.Pattern NON_IC_NAME_PATTERN =
      java.util.regex.Pattern.compile(
          "(?i)^(R|RN|L|FB|FL|D|LED|Q|FET|T|TR|J|JP|HDR|P|TP|F|RV|MOV|Y|X|XTAL|OSC|SW|BTN|KEY|PUSH|RESET|S|K)[0-9_].*");

  /**
   * Types a component given its ordered list of pins.
   *
   * @param pins all pins belonging to the component
   * @return the classified {@link ComponentType} and secondary topological flags
   */
  public static TypingResult classify(List<Pin> pins) {
    return classify(pins, null);
  }

  /**
   * Types a component given its ordered list of pins and reference designator name.
   *
   * @param pins all pins belonging to the component
   * @param compName reference designator name, or null/empty if unknown
   * @return the classified {@link ComponentType} and secondary topological flags
   */
  public static TypingResult classify(List<Pin> pins, String compName) {
    if (pins == null || pins.isEmpty()) {
      return new TypingResult(ComponentType.OTHER, false);
    }

    String name = compName != null ? compName.trim() : "";
    boolean nameIsXtal = !name.isEmpty() && XTAL_NAME_PATTERN.matcher(name).matches();
    boolean nameIsConnector = !name.isEmpty() && CONNECTOR_NAME_PATTERN.matcher(name).matches();
    boolean nameIsNonIc = !name.isEmpty() && NON_IC_NAME_PATTERN.matcher(name).matches();

    int pinCount = pins.size();

    // 1. Check for TWO_PIN_SMD
    if (pinCount == 2) {
      Pin p0 = pins.get(0);
      Pin p1 = pins.get(1);
      boolean isP0Smd = p0.firstLayer() == p0.lastLayer();
      boolean isP1Smd = p1.firstLayer() == p1.lastLayer();
      boolean sameLayer = p0.firstLayer() == p1.firstLayer();
      boolean validNets = p0.netCount() == 1 && p1.netCount() == 1;

      if (isP0Smd && isP1Smd && sameLayer && validNets) {
        return new TypingResult(ComponentType.TWO_PIN_SMD, nameIsXtal);
      }
      return new TypingResult(ComponentType.OTHER, nameIsXtal);
    }

    if (pinCount < 2) {
      return new TypingResult(ComponentType.OTHER, nameIsXtal);
    }

    if (nameIsXtal) {
      return new TypingResult(ComponentType.OTHER, true);
    }

    // 2. Count SMD vs THT and collect distinct nets
    int smdCount = 0;
    Set<Integer> distinctNets = new HashSet<>();

    for (Pin pin : pins) {
      if (pin.firstLayer() == pin.lastLayer()) {
        smdCount++;
      }
      for (int i = 0; i < pin.netCount(); i++) {
        int net = pin.getNetNumber(i);
        if (net > 0) {
          distinctNets.add(net);
        }
      }
    }

    // Check for XTAL_LIKE soft flag: pinCount == 4, all pad bboxes identical, <= 3 distinct nets,
    // >= 2 pins on one net
    boolean isXtalLike = false;
    if (pinCount == 4 && distinctNets.size() <= 3 && arePadBoxesIdentical(pins)) {
      // Check if at least 2 pins share a net
      for (int net : distinctNets) {
        int count = 0;
        for (Pin pin : pins) {
          for (int i = 0; i < pin.netCount(); i++) {
            if (pin.getNetNumber(i) == net) {
              count++;
            }
          }
        }
        if (count >= 2) {
          isXtalLike = true;
          break;
        }
      }
    }

    // 3. Check for CONNECTOR_LIKE
    // Condition A: RefDes indicates connector
    // Condition B: Pin count >= 3 and mostly through-hole (< 50% SMD)
    // Condition C: Pin count >= 3, all pad bboxes identical, and all pin centers collinear
    boolean mostlyThroughHole = (smdCount * 2) < pinCount;
    boolean isCollinearHeader = arePadBoxesIdentical(pins) && arePinCentersCollinear(pins);

    if (nameIsConnector || mostlyThroughHole || isCollinearHeader) {
      return new TypingResult(ComponentType.CONNECTOR_LIKE, isXtalLike);
    }

    // 4. Check for IC: pinCount >= 3, at least 2 distinct nets, SMD fraction >= 50%
    // Non-ICs (diodes, transistors, switches, passives, crystals) must never be classified as ICs
    if (!nameIsNonIc && !isXtalLike && distinctNets.size() >= 2 && (smdCount * 2) >= pinCount) {
      return new TypingResult(ComponentType.IC, false);
    }

    return new TypingResult(ComponentType.OTHER, isXtalLike);
  }

  private static boolean arePadBoxesIdentical(List<Pin> pins) {
    if (pins.isEmpty()) {
      return false;
    }
    IntBox firstBox = pins.get(0).boundingBox();
    if (firstBox == null) {
      return false;
    }
    int w0 = firstBox.width();
    int h0 = firstBox.height();

    for (int i = 1; i < pins.size(); i++) {
      IntBox box = pins.get(i).boundingBox();
      if (box == null || box.width() != w0 || box.height() != h0) {
        return false;
      }
    }
    return true;
  }

  private static boolean arePinCentersCollinear(List<Pin> pins) {
    if (pins.size() <= 2) {
      return true;
    }
    Point p0 = pins.get(0).getCenter();
    Point p1 = pins.get(1).getCenter();
    if (p0 == null || p1 == null) {
      return false;
    }

    // Find the first distinct point from p0 to establish line direction
    int secondIdx = 1;
    while (secondIdx < pins.size()) {
      Point center = pins.get(secondIdx).getCenter();
      if (center == null) {
        return false;
      }
      if (!center.equals(p0)) {
        break;
      }
      secondIdx++;
    }
    if (secondIdx >= pins.size()) {
      return true; // All centers coincident
    }
    Point pDir = pins.get(secondIdx).getCenter();
    long dx0 = getX(pDir) - getX(p0);
    long dy0 = getY(pDir) - getY(p0);

    for (int i = secondIdx + 1; i < pins.size(); i++) {
      Point pi = pins.get(i).getCenter();
      if (pi == null) {
        return false;
      }
      long dxi = getX(pi) - getX(p0);
      long dyi = getY(pi) - getY(p0);
      // 2D cross product: dx0 * dyi - dy0 * dxi == 0
      if ((dx0 * dyi - dy0 * dxi) != 0) {
        return false;
      }
    }
    return true;
  }

  private static long getX(Point p) {
    if (p instanceof IntPoint ip) {
      return ip.x;
    }
    return Math.round(p.toFloat().x);
  }

  private static long getY(Point p) {
    if (p instanceof IntPoint ip) {
      return ip.y;
    }
    return Math.round(p.toFloat().y);
  }
}
