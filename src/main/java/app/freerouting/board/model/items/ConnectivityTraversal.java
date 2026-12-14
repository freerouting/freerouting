package app.freerouting.board.model.items;

import app.freerouting.autoroute.plane.FastPlaneConnectivityGrid;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Iterative graph traversal utilities for electrical connectivity and cycle detection across board
 * items and fractured {@link ConductionArea} islands.
 *
 * <p>Uses explicit heap-allocated worklists instead of JVM call-stack recursion so arbitrarily deep
 * nets (thousands of vias, traces, and multi-layer planes) cannot overflow the thread stack, and
 * uses {@link FastPlaneConnectivityGrid.PlaneFractureResult#islandsFor(Item)} with per-island
 * {@link BitSet} tracking so each fractured island is expanded at most once per traversal.
 */
final class ConnectivityTraversal {

  private record CycleFrame(Item item, Item comeFrom) {}

  private ConnectivityTraversal() {}

  /**
   * Returns the deterministic {@link TreeSet} of all items in {@code netNumber} reachable from
   * {@code start} via normal contacts.
   */
  static Set<Item> connectedSet(Item start, int netNumber, boolean stopAtPlane) {
    Set<Item> result = new TreeSet<>();
    traverse(start, netNumber, stopAtPlane, result, null);
    return result;
  }

  /**
   * Returns {@code true} if {@code target} is reachable from {@code start} in {@code netNumber} via
   * normal contacts, exiting as soon as {@code target} is encountered.
   */
  static boolean isConnectedTo(Item start, Item target, int netNumber, boolean stopAtPlane) {
    if (target == null) {
      return false;
    }
    if (netNumber > 0 && (!start.containsNet(netNumber) || !target.containsNet(netNumber))) {
      return false;
    }
    if (start == target) {
      return true;
    }
    Set<Item> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    return traverse(start, netNumber, stopAtPlane, visited, target);
  }

  private static boolean traverse(
      Item start, int netNumber, boolean stopAtPlane, Set<Item> visited, Item target) {
    if (netNumber > 0 && !start.containsNet(netNumber)) {
      return false;
    }
    visited.add(start);
    if (start == target) {
      return true;
    }

    ArrayDeque<Item> queue = new ArrayDeque<>();
    Map<ConductionArea, BitSet> expandedIslands = null;

    FastPlaneConnectivityGrid.PlaneFractureResult startFracture = fracturedResultOf(start);
    if (startFracture != null) {
      // If the conduction area itself is the start item, only visit island 0 so severed islands
      // are not falsely bridged.
      expandedIslands = new IdentityHashMap<>();
      if (expandFracturedIsland(
          (ConductionArea) start,
          startFracture,
          0,
          netNumber,
          visited,
          queue,
          expandedIslands,
          target)) {
        return true;
      }
    } else {
      queue.add(start);
    }

    while (!queue.isEmpty()) {
      Item current = queue.poll();
      Collection<Item> contactList = current.normalContactsForWalk();
      if (contactList == null) {
        continue;
      }
      for (Item currentContact : contactList) {
        if (stopAtPlane
            && currentContact instanceof ConductionArea
            && currentContact.getComponentId() <= 0) {
          continue;
        }
        if (netNumber > 0 && !currentContact.containsNet(netNumber)) {
          continue;
        }
        FastPlaneConnectivityGrid.PlaneFractureResult fractureResult =
            fracturedResultOf(currentContact);
        if (fractureResult != null) {
          ConductionArea ca = (ConductionArea) currentContact;
          visited.add(ca);
          if (ca == target) {
            return true;
          }
          int[] islands = fractureResult.islandsFor(current);
          if (islands != null) {
            if (expandedIslands == null) {
              expandedIslands = new IdentityHashMap<>();
            }
            for (int islandId : islands) {
              if (expandFracturedIsland(
                  ca,
                  fractureResult,
                  islandId,
                  netNumber,
                  visited,
                  queue,
                  expandedIslands,
                  target)) {
                return true;
              }
            }
          }
          continue;
        }
        if (currentContact == target) {
          return true;
        }
        if (visited.add(currentContact)) {
          queue.add(currentContact);
        }
      }
    }
    return false;
  }

  private static FastPlaneConnectivityGrid.PlaneFractureResult fracturedResultOf(Item item) {
    if (item instanceof ConductionArea ca && ca.board != null) {
      FastPlaneConnectivityGrid.PlaneFractureResult fractureResult = ca.getFractureResult();
      if (fractureResult != null && fractureResult.isFractured) {
        return fractureResult;
      }
    }
    return null;
  }

  private static boolean expandFracturedIsland(
      ConductionArea ca,
      FastPlaneConnectivityGrid.PlaneFractureResult fractureResult,
      int islandId,
      int netNumber,
      Set<Item> visited,
      ArrayDeque<Item> queue,
      Map<ConductionArea, BitSet> expandedIslands,
      Item target) {
    BitSet expanded =
        expandedIslands.computeIfAbsent(ca, k -> new BitSet(fractureResult.islandCount));
    if (expanded.get(islandId)) {
      return false;
    }
    expanded.set(islandId);

    List<Item> reachableItems = fractureResult.islandItems.get(islandId);
    if (reachableItems == null) {
      return false;
    }
    for (Item item : reachableItems) {
      if (item == ca || (netNumber > 0 && !item.containsNet(netNumber))) {
        continue;
      }
      if (item == target) {
        return true;
      }
      if (visited.add(item)) {
        // Never enqueue a fractured ConductionArea onto the normal-contact queue; if it touches
        // this island directly, its own island index will be expanded if reached via contacts.
        if (fracturedResultOf(item) == null) {
          queue.add(item);
        }
      }
    }
    return false;
  }

  /**
   * Iterative cycle detection starting from {@code startContact} (reached from {@code searchItem}),
   * preserving parent/back-edge and per-island entry semantics across fractured conduction areas.
   */
  static boolean isCycleFrom(
      Item startContact, Item searchItem, Set<Item> visitedItems, boolean ignoreAreas) {
    ArrayDeque<CycleFrame> stack = new ArrayDeque<>();
    stack.push(new CycleFrame(startContact, searchItem));

    while (!stack.isEmpty()) {
      CycleFrame frame = stack.pop();
      Item current = frame.item();
      Item comeFrom = frame.comeFrom();

      if (current instanceof ConductionArea ca) {
        if (ignoreAreas) {
          continue;
        }
        FastPlaneConnectivityGrid.PlaneFractureResult fractureResult = fracturedResultOf(ca);
        if (fractureResult != null) {
          int[] fromIslands = null;
          if (comeFrom != null) {
            int[] startIslands =
                comeFrom == searchItem ? fractureResult.endIslands(comeFrom, true) : null;
            if (startIslands != null) {
              if (sharesAnyInt(startIslands, fractureResult.endIslands(comeFrom, false))) {
                return true;
              }
              fromIslands = startIslands;
            } else {
              int[] islands = fractureResult.islandsFor(comeFrom);
              if (islands == null && fractureResult.traceEndIslands.containsKey(comeFrom)) {
                // a trace whose ends touch no fill of this area
                continue;
              }
              fromIslands = islands;
            }
          }

          Collection<Item> contactList = ca.getNormalContacts();
          if (contactList == null) {
            continue;
          }
          for (Item currentContact : contactList) {
            if (currentContact == comeFrom) {
              continue;
            }
            if (fromIslands != null) {
              int[] contactIslands = fractureResult.islandsFor(currentContact);
              if (contactIslands == null || !sharesAnyInt(fromIslands, contactIslands)) {
                continue;
              }
            }
            if (currentContact == searchItem) {
              return true;
            }
            if (visitedItems.add(currentContact)) {
              stack.push(new CycleFrame(currentContact, ca));
            }
          }
          continue;
        }
      }

      Collection<Item> contactList = current.normalContactsForWalk();
      if (contactList == null) {
        continue;
      }
      for (Item currentContact : contactList) {
        if (currentContact == comeFrom) {
          continue;
        }
        if (currentContact == searchItem) {
          return true;
        }
        if (visitedItems.add(currentContact)) {
          stack.push(new CycleFrame(currentContact, current));
        }
      }
    }
    return false;
  }

  private static boolean sharesAnyInt(int[] a, int[] b) {
    if (a == null || b == null) {
      return false;
    }
    for (int x : a) {
      for (int y : b) {
        if (x == y) {
          return true;
        }
      }
    }
    return false;
  }
}
