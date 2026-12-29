package app.freerouting.io.kicad;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Physical PCB stackup read from a KiCad {@code .kicad_pcb} file's {@code (setup (stackup ...))}
 * clause.
 *
 * <p>KiCad's Specctra DSN exporter does not emit copper-layer Z coordinates ({@code (property (z_mm
 * ...))}), so reading the physical stackup directly from {@code .kicad_pcb} provides exact via
 * barrel lengths, dielectric thicknesses, and relative permittivity ({@code epsilon_r}) for
 * length/skew DRC and impedance solvers.
 */
public final class KiCadBoardStackup {

  /** Copper layer entry with its thickness and computed center Z coordinate from top of board. */
  public record CopperLayerEntry(String name, double thicknessMm, double zMm) {}

  /** Dielectric layer entry between copper layers. */
  public record DielectricLayerEntry(
      String name,
      String type,
      double thicknessMm,
      String material,
      Double epsilonR,
      Double lossTangent) {}

  private final String sourceName;
  private final List<CopperLayerEntry> copperLayers;
  private final List<DielectricLayerEntry> dielectricLayers;
  private final double totalThicknessMm;
  private final Map<String, Double> zMmByCopperLayer;

  private KiCadBoardStackup(
      String sourceName,
      List<CopperLayerEntry> copperLayers,
      List<DielectricLayerEntry> dielectricLayers,
      double totalThicknessMm) {
    this.sourceName = sourceName;
    this.copperLayers = List.copyOf(copperLayers);
    this.dielectricLayers = List.copyOf(dielectricLayers);
    this.totalThicknessMm = totalThicknessMm;
    Map<String, Double> map = new LinkedHashMap<>();
    for (CopperLayerEntry entry : copperLayers) {
      map.put(entry.name(), entry.zMm());
    }
    this.zMmByCopperLayer = Collections.unmodifiableMap(map);
  }

  private KiCadBoardStackup(
      String sourceName,
      List<CopperLayerEntry> copperLayers,
      List<DielectricLayerEntry> dielectricLayers,
      double totalThicknessMm,
      Map<String, Double> zMmByCopperLayer) {
    this.sourceName = sourceName;
    this.copperLayers = List.copyOf(copperLayers);
    this.dielectricLayers = List.copyOf(dielectricLayers);
    this.totalThicknessMm = totalThicknessMm;
    this.zMmByCopperLayer = Collections.unmodifiableMap(new LinkedHashMap<>(zMmByCopperLayer));
  }

  /** The source file name, for messages. */
  public String sourceName() {
    return sourceName;
  }

  /** Ordered copper layers from top to bottom with computed center Z positions in millimeters. */
  public List<CopperLayerEntry> copperLayers() {
    return copperLayers;
  }

  /** Ordered dielectric layers from top to bottom. */
  public List<DielectricLayerEntry> dielectricLayers() {
    return dielectricLayers;
  }

  /** Total copper-plus-dielectric thickness in millimeters. */
  public double totalThicknessMm() {
    return totalThicknessMm;
  }

  /** Returns {@code true} when at least one copper layer was parsed from the stackup. */
  public boolean isPresent() {
    return !copperLayers.isEmpty();
  }

  /** Returns an unmodifiable map of copper layer name to center Z position in millimeters. */
  public Map<String, Double> layerZPositionsMm() {
    return zMmByCopperLayer;
  }

  /** Returns the center Z position in millimeters for {@code layerName}, or {@code null}. */
  public Double zMmForLayer(String layerName) {
    return layerName != null ? zMmByCopperLayer.get(layerName) : null;
  }

  /** Reads and parses the physical stackup from a {@code .kicad_pcb} file. */
  public static KiCadBoardStackup read(Path path) throws IOException {
    return parse(Files.readString(path, StandardCharsets.UTF_8), path.getFileName().toString());
  }

  /**
   * Parses the {@code (stackup ...)} clause from KiCad board text. Returns an empty stackup when no
   * {@code (stackup ...)} clause is present.
   */
  public static KiCadBoardStackup parse(String pcbText, String sourceName) {
    if (pcbText == null || pcbText.isEmpty()) {
      return new KiCadBoardStackup(sourceName, List.of(), List.of(), 0.0);
    }
    int stackupStart = findStackupStart(pcbText);
    if (stackupStart < 0) {
      return new KiCadBoardStackup(sourceName, List.of(), List.of(), 0.0);
    }
    SexprNode stackupNode = parseBalancedNode(pcbText, stackupStart);
    if (stackupNode == null || !"stackup".equals(stackupNode.keyword())) {
      return new KiCadBoardStackup(sourceName, List.of(), List.of(), 0.0);
    }

    List<CopperLayerEntry> copper = new ArrayList<>();
    List<DielectricLayerEntry> dielectric = new ArrayList<>();
    double cursorZ = 0.0;

    for (SexprNode layerNode : stackupNode.childrenNamed("layer")) {
      String layerName = layerNode.atom(0);
      SexprNode typeNode = layerNode.child("type");
      String layerType = typeNode != null ? typeNode.atom(0) : "";
      SexprNode thicknessNode = layerNode.child("thickness");
      double thicknessMm =
          thicknessNode != null ? Math.max(0.0, thicknessNode.number(0, 0.0)) : 0.0;

      if ("copper".equalsIgnoreCase(layerType)) {
        double centerZ = cursorZ + 0.5 * thicknessMm;
        copper.add(new CopperLayerEntry(layerName, thicknessMm, centerZ));
        cursorZ += thicknessMm;
      } else if ("core".equalsIgnoreCase(layerType) || "prepreg".equalsIgnoreCase(layerType)) {
        SexprNode materialNode = layerNode.child("material");
        String material = materialNode != null ? materialNode.atom(0) : "";
        Double epsilonR = optionalPositiveNumber(layerNode.child("epsilon_r"));
        Double lossTangent = optionalNonNegativeNumber(layerNode.child("loss_tangent"));
        dielectric.add(
            new DielectricLayerEntry(
                layerName, layerType, thicknessMm, material, epsilonR, lossTangent));
        cursorZ += thicknessMm;
      }
    }

    // Re-base Z coordinates so the first copper layer center is 0.0 mm if present, preserving exact
    // layer-to-layer vertical spacing for via barrel length calculations.
    double totalCopperToCopper = cursorZ;
    if (!copper.isEmpty()) {
      double firstCenter = copper.get(0).zMm();
      List<CopperLayerEntry> normalized = new ArrayList<>(copper.size());
      for (CopperLayerEntry entry : copper) {
        normalized.add(
            new CopperLayerEntry(entry.name(), entry.thicknessMm(), entry.zMm() - firstCenter));
      }
      copper = normalized;
    }

    KiCadBoardStackup stackup =
        new KiCadBoardStackup(sourceName, copper, dielectric, totalCopperToCopper);
    return stackup.withBoardLayerNames(KiCadLayerNames.parse(pcbText));
  }

  /** The same stackup, with Z positions also keyed by the user names of the layer table. */
  private KiCadBoardStackup withBoardLayerNames(KiCadLayerNames layerNames) {
    if (layerNames.copperLayers().isEmpty()) {
      return this;
    }
    return new KiCadBoardStackup(
        sourceName,
        copperLayers,
        dielectricLayers,
        totalThicknessMm,
        layerNames.withBoardNames(zMmByCopperLayer));
  }

  private static Double optionalPositiveNumber(SexprNode node) {
    if (node == null) {
      return null;
    }
    double val = node.number(0, Double.NaN);
    return Double.isFinite(val) && val > 0.0 ? val : null;
  }

  private static Double optionalNonNegativeNumber(SexprNode node) {
    if (node == null) {
      return null;
    }
    double val = node.number(0, Double.NaN);
    return Double.isFinite(val) && val >= 0.0 ? val : null;
  }

  /** Finds the opening parenthesis of a {@code (stackup ...)} clause outside quoted strings. */
  private static int findStackupStart(String text) {
    int len = text.length();
    boolean inString = false;
    for (int i = 0; i < len - 8; i++) {
      char c = text.charAt(i);
      if (inString) {
        if (c == '\\') {
          i++;
        } else if (c == '"') {
          inString = false;
        }
        continue;
      }
      if (c == '"') {
        inString = true;
      } else if (c == '(' && text.startsWith("stackup", i + 1)) {
        char after = text.charAt(i + 8);
        if (Character.isWhitespace(after) || after == ')') {
          return i;
        }
      }
    }
    return -1;
  }

  private static SexprNode parseBalancedNode(String text, int startIndex) {
    int[] pos = {startIndex};
    return readList(text, pos);
  }

  private static SexprNode readList(String text, int[] pos) {
    int len = text.length();
    if (pos[0] >= len || text.charAt(pos[0]) != '(') {
      return null;
    }
    pos[0]++; // skip '('
    skipWhitespace(text, pos);
    if (pos[0] >= len || text.charAt(pos[0]) == ')') {
      if (pos[0] < len) {
        pos[0]++;
      }
      return null;
    }
    String keyword = readAtom(text, pos);
    List<Object> children = new ArrayList<>();
    while (pos[0] < len) {
      skipWhitespace(text, pos);
      if (pos[0] >= len) {
        break;
      }
      char c = text.charAt(pos[0]);
      if (c == ')') {
        pos[0]++;
        return new SexprNode(keyword, children);
      } else if (c == '(') {
        SexprNode child = readList(text, pos);
        if (child != null) {
          children.add(child);
        }
      } else {
        children.add(readAtom(text, pos));
      }
    }
    return null;
  }

  private static void skipWhitespace(String text, int[] pos) {
    int len = text.length();
    while (pos[0] < len && Character.isWhitespace(text.charAt(pos[0]))) {
      pos[0]++;
    }
  }

  private static String readAtom(String text, int[] pos) {
    int len = text.length();
    if (pos[0] < len && text.charAt(pos[0]) == '"') {
      pos[0]++; // skip opening quote
      StringBuilder sb = new StringBuilder();
      while (pos[0] < len) {
        char c = text.charAt(pos[0]++);
        if (c == '\\' && pos[0] < len) {
          sb.append(text.charAt(pos[0]++));
        } else if (c == '"') {
          break;
        } else {
          sb.append(c);
        }
      }
      return sb.toString();
    }
    int start = pos[0];
    while (pos[0] < len) {
      char c = text.charAt(pos[0]);
      if (Character.isWhitespace(c) || c == '(' || c == ')') {
        break;
      }
      pos[0]++;
    }
    return text.substring(start, pos[0]);
  }
}
