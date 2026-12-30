#!/usr/bin/env python3
"""Unit tests for scripts/dev/pr_workflow.py and scripts/dev/format_changed.py."""

from __future__ import annotations

import importlib.util
from pathlib import Path
import sys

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


def test_evaluate_copilot_status_recognizes_round2_comment_reply():
    reviews = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "submittedAt": "2026-12-30T11:39:07Z",
            "commit": {"oid": "aaa111"},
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
            "body": "The regression is addressed by bbb222.",
            "createdAt": "2026-12-30T11:43:28Z",
            "reactionGroups": [],
        },
    ]
    status = pr_workflow.evaluate_copilot_status("bbb222", reviews, comments)
    assert status["done"] is True
    assert status["replied_after_trigger"] is True


def test_evaluate_copilot_status_waits_when_trigger_is_newer():
    reviews = [
        {
            "author": {"login": "copilot-pull-request-reviewer"},
            "submittedAt": "2026-12-30T11:39:07Z",
            "commit": {"oid": "aaa111"},
        }
    ]
    comments = [
        {
            "author": {"login": "andrasfuchs"},
            "body": "@copilot review",
            "createdAt": "2026-12-30T11:42:31Z",
            "reactionGroups": [{"content": "EYES", "users": {"totalCount": 1}}],
        }
    ]
    status = pr_workflow.evaluate_copilot_status("bbb222", reviews, comments)
    assert status["done"] is False
    assert status["in_progress"] is True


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
