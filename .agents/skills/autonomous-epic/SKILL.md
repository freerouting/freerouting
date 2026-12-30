---
name: autonomous-epic
description: >
  End-to-end autonomous execution playbook for multi-workstream features and release
  pillars in Freerouting (e.g. v2.7 pillars). Minimizes maintainer interruptions to
  high-leverage decision points (plan sign-off, escalations, and feature-flag graduation)
  by automating scoped formatting, PR creation, Copilot Lite + CI convergence loops,
  thread resolution, milestone enforcement, and pre-authorized sequential merges.
  Triggers on: autopilot pillar, workstream loop, execute pillar, autonomous feature,
  multi-PR epic, workstreams 1 to N.
metadata:
  project: freerouting
  version: "1.0"
user-invocable: true
---

# Autonomous Multi-Workstream Feature & Pillar Execution (`autonomous-epic`)

Use this skill when delivering a large feature or release pillar spanning multiple PRs/workstreams so the maintainer only needs to engage at real decision points instead of babysitting mechanical PR/CI/merge steps.

---

## Autonomy Contract

There are exactly two modes:

1. **Standard Mode (Default):** Execute each workstream through implementation, tests, PR creation, Copilot Lite review, thread resolution, and green CI — then **pause before merging** and ask for confirmation.
2. **Pre-Approved Epic Autopilot (Explicit Opt-In):** Activated **only** when the maintainer explicitly approves both the scoped workstream plan and auto-merging green PRs within that plan (for example: *"Autopilot Pillar 2, merge green workstream PRs automatically"* or *"Merge and proceed through workstreams 1–5"*).

### Hard Escalation Triggers (Pause Immediately Even in Autopilot)
Stop the loop and present a concise 2–3 option brief (with a clear recommendation) if ANY of these occur:
1. **Scope / Architecture / UX Decision:** A new public CLI flag, API schema change, breaking behavior, or design trade-off not covered by the approved plan.
2. **Quality / Safety Gate Failure:** Any new DRC clearance violation, PCBench regression, or ArchUnit violation.
3. **Unconverged Review/CI Loop:** Copilot Lite or CI still reports unresolved valid issues after 3 fix rounds.
4. **Community PR Takeover:** Splitting, rewriting, or superseding an active external contributor's PR.
5. **High-Impact Boundaries:** Graduating a feature flag to enabled-by-default, publishing a release, or altering signing/release workflows.

### Routine Actions (Never Interrupt the Maintainer)
- Running `python scripts/dev/format_changed.py` on modified Java files.
- Fixing compilation, Checkstyle, `pre-commit`, or unit-test failures.
- Creating PRs (`scripts/dev/pr_workflow.py open`), waiting for CI + Copilot Lite (`scripts/dev/pr_workflow.py wait`), fixing valid Copilot remarks, replying to and resolving review threads (`scripts/dev/pr_workflow.py resolve`), and re-verifying.
- Resolving proven static-analysis false positives (e.g. legacy `.frb` deserialization null checks) with a concise explanation in the thread.
- Updating tracking issue checklists after a PR merges.

---

## Phase 1: Plan & Acceptance Contract (Decision Point #1)

Before writing code for a multi-workstream pillar:
1. Inspect the tracking issue(s) and relevant codebase modules (delegate broad surveys to the `research` subagent to keep the main context clean).
2. Propose a numbered list of **Workstreams** (each sized as one clean, non-regressing PR):
   - Exact scope & files/packages affected
   - Feature flag strategy (two-tier `feature_flags.*` + `--router.*` opt-in while incubating)
   - Acceptance tests (unit tests, fixture tests, real-board smoke checks, PCBench Tier T A/B gate)
3. Ask the maintainer **once** to:
   - Confirm or adjust the workstream plan, and
   - Choose **Standard Mode** (confirm every PR merge) or **Epic Autopilot Mode** (auto-merge green workstream PRs and pause only on escalations + final graduation).

---

## Phase 2: Autonomous Per-Workstream Loop

For each workstream `W` in order:

### Step 1: Clean Branch & Implementation
1. Sync `master` (`git checkout master && git pull --ff-only origin master`) and create a focused branch (`feat/v2.7-<pillar>-ws<N>-<slug>`).
   - If the main working tree has dirty benchmark outputs, either keep them strictly unstaged (stage only your explicit files) or use an isolated git worktree (`Workspace: "share"` subagent).
2. Implement `W` + comprehensive unit/fixture tests covering edge cases and determinism.
3. Run scoped formatting & local quality gates:
   ```powershell
   python scripts/dev/format_changed.py
   .\gradlew.bat test --tests "<AffectedTests>" --tests "Dac2020Bm01RoutingTest" spotlessCheck checkstyleMain checkstyleTest -q
   pre-commit run --files <changed-files>
   ```

### Step 2: Open PR & Run Convergence Loop
1. Write PR body to `logs/pr_<slug>.md` (never inline `--body`).
2. Open the PR, assign the release milestone, and trigger `@copilot review` in one call:
   ```powershell
   python scripts/dev/pr_workflow.py open `
     --title "<concise title>" `
     --body-file "logs/pr_<slug>.md" `
     --label routing-engine --label enhancement --label Java
   ```
3. Run the single-command wait loop (as a background task so you wake reactively with zero manual timer polling):
   ```powershell
   python scripts/dev/pr_workflow.py wait --pr <N> --approve-runs --format text
   ```
4. **If exit code is `2` (unresolved threads or CI failures):**
   - Inspect every unresolved thread and failing check from the digest.
   - Fix all valid issues locally, re-run `format_changed.py` + targeted tests + `spotlessCheck checkstyleMain checkstyleTest` + `pre-commit run --files ...`, commit, and push.
   - Reply to and resolve every addressed thread (and any proven false positives) in one batch call, re-triggering Copilot if code changed:
     ```powershell
     python scripts/dev/pr_workflow.py resolve --pr <N> --batch logs/replies_<N>.json --trigger-copilot
     ```
   - Re-run `pr_workflow.py wait --pr <N> --approve-runs --format text`.
   - Repeat up to 3 rounds; if still unconverged after 3 rounds, escalate to the maintainer.

### Step 3: Gate Check & Merge (or Pause)
Verify all hard gates from `pr_workflow.py wait` exit code `0`:
- `ci.all_passed == true`
- `copilot.done == true`
- `unresolved_thread_count == 0`
- `milestone.valid == true` (open versioned release milestone, not `Future`)
- `merge_state == "CLEAN"`

Then:
- **In Epic Autopilot Mode:** Run `python scripts/dev/pr_workflow.py merge --pr <N>` (uses `--merge --delete-branch` and fast-forwards `master`), update the tracking issue checklist if applicable, emit a concise 2-line progress note, and **immediately start Workstream `W+1`**.
- **In Standard Mode:** Present the compact merge-readiness summary and wait for explicit confirmation.

---

## Phase 3: Context Hygiene Across Long Epics

- After completing 2–3 workstreams, proactively suggest `/compact` (or delegate self-contained workstreams to `Workspace: "share"` subagents) so context stays sharp and token costs stay low.

---

## Phase 4: Pillar Validation & Flag Graduation (Decision Point #2)

Once all workstreams are merged onto `master`:
1. Build the next `-RCx.jar` (`.\gradlew.bat executableJar -q`) and run multi-layer real-board smoke checks (verifying 0 DRC violations, peak heap, and deterministic output).
2. Run **PCBench Tier T** A/B comparison (baseline OFF vs. feature flags ON using `-ExtraArgs` and a distinct `-VersionLabel`):
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts/pcbench/Run-PCBenchCorpusBenchmark.ps1 `
     -Tier "T" -VersionLabel "<nextLabel>" -JarPath "<destJar>" -Workers 8 `
     > "logs/pcbench-<nextLabel>-tier-t.log" 2>&1

   powershell -ExecutionPolicy Bypass -File scripts/pcbench/Run-PCBenchCorpusBenchmark.ps1 `
     -Tier "T" -VersionLabel "<nextLabel>-<feature>-on" -JarPath "<destJar>" -Workers 8 `
     -ExtraArgs @("--router.<flag>=true") `
     > "logs/pcbench-<nextLabel>-<feature>-on-tier-t.log" 2>&1
   ```
3. Present a single **Graduation Decision Brief** with the exact comparison table (Clean, Fully-Routed, Timeouts, Failures, Time, Score, per-board diffs, and feature activation evidence) and ask the maintainer once whether to graduate the feature flag(s) and schedule the overnight Tiers A–D run.
