package app.freerouting.settings;

import com.google.gson.annotations.SerializedName;
import java.io.Serializable;

/**
 * Configuration for Stage 6 ({@link app.freerouting.core.RoutingStage#SIGNAL_INTEGRITY}) post-route
 * signal-integrity and parallel trace-spreading optimization.
 *
 * <p>All fields are nullable reference types with no inline defaults so {@link SettingsMerger} can
 * layer configuration sources without low-priority sources overriding higher-priority ones.
 */
public class SignalIntegritySettings implements Serializable, Cloneable {

  /** Master enable flag for running the post-route signal-integrity stage. */
  @SerializedName("enabled")
  public Boolean enabled;

  /** Target coarse 2D field grid cell size in millimeters. */
  @SerializedName("grid_resolution_mm")
  public Double gridResolutionMm;

  /** Maximum number of trace-spreading iterations per pass. */
  @SerializedName("max_iterations")
  public Integer maxIterations;

  /** Weight applied to the electrostatic trace repulsion rule (parallel trace spreading). */
  @SerializedName("repulsion_weight")
  public Double repulsionWeight;

  /**
   * Maximum relative wire-length overhead permitted for signal-integrity spreading (e.g., {@code
   * 0.05} allows up to 5% total weighted length increase).
   */
  @SerializedName("max_length_overhead_ratio")
  public Double maxLengthOverheadRatio;

  /**
   * Enables the Tier 4 coupled operators (dead-stub trimming, collective ribbon spreading, antipad
   * avoidance, and degree-2 via nudging) ahead of legacy single-trace spreading.
   */
  @SerializedName("enable_coupled_operators")
  public Boolean enableCoupledOperators;

  /** Creates signal-integrity settings without source-specific values. */
  public SignalIntegritySettings() {}

  @Override
  public SignalIntegritySettings clone() {
    try {
      return (SignalIntegritySettings) super.clone();
    } catch (CloneNotSupportedException e) {
      throw new AssertionError("Clone not supported", e);
    }
  }
}
