/**
 * Live routing dashboard, state machine buttons, metrics, and log output.
 */

export function computeButtonStates(
  state,
  { canDiscard = false, supportsRollback = true } = {}
) {
  const isBusy = state === "extracting" || state === "routing" || state === "paused" || state === "stopping" || state === "applying";
  return {
    startDisabled: isBusy,
    pauseDisabled: state !== "routing" && state !== "paused",
    pauseLabel: state === "paused" ? "Resume" : "Pause",
    stopKeepDisabled: state !== "routing" && state !== "paused",
    abortDisabled: state !== "extracting" && state !== "routing" && state !== "paused" && state !== "stopping",
    discardDisabled: !supportsRollback || isBusy || !canDiscard,
  };
}

export class DashboardController {
  constructor(doc) {
    this.doc = doc;
    this.state = "idle";
    this.el = {
      statusLine: doc.getElementById("status-line"),
      spinner: doc.getElementById("status-spinner"),
      btnStart: doc.getElementById("btn-start"),
      btnPlace: doc.getElementById("btn-place"),
      btnPause: doc.getElementById("btn-pause"),
      btnStopKeep: doc.getElementById("btn-stop-keep"),
      btnAbort: doc.getElementById("btn-abort"),
      btnDiscard: doc.getElementById("btn-discard"),
      defaultDiscardTitle: doc.getElementById("btn-discard")?.getAttribute("title") || "Reload original board",
      stage: doc.getElementById("metric-stage"),
      pass: doc.getElementById("metric-pass"),
      unrouted: doc.getElementById("metric-unrouted"),
      score: doc.getElementById("metric-score"),
      elapsed: doc.getElementById("metric-elapsed"),
      logOutput: doc.getElementById("log-output"),
    };
  }

  setState(state, message, flags = {}) {
    this.state = state || "idle";
    if (message) {
      this.el.statusLine.textContent = message;
    }
    const showSpinner =
      this.state === "extracting" ||
      this.state === "routing" ||
      this.state === "stopping" ||
      this.state === "applying";
    if (this.el.spinner) {
      this.el.spinner.classList.toggle("hidden", !showSpinner);
    }

    const btns = computeButtonStates(this.state, flags);
    this.el.btnStart.disabled = btns.startDisabled;
    if (this.el.btnPlace) {
      this.el.btnPlace.disabled = btns.startDisabled;
    }
    this.el.btnPause.disabled = btns.pauseDisabled;
    this.el.btnPause.textContent = btns.pauseLabel;
    this.el.btnStopKeep.disabled = btns.stopKeepDisabled;
    this.el.btnAbort.disabled = btns.abortDisabled;
    this.el.btnDiscard.disabled = btns.discardDisabled;
    if (flags.supportsRollback === false && flags.rollbackUnavailableReason) {
      this.el.btnDiscard.title = flags.rollbackUnavailableReason;
    } else if (this.el.defaultDiscardTitle) {
      this.el.btnDiscard.title = this.el.defaultDiscardTitle;
    }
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
    if (p.board_score !== undefined && p.board_score !== null) {
      this.el.score.textContent = Number(p.board_score).toFixed(2);
    }
    if (p.elapsed_seconds !== undefined) {
      this.el.elapsed.textContent = `${Number(p.elapsed_seconds).toFixed(1)} s`;
    }
  }

  showCompleted(c = {}) {
    if (c.unrouted_connections !== undefined) {
      this.el.unrouted.textContent = String(c.unrouted_connections);
    }
    if (c.board_score !== undefined && c.board_score !== null) {
      this.el.score.textContent = Number(c.board_score).toFixed(2);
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
