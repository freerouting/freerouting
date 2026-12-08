#!/usr/bin/env python3
"""Rebalance PCBench tiers (T, A, B, C, D, S) from empirical benchmark runtimes and routing outcomes.

Goals (calibrated for 8 parallel workers by default):
  - Tier T (Quick Canary & Improvement Suite): completes in ~25-30 minutes, combining
    regression tripwires (clean & historically volatile boards), improvement headroom
    (fast imperfect boards with unrouted nets or router-introduced violations), and
    pre-existing-DRC edge-case guards.
  - Tiers A, B, C, D (Full Nightly Suite): completes cleanly in under 8 hours
    (targeting ~6.0-6.5h with headroom for RC variance), ordered Longest-Processing-Time-First
    (LPT) within each tier, with per-tier timeout guardrails.
  - Tier S (Weekly / Release Stress Suite): extreme multi-hour / timeout boards excluded
    from the nightly loop and run opt-in (`--tier S` or `--tier T,D,C,B,A,S`).
"""

from __future__ import annotations

import argparse
from collections import Counter
from datetime import datetime, timezone
import heapq
import json
from pathlib import Path
import sys
from typing import Any

# Ensure pcbench_analysis can be imported when executed directly
_THIS_DIR = Path(__file__).resolve().parent
if str(_THIS_DIR) not in sys.path:
    sys.path.insert(0, str(_THIS_DIR))

from pcbench_analysis import fixture_id_from_run, run_is_failure, version_sort_key

TIER_TIMEOUT_BUDGETS: dict[str, str] = {
    "A": "00:10:00",
    "B": "00:25:00",
    "C": "00:45:00",
    "D": "01:30:00",
    "S": "06:00:00",
}

TIER_TAGS: dict[str, list[str]] = {
    "A": ["tier-a", "canary", "fast-gate"],
    "B": ["tier-b", "routine"],
    "C": ["tier-c", "complex"],
    "D": ["tier-d", "nightly-heavy"],
    "S": ["tier-s", "extreme-stress", "release-stress"],
}

ALL_MANAGED_TIER_TAGS = frozenset(
    {
        "tier-a",
        "tier-b",
        "tier-c",
        "tier-d",
        "tier-s",
        "tier-t",
        "canary",
        "golden-canary",
        "fast-gate",
        "routine",
        "complex",
        "nightly-heavy",
        "extreme-stress",
        "release-stress",
    }
)


def simulate_lpt_makespan(durations: list[float], workers: int) -> float:
    """Simulate Longest-Processing-Time-First parallel makespan in seconds."""
    if not durations:
        return 0.0
    worker_count = max(1, workers)
    heap = [0.0] * worker_count
    heapq.heapify(heap)
    for duration in sorted(durations, reverse=True):
        earliest = heapq.heappop(heap)
        heapq.heappush(heap, earliest + max(0.0, float(duration)))
    return max(heap)


def load_version_runs(versions_dir: Path) -> dict[str, dict[str, dict[str, Any]]]:
    """Load per-version PCBench run maps keyed by version_label -> board_id -> run."""
    result: dict[str, dict[str, dict[str, Any]]] = {}
    if not versions_dir.is_dir():
        return result
    for path in sorted(versions_dir.glob("benchmarks-*.json")):
        try:
            payload = json.loads(path.read_text(encoding="utf-8"))
        except Exception:
            continue
        runs = payload.get("runs", payload) if isinstance(payload, dict) else payload
        if not isinstance(runs, list):
            continue
        by_board: dict[str, dict[str, Any]] = {}
        ver_label: str | None = None
        for run in runs:
            if not isinstance(run, dict):
                continue
            bid = fixture_id_from_run(run)
            if not bid:
                continue
            ver_label = str((run.get("binary") or {}).get("version_label") or ver_label or "")
            by_board[bid] = run
        if ver_label and by_board:
            result[ver_label] = by_board
    return result


def _run_metrics(run: dict[str, Any] | None) -> dict[str, Any]:
    if not run:
        return {
            "present": False,
            "wall": 0.0,
            "unrouted": 0,
            "violations": 0,
            "router_violations": 0,
            "failed": False,
            "timed_out": False,
        }
    q = run.get("quality") or {}
    ex = run.get("exit") or {}
    wall = float(q.get("wall_clock_seconds") or 0.0)
    unrouted = int(q.get("unrouted_connections") or q.get("final_unrouted") or 0)
    violations = int(q.get("clearance_violations") or 0)
    router_violations = int(q.get("router_introduced_violations") or 0)
    timed_out = bool(ex.get("timed_out")) or wall >= 21590.0
    failed = run_is_failure(run) or timed_out
    return {
        "present": True,
        "wall": wall,
        "unrouted": unrouted,
        "violations": violations,
        "router_violations": router_violations,
        "failed": failed,
        "timed_out": timed_out,
    }


def build_board_profiles(
    boards: list[dict[str, Any]],
    version_runs: dict[str, dict[str, dict[str, Any]]],
    baseline_version: str,
) -> dict[str, dict[str, Any]]:
    """Build empirical runtime, outcome, and historical volatility profile for each board."""
    ordered_versions = sorted(version_runs.keys(), key=version_sort_key)
    base_map = version_runs.get(baseline_version, {})
    latest_version = ordered_versions[-1] if ordered_versions else baseline_version
    latest_map = version_runs.get(latest_version, {})

    profiles: dict[str, dict[str, Any]] = {}
    for board in boards:
        bid = str(board.get("board_id") or "")
        if not bid:
            continue
        m_base = _run_metrics(base_map.get(bid))
        m_latest = _run_metrics(latest_map.get(bid))

        # Historical runtime across baseline and latest RC (conservative max so RCs stay in budget)
        walls = [m["wall"] for m in (m_base, m_latest) if m["present"] and m["wall"] > 0]
        if not walls:
            fallback = float(board.get("reference_seconds") or 0.0)
            walls = [fallback] if fallback > 0 else [0.0]
        wall_base = m_base["wall"] if m_base["present"] and m_base["wall"] > 0 else walls[0]
        wall_latest = m_latest["wall"] if m_latest["present"] and m_latest["wall"] > 0 else wall_base
        wall_max = max(walls)

        # Outcome status across baseline and latest
        unrouted = max(m_base["unrouted"], m_latest["unrouted"])
        router_viol = max(m_base["router_violations"], m_latest["router_violations"])
        total_viol = max(m_base["violations"], m_latest["violations"])
        is_imperfect = unrouted > 0 or router_viol > 0
        has_pre_viol = (not is_imperfect) and total_viol > 0
        any_failed = m_base["failed"] or m_latest["failed"]
        any_timed_out = m_base["timed_out"] or m_latest["timed_out"]
        is_clean = (not is_imperfect) and total_viol == 0 and not any_failed

        # Historical sensitivity across consecutive recorded versions
        volatility_events = 0
        clean_regression_events = 0
        prev_m: dict[str, Any] | None = None
        for ver in ordered_versions:
            run = version_runs[ver].get(bid)
            if not run:
                continue
            cur_m = _run_metrics(run)
            if prev_m is not None:
                u_changed = cur_m["unrouted"] != prev_m["unrouted"]
                rv_changed = cur_m["router_violations"] != prev_m["router_violations"]
                if u_changed or rv_changed:
                    volatility_events += 1
                    prev_clean = prev_m["unrouted"] == 0 and prev_m["router_violations"] == 0
                    cur_dirty = cur_m["unrouted"] > 0 or cur_m["router_violations"] > 0
                    if prev_clean and cur_dirty:
                        clean_regression_events += 1
            prev_m = cur_m

        b_meta = board.get("board") or {}
        layers = int(b_meta.get("layers") or 2)
        zones = int(b_meta.get("zones") or 0)
        nets = int(b_meta.get("nets") or 0)
        components = int(b_meta.get("components") or 0)

        profiles[bid] = {
            "board_id": bid,
            "wall_base": wall_base,
            "wall_latest": wall_latest,
            "wall_max": wall_max,
            "unrouted": unrouted,
            "unrouted_base": m_base["unrouted"],
            "router_violations": router_viol,
            "total_violations": total_viol,
            "is_imperfect": is_imperfect,
            "has_pre_viol": has_pre_viol,
            "is_clean": is_clean,
            "any_failed": any_failed,
            "any_timed_out": any_timed_out,
            "volatility_events": volatility_events,
            "clean_regression_events": clean_regression_events,
            "layers": layers,
            "zones": zones,
            "nets": nets,
            "components": components,
        }
    return profiles


def assign_primary_tier(
    profile: dict[str, Any],
    *,
    tier_a_max_seconds: float = 60.0,
    tier_b_max_seconds: float = 300.0,
    tier_c_max_seconds: float = 1080.0,
    tier_d_max_seconds: float = 2100.0,
) -> tuple[str, str]:
    """Assign primary tier (A/B/C/D/S) and expected_outcome from empirical profile."""
    wall_max = profile["wall_max"]
    if profile["any_timed_out"] or wall_max > tier_d_max_seconds:
        expected = "complete" if profile["is_clean"] else "partial"
        return "S", expected
    if wall_max <= tier_a_max_seconds and profile["is_clean"]:
        return "A", "complete"
    if wall_max <= tier_b_max_seconds:
        if profile["is_clean"]:
            expected = "complete"
        elif profile["has_pre_viol"]:
            expected = "baseline_violations"
        else:
            expected = "partial"
        return "B", expected
    if wall_max <= tier_c_max_seconds:
        if profile["is_clean"]:
            expected = "complete"
        elif profile["has_pre_viol"]:
            expected = "baseline_violations"
        else:
            expected = "partial"
        return "C", expected
    if profile["is_clean"]:
        expected = "complete"
    elif profile["has_pre_viol"]:
        expected = "baseline_violations"
    else:
        expected = "partial"
    return "D", expected


def _unrouted_bucket(unrouted: int) -> str:
    if unrouted <= 0:
        return "0"
    if unrouted <= 2:
        return "1-2"
    if unrouted <= 10:
        return "3-10"
    return "11+"


def _layer_bucket(layers: int) -> str:
    if layers <= 2:
        return "2L"
    if layers <= 4:
        return "4L"
    return "6L+"


def select_tier_t(
    profiles: dict[str, dict[str, Any]],
    primary_tiers: dict[str, str],
    *,
    workers: int = 8,
    target_minutes: float = 30.0,
    safety_factor: float = 0.85,
    max_board_seconds: float = 720.0,
) -> list[str]:
    """Select a stratified, budgeted Tier T suite balancing regression & improvement signal.

    Targets ``safety_factor * target_minutes`` wall-clock at ``workers`` parallelism
    using ``wall_max`` (the conservative runtime across baseline & latest RC).
    """
    budget_worker_seconds = target_minutes * 60.0 * workers * safety_factor
    max_makespan_seconds = target_minutes * 60.0 * 0.92

    eligible = [
        p
        for bid, p in profiles.items()
        if primary_tiers.get(bid) in {"A", "B", "C", "D"}
        and 0.0 < p["wall_max"] <= max_board_seconds
    ]

    imperfect_pool = [p for p in eligible if p["is_imperfect"]]
    clean_pool = [p for p in eligible if p["is_clean"] and p["wall_max"] <= 360.0]
    pre_viol_pool = [p for p in eligible if p["has_pre_viol"] and p["wall_max"] <= 360.0]

    selected: list[str] = []
    selected_set: set[str] = set()
    selected_walls: list[float] = []
    used_worker_seconds = 0.0

    def try_add(p: dict[str, Any], bucket_limit: float, bucket_used: float) -> tuple[bool, float]:
        nonlocal used_worker_seconds
        bid = p["board_id"]
        w = p["wall_max"]
        if bid in selected_set:
            return False, bucket_used
        if bucket_used + w > bucket_limit:
            return False, bucket_used
        if used_worker_seconds + w > budget_worker_seconds:
            return False, bucket_used
        candidate_walls = selected_walls + [w]
        if simulate_lpt_makespan(candidate_walls, workers) > max_makespan_seconds:
            return False, bucket_used
        selected.append(bid)
        selected_set.add(bid)
        selected_walls.append(w)
        used_worker_seconds += w
        return True, bucket_used + w

    def greedy_stratified_fill(
        pool: list[dict[str, Any]],
        bucket_limit: float,
        stratum_fn: Any,
        base_score_fn: Any,
        max_count: int,
    ) -> float:
        remaining = [p for p in pool if p["board_id"] not in selected_set]
        stratum_counts: Counter[tuple[Any, ...]] = Counter()
        bucket_used = 0.0
        added = 0
        while remaining and added < max_count:
            best_idx = -1
            best_score = -1.0
            for idx, p in enumerate(remaining):
                w = p["wall_max"]
                if bucket_used + w > bucket_limit or used_worker_seconds + w > budget_worker_seconds:
                    continue
                st = stratum_fn(p)
                diversity_bonus = 1.0 / (1.0 + stratum_counts[st])
                score = base_score_fn(p) * (0.4 + 0.6 * diversity_bonus)
                if score > best_score or (
                    score == best_score and p["board_id"] < remaining[best_idx]["board_id"]
                ):
                    best_score = score
                    best_idx = idx
            if best_idx < 0:
                break
            chosen = remaining.pop(best_idx)
            ok, bucket_used = try_add(chosen, bucket_limit, bucket_used)
            if ok:
                stratum_counts[stratum_fn(chosen)] += 1
                added += 1
        return bucket_used

    # 1. Improvement headroom (~60% of Tier T worker-time, up to 45 boards)
    #    Prioritizes router-introduced violations, historical volatility, and fast imperfect boards.
    def imperfect_score(p: dict[str, Any]) -> float:
        rv_bonus = 10.0 if p["router_violations"] > 0 else 1.0
        vol_bonus = 1.0 + 1.5 * p["volatility_events"] + 2.0 * p["clean_regression_events"]
        layer_bonus = 1.4 if p["layers"] >= 4 else 1.0
        # Moderate runtime penalty so we pack broad coverage without starving medium boards
        time_weight = 1.0 / ((p["wall_max"] + 30.0) ** 0.65)
        return rv_bonus * vol_bonus * layer_bonus * time_weight

    greedy_stratified_fill(
        imperfect_pool,
        bucket_limit=budget_worker_seconds * 0.70,
        stratum_fn=lambda p: (
            _layer_bucket(p["layers"]),
            p["zones"] > 0,
            _unrouted_bucket(p["unrouted"]),
        ),
        base_score_fn=imperfect_score,
        max_count=55,
    )

    # 2. Clean regression sentinels (~25% of Tier T worker-time, up to 60 boards)
    #    Strongly prioritizes boards that historically changed/regressed across versions.
    def clean_score(p: dict[str, Any]) -> float:
        reg_bonus = 1.0 + 4.0 * p["clean_regression_events"] + 2.5 * p["volatility_events"]
        layer_bonus = 1.6 if p["layers"] >= 6 else (1.35 if p["layers"] >= 4 else 1.0)
        zone_bonus = 1.15 if p["zones"] > 0 else 1.0
        tier_bonus = 1.3 if primary_tiers.get(p["board_id"]) in {"B", "C"} else 1.0
        time_weight = 1.0 / ((p["wall_max"] + 20.0) ** 0.75)
        return reg_bonus * layer_bonus * zone_bonus * tier_bonus * time_weight

    greedy_stratified_fill(
        clean_pool,
        bucket_limit=budget_worker_seconds * 0.25,
        stratum_fn=lambda p: (
            primary_tiers.get(p["board_id"]),
            _layer_bucket(p["layers"]),
            p["zones"] > 0,
            p["volatility_events"] > 0,
        ),
        base_score_fn=clean_score,
        max_count=60,
    )

    # 3. Pre-existing DRC / edge-case guards (remaining budget up to ~20 boards)
    def pre_viol_score(p: dict[str, Any]) -> float:
        vol_bonus = 1.0 + 2.0 * p["volatility_events"]
        layer_bonus = 1.4 if p["layers"] >= 4 else 1.0
        time_weight = 1.0 / ((p["wall_max"] + 20.0) ** 0.75)
        return vol_bonus * layer_bonus * time_weight

    greedy_stratified_fill(
        pre_viol_pool,
        bucket_limit=max(0.0, budget_worker_seconds - used_worker_seconds),
        stratum_fn=lambda p: (_layer_bucket(p["layers"]), p["zones"] > 0),
        base_score_fn=pre_viol_score,
        max_count=20,
    )

    # Sort Tier T in Longest-Processing-Time-First order
    selected.sort(key=lambda bid: (-profiles[bid]["wall_max"], bid))
    return selected


def rebalance_catalog(
    catalog: dict[str, Any],
    version_runs: dict[str, dict[str, dict[str, Any]]],
    *,
    baseline_version: str = "2.6.0",
    workers: int = 8,
    tier_t_minutes: float = 30.0,
    tier_a_max_seconds: float = 60.0,
    tier_b_max_seconds: float = 300.0,
    tier_c_max_seconds: float = 1080.0,
    tier_d_max_seconds: float = 2100.0,
    tier_t_max_board_seconds: float = 720.0,
    nightly_hours: float = 8.0,
    allow_over_budget: bool = False,
) -> tuple[dict[str, Any], dict[str, Any]]:
    """Compute updated catalog boards, tier_summary, and a diagnostic report."""
    boards = [dict(b) for b in catalog.get("boards", [])]
    profiles = build_board_profiles(boards, version_runs, baseline_version)

    primary_tiers: dict[str, str] = {}
    expected_outcomes: dict[str, str] = {}
    for bid, profile in profiles.items():
        tier, expected = assign_primary_tier(
            profile,
            tier_a_max_seconds=tier_a_max_seconds,
            tier_b_max_seconds=tier_b_max_seconds,
            tier_c_max_seconds=tier_c_max_seconds,
            tier_d_max_seconds=tier_d_max_seconds,
        )
        primary_tiers[bid] = tier
        expected_outcomes[bid] = expected

    tier_t_ids = select_tier_t(
        profiles,
        primary_tiers,
        workers=workers,
        target_minutes=tier_t_minutes,
        max_board_seconds=tier_t_max_board_seconds,
    )
    tier_t_set = set(tier_t_ids)

    # Compute LPT tier_index within each primary tier (0 = slowest in tier)
    boards_by_tier: dict[str, list[dict[str, Any]]] = {"A": [], "B": [], "C": [], "D": [], "S": []}
    for b in boards:
        bid = str(b.get("board_id") or "")
        tier = primary_tiers[bid]
        boards_by_tier[tier].append(b)

    tier_index_map: dict[str, int] = {}
    for tier, tier_boards in boards_by_tier.items():
        tier_boards.sort(key=lambda b: (-profiles[b["board_id"]]["wall_max"], b["board_id"]))
        for idx, b in enumerate(tier_boards):
            tier_index_map[b["board_id"]] = idx

    # Update board entries in place (preserving stable catalog ordering by board_id)
    for b in boards:
        bid = str(b["board_id"])
        tier = primary_tiers[bid]
        profile = profiles[bid]
        in_t = bid in tier_t_set

        b["tier"] = tier
        b["tier_index"] = tier_index_map[bid]
        b["expected_outcome"] = expected_outcomes[bid]
        b["timeout_budget"] = TIER_TIMEOUT_BUDGETS[tier]
        b["reference_seconds"] = round(profile["wall_max"], 2)
        if in_t:
            b["tier_t"] = True
        else:
            b.pop("tier_t", None)

        existing_tags = [t for t in (b.get("tags") or []) if t not in ALL_MANAGED_TIER_TAGS]
        new_tags = list(existing_tags) + list(TIER_TAGS[tier])
        if in_t:
            new_tags.append("tier-t")
        b["tags"] = sorted(set(new_tags))

    updated_catalog = dict(catalog)
    updated_catalog["boards"] = boards

    prev_summary = catalog.get("tier_summary") or {}
    tier_e_count = int(prev_summary.get("tier_e_unsupported") or 25)
    updated_catalog["tier_summary"] = {
        "tier_t_canary": len(tier_t_ids),
        "tier_a_golden_canary": len(boards_by_tier["A"]),
        "tier_b_routine": len(boards_by_tier["B"]),
        "tier_c_complex": len(boards_by_tier["C"]),
        "tier_d_nightly_heavy": len(boards_by_tier["D"]),
        "tier_s_stress": len(boards_by_tier["S"]),
        "tier_e_unsupported": tier_e_count,
        "total_active": len(boards),
        "nightly_active": sum(len(boards_by_tier[t]) for t in ("A", "B", "C", "D")),
        "rebalanced_at": datetime.now(timezone.utc).isoformat(),
        "rebalance_config": {
            "baseline_version": baseline_version,
            "workers": workers,
            "tier_t_target_minutes": tier_t_minutes,
            "tier_a_max_seconds": tier_a_max_seconds,
            "tier_b_max_seconds": tier_b_max_seconds,
            "tier_c_max_seconds": tier_c_max_seconds,
            "tier_d_max_seconds": tier_d_max_seconds,
        },
    }

    report = _build_report(profiles, primary_tiers, tier_t_ids, version_runs, workers)
    nightly_max_h = report["nightly"]["makespan_max_h"]
    if not allow_over_budget and nightly_max_h > nightly_hours:
        raise ValueError(
            f"Nightly A-D max makespan ({nightly_max_h:.2f}h) exceeds {nightly_hours:.2f}h budget "
            f"at {workers} workers; lower --tier-d-max-seconds or pass --allow-over-budget."
        )
    return updated_catalog, report


def _build_report(
    profiles: dict[str, dict[str, Any]],
    primary_tiers: dict[str, str],
    tier_t_ids: list[str],
    version_runs: dict[str, dict[str, dict[str, Any]]],
    workers: int,
) -> dict[str, Any]:
    tier_stats: dict[str, dict[str, Any]] = {}
    for tier in ("T", "A", "B", "C", "D", "S"):
        if tier == "T":
            ids = list(tier_t_ids)
        else:
            ids = [bid for bid, t in primary_tiers.items() if t == tier]
        base_durs = [profiles[bid]["wall_base"] for bid in ids]
        latest_durs = [profiles[bid]["wall_latest"] for bid in ids]
        max_durs = [profiles[bid]["wall_max"] for bid in ids]
        tier_stats[tier] = {
            "count": len(ids),
            "clean": sum(1 for bid in ids if profiles[bid]["is_clean"]),
            "pre_viol": sum(1 for bid in ids if profiles[bid]["has_pre_viol"]),
            "imperfect": sum(1 for bid in ids if profiles[bid]["is_imperfect"]),
            "router_viol": sum(1 for bid in ids if profiles[bid]["router_violations"] > 0),
            "volatile": sum(1 for bid in ids if profiles[bid]["volatility_events"] > 0),
            "sum_base_h": sum(base_durs) / 3600.0,
            "sum_max_h": sum(max_durs) / 3600.0,
            "makespan_base_m": simulate_lpt_makespan(base_durs, workers) / 60.0,
            "makespan_latest_m": simulate_lpt_makespan(latest_durs, workers) / 60.0,
            "makespan_max_m": simulate_lpt_makespan(max_durs, workers) / 60.0,
            "max_board_m": (max(max_durs) / 60.0) if max_durs else 0.0,
            "timeout_budget": TIER_TIMEOUT_BUDGETS.get(tier, "per-tier"),
        }

    nightly_ids = [bid for bid, t in primary_tiers.items() if t in {"A", "B", "C", "D"}]
    nightly_stats = {
        "count": len(nightly_ids),
        "clean": sum(1 for bid in nightly_ids if profiles[bid]["is_clean"]),
        "pre_viol": sum(1 for bid in nightly_ids if profiles[bid]["has_pre_viol"]),
        "imperfect": sum(1 for bid in nightly_ids if profiles[bid]["is_imperfect"]),
        "sum_base_h": sum(profiles[bid]["wall_base"] for bid in nightly_ids) / 3600.0,
        "sum_latest_h": sum(profiles[bid]["wall_latest"] for bid in nightly_ids) / 3600.0,
        "sum_max_h": sum(profiles[bid]["wall_max"] for bid in nightly_ids) / 3600.0,
        "makespan_base_h": simulate_lpt_makespan([profiles[bid]["wall_base"] for bid in nightly_ids], workers) / 3600.0,
        "makespan_latest_h": simulate_lpt_makespan([profiles[bid]["wall_latest"] for bid in nightly_ids], workers) / 3600.0,
        "makespan_max_h": simulate_lpt_makespan([profiles[bid]["wall_max"] for bid in nightly_ids], workers) / 3600.0,
    }

    # Historical diff recall for Tier T and Nightly A-D
    tier_t_set = set(tier_t_ids)
    nightly_set = set(nightly_ids)
    ordered_versions = sorted(version_runs.keys(), key=version_sort_key)
    recall: dict[str, dict[str, Any]] = {}
    for prev_v, cur_v in zip(ordered_versions, ordered_versions[1:]):
        prev_map = version_runs[prev_v]
        cur_map = version_runs[cur_v]
        changed: set[str] = set()
        for bid in profiles:
            if bid not in prev_map or bid not in cur_map:
                continue
            mp = _run_metrics(prev_map[bid])
            mc = _run_metrics(cur_map[bid])
            if mp["unrouted"] != mc["unrouted"] or mp["router_violations"] != mc["router_violations"]:
                changed.add(bid)
        recall[f"{prev_v} -> {cur_v}"] = {
            "total_changed": len(changed),
            "caught_by_t": len(changed & tier_t_set),
            "caught_by_nightly": len(changed & nightly_set),
        }

    return {"tiers": tier_stats, "nightly": nightly_stats, "recall": recall, "workers": workers}


def print_report(report: dict[str, Any]) -> None:
    workers = report["workers"]
    print(f"=== PCBench Rebalance Summary (calibrated for {workers} workers) ===")
    print(
        f"{'Tier':<5} {'Boards':>6} {'Clean':>6} {'PreV':>5} {'Impf':>5} {'Vol':>5} "
        f"{'2.6 Wall':>10} {'Lat Wall':>10} {'Max Wall':>10} {'MaxB':>7} {'Timeout':>9}"
    )
    print("-" * 92)
    for tier in ("T", "A", "B", "C", "D", "S"):
        s = report["tiers"][tier]
        print(
            f"{tier:<5} {s['count']:>6d} {s['clean']:>6d} {s['pre_viol']:>5d} {s['imperfect']:>5d} {s['volatile']:>5d} "
            f"{s['makespan_base_m']:>8.1f}m {s['makespan_latest_m']:>8.1f}m {s['makespan_max_m']:>8.1f}m "
            f"{s['max_board_m']:>6.1f}m {s['timeout_budget']:>9}"
        )
    n = report["nightly"]
    print("-" * 92)
    print(
        f"A-D   {n['count']:>6d} {n['clean']:>6d} {n['pre_viol']:>5d} {n['imperfect']:>5d}       "
        f"{n['makespan_base_h']:>8.2f}h {n['makespan_latest_h']:>8.2f}h {n['makespan_max_h']:>8.2f}h"
    )
    print("\nHistorical Diff Recall:")
    for label, r in report["recall"].items():
        tot = r["total_changed"]
        pct_t = (100.0 * r["caught_by_t"] / tot) if tot else 0.0
        pct_n = (100.0 * r["caught_by_nightly"] / tot) if tot else 0.0
        print(
            f"  {label}: {tot} changed | Tier T catches {r['caught_by_t']} ({pct_t:.1f}%) | "
            f"Nightly A-D catches {r['caught_by_nightly']} ({pct_n:.1f}%)"
        )


def write_updated_files(fixtures_dir: Path, updated_catalog: dict[str, Any]) -> int:
    """Persist catalog.json and every board's metadata.normalized.json with LF endings."""
    catalog_path = fixtures_dir / "catalog.json"
    catalog_path.write_text(json.dumps(updated_catalog, indent=2) + "\n", encoding="utf-8", newline="\n")

    updated_meta = 0
    for b in updated_catalog.get("boards", []):
        bid = b.get("board_id")
        if not bid:
            continue
        meta_file = fixtures_dir / bid / "metadata.normalized.json"
        if not meta_file.exists():
            continue
        sm = json.loads(meta_file.read_text(encoding="utf-8"))
        sm["tier"] = b["tier"]
        sm["tier_index"] = b["tier_index"]
        sm["expected_outcome"] = b["expected_outcome"]
        sm["timeout_budget"] = b["timeout_budget"]
        sm["reference_seconds"] = b["reference_seconds"]
        sm["tags"] = b["tags"]
        if b.get("tier_t"):
            sm["tier_t"] = True
        else:
            sm.pop("tier_t", None)
        meta_file.write_text(json.dumps(sm, indent=2) + "\n", encoding="utf-8", newline="\n")
        updated_meta += 1
    return updated_meta


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixtures-dir", default="scripts/benchmark/fixtures/PCBench", type=Path)
    parser.add_argument("--results-dir", default="scripts/benchmark/results/versions", type=Path)
    parser.add_argument("--baseline-version", default="2.6.0")
    parser.add_argument("--workers", default=8, type=int)
    parser.add_argument("--tier-t-minutes", default=30.0, type=float)
    parser.add_argument("--tier-a-max-seconds", default=60.0, type=float)
    parser.add_argument("--tier-b-max-seconds", default=300.0, type=float)
    parser.add_argument("--tier-c-max-seconds", default=1080.0, type=float)
    parser.add_argument("--tier-d-max-seconds", default=2100.0, type=float)
    parser.add_argument("--tier-t-max-board-seconds", default=720.0, type=float)
    parser.add_argument("--nightly-hours", default=8.0, type=float)
    parser.add_argument("--allow-over-budget", action="store_true")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    catalog_path = args.fixtures_dir / "catalog.json"
    if not catalog_path.exists():
        print(f"Error: {catalog_path} not found", file=sys.stderr)
        return 1

    catalog = json.loads(catalog_path.read_text(encoding="utf-8"))
    version_runs = load_version_runs(args.results_dir)
    if not version_runs:
        print(f"Error: no version benchmark files found in {args.results_dir}", file=sys.stderr)
        return 1

    try:
        updated_catalog, report = rebalance_catalog(
            catalog,
            version_runs,
            baseline_version=args.baseline_version,
            workers=args.workers,
            tier_t_minutes=args.tier_t_minutes,
            tier_a_max_seconds=args.tier_a_max_seconds,
            tier_b_max_seconds=args.tier_b_max_seconds,
            tier_c_max_seconds=args.tier_c_max_seconds,
            tier_d_max_seconds=args.tier_d_max_seconds,
            tier_t_max_board_seconds=args.tier_t_max_board_seconds,
            nightly_hours=args.nightly_hours,
            allow_over_budget=args.allow_over_budget,
        )
    except ValueError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 1
    print_report(report)

    if args.dry_run:
        print("\nDry run: no files written.")
        return 0

    meta_count = write_updated_files(args.fixtures_dir, updated_catalog)
    print(f"\nUpdated {catalog_path} and {meta_count} metadata.normalized.json files.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
