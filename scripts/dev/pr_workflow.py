#!/usr/bin/env python3
"""Autonomous PR lifecycle helper for Freerouting.

Consolidates repetitive GitHub CLI operations (creating PRs with --body-file,
triggering Copilot Lite review, waiting for both CI and Copilot to settle,
replying/resolving review threads via stdin JSON, enforcing versioned
milestones, and merging with --merge --delete-branch --match-head-commit).

Usage examples:
  python scripts/dev/pr_workflow.py open --title "..." --body-file logs/pr.md --label routing-engine --label Java
  python scripts/dev/pr_workflow.py wait --pr 1383 --approve-runs
  python scripts/dev/pr_workflow.py status --pr 1383 --format text
  python scripts/dev/pr_workflow.py resolve --pr 1383 --thread-id PRRT_... --comment-id 12345 --reply "Fixed in abc123."
  python scripts/dev/pr_workflow.py resolve --pr 1383 --batch logs/replies.json --trigger-copilot
  python scripts/dev/pr_workflow.py merge --pr 1383
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import subprocess
import sys
import time
from typing import Any

OWNER = "freerouting"
REPO = "freerouting"

_SEMVER_RE = re.compile(r"^v?(\d+)\.(\d+)(?:\.(\d+))?$")
_COPILOT_LOGINS = frozenset(
    {
        "copilot-pull-request-reviewer",
        "copilot-pull-request-reviewer[bot]",
        "copilot-swe-agent",
        "copilot-swe-agent[bot]",
        "Copilot",
    }
)
_COPILOT_PROGRESS_RE = re.compile(
    r"(still reviewing|reviewing your|working on|in progress|analyzing)",
    re.IGNORECASE,
)
_PASS_CONCLUSIONS = frozenset({"SUCCESS", "NEUTRAL", "SKIPPED"})
_FAIL_CONCLUSIONS = frozenset(
    {"FAILURE", "TIMED_OUT", "ACTION_REQUIRED", "STARTUP_FAILURE", "STALE"}
)


def run_cmd(
    cmd: list[str],
    *,
    input_text: str | None = None,
    check: bool = True,
) -> subprocess.CompletedProcess[str]:
    """Run a command with UTF-8 encoding and return the CompletedProcess."""
    return subprocess.run(
        cmd,
        input=input_text,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=check,
    )


def gh_graphql(query: str, variables: dict[str, Any] | None = None) -> dict[str, Any]:
    """Execute a GitHub GraphQL query/mutation safely via stdin JSON."""
    payload: dict[str, Any] = {"query": query}
    if variables:
        payload["variables"] = variables
    res = run_cmd(["gh", "api", "graphql", "--input", "-"], input_text=json.dumps(payload))
    data = json.loads(res.stdout) if res.stdout.strip() else {}
    if data.get("errors"):
        raise RuntimeError(f"GraphQL errors: {json.dumps(data['errors'])}")
    return data


def parse_version_tuple(title: str) -> tuple[int, int, int] | None:
    """Parse a release milestone title like '2.7' or '2.7.1' into a sortable tuple."""
    m = _SEMVER_RE.match(title.strip())
    if not m:
        return None
    return (int(m.group(1)), int(m.group(2)), int(m.group(3) or 0))


def select_latest_open_versioned_milestone(milestones: list[dict[str, Any]]) -> str | None:
    """Return the highest semver-numbered open milestone title, or None."""
    best_tuple: tuple[int, int, int] | None = None
    best_title: str | None = None
    for ms in milestones:
        if ms.get("state") not in ("open", "OPEN"):
            continue
        title = str(ms.get("title") or "").strip()
        ver = parse_version_tuple(title)
        if ver is not None and (best_tuple is None or ver > best_tuple):
            best_tuple = ver
            best_title = title
    return best_title


def fetch_latest_open_milestone() -> str | None:
    """Query GitHub for the highest open versioned milestone in this repository."""
    res = run_cmd(["gh", "api", f"repos/{OWNER}/{REPO}/milestones?state=open&per_page=100"])
    milestones = json.loads(res.stdout) if res.stdout.strip() else []
    return select_latest_open_versioned_milestone(milestones)


def parse_iso_timestamp(ts: str | None) -> float:
    """Parse an ISO-8601 UTC timestamp string into epoch seconds (0.0 if missing)."""
    if not ts:
        return 0.0
    try:
        return datetime.fromisoformat(ts.replace("Z", "+00:00")).timestamp()
    except ValueError:
        return 0.0


def _check_identity(item: dict[str, Any]) -> tuple[str, str]:
    """Identify a check by both its source (workflow/app) and name so distinct apps never collide."""
    typename = item.get("__typename", "")
    if typename == "StatusContext":
        return ("StatusContext", str(item.get("context") or "unknown"))

    name = str(item.get("name") or "unknown")
    suite = item.get("checkSuite") or {}
    wf_name = (((suite.get("workflowRun") or {}).get("workflow") or {}).get("name") or "").strip()
    app_slug = ((suite.get("app") or {}).get("slug") or "").strip()
    source = wf_name or app_slug or "CheckRun"
    return (source, name)


def _check_rank_key(item: dict[str, Any]) -> tuple[float, int, float]:
    """Rank check runs by start time; queued runs with null startedAt always outrank older runs."""
    typename = item.get("__typename", "")
    if typename == "StatusContext":
        created = parse_iso_timestamp(item.get("createdAt"))
        state = str(item.get("state") or "").upper()
        is_pending = 1 if state not in ("SUCCESS", "FAILURE", "ERROR") else 0
        rank_ts = float("inf") if (is_pending and created == 0.0) else created
        return (rank_ts, is_pending, created)

    started = parse_iso_timestamp(item.get("startedAt"))
    completed = parse_iso_timestamp(item.get("completedAt"))
    status = str(item.get("status") or "").upper()
    is_pending = 1 if status != "COMPLETED" else 0
    # Queued checks in GitHub GraphQL can have startedAt == null; never let an older completed run hide them.
    rank_ts = float("inf") if (is_pending and started == 0.0) else started
    return (rank_ts, is_pending, completed)


def summarize_checks(rollup: list[dict[str, Any]]) -> dict[str, Any]:
    """Deduplicate statusCheckRollup entries by (source, name), keeping the newest started/queued run."""
    latest_by_key: dict[tuple[str, str], tuple[tuple[float, int, float], dict[str, Any]]] = {}
    for item in rollup:
        key = _check_identity(item)
        rank = _check_rank_key(item)
        prev = latest_by_key.get(key)
        if prev is None or rank >= prev[0]:
            latest_by_key[key] = (rank, dict(item))

    passed: list[str] = []
    failed: list[dict[str, str]] = []
    pending: list[str] = []

    for (source, name), (_, item) in sorted(latest_by_key.items()):
        display_name = name if source in ("CheckRun", "StatusContext") else f"{source} / {name}"
        typename = item.get("__typename", "")
        if typename == "StatusContext":
            state = str(item.get("state") or "").upper()
            if state == "SUCCESS":
                passed.append(display_name)
            elif state in ("FAILURE", "ERROR"):
                failed.append(
                    {"name": display_name, "conclusion": state, "url": item.get("targetUrl", "")}
                )
            else:
                pending.append(display_name)
            continue

        status = str(item.get("status") or "").upper()
        conclusion = str(item.get("conclusion") or "").upper()
        if status != "COMPLETED":
            pending.append(display_name)
        elif conclusion in _PASS_CONCLUSIONS:
            passed.append(display_name)
        elif conclusion == "CANCELLED" or conclusion in _FAIL_CONCLUSIONS:
            failed.append(
                {"name": display_name, "conclusion": conclusion, "url": item.get("detailsUrl", "")}
            )
        else:
            pending.append(display_name)

    return {
        "total": len(latest_by_key),
        "passed": len(passed),
        "failed": len(failed),
        "pending": len(pending),
        "all_passed": len(latest_by_key) > 0 and len(failed) == 0 and len(pending) == 0,
        "pending_checks": pending,
        "failed_checks": failed,
    }


def evaluate_copilot_status(
    head_oid: str,
    reviews: list[dict[str, Any]],
    comments: list[dict[str, Any]],
) -> dict[str, Any]:
    """Determine whether Copilot Lite has finished reviewing the current PR head.

    Fail-closed review gate rules:
    1. Only formal ``PullRequestReview`` records targeting exact ``head_oid`` with state
       ``APPROVED`` or ``COMMENTED`` (excluding ``DISMISSED`` and ``CHANGES_REQUESTED``)
       can satisfy the automatic merge gate without manual acknowledgment.
    2. A latest formal review on ``head_oid`` with state ``CHANGES_REQUESTED`` marks
       ``changes_requested=True`` and blocks merge even if there are zero inline threads.
    3. A comment-only Copilot reply mentioning ``head_oid[:7]`` after the latest
       ``@copilot review`` trigger wakes up ``wait`` (unless it is a progress notice),
       prints verbatim, and always sets ``has_blocking_comment=True`` so callers must inspect
       the comment and pass ``--ack-copilot-comment`` to ``merge`` if it is clean.
    """
    short_head = head_oid[:7].lower()
    latest_trigger_ts = 0.0
    trigger_has_eyes = False
    for comment in comments:
        body = str(comment.get("body") or "")
        if "@copilot review" in body.lower():
            ts = parse_iso_timestamp(comment.get("createdAt"))
            if ts >= latest_trigger_ts:
                latest_trigger_ts = ts
                reactions = comment.get("reactionGroups") or []
                trigger_has_eyes = any(
                    r.get("content") == "EYES"
                    and ((r.get("users") or {}).get("totalCount") or 0) > 0
                    for r in reactions
                )

    copilot_reviews = [
        r for r in reviews if ((r.get("author") or {}).get("login") or "") in _COPILOT_LOGINS
    ]
    all_head_reviews = [
        r
        for r in copilot_reviews
        if ((r.get("commit") or {}).get("oid") or "") == head_oid
        and str(r.get("state") or "").upper() != "DISMISSED"
    ]
    # A CHANGES_REQUESTED review on head_oid stays active until a strictly later APPROVED review.
    changes_requested = False
    latest_all_head_ts = 0.0
    latest_all_head_state = ""
    for r in all_head_reviews:
        st = str(r.get("state") or "").upper()
        latest_all_head_state = st
        latest_all_head_ts = max(latest_all_head_ts, parse_iso_timestamp(r.get("submittedAt")))
        if st == "CHANGES_REQUESTED":
            changes_requested = True
        elif st == "APPROVED":
            changes_requested = False

    post_trigger_head_reviews = [
        r
        for r in all_head_reviews
        if latest_trigger_ts == 0.0 or parse_iso_timestamp(r.get("submittedAt")) >= latest_trigger_ts
    ]
    latest_head_review = post_trigger_head_reviews[-1] if post_trigger_head_reviews else None
    latest_head_state = str(latest_head_review.get("state") or "").upper() if latest_head_review else ""
    latest_review_body = str(latest_head_review.get("body") or "").strip() if latest_head_review else ""
    approved_head = (not changes_requested) and latest_head_state == "APPROVED"
    commented_head = (not changes_requested) and latest_head_state == "COMMENTED"

    matching_comments: list[dict[str, Any]] = []
    for c in comments:
        author = ((c.get("author") or {}).get("login") or "")
        if author not in _COPILOT_LOGINS:
            continue
        ts = parse_iso_timestamp(c.get("createdAt"))
        body = str(c.get("body") or "")
        if latest_trigger_ts > 0.0 and ts >= latest_trigger_ts and short_head and short_head in body.lower():
            if _COPILOT_PROGRESS_RE.search(body):
                continue
            matching_comments.append(c)

    replied_for_head = len(matching_comments) > 0
    latest_comment = matching_comments[-1] if matching_comments else None
    latest_comment_body = str(latest_comment.get("body") or "").strip() if latest_comment else ""
    latest_comment_ts = (
        parse_iso_timestamp(latest_comment.get("createdAt")) if latest_comment else 0.0
    )

    # Fail-closed whenever Copilot leaves a non-empty review summary (COMMENTED) or an issue
    # comment not superseded by a strictly newer APPROVED review on head_oid.
    comment_needs_ack = (commented_head and bool(latest_review_body)) or (
        replied_for_head and (not approved_head or latest_comment_ts >= latest_all_head_ts)
    )
    has_blocking_comment = comment_needs_ack

    # Wait for post-trigger activity whenever an explicit @copilot review trigger exists.
    done = bool(post_trigger_head_reviews) or replied_for_head
    reviewed_head = approved_head or (commented_head and not latest_review_body)

    latest_review_oid = (
        ((copilot_reviews[-1].get("commit") or {}).get("oid") or "") if copilot_reviews else ""
    )
    return {
        "done": done,
        "in_progress": (not done) and (latest_trigger_ts > 0.0 or trigger_has_eyes),
        "review_count": len(copilot_reviews),
        "latest_review_oid": latest_review_oid,
        "latest_head_review_state": latest_all_head_state,
        "latest_review_body": latest_review_body,
        "reviewed_current_head": reviewed_head,
        "changes_requested": changes_requested,
        "replied_for_head": replied_for_head,
        "has_blocking_comment": has_blocking_comment,
        "latest_comment": latest_comment_body,
    }


def fetch_pr_snapshot(pr_number: int) -> dict[str, Any]:
    """Fetch complete PR state, paginated CI checks, reviews, comments, and paginated review threads."""
    base_query = """
    query($owner: String!, $repo: String!, $number: Int!) {
      repository(owner: $owner, name: $repo) {
        pullRequest(number: $number) {
          number
          title
          url
          state
          isDraft
          headRefName
          headRefOid
          baseRefName
          mergeStateStatus
          milestone { title state }
          closingIssuesReferences(first: 100) {
            pageInfo { hasNextPage endCursor }
            nodes {
              number
              title
              state
              repository { nameWithOwner }
              milestone { title state }
            }
          }
          commits(last: 1) {
            nodes {
              commit {
                statusCheckRollup {
                  contexts(first: 100) {
                    pageInfo { hasNextPage endCursor }
                    nodes {
                      __typename
                      ... on CheckRun {
                        name
                        status
                        conclusion
                        startedAt
                        completedAt
                        detailsUrl
                        checkSuite {
                          app { slug }
                          workflowRun { workflow { name } }
                        }
                      }
                      ... on StatusContext {
                        context
                        state
                        createdAt
                        targetUrl
                      }
                    }
                  }
                }
              }
            }
          }
          reviews(last: 50) {
            nodes {
              author { login }
              state
              body
              submittedAt
              commit { oid }
            }
          }
          comments(last: 50) {
            nodes {
              author { login }
              body
              createdAt
              reactionGroups {
                content
                users { totalCount }
              }
            }
          }
          reviewThreads(first: 100) {
            pageInfo { hasNextPage endCursor }
            nodes {
              id
              isResolved
              isOutdated
              path
              line
              comments(first: 5) {
                nodes {
                  databaseId
                  author { login }
                  body
                  createdAt
                }
              }
            }
          }
        }
      }
    }
    """
    data = gh_graphql(base_query, {"owner": OWNER, "repo": REPO, "number": pr_number})
    pr = data["data"]["repository"]["pullRequest"]
    if pr is None:
        raise RuntimeError(f"PR #{pr_number} not found.")

    # Paginate statusCheckRollup contexts beyond the first 100 if needed.
    commit_nodes = (pr.get("commits") or {}).get("nodes") or []
    if commit_nodes:
        contexts = ((commit_nodes[-1].get("commit") or {}).get("statusCheckRollup") or {}).get("contexts") or {}
        page_info = contexts.get("pageInfo") or {}
        while page_info.get("hasNextPage") and page_info.get("endCursor"):
            more_checks_query = """
            query($owner: String!, $repo: String!, $number: Int!, $after: String!) {
              repository(owner: $owner, name: $repo) {
                pullRequest(number: $number) {
                  commits(last: 1) {
                    nodes {
                      commit {
                        statusCheckRollup {
                          contexts(first: 100, after: $after) {
                            pageInfo { hasNextPage endCursor }
                            nodes {
                              __typename
                              ... on CheckRun {
                                name status conclusion startedAt completedAt detailsUrl
                                checkSuite {
                                  app { slug }
                                  workflowRun { workflow { name } }
                                }
                              }
                              ... on StatusContext {
                                context state createdAt targetUrl
                              }
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
            """
            more = gh_graphql(
                more_checks_query,
                {"owner": OWNER, "repo": REPO, "number": pr_number, "after": page_info["endCursor"]},
            )
            more_commits = (more["data"]["repository"]["pullRequest"].get("commits") or {}).get("nodes") or []
            if not more_commits:
                break
            more_ctx = ((more_commits[-1].get("commit") or {}).get("statusCheckRollup") or {}).get("contexts") or {}
            contexts.setdefault("nodes", []).extend(more_ctx.get("nodes") or [])
            page_info = more_ctx.get("pageInfo") or {}

    # Paginate reviewThreads beyond the first 100 if needed.
    threads_conn = pr.get("reviewThreads") or {}
    t_page = threads_conn.get("pageInfo") or {}
    while t_page.get("hasNextPage") and t_page.get("endCursor"):
        more_threads_query = """
        query($owner: String!, $repo: String!, $number: Int!, $after: String!) {
          repository(owner: $owner, name: $repo) {
            pullRequest(number: $number) {
              reviewThreads(first: 100, after: $after) {
                pageInfo { hasNextPage endCursor }
                nodes {
                  id isResolved isOutdated path line
                  comments(first: 5) {
                    nodes { databaseId author { login } body createdAt }
                  }
                }
              }
            }
          }
        }
        """
        more_t = gh_graphql(
            more_threads_query,
            {"owner": OWNER, "repo": REPO, "number": pr_number, "after": t_page["endCursor"]},
        )
        more_conn = more_t["data"]["repository"]["pullRequest"].get("reviewThreads") or {}
        threads_conn.setdefault("nodes", []).extend(more_conn.get("nodes") or [])
        t_page = more_conn.get("pageInfo") or {}

    # Paginate closingIssuesReferences beyond the first 100 if needed.
    closing_conn = pr.get("closingIssuesReferences") or {}
    c_page = closing_conn.get("pageInfo") or {}
    while c_page.get("hasNextPage") and c_page.get("endCursor"):
        more_closing_query = """
        query($owner: String!, $repo: String!, $number: Int!, $after: String!) {
          repository(owner: $owner, name: $repo) {
            pullRequest(number: $number) {
              closingIssuesReferences(first: 100, after: $after) {
                pageInfo { hasNextPage endCursor }
                nodes {
                  number title state
                  repository { nameWithOwner }
                  milestone { title state }
                }
              }
            }
          }
        }
        """
        more_c = gh_graphql(
            more_closing_query,
            {"owner": OWNER, "repo": REPO, "number": pr_number, "after": c_page["endCursor"]},
        )
        more_c_conn = more_c["data"]["repository"]["pullRequest"].get("closingIssuesReferences") or {}
        closing_conn.setdefault("nodes", []).extend(more_c_conn.get("nodes") or [])
        c_page = more_c_conn.get("pageInfo") or {}

    return pr


def approve_pending_workflow_runs(head_oid: str) -> list[int]:
    """Approve any workflow runs awaiting maintainer approval for the given commit SHA."""
    res = run_cmd(
        [
            "gh",
            "run",
            "list",
            "--commit",
            head_oid,
            "--status",
            "action_required",
            "--json",
            "databaseId,name",
        ],
        check=False,
    )
    if res.returncode != 0 or not res.stdout.strip():
        return []
    runs = json.loads(res.stdout)
    approved: list[int] = []
    for run in runs:
        run_id = run.get("databaseId")
        if run_id is not None:
            approve_res = run_cmd(["gh", "run", "approve", str(run_id)], check=False)
            if approve_res.returncode == 0:
                approved.append(int(run_id))
    return approved


def build_pr_digest(
    pr: dict[str, Any],
    *,
    require_copilot: bool = True,
    ack_copilot_comment: bool = False,
    expected_milestone: str | None = None,
) -> dict[str, Any]:
    """Build a compact machine- and human-readable status digest from raw PR GraphQL data."""
    head_oid = pr["headRefOid"]
    commit_nodes = (pr.get("commits") or {}).get("nodes") or []
    rollup_nodes = (
        ((((commit_nodes[-1].get("commit") or {}).get("statusCheckRollup") or {}).get("contexts") or {}).get("nodes") or [])
        if commit_nodes
        else []
    )
    ci = summarize_checks(rollup_nodes)
    reviews = (pr.get("reviews") or {}).get("nodes") or []
    comments = (pr.get("comments") or {}).get("nodes") or []
    copilot = evaluate_copilot_status(head_oid, reviews, comments)

    unresolved_threads: list[dict[str, Any]] = []
    all_threads = (pr.get("reviewThreads") or {}).get("nodes") or []
    for thread in all_threads:
        if thread.get("isResolved"):
            continue
        t_comments = (thread.get("comments") or {}).get("nodes") or []
        first = t_comments[0] if t_comments else {}
        body = str(first.get("body") or "").strip()
        excerpt = re.sub(r"\s+", " ", body)[:280]
        unresolved_threads.append(
            {
                "thread_id": thread.get("id"),
                "comment_id": first.get("databaseId"),
                "author": ((first.get("author") or {}).get("login") or "unknown"),
                "path": thread.get("path") or "",
                "line": thread.get("line"),
                "outdated": bool(thread.get("isOutdated")),
                "excerpt": excerpt,
            }
        )

    ms_obj = pr.get("milestone") or {}
    ms_title = ms_obj.get("title")
    ms_state = ms_obj.get("state")
    milestone_valid = (
        bool(ms_title)
        and ms_state == "OPEN"
        and parse_version_tuple(str(ms_title)) is not None
        and (expected_milestone is None or ms_title == expected_milestone)
    )

    repo_full_name = f"{OWNER}/{REPO}".lower()
    raw_closing_issues = (pr.get("closingIssuesReferences") or {}).get("nodes") or []
    closing_issues = [
        iss
        for iss in raw_closing_issues
        if not iss.get("repository")
        or str((iss.get("repository") or {}).get("nameWithOwner") or "").lower() == repo_full_name
    ]
    target_issue_ms = expected_milestone or (ms_title if milestone_valid else None)
    mismatched_closing_issues: list[int] = []
    for issue in closing_issues:
        iss_ms_obj = issue.get("milestone") or {}
        iss_title = iss_ms_obj.get("title")
        iss_state = iss_ms_obj.get("state")
        if (
            not iss_title
            or iss_title == "Future"
            or iss_state != "OPEN"
            or (target_issue_ms is not None and iss_title != target_issue_ms)
        ):
            mismatched_closing_issues.append(int(issue["number"]))

    merge_state = pr.get("mergeStateStatus") or "UNKNOWN"
    copilot_ok = (not require_copilot) or (
        copilot["done"]
        and not copilot["changes_requested"]
        and (not copilot["has_blocking_comment"] or ack_copilot_comment)
    )
    ready_to_merge = (
        pr.get("state") == "OPEN"
        and not pr.get("isDraft")
        and ci["all_passed"]
        and copilot_ok
        and len(unresolved_threads) == 0
        and milestone_valid
        and len(mismatched_closing_issues) == 0
        and merge_state == "CLEAN"
    )

    return {
        "pr": pr["number"],
        "title": pr["title"],
        "url": pr["url"],
        "state": pr["state"],
        "head_oid": head_oid[:12],
        "head_oid_full": head_oid,
        "merge_state": merge_state,
        "milestone": {
            "title": ms_title,
            "state": ms_state,
            "valid": milestone_valid,
            "mismatched_closing_issues": mismatched_closing_issues,
        },
        "closing_issues": closing_issues,
        "ci": ci,
        "copilot": copilot,
        "unresolved_thread_count": len(unresolved_threads),
        "unresolved_threads": unresolved_threads,
        "ready_to_merge": ready_to_merge,
    }


def format_digest_text(digest: dict[str, Any]) -> str:
    """Render a compact Markdown/text summary of a PR digest."""
    ci = digest["ci"]
    cop = digest["copilot"]
    ms = digest["milestone"]
    cop_state = (
        "changes_requested"
        if cop.get("changes_requested")
        else (
            "comment_needs_review"
            if cop.get("has_blocking_comment")
            else ("done" if cop["done"] else ("in_progress" if cop["in_progress"] else "not_triggered"))
        )
    )
    lines = [
        f"PR #{digest['pr']} ({digest['head_oid']}) — {digest['title']}",
        f"  URL: {digest['url']}",
        f"  State: {digest['state']} | Merge: {digest['merge_state']} | Milestone: {ms['title'] or 'NONE'} ({'OK' if ms['valid'] else 'NEEDS_FIX'})",
        f"  CI: {ci['passed']}/{ci['total']} passed, {ci['pending']} pending, {ci['failed']} failed",
        f"  Copilot: {cop_state} (reviews={cop['review_count']})",
        f"  Unresolved threads: {digest['unresolved_thread_count']} | Ready to merge: {digest['ready_to_merge']}",
    ]
    if ms.get("mismatched_closing_issues"):
        lines.append(f"  [MILESTONE] Closing issues needing milestone alignment: {ms['mismatched_closing_issues']}")
    for chk in ci["failed_checks"]:
        lines.append(f"  [FAIL] {chk['name']}: {chk['conclusion']} ({chk['url']})")
    for thr in digest["unresolved_threads"]:
        lines.append(
            f"  [THREAD {thr['thread_id']} / comment {thr['comment_id']}] "
            f"{thr['author']} @ {thr['path']}:{thr['line']} — {thr['excerpt']}"
        )
    if cop.get("latest_review_body"):
        lines.append("  [COPILOT REVIEW SUMMARY]")
        for rline in cop["latest_review_body"].splitlines()[:25]:
            lines.append(f"    {rline}")
    if cop.get("latest_comment"):
        lines.append("  [COPILOT COMMENT]")
        for cline in cop["latest_comment"].splitlines():
            lines.append(f"    {cline}")
    return "\n".join(lines)


def ensure_release_milestone(
    pr_number: int,
    digest: dict[str, Any],
    target_milestone: str | None,
) -> str | None:
    """Ensure the PR and all closing issues carry the exact target open release milestone."""
    pr_ms_valid = digest["milestone"]["valid"]
    pr_ms_title = digest["milestone"]["title"]
    milestone = target_milestone or (pr_ms_title if pr_ms_valid else None) or fetch_latest_open_milestone()
    if not milestone:
        return None

    if not pr_ms_valid or pr_ms_title != milestone:
        run_cmd(["gh", "pr", "edit", str(pr_number), "--milestone", milestone])

    for issue in digest.get("closing_issues") or []:
        iss_ms = (issue.get("milestone") or {}).get("title")
        iss_ms_state = (issue.get("milestone") or {}).get("state")
        if iss_ms != milestone or iss_ms_state != "OPEN":
            run_cmd(["gh", "issue", "edit", str(issue["number"]), "--milestone", milestone])

    return milestone


def cmd_open(args: argparse.Namespace) -> int:
    body_path = Path(args.body_file)
    if not body_path.is_file() or body_path.stat().st_size == 0:
        print(f"Error: --body-file '{body_path}' does not exist or is empty.", file=sys.stderr)
        return 1

    milestone = args.milestone or fetch_latest_open_milestone()
    cmd = [
        "gh",
        "pr",
        "create",
        "--title",
        args.title,
        "--body-file",
        str(body_path),
        "--base",
        args.base,
    ]
    if args.head:
        cmd.extend(["--head", args.head])
    if milestone:
        cmd.extend(["--milestone", milestone])
    for label in args.label or []:
        cmd.extend(["--label", label])
    if args.draft:
        cmd.append("--draft")

    res = run_cmd(cmd)
    url = res.stdout.strip().splitlines()[-1].strip()
    m = re.search(r"/pull/(\d+)$", url)
    if not m:
        print(f"Error: could not parse PR number from output: {res.stdout}", file=sys.stderr)
        return 1
    pr_num = int(m.group(1))

    copilot_triggered = False
    if not args.no_copilot and not args.draft:
        run_cmd(["gh", "pr", "comment", str(pr_num), "--body", "@copilot review"])
        copilot_triggered = True

    result = {
        "pr": pr_num,
        "url": url,
        "milestone": milestone,
        "copilot_triggered": copilot_triggered,
    }
    print(json.dumps(result, indent=2))
    return 0


def cmd_status_or_wait(args: argparse.Namespace, *, wait: bool) -> int:
    deadline = time.monotonic() + (args.timeout if wait else 0)
    last_state_key = ""
    while True:
        pr = fetch_pr_snapshot(args.pr)
        if args.approve_runs:
            approved = approve_pending_workflow_runs(pr["headRefOid"])
            if approved:
                print(f"[approved workflow runs: {approved}]", file=sys.stderr, flush=True)

        digest = build_pr_digest(
            pr,
            require_copilot=not args.no_copilot,
            ack_copilot_comment=args.ack_copilot_comment,
            expected_milestone=args.expected_milestone,
        )
        ci = digest["ci"]
        cop = digest["copilot"]

        ci_settled = ci["total"] > 0 and ci["pending"] == 0
        copilot_settled = args.no_copilot or cop["done"]

        if not wait or (ci_settled and copilot_settled):
            if args.format == "text":
                print(format_digest_text(digest))
            else:
                print(json.dumps(digest, indent=2))
            return 0 if digest["ready_to_merge"] else 2

        state_key = (
            f"PR #{args.pr} ({digest['head_oid']}): "
            f"CI {ci['passed']}/{ci['total']} pass, {ci['pending']} pending, {ci['failed']} fail | "
            f"Copilot={'done' if cop['done'] else 'waiting'} | "
            f"Threads={digest['unresolved_thread_count']}"
        )
        if state_key != last_state_key:
            ts = datetime.now(timezone.utc).strftime("%H:%M:%SZ")
            print(f"[{ts}] {state_key}", file=sys.stderr, flush=True)
            last_state_key = state_key

        if time.monotonic() >= deadline:
            if args.format == "text":
                print(format_digest_text(digest))
            else:
                print(json.dumps(digest, indent=2))
            return 3

        time.sleep(args.poll_interval)


def resolve_one_thread(
    pr_number: int,
    *,
    thread_id: str,
    comment_id: int | None,
    reply_text: str | None,
) -> dict[str, Any]:
    reply_id = None
    if comment_id is not None and reply_text:
        res = run_cmd(
            [
                "gh",
                "api",
                f"repos/{OWNER}/{REPO}/pulls/{pr_number}/comments/{comment_id}/replies",
                "--input",
                "-",
            ],
            input_text=json.dumps({"body": reply_text}),
        )
        reply_data = json.loads(res.stdout) if res.stdout.strip() else {}
        reply_id = reply_data.get("id")

    mutation = """
    mutation($threadId: ID!) {
      resolveReviewThread(input: { threadId: $threadId }) {
        thread { id isResolved }
      }
    }
    """
    res_gql = gh_graphql(mutation, {"threadId": thread_id})
    resolved = (
        ((res_gql.get("data") or {}).get("resolveReviewThread") or {}).get("thread") or {}
    ).get("isResolved", False)
    return {"thread_id": thread_id, "reply_id": reply_id, "resolved": bool(resolved)}


def cmd_resolve(args: argparse.Namespace) -> int:
    results: list[dict[str, Any]] = []
    if args.batch:
        items = json.loads(Path(args.batch).read_text(encoding="utf-8"))
        for item in items:
            results.append(
                resolve_one_thread(
                    args.pr,
                    thread_id=item["thread_id"],
                    comment_id=item.get("comment_id"),
                    reply_text=item.get("reply"),
                )
            )
    else:
        if not args.thread_id:
            print("Error: pass --thread-id or --batch.", file=sys.stderr)
            return 1
        reply_text = args.reply
        if args.reply_file:
            reply_text = Path(args.reply_file).read_text(encoding="utf-8").strip()
        results.append(
            resolve_one_thread(
                args.pr,
                thread_id=args.thread_id,
                comment_id=args.comment_id,
                reply_text=reply_text,
            )
        )

    if args.trigger_copilot:
        run_cmd(["gh", "pr", "comment", str(args.pr), "--body", "@copilot review"])

    print(
        json.dumps(
            {"pr": args.pr, "resolved": results, "copilot_triggered": bool(args.trigger_copilot)},
            indent=2,
        )
    )
    return 0


def cmd_merge(args: argparse.Namespace) -> int:
    pr = fetch_pr_snapshot(args.pr)
    digest = build_pr_digest(
        pr,
        require_copilot=not args.no_copilot,
        ack_copilot_comment=args.ack_copilot_comment,
        expected_milestone=args.expected_milestone,
    )

    needs_milestone_fix = (not digest["milestone"]["valid"]) or bool(
        digest["milestone"]["mismatched_closing_issues"]
    )
    if needs_milestone_fix and not args.dry_run:
        fixed_ms = ensure_release_milestone(args.pr, digest, args.expected_milestone)
        if fixed_ms:
            pr = fetch_pr_snapshot(args.pr)
            digest = build_pr_digest(
                pr,
                require_copilot=not args.no_copilot,
                ack_copilot_comment=args.ack_copilot_comment,
                expected_milestone=args.expected_milestone,
            )

    if not digest["ready_to_merge"]:
        print("Error: PR is not ready to merge.", file=sys.stderr)
        print(format_digest_text(digest), file=sys.stderr)
        return 2

    if args.dry_run:
        print(format_digest_text(digest))
        print("[dry-run] Pre-flight checks passed; merge skipped.")
        return 0

    # Squash merges are disabled on freerouting/freerouting; always use --merge and pin the checked head SHA.
    run_cmd(
        [
            "gh",
            "pr",
            "merge",
            str(args.pr),
            "--merge",
            "--delete-branch",
            "--match-head-commit",
            digest["head_oid_full"],
        ]
    )

    if not args.no_pull:
        run_cmd(["git", "checkout", pr["baseRefName"]])
        run_cmd(["git", "pull", "--ff-only", "origin", pr["baseRefName"]])

    print(
        json.dumps(
            {
                "pr": args.pr,
                "merged": True,
                "head_oid": digest["head_oid_full"],
                "milestone": digest["milestone"]["title"],
            },
            indent=2,
        )
    )
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    p_open = sub.add_parser("open", help="Create a PR with --body-file, milestone, and @copilot review.")
    p_open.add_argument("--title", required=True)
    p_open.add_argument("--body-file", required=True)
    p_open.add_argument("--base", default="master")
    p_open.add_argument("--head", default=None)
    p_open.add_argument("--milestone", default=None)
    p_open.add_argument("--label", action="append", default=[])
    p_open.add_argument("--draft", action="store_true")
    p_open.add_argument("--no-copilot", action="store_true")

    for name in ("status", "wait"):
        p = sub.add_parser(name, help=f"{'Inspect' if name == 'status' else 'Wait for'} PR CI & Copilot status.")
        p.add_argument("--pr", type=int, required=True)
        p.add_argument("--poll-interval", type=int, default=25)
        p.add_argument("--timeout", type=int, default=1800)
        p.add_argument("--approve-runs", action="store_true")
        p.add_argument("--no-copilot", action="store_true")
        p.add_argument(
            "--ack-copilot-comment",
            action="store_true",
            help="Acknowledge that a Copilot comment for the current head was inspected and has no open findings.",
        )
        p.add_argument("--expected-milestone", default=None)
        p.add_argument("--format", choices=["json", "text"], default="json")

    p_res = sub.add_parser("resolve", help="Reply to and resolve one or more PR review threads.")
    p_res.add_argument("--pr", type=int, required=True)
    p_res.add_argument("--thread-id", default=None)
    p_res.add_argument("--comment-id", type=int, default=None)
    p_res.add_argument("--reply", default=None)
    p_res.add_argument("--reply-file", default=None)
    p_res.add_argument("--batch", default=None, help="JSON file with list of {thread_id, comment_id?, reply?}.")
    p_res.add_argument("--trigger-copilot", action="store_true")

    p_merge = sub.add_parser(
        "merge",
        help="Verify gates, align PR/closing-issue milestones, and merge (--merge --delete-branch --match-head-commit).",
    )
    p_merge.add_argument("--pr", type=int, required=True)
    p_merge.add_argument("--expected-milestone", default=None)
    p_merge.add_argument("--no-copilot", action="store_true")
    p_merge.add_argument(
        "--ack-copilot-comment",
        action="store_true",
        help="Acknowledge that a comment-only Copilot reply for the current head was inspected and has no open findings.",
    )
    p_merge.add_argument("--no-pull", action="store_true")
    p_merge.add_argument("--dry-run", action="store_true")

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.command == "open":
        return cmd_open(args)
    if args.command == "status":
        return cmd_status_or_wait(args, wait=False)
    if args.command == "wait":
        return cmd_status_or_wait(args, wait=True)
    if args.command == "resolve":
        return cmd_resolve(args)
    if args.command == "merge":
        return cmd_merge(args)
    return 1


if __name__ == "__main__":
    sys.exit(main())
