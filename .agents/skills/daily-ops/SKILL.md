---
name: daily-ops
description: >
  End-to-end daily maintainer orchestration for Freerouting: (1) Daily Briefing
  summarizing open issues, PRs, and Discussions grouped by topic with a recommended
  action plan; (2) Parallel PR Reviews in isolated shared worktrees using
  scripts/dev/pr_workflow.py and Copilot Lite convergence; (3) Post-Merge PCBench
  Regression Benchmarking (Tier T canary + nightly Tiers A-D, with -ExtraArgs A/B
  support); and (4) End-of-Day Handoff Summary generation for the next morning.
  Triggers on: daily briefing, morning summary, summarize open PRs, batch review,
  parallel PR review, nightly benchmark, PCBench regression, RC jar benchmark,
  summary for tomorrow, end of day summary.
metadata:
  project: freerouting
  version: "2.0"
user-invocable: true
---

# Daily Maintainer Operations & Orchestration (`daily-ops`)

This skill automates the maintainer's daily workflows while keeping token consumption minimal and restricting maintainer interruptions to real decision points. For multi-workstream feature/pillar execution, pair this with [`autonomous-epic`](../autonomous-epic/SKILL.md).

---

## Workflow 1: Daily Briefing & Action Plan

When the user asks for a daily summary, open PR/issue overview, or "what should we work on today?":

### Step 1: Lightweight Metadata Fetch (Do NOT read diffs yet)
Run fast queries in parallel to retrieve open non-draft PRs, recent open issues, and recent GitHub Discussions:
```powershell
gh pr list --limit 50 --search "draft:false" --json number,title,author,labels,mergeStateStatus,reviewDecision,statusCheckRollup,updatedAt,reviews,reviewRequests,milestone
gh issue list --limit 30 --json number,title,labels,updatedAt,milestone
gh api graphql -f query='
query {
  repository(owner: "freerouting", name: "freerouting") {
    discussions(first: 20, orderBy: {field: UPDATED_AT, direction: DESC}) {
      nodes {
        number
        title
        url
        updatedAt
        author { login }
        category { name }
        answerChosenAt
        comments(last: 50) {
          pageInfo { hasPreviousPage startCursor }
          nodes {
            author { login }
            createdAt
            body
            replies(last: 20) {
              pageInfo { hasPreviousPage startCursor }
              nodes { author { login } createdAt body }
            }
          }
        }
      }
    }
  }
}'
```

### Step 2: Group by Topic Domain & Assess Impact / Risk / Effort
Categorize open non-draft PRs and open issues into topic buckets:
1. **Routing Engine & DRC** (`routing-engine`, `autoroute`, `board`, `drc`, `geometry`, `rules`)
2. **GUI & Interactive Editor** (`GUI`, `a11y`, `rendering`, `workspace`)
3. **File I/O & EDA Integrations** (`KiCad`, `specctra`, `dsn`, `ses`, `Altium`, `Autodesk Fusion`)
4. **API, MCP & Management** (`API`, `MCP`, `analytics`)
5. **CI, Build & Documentation** (`CI`, `dependencies`, `docs`)

Rate each item on **Impact**, **Risk**, and **Effort** (`High` / `Medium` / `Low`).

### Step 3: Assess GitHub Discussions & Draft Replies
Inspect recent comments and nested replies (paginating backwards via `before: "<startCursor>"` if `hasPreviousPage` is `true`). For discussions needing a response, draft a concise reply following Freerouting communication rules (capitalized **Freerouting**, first-person singular `I/me/my/mine`, no emojis, lowercase `snake_case` dot-separated CLI parameters).

### Step 4: Recommend the Daily Course of Action
Start with: `# Daily Tasks: {DayOfWeek} (YYYY-MM-DD) - Take {x}` (incrementing `Take` if run again on the same date).

Present a concise **Daily Briefing** containing:
1. **Open PRs Table:** PR `#`, Title, Topic Group, Impact, Risk, Effort, CI Status, Merge State, Copilot Review Status, Milestone.
2. **Open Issues Table:** Issue `#`, Title, Topic Group, Impact, Risk, Effort, Updated At.
3. **GitHub Discussions & Draft Replies:** Summary of recent activity and ready-to-post replies.
4. **Recommended Course of Action (Decision Points Only):**
   - *Quick Wins:* Clean PRs ready for immediate review & merge.
   - *Topic Batches:* Related PRs to review in parallel worktrees.
   - *Active Release Pillar / High-Priority Blockers:* Next workstream(s) and whether to run in **Standard Mode** or **Epic Autopilot Mode**.
- Ask the user which action items to kick off (and, for multi-workstream pillars, whether to authorize Epic Autopilot).

---

## Workflow 2: Parallel Worktree PR Reviews (with `pr_workflow.py` + Copilot Loop)

When the user selects a batch of PRs to review:

### Step 1: Spawn Isolated `Workspace: "share"` Subagents
- Launch `invoke_subagent` (`TypeName: "self"`, `Model: "inherit"`, `Workspace: "share"`).
- **Concurrency Cap:** At most **3–4 subagents concurrently** (12-core machine headroom for Gradle JVMs). Process larger batches in waves of 3–4.

### Step 2: Per-PR Subagent Checklist
Inside each isolated `share` workspace:
1. **Lean Sparse Checkout:** Drop heavy benchmark/integration dirs unless the PR touches them:
   ```powershell
   git sparse-checkout set --no-cone "/*" "!/scripts/benchmark/fixtures" "!/scripts/benchmark/binaries" "!/integrations"
   ```
2. **Checkout & Rebase/Merge Base:** Check `maintainerCanModify`, run `gh pr checkout <number>`, fetch `origin/master`, merge if behind/conflicting, and verify compilation (`.\gradlew.bat compileJava compileTestJava -q`).
3. **Copilot Lite + CI Convergence Loop:**
   - Check `python scripts/dev/pr_workflow.py status --pr <number> --format text`.
   - If Copilot Lite has not reviewed the current head, trigger `@copilot review` via `gh pr comment <number> --body "@copilot review"`.
   - Wait for both CI and Copilot in a single call (approving external fork workflow runs automatically):
     ```powershell
     python scripts/dev/pr_workflow.py wait --pr <number> --approve-runs --format text
     ```
   - Fix all valid remarks locally, format touched Java files via `python scripts/dev/format_changed.py`, run targeted tests + `spotlessCheck checkstyleMain checkstyleTest` + `pre-commit run --files <changed>`, commit, push, reply/resolve threads via `python scripts/dev/pr_workflow.py resolve --pr <number> --batch ... --trigger-copilot`, and re-wait until exit code `0`.
4. **Diff-First Review & Security Audit:**
   - Inspect `gh pr diff <number>`. Reject unauthorized CLI shorthand flags (`-xyz`).
   - Verify unit tests demonstrate the fix/feature and pass (`.\gradlew.bat test --tests "<Class>" -q`).
   - Audit for secrets, unauthorized telemetry/network calls, path traversal, injection, unsafe deserialization, and dependency safety.
5. **Milestone Verification:** Confirm PR and open `closingIssuesReferences` carry the active open release milestone (not `"Future"`).
6. **Return Compact Report:** PR `#`, Title, Files Changed, Copilot Findings Fixed, Security Audit, Test & Gate Status, Milestone, and Merge Readiness (`READY` / `NEEDS_ATTENTION`).

### Step 3: Unified Merge Dashboard & Confirmation
- Aggregate subagent reports into a single **Merge Readiness Table**.
- Never merge automatically in Standard Mode. Ask: *"Which of these ready PRs should I merge now?"*
- Once confirmed, merge sequentially using `python scripts/dev/pr_workflow.py merge --pr <number>` (always `--merge --delete-branch`; squash merges are disabled) and track whether any merged PR touched the **Routing Engine**.

---

## Workflow 3: Post-Merge PCBench Regression & Feature-Flag A/B Benchmark

Whenever one or more PRs touching the **Routing Engine** (`src/main/java/app/freerouting/{autoroute,board,geometry,drc,core,rules}`) land on `master`:

### Step 1: Sync `master`, Build JAR & Version `-RCx.jar`
```powershell
git checkout master
git pull --ff-only origin master
.\gradlew.bat executableJar -q
Get-ChildItem "scripts/benchmark/binaries/freerouting-*-RC*.jar" | Sort-Object Name
```
Increment `$nextLabel` (e.g., `2.7.0-RC10`) and copy `build/libs/freerouting-current-executable.jar` to `scripts/benchmark/binaries/freerouting-$nextLabel.jar` and `scripts/benchmark/binaries/freerouting-current.jar`.

### Step 2: Run PCBench Tier T Canary (~25–30 min at 8 workers)
```powershell
powershell -ExecutionPolicy Bypass -File scripts/pcbench/Run-PCBenchCorpusBenchmark.ps1 `
  -Tier "T" `
  -VersionLabel $nextLabel `
  -JarPath "scripts/benchmark/binaries/freerouting-$nextLabel.jar" `
  -Workers 8 > "logs/pcbench-$nextLabel-tier-t.log" 2>&1
```
For **feature-flag A/B comparisons**, pass `-ExtraArgs` with a distinct `-VersionLabel` (no throwaway wrapper scripts needed):
```powershell
powershell -ExecutionPolicy Bypass -File scripts/pcbench/Run-PCBenchCorpusBenchmark.ps1 `
  -Tier "T" `
  -VersionLabel "$nextLabel-feature-on" `
  -JarPath "scripts/benchmark/binaries/freerouting-$nextLabel.jar" `
  -Workers 8 `
  -ExtraArgs @("--router.length_tuning=true", "--router.coupled_diff_pair_routing=true") `
  > "logs/pcbench-$nextLabel-feature-on-tier-t.log" 2>&1
```

### Step 3: Full Nightly Suite (Tiers A–D; <8h at 8 workers)
```powershell
powershell -ExecutionPolicy Bypass -File scripts/pcbench/Run-PCBenchCorpusBenchmark.ps1 `
  -Tier "All" `
  -VersionLabel $nextLabel `
  -JarPath "scripts/benchmark/binaries/freerouting-$nextLabel.jar" `
  -Workers 8 > "logs/pcbench-$nextLabel.log" 2>&1
```
*(Already-completed Tier T boards are skipped via cache; opt-in Stress Tier `S` runs pre-release via `-Tier "S"`.)*

### Step 4: Regenerate Reports & Summarize
```powershell
powershell -ExecutionPolicy Bypass -File scripts/benchmark/run-benchmarks.ps1 -ReportOnly > "logs/benchmark-report-$nextLabel.log" 2>&1
```
Present a concise **PCBench Regression Summary Table** (`$nextLabel` vs previous `RC` vs `2.5.0` baseline) checking 0 new router-introduced violations, unrouted delta, normalized score, execution time, and peak heap.

---

## Workflow 4: End-of-Day Handoff Summary

At the end of a work session (or when asked for a handoff / summary for tomorrow), generate a concise copy-pasteable `### Summary for Tomorrow` block containing:
1. **Merged Today:** PR links + one-line summaries + final `master` SHA.
2. **Benchmarks Run / Pending:** Latest `-RCx` Tier T / nightly results and whether a nightly A–D run is queued.
3. **Top Priorities Tomorrow:** Ordered next pillar/workstreams, open community PRs awaiting follow-up, and pending external actions (signing, releases, discussions).
4. **Workspace Housekeeping:** Any dirty benchmark files, leftover worktrees, or open tracking issues to close.
