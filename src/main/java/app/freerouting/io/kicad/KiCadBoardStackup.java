package app.freerouting.io.kicad;

import app.freerouting.rules.BoardPhysicalStackup;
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

  /** One dielectric sheet inside a KiCad dielectric layer. */
  public record DielectricSublayer(
      double thicknessMm, String material, Double epsilonR, Double lossTangent) {}

  /**
   * Dielectric layer between copper layers. KiCad may write several sheets in one layer, separated
   * by the atom {@code addsublayer}. {@code thicknessMm} is the sum of those sheets. {@code
   * epsilonR} and {@code lossTangent} are the first sheet's values, kept for callers that still
   * read a single dielectric; {@code sublayers} holds every sheet.
   */
  public record DielectricLayerEntry(
      String name,
      String type,
      double thicknessMm,
      String material,
      Double epsilonR,
      Double lossTangent,
      List<DielectricSublayer> sublayers) {
    /** Copies the sublayer list so the entry stays immutable. */
    public DielectricLayerEntry {
      sublayers = sublayers == null ? List.of() : List.copyOf(sublayers);
    }
  }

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
        List<DielectricSublayer> sublayers = parseDielectricSublayers(layerNode);
        double totalThicknessMm = 0.0;
        for (DielectricSublayer sublayer : sublayers) {
          totalThicknessMm += sublayer.thicknessMm();
        }
        DielectricSublayer first = sublayers.isEmpty() ? null : sublayers.get(0);
        dielectric.add(
            new DielectricLayerEntry(
                layerName,
                layerType,
                totalThicknessMm,
                first != null ? first.material() : "",
                first != null ? first.epsilonR() : null,
                first != null ? first.lossTangent() : null,
                sublayers));
        cursorZ += totalThicknessMm;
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

    return new KiCadBoardStackup(sourceName, copper, dielectric, totalCopperToCopper);
  }

  /**
   * Converts this KiCad stackup into the rules-layer physical model used by impedance solving.
   * Returns {@code null} when no copper layer was parsed.
   */
  public BoardPhysicalStackup toPhysicalStackup() {
    if (!isPresent()) {
      return null;
    }
    List<BoardPhysicalStackup.CopperLayer> copper = new ArrayList<>();
    for (CopperLayerEntry entry : copperLayers) {
      copper.add(new BoardPhysicalStackup.CopperLayer(entry.name(), entry.thicknessMm() * 1000.0));
    }
    List<BoardPhysicalStackup.DielectricLayer> dielectrics = new ArrayList<>();
    for (DielectricLayerEntry entry : dielectricLayers) {
      List<BoardPhysicalStackup.DielectricSublayer> sublayers = new ArrayList<>();
      for (DielectricSublayer sublayer : entry.sublayers()) {
        sublayers.add(
            new BoardPhysicalStackup.DielectricSublayer(
                sublayer.thicknessMm() * 1000.0,
                sublayer.material(),
                sublayer.epsilonR(),
                sublayer.lossTangent()));
      }
      dielectrics.add(
          new BoardPhysicalStackup.DielectricLayer(entry.name(), entry.type(), sublayers));
    }
    return new BoardPhysicalStackup(copper, dielectrics);
  }

  /**
   * Reads every dielectric sheet of one {@code (layer ...)} node. A further sheet starts at the
   * atom {@code addsublayer} and repeats thickness, material, epsilon_r and loss_tangent.
   */
  private static List<DielectricSublayer> parseDielectricSublayers(SexprNode layerNode) {
    List<DielectricSublayer> sublayers = new ArrayList<>();
    SublayerDraft draft = new SublayerDraft();
    boolean sawField = false;
    for (Object child : layerNode.children()) {
      if (child instanceof String atom) {
        if ("addsublayer".equals(atom)) {
          if (sawField) {
            sublayers.add(draft.toSublayer());
          }
          draft = new SublayerDraft();
          sawField = false;
        }
        continue;
      }
      if (!(child instanceof SexprNode node)) {
        continue;
      }
      switch (node.keyword()) {
        case "thickness" -> {
          draft.thicknessMm = Math.max(0.0, node.number(0, 0.0));
          sawField = true;
        }
        case "material" -> {
          draft.material = node.atom(0);
          sawField = true;
        }
        case "epsilon_r" -> {
          draft.epsilonR = optionalPositiveNumber(node);
          sawField = true;
        }
        case "loss_tangent" -> {
          draft.lossTangent = optionalNonNegativeNumber(node);
          sawField = true;
        }
        default -> {
          // type, color and unknown fields belong to the layer, not to a sheet
        }
      }
    }
    if (sawField || sublayers.isEmpty()) {
      sublayers.add(draft.toSublayer());
    }
    return sublayers;
  }

  private static final class SublayerDraft {
    private double thicknessMm;
    private String material = "";
    private Double epsilonR;
    private Double lossTangent;

    private DielectricSublayer toSublayer() {
      return new DielectricSublayer(thicknessMm, material, epsilonR, lossTangent);
    }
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
