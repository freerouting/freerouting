package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serializable;

/**
 * RF setup options. Fields are nullable so {@code SettingsMerger} can tell an explicit value from
 * "no opinion". Defaults live only in {@link app.freerouting.settings.sources.DefaultSettings}.
 */
@Schema(
    name = "RfSettings",
    description = "RF width, clearance, scoring, and neural placement options")
public class RfSettings implements Serializable, Cloneable {

  /**
   * When {@code false}, skip RF name setup, width derivation, voltage clearance, surrogate scoring
   * and the neural RF steps. {@code null} keeps the current behavior, which is the same as {@code
   * true}.
   */
  @SerializedName("enabled")
  @Schema(
      description =
          "Turn RF features on or off. When false, Freerouting skips RF setup, width derivation,"
              + " voltage clearance, surrogate scoring, and neural RF placement or routing.")
  public Boolean enabled;

  /** When {@code true}, set RF trace widths from the stackup and the net impedance. */
  @SerializedName("derive_widths_from_stackup")
  @Schema(description = "Set RF trace widths from the stackup and the named impedance")
  public Boolean deriveWidthsFromStackup;

  /** Temperature rise in degrees Celsius used by the current estimate. */
  @SerializedName("max_temperature_rise_c")
  public Double maxTemperatureRiseC;

  /** When {@code true}, raise clearances from the RF peak voltage. */
  @SerializedName("apply_voltage_clearance")
  @Schema(description = "Raise RF clearance from the peak voltage")
  public Boolean applyVoltageClearance;

  /**
   * Outer-layer coating for the voltage spacing table: {@code none} (uncoated) or {@code polymer}.
   * Ordinary solder mask is not a permanent polymer coating.
   */
  @SerializedName("outer_layer_coating")
  public String outerLayerCoating;

  /** Multiplier applied to the voltage spacing. Values below 1 are treated as 1. */
  @SerializedName("voltage_clearance_factor")
  public Double voltageClearanceFactor;

  /**
   * Ground copper beside an RF trace: {@code ignore} keeps the microstrip width and the warning,
   * {@code auto} uses the coplanar calculation when the board and the fill clearance allow it.
   */
  @SerializedName("ground_beside_trace")
  public String groundBesideTrace;

  /**
   * Path of a versioned RF surrogate model file. {@code null} means the network is not used and the
   * routing is unchanged.
   */
  @SerializedName("surrogate_model")
  @Schema(description = "File of the RF scoring network, such as v23_measured.surrogate.json.")
  public String surrogateModel;

  /** When {@code true}, try neural RF routing after optimization. Default is {@code false}. */
  @SerializedName("neural_routing")
  @Schema(description = "Try experimental neural RF routing after optimization")
  public Boolean neuralRouting;

  /** When {@code true}, try neural RF placement before fanout. Default is {@code false}. */
  @SerializedName("neural_placement")
  @Schema(description = "Try experimental neural RF placement before fanout")
  public Boolean neuralPlacement;

  /** Maximum alternatives tried for one RF chain or one placement round. Default is 8. */
  @SerializedName("neural_candidates")
  public Integer neuralCandidates;

  /**
   * A candidate whose measured lengths and distances all stay within this many millimetres of the
   * original is treated as identical. Default is 0.02.
   */
  @SerializedName("neural_identical_mm")
  public Double neuralIdenticalMm;

  /**
   * Length and distance inputs of a candidate are varied by up to this many millimetres when the
   * gain is checked. Default is 0.02.
   */
  @SerializedName("neural_perturbation_mm")
  public Double neuralPerturbationMm;

  /** Number of fixed perturbations used to test a candidate gain. Default is 20. */
  @SerializedName("neural_perturbation_count")
  public Integer neuralPerturbationCount;

  /**
   * Maximum allowed increase of the signal path or the chain copper, as a fraction. Default is
   * 0.02, which is 2 percent. Neural candidates only.
   */
  @SerializedName("neural_max_length_increase")
  public Double neuralMaxLengthIncrease;

  /** Maximum placement move in millimetres. Default is 2.0. */
  @SerializedName("placement_max_move_mm")
  public Double placementMaxMoveMm;

  /** Component references that neural placement must not move. */
  @SerializedName("placement_exclude")
  public String[] placementExclude;

  /**
   * When footprint locks are unknown, only these named components may move. Ignored when locks are
   * known.
   */
  @SerializedName("placement_allow")
  public String[] placementAllow;

  /**
   * When {@code true} and footprint locks are unknown, every otherwise movable component may move.
   * Default is {@code false}.
   */
  @SerializedName("placement_allow_all")
  public Boolean placementAllowAll;

  /**
   * When {@code true}, place unlocked components with the trained layout model. Default is {@code
   * false}. The model is placement only and is never used for traces or copper.
   */
  @SerializedName("layout_suggestion")
  @Schema(
      description =
          "Place unlocked components with the trained layout model. Placement only; never used for"
              + " traces or copper.")
  public Boolean layoutSuggestion;

  /**
   * Directory of the trained layout model. Default is unset. Weights stay outside the repository.
   */
  @SerializedName("layout_model")
  @Schema(
      description =
          "Directory of the v22 layout network. When set, layout placement uses its suggestions"
              + " and stops with an error if it cannot be loaded. Empty turns it off.")
  public String layoutModel;

  /** Directory or file of the v26_2/B graph placement network. Empty turns it off. */
  @SerializedName("layout_graph_model")
  @Schema(
      description =
          "Directory or file of the v26_2/B graph placement network. When set, layout placement"
              + " uses its suggestions and stops with an error if it cannot be loaded. Empty turns"
              + " it off.")
  public String layoutGraphModel;

  /** When {@code true}, the RF scoring network counts when layout placement chooses a layout. */
  @SerializedName("layout_rf_scoring")
  @Schema(
      description =
          "Score RF chains with the RF scoring network after short routing rounds and let that"
              + " score count when layout placement chooses between layouts.")
  public Boolean layoutRfScoring;

  /** Amount of work done by iterative layout placement. */
  @SerializedName("layout_effort")
  @Schema(
      description =
          "How long layout placement searches. Fast, Normal or Thorough. Thorough also learns"
              + " from short routing rounds.")
  public PlacementEffort layoutEffort;

  /**
   * Frequency band used as a layout-model feature. Default is unset, which the model treats as UHF.
   */
  @SerializedName("layout_band")
  @Schema(description = "Frequency band used as a layout-model feature. Default is unset.")
  public String layoutBand;

  /**
   * When {@code true}, layout placement leaves RF shield cans unmoved. Default is {@code false}.
   */
  @SerializedName("omit_rf_cans")
  @Schema(description = "Leave RF shield cans unmoved during layout placement. Default is false.")
  public Boolean omitRfCans;

  /**
   * When {@code false}, skip the circuit-following placement step that follows the layout model.
   * Default is {@code true} when layout suggestion is on.
   */
  @SerializedName("layout_circuit_follow")
  @Schema(
      description =
          "After the layout model, shorten connections, keep RF order and place decoupling"
              + " capacitors. Default is true.")
  public Boolean layoutCircuitFollow;

  /** Fixed seed for circuit-following placement. Default is 1. */
  @SerializedName("layout_place_seed")
  @Schema(description = "Fixed seed for circuit-following placement. Default is 1.")
  public Integer layoutPlaceSeed;

  /**
   * Optional time limit for circuit-following placement, as {@code HH:MM:SS}. Default is unset, so
   * only the fixed step limit ends the search. A timeout only stops the search; it does not change
   * the trial order.
   */
  @SerializedName("layout_place_timeout")
  @Schema(
      description =
          "Optional time limit for circuit-following placement as HH:MM:SS. Default is unset. A"
              + " timeout only stops the search.")
  public String layoutPlaceTimeout;

  /**
   * When {@code true}, keep parts from the same schematic page together. Default is {@code true}.
   * Has an effect only when layout suggestion is on.
   */
  @SerializedName("layout_page_together")
  @Schema(
      description =
          "Keep parts from the same schematic page together. Default is true. Used only when layout"
              + " suggestion is on.")
  public Boolean layoutPageTogether;

  /**
   * When {@code true}, place unlocked parts inside the RF can of their page. Default is {@code
   * false}. There is no training data for boards with cans.
   */
  @SerializedName("layout_place_in_cans")
  @Schema(
      description =
          "Place unlocked parts inside the RF can of their page. Default is false. Used only when"
              + " layout suggestion is on.")
  public Boolean layoutPlaceInCans;

  /**
   * Rotation step in degrees. Default is 90, which allows 0, 90, 180 and 270. Other angles only
   * when the user chooses them.
   */
  @SerializedName("layout_rotation_step")
  @Schema(
      description =
          "Rotation step in degrees for layout placement. Default is 90. Other angles only when"
              + " chosen.")
  public Integer layoutRotationStep;

  /**
   * Factor for the routing room that layout placement keeps between parts. Default is 2.0. 0 turns
   * the room off. The copper clearance between pads is kept either way.
   */
  @SerializedName("layout_spacing")
  @Schema(
      description =
          "Routing room kept between parts by layout placement. 0 turns it off, larger values"
              + " leave more room.")
  public Double layoutSpacing;

  /**
   * Assignment of parts to RF cans when a page has more than one can. Format {@code
   * SH1:U1,C1;SH2:U2}. Empty means unanswered.
   */
  @SerializedName("layout_can_assignments")
  @Schema(
      description =
          "Which parts belong to which RF can when a page has several cans. Format"
              + " SH1:U1,C1;SH2:U2. Empty leaves those parts outside.")
  public String layoutCanAssignments;

  /**
   * Weight of RF connection length in layout placement. An ordinary connection weighs 1. Default is
   * 4.0.
   */
  @SerializedName("layout_rf_weight")
  @Schema(
      description =
          "Weight of RF connection length in layout placement. An ordinary connection weighs 1.")
  public Double layoutRfWeight;

  /**
   * Weight of supply connection length in layout placement. An ordinary connection weighs 1.
   * Default is 0.15.
   */
  @SerializedName("layout_supply_weight")
  @Schema(
      description =
          "Weight of supply connection length in layout placement. An ordinary connection weighs"
              + " 1.")
  public Double layoutSupplyWeight;

  /** Weight that pulls a decoupling capacitor to the supply pin it serves. Default is 3.0. */
  @SerializedName("layout_decoupling_weight")
  @Schema(description = "Weight that pulls a decoupling capacitor to the supply pin it serves.")
  public Double layoutDecouplingWeight;

  /** Weight that keeps a part inside the area of its schematic page. Default is 4.0. */
  @SerializedName("layout_page_weight")
  @Schema(description = "Weight that keeps a part inside the area of its schematic page.")
  public Double layoutPageWeight;

  /**
   * Wanted distance in millimetres between the input and output of an RF stage. Default is 10.0.
   */
  @SerializedName("layout_rf_separation_mm")
  @Schema(
      description = "Wanted distance in millimetres between the input and output of an RF stage.")
  public Double layoutRfSeparationMm;

  /**
   * Net classes or nets that layout placement treats as RF, besides those with RF values or an RF
   * class name. * matches any text. Default is empty.
   */
  @SerializedName("layout_rf_nets")
  @Schema(
      description =
          "Net classes or nets that layout placement treats as RF, besides those with RF values or"
              + " an RF class name. * matches any text.")
  public String[] layoutRfNets;

  /** No-arg constructor required for deserialisation and {@link #clone()}. */
  public RfSettings() {}

  /**
   * Returns {@code true} unless RF features were explicitly turned off. A missing value keeps the
   * current RF behavior.
   */
  public boolean featuresEnabled() {
    return !Boolean.FALSE.equals(enabled);
  }

  /** Returns {@code true} when RF features and neural placement are both on. */
  public boolean neuralPlacementEnabled() {
    return featuresEnabled() && Boolean.TRUE.equals(neuralPlacement);
  }

  /** Returns {@code true} when RF features and neural routing are both on. */
  public boolean neuralRoutingEnabled() {
    return featuresEnabled() && Boolean.TRUE.equals(neuralRouting);
  }

  /** Creates a shallow copy of these RF settings. */
  @Override
  public RfSettings clone() {
    try {
      return (RfSettings) super.clone();
    } catch (CloneNotSupportedException e) {
      throw new AssertionError("Clone not supported", e);
    }
  }
}
