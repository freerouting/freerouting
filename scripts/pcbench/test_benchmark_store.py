"""Store helpers for the PCBench corpus writer."""

from __future__ import annotations

import tempfile
import threading
import unittest
from unittest import mock
from pathlib import Path
from typing import Any

import run_corpus_benchmark as store


class BenchmarkStoreTest(unittest.TestCase):
    def test_eta_uses_reference_durations_and_tier_scale(self) -> None:
        self.assertEqual(store.format_duration(3661), "01:01:01")
        self.assertEqual(store.format_duration(100 * 3600), "100:00:00")
        self.assertEqual(store.duration_scales([("A", 600, 300)])[""], 1.0)

        eta, scale = store.estimate_remaining_seconds([("A", 10), ("A", 20)], [], [], 1)
        self.assertEqual(eta, 30)
        self.assertEqual(scale, 1.0)

        eta, _scale = store.estimate_remaining_seconds([("A", 10), ("A", 10), ("A", 10)], [], [], 2)
        self.assertEqual(eta, 20)

        eta, _scale = store.estimate_remaining_seconds([], [("A", 10, 8)], [], 1)
        self.assertEqual(eta, 2)

        completed = [("A", 2000, 4000), ("B", 2000, 1000)]
        eta, scale = store.estimate_remaining_seconds([("A", 10)], [], completed, 1)
        self.assertEqual(eta, 20)
        self.assertEqual(scale, 2.0)
        eta, scale = store.estimate_remaining_seconds([("B", 10)], [], completed, 1)
        self.assertEqual(eta, 5)
        self.assertEqual(scale, 0.5)

    def test_board_min_track_width_comes_from_the_kicad_setup(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            board_dir = Path(tmp)
            self.assertIsNone(store.board_min_track_width_um(board_dir))

            pcb = board_dir / "processed.kicad_pcb"
            pcb.write_text(
                '(kicad_pcb (version 20171130)\n  (setup\n    (trace_min 0.254)\n  )\n'
                '  (net_class Default "" (clearance 0.2) (trace_width 0.508))\n)\n',
                encoding="utf-8",
            )
            self.assertEqual(store.board_min_track_width_um(board_dir), 254.0)

            pcb.write_text("(kicad_pcb (version 20171130) (setup))\n", encoding="utf-8")
            self.assertIsNone(store.board_min_track_width_um(board_dir))

    def test_route_single_board_passes_neck_width_um_to_freerouting(self) -> None:
        from unittest.mock import MagicMock, patch

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            board_dir = tmp_path / "board"
            board_dir.mkdir()
            dsn = board_dir / "processed.dsn"
            dsn.write_text("(pcb test)", encoding="utf-8")
            jar = tmp_path / "freerouting.jar"
            jar.write_text("dummy", encoding="utf-8")

            cancel = threading.Event()
            force_kill = threading.Event()

            with patch("run_corpus_benchmark.subprocess.Popen") as mock_popen:
                mock_proc = MagicMock()
                mock_proc.poll.side_effect = [None, 0]
                mock_proc.returncode = 0
                mock_proc.stdout.readline.side_effect = [b"", b""]
                mock_proc.stderr.readline.side_effect = [b"", b""]
                mock_popen.return_value = mock_proc

                # Test with neck_width_um = 254.0 and extra_args
                record = store.route_single_board(
                    jar,
                    board_dir,
                    tmp_path / "out",
                    tmp_path / "logs",
                    tmp_path / "user",
                    "00:01:00",
                    "test-ver",
                    "dummy-sha",
                    "dummy-jar-sha",
                    1000,
                    "A",
                    1,
                    {},
                    {},
                    threading.Lock(),
                    cancel,
                    force_kill,
                    neck_width_um=254.0,
                    extra_args=["--router.length_tuning=true"],
                )
                self.assertIsNotNone(record)
                self.assertEqual(record["neck_width_um"], 254.0)
                self.assertEqual(record["extra_args"], ["--router.length_tuning=true"])
                cmd = mock_popen.call_args[0][0]
                self.assertIn("--router.neck_width_um=254", cmd)
                self.assertIn("--router.length_tuning=true", cmd)

                # Test without neck_width_um
                record2 = store.route_single_board(
                    jar,
                    board_dir,
                    tmp_path / "out",
                    tmp_path / "logs",
                    tmp_path / "user",
                    "00:01:00",
                    "test-ver",
                    "dummy-sha",
                    "dummy-jar-sha",
                    1000,
                    "A",
                    1,
                    {},
                    {},
                    threading.Lock(),
                    cancel,
                    force_kill,
                    neck_width_um=None,
                )
                self.assertIsNotNone(record2)
                self.assertIsNone(record2["neck_width_um"])
                cmd2 = mock_popen.call_args[0][0]
                self.assertFalse(any(arg.startswith("--router.neck_width_um=") for arg in cmd2))

    def test_default_worker_count_uses_three_quarters_of_logical_processors(self) -> None:
        from unittest.mock import patch

        with patch("run_corpus_benchmark.os.cpu_count", return_value=12):
            self.assertEqual(store.default_worker_count(), 9)
        with patch("run_corpus_benchmark.os.cpu_count", return_value=8):
            self.assertEqual(store.default_worker_count(), 6)
        with patch("run_corpus_benchmark.os.cpu_count", return_value=1):
            self.assertEqual(store.default_worker_count(), 1)
        with patch("run_corpus_benchmark.os.cpu_count", return_value=None):
            self.assertEqual(store.default_worker_count(), 1)
    def test_corpus_file_is_written_at_most_once_per_interval_and_always_on_exit(self) -> None:
        self.assertTrue(store.corpus_save_is_due(None, 1_000.0))
        self.assertFalse(store.corpus_save_is_due(1_000.0, 1_179.0))
        self.assertTrue(store.corpus_save_is_due(1_000.0, 1_180.0))
        self.assertTrue(store.corpus_save_is_due(1_000.0, 1_001.0, force=True))

    def test_saved_age_is_minutes_since_the_last_corpus_swap(self) -> None:
        self.assertEqual(store.format_saved_age(None, 50.0), "never")
        self.assertEqual(store.format_saved_age(40.0, 40.2), "0.0m ago")
        self.assertEqual(store.format_saved_age(10.0, 52.9), "0.7m ago")
        self.assertEqual(store.format_saved_age(0.0, 1626.0), "27.1m ago")

    def test_graceful_stop_exits_after_workers_drain(self) -> None:
        self.assertFalse(store.should_stop_main_loop(2, False, True, False))
        self.assertTrue(store.should_stop_main_loop(0, False, True, False))
        self.assertFalse(store.should_stop_main_loop(0, False, False, False))
        self.assertTrue(store.should_stop_main_loop(0, True, False, False))
        self.assertTrue(store.should_stop_main_loop(3, False, False, True))

    def test_journal_keeps_the_latest_score_for_a_cache_key(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            journal = Path(tmp) / "run-journal.jsonl"
            store.append_jsonl_record(
                journal,
                {"cache_key": "board", "quality": {"unrouted_connections": 4, "quality_score": 10.0}},
            )
            store.append_jsonl_record(
                journal,
                {"cache_key": "board", "quality": {"unrouted_connections": 0, "quality_score": 100.0}},
            )
            with journal.open("a", encoding="utf-8", newline="\n") as handle:
                handle.write("{broken\n")
                handle.write('"skip-me"\n')

            records = store.read_jsonl_records(journal)

        self.assertEqual(records["board"]["quality"]["unrouted_connections"], 0)
        self.assertEqual(records["board"]["quality"]["quality_score"], 100.0)
        self.assertEqual(list(records), ["board"])

    def test_locked_corpus_file_keeps_the_previous_score_and_the_journal(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            journal = root / "run-journal.jsonl"
            source = root / ".benchmarks.json.tmp"
            destination = root / "benchmarks.json"
            destination.write_text('{"runs":[]}\n', encoding="utf-8")
            source.write_text('{"runs":[{"cache_key":"board"}]}\n', encoding="utf-8")
            record = {"cache_key": "board", "quality": {"unrouted_connections": 0, "quality_score": 100.0}}
            store.append_jsonl_record(journal, record)

            original_replace = Path.replace

            def locked_replace(path: Path, target: Path) -> Path:
                raise PermissionError(13, "Access is denied", str(target))

            Path.replace = locked_replace  # type: ignore[method-assign]
            try:
                with self.assertRaises(PermissionError):
                    store.replace_file_retrying(source, destination, attempts=1)
            finally:
                Path.replace = original_replace  # type: ignore[method-assign]

            self.assertEqual(destination.read_text(encoding="utf-8"), '{"runs":[]}\n')
            self.assertEqual(store.read_jsonl_records(journal)["board"]["quality"]["quality_score"], 100.0)
            self.assertTrue(source.exists())

    def test_replace_retries_until_the_swap_succeeds(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / "next.json"
            destination = root / "benchmarks.json"
            destination.write_text("old\n", encoding="utf-8")
            source.write_text("new\n", encoding="utf-8")
            original_replace = Path.replace
            attempts = {"count": 0}

            def flaky_replace(path: Path, target: Path) -> Path:
                attempts["count"] += 1
                if attempts["count"] < 3:
                    raise PermissionError(13, "Access is denied", str(target))
                return original_replace(path, target)

            Path.replace = flaky_replace  # type: ignore[method-assign]
            try:
                store.replace_file_retrying(source, destination, attempts=5)
            finally:
                Path.replace = original_replace  # type: ignore[method-assign]

            self.assertEqual(attempts["count"], 3)
            self.assertEqual(destination.read_text(encoding="utf-8"), "new\n")

    def test_dashboard_separators_are_155_characters_long(self) -> None:
        import io
        import threading
        import collections
        from unittest.mock import patch

        captured = io.StringIO()
        status_lock = threading.Lock()
        worker_status = {
            1: {"board": "board-A", "tier": "A", "start": 0.0, "last_line": "Routing...", "active": True},
            2: {"board": "Idle", "start": 0.0, "last_line": "Idle", "active": False},
        }
        messages = collections.deque(["[   1/  10] TIMEOUT  (    0.1m, CLEAN) board-A"])

        with patch("sys.stdout", captured):
            store.render_dashboard(
                completed=1,
                total=10,
                t_start=0.0,
                worker_status=worker_status,
                recent_messages=messages,
                status_lock=status_lock,
                version_label="2.6.0-RC2",
                in_place=False,
                target_workers=4,
            )

        output = captured.getvalue()
        # Strip ANSI escape codes to inspect clean characters
        import re
        plain = re.sub(r"\033\[[0-9;]*m", "", output)
        lines = [line for line in plain.splitlines() if line.strip()]

        # Top separator
        self.assertEqual(lines[0], "=" * 155)
        # Separator after header
        self.assertEqual(lines[2], "-" * 155)
        # Separator after the worker rows (header + 2 workers, no Active Workers heading)
        self.assertEqual(lines[5], "-" * 155)
        # Bottom separator
        self.assertEqual(lines[8], "=" * 155)
        self.assertNotIn("Active Workers:", plain)
        self.assertIn("[W-01 T-A]", plain)
        self.assertIn("[W-02]", plain)
        self.assertIn("Latest results:", plain)
        self.assertNotIn("Recent Completed", plain)
        self.assertIn("[   1/  10] TIMEOUT  (    0.1m, CLEAN) board-A", plain)

        # Header contains target workers and +/- hint
        self.assertIn("Workers: 2 (target 4)", lines[1])
        self.assertIn("[+ / - adjust workers | ESC / Q to stop]", lines[1])

    def test_recent_result_aligns_outcome_and_seconds(self) -> None:
        self.assertEqual(
            store.format_recent_result(3, 527, "CLEAN", store.format_result_timing(734.4), "f4fc_f4fc"),
            "[   3/ 527] CLEAN    (   12.2m) f4fc_f4fc",
        )
        self.assertEqual(
            store.format_recent_result(
                22, 535, "UNROUTED", store.format_result_timing(13040.3, "unr=5, viol=0"), "dorkyboard_keyboard"
            ),
            "[  22/ 535] UNROUTED (  217.3m, unr=5, viol=0) dorkyboard_keyboard",
        )
        clean = store.format_recent_result(7, 527, "CLEAN", store.format_result_timing(1095.7), "RoBoC_RoboticsMKII")
        unrouted = store.format_recent_result(
            6, 527, "UNROUTED", store.format_result_timing(1995.7, "unr=1, viol=9"), "board"
        )
        self.assertEqual(clean.index("( "), unrouted.index("( "))

    def test_recent_result_names_the_boards_place_in_its_tier(self) -> None:
        self.assertEqual(
            store.format_recent_result(
                1021,
                1142,
                "UNROUTED",
                store.format_result_timing(113.9 * 60, "unr=19, viol=8"),
                "ErgodoneWithHole_ErgoDone",
                (12, 48, "C"),
            ),
            "[1021/1142  12/ 48 of T-C] UNROUTED (  113.9m, unr=19, viol=8) ErgodoneWithHole_ErgoDone",
        )
        self.assertEqual(
            store.format_recent_result(1021, 1142, "CLEAN", store.format_result_timing(60), "board", (8, 348, "C")),
            "[1021/1142   8/348 of T-C] CLEAN    (    1.0m) board",
        )
        self.assertEqual(
            store.format_recent_result(1021, 1142, "CLEAN", store.format_result_timing(60), "board", (112, 113, "C")),
            "[1021/1142 112/113 of T-C] CLEAN    (    1.0m) board",
        )
        self.assertEqual(
            store.format_recent_result(1021, 1142, "CLEAN", store.format_result_timing(60), "board", (4, 9, "C")),
            "[1021/1142   4/  9 of T-C] CLEAN    (    1.0m) board",
        )

    def test_tier_place_follows_run_order_inside_each_tier(self) -> None:
        places = store.assign_tier_places(
            [
                {"board_id": "slow-c", "tier": "C"},
                {"board_id": "only-a", "tier": "A"},
                {"board_id": "quick-c", "tier": "C"},
                {"board_id": "", "tier": "C"},
            ]
        )
        self.assertEqual(places["slow-c"], (1, 2, "C"))
        self.assertEqual(places["quick-c"], (2, 2, "C"))
        self.assertEqual(places["only-a"], (1, 1, "A"))
        self.assertNotIn("", places)

    def test_worker_clock_shows_expected_completion_from_previous_runtime(self) -> None:
        self.assertEqual(store.format_worker_progress(22 * 60 + 51, 42 * 60 + 12), "[ 22:51 ~ 42m]")
        self.assertEqual(store.format_worker_progress(153 * 60 + 16, 50 * 60), "[153:16 ~ 50m]")
        self.assertEqual(store.format_worker_progress(16 * 60 + 19, 150 * 60), "[ 16:19 ~150m]")
        self.assertEqual(store.format_worker_progress(5, None), "[ 00:05]")
        self.assertEqual(store.format_worker_progress(5, 20), "[ 00:05 ~  1m]")
        self.assertEqual(store.format_worker_progress(5, 30), "[ 00:05 ~  1m]")
        self.assertEqual(store.expected_fixture_seconds(100, "C", {"": 1.0}), 100.0)
        self.assertEqual(store.expected_fixture_seconds(100, "C", {"": 1.0, "C": 2.0}), 200.0)
        self.assertIsNone(store.expected_fixture_seconds(0, "C", {"": 1.0}))
        # Overrunning reference projects forward dynamically on each UI update, capped at timeout
        self.assertEqual(store.expected_fixture_seconds(100, "C", {"": 1.0}, elapsed_seconds=400), 500.0)
        self.assertEqual(
            store.expected_fixture_seconds(100, "C", {"": 1.0}, timeout_seconds=450, elapsed_seconds=400),
            450.0,
        )
        # Unreferenced boards stay None below 60s, then project forward
        self.assertIsNone(store.expected_fixture_seconds(0, "C", {"": 1.0}, elapsed_seconds=30))
        self.assertEqual(store.expected_fixture_seconds(0, "C", {"": 1.0}, elapsed_seconds=400), 500.0)

    def test_default_tier_order_is_t_d_c_b_a(self) -> None:
        self.assertEqual(store.DEFAULT_TIER_ORDER, ("T", "D", "C", "B", "A"))
        self.assertEqual(store.parse_tier_order(""), ["T", "D", "C", "B", "A"])
        self.assertEqual(store.parse_tier_order("All"), ["T", "D", "C", "B", "A"])
        self.assertEqual(store.parse_tier_order("C,A"), ["C", "A"])
        self.assertEqual(store.parse_tier_order("S"), ["S"])
        self.assertEqual(store.parse_tier_order("T,D,C,B,A,S"), ["T", "D", "C", "B", "A", "S"])
        self.assertNotIn("S", store.parse_tier_order("All"))

    def test_worker_clock_shows_expected_completion_in_dashboard(self) -> None:

        import collections
        import io
        import re
        import threading
        from unittest.mock import patch

        captured = io.StringIO()
        worker_status = {
            6: {
                "board": "Microdox-PCB_Microdox-LEDs",
                "tier": "C",
                "start": 1_000.0,
                "last_line": "Auto-routing pass #9",
                "active": True,
                "reference_seconds": 42 * 60 + 12,
            }
        }
        with (
            patch("sys.stdout", captured),
            patch("run_corpus_benchmark.time.perf_counter", return_value=1_000.0 + 22 * 60 + 51),
        ):
            store.render_dashboard(
                completed=1,
                total=10,
                t_start=1_000.0,
                worker_status=worker_status,
                recent_messages=collections.deque(),
                status_lock=threading.Lock(),
                in_place=False,
                completed_samples=[("C", 2_000.0, 2_000.0)],
            )
        plain = re.sub(r"\033\[[0-9;]*m", "", captured.getvalue())
        self.assertIn("[ 22:51 ~ 42m]", plain)
        self.assertIn("( 22m ago)", plain)

    def test_colorize_status_line_and_idle_padding(self) -> None:
        import collections
        import io
        import re
        import threading
        from unittest.mock import patch

        report_colored = store.colorize_status_line("[report] Updated benchmark reports (461/1120 boards completed)")
        self.assertTrue(report_colored.startswith(store.C_BBLUE))
        self.assertTrue(report_colored.endswith(store.C_RESET))

        row = "[ 460/1120   3/527 of T-B] CLEAN    (    1.2m) eeg_brainboardv0"
        row_colored = store.colorize_status_line(row)
        self.assertIn(f"{store.C_BMAGENTA}[ 460/1120   3/527 of T-B]{store.C_RESET}", row_colored)
        self.assertIn(f"{store.C_BGREEN}CLEAN{store.C_RESET}", row_colored)
        self.assertIn(f"{store.C_BYELLOW}(    1.2m){store.C_RESET}", row_colored)

        long_status = "X" * 86
        captured = io.StringIO()
        worker_status = {
            1: {"board": "b1", "tier": "A", "start": 100.0, "last_line": long_status, "last_line_time": 90.0, "active": True},
            2: {"board": "b2", "tier": "A", "start": 100.0, "last_line": long_status, "last_line_time": 10.0, "active": True},
        }
        with patch("sys.stdout", captured), patch("run_corpus_benchmark.time.perf_counter", return_value=130.0):
            store.render_dashboard(
                completed=0,
                total=2,
                t_start=100.0,
                worker_status=worker_status,
                recent_messages=collections.deque(),
                status_lock=threading.Lock(),
                in_place=False,
            )
        plain = re.sub(r"\033\[[0-9;]*m", "", captured.getvalue())
        self.assertIn("-> " + ("X" * 86), plain)
        self.assertIn("-> " + ("X" * 75) + " (  2m ago)", plain)

    def test_fixture_name_keeps_both_ends_when_longer_than_37_characters(self) -> None:
        short = "bee-light-measurement-matrix"
        self.assertEqual(store.format_fixture_name(short), short)
        long_name = "bee-light-measur" + ("x" * 10) + "asurement-matrix"
        self.assertGreater(len(long_name), 37)
        self.assertEqual(store.format_fixture_name(long_name), "bee-light-measur...asurement-matrix")

    def test_dynamic_worker_scaling_increments_and_decrements_gracefully(self) -> None:
        import queue
        import time

        task_queue: queue.Queue[str] = queue.Queue()
        for i in range(6):
            task_queue.put(f"task-{i}")

        result_queue: queue.Queue[tuple[str, int]] = queue.Queue()
        worker_status: dict[int, dict[str, Any]] = {}
        status_lock = threading.Lock()
        cancel_event = threading.Event()
        force_kill_event = threading.Event()
        worker_lock = threading.Lock()
        target_workers = 2
        active_worker_threads = 0
        worker_threads: list[threading.Thread] = []

        def mock_worker_func(wid: int) -> None:
            nonlocal active_worker_threads
            while not cancel_event.is_set() and not force_kill_event.is_set():
                with worker_lock:
                    if active_worker_threads > target_workers:
                        active_worker_threads -= 1
                        with status_lock:
                            worker_status.pop(wid, None)
                        return

                try:
                    task = task_queue.get(timeout=0.05)
                except queue.Empty:
                    with worker_lock:
                        active_worker_threads -= 1
                        with status_lock:
                            worker_status.pop(wid, None)
                    return

                with status_lock:
                    worker_status[wid]["active"] = True
                    worker_status[wid]["board"] = task
                time.sleep(0.02)
                result_queue.put((task, wid))
                task_queue.task_done()
                with status_lock:
                    worker_status[wid]["active"] = False

            with worker_lock:
                active_worker_threads -= 1
                with status_lock:
                    worker_status.pop(wid, None)

        def spawn_worker_if_needed() -> None:
            nonlocal active_worker_threads
            while (
                active_worker_threads < target_workers
                and not task_queue.empty()
                and not cancel_event.is_set()
                and not force_kill_event.is_set()
            ):
                with status_lock:
                    used = set(worker_status.keys())
                    wid = 1
                    while wid in used:
                        wid += 1
                    worker_status[wid] = {"active": False, "board": "Idle"}
                active_worker_threads += 1
                t = threading.Thread(target=mock_worker_func, args=(wid,), daemon=True)
                worker_threads.append(t)
                t.start()

        # Start with 2 workers
        with worker_lock:
            spawn_worker_if_needed()
        self.assertEqual(active_worker_threads, 2)

        # Increase target to 3
        with worker_lock:
            target_workers = 3
            spawn_worker_if_needed()
        self.assertEqual(active_worker_threads, 3)

        # Decrease target to 1
        with worker_lock:
            target_workers = 1

        # Wait for all tasks to be processed
        results = []
        for _ in range(6):
            res = result_queue.get(timeout=2.0)
            results.append(res)

        for t in worker_threads:
            t.join(timeout=1.0)

        self.assertEqual(len(results), 6)
        self.assertEqual(active_worker_threads, 0)
        self.assertEqual(len(worker_status), 0)

    def test_reference_uses_latest_successful_version_and_ignores_failures(self) -> None:
        runs = [
            self._run("board", "2.6.0-RC2", "2026-10-08T10:00:00+00:00", 126.5),
            self._run("board", "2.6.0-RC3", "2026-10-15T20:00:00+00:00", 3700.0),
            self._run("board", "2.6.0-RC6", "2026-10-28T08:00:00+00:00", 400.0, oom=True),
            self._run("board", "2.6.0-RC3", "2026-10-14T20:00:00+00:00", 100.0),
            self._run("other", "2.4.1", "2026-09-01T00:00:00+00:00", 50.0),
        ]
        self.assertGreater(store.version_sort_key("2.6.0"), store.version_sort_key("2.6.0-RC6"))
        self.assertGreater(store.version_sort_key("2.6.0-RC6"), store.version_sort_key("2.6.0-RC3"))
        references = store.latest_successful_reference_seconds(runs)
        self.assertEqual(references["board"], 3700.0)
        self.assertEqual(references["other"], 50.0)
        self.assertTrue(store.run_is_failure(runs[2]))
        self.assertFalse(store.run_is_failure(runs[1]))
        killed = self._run("board", "2.6.0-RC6", "2026-10-28T09:00:00+00:00", 12174.0)
        killed["quality"]["unrouted_connections"] = 0
        killed["quality"]["clearance_violations"] = 0
        killed["exit"] = {
            "code": 1,
            "state": "FAILED",
            "crashed": True,
            "oom_detected": True,
            "timed_out": False,
        }
        self.assertTrue(store.run_is_failure(killed))
        self.assertTrue(store.fatal_process_output("java.lang.OutOfMemoryError: Java heap space"))
        self.assertTrue(store.fatal_process_output("Exception in thread \"main\" java.lang.IllegalStateException"))
        self.assertFalse(store.fatal_process_output("Optimizer pass #1: score 680.31 -> 680.18"))

    def test_infer_version_from_jar_path_skips_current(self) -> None:
        self.assertEqual(store.infer_version_from_jar_path(Path("freerouting-2.6.0-RC15.jar")), "2.6.0-RC15")
        self.assertEqual(store.infer_version_from_jar_path(Path("freerouting-2.5.0.jar")), "2.5.0")
        self.assertIsNone(store.infer_version_from_jar_path(Path("freerouting-current.jar")))
        self.assertIsNone(store.infer_version_from_jar_path(Path("freerouting-2.6.0-current.jar")))
        self.assertIsNone(store.infer_version_from_jar_path(Path("custom.jar")))

    def test_select_default_jar_picks_latest_non_current(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bin_dir = Path(tmp)
            for name in (
                "freerouting-current.jar",
                "freerouting-2.5.0.jar",
                "freerouting-2.6.0-RC9.jar",
                "freerouting-2.6.0-RC15.jar",
            ):
                (bin_dir / name).write_bytes(b"")
            selected = store.select_default_jar(bin_dir)
            self.assertIsNotNone(selected)
            self.assertEqual(selected.name, "freerouting-2.6.0-RC15.jar")

    def test_run_corpus_benchmark_main_without_boards(self) -> None:
        mock_lock = mock.MagicMock()
        mock_lock.acquire.return_value = True
        with mock.patch("sys.argv", ["run_corpus_benchmark.py", "--filter", "non_existent_board_99999"]):
            with mock.patch("run_corpus_benchmark.ProcessLock", return_value=mock_lock):
                with mock.patch("run_corpus_benchmark.replace_file_retrying", return_value=True):
                    with mock.patch("run_corpus_benchmark.save_version_runs", return_value=None):
                        with mock.patch("run_corpus_benchmark.trigger_report_generation", return_value=True):
                            exit_code = store.main()
                            self.assertEqual(exit_code, 0)

    def test_run_corpus_benchmark_waits_for_active_lock(self) -> None:
        import io

        mock_lock = mock.MagicMock()
        mock_lock.acquire.side_effect = [False, False, True]
        stderr_buf = io.StringIO()
        with mock.patch("sys.argv", ["run_corpus_benchmark.py", "--filter", "non_existent_board_99999"]):
            with mock.patch("run_corpus_benchmark.ProcessLock", return_value=mock_lock):
                with mock.patch("run_corpus_benchmark.time.sleep") as mock_sleep:
                    with mock.patch("run_corpus_benchmark.replace_file_retrying", return_value=True):
                        with mock.patch("run_corpus_benchmark.save_version_runs", return_value=None):
                            with mock.patch("run_corpus_benchmark.trigger_report_generation", return_value=True):
                                with mock.patch("sys.stderr", stderr_buf):
                                    exit_code = store.main()
        self.assertEqual(exit_code, 0)
        self.assertEqual(mock_lock.acquire.call_count, 3)
        self.assertEqual(mock_sleep.call_count, 1)
        self.assertIn("Warning: Another instance of the benchmark is already running!", stderr_buf.getvalue())
        self.assertIn("Waiting for the active run to finish", stderr_buf.getvalue())

    @staticmethod
    def _run(
        board: str,
        version: str,
        run_at: str,
        seconds: float,
        *,
        oom: bool = False,
    ) -> dict:
        return {
            "cache_key": f"{board}--unrouted--{version}--abc",
            "run_at": run_at,
            "binary": {"version_label": version},
            "fixture": {"relative_path": f"PCBench/{board}/unrouted.dsn"},
            "quality": {"wall_clock_seconds": seconds},
            "exit": {
                "code": 3 if oom else 0,
                "state": "TERMINATED" if oom else "COMPLETED",
                "crashed": oom,
                "oom_detected": oom,
                "timed_out": False,
            },
        }


if __name__ == "__main__":
    unittest.main()
