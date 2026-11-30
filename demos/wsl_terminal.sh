#!/usr/bin/env bash
# Runs the Reed-Solomon terminal session inside WSL with Verilator. Called by 3_terminal_rs255_wsl.bat.
# The repository is copied to ~/ecc-gen-demo first, so that the Linux build does not touch the target/ folder of the Windows build.
set -e
SRC="$(cd "$(dirname "$0")/.." && pwd)"
DST="$HOME/ecc-gen-demo"
mkdir -p "$DST"
if command -v rsync >/dev/null; then
  rsync -a --delete --exclude .git --exclude target --exclude project/target --exclude generated --exclude node_modules --exclude test_run_dir "$SRC/" "$DST/"
else
  (cd "$SRC" && tar --exclude=.git --exclude=target --exclude=generated --exclude=node_modules --exclude=test_run_dir -cf - .) | (cd "$DST" && tar -xf -)
fi
cd "$DST"
mkdir -p target
exec scripts/rs_terminal.sh "$@"
