#!/usr/bin/env python3
"""Measure the resources and the speed of the Reed-Solomon encoders and decoders.

Run `sbt "runMain ecc.rs.RsSynthGen"` first, it writes the Verilog to generated/synth_rs.
Needs the same open source tools as scripts/synth.py (yowasp-yosys, yowasp-nextpnr-ice40).

For every code it runs Yosys `synth_ice40` (4-input LUTs, flip-flops), nextpnr-ice40
(maximum clock frequency) and Yosys `synth_xilinx` (LUTs), and writes results/resources_rs.csv.
The decoder and the encoder have registers at all outputs and inside, so a register-to-register
path exists without extra wrappers.
"""
import csv
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import synth  # noqa: E402  (reuses the tool discovery and the measuring functions)

ROOT = synth.ROOT
SRC = ROOT / "generated" / "synth_rs"
OUT = ROOT / "results" / "resources_rs.csv"

# (m, t, name): the symbol size, the number of correctable symbols
CODES = [(3, 1), (4, 2), (5, 3), (6, 4), (8, 8)]


def main():
    synth.WORK.mkdir(parents=True, exist_ok=True)
    rows = []
    for m, t in CODES:
        n = 2 ** m - 1
        k = n - 2 * t
        for kind, prefix in (("encoder", "RsEncoder"), ("decoder", "RsDecoder")):
            top = f"{prefix}_{n}_{k}"
            verilog = SRC / f"{top}.sv"
            if not verilog.exists():
                sys.exit(f"{verilog} is missing, run: sbt \"runMain ecc.rs.RsSynthGen\"")
            rel = f"../../synth_rs/{top}.sv"  # the tools run in generated/synth/work
            luts4, ffs, fmax = synth.ice40(rel, top)
            luts6 = synth.xilinx(rel, top)
            rows.append(dict(code=f"RS({n},{k})", m=m, t=t, module=kind,
                             ice40_lut4=luts4, ice40_ff=ffs, ice40_fmax_mhz=round(fmax, 1), xc7_lut=luts6))
            print(f"RS({n:3},{k:3}) t={t} {kind:8}: {luts4:6} LUT4, {ffs:5} FF, {fmax:6.1f} MHz, {luts6:6} LUT (xc7)", flush=True)
    OUT.parent.mkdir(exist_ok=True)
    with OUT.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)
    print("written", OUT)
    print()
    print("| Code | t | Module | LUT4 | FF | Fmax (MHz) | LUT6 |")
    print("|---|---|---|---|---|---|---|")
    for r in rows:
        print(f"| {r['code']} | {r['t']} | {r['module']} | {r['ice40_lut4']} | {r['ice40_ff']} | {r['ice40_fmax_mhz']:.0f} | {r['xc7_lut']} |")


if __name__ == "__main__":
    main()
