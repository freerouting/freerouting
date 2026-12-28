"""Export a KiCad PCB to Specctra DSN using pcbnew.ExportSpecctraDSN.

Must be run with KiCad's bundled Python, e.g.
``C:\\Program Files\\KiCad\\10.0\\bin\\python.exe``.
"""

from __future__ import annotations

import argparse
from collections import Counter
import sys
from pathlib import Path


def deduplicate_board_identifiers(board) -> int:
    """Make duplicate footprint references and empty pad numbers unique in memory.

    Specctra DSN requires unique component reference designators. Open-hardware KiCad boards
    often contain duplicate silkscreen/logo or testpoint references (e.g. ``kibuzzard-*`` or
    ``TESTPOINT-30MIL-MASKONLY``) that cause ``pcbnew.ExportSpecctraDSN`` to return ``False``.
    """
    renamed = 0
    footprints = list(board.GetFootprints())
    occupied_refs: set[str] = {fp.GetReference() or "FP" for fp in footprints}
    seen_refs: Counter[str] = Counter()
    for fp in footprints:
        ref = fp.GetReference() or "FP"
        seen_refs[ref] += 1
        if seen_refs[ref] > 1:
            suffix = seen_refs[ref]
            candidate = f"{ref}_DUP{suffix}"
            while candidate in occupied_refs:
                suffix += 1
                candidate = f"{ref}_DUP{suffix}"
            fp.SetReference(candidate)
            occupied_refs.add(candidate)
            renamed += 1
        pads = list(fp.Pads())
        occupied_pads: set[str] = {pad.GetNumber() for pad in pads if pad.GetNumber() != ""}
        seen_empty_pads = 0
        for pad in pads:
            if pad.GetNumber() == "":
                seen_empty_pads += 1
                if seen_empty_pads > 1:
                    suffix = seen_empty_pads
                    pad_candidate = f"NP{suffix}"
                    while pad_candidate in occupied_pads:
                        suffix += 1
                        pad_candidate = f"NP{suffix}"
                    pad.SetNumber(pad_candidate)
                    occupied_pads.add(pad_candidate)
                    renamed += 1
    return renamed


def _export_with_dedup_retry(pcbnew, board, output: Path) -> bool:
    ok = pcbnew.ExportSpecctraDSN(board, str(output))
    if ok and output.exists() and output.stat().st_size > 0:
        return True
    if deduplicate_board_identifiers(board) > 0:
        ok = pcbnew.ExportSpecctraDSN(board, str(output))
        return bool(ok and output.exists() and output.stat().st_size > 0)
    return False


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--fallback", type=Path, default=None, help="Fallback PCB if primary fails to export")
    args = parser.parse_args()

    try:
        import wx  # type: ignore
        app = wx.App(False)
        wx.Log.EnableLogging(False)
    except Exception:
        pass

    try:
        import pcbnew  # type: ignore
    except ImportError:
        print("pcbnew is not available; run this script with KiCad's python.exe", file=sys.stderr)
        return 2

    args.output.parent.mkdir(parents=True, exist_ok=True)
    board = pcbnew.LoadBoard(str(args.input))
    ok = _export_with_dedup_retry(pcbnew, board, args.output)
    if (not ok or not args.output.exists()) and args.fallback and args.fallback.exists():
        board = pcbnew.LoadBoard(str(args.fallback))
        ok = _export_with_dedup_retry(pcbnew, board, args.output)

    if not ok and not args.output.exists():
        print(f"ExportSpecctraDSN failed for {args.input}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
