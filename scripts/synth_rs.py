#!/usr/bin/env python3
"""Measure the resources and the speed of the Reed-Solomon encoders and decoders.

Run `sbt "runMain ecc.rs.RsSynthGen"` first, it writes the Verilog to generated/synth_rs.
Needs the same open source tools as scripts/synth.py (yowasp-yosys, yowasp-nextpnr-ice40).

For every code it runs Yosys `synth_ice40` (4-input LUTs, flip-flops), nextpnr-ice40
(maximum clock frequency) and Yosys `synth_xilinx` (LUTs), and writes results/resources_rs.csv.
The decoder and the encoder have registers at all outputs and inside, so a register-to-register
path exists without extra wrappers.

The large codes take a long time (RS(255,239) is megabytes of Verilog). The tools run without a time limit.
The script prints how long it has been running, which row it is on and how many are left, and repeats that every
minute while a tool is running. The CSV is written after every row. If the script stops, run it again: the rows
already in the CSV are not measured again.

The time left cannot be known. The script prints a rough guess for a row, scaled from the previous measured row by the
size of the Verilog file, and says so. The real time can be far from it.
"""
import csv
import json
import re
import subprocess
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import synth  # noqa: E402  (reuses the tool discovery and the measuring functions)

ROOT = synth.ROOT
SRC = ROOT / "generated" / "synth_rs"
OUT = ROOT / "results" / "resources_rs.csv"
FIELDS = ["code", "m", "t", "module", "ice40_lut4", "ice40_ff", "ice40_fmax_mhz", "xc7_lut", "seconds"]

# (m, t): the symbol size, the number of correctable symbols
CODES = [(3, 1), (4, 2), (5, 3), (6, 4), (8, 8)]

# nextpnr needs a pin for every port. The iCE40 HX8K in the CT256 package has 206 usable pins, so the larger codes
# (many wide ports) cannot be placed. Their LUT and flip-flop counts still come from Yosys, only the clock speed is missing.
PINS = 206
LUTS = 7680  # logic cells of the iCE40 HX8K

HEARTBEAT = 60  # seconds between the messages of a running tool
GROWTH = 1.5  # the guess assumes time grows with the file size to this power


def fmt(seconds):
    """1 h 02 min 05 s"""
    seconds = int(round(seconds))
    h, rest = divmod(seconds, 3600)
    m, s = divmod(rest, 60)
    if h:
        return f"{h} h {m:02} min {s:02} s"
    if m:
        return f"{m} min {s:02} s"
    return f"{s} s"


class Progress:
    """What the heartbeat says: time since the script started, the row, and the rows left"""

    def __init__(self, total):
        self.total = total
        self.started = time.time()
        self.finished = 0
        self.row = ""
        self.guess = None  # seconds, for the row that is running

    def elapsed(self):
        return time.time() - self.started

    def status(self):
        return f"{self.row} (row {self.finished + 1} of {self.total}, {self.total - self.finished - 1} after it)"


progress = None


def run(cmd, label):
    """Runs a tool without a time limit and reports every minute that it is still running. Returns (result, seconds)"""
    start = time.time()
    done = threading.Event()

    def heartbeat():
        while not done.wait(HEARTBEAT):
            used = time.time() - start
            text = f"    ... {label} running for {fmt(used)}, script running for {fmt(progress.elapsed())}, {progress.status()}"
            print(text, flush=True)

    beat = threading.Thread(target=heartbeat, daemon=True)
    beat.start()
    try:
        result = subprocess.run(cmd, cwd=synth.WORK, capture_output=True, text=True)
    finally:
        done.set()
    return result, time.time() - start


def yosys(script, label):
    result, seconds = run([synth.YOSYS, "-q", "-p", script], label)
    if result.returncode != 0:
        sys.exit(f"yosys failed for: {script}\n{result.stdout[-1500:]}{result.stderr[-1500:]}")
    return seconds


def ice40(verilog, top):
    """LUT4 and flip-flops from Yosys, and the maximum frequency from nextpnr (None if the design cannot be placed).
    Returns the numbers and the seconds used by Yosys and by nextpnr."""
    yosys_s = yosys(f"read_verilog -sv {verilog}; synth_ice40 -top {top} -json {top}.json; tee -q -o stat_ice40.json stat -json",
                    f"{top} iCE40 synthesis")
    cells = synth.cell_counts("stat_ice40.json")
    luts = cells.get("SB_LUT4", 0)
    ffs = sum(n for c, n in cells.items() if c.startswith("SB_DFF"))
    ports = sum(len(p["bits"]) for p in json.loads((synth.WORK / f"{top}.json").read_text())["modules"][top]["ports"].values())
    if ports > PINS or luts > LUTS:
        return luts, ffs, None, yosys_s, 0.0  # more ports than pins, or more logic than the device has
    result, pnr_s = run([synth.NEXTPNR, "--hx8k", "--package", "ct256", "--json", f"{top}.json", "--freq", "100", "--seed", "1"],
                        f"{top} place and route")
    freqs = re.findall(r"Max frequency for clock\s+'[^']*':\s+([\d.]+) MHz", result.stdout + result.stderr)
    return luts, ffs, (float(freqs[-1]) if freqs else None), yosys_s, pnr_s


def xilinx(verilog, top):
    """Number of LUTs (1 to 6 inputs) for Xilinx 7 series, and the seconds used"""
    seconds = yosys(f"read_verilog -sv {verilog}; synth_xilinx -family xc7 -top {top}; tee -q -o stat_xc7.json stat -json",
                    f"{top} Xilinx synthesis")
    cells = synth.cell_counts("stat_xc7.json")
    return sum(n for c, n in cells.items() if re.fullmatch(r"LUT[1-6]", c)), seconds


def load():
    """The rows measured by an earlier run"""
    if not OUT.exists():
        return []
    with OUT.open(newline="") as f:
        return list(csv.DictReader(f))


def save(rows):
    OUT.parent.mkdir(exist_ok=True)
    with OUT.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=FIELDS)
        w.writeheader()
        w.writerows(rows)


def main():
    global progress
    synth.WORK.mkdir(parents=True, exist_ok=True)
    jobs = [(m, t, kind, prefix) for m, t in CODES for kind, prefix in (("encoder", "RsEncoder"), ("decoder", "RsDecoder"))]
    progress = Progress(len(jobs))
    rows = load()
    done = {(r["code"], r["module"]) for r in rows}
    progress.finished = len(done)
    if done:
        print(f"{len(done)} of {len(jobs)} rows are already in {OUT.name}, they are not measured again", flush=True)
    last = None  # (seconds, size of the Verilog) of the row measured before, for the guess
    for m, t, kind, prefix in jobs:
        n = 2 ** m - 1
        k = n - 2 * t
        code = f"RS({n},{k})"
        if (code, kind) in done:
            continue
        top = f"{prefix}_{n}_{k}"
        verilog = SRC / f"{top}.sv"
        if not verilog.exists():
            sys.exit(f"{verilog} is missing, run: sbt \"runMain ecc.rs.RsSynthGen\"")
        rel = f"../../synth_rs/{top}.sv"  # the tools run in generated/synth/work
        size = verilog.stat().st_size
        progress.row = f"{code} {kind}"
        guess = ""
        if last:
            guess = f", rough guess for this row: {fmt(last[0] * (size / last[1]) ** GROWTH)} (scaled from the last row, can be far off)"
        print(f"[{fmt(progress.elapsed())}] start {progress.row}, row {progress.finished + 1} of {progress.total}, "
              f"Verilog {size / 1024:.0f} KB{guess}", flush=True)
        row_start = time.time()
        luts4, ffs, fmax, yosys_s, pnr_s = ice40(rel, top)
        luts6, xc7_s = xilinx(rel, top)
        seconds = time.time() - row_start
        last = (seconds, size)
        rows.append(dict(code=code, m=m, t=t, module=kind, ice40_lut4=luts4, ice40_ff=ffs,
                         ice40_fmax_mhz="" if fmax is None else round(fmax, 1), xc7_lut=luts6, seconds=round(seconds)))
        save(rows)
        progress.finished += 1
        speed = "n/a" if fmax is None else f"{fmax:.1f} MHz"
        print(f"[{fmt(progress.elapsed())}] done {progress.row}: {luts4} LUT4, {ffs} FF, {speed}, {luts6} LUT (xc7)"
              f"   [iCE40 {fmt(yosys_s)}, place and route {fmt(pnr_s)}, Xilinx {fmt(xc7_s)}, row {fmt(seconds)}]"
              f"   {progress.finished} of {progress.total} rows done", flush=True)
    print(f"\nwritten {OUT}, total time of this run: {fmt(progress.elapsed())}")
    print()
    print("| Code | t | Module | LUT4 | FF | Fmax (MHz) | LUT6 |")
    print("|---|---|---|---|---|---|---|")
    for r in rows:
        fmax = "n/a" if r["ice40_fmax_mhz"] == "" else f"{float(r['ice40_fmax_mhz']):.0f}"
        print(f"| {r['code']} | {r['t']} | {r['module']} | {r['ice40_lut4']} | {r['ice40_ff']} | {fmax} | {r['xc7_lut']} |")


if __name__ == "__main__":
    main()
