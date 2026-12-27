package app.freerouting.settings.sources;

import app.freerouting.autoroute.BoardUpdateStrategy;
import app.freerouting.autoroute.ItemSelectionStrategy;
import app.freerouting.settings.OptimizerPatience;
import app.freerouting.settings.OptimizerScoringVersion;
import app.freerouting.settings.RouterScoringVersion;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.SettingsSource;

/**
 * Provides hardcoded default values for all router settings. This has the lowest priority and
 * serves as the base for all other settings.
 *
 * <p>All {@code DEFAULT_*} constants are the single authoritative source of truth for every scoring
 * weight. Reference these constants instead of repeating magic numbers throughout the codebase or
 * in tests.
 */
public class DefaultSettings implements SettingsSource {

  // -----------------------------------------------------------------------
  // Scoring weight defaults
  // -----------------------------------------------------------------------

  /**
   * Penalty subtracted from the board score for each unrouted connection. This is intentionally the
   * largest penalty so that routing completion always dominates trace-length and via-count
   * considerations.
   */
  public static final float DEFAULT_UNROUTED_NET_PENALTY = 5_000_000.0F;

  /**
   * Penalty subtracted from the board score for each clearance (DRC) violation. Set relative to the
   * unrouted penalty to allow a balance where completing all nets with a few violations can be
   * preferred over leaving nets unrouted.
   */
  public static final float DEFAULT_CLEARANCE_VIOLATION_PENALTY = 1_000_000.0F;

  /**
   * Penalty per bend (direction-change corner) in any trace. Kept small so that bend reduction is a
   * tie-breaker after completion and clearance quality, not a primary objective.
   */
  public static final float DEFAULT_BEND_PENALTY = 10.0F;

  /**
   * Cost per via placed on a regular (non-plane) net. Via costs drive the autorouter's layer-change
   * decisions during maze search; they also appear in the board score as an absolute cost term.
   */
  public static final int DEFAULT_VIA_COSTS = 50;

  /**
   * Reduced via cost for vias that connect to a copper pour / power plane. Lower than {@link
   * #DEFAULT_VIA_COSTS} to encourage short stubs into the plane rather than long surface traces.
   */
  public static final int DEFAULT_PLANE_VIA_COSTS = 5;

  /**
   * Base ripup cost used at the start of each ripup-and-reroute pass. This is multiplied by the
   * pass number inside {@code BatchAutorouter}, so later passes are progressively more willing to
   * rip up existing traces. Note: this is a routing-control parameter; it does not appear in the
   * board score formula.
   */
  public static final int DEFAULT_START_RIPUP_COSTS = 100;

  /**
   * Cost multiplier per millimetre of trace routed in the preferred direction on a given layer. A
   * value of {@code 1.0} means "1 cost unit per mm". Board-specific geometry adjustment is applied
   * on top in {@link app.freerouting.settings.RouterSettings#applyBoardSpecificOptimizations}.
   */
  public static final double DEFAULT_PREFERRED_DIRECTION_TRACE_COST = 1.0;

  /**
   * Cost multiplier per millimetre of trace routed against the preferred direction. Set to the same
   * value as {@link #DEFAULT_PREFERRED_DIRECTION_TRACE_COST} here; {@code
   * applyBoardSpecificOptimizations} adds a board-aspect-ratio penalty on top so cross-direction
   * routing is naturally more expensive on rectangular boards.
   */
  public static final double DEFAULT_UNDESIRED_DIRECTION_TRACE_COST = 1.0;

  /**
   * Default copper-to-board-edge clearance in micrometres (0.25 mm / 250 um, standard PCB
   * manufacturing capability).
   */
  public static final double DEFAULT_COPPER_TO_EDGE_CLEARANCE_UM = 250.0;

  /** Default drill-hole-to-copper clearance in micrometres. Zero preserves legacy DSN behaviour. */
  public static final double DEFAULT_HOLE_CLEARANCE_UM = 0.0;

  /**
   * Default hole-to-hole minimum in micrometres: KiCad's (BOARD_DESIGN_SETTINGS m_HoleToHoleMin).
   */
  public static final double DEFAULT_HOLE_TO_HOLE_UM = 250.0;

  /**
   * Default clearance violation shortfall tolerance in micrometres (1.0 um / 0.001 mm). Absorbs
   * imperial-to-metric conversion drift and corner polygonal discretization noise.
   */
  public static final double DEFAULT_CLEARANCE_TOLERANCE_UM = 1.0;

  /**
   * Default trace neck width in micrometres (0 um / disabled by default). When configured, failed
   * or insertion-error connections that cannot enter fine-pitch pads at net-class width are retried
   * at this neck width. Zero disables width necking.
   */
  public static final double DEFAULT_NECK_WIDTH_UM = 0.0;

  /**
   * Default number of passes without improvement before the necked retry starts: a connection that
   * fails at its class width earlier is usually congestion that the next pass resolves.
   */
  public static final int DEFAULT_NECK_STAGNATION_PASSES = 3;

  /** Default minimum amplitude for trace length tuning meanders in millimeters. */
  public static final double DEFAULT_MEANDER_MIN_AMPLITUDE_MM = 0.2;

  /** Default maximum amplitude for trace length tuning meanders in millimeters. */
  public static final double DEFAULT_MEANDER_MAX_AMPLITUDE_MM = 1.0;

  /** Default spacing between parallel meander traces in millimeters. */
  public static final double DEFAULT_MEANDER_SPACING_MM = 0.6;

  /** Default corner style for meander turns (FILLET or CHAMFER). */
  public static final String DEFAULT_MEANDER_CORNER_STYLE = "FILLET";

  /** Default corner radius percentage for meander turns (0 to 100). */
  public static final double DEFAULT_MEANDER_RADIUS_PERCENTAGE = 80.0;

  /** Default single sided constraint for meanders. */
  public static final boolean DEFAULT_MEANDER_SINGLE_SIDED = false;

  /** Current default router score formula. */
  public static final RouterScoringVersion DEFAULT_ROUTER_SCORING_VERSION =
      RouterScoringVersion.V2_CONTINUOUS;

  /** Current default optimizer score formula. */
  public static final OptimizerScoringVersion DEFAULT_OPTIMIZER_SCORING_VERSION =
      OptimizerScoringVersion.V2_LOWER_BOUND;

  /** Current default optimizer patience preset. */
  public static final OptimizerPatience DEFAULT_OPTIMIZER_PATIENCE = OptimizerPatience.BALANCED;

  public static final float DEFAULT_ROUTER_UNROUTED_CONNECTION_WEIGHT = 1000.0F;

  public static final String DEFAULT_FALLBACK_STRATEGIES =
      "direct-first,fanout-retry,short-escape,open-escape,no-fanout,continue-auto-neck";
  public static final String DEFAULT_EXPLORE_FALLBACK_STRATEGIES = "short-escape,open-escape";
  public static final double DEFAULT_SMD_NET_VIA_COST_FACTOR = 0.1;

  /** Split between first-half and second-half unrouted weights. Default 0.5. */
  public static final float DEFAULT_ROUTER_UNROUTED_FREE_FRACTION = 0.5F;

  /**
   * Penalty for having the first half of connections still open. Half of {@link
   * #DEFAULT_ROUTER_UNROUTED_SECOND_HALF_WEIGHT} so early progress still moves the score, but less
   * than finishing the remaining nets. Together with the second-half weight this sums to 1000.
   */
  public static final float DEFAULT_ROUTER_UNROUTED_FIRST_HALF_WEIGHT = 1000.0F / 3.0F;

  /**
   * Penalty for having the last half of connections still open. Twice the first-half weight so a
   * fully open board scores 0 and a half-done board scores about 333.
   */
  public static final float DEFAULT_ROUTER_UNROUTED_SECOND_HALF_WEIGHT = 2000.0F / 3.0F;

  public static final float DEFAULT_ROUTER_CLEARANCE_COUNT_WEIGHT = 25.0F;
  public static final float DEFAULT_ROUTER_CLEARANCE_DEPTH_WEIGHT = 300.0F;
  public static final float DEFAULT_ROUTER_CLEARANCE_DEPTH_SCALE_UM = 1000.0F;
  public static final float DEFAULT_OPTIMIZER_EXCESS_LENGTH_WEIGHT = 1000.0F;
  public static final float DEFAULT_OPTIMIZER_EXCESS_VIA_WEIGHT = 2000.0F;
  public static final float DEFAULT_OPTIMIZER_EXCESS_BEND_WEIGHT = 500.0F;
  public static final float DEFAULT_OPTIMIZER_LENGTH_FLOOR = 1.0F;
  public static final float DEFAULT_OPTIMIZER_DIFFICULTY_SCALE_FLOOR = 1.0F;

  /**
   * Relative optimizer-pass improvement percentage below which {@code BatchOptimizer} stops. The
   * comparison is {@code (scoreAfter - scoreBefore) / scoreBefore * 100}, expressed directly as an
   * actual percentage (e.g. 2.5 = 2.5%). Default is 2.5 (2.5%), providing optimal balance between
   * via elimination and runtime.
   */
  public static final float DEFAULT_OPTIMIZER_IMPROVEMENT_THRESHOLD = 2.5F;

  /**
   * Default consecutive passes without score improvement before the autorouter stops. {@code 0} or
   * negative disables stagnation detection and allows routing to proceed up to {@code max_passes}.
   */
  public static final int DEFAULT_STAGNATION_PASS_LIMIT = 10;

  /** Default policy for placing rule-defined blind vias on 3+ layer boards. */
  public static final boolean DEFAULT_BLIND_VIAS_ALLOWED = true;

  /** Default policy for auto-synthesizing blind vias when a board defines none. */
  public static final boolean DEFAULT_AUTO_GENERATE_BLIND_VIAS = false;

  /**
   * Default cost assigned to blind vias (between via_costs and buried_via_costs to reflect
   * depth-controlled single-side drilling).
   */
  public static final int DEFAULT_BLIND_VIA_COSTS = 65;

  /** Default policy for placing rule-defined buried vias on 4+ layer boards. */
  public static final boolean DEFAULT_BURIED_VIAS_ALLOWED = true;

  /** Default policy for auto-synthesizing buried vias when a board defines none. */
  public static final boolean DEFAULT_AUTO_GENERATE_BURIED_VIAS = false;

  /**
   * Default cost assigned to buried vias (higher than via_costs to reflect sequential lamination).
   */
  public static final int DEFAULT_BURIED_VIA_COSTS = 75;

  /** Default policy for placing rule-defined HDI microvias on 3+ layer boards. */
  public static final boolean DEFAULT_MICROVIAS_ALLOWED = true;

  /** Default policy for auto-synthesizing microvias when a board defines none. */
  public static final boolean DEFAULT_AUTO_GENERATE_MICROVIAS = false;

  /** Default policy for coaxially stacking adjacent-layer same-net microvias. */
  public static final boolean DEFAULT_STACKED_MICROVIAS_ALLOWED = false;

  /** Default pad diameter in micrometres for synthesized microvias. */
  public static final double DEFAULT_MICROVIA_DIAMETER_UM = 200.0;

  /** Default drill diameter in micrometres for synthesized microvias. */
  public static final double DEFAULT_MICROVIA_DRILL_UM = 100.0;

  /** Default cost assigned to HDI microvias (between via_costs and blind_via_costs). */
  public static final int DEFAULT_MICROVIA_COSTS = 55;

  private static final int PRIORITY = 0;

  @Override
  public RouterSettings getSettings() {
    // Create a RouterSettings object with all default values.
    // Layer-count-dependent arrays (layers,
    // preferredDirectionTraceCost, undesiredDirectionTraceCost) are intentionally left null
    // here. Their actual sizes must come from the board file (via DsnFileSettings) and are
    // finalised by RouterSettings.applyBoardSpecificOptimizations() once the board is loaded.
    // Hardcoding a size-2 default causes incorrect behaviour for any board that is not a
    // 2-layer design.
    RouterSettings settings = new RouterSettings();

    settings.autorouter.enabled = true;
    settings.autorouter.algorithm = RouterSettings.ALGORITHM_CURRENT;
    settings.jobTimeoutString = "12:00:00";
    settings.autorouter.maxPasses = 0;
    settings.autorouter.stagnationPassLimit = DEFAULT_STAGNATION_PASS_LIMIT;
    settings.autorouter.maxItems = Integer.MAX_VALUE;
    settings.tracePullTightAccuracy = 500;
    settings.viasAllowed = true;
    settings.automaticNeckdown = true;
    settings.autorouter.saveIntermediateStages = false;
    settings.autorouter.ignoreNetClasses = new String[0];
    settings.autorouter.startNecked = true;
    settings.autorouter.fallbackStrategies = DEFAULT_FALLBACK_STRATEGIES;
    settings.autorouter.exploreFallbackStrategies = DEFAULT_EXPLORE_FALLBACK_STRATEGIES;
    settings.autorouter.smdNetViaCostFactor = DEFAULT_SMD_NET_VIA_COST_FACTOR;
    settings.autorouter.residualRepairMaxOpen = 4;
    settings.autorouter.explorePatience = 0;
    settings.autorouter.fanoutViaPadGap = 0.0;
    settings.autorouter.ballEscapeOrder = "auto";
    settings.autorouter.exitStubs = true;
    settings.autorouter.blindViasAllowed = DEFAULT_BLIND_VIAS_ALLOWED;
    settings.autorouter.autoGenerateBlindVias = DEFAULT_AUTO_GENERATE_BLIND_VIAS;
    settings.autorouter.buriedViasAllowed = DEFAULT_BURIED_VIAS_ALLOWED;
    settings.autorouter.autoGenerateBuriedVias = DEFAULT_AUTO_GENERATE_BURIED_VIAS;
    settings.autorouter.microviasAllowed = DEFAULT_MICROVIAS_ALLOWED;
    settings.autorouter.autoGenerateMicrovias = DEFAULT_AUTO_GENERATE_MICROVIAS;
    settings.autorouter.stackedMicroviasAllowed = DEFAULT_STACKED_MICROVIAS_ALLOWED;
    settings.autorouter.microviaDiameterUm = DEFAULT_MICROVIA_DIAMETER_UM;
    settings.autorouter.microviaDrillUm = DEFAULT_MICROVIA_DRILL_UM;
    settings.maxThreads = null;
    settings.autorouter.maxThreads = null;
    settings.copperToEdgeClearanceUm = DEFAULT_COPPER_TO_EDGE_CLEARANCE_UM;
    settings.holeClearanceUm = DEFAULT_HOLE_CLEARANCE_UM;
    settings.holeToHoleUm = DEFAULT_HOLE_TO_HOLE_UM;
    settings.clearanceToleranceUm = DEFAULT_CLEARANCE_TOLERANCE_UM;
    settings.meanderMinAmplitudeMm = DEFAULT_MEANDER_MIN_AMPLITUDE_MM;
    settings.meanderMaxAmplitudeMm = DEFAULT_MEANDER_MAX_AMPLITUDE_MM;
    settings.meanderSpacingMm = DEFAULT_MEANDER_SPACING_MM;
    settings.meanderCornerStyle = DEFAULT_MEANDER_CORNER_STYLE;
    settings.meanderRadiusPercentage = DEFAULT_MEANDER_RADIUS_PERCENTAGE;
    settings.meanderSingleSided = DEFAULT_MEANDER_SINGLE_SIDED;
    settings.planeNets = new String[0];
    settings.planeAsObstacle = false;
    settings.neckWidthUm = DEFAULT_NECK_WIDTH_UM;
    settings.neckStagnationPasses = DEFAULT_NECK_STAGNATION_PASSES;
    settings.exactCopper = true;
    settings.strictDrc = false;
    settings.fixKicadFootprints = false;

    // layers is left null intentionally –
    // they will be populated by DsnFileSettings (from the DSN layer count) and then
    // overwritten with board-geometry-aware values by applyBoardSpecificOptimizations().

    // Fanout pre-pass defaults
    settings.fanout.enabled = true;
    settings.fanout.maxPasses = 20;
    settings.fanout.maxMillisecondsPerPin = 10000L;
    settings.fanout.ripupAllowed = true;
    settings.fanout.minEscapeLengthMm = 2.5;
    settings.fanout.maxEscapeLengthMm = 4.5;
    settings.fanout.startViaDiameterMm = 0.250;
    settings.fanout.endViaDiameterMm = 0.250;
    settings.fanout.pinSortingOrder = "outer_first";
    settings.fanout.maxItems = Integer.MAX_VALUE;
    settings.fanout.fallbackToBoardVias = true;
    settings.fanout.retryWithoutEscapeWindow = false;
    settings.fanout.strategy = "eager";
    settings.fanout.twoLayerBga = "no_fanout";
    settings.fanout.bgaEscapeEnabled = true;
    settings.fanout.bgaEscapeMinPins = 9;

    // Optimizer defaults
    settings.optimizer.enabled = true;
    settings.optimizer.algorithm = "freerouting-optimizer";
    settings.optimizer.maxPasses = 100;
    settings.optimizer.maxItems = Integer.MAX_VALUE;
    settings.optimizer.maxThreads = null;
    settings.optimizer.optimizationImprovementThreshold = null;
    settings.optimizer.boardUpdateStrategy = BoardUpdateStrategy.GLOBAL_OPTIMAL;
    settings.optimizer.itemSelectionStrategy = ItemSelectionStrategy.SEQUENTIAL;
    settings.optimizer.additionalRipupCostFactorAtStart = 10;
    settings.optimizer.keepIncreasedRipupCosts = false;
    settings.optimizer.viaNudgeEnabled = false;
    settings.optimizer.stepSlideEnabled = true;
    settings.optimizer.traceRipupCostFactor = 0.6f;
    settings.optimizer.maxAutoroutePasses = 6;
    settings.optimizer.enablePreflightGuards = true;
    settings.optimizer.patience = DEFAULT_OPTIMIZER_PATIENCE;
    settings.optimizer.maxConsecutiveFailures = null;
    settings.optimizer.maxConsecutiveFailuresPass1 = null;

    // Scalar trace-cost defaults (layer-specific arrays are omitted for the same reason as
    // the layer arrays above – their sizes depend on the board).
    settings.scoring.defaultPreferredDirectionTraceCost = DEFAULT_PREFERRED_DIRECTION_TRACE_COST;
    settings.scoring.defaultUndesiredDirectionTraceCost = DEFAULT_UNDESIRED_DIRECTION_TRACE_COST;

    settings.scoring.viaCosts = DEFAULT_VIA_COSTS;
    settings.scoring.planeViaCosts = DEFAULT_PLANE_VIA_COSTS;
    settings.scoring.blindViaCosts = DEFAULT_BLIND_VIA_COSTS;
    settings.scoring.buriedViaCosts = DEFAULT_BURIED_VIA_COSTS;
    settings.scoring.microviaCosts = DEFAULT_MICROVIA_COSTS;
    settings.scoring.startRipupCosts = DEFAULT_START_RIPUP_COSTS;
    settings.scoring.unroutedNetPenalty = DEFAULT_UNROUTED_NET_PENALTY;
    settings.scoring.clearanceViolationPenalty = DEFAULT_CLEARANCE_VIOLATION_PENALTY;
    settings.scoring.bendPenalty = DEFAULT_BEND_PENALTY;
    settings.scoring.defaultBendCost = 0.0;

    settings.routerScoring.version = DEFAULT_ROUTER_SCORING_VERSION;
    settings.routerScoring.unroutedConnectionWeight = DEFAULT_ROUTER_UNROUTED_CONNECTION_WEIGHT;
    settings.routerScoring.unroutedFreeFraction = DEFAULT_ROUTER_UNROUTED_FREE_FRACTION;
    settings.routerScoring.unroutedFirstHalfWeight = DEFAULT_ROUTER_UNROUTED_FIRST_HALF_WEIGHT;
    settings.routerScoring.unroutedSecondHalfWeight = DEFAULT_ROUTER_UNROUTED_SECOND_HALF_WEIGHT;
    settings.routerScoring.clearanceViolationCountWeight = DEFAULT_ROUTER_CLEARANCE_COUNT_WEIGHT;
    settings.routerScoring.clearanceViolationDepthWeight = DEFAULT_ROUTER_CLEARANCE_DEPTH_WEIGHT;
    settings.routerScoring.clearanceViolationDepthScale = DEFAULT_ROUTER_CLEARANCE_DEPTH_SCALE_UM;

    settings.optimizerScoring.version = DEFAULT_OPTIMIZER_SCORING_VERSION;
    settings.optimizerScoring.excessWireLengthWeight = DEFAULT_OPTIMIZER_EXCESS_LENGTH_WEIGHT;
    settings.optimizerScoring.excessViaWeight = DEFAULT_OPTIMIZER_EXCESS_VIA_WEIGHT;
    settings.optimizerScoring.excessBendWeight = DEFAULT_OPTIMIZER_EXCESS_BEND_WEIGHT;
    settings.optimizerScoring.lengthFloor = DEFAULT_OPTIMIZER_LENGTH_FLOOR;
    settings.optimizerScoring.difficultyScaleFloor = DEFAULT_OPTIMIZER_DIFFICULTY_SCALE_FLOOR;

    return settings;
  }

  @Override
  public String getSourceName() {
    return "Default Settings";
  }

  @Override
  public int getPriority() {
    return PRIORITY;
  }
}
