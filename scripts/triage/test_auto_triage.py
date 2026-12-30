#!/usr/bin/env python3
"""Unit tests for scripts/triage/auto-triage.py milestone preservation."""

from __future__ import annotations

import importlib.util
from pathlib import Path
from unittest import mock

_SCRIPT_PATH = Path(__file__).resolve().parent / "auto-triage.py"
_SPEC = importlib.util.spec_from_file_location("auto_triage", _SCRIPT_PATH)
assert _SPEC is not None and _SPEC.loader is not None
auto_triage = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(auto_triage)


def _pr_gql(milestone, closing_nodes=None):
    return {
        "data": {
            "repository": {
                "pullRequest": {
                    "milestone": milestone,
                    "closingIssuesReferences": {"nodes": closing_nodes or []},
                }
            }
        }
    }


def test_preserves_milestone_from_payload_without_live_query():
    with mock.patch.object(auto_triage, "run_graphql") as mock_gql:
        ms = auto_triage.get_live_milestone(
            "pr", 1383, {"milestone": {"title": "2.7"}}, retry_delay_seconds=0
        )
    assert ms == "2.7"
    mock_gql.assert_not_called()


def test_preserves_live_milestone_after_webhook_race():
    responses = [
        _pr_gql(None),
        _pr_gql({"title": "2.7", "state": "OPEN"}),
    ]
    with mock.patch.object(auto_triage, "run_graphql", side_effect=responses):
        ms = auto_triage.get_live_milestone("pr", 1383, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "2.7"


def test_inherits_open_versioned_milestone_from_closing_issue_only_after_retry():
    closing = [
        {
            "repository": {"nameWithOwner": "freerouting/freerouting"},
            "milestone": {"title": "2.6", "state": "OPEN"},
        }
    ]
    responses = [
        _pr_gql(None, closing),
        _pr_gql({"title": "2.7", "state": "OPEN"}, closing),
    ]
    with mock.patch.object(auto_triage, "run_graphql", side_effect=responses):
        ms = auto_triage.get_live_milestone("pr", 1384, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "2.7"


def test_inherits_open_versioned_milestone_from_same_repo_closing_issue():
    closing = [
        {
            "repository": {"nameWithOwner": "otherorg/otherrepo"},
            "milestone": {"title": "9.9", "state": "OPEN"},
        },
        {
            "repository": {"nameWithOwner": "freerouting/freerouting"},
            "milestone": {"title": "2.7", "state": "OPEN"},
        },
    ]
    with mock.patch.object(auto_triage, "run_graphql", return_value=_pr_gql(None, closing)):
        ms = auto_triage.get_live_milestone("pr", 1384, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "__INHERIT__:2.7"


def test_returns_none_when_truly_unset():
    with mock.patch.object(auto_triage, "run_graphql", return_value=_pr_gql(None)):
        ms = auto_triage.get_live_milestone("pr", 1385, {"milestone": None}, retry_delay_seconds=0)
    assert ms is None


def test_preserves_on_live_query_failure():
    with mock.patch.object(auto_triage, "run_graphql", side_effect=RuntimeError("network error")):
        ms = auto_triage.get_live_milestone("pr", 1386, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "__UNKNOWN__"


def test_triage_pull_request_does_not_clobber_live_milestone():
    commands = []

    def fake_run(cmd, retries=3, delay=2):
        commands.append(cmd)
        if cmd[:3] == ["gh", "pr", "diff"]:
            return "src/main/java/app/freerouting/settings/GlobalSettings.java\n"
        return ""

    with (
        mock.patch.object(auto_triage, "run_cmd", side_effect=fake_run),
        mock.patch.object(
            auto_triage,
            "run_graphql",
            return_value=_pr_gql({"title": "2.7", "state": "OPEN"}),
        ),
    ):
        auto_triage.triage_pull_request(
            {
                "number": 1383,
                "title": "Graduate high-speed feature flags",
                "labels": [{"name": "Java"}],
                "milestone": None,
            }
        )

    edit_cmds = [c for c in commands if c[:3] == ["gh", "pr", "edit"]]
    assert edit_cmds == []
