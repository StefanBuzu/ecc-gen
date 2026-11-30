// Buttons and checks for the RS(7,5) circuits in DigitalJS. KIND is "enc" or "dec", set by the page.
// RS(7,5): symbols of 3 bits, 7 symbols per word, 5 data symbols, 2 parity symbols, corrects 1 wrong symbol.
// Word layout: index 0 and 1 are the parity, index 2 to 6 the data (the ports io_in_bits_i and io_out_bits_i of the hardware).
// PRESETS (rs75_data.js) holds the example words, they come from scripts/digitaljs/build.py.

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// Waits until the simulation has no more work to do. A fixed time is too short when the computer is busy.
async function settle() {
  await sleep(15);
  let calm = 0;
  for (let i = 0; i < 1500 && calm < 3; i++) {
    calm = window.circuit.hasPendingEvents ? 0 : calm + 1;
    await sleep(10);
  }
}
const digits = (a) => a.map((x) => x.toString(8)).join(" "); // symbols are 0 to 7, one digit each

// The ports are in the port panel of DigitalJS, found by their name
function control(label) {
  const l = $("#iopanel label").filter((i, e) => e.textContent === label).first();
  if (!l.length) throw new Error("no port named " + label);
  return l.parent().find("input").first();
}
function setBit(label, v) { const c = control(label); if (c.prop("checked") !== !!v) c.get(0).click(); }
function setSym(label, v) { const c = control(label); c.val(String(v)); c.trigger("change"); }
function readBit(label) { return control(label).prop("checked"); }
function readSym(label) {
  const c = control(label);
  if (c.attr("type") === "checkbox") return c.prop("checked") ? 1 : 0; // 1-bit signals are shown as check boxes
  return parseInt(c.val(), 16);
}

async function tick(n = 1) {
  for (let i = 0; i < n; i++) {
    setBit("clock", 1); await settle();
    setBit("clock", 0); await settle();
  }
}
async function reset() {
  setBit("io_in_valid", 0); setBit("io_out_ready", 0);
  setBit("reset", 1); await tick(2); setBit("reset", 0); await settle();
}

// ---- the encoder: 5 data symbols in, 7 symbols out ----
async function encode(data) {
  await reset();
  setBit("io_out_ready", 1);
  data.forEach((d, i) => setSym("io_in_bits_" + i, d));
  await settle();
  setBit("io_in_valid", 1); await settle(); await tick(1); setBit("io_in_valid", 0);
  await settle();
  const valid = readBit("io_out_valid");
  const word = [0, 1, 2, 3, 4, 5, 6].map((i) => readSym("io_out_bits_" + i));
  return { valid, word };
}

// ---- the decoder: 7 received symbols in, 5 data symbols plus flags out ----
async function decode(received) {
  await reset();
  setBit("io_out_ready", 0);
  received.forEach((d, i) => setSym("io_in_bits_" + i, d));
  await settle();
  setBit("io_in_valid", 1); await settle(); await tick(1); setBit("io_in_valid", 0);
  let cycles = 1;
  while (!readBit("io_out_valid") && cycles < 60) { await tick(1); cycles++; }
  const valid = readBit("io_out_valid");
  const data = [0, 1, 2, 3, 4].map((i) => readSym("io_out_bits_data_" + i));
  const errors = readSym("io_out_bits_errors");
  const uncorrectable = readBit("io_out_bits_uncorrectable");
  return { valid, data, errors, uncorrectable, cycles };
}

// Reads n symbols (digits 0 to 7, a symbol has 3 bits). Shows a message in the result box and returns null if the text is not valid.
function parseSymbols(text, n) {
  const t = text.replace(/\s/g, "");
  const bad = t.split("").filter((c) => !/[0-7]/.test(c));
  let msg = null;
  if (bad.length) msg = `Only the digits 0 to 7 are allowed, because a symbol has 3 bits. "${[...new Set(bad)].join(" ")}" cannot be used.`;
  else if (t.length !== n) msg = `Type exactly ${n} digits, you typed ${t.length}.`;
  if (msg) {
    $("#result").html("<b class='bad'>" + msg + "</b><div class='small'>Example: " + (n === 5 ? PRESETS.data : PRESETS.codeword).join("") + "</div>");
    return null;
  }
  return t.split("").map(Number);
}

function setupUi(KIND) {
  const bar = $("#bar");
  const out = $("#result");
  const busy = (b) => $("#bar button, #bar input").prop("disabled", b);
  const run = async (fn) => {
    busy(true); out.html("<i>running the simulation...</i>");
    try { out.html(await fn()); } catch (e) { out.text("error: " + e.message); }
    busy(false);
  };
  if (KIND === "enc") {
    bar.html(`<b>Data symbols (5 digits, 0 to 7):</b> <input id="txt" size="8" value="${PRESETS.data.join("")}">
      <button id="go">Encode</button>
      <button id="ex1">Example: ${PRESETS.data.join(" ")}</button> <button id="ex2">Example: ${PRESETS.data2.join(" ")}</button>`);
    const go = (data) => run(async () => {
      const r = await encode(data);
      const parity = r.word.slice(0, 2), d = r.word.slice(2);
      return `<table><tr><td>data in</td><td class="d">${digits(data)}</td></tr>
        <tr><td>code word out</td><td><span class="p">${digits(parity)}</span> <span class="d">${digits(d)}</span></td></tr></table>
        <div class="small"><span class="p">orange = 2 parity symbols added</span>, <span class="d">blue = the data, unchanged</span>.
        out_valid = ${r.valid}</div>`;
    });
    $("#go").on("click", () => { const d = parseSymbols($("#txt").val(), 5); if (d) go(d); });
    $("#ex1").on("click", () => { $("#txt").val(PRESETS.data.join("")); go(PRESETS.data); });
    $("#ex2").on("click", () => { $("#txt").val(PRESETS.data2.join("")); go(PRESETS.data2); });
  } else {
    bar.html(`<b>Received word (7 digits, 0 to 7):</b> <input id="txt" size="10" value="${PRESETS.codeword.join("")}">
      <button id="go">Decode</button>
      <button id="clean">Clean word</button>
      <button id="one">1 wrong symbol</button>
      <button id="two">2 wrong symbols (too many)</button>`);
    const go = (received, note, compare) => run(async () => {
      const r = await decode(received);
      const same = JSON.stringify(r.data) === JSON.stringify(PRESETS.data);
      const verdict = !compare ? "" : same ? `<tr><td>same as sent?</td><td class="ok"><b>yes, the data is restored</b></td></tr>`
        : `<tr><td>same as sent?</td><td class="bad"><b>NO, wrong data${r.uncorrectable ? "" : " and no warning"}</b></td></tr>`;
      const status = r.uncorrectable ? "<b class='bad'>UNCORRECTABLE</b>, data returned as received"
        : r.errors === 0 ? "<b class='ok'>no error found</b>" : `<b class='ok'>corrected ${r.errors} wrong symbol</b>`;
      return `<table><tr><td>received word</td><td><span class="p">${digits(received.slice(0, 2))}</span> <span class="d">${digits(received.slice(2))}</span></td></tr>
        <tr><td>decoded data</td><td class="d">${digits(r.data)}</td></tr>
        <tr><td>result</td><td>${status}</td></tr>
        ${verdict}<tr><td>clock cycles</td><td>${r.cycles}</td></tr></table>${note || ""}`;
    });
    const sent = `<div class="small">The data that was sent: ${digits(PRESETS.data)}</div>`;
    const one = PRESETS.oneError, two = PRESETS.twoErrors;
    $("#go").on("click", () => { const w = parseSymbols($("#txt").val(), 7); if (w) go(w, "", false); });
    $("#clean").on("click", () => { $("#txt").val(PRESETS.codeword.join("")); go(PRESETS.codeword, sent, true); });
    $("#one").on("click", () => {
      $("#txt").val(one.received.join(""));
      go(one.received, sent + `<div class="small">Symbol ${one.errorPos} was changed from ${PRESETS.codeword[one.errorPos]} to ${one.received[one.errorPos]}.</div>`, true);
    });
    $("#two").on("click", () => {
      $("#txt").val(two.received.join(""));
      go(two.received, sent + `<div class="small">Two symbols were changed. RS(7,5) can only fix one, so the decoder either reports it or returns a wrong word.</div>`, true);
    });
  }
}

// Runs the examples and writes the results into the page, for `build.py --selftest` (headless browser)
async function selftest(KIND) {
  const res = {};
  try {
    if (KIND === "enc") {
      for (const [name, d, cw] of [["a", PRESETS.data, PRESETS.codeword], ["b", PRESETS.data2, PRESETS.codeword2]]) {
        const r = await encode(d);
        res["enc_" + name] = { got: r.word, expected: cw, valid: r.valid, ok: r.valid && JSON.stringify(r.word) === JSON.stringify(cw) };
      }
    } else {
      for (const [name, w] of [["clean", PRESETS.codeword], ["one", PRESETS.oneError.received], ["two", PRESETS.twoErrors.received]]) {
        const r = await decode(w);
        // two wrong symbols are more than RS(7,5) can fix: whatever comes out is only reported
        res["dec_" + name] = { got: r, ok: name === "two" ? null : r.valid && JSON.stringify(r.data) === JSON.stringify(PRESETS.data) };
      }
    }
  } catch (e) { res.error = String(e); }
  const pre = document.createElement("pre");
  pre.id = "selftest";
  pre.textContent = JSON.stringify(res);
  document.body.appendChild(pre);
  document.title = "SELFTEST-DONE";
}
