#!/usr/bin/env python3
"""Shows the generated Reed-Solomon hardware as a circuit you can simulate in the browser (DigitalJS).

    sbt "runMain ecc.rs.RsGen 3 1"           # writes generated/rs/RsEncoder_7_5.sv and RsDecoder_7_5.sv
    python scripts/digitaljs/build.py --serve  # builds generated/digitaljs and serves it on http://127.0.0.1:8765

Needs Node.js (with npm), and Yosys on the PATH or the pip package yowasp-yosys (the same as scripts/synth.py).
The first run installs DigitalJS with `npm install` into scripts/digitaljs/node_modules.

Options:
  --serve          start a web server for generated/digitaljs and print the addresses (stop it with Ctrl+C)
  --selftest       run the examples in a headless Chrome and check the circuit outputs (needs Chrome or Edge)
  --plain FILE.sv  also build a plain viewer (circuit and ports, no buttons) for any generated Verilog file
  --port N         port of the web server, default 8765

The pages with buttons are for RS(7,5), the smallest code (symbols of 3 bits, 5 data symbols). Bigger codes work as a
plain viewer, but with tens of thousands of elements (RS(255,239)) the browser needs very long to draw them.
The example words below are computed here, and --selftest checks that the circuit gives the same code words.
"""
import argparse
import concurrent.futures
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


# ---- the code RS(7,5): GF(2^3), x^3 + x + 1, first root alpha^1, parity first and then the data (as RsEncoder) ----
M, N, T, FIRST_ROOT, POLY = 3, 7, 1, 1, 0b1011


def field():
    exp, log, x = [0] * (2 * N), [0] * (N + 1), 1
    for i in range(N):
        exp[i], log[x] = x, i
        x <<= 1
        if x >> M:
            x ^= POLY
    for i in range(N, 2 * N):
        exp[i] = exp[i - N]
    return exp, log


EXP, LOG = field()


def mul(a, b):
    return 0 if a == 0 or b == 0 else EXP[LOG[a] + LOG[b]]


def generator():
    g = [1]  # lowest coefficient first, product of (x + alpha^j) for the 2t roots
    for j in range(FIRST_ROOT, FIRST_ROOT + 2 * T):
        r = [0] * (len(g) + 1)
        for i, c in enumerate(g):
            r[i + 1] ^= c
            r[i] ^= mul(c, EXP[j])
        g = r
    return g


def encode(data):
    p, g = 2 * T, generator()
    rem = [0] * p + list(data)  # x^(2t) * d(x), then the remainder after division by g(x)
    for i in range(len(rem) - 1, p - 1, -1):
        c = rem[i]
        if c:
            for j in range(p + 1):
                rem[i - p + j] ^= mul(c, g[j])
    return rem[:p] + list(data)


def syndromes(word):
    out = []
    for j in range(FIRST_ROOT, FIRST_ROOT + 2 * T):
        s = 0
        for i, c in enumerate(word):
            s ^= mul(c, EXP[(j * i) % N])
        out.append(s)
    return out


def presets():
    data, data2 = [1, 2, 3, 4, 5], [7, 0, 6, 1, 2]
    cw, cw2 = encode(data), encode(data2)
    assert syndromes(cw) == [0, 0] and syndromes(cw2) == [0, 0], "the example code words are not code words"
    one = list(cw)
    one[4] ^= 5  # one wrong symbol, the decoder can fix it
    two = list(cw)
    two[1] ^= 3  # two wrong symbols, more than RS(7,5) can fix
    two[5] ^= 6
    return {"data": data, "codeword": cw, "oneError": {"received": one, "errorPos": 4}, "twoErrors": {"received": two},
            "data2": data2, "codeword2": cw2}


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


def install_library(node):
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


def write_page(name, title, kind, json_name):
    page = (HERE / "viewer.html").read_text(encoding="utf-8")
    for key, value in (("{{TITLE}}", title), ("{{KIND}}", kind), ("{{JSON}}", json_name)):
        page = page.replace(key, html.escape(value) if key == "{{TITLE}}" else value)
    (OUT / name).write_text(page, encoding="utf-8")


def build(plain):
    node = shutil.which("node") or sys.exit("node not found, install Node.js")
    yosys = find_tool("yosys", "yowasp-yosys")
    OUT.mkdir(parents=True, exist_ok=True)
    install_library(node)
    shutil.copy(HERE / "rs75.js", OUT / "rs75.js")
    (OUT / "rs75_data.js").write_text("const PRESETS = " + json.dumps(presets()) + ";\n", encoding="utf-8")
    for kind, module, title in (("enc", "RsEncoder_7_5", "RS(7,5) encoder: data in, code word out (generated hardware in DigitalJS)"),
                                ("dec", "RsDecoder_7_5", "RS(7,5) decoder: damaged word in, data out (generated hardware in DigitalJS)")):
        verilog = VERILOG / f"{module}.sv"
        if not verilog.exists():
            sys.exit(f'{verilog} is missing, run: sbt "runMain ecc.rs.RsGen 3 1"')
        convert(node, yosys, verilog, OUT / f"{kind}75.json")
        write_page(f"{kind}75.html", title, kind, f"{kind}75.json")
    # the plain viewers are independent of each other, so they are converted in parallel
    def one(file):
        verilog = Path(file)
        convert(node, yosys, verilog, OUT / f"{verilog.stem}.json")
        write_page(f"{verilog.stem}.html", f"{verilog.stem} (generated hardware in DigitalJS)", "plain", f"{verilog.stem}.json")
        return verilog.stem
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, len(plain))) as pool:
        for stem in pool.map(one, plain):
            print(f"plain viewer: {stem}.html")


# ---- web server and self-test ----
class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


def server(port):
    handler = functools.partial(Quiet, directory=str(OUT))
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", port), handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


def selftest():
    chrome = find_chrome()
    srv = server(0)
    port = srv.server_address[1]
    failed = False
    for kind in ("enc", "dec"):
        with tempfile.TemporaryDirectory() as profile:
            run = subprocess.run([chrome, "--headless=new", "--disable-gpu", f"--user-data-dir={profile}",
                                  "--virtual-time-budget=180000", "--dump-dom", f"http://127.0.0.1:{port}/{kind}75.html?selftest=1"],
                                 capture_output=True, timeout=600)
        found = re.search(r'<pre id="selftest">(.*?)</pre>', run.stdout.decode("utf-8", "ignore"), re.S)
        if not found:
            print(f"{kind}75: no result from the browser")
            failed = True
            continue
        for name, r in json.loads(html.unescape(found.group(1))).items():
            if name == "error":
                print(f"{kind}75: error: {r}")
                failed = True
            elif r["ok"] is None:
                print(f"{name}: no check, more wrong symbols than the code can fix. The circuit gave {r['got']['data']}")
            else:
                print(f"{name}: {'ok' if r['ok'] else 'FAILED'}  {r['got']}")
                failed = failed or not r["ok"]
    srv.shutdown()
    print("self-test failed" if failed else "self-test passed")
    return 1 if failed else 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--serve", action="store_true")
    ap.add_argument("--selftest", action="store_true")
    ap.add_argument("--plain", action="append", default=[], metavar="FILE.sv")
    ap.add_argument("--port", type=int, default=8765)
    args = ap.parse_args()
    build(args.plain)
    if args.selftest:
        sys.exit(selftest())
    if args.serve:
        server(args.port)
        base = f"http://127.0.0.1:{args.port}"
        print(f"\nopen {base}/enc75.html and {base}/dec75.html  (Ctrl+C stops the server)")
        try:
            threading.Event().wait()
        except KeyboardInterrupt:
            pass
    else:
        print(f"built {OUT}, start the server with --serve")


if __name__ == "__main__":
    main()
