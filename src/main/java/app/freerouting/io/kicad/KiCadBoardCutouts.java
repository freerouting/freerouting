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
    List<double[]> lineSegments = new ArrayList<>();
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
        case "gr_line" -> {
          double[] seg = readLine(reader);
          if (seg != null) {
            lineSegments.add(seg);
          }
        }
        case "gr_arc" -> {
          List<double[]> arcSegs = readArc(reader);
          lineSegments.addAll(arcSegs);
        }
        default -> reader.skipToEndOfList();
      }
    }
    if (contours.isEmpty()) {
      return List.of();
    }
    double maxLineLoopArea = maxClosedLoopArea(lineSegments);
    int outerIndex = 0;
    double maxArea = Math.abs(contours.getFirst().signedArea());
    for (int i = 1; i < contours.size(); i++) {
      double area = Math.abs(contours.get(i).signedArea());
      if (area > maxArea) {
        maxArea = area;
        outerIndex = i;
      }
    }
    // If closed Edge.Cuts gr_line loops have a larger true polygon area than any gr_rect/gr_poly,
    // the gr_line loop is the outer outline and all gr_rect/gr_poly contours are inner slots.
    if (maxLineLoopArea > maxArea) {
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

  private static double[] readLine(Reader reader) {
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
    return new double[] {start[0], start[1], end[0], end[1]};
  }

  /** Reads an Edge.Cuts {@code (gr_arc ...)} as chord segments from start through mid to end. */
  private static List<double[]> readArc(Reader reader) {
    boolean edgeCuts = false;
    double[] start = null;
    double[] mid = null;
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
        case "mid" -> {
          mid = new double[] {toUm(reader.readAtom()), toUm(reader.readAtom())};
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
      return List.of();
    }
    if (mid == null) {
      return List.of(new double[] {start[0], start[1], end[0], end[1]});
    }
    return List.of(
        new double[] {start[0], start[1], mid[0], mid[1]},
        new double[] {mid[0], mid[1], end[0], end[1]});
  }

  /** Chains Edge.Cuts gr_line segments into closed loops and returns the largest polygon area. */
  private static double maxClosedLoopArea(List<double[]> segments) {
    if (segments.size() < 3) {
      return 0.0;
    }
    boolean[] used = new boolean[segments.size()];
    double maxArea = 0.0;
    double tol = 1.0; // 1 um tolerance for KiCad endpoint rounding
    for (int i = 0; i < segments.size(); i++) {
      if (used[i]) {
        continue;
      }
      used[i] = true;
      double[] first = segments.get(i);
      List<double[]> loop = new ArrayList<>();
      loop.add(new double[] {first[0], first[1]});
      double cx = first[2];
      double cy = first[3];
      boolean closed = false;
      while (true) {
        if (Math.hypot(cx - first[0], cy - first[1]) <= tol && loop.size() >= 3) {
          closed = true;
          break;
        }
        int next = -1;
        boolean reverse = false;
        for (int j = 0; j < segments.size(); j++) {
          if (used[j]) {
            continue;
          }
          double[] s = segments.get(j);
          if (Math.hypot(s[0] - cx, s[1] - cy) <= tol) {
            next = j;
            reverse = false;
            break;
          }
          if (Math.hypot(s[2] - cx, s[3] - cy) <= tol) {
            next = j;
            reverse = true;
            break;
          }
        }
        if (next < 0) {
          break;
        }
        used[next] = true;
        double[] s = segments.get(next);
        loop.add(new double[] {cx, cy});
        cx = reverse ? s[0] : s[2];
        cy = reverse ? s[1] : s[3];
      }
      if (closed) {
        double[] x = new double[loop.size()];
        double[] y = new double[loop.size()];
        for (int k = 0; k < loop.size(); k++) {
          x[k] = loop.get(k)[0];
          y[k] = loop.get(k)[1];
        }
        maxArea = Math.max(maxArea, Math.abs(new Slot(x, y).signedArea()));
      }
    }
    return maxArea;
  }
}
