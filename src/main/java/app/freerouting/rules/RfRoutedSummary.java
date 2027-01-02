package app.freerouting.rules;

import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.board.model.items.ConductionArea;
import app.freerouting.board.model.items.DrillItem;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import app.freerouting.board.searchtree.ExactCopper;
import app.freerouting.geometry.planar.Shape;
import app.freerouting.geometry.planar.TileShape;
import app.freerouting.logger.FRLogger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

/** Post-route RF measurements for the CLI result manifest and the API job result. */
public final class RfRoutedSummary {

  private RfRoutedSummary() {}

  /** One RF net after routing. Distances and widths are {@code null} when nothing was routed. */
  public record NetSummary(
      String netName,
      Double narrowestRoutedWidthUm,
      List<String> layersUsed,
      int viaCount,
      Double smallestDistanceToOtherNetsMm,
      List<NarrowSegment> narrowSegments,
      Double surrogateScore,
      Double surrogateFrequencyMhz,
      String surrogateRefusal) {

    /** Copies the layer list and the narrow-segment list. */
    public NetSummary {
      layersUsed = layersUsed == null ? List.of() : List.copyOf(layersUsed);
      narrowSegments = narrowSegments == null ? List.of() : List.copyOf(narrowSegments);
    }

    /** Summary without a surrogate score. */
    public NetSummary(
        String netName,
        Double narrowestRoutedWidthUm,
        List<String> layersUsed,
        int viaCount,
        Double smallestDistanceToOtherNetsMm,
        List<NarrowSegment> narrowSegments) {
      this(
          netName,
          narrowestRoutedWidthUm,
          layersUsed,
          viaCount,
          smallestDistanceToOtherNetsMm,
          narrowSegments,
          null,
          null,
          null);
    }
  }

  /**
   * Routed copper narrower than the calculated width. {@code impedanceOhm} is {@code null} when the
   * stackup or the gap cannot support the formula that set the width.
   */
  public record NarrowSegment(String layer, double lengthMm, double widthUm, Double impedanceOhm) {}

  /** Summaries for nets that have RF values. Empty when the board has none. */
  public static List<NetSummary> of(RoutingBoard board) {
    return of(board, null);
  }

  /**
   * Summaries for nets that have RF values. When {@code model} is present, each summary also
   * carries the surrogate score, the scored frequency, or the refusal reason. Routing is not
   * changed.
   */
  public static List<NetSummary> of(RoutingBoard board, RfSurrogateModel model) {
    if (board == null || board.rules == null || board.rules.getRfNetResults().isEmpty()) {
      return List.of();
    }
    Map<String, RfSurrogateScorer.ChainScore> scores = new LinkedHashMap<>();
    if (model != null) {
      for (RfSurrogateScorer.ChainScore score : RfSurrogateScorer.scoreBoard(board, model)) {
        scores.put(score.netName(), score);
      }
    }
    List<NetSummary> summaries = new ArrayList<>();
    for (RfNetResult result : board.rules.getRfNetResults()) {
      NetSummary summary = summarize(board, result.netName());
      RfSurrogateScorer.ChainScore score = scores.get(result.netName());
      if (score != null) {
        summary =
            new NetSummary(
                summary.netName(),
                summary.narrowestRoutedWidthUm(),
                summary.layersUsed(),
                summary.viaCount(),
                summary.smallestDistanceToOtherNetsMm(),
                summary.narrowSegments(),
                score.score(),
                score.frequencyMhz(),
                score.refusal() != null
                    ? score.refusal()
                    : score.outsideTrainingRange() == null
                        ? null
                        : "outside training range: " + score.outsideTrainingRange());
      }
      summaries.add(summary);
    }
    return summaries;
  }

  /** Logs the length and impedance of routed segments narrower than the calculated width. */
  public static void report(RoutingBoard board) {
    for (NetSummary summary : of(board)) {
      if (summary.narrowSegments().isEmpty()) {
        continue;
      }
      StringBuilder text = new StringBuilder();
      text.append("RF net '")
          .append(summary.netName())
          .append("': segments narrower than the calculated width");
      for (NarrowSegment segment : summary.narrowSegments()) {
        text.append(": ")
            .append(format(segment.lengthMm()))
            .append(" mm at ")
            .append(format(segment.widthUm()))
            .append(" um on ")
            .append(segment.layer());
        if (segment.impedanceOhm() != null) {
          text.append(", impedance ").append(format(segment.impedanceOhm())).append(" ohm");
        } else {
          text.append(", impedance not calculated");
        }
      }
      text.append(". The routing is not changed.");
      FRLogger.info(text.toString());
    }
  }

  private static NetSummary summarize(RoutingBoard board, String netName) {
    Net net = board.rules.nets.get(netName, 1);
    if (net == null) {
      return new NetSummary(netName, null, List.of(), 0, null, List.of());
    }
    RfNetResult setup = setupOf(board, netName);
    Double narrowest = null;
    Set<String> layers = new LinkedHashSet<>();
    int vias = 0;
    List<Item> own = new ArrayList<>();
    for (Trace trace : board.getTraces()) {
      if (!trace.containsNet(net.netNumber)) {
        continue;
      }
      own.add(trace);
      double widthUm =
          PhysicalLengthUnits.boardToMm(2.0 * trace.getHalfWidth(), board.communication) * 1000.0;
      if (narrowest == null || widthUm < narrowest) {
        narrowest = widthUm;
      }
      addLayer(board, layers, trace.getLayer());
    }
    for (Via via : board.getVias()) {
      if (!via.containsNet(net.netNumber)) {
        continue;
      }
      own.add(via);
      vias++;
      for (int layer = via.firstLayer(); layer <= via.lastLayer(); layer++) {
        addLayer(board, layers, layer);
      }
    }
    Double distance = smallestDistanceMm(board, net.netNumber, own);
    return new NetSummary(
        netName, narrowest, List.copyOf(layers), vias, distance, narrowSegments(board, net, setup));
  }

  private static RfNetResult setupOf(RoutingBoard board, String netName) {
    for (RfNetResult result : board.rules.getRfNetResults()) {
      if (netName.equals(result.netName())) {
        return result;
      }
    }
    return null;
  }

  private static List<NarrowSegment> narrowSegments(
      RoutingBoard board, Net net, RfNetResult setup) {
    if (setup == null || setup.widthUmByLayer().length == 0) {
      return List.of();
    }
    Map<String, NarrowAccumulator> grouped = new LinkedHashMap<>();
    for (Trace trace : board.getTraces()) {
      if (!trace.containsNet(net.netNumber) || trace.getHalfWidth() <= 0) {
        continue;
      }
      int layer = trace.getLayer();
      if (layer < 0 || layer >= setup.widthUmByLayer().length) {
        continue;
      }
      double calculated = setup.widthUmByLayer()[layer];
      if (!(calculated > 0.0)) {
        continue;
      }
      double widthUm =
          PhysicalLengthUnits.boardToMm(2.0 * trace.getHalfWidth(), board.communication) * 1000.0;
      if (widthUm + 0.05 >= calculated) {
        continue;
      }
      String layerName =
          layer < board.getLayerCount() && board.layerStructure.layers[layer] != null
              ? board.layerStructure.layers[layer].name
              : Integer.toString(layer);
      double lengthMm = PhysicalLengthUnits.boardToMm(trace.getLength(), board.communication);
      String key = layerName + ":" + Math.round(widthUm * 10.0);
      NarrowAccumulator acc = grouped.get(key);
      if (acc == null) {
        grouped.put(
            key,
            new NarrowAccumulator(
                layerName, lengthMm, widthUm, impedanceOhm(board, net, setup, layer, widthUm)));
      } else {
        acc.lengthMm += lengthMm;
      }
    }
    List<NarrowSegment> segments = new ArrayList<>();
    for (NarrowAccumulator acc : grouped.values()) {
      segments.add(new NarrowSegment(acc.layer, acc.lengthMm, acc.widthUm, acc.impedanceOhm));
    }
    return segments;
  }

  private static Double impedanceOhm(
      RoutingBoard board, Net net, RfNetResult setup, int layer, double widthUm) {
    if (board.rules.getPhysicalStackup() == null || layer >= board.getLayerCount()) {
      return null;
    }
    String layerName = board.layerStructure.layers[layer].name;
    BoardPhysicalStackup.LayerProfile layerProfile =
        board.rules.getPhysicalStackup().profileForLayer(layerName);
    if (layerProfile == null || layerProfile.profile() == null) {
      return null;
    }
    StackupProfile profile = layerProfile.profile();
    boolean coplanar = layer < setup.coplanarByLayer().length && setup.coplanarByLayer()[layer];
    if (coplanar) {
      OptionalDouble gap = gapUm(board, net, layer);
      if (gap.isEmpty()) {
        return null;
      }
      return CoplanarWaveguideSolver.impedanceOhm(
              widthUm,
              gap.getAsDouble(),
              profile.dielectricHeightUm(),
              profile.er(),
              profile.copperThicknessUm())
          .stream()
          .boxed()
          .findFirst()
          .orElse(null);
    }
    return ImpedanceSolver.computeMicrostripZ0(widthUm, profile);
  }

  private static OptionalDouble gapUm(RoutingBoard board, Net net, int layer) {
    RfKiCadFillClearance.Inputs inputs = board.rules.getRfKiCadFillClearance();
    if (inputs == null || !inputs.zonesRead()) {
      return OptionalDouble.empty();
    }
    RfKiCadFillClearance.Resolved resolved =
        RfKiCadFillClearance.smallestToZone(new BoardView(board), inputs, net, layer);
    if (resolved == null || !(resolved.clearanceMm() > 0.0)) {
      return OptionalDouble.empty();
    }
    return OptionalDouble.of(resolved.clearanceMm() * 1000.0);
  }

  private static String format(double value) {
    return String.format(Locale.ROOT, "%.3f", value);
  }

  private static final class NarrowAccumulator {
    final String layer;
    double lengthMm;
    final double widthUm;
    final Double impedanceOhm;

    NarrowAccumulator(String layer, double lengthMm, double widthUm, Double impedanceOhm) {
      this.layer = layer;
      this.lengthMm = lengthMm;
      this.widthUm = widthUm;
      this.impedanceOhm = impedanceOhm;
    }
  }

  private record BoardView(RoutingBoard board) implements RfKiCadFillClearance.RoutingView {
    @Override
    public String layerName(int layer) {
      return board.layerStructure.layers[layer] != null
          ? board.layerStructure.layers[layer].name
          : "";
    }

    @Override
    public boolean isOuterSignalLayer(int layer) {
      return RfVoltageClearance.isOuterSignalLayer(board, layer);
    }

    @Override
    public double clearanceMm(int firstClass, int secondClass, int layer) {
      return PhysicalLengthUnits.boardToMm(
          board.rules.clearanceMatrix.getValue(firstClass, secondClass, layer, false),
          board.communication);
    }

    @Override
    public Net netByName(String name) {
      return board.rules.nets.get(name, 1);
    }

    @Override
    public Net netByNumber(int netNumber) {
      return board.rules.nets.get(netNumber);
    }

    @Override
    public int maxNetNumber() {
      return board.rules.nets.maxNetNumber();
    }
  }

  private static void addLayer(RoutingBoard board, Set<String> layers, int layer) {
    if (layer >= 0 && layer < board.getLayerCount() && board.layerStructure.layers[layer] != null) {
      layers.add(board.layerStructure.layers[layer].name);
    }
  }

  private static Double smallestDistanceMm(RoutingBoard board, int netNumber, List<Item> own) {
    if (own.isEmpty()) {
      return null;
    }
    double smallest = Double.POSITIVE_INFINITY;
    for (Item item : own) {
      for (Item other : board.getItems()) {
        if (other == item
            || other instanceof ConductionArea
            || sharesNet(other, netNumber)
            || other.netCount() == 0) {
          continue;
        }
        Double gap = gapMm(board, item, other);
        if (gap != null && gap < smallest) {
          smallest = gap;
        }
      }
    }
    return Double.isFinite(smallest) ? smallest : null;
  }

  private static boolean sharesNet(Item item, int netNumber) {
    return item.containsNet(netNumber);
  }

  private static Double gapMm(RoutingBoard board, Item first, Item second) {
    double smallest = Double.POSITIVE_INFINITY;
    int from = Math.max(first.firstLayer(), second.firstLayer());
    int to = Math.min(first.lastLayer(), second.lastLayer());
    for (int layer = from; layer <= to; layer++) {
      List<ExactCopper> left = copperOnLayer(first, layer);
      List<ExactCopper> right = copperOnLayer(second, layer);
      for (ExactCopper a : left) {
        for (ExactCopper b : right) {
          smallest = Math.min(smallest, ExactCopper.distance(a, b));
        }
      }
    }
    if (!Double.isFinite(smallest)) {
      return null;
    }
    return PhysicalLengthUnits.boardToMm(smallest, board.communication);
  }

  private static List<ExactCopper> copperOnLayer(Item item, int layer) {
    List<ExactCopper> copper = new ArrayList<>();
    if (item instanceof DrillItem drill) {
      Shape shape = drill.getShapeOnLayer(layer);
      ExactCopper exact = shape == null ? null : ExactCopper.of(shape);
      if (exact != null) {
        copper.add(exact);
      }
      return copper;
    }
    if (item.firstLayer() != layer
        && item.lastLayer() != layer
        && item.firstLayer() != item.lastLayer()) {
      return copper;
    }
    if (item.firstLayer() > layer || item.lastLayer() < layer) {
      return copper;
    }
    for (int i = 0; i < item.tileShapeCount(); i++) {
      TileShape tile = item.getTileShape(i);
      ExactCopper exact = tile == null ? null : ExactCopper.of(tile);
      if (exact != null) {
        copper.add(exact);
      }
    }
    return copper;
  }
}
