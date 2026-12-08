"""Unit tests for PCBench empirical tier rebalancing."""

from __future__ import annotations

import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import rebalance_tiers as rt


def _make_board(board_id: str, layers: int = 2, zones: int = 1, nets: int = 30) -> dict:
    return {
        "board_id": board_id,
        "board": {"layers": layers, "zones": zones, "nets": nets, "components": 20},
        "tags": [f"{layers}-layer", "tier-b"],
        "tier": "B",
        "tier_index": 0,
        "timeout_budget": "06:00:00",
        "reference_seconds": 10.0,
    }


def _make_run(
    board_id: str,
    version: str,
    wall: float,
    unrouted: int = 0,
    violations: int = 0,
    router_violations: int = 0,
    timed_out: bool = False,
    crashed: bool = False,
) -> dict:
    return {
        "binary": {"version_label": version},
        "fixture": {"relative_path": f"PCBench/{board_id}/unrouted.dsn"},
        "quality": {
            "wall_clock_seconds": wall,
            "unrouted_connections": unrouted,
            "clearance_violations": violations,
            "router_introduced_violations": router_violations,
        },
        "exit": {"code": 1 if crashed else 0, "state": "FAILED" if crashed else "COMPLETED", "crashed": crashed, "oom_detected": False, "timed_out": timed_out},
    }


class RebalanceTiersTests(unittest.TestCase):
    def test_assign_primary_tier_boundaries_and_stress_tier(self) -> None:
        boards = [
            _make_board("fast_clean"),
            _make_board("fast_pre_viol"),
            _make_board("fast_imperfect"),
            _make_board("medium_clean"),
            _make_board("complex_imperfect"),
            _make_board("heavy_imperfect"),
            _make_board("stress_slow"),
            _make_board("stress_timeout"),
            _make_board("fast_crash"),
            _make_board("slowed_in_latest"),
        ]
        runs_26 = {
            "fast_clean": _make_run("fast_clean", "2.6.0", 25.0),
            "fast_pre_viol": _make_run("fast_pre_viol", "2.6.0", 20.0, violations=4),
            "fast_imperfect": _make_run("fast_imperfect", "2.6.0", 40.0, unrouted=2),
            "medium_clean": _make_run("medium_clean", "2.6.0", 180.0),
            "complex_imperfect": _make_run("complex_imperfect", "2.6.0", 900.0, unrouted=3),
            "heavy_imperfect": _make_run("heavy_imperfect", "2.6.0", 1800.0, unrouted=5),
            "stress_slow": _make_run("stress_slow", "2.6.0", 3600.0),
            "stress_timeout": _make_run("stress_timeout", "2.6.0", 600.0, timed_out=True),
            "fast_crash": _make_run("fast_crash", "2.6.0", 15.0, crashed=True),
            "slowed_in_latest": _make_run("slowed_in_latest", "2.6.0", 300.0),
        }
        runs_27 = {
            "slowed_in_latest": _make_run("slowed_in_latest", "2.7.0-RC3", 2500.0),
        }
        updated, _ = rt.rebalance_catalog(
            {"boards": boards},
            {"2.6.0": runs_26, "2.7.0-RC3": runs_27},
            baseline_version="2.6.0",
            workers=8,
        )
        by_id = {b["board_id"]: b for b in updated["boards"]}

        self.assertEqual(by_id["fast_clean"]["tier"], "A")
        self.assertEqual(by_id["fast_clean"]["timeout_budget"], "00:10:00")
        # Non-clean <=60s boards move out of clean Tier A gate into Tier B
        self.assertEqual(by_id["fast_pre_viol"]["tier"], "B")
        self.assertEqual(by_id["fast_imperfect"]["tier"], "B")
        self.assertEqual(by_id["medium_clean"]["tier"], "B")
        self.assertEqual(by_id["complex_imperfect"]["tier"], "C")
        self.assertEqual(by_id["heavy_imperfect"]["tier"], "D")
        self.assertEqual(by_id["stress_slow"]["tier"], "S")
        self.assertEqual(by_id["stress_slow"]["timeout_budget"], "06:00:00")
        self.assertEqual(by_id["stress_timeout"]["tier"], "S")
        # Fast crashes must remain in nightly validation (Tier B), never hidden in Tier S
        self.assertEqual(by_id["fast_crash"]["tier"], "B")
        self.assertEqual(by_id["fast_crash"]["expected_outcome"], "partial")
        # Conservative max(2.6.0, 2.7.0-RC3) puts slowed_in_latest into Tier S
        self.assertEqual(by_id["slowed_in_latest"]["tier"], "S")

        # Tier S boards are never selected into Tier T
        for stress_id in ("stress_slow", "stress_timeout", "slowed_in_latest"):
            self.assertNotIn("tier_t", by_id[stress_id])
            self.assertNotIn("tier-t", by_id[stress_id]["tags"])

    def test_lpt_tier_index_ordering_within_tier(self) -> None:
        boards = [_make_board("a_fast"), _make_board("a_slow"), _make_board("a_mid")]
        runs = {
            "a_fast": _make_run("a_fast", "2.6.0", 5.0),
            "a_slow": _make_run("a_slow", "2.6.0", 50.0),
            "a_mid": _make_run("a_mid", "2.6.0", 20.0),
        }
        updated, _ = rt.rebalance_catalog({"boards": boards}, {"2.6.0": runs})
        by_id = {b["board_id"]: b for b in updated["boards"]}
        self.assertEqual(by_id["a_slow"]["tier_index"], 0)
        self.assertEqual(by_id["a_mid"]["tier_index"], 1)
        self.assertEqual(by_id["a_fast"]["tier_index"], 2)

    def test_tier_t_respects_budget_and_balances_buckets(self) -> None:
        boards = []
        runs_25 = {}
        runs_26 = {}
        for i in range(40):
            bid = f"clean_{i:02d}"
            boards.append(_make_board(bid, layers=4 if i % 4 == 0 else 2, zones=i % 2))
            runs_25[bid] = _make_run(bid, "2.5.0", 30.0 + i, unrouted=1 if i < 10 else 0)
            runs_26[bid] = _make_run(bid, "2.6.0", 30.0 + i, unrouted=0)
        for i in range(25):
            bid = f"imp_{i:02d}"
            boards.append(_make_board(bid, layers=4 if i % 3 == 0 else 2, zones=i % 2))
            runs_25[bid] = _make_run(bid, "2.5.0", 120.0 + i * 10, unrouted=5 + i)
            runs_26[bid] = _make_run(bid, "2.6.0", 120.0 + i * 10, unrouted=2 + i)
        for i in range(10):
            bid = f"prev_{i:02d}"
            boards.append(_make_board(bid, layers=2, zones=1))
            runs_25[bid] = _make_run(bid, "2.5.0", 40.0 + i * 5, violations=3)
            runs_26[bid] = _make_run(bid, "2.6.0", 40.0 + i * 5, violations=3)

        updated, report = rt.rebalance_catalog(
            {"boards": boards},
            {"2.5.0": runs_25, "2.6.0": runs_26},
            workers=8,
            tier_t_minutes=15.0,
        )
        t_stats = report["tiers"]["T"]
        self.assertLessEqual(t_stats["makespan_max_m"], 15.0)
        self.assertGreater(t_stats["imperfect"], 0)
        self.assertGreater(t_stats["clean"], 0)
        self.assertGreater(t_stats["pre_viol"], 0)

    def test_repo_catalog_satisfies_8_worker_budgets(self) -> None:
        catalog_path = Path(__file__).resolve().parents[1] / "benchmark" / "fixtures" / "PCBench" / "catalog.json"
        if not catalog_path.exists():
            self.skipTest("PCBench catalog.json not present")
        catalog = json.loads(catalog_path.read_text(encoding="utf-8"))
        boards = catalog.get("boards", [])
        self.assertGreater(len(boards), 0)

        tier_t_durs = []
        nightly_durs = []
        for b in boards:
            tier = b.get("tier")
            self.assertIn(tier, {"A", "B", "C", "D", "S"})
            ref = float(b.get("reference_seconds") or 0.0)
            if b.get("tier_t") is True or "tier-t" in (b.get("tags") or []):
                self.assertNotEqual(tier, "S", f"Tier S board {b.get('board_id')} must not be in Tier T")
                tier_t_durs.append(ref)
            if tier in {"A", "B", "C", "D"}:
                nightly_durs.append(ref)

        self.assertLessEqual(rt.simulate_lpt_makespan(tier_t_durs, workers=8) / 60.0, 30.0)
        self.assertLessEqual(rt.simulate_lpt_makespan(nightly_durs, workers=8) / 3600.0, 8.0)

    def test_nightly_budget_enforcement_raises_when_exceeded(self) -> None:
        boards = [_make_board(f"b_{i}") for i in range(4)]
        runs = {f"b_{i}": _make_run(f"b_{i}", "2.6.0", 1800.0) for i in range(4)}
        with self.assertRaises(ValueError):
            rt.rebalance_catalog({"boards": boards}, {"2.6.0": runs}, workers=1, nightly_hours=1.5)


if __name__ == "__main__":
    unittest.main()
