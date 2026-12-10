import { BridgeTransport } from "./transport.js";
import { DashboardController } from "./dashboard.js";
import { ScopePicker } from "./scope-picker.js";
import { copyDiagnosticsBundle } from "./diagnostics.js";
import {
  deleteNestedValue,
  renderLayerTable,
  renderSettingsForm,
  setNestedValue,
} from "./schema-form.js";

const DONATE_URL_BASE = "https://www.freerouting.app/donate.html";

function buildDonateUrl(medium) {
  return `${DONATE_URL_BASE}?utm_source=plugin&utm_medium=${encodeURIComponent(medium)}&utm_campaign=donate`;
}

function applyTheme(theme) {
  const normalized = theme === "light" ? "light" : "dark";
  document.documentElement.dataset.theme = normalized;
  try {
    localStorage.setItem("freerouting.theme", normalized);
  } catch {
    // ignore storage restrictions
  }
}

function initApp() {
  const transport = new BridgeTransport();
  const dashboard = new DashboardController(document);
  const scopePicker = new ScopePicker(document.getElementById("scope-container"));

  const state = {
    schema: null,
    defaults: {},
    values: {},
    board: {},
    filterText: "",
  };

  // Restore saved theme preference
  try {
    const savedTheme = localStorage.getItem("freerouting.theme");
    if (savedTheme) {
      applyTheme(savedTheme);
    }
  } catch {
    // ignore
  }

  document.getElementById("theme-toggle-btn").addEventListener("click", () => {
    const next = document.documentElement.dataset.theme === "light" ? "dark" : "light";
    applyTheme(next);
  });

  // Tab switching
  const tabBtns = document.querySelectorAll(".tab-btn");
  const panels = {
    basic: document.getElementById("panel-basic"),
    advanced: document.getElementById("panel-advanced"),
    scope: document.getElementById("panel-scope"),
  };
  tabBtns.forEach((btn) => {
    btn.addEventListener("click", () => {
      tabBtns.forEach((b) => b.classList.remove("active"));
      btn.classList.add("active");
      Object.entries(panels).forEach(([key, panel]) => {
        panel.classList.toggle("hidden", key !== btn.dataset.tab);
      });
    });
  });

  // Search filter
  document.getElementById("settings-search").addEventListener("input", (e) => {
    state.filterText = e.target.value;
    rerenderSettings();
  });

  function rerenderSettings() {
    if (!state.schema) {
      return;
    }
    renderSettingsForm({
      basicContainer: document.getElementById("basic-settings-container"),
      advancedContainer: document.getElementById("advanced-settings-container"),
      schema: state.schema,
      defaults: state.defaults,
      values: state.values,
      filterText: state.filterText,
      onChange: (path, newValue) => {
        if (newValue === undefined) {
          deleteNestedValue(state.values, path);
        } else {
          setNestedValue(state.values, path, newValue);
        }
        rerenderSettings();
      },
    });
    renderLayerTable(
      document.getElementById("layer-settings-container"),
      state.board?.layers || [],
      state.values,
      (layers) => {
        state.values.layers = layers;
      }
    );
  }

  // Control buttons
  document.getElementById("btn-start").addEventListener("click", () => {
    document.getElementById("error-banner").classList.add("hidden");
    transport.send("route.start", {
      settings: state.values,
      routing_scope: scopePicker.getScopePayload(),
    });
  });

  document.getElementById("btn-pause").addEventListener("click", () => {
    transport.send(dashboard.state === "paused" ? "route.resume" : "route.pause", {});
  });

  document.getElementById("btn-stop-keep").addEventListener("click", () => {
    transport.send("route.stop_keep_best", {});
  });

  document.getElementById("btn-abort").addEventListener("click", () => {
    transport.send("route.abort", {});
  });

  document.getElementById("btn-apply").addEventListener("click", () => {
    transport.send("route.apply", {});
  });

  document.getElementById("btn-discard").addEventListener("click", () => {
    transport.send("route.discard", {});
  });

  document.getElementById("btn-save-settings").addEventListener("click", () => {
    transport.send("settings.save", { settings: state.values });
  });

  document.getElementById("btn-reset-settings").addEventListener("click", () => {
    state.values = {};
    rerenderSettings();
    transport.send("settings.reset", {});
  });

  document.getElementById("btn-copy-diagnostics").addEventListener("click", () => {
    transport.send("diagnostics.export", {});
  });

  document.getElementById("update-banner-dismiss").addEventListener("click", () => {
    document.getElementById("update-banner").classList.add("hidden");
  });

  document.getElementById("error-banner-dismiss").addEventListener("click", () => {
    document.getElementById("error-banner").classList.add("hidden");
  });

  // Host message handling
  transport.subscribe((msg) => {
    const { type, payload = {} } = msg || {};
    switch (type) {
      case "host.init": {
        const subtitle = document.getElementById("host-subtitle");
        const edaLabel = [payload.host_eda, payload.host_version].filter(Boolean).join(" ");
        const frLabel = payload.freerouting_version ? `Freerouting ${payload.freerouting_version}` : "";
        const boardLabel = payload.board?.name ? `Board: ${payload.board.name}` : "";
        subtitle.textContent = [edaLabel, frLabel, boardLabel].filter(Boolean).join(" · ");

        if (!localStorage.getItem("freerouting.theme") && payload.theme) {
          applyTheme(payload.theme);
        }

        state.board = payload.board || {};
        state.schema = payload.router_settings_schema || null;
        state.defaults = payload.router_settings_defaults || {};
        state.values = structuredClone(payload.saved_settings || {});
        scopePicker.setBoard(state.board);
        rerenderSettings();
        dashboard.setState(payload.state || "idle");
        break;
      }
      case "host.state":
        dashboard.setState(payload.state, payload.message, {
          canApply: payload.can_apply,
          canDiscard: payload.can_discard,
        });
        break;
      case "host.progress":
        dashboard.updateProgress(payload);
        break;
      case "host.completed": {
        dashboard.showCompleted(payload);
        const donateLink = document.getElementById("donate-link");
        donateLink.href = buildDonateUrl("plugin_summary");
        break;
      }
      case "host.update_available": {
        const banner = document.getElementById("update-banner");
        const text = document.getElementById("update-banner-text");
        const link = document.getElementById("update-banner-link");
        text.textContent = `Freerouting ${payload.latest_version} is available (current: ${payload.current_version}).`;
        link.href = payload.release_url || buildDonateUrl("plugin_banner");
        banner.classList.remove("hidden");
        break;
      }
      case "host.log":
        dashboard.appendLog(payload.level, payload.message);
        break;
      case "host.error": {
        const banner = document.getElementById("error-banner");
        document.getElementById("error-banner-title").textContent =
          payload.message || "Routing Error";
        document.getElementById("error-banner-details").textContent = payload.details || "";
        banner.classList.remove("hidden");
        dashboard.appendLog("ERROR", `${payload.message} ${payload.details || ""}`.trim());
        break;
      }
      case "host.diagnostics":
        copyDiagnosticsBundle(payload.bundle || {}).then((copied) => {
          dashboard.appendLog(
            "INFO",
            copied
              ? "Diagnostics copied to clipboard."
              : "Clipboard unavailable; check plugin log folder."
          );
        });
        break;
      default:
        break;
    }
  });

  transport.connect();
}

if (typeof document !== "undefined") {
  initApp();
}
