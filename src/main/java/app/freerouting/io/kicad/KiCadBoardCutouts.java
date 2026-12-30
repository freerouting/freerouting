package app.freerouting.io.kicad;

import app.freerouting.drc.CreepageChecker.Slot;
import app.freerouting.io.kicad.KiCadBoardZones.Reader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads inner board cutouts and milling slots from {@code Edge.Cuts} graphics in a {@code
 * .kicad_pcb} file (in micrometres).
 *
 * <p>Supports {@code gr_rect} and {@code gr_poly} contours on {@code Edge.Cuts}. When more than one
 * contour is present, the largest-area contour is treated as the outer board outline and excluded
 * so only inner cutouts/slots are returned.
 */
public final class KiCadBoardCutouts {

  private KiCadBoardCutouts() {}

  private static double toUm(String atom) {
    return KiCadBoardZones.toNumber(atom) * 1000.0;
  }

  /** Reads inner {@code Edge.Cuts} cutouts from a {@code .kicad_pcb} file. */
  public static List<Slot> read(Path path) throws IOException {
    return parse(Files.readString(path, StandardCharsets.UTF_8));
  }

  /** Parses inner {@code Edge.Cuts} cutouts from {@code .kicad_pcb} text. */
  public static List<Slot> parse(String text) {
    Reader reader = new Reader(text);
    reader.skipBlanks();
    if (!reader.enterList() || !"kicad_pcb".equals(reader.readAtom())) {
      throw new IllegalArgumentException("not a KiCad board file: no (kicad_pcb ...)");
    }
    List<Slot> contours = new ArrayList<>();
    double[] lineBox = {
      Double.POSITIVE_INFINITY,
      Double.POSITIVE_INFINITY,
      Double.NEGATIVE_INFINITY,
      Double.NEGATIVE_INFINITY
    };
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
        case "gr_rect" -> {
          Slot rect = readRect(reader);
          if (rect != null) {
            contours.add(rect);
          }
        }
        case "gr_poly" -> {
          Slot poly = readPoly(reader);
          if (poly != null) {
            contours.add(poly);
          }
        }
        case "gr_line" -> readLineBounds(reader, lineBox);
        default -> reader.skipToEndOfList();
      }
    }
    if (contours.isEmpty()) {
      return List.of();
    }
    double lineBoxArea =
        lineBox[0] < lineBox[2] && lineBox[1] < lineBox[3]
            ? (lineBox[2] - lineBox[0]) * (lineBox[3] - lineBox[1])
            : 0.0;
    int outerIndex = 0;
    double maxArea = Math.abs(contours.getFirst().signedArea());
    for (int i = 1; i < contours.size(); i++) {
      double area = Math.abs(contours.get(i).signedArea());
      if (area > maxArea) {
        maxArea = area;
        outerIndex = i;
      }
    }
    // If Edge.Cuts gr_line segments enclose a larger area than any gr_rect/gr_poly, those
    // gr_line segments form the outer outline and all gr_rect/gr_poly contours are inner slots.
    if (lineBoxArea > maxArea) {
      return contours;
    }
    if (contours.size() <= 1) {
      return List.of();
    }
    List<Slot> slots = new ArrayList<>(contours.size() - 1);
    for (int i = 0; i < contours.size(); i++) {
      if (i != outerIndex) {
        slots.add(contours.get(i));
      }
    }
    return slots;
  }

  private static Slot readRect(Reader reader) {
    boolean edgeCuts = false;
    double[] start = null;
    double[] end = null;
    while (true) {
      reader.skipBlanks();
      if (reader.isFinished() || reader.leaveList()) {
        break;
      }
      if (!reader.enterList()) {
        reader.readAtom();
        continue;
      }
      String key = reader.readAtom();
      switch (key) {
        case "layer" -> {
          edgeCuts = "Edge.Cuts".equals(reader.readAtom());
          reader.skipToEndOfList();
        }
        case "start" -> {
          start = new double[] {toUm(reader.readAtom()), toUm(reader.readAtom())};
          reader.skipToEndOfList();
        }
        case "end" -> {
          end = new double[] {toUm(reader.readAtom()), toUm(reader.readAtom())};
          reader.skipToEndOfList();
        }
        default -> reader.skipToEndOfList();
      }
    }
    if (!edgeCuts || start == null || end == null) {
      return null;
    }
    double x0 = Math.min(start[0], end[0]);
    double y0 = Math.min(start[1], end[1]);
    double x1 = Math.max(start[0], end[0]);
    double y1 = Math.max(start[1], end[1]);
    if (x1 <= x0 || y1 <= y0) {
      return null;
    }
    return new Slot(new double[] {x0, x1, x1, x0}, new double[] {y0, y0, y1, y1});
  }

  private static Slot readPoly(Reader reader) {
    boolean edgeCuts = false;
    List<double[]> pts = new ArrayList<>();
    while (true) {
      reader.skipBlanks();
      if (reader.isFinished() || reader.leaveList()) {
        break;
      }
      if (!reader.enterList()) {
        reader.readAtom();
        continue;
      }
      String key = reader.readAtom();
      switch (key) {
        case "layer" -> {
          edgeCuts = "Edge.Cuts".equals(reader.readAtom());
          reader.skipToEndOfList();
        }
        case "pts" -> {
          while (true) {
            reader.skipBlanks();
            if (reader.isFinished() || reader.leaveList()) {
              break;
            }
            if (!reader.enterList()) {
              reader.readAtom();
              continue;
            }
            if ("xy".equals(reader.readAtom())) {
              pts.add(new double[] {toUm(reader.readAtom()), toUm(reader.readAtom())});
            }
            reader.skipToEndOfList();
          }
        }
        default -> reader.skipToEndOfList();
      }
    }
    if (!edgeCuts || pts.size() < 3) {
      return null;
    }
    double[] x = new double[pts.size()];
    double[] y = new double[pts.size()];
    for (int i = 0; i < pts.size(); i++) {
      x[i] = pts.get(i)[0];
      y[i] = pts.get(i)[1];
    }
    return new Slot(x, y);
  }

  private static void readLineBounds(Reader reader, double[] box) {
    boolean edgeCuts = false;
    double[] start = null;
    double[] end = null;
    while (true) {
      reader.skipBlanks();
      if (reader.isFinished() || reader.leaveList()) {
        break;
      }
      if (!reader.enterList()) {
        reader.readAtom();
        continue;
      }
      String key = reader.readAtom();
      switch (key) {
        case "layer" -> {
          edgeCuts = "Edge.Cuts".equals(reader.readAtom());
          reader.skipToEndOfList();
        }
        case "start" -> {
          start = new double[] {toUm(reader.readAtom()), toUm(reader.readAtom())};
          reader.skipToEndOfList();
        }
        case "end" -> {
          end = new double[] {toUm(reader.readAtom()), toUm(reader.readAtom())};
          reader.skipToEndOfList();
        }
        default -> reader.skipToEndOfList();
      }
    }
    if (!edgeCuts || start == null || end == null) {
      return;
    }
    box[0] = Math.min(box[0], Math.min(start[0], end[0]));
    box[1] = Math.min(box[1], Math.min(start[1], end[1]));
    box[2] = Math.max(box[2], Math.max(start[0], end[0]));
    box[3] = Math.max(box[3], Math.max(start[1], end[1]));
  }
}
