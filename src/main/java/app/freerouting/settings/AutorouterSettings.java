package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serializable;

/**
 * Execution knobs for the batch autorouter stage (fanout and optimizer stay in their own objects).
 * All fields are nullable so {@code SettingsMerger} can tell "this source sets the field" from
 * "this source has no opinion".
 */
@Schema(name = "AutorouterSettings", description = "Execution settings for the autorouter stage")
public class AutorouterSettings implements Serializable, Cloneable {

  /** Whether the autorouter stage runs after fanout. */
  @SerializedName("enabled")
  @Schema(description = "Whether the autorouter stage runs after fanout")
  public Boolean enabled;

  /** Algorithm identifier (for example {@link RouterSettings#ALGORITHM_CURRENT}). */
  @SerializedName("algorithm")
  @Schema(description = "Algorithm identifier (e.g. 'freerouting-router')")
  public String algorithm;

  /** Maximum autorouter passes. {@code 0} means no limit. */
  @SerializedName("max_passes")
  @Schema(description = "Maximum autorouter passes (0 means unlimited)")
  public Integer maxPasses;

  /**
   * Number of consecutive passes without score improvement before the autorouter stops. {@code 0}
   * or negative disables stagnation detection and allows routing to proceed up to {@code
   * max_passes}.
   */
  @SerializedName("stagnation_pass_limit")
  @Schema(
      description =
          "Consecutive passes without score improvement before stopping"
              + " (0 disables stagnation stop)")
  public Integer stagnationPassLimit;

  /** Maximum items attempted in the autorouter stage. */
  @SerializedName("max_items")
  @Schema(description = "Maximum items attempted in the autorouter stage")
  public Integer maxItems;

  /**
   * Kept for the canonical CLI {@code --router.autorouter.max_threads}. The autorouter pass does
   * not read it. The optimizer pool uses {@code router.optimizer.max_threads}.
   */
  @SerializedName("max_threads")
  @Schema(description = "Maximum worker threads for the autorouter stage")
  public Integer maxThreads;

  /** Net class names the autorouter should skip. */
  @SerializedName("ignore_net_classes")
  @Schema(
      description = "Array of exact net class names to skip/ignore during autorouting",
      example = "[\"kicad_default\"]")
  public String[] ignoreNetClasses;

  /**
   * Net classes routed first: in every pass their connections are routed right after the plane pads
   * and before the other signal nets, which may not rip them up. Names resolve as for {@code
   * ignore_net_classes}.
   */
  @SerializedName("priority_net_classes")
  @Schema(
      description = "Net classes routed first in every pass; other signal nets may not rip them up",
      example = "[\"ETH_DIFF\", \"ANALOG\"]")
  public String[] priorityNetClasses;

  /** Via costs of the nets of priority_net_classes; unset: the via costs of every other net. */
  @SerializedName("priority_via_costs")
  @Schema(description = "Via costs of the nets of priority_net_classes (unset: via_costs)")
  public Integer priorityViaCosts;

  /**
   * Erik Gavriluk (freerouting.net): whether nets that required necking on earlier connections
   * route at the neck width directly on later connections (skipping redundant class-width
   * searches).
   */
  @SerializedName("start_necked")
  @Schema(description = "Whether nets requiring necking route at neck width directly")
  public Boolean startNecked;

  /**
   * Erik Gavriluk (freerouting.net): comma-separated routing fallback strategies, tried in order
   * when the pass loop gives up with unrouted connections or new clearance violations.
   */
  @SerializedName("fallback_strategies")
  @Schema(description = "Comma-separated routing fallback strategies")
  public String fallbackStrategies;

  /** Erik Gavriluk (freerouting.net): fallback alternatives an exploration round runs. */
  @SerializedName("explore_fallback_strategies")
  @Schema(description = "Fallback alternatives an exploration round runs")
  public String exploreFallbackStrategies;

  /**
   * Erik Gavriluk (freerouting.net): exploration attempts after the opening fallback. {@code 0}
   * disables them. Later tries of a kind raise via costs and widen the ripped neighbourhood.
   * Attempts are not cut short by elapsed time.
   */
  @SerializedName("explore_patience")
  @Schema(description = "Exploration attempts in a row without improvement before stopping")
  public Integer explorePatience;

  /**
   * Erik Gavriluk (freerouting.net): factor applied to the via cost of nets whose pins are all SMD.
   */
  @SerializedName("smd_net_via_cost_factor")
  @Schema(description = "Via cost factor for pure SMD nets")
  public Double smdNetViaCostFactor;

  /**
   * Erik Gavriluk (freerouting.net): a board with at most this many open connections is continued
   * from its best routing before the other fallback attempts. {@code 0} disables that continuation.
   */
  @SerializedName("residual_repair_max_open")
  @Schema(description = "Open connections at which the best board is continued before alternatives")
  public Integer residualRepairMaxOpen;

  /**
   * Erik Gavriluk (freerouting.net): extra seed mixed into the autorouter item order. Null keeps
   * the pass loop's own order.
   */
  @SerializedName("item_order_seed")
  @Schema(description = "Extra seed for the autorouter item order")
  public Integer itemOrderSeed;

  /**
   * Every SMD pad of a net with a plane on a power layer is left out of the fanout and dropped into
   * its plane by the autorouter, which routes it to the plane first: each pad gets a via of its own
   * next to it instead of being joined to the nearest pad or via of the net.
   */
  @SerializedName("plane_as_priority")
  @Schema(description = "Plane pads skip the fanout; each drops into its plane through its own via")
  public Boolean planeAsPriority;

  /**
   * With plane_as_priority, a plane pad may share the via of a pad of its net already in the plane
   * when the two pads are at most this far apart edge to edge (no via fits between them). Unset:
   * 500 µm.
   */
  @SerializedName("plane_share_gap_um")
  @Schema(description = "Plane pads closer than this (edge to edge, µm) may share one via")
  public Double planeShareGapUm;

  /** Erik Gavriluk (freerouting.net): allows vias directly in SMD component pads of their net. */
  @SerializedName("via_in_pad")
  @Schema(description = "Allows vias directly in SMD component pads of their own net")
  public Boolean viaInPad;

  /**
   * Erik Gavriluk (freerouting.net): allows vias touching SMD pads of their net with the drill hole
   * outside.
   */
  @SerializedName("via_touching_pad")
  @Schema(description = "Allows vias touching SMD pads of their own net with drill hole outside")
  public Boolean viaTouchingPad;

  /**
   * Erik Gavriluk (freerouting.net): enables centre-of-gravity candidate for pieces with SMD pads.
   */
  @SerializedName("via_centre_of_gravity")
  @Schema(
      description = "Enables centre-of-gravity via candidate for free pieces containing SMD pads")
  public Boolean viaCentreOfGravity;

  /** Erik Gavriluk (freerouting.net): extra cost for fanout vias inside own-net pad clearance. */
  @SerializedName("fanout_via_pad_gap")
  @Schema(description = "Extra cost for fanout vias placed inside same-net pad clearance")
  public Double fanoutViaPadGap;

  /**
   * Erik Gavriluk (freerouting.net): the order the first pass routes the balls of a ball grid part
   * in: "auto", "off", "outer_first", or "inner_first".
   */
  @SerializedName("ball_escape_order")
  @Schema(
      description =
          "Order for routing balls of BGA parts in pass 1"
              + " ('auto', 'off', 'inner_first', 'outer_first')")
  public String ballEscapeOrder;

  /**
   * Erik Gavriluk (freerouting.net): straight exit stubs for fine-pitch IC pins whose clearance
   * exactly meets design rules.
   */
  @SerializedName("exit_stubs")
  @Schema(description = "Pre-place straight exit stubs for fine-pitch pins with exact clearance")
  public Boolean exitStubs;

  /** Whether blind vias (connecting one outer layer to inner layers) may be placed. */
  @SerializedName("blind_vias_allowed")
  @Schema(
      description = "Whether blind vias connecting one outer layer to inner layers may be placed")
  public Boolean blindViasAllowed;

  /**
   * Whether adjacent outer-to-inner blind via padstacks should be synthesized automatically on 3+
   * layer boards that define no blind vias.
   */
  @SerializedName("auto_generate_blind_vias")
  @Schema(
      description =
          "Synthesize default outer-to-inner blind vias on 3+ layer boards if none are defined")
  public Boolean autoGenerateBlindVias;

  /** Whether buried vias (spanning only inner layers) may be placed during routing. */
  @SerializedName("buried_vias_allowed")
  @Schema(description = "Whether buried vias spanning only inner layers may be placed")
  public Boolean buriedViasAllowed;

  /**
   * Whether standard inner-signal-layer buried via padstacks should be synthesized automatically on
   * 4+ layer boards that define no buried vias.
   */
  @SerializedName("auto_generate_buried_vias")
  @Schema(
      description =
          "Synthesize default inner-signal buried vias on 4+ layer boards if none are defined")
  public Boolean autoGenerateBuriedVias;

  /** Whether laser-drilled HDI microvias (adjacent layers) may be placed during routing. */
  @SerializedName("microvias_allowed")
  @Schema(description = "Whether laser-drilled HDI microvias may be placed during routing")
  public Boolean microviasAllowed;

  /**
   * Whether adjacent-layer microvia padstacks should be synthesized automatically on 3+ layer
   * boards that define no microvias.
   */
  @SerializedName("auto_generate_microvias")
  @Schema(description = "Synthesize default microvias on 3+ layer boards if none are defined")
  public Boolean autoGenerateMicrovias;

  /**
   * Whether adjacent-span microvias of the same net may stack coaxially at identical coordinates.
   */
  @SerializedName("stacked_microvias_allowed")
  @Schema(description = "Whether same-net adjacent microvias may stack at the same coordinate")
  public Boolean stackedMicroviasAllowed;

  /** Pad diameter in micrometres for synthesized microvias. */
  @SerializedName("microvia_diameter_um")
  @Schema(description = "Pad diameter in micrometres for synthesized microvias")
  public Double microviaDiameterUm;

  /** Drill diameter in micrometres for synthesized microvias. */
  @SerializedName("microvia_drill_um")
  @Schema(description = "Drill diameter in micrometres for synthesized microvias")
  public Double microviaDrillUm;

  /** When true, intermediate board snapshots are saved between autorouter passes. */
  @SerializedName("save_intermediate_stages")
  @Schema(description = "When true, intermediate board snapshots are saved between passes")
  public Boolean saveIntermediateStages;

  @Override
  public AutorouterSettings clone() {
    try {
      AutorouterSettings copy = (AutorouterSettings) super.clone();
      if (this.ignoreNetClasses != null) {
        copy.ignoreNetClasses = this.ignoreNetClasses.clone();
      }
      if (this.priorityNetClasses != null) {
        copy.priorityNetClasses = this.priorityNetClasses.clone();
      }
      return copy;
    } catch (CloneNotSupportedException e) {
      throw new AssertionError("Clone not supported", e);
    }
  }
}
