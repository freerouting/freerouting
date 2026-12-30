---
name: github-automation
description: >
  Best practices and rules for GitHub CLI operations (gh pr, gh issue) in Freerouting.
  Covers markdown description integrity via --body-file, scripts/dev/pr_workflow.py,
  label taxonomy, Copilot Lite review convergence, and merge policies.
  Triggers on: github, gh, pr, pull request, issue, gh pr create, gh pr edit.
metadata:
  project: freerouting
  version: "2.0"
user-invocable: false
---

# GitHub Automation & CLI Best Practices

This skill defines mandatory procedures and tooling for interacting with GitHub in Freerouting.

## 1. Markdown Body Integrity (Critical)

### Rule: Always use `--body-file <path>`
When creating or editing pull requests or issues (`gh pr create`, `gh pr edit`, `gh issue create`, `gh issue edit`, or `scripts/dev/pr_workflow.py open`), **always write the markdown description to a file (for example `logs/pr_<slug>.md`) and pass `--body-file`**:

```powershell
python scripts/dev/pr_workflow.py open --title "..." --body-file "logs/pr_body.md" --label routing-engine --label Java
gh pr edit <pr-number> --body-file "logs/pr_body.md"
```

Never pass inline multi-line markdown via `--body "..."` in PowerShell, Bash, or Python — shell/escape parsing corrupts backslashes and backticks (`\this`, `\fixtures`, `\routing`, `\BatchOptimizer`).

## 2. Preferred PR Lifecycle Tool (`scripts/dev/pr_workflow.py`)

Prefer `scripts/dev/pr_workflow.py` over manual multi-step `gh` / GraphQL polling loops:

- **Open PR + milestone + Copilot review:**
  ```powershell
  python scripts/dev/pr_workflow.py open --title "..." --body-file logs/pr.md --label routing-engine --label Java
  ```
  Automatically selects the highest open versioned milestone (e.g. `2.7`) if `--milestone` is omitted, and posts `@copilot review` (because `--reviewer "@copilot"` does not reliably trigger Copilot Lite).
- **Single-command CI + Copilot convergence wait:**
  ```powershell
  python scripts/dev/pr_workflow.py wait --pr <number> --approve-runs --format text
  ```
  Runs in one background task until **both** all CI checks on the current head SHA and Copilot Lite finish. Exits `0` when ready to merge, `2` when unresolved threads / CI failures / milestone issues remain, `3` on timeout.
- **Reply and resolve review threads (immune to shell quoting):**
  ```powershell
  python scripts/dev/pr_workflow.py resolve --pr <number> --thread-id <PRRT_...> --comment-id <id> --reply "Fixed in <sha>." --trigger-copilot
  # Or batch multiple threads from JSON [{thread_id, comment_id?, reply?}]:
  python scripts/dev/pr_workflow.py resolve --pr <number> --batch logs/replies.json --trigger-copilot
  ```
- **Verify gates and merge:**
  ```powershell
  python scripts/dev/pr_workflow.py merge --pr <number>
  ```
  Verifies all checks green, 0 unresolved threads, valid open versioned milestone (updating PR + open closing issues if needed), and `CLEAN` merge state, then merges with `--merge --delete-branch` and fast-forwards local `master`.

## 3. Repository Merge & Milestone Rules

- **Merge method:** Squash merges are **disabled** on `freerouting/freerouting`. Always use `gh pr merge <number> --merge --delete-branch` (or `pr_workflow.py merge`).
- **Issue Milestone Rule (When Starting Work):** Immediately set the target issue's milestone (if unset or `"Future"`) to the highest open versioned milestone (e.g. `2.7`):
  ```powershell
  gh issue edit <issue-number> --milestone "<next-release-milestone>"
  ```
- **PR & Closing-Issue Milestone Verification:** Before merging, ensure both the PR and every issue in `closingIssuesReferences` carry the open release milestone (never `"Future"` or a closed milestone).
- **Merge Authorization Policy:**
  - **Standard Mode (Default):** Never merge without explicit maintainer confirmation. Present the PR link, check status, Copilot summary, and resolved threads, and wait.
  - **Pre-Approved Epic Autopilot:** Only when the maintainer has explicitly pre-authorized merging green PRs for a scoped workstream plan (see [`autonomous-epic`](../autonomous-epic/SKILL.md)), you may run `pr_workflow.py merge` once every hard safety gate passes (100% CI green, Copilot review complete, 0 unresolved threads, valid milestone, 0 new DRC violations, no escalation trigger fired).

## 4. PR Review & Processing Checklist

1. **Maintainer Edit Access & Checkout:** Check `gh pr view <number> --json maintainerCanModify`. If `true` and the fork is writable, check out and push fixes directly to the PR branch (`gh pr checkout <number>`). If the fork is archived/deleted, work on a branch in `origin`.
2. **Base Branch Up-to-Date & Conflict Resolution:** Fetch `origin/master`, merge if behind/conflicting, resolve cleanly, and verify compilation.
3. **GitHub Copilot Lite Convergence Loop:**
   - Trigger `@copilot review` at least once on every PR (`pr_workflow.py open` does this automatically).
   - Wait for **both** CI and Copilot via `pr_workflow.py wait --pr <number> --approve-runs`.
   - Evaluate every finding objectively: fix all valid bugs/edge cases in local commits, reply with the fix SHA, and resolve every thread via `pr_workflow.py resolve`.
   - For proven static-analysis false positives (for example defensive null checks on legacy `.frb`-deserialized fields such as `board.rules.differentialPairs`), reply with a concise technical justification and resolve the thread autonomously without blocking the maintainer.
   - Re-trigger `@copilot review` after substantive code fixes and confirm convergence.
4. **Approve and Monitor CI Checks:** Approve `action_required` workflow runs on external fork PRs (`--approve-runs`) and wait until all checks pass.
5. **Issue Validity & Unit Test Coverage:** Verify the bug/feature still applies on current `master` and has unit/fixture tests demonstrating the issue and covering edge cases.
6. **Scoped Formatting & Quality Gates:**
   ```powershell
   python scripts/dev/format_changed.py
   .\gradlew.bat spotlessCheck checkstyleMain checkstyleTest -q
   pre-commit run --files <changed-files>
   ```
   (Run `pre-commit run --all-files` when the working tree has no unrelated dirty benchmark outputs.)
7. **Security & Privacy Audit:**
   - No secrets, API keys, tokens, or internal URLs.
   - No unsanctioned telemetry or outbound network requests.
   - Guard against path traversal (`../`), command injection, unsafe reflection, and insecure deserialization.
   - Reject new shorthand CLI parameters (`-xyz`) unless explicitly approved by the maintainer; require long-form `--<section>.<property>=<value>`.
   - Trusted, vulnerability-free dependencies only.
8. **Pre-Merge Summary:** Confirm 0 unresolved review threads, Copilot Lite completed, CI 100% green, and versioned milestone set.

## 5. Standard Label Taxonomy

Apply relevant labels when creating PRs or issues:
- `routing-engine`: Core routing pipeline, algorithms, optimizer, DRC.
- `bug` / `enhancement`: Type classification.
- `Java` / `Python`: Primary language(s) modified.
- `GUI`: Swing interface, rendering, user interaction.
- `KiCad`: KiCad DSN/SES format and integration concerns.
- `API` / `MCP` / `CI` / `documentation`: Subsystem labels.
