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
      case "route.apply":
        this.emit("host.log", { level: "INFO", message: "Applied routed traces and vias." });
        this.emit("host.state", { state: "idle", message: "Applied to board." });
        break;
      case "route.discard":
        this.emit("host.log", { level: "INFO", message: "Discarded pending routing." });
        this.emit("host.state", { state: "idle", message: "Discarded changes." });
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
        clearance_violations: 0,
        vias: this.pass * 2,
        trace_length_mm: 24.5 + this.pass * 3.1,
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
          auto_applied: false,
        });
        this.emit("host.state", {
          state: "pending_apply",
          message: "Routing complete. Click Apply to Board or Discard.",
          can_apply: true,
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
      auto_applied: false,
    });
    this.emit("host.state", {
      state: "pending_apply",
      message: "Stopped. Best checkpoint ready to Apply or Discard.",
      can_apply: true,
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
