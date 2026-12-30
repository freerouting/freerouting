#!/usr/bin/env python3
"""Unit tests for scripts/dev/pr_workflow.py and scripts/dev/format_changed.py."""

from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
from unittest import mock

_DEV_DIR = Path(__file__).resolve().parent


def _load(name: str):
    spec = importlib.util.spec_from_file_location(name, _DEV_DIR / f"{name}.py")
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    sys.modules[name] = mod
    spec.loader.exec_module(mod)
    return mod


pr_workflow = _load("pr_workflow")
format_changed = _load("format_changed")


def test_select_latest_open_versioned_milestone():
    milestones = [
        {"title": "Future", "state": "open"},
        {"title": "2.6", "state": "closed"},
        {"title": "2.7", "state": "open"},
        {"title": "2.10", "state": "open"},
        {"title": "2.8", "state": "open"},
    ]
    assert pr_workflow.select_latest_open_versioned_milestone(milestones) == "2.10"


def test_summarize_checks_deduplicates_cancelled_older_run():
    rollup = [
        {
            "__typename": "CheckRun",
            "name": "Test & Verify (Linux)",
            "status": "COMPLETED",
            "conclusion": "CANCELLED",
            "startedAt": "2026-12-30T11:36:17Z",
            "completedAt": "2026-12-30T11:36:17Z",
        },
        {
            "__typename": "CheckRun",
            "name": "Test & Verify (Linux)",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-30T11:36:25Z",
            "completedAt": "2026-12-30T11:55:00Z",
        },
        {
            "__typename": "CheckRun",
            "name": "pre-commit",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-30T11:36:34Z",
            "completedAt": "2026-12-30T11:37:55Z",
        },
    ]
    summary = pr_workflow.summarize_checks(rollup)
    assert summary["total"] == 2
    assert summary["passed"] == 2
    assert summary["failed"] == 0
    assert summary["pending"] == 0
    assert summary["all_passed"] is True


def test_summarize_checks_older_success_finishing_later_does_not_mask_newer_pending():
    rollup = [
        {
            "__typename": "CheckRun",
            "name": "Test & Verify (Linux)",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-30T11:30:00Z",
            "completedAt": "2026-12-30T11:45:00Z",
        },
        {
            "__typename": "CheckRun",
            "name": "Test & Verify (Linux)",
            "status": "IN_PROGRESS",
            "conclusion": "",
            "startedAt": "2026-12-30T11:40:00Z",
            "completedAt": None,
        },
    ]
    summary = pr_workflow.summarize_checks(rollup)
    assert summary["all_passed"] is False
    assert summary["pending"] == 1
    assert summary["passed"] == 0


def test_evaluate_copilot_status_comment_reply_for_head_requires_ack():
    reviews = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "COMMENTED",
            "submittedAt": "2026-12-30T11:39:07Z",
            "commit": {"oid": "aaa111100000"},
        }
    ]
    comments = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T11:42:31Z",
            "reactionGroups": [{"content": "EYES", "users": {"totalCount": 1}}],
        },
        {
            "author": {"login": "copilot-swe-agent"},
            "body": "The regression is addressed by bbb2222, but introduces a new crash.",
            "createdAt": "2026-12-30T11:43:28Z",
            "reactionGroups": [],
        },
    ]
    status = pr_workflow.evaluate_copilot_status("bbb222299999", reviews, comments)
    assert status["done"] is True
    assert status["replied_for_head"] is True
    assert status["has_blocking_comment"] is True


def test_evaluate_copilot_status_blocks_changes_requested_and_ignores_dismissed():
    reviews_cr = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "CHANGES_REQUESTED",
            "submittedAt": "2026-12-30T12:00:00Z",
            "commit": {"oid": "bbb222299999"},
        }
    ]
    st_cr = pr_workflow.evaluate_copilot_status("bbb222299999", reviews_cr, [])
    assert st_cr["done"] is True
    assert st_cr["changes_requested"] is True
    assert st_cr["reviewed_current_head"] is False

    reviews_dismissed = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "DISMISSED",
            "submittedAt": "2026-12-30T12:00:00Z",
            "commit": {"oid": "bbb222299999"},
        }
    ]
    st_dis = pr_workflow.evaluate_copilot_status("bbb222299999", reviews_dismissed, [])
    assert st_dis["done"] is False
    assert st_dis["reviewed_current_head"] is False


def test_evaluate_copilot_status_preserves_changes_requested_and_later_comment():
    # Formal COMMENTED review followed by a later Copilot comment on the same head still blocks.
    reviews_c = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "COMMENTED",
            "submittedAt": "2026-12-30T12:01:00Z",
            "commit": {"oid": "bbb222299999"},
        }
    ]
    comments_c = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T12:00:00Z",
            "reactionGroups": [],
        },
        {
            "author": {"login": "copilot-swe-agent"},
            "body": "Found critical regression in bbb2222.",
            "createdAt": "2026-12-30T12:02:00Z",
            "reactionGroups": [],
        },
    ]
    st_c = pr_workflow.evaluate_copilot_status("bbb222299999", reviews_c, comments_c)
    assert st_c["has_blocking_comment"] is True

    # Pre-trigger CHANGES_REQUESTED on head_oid is never hidden by a later @copilot review trigger.
    reviews_pre = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "CHANGES_REQUESTED",
            "submittedAt": "2026-12-30T12:00:00Z",
            "commit": {"oid": "bbb222299999"},
        }
    ]
    comments_post = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T12:05:00Z",
            "reactionGroups": [],
        }
    ]
    st_pre = pr_workflow.evaluate_copilot_status("bbb222299999", reviews_pre, comments_post)
    assert st_pre["changes_requested"] is True
    assert st_pre["done"] is False

    # A later COMMENTED review does NOT clear an earlier CHANGES_REQUESTED on head_oid.
    reviews_sticky = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "CHANGES_REQUESTED",
            "submittedAt": "2026-12-30T12:00:00Z",
            "commit": {"oid": "bbb222299999"},
        },
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "COMMENTED",
            "body": "Follow-up note",
            "submittedAt": "2026-12-30T12:06:00Z",
            "commit": {"oid": "bbb222299999"},
        },
    ]
    st_sticky = pr_workflow.evaluate_copilot_status("bbb222299999", reviews_sticky, [])
    assert st_sticky["changes_requested"] is True
    assert st_sticky["reviewed_current_head"] is False

    # A COMMENTED review with a non-empty summary body requires acknowledgment.
    reviews_summary = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "state": "COMMENTED",
            "body": "Found a summary-only issue with no inline thread.",
            "submittedAt": "2026-12-30T12:06:00Z",
            "commit": {"oid": "bbb222299999"},
        }
    ]
    st_summary = pr_workflow.evaluate_copilot_status("bbb222299999", reviews_summary, [])
    assert st_summary["has_blocking_comment"] is True


def test_build_pr_digest_rejects_non_versioned_open_milestone_like_backlog():
    pr = {
        "number": 1385,
        "title": "Test PR",
        "url": "https://github.com/freerouting/freerouting/pull/1385",
        "state": "OPEN",
        "isDraft": False,
        "headRefName": "feat/test",
        "headRefOid": "1234567890abcdef",
        "baseRefName": "master",
        "mergeStateStatus": "CLEAN",
        "milestone": {"title": "Backlog", "state": "OPEN"},
        "closingIssuesReferences": {"nodes": []},
        "commits": {
            "nodes": [
                {
                    "commit": {
                        "statusCheckRollup": {
                            "contexts": {
                                "nodes": [
                                    {
                                        "__typename": "CheckRun",
                                        "name": "pre-commit",
                                        "status": "COMPLETED",
                                        "conclusion": "SUCCESS",
                                        "startedAt": "2026-12-30T12:00:00Z",
                                        "completedAt": "2026-12-30T12:01:00Z",
                                    }
                                ]
                            }
                        }
                    }
                }
            ]
        },
        "reviews": {
            "nodes": [
                {
                    "author": {"login": "copilot-pull-request-reviewer"},
                    "state": "APPROVED",
                    "submittedAt": "2026-12-30T12:01:00Z",
                    "commit": {"oid": "1234567890abcdef"},
                }
            ]
        },
        "comments": {"nodes": []},
        "reviewThreads": {"nodes": []},
    }
    digest = pr_workflow.build_pr_digest(pr)
    assert digest["milestone"]["valid"] is False
    assert digest["ready_to_merge"] is False
    # Even with --expected-milestone Backlog, non-versioned milestones are rejected.
    digest_exp = pr_workflow.build_pr_digest(pr, expected_milestone="Backlog")
    assert digest_exp["milestone"]["valid"] is False
    assert digest_exp["ready_to_merge"] is False


def test_evaluate_copilot_status_ignores_comment_for_older_head():
    comments = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T11:42:31Z",
            "reactionGroups": [],
        },
        {
            "author": {"login": "copilot-swe-agent"},
            "body": "Reviewed commit aaa1111 — looks good.",
            "createdAt": "2026-12-30T11:43:28Z",
            "reactionGroups": [],
        },
    ]
    status = pr_workflow.evaluate_copilot_status("bbb222299999", [], comments)
    assert status["done"] is False
    assert status["replied_for_head"] is False


def test_evaluate_copilot_status_flags_blocking_comment_findings():
    comments = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T12:20:19Z",
            "reactionGroups": [],
        },
        {
            "author": {"login": "copilot-swe-agent"},
            "body": "I found these issues in `bd1d8c9`:\n- **P1:** Bug here.",
            "createdAt": "2026-12-30T12:24:19Z",
            "reactionGroups": [],
        },
    ]
    status = pr_workflow.evaluate_copilot_status("bd1d8c99003c", [], comments)
    assert status["done"] is True
    assert status["has_blocking_comment"] is True


def test_build_pr_digest_blocks_merge_on_mismatched_closing_issue_milestone():
    pr = {
        "number": 1385,
        "title": "Test PR",
        "url": "https://github.com/freerouting/freerouting/pull/1385",
        "state": "OPEN",
        "isDraft": False,
        "headRefName": "feat/test",
        "headRefOid": "1234567890abcdef",
        "baseRefName": "master",
        "mergeStateStatus": "CLEAN",
        "milestone": {"title": "2.7", "state": "OPEN"},
        "closingIssuesReferences": {
            "nodes": [
                {"number": 999, "title": "Linked issue", "state": "OPEN", "milestone": {"title": "Future", "state": "OPEN"}}
            ]
        },
        "commits": {
            "nodes": [
                {
                    "commit": {
                        "statusCheckRollup": {
                            "contexts": {
                                "nodes": [
                                    {
                                        "__typename": "CheckRun",
                                        "name": "pre-commit",
                                        "status": "COMPLETED",
                                        "conclusion": "SUCCESS",
                                        "startedAt": "2026-12-30T12:00:00Z",
                                        "completedAt": "2026-12-30T12:01:00Z",
                                    }
                                ]
                            }
                        }
                    }
                }
            ]
        },
        "reviews": {
            "nodes": [
                {
                    "author": {"login": "copilot-pull-request-reviewer"},
                    "state": "COMMENTED",
                    "submittedAt": "2026-12-30T12:01:00Z",
                    "commit": {"oid": "1234567890abcdef"},
                }
            ]
        },
        "comments": {"nodes": []},
        "reviewThreads": {"nodes": []},
    }
    digest = pr_workflow.build_pr_digest(pr)
    assert digest["milestone"]["valid"] is True
    assert digest["milestone"]["mismatched_closing_issues"] == [999]
    assert digest["ready_to_merge"] is False


def test_cmd_merge_pins_head_commit_sha():
    pr = {
        "number": 1385,
        "title": "Test PR",
        "url": "https://github.com/freerouting/freerouting/pull/1385",
        "state": "OPEN",
        "isDraft": False,
        "headRefName": "feat/test",
        "headRefOid": "abcdef1234567890abcdef1234567890abcdef12",
        "baseRefName": "master",
        "mergeStateStatus": "CLEAN",
        "milestone": {"title": "2.7", "state": "OPEN"},
        "closingIssuesReferences": {"nodes": []},
        "commits": {
            "nodes": [
                {
                    "commit": {
                        "statusCheckRollup": {
                            "contexts": {
                                "nodes": [
                                    {
                                        "__typename": "CheckRun",
                                        "name": "pre-commit",
                                        "status": "COMPLETED",
                                        "conclusion": "SUCCESS",
                                        "startedAt": "2026-12-30T12:00:00Z",
                                        "completedAt": "2026-12-30T12:01:00Z",
                                    }
                                ]
                            }
                        }
                    }
                }
            ]
        },
        "reviews": {
            "nodes": [
                {
                    "author": {"login": "copilot-pull-request-reviewer"},
                    "state": "COMMENTED",
                    "submittedAt": "2026-12-30T12:01:00Z",
                    "commit": {"oid": "abcdef1234567890abcdef1234567890abcdef12"},
                }
            ]
        },
        "comments": {"nodes": []},
        "reviewThreads": {"nodes": []},
    }
    calls = []
    with (
        mock.patch.object(pr_workflow, "fetch_pr_snapshot", return_value=pr),
        mock.patch.object(pr_workflow, "run_cmd", side_effect=lambda cmd, **kw: calls.append(cmd)),
    ):
        rc = pr_workflow.main(["merge", "--pr", "1385", "--no-pull"])

    assert rc == 0
    assert calls == [
        [
            "gh",
            "pr",
            "merge",
            "1385",
            "--merge",
            "--delete-branch",
            "--match-head-commit",
            "abcdef1234567890abcdef1234567890abcdef12",
        ]
    ]


def test_summarize_checks_queued_null_started_at_beats_older_success():
    rollup = [
        {
            "__typename": "CheckRun",
            "name": "Test & Verify (Linux)",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-30T11:30:00Z",
            "completedAt": "2026-12-30T11:45:00Z",
        },
        {
            "__typename": "CheckRun",
            "name": "Test & Verify (Linux)",
            "status": "QUEUED",
            "conclusion": None,
            "startedAt": None,
            "completedAt": None,
        },
    ]
    summary = pr_workflow.summarize_checks(rollup)
    assert summary["all_passed"] is False
    assert summary["pending"] == 1


def test_summarize_checks_keeps_same_name_from_different_workflows_distinct():
    rollup = [
        {
            "__typename": "CheckRun",
            "name": "build",
            "status": "COMPLETED",
            "conclusion": "FAILURE",
            "startedAt": "2026-12-30T11:30:00Z",
            "completedAt": "2026-12-30T11:31:00Z",
            "checkSuite": {"workflowRun": {"workflow": {"name": "Workflow A"}}},
        },
        {
            "__typename": "CheckRun",
            "name": "build",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-30T11:32:00Z",
            "completedAt": "2026-12-30T11:33:00Z",
            "checkSuite": {"workflowRun": {"workflow": {"name": "Workflow B"}}},
        },
    ]
    summary = pr_workflow.summarize_checks(rollup)
    assert summary["total"] == 2
    assert summary["failed"] == 1
    assert summary["passed"] == 1
    assert summary["all_passed"] is False


def test_evaluate_copilot_status_progress_comment_keeps_waiting():
    comments = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T12:00:00Z",
            "reactionGroups": [],
        },
        {
            "author": {"login": "copilot-swe-agent"},
            "body": "I am still reviewing commit abcdef1.",
            "createdAt": "2026-12-30T12:01:00Z",
            "reactionGroups": [],
        },
    ]
    status = pr_workflow.evaluate_copilot_status("abcdef123456", [], comments)
    assert status["done"] is False
    assert status["in_progress"] is True


def test_evaluate_copilot_status_fails_closed_on_ambiguous_comment():
    comments = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T12:00:00Z",
            "reactionGroups": [],
        },
        {
            "author": {"login": "copilot-swe-agent"},
            "body": "Commit abcdef1 has a subtle edge case in retry logic.",
            "createdAt": "2026-12-30T12:01:00Z",
            "reactionGroups": [],
        },
    ]
    status = pr_workflow.evaluate_copilot_status("abcdef123456", [], comments)
    assert status["done"] is True
    assert status["has_blocking_comment"] is True


def test_build_pr_digest_ignores_cross_repo_closing_issues():
    pr = {
        "number": 1385,
        "title": "Test PR",
        "url": "https://github.com/freerouting/freerouting/pull/1385",
        "state": "OPEN",
        "isDraft": False,
        "headRefName": "feat/test",
        "headRefOid": "1234567890abcdef",
        "baseRefName": "master",
        "mergeStateStatus": "CLEAN",
        "milestone": {"title": "2.7", "state": "OPEN"},
        "closingIssuesReferences": {
            "nodes": [
                {
                    "number": 42,
                    "title": "External issue",
                    "state": "OPEN",
                    "repository": {"nameWithOwner": "otherorg/otherrepo"},
                    "milestone": {"title": "Future", "state": "OPEN"},
                }
            ]
        },
        "commits": {
            "nodes": [
                {
                    "commit": {
                        "statusCheckRollup": {
                            "contexts": {
                                "nodes": [
                                    {
                                        "__typename": "CheckRun",
                                        "name": "pre-commit",
                                        "status": "COMPLETED",
                                        "conclusion": "SUCCESS",
                                        "startedAt": "2026-12-30T12:00:00Z",
                                        "completedAt": "2026-12-30T12:01:00Z",
                                    }
                                ]
                            }
                        }
                    }
                }
            ]
        },
        "reviews": {
            "nodes": [
                {
                    "author": {"login": "copilot-pull-request-reviewer"},
                    "state": "COMMENTED",
                    "submittedAt": "2026-12-30T12:01:00Z",
                    "commit": {"oid": "1234567890abcdef"},
                }
            ]
        },
        "comments": {"nodes": []},
        "reviewThreads": {"nodes": []},
    }
    digest = pr_workflow.build_pr_digest(pr)
    assert digest["closing_issues"] == []
    assert digest["milestone"]["mismatched_closing_issues"] == []
    assert digest["ready_to_merge"] is True


def test_filter_java_targets_excludes_non_java_and_outside_src(tmp_path: Path):
    main_java = tmp_path / "src/main/java/app/Foo.java"
    test_java = tmp_path / "src/test/java/app/FooTest.java"
    gen_java = tmp_path / "build/generated-src/VersionInfo.java"
    md_file = tmp_path / "docs/settings.md"
    for p in (main_java, test_java, gen_java, md_file):
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text("// stub\n", encoding="utf-8")

    targets = format_changed.filter_java_targets(
        [
            "src/main/java/app/Foo.java",
            "src/test/java/app/FooTest.java",
            "build/generated-src/VersionInfo.java",
            "docs/settings.md",
            "src/main/java/app/Missing.java",
        ],
        repo_root=tmp_path,
    )
    assert targets == sorted([main_java.resolve(), test_java.resolve()])
