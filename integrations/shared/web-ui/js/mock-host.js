/**
 * In-browser mock host for standalone Shared Web UI development and testing (?mock=1).
 */

const SAMPLE_SCHEMA = {
  type: "object",
  properties: {
    max_threads: {
      type: "integer",
      description: "Maximum worker threads across routing stages",
      default: 4,
      "x-ui": { tier: "basic", group: "general", label: "Max Threads" },
    },
    allowed_via_types: {
      type: "boolean",
      description: "Allow vias during routing",
      default: true,
      "x-ui": { tier: "basic", group: "general", label: "Allowed Via Types" },
    },
    plane_as_obstacle: {
      type: "boolean",
      description: "Treat copper pours as obstacles for foreign traces",
      default: false,
      "x-ui": { tier: "basic", group: "general", label: "Plane As Obstacle" },
    },
    copper_to_edge_clearance_um: {
      type: "number",
      description: "Minimum clearance from copper to board edge",
      default: 250.0,
      "x-ui": { tier: "basic", group: "general", label: "Copper To Edge Clearance (um)", unit: "um" },
    },
    autorouter: {
      type: "object",
      properties: {
        enabled: {
          type: "boolean",
          description: "Run batch autorouter stage",
          default: true,
          "x-ui": { tier: "basic", group: "autorouter", label: "Enabled" },
        },
        max_passes: {
          type: "integer",
          description: "Maximum autorouter passes (0 = unlimited)",
          default: 20,
          "x-ui": { tier: "basic", group: "autorouter", label: "Max Passes" },
        },
        stagnation_pass_limit: {
          type: "integer",
          description: "Stop after N passes without score improvement",
          default: 10,
          "x-ui": { tier: "advanced", group: "autorouter", label: "Stagnation Pass Limit" },
        },
      },
    },
    optimizer: {
      type: "object",
      properties: {
        enabled: {
          type: "boolean",
          description: "Run post-route optimizer",
          default: true,
          "x-ui": { tier: "basic", group: "optimizer", label: "Enabled" },
        },
        patience: {
          type: "string",
          enum: ["BALANCED", "PATIENT", "EXHAUSTIVE"],
          description: "Optimizer patience preset",
          default: "BALANCED",
          "x-ui": { tier: "basic", group: "optimizer", label: "Patience" },
        },
      },
    },
    decoupling: {
      type: "object",
      properties: {
        enabled: {
          type: "boolean",
          description: "Run decoupling capacitor pre-routing pass",
          default: false,
          "x-ui": { tier: "basic", group: "decoupling", label: "Enabled" },
        },
        lock_mode: {
          type: "string",
          enum: ["NONE", "SOFT", "HARD"],
          description: "Locking mode applied to routed decoupling straps and vias",
          default: "SOFT",
          "x-ui": { tier: "basic", group: "decoupling", label: "Lock Mode" },
        },
        max_owner_radius_mm: {
          type: "number",
          description: "Maximum search radius between a decoupling capacitor and an IC pin",
          default: 5.0,
          "x-ui": { tier: "advanced", group: "decoupling", label: "Max Owner Radius (mm)", unit: "mm" },
        },
        power_nets: {
          type: "array",
          items: { type: "string" },
          description: "Explicit net names to treat as power supply rails",
          default: [],
          "x-ui": { tier: "advanced", group: "decoupling", label: "Power Nets" },
        },
        ground_nets: {
          type: "array",
          items: { type: "string" },
          description: "Explicit net names to treat as ground / return nets",
          default: [],
          "x-ui": { tier: "advanced", group: "decoupling", label: "Ground Nets" },
        },
      },
    },
    coupled_diff_pair_routing: {
      type: "boolean",
      description: "Enable coupled virtual-trunk routing for registered differential pairs",
      default: false,
      "x-ui": { tier: "basic", group: "differential_pairs", label: "Coupled Diff Pair Routing" },
    },
    auto_detect_diff_pairs: {
      type: "boolean",
      description: "Automatically detect differential pairs from net names during board setup",
      default: false,
      "x-ui": { tier: "basic", group: "differential_pairs", label: "Auto Detect Diff Pairs" },
    },
    diff_pair_target_impedance_ohms: {
      type: "number",
      description: "Optional target differential impedance in ohms (e.g. 90 or 100)",
      "x-ui": { tier: "basic", group: "differential_pairs", label: "Diff Pair Target Impedance (ohms)", unit: "ohm" },
    },
    stackup_profile: {
      type: "string",
      description: "Stackup preset name (auto, 2layer, 4layer, or 6layer)",
      "x-ui": { tier: "advanced", group: "differential_pairs", label: "Stackup Profile" },
    },
    length_tuning: {
      type: "boolean",
      description: "Perform post-route trace length tuning and differential pair skew equalization",
      default: false,
      "x-ui": { tier: "basic", group: "length_tuning", label: "Length Tuning" },
    },
  },
};

export class MockBridgeHost {
  constructor(onMessage) {
    this.onMessage = onMessage;
    this.timer = null;
    this.pass = 0;
    this.paused = false;
    this.savedSettings = {};
  }

  connect() {
    setTimeout(() => {
      this.emit("host.init", {
        protocol_version: 1,
        host_eda: "Mock EDA",
        host_version: "10.0.2",
        freerouting_version: "2.7.0-dev",
        theme: "dark",
        state: "idle",
        board: {
          name: "MockBoard",
          layers: [
            { index: 0, name: "F.Cu", type: "signal" },
            { index: 1, name: "B.Cu", type: "signal" },
          ],
          nets: ["GND", "VCC", "SDA", "SCL", "USB_DP", "USB_DM"],
          components: ["U1", "R1", "R2", "C1"],
          selected_nets: [],
          selected_components: [],
        },
        router_settings_schema: SAMPLE_SCHEMA,
        router_settings_defaults: {
          max_threads: 4,
          allowed_via_types: true,
          plane_as_obstacle: false,
          copper_to_edge_clearance_um: 250.0,
          autorouter: { enabled: true, max_passes: 20, stagnation_pass_limit: 10 },
          optimizer: { enabled: true, patience: "BALANCED" },
          decoupling: { enabled: false, lock_mode: "SOFT", max_owner_radius_mm: 5.0, power_nets: [], ground_nets: [] },
          coupled_diff_pair_routing: false,
          auto_detect_diff_pairs: false,
          length_tuning: false,
        },
        saved_settings: this.savedSettings,
        plugin_settings: { dev_mode: true, live_preview: true, preview_max_hz: 5 },
      });

      this.emit("host.update_available", {
        current_version: "v2.7.0",
        latest_version: "v2.7.1",
        release_url: "https://github.com/freerouting/freerouting/releases/latest",
      });
    }, 30);
  }

  send(type, payload = {}) {
    switch (type) {
      case "ui.ready":
        break;
      case "route.start":
        this.startRouting();
        break;
      case "route.pause":
        this.paused = true;
        this.emit("host.state", { state: "paused", message: "Routing paused." });
        break;
      case "route.resume":
        this.paused = false;
        this.emit("host.state", { state: "routing", message: "Routing resumed..." });
        break;
      case "route.stop_keep_best":
        this.stopWithBest();
        break;
      case "route.abort":
        this.clearTimer();
        this.emit("host.state", { state: "idle", message: "Routing aborted." });
        break;
      case "route.discard":
        this.emit("host.log", { level: "INFO", message: "Restored original board." });
        this.emit("host.state", { state: "idle", message: "Restored original board.", can_discard: false });
        break;
      case "settings.save":
        this.savedSettings = payload.settings || {};
        this.emit("host.log", { level: "INFO", message: "Saved project settings." });
        break;
      case "settings.reset":
        this.savedSettings = {};
        this.emit("host.log", { level: "INFO", message: "Reset settings to defaults." });
        break;
      case "diagnostics.export":
        this.emit("host.diagnostics", {
          bundle: { host_eda: "Mock EDA", freerouting_version: "2.7.0-dev", mode: "mock" },
        });
        break;
      default:
        break;
    }
  }

  startRouting() {
    this.clearTimer();
    this.pass = 0;
    this.paused = false;
    this.emit("host.state", { state: "routing", message: "Routing started..." });
    this.emit("host.log", { level: "INFO", message: "Mock routing started." });

    this.timer = setInterval(() => {
      if (this.paused) {
        return;
      }
      this.pass += 1;
      const unrouted = Math.max(0, 6 - this.pass);
      this.emit("host.progress", {
        stage: "routing",
        pass: this.pass,
        unrouted,
        board_score: 750.0 + this.pass * 41.25,
        elapsed_seconds: this.pass * 0.6,
      });
      this.emit("host.log", {
        level: "INFO",
        message: `Pass #${this.pass} finished (${unrouted} unrouted).`,
      });

      if (unrouted === 0) {
        this.clearTimer();
        this.emit("host.completed", {
          status: "completed",
          completed: true,
          drc_clean: true,
          unrouted_connections: 0,
          clearance_violation_count: 0,
          vias: this.pass * 2,
          trace_length_mm: 24.5 + this.pass * 3.1,
          execution_time_ms: this.pass * 600,
          auto_applied: true,
        });
        this.emit("host.state", {
          state: "idle",
          message: "Routing complete and applied to board.",
          can_discard: true,
        });
      }
    }, 600);
  }

  stopWithBest() {
    this.clearTimer();
    this.emit("host.completed", {
      status: "cancelled",
      completed: false,
      drc_clean: true,
      unrouted_connections: Math.max(1, 6 - this.pass),
      clearance_violation_count: 0,
      vias: this.pass * 2,
      trace_length_mm: 24.5 + this.pass * 3.1,
      execution_time_ms: this.pass * 600,
      auto_applied: true,
    });
    this.emit("host.state", {
      state: "idle",
      message: "Stopped. Best checkpoint applied to board.",
      can_discard: true,
    });
  }

  clearTimer() {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  emit(type, payload) {
    this.onMessage({ type, payload });
  }
}
