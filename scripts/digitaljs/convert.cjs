// Converts one Verilog / SystemVerilog file to the JSON format of DigitalJS.
//
//   YOSYS=/path/to/yosys node convert.cjs input.sv output.json
//
// yosys2digitaljs can start Yosys itself, but it does that through a shell command with `timeout`, which only works on
// Linux. Here Yosys is started directly, so it also works on Windows with the pip package yowasp-yosys. The Yosys script
// and the conversion are the ones of yosys2digitaljs.
"use strict";
const fs = require("fs");
const os = require("os");
const path = require("path");
const { execFileSync } = require("child_process");
const core = require("yosys2digitaljs/core");

const [, , input, output] = process.argv;
if (!input || !output) {
  console.error("usage: node convert.cjs input.sv output.json");
  process.exit(2);
}
const yosys = process.env.YOSYS || "yosys";
const options = { optimize: true, fsmexpand: false };

// yowasp-yosys can only write inside its working directory, so Yosys runs in a temporary directory with a copy of the file
const work = fs.mkdtempSync(path.join(os.tmpdir(), "digitaljs-"));
const started = Date.now();
try {
  const name = path.basename(input);
  fs.copyFileSync(input, path.join(work, name));
  // the script is written for a shell command (quotes escaped as \"), Yosys gets it directly here
  const script = core.prepare_yosys_script([name], options).replace(/\\"/g, '"');
  execFileSync(yosys, ["-q", "-p", script, "-o", "yosys_out.json"], {
    cwd: work, stdio: ["ignore", "pipe", "pipe"], maxBuffer: 1 << 28, timeout: 30 * 60 * 1000,
  });
  const netlist = JSON.parse(fs.readFileSync(path.join(work, "yosys_out.json"), "utf8"));
  const circuit = core.yosys2digitaljs(netlist, options);
  fs.writeFileSync(output, JSON.stringify(circuit));
  const seconds = ((Date.now() - started) / 1000).toFixed(1);
  console.log(`${name}: ${Object.keys(circuit.devices).length} elements, ${circuit.connectors.length} wires, ${seconds} s`);
} catch (e) {
  console.error("conversion failed:", String(e.message).slice(0, 400));
  if (e.stderr) console.error(String(e.stderr).slice(-1500));
  process.exitCode = 1;
} finally {
  fs.rmSync(work, { recursive: true, force: true });
}
