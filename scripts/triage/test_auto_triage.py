#!/usr/bin/env python3
"""Unit tests for scripts/triage/auto-triage.py milestone preservation."""

from __future__ import annotations

import importlib.util
import json
from pathlib import Path
from unittest import mock

_SCRIPT_PATH = Path(__file__).resolve().parent / "auto-triage.py"
_SPEC = importlib.util.spec_from_file_location("auto_triage", _SCRIPT_PATH)
assert _SPEC is not None and _SPEC.loader is not None
auto_triage = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(auto_triage)


def test_preserves_milestone_from_payload_without_live_query():
    with mock.patch.object(auto_triage, "run_cmd") as mock_run:
        ms = auto_triage.get_live_milestone(
            "pr", 1383, {"milestone": {"title": "2.7"}}, retry_delay_seconds=0
        )
    assert ms == "2.7"
    mock_run.assert_not_called()


def test_preserves_live_milestone_after_webhook_race():
    responses = [
        json.dumps({"milestone": None, "closingIssuesReferences": []}),
        json.dumps({"milestone": {"title": "2.7"}, "closingIssuesReferences": []}),
    ]
    with mock.patch.object(auto_triage, "run_cmd", side_effect=responses):
        ms = auto_triage.get_live_milestone("pr", 1383, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "2.7"


def test_inherits_open_versioned_milestone_from_closing_issue_only_after_retry():
    responses = [
        json.dumps(
            {
                "milestone": None,
                "closingIssuesReferences": [
                    {"milestone": {"title": "2.6", "state": "OPEN"}},
                ],
            }
        ),
        json.dumps(
            {
                "milestone": {"title": "2.7"},
                "closingIssuesReferences": [
                    {"milestone": {"title": "2.6", "state": "OPEN"}},
                ],
            }
        ),
    ]
    with mock.patch.object(auto_triage, "run_cmd", side_effect=responses):
        ms = auto_triage.get_live_milestone("pr", 1384, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "2.7"


def test_inherits_open_versioned_milestone_from_closing_issue():
    payload = json.dumps(
        {
            "milestone": None,
            "closingIssuesReferences": [
                {"milestone": {"title": "2.7", "state": "OPEN"}},
            ],
        }
    )
    with mock.patch.object(auto_triage, "run_cmd", return_value=payload):
        ms = auto_triage.get_live_milestone("pr", 1384, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "__INHERIT__:2.7"


def test_returns_none_when_truly_unset():
    payload = json.dumps({"milestone": None, "closingIssuesReferences": []})
    with mock.patch.object(auto_triage, "run_cmd", return_value=payload):
        ms = auto_triage.get_live_milestone("pr", 1385, {"milestone": None}, retry_delay_seconds=0)
    assert ms is None


def test_preserves_on_live_query_failure():
    with mock.patch.object(auto_triage, "run_cmd", side_effect=RuntimeError("network error")):
        ms = auto_triage.get_live_milestone("pr", 1386, {"milestone": None}, retry_delay_seconds=0)
    assert ms == "__UNKNOWN__"


def test_triage_pull_request_does_not_clobber_live_milestone():
    commands = []

    def fake_run(cmd, retries=3, delay=2):
        commands.append(cmd)
        if cmd[:3] == ["gh", "pr", "diff"]:
            return "src/main/java/app/freerouting/settings/GlobalSettings.java\n"
        if cmd[:3] == ["gh", "pr", "view"]:
            return json.dumps({"milestone": {"title": "2.7"}, "closingIssuesReferences": []})
        return ""

    with mock.patch.object(auto_triage, "run_cmd", side_effect=fake_run):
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
