package app.freerouting.board.signalintegrity.query;

/**
 * Neutral, semantics-free hook for externally supplied net groupings (such as differential pairs).
 *
 * <p>Decouples Tier 0 and downstream physics rules from any specific detector implementation or
 * net-name heuristic.
 */
public interface NetGroupingPort {

  /** No-op grouping port treating every net independently. */
  NetGroupingPort NONE =
      new NetGroupingPort() {
        @Override
        public int groupIdForNet(int netNo) {
          return -1;
        }

        @Override
        public boolean areGrouped(int netA, int netB) {
          return false;
        }
      };

  /** Returns an opaque positive group identifier for {@code netNo}, or {@code -1} if ungrouped. */
  int groupIdForNet(int netNo);

  /** Returns {@code true} when two distinct nets belong to the same externally supplied group. */
  boolean areGrouped(int netA, int netB);
}
