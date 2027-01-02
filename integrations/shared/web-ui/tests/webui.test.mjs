import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

import {
  deleteNestedValue,
  flattenSchemaFields,
  getNestedValue,
  setNestedValue,
} from "../js/schema-form.js";
import { computeButtonStates, parsePlacementProgress } from "../js/dashboard.js";
import { MockBridgeHost } from "../js/mock-host.js";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const webUiRoot = path.resolve(__dirname, "..");
const repoRoot = path.resolve(webUiRoot, "..", "..", "..");

test("schema-form flattens generated router-settings-schema.json and mutates nested values", () => {
  const schemaPath = path.join(
    repoRoot,
    "build",
    "generated-resources",
    "META-INF",
    "freerouting",
    "router-settings-schema.json"
  );
  assert.ok(fs.existsSync(schemaPath), `Expected generated schema at ${schemaPath}`);
  const bundle = JSON.parse(fs.readFileSync(schemaPath, "utf8"));
  const fields = flattenSchemaFields(
    bundle.router_settings_schema,
    bundle.router_settings_defaults
  );
  assert.ok(fields.length > 30, "Expected at least 30 flattened RouterSettings fields");
  assert.ok(
    fields.some((f) => f.path === "autorouter.max_passes" && f.tier === "basic"),
    "Expected autorouter.max_passes in basic tier"
  );
  assert.ok(
    fields.some((f) => f.path === "copper_to_edge_clearance_um" && f.unit === "um"),
    "Expected copper_to_edge_clearance_um with um unit"
  );
  assert.ok(
    !fields.some((f) => f.path === "validation_warnings"),
    "Read-only validation_warnings should be excluded from editable fields"
  );
  assert.ok(
    fields.some(
      (f) =>
        f.path === "rf.enabled" &&
        f.tier === "basic" &&
        f.label === "RF Features" &&
        f.defaultValue === true
    ),
    "Expected rf.enabled as a basic RF Features control that defaults on"
  );
  assert.ok(
    fields.some(
      (f) =>
        f.path === "rf.neural_placement" &&
        f.tier === "basic" &&
        f.label === "Neural RF Placement" &&
        f.defaultValue === false
    ),
    "Expected rf.neural_placement as a basic Neural RF Placement control that defaults off"
  );
  assert.ok(
    fields.some(
      (f) =>
        f.path === "rf.omit_rf_cans" &&
        f.tier === "basic" &&
        f.label === "Omit RF Cans" &&
        f.defaultValue === false
    ),
    "Expected rf.omit_rf_cans as a basic Omit RF Cans control that defaults off"
  );
  assert.ok(
    fields.some(
      (f) =>
        f.path === "rf.layout_page_together" &&
        f.tier === "basic" &&
        f.label === "Keep Parts From The Same Page Together" &&
        f.defaultValue === true
    ),
    "Expected rf.layout_page_together as a basic Keep Parts From The Same Page Together control"
  );
  assert.ok(
    fields.some(
      (f) =>
        f.path === "rf.layout_place_in_cans" &&
        f.tier === "basic" &&
        f.label === "Place Parts Inside The Page RF Can" &&
        f.defaultValue === false
    ),
    "Expected rf.layout_place_in_cans as a basic Place Parts Inside The Page RF Can control"
  );
  assert.ok(
    fields.some(
      (f) =>
        f.path === "rf.layout_spacing" &&
        f.tier === "basic" &&
        f.label === "Routing Room" &&
        f.defaultValue === 2
    ),
    "Expected rf.layout_spacing as a basic Routing Room control"
  );
  assert.ok(
    fields.some(
      (f) =>
        f.path === "rf.layout_effort" &&
        f.tier === "basic" &&
        f.label === "Placement Effort" &&
        f.defaultValue === "Normal" &&
        f.enumValues.join(",") === "Fast,Normal,Thorough"
    ),
    "Expected rf.layout_effort as a basic Placement Effort control"
  );
  for (const path of ["rf.layout_model", "rf.layout_graph_model", "rf.surrogate_model"]) {
    assert.ok(
      fields.some((f) => f.path === path && f.tier === "basic"),
      `Expected ${path} as a basic control`
    );
  }
  for (const path of [
    "rf.layout_rf_scoring",
    "rf.derive_widths_from_stackup",
    "rf.apply_voltage_clearance",
    "rf.neural_routing",
    "rf.layout_suggestion",
  ]) {
    assert.ok(
      fields.some((f) => f.path === path && f.tier === "basic" && f.defaultValue === false),
      `Expected ${path} as a basic RF control that defaults off`
    );
  }

  const rfValues = {};
  setNestedValue(rfValues, "rf.enabled", false);
  setNestedValue(rfValues, "rf.neural_placement", true);
  assert.equal(getNestedValue(rfValues, "rf.enabled"), false);
  assert.equal(getNestedValue(rfValues, "rf.neural_placement"), true);

  const obj = {};
  setNestedValue(obj, "autorouter.max_passes", 42);
  assert.equal(getNestedValue(obj, "autorouter.max_passes"), 42);
  deleteNestedValue(obj, "autorouter.max_passes");
  assert.equal(getNestedValue(obj, "autorouter.max_passes"), undefined);
});

test("dashboard computeButtonStates enforces routing lifecycle state machine", () => {
  const idle = computeButtonStates("idle");
  assert.equal(idle.startDisabled, false);
  assert.equal(idle.pauseDisabled, true);
  assert.equal(idle.discardDisabled, true);

  const routing = computeButtonStates("routing");
  assert.equal(routing.startDisabled, true);
  assert.equal(routing.pauseDisabled, false);
  assert.equal(routing.pauseLabel, "Pause");
  assert.equal(routing.stopKeepDisabled, false);
  assert.equal(routing.abortDisabled, false);
  assert.equal(routing.discardDisabled, true);

  const paused = computeButtonStates("paused");
  assert.equal(paused.pauseDisabled, false);
  assert.equal(paused.pauseLabel, "Resume");

  const done = computeButtonStates("idle", { canDiscard: true });
  assert.equal(done.startDisabled, false);
  assert.equal(done.discardDisabled, false);
});

test("mock-host simulates init, update_available, pause, resume, stop_keep_best, and discard", async () => {
  const events = [];
  const host = new MockBridgeHost((msg) => events.push(msg));
  host.connect();

  await new Promise((r) => setTimeout(r, 80));
  assert.ok(events.some((e) => e.type === "host.init"));
  assert.ok(events.some((e) => e.type === "host.update_available"));

  host.send("route.start", {});
  assert.equal(events.at(-1).payload.message, "Mock routing started.");

  host.send("route.pause", {});
  assert.equal(events.at(-1).payload.state, "paused");

  host.send("route.resume", {});
  assert.equal(events.at(-1).payload.state, "routing");

  host.send("route.stop_keep_best", {});
  assert.ok(events.some((e) => e.type === "host.completed"));
  assert.equal(events.at(-1).payload.state, "idle");
  assert.equal(events.at(-1).payload.can_discard, true);

  host.send("route.discard", {});
  assert.equal(events.at(-1).payload.state, "idle");
  assert.equal(events.at(-1).payload.can_discard, false);
});

test("web-ui is 100% offline-capable and includes branding and donation link", () => {
  const html = fs.readFileSync(path.join(webUiRoot, "index.html"), "utf8");
  assert.ok(fs.existsSync(path.join(webUiRoot, "assets", "logo.png")));
  assert.ok(html.includes("./assets/logo.png"));
  assert.ok(html.includes("https://www.freerouting.app/donate.html"));
  assert.ok(!html.includes("https://cdn."), "No external CDN scripts/styles allowed");
  assert.ok(!html.includes("http://"), "No insecure http asset links allowed");
});

test("dashboard reads placement progress from the router log", () => {
  const p = parsePlacementProgress(
    "2027-01-02 INFO [A\\B] Placement progress: round=3; step=900; score=4614.3; missing=12;" +
      " networks=v22_layout 5/90 accepted, v26_2/B 2/80 accepted; phase=routing round 1"
  );
  assert.deepEqual(p, {
    round: "3",
    step: "900",
    score: "4614.3",
    missing: "12",
    networks: "v22_layout 5/90 accepted, v26_2/B 2/80 accepted",
    phase: "routing round 1",
  });
  assert.equal(parsePlacementProgress("hello log"), null);
});
