---
name: daily-ops
description: >
  End-to-end daily maintainer orchestration for Freerouting: (1) Daily Briefing
  that summarizes open issues and PRs grouped by topic (Routing Engine, GUI,
  API/MCP, Specs/I/O, CI/Build) and recommends the day's action plan; (2) Parallel
  PR Reviews using isolated shared workspaces (git worktrees) with GitHub Copilot
  review verification, rebase/conflict resolution, targeted tests, and a unified
  merge dashboard; and (3) Post-Merge Nightly PCBench Regression Benchmarking
  (compiling executableJar, versioning the next -RCx.jar in scripts/benchmark/binaries/,
  and running PCBench Tier T canaries first (~30 min), followed by the <8h nightly suite Tiers A-D) whenever routing-engine changes land on master.
  Triggers on: daily briefing, morning summary, summarize open PRs, batch review,
  parallel PR review, nightly benchmark, PCBench regression, RC jar benchmark.
metadata:
  project: freerouting
  version: "1.0"
user-invocable: true
---

# Daily Maintainer Operations & Orchestration (`daily-ops`)

This skill automates the maintainer's three core daily workflows while keeping token consumption minimal and preserving strict human-in-the-loop merge control.

---

## Workflow 1: Daily Briefing & Action Plan

When the user asks for a daily summary, open PR/issue overview, or "what should we work on today?":

### Step 1: Lightweight Metadata Fetch (Do NOT read diffs yet)
Run fast queries to retrieve open PRs (filtering out drafts), recent open issues, and recent GitHub Discussions with their latest comments:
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
          pageInfo {
            hasPreviousPage
            startCursor
          }
          nodes {
            author { login }
            createdAt
            body
            replies(last: 20) {
              pageInfo {
                hasPreviousPage
                startCursor
              }
              nodes {
                author { login }
                createdAt
                body
              }
            }
          }
        }
      }
    }
  }
}'
```

### Step 2: Group by Topic Domain & Assess Impact / Risk / Effort
Categorize all open, non-draft PRs and open issues into topic buckets (draft PRs are ignored to keep the maintainer briefing focused on review-ready work):
1. **Routing Engine & DRC** (`routing-engine`, `autoroute`, `board`, `drc`, `geometry`, `rules`)
2. **GUI & Interactive Editor** (`GUI`, `a11y`, `rendering`, `workspace`)
3. **File I/O & EDA Integrations** (`KiCad`, `specctra`, `dsn`, `ses`)
4. **API, MCP & Management** (`API`, `MCP`, `analytics`)
5. **CI, Build & Documentation** (`CI`, `dependencies`, `docs`)

For each open PR and open issue, assess **Impact** (`High` / `Medium` / `Low`), **Risk** (`High` / `Medium` / `Low`), and **Effort** (`High` / `Medium` / `Low`).

### Step 3: Assess GitHub Discussions & Draft Replies
Inspect the recent comments (and nested replies) in the fetched GitHub Discussions (if `pageInfo.hasPreviousPage` is `true` on `comments` or `replies`, paginate backwards using `before: "<startCursor>"` so replies on older parent comments are not missed):
- Identify discussions with new/unanswered user comments (where the latest activity is not from the maintainer or where a follow-up question/bug report/feature request was raised).
- Assess whether each discussion needs a maintainer response (`Needs Reply` / `No Action Needed`).
- For every discussion needing a response, draft a concise, technically accurate reply following repository communication rules (first-person singular `I/me/my/mine`, capitalized `Freerouting`, no emojis, lowercase `snake_case` CLI parameters).

### Step 4: Recommend the Daily Course of Action
Start the report with a top-level heading in the format:
`# Daily Tasks: {DayOfWeek} (YYYY-MM-DD) - Take {x}` (for example, `# Daily Tasks: Tuesday (2026-12-01) - Take 2`, starting at `Take 1` for the first briefing of the day and incrementing if run again on the same date).

Present a concise **Daily Briefing** containing:
1. **Open PRs Table:** PR `#`, Title, Topic Group, Impact, Risk, Effort, CI Status, Merge State (`CLEAN`, `BEHIND`, `CONFLICTING`), and whether Copilot has reviewed.
2. **Open Issues Table:** Issue `#`, Title, Topic Group, Impact, Risk, Effort, Updated At.
3. **GitHub Discussions & Draft Replies:** Summary of recent discussion activity, which items need a response, and ready-to-post draft replies.
4. **Recommended Course of Action for Today:**
   - *Quick Wins:* Clean, non-conflicting CI/Docs/GUI PRs ready for immediate review & merge.
   - *Topic Batches:* Related PRs (e.g., 2-3 GUI PRs or 2 Routing Engine PRs) that should be reviewed together in parallel worktrees.
   - *High-Priority Issues / Blockers:* Critical bugs, conflicting PRs, or high-impact issues needing attention today.
- Ask the user which PR numbers, issues, or discussion replies they want to act on first.

---

## Workflow 2: Parallel Worktree PR Reviews (with GitHub Copilot Loop)

When the user selects a batch of PRs to review (e.g. *"Review PRs #1001, #1002, #1004"* or *"Review all GUI PRs"*):

### Step 1: Spawn Isolated `Workspace: "share"` Subagents
- Use `invoke_subagent` (`TypeName: "self"`, `Model: "inherit"`, `Workspace: "share"`) to launch parallel review workers.
- **Concurrency Cap:** Launch at most **3 to 4 subagents concurrently** (the 12-core reference machine needs headroom for parallel Gradle test JVMs). If more than 4 PRs are requested, process them in waves of 3–4.

### Step 2: Per-PR Subagent Checklist (9-Step Protocol + Copilot Loop)
Each subagent executes the following inside its isolated `share` workspace without polluting the main chat context:
1. **Workspace Lean Setup (Sparse Checkout):**
   - In the isolated shared workspace / worktree, immediately enable sparse-checkout to exclude heavy benchmark corpus fixtures, baseline binaries, and integration packages. This drops the worktree footprint from 2.3 GB down to ~280 MB, keeping parallel worktree disk usage minimal (note: if reviewing a PR that specifically modifies benchmark fixtures or integration packages, include those paths or omit the exclusion):
     ```powershell
     git sparse-checkout set --no-cone "/*" "!/scripts/benchmark/fixtures" "!/scripts/benchmark/binaries" "!/integrations"
     ```
2. **Checkout & Access Check:**
   - Check `gh pr view <number> --json maintainerCanModify,headRefName,baseRefName,mergeStateStatus`.
   - Checkout the PR (`gh pr checkout <number>`).
3. **Update with Base Branch:**
   - Fetch `origin/master` (`git fetch origin master`).
   - If behind or conflicting, merge `origin/master` (`git merge origin/master`), cleanly resolve conflicts, and verify compilation (`./gradlew compileJava compileTestJava -q`).
4. **GitHub Copilot (Lite) Review Verification & Wait Loop:**
   - Inspect `gh pr view <number> --json reviews,reviewRequests,comments`.
   - If GitHub Copilot (`copilot-pull-request-reviewer[bot]`) has **not** reviewed the PR yet and is not currently requested:
     - Trigger Copilot review: `gh api --method POST repos/freerouting/freerouting/pulls/<number>/requested_reviewers -f "reviewers[]=copilot-pull-request-reviewer[bot]"` (or `gh pr edit <number> --add-reviewer "@copilot"`).
   - **Wait for Copilot:** Poll `gh pr view <number> --json reviews,reviewRequests` every 20 seconds (up to 5 minutes) until Copilot's review is posted. Copilot Lite must be triggered at least once, its remarks analyzed, and all valid issues fixed before marking a PR ready to merge.
   - Read all review comments (`gh api repos/freerouting/freerouting/pulls/<number>/comments`), evaluate every remark objectively, fix all valid issues, reply to each thread, and formally resolve all review threads via GraphQL (`resolveReviewThread`). All review comments on the PR must be resolved before marking the PR ready to merge.
5. **Approve and Run CI Checks & Monitor Progress:**
   - If CI checks require maintainer approval (external fork or first-time contributor), approve and trigger the workflow runs immediately (`gh run list --commit <head_sha>`, `gh run approve <run-id>`).
   - Monitor the progress of all running CI actions (`gh pr checks <number> --watch` or periodic polling of `statusCheckRollup`) while waiting for checks to complete. Do not consider a PR ready to merge while checks are pending, unapproved, or failing.
6. **Diff-First Code Review & Unit Test Verification:**
   - Inspect `gh pr diff <number>` and only the affected line ranges in source files.
   - **CLI Shorthand Policy:** Reject any new shorthand CLI parameters (e.g., `-xyz`) unless the maintainer explicitly allows it; always require long-form `--<section>.<property>=<value>` parameters.
   - Ensure unit tests exist and pass using **targeted, quiet execution**:
     ```powershell
     ./gradlew.bat test --tests "<AffectedTestClass>" -q
     ```
7. **Security & Privacy Audit:**
   - Secrets & Credentials: Ensure no API keys, tokens, or private credentials are included in code, fixtures, or tests.
   - Privacy & Telemetry: Ensure no user tracking, telemetry, or unsanctioned external network requests are introduced.
   - Boundaries & Input Validation: Guard against path traversal (`../`), command injection, unsafe reflection, and deserialization vulnerabilities in file formats (DSN/SES/rules), CLI arguments, and API endpoints.
   - Dependency Safety: Verify dependencies come from trusted sources with zero known CVEs.
8. **Quality Gates:**
   - Run `./gradlew.bat spotlessCheck checkstyleMain checkstyleTest -q` and `pre-commit run --all-files`.
   - If any fixes, conflict resolutions, or Copilot refinements were made, commit and push directly to the PR branch.
9. **Milestone Verification:**
   - Check the PR milestone and discover all linked/fixed issues via `gh pr view <number> --json milestone,closingIssuesReferences`.
   - For each issue returned in `closingIssuesReferences`, inspect its milestone (`gh issue view <issue-number> --json milestone`). If the PR or any linked issue milestone is unset, set to `"Future"`, or set to a closed milestone, update both the PR and every such linked issue to the latest open versioned milestone (highest version-numbered open milestone, e.g. `2.7`):
     ```powershell
     gh pr view <number> --json milestone,closingIssuesReferences
     gh pr edit <number> --milestone "<next-release-milestone>"
     gh issue edit <issue-number> --milestone "<next-release-milestone>"
     ```
10. **Return Compact Report:**
   - Return a concise summary to the parent orchestrator: PR `#`, Title, Files Changed, Copilot Findings Fixed, Security Audit Result, Test & Gate Status, Milestone, and Merge Readiness (`READY` / `NEEDS_ATTENTION`).

### Step 3: Present Unified Merge Dashboard & Wait for Confirmation
- The main agent aggregates all subagent reports into a single **Merge Readiness Table**.
- Verify that every ready PR has its Milestone assigned to the upcoming release version (not `"Future"` or unset).
- **Never merge automatically.** Ask the user: *"Which of these ready PRs should I merge now?"*
- Once confirmed by the user, merge the selected PRs sequentially (`gh pr merge <number> --merge --admin` or via GitHub Merge Queue `gh pr merge <number> --auto --merge`) and track whether any merged PR touched the **Routing Engine**.

---

## Workflow 3: Post-Merge Nightly PCBench Regression Benchmark

Whenever one or more PRs touching the **Routing Engine** (`src/main/java/app/freerouting/{autoroute,board,geometry,drc,core,rules}`) are merged into `master` (or when the user triggers the nightly/post-merge benchmark):

### Step 1: Sync `master` and Build the Executable JAR
```powershell
git checkout master
git pull origin master
./gradlew.bat executableJar -q
```
Verify that `build\libs\freerouting-current-executable.jar` was freshly generated.

### Step 2: Determine Next `-RCx.jar` Version & Copy to `scripts/benchmark/binaries/`
1. Inspect existing RC binaries in `c:\Work\freerouting\scripts\benchmark\binaries\`:
   ```powershell
   Get-ChildItem "scripts/benchmark/binaries/freerouting-*-RC*.jar" | Sort-Object Name
   ```
2. Determine the next sequential RC number (for example, if `freerouting-2.6.0-RC3.jar` is the latest, the new version label is `2.6.0-RC4` and filename is `freerouting-2.6.0-RC4.jar`).
3. Copy the newly built executable JAR to both the new `-RCx.jar` and `freerouting-current.jar`:
   ```powershell
   $nextLabel = "2.6.0-RC4" # Increment from highest existing RCx
   $destJar = "scripts/benchmark/binaries/freerouting-$nextLabel.jar"
   Copy-Item "build/libs/freerouting-current-executable.jar" $destJar -Force
   Copy-Item "build/libs/freerouting-current-executable.jar" "scripts/benchmark/binaries/freerouting-current.jar" -Force
   ```

### Step 3: Run PCBench Corpus Benchmark (Tier T First, then Nightly Tiers A-D)
1. **Tier T Quick Canary & Improvement Benchmark (~25-30 min at 8 workers):**
   Execute the PCBench benchmark for the new `-RCx.jar` on the **Tier T suite** (`-Tier "T"`), piping verbose output to a log file so the conversation context stays clean:
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts/pcbench/Run-PCBenchCorpusBenchmark.ps1 `
     -Tier "T" `
     -VersionLabel $nextLabel `
     -JarPath $destJar `
     -Workers 8 > "logs/pcbench-$nextLabel-tier-t.log" 2>&1
   ```
   Inspect results for immediate regressions (0 new router-introduced violations, clean regression sentinels) and improvement headroom on imperfect boards.

2. **Full Nightly Benchmark (Tiers A, B, C, D; <8h at 8 workers):**
   Continue across the full nightly suite (`-Tier "All"`, which runs `T,D,C,B,A` in Longest-Processing-Time-First order and skips opt-in Stress Tier `S`; already-completed Tier T boards are skipped via cache):
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts/pcbench/Run-PCBenchCorpusBenchmark.ps1 `
     -Tier "All" `
     -VersionLabel $nextLabel `
     -JarPath $destJar `
     -Workers 8 > "logs/pcbench-$nextLabel.log" 2>&1
   ```
   *(Note: Extreme multi-hour boards live in opt-in **Tier S** and are run pre-release via `-Tier "S"` or `-Tier "T,D,C,B,A,S"`. Always run as a background task; do not poll in a tight loop.)*

### Step 4: Regenerate Reports & Check for Regressions
1. Regenerate the Markdown and HTML benchmark summaries:
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts/benchmark/run-benchmarks.ps1 -ReportOnly > "logs/benchmark-report-$nextLabel.log" 2>&1
   ```
2. Compare the new `$nextLabel` results against the previous RC and `2.5.0` baseline:
   - Check **Clearance Violations** (critical priority: must be 0 new router-introduced violations).
   - Check **Unrouted Connections / Completion Rate**.
   - Check **Normalized Score** and **Execution Time / Peak Heap**.
3. Present a concise **PCBench Regression Summary Table** (`$nextLabel` vs previous `RC` vs `2.5.0`) to the maintainer.
