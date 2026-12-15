package app.freerouting.board.model.items;

import java.util.List;

/**
 * Read-only view of a fractured {@link ConductionArea}'s island partition, decoupling board
 * connectivity traversal from {@code app.freerouting.autoroute.plane.FastPlaneConnectivityGrid}.
 */
public interface PlaneFractureInfo {

  /** Returns {@code true} if the conduction area is split into multiple disconnected islands. */
  boolean isFractured();

  /** Returns the total number of distinct islands in this partition. */
  int islandCount();

  /** Returns the items belonging to {@code islandId}, or {@code null} if none. */
  List<Item> islandItems(int islandId);

  /**
   * Returns the sorted island IDs that {@code item} belongs to, or {@code null} if the item is not
   * present in any island.
   */
  int[] islandsFor(Item item);

  /**
   * Returns the island IDs that one end of {@code trace} touches, or {@code null} if the trace is
   * not tracked in the trace-end map.
   */
  int[] endIslands(Item trace, boolean first);

  /** Returns {@code true} if {@code item} has an entry in the trace-end island map. */
  boolean hasTraceEndIslands(Item item);
}
