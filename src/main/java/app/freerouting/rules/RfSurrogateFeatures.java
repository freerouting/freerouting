package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.model.structure.Component;
import app.freerouting.board.trace.PolylineTrace;
import app.freerouting.geometry.planar.FloatPoint;
import app.freerouting.geometry.planar.Point;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Board features for the RF surrogate. Geometry follows the reference extractor formulas. Missing
 * geometry becomes {@code 0.0}. Missing component values stay {@link Double#NaN} until the model
 * imputes them. Recipe fields that the board does not contain are left missing.
 */
public final class RfSurrogateFeatures {

  public static final String[] FEATURE_NAMES = {
    "rf_path_length_mm",
    "bend_count",
    "shuntC_via_min_mm",
    "shuntC_via_mean_mm",
    "return_via_count_along_path",
    "return_via_min_mm",
    "return_via_mean_mm",
    "ground_pour_gap_under_rf",
    "closest_LL_spacing_mm",
    "stub_length_total_mm",
    "stub_count",
    "Z_proxy_mean",
    "Z_proxy_std",
    "inout_separation_mm",
    "inductor_pair_min_mm",
    "inductor_pair_min_angle_deg",
    "pa_to_match_mm",
    "pour_gap_proxy",
    "z50_width_rel_error",
    "n_segments",
    "n_vias",
    "n_footprints",
    "Z_step_count",
    "Z_step_largest_ohm",
    "Z_step_sum_abs_ohm",
    "Gamma_step_sum_abs",
    "Gamma_step_max_abs",
    "beta_l_145MHz",
    "beta_l_435MHz",
    "Z_step_pos_beta_l_145_mean",
    "Z_step_pos_beta_l_435_mean",
    "stub_beta_l_145MHz",
    "stub_beta_l_435MHz",
    "pad_Z_step_count",
    "via_Z_step_count",
    "width_Z_step_count",
    "band_covers_145",
    "band_covers_870",
    "abs_S11_ideal_145",
    "abs_S11_ideal_870",
    "width_mm",
    "Z_proxy_min",
    "Z_proxy_max",
    "comp_board_missing",
    "comp_place_missing",
    "comp_moves_n_log1p",
    "comp_move_disp_log1p"
  };

  private static final double C0_MM_S = 299792458000.0;
  private static final double ER_EFF = 3.55;

  private RfSurrogateFeatures() {}

  /** One copper segment in millimetres. */
  public record Segment(
      double x1, double y1, double x2, double y2, double widthMm, String net, String kind) {}

  /** One via in millimetres. */
  public record ViaPoint(double x, double y, String net) {}

  /** One footprint used by the extractor. */
  public record Footprint(String ref, double x, double y, double rotationDeg, String side) {}

  /** Geometry snapshot independent of the board units. */
  public record Geometry(
      List<Segment> segments,
      List<ViaPoint> vias,
      List<Footprint> footprints,
      List<Footprint> boardComponents,
      Map<String, double[]> movesMm,
      String band) {}

  /**
   * Builds the 47-vector for one RF chain. {@code scoredFrequencyMhz} selects the band extras when
   * the board has no band string.
   */
  public static double[] fromBoard(
      RoutingBoard board,
      RfSurrogateModel model,
      Set<Integer> chainNetNumbers,
      int scoredFrequencyMhz,
      Map<String, double[]> movesMm) {
    Geometry geometry = geometryFromBoard(board, chainNetNumbers, scoredFrequencyMhz, movesMm);
    return vector(geometry, model);
  }

  /** Converts a geometry snapshot into the model vector. */
  public static double[] vector(Geometry geometry, RfSurrogateModel model) {
    Map<String, Double> feat = geometryFeatures(geometry);
    String band = bandForScore(geometry.band, feat);
    String bandKey = bandKey(band);
    double[] out = new double[FEATURE_NAMES.length];
    for (int i = 0; i < 36; i++) {
      out[i] = num(feat.get(FEATURE_NAMES[i]));
    }
    out[36] = ("VHF".equals(bandKey) || "VHF+UHF".equals(bandKey)) ? 1.0 : 0.0;
    out[37] = ("UHF".equals(bandKey) || "VHF+UHF".equals(bandKey)) ? 1.0 : 0.0;
    out[38] = model.idealS11(bandKey, "145");
    out[39] = model.idealS11(bandKey, "870");
    out[40] = num(feat.get("width_mm"));
    out[41] = num(feat.get("Z_proxy_min"));
    out[42] = num(feat.get("Z_proxy_max"));
    double[] component = componentInputs(geometry);
    out[43] = component[0];
    out[44] = component[1];
    out[45] = component[2];
    out[46] = component[3];
    return out;
  }

  static Geometry geometryFromBoard(
      RoutingBoard board,
      Set<Integer> chainNetNumbers,
      int scoredFrequencyMhz,
      Map<String, double[]> movesMm) {
    List<Footprint> footprints = new ArrayList<>();
    List<Footprint> boardComponents = new ArrayList<>();
    Set<Integer> componentIds = new LinkedHashSet<>();
    for (Component component : board.components.getAll()) {
      FloatPoint location = component.getExactLocation();
      if (location == null) {
        continue;
      }
      Footprint footprint =
          new Footprint(
              component.name,
              toMm(location.x, board),
              toMm(location.y, board),
              component.getRotationInDegree(),
              component.placedOnFront() ? "top" : "bottom");
      boardComponents.add(footprint);
    }
    for (Pin pin : board.getPins()) {
      boolean onChain = false;
      for (int netNumber : chainNetNumbers) {
        if (pin.containsNet(netNumber)) {
          onChain = true;
          break;
        }
      }
      if (onChain) {
        componentIds.add(pin.getComponentId());
      }
    }
    for (Component component : board.components.getAll()) {
      if (!componentIds.contains(component.id)) {
        continue;
      }
      FloatPoint location = component.getExactLocation();
      if (location == null) {
        continue;
      }
      footprints.add(
          new Footprint(
              component.name,
              toMm(location.x, board),
              toMm(location.y, board),
              component.getRotationInDegree(),
              component.placedOnFront() ? "top" : "bottom"));
    }
    String band = scoredFrequencyMhz == 145 ? "VHF" : "UHF";
    List<Segment> segments = collectSegments(board, chainNetNumbers);
    List<ViaPoint> vias = collectVias(board, chainNetNumbers);
    return new Geometry(
        segments, vias, footprints, boardComponents, movesMm == null ? Map.of() : movesMm, band);
  }

  private static List<Segment> collectSegments(RoutingBoard board, Set<Integer> chainNetNumbers) {
    List<Segment> segments = new ArrayList<>();
    for (Trace trace : board.getTraces()) {
      if (!(trace instanceof PolylineTrace polylineTrace)) {
        continue;
      }
      boolean onChain = false;
      for (int netNumber : chainNetNumbers) {
        if (trace.containsNet(netNumber)) {
          onChain = true;
          break;
        }
      }
      if (!onChain) {
        continue;
      }
      String netName = netName(board, trace);
      double widthMm =
          PhysicalLengthUnits.boardToMm(2.0 * trace.getHalfWidth(), board.communication);
      int corners = polylineTrace.cornerCount();
      for (int i = 0; i < corners - 1; i++) {
        Point a = polylineTrace.polyline().corner(i);
        Point b = polylineTrace.polyline().corner(i + 1);
        segments.add(
            new Segment(
                toMm(a.toFloat().x, board),
                toMm(a.toFloat().y, board),
                toMm(b.toFloat().x, board),
                toMm(b.toFloat().y, board),
                widthMm,
                netName,
                "through"));
      }
    }
    return segments;
  }

  private static List<ViaPoint> collectVias(RoutingBoard board, Set<Integer> chainNetNumbers) {
    List<ViaPoint> vias = new ArrayList<>();
    for (Via via : board.getVias()) {
      boolean relevant = false;
      String netName = netName(board, via);
      if (PowerGroundNets.isGroundNetName(netName)) {
        relevant = true;
      }
      for (int netNumber : chainNetNumbers) {
        if (via.containsNet(netNumber)) {
          relevant = true;
          break;
        }
      }
      if (!relevant) {
        continue;
      }
      FloatPoint center = via.getCenter().toFloat();
      vias.add(new ViaPoint(toMm(center.x, board), toMm(center.y, board), netName));
    }
    return vias;
  }

  private static String bandForScore(String band, Map<String, Double> feat) {
    if (band != null && !band.isBlank()) {
      return band;
    }
    return "UHF";
  }

  /** Reference {@code band_key}. */
  public static String bandKey(String band) {
    String upper = band == null ? "" : band.toUpperCase(Locale.ROOT);
    if (upper.contains("VHF") && !upper.contains("UHF")) {
      return "VHF";
    }
    if (upper.contains("VHF") && upper.contains("UHF")) {
      return "VHF+UHF";
    }
    return "UHF";
  }

  /** Geometry features before band extras and component inputs. Missing values are {@code null}. */
  public static Map<String, Double> geometryFeatures(Geometry geometry) {
    List<Segment> segments = geometry.segments;
    List<Segment> through = new ArrayList<>();
    List<Segment> stubs = new ArrayList<>();
    for (Segment segment : segments) {
      if (segment.kind == null || "through".equals(segment.kind)) {
        through.add(segment);
      } else if ("stub_or_open".equals(segment.kind)) {
        stubs.add(segment);
      }
    }
    if (through.isEmpty() && !segments.isEmpty()) {
      through = new ArrayList<>(segments);
      stubs = new ArrayList<>();
    }
    double pathLen = 0.0;
    for (Segment segment : through) {
      pathLen += segLen(segment);
    }
    double stubLen = 0.0;
    for (Segment segment : stubs) {
      stubLen += segLen(segment);
    }
    pathLen += stubLen;
    int stubCount = 0;
    if (!stubs.isEmpty()) {
      stubCount = 1;
      for (int i = 0; i < stubs.size() - 1; i++) {
        if (dist(stubs.get(i).x2, stubs.get(i).y2, stubs.get(i + 1).x1, stubs.get(i + 1).y1)
            > 0.05) {
          stubCount++;
        }
      }
    }
    int bends = 0;
    Map<String, List<Segment>> byNet = new LinkedHashMap<>();
    for (Segment segment : through) {
      byNet
          .computeIfAbsent(segment.net == null ? "" : segment.net, key -> new ArrayList<>())
          .add(segment);
    }
    for (List<Segment> netSegments : byNet.values()) {
      for (int i = 0; i < netSegments.size() - 1; i++) {
        Segment a = netSegments.get(i);
        Segment c = netSegments.get(i + 1);
        double v1x = a.x2 - a.x1;
        double v1y = a.y2 - a.y1;
        double v2x = c.x2 - c.x1;
        double v2y = c.y2 - c.y1;
        double n1 = StrictMath.hypot(v1x, v1y);
        double n2 = StrictMath.hypot(v2x, v2y);
        if (n1 == 0.0) {
          n1 = 1.0;
        }
        if (n2 == 0.0) {
          n2 = 1.0;
        }
        double dot = (v1x * v2x + v1y * v2y) / (n1 * n2);
        if (dot < 0.95) {
          bends++;
        }
      }
    }
    List<ViaPoint> gndVias = new ArrayList<>();
    for (ViaPoint via : geometry.vias) {
      String net = via.net == null ? "" : via.net;
      if ("GND".equalsIgnoreCase(net) || "0".equals(net) || PowerGroundNets.isGroundNetName(net)) {
        gndVias.add(via);
      }
    }
    if (gndVias.isEmpty()) {
      gndVias = new ArrayList<>(geometry.vias);
    }
    List<Footprint> capacitors = new ArrayList<>();
    List<Footprint> inductors = new ArrayList<>();
    List<Footprint> ics = new ArrayList<>();
    for (Footprint footprint : geometry.footprints) {
      if (footprint.ref != null && footprint.ref.startsWith("C")) {
        capacitors.add(footprint);
      }
      if (footprint.ref != null && footprint.ref.startsWith("L")) {
        inductors.add(footprint);
      }
      if (footprint.ref != null && footprint.ref.startsWith("U")) {
        ics.add(footprint);
      }
    }
    List<Double> capacitorVia = new ArrayList<>();
    for (Footprint capacitor : capacitors) {
      if (gndVias.isEmpty()) {
        capacitorVia.add(999.0);
        continue;
      }
      double best = Double.POSITIVE_INFINITY;
      for (ViaPoint via : gndVias) {
        best = StrictMath.min(best, dist(capacitor.x, capacitor.y, via.x, via.y));
      }
      capacitorVia.add(best);
    }
    List<Segment> pathSegments = through.isEmpty() ? segments : through;
    List<double[]> pathPts = samplePathPoints(pathSegments, 24);
    List<Double> viaDists = new ArrayList<>();
    int returnCount = 0;
    for (ViaPoint via : gndVias) {
      if (pathSegments.isEmpty()) {
        break;
      }
      double dmin = Double.POSITIVE_INFINITY;
      for (Segment segment : pathSegments) {
        dmin = StrictMath.min(dmin, pointToSeg(via.x, via.y, segment));
      }
      if (dmin <= 3.0) {
        returnCount++;
      }
      viaDists.add(dmin);
    }
    List<Double> along = new ArrayList<>();
    for (double[] point : pathPts) {
      if (gndVias.isEmpty()) {
        along.add(999.0);
        continue;
      }
      double best = Double.POSITIVE_INFINITY;
      for (ViaPoint via : gndVias) {
        best = StrictMath.min(best, dist(point[0], point[1], via.x, via.y));
      }
      along.add(best);
    }
    List<Double> pairDist = new ArrayList<>();
    List<Double> pairAngle = new ArrayList<>();
    for (int i = 0; i < inductors.size(); i++) {
      for (int j = i + 1; j < inductors.size(); j++) {
        pairDist.add(
            dist(inductors.get(i).x, inductors.get(i).y, inductors.get(j).x, inductors.get(j).y));
        double dang =
            StrictMath.abs((inductors.get(i).rotationDeg - inductors.get(j).rotationDeg) % 180.0);
        pairAngle.add(StrictMath.min(dang, 180.0 - dang));
      }
    }
    Footprint pa =
        !ics.isEmpty()
            ? ics.get(0)
            : (!geometry.footprints.isEmpty() ? geometry.footprints.get(0) : null);
    List<Footprint> match = new ArrayList<>();
    for (int i = 0; i < StrictMath.min(3, inductors.size()); i++) {
      match.add(inductors.get(i));
    }
    for (int i = 0; i < StrictMath.min(3, capacitors.size()); i++) {
      match.add(capacitors.get(i));
    }
    double paMatch = 0.0;
    if (pa != null && !match.isEmpty()) {
      paMatch = Double.POSITIVE_INFINITY;
      for (Footprint part : match) {
        paMatch = StrictMath.min(paMatch, dist(pa.x, pa.y, part.x, part.y));
      }
    }
    double separation = 0.0;
    if (!geometry.footprints.isEmpty()) {
      double minX = Double.POSITIVE_INFINITY;
      double maxX = Double.NEGATIVE_INFINITY;
      for (Footprint footprint : geometry.footprints) {
        minX = StrictMath.min(minX, footprint.x);
        maxX = StrictMath.max(maxX, footprint.x);
      }
      separation = StrictMath.abs(maxX - minX);
    }
    List<Double> widths = new ArrayList<>();
    for (Segment segment : segments) {
      if (segment.widthMm > 0.0) {
        widths.add(segment.widthMm);
      }
    }
    double widthError = 0.0;
    List<Double> impedanceValues = new ArrayList<>();
    if (!widths.isEmpty()) {
      List<Double> sorted = new ArrayList<>(widths);
      sorted.sort(Double::compare);
      double median = sorted.get(sorted.size() / 2);
      widthError = StrictMath.abs(median - 0.3) / 0.3;
      for (double width : widths) {
        impedanceValues.add(impedanceProxy(width));
      }
    }
    double gapUnder = along.isEmpty() ? 999.0 : mean(along);
    Double closest = pairDist.isEmpty() ? null : min(pairDist);
    Map<String, Double> out = new LinkedHashMap<>();
    out.put("rf_path_length_mm", pathLen);
    out.put("bend_count", (double) bends);
    out.put("shuntC_via_min_mm", capacitorVia.isEmpty() ? null : min(capacitorVia));
    out.put("shuntC_via_mean_mm", capacitorVia.isEmpty() ? null : mean(capacitorVia));
    out.put("return_via_count_along_path", (double) returnCount);
    out.put("return_via_min_mm", viaDists.isEmpty() ? null : min(viaDists));
    out.put("return_via_mean_mm", along.isEmpty() ? null : mean(along));
    out.put("ground_pour_gap_under_rf", gapUnder);
    out.put("closest_LL_spacing_mm", closest);
    out.put("stub_length_total_mm", stubLen);
    out.put("stub_count", (double) stubCount);
    out.put("Z_proxy_mean", impedanceValues.isEmpty() ? null : mean(impedanceValues));
    if (impedanceValues.isEmpty()) {
      out.put("Z_proxy_std", null);
    } else if (impedanceValues.size() > 1) {
      double mu = mean(impedanceValues);
      double acc = 0.0;
      for (double z : impedanceValues) {
        acc += (z - mu) * (z - mu);
      }
      out.put("Z_proxy_std", StrictMath.sqrt(acc / impedanceValues.size()));
    } else {
      out.put("Z_proxy_std", 0.0);
    }
    out.put("Z_proxy_min", impedanceValues.isEmpty() ? null : min(impedanceValues));
    out.put("Z_proxy_max", impedanceValues.isEmpty() ? null : max(impedanceValues));
    out.put("inout_separation_mm", separation);
    out.put("inductor_pair_min_mm", closest);
    out.put("inductor_pair_min_angle_deg", pairAngle.isEmpty() ? null : min(pairAngle));
    out.put("pa_to_match_mm", paMatch);
    out.put("pour_gap_proxy", 0.0);
    out.put("z50_width_rel_error", widthError);
    out.put("n_segments", (double) segments.size());
    out.put("n_vias", (double) geometry.vias.size());
    out.put("n_footprints", (double) geometry.footprints.size());
    out.putAll(reflectionFeatures(pathSegments, stubs, geometry.vias, geometry.footprints));
    return out;
  }

  private static double[] componentInputs(Geometry geometry) {
    double placeMissing = 0.0;
    if (!geometry.boardComponents.isEmpty()) {
      boolean anyPlaced = false;
      for (Footprint footprint : geometry.boardComponents) {
        if (Double.isFinite(footprint.x) && Double.isFinite(footprint.y)) {
          anyPlaced = true;
          break;
        }
      }
      if (!anyPlaced) {
        placeMissing = 1.0;
      }
    } else {
      placeMissing = 1.0;
    }
    Map<String, double[]> moves = geometry.movesMm == null ? Map.of() : geometry.movesMm;
    double movesLog = StrictMath.log1p(StrictMath.min(moves.size(), 512.0));
    double disp = 0.0;
    if (!moves.isEmpty()) {
      double sum = 0.0;
      for (double[] move : moves.values()) {
        double dx = move.length > 0 ? move[0] : 0.0;
        double dy = move.length > 1 ? move[1] : 0.0;
        sum += StrictMath.hypot(dx, dy);
      }
      disp = StrictMath.log1p(sum / moves.size());
    }
    if (geometry.boardComponents.isEmpty()) {
      return new double[] {1.0, 1.0, movesLog, disp};
    }
    return new double[] {0.0, placeMissing, movesLog, disp};
  }

  private static Map<String, Double> reflectionFeatures(
      List<Segment> through, List<Segment> stubs, List<ViaPoint> vias, List<Footprint> footprints) {
    List<Segment> ordered = orderedThrough(through);
    List<double[]> samples = new ArrayList<>();
    double acc = 0.0;
    for (Segment segment : ordered) {
      double length = segLen(segment);
      double z = impedanceProxy(segment.widthMm > 0.0 ? segment.widthMm : 0.3);
      samples.add(new double[] {acc, segment.x1, segment.y1, z});
      samples.add(
          new double[] {
            acc + 0.5 * length, 0.5 * (segment.x1 + segment.x2), 0.5 * (segment.y1 + segment.y2), z
          });
      acc += length;
      samples.add(new double[] {acc, segment.x2, segment.y2, z});
    }
    List<double[]> cleaned = new ArrayList<>();
    for (double[] sample : samples) {
      if (cleaned.isEmpty()
          || StrictMath.abs(sample[0] - cleaned.get(cleaned.size() - 1)[0]) > 1.0e-4
          || StrictMath.abs(sample[3] - cleaned.get(cleaned.size() - 1)[3]) > 0.5) {
        cleaned.add(sample);
      }
    }
    List<double[]> pads = new ArrayList<>();
    for (Footprint footprint : footprints) {
      pads.add(new double[] {footprint.x, footprint.y});
    }
    List<double[]> viaPts = new ArrayList<>();
    for (ViaPoint via : vias) {
      viaPts.add(new double[] {via.x, via.y});
    }
    List<double[]> perturbed = new ArrayList<>();
    for (double[] sample : cleaned) {
      double z = sample[3];
      if (nearAny(sample[1], sample[2], pads, 1.5)) {
        z = z * 0.7;
      }
      if (nearAny(sample[1], sample[2], viaPts, 1.5)) {
        z = z + 15.0;
      }
      perturbed.add(new double[] {sample[0], sample[1], sample[2], z});
    }
    List<Double> impedanceDeltas = new ArrayList<>();
    List<Double> gamma = new ArrayList<>();
    List<Double> stepS = new ArrayList<>();
    int padSteps = 0;
    int viaSteps = 0;
    int widthSteps = 0;
    for (int i = 0; i < perturbed.size() - 1; i++) {
      double[] a = perturbed.get(i);
      double[] b = perturbed.get(i + 1);
      double dz = StrictMath.abs(b[3] - a[3]);
      if (dz < 0.5) {
        continue;
      }
      impedanceDeltas.add(dz);
      gamma.add(gammaStep(a[3], b[3]));
      stepS.add(0.5 * (a[0] + b[0]));
      double mx = 0.5 * (a[1] + b[1]);
      double my = 0.5 * (a[2] + b[2]);
      boolean nearPad =
          nearAny(mx, my, pads, 1.5)
              || nearAny(a[1], a[2], pads, 1.5)
              || nearAny(b[1], b[2], pads, 1.5);
      boolean nearVia =
          nearAny(mx, my, viaPts, 1.5)
              || nearAny(a[1], a[2], viaPts, 1.5)
              || nearAny(b[1], b[2], viaPts, 1.5);
      if (nearPad) {
        padSteps++;
      }
      if (nearVia) {
        viaSteps++;
      }
      if (dz >= 5.0 && !nearPad && !nearVia) {
        widthSteps++;
      }
    }
    for (int i = 0; i < ordered.size() - 1; i++) {
      double w0 = ordered.get(i).widthMm > 0.0 ? ordered.get(i).widthMm : 0.3;
      double w1 = ordered.get(i + 1).widthMm > 0.0 ? ordered.get(i + 1).widthMm : 0.3;
      if (StrictMath.abs(impedanceProxy(w1) - impedanceProxy(w0)) >= 5.0) {
        widthSteps++;
      }
    }
    List<Integer> large = new ArrayList<>();
    for (int i = 0; i < impedanceDeltas.size(); i++) {
      if (impedanceDeltas.get(i) >= 5.0) {
        large.add(i);
      }
    }
    double stubLen = 0.0;
    for (Segment stub : stubs) {
      stubLen += segLen(stub);
    }
    Map<String, Double> out = new LinkedHashMap<>();
    out.put("Z_step_count", (double) large.size());
    out.put("Z_step_largest_ohm", impedanceDeltas.isEmpty() ? 0.0 : max(impedanceDeltas));
    out.put("Z_step_sum_abs_ohm", impedanceDeltas.isEmpty() ? 0.0 : sum(impedanceDeltas));
    out.put("Gamma_step_sum_abs", gamma.isEmpty() ? 0.0 : sum(gamma));
    out.put("Gamma_step_max_abs", gamma.isEmpty() ? 0.0 : max(gamma));
    double pathLength = ordered.isEmpty() ? 0.0 : acc;
    out.put("beta_l_145MHz", beta(145e6) * pathLength);
    out.put("beta_l_435MHz", beta(435e6) * pathLength);
    out.put("Z_step_pos_beta_l_145_mean", meanBeta(large, stepS, beta(145e6), pathLength));
    out.put("Z_step_pos_beta_l_435_mean", meanBeta(large, stepS, beta(435e6), pathLength));
    out.put("stub_beta_l_145MHz", beta(145e6) * stubLen);
    out.put("stub_beta_l_435MHz", beta(435e6) * stubLen);
    out.put("pad_Z_step_count", (double) padSteps);
    out.put("via_Z_step_count", (double) viaSteps);
    out.put("width_Z_step_count", (double) widthSteps);
    return out;
  }

  private static Double meanBeta(
      List<Integer> large, List<Double> stepPositions, double beta, double pathLen) {
    if (large.isEmpty() || pathLen <= 0.0) {
      return null;
    }
    double sum = 0.0;
    for (int index : large) {
      sum += beta * stepPositions.get(index);
    }
    return sum / large.size();
  }

  private static List<Segment> orderedThrough(List<Segment> through) {
    if (through.isEmpty()) {
      return List.of();
    }
    List<Segment> unused = new ArrayList<>(through);
    int best = 0;
    double bestX = 1.0e99;
    boolean flip = false;
    for (int i = 0; i < unused.size(); i++) {
      Segment segment = unused.get(i);
      if (segment.x1 < bestX) {
        best = i;
        bestX = segment.x1;
        flip = false;
      }
      if (segment.x2 < bestX) {
        best = i;
        bestX = segment.x2;
        flip = true;
      }
    }
    List<Segment> ordered = new ArrayList<>();
    Segment current = unused.remove(best);
    if (flip) {
      current = flip(current);
    }
    ordered.add(current);
    double tipX = current.x2;
    double tipY = current.y2;
    while (!unused.isEmpty()) {
      int chosen = 0;
      double bestDist = 1.0e99;
      boolean chosenFlip = false;
      for (int j = 0; j < unused.size(); j++) {
        Segment segment = unused.get(j);
        double d1 = dist(tipX, tipY, segment.x1, segment.y1);
        double d2 = dist(tipX, tipY, segment.x2, segment.y2);
        if (d1 < bestDist) {
          chosen = j;
          bestDist = d1;
          chosenFlip = false;
        }
        if (d2 < bestDist) {
          chosen = j;
          bestDist = d2;
          chosenFlip = true;
        }
      }
      Segment next = unused.remove(chosen);
      if (chosenFlip) {
        next = flip(next);
      }
      ordered.add(next);
      tipX = next.x2;
      tipY = next.y2;
    }
    return ordered;
  }

  private static Segment flip(Segment segment) {
    return new Segment(
        segment.x2, segment.y2, segment.x1, segment.y1, segment.widthMm, segment.net, segment.kind);
  }

  private static List<double[]> samplePathPoints(List<Segment> segments, int n) {
    List<double[]> points = new ArrayList<>();
    if (segments.isEmpty()) {
      return points;
    }
    double total = 0.0;
    for (Segment segment : segments) {
      total += segLen(segment);
    }
    if (total == 0.0) {
      total = 1.0e-9;
    }
    for (int k = 0; k < n; k++) {
      double target = (k + 0.5) / n * total;
      double acc = 0.0;
      for (int i = 0; i < segments.size(); i++) {
        Segment segment = segments.get(i);
        double length = segLen(segment);
        if (acc + length >= target || i == segments.size() - 1) {
          double t = length < 1.0e-12 ? 0.0 : (target - acc) / length;
          t = StrictMath.max(0.0, StrictMath.min(1.0, t));
          points.add(
              new double[] {
                segment.x1 + t * (segment.x2 - segment.x1),
                segment.y1 + t * (segment.y2 - segment.y1)
              });
          break;
        }
        acc += length;
      }
    }
    return points;
  }

  static double impedanceProxy(double widthMm) {
    double w = StrictMath.max(widthMm, 0.05);
    double u = w / 1.6;
    double z;
    if (u <= 1.0) {
      z = (60.0 / StrictMath.sqrt(4.4)) * StrictMath.log(8.0 / u + 0.25 * u);
    } else {
      z =
          (120.0 * StrictMath.PI / StrictMath.sqrt(4.4))
              / (u + 1.393 + 0.667 * StrictMath.log(u + 1.444));
    }
    return z;
  }

  private static double beta(double frequencyHz) {
    double lambda = C0_MM_S / (frequencyHz * StrictMath.sqrt(ER_EFF));
    return 2.0 * StrictMath.PI / StrictMath.max(lambda, 1.0e-12);
  }

  private static double gammaStep(double za, double zb) {
    double a = StrictMath.max(za, 1.0);
    double b = StrictMath.max(zb, 1.0);
    return StrictMath.abs((b - a) / (b + a + 1.0e-12));
  }

  private static boolean nearAny(double x, double y, List<double[]> points, double nearMm) {
    for (double[] point : points) {
      if (dist(x, y, point[0], point[1]) <= nearMm) {
        return true;
      }
    }
    return false;
  }

  private static double pointToSeg(double px, double py, Segment segment) {
    double dx = segment.x2 - segment.x1;
    double dy = segment.y2 - segment.y1;
    double length2 = dx * dx + dy * dy;
    if (length2 < 1.0e-18) {
      return dist(px, py, segment.x1, segment.y1);
    }
    double t = ((px - segment.x1) * dx + (py - segment.y1) * dy) / length2;
    t = StrictMath.max(0.0, StrictMath.min(1.0, t));
    return dist(px, py, segment.x1 + t * dx, segment.y1 + t * dy);
  }

  private static double segLen(Segment segment) {
    return dist(segment.x1, segment.y1, segment.x2, segment.y2);
  }

  private static double dist(double x1, double y1, double x2, double y2) {
    return StrictMath.hypot(x1 - x2, y1 - y2);
  }

  private static double num(Double value) {
    return value == null || !Double.isFinite(value) ? 0.0 : value;
  }

  private static double mean(List<Double> values) {
    return sum(values) / values.size();
  }

  private static double sum(List<Double> values) {
    double total = 0.0;
    for (double value : values) {
      total += value;
    }
    return total;
  }

  private static double min(List<Double> values) {
    double best = values.get(0);
    for (double value : values) {
      best = StrictMath.min(best, value);
    }
    return best;
  }

  private static double max(List<Double> values) {
    double best = values.get(0);
    for (double value : values) {
      best = StrictMath.max(best, value);
    }
    return best;
  }

  private static double toMm(double boardUnits, RoutingBoard board) {
    return PhysicalLengthUnits.boardToMm(boardUnits, board.communication);
  }

  private static String netName(RoutingBoard board, app.freerouting.board.model.items.Item item) {
    if (item.netCount() <= 0) {
      return "";
    }
    Net net = board.rules.nets.get(item.getNetNumber(0));
    return net == null ? "" : net.name;
  }
}
