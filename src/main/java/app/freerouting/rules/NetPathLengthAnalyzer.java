package app.freerouting.rules;

import app.freerouting.board.facade.BasicBoard;
import app.freerouting.board.model.items.Item;
import app.freerouting.board.model.items.Pin;
import app.freerouting.board.model.items.Trace;
import app.freerouting.board.model.items.Via;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Computes deterministic pin-to-pin (xSignal / {@code fromto}) routed copper path lengths across a
 * logical net, including vertical via barrel Z-lengths.
 *
 * <p>Unlike total net copper sum ({@link Net#getLogicalEffectiveLengthBoardUnits()}), pin-to-pin
 * path length isolates the actual flight path between pins on 3+ pin topologies (e.g. USB-C dual
 * pins, T-branches, fly-by buses) without summing unrelated stubs or branches.
 */
public final class NetPathLengthAnalyzer {

  private NetPathLengthAnalyzer() {}

  /** Summary of routed pin-to-pin copper paths on a logical net. */
  public record PinToPinPathSummary(
      int pinCount,
      int connectedPairCount,
      double minPathMm,
      double maxPathMm,
      double totalCopperMm,
      double stubOverheadMm) {}

  private record QueueEntry(double distance, int itemId, Item item)
      implements Comparable<QueueEntry> {
    @Override
    public int compareTo(QueueEntry other) {
      int cmp = Double.compare(this.distance, other.distance);
      return (cmp != 0) ? cmp : Integer.compare(this.itemId, other.itemId);
    }
  }

  /**
   * Returns the longest shortest-path routed copper distance between any two pins of the logical
   * net in internal board units (or {@code 0.0} if fewer than two pins are connected).
   */
  public static double maxPinToPinLengthBoardUnits(Net net) {
    PinToPinResult result = analyze(net);
    return result != null ? result.maxBoardUnits() : 0.0;
  }

  /**
   * Returns the shortest routed copper path length between {@code fromPin} and {@code toPin} on the
   * logical net in internal board units, or {@link OptionalDouble#empty()} if disconnected.
   */
  public static OptionalDouble pinToPinLengthBoardUnits(Net net, Pin fromPin, Pin toPin) {
    if (net == null || fromPin == null || toPin == null || net.netList == null) {
      return OptionalDouble.empty();
    }
    if (fromPin == toPin) {
      return OptionalDouble.of(0.0);
    }
    BasicBoard board = net.netList.getBoard();
    if (board == null) {
      return OptionalDouble.empty();
    }
    Set<Item> netItems = collectLogicalNetItems(net, board);
    if (!netItems.contains(fromPin) || !netItems.contains(toPin)) {
      return OptionalDouble.empty();
    }
    double fallbackBoardUnits = (board.rules != null) ? board.rules.getEffectiveViaLength() : 0.0;
    Map<Item, Double> distances = dijkstraFrom(fromPin, netItems, board, fallbackBoardUnits);
    Double dist = distances.get(toPin);
    return (dist != null) ? OptionalDouble.of(dist) : OptionalDouble.empty();
  }

  /** Summarizes all routed pin-to-pin paths and stub overhead for the logical net. */
  public static PinToPinPathSummary summarize(Net net) {
    if (net == null || net.netList == null || net.netList.getBoard() == null) {
      return new PinToPinPathSummary(0, 0, 0.0, 0.0, 0.0, 0.0);
    }
    BasicBoard board = net.netList.getBoard();
    PinToPinResult result = analyze(net);
    double totalCopperBoard = net.getLogicalEffectiveLengthBoardUnits();
    double totalCopperMm = PhysicalLengthUnits.boardToMm(totalCopperBoard, board.communication);
    if (result == null || result.connectedPairCount() == 0) {
      return new PinToPinPathSummary(
          result != null ? result.pinCount() : 0, 0, 0.0, 0.0, totalCopperMm, totalCopperMm);
    }
    double minMm = PhysicalLengthUnits.boardToMm(result.minBoardUnits(), board.communication);
    double maxMm = PhysicalLengthUnits.boardToMm(result.maxBoardUnits(), board.communication);
    double stubMm = Math.max(0.0, totalCopperMm - maxMm);
    return new PinToPinPathSummary(
        result.pinCount(), result.connectedPairCount(), minMm, maxMm, totalCopperMm, stubMm);
  }

  private record PinToPinResult(
      int pinCount, int connectedPairCount, double minBoardUnits, double maxBoardUnits) {}

  private static PinToPinResult analyze(Net net) {
    if (net == null || net.netList == null) {
      return null;
    }
    BasicBoard board = net.netList.getBoard();
    if (board == null) {
      return null;
    }
    Set<Item> netItems = collectLogicalNetItems(net, board);
    List<Pin> pins = new ArrayList<>();
    for (Item item : netItems) {
      if (item instanceof Pin pin) {
        pins.add(pin);
      }
    }
    if (pins.size() < 2) {
      return new PinToPinResult(pins.size(), 0, 0.0, 0.0);
    }
    pins.sort(Comparator.comparingInt(Item::getId));
    double fallbackBoardUnits = (board.rules != null) ? board.rules.getEffectiveViaLength() : 0.0;
    double minBoard = Double.MAX_VALUE;
    double maxBoard = 0.0;
    int pairs = 0;
    for (int i = 0; i < pins.size(); i++) {
      Pin source = pins.get(i);
      Map<Item, Double> distances = dijkstraFrom(source, netItems, board, fallbackBoardUnits);
      for (int j = i + 1; j < pins.size(); j++) {
        Double dist = distances.get(pins.get(j));
        if (dist != null) {
          pairs++;
          if (dist < minBoard) {
            minBoard = dist;
          }
          if (dist > maxBoard) {
            maxBoard = dist;
          }
        }
      }
    }
    if (pairs == 0) {
      return new PinToPinResult(pins.size(), 0, 0.0, 0.0);
    }
    return new PinToPinResult(pins.size(), pairs, minBoard, maxBoard);
  }

  private static Set<Item> collectLogicalNetItems(Net net, BasicBoard board) {
    Set<Item> items = Collections.newSetFromMap(new IdentityHashMap<>());
    Collection<Net> subnets =
        (net.name != null && net.netList != null) ? net.netList.get(net.name) : List.of(net);
    if (subnets == null || subnets.isEmpty()) {
      subnets = List.of(net);
    }
    for (Net subnet : subnets) {
      if (subnet == null) {
        continue;
      }
      for (Item item : board.getConnectableItems(subnet.netNumber)) {
        if (item != null
            && item.isOnTheBoard()
            && (item instanceof Pin || item instanceof Trace || item instanceof Via)) {
          items.add(item);
        }
      }
    }
    return items;
  }

  private static Map<Item, Double> dijkstraFrom(
      Pin source, Set<Item> netItems, BasicBoard board, double fallbackBoardUnits) {
    Map<Item, Double> dist = new IdentityHashMap<>();
    PriorityQueue<QueueEntry> queue = new PriorityQueue<>();
    dist.put(source, 0.0);
    queue.add(new QueueEntry(0.0, source.getId(), source));

    while (!queue.isEmpty()) {
      QueueEntry current = queue.poll();
      Double best = dist.get(current.item());
      if (best != null && current.distance() > best + 1e-9) {
        continue;
      }
      Collection<Item> contacts = current.item().getNormalContacts();
      if (contacts == null || contacts.isEmpty()) {
        continue;
      }
      for (Item neighbor : contacts) {
        if (!netItems.contains(neighbor)) {
          continue;
        }
        double nextDist =
            current.distance() + itemWeightBoardUnits(neighbor, board, fallbackBoardUnits);
        Double prev = dist.get(neighbor);
        if (prev == null || nextDist < prev - 1e-9) {
          dist.put(neighbor, nextDist);
          queue.add(new QueueEntry(nextDist, neighbor.getId(), neighbor));
        }
      }
    }
    return dist;
  }

  private static double itemWeightBoardUnits(
      Item item, BasicBoard board, double fallbackBoardUnits) {
    if (item instanceof Trace trace) {
      return trace.getLength();
    }
    if (item instanceof Via via) {
      return Net.viaVerticalLengthBoardUnits(via, board, fallbackBoardUnits);
    }
    return 0.0;
  }
}
