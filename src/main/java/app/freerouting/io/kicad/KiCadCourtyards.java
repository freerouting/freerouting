package app.freerouting.io.kicad;

import app.freerouting.io.kicad.KiCadBoardZones.Reader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The courtyards of the footprints of a KiCad board, read from its {@code .kicad_pcb} file: the
 * design rules test them with {@code intersectsCourtyard()} and its front and back variants.
 *
 * <p>A courtyard is built as KiCad builds it ({@code FOOTPRINT::BuildCourtyardCaches} in {@code
 * pcbnew/footprint.cpp}): the lines, arcs, circles, rectangles and polygons of the footprint on
 * {@code F.CrtYd}, or on {@code B.CrtYd}, chained into closed outlines, the end of a shape joined
 * to the start of the next one up to {@value #CHAINING_EPSILON_UM} um away. A side whose shapes do
 * not chain into closed outlines one way only, or which has a Bézier curve, or an outline inside
 * another one, is not used: its {@link Side#outlines()} is null. Outlines that cross, which KiCad
 * reports as a malformed courtyard, are used as drawn.
 *
 * <p>Only the footprints, their positions and these shapes are read, with the reader of {@link
 * KiCadBoardZones}; the rest of the file is skipped without being stored.
 */
public final class KiCadCourtyards {

  /**
   * The largest gap between the end of a shape and the start of the next one in an outline, in
   * micrometres (KiCad: 0.02 mm).
   */
  static final double CHAINING_EPSILON_UM = 20.0;

  /**
   * A closed outline of a courtyard.
   *
   * @param xUm the x coordinates of the corners, absolute, in micrometres
   * @param yUm the y coordinates of the corners, absolute, in the frame of KiCad (the y axis points
   *     down)
   */
  public record Outline(double[] xUm, double[] yUm) {}

  /**
   * One side of the courtyard of a footprint.
   *
   * @param outlines the closed outlines; empty without a shape on the layer, null if the shapes do
   *     not make outlines that can be used
   * @param errorUm the largest distance between the outlines and the shapes they stand for, in
   *     micrometres: the sagitta of the segments of an arc or a circle
   */
  public record Side(List<Outline> outlines, double errorUm) {}

  /**
   * The courtyard of a footprint.
   *
   * @param reference the reference of the footprint
   * @param libraryId its library identifier ({@code lib:name}), empty if the file gives none
   * @param front the side {@code intersectsFrontCourtyard()} tests: on {@code F.CrtYd}, or on
   *     {@code B.CrtYd} for a footprint on the bottom ({@code pcbexpr_functions.cpp})
   * @param back the other side
   */
  public record Footprint(String reference, String libraryId, Side front, Side back) {}

  /** A shape of a courtyard in the frame of its footprint; null corners for one not used. */
  private record Piece(List<double[]> corners, boolean closed, double sagitta) {}

  private final String sourceName;
  private final List<Footprint> footprints;

  private KiCadCourtyards(String sourceName, List<Footprint> footprints) {
    this.sourceName = sourceName;
    this.footprints = List.copyOf(footprints);
  }

  /** The footprints of the board, in file order. */
  public List<Footprint> footprints() {
    return footprints;
  }

  /** The file name, for messages. */
  public String sourceName() {
    return sourceName;
  }

  /** Reads a {@code .kicad_pcb} file. */
  public static KiCadCourtyards read(Path path) throws IOException {
    return parse(Files.readString(path, StandardCharsets.UTF_8), path.getFileName().toString());
  }

  /**
   * Parses the text of a {@code .kicad_pcb} file.
   *
   * @throws IllegalArgumentException if the text is not a KiCad board
   */
  public static KiCadCourtyards parse(String text, String sourceName) {
    Reader reader = new Reader(text);
    reader.skipBlanks();
    if (!reader.enterList() || !"kicad_pcb".equals(reader.readAtom())) {
      throw new IllegalArgumentException("not a KiCad board file: no (kicad_pcb ...)");
    }
    List<Footprint> footprints = new ArrayList<>();
    int version = 0;
    while (true) {
      reader.skipBlanks();
      if (reader.isFinished()) {
        throw new IllegalArgumentException("not a KiCad board file: missing ')'");
      }
      if (reader.leaveList()) {
        break;
      }
      if (!reader.enterList()) {
        reader.readAtom();
        continue;
      }
      String keyword = reader.readAtom();
      switch (keyword) {
        case "footprint", "module" -> footprints.add(readFootprint(reader, version));
        case "version" -> {
          version = (int) KiCadBoardZones.toNumber(reader.readAtom());
          reader.skipToEndOfList();
        }
        default -> reader.skipToEndOfList();
      }
    }
    return new KiCadCourtyards(sourceName, footprints);
  }

  /** Reads the rest of a {@code (footprint ...)}. */
  private static Footprint readFootprint(Reader reader, int version) {
    double[] at = new double[3];
    String libraryId = null;
    String reference = "";
    boolean flipped = false;
    List<Piece> front = new ArrayList<>();
    List<Piece> back = new ArrayList<>();
    while (true) {
      reader.skipBlanks();
      if (reader.isFinished()) {
        throw new IllegalArgumentException("not a KiCad board file: unfinished footprint");
      }
      if (reader.leaveList()) {
        break;
      }
      if (!reader.enterList()) {
        String atom = reader.readAtom();
        if (libraryId == null) {
          libraryId = atom;
        }
        continue;
      }
      String keyword = reader.readAtom();
      switch (keyword) {
        case "at" -> {
          KiCadBoardZones.readNumbers(reader, at);
          at[0] *= 1000.0;
          at[1] *= 1000.0;
          reader.skipToEndOfList();
        }
        case "layer" -> flipped = "B.Cu".equals(reader.readRestOfList(keyword).atom(0));
        case "fp_line", "fp_arc", "fp_circle", "fp_rect", "fp_poly", "fp_curve" -> {
          SexprNode item = reader.readRestOfList(keyword);
          SexprNode layer = item.child("layer");
          String layerName = layer == null ? "" : layer.atom(0);
          if ("F.CrtYd".equals(layerName)) {
            front.add(piece(item, version));
          } else if ("B.CrtYd".equals(layerName)) {
            back.add(piece(item, version));
          }
        }
        case "fp_text", "property" -> {
          String itemReference = KiCadCopperGraphic.referenceOf(reader.readRestOfList(keyword));
          if (itemReference != null) {
            reference = itemReference;
          }
        }
        default -> reader.skipToEndOfList();
      }
    }
    Side onFront = side(front, at[0], at[1], at[2]);
    Side onBack = side(back, at[0], at[1], at[2]);
    return new Footprint(
        reference,
        libraryId == null ? "" : libraryId,
        flipped ? onBack : onFront,
        flipped ? onFront : onBack);
  }

  /** A shape of a courtyard, its arcs and circles as chains of corners on the curve. */
  private static Piece piece(SexprNode item, int version) {
    List<double[]> corners = new ArrayList<>();
    switch (item.keyword()) {
      case "fp_line" -> {
        corners.add(KiCadCopperGraphic.point(item.child("start")));
        corners.add(KiCadCopperGraphic.point(item.child("end")));
        return new Piece(corners, false, 0);
      }
      case "fp_arc" -> {
        double sagitta = KiCadCopperGraphic.arcCorners(item, version, corners);
        return new Piece(corners, false, sagitta);
      }
      case "fp_circle" -> {
        double[] centre = KiCadCopperGraphic.point(item.child("center"));
        double[] end = KiCadCopperGraphic.point(item.child("end"));
        double radius = Math.hypot(end[0] - centre[0], end[1] - centre[1]);
        double sagitta = KiCadCopperGraphic.arc(centre, radius, 0, 2 * Math.PI, corners, false);
        return new Piece(corners, true, sagitta);
      }
      case "fp_rect" -> {
        double[] start = KiCadCopperGraphic.point(item.child("start"));
        double[] end = KiCadCopperGraphic.point(item.child("end"));
        corners.add(start);
        corners.add(new double[] {end[0], start[1]});
        corners.add(end);
        corners.add(new double[] {start[0], end[1]});
        return new Piece(corners, true, 0);
      }
      case "fp_poly" -> {
        double sagitta = 0;
        SexprNode pts = item.child("pts");
        for (Object child : pts == null ? List.of() : pts.children()) {
          if (child instanceof SexprNode node) {
            if ("xy".equals(node.keyword())) {
              corners.add(KiCadCopperGraphic.point(node));
            } else if ("arc".equals(node.keyword())) {
              sagitta =
                  Math.max(
                      sagitta, KiCadCopperGraphic.arcCorners(node, Integer.MAX_VALUE, corners));
            }
          }
        }
        return new Piece(corners, true, sagitta);
      }
      default -> {
        return new Piece(null, false, 0); // a curve
      }
    }
  }

  /** The shapes of one side chained into outlines, placed with the footprint. */
  private static Side side(List<Piece> pieces, double x, double y, double angle) {
    double error = 0;
    List<List<double[]>> outlines = new ArrayList<>();
    List<List<double[]>> open = new ArrayList<>();
    for (Piece piece : pieces) {
      if (piece.corners() == null || piece.corners().size() < 2) {
        return new Side(null, 0);
      }
      error = Math.max(error, piece.sagitta());
      (piece.closed() ? outlines : open).add(piece.corners());
    }
    List<List<double[]>> chained = chain(open);
    if (chained == null) {
      return new Side(null, 0);
    }
    outlines.addAll(chained);
    for (List<double[]> outline : outlines) {
      if (outline.size() < 3) {
        return new Side(null, 0);
      }
    }
    for (int i = 0; i < outlines.size(); i++) {
      for (int j = 0; j < outlines.size(); j++) {
        if (i != j && inside(outlines.get(i).getFirst(), outlines.get(j))) {
          return new Side(null, 0); // a hole, or overlapping outlines
        }
      }
    }
    double cos = Math.cos(Math.toRadians(angle));
    double sin = Math.sin(Math.toRadians(angle));
    List<Outline> placed = new ArrayList<>();
    for (List<double[]> outline : outlines) {
      int n = outline.size();
      double[] xs = new double[n];
      double[] ys = new double[n];
      for (int i = 0; i < n; i++) {
        double[] p = outline.get(i);
        // RotatePoint of KiCad: the y axis points down. Not mirrored on the bottom: the file holds
        // the shapes of a footprint there flipped, and KiCad places them so (parsePCB_SHAPE)
        xs[i] = x + p[0] * cos + p[1] * sin;
        ys[i] = y - p[0] * sin + p[1] * cos;
      }
      placed.add(new Outline(xs, ys));
    }
    return new Side(List.copyOf(placed), error);
  }

  /**
   * The open shapes joined end to start into closed outlines; null if one does not close, or if a
   * chain can go on in more than one way.
   */
  private static List<List<double[]>> chain(List<List<double[]>> open) {
    List<List<double[]>> rest = new ArrayList<>(open);
    List<List<double[]>> result = new ArrayList<>();
    while (!rest.isEmpty()) {
      List<double[]> chain = new ArrayList<>(rest.removeFirst());
      while (true) {
        double[] end = chain.getLast();
        boolean closes = chain.size() > 2 && near(end, chain.getFirst());
        int next = -1;
        boolean reversed = false;
        int candidates = 0;
        for (int i = 0; i < rest.size(); i++) {
          if (near(rest.get(i).getFirst(), end)) {
            candidates++;
            next = i;
            reversed = false;
          }
          if (near(rest.get(i).getLast(), end)) {
            candidates++;
            next = i;
            reversed = true;
          }
        }
        if (closes && candidates == 0) {
          chain.removeLast();
          result.add(chain);
          break;
        }
        if (closes || candidates != 1) {
          return null;
        }
        List<double[]> shape = new ArrayList<>(rest.remove(next));
        if (reversed) {
          shape = shape.reversed();
        }
        if (shape.getFirst()[0] == end[0] && shape.getFirst()[1] == end[1]) {
          shape.removeFirst();
        }
        chain.addAll(shape);
      }
    }
    return result;
  }

  private static boolean near(double[] a, double[] b) {
    return Math.hypot(a[0] - b[0], a[1] - b[1]) <= CHAINING_EPSILON_UM;
  }

  /** Whether a point is inside a polygon (crossing number). */
  private static boolean inside(double[] point, List<double[]> polygon) {
    boolean result = false;
    for (int i = 0, j = polygon.size() - 1; i < polygon.size(); j = i++) {
      double[] a = polygon.get(i);
      double[] b = polygon.get(j);
      if ((a[1] > point[1]) != (b[1] > point[1])
          && point[0] < (b[0] - a[0]) * (point[1] - a[1]) / (b[1] - a[1]) + a[0]) {
        result = !result;
      }
    }
    return result;
  }
}
