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

/** Reads a "Placement progress:" log line of the router. Returns null for other lines. */
export function parsePlacementProgress(message) {
  const marker = "Placement progress: ";
  const at = typeof message === "string" ? message.indexOf(marker) : -1;
  if (at < 0) {
    return null;
  }
  const fields = {};
  for (const part of message.slice(at + marker.length).split("; ")) {
    const eq = part.indexOf("=");
    if (eq > 0) {
      fields[part.slice(0, eq).trim()] = part.slice(eq + 1).trim();
    }
  }
  return fields.round !== undefined && fields.score !== undefined ? fields : null;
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
      placement: doc.getElementById("placement-metrics"),
      placementRound: doc.getElementById("placement-round"),
      placementScore: doc.getElementById("placement-score"),
      placementMissing: doc.getElementById("placement-missing"),
      placementNetworks: doc.getElementById("placement-networks"),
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

  resetPlacement() {
    if (this.el.placement) {
      this.el.placement.classList.add("hidden");
    }
  }

  showPlacement(p) {
    if (!this.el.placement) {
      return;
    }
    this.el.placement.classList.remove("hidden");
    this.el.placementRound.textContent = p.phase ? `${p.round} (${p.phase})` : p.round;
    this.el.placementScore.textContent = p.score;
    this.el.placementMissing.textContent =
      !p.missing || p.missing === "n/a" ? "Not checked" : p.missing;
    this.el.placementNetworks.textContent =
      !p.networks || p.networks === "none" ? "Off" : p.networks;
  }

  appendLog(level, message) {
    const placement = parsePlacementProgress(message);
    if (placement) {
      this.showPlacement(placement);
    }
    const line = `[${level || "INFO"}] ${message}\n`;
    this.el.logOutput.textContent += line;
    this.el.logOutput.scrollTop = this.el.logOutput.scrollHeight;
  }
}
