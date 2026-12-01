#!/usr/bin/env python3
"""Draw the Reed-Solomon charts in docs/ from the CSV files in results/ (standard library only).

    docs/rs_resources.svg  logic (LUT4) and Fmax of the encoder, the decoder and the serial link, per code
    docs/rs_latency.svg    clock cycles and time per word of the decoder
    docs/rs_codes.svg      the burst that is always corrected and the parity overhead, per code (from the code parameters)
    docs/rs_proofs.svg     how long the Z3 proofs took

Data: results/resources_rs.csv (scripts/synth_rs.py), results/fmax.csv and results/fmax_small.csv (scripts/synth_fmax.py),
results/formal_progress.csv (RsFormalProgress). A value that is expected but not in the data (for example a run that is not finished) is
drawn as "n/f", a value that does not exist (a design that was never built) is not drawn. Run it again after new measurements.
"""
import csv
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "results"
DOCS = ROOT / "docs"

BLUE, ORANGE, GREEN, LIGHT = "#2f6db5", "#e07b20", "#23704a", "#9dbbe0"
TEXT, GRID = "#1a1a1a", "#d0d0d0"
PANEL_W, PANEL_H = 430, 270
LEFT, TOP = 60, 44
PLOT_W, PLOT_H = PANEL_W - LEFT - 15, PANEL_H - TOP - 52

CODES = [(7, 5, 3, 1), (15, 11, 4, 2), (31, 25, 5, 3), (63, 55, 6, 4), (255, 239, 8, 8)]  # n, k, m, t
NAMES = [f"RS({n},{k})" for n, k, _, _ in CODES]


def read(name):
    f = RES / name
    if not f.exists():
        return []
    with f.open(newline="", encoding="utf-8") as fh:
        return list(csv.DictReader(fh))


def nice_max(value):
    for step in (1, 2, 5, 10, 20, 25, 50, 100, 200, 500, 1000):
        if value / step <= 5:
            return step * (int(value / step) + 1), step
    return value, value


def fmt(v):
    if v >= 100:
        return f"{v:,.0f}"
    if v >= 10:
        return f"{v:.0f}"
    return f"{v:.2g}"


def panel(x0, y0, title, unit, cats, series, log=False, xlabel=""):
    """Grouped bars. series: list of (name, color, values), a value None is drawn as 'n/f'"""
    values = [v for _, _, vs in series for v in vs if isinstance(v, (int, float)) and v > 0]
    out = [f'<g transform="translate({x0},{y0})">']
    out.append(f'<text x="{LEFT}" y="20" font-size="15" font-weight="bold" fill="{TEXT}">{title}</text>')
    out.append(f'<text x="{PANEL_W - 15}" y="20" font-size="11" text-anchor="end" fill="#555">{unit}</text>')
    if log:
        lo, hi = math.floor(math.log10(min(values))), math.ceil(math.log10(max(values)))
        ticks = [(10 ** e, e - lo) for e in range(lo, hi + 1)]
        span = hi - lo

        def pos(v):
            return (math.log10(v) - lo) / span
    else:
        top, step = nice_max(max(values))
        ticks = [(t, t / top) for t in range(0, int(top) + 1, int(step))]

        def pos(v):
            return v / top
    for tick, frac in ticks:
        y = TOP + PLOT_H - PLOT_H * (frac / span if log else frac)
        out.append(f'<line x1="{LEFT}" y1="{y:.1f}" x2="{LEFT + PLOT_W}" y2="{y:.1f}" stroke="{GRID}" stroke-width="1"/>')
        out.append(f'<text x="{LEFT - 6}" y="{y + 4:.1f}" font-size="11" text-anchor="end" fill="{TEXT}">{fmt(tick)}</text>')
    group = PLOT_W / len(cats)
    bar = group * 0.84 / len(series)
    for i, cat in enumerate(cats):
        gx = LEFT + group * i + group * 0.08
        for j, (_, color, vs) in enumerate(series):
            v = vs[i]
            x = gx + j * bar
            if v is None:  # not applicable, nothing is drawn
                continue
            if v == "nf":  # not finished
                out.append(f'<text x="{x + bar / 2:.1f}" y="{TOP + PLOT_H - 4}" font-size="9" text-anchor="middle" fill="#a65200">n/f</text>')
                continue
            h = PLOT_H * pos(v)
            out.append(f'<rect x="{x:.1f}" y="{TOP + PLOT_H - h:.1f}" width="{bar - 2:.1f}" height="{h:.1f}" fill="{color}"/>')
            out.append(f'<text x="{x + (bar - 2) / 2:.1f}" y="{TOP + PLOT_H - h - 4:.1f}" font-size="9" text-anchor="middle" fill="{TEXT}">{fmt(v)}</text>')
        out.append(f'<text x="{LEFT + group * (i + 0.5):.1f}" y="{TOP + PLOT_H + 16}" font-size="11" text-anchor="middle" fill="{TEXT}">{cat}</text>')
    if xlabel:
        out.append(f'<text x="{LEFT + PLOT_W / 2}" y="{TOP + PLOT_H + 34}" font-size="11" text-anchor="middle" fill="#555">{xlabel}</text>')
    out.append(f'<line x1="{LEFT}" y1="{TOP + PLOT_H}" x2="{LEFT + PLOT_W}" y2="{TOP + PLOT_H}" stroke="{TEXT}" stroke-width="1"/>')
    out.append("</g>")
    return out


def figure(name, title, panels, legend, note=""):
    width, height = 2 * PANEL_W + 30, PANEL_H + 100
    svg = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" width="{width}" height="{height}" font-family="Arial, Helvetica, sans-serif">',
           f'<rect width="{width}" height="{height}" fill="#ffffff"/>',
           f'<text x="{width / 2}" y="24" font-size="17" font-weight="bold" text-anchor="middle" fill="{TEXT}">{title}</text>']
    for k, p in enumerate(panels):
        svg += panel(10 + k * (PANEL_W + 10), 34, *p)
    x = 20
    for label, color in legend:
        svg.append(f'<rect x="{x}" y="{height - 40}" width="13" height="13" fill="{color}"/>')
        svg.append(f'<text x="{x + 19}" y="{height - 29}" font-size="12" fill="{TEXT}">{label}</text>')
        x += 26 + 7 * len(label)
    if note:
        svg.append(f'<text x="20" y="{height - 10}" font-size="10.5" fill="#555">{note}</text>')
    svg.append("</svg>")
    (DOCS / name).write_text("\n".join(svg), encoding="utf-8")
    print("written", DOCS / name)


def fmax_rows():
    seen, rows = set(), []
    for name in ("fmax.csv", "fmax_small.csv"):
        for r in read(name):
            key = (r["design"], r["chip"])
            if key not in seen:
                seen.add(key)
                rows.append(r)
    return rows


def main():
    DOCS.mkdir(exist_ok=True)
    res = read("resources_rs.csv")
    fm = fmax_rows()

    def lut(kind):
        return [float(next(r["ice40_lut4"] for r in res if r["code"] == c and r["module"] == kind)) for c in NAMES]

    def shell(prefix, chip="iCE40", expected=range(5)):
        """Fmax per code: a number, 'nf' when it is expected but missing, None when the design does not exist"""
        out = []
        for i, (n, k, _, _) in enumerate(CODES):
            r = next((r for r in fm if r["design"] == f"{prefix}_{n}_{k}" and r["chip"].startswith(chip)), None)
            if r and r["fmax_mhz"]:
                out.append(float(r["fmax_mhz"]))
            else:
                out.append("nf" if i in expected else None)
        return out

    # ---- 1. resources and speed ----
    figure("rs_resources.svg", "Reed-Solomon generator: size and speed",
           [("Logic used", "LUT4 on an iCE40, log scale", NAMES, [("encoder", BLUE, lut("encoder")), ("decoder", ORANGE, lut("decoder"))], True),
            ("Speed", "Fmax in MHz (higher is better)", NAMES,
             [("encoder shell", BLUE, shell("RsEncoderShell", expected=range(4))),
              ("encoder shell, ECP5", LIGHT, shell("RsEncoderShell", "ECP5", expected=[4])),
              ("decoder shell", ORANGE, shell("RsDecoderShell")),
              ("serial link", GREEN, shell("RsUartCodec", expected=range(3)))], False)],
           [("encoder", BLUE), ("decoder", ORANGE), ("serial link (UART codec)", GREEN), ("encoder on ECP5 (stand-in chip)", LIGHT)],
           "Place and route on an iCE40 HX8K, one run each. n/f = not finished when this was drawn. The RS(255,239) encoder does not fit the iCE40.")

    # ---- 2. latency ----
    cycles = [n + 2 * t + 4 for n, _, _, t in CODES]
    fdec = shell("RsDecoderShell")
    micro = [c / f if isinstance(f, float) else "nf" for c, f in zip(cycles, fdec)]  # cycles / MHz = microseconds
    figure("rs_latency.svg", "Reed-Solomon decoder: time for one word",
           [("Clock cycles per word", "n + 2t + 4", NAMES, [("cycles", ORANGE, [float(c) for c in cycles])], False),
            ("Time per word", "microseconds, estimate", NAMES, [("time", BLUE, micro)], False)],
           [("clock cycles", ORANGE), ("microseconds = cycles / Fmax of the decoder shell", BLUE)],
           "The time is an estimate from place and route, not measured on a board. n/f = no Fmax yet.")

    # ---- 3. what a code buys ----
    burst = [float((t - 1) * m + 1) for _, _, m, t in CODES]
    overhead = [100.0 * 2 * t / n for n, _, _, t in CODES]
    figure("rs_codes.svg", "Reed-Solomon codes: protection and cost",
           [("Burst that is always corrected", "bits, (t - 1) * m + 1", NAMES, [("burst", GREEN, burst)], False),
            ("Parity overhead", "% of the code word that is parity", NAMES, [("parity", ORANGE, overhead)], False)],
           [("longest burst of bit errors that is always corrected", GREEN), ("parity symbols as a share of the word", ORANGE)],
           "Computed from the code parameters (n, t, m).")

    # ---- 4. proofs ----
    pf = {r["proof"]: float(r["seconds"]) for r in read("formal_progress.csv") if r["outcome"] == "PROVED"}
    assoc = [pf.get(f"GF(2^{m}) associative", "nf") for m in range(2, 9)]
    others = [("encoder RS(7,3)", pf.get("encoder RS(7,3) outputs only code words", "nf")),
              ("encoder RS(7,5)", pf.get("encoder RS(7,5) outputs only code words", "nf")),
              ("decoder RS(7,3)", next((v for k, v in pf.items() if k.startswith("decoder RS(7,3) 1 wrong")), "nf"))]
    figure("rs_proofs.svg", "Formal proofs with Z3: how long they took",
           [("Associativity of the multiplier", "seconds, log scale", [f"GF(2^{m})" for m in range(2, 9)], [("seconds", BLUE, assoc)], True),
            ("Encoders and a decoder", "seconds, log scale", [c for c, _ in others], [("seconds", ORANGE, [v for _, v in others])], True)],
           [("proof time in seconds (log scale)", BLUE)],
           "The time grows steeply with m and with the size of the circuit. n/f = no answer from Z3 yet (GF(2^8) associativity).")


if __name__ == "__main__":
    main()
