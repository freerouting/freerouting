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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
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
      Double smallestDistanceToOtherNetsMm) {

    /** Copies the layer list. */
    public NetSummary {
      layersUsed = layersUsed == null ? List.of() : List.copyOf(layersUsed);
    }
  }

  /** Summaries for nets that have RF values. Empty when the board has none. */
  public static List<NetSummary> of(RoutingBoard board) {
    if (board == null || board.rules == null || board.rules.getRfNetResults().isEmpty()) {
      return List.of();
    }
    List<NetSummary> summaries = new ArrayList<>();
    for (RfNetResult result : board.rules.getRfNetResults()) {
      summaries.add(summarize(board, result.netName()));
    }
    return summaries;
  }

  private static NetSummary summarize(RoutingBoard board, String netName) {
    Net net = board.rules.nets.get(netName, 1);
    if (net == null) {
      return new NetSummary(netName, null, List.of(), 0, null);
    }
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
    return new NetSummary(netName, narrowest, List.copyOf(layers), vias, distance);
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
