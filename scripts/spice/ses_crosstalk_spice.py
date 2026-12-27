"""Coupled microstrip RLGC crosstalk simulator for KiCad/Freerouting .ses (and .dsn) files using ngspice.

Usage:
    python scripts/spice/ses_crosstalk_spice.py --ses logs/unbiased-audit/on_Issue209-split10.ses
    python scripts/spice/ses_crosstalk_spice.py --off logs/unbiased-audit/off_Issue209-split10.ses --on logs/unbiased-audit/on_Issue209-split10.ses
"""

from __future__ import annotations

import argparse
import math
import os
import re
import shutil
import subprocess
import tempfile
from collections import defaultdict
from pathlib import Path
from typing import Any

def find_ngspice() -> str:
    env_path = os.environ.get("NGSPICE")
    if env_path and os.path.isfile(env_path):
        return env_path
    found = shutil.which("ngspice_con") or shutil.which("ngspice")
    if found:
        return found
    raise FileNotFoundError(
        "ngspice executable not found on PATH; set the NGSPICE environment variable "
        "to the full path of ngspice_con or ngspice."
    )


def tokenize_sexpr(text: str) -> list[str]:
    tokens: list[str] = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        if ch.isspace():
            i += 1
        elif ch in ("(", ")"):
            tokens.append(ch)
            i += 1
        elif ch == '"':
            j = i + 1
            while j < n and text[j] != '"':
                if text[j] == "\\" and j + 1 < n:
                    j += 2
                else:
                    j += 1
            tokens.append(text[i : j + 1])
            i = j + 1
        else:
            j = i
            while j < n and not text[j].isspace() and text[j] not in ("(", ")"):
                j += 1
            tokens.append(text[i:j])
            i = j
    return tokens


def parse_sexpr(tokens: list[str]) -> list[Any]:
    stack: list[list[Any]] = [[]]
    for tok in tokens:
        if tok == "(":
            lst: list[Any] = []
            stack[-1].append(lst)
            stack.append(lst)
        elif tok == ")":
            if len(stack) > 1:
                stack.pop()
        else:
            stack[-1].append(tok.strip('"'))
    return stack[0]


def parse_ses_unit_to_um(tree: list[Any]) -> float:
    """Returns multiplier to convert SES coordinates into micrometers."""
    scale_um = 0.1  # default (resolution um 10)
    def walk(node: Any) -> None:
        nonlocal scale_um
        if isinstance(node, list) and len(node) >= 3 and node[0] == "resolution":
            unit = str(node[1]).lower()
            val = float(node[2])
            if unit == "um":
                scale_um = 1.0 / val
            elif unit == "mm":
                scale_um = 1000.0 / val
            elif unit == "mil":
                scale_um = 25.4 / val
            elif unit == "inch":
                scale_um = 25400.0 / val
        elif isinstance(node, list):
            for child in node:
                walk(child)
    walk(tree)
    return scale_um


def extract_wires_and_scale(ses_path: Path) -> tuple[list[dict[str, Any]], float]:
    tree = parse_sexpr(tokenize_sexpr(ses_path.read_text(encoding="utf-8", errors="replace")))
    scale_um = parse_ses_unit_to_um(tree)
    wires: list[dict[str, Any]] = []

    def walk(node: Any, current_net: str | None) -> None:
        if not isinstance(node, list) or not node:
            return
        head = node[0]
        if head == "net" and len(node) >= 2 and isinstance(node[1], str):
            current_net = node[1]
        if head == "wire":
            for child in node[1:]:
                if isinstance(child, list) and len(child) >= 4 and child[0] == "path":
                    layer = str(child[1])
                    width = float(child[2])
                    coords = [float(x) for x in child[3:] if isinstance(x, str)]
                    pts = [(coords[i], coords[i + 1]) for i in range(0, len(coords) - 1, 2)]
                    if len(pts) >= 2 and current_net is not None:
                        wires.append(
                            {"net": current_net, "layer": layer, "width": width, "points": pts}
                        )
        else:
            for child in node[1:]:
                walk(child, current_net)

    for top in tree:
        walk(top, None)
    return wires, scale_um


def find_parallel_spans(
    wires: list[dict[str, Any]], scale_um: float, net_a: str, net_b: str
) -> list[tuple[str, float, float, float]]:
    """Returns list of (layer, length_mm, width_um, edge_spacing_um) for parallel spans between net_a and net_b."""
    segs_a: dict[str, list[tuple[float, float, float, float, float]]] = defaultdict(list)
    segs_b: dict[str, list[tuple[float, float, float, float, float]]] = defaultdict(list)

    for w in wires:
        target = segs_a if w["net"] == net_a else (segs_b if w["net"] == net_b else None)
        if target is None:
            continue
        pts = w["points"]
        for i in range(len(pts) - 1):
            x1, y1 = pts[i]
            x2, y2 = pts[i + 1]
            if math.hypot(x2 - x1, y2 - y1) > 1e-6:
                target[w["layer"]].append((w["width"], x1, y1, x2, y2))

    spans: list[tuple[str, float, float, float]] = []
    for layer, la in segs_a.items():
        for w1, x1a, y1a, x2a, y2a in la:
            len1 = math.hypot(x2a - x1a, y2a - y1a)
            ux1, uy1 = (x2a - x1a) / len1, (y2a - y1a) / len1
            for w2, x1b, y1b, x2b, y2b in segs_b.get(layer, []):
                len2 = math.hypot(x2b - x1b, y2b - y1b)
                ux2, uy2 = (x2b - x1b) / len2, (y2b - y1b) / len2
                if abs(ux1 * ux2 + uy1 * uy2) < 0.99:
                    continue
                t1 = (x1b - x1a) * ux1 + (y1b - y1a) * uy1
                t2 = (x2b - x1a) * ux1 + (y2b - y1a) * uy1
                lo = max(0.0, min(t1, t2))
                hi = min(len1, max(t1, t2))
                l_par = hi - lo
                if l_par <= 0.0:
                    continue
                d_perp = abs((x1b - x1a) * (-uy1) + (y1b - y1a) * ux1)
                d_edge = max(1.0, d_perp - 0.5 * (w1 + w2))
                if d_edge * scale_um <= 3000.0:  # within 3 mm coupling horizon
                    spans.append(
                        (
                            layer,
                            l_par * scale_um / 1000.0,
                            0.5 * (w1 + w2) * scale_um,
                            d_edge * scale_um,
                        )
                    )
    return spans


def top_coupled_pair(wires: list[dict[str, Any]], scale_um: float) -> tuple[str, str]:
    segs_by_layer: dict[str, list[tuple[str, float, float, float, float, float]]] = defaultdict(list)
    for w in wires:
        pts = w["points"]
        for i in range(len(pts) - 1):
            x1, y1 = pts[i]
            x2, y2 = pts[i + 1]
            if math.hypot(x2 - x1, y2 - y1) > 1e-6:
                segs_by_layer[w["layer"]].append((w["net"], w["width"], x1, y1, x2, y2))

    scores: dict[tuple[str, str], float] = defaultdict(float)
    for segs in segs_by_layer.values():
        for i in range(len(segs)):
            n1, w1, x1a, y1a, x2a, y2a = segs[i]
            len1 = math.hypot(x2a - x1a, y2a - y1a)
            ux1, uy1 = (x2a - x1a) / len1, (y2a - y1a) / len1
            for j in range(i + 1, len(segs)):
                n2, w2, x1b, y1b, x2b, y2b = segs[j]
                if n1 == n2:
                    continue
                len2 = math.hypot(x2b - x1b, y2b - y1b)
                ux2, uy2 = (x2b - x1b) / len2, (y2b - y1b) / len2
                if abs(ux1 * ux2 + uy1 * uy2) < 0.99:
                    continue
                t1 = (x1b - x1a) * ux1 + (y1b - y1a) * uy1
                t2 = (x2b - x1a) * ux1 + (y2b - y1a) * uy1
                l_par = min(len1, max(t1, t2)) - max(0.0, min(t1, t2))
                if l_par <= 0.0:
                    continue
                d_perp = abs((x1b - x1a) * (-uy1) + (y1b - y1a) * ux1)
                d_edge = max(1.0, d_perp - 0.5 * (w1 + w2))
                pair = (n1, n2) if n1 < n2 else (n2, n1)
                scores[pair] += l_par / d_edge
    if not scores:
        raise ValueError(
            "No parallel distinct-net trace pairs found in SES file; "
            "specify --net1 and --net2 explicitly."
        )
    return max(scores.items(), key=lambda kv: kv[1])[0]


def microstrip_rlgc_per_m(
    w_um: float, s_um: float, h_um: float = 500.0, er: float = 4.4, t_um: float = 35.0
) -> tuple[float, float, float, float, float]:
    """Returns (R_ohm_m, L0_H_m, C0_F_m, Lm_H_m, Cm_F_m) for coupled FR-4 microstrips."""
    mu0 = 4e-7 * math.pi
    c0 = 2.99792458e8
    w = w_um * 1e-6
    s = max(1.0, s_um) * 1e-6
    h = h_um * 1e-6
    t = t_um * 1e-6
    u = w / h
    er_eff = (er + 1.0) / 2.0 + ((er - 1.0) / 2.0) / math.sqrt(1.0 + 12.0 / u)
    if u <= 1.0:
        z0 = (60.0 / math.sqrt(er_eff)) * math.log(8.0 / u + u / 4.0)
    else:
        z0 = (120.0 * math.pi / math.sqrt(er_eff)) / (u + 1.393 + 0.667 * math.log(u + 1.444))
    vp = c0 / math.sqrt(er_eff)
    l0 = z0 / vp
    c0_m = 1.0 / (z0 * vp)
    r_m = 1.72e-8 / (w * t)

    d_cc = w + s
    k_l = 1.0 / (1.0 + (d_cc / h) ** 2)
    lm = k_l * l0
    # Mutual capacitance ratio for coupled microstrip
    k_c = 0.69 * k_l
    cm = k_c * c0_m / (1.0 + k_c)
    return r_m, l0, c0_m, lm, cm


def build_spice_netlist(
    spans: list[tuple[str, float, float, float]],
    title: str,
    h_um: float = 500.0,
    z_term: float = 50.0,
    vdd: float = 3.3,
    tr_ns: float = 1.0,
) -> tuple[str, str]:
    lines = [f"* {title}", f"Vdrv drv_src 0 PULSE(0 {vdd} 0.2n {tr_ns}n 1n 20n 40n)"]
    lines.append(f"Rsrc drv_src a_0 {z_term}")
    lines.append(f"Rnear v_0 0 {z_term}")

    sec = 0
    for _, length_mm, w_um, s_um in spans:
        n_sub = max(1, math.ceil(length_mm / 2.0))
        dl_m = (length_mm / n_sub) * 1e-3
        r_m, l0, c0_m, lm, cm = microstrip_rlgc_per_m(w_um, s_um, h_um=h_um)
        k_ind = min(0.95, lm / l0)
        for _ in range(n_sub):
            nxt = sec + 1
            lines.append(f"* Section {sec}: dl={dl_m*1e3:.3f} mm, s={s_um:.1f} um")
            lines.append(f"Ra{sec} a_{sec} am_{sec} {r_m * dl_m:.6e}")
            lines.append(f"La{sec} am_{sec} a_{nxt} {l0 * dl_m:.6e}")
            lines.append(f"Rv{sec} v_{sec} vm_{sec} {r_m * dl_m:.6e}")
            lines.append(f"Lv{sec} vm_{sec} v_{nxt} {l0 * dl_m:.6e}")
            lines.append(f"K{sec} La{sec} Lv{sec} {k_ind:.6f}")
            lines.append(f"Cga{sec} a_{nxt} 0 {c0_m * dl_m:.6e}")
            lines.append(f"Cgv{sec} v_{nxt} 0 {c0_m * dl_m:.6e}")
            lines.append(f"Cm{sec} a_{nxt} v_{nxt} {cm * dl_m:.6e}")
            sec = nxt

    far_node = f"v_{sec}"
    lines.append(f"Rload_a a_{sec} 0 {z_term}")
    lines.append(f"Rfar_v {far_node} 0 {z_term}")
    lines.append(".tran 10p 6n")
    lines.append(".control")
    lines.append("run")
    lines.append("meas tran next_max MAX v(v_0)")
    lines.append("meas tran next_min MIN v(v_0)")
    lines.append(f"meas tran fext_max MAX v({far_node})")
    lines.append(f"meas tran fext_min MIN v({far_node})")
    lines.append("quit")
    lines.append(".endc")
    lines.append(".end")
    return "\n".join(lines) + "\n", far_node


def run_ngspice(ngspice_exe: str, netlist_text: str) -> dict[str, float]:
    with tempfile.NamedTemporaryFile("w", suffix=".cir", delete=False, encoding="utf-8") as tf:
        tf.write(netlist_text)
        cir_path = tf.name
    try:
        proc = subprocess.run([ngspice_exe, "-b", cir_path], capture_output=True, text=True, check=False)
        out = proc.stdout + "\n" + proc.stderr
        metrics: dict[str, float] = {}
        for key in ("next_max", "next_min", "fext_max", "fext_min"):
            m = re.search(rf"{key}\s*=\s*([-+0-9.eE]+)", out)
            if m:
                metrics[key] = float(m.group(1))
        if len(metrics) < 4:
            raise RuntimeError(f"ngspice failed or missed measurements:\n{out}")
        metrics["next_peak_mv"] = max(abs(metrics["next_max"]), abs(metrics["next_min"])) * 1000.0
        metrics["fext_peak_mv"] = max(abs(metrics["fext_max"]), abs(metrics["fext_min"])) * 1000.0
        return metrics
    finally:
        Path(cir_path).unlink(missing_ok=True)


def main() -> None:
    parser = argparse.ArgumentParser(description="Run ngspice coupled crosstalk simulation from Freerouting/KiCad SES files.")
    parser.add_argument("--ses", type=Path, help="Single .ses file to analyze")
    parser.add_argument("--off", type=Path, help="Baseline (Physics OFF) .ses file")
    parser.add_argument("--on", type=Path, help="Candidate (Physics ON) .ses file")
    parser.add_argument("--net1", type=str, help="First net name (auto-detected if omitted)")
    parser.add_argument("--net2", type=str, help="Second net name (auto-detected if omitted)")
    parser.add_argument("--height-um", type=float, default=500.0, help="Dielectric height to reference plane in um (default 500)")
    args = parser.parse_args()

    ng = find_ngspice()
    print(f"Using ngspice: {ng}")

    if args.off and args.on:
        w_off, s_off = extract_wires_and_scale(args.off)
        w_on, s_on = extract_wires_and_scale(args.on)
        n1, n2 = (args.net1, args.net2) if (args.net1 and args.net2) else top_coupled_pair(w_off, s_off)
        sp_off = find_parallel_spans(w_off, s_off, n1, n2)
        sp_on = find_parallel_spans(w_on, s_on, n1, n2)
        cir_off, _ = build_spice_netlist(sp_off, f"{args.off.name} {n1}<->{n2}", h_um=args.height_um)
        cir_on, _ = build_spice_netlist(sp_on, f"{args.on.name} {n1}<->{n2}", h_um=args.height_um)
        m_off = run_ngspice(ng, cir_off)
        m_on = run_ngspice(ng, cir_on)
        next_delta = 100.0 * (m_on["next_peak_mv"] - m_off["next_peak_mv"]) / max(m_off["next_peak_mv"], 1e-9)
        fext_delta = 100.0 * (m_on["fext_peak_mv"] - m_off["fext_peak_mv"]) / max(m_off["fext_peak_mv"], 1e-9)
        print(f"Pair: {n1} <-> {n2} (h={args.height_um:.0f} um)")
        print(f"  OFF: NEXT={m_off['next_peak_mv']:.2f} mV, FEXT={m_off['fext_peak_mv']:.2f} mV")
        print(f"  ON : NEXT={m_on['next_peak_mv']:.2f} mV ({next_delta:+.2f}%), FEXT={m_on['fext_peak_mv']:.2f} mV ({fext_delta:+.2f}%)")
    elif args.ses:
        w, s = extract_wires_and_scale(args.ses)
        n1, n2 = (args.net1, args.net2) if (args.net1 and args.net2) else top_coupled_pair(w, s)
        sp = find_parallel_spans(w, s, n1, n2)
        cir, _ = build_spice_netlist(sp, f"{args.ses.name} {n1}<->{n2}", h_um=args.height_um)
        m = run_ngspice(ng, cir)
        print(f"Pair: {n1} <-> {n2} (h={args.height_um:.0f} um)")
        print(f"  NEXT={m['next_peak_mv']:.2f} mV, FEXT={m['fext_peak_mv']:.2f} mV")
    else:
        parser.error("Provide --ses or both --off and --on")


if __name__ == "__main__":
    main()
