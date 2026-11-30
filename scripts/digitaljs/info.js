// The "Circuit information" panel of the circuit viewer: how many cables, elements of every kind, ports, flip-flops,
// and, for a Reed-Solomon circuit, the code and the synthesis numbers of build.py (PRESETS, from results/resources_rs.csv).
// showInfo(json, circuit, kind) is called by the page, `json` is the circuit as DigitalJS read it, `circuit` the running one.

const TYPE_NAMES = {
  Xor: "XOR gates", And: "AND gates", Or: "OR gates", Not: "inverters", Nand: "NAND gates", Nor: "NOR gates", Xnor: "XNOR gates",
  Mux: "multiplexers (selectors)", Mux1Hot: "one-hot selectors", Dff: "flip-flops (registers)", Memory: "memories",
  BusSlice: "wire slices (cut some bits out of a cable)", BusGroup: "wire joins (put cables together)", BusUngroup: "wire splits",
  Constant: "constants", Eq: "equal comparators", Ne: "not-equal comparators", Gt: "greater-than comparators", Ge: "greater-or-equal comparators",
  Lt: "less-than comparators", Le: "less-or-equal comparators", AndReduce: "AND over all bits of a cable", OrReduce: "OR over all bits of a cable",
  XorReduce: "XOR over all bits of a cable", NorReduce: "NOR over all bits of a cable", NandReduce: "NAND over all bits of a cable",
  Addition: "adders", Subtraction: "subtractors", Multiplication: "multipliers", Input: "input ports", Output: "output ports",
  ZeroExtend: "zero extensions", SignExtend: "sign extensions", Repeater: "repeaters",
};

function showInfo(json, circuit, kind) {
  const nf = (x) => x.toLocaleString("en-US");
  const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
  const devices = Object.values(json.devices);
  const byType = {};
  devices.forEach((d) => { byType[d.type] = (byType[d.type] || 0) + 1; });
  const of = (type) => devices.filter((d) => d.type === type);
  const bits = (list) => list.reduce((a, d) => a + (typeof d.bits === "number" ? d.bits : 0), 0);
  const links = circuit._graph.getLinks(); // every cable has its width in bits
  const cableBits = links.reduce((a, l) => a + (l.get("bits") || 0), 0);
  const widest = links.reduce((a, l) => Math.max(a, l.get("bits") || 0), 0);
  const inputs = of("Input"), outputs = of("Output"), dffs = of("Dff");
  const r = (label, value) => `<tr><td>${label}</td><td>${value}</td></tr>`;

  const circuitRows = [
    r("elements", `<b>${nf(devices.length)}</b>`),
    r("cables (wires)", `<b>${nf(json.connectors.length)}</b>`),
    r("cable bits in total", `${nf(cableBits)} (the widest cable has ${widest} bits)`),
    r("input ports", `${nf(inputs.length)}, ${nf(bits(inputs))} bits`),
    r("output ports", `${nf(outputs.length)}, ${nf(bits(outputs))} bits`),
    r("flip-flops (registers)", `${nf(dffs.length)} registers, ${nf(bits(dffs))} bits of state`),
  ];
  if (byType.Memory) circuitRows.push(r("memories", nf(byType.Memory)));
  const chips = Object.entries(byType).filter(([ty]) => ty !== "Input" && ty !== "Output").sort((a, b) => b[1] - a[1])
    .map(([ty, count]) => `<span class="chip" title="${esc(TYPE_NAMES[ty] || ty)}">${esc(ty)} <b>${nf(count)}</b></span>`).join(" ");

  let codeTable = "", synthTable = "";
  if (typeof PRESETS !== "undefined") {
    const { n, k, t, m } = PRESETS;
    codeTable = `<table><tr><th colspan="2">The code</th></tr>${[
      r("code", `RS(${n},${k}) over GF(2^${m})`),
      r("symbol", `${m} bits`),
      r("word", `${n} symbols = ${nf(n * m)} bits: ${2 * t} parity + ${k} data`),
      r("data per word", `${nf(Math.floor((k * m) / 8))} bytes`),
      r("corrects", `${t} wrong symbol${t === 1 ? "" : "s"}`),
      r("decoder time", `n + 2t + 4 = ${n + 2 * t + 4} clock cycles for a word with errors`),
    ].join("")}</table>`;
    const mod = kind === "enc" ? "encoder" : "decoder";
    const s = PRESETS.synth && PRESETS.synth[mod];
    synthTable = s
      ? `<table><tr><th colspan="2">Synthesis of this ${mod} (Yosys)</th></tr>${[
        r("4-input LUTs (iCE40)", `<b>${nf(s.lut4)}</b>`),
        r("flip-flops (iCE40)", `<b>${nf(s.ff)}</b>`),
        r("max clock (nextpnr)", s.fmax === null ? "not measured: more ports than the chip has pins" : `<b>${s.fmax} MHz</b>`),
        r("6-input LUTs (Xilinx 7)", nf(s.lut6)),
      ].join("")}</table><div class="small" style="max-width:380px">The drawing is the generic gate netlist. The FPGA numbers are after mapping it to 4-input lookup tables, so they differ from the element count.</div>`
      : "";
  }
  $("#infobody").html(`<div class="infogrid"><table><tr><th colspan="2">The circuit above</th></tr>${circuitRows.join("")}</table>${codeTable}${synthTable}</div>
    <div class="small"><b>Elements by kind</b> (hover for the meaning): ${chips}</div>`);
}
