package app.freerouting.board.model.items;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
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
 * uses {@link PlaneFractureInfo#islandsFor(Item)} with per-island {@link BitSet} tracking so each
 * fractured island is expanded at most once per traversal.
 */
final class ConnectivityTraversal {

  private record CycleFrame(
      Item item,
      Item comeFrom,
      Iterator<Item> contacts,
      PlaneFractureInfo fractureInfo,
      int[] fromIslands) {}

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

    PlaneFractureInfo startFracture = fracturedResultOf(start);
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
        PlaneFractureInfo fractureResult = fracturedResultOf(currentContact);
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

  private static PlaneFractureInfo fracturedResultOf(Item item) {
    if (item instanceof ConductionArea ca && ca.board != null) {
      PlaneFractureInfo fractureResult = ca.getFractureResult();
      if (fractureResult != null && fractureResult.isFractured()) {
        return fractureResult;
      }
    }
    return null;
  }

  private static boolean expandFracturedIsland(
      ConductionArea ca,
      PlaneFractureInfo fractureResult,
      int islandId,
      int netNumber,
      Set<Item> visited,
      ArrayDeque<Item> queue,
      Map<ConductionArea, BitSet> expandedIslands,
      Item target) {
    BitSet expanded =
        expandedIslands.computeIfAbsent(ca, k -> new BitSet(fractureResult.islandCount()));
    if (expanded.get(islandId)) {
      return false;
    }
    expanded.set(islandId);

    List<Item> reachableItems = fractureResult.islandItems(islandId);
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
   * preserving recursive DFS branch order, parent/back-edge checks, and per-island entry semantics
   * across fractured conduction areas.
   */
  static boolean isCycleFrom(
      Item startContact, Item searchItem, Set<Item> visitedItems, boolean ignoreAreas) {
    ArrayDeque<CycleFrame> stack = new ArrayDeque<>();
    Map<ConductionArea, BitSet> visitedPlaneIslands = null;

    CycleFrame startFrame = createCycleFrame(startContact, searchItem, searchItem, ignoreAreas);
    if (startFrame == null) {
      return false;
    }
    if (startFrame == CYCLE_FOUND) {
      return true;
    }
    if (startFrame.fractureInfo() != null) {
      visitedPlaneIslands = new IdentityHashMap<>();
      if (startFrame.fromIslands() != null) {
        markUnvisitedIslands(
            (ConductionArea) startContact,
            startFrame.fractureInfo(),
            startFrame.fromIslands(),
            visitedItems,
            visitedPlaneIslands);
      } else {
        BitSet allVisited = new BitSet(startFrame.fractureInfo().islandCount());
        allVisited.set(0, startFrame.fractureInfo().islandCount());
        visitedPlaneIslands.put((ConductionArea) startContact, allVisited);
      }
    }
    stack.push(startFrame);

    while (!stack.isEmpty()) {
      CycleFrame frame = stack.peek();
      if (!frame.contacts().hasNext()) {
        stack.pop();
        continue;
      }
      Item currentContact = frame.contacts().next();
      if (currentContact == frame.comeFrom()) {
        continue;
      }
      if (frame.fromIslands() != null) {
        int[] contactIslands = frame.fractureInfo().islandsFor(currentContact);
        if (contactIslands == null || !sharesAnyInt(frame.fromIslands(), contactIslands)) {
          continue;
        }
      }
      if (currentContact == searchItem) {
        return true;
      }
      PlaneFractureInfo nextFracture = ignoreAreas ? null : fracturedResultOf(currentContact);
      if (nextFracture != null) {
        if (visitedItems.contains(currentContact)) {
          continue;
        }
        CycleFrame nextFrame =
            createCycleFrame(currentContact, frame.item(), searchItem, ignoreAreas);
        if (nextFrame == CYCLE_FOUND) {
          return true;
        }
        if (nextFrame != null) {
          if (visitedPlaneIslands == null) {
            visitedPlaneIslands = new IdentityHashMap<>();
          }
          if (markUnvisitedIslands(
              (ConductionArea) currentContact,
              nextFrame.fractureInfo(),
              nextFrame.fromIslands(),
              visitedItems,
              visitedPlaneIslands)) {
            stack.push(nextFrame);
          }
        }
      } else if (visitedItems.add(currentContact)) {
        CycleFrame nextFrame =
            createCycleFrame(currentContact, frame.item(), searchItem, ignoreAreas);
        if (nextFrame == CYCLE_FOUND) {
          return true;
        }
        if (nextFrame != null) {
          stack.push(nextFrame);
        }
      }
    }
    return false;
  }

  private static final CycleFrame CYCLE_FOUND = new CycleFrame(null, null, null, null, null);

  private static CycleFrame createCycleFrame(
      Item item, Item comeFrom, Item searchItem, boolean ignoreAreas) {
    if (item instanceof ConductionArea ca) {
      if (ignoreAreas) {
        return null;
      }
      PlaneFractureInfo fractureResult = fracturedResultOf(ca);
      if (fractureResult != null) {
        int[] fromIslands = null;
        if (comeFrom != null) {
          int[] startIslands =
              comeFrom == searchItem ? fractureResult.endIslands(comeFrom, true) : null;
          if (startIslands != null) {
            if (sharesAnyInt(startIslands, fractureResult.endIslands(comeFrom, false))) {
              return CYCLE_FOUND;
            }
            fromIslands = startIslands;
          } else {
            int[] islands = fractureResult.islandsFor(comeFrom);
            if (islands == null && fractureResult.hasTraceEndIslands(comeFrom)) {
              // a trace whose ends touch no fill of this area
              return null;
            }
            fromIslands = islands;
          }
        }
        Collection<Item> contactList = ca.normalContactsForWalk();
        if (contactList == null || contactList.isEmpty()) {
          return null;
        }
        return new CycleFrame(ca, comeFrom, contactList.iterator(), fractureResult, fromIslands);
      }
    }
    Collection<Item> contactList = item.normalContactsForWalk();
    if (contactList == null || contactList.isEmpty()) {
      return null;
    }
    return new CycleFrame(item, comeFrom, contactList.iterator(), null, null);
  }

  private static boolean markUnvisitedIslands(
      ConductionArea ca,
      PlaneFractureInfo fractureInfo,
      int[] fromIslands,
      Set<Item> visitedItems,
      Map<ConductionArea, BitSet> visitedPlaneIslands) {
    if (fromIslands == null) {
      return visitedItems.add(ca);
    }
    BitSet visited =
        visitedPlaneIslands.computeIfAbsent(ca, k -> new BitSet(fractureInfo.islandCount()));
    boolean anyNew = false;
    for (int islandId : fromIslands) {
      if (!visited.get(islandId)) {
        visited.set(islandId);
        anyNew = true;
      }
    }
    return anyNew;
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
