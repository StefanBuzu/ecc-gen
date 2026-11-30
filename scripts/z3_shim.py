#!/usr/bin/env python3
"""A logging wrapper around z3, put in front of it on the PATH so that chiseltest starts it instead of z3.

chiseltest talks to `z3 -in` through a pipe and sees nothing while Z3 works. This wrapper passes everything through unchanged
and writes down what happens, with times, in $Z3_SHIM_LOG (default /tmp/z3logs). For every Z3 process there are four files:

  <tag>.events.log   every check-sat that was sent, every answer, a heartbeat every 10 s, and how z3 ended (exit code or signal)
  <tag>.query.smt2   a copy of everything that was sent to z3, so the exact problem can be run again by hand
  <tag>.z3stderr.log what z3 itself says while it works (verbose level $Z3_SHIM_VERBOSE, default 5), and when it dies
  LIVE_<tag>.txt     the current state in a few lines, overwritten every 10 s: `cat LIVE_*.txt` shows all running Z3 processes

The tag is the time the process started and the process number. The wrapper picks a label for the proof from the names in the problem
(GfAxiom_.., EncoderOutputIsCodeword_.., DecoderCorrectsErrors_..).
"""
import datetime
import os
import re
import subprocess
import sys
import threading
import time

REAL = os.environ.get("Z3_REAL", "/opt/z3-real/bin/z3")
LOG = os.environ.get("Z3_SHIM_LOG", "/tmp/z3logs")
VERBOSE = os.environ.get("Z3_SHIM_VERBOSE", "5")
HEARTBEAT = 10

os.makedirs(LOG, exist_ok=True)
t0 = time.time()
tag = f"{datetime.datetime.now():%H%M%S}_{os.getpid()}"
events = open(f"{LOG}/{tag}.events.log", "w", buffering=1)
query = open(f"{LOG}/{tag}.query.smt2", "w", buffering=1)
zerr = open(f"{LOG}/{tag}.z3stderr.log", "w", buffering=1)
live_file = f"{LOG}/LIVE_{tag}.txt"
lock = threading.Lock()
state = {"label": "?", "lines": 0, "checks": 0, "answers": 0, "pending_since": None, "last_answer": None, "finished": None}
LABEL = re.compile(r"(GfAxiom_\w+|EncoderOutputIsCodeword_\w+|DecoderCorrectsErrors_\w+)")


def ev(msg):
    events.write(f"[+{time.time() - t0:9.1f}s] {msg}\n")


args = [a for a in sys.argv[1:] if not a.startswith("-v")]
z3 = subprocess.Popen([REAL, *args, f"-v:{VERBOSE}"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0)
ev(f"started {REAL} {' '.join(args)} -v:{VERBOSE}, pid {z3.pid}, started by pid {os.getppid()}")


def cpu_and_rss():
    try:
        with open(f"/proc/{z3.pid}/stat") as f:
            fields = f.read().rsplit(")", 1)[1].split()
        cpu = (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")
        rss = 0
        with open(f"/proc/{z3.pid}/status") as f:
            for line in f:
                if line.startswith("VmRSS:"):
                    rss = int(line.split()[1]) // 1024
        return cpu, rss
    except Exception:
        return None, None


def describe():
    cpu, rss = cpu_and_rss()
    with lock:
        waiting = f"waiting {time.time() - state['pending_since']:.0f} s for the answer to check-sat #{state['checks']}" \
            if state["pending_since"] else "no check-sat is waiting"
        text = (f"{state['label']} | running {time.time() - t0:.0f} s | {waiting} | answers so far {state['answers']} "
                f"| z3 CPU {cpu if cpu is None else round(cpu)} s, memory {rss} MB | {state['lines']} lines sent")
    return text


def heartbeat():
    while state["finished"] is None:
        text = describe()
        ev("heartbeat: " + text)
        with open(live_file, "w") as f:
            f.write(f"{datetime.datetime.now():%H:%M:%S}  pid {z3.pid}  {text}\n")
        time.sleep(HEARTBEAT)


def from_chiseltest():
    try:
        for raw in iter(sys.stdin.buffer.readline, b""):
            z3.stdin.write(raw)
            line = raw.decode("utf-8", "replace")
            query.write(line)
            with lock:
                state["lines"] += 1
                if state["label"] == "?" and state["lines"] < 3000:
                    m = LABEL.search(line)
                    if m:
                        state["label"] = m.group(1)
                if line.startswith("(check-sat"):
                    state["checks"] += 1
                    state["pending_since"] = time.time()
                    ev(f"-> {line.strip()[:100]}   (check-sat #{state['checks']}, {state['lines']} lines sent so far)")
                elif line.startswith(("(push", "(pop", "(exit", "(reset")):
                    ev(f"-> {line.strip()[:100]}")
    except Exception as e:
        ev(f"error while reading chiseltest: {e!r}")
    finally:
        ev("chiseltest closed its end of the pipe")
        try:
            z3.stdin.close()
        except Exception:
            pass


def from_z3():
    for raw in iter(z3.stdout.readline, b""):
        sys.stdout.buffer.write(raw)
        sys.stdout.buffer.flush()
        line = raw.decode("utf-8", "replace").strip()
        with lock:
            if line in ("sat", "unsat", "unknown", "timeout"):
                waited = time.time() - state["pending_since"] if state["pending_since"] else 0
                state["answers"] += 1
                state["last_answer"] = line
                state["pending_since"] = None
                ev(f"<- {line}   (answer #{state['answers']}, it took {waited:.1f} s)")
            else:
                ev(f"<- {line[:160]}")


def from_z3_stderr():
    for raw in iter(z3.stderr.readline, b""):
        zerr.write(raw.decode("utf-8", "replace"))


threads = [threading.Thread(target=f, daemon=True) for f in (heartbeat, from_chiseltest, from_z3, from_z3_stderr)]
for t in threads:
    t.start()
code = z3.wait()
for t in threads[1:]:
    t.join(timeout=5)
with lock:
    state["finished"] = code
how = f"exit code {code}" if code >= 0 else f"killed by signal {-code}"
if code == -9:
    how += " (SIGKILL: the system killed it, usually because it ran out of memory, or somebody stopped it)"
ev(f"z3 FINISHED: {how}, after {time.time() - t0:.1f} s, {state['checks']} check-sat sent, {state['answers']} answered")
with open(live_file, "w") as f:
    f.write(f"{datetime.datetime.now():%H:%M:%S}  FINISHED  {state['label']}  {how}  after {time.time() - t0:.0f} s, "
            f"{state['checks']} check-sat sent, {state['answers']} answered\n")
sys.exit(code if code >= 0 else 1)
