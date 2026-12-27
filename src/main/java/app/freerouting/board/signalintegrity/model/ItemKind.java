package app.freerouting.board.signalintegrity.model;

/**
 * Exhaustive classification of Freerouting board {@code Item} subtypes exposed by Tier 0.
 *
 * <p>Includes concrete {@code ObstacleArea} instances alongside its four specialized subclasses and
 * explicitly separates {@link #BOARD_OUTLINE} from non-copper {@link #COMPONENT_OUTLINE}.
 */
public enum ItemKind {
  /** {@code PolylineTrace} conductor segment on a single layer. */
  TRACE,
  /** {@code Via} vertical interconnect spanning {@code [firstLayer, lastLayer]}. */
  VIA,
  /** {@code Pin} component pad (SMD single-layer or through-hole multi-layer). */
  PIN,
  /** {@code ConductionArea} raw copper pour (no implicit electrical contiguity assumption). */
  CONDUCTION_AREA,
  /** Concrete base {@code ObstacleArea} keepout region. */
  KEEPOUT,
  /** {@code ComponentObstacleArea} keepout region. */
  COMPONENT_KEEPOUT,
  /** {@code ViaObstacleArea} keepout region. */
  VIA_KEEPOUT,
  /** {@code WireObstacleArea} keepout region. */
  WIRE_KEEPOUT,
  /** {@code BoardOutline} edge clearance boundary. */
  BOARD_OUTLINE,
  /** {@code ComponentOutline} non-copper mechanical envelope. */
  COMPONENT_OUTLINE
}
