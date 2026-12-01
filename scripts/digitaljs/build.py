#!/usr/bin/env python3
"""Shows the generated Reed-Solomon hardware as circuits you can simulate in the browser (DigitalJS).

    sbt "runMain ecc.rs.RsGen 3 1"             # writes generated/rs/RsEncoder_7_5.sv and RsDecoder_7_5.sv
    python scripts/digitaljs/build.py --serve   # builds generated/digitaljs and serves it on http://127.0.0.1:8765

Needs Node.js (with npm), and Yosys on the PATH or the pip package yowasp-yosys (the same as scripts/synth.py).
The first run installs DigitalJS with `npm install` into scripts/digitaljs/node_modules.

Options:
  --code M,T       a code to build, as symbol size m and correctable symbols t: 3,1 is RS(7,5), 4,2 is RS(15,11),
                   5,3 is RS(31,25), 8,8 is RS(255,239). Can be repeated, default is 3,1. The Verilog of every code
                   must be in generated/rs (sbt "runMain ecc.rs.RsGen M T")
  --serve          start a web server for generated/digitaljs and print the addresses (stop it with Ctrl+C)
  --selftest       run the examples in a headless Chrome and check the circuit outputs (needs Chrome or Edge)
  --plain FILE.sv  also build a plain viewer (circuit and ports, no buttons) for any generated Verilog file
  --port N         port of the web server, default 8765

Every code gets two pages, enc_N_K.html and dec_N_K.html, with an input bar, example words (a clean word and words with
wrong symbols) and a result box. The example words are computed here, and --selftest checks that the circuit gives the same
code words. Tens of thousands of elements (RS(255,239)) convert quickly, but a browser needs very long to draw them.
"""
import argparse
import concurrent.futures
import csv
import functools
import html
import http.server
import json
import os
import re
import shutil
import subprocess
import sys
import sysconfig
import tempfile
import threading
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
VERILOG = ROOT / "generated" / "rs"
OUT = ROOT / "generated" / "digitaljs"

# primitive polynomials, the same as GaloisField.primitivePolynomials
PRIMITIVE = {2: 0x7, 3: 0xB, 4: 0x13, 5: 0x25, 6: 0x43, 7: 0x89, 8: 0x11D}


class Code:
    """RS(n,k) over GF(2^m), first root alpha^1, parity first and then the data (as RsEncoder)"""

    def __init__(self, m, t, first_root=1):
        self.m, self.t, self.first_root = m, t, first_root
        self.n, self.size = 2 ** m - 1, 2 ** m
        self.k = self.n - 2 * t
        self.exp, self.log = [0] * (2 * self.n), [0] * self.size
        x = 1
        for i in range(self.n):
            self.exp[i], self.log[x] = x, i
            x <<= 1
            if x >> m:
                x ^= PRIMITIVE[m]
        for i in range(self.n, 2 * self.n):
            self.exp[i] = self.exp[i - self.n]
        self.generator = self._generator()

    def mul(self, a, b):
        return 0 if a == 0 or b == 0 else self.exp[self.log[a] + self.log[b]]

    def _generator(self):
        g = [1]  # lowest coefficient first, product of (x + alpha^j) for the 2t roots
        for j in range(self.first_root, self.first_root + 2 * self.t):
            r = [0] * (len(g) + 1)
            for i, c in enumerate(g):
                r[i + 1] ^= c
                r[i] ^= self.mul(c, self.exp[j])
            g = r
        return g

    def encode(self, data):
        p = 2 * self.t
        rem = [0] * p + list(data)  # x^(2t) * d(x), then the remainder after division by g(x)
        for i in range(len(rem) - 1, p - 1, -1):
            c = rem[i]
            if c:
                for j in range(p + 1):
                    rem[i - p + j] ^= self.mul(c, self.generator[j])
        return rem[:p] + list(data)

    def syndromes(self, word):
        out = []
        for j in range(self.first_root, self.first_root + 2 * self.t):
            s = 0
            for i, c in enumerate(word):
                s ^= self.mul(c, self.exp[(j * i) % self.n])
            out.append(s)
        return out

    def damaged(self, word, count):
        """count wrong symbols, spread over the word, with values that are not zero"""
        positions = [(len(word) * (j + 1)) // (count + 1) for j in range(count)]
        assert len(set(positions)) == count
        out = list(word)
        for j, p in enumerate(positions):
            out[p] ^= (j * 5 + 3) % (self.size - 1) + 1
        return {"received": out, "positions": positions}

    def pack(self, data):
        """bytes -> symbols of m bits, bits from the high end, the last symbol is padded with zero bits"""
        bits = [(b >> i) & 1 for b in data for i in range(7, -1, -1)]
        bits += [0] * (-len(bits) % self.m)
        return [int("".join(map(str, bits[i:i + self.m])), 2) for i in range(0, len(bits), self.m)]

    def presets(self):
        data = [(7 * i + 3) % self.size for i in range(self.k)]
        data2 = [(13 * i + i * i + 5) % self.size for i in range(self.k)]
        cw, cw2 = self.encode(data), self.encode(data2)
        zero = [0] * (2 * self.t)
        assert self.syndromes(cw) == zero and self.syndromes(cw2) == zero, "the example code words are not code words"
        out = {"m": self.m, "t": self.t, "n": self.n, "k": self.k, "data": data, "codeword": cw, "data2": data2, "codeword2": cw2,
               "oneError": self.damaged(cw, 1), "tooMany": self.damaged(cw, self.t + 1)}
        out["tErrors"] = self.damaged(cw, self.t) if self.t > 1 else None

        # a text, as bytes, in a shortened word: only the parity and the data symbols that are used are sent.
        # The text is the longest start of "agile hardware design" that fits into the data symbols of the code.
        text = "agile hardware design"[: self.k * self.m // 8]
        text_bytes = list(text.encode())
        data_symbols = self.pack(text_bytes)
        sent = self.encode(data_symbols + [0] * (self.k - len(data_symbols)))[: 2 * self.t + len(data_symbols)]
        out.update({"text": text, "textBytes": text_bytes, "textSent": sent,
                    "textOne": self.damaged(sent, 1), "textT": self.damaged(sent, self.t) if self.t > 1 else None,
                    "textMany": self.damaged(sent, self.t + 1)})

        out["synth"] = synthesis_numbers(f"RS({self.n},{self.k})")

        # the field, for the small software encoder of the decoder page
        out.update({"exp": self.exp, "log": self.log, "generator": self.generator})
        return out


def synthesis_numbers(code_name):
    """LUT4, flip-flops, Fmax and LUT6 of the encoder and the decoder from results/resources_rs.csv (scripts/synth_rs.py), or None"""
    csv_file = ROOT / "results" / "resources_rs.csv"
    if not csv_file.exists():
        return None
    found = {}
    with csv_file.open(newline="") as f:
        for row in csv.DictReader(f):
            if row["code"] == code_name:
                found[row["module"]] = {"lut4": int(row["ice40_lut4"]), "ff": int(row["ice40_ff"]), "lut6": int(row["xc7_lut"]),
                                        "fmax": float(row["ice40_fmax_mhz"]) if row["ice40_fmax_mhz"] else None}
    return found or None


# ---- tools ----
def find_tool(*names):
    for name in names:
        found = shutil.which(name)
        if found:
            return found
        exe = Path(sysconfig.get_path("scripts")) / (name + (".exe" if sys.platform == "win32" else ""))
        if exe.exists():
            return str(exe)
    sys.exit(f"{' or '.join(names)} not found, install it with: pip install yowasp-yosys")


def find_chrome():
    for name in ("chrome", "google-chrome", "chromium", "chromium-browser", "msedge"):
        found = shutil.which(name)
        if found:
            return found
    for path in (r"C:\Program Files\Google\Chrome\Application\chrome.exe",
                 r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
                 r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
                 "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"):
        if Path(path).exists():
            return path
    sys.exit("Chrome or Edge not found, so --selftest cannot run")


def install_library():
    if not (HERE / "node_modules" / "digitaljs").exists():
        npm = shutil.which("npm") or sys.exit("npm not found, install Node.js")
        print("installing DigitalJS (npm install) ...", flush=True)
        subprocess.run([npm, "install", "--no-audit", "--no-fund"], cwd=HERE, check=True)
    lib = OUT / "lib"
    lib.mkdir(parents=True, exist_ok=True)
    for f in (HERE / "node_modules" / "digitaljs" / "dist").glob("*.js"):
        shutil.copy(f, lib / f.name)


def convert(node, yosys, verilog, target):
    env = {**os.environ, "YOSYS": yosys}
    run = subprocess.run([node, str(HERE / "convert.cjs"), str(verilog), str(target)], env=env, capture_output=True, text=True)
    print(run.stdout.strip(), flush=True)
    if run.returncode != 0:
        sys.exit(run.stderr.strip() or "the conversion failed")


def write_page(name, title, kind, json_name, data_name=""):
    page = (HERE / "viewer.html").read_text(encoding="utf-8")
    for key, value in (("{{TITLE}}", html.escape(title)), ("{{KIND}}", kind), ("{{JSON}}", json_name), ("{{DATA}}", data_name)):
        page = page.replace(key, value)
    (OUT / name).write_text(page, encoding="utf-8")


def build(codes, plain):
    node = shutil.which("node") or sys.exit("node not found, install Node.js")
    yosys = find_tool("yosys", "yowasp-yosys")
    OUT.mkdir(parents=True, exist_ok=True)
    install_library()
    shutil.copy(HERE / "rs.js", OUT / "rs.js")
    shutil.copy(HERE / "info.js", OUT / "info.js")
    shutil.copy(HERE / "zoom.js", OUT / "zoom.js")
    jobs = []  # (verilog, json, page, title, kind, data file)
    for m, t in codes:
        code = Code(m, t)
        name = f"{code.n}_{code.k}"
        (OUT / f"rs_{name}_data.js").write_text("const PRESETS = " + json.dumps(code.presets()) + ";\n", encoding="utf-8")
        for kind, module, what in (("enc", "RsEncoder", "encoder: data in, code word out"), ("dec", "RsDecoder", "decoder: damaged word in, data out")):
            verilog = VERILOG / f"{module}_{name}.sv"
            if not verilog.exists():
                sys.exit(f'{verilog} is missing, run: sbt "runMain ecc.rs.RsGen {m} {t}"')
            jobs.append((verilog, f"{kind}_{name}.json", f"{kind}_{name}.html", f"RS({code.n},{code.k}) {what} (generated hardware in DigitalJS)",
                         kind, f"rs_{name}_data.js"))
    for file in plain:
        verilog = Path(file)
        jobs.append((verilog, f"{verilog.stem}.json", f"{verilog.stem}.html", f"{verilog.stem} (generated hardware in DigitalJS)", "plain", ""))

    # the circuits are independent of each other, so they are converted in parallel
    def one(job):
        verilog, json_name, page, title, kind, data = job
        target = OUT / json_name
        # a circuit that was converted after its Verilog (and this script) changed is not converted again
        fresh = target.exists() and target.stat().st_mtime >= max(verilog.stat().st_mtime, (HERE / "convert.cjs").stat().st_mtime)
        if fresh:
            print(f"up to date: {json_name}", flush=True)
        else:
            convert(node, yosys, verilog, target)
        write_page(page, title, kind, json_name, data)
        return page

    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, len(jobs))) as pool:
        for page in pool.map(one, jobs):
            print(f"page: {page}")


# ---- web server and self-test ----
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


def server(port):
    handler = functools.partial(Quiet, directory=str(OUT))
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", port), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


def selftest(codes):
    chrome = find_chrome()
    srv = server(0)
    port = srv.server_address[1]
    failed = False
    for m, t in codes:
        code = Code(m, t)
        for kind in ("enc", "dec"):
            page = f"{kind}_{code.n}_{code.k}.html"
            with tempfile.TemporaryDirectory() as profile:
                run = subprocess.run([chrome, "--headless=new", "--disable-gpu", f"--user-data-dir={profile}",
                                      "--virtual-time-budget=600000", "--dump-dom", f"http://127.0.0.1:{port}/{page}?selftest=1"],
                                     capture_output=True, timeout=1800)
            found = re.search(r'<pre id="selftest">(.*?)</pre>', run.stdout.decode("utf-8", "ignore"), re.S)
            if not found:
                print(f"{page}: no result from the browser")
                failed = True
                continue
            for name, r in json.loads(html.unescape(found.group(1))).items():
                if name == "error":
                    print(f"{page}: error: {r}")
                    failed = True
                elif r["ok"] is None:
                    print(f"{page} {name}: not checked, more wrong symbols than the code can fix. Cycles: {r['got']['cycles']}")
                else:
                    detail = r["got"] if kind == "dec" else r["got"]
                    print(f"{page} {name}: {'ok' if r['ok'] else 'FAILED'}  {detail}")
                    failed = failed or not r["ok"]
    srv.shutdown()
    print("self-test failed" if failed else "self-test passed")
    return 1 if failed else 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--code", action="append", default=[], metavar="M,T")
    ap.add_argument("--serve", action="store_true")
    ap.add_argument("--selftest", action="store_true")
    ap.add_argument("--plain", action="append", default=[], metavar="FILE.sv")
    ap.add_argument("--port", type=int, default=8765)
    args = ap.parse_args()
    codes = [tuple(int(x) for x in c.split(",")) for c in args.code] or [(3, 1)]
    build(codes, args.plain)
    if args.selftest:
        sys.exit(selftest(codes))
    if args.serve:
        server(args.port)
        base = f"http://127.0.0.1:{args.port}"
        print("\nopen:")
        for m, t in codes:
            code = Code(m, t)
            print(f"  {base}/enc_{code.n}_{code.k}.html and dec_{code.n}_{code.k}.html")
        print("(Ctrl+C stops the server)")
        try:
            threading.Event().wait()
        except KeyboardInterrupt:
            pass
    else:
        print(f"built {OUT}, start the server with --serve")


if __name__ == "__main__":
    main()
