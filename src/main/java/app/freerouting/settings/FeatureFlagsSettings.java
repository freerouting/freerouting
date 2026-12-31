package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import java.io.Serializable;

/** Feature toggles controlling optional Freerouting capabilities. */
public class FeatureFlagsSettings implements Serializable {

  /** Whether multi-threaded operations are enabled. Default is false. */
  @SerializedName("multi_threading")
  public boolean multiThreading;

  /** Whether inspection mode is enabled. */
  @SerializedName("inspection_mode")
  public boolean inspectionMode;

  /** Whether the additional menu is shown. */
  @SerializedName(
      value = "other_menu",
      alternate = {"otherMenu"})
  public boolean otherMenu;

  /** Whether completed jobs may be saved. */
  @SerializedName("save_jobs")
  public boolean saveJobs;

  /**
   * Whether offline mode is enabled. When {@code true}, Freerouting makes no outbound network
   * requests (disabling telemetry, version checks, and external calls).
   */
  @SerializedName("offline_mode")
  public boolean offlineMode;

  /**
   * Whether the KiCad files named like a DSN design and lying next to it ({@code
   * <boardname>.kicad_pro}, {@code .kicad_dru}, {@code .kicad_pcb}) are loaded when they are not
   * given with the -de command line argument. Applies to the command line and to the GUI only: the
   * API and the MCP server always route the files they are given, and nothing else. Default is
   * false.
   */
  @SerializedName("load_adjacent_files")
  public boolean loadAdjacentFiles;

  /** Whether post-route trace length tuning is enabled. Default is true. */
  @SerializedName("length_tuning")
  public boolean lengthTuning = true;

  /** Whether coupled differential-pair routing and auto-detection are enabled. Default is true. */
  @SerializedName("diff_pair_routing")
  public boolean diffPairRouting = true;

  /**
   * Whether Pillar 2 isolation, rule-area keepout, and creepage extensions are enabled. Default is
   * true (verified across all 1,067 PCBench boards with zero diffs).
   */
  @SerializedName("isolation_rules")
  public boolean isolationRules = true;

  /**
   * Whether RF reference-plane continuity checks and GCPW guard-corridor rules are enabled. Default
   * is false until verified across PCBench tiers.
   */
  @SerializedName("rf_plane_constraints")
  public boolean rfPlaneConstraints;

  /**
   * Whether post-route ground via fencing/stitching along RF nets is enabled. Default is false
   * until verified across PCBench tiers.
   */
  @SerializedName("ground_via_stitching")
  public boolean groundViaStitching;

  /**
   * Returns whether the global {@code length_tuning} feature flag is enabled. Returns {@code false}
   * when global settings are unavailable or the flag is off.
   */
  public static boolean isLengthTuningEnabled() {
    GlobalSettings gs = GlobalSettings.current();
    return gs != null && gs.featureFlags != null && gs.featureFlags.lengthTuning;
  }

  /**
   * Returns whether the global {@code diff_pair_routing} feature flag is enabled. Returns {@code
   * false} when global settings are unavailable or the flag is off.
   */
  public static boolean isDiffPairRoutingEnabled() {
    GlobalSettings gs = GlobalSettings.current();
    return gs != null && gs.featureFlags != null && gs.featureFlags.diffPairRouting;
  }

  /**
   * Returns whether the global {@code isolation_rules} feature flag is enabled. Returns {@code
   * false} when global settings are unavailable or the flag is off.
   */
  public static boolean isIsolationRulesEnabled() {
    GlobalSettings gs = GlobalSettings.current();
    return gs != null && gs.featureFlags.isolationRules;
  }

  /**
   * Returns whether the global {@code rf_plane_constraints} feature flag is enabled. Returns {@code
   * false} when global settings are unavailable.
   */
  public static boolean isRfPlaneConstraintsEnabled() {
    GlobalSettings gs = GlobalSettings.current();
    return gs != null && gs.featureFlags.rfPlaneConstraints;
  }

  /**
   * Returns whether the global {@code ground_via_stitching} feature flag is enabled. Returns {@code
   * false} when global settings are unavailable.
   */
  public static boolean isGroundViaStitchingEnabled() {
    GlobalSettings gs = GlobalSettings.current();
    return gs != null && gs.featureFlags.groundViaStitching;
  }
}
