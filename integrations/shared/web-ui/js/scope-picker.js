/**
 * Routing scope selector (All nets vs selected nets/components + lock unscoped traces).
 */

export class ScopePicker {
  constructor(container) {
    this.container = container;
    this.mode = "all";
    this.selectedNets = new Set();
    this.selectedComponents = new Set();
    this.lockUnscopedTraces = true;
    this.board = { nets: [], components: [], selected_nets: [], selected_components: [] };
  }

  setBoard(board = {}) {
    this.board = board;
    this.selectedNets = new Set(board.selected_nets || []);
    this.selectedComponents = new Set(board.selected_components || []);
    if (this.selectedNets.size > 0 || this.selectedComponents.size > 0) {
      this.mode = "selected";
    }
    this.render();
  }

  getScopePayload() {
    if (this.mode === "all") {
      return {
        mode: "all",
        include_net_names: [],
        include_component_refs: [],
        lock_unscoped_traces: true,
      };
    }
    return {
      mode: "selected",
      include_net_names: Array.from(this.selectedNets),
      include_component_refs: Array.from(this.selectedComponents),
      lock_unscoped_traces: this.lockUnscopedTraces,
    };
  }

  render() {
    this.container.innerHTML = "";

    const modeRow = document.createElement("div");
    modeRow.className = "controls-row";

    const allLabel = document.createElement("label");
    allLabel.className = "scope-item";
    const allRadio = document.createElement("input");
    allRadio.type = "radio";
    allRadio.name = "scope-mode";
    allRadio.checked = this.mode === "all";
    allRadio.addEventListener("change", () => {
      this.mode = "all";
      this.render();
    });
    allLabel.appendChild(allRadio);
    allLabel.append("Route entire board");

    const selLabel = document.createElement("label");
    selLabel.className = "scope-item";
    const selRadio = document.createElement("input");
    selRadio.type = "radio";
    selRadio.name = "scope-mode";
    selRadio.checked = this.mode === "selected";
    selRadio.addEventListener("change", () => {
      this.mode = "selected";
      this.render();
    });
    selLabel.appendChild(selRadio);
    selLabel.append("Route selected nets / components only");

    modeRow.appendChild(allLabel);
    modeRow.appendChild(selLabel);
    this.container.appendChild(modeRow);

    if (this.mode !== "selected") {
      return;
    }

    const lockLabel = document.createElement("label");
    lockLabel.className = "scope-item";
    lockLabel.style.marginTop = "10px";
    const lockCb = document.createElement("input");
    lockCb.type = "checkbox";
    lockCb.checked = this.lockUnscopedTraces;
    lockCb.addEventListener("change", () => {
      this.lockUnscopedTraces = lockCb.checked;
    });
    lockLabel.appendChild(lockCb);
    lockLabel.append("Lock unscoped traces and vias");
    this.container.appendChild(lockLabel);

    this.renderChecklist("Nets", this.board.nets || [], this.selectedNets);
    this.renderChecklist("Components", this.board.components || [], this.selectedComponents);
  }

  renderChecklist(title, items, selectedSet) {
    const heading = document.createElement("h4");
    heading.className = "settings-group-title";
    heading.style.marginTop = "12px";
    heading.textContent = `${title} (${selectedSet.size}/${items.length})`;
    this.container.appendChild(heading);

    const list = document.createElement("div");
    list.className = "scope-list";
    if (items.length === 0) {
      const empty = document.createElement("span");
      empty.style.color = "var(--text-muted)";
      empty.textContent = `No ${title.toLowerCase()} reported by host.`;
      list.appendChild(empty);
    } else {
      for (const name of items) {
        const label = document.createElement("label");
        label.className = "scope-item";
        const cb = document.createElement("input");
        cb.type = "checkbox";
        cb.checked = selectedSet.has(name);
        cb.addEventListener("change", () => {
          if (cb.checked) {
            selectedSet.add(name);
          } else {
            selectedSet.delete(name);
          }
          heading.textContent = `${title} (${selectedSet.size}/${items.length})`;
        });
        label.appendChild(cb);
        label.append(name);
        list.appendChild(label);
      }
    }
    this.container.appendChild(list);
  }
}
