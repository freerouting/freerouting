package app.freerouting.autoroute;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.structure.Component;
import app.freerouting.core.RoutingJob;
import app.freerouting.io.BoardReadResult;
import app.freerouting.io.kicad.KiCadBoardJson;
import app.freerouting.io.kicad.KiCadFootprintLocks;
import app.freerouting.io.kicad.KiCadJsonReader;
import app.freerouting.io.specctra.DsnReader;
import app.freerouting.rules.PhysicalLengthUnits;
import app.freerouting.settings.sources.DefaultSettings;
import com.google.gson.Gson;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/** Small synthetic board that can be written as KiCad JSON or as DSN, in any order. */
final class PlacementTestBoard {

  /** Pad offset in KiCad coordinates (y down). */
  record Pad(String name, double x, double y, String net) {}

  record Part(String ref, double x, double y, boolean locked, List<Pad> pads) {}

  final double width;
  final double height;
  final List<Part> parts = new ArrayList<>();
  final List<String> log = new ArrayList<>();
  String netClass = "kicad_default";
  int traceWidth = 200;
  String keepout = "";

  PlacementTestBoard(double width, double height) {
    this.width = width;
    this.height = height;
  }

  PlacementTestBoard part(String ref, double x, double y, boolean locked, Pad... pads) {
    parts.add(new Part(ref, x, y, locked, List.of(pads)));
    return this;
  }

  PlacementTestBoard two(String ref, double x, double y, boolean locked, String a, String b) {
    return part(ref, x, y, locked, new Pad("1", -1.0, 0, a), new Pad("2", 1.0, 0, b));
  }

  private List<String> netNames() {
    List<String> names = new ArrayList<>();
    for (Part part : parts) {
      for (Pad pad : part.pads()) {
        if (!names.contains(pad.net())) {
          names.add(pad.net());
        }
      }
    }
    Collections.sort(names);
    return names;
  }

  private static <T> List<T> mixed(List<T> list, Random random) {
    List<T> copy = new ArrayList<>(list);
    if (random != null) {
      Collections.shuffle(copy, random);
    }
    return copy;
  }

  private static KiCadBoardJson.Point2D point(double x, double y) {
    KiCadBoardJson.Point2D p = new KiCadBoardJson.Point2D();
    p.x = x;
    p.y = y;
    return p;
  }

  String json(Random random) {
    KiCadBoardJson board = new KiCadBoardJson();
    board.designName = "test";
    board.hostCad = "KiCad";
    for (String name : List.of("F.Cu", "B.Cu")) {
      KiCadBoardJson.LayerJson layer = new KiCadBoardJson.LayerJson();
      layer.index = board.layers.size();
      layer.name = name;
      layer.type = "signal";
      board.layers.add(layer);
    }
    KiCadBoardJson.NetClassJson netClass = new KiCadBoardJson.NetClassJson();
    netClass.name = "Default";
    netClass.clearance = 0.1;
    netClass.traceWidth = 0.2;
    netClass.viaDiameter = 0.6;
    netClass.viaDrill = 0.3;
    board.netClasses.add(netClass);
    for (String name : mixed(netNames(), random)) {
      KiCadBoardJson.NetJson net = new KiCadBoardJson.NetJson();
      net.id = board.nets.size() + 1;
      net.name = name;
      net.className = "Default";
      board.nets.add(net);
    }
    board.outline.corners =
        List.of(point(0, 0), point(width, 0), point(width, height), point(0, height));
    for (Part part : mixed(parts, random)) {
      KiCadBoardJson.ComponentJson c = new KiCadBoardJson.ComponentJson();
      c.reference = part.ref();
      c.value = "v";
      c.footprint = "pkg_" + part.ref();
      c.position = point(part.x(), part.y());
      c.layer = "F.Cu";
      c.locked = part.locked();
      for (Pad pad : mixed(part.pads(), random)) {
        KiCadBoardJson.PadJson p = new KiCadBoardJson.PadJson();
        p.name = pad.name();
        p.netName = pad.net();
        p.shape = "rect";
        p.size = point(0.6, 0.6);
        p.offset = point(pad.x(), pad.y());
        p.position = point(part.x() + pad.x(), part.y() + pad.y());
        p.layers = List.of("F.Cu");
        c.pads.add(p);
      }
      board.components.add(c);
    }
    return new Gson().toJson(board);
  }

  private static String um(double mm) {
    return String.format(Locale.ROOT, "%.1f", mm * 1000.0);
  }

  String dsn(Random random) {
    StringBuilder s = new StringBuilder("(pcb test.dsn\n(parser (string_quote \"))\n");
    s.append("(resolution um 10)(unit um)(structure (layer F.Cu (type signal))");
    s.append("(layer B.Cu (type signal))");
    s.append("(boundary (path pcb 0 0 0 ")
        .append(um(width))
        .append(" 0 ")
        .append(um(width))
        .append(' ')
        .append(um(-height))
        .append(" 0 ")
        .append(um(-height))
        .append(" 0 0))");
    s.append(keepout);
    s.append("(via VIA)(rule (width 200)(clearance 100)))\n(placement\n");
    for (Part part : mixed(parts, random)) {
      s.append("(component pkg_")
          .append(part.ref())
          .append(" (place ")
          .append(part.ref())
          .append(' ')
          .append(um(part.x()))
          .append(' ')
          .append(um(-part.y()))
          .append(" front 0))\n");
    }
    s.append(")(library\n");
    for (Part part : mixed(parts, random)) {
      s.append("(image pkg_").append(part.ref());
      for (Pad pad : mixed(part.pads(), random)) {
        s.append(" (pin PAD ")
            .append(pad.name())
            .append(' ')
            .append(um(pad.x()))
            .append(' ')
            .append(um(-pad.y()))
            .append(')');
      }
      s.append(")\n");
    }
    s.append("(padstack PAD (shape (rect F.Cu -300 -300 300 300))(attach off))");
    s.append("(padstack VIA (shape (circle F.Cu 600))(shape (circle B.Cu 600))(attach off)))\n");
    s.append("(network\n");
    for (String net : mixed(netNames(), random)) {
      s.append("(net ").append(net).append(" (pins");
      for (Part part : mixed(parts, random)) {
        for (Pad pad : part.pads()) {
          if (pad.net().equals(net)) {
            s.append(' ').append(part.ref()).append('-').append(pad.name());
          }
        }
      }
      s.append("))\n");
    }
    s.append("(class ")
        .append(netClass)
        .append(' ')
        .append(String.join(" ", netNames()))
        .append(" (circuit (use_via VIA))(rule (width ")
        .append(traceWidth)
        .append(")(clearance 100)))))");
    return s.toString();
  }

  RoutingJob jsonJob(Random random) {
    return job(KiCadJsonReader.readBoard(new StringReader(json(random)), null, null));
  }

  RoutingJob dsnJob(Random random) {
    return job(
        DsnReader.readBoard(
            new ByteArrayInputStream(dsn(random).getBytes(StandardCharsets.UTF_8)),
            null,
            null,
            "test.dsn"));
  }

  private RoutingJob job(BoardReadResult result) {
    RoutingJob job = new RoutingJob();
    job.board = (RoutingBoard) ((BoardReadResult.Success) result).board();
    job.routerSettings = new DefaultSettings().getSettings();
    job.routerSettings.rf.enabled = true;
    job.routerSettings.rf.layoutSuggestion = true;
    job.routerSettings.rf.layoutSpacing = 0.0;
    job.routerSettings.rf.layoutEffort = app.freerouting.settings.PlacementEffort.FAST;
    job.kicadFootprintLocks = KiCadFootprintLocks.fromJson(json(null));
    job.addLogEntryAddedEventListener(
        event -> log.add(event.getLogEntry().getMessage().replaceFirst("^\\[[^\\]]*\\] ", "")));
    return job;
  }

  /** Model with every movable part placed where it starts. */
  static RfPlacementModel givenModel(RoutingJob job) {
    RfPlacementModel model = RfPlacementModel.build(job);
    for (RfPlacementModel.Part part : model.parts) {
      if (part.movable) {
        part.active = true;
        part.placed = true;
      }
    }
    return model;
  }

  static Map<String, String> poses(RoutingJob job) {
    Map<String, String> poses = new TreeMap<>();
    for (int i = 1; i <= job.board.components.count(); i++) {
      Component c = job.board.components.get(i);
      poses.put(
          c.name,
          String.format(
              Locale.ROOT,
              "%.2f %.2f %.0f",
              mm(job, c.getExactLocation().x),
              -mm(job, c.getExactLocation().y),
              (c.getRotationInDegree() % 360 + 360) % 360));
    }
    return poses;
  }

  static double mm(RoutingJob job, double units) {
    return PhysicalLengthUnits.boardToMm(units, job.board.communication);
  }
}
