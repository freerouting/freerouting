package app.freerouting.board.signalintegrity.query;

import app.freerouting.board.signalintegrity.model.BoardCoordSpace;
import app.freerouting.board.signalintegrity.model.ItemKind;
import app.freerouting.board.signalintegrity.model.LayerStackup;
import app.freerouting.board.signalintegrity.model.SpanRecord;
import java.util.List;

/**
 * Standalone, Freerouting-type-free Tier 0 read-only query view over a routed PCB.
 *
 * <p>Implementations wrapping live mutable board structures must be read-only or strictly
 * thread-confined. Query methods fill caller-owned {@code out} buffers to avoid hot-loop allocation
 * churn.
 */
public interface BoardPhysicsView {

  /** Returns the board coordinate space and unit conversion metadata. */
  BoardCoordSpace coordSpace();

  /** Returns the ordered layer structure and optional physical stackup metadata. */
  LayerStackup stackup();

  /** Returns the neutral net-grouping hook (e.g., differential pairs). */
  NetGroupingPort netGroups();

  /**
   * Returns the required minimum clearance in board units between two clearance classes on {@code
   * layer}.
   */
  int clearanceBetween(int classA, int classB, int layer);

  /**
   * Collects same-layer items intersecting {@code [minX, maxX] x [minY, maxY]} on {@code layer}.
   *
   * <p>When {@code ignoreNetNo > 0}, items belonging solely to that net may be skipped.
   */
  void querySameLayer(
      long minX, long minY, long maxX, long maxY, int layer, int ignoreNetNo, List<SpanRecord> out);

  /**
   * Collects items whose layer span overlaps {@code [minLayer, maxLayer]} and whose 2D bounds
   * intersect {@code [minX, maxX] x [minY, maxY]} (for vertical/broadside coupling and return-path
   * projections).
   */
  void queryVerticalWindow(
      long minX, long minY, long maxX, long maxY, int minLayer, int maxLayer, List<SpanRecord> out);

  /**
   * Collects drilled items ({@link ItemKind#VIA}, {@link ItemKind#PIN}) whose {@code [firstLayer,
   * lastLayer]} span overlaps {@code [minLayer, maxLayer]} within {@code [minX, maxX] x [minY,
   * maxY]}.
   */
  void querySpanOverlaps(
      long minX, long minY, long maxX, long maxY, int minLayer, int maxLayer, List<SpanRecord> out);

  /**
   * Conservatively probes whether {@code (boardX, boardY)} lies over raw {@code ConductionArea}
   * copper, inside a hole/cutout, or within {@code edgeMarginUnits} of a boundary on {@code
   * targetLayer}.
   */
  PourContainment probePour(double boardX, double boardY, int targetLayer, double edgeMarginUnits);
}
