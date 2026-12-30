# DRC, Clearance & Copper Pour Internals

Reference notes for agents and contributors working on clearance checking, board outlines, and power/ground planes.

## DRC & Clearance Architecture

- **Internal DRC entry point:** `DesignRulesChecker.getAllClearanceViolations()` is the comprehensive DRC method that iterates all board item pairs. Always use this when you need a complete violation count.
- **`BoardStatistics.clearanceViolations.totalCount` is authoritative:** it is computed from `DesignRulesChecker.getAllClearanceViolations()` (see the `BoardStatistics` constructor). Treat it as the definitive in-app violation signal.
- **A passing test still needs threshold scrutiny:** verify that the DRC is checking the same clearance values that the final EDA tool (e.g. KiCad) will check (see the copper-to-edge gap below).
- **KiCad DSN export does not include copper-to-edge clearance:** KiCad's "copper to board edge clearance" setting is **not written into the Specctra `.dsn` file**. Freerouting therefore assigns the `BoardOutline` the default conductor-to-conductor clearance class (or `RouterSettings.copperToEdgeClearanceUm`, defaulting to `250.0 µm`) and routes traces at that distance from the board edge. The Specctra format supports `(clearance_class ...)` inside `(boundary ...)`, and Freerouting already parses it — full parity requires KiCad to emit it.
- **Board outline clearance class:** The `BoardOutline` item's clearance class is set during `HeadlessBoardManager.createBoard()` from `p_outline_clearance_class_name`. When this is `null` (the KiCad case), it falls back to `ItemClass.AREA` = class 1 = `"default"`. The `ShapeSearchTree` then uses this class's compensation value to determine how close routing can approach the board edge.

## Copper Pour / Power Plane Architecture

Key facts about how copper pours (power/ground planes) are modelled and routed (established during the Issue 152 investigation):

- **Model:** Copper pours are represented as `board.ConductionArea` (extends `ObstacleArea`, implements `Connectable`). A `ConductionArea` belongs to exactly one net (e.g. `GND`) and occupies one PCB layer.
- **Obstacle flag:** `ConductionArea.is_obstacle` controls whether the area blocks foreign-net traces. When `false` (the default for fills) foreign traces may pass through the pour geometrically, which is the normal behaviour for a poured plane. Use `RoutingBoard.changePlaneAsObstacle(boolean)` to toggle this in bulk (`changeConductionIsObstacle` is a deprecated alias). The GUI toggles it via `GuiBoardRoutingSettings`; headless applies the `router.plane_as_obstacle` setting in `HeadlessBoardManager.applyPlaneAsObstacleOverride`.
- **Plane-net flag:** `rules.Net.contains_plane` switches the autorouter into plane-routing mode for a given net. When `true`, `AutorouteConnectionRouter` routes *from* the already-connected group *toward* the `ConductionArea` (short stub + via pattern), rather than routing pad-to-pad. An early-exit `CONNECTED_TO_PLANE` state is returned as soon as the connected set already touches a `ConductionArea`.
- **Two independent paths set `contains_plane`:**
  - **Path A — DSN `(plane ...)` scopes (reliable, fires for standard KiCad exports):** At structure-load time, `io.specctra.parser.Structure` inserts each `(plane <netname> ...)` scope as a `ConductionArea` and creates the net via `nets.add(name, subnetNumber, /* containsPlane */ true)`, so the flag is set immediately. An explicit per-net override is also available via the `router.plane_nets` setting (`HeadlessBoardManager.applyPlaneNetsOverride`). Live tests confirm this works correctly for outer-layer pours (`B.Cu`, `F.Cu`) and inner-layer pours (`In1.Cu`).
  - **Path B — `DsnFile.adjustPlaneAutorouteSettings()` (heuristic fallback):** Only invoked from `DsnReader.readBoard` when the DSN has no `(autoroute ...)` scope. Uses a ≥ 30% board-area threshold (relaxed from 50% to support outer-layer pours on 2-layer boards) with no outer-layer skip.
- **Via cost discount for plane nets:** When `contains_plane` is `true`, `AutorouteConnectionRouter` passes `settings.getPlaneViaCosts()` (cheaper than the regular via cost) to the attempt. This incentivises dropping vias onto the plane rather than routing traces across the board.
- **Via optimisation for plane-connected vias:** `ViaOptimizer.optPlaneOrFanoutVia()` handles post-routing via repositioning for the stub-to-plane case and verifies the new location is inside the `ConductionArea` before moving.
- **`getAutorouteItems()` quadratic false-work (fixed):** `BasicBoard.connectable_item_count()` counts `ConductionArea` as a connectable item. `BatchAutorouter.getAutorouteItems()` skips items already connected to a `ConductionArea` for plane nets (`net.containsPlane() && connected_set.anyMatch(ConductionArea)`), eliminating repeated `normalizeTraces` failures and letting `autoroutePass()` exit cleanly.
- **Known open issue — plane routing clearance violations (Issue 093):** Routing `Issue093-interf_u.dsn` (bottom-copper GND pour) can introduce clearance violations on the plane-routing code path; treat plane-routing changes as safety-critical.
- **No pour connectivity / void detection:** If a foreign-net trace cuts through a pour layer creating an isolated copper island, Freerouting does not yet detect the disconnected region.
- **Loading boards to inspect plane flags without routing:** Use `DsnReader.readBoard(InputStream, BoardObservers, IdGenerator, String)` directly when inspecting loaded board state (e.g. `Net.contains_plane`) without invoking the routing scheduler.
