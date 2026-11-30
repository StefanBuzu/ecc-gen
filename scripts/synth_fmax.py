#!/usr/bin/env python3
"""Measure the maximum clock frequency (Fmax) of the Reed-Solomon codes with only a few pins.

Run `sbt "runMain ecc.rs.RsShellGen"` first, it writes the Verilog to generated/synth_fmax.

Why this script exists: scripts/synth_rs.py cannot place the codes from RS(31,25) up, because the encoder and decoder have
a whole word on their ports and the chip has fewer pins. The shells (RsEncoderShell, RsDecoderShell) take the word one bit
at a time, so they have 6 pins. The path through the encoder or decoder is the same, so Fmax is a fair measure.
The UART codecs (RsUartCodec) have 4 pins and are the real top of the system on the board.

Every design is placed on:
  - iCE40 HX8K (the chip on the MAX1000 board is a different family, the Intel MAX 10, so this is NOT the board's Fmax),
  - ECP5 LFE5U-85F, only when the design does not fit the HX8K (7680 LUT4). This is a larger chip of a different family,
    a stand-in, and it is written to the CSV with its own chip name.
Xilinx Artix-7 / Zynq (Nexys A7, Basys 3, PYNQ-Z2, used by the other groups) needs Vivado, which is not installed here.
Their LUT counts are in results/resources_rs.csv (Yosys synth_xilinx, slow for the big codes), a clock frequency needs Vivado.

The tools run without a time limit and print every minute that they are still running. The CSV is written after every
row; the rows already in it are not measured again.
"""
import csv
import json
import re
import shutil
import sys
import sysconfig
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import synth  # noqa: E402
import synth_rs  # noqa: E402

ROOT = synth.ROOT
SRC = ROOT / "generated" / "synth_fmax"
OUT = ROOT / "results" / "fmax.csv"
FIELDS = ["design", "chip", "lut4", "ff", "fmax_mhz", "seconds", "note"]
HX8K_LUTS = 7680
FREQ_TARGET = "100"  # the target given to nextpnr, MHz (the result is the real maximum, not this)


def find(name):
    for candidate in (name, "yowasp-" + name):
        found = shutil.which(candidate)
        if found:
            return found
        exe = Path(sysconfig.get_path("scripts")) / (candidate + (".exe" if sys.platform == "win32" else ""))
        if exe.exists():
            return str(exe)
    return None


NEXTPNR_ECP5 = find("nextpnr-ecp5")

# the designs: the top module, the Verilog file has the same name
DESIGNS = (
    [f"RsEncoderShell_{n}_{k}" for n, k in ((7, 5), (15, 11), (31, 25), (63, 55), (255, 239))]
    + [f"RsDecoderShell_{n}_{k}" for n, k in ((7, 5), (15, 11), (31, 25), (63, 55), (255, 239))]
    + [f"RsUartCodec_{n}_{k}" for n, k in ((7, 5), (15, 11), (31, 25))]
)


def frequency(result):
    freqs = re.findall(r"Max frequency for clock\s+'[^']*':\s+([\d.]+) MHz", result.stdout + result.stderr)
    return float(freqs[-1]) if freqs else None


def measure(top):
    """Returns the rows for one design: the HX8K row, and the ECP5 row when it does not fit the HX8K"""
    rel = f"../../synth_fmax/{top}.sv"  # the tools run in generated/synth/work
    rows = []
    start = time.time()
    synth_rs.yosys(f"read_verilog -sv {rel}; synth_ice40 -top {top} -json {top}.json; tee -q -o stat_{top}_ice40.json stat -json",
                   f"{top} iCE40 synthesis")
    cells = synth.cell_counts(f"stat_{top}_ice40.json")
    luts = cells.get("SB_LUT4", 0)
    ffs = sum(n for c, n in cells.items() if c.startswith("SB_DFF"))
    ports = sum(len(p["bits"]) for p in json.loads((synth.WORK / f"{top}.json").read_text())["modules"][top]["ports"].values())
    if luts <= HX8K_LUTS:
        result, _ = synth_rs.run([synth.NEXTPNR, "--hx8k", "--package", "ct256", "--json", f"{top}.json", "--freq", FREQ_TARGET,
                                  "--seed", "1"], f"{top} iCE40 place and route")
        fmax = frequency(result)
        note = f"{ports} pins" + ("" if fmax else "; nextpnr gave no frequency, see its output")
        rows.append(dict(design=top, chip="iCE40 HX8K", lut4=luts, ff=ffs, fmax_mhz="" if fmax is None else round(fmax, 1),
                         seconds=round(time.time() - start), note=note))
    else:
        rows.append(dict(design=top, chip="iCE40 HX8K", lut4=luts, ff=ffs, fmax_mhz="", 
                         seconds=round(time.time() - start), note=f"does not fit: {luts} LUT4 > {HX8K_LUTS}"))
        if NEXTPNR_ECP5:
            t0 = time.time()
            synth_rs.yosys(f"read_verilog -sv {rel}; synth_ecp5 -top {top} -json {top}_ecp5.json; tee -q -o stat_{top}_ecp5.json stat -json",
                           f"{top} ECP5 synthesis")
            e_cells = synth.cell_counts(f"stat_{top}_ecp5.json")
            e_luts = sum(n for c, n in e_cells.items() if c.startswith("LUT4") or c == "TRELLIS_COMB")
            e_ffs = sum(n for c, n in e_cells.items() if c == "TRELLIS_FF")
            result, _ = synth_rs.run([NEXTPNR_ECP5, "--85k", "--package", "CABGA381", "--json", f"{top}_ecp5.json",
                                      "--freq", FREQ_TARGET, "--seed", "1"], f"{top} ECP5 place and route")
            fmax = frequency(result)
            rows.append(dict(design=top, chip="ECP5 LFE5U-85F (stand-in, not a board we have)", lut4=e_luts, ff=e_ffs,
                             fmax_mhz="" if fmax is None else round(fmax, 1), 
                             seconds=round(time.time() - t0), note=f"{ports} pins"))
    return rows


def main():
    global OUT
    import argparse
    parser = argparse.ArgumentParser(description="Fmax of the Reed-Solomon shells and UART codecs")
    parser.add_argument("--only", help="comma separated parts of design names, for example 7_5,15_11,31_25,63_55 (default: all)")
    parser.add_argument("--out", help="CSV file to write (default results/fmax.csv). Use another file for a second run in parallel")
    args = parser.parse_args()
    if args.out:
        OUT = Path(args.out)
    designs = [d for d in DESIGNS if not args.only or any(part in d for part in args.only.split(","))]
    synth.WORK.mkdir(parents=True, exist_ok=True)
    rows = []
    if OUT.exists():
        with OUT.open(newline="") as f:
            rows = list(csv.DictReader(f))
    done = {r["design"] for r in rows}
    jobs = [d for d in designs if d not in done]
    synth_rs.progress = synth_rs.Progress(len(designs))
    synth_rs.progress.finished = len(done)
    if done:
        print(f"{len(done)} designs are already in {OUT.name}, they are not measured again", flush=True)
    if NEXTPNR_ECP5 is None:
        print("yowasp-nextpnr-ecp5 is not installed: designs that do not fit the HX8K get no frequency", flush=True)
    for top in jobs:
        verilog = SRC / f"{top}.sv"
        if not verilog.exists():
            sys.exit(f'{verilog} is missing, run: sbt "runMain ecc.rs.RsShellGen"')
        synth_rs.progress.row = top
        print(f"[{synth_rs.fmt(synth_rs.progress.elapsed())}] start {top}, Verilog {verilog.stat().st_size / 1024:.0f} KB, "
              f"design {synth_rs.progress.finished + 1} of {len(designs)}", flush=True)
        new = measure(top)
        rows.extend(new)
        OUT.parent.mkdir(exist_ok=True)
        with OUT.open("w", newline="") as f:
            w = csv.DictWriter(f, fieldnames=FIELDS)
            w.writeheader()
            w.writerows(rows)
        synth_rs.progress.finished += 1
        for r in new:
            speed = "n/a" if r["fmax_mhz"] == "" else f"{r['fmax_mhz']} MHz"
            print(f"[{synth_rs.fmt(synth_rs.progress.elapsed())}] done {top} on {r['chip']}: {r['lut4']} LUT4, {r['ff']} FF, "
                  f"{speed}  ({r['note']})", flush=True)
    print(f"\nwritten {OUT}")


if __name__ == "__main__":
    main()
