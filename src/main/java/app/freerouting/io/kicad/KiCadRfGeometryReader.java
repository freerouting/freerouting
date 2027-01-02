package app.freerouting.io.kicad;

import app.freerouting.rules.RfMeasuredGeometry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Reads RF measurement geometry from a KiCad board file. */
public final class KiCadRfGeometryReader {

  // Stackup the RF scoring network was trained on. Its inputs are defined against these values.
  private static final double SIM_HEIGHT_MM = 0.635;
  private static final double SIM_EPSILON = 3.66;
  private static final double SIM_COPPER_MM = 0.035;

  private KiCadRfGeometryReader() {}

  /** Reads geometry from a board file. */
  public static RfMeasuredGeometry.Board read(Path path) throws IOException {
    return parse(Files.readString(path, StandardCharsets.UTF_8));
  }

  /** Parses geometry from board text. */
  public static RfMeasuredGeometry.Board parse(String text) {
    Node root = Parser.parse(text);
    Map<Integer, String> nets = new HashMap<>();
    List<RfMeasuredGeometry.Pad> pads = new ArrayList<>();
    List<RfMeasuredGeometry.Footprint> footprints = new ArrayList<>();
    List<RfMeasuredGeometry.Track> tracks = new ArrayList<>();
    List<RfMeasuredGeometry.Via> vias = new ArrayList<>();
    List<RfMeasuredGeometry.Zone> zones = new ArrayList<>();
    for (Node child : root.children) {
      if ("net".equals(child.name) && child.atoms.size() >= 2 && child.children.isEmpty()) {
        nets.put(Integer.parseInt(child.atoms.get(0)), unquote(child.atoms.get(1)));
      }
    }
    for (Node child : root.children) {
      if ("footprint".equals(child.name) || "module".equals(child.name)) {
        readFootprint(child, nets, pads, footprints);
      } else if ("segment".equals(child.name) || "arc".equals(child.name)) {
        tracks.add(readTrack(child, nets));
      } else if ("via".equals(child.name)) {
        vias.add(readVia(child, nets));
      } else if ("zone".equals(child.name)) {
        zones.add(readZone(child, nets));
      }
    }
    return new RfMeasuredGeometry.Board(pads, footprints, tracks, vias, zones, readStackup(root));
  }

  private static void readFootprint(
      Node footprint,
      Map<Integer, String> nets,
      List<RfMeasuredGeometry.Pad> pads,
      List<RfMeasuredGeometry.Footprint> footprints) {
    double[] at = at(footprint);
    String ref = reference(footprint);
    List<RfMeasuredGeometry.Pad> owned = new ArrayList<>();
    for (Node child : footprint.children) {
      if (!"pad".equals(child.name) || child.atoms.size() < 2) {
        continue;
      }
      String number = unquote(child.atoms.get(0));
      double[] padAt = at(child);
      double[] size = size(child);
      double[] board = transform(at[0], at[1], at[2], padAt[0], padAt[1]);
      RfMeasuredGeometry.Pad pad =
          new RfMeasuredGeometry.Pad(
              ref, number, netName(child, nets), board[0], board[1], size[0], size[1]);
      pads.add(pad);
      owned.add(pad);
    }
    footprints.add(new RfMeasuredGeometry.Footprint(ref, owned));
  }

  private static RfMeasuredGeometry.Track readTrack(Node node, Map<Integer, String> nets) {
    double[] start = point(node, "start");
    double[] end = point(node, "end");
    Double midX = null;
    Double midY = null;
    if ("arc".equals(node.name)) {
      double[] mid = point(node, "mid");
      midX = mid[0];
      midY = mid[1];
    }
    return new RfMeasuredGeometry.Track(
        start[0],
        start[1],
        midX,
        midY,
        end[0],
        end[1],
        number(node, "width"),
        text(node, "layer"),
        netName(node, nets));
  }

  private static RfMeasuredGeometry.Via readVia(Node node, Map<Integer, String> nets) {
    double[] at = at(node);
    return new RfMeasuredGeometry.Via(at[0], at[1], number(node, "size"), netName(node, nets));
  }

  private static RfMeasuredGeometry.Zone readZone(Node node, Map<Integer, String> nets) {
    List<double[]> outline = new ArrayList<>();
    boolean keepout = false;
    for (Node child : node.children) {
      if ("keepout".equals(child.name)) {
        keepout = true;
      }
      if ("polygon".equals(child.name)) {
        for (Node pts : child.children) {
          if (!"pts".equals(pts.name)) {
            continue;
          }
          for (Node xy : pts.children) {
            if ("xy".equals(xy.name) && xy.atoms.size() >= 2) {
              outline.add(
                  new double[] {parseNumber(xy.atoms.get(0)), parseNumber(xy.atoms.get(1))});
            }
          }
        }
      }
    }
    String net = text(node, "net_name");
    if (net == null) {
      net = netName(node, nets);
    }
    return new RfMeasuredGeometry.Zone(net == null ? "" : net, outline, keepout);
  }

  private static RfMeasuredGeometry.Stackup readStackup(Node root) {
    Node setup = child(root, "setup");
    Node stackup = setup == null ? null : child(setup, "stackup");
    if (stackup == null) {
      return new RfMeasuredGeometry.Stackup(
          "simulation", SIM_HEIGHT_MM, SIM_EPSILON, SIM_COPPER_MM);
    }
    Double copper = null;
    double dielectric = 0.0;
    double epsilonSum = 0.0;
    double epsilonWeight = 0.0;
    boolean seenFront = false;
    for (Node layer : stackup.children) {
      if (!"layer".equals(layer.name) || layer.atoms.isEmpty()) {
        continue;
      }
      String name = unquote(layer.atoms.get(0));
      String type = text(layer, "type");
      Double thickness = optionalNumber(layer, "thickness");
      Double epsilon = optionalNumber(layer, "epsilon_r");
      boolean copperLayer =
          "F.Cu".equals(name)
              || name.endsWith(".Cu")
              || (type != null && type.toLowerCase(Locale.ROOT).contains("copper"));
      if (!seenFront && ("F.Cu".equals(name) || (copperLayer && name.startsWith("F.")))) {
        seenFront = true;
        copper = thickness;
        continue;
      }
      if (!seenFront) {
        continue;
      }
      if (copperLayer) {
        break;
      }
      if (thickness != null) {
        dielectric += thickness;
        if (epsilon != null) {
          epsilonSum += epsilon * thickness;
          epsilonWeight += thickness;
        }
      }
    }
    if (dielectric <= 0.0) {
      return new RfMeasuredGeometry.Stackup(
          "simulation", SIM_HEIGHT_MM, SIM_EPSILON, copper == null ? SIM_COPPER_MM : copper);
    }
    return new RfMeasuredGeometry.Stackup(
        "board", dielectric, epsilonWeight == 0.0 ? null : epsilonSum / epsilonWeight, copper);
  }

  private static String reference(Node footprint) {
    for (Node child : footprint.children) {
      if ("property".equals(child.name)
          && child.atoms.size() >= 2
          && "Reference".equals(unquote(child.atoms.get(0)))) {
        return unquote(child.atoms.get(1));
      }
      if ("fp_text".equals(child.name)
          && child.atoms.size() >= 2
          && "reference".equals(child.atoms.get(0))) {
        return unquote(child.atoms.get(1));
      }
    }
    return "";
  }

  private static String netName(Node node, Map<Integer, String> nets) {
    Node net = child(node, "net");
    if (net == null || net.atoms.isEmpty()) {
      return "";
    }
    if (net.atoms.size() >= 2) {
      return unquote(net.atoms.get(1));
    }
    String token = unquote(net.atoms.get(0));
    try {
      return nets.getOrDefault(Integer.parseInt(token), token);
    } catch (NumberFormatException e) {
      return token;
    }
  }

  private static double[] transform(double fx, double fy, double degrees, double lx, double ly) {
    double radians = Math.toRadians(degrees);
    double cos = Math.cos(radians);
    double sin = Math.sin(radians);
    return new double[] {fx + lx * cos + ly * sin, fy - lx * sin + ly * cos};
  }

  private static double[] at(Node node) {
    Node at = child(node, "at");
    if (at == null || at.atoms.size() < 2) {
      return new double[] {0.0, 0.0, 0.0};
    }
    double rotation = at.atoms.size() >= 3 ? parseNumber(at.atoms.get(2)) : 0.0;
    return new double[] {parseNumber(at.atoms.get(0)), parseNumber(at.atoms.get(1)), rotation};
  }

  private static double[] size(Node node) {
    Node size = child(node, "size");
    if (size == null || size.atoms.size() < 2) {
      return new double[] {0.0, 0.0};
    }
    return new double[] {parseNumber(size.atoms.get(0)), parseNumber(size.atoms.get(1))};
  }

  private static double[] point(Node node, String name) {
    Node point = child(node, name);
    if (point == null || point.atoms.size() < 2) {
      return new double[] {0.0, 0.0};
    }
    return new double[] {parseNumber(point.atoms.get(0)), parseNumber(point.atoms.get(1))};
  }

  private static String text(Node node, String name) {
    Node child = child(node, name);
    if (child == null || child.atoms.isEmpty()) {
      return null;
    }
    return unquote(child.atoms.get(0));
  }

  private static double number(Node node, String name) {
    Double value = optionalNumber(node, name);
    return value == null ? 0.0 : value;
  }

  private static Double optionalNumber(Node node, String name) {
    Node child = child(node, name);
    if (child == null || child.atoms.isEmpty()) {
      return null;
    }
    return parseNumber(child.atoms.get(0));
  }

  private static Node child(Node node, String name) {
    for (Node child : node.children) {
      if (name.equals(child.name)) {
        return child;
      }
    }
    return null;
  }

  private static double parseNumber(String text) {
    return Double.parseDouble(text);
  }

  private static String unquote(String text) {
    if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
      return text.substring(1, text.length() - 1);
    }
    return text;
  }

  private static final class Node {
    final String name;
    final List<String> atoms = new ArrayList<>();
    final List<Node> children = new ArrayList<>();

    Node(String name) {
      this.name = name;
    }
  }

  private static final class Parser {
    private final String text;
    private int index;

    private Parser(String text) {
      this.text = text;
    }

    static Node parse(String text) {
      Parser parser = new Parser(text);
      parser.skip();
      if (parser.index >= text.length() || text.charAt(parser.index) != '(') {
        throw new IllegalArgumentException("KiCad board text does not start with a list");
      }
      return parser.list();
    }

    private Node list() {
      index++;
      skip();
      Node node = new Node(atom());
      while (true) {
        skip();
        if (index >= text.length()) {
          throw new IllegalArgumentException("KiCad board text ended inside a list");
        }
        char ch = text.charAt(index);
        if (ch == ')') {
          index++;
          return node;
        }
        if (ch == '(') {
          node.children.add(list());
        } else {
          node.atoms.add(atom());
        }
      }
    }

    private String atom() {
      skip();
      if (text.charAt(index) == '"') {
        int start = index++;
        while (index < text.length()) {
          char ch = text.charAt(index++);
          if (ch == '\\' && index < text.length()) {
            index++;
          } else if (ch == '"') {
            return text.substring(start, index);
          }
        }
        throw new IllegalArgumentException("KiCad board text has an unterminated string");
      }
      int start = index;
      while (index < text.length()) {
        char ch = text.charAt(index);
        if (ch == '(' || ch == ')' || Character.isWhitespace(ch)) {
          break;
        }
        index++;
      }
      return text.substring(start, index);
    }

    private void skip() {
      while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
        index++;
      }
    }
  }
}
