package app.freerouting.settings;

import app.freerouting.autoroute.maze.AutorouteControl;
import app.freerouting.board.facade.RoutingBoard;
import app.freerouting.io.KiCadNetClassNames;
import app.freerouting.logger.FRLogger;
import app.freerouting.rules.BoardRules;
import app.freerouting.rules.NetClass;
import app.freerouting.settings.sources.DefaultSettings;
import app.freerouting.util.ReflectionUtil;
import com.google.gson.annotations.SerializedName;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** Mutable router configuration assembled from the configured settings sources. */
public class RouterSettings implements Serializable, Cloneable {
  // Current algorithm identifier.
  public static final String ALGORITHM_CURRENT = "freerouting-router";
  public static final double MIN_BEND_COST = 0.0;
  public static final double MAX_BEND_COST = 9.9;

  @SerializedName("job_timeout")
  public String jobTimeoutString;

  @SerializedName("max_threads")
  public Integer maxThreads;

  /** Configuration for the SMD-pin fanout pre-pass. */
  @SerializedName("fanout")
  public FanoutSettings fanout;

  /** Configuration for the decoupling capacitor pre-routing pass. */
  @SerializedName("decoupling")
  public DecouplingSettings decoupling;

  @SerializedName("autorouter")
  public AutorouterSettings autorouter;

  @SerializedName("optimizer")
  public OptimizerSettings optimizer;

  @SerializedName("scoring")
  public RoutingCostSettings scoring;

  @SerializedName("router_scoring")
  public RouterScoreSettings routerScoring;

  @SerializedName("optimizer_scoring")
  public OptimizerScoreSettings optimizerScoring;

  @SerializedName("allowed_via_types")
  public Boolean viasAllowed;

  /**
   * When true, conduction areas (copper pours) act as obstacles blocking foreign traces from
   * passing through. When false, foreign traces may route through conduction areas.
   */
  @SerializedName(
      value = "plane_as_obstacle",
      alternate = {"conduction_is_obstacle", "planeAsObstacle", "conductionIsObstacle"})
  public Boolean planeAsObstacle;

  /**
   * Explicit list of net names to treat as power-plane nets, enabling plane-routing mode and
   * discounted plane via costs for these nets.
   */
  @SerializedName("plane_nets")
  public String[] planeNets;

  /**
   * Erik Gavriluk (freerouting.net): fixes KiCad footprints by giving overlapping netless pads
   * their footprint's net.
   */
  @SerializedName("fix_kicad_footprints")
  public Boolean fixKicadFootprints;

  @SerializedName("layers")
  @Schema(
      description =
          "Per-layer configuration (routability, direction, bend cost, preferred/undesired costs)")
  public transient LayerSettings[] layers;

  @SerializedName("copper_to_edge_clearance_um")
  public Double copperToEdgeClearanceUm;

  @SerializedName("hole_clearance_um")
  public Double holeClearanceUm;

  /**
   * KiCad's hole-to-hole minimum (Board Setup min_hole_to_hole), in micrometres: the edge-to-edge
   * distance a via's drill keeps from every other drilled hole, of any net. Vias of one net keep
   * only this from each other: KiCad keeps no copper clearance within a net. A KiCad board sets its
   * own; a DSN, which has none, gets KiCad's default, 250. 0 turns it off.
   */
  @SerializedName("hole_to_hole_um")
  public Double holeToHoleUm;

  /**
   * Clearance violation shortfall tolerance in micrometers. Clearance shortfalls (expected -
   * actual) less than or equal to this threshold are treated as floating-point
   * rounding/discretization noise rather than electrical clearance violations.
   */
  @SerializedName("clearance_tolerance_um")
  public Double clearanceToleranceUm;

  /** Erik Gavriluk (freerouting.net): the board checker's tolerance in micrometers. */
  @SerializedName("drc_epsilon_um")
  public Double drcEpsilonUm;

  /**
   * Measure a pin's or via's copper (a circle, a pad polygon) where the search tree's octagons
   * overlap, in the clearance query, the via checks, via shoves and moves, and the clearance
   * checker, instead of refusing the pair on the octagons.
   */
  @SerializedName("exact_copper")
  public Boolean exactCopper;

  /**
   * Explicit list of net names to treat as positive/negative DC power supply rails (e.g. VCC, VDD).
   * In addition to built-in EDA naming patterns, these nets are classified as power rails by the
   * routing engine, decoupling capacitor router, and differential pair detector.
   */
  @SerializedName("power_nets")
  public String[] powerNets;

  /**
   * Explicit list of net names to treat as ground / return nets (e.g. GND, VSS, 0V). In addition to
   * built-in EDA naming patterns, these nets are classified as ground nets by the routing engine,
   * decoupling capacitor router, and differential pair detector.
   */
  @SerializedName("ground_nets")
  public String[] groundNets;

  /**
   * When true, a routed connection whose newly inserted traces/vias carry clearance violations is
   * ripped up again and counted as not routed for that pass, instead of being kept with the
   * violations (v1 limitation: violations between two pre-existing foreign items pushed by a shove
   * are not attributed to the new connection).
   */
  @SerializedName("strict_drc")
  public Boolean strictDrc;

  /** The accuracy of the pull tight algorithm. */
  @SerializedName(
      value = "trace_pull_tight_accuracy",
      alternate = {"tracePullTightAccuracy"})
  public Integer tracePullTightAccuracy;

  /**
   * If true, the trace width at static pins smaller the trace width will be lowered automatically
   * to the pin with, if necessary.
   */
  @SerializedName(
      value = "automatic_neckdown",
      alternate = {"automaticNeckdown"})
  public Boolean automaticNeckdown;

  /**
   * Opt-in width necking: when a connection fails at its net-class trace width, retry it once with
   * all trace half-widths clamped to this width (in micrometers). Intended for fine-pitch regions
   * where the class width physically cannot exit the pads; supply a legal manufacturable width
   * (e.g. the project's densest net class). The retry starts once the routing passes stop improving
   * the board with connections still open: before that, a failure is usually congestion that the
   * next pass resolves. 0/absent = off.
   */
  @SerializedName("neck_width_um")
  public Double neckWidthUm;

  /**
   * The number of passes without improvement after which the necked retry starts. 0 starts it from
   * the first pass, for boards whose pads cannot be routed at the net class width.
   */
  @SerializedName("neck_stagnation_passes")
  public Integer neckStagnationPasses;

  /** Minimum amplitude for trace length tuning meanders in millimeters. */
  @SerializedName(
      value = "meander_min_amplitude_mm",
      alternate = {"meanderMinAmplitudeMm"})
  @Schema(description = "Minimum amplitude for trace length tuning meanders in millimeters.")
  public Double meanderMinAmplitudeMm;

  /** Maximum amplitude for trace length tuning meanders in millimeters. */
  @SerializedName(
      value = "meander_max_amplitude_mm",
      alternate = {"meanderMaxAmplitudeMm"})
  @Schema(description = "Maximum amplitude for trace length tuning meanders in millimeters.")
  public Double meanderMaxAmplitudeMm;

  /** Spacing between parallel meander traces in millimeters. */
  @SerializedName(
      value = "meander_spacing_mm",
      alternate = {"meanderSpacingMm"})
  @Schema(description = "Spacing between parallel meander traces in millimeters.")
  public Double meanderSpacingMm;

  /** Corner style for meander turns (FILLET or CHAMFER). */
  @SerializedName(
      value = "meander_corner_style",
      alternate = {"meanderCornerStyle"})
  @Schema(description = "Corner style for meander turns (FILLET or CHAMFER).")
  public String meanderCornerStyle;

  /** Corner radius percentage for meander turns (0 to 100). */
  @SerializedName(
      value = "meander_radius_percentage",
      alternate = {"meanderRadiusPercentage"})
  @Schema(description = "Corner radius percentage for meander turns (0 to 100).")
  public Double meanderRadiusPercentage;

  /** Whether meanders are restricted to one side of the baseline track. */
  @SerializedName(
      value = "meander_single_sided",
      alternate = {"meanderSingleSided"})
  @Schema(description = "Restrict length-tuning meanders to one side of the baseline trace.")
  public Boolean meanderSingleSided;

  /**
   * Whether post-route trace length tuning and differential pair skew equalization are performed
   * after the routing and optimization stages.
   */
  @SerializedName(
      value = "length_tuning",
      alternate = {"lengthTuning", "length_tuning_enabled", "lengthTuningEnabled"})
  @Schema(
      description =
          "Run post-route length tuning and diff-pair skew equalization (requires feature_flags.length_tuning).")
  public Boolean lengthTuning;

  /**
   * Minimum self-coupling spacing multiplier relative to trace width for meander segments (e.g. 3.0
   * = 3W per Specctra default).
   */
  @SerializedName(
      value = "meander_self_spacing_factor",
      alternate = {"meanderSelfSpacingFactor"})
  @Schema(
      description =
          "Minimum self-spacing multiplier relative to trace width for meanders (e.g. 3.0 = 3W).")
  public Double meanderSelfSpacingFactor;

  /**
   * Enables coupled virtual-trunk routing for registered differential pairs with explicit coupled
   * spacing constraints.
   */
  @SerializedName(
      value = "coupled_diff_pair_routing",
      alternate = {"coupledDiffPairRouting"})
  @Schema(
      description =
          "Enable coupled virtual-trunk routing for diff pairs (requires feature_flags.diff_pair_routing).")
  public Boolean coupledDiffPairRouting;

  /**
   * Automatically detects differential pairs from net names (honoring exclusions) and applies
   * DRC-clamped coupled spacing and {@code 3W} meander defaults during board setup.
   */
  @SerializedName(
      value = "auto_detect_diff_pairs",
      alternate = {"autoDetectDiffPairs"})
  @Schema(
      description =
          "Auto-detect differential pairs from net names (requires feature_flags.diff_pair_routing).")
  public Boolean autoDetectDiffPairs;

  /**
   * Optional target differential impedance in ohms (e.g. 90 or 100) solved against {@link
   * #stackupProfile} into dedicated differential-pair net classes and {@code 3W} meander spacing.
   */
  @SerializedName(
      value = "diff_pair_target_impedance_ohms",
      alternate = {"diffPairTargetImpedanceOhms"})
  @Schema(
      description =
          "Target differential impedance in ohms (e.g. 90 or 100) solved against stackup_profile.")
  public Double diffPairTargetImpedanceOhms;

  /**
   * Stackup preset name ({@code auto}, {@code 2layer}, {@code 4layer}, or {@code 6layer}) used when
   * solving {@link #diffPairTargetImpedanceOhms}.
   */
  @SerializedName(
      value = "stackup_profile",
      alternate = {"stackupProfile"})
  @Schema(
      description =
          "Stackup preset (auto, 2layer, 4layer, or 6layer) for differential impedance solving.")
  public String stackupProfile;

  /**
   * Optional path for a machine-readable routing result manifest (JSON). Used by benchmark and
   * autopilot harnesses; ignored when null or blank.
   */
  @SerializedName("result_json")
  public String resultJsonPath;

  /** Diagnostic validation warnings populated during settings preflight/validation. */
  @SerializedName("validation_warnings")
  @Schema(description = "Validation warnings, unknown classes, or clamped values from preflight")
  public List<String> validationWarnings;

  /**
   * When {@code true}, per-layer trace costs were initialized from board geometry (or set
   * explicitly by the user) and must not be overwritten by subsequent calls to {@link
   * #applyBoardSpecificOptimizations}.
   */
  public transient Boolean boardSpecificTraceCostsApplied;

  // PropertyChangeSupport for bidirectional binding with GUI
  private transient PropertyChangeSupport pcs = new PropertyChangeSupport(this);

  /**
   * We need a parameterless constructor for the serialization. Initializes all fields with default
   * values.
   */
  public RouterSettings() {
    this.optimizer = new OptimizerSettings();
    this.scoring = new RoutingCostSettings();
    this.routerScoring = new RouterScoreSettings();
    this.optimizerScoring = new OptimizerScoreSettings();
    this.fanout = new FanoutSettings();
    this.autorouter = new AutorouterSettings();
  }

  /** Creates router settings sized and tuned for the supplied board. */
  public RouterSettings(RoutingBoard board) {
    this();
    setLayerCount(board.getLayerCount());
    applyBoardSpecificOptimizations(board);
  }

  private static int defaultMaxThreads() {
    return Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
  }

  private static int normalizeMaxThreads(Integer value) {
    int availableProcessors = Runtime.getRuntime().availableProcessors();
    if (value == null) {
      return defaultMaxThreads();
    }
    if (value < 0) {
      return defaultMaxThreads();
    }
    if (value == 0) {
      return availableProcessors;
    }
    return Math.min(value, availableProcessors);
  }

  /** Registers a listener for changes made through the settings API. */
  public void addPropertyChangeListener(PropertyChangeListener listener) {
    if (pcs == null) {
      pcs = new PropertyChangeSupport(this);
    }
    pcs.addPropertyChangeListener(listener);
  }

  /** Removes a previously registered property-change listener. */
  public void removePropertyChangeListener(PropertyChangeListener listener) {
    if (pcs != null) {
      pcs.removePropertyChangeListener(listener);
    }
  }

  private AutorouterSettings autorouter() {
    if (this.autorouter == null) {
      this.autorouter = new AutorouterSettings();
    }
    return this.autorouter;
  }

  /** Sets the maximum number of autorouter passes and notifies listeners. */
  public void setMaxPasses(Integer value) {
    Integer oldValue = autorouter().maxPasses;
    autorouter().maxPasses = value;
    if (pcs != null) {
      pcs.firePropertyChange("maxPasses", oldValue, value);
    }
  }

  /** Sets and normalizes the maximum number of worker threads. */
  public void setMaxThreads(Integer value) {
    Integer oldValue = this.maxThreads;
    this.maxThreads = normalizeMaxThreads(value);
    if (pcs != null) {
      pcs.firePropertyChange("maxThreads", oldValue, this.maxThreads);
    }
    // Keep the legacy flat knob, the nested autorouter knob, and the optimizer
    // pool in sync when the GUI / setMaxThreads path is used. Nested CLI flags
    // (--router.autorouter.max_threads, --router.optimizer.max_threads) set those
    // fields directly and stay independent.
    if (this.autorouter != null) {
      this.autorouter.maxThreads = this.maxThreads;
    }
    if (this.optimizer != null) {
      this.optimizer.maxThreads = this.maxThreads;
    }
  }

  /**
   * Resolves the effective autorouter thread limit. Prefers {@code autorouter.maxThreads} when set,
   * bounded by {@code maxThreads} (the global thread ceiling). Falls back to {@code maxThreads} (or
   * system default) if {@code autorouter.maxThreads} is not set.
   */
  public int getAutorouterMaxThreads() {
    int globalCap = (maxThreads != null) ? normalizeMaxThreads(maxThreads) : defaultMaxThreads();
    if (autorouter != null && autorouter.maxThreads != null) {
      int stageThreads = normalizeMaxThreads(autorouter.maxThreads);
      return (maxThreads != null) ? Math.min(stageThreads, globalCap) : stageThreads;
    }
    return globalCap;
  }

  /**
   * Resolves the effective optimizer thread limit. Prefers {@code optimizer.maxThreads} when set,
   * bounded by {@code maxThreads} (the global thread ceiling). Falls back to {@code maxThreads} (or
   * system default) if {@code optimizer.maxThreads} is not set.
   */
  public int getOptimizerMaxThreads() {
    int globalCap = (maxThreads != null) ? normalizeMaxThreads(maxThreads) : defaultMaxThreads();
    if (optimizer != null && optimizer.maxThreads != null) {
      int stageThreads = normalizeMaxThreads(optimizer.maxThreads);
      return (maxThreads != null) ? Math.min(stageThreads, globalCap) : stageThreads;
    }
    return globalCap;
  }

  /** Sets the maximum duration allowed for a routing job. */
  public void setJobTimeoutString(String value) {
    String oldValue = this.jobTimeoutString;
    this.jobTimeoutString = value;
    if (pcs != null) {
      pcs.firePropertyChange("jobTimeoutString", oldValue, value);
    }
  }

  /** Enables or disables the autorouter. */
  public void setEnabled(Boolean value) {
    Boolean oldValue = autorouter().enabled;
    autorouter().enabled = value;
    if (pcs != null) {
      pcs.firePropertyChange("enabled", oldValue, value);
    }
  }

  /** Sets whether the autorouter may place vias. */
  public void setViasAllowed(Boolean value) {
    Boolean oldValue = this.viasAllowed;
    this.viasAllowed = value;
    if (pcs != null) {
      pcs.firePropertyChange("viasAllowed", oldValue, value);
    }
  }

  /** Sets whether the autorouter may place vias using a primitive boolean. */
  public void setViasAllowed(boolean value) {
    viasAllowed = value;
  }

  /** Selects the routing algorithm implementation. */
  public void setAlgorithm(String value) {
    String oldValue = autorouter().algorithm;
    autorouter().algorithm = value;
    if (pcs != null) {
      pcs.firePropertyChange("algorithm", oldValue, value);
    }
  }

  /** Enables or disables the post-routing optimizer. */
  public void setOptimizerEnabled(Boolean value) {
    Boolean oldValue = this.optimizer != null ? this.optimizer.enabled : null;
    if (this.optimizer != null) {
      this.optimizer.enabled = value;
    }
    if (pcs != null) {
      pcs.firePropertyChange("optimizer.enabled", oldValue, value);
    }
  }

  /**
   * Applies board-specific optimizations only when the board dimensions or layer count changed.
   *
   * @param board board whose geometry determines routing costs
   */
  public void applyBoardSpecificOptimizationsIfNeeded(RoutingBoard board) {
    if (board == null) {
      return;
    }
    int boardLayerCount = board.getLayerCount();
    if (getLayerCount() != boardLayerCount
        || !Boolean.TRUE.equals(boardSpecificTraceCostsApplied)) {
      applyBoardSpecificOptimizations(board);
    }
  }

  /** Returns whether board-specific trace costs have been initialized. */
  public boolean areBoardSpecificTraceCostsApplied() {
    return Boolean.TRUE.equals(boardSpecificTraceCostsApplied);
  }

  /**
   * Calculates layer routing costs from board geometry and signal-layer structure.
   *
   * @param board board whose geometry determines routing costs
   */
  public void applyBoardSpecificOptimizations(RoutingBoard board) {
    double horizontalWidth = board.boundingBox.width();
    double verticalWidth = board.boundingBox.height();

    int layerCount = board.getLayerCount();

    // Track original values to log changes later
    Boolean[] originalRoutable = new Boolean[layerCount];
    Double[] originalBendCost = new Double[layerCount];
    Boolean[] originalPrefHoriz = new Boolean[layerCount];
    if (layers != null) {
      for (int i = 0; i < Math.min(layers.length, layerCount); i++) {
        if (layers[i] != null) {
          originalRoutable[i] = layers[i].routable;
          originalBendCost[i] = layers[i].bendCost;
          originalPrefHoriz[i] = layers[i].preferredDirectionHorizontal;
        }
      }
    }
    if (scoring == null) {
      scoring = new RoutingCostSettings();
    }
    final double[] originalPrefCost =
        scoring.preferredDirectionTraceCost != null
            ? scoring.preferredDirectionTraceCost.clone()
            : null;
    final double[] originalUndesiredCost =
        scoring.undesiredDirectionTraceCost != null
            ? scoring.undesiredDirectionTraceCost.clone()
            : null;

    // additional costs against preferred direction with 1 digit behind the decimal
    // point.
    final double horizontalAddCostsAgainstPreferredDir =
        0.1 * Math.round(10 * horizontalWidth / verticalWidth);

    final double verticalAddCostsAgainstPreferredDir =
        0.1 * Math.round(10 * verticalWidth / horizontalWidth);

    // initialize the layer specific settings.
    if (layers == null || layers.length != layerCount) {
      boardSpecificTraceCostsApplied = false;
      LayerSettings[] oldLayers = layers;
      layers = new LayerSettings[layerCount];
      for (int i = 0; i < layerCount; i++) {
        if (oldLayers != null && i < oldLayers.length && oldLayers[i] != null) {
          layers[i] = oldLayers[i];
        } else {
          layers[i] = new LayerSettings();
        }
      }
    } else {
      // Ensure no elements inside the layers array are null
      for (int i = 0; i < layerCount; i++) {
        if (layers[i] == null) {
          layers[i] = new LayerSettings();
        }
      }
    }
    if (scoring.preferredDirectionTraceCost == null
        || scoring.preferredDirectionTraceCost.length != layerCount) {
      scoring.preferredDirectionTraceCost = new double[layerCount];
      boardSpecificTraceCostsApplied = false;
    }
    if (scoring.undesiredDirectionTraceCost == null
        || scoring.undesiredDirectionTraceCost.length != layerCount) {
      scoring.undesiredDirectionTraceCost = new double[layerCount];
      boardSpecificTraceCostsApplied = false;
    }

    // Guard against null defaults that can occur when RouterSettings is
    // deserialized without going through DefaultSettings (e.g. from board history).
    if (scoring.defaultPreferredDirectionTraceCost == null) {
      scoring.defaultPreferredDirectionTraceCost = 1.0;
    }
    if (scoring.defaultUndesiredDirectionTraceCost == null) {
      scoring.defaultUndesiredDirectionTraceCost = 1.0;
    }

    boolean currentPreferredDirectionIsHorizontal = horizontalWidth < verticalWidth;
    boolean initializeTraceCosts = !Boolean.TRUE.equals(boardSpecificTraceCostsApplied);

    for (int i = 0; i < layerCount; i++) {
      if (board.layerStructure.layers[i].isSignal) {
        currentPreferredDirectionIsHorizontal = !currentPreferredDirectionIsHorizontal;
      }
      boolean isInnerLayer = i > 0 && i < layerCount - 1;
      if (!board.layerStructure.layers[i].isSignal && isInnerLayer) {
        layers[i].routable = false;
      } else if (layers[i].routable == null) {
        layers[i].routable = true;
      }
      if (layers[i].bendCost == null) {
        layers[i].bendCost =
            scoring != null && scoring.defaultBendCost != null ? scoring.defaultBendCost : 0.0;
      }
      if (layers[i].preferredDirectionHorizontal == null) {
        layers[i].preferredDirectionHorizontal = currentPreferredDirectionIsHorizontal;
      }

      // If this layer has an explicit preferred direction cost, preserve it;
      // otherwise, compute it from the default.
      if (layers[i].preferredDirectionTraceCost != null) {
        scoring.preferredDirectionTraceCost[i] = layers[i].preferredDirectionTraceCost;
      } else if (initializeTraceCosts) {
        scoring.preferredDirectionTraceCost[i] = scoring.defaultPreferredDirectionTraceCost;
      }

      // If this layer has an explicit against-preferred direction cost, preserve it;
      // otherwise, compute it from default + aspect ratio penalty.
      if (layers[i].undesiredDirectionTraceCost != null) {
        scoring.undesiredDirectionTraceCost[i] = layers[i].undesiredDirectionTraceCost;
      } else if (initializeTraceCosts) {
        scoring.undesiredDirectionTraceCost[i] = scoring.defaultUndesiredDirectionTraceCost;
        boolean isPrefHoriz =
            layers[i].preferredDirectionHorizontal != null
                ? layers[i].preferredDirectionHorizontal
                : currentPreferredDirectionIsHorizontal;
        if (isPrefHoriz) {
          scoring.undesiredDirectionTraceCost[i] += horizontalAddCostsAgainstPreferredDir;
        } else {
          scoring.undesiredDirectionTraceCost[i] += verticalAddCostsAgainstPreferredDir;
        }
      }
    }
    if (initializeTraceCosts) {
      int signalLayerCount = board.layerStructure.signalLayerCount();
      if (signalLayerCount > 2) {
        double outerAddCosts = 0.2 * signalLayerCount;
        // increase costs on the outer layers only if not explicitly configured.
        if (layers[0].preferredDirectionTraceCost == null) {
          scoring.preferredDirectionTraceCost[0] += outerAddCosts;
        }
        if (layers[layerCount - 1].preferredDirectionTraceCost == null) {
          scoring.preferredDirectionTraceCost[layerCount - 1] += outerAddCosts;
        }
        if (layers[0].undesiredDirectionTraceCost == null) {
          scoring.undesiredDirectionTraceCost[0] += outerAddCosts;
        }
        if (layers[layerCount - 1].undesiredDirectionTraceCost == null) {
          scoring.undesiredDirectionTraceCost[layerCount - 1] += outerAddCosts;
        }
      }
      boardSpecificTraceCostsApplied = true;
    }

    // Log the changed parameters
    StringBuilder summary =
        new StringBuilder("applyBoardSpecificOptimizations changed parameters:");
    boolean changed = false;
    for (int i = 0; i < layerCount; i++) {
      StringBuilder layerChanges = new StringBuilder();

      if (!java.util.Objects.equals(originalRoutable[i], layers[i].routable)) {
        layerChanges.append(
            " routable: %s -> %s;".formatted(originalRoutable[i], layers[i].routable));
      }
      if (!java.util.Objects.equals(originalBendCost[i], layers[i].bendCost)) {
        layerChanges.append(
            " bendCost: %s -> %s;".formatted(originalBendCost[i], layers[i].bendCost));
      }
      if (!java.util.Objects.equals(originalPrefHoriz[i], layers[i].preferredDirectionHorizontal)) {
        layerChanges.append(
            " preferredDirectionHorizontal: %s -> %s;"
                .formatted(originalPrefHoriz[i], layers[i].preferredDirectionHorizontal));
      }

      double oldPrefCost =
          originalPrefCost != null && i < originalPrefCost.length ? originalPrefCost[i] : 0.0;
      if (oldPrefCost != scoring.preferredDirectionTraceCost[i]) {
        layerChanges.append(
            " preferredDirectionTraceCost: %s -> %s;"
                .formatted(oldPrefCost, scoring.preferredDirectionTraceCost[i]));
      }

      double oldUndesiredCost =
          originalUndesiredCost != null && i < originalUndesiredCost.length
              ? originalUndesiredCost[i]
              : 0.0;
      if (oldUndesiredCost != scoring.undesiredDirectionTraceCost[i]) {
        layerChanges.append(
            " undesiredDirectionTraceCost: %s -> %s;"
                .formatted(oldUndesiredCost, scoring.undesiredDirectionTraceCost[i]));
      }

      if (layerChanges.length() > 0) {
        summary.append("\n  Layer ").append(i).append(":").append(layerChanges);
        changed = true;
      }
    }
    if (changed) {
      FRLogger.debug(summary.toString());
    }
  }

  /**
   * Applies configured net-class autorouter exclusions onto the board's net classes.
   *
   * @param board routing board whose net classes to update
   */
  public void applyNetClassExclusions(RoutingBoard board) {
    if (board == null || board.rules == null || board.rules.netClasses == null) {
      return;
    }
    for (int i = 0; i < board.rules.netClasses.count(); i++) {
      board.rules.netClasses.get(i).isRoutedFirst = false;
    }
    if (this.autorouter == null) {
      return;
    }
    for (NetClass netClass :
        resolveNetClasses(board.rules, this.autorouter.ignoreNetClasses, null)) {
      netClass.isIgnoredByAutorouter = true;
    }
    for (NetClass netClass :
        resolveNetClasses(board.rules, this.autorouter.priorityNetClasses, null)) {
      netClass.isRoutedFirst = true;
    }
  }

  /** The via costs of a net of a priority net class. */
  public int getPriorityViaCosts() {
    return autorouter != null && autorouter.priorityViaCosts != null
        ? Math.max(autorouter.priorityViaCosts, 1)
        : getViaCosts();
  }

  /**
   * The board net classes named in a list such as {@code ignore_net_classes}. KiCad names composite
   * classes with a comma ({@code PWR,Default}), and a comma-separated list on the command line
   * splits them in two: a name that matches no class is joined with the names that follow it until
   * the joined name matches one. A name that matches a class on its own is always taken as is.
   *
   * @param unknown receives the names that match no class; may be {@code null}
   */
  private static List<NetClass> resolveNetClasses(
      BoardRules rules, String[] listed, List<String> unknown) {
    List<String> names = new ArrayList<>();
    if (listed == null) {
      return new ArrayList<>();
    }
    for (String name : listed) {
      if (name != null && !name.isBlank()) {
        names.add(name.trim());
      }
    }
    List<NetClass> result = new ArrayList<>();
    for (int i = 0; i < names.size(); i++) {
      NetClass netClass = findNetClass(rules, names.get(i));
      StringBuilder joined = new StringBuilder(names.get(i));
      for (int j = i + 1; netClass == null && j < names.size(); j++) {
        joined.append(',').append(names.get(j));
        netClass = findNetClass(rules, joined.toString());
        if (netClass != null) {
          i = j;
        }
      }
      if (netClass != null) {
        result.add(netClass);
      } else if (unknown != null) {
        unknown.add(names.get(i));
      }
    }
    return result;
  }

  /**
   * The board net class a user-given name refers to, ignoring case. KiCad's default class ({@code
   * kicad_default} in a DSN, {@code Default} in KiCad) is read into the board's default class,
   * whose own name is {@code default}; both names resolve to it.
   */
  private static NetClass findNetClass(BoardRules rules, String name) {
    if (KiCadNetClassNames.isKiCadDefaultNetClassName(name)) {
      return rules.getDefaultNetClass();
    }
    for (int i = 0; i < rules.netClasses.count(); i++) {
      if (rules.netClasses.get(i).getName().equalsIgnoreCase(name)) {
        return rules.netClasses.get(i);
      }
    }
    return null;
  }

  /**
   * Populates effective layer costs from {@link #scoring} onto the {@link #layers} array. Useful
   * when returning settings snapshots to clients via API or MCP without mutating configuration
   * provenance on the primary router settings instance.
   */
  public void populateEffectiveLayerCosts() {
    if (layers == null || scoring == null) {
      return;
    }
    for (int i = 0; i < layers.length; i++) {
      if (layers[i] != null) {
        layers[i].preferredDirectionTraceCost = getPreferredDirectionTraceCosts(i);
        layers[i].undesiredDirectionTraceCost = getAgainstPreferredDirectionTraceCosts(i);
      }
    }
  }

  /**
   * Get the number of layers configured in the router settings.
   *
   * @return The layer count
   */
  public int getLayerCount() {
    if (layers == null) {
      return 0;
    }

    return layers.length;
  }

  /**
   * Sets the number of board layers and initializes layer-specific cost arrays.
   *
   * @param layerCount number of layers in the board
   */
  public void setLayerCount(int layerCount) {
    if (layers == null || layers.length != layerCount) {
      boardSpecificTraceCostsApplied = false;
      layers = new LayerSettings[layerCount];
      for (int i = 0; i < layerCount; i++) {
        layers[i] = new LayerSettings();
      }
      if (scoring == null) {
        scoring = new RoutingCostSettings();
      }
      // Initialize per-layer cost arrays with a neutral default so callers can
      // write individual entries without waiting for applyBoardSpecificOptimizations.
      scoring.preferredDirectionTraceCost = new double[layerCount];
      scoring.undesiredDirectionTraceCost = new double[layerCount];

      for (int i = 0; i < layerCount; i++) {
        layers[i].routable = true;
        layers[i].preferredDirectionHorizontal = null;
        layers[i].bendCost = null;
        layers[i].preferredDirectionTraceCost = null;
        layers[i].undesiredDirectionTraceCost = null;
        scoring.preferredDirectionTraceCost[i] = 1.0;
        scoring.undesiredDirectionTraceCost[i] = 1.0;
      }
    }
  }

  /**
   * Creates a deep copy of this RouterSettings object. All fields including nested objects and
   * arrays are cloned.
   *
   * @return A new RouterSettings instance with the same values
   */
  @Override
  public RouterSettings clone() {
    RouterSettings result = new RouterSettings();
    int layerCount = this.getLayerCount();
    if (layerCount > 0) {
      result.setLayerCount(layerCount);
    }
    result.jobTimeoutString = this.jobTimeoutString;
    if (this.layers != null) {
      result.layers = new LayerSettings[this.layers.length];
      for (int i = 0; i < this.layers.length; i++) {
        if (this.layers[i] != null) {
          result.layers[i] = this.layers[i].clone();
        }
      }
    }
    if (this.validationWarnings != null) {
      result.validationWarnings = new ArrayList<>(this.validationWarnings);
    }
    result.copperToEdgeClearanceUm = this.copperToEdgeClearanceUm;
    result.holeClearanceUm = this.holeClearanceUm;
    result.holeToHoleUm = this.holeToHoleUm;
    result.clearanceToleranceUm = this.clearanceToleranceUm;
    result.drcEpsilonUm = this.drcEpsilonUm;
    result.meanderMinAmplitudeMm = this.meanderMinAmplitudeMm;
    result.meanderMaxAmplitudeMm = this.meanderMaxAmplitudeMm;
    result.meanderSpacingMm = this.meanderSpacingMm;
    result.meanderCornerStyle = this.meanderCornerStyle;
    result.meanderRadiusPercentage = this.meanderRadiusPercentage;
    result.meanderSingleSided = this.meanderSingleSided;
    result.lengthTuning = this.lengthTuning;
    result.meanderSelfSpacingFactor = this.meanderSelfSpacingFactor;
    result.coupledDiffPairRouting = this.coupledDiffPairRouting;
    result.autoDetectDiffPairs = this.autoDetectDiffPairs;
    result.diffPairTargetImpedanceOhms = this.diffPairTargetImpedanceOhms;
    result.stackupProfile = this.stackupProfile;
    result.planeNets = this.planeNets != null ? this.planeNets.clone() : null;
    result.powerNets = this.powerNets != null ? this.powerNets.clone() : null;
    result.groundNets = this.groundNets != null ? this.groundNets.clone() : null;
    result.planeAsObstacle = this.planeAsObstacle;
    result.neckWidthUm = this.neckWidthUm;
    result.neckStagnationPasses = this.neckStagnationPasses;
    result.exactCopper = this.exactCopper;
    result.strictDrc = this.strictDrc;
    result.tracePullTightAccuracy = this.tracePullTightAccuracy;
    result.viasAllowed = this.viasAllowed;
    result.automaticNeckdown = this.automaticNeckdown;
    result.maxThreads = this.maxThreads;

    // Use proper clone() methods for nested objects
    result.optimizer = this.optimizer != null ? this.optimizer.clone() : new OptimizerSettings();
    result.scoring = this.scoring != null ? this.scoring.clone() : new RoutingCostSettings();
    result.routerScoring =
        this.routerScoring != null ? this.routerScoring.clone() : new RouterScoreSettings();
    result.optimizerScoring =
        this.optimizerScoring != null
            ? this.optimizerScoring.clone()
            : new OptimizerScoreSettings();
    result.fanout = this.fanout != null ? this.fanout.clone() : new FanoutSettings();
    result.decoupling =
        this.decoupling != null ? this.decoupling.clone() : new DecouplingSettings();
    result.autorouter =
        this.autorouter != null ? this.autorouter.clone() : new AutorouterSettings();
    result.boardSpecificTraceCostsApplied = this.boardSpecificTraceCostsApplied;

    return result;
  }

  /** Returns the configured necking width in micrometres, or zero when disabled. */
  public double getNeckWidthUm() {
    return neckWidthUm != null && neckWidthUm > 0 ? neckWidthUm : 0;
  }

  /** Sets the configured necking width in micrometres. */
  public void setNeckWidthUm(double width) {
    this.neckWidthUm = width;
  }

  /** Returns the number of passes without improvement after which the necked retry starts. */
  public int getNeckStagnationPasses() {
    return neckStagnationPasses != null
        ? Math.max(0, neckStagnationPasses)
        : DefaultSettings.DEFAULT_NECK_STAGNATION_PASSES;
  }

  /** Returns whether direct pin routing strategy is configured for fanout. */
  public boolean usesDirectPinRouting() {
    String strategy = this.fanout != null ? this.fanout.strategy : null;
    if (strategy == null || strategy.isEmpty() || "eager".equalsIgnoreCase(strategy)) {
      return false;
    }
    if (!"direct_first".equalsIgnoreCase(strategy)) {
      throw new IllegalArgumentException("router.fanout.strategy must be eager or direct_first");
    }
    return true;
  }

  /** Returns whether decoupling capacitor pre-routing is enabled. */
  public boolean isDecouplingEnabled() {
    return this.decoupling != null && Boolean.TRUE.equals(this.decoupling.enabled);
  }

  /** Enables or disables the decoupling capacitor pre-routing pass. */
  public void setDecouplingEnabled(Boolean value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    Boolean oldValue = this.decoupling.enabled;
    this.decoupling.enabled = value;
    if (pcs != null) {
      pcs.firePropertyChange("decoupling.enabled", oldValue, value);
    }
  }

  // TODO: Notice the units and later come back and unify the units so they match user's choice of
  // units.
  /** Returns the maximum allowable decoupling strap length in millimetres. */
  public double getDecouplingMaxStrapLengthMm() {
    return this.decoupling != null && this.decoupling.maxStrapLengthMm != null
        ? this.decoupling.maxStrapLengthMm
        : app.freerouting.settings.sources.DefaultSettings.DEFAULT_DECOUPLING_MAX_STRAP_LENGTH_MM;
  }

  /** Sets the maximum allowable decoupling strap length in millimetres. */
  public void setDecouplingMaxStrapLengthMm(Double value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    this.decoupling.maxStrapLengthMm = value;
  }

  // TODO: Notice the units and later come back and unify the units so they match user's choice of
  // units.
  /** Returns the maximum Euclidean search radius in millimetres around decoupling capacitors. */
  public double getDecouplingMaxOwnerRadiusMm() {
    return this.decoupling != null && this.decoupling.maxOwnerRadiusMm != null
        ? this.decoupling.maxOwnerRadiusMm
        : app.freerouting.settings.sources.DefaultSettings.DEFAULT_DECOUPLING_MAX_OWNER_RADIUS_MM;
  }

  /** Sets the maximum Euclidean search radius in millimetres around decoupling capacitors. */
  public void setDecouplingMaxOwnerRadiusMm(Double value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    this.decoupling.maxOwnerRadiusMm = value;
  }

  /** Returns the trace width scaling multiplier for low-inductance decoupling surface straps. */
  public double getDecouplingTraceWidthScale() {
    return this.decoupling != null && this.decoupling.traceWidthScale != null
        ? this.decoupling.traceWidthScale
        : app.freerouting.settings.sources.DefaultSettings.DEFAULT_DECOUPLING_TRACE_WIDTH_SCALE;
  }

  /** Sets the trace width scaling multiplier for low-inductance decoupling surface straps. */
  public void setDecouplingTraceWidthScale(Double value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    this.decoupling.traceWidthScale = value;
  }

  /** Returns the locking mode applied to decoupling straps and vias. */
  public DecouplingLockMode getDecouplingLockMode() {
    return this.decoupling != null && this.decoupling.lockMode != null
        ? this.decoupling.lockMode
        : DecouplingLockMode.SOFT;
  }

  /** Sets the locking mode applied to decoupling straps and vias. */
  public void setDecouplingLockMode(DecouplingLockMode value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    this.decoupling.lockMode = value;
  }

  /** Returns the ripup cost multiplier for soft-locked decoupling items during autoroute passes. */
  public double getDecouplingRipupCostMultiplier() {
    return this.decoupling != null && this.decoupling.ripupCostMultiplier != null
        ? this.decoupling.ripupCostMultiplier
        : app.freerouting.settings.sources.DefaultSettings.DEFAULT_DECOUPLING_RIPUP_COST_MULTIPLIER;
  }

  /** Sets the ripup cost multiplier for soft-locked decoupling items during autoroute passes. */
  public void setDecouplingRipupCostMultiplier(Double value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    this.decoupling.ripupCostMultiplier = value;
  }

  /** Returns whether opposite-side SMD decoupling capacitor routing is enabled. */
  public boolean isDecouplingOppositeSideRouting() {
    return this.decoupling == null
        || this.decoupling.oppositeSideRouting == null
        || Boolean.TRUE.equals(this.decoupling.oppositeSideRouting);
  }

  /** Sets whether opposite-side SMD decoupling capacitor routing is enabled. */
  public void setDecouplingOppositeSideRouting(Boolean value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    this.decoupling.oppositeSideRouting = value;
  }

  /** Returns whether mutual-inductance via bias is enabled. */
  public boolean isDecouplingMutualInductanceBias() {
    return this.decoupling == null
        || this.decoupling.mutualInductanceBias == null
        || Boolean.TRUE.equals(this.decoupling.mutualInductanceBias);
  }

  /** Sets whether mutual-inductance via bias is enabled. */
  public void setDecouplingMutualInductanceBias(Boolean value) {
    if (this.decoupling == null) {
      this.decoupling = new DecouplingSettings();
    }
    this.decoupling.mutualInductanceBias = value;
  }

  /** Returns whether connections with newly introduced clearance violations are rejected. */
  public boolean isStrictDrc() {
    return Boolean.TRUE.equals(strictDrc);
  }

  /** Returns the minimum ripup cost used by the router. */
  public int getStartRipupCosts() {
    return scoring != null && scoring.startRipupCosts != null ? scoring.startRipupCosts : 1;
  }

  /** Sets the minimum ripup cost used by the router. */
  public void setStartRipupCosts(int value) {
    if (scoring == null) {
      scoring = new RoutingCostSettings();
    }
    scoring.startRipupCosts = Math.max(value, 1);
  }

  /** Returns whether the autorouter should run. */
  public boolean getRunRouter() {
    Boolean enabled = autorouter().enabled;
    return enabled != null ? enabled : true;
  }

  /** Sets whether the autorouter should run. */
  public void setRunRouter(boolean value) {
    autorouter().enabled = value;
  }

  /** Returns whether the post-routing optimizer should run. */
  public boolean getRunOptimizer() {
    return optimizer != null && optimizer.enabled != null ? optimizer.enabled : false;
  }

  /** Sets whether the post-routing optimizer should run. */
  public void setRunOptimizer(boolean value) {
    if (optimizer == null) {
      optimizer = new OptimizerSettings();
    }
    optimizer.enabled = value;
  }

  /** Returns whether post-route trace length tuning is enabled. */
  public boolean isLengthTuningEnabled() {
    return Boolean.TRUE.equals(this.lengthTuning);
  }

  /** Enables or disables post-route trace length tuning and fires a property change event. */
  public void setLengthTuningEnabled(Boolean value) {
    Boolean oldValue = this.lengthTuning;
    this.lengthTuning = value;
    if (pcs != null) {
      pcs.firePropertyChange("lengthTuning", oldValue, value);
    }
  }

  /**
   * Returns whether coupled differential-pair routing is enabled for pairs with explicit spacing
   * rules (defaults to {@code false} when unspecified).
   */
  public boolean isCoupledDiffPairRoutingEnabled() {
    return Boolean.TRUE.equals(this.coupledDiffPairRouting);
  }

  /** Enables or disables coupled differential-pair routing and fires a property change event. */
  public void setCoupledDiffPairRoutingEnabled(Boolean value) {
    Boolean oldValue = this.coupledDiffPairRouting;
    this.coupledDiffPairRouting = value;
    if (pcs != null) {
      pcs.firePropertyChange("coupledDiffPairRouting", oldValue, value);
    }
  }

  /** Returns whether differential-pair auto-detection during board setup is enabled. */
  public boolean isAutoDetectDiffPairsEnabled() {
    return Boolean.TRUE.equals(this.autoDetectDiffPairs);
  }

  /** Enables or disables differential-pair auto-detection and fires a property change event. */
  public void setAutoDetectDiffPairsEnabled(Boolean value) {
    Boolean oldValue = this.autoDetectDiffPairs;
    this.autoDetectDiffPairs = value;
    if (pcs != null) {
      pcs.firePropertyChange("autoDetectDiffPairs", oldValue, value);
    }
  }

  /** Returns the target differential impedance in ohms, or {@code null} when unset. */
  public Double getDiffPairTargetImpedanceOhms() {
    return this.diffPairTargetImpedanceOhms;
  }

  /** Sets the target differential impedance in ohms and fires a property change event. */
  public void setDiffPairTargetImpedanceOhms(Double value) {
    Double oldValue = this.diffPairTargetImpedanceOhms;
    this.diffPairTargetImpedanceOhms = value;
    if (pcs != null) {
      pcs.firePropertyChange("diffPairTargetImpedanceOhms", oldValue, value);
    }
  }

  /** Returns the configured stackup preset name, or {@code null} when unset. */
  public String getStackupProfile() {
    return this.stackupProfile;
  }

  /** Sets the stackup preset name and fires a property change event. */
  public void setStackupProfile(String value) {
    String oldValue = this.stackupProfile;
    this.stackupProfile = value;
    if (pcs != null) {
      pcs.firePropertyChange("stackupProfile", oldValue, value);
    }
  }

  /** Returns the maximum number of optimizer passes, or null if not configured. */
  public Integer getOptimizerMaxPasses() {
    return optimizer != null ? optimizer.maxPasses : null;
  }

  /** Sets the maximum number of optimizer passes and fires a property change event. */
  public void setOptimizerMaxPasses(Integer value) {
    Integer oldValue = this.optimizer != null ? this.optimizer.maxPasses : null;
    if (this.optimizer == null) {
      this.optimizer = new OptimizerSettings();
    }
    this.optimizer.maxPasses = value;
    if (pcs != null) {
      pcs.firePropertyChange("optimizer.maxPasses", oldValue, value);
    }
  }

  /** Returns the optimizer patience preset, or null if not configured. */
  public OptimizerPatience getOptimizerPatience() {
    return optimizer != null ? optimizer.patience : null;
  }

  /** Sets the optimizer patience preset and fires a property change event. */
  public void setOptimizerPatience(OptimizerPatience value) {
    OptimizerPatience oldValue = this.optimizer != null ? this.optimizer.patience : null;
    if (this.optimizer == null) {
      this.optimizer = new OptimizerSettings();
    }
    this.optimizer.patience = value;
    if (pcs != null) {
      pcs.firePropertyChange("optimizer.patience", oldValue, value);
    }
  }

  /** Returns whether the fanout pre-pass should run. */
  public boolean getRunFanout() {
    return fanout != null && fanout.enabled != null ? fanout.enabled : true;
  }

  /** Returns whether the fanout pre-pass should run. */
  public boolean isFanoutEnabled() {
    return fanout != null && Boolean.TRUE.equals(fanout.enabled);
  }

  /** Enables or disables the fanout pre-pass. */
  public void setFanoutEnabled(Boolean value) {
    if (this.fanout == null) {
      this.fanout = new FanoutSettings();
    }
    Boolean oldValue = this.fanout.enabled;
    this.fanout.enabled = value;
    if (pcs != null) {
      pcs.firePropertyChange("fanout.enabled", oldValue, value);
    }
  }

  /** Returns whether the autorouter may place vias. */
  public boolean getViasAllowed() {
    return viasAllowed != null ? viasAllowed : true;
  }

  /** Returns the cost assigned to regular vias. */
  public int getViaCosts() {
    return scoring != null && scoring.viaCosts != null ? scoring.viaCosts : 1;
  }

  /** Sets the cost assigned to regular vias. */
  public void setViaCosts(int value) {
    if (scoring == null) {
      scoring = new RoutingCostSettings();
    }
    scoring.viaCosts = Math.max(value, 1);
  }

  /** Returns the cost assigned to vias connecting to a plane. */
  public int getPlaneViaCosts() {
    return scoring != null && scoring.planeViaCosts != null ? scoring.planeViaCosts : 1;
  }

  /** Sets the cost assigned to vias connecting to a plane. */
  public void setPlaneViaCosts(int value) {
    if (scoring == null) {
      scoring = new RoutingCostSettings();
    }
    scoring.planeViaCosts = Math.max(value, 1);
  }

  /** Returns the explicit list of power-plane net names, or empty array if none configured. */
  public String[] getPlaneNets() {
    return planeNets != null ? planeNets.clone() : new String[0];
  }

  /** Sets the explicit list of power-plane net names. */
  public void setPlaneNets(String[] value) {
    String[] old = this.planeNets;
    this.planeNets = value != null ? value.clone() : null;
    if (pcs != null) {
      pcs.firePropertyChange("planeNets", old, this.planeNets);
    }
  }

  /** Returns the explicit list of power net names, or empty array if none configured. */
  public String[] getPowerNets() {
    return powerNets != null ? powerNets.clone() : new String[0];
  }

  /** Sets the explicit list of power net names. */
  public void setPowerNets(String[] value) {
    String[] old = this.powerNets;
    this.powerNets = value != null ? value.clone() : null;
    if (pcs != null) {
      pcs.firePropertyChange("powerNets", old, this.powerNets);
    }
  }

  /** Returns the explicit list of ground net names, or empty array if none configured. */
  public String[] getGroundNets() {
    return groundNets != null ? groundNets.clone() : new String[0];
  }

  /** Sets the explicit list of ground net names. */
  public void setGroundNets(String[] value) {
    String[] old = this.groundNets;
    this.groundNets = value != null ? value.clone() : null;
    if (pcs != null) {
      pcs.firePropertyChange("groundNets", old, this.groundNets);
    }
  }

  /** Returns whether conduction areas (copper pours) act as obstacles, or null if unconfigured. */
  public Boolean getPlaneAsObstacle() {
    return planeAsObstacle;
  }

  /** Returns whether conduction areas act as obstacles (false by default for copper pours). */
  public boolean isPlaneAsObstacle() {
    return Boolean.TRUE.equals(planeAsObstacle);
  }

  /** Sets whether conduction areas act as obstacles. */
  public void setPlaneAsObstacle(Boolean value) {
    Boolean old = this.planeAsObstacle;
    this.planeAsObstacle = value;
    if (pcs != null) {
      pcs.firePropertyChange("planeAsObstacle", old, value);
    }
  }

  /**
   * Enables or disables routing on one layer.
   *
   * @param layer layer index to update
   * @param value whether routing is enabled on the layer
   */
  public void setLayerActive(int layer, boolean value) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn(
          "AutorouteSettings.set_layer_active: layer="
              + layer
              + " out of range [0.."
              + (this.getLayerCount() - 1)
              + "]");
      return;
    }
    if (layers[layer] == null) {
      layers[layer] = new LayerSettings();
    }
    layers[layer].routable = value;
  }

  /**
   * Returns whether routing is enabled on one layer.
   *
   * @param layer layer index to query
   * @return whether routing is enabled on the layer
   */
  public boolean getLayerActive(int layer) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn(
          "AutorouteSettings.get_layer_active: layer="
              + layer
              + " out of range [0.."
              + (this.getLayerCount() - 1)
              + "]");
      return false;
    }
    if (layers[layer] == null) {
      return true;
    }
    return layers[layer].routable != null ? layers[layer].routable : true;
  }

  /**
   * Sets the bend cost for one layer.
   *
   * @param layer layer index to update
   * @param value bend cost to store
   */
  public void setBendCost(int layer, double value) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn("RouterSettings.set_bend_cost: layer out of range");
      return;
    }
    if (layers[layer] == null) {
      layers[layer] = new LayerSettings();
    }
    layers[layer].bendCost = Math.max(MIN_BEND_COST, Math.min(MAX_BEND_COST, value));
  }

  /**
   * Returns the effective bend cost for one layer.
   *
   * @param layer layer index to query
   * @return effective bend cost
   */
  public double getBendCost(int layer) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn("RouterSettings.get_bend_cost: layer out of range");
      return 0.0;
    }
    if (layers[layer] == null || layers[layer].bendCost == null) {
      return scoring != null && scoring.defaultBendCost != null
          ? Math.max(MIN_BEND_COST, Math.min(MAX_BEND_COST, scoring.defaultBendCost))
          : 0.0;
    }
    return layers[layer].bendCost;
  }

  /**
   * Sets the preferred routing direction for one layer.
   *
   * @param layer layer index to update
   * @param value whether the preferred direction is horizontal
   */
  public void setPreferredDirectionIsHorizontal(int layer, boolean value) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn(
          "AutorouteSettings.set_preferred_direction_is_horizontal: layer="
              + layer
              + " out of range [0.."
              + (this.getLayerCount() - 1)
              + "]");
      return;
    }
    if (layers[layer] == null) {
      layers[layer] = new LayerSettings();
    }
    layers[layer].preferredDirectionHorizontal = value;
  }

  /**
   * Returns the preferred routing direction for one layer.
   *
   * @param layer layer index to query
   * @return whether the preferred direction is horizontal
   */
  public boolean getPreferredDirectionIsHorizontal(int layer) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn(
          "AutorouteSettings.get_preferred_direction_is_horizontal: layer="
              + layer
              + " out of range [0.."
              + (this.getLayerCount() - 1)
              + "]");
      return false;
    }
    if (layers[layer] == null) {
      return layer % 2 == 1;
    }
    return layers[layer].preferredDirectionHorizontal != null
        ? layers[layer].preferredDirectionHorizontal
        : (layer % 2 == 1);
  }

  /**
   * Sets the preferred-direction trace cost for one layer.
   *
   * @param layer layer index to update
   * @param value trace cost to store
   */
  public void setPreferredDirectionTraceCosts(int layer, double value) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn("AutorouteSettings.set_preferred_direction_trace_costs: layer out of range");
      return;
    }
    if (scoring == null) {
      scoring = new RoutingCostSettings();
    }
    if (scoring.preferredDirectionTraceCost == null
        || scoring.preferredDirectionTraceCost.length != this.getLayerCount()) {
      scoring.preferredDirectionTraceCost = new double[this.getLayerCount()];
    }
    scoring.preferredDirectionTraceCost[layer] = Math.max(value, 0.1);
    if (layers != null && layer < layers.length && layers[layer] != null) {
      layers[layer].preferredDirectionTraceCost = scoring.preferredDirectionTraceCost[layer];
    }
    boardSpecificTraceCostsApplied = true;
  }

  /**
   * Returns the preferred-direction trace cost for one layer.
   *
   * @param layer layer index to query
   * @return preferred-direction trace cost
   */
  public double getPreferredDirectionTraceCosts(int layer) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn("AutorouteSettings.get_preferred_direction_trace_costs: layer out of range");
      return 0;
    }
    if (layers != null
        && layer < layers.length
        && layers[layer] != null
        && layers[layer].preferredDirectionTraceCost != null) {
      return layers[layer].preferredDirectionTraceCost;
    }
    if (scoring == null
        || scoring.preferredDirectionTraceCost == null
        || layer >= scoring.preferredDirectionTraceCost.length) {
      return 1.0;
    }
    return scoring.preferredDirectionTraceCost[layer];
  }

  /**
   * Returns the against-preferred-direction trace cost for one layer.
   *
   * @param layer layer index to query
   * @return against-preferred-direction trace cost
   */
  public double getAgainstPreferredDirectionTraceCosts(int layer) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn(
          "AutorouteSettings.get_against_preferred_direction_trace_costs: layer out of range");
      return 0;
    }
    if (layers != null
        && layer < layers.length
        && layers[layer] != null
        && layers[layer].undesiredDirectionTraceCost != null) {
      return layers[layer].undesiredDirectionTraceCost;
    }
    if (scoring == null
        || scoring.undesiredDirectionTraceCost == null
        || layer >= scoring.undesiredDirectionTraceCost.length) {
      return 1.0;
    }
    return scoring.undesiredDirectionTraceCost[layer];
  }

  /**
   * Returns the trace cost for horizontal movement on one layer.
   *
   * @param layer layer index to query
   * @return horizontal trace cost
   */
  public double getHorizontalTraceCosts(int layer) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn("AutorouteSettings.get_preferred_direction_trace_costs: layer out of range");
      return 0;
    }
    double result;
    if (getPreferredDirectionIsHorizontal(layer)) {
      result = getPreferredDirectionTraceCosts(layer);
    } else {
      result = getAgainstPreferredDirectionTraceCosts(layer);
    }
    return result;
  }

  /**
   * Sets the against-preferred-direction trace cost for one layer.
   *
   * @param layer layer index to update
   * @param value trace cost to store
   */
  public void setAgainstPreferredDirectionTraceCosts(int layer, double value) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn(
          "AutorouteSettings.set_against_preferred_direction_trace_costs: layer out of range");
      return;
    }
    if (scoring == null) {
      scoring = new RoutingCostSettings();
    }
    if (scoring.undesiredDirectionTraceCost == null
        || scoring.undesiredDirectionTraceCost.length != this.getLayerCount()) {
      scoring.undesiredDirectionTraceCost = new double[this.getLayerCount()];
    }
    scoring.undesiredDirectionTraceCost[layer] = Math.max(value, 0.1);
    if (layers != null && layer < layers.length && layers[layer] != null) {
      layers[layer].undesiredDirectionTraceCost = scoring.undesiredDirectionTraceCost[layer];
    }
    boardSpecificTraceCostsApplied = true;
  }

  /**
   * Returns the trace cost for vertical movement on one layer.
   *
   * @param layer layer index to query
   * @return vertical trace cost
   */
  public double getVerticalTraceCosts(int layer) {
    if (layer < 0 || layer >= this.getLayerCount()) {
      FRLogger.warn(
          "AutorouteSettings.get_against_preferred_direction_trace_costs: layer out of range");
      return 0;
    }
    double result;
    if (getPreferredDirectionIsHorizontal(layer)) {
      result = getAgainstPreferredDirectionTraceCosts(layer);
    } else {
      result = getPreferredDirectionTraceCosts(layer);
    }
    return result;
  }

  /** Returns per-layer horizontal and vertical trace-cost factors. */
  public AutorouteControl.ExpansionCostFactor[] getTraceCosts() {
    if (scoring == null || scoring.preferredDirectionTraceCost == null) {
      return new AutorouteControl.ExpansionCostFactor[0];
    }
    AutorouteControl.ExpansionCostFactor[] result =
        new AutorouteControl.ExpansionCostFactor[scoring.preferredDirectionTraceCost.length];
    for (int i = 0; i < result.length; i++) {
      result[i] =
          new AutorouteControl.ExpansionCostFactor(
              getHorizontalTraceCosts(i), getVerticalTraceCosts(i));
    }
    return result;
  }

  /** Returns whether automatic trace neckdown is enabled. */
  public boolean getAutomaticNeckdown() {
    return this.automaticNeckdown != null && this.automaticNeckdown;
  }

  /** Sets whether automatic trace neckdown is enabled. */
  public void setAutomaticNeckdown(boolean value) {
    this.automaticNeckdown = value;
  }

  /**
   * Applies explicitly populated values from another settings object.
   *
   * @param settings source settings whose non-null values should be copied
   * @return number of fields changed
   */
  public int applyNewValuesFrom(RouterSettings settings) {
    if (settings == null) {
      FRLogger.warn("Attempted to apply null settings, skipping");
      return 0;
    }

    int changedCount = ReflectionUtil.copyFields(settings, this);

    // Fire property change events for key properties to update GUI
    // Note: We fire events even if values didn't change to ensure GUI is in sync
    if (pcs != null) {
      pcs.firePropertyChange(
          "maxPasses", null, this.autorouter != null ? this.autorouter.maxPasses : null);
      pcs.firePropertyChange("maxThreads", null, this.maxThreads);
      pcs.firePropertyChange("jobTimeoutString", null, this.jobTimeoutString);
      pcs.firePropertyChange(
          "enabled", null, this.autorouter != null ? this.autorouter.enabled : null);
      pcs.firePropertyChange(
          "optimizer.enabled", null, this.optimizer != null ? this.optimizer.enabled : null);
      pcs.firePropertyChange(
          "optimizer.maxPasses", null, this.optimizer != null ? this.optimizer.maxPasses : null);
      pcs.firePropertyChange(
          "optimizer.patience", null, this.optimizer != null ? this.optimizer.patience : null);
      pcs.firePropertyChange(
          "fanout.enabled", null, this.fanout != null ? this.fanout.enabled : null);
      pcs.firePropertyChange(
          "decoupling.enabled", null, this.decoupling != null ? this.decoupling.enabled : null);
    }

    return changedCount;
  }

  /**
   * Validates and normalizes values that affect routing execution, verifying board-specific
   * references such as net class exclusions if a board is provided.
   *
   * @param board routing board to validate against, or {@code null} if only static validation is
   *     needed
   */
  public void validateAgainstBoard(RoutingBoard board) {
    this.validationWarnings = new ArrayList<>();

    // Validate maxPasses (0 means no limit)
    if (this.autorouter != null && this.autorouter.maxPasses != null) {
      if (this.autorouter.maxPasses < 0
          || (this.autorouter.maxPasses > 9999 && this.autorouter.maxPasses != Integer.MAX_VALUE)) {
        int invalid = this.autorouter.maxPasses;
        int clamped = invalid < 0 ? 0 : 9999;
        String warning =
            "Invalid maxPasses value: "
                + invalid
                + ", clamping to "
                + clamped
                + (clamped == 0 ? " (no limit)" : "");
        FRLogger.warn(warning);
        this.validationWarnings.add(warning);
        this.autorouter.maxPasses = clamped;
      }
    }

    // Validate maxThreads if explicitly specified (0 means no limit - handled during normalization)
    int availableProcessors = Runtime.getRuntime().availableProcessors();
    if (this.maxThreads != null) {
      if (this.maxThreads < 0) {
        String warning =
            "Invalid maxThreads value: " + this.maxThreads + ", using " + defaultMaxThreads();
        FRLogger.warn(warning);
        this.validationWarnings.add(warning);
        this.maxThreads = defaultMaxThreads();
      } else if (this.maxThreads > availableProcessors) {
        String warning =
            "Invalid maxThreads value: " + this.maxThreads + ", capping at " + availableProcessors;
        FRLogger.warn(warning);
        this.validationWarnings.add(warning);
        this.maxThreads = availableProcessors;
      }
    }

    // Validate tracePullTightAccuracy
    if (this.tracePullTightAccuracy != null && this.tracePullTightAccuracy < 1) {
      String warning =
          "Invalid tracePullTightAccuracy value: "
              + this.tracePullTightAccuracy
              + ", using default 500";
      FRLogger.warn(warning);
      this.validationWarnings.add(warning);
      this.tracePullTightAccuracy = 500;
    }

    // Validate layer costs and bounds
    if (this.layers != null) {
      for (int i = 0; i < this.layers.length; i++) {
        LayerSettings layer = this.layers[i];
        if (layer == null) {
          continue;
        }
        if (layer.bendCost != null
            && (layer.bendCost < MIN_BEND_COST || layer.bendCost > MAX_BEND_COST)) {
          double clamped = Math.max(MIN_BEND_COST, Math.min(MAX_BEND_COST, layer.bendCost));
          String warning =
              "Layer "
                  + i
                  + " bendCost "
                  + layer.bendCost
                  + " out of range ["
                  + MIN_BEND_COST
                  + ", "
                  + MAX_BEND_COST
                  + "], clamped to "
                  + clamped;
          FRLogger.warn(warning);
          this.validationWarnings.add(warning);
          layer.bendCost = clamped;
        }
        if (layer.preferredDirectionTraceCost != null && layer.preferredDirectionTraceCost < 0.1) {
          String warning =
              "Layer "
                  + i
                  + " preferredDirectionTraceCost "
                  + layer.preferredDirectionTraceCost
                  + " below 0.1, clamped to 0.1";
          FRLogger.warn(warning);
          this.validationWarnings.add(warning);
          layer.preferredDirectionTraceCost = 0.1;
        }
        if (layer.undesiredDirectionTraceCost != null && layer.undesiredDirectionTraceCost < 0.1) {
          String warning =
              "Layer "
                  + i
                  + " undesiredDirectionTraceCost "
                  + layer.undesiredDirectionTraceCost
                  + " below 0.1, clamped to 0.1";
          FRLogger.warn(warning);
          this.validationWarnings.add(warning);
          layer.undesiredDirectionTraceCost = 0.1;
        }
      }
    }

    // Validate ignoreNetClasses against board
    if (board != null
        && board.rules != null
        && board.rules.netClasses != null
        && this.autorouter != null) {
      String[][] lists = {this.autorouter.ignoreNetClasses, this.autorouter.priorityNetClasses};
      String[] keys = {"ignoreNetClasses", "priorityNetClasses"};
      for (int k = 0; k < lists.length; k++) {
        List<String> unknown = new ArrayList<>();
        resolveNetClasses(board.rules, lists[k], unknown);
        for (String netClassName : unknown) {
          String warning =
              "Unknown net class '"
                  + netClassName
                  + "' specified in "
                  + keys[k]
                  + " (not present on board)";
          FRLogger.warn(warning);
          this.validationWarnings.add(warning);
        }
      }
    }
  }

  /** Validates and normalizes values that affect routing execution. */
  public void validate() {
    validateAgainstBoard(null);
  }
}
