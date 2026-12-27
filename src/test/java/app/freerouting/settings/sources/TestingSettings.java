package app.freerouting.settings.sources;

import app.freerouting.settings.OptimizerSettings;
import app.freerouting.settings.RouterSettings;
import app.freerouting.settings.RoutingCostSettings;
import app.freerouting.settings.SettingsSource;

/**
 * Settings source for unit tests. Allows injecting specific settings needed for testing with high
 * priority.
 */
public class TestingSettings implements SettingsSource {

  private final RouterSettings settings;

  /** Creates testing settings with null nested defaults for merge safety. */
  public TestingSettings() {
    this.settings = new RouterSettings();
    // Set complex objects to null to avoid overwriting them with defaults during
    // merge
    // (RouterSettings constructor initializes them)
    this.settings.optimizer = null;
    this.settings.scoring = null;
    // Keep legacy fixture expectations stable unless a test explicitly opts in.
    this.settings.copperToEdgeClearanceUm = 0.0;
    // Fallback and exploration re-route an unfinished board. Tests opt in explicitly.
    this.settings.autorouter.fallbackStrategies = "none";
    this.settings.autorouter.explorePatience = 0;
    this.settings.autorouter.exitStubs = false;
  }

  /** Sets the bend cost for a layer, expanding the layer array if needed. */
  public void setBendCost(int layer, double bendCost) {
    if (this.settings.layers == null) {
      this.settings.setLayerCount(layer + 1);
    } else if (layer >= this.settings.layers.length) {
      this.settings.setLayerCount(layer + 1);
    }
    this.settings.setBendCost(layer, bendCost);
  }

  /** Sets the default bend cost in the scoring settings block. */
  public void setDefaultBendCost(double defaultBendCost) {
    if (this.settings.scoring == null) {
      this.settings.scoring = new RoutingCostSettings();
    }
    this.settings.scoring.defaultBendCost = defaultBendCost;
  }

  /** Sets the cost of a via between two signal layers. */
  public void setViaCosts(int viaCosts) {
    this.settings.setViaCosts(viaCosts);
  }

  /** Sets the cost of a via that drops into a plane of its own net. */
  public void setPlaneViaCosts(int planeViaCosts) {
    this.settings.setPlaneViaCosts(planeViaCosts);
  }

  /** Sets whether blind vias (connecting one outer layer to inner layers) may be placed. */
  public void setBlindViasAllowed(boolean allowed) {
    this.settings.setBlindViasAllowed(allowed);
  }

  /** Sets whether default outer-to-inner blind vias should be synthesized automatically. */
  public void setAutoGenerateBlindVias(boolean enabled) {
    this.settings.setAutoGenerateBlindVias(enabled);
  }

  /** Sets the cost of a blind via. */
  public void setBlindViaCosts(int blindViaCosts) {
    this.settings.setBlindViaCosts(blindViaCosts);
  }

  /** Sets whether buried vias (spanning only inner layers) may be placed. */
  public void setBuriedViasAllowed(boolean allowed) {
    this.settings.setBuriedViasAllowed(allowed);
  }

  /** Sets the cost of a buried via. */
  public void setBuriedViaCosts(int buriedViaCosts) {
    this.settings.setBuriedViaCosts(buriedViaCosts);
  }

  /** Sets whether laser-drilled HDI microvias may be placed. */
  public void setMicroviasAllowed(boolean allowed) {
    this.settings.setMicroviasAllowed(allowed);
  }

  /** Sets whether default HDI microvias should be synthesized automatically. */
  public void setAutoGenerateMicrovias(boolean enabled) {
    this.settings.setAutoGenerateMicrovias(enabled);
  }

  /** Sets whether same-net adjacent microvias may stack coaxially. */
  public void setStackedMicroviasAllowed(boolean allowed) {
    this.settings.setStackedMicroviasAllowed(allowed);
  }

  /** Sets the cost of a microvia. */
  public void setMicroviaCosts(int microviaCosts) {
    this.settings.setMicroviaCosts(microviaCosts);
  }

  /**
   * Drops each plane pad into its plane through its own via (router.autorouter.plane_as_priority).
   */
  public void setPlaneAsPriority(boolean enabled) {
    this.settings.autorouter.planeAsPriority = enabled;
  }

  /** Sets the maximum number of routing items per pass. */
  public void setMaxItems(int maxItems) {
    this.settings.autorouter.maxItems = maxItems;
  }

  /** Sets the maximum routing pass count when not already configured. */
  public void setMaxPasses(int maxPasses) {
    if (this.settings.autorouter.maxPasses == null) {
      this.settings.autorouter.maxPasses = maxPasses;
    }
  }

  /** Sets the job timeout string when not already configured. */
  public void setJobTimeoutString(String jobTimeoutString) {
    if (this.settings.jobTimeoutString == null) {
      this.settings.jobTimeoutString = jobTimeoutString;
    }
  }

  /** Enables or disables fanout routing in the testing settings. */
  public void setFanoutEnabled(boolean enabled) {
    if (this.settings.fanout == null) {
      this.settings.fanout = new app.freerouting.settings.FanoutSettings();
    }
    this.settings.fanout.enabled = enabled;
  }

  /** Enables or disables the autorouter. */
  public void setRouterEnabled(boolean enabled) {
    this.settings.autorouter.enabled = enabled;
  }

  /** Enables or disables fine-pitch exit stubs in the testing settings. */
  public void setExitStubs(Boolean exitStubs) {
    this.settings.autorouter.exitStubs = exitStubs;
  }

  /** Sets the copper-to-edge clearance override used by tests. */
  public void setCopperToEdgeClearanceUm(double copperToEdgeClearanceUm) {
    this.settings.copperToEdgeClearanceUm = copperToEdgeClearanceUm;
  }

  /** Sets the hole clearance override used by tests. */
  public void setHoleClearanceUm(double holeClearanceUm) {
    this.settings.holeClearanceUm = holeClearanceUm;
  }

  /** Sets the neck width override used by tests. */
  public void setNeckWidthUm(double neckWidthUm) {
    this.settings.neckWidthUm = neckWidthUm;
  }

  /** Enables or disables automatic neckdown at pins for the test run. */
  public void setAutomaticNeckdown(boolean enabled) {
    this.settings.automaticNeckdown = enabled;
  }

  /** Enables strict DRC behavior for the test run. */
  public void setStrictDrc(boolean strictDrc) {
    this.settings.strictDrc = strictDrc;
  }

  @Override
  public RouterSettings getSettings() {
    return settings;
  }

  @Override
  public String getSourceName() {
    return "Testing Settings";
  }

  @Override
  public int getPriority() {
    // High priority to override other sources (API is 70)
    return 80;
  }

  /** Sets the router enabled flag when not already configured. */
  public void setEnabled(boolean enabled) {
    if (this.settings.autorouter.enabled == null) {
      this.settings.autorouter.enabled = enabled;
    }
  }

  /** Enables or disables the optimizer phase. */
  public void setOptimizerEnabled(boolean enabled) {
    if (this.settings.optimizer == null) {
      this.settings.optimizer = new OptimizerSettings();
    }
    this.settings.optimizer.enabled = enabled;
  }

  /** Sets the fanout pass limit. */
  public void setFanoutMaxPasses(int maxPasses) {
    if (this.settings.fanout == null) {
      this.settings.fanout = new app.freerouting.settings.FanoutSettings();
    }
    this.settings.fanout.maxPasses = maxPasses;
  }

  /** Sets the fanout item limit. */
  public void setFanoutMaxItems(int maxItems) {
    if (this.settings.fanout == null) {
      this.settings.fanout = new app.freerouting.settings.FanoutSettings();
    }
    this.settings.fanout.maxItems = maxItems;
  }

  /** Sets the optimizer pass limit. */
  public void setOptimizerMaxPasses(int maxPasses) {
    if (this.settings.optimizer == null) {
      this.settings.optimizer = new OptimizerSettings();
    }
    this.settings.optimizer.maxPasses = maxPasses;
  }

  /** Sets the optimizer item limit. */
  public void setOptimizerMaxItems(int maxItems) {
    if (this.settings.optimizer == null) {
      this.settings.optimizer = new OptimizerSettings();
    }
    this.settings.optimizer.maxItems = maxItems;
  }

  /** Sets whether optimizer pre-flight guards are enabled. */
  public void setOptimizerEnablePreflightGuards(boolean enable) {
    if (this.settings.optimizer == null) {
      this.settings.optimizer = new OptimizerSettings();
    }
    this.settings.optimizer.enablePreflightGuards = enable;
  }

  /** Sets the optimizer pass 1 canary max consecutive failures limit. */
  public void setOptimizerMaxConsecutiveFailuresPass1(int maxFailures) {
    if (this.settings.optimizer == null) {
      this.settings.optimizer = new OptimizerSettings();
    }
    this.settings.optimizer.maxConsecutiveFailuresPass1 = maxFailures;
  }
}
