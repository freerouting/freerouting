# GitHub Copilot Review & Coding Instructions for Freerouting

Use these repository invariants when reviewing pull requests or suggesting code changes in Freerouting.

## Core Engine Invariants (High Priority)
1. **Determinism:** Routing, fanout, length tuning, and optimization must stay 100% deterministic for the same input and settings. Flag non-deterministic iteration over `HashSet`/`HashMap`, `System.nanoTime()`/`currentTimeMillis()` in routing decisions, or race-prone parallel reductions.
2. **Time-Budget Agnostic:** Routing decisions must never depend on elapsed wall-clock time or remaining timeout budget (timeouts may only stop work cleanly, never alter pathfinding/ripup/pass heuristics).
3. **Zero New Clearance Violations:** Any routing or geometry change that skips DRC clearance checks or can leave traces/vias violating design rules is high severity.
4. **Locale-Independent Formatting:** Always use `Locale.ROOT` in `String.format(...)` for logs, diagnostics, and serialized outputs so decimal separators are always `.`.

## Configuration & Serialization Traps
1. **`RouterSettings` Nullable Fields:** All fields in `RouterSettings` (and nested `RouterOptimizerSettings` / `RouterScoringSettings` / `RouterFanoutSettings`) must remain nullable reference types (`Boolean`, `Integer`, `Double`, etc.) with **no default initializers**. Hardcoded defaults belong exclusively in `DefaultSettings.getSettings()`.
2. **`GlobalSettings` Primitive Booleans Defaulting to `true`:** `GlobalSettings.loadWithMigration()` merges deserialized JSON via `ReflectionUtil.copyFields()`, which skips primitive `false` values. Any `true`-default primitive `boolean` in a `GlobalSettings` sub-object must explicitly preserve `false` from `rawJson` (see `GlobalSettings.applyExplicitFeatureFlags(...)`).
3. **Legacy `.frb` Binary Deserialization (Do Not Flag as Useless Null Check):** Older serialized `.frb` boards can deserialize newly added fields (for example `board.rules.differentialPairs`) as `null`. Keep defensive null checks on deserialized board/rules fields.
4. **CLI Parameter Naming:** All CLI arguments must use lowercase `snake_case` with `.` separators (`--router.length_tuning=true`). Flag any newly introduced shorthand flags (e.g., `-xyz`) unless explicitly approved by the maintainer.

## Architecture & Module Boundaries
- Keep routing/geometry/DRC (`app.freerouting.{autoroute,board,geometry,drc,core,rules}`) strictly decoupled from Swing UI (`app.freerouting.gui.*`) and REST/MCP (`app.freerouting.{api,management}`).
- Never reference `WorkspaceSettings` from `HeadlessBoardManager`, `api`, or `management`; narrow `BoardManager` via `if (manager instanceof WorkspaceContract gui)`.
- Do not relax ArchUnit rules in `ModuleBoundariesArchTest` or `SpecctraPackageArchTest`.
- Do not suggest running global `./gradlew spotlessApply`; use `python scripts/dev/format_changed.py` for touched Java files.
- Keep user-facing prose capitalized as **"Freerouting"**, first-person singular (`I/me/my/mine`) for maintainer voice, and free of emojis.
