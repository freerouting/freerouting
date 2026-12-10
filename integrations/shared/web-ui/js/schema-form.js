/**
 * Schema-driven RouterSettings form builder (zero external dependencies).
 * Pure helpers are exported so Node/browser unit tests can verify them directly.
 */

export function getNestedValue(obj, path) {
  if (!obj || !path) {
    return undefined;
  }
  const parts = path.split(".");
  let cur = obj;
  for (const part of parts) {
    if (cur == null || typeof cur !== "object") {
      return undefined;
    }
    cur = cur[part];
  }
  return cur;
}

export function setNestedValue(obj, path, value) {
  const parts = path.split(".");
  let cur = obj;
  for (let i = 0; i < parts.length - 1; i++) {
    const part = parts[i];
    if (cur[part] == null || typeof cur[part] !== "object") {
      cur[part] = {};
    }
    cur = cur[part];
  }
  cur[parts[parts.length - 1]] = value;
}

export function deleteNestedValue(obj, path) {
  const parts = path.split(".");
  let cur = obj;
  for (let i = 0; i < parts.length - 1; i++) {
    cur = cur?.[parts[i]];
    if (cur == null || typeof cur !== "object") {
      return;
    }
  }
  delete cur[parts[parts.length - 1]];
}

/**
 * Flattens a JSON Schema object tree into a list of editable field descriptors.
 */
export function flattenSchemaFields(schema, defaults = {}, prefix = "") {
  const fields = [];
  if (!schema || !schema.properties) {
    return fields;
  }
  for (const [key, prop] of Object.entries(schema.properties)) {
    const path = prefix ? `${prefix}.${key}` : key;
    if (prop.readOnly) {
      continue;
    }
    if (prop.type === "object" && prop.properties) {
      fields.push(...flattenSchemaFields(prop, defaults?.[key] ?? {}, path));
      continue;
    }
    if (path === "layers") {
      // Rendered in dedicated per-layer table
      continue;
    }
    const ui = prop["x-ui"] || {};
    const defaultVal = defaults?.[key] !== undefined ? defaults[key] : prop.default;
    fields.push({
      path,
      key,
      type: prop.type || "string",
      enumValues: Array.isArray(prop.enum) ? prop.enum : null,
      itemsType: prop.items?.type || null,
      description: prop.description || "",
      defaultValue: defaultVal,
      tier: ui.tier || "advanced",
      group: ui.group || "general",
      label: ui.label || key,
      unit: ui.unit || null,
    });
  }
  return fields;
}

function createFieldCard(field, currentValues, onChange) {
  const card = document.createElement("div");
  card.className = "field-card";
  card.dataset.path = field.path;
  card.dataset.searchText = `${field.label} ${field.path} ${field.description}`.toLowerCase();

  const currentVal = getNestedValue(currentValues, field.path);
  const effectiveVal = currentVal !== undefined ? currentVal : field.defaultValue;
  const isModified =
    currentVal !== undefined &&
    JSON.stringify(currentVal) !== JSON.stringify(field.defaultValue);
  if (isModified) {
    card.classList.add("modified");
  }

  const header = document.createElement("div");
  header.className = "field-header";

  const labelEl = document.createElement("label");
  labelEl.className = "field-label";
  labelEl.textContent = field.label;
  header.appendChild(labelEl);

  const rightMeta = document.createElement("div");
  rightMeta.style.display = "flex";
  rightMeta.style.alignItems = "center";
  rightMeta.style.gap = "6px";
  if (field.unit) {
    const unitEl = document.createElement("span");
    unitEl.className = "field-unit";
    unitEl.textContent = field.unit;
    rightMeta.appendChild(unitEl);
  }
  if (isModified) {
    const resetBtn = document.createElement("button");
    resetBtn.type = "button";
    resetBtn.className = "btn-ghost";
    resetBtn.textContent = "Reset";
    resetBtn.addEventListener("click", () => onChange(field.path, undefined));
    rightMeta.appendChild(resetBtn);
  }
  header.appendChild(rightMeta);
  card.appendChild(header);

  const control = buildInputControl(field, effectiveVal, (newVal) => {
    onChange(field.path, newVal);
  });
  card.appendChild(control);

  if (field.description) {
    const desc = document.createElement("div");
    desc.className = "field-desc";
    desc.textContent = field.description;
    card.appendChild(desc);
  }

  return card;
}

function buildInputControl(field, value, emitChange) {
  if (field.enumValues) {
    const select = document.createElement("select");
    select.className = "field-control";
    for (const optVal of field.enumValues) {
      const opt = document.createElement("option");
      opt.value = optVal;
      opt.textContent = optVal;
      if (String(value) === String(optVal)) {
        opt.selected = true;
      }
      select.appendChild(opt);
    }
    select.addEventListener("change", () => emitChange(select.value));
    return select;
  }

  if (field.type === "boolean") {
    const row = document.createElement("label");
    row.className = "field-checkbox-row";
    const cb = document.createElement("input");
    cb.type = "checkbox";
    cb.checked = Boolean(value);
    cb.addEventListener("change", () => emitChange(cb.checked));
    const txt = document.createElement("span");
    txt.textContent = cb.checked ? "Enabled" : "Disabled";
    cb.addEventListener("change", () => {
      txt.textContent = cb.checked ? "Enabled" : "Disabled";
    });
    row.appendChild(cb);
    row.appendChild(txt);
    return row;
  }

  if (field.type === "integer" || field.type === "number") {
    const input = document.createElement("input");
    input.type = "number";
    input.className = "field-control";
    input.step = field.type === "integer" ? "1" : "any";
    if (value !== undefined && value !== null) {
      input.value = String(value);
    }
    input.addEventListener("change", () => {
      const raw = input.value.trim();
      if (raw === "") {
        emitChange(undefined);
        return;
      }
      const parsed = field.type === "integer" ? parseInt(raw, 10) : parseFloat(raw);
      if (!Number.isNaN(parsed)) {
        emitChange(parsed);
      }
    });
    return input;
  }

  if (field.type === "array") {
    const input = document.createElement("input");
    input.type = "text";
    input.className = "field-control";
    input.placeholder = "Comma-separated values";
    if (Array.isArray(value)) {
      input.value = value.join(", ");
    }
    input.addEventListener("change", () => {
      const raw = input.value.trim();
      if (raw === "") {
        emitChange([]);
        return;
      }
      const items = raw
        .split(",")
        .map((s) => s.trim())
        .filter(Boolean);
      emitChange(
        field.itemsType === "number" || field.itemsType === "integer"
          ? items.map(Number).filter((n) => !Number.isNaN(n))
          : items
      );
    });
    return input;
  }

  const input = document.createElement("input");
  input.type = "text";
  input.className = "field-control";
  if (value !== undefined && value !== null) {
    input.value = String(value);
  }
  input.addEventListener("change", () => {
    const raw = input.value;
    emitChange(raw === "" ? undefined : raw);
  });
  return input;
}

export function renderSettingsForm({
  basicContainer,
  advancedContainer,
  schema,
  defaults,
  values,
  filterText = "",
  onChange,
}) {
  const fields = flattenSchemaFields(schema, defaults);
  const query = filterText.trim().toLowerCase();
  const filtered = query
    ? fields.filter(
        (f) =>
          f.label.toLowerCase().includes(query) ||
          f.path.toLowerCase().includes(query) ||
          f.description.toLowerCase().includes(query)
      )
    : fields;

  renderGroupedFields(
    basicContainer,
    filtered.filter((f) => f.tier === "basic"),
    values,
    onChange,
    "No basic settings match the current filter."
  );
  renderGroupedFields(
    advancedContainer,
    filtered,
    values,
    onChange,
    "No settings match the current filter."
  );
}

function renderGroupedFields(container, fields, values, onChange, emptyText) {
  container.innerHTML = "";
  if (fields.length === 0) {
    const p = document.createElement("p");
    p.style.color = "var(--text-muted)";
    p.textContent = emptyText;
    container.appendChild(p);
    return;
  }

  const groups = new Map();
  for (const field of fields) {
    if (!groups.has(field.group)) {
      groups.set(field.group, []);
    }
    groups.get(field.group).push(field);
  }

  for (const [groupName, groupFields] of groups.entries()) {
    const section = document.createElement("div");
    section.className = "settings-group";

    const heading = document.createElement("h3");
    heading.className = "settings-group-title";
    heading.textContent = groupName.replaceAll("_", " ");
    section.appendChild(heading);

    const grid = document.createElement("div");
    grid.className = "settings-grid";
    for (const field of groupFields) {
      grid.appendChild(createFieldCard(field, values, onChange));
    }
    section.appendChild(grid);
    container.appendChild(section);
  }
}

export function renderLayerTable(container, boardLayers, currentValues, onLayersChange) {
  container.innerHTML = "";
  if (!Array.isArray(boardLayers) || boardLayers.length === 0) {
    return;
  }

  const title = document.createElement("h3");
  title.className = "settings-group-title";
  title.style.marginTop = "12px";
  title.textContent = "Copper Layers";
  container.appendChild(title);

  const table = document.createElement("table");
  table.className = "layer-table";
  table.innerHTML =
    "<thead><tr><th>Layer</th><th>Routable</th><th>Preferred Direction</th></tr></thead>";
  const tbody = document.createElement("tbody");

  const existingLayers = Array.isArray(currentValues?.layers) ? currentValues.layers : [];
  const workingLayers = boardLayers.map((bl, i) => ({
    routable: existingLayers[i]?.routable ?? true,
    preferred_direction_horizontal:
      existingLayers[i]?.preferred_direction_horizontal ?? i % 2 === 0,
  }));

  boardLayers.forEach((layer, idx) => {
    const tr = document.createElement("tr");
    const nameTd = document.createElement("td");
    nameTd.textContent = layer.name || `Layer ${idx}`;
    tr.appendChild(nameTd);

    const routableTd = document.createElement("td");
    const routableCb = document.createElement("input");
    routableCb.type = "checkbox";
    routableCb.checked = Boolean(workingLayers[idx].routable);
    routableCb.addEventListener("change", () => {
      workingLayers[idx].routable = routableCb.checked;
      onLayersChange(workingLayers);
    });
    routableTd.appendChild(routableCb);
    tr.appendChild(routableTd);

    const dirTd = document.createElement("td");
    const dirSelect = document.createElement("select");
    dirSelect.className = "field-control";
    dirSelect.innerHTML =
      '<option value="horizontal">Horizontal</option><option value="vertical">Vertical</option>';
    dirSelect.value = workingLayers[idx].preferred_direction_horizontal
      ? "horizontal"
      : "vertical";
    dirSelect.addEventListener("change", () => {
      workingLayers[idx].preferred_direction_horizontal = dirSelect.value === "horizontal";
      onLayersChange(workingLayers);
    });
    dirTd.appendChild(dirSelect);
    tr.appendChild(dirTd);

    tbody.appendChild(tr);
  });

  table.appendChild(tbody);
  container.appendChild(table);
}
