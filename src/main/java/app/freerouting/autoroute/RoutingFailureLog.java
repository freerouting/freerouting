package app.freerouting.autoroute;

import app.freerouting.board.model.items.Item;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe logbook for tracking routing failures per item and per net. Helps detect when the
 * router is stuck attempting the same impossible connection repeatedly and provides structured
 * failure diagnostics for unrouted connection reporting.
 */
public class RoutingFailureLog implements Serializable {

  private static final long serialVersionUID = -4829213133217926883L;

  /** Map of item ID to failure information. */
  private ConcurrentHashMap<Integer, ItemFailureInfo> failures;

  /** Map of net name to latest failure reason. */
  private ConcurrentHashMap<String, FailureReason> netFailureReasons;

  /** Map of net name to per-type failure counts (lazily populated on failure). */
  private ConcurrentHashMap<String, EnumMap<FailureReason.FailureType, Integer>> netFailureCounts;

  /** Monotonic sequence counter for ordering item-level failure reasons within the same pass. */
  private long failureSequence;

  /** RoutingFailureLog. */
  public RoutingFailureLog() {
    this.failures = new ConcurrentHashMap<>();
    this.netFailureReasons = new ConcurrentHashMap<>();
    this.netFailureCounts = new ConcurrentHashMap<>();
    this.failureSequence = 0L;
  }

  /**
   * Records a routing failure for an item, optionally recording the net-level failure reason.
   *
   * @param item The item that failed to route
   * @param passNo The pass number when the failure occurred
   * @param state The failure state
   * @param reason The failure reason details string
   * @param failureReason The structured failure reason
   * @param netName The name of the net being routed (optional)
   */
  public void recordFailure(
      Item item,
      int passNo,
      AutorouteAttemptState state,
      String reason,
      FailureReason failureReason,
      String netName) {
    long sequence = failureReason != null ? nextFailureSequence() : 0L;
    if (item != null) {
      failures.compute(
          item.getId(),
          (key, existing) -> {
            if (existing == null) {
              existing = new ItemFailureInfo(item);
            }
            existing.recordFailure(passNo, state, reason, failureReason, sequence, netName);
            return existing;
          });
    }
    recordNetFailureInternal(netName, failureReason);
  }

  /**
   * Records a routing failure for an item without a structured failure reason.
   *
   * @param item The item that failed to route
   * @param passNo The pass number when the failure occurred
   * @param state The failure state
   * @param reason The failure reason/details
   */
  public void recordFailure(Item item, int passNo, AutorouteAttemptState state, String reason) {
    recordFailure(item, passNo, state, reason, null, null);
  }

  /**
   * Explicitly records or updates the latest failure reason and failure-type histogram for a net.
   *
   * @param netName The net name
   * @param reason The structured failure reason
   */
  public void recordNetFailure(String netName, FailureReason reason) {
    recordNetFailureInternal(netName, reason);
  }

  /**
   * Clears stale item-level diagnostic failure reasons after an item routes successfully. Preserves
   * {@link ItemFailureInfo#failureCount} so cross-pass rip-up heuristics remain unaffected.
   *
   * @param item The item that succeeded
   */
  public void recordSuccess(Item item) {
    recordSuccess(item, null);
  }

  /**
   * Clears stale item-level diagnostic failure reasons after an item routes successfully on a
   * specific net. When {@code netName} is non-null and the stored item-level failure belongs to a
   * different net (for example on multi-net/net-tie items), that other net's active failure reason
   * is preserved. Preserves {@link ItemFailureInfo#failureCount} so cross-pass rip-up heuristics
   * remain unaffected.
   *
   * @param item The item that succeeded
   * @param netName The net that succeeded (or {@code null} to clear unconditionally)
   */
  public void recordSuccess(Item item, String netName) {
    if (item == null) {
      return;
    }
    ItemFailureInfo info = failures.get(item.getId());
    if (info != null) {
      info.clearFailureReasonForNet(netName);
    }
  }

  /**
   * Returns an unmodifiable view of the latest failure reasons per net name.
   *
   * @return Unmodifiable map of net name to failure reason
   */
  public Map<String, FailureReason> getNetFailureReasons() {
    return Collections.unmodifiableMap(this.netFailureReasons);
  }

  /**
   * Returns an unmodifiable snapshot of the failure-type histogram for the given net.
   *
   * @param netName The net name
   * @return Unmodifiable map of {@link FailureReason.FailureType} to occurrence count, or an empty
   *     map if no failures were recorded for the net
   */
  public Map<FailureReason.FailureType, Integer> getNetFailureCounts(String netName) {
    if (netName == null) {
      return Map.of();
    }
    EnumMap<FailureReason.FailureType, Integer> counts = this.netFailureCounts.get(netName);
    if (counts == null) {
      return Map.of();
    }
    synchronized (counts) {
      if (counts.isEmpty()) {
        return Map.of();
      }
      return Collections.unmodifiableMap(new EnumMap<>(counts));
    }
  }

  /**
   * Returns an unmodifiable snapshot of all per-net failure-type histograms.
   *
   * @return Unmodifiable map of net name to unmodifiable failure-type count map
   */
  public Map<String, Map<FailureReason.FailureType, Integer>> getAllNetFailureCounts() {
    if (this.netFailureCounts.isEmpty()) {
      return Map.of();
    }
    Map<String, Map<FailureReason.FailureType, Integer>> snapshot = new LinkedHashMap<>();
    for (Map.Entry<String, EnumMap<FailureReason.FailureType, Integer>> entry :
        this.netFailureCounts.entrySet()) {
      EnumMap<FailureReason.FailureType, Integer> counts = entry.getValue();
      synchronized (counts) {
        if (!counts.isEmpty()) {
          snapshot.put(entry.getKey(), Collections.unmodifiableMap(new EnumMap<>(counts)));
        }
      }
    }
    return Collections.unmodifiableMap(snapshot);
  }

  /**
   * Returns the latest active structured failure reason recorded for the given item, or {@code
   * null} if none is active.
   *
   * @param item The item to check
   * @return The active structured failure reason, or {@code null}
   */
  public FailureReason getItemFailureReason(Item item) {
    if (item == null) {
      return null;
    }
    return getItemFailureReason(item.getId());
  }

  /**
   * Returns the latest active structured failure reason recorded for the given item ID, or {@code
   * null} if none is active.
   *
   * @param itemId The item ID to check
   * @return The active structured failure reason, or {@code null}
   */
  public FailureReason getItemFailureReason(int itemId) {
    ItemFailureInfo info = failures.get(itemId);
    return info != null ? info.getFailureReason() : null;
  }

  /**
   * Resolves the most recent active item-level {@link FailureReason} for an unrouted connection
   * endpoint pair ({@code fromItem}, {@code toItem}), or {@code null} if neither endpoint has an
   * active item-level reason.
   *
   * @param fromItem The first endpoint item (may be null)
   * @param toItem The second endpoint item (may be null)
   * @return The most recent active item-level failure reason, or {@code null}
   */
  public FailureReason resolveItemFailureReason(Item fromItem, Item toItem) {
    return resolveItemFailureReason(fromItem, toItem, null);
  }

  /**
   * Resolves the most recent active item-level {@link FailureReason} for an unrouted connection
   * endpoint pair ({@code fromItem}, {@code toItem}) scoped to {@code netName} when non-null, or
   * {@code null} if neither endpoint has a matching active item-level reason.
   *
   * @param fromItem The first endpoint item (may be null)
   * @param toItem The second endpoint item (may be null)
   * @param netName The net name to match against multi-net item reasons (may be null)
   * @return The most recent matching active item-level failure reason, or {@code null}
   */
  public FailureReason resolveItemFailureReason(Item fromItem, Item toItem, String netName) {
    ItemFailureInfo fromInfo = fromItem != null ? failures.get(fromItem.getId()) : null;
    ItemFailureInfo toInfo = toItem != null ? failures.get(toItem.getId()) : null;

    FailureReason fromReason = null;
    long fromPass = Long.MIN_VALUE;
    long fromSeq = Long.MIN_VALUE;
    if (fromInfo != null) {
      synchronized (fromInfo) {
        if (fromInfo.matchesNet(netName) && fromInfo.failureReason != null) {
          fromReason = fromInfo.failureReason;
          fromPass =
              fromInfo.lastFailureReasonPass > 0
                  ? fromInfo.lastFailureReasonPass
                  : fromInfo.lastAttemptPass;
          fromSeq = fromInfo.lastFailureSequence;
        }
      }
    }

    FailureReason toReason = null;
    long toPass = Long.MIN_VALUE;
    long toSeq = Long.MIN_VALUE;
    if (toInfo != null) {
      synchronized (toInfo) {
        if (toInfo.matchesNet(netName) && toInfo.failureReason != null) {
          toReason = toInfo.failureReason;
          toPass =
              toInfo.lastFailureReasonPass > 0
                  ? toInfo.lastFailureReasonPass
                  : toInfo.lastAttemptPass;
          toSeq = toInfo.lastFailureSequence;
        }
      }
    }

    if (fromReason != null && toReason != null) {
      if (toPass > fromPass || (toPass == fromPass && toSeq > fromSeq)) {
        return toReason;
      }
      return fromReason;
    }
    return fromReason != null ? fromReason : toReason;
  }

  /**
   * Resolves the most relevant {@link FailureReason} for an unrouted connection endpoint pair
   * ({@code fromItem}, {@code toItem}), checking item-level records first and falling back to the
   * net-level reason only when neither endpoint has an active item-level reason.
   *
   * @param fromItem The first endpoint item (may be null)
   * @param toItem The second endpoint item (may be null)
   * @param netName The net name for net-level scoping and fallback (may be null)
   * @return The resolved failure reason, or {@code null} if none is recorded
   */
  public FailureReason resolveConnectionFailureReason(Item fromItem, Item toItem, String netName) {
    FailureReason itemReason = resolveItemFailureReason(fromItem, toItem, netName);
    if (itemReason != null) {
      return itemReason;
    }
    return netName != null ? this.netFailureReasons.get(netName) : null;
  }

  /**
   * Gets the failure count for a specific item.
   *
   * @param item The item to check
   * @return The number of failures, or 0 if no failures recorded
   */
  public int getFailureCount(Item item) {
    if (item == null) {
      return 0;
    }
    ItemFailureInfo info = failures.get(item.getId());
    return info != null ? info.failureCount : 0;
  }

  /** Clears all failure records, net failure reasons, and histograms. */
  public void clear() {
    this.failures.clear();
    this.netFailureReasons.clear();
    this.netFailureCounts.clear();
    resetFailureSequence();
  }

  private void recordNetFailureInternal(String netName, FailureReason reason) {
    if (netName == null || reason == null) {
      return;
    }
    this.netFailureReasons.put(netName, reason);
    this.netFailureCounts.compute(
        netName,
        (key, existing) -> {
          EnumMap<FailureReason.FailureType, Integer> counts =
              existing != null ? existing : new EnumMap<>(FailureReason.FailureType.class);
          synchronized (counts) {
            counts.merge(reason.type(), 1, Integer::sum);
          }
          return counts;
        });
  }

  private synchronized long nextFailureSequence() {
    return ++this.failureSequence;
  }

  private synchronized void resetFailureSequence() {
    this.failureSequence = 0L;
  }

  private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
    in.defaultReadObject();
    if (this.failures == null) {
      this.failures = new ConcurrentHashMap<>();
    }
    if (this.netFailureReasons == null) {
      this.netFailureReasons = new ConcurrentHashMap<>();
    }
    if (this.netFailureCounts == null) {
      this.netFailureCounts = new ConcurrentHashMap<>();
    }
  }

  /** Information about routing failures for a specific item. */
  public static class ItemFailureInfo implements Serializable {
    private static final long serialVersionUID = 9173730466433633554L;

    public final Item item;
    public final int netNumber;
    public int failureCount;
    public AutorouteAttemptState lastFailureState;
    public String lastFailureReason;
    public FailureReason failureReason;
    public long lastAttemptPass;
    public long lastFailureReasonPass;
    public long lastFailureSequence;
    public String lastFailureReasonNetName;

    /** Creates failure tracking info for an item. */
    public ItemFailureInfo(Item item) {
      this.item = item;
      this.netNumber = item.netCount() > 0 ? item.getNetNumber(0) : -1;
      this.failureCount = 0;
      this.lastFailureState = null;
      this.lastFailureReason = "";
      this.failureReason = null;
      this.lastAttemptPass = 0;
      this.lastFailureReasonPass = 0L;
      this.lastFailureSequence = 0L;
      this.lastFailureReasonNetName = null;
    }

    /**
     * Records a failure for this item with structured failure reason (thread-safe).
     *
     * @param passNo The pass number
     * @param state The failure state
     * @param reason The failure reason details string
     * @param failureReason The structured failure reason
     */
    public synchronized void recordFailure(
        long passNo, AutorouteAttemptState state, String reason, FailureReason failureReason) {
      recordFailure(passNo, state, reason, failureReason, 0L, null);
    }

    synchronized void recordFailure(
        long passNo,
        AutorouteAttemptState state,
        String reason,
        FailureReason failureReason,
        long sequence,
        String netName) {
      this.failureCount++;
      this.lastAttemptPass = passNo;
      this.lastFailureState = state;
      this.lastFailureReason = reason != null ? reason : "";
      if (failureReason != null) {
        this.failureReason = failureReason;
        this.lastFailureReasonPass = passNo;
        this.lastFailureSequence = sequence;
        this.lastFailureReasonNetName = netName;
      }
    }

    /**
     * Records a failure for this item (thread-safe).
     *
     * @param passNo The pass number
     * @param state The failure state
     * @param reason The failure reason
     */
    public synchronized void recordFailure(
        long passNo, AutorouteAttemptState state, String reason) {
      recordFailure(passNo, state, reason, null, 0L, null);
    }

    /**
     * Clears stale diagnostic failure details after a successful route while preserving {@code
     * failureCount} for cross-pass rip-up heuristics.
     */
    public synchronized void clearFailureReason() {
      clearFailureReasonForNet(null);
    }

    /**
     * Clears stale diagnostic failure details when {@code netName} is {@code null} or matches the
     * net that recorded the active {@code failureReason}.
     */
    synchronized void clearFailureReasonForNet(String netName) {
      if (netName != null
          && this.lastFailureReasonNetName != null
          && !this.lastFailureReasonNetName.equals(netName)) {
        return;
      }
      this.failureReason = null;
      this.lastFailureState = null;
      this.lastFailureReason = "";
      this.lastFailureReasonPass = 0L;
      this.lastFailureSequence = 0L;
      this.lastFailureReasonNetName = null;
    }

    boolean matchesNet(String netName) {
      return netName == null
          || this.lastFailureReasonNetName == null
          || this.lastFailureReasonNetName.equals(netName);
    }

    /** Returns the active structured failure reason (thread-safe). */
    public synchronized FailureReason getFailureReason() {
      return this.failureReason;
    }

    @Override
    public String toString() {
      return item.getClass().getSimpleName()
          + " (net #"
          + netNumber
          + ", "
          + failureCount
          + " failures)";
    }
  }
}
