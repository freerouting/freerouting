/**
 * Live routing dashboard, state machine buttons, metrics, and log output.
 */

const STATE_LABELS = {
  idle: "Idle",
  extracting: "Extracting Board",
  routing: "Routing",
  paused: "Paused",
  stopping: "Stopping",
  pending_apply: "Ready to Apply",
  applying: "Applying",
  error: "Error",
};

export function computeButtonStates(state, { canApply = false, canDiscard = false } = {}) {
  const isBusy = state === "extracting" || state === "routing" || state === "paused" || state === "stopping" || state === "applying";
  return {
    startDisabled: isBusy,
    pauseDisabled: state !== "routing" && state !== "paused",
    pauseLabel: state === "paused" ? "Resume" : "Pause",
    stopKeepDisabled: state !== "routing" && state !== "paused",
    abortDisabled: state !== "extracting" && state !== "routing" && state !== "paused" && state !== "stopping",
    applyDisabled: !(state === "pending_apply" || canApply),
    discardDisabled: !(state === "pending_apply" || canDiscard),
  };
}

export class DashboardController {
  constructor(doc) {
    this.doc = doc;
    this.state = "idle";
    this.el = {
      pill: doc.getElementById("state-pill"),
      statusLine: doc.getElementById("status-line"),
      btnStart: doc.getElementById("btn-start"),
      btnPause: doc.getElementById("btn-pause"),
      btnStopKeep: doc.getElementById("btn-stop-keep"),
      btnAbort: doc.getElementById("btn-abort"),
      btnApply: doc.getElementById("btn-apply"),
      btnDiscard: doc.getElementById("btn-discard"),
      stage: doc.getElementById("metric-stage"),
      pass: doc.getElementById("metric-pass"),
      unrouted: doc.getElementById("metric-unrouted"),
      violations: doc.getElementById("metric-violations"),
      vias: doc.getElementById("metric-vias"),
      length: doc.getElementById("metric-length"),
      elapsed: doc.getElementById("metric-elapsed"),
      logOutput: doc.getElementById("log-output"),
    };
  }

  setState(state, message, flags = {}) {
    this.state = state || "idle";
    this.el.pill.dataset.state = this.state;
    this.el.pill.textContent = STATE_LABELS[this.state] || this.state;
    if (message) {
      this.el.statusLine.textContent = message;
    }

    const btns = computeButtonStates(this.state, flags);
    this.el.btnStart.disabled = btns.startDisabled;
    this.el.btnPause.disabled = btns.pauseDisabled;
    this.el.btnPause.textContent = btns.pauseLabel;
    this.el.btnStopKeep.disabled = btns.stopKeepDisabled;
    this.el.btnAbort.disabled = btns.abortDisabled;
    this.el.btnApply.disabled = btns.applyDisabled;
    this.el.btnDiscard.disabled = btns.discardDisabled;
  }

  updateProgress(p = {}) {
    if (p.stage) {
      this.el.stage.textContent = p.stage;
    }
    if (p.pass !== undefined) {
      this.el.pass.textContent = String(p.pass);
    }
    if (p.unrouted !== undefined) {
      this.el.unrouted.textContent = String(p.unrouted);
    }
    if (p.clearance_violations !== undefined) {
      this.el.violations.textContent = String(p.clearance_violations);
    }
    if (p.vias !== undefined) {
      this.el.vias.textContent = String(p.vias);
    }
    if (p.trace_length_mm !== undefined) {
      this.el.length.textContent = `${Number(p.trace_length_mm).toFixed(1)} mm`;
    }
    if (p.elapsed_seconds !== undefined) {
      this.el.elapsed.textContent = `${Number(p.elapsed_seconds).toFixed(1)} s`;
    }
  }

  showCompleted(c = {}) {
    if (c.unrouted_connections !== undefined) {
      this.el.unrouted.textContent = String(c.unrouted_connections);
    }
    if (c.clearance_violation_count !== undefined) {
      this.el.violations.textContent = String(c.clearance_violation_count);
    }
    if (c.vias !== undefined) {
      this.el.vias.textContent = String(c.vias);
    }
    if (c.trace_length_mm !== undefined) {
      this.el.length.textContent = `${Number(c.trace_length_mm).toFixed(1)} mm`;
    }
    if (c.execution_time_ms !== undefined) {
      this.el.elapsed.textContent = `${(Number(c.execution_time_ms) / 1000).toFixed(1)} s`;
    }
  }

  appendLog(level, message) {
    const line = `[${level || "INFO"}] ${message}\n`;
    this.el.logOutput.textContent += line;
    this.el.logOutput.scrollTop = this.el.logOutput.scrollHeight;
  }
}
