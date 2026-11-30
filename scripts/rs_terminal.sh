#!/usr/bin/env bash
# Starts the Reed-Solomon terminal session (ecc.rs.RsTerminal) outside of sbt, so that the keyboard works.
# The first run compiles the project and saves the classpath, it is recompiled when a Scala file changed.
#   scripts/rs_terminal.sh --code 5,3 --verilator     # RS(31,25) simulated with Verilator (needs Verilator, see the README)
#   scripts/rs_terminal.sh --code 4,2                 # RS(15,11) with the default simulator
set -e
cd "$(dirname "$0")/.."
CP_FILE=target/rs_terminal.classpath
if [ ! -s "$CP_FILE" ] || [ -n "$(find src -name "*.scala" -newer "$CP_FILE" | head -1)" ]; then
  echo "compiling ..." >&2
  sbt -batch "Test/compile" "export Test/fullClasspath" | tail -1 > "$CP_FILE"
fi
exec java -cp "$(cat "$CP_FILE")" ecc.rs.RsTerminal "$@"
