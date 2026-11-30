# ECC Generator

A Chisel generator for error correcting code (ECC) hardware: **Hamming codes** (SEC and SECDED, for any data width) and
**Reed-Solomon codes** (any symbol size from 2 to 8 bits and any number of correctable symbols, up to RS(255,239)).

Memories and communication links occasionally flip bits, for example because of
radiation or noise. An error correcting code adds a few **check bits** to each
data word, so that a flipped bit can be detected and corrected when the word is
read back. This is used in server memory (ECC RAM), caches, space hardware, CDs, QR codes and storage systems.

Instead of writing the encoder and decoder by hand for one size, this
project provides a **generator**: given the data width (Hamming) or the symbol size and the number of
correctable symbols (Reed-Solomon), it computes the code layout and produces the matching encoder and decoder circuits.

Project for the [Agile Hardware Design](https://github.com/schoeberl/agile-hw)
course (02201) at DTU. This README is also the project report.

## Status

| Sprint | What | State |
|---|---|---|
| 1 (MVP) | Hamming single error correction (SEC) for any data width | done |
| 2 | SECDED (also detects double bit errors), error outputs | done |
| 3 and 4 | Ready/valid wrappers, pipeline option, ECC memory, resource and speed measurements, formal proofs of the Hamming code | done |
| 5 | **Reed-Solomon**: a code that corrects wrong *symbols*, so also bursts of bit errors. Model, encoder, decoder, tests up to RS(255,239), synthesis, demos in the browser and the terminal, a memory and a serial link around the decoder, formal proofs. See [Reed-Solomon](#reed-solomon) | done, with the limits in [Limitations](#limitations-and-what-is-not-done) |

The Hamming generator alone was judged too small for the course, so the last sprint went into one strong algorithm instead of more variants.
Everything is **simulated and synthesized, nothing runs on an FPGA board yet** (see [Limitations](#limitations-and-what-is-not-done)).

Hamming code words that the generator produces:

| Data bits | Check bits | SEC code word | SECDED code word |
|-----------|------------|---------------|------------------|
| 8         | 4          | 12            | 13               |
| 16        | 5          | 21            | 22               |
| 32        | 6          | 38            | 39               |
| 64        | 7          | 71            | 72               |

See [BACKLOG.md](BACKLOG.md) for the tasks of every sprint.

## How the Hamming code works

Code bits are numbered from position 1. Check bits sit at the positions that
are powers of two (1, 2, 4, 8, ...), data bits fill the remaining positions:

```
position:  1   2   3   4   5   6   7   8   9  10  11  12
content:  c0  c1  d0  c2  d1  d2  d3  c3  d4  d5  d6  d7     (8 data bits)
```

Check bit `ci` is the parity (XOR) of all positions whose number has bit `i`
set. For example, `c0` covers positions 1, 3, 5, 7, 9, 11.

When decoding, the check bits are recomputed. The failing checks form a binary
number, the **syndrome**, which is exactly the position of the flipped bit
(0 means no error). The decoder flips that bit back and extracts the data.

The number of check bits `r` is the smallest value with `2^r >= data bits + r + 1`,
so that every position plus "no error" has its own syndrome.

## SECDED: detecting double errors

The plain Hamming code (SEC) can only handle one flipped bit. If two bits flip,
the syndrome points to a third, innocent bit, and the decoder "corrects" it into
wrong data without noticing.

SECDED (single error correction, double error detection) fixes this with one
extra **overall parity bit** `P`, stored as the most significant bit. `P` is the
XOR of all other bits, so a valid code word always has an even number of ones.
Each flipped bit changes this even/odd count:

- **one** flipped bit: the count is odd, and the syndrome says where the error is
  (syndrome 0 means only `P` itself flipped) → corrected
- **two** flipped bits: the count is even again, but the syndrome is not zero →
  reported as uncorrectable, the data is not touched

![SECDED code word and decoder decision](docs/secded.svg)

This is the code used in ECC RAM: 64 data bits are stored as 72 bits.

### Decoder outputs

| Output | Meaning |
|--------|---------|
| `data` | the data word, with a single bit error fixed |
| `corrected` | one bit was flipped and has been fixed |
| `uncorrectable` | an error was detected that cannot be fixed, `data` is wrong (two flipped bits with SECDED) |
| `syndrome` | position of the flipped bit, **only meaningful when `corrected` is set**; 0 for no error or when only the parity bit `P` flipped |

When `uncorrectable` is set, `syndrome` is just the raw result of the checks. It
is not the position of any flipped bit, so do not use it to locate an error then.

Without SECDED, `uncorrectable` is only set when the syndrome points beyond the
code word, which is a rare case of a multi-bit error.

### What is guaranteed

Per code word:

| Flipped bits | SEC | SECDED |
|--------------|-----|--------|
| 0 | no flags | no flags |
| 1 | fixed, `corrected` | fixed, `corrected` |
| 2 | **usually not detected**: the wrong bit is "fixed", `corrected` is set, `data` is wrong | **detected**: `uncorrectable`, `data` is not touched |
| 3 or more | no guarantee | no guarantee |

With **three or more** flipped bits neither variant can be trusted. Depending on
which bits flipped, the decoder may report `corrected` while `data` is wrong
(the checks look like a single error), report `uncorrectable`, or, with SECDED
and an even number of flips whose checks cancel out, report nothing at all.
Such errors are much rarer than single flips, and a stronger code is needed to
handle them. If silently wrong data is not acceptable, use SECDED and treat
`uncorrectable` as "do not use this word".

## Usage

Requirements: Java (JDK 17 or later) and [sbt](https://www.scala-sbt.org/).

Generate Verilog for the given data widths (default 8, 32, 64). For each width
both the SEC and the SECDED variant are written, to `generated/sec/` and
`generated/secded/`:

```
sbt "run 8 16 32"
```

Run the tests:

```
sbt test
```

Use the generator in Chisel:

```scala
import ecc._

val code = HammingCode(32)                 // SEC layout for 32 data bits (38 bit code word)
val code2 = HammingCode(64, secded = true) // SECDED layout for 64 data bits (72 bit code word)

val enc = Module(new HammingEncoder(code)) // io.data -> io.codeword
val dec = Module(new HammingDecoder(code)) // io.codeword -> io.data, io.corrected,
                                           //   io.uncorrectable, io.syndrome
```

### Ready/valid interface

`HammingEncoderDecoupled` and `HammingDecoderDecoupled` wrap the modules above
with `DecoupledIO` ports (`io.in` and `io.out`). A word moves when `valid` and
`ready` are both high: the sender raises `valid` when it has data, the receiver
raises `ready` when it can take it. The decoder output is a `DecodedWord` bundle
with `data`, `corrected`, `uncorrectable` and `syndrome`.

```scala
val enc = Module(new HammingEncoderDecoupled(code)) // in: data, out: code word
val dec = Module(new HammingDecoderDecoupled(code)) // in: code word, out: DecodedWord

enc.io.out <> dec.io.in   // chain them, the handshake is connected too
```

By default the wrappers are combinational: they never hold a word back, so
`in.ready` follows `out.ready` and `out.valid` follows `in.valid`.

### Pipeline option

`HammingDecoderDecoupled(code, pipeline = true)` adds a register stage after the
decoder:

```scala
val dec = Module(new HammingDecoderDecoupled(code, pipeline = true))
```

- The result appears **one clock cycle later**.
- The XOR trees of the decoder end at a register, so whatever comes after it
  starts from a register instead of from the decoder logic. This shortens the
  longest path and allows a faster clock, at the cost of the extra cycle and
  about `dataWidth + checkWidth + 3` flip-flops (the decoded word plus a flag
  that says whether the register is full).
- The register **holds its word while `out.ready` is low** and then stops the
  sender with `in.ready = 0`. No word is lost or repeated.
- A new word can enter in the same cycle in which the old one leaves, so with a
  ready receiver the decoder still accepts **one word per cycle**.

## ECC memory

`EccMemory(depth, dataWidth, secded)` is a memory that **encodes on write and
decodes on read**. Every word is stored as a complete code word (data plus check
bits), so a bit that flips inside the memory is found and fixed when the word is
read.

```scala
val mem = Module(new EccMemory(depth = 256, dataWidth = 32, secded = true))

mem.io.wrEn / mem.io.wrAddr / mem.io.wrData   // write port
mem.io.rdAddr                                 // read port address
mem.io.rdData                                 // DecodedWord: data, corrected, uncorrectable, syndrome
```

- The **read is combinational**: `rdData` follows `rdAddr` in the same cycle.
- The memory is not reset, so a word that was never written is undefined.
- `sbt "runMain ecc.EccMemoryGen 64 32"` writes the SEC and the SECDED memory for
  64 words of 32 bits to `generated/memory/`.

### Error injection

To see the code at work, the memory can flip bits on purpose. With `injectEn`
high, the bits set in `injectMask` are flipped in the **stored code word** at
`injectAddr` (the mask has one bit per bit of the code word, bit 0 is position 1,
and for SECDED the top bit is the overall parity bit):

```scala
mem.io.injectEn := true.B
mem.io.injectAddr := 3.U
mem.io.injectMask := "b0000_0000_0100".U   // flip bit 2 of the code word at address 3
```

On the next read of that address the decoder reports `corrected` with the data
repaired. Two flipped bits give `uncorrectable` with SECDED. A normal write has
priority: while `wrEn` is high **no injection happens in that cycle, not even at
another address**. A later write replaces a damaged word with a fresh code word.
Reading does not repair the stored word, so errors injected one after the other
add up.

## Reed-Solomon

A Hamming code corrects one flipped bit. Real memories and links also lose several
neighbouring bits at once (a burst, for example from one particle hit or a scratch on
a disk). A **Reed-Solomon (RS) code** treats the data as *symbols* of `m` bits and
corrects up to `t` wrong symbols. It does not matter how many of the `m` bits of a
symbol are wrong, so a burst of bit errors costs only one or two symbols.

The generator takes the symbol size `m` and the number of correctable symbols `t`. The word has `n = 2^m - 1` symbols, `2t` of
them parity, `k = n - 2t` data. Every burst of up to `(t - 1) * m + 1` bits touches at most `t` symbols, so it is always corrected.

| Code | Symbol | Word | Data | Parity | Corrects | Burst that is always corrected |
|---|---|---|---|---|---|---|
| RS(7,5) | 3 bits | 7 symbols | 5 | 2 | 1 symbol | 1 bit |
| RS(7,3) | 3 bits | 7 symbols | 3 | 4 | 2 symbols | 4 bits |
| RS(15,11) | 4 bits | 15 symbols | 11 | 4 | 2 symbols | 5 bits |
| RS(31,25) | 5 bits | 31 symbols | 25 | 6 | 3 symbols | 11 bits |
| RS(63,55) | 6 bits | 63 symbols | 55 | 8 | 4 symbols | 19 bits |
| RS(255,239) | 8 bits (bytes) | 255 symbols | 239 | 16 | 8 bytes | 57 bits, the code used in many standards |

```
sbt "runMain ecc.rs.RsGen 4 2"      # m = 4, t = 2: RS(15,11), writes generated/rs/*.sv
```

### Encoder

`RsEncoder` takes `k` data symbols and returns the code word of `n = 2^m - 1` symbols (the
`2t` parity symbols first, then the data). The parity is a linear function of the data
over GF(2^m), so every parity symbol is an XOR of constant multiples of the data symbols
(`RsCode.parityMatrix`, computed at elaboration time). It has a ready/valid interface.

### Decoder

`RsDecoder` has a ready/valid interface and decodes one word at a time with a state machine:

| Stage | What it does | Cycles |
|---|---|---|
| syndrome | `2t` syndromes `S_j = r(alpha^(b+j))`, from the word register. All zero: the word is clean, done. | 1 |
| Berlekamp-Massey | finds the error locator polynomial, **inversionless** (no divider), one iteration per cycle | `2t` |
| omega | error evaluator `Omega(x) = S(x) Lambda(x) mod x^2t` | 1 |
| Chien + Forney | tries every position, one per cycle. A root of `Lambda` is an error position, its value comes from Forney's formula with one table lookup for the division | `n` |
| verify | the corrected word must have all syndromes zero and the number of roots must equal the degree of `Lambda`, otherwise the word is reported **uncorrectable** and the data is returned unchanged | 1 |

The latency is about `n + 2t + 4` cycles and the decoder takes the next word when it is idle.
The output has the corrected `data`, the number of corrected symbols (`errors`) and
`uncorrectable`. With more than `t` wrong symbols the decoder either notices
(`uncorrectable`) or, for some patterns, decodes to a different valid code word. No
Reed-Solomon decoder can avoid that, it is a property of the code.

### Results: resources and speed

The Verilog from `RsSynthGen` goes through Yosys `synth_ice40` (4-input LUTs and flip-flops, Lattice iCE40),
nextpnr-ice40 (maximum clock, HX8K) and Yosys `synth_xilinx` (LUTs of up to 6 inputs, Xilinx 7 series). No board is
needed. Run `sbt "Test/runMain ecc.rs.RsSynthGen"` and then `python scripts/synth_rs.py`, the numbers are written to
[results/resources_rs.csv](results/resources_rs.csv).

| Code | t | Module | LUT4 | FF | Fmax (MHz) | LUT6 |
|---|---|---|---|---|---|---|
| RS(7,5) | 1 | encoder | 22 | 22 | 185 | 16 |
| RS(7,5) | 1 | decoder | 223 | 91 | 135 | 162 |
| RS(15,11) | 2 | encoder | 132 | 61 | 195 | 101 |
| RS(15,11) | 2 | decoder | 658 | 212 | 100 | 513 |
| RS(31,25) | 3 | encoder | 610 | 156 | n/a | 466 |
| RS(31,25) | 3 | decoder | 1,855 | 447 | n/a | 1,425 |
| RS(63,55) | 4 | encoder | 2,304 | 379 | n/a | 1,775 |
| RS(63,55) | 4 | decoder | 4,964 | 955 | n/a | 3,844 |
| RS(255,239) | 8 | encoder | 29,714 | 2,041 | n/a | 23,829 |
| RS(255,239) | 8 | decoder | 41,966 | 4,534 | n/a | 34,195 |

* **Fmax is n/a from RS(31,25) up in this table.** Those designs have more ports (the whole code word at once) than the 206 usable pins
  of the chip, so nextpnr cannot place them. Their LUT and flip-flop counts come from Yosys alone. The next subsection measures
  Fmax for them with a serial shell.
* **RS(255,239) does not fit the iCE40 HX8K** (7,680 logic cells): the decoder needs 41,966 LUT4. It needs a much larger
  FPGA. The encoder is large because it is a full parity matrix of constant multipliers, with no serial sharing.
* **Speed, as an estimate.** The RS(15,11) decoder runs at 99.6 MHz and needs about `n + 2t + 4` = 23 clock cycles per
  word, about 0.23 us, which is on the order of 190 Mbit/s of data for one word at a time. This is derived from the
  place-and-route clock, not measured on a board. The Chien search is serial (one position per cycle) to save area.
* **Synthesis time.** The largest decoder took about 6.5 hours in Yosys on a laptop (the Xilinx pass was the slow one).
* Measured with a script, not estimated: the table is the content of the CSV.

### Fmax of the larger codes, through a serial shell

The encoder and decoder have the whole code word on their ports, so from RS(31,25) up the chip has fewer pins than the design has ports.
`RsEncoderShell` and `RsDecoderShell` ([RsSerialShell.scala](src/main/scala/ecc/rs/RsSerialShell.scala)) put a shift register in front and
behind the module: the word goes in and the result comes out one bit at a time, so the design has 8 pins (with clock and reset). The path
through the encoder or decoder is the same, so Fmax is a fair measure, but the shell adds flip-flops, so its LUT4 and FF counts are higher than in the
table above. `RsUartCodec` (4 pins, 104 clock cycles per bit as for 115200 baud at 12 MHz) is the real top level of the serial link.
Run `sbt "runMain ecc.rs.RsShellGen"` and then `python scripts/synth_fmax.py` (options `--only` and `--out` start a second run in
parallel, the big codes take hours). The numbers are in [results/fmax.csv](results/fmax.csv) and [results/fmax_small.csv](results/fmax_small.csv).

| Design | Chip | LUT4 | FF | Fmax (MHz) |
|---|---|---|---|---|
| encoder shell RS(7,5) | iCE40 HX8K | 41 | 59 | 277 |
| encoder shell RS(15,11) | iCE40 HX8K | 193 | 166 | 201 |
| encoder shell RS(31,25) | iCE40 HX8K | 753 | 437 | 138 |
| encoder shell RS(63,55) | iCE40 HX8K | 2,668 | 1,088 | 111 |
| encoder shell RS(255,239) | iCE40 HX8K | 32,182 | 5,994 | does not fit |
| encoder shell RS(255,239) | ECP5 LFE5U-85F (stand-in, see below) | 37,137 | 5,994 | 69 |
| decoder shell RS(7,5) | iCE40 HX8K | 250 | 130 | 143 |
| decoder shell RS(15,11) | iCE40 HX8K | 707 | 320 | 95 |
| decoder shell RS(31,25) | iCE40 HX8K | 1,989 | 731 | 75 |
| decoder shell RS(63,55) | iCE40 HX8K | 5,295 | 1,668 | 56 |
| decoder shell RS(255,239) | iCE40 HX8K | - | - | not finished when this was written |
| UART codec RS(7,5) | iCE40 HX8K | 414 | 217 | 108 |
| UART codec RS(15,11) | iCE40 HX8K | 1,039 | 458 | 91 |
| UART codec RS(31,25) | iCE40 HX8K | 2,868 | 979 | 70 |

* **The chip is an iCE40 HX8K, not the board we would use.** The MAX1000 board has an Intel MAX 10, and the boards of the other groups
  (Nexys A7, Basys 3, PYNQ-Z2) have Xilinx Artix-7 or Zynq chips. **Artix-7 numbers need Vivado, which is not installed, so they are not measured.**
  The numbers show how Fmax falls with the size, they are not the Fmax on any of those boards.
* A design that does not fit the HX8K (7,680 LUT4) is placed on a larger ECP5 (LFE5U-85F) as a stand-in, and the row says so. The RS(255,239) encoder shell
  needs 32,182 LUT4 and does not fit the iCE40, on the ECP5 it runs at 69 MHz. That is a different chip family, so it is a rough guide to
  the size and not the Fmax on any board. A row that says "not finished" was still in Yosys or nextpnr when this was written: the RS(255,239) decoder is
  megabytes of Verilog and takes hours.
* Fmax falls with the size, as the XOR trees and the Berlekamp-Massey datapath grow: the decoder shell goes from 143 MHz (RS(7,5)) to 56 MHz (RS(63,55)).
  Each value is one place-and-route run with one seed.

### What the demos and measurements need

| Tool | Needed for | Install |
|---|---|---|
| JDK 17 and [sbt](https://www.scala-sbt.org/) | everything (generator, tests, terminal and serial link demos) | see Usage |
| Verilator 5.48 or older | RS(31,25) and bigger in simulation (the default simulator is too slow); the Verilator tests are skipped without it. On Windows it runs in WSL | [docs/verilator.md](docs/verilator.md) |
| Python 3 with `pip install yowasp-yosys yowasp-nextpnr-ice40` | synthesis and Fmax (`scripts/synth*.py`), the browser demo | pip |
| `pip install yowasp-nextpnr-ecp5` | only for the larger ECP5 stand-in of `synth_fmax.py` | pip |
| Node.js | the browser demo (DigitalJS) | nodejs.org |
| Chrome or Edge | only `--selftest` of the browser demo (headless) | |
| Z3 on the `PATH` | only the formal proofs (`sbt -Dformal=true ...`) | `winget install z3` or `apt install z3` |
| WSL | only `demos\3_terminal_rs255_wsl.bat` | `wsl --install` |

### Start the demos with one click (Windows)

The folder [demos/](demos) has `.bat` files, double-click them or run them in a terminal from the repository folder:

| File | What it starts | Needs |
|---|---|---|
| `demos\1_browser_demo.bat` | the circuits of all five sizes in the browser (DigitalJS), opens RS(15,11). Add `3,1` for RS(7,5) | sbt, Python (`pip install yowasp-yosys`), Node.js |
| `demos\2_terminal_demo.bat` | the terminal session: `encode text ...`, `flip random 2`, `decode`. Add `3,1` for RS(7,5) | sbt, JDK 17 |
| `demos\3_terminal_rs255_wsl.bat` | the same terminal session for RS(255,239), simulated with Verilator inside WSL | WSL with sbt, JDK 17, Verilator 5.48 or older |
| `demos\4_serial_link_demo.bat` | a text over a simulated serial line, damaged and restored (the default text is short, about 2 minutes with the default simulator) | sbt, JDK 17 |

The first run compiles the project and generates the Verilog, later runs start at once. The browser demo uses the next free port
if 8765 is taken, and prints the addresses. The bat files call [demos/run_demo.ps1](demos/run_demo.ps1).

A circuit with more than 2,000 elements (the RS(31,25) decoder and everything bigger) is **not drawn automatically**: drawing blocks the
browser for minutes. The page shows the information panel and the input at once and has a **Draw the circuit** button. The simulation (the
buttons and the port panel) works without the drawing. Add `?draw=1` to the address to draw it at once, `?draw=0` to never draw.

### Demo: bursts

`sbt "Test/runMain ecc.rs.RsDemo"` sends a text through the encoder, a channel that flips a
burst of neighbouring bits in every word, and the decoder (both the generated hardware,
simulated). It prints what an unprotected receiver sees and what comes out of the decoder (words 4 to 18 left out here, they
are the same kind: every burst of up to 5 bits is restored):

```
Code: RS(15,11) over GF(2^4), corrects 2 symbols. 19 words, 57 bits flipped in bursts.

Sent:                Bits flip. Error correcting codes find them and put them back, even when several in a row are wrong.
Plain, after channel: Rits flip. Er2or correctinc codes fi?d 4hem ?nd put zhem badk, even w`?n severa? in a ?ow are wsong.
With RS, decoded:     Bits flip. Error correcting codes find them and put them back, even when several in a row are wrong&

word  1: burst of 2 bit(s) at bit 15, 2 symbol(s) wrong -> corrected 2 symbol(s), data restored
word  2: burst of 1 bit(s) at bit  4, 1 symbol(s) wrong -> corrected 1 symbol(s), data restored
word  3: burst of 1 bit(s) at bit 34, 1 symbol(s) wrong -> corrected 1 symbol(s), data restored
...
word 19: burst of 9 bit(s) at bit 38, 3 symbol(s) wrong -> corrected 2 symbol(s), data NOT restored

18 of 19 words restored. Every burst of up to 5 bits is corrected, it touches at most 2 symbols.
1 burst(s) are longer than that and can touch 3 symbols, more than the code can correct. Then the decoder either reports the word as uncorrectable, or, for some patterns, returns a wrong word without a warning. No Reed-Solomon decoder can avoid the second case.
```

### Demo: Reed-Solomon in the terminal, for every size

`scripts/rs_terminal.sh` opens one simulation of the generated encoder and decoder and you type commands. Symbols are hex,
the parity symbols are shown in orange and the data in blue (a `|` between them without colors, `--no-color`):

```
scripts/rs_terminal.sh --code 5,3 --verilator      # RS(31,25), simulated with Verilator
rs> encode example
data in        03 0a 11 18 1f 06 0d 14 1b 02 09 10 17 1e 05 0c 13 1a 01 08 0f 16 1d 04 0b
code word out  11 18 11 05 1c 05 | 03 0a 11 18 1f 06 0d 14 1b 02 09 10 17 1e 05 0c 13 1a 01 08 0f 16 1d 04 0b
orange = 6 parity symbols added, blue = the data, unchanged. out_valid = true
rs> flip random 3          # or flip 4:05 10:1f: position:value, the value is XORed in
rs> decode
result         corrected 3 wrong symbols
same as sent?  yes, the data is restored
clock cycles   41 (n + 2t + 4 = 41 for a word with errors)
```

`--code m,t` picks the size: 3,1 is RS(7,5), 4,2 is RS(15,11), 5,3 is RS(31,25), 6,4 is RS(63,55) and 8,8 is RS(255,239).
`encode` takes `example`, `example2`, `random` or your own symbols, `decode` takes the changed word or a whole word you type.
Without `--verilator` the default simulator is used, which is fine up to RS(31,25) and too slow for RS(255,239) (about 2.5 minutes to
start with Verilator, almost all of it the C++ compile). All five sizes were run with Verilator: the data is restored for `t` wrong
symbols at every size, and for `t + 1` the decoder says UNCORRECTABLE or, sometimes, returns wrong data without a warning (RS(15,11) did
that with 3 wrong symbols). The five sessions are saved as text in [docs/demo_runs/](docs/demo_runs).

### Shortened codes: a text in the same hardware

`encode text agile hardware design` and `encode bytes 61 67 69 6c 65` take a text or bytes instead of symbols. The hardware is not
changed: for the encoder the message is padded with zeros to the data symbols of the code, and only the parity and the real data are
sent (a shortened code). For RS(255,239) the 21 bytes of "agile hardware design" become a word of 37 bytes, 16 parity + 21 data,
which is the code RS(37,21), and it still corrects up to 8 wrong bytes:

```
rs> encode text agile hardware design
text in        agile hardware design
bytes in       61 67 69 6c 65 20 68 61 72 64 77 61 72 65 20 64 65 73 69 67 6e
code word out  e1 1b 6c fd 43 9e c6 2b b7 61 32 ce 28 9f e5 8e | 61 67 69 6c 65 20 68 61 72 64 77 61 72 65 20 64 65 73 69 67 6e
37 symbols are sent: 16 parity + 21 data. The other 218 data symbols are zeros that are not sent (shortened code RS(37,21)).
rs> flip random 8
rs> decode
decoded text   agile hardware design
result         corrected 8 wrong symbols
```

`decode` shows the decoded symbols, bytes and text. For the decoder the zeros are put back, so the hardware still decodes all 255
symbols in 275 cycles. If the decoder "corrects" a symbol in the part that is never sent, that cannot be a real error, and the
word is reported as UNCORRECTABLE. A text has to fit one word: 41 bytes for RS(63,55), 239 for RS(255,239). The session, with 9
wrong bytes flagged as UNCORRECTABLE, is saved as [docs/demo_runs/rs_255_239_text.txt](docs/demo_runs/rs_255_239_text.txt).
The shortening is done around the hardware, a hardware that is shortened itself (fewer positions to search, so faster and smaller)
is not built.

`RsDemo` is the text version of this: `sbt "Test/runMain ecc.rs.RsDemo --code 8,8 --verilator Hello"` sends a text through
the encoder, a channel with bursts of flipped bits and the decoder, and prints the sent, damaged and restored text. Bursts of up
to `(t - 1) * m + 1` bits (57 bits for RS(255,239)) are always corrected, the last word gets a burst that is too long.

### Demo: the circuit in the browser (DigitalJS)

The generated Verilog can be shown as a circuit that is simulated in the browser, with the inputs and outputs
next to it ([DigitalJS](https://github.com/tilk/digitaljs), the same tool as in the MVP demo):

```
sbt "runMain ecc.rs.RsGen 3 1"                                  # Verilog of RS(7,5), in generated/rs
python scripts/digitaljs/build.py --code 3,1 --code 4,2 --serve   # converts the codes and starts a web server on port 8765
python scripts/digitaljs/build.py --code 3,1 --selftest           # optional: checks the circuits in a headless Chrome or Edge
```

`--code M,T` is the symbol size and the number of correctable symbols (3,1 is RS(7,5), 4,2 is RS(15,11), 5,3 is RS(31,25), 8,8 is
RS(255,239)), the Verilog of every code must be in `generated/rs`. Every code gets two pages, for example
`http://127.0.0.1:8765/enc_15_11.html` and `dec_15_11.html`. Both have an *Input* selector (Text, Bytes (hex), Symbols (hex)), shortened as in the
terminal, and an example text, the longest start of "agile hardware design" that fits one word (`a` for RS(7,5), `agile` for RS(15,11)).

- **Encoder page:** shows the word to send, parity in orange, with a button that copies it. With wrong symbols it also shows the damaged
  word (the wrong symbols in red) and the text it now reads as.
- **Decoder page:** the default input is *Received word*: paste the word of the encoder page. It shows the received word, the text after the
  wrong symbols (what a receiver without the code would read), and the decoded bytes and text. The other two inputs take a text or bytes, make the
  code word in software (the encoder circuit is on the other page), damage as many symbols as you choose and decode with the circuit.
- **Circuit information:** the number of cables, the elements by kind (XOR gates, multiplexers, flip-flops and so on), the ports, the bits of state,
  the code, and the synthesis numbers (LUT4, flip-flops, Fmax) from `results/resources_rs.csv`.
- **The circuit** is in a box that can be resized and scrolled, with a zoom bar (buttons, a slider, "Fit all", "Fit width", "100%", or Ctrl and the mouse
  wheel). `?zoom=0.5` in the address sets the start zoom. The port panel under the box shows the real signals. The buttons put the word in, pulse the
  clock and read the outputs from the simulated circuit.

For RS(7,5) the decoder fixes one wrong symbol in 13 clock cycles, for RS(15,11) up to two in 23, which is `n + 2t + 4`. With more
wrong symbols than `t` it returns wrong data without a warning in many cases, as described above. The self-test runs the
examples in the browser and compares the circuit with code words that the script computes itself. All sizes convert in about a minute together.
Drawing takes longer the bigger the circuit is: RS(15,11) in seconds, the RS(31,25) decoder (2,453 elements) in minutes, the RS(255,239) circuits
(44,519 and 55,730 elements) did not finish in 40 minutes, so that size is done in the terminal tool. A circuit with more than 2,000 elements is
only drawn when you press **Draw the circuit**, see above. `--plain FILE.sv` builds a viewer without buttons for any other generated Verilog file.

### A system around the decoder, in simulation: a memory and a serial link

The decoder is more than a block that tests drive. Two pieces of system are built around it and tested in simulation. There is no
board yet, so this is not running on an FPGA.

**Reed-Solomon memory** ([RsMemory.scala](src/main/scala/ecc/rs/RsMemory.scala)): like the Hamming `EccMemory`, but every word is stored
as a Reed-Solomon code word. A burst of flipped bits damages only a few symbols, and up to `t` wrong symbols of a stored word are
corrected on read. The decoder takes `n + 2t + 4` cycles, so the interface is ready/valid, one operation at a time: `write`, `read`
(data, number of corrected symbols, `uncorrectable`) and `inject`, which damages one stored symbol. With `scrub` the corrected word is
written back after a read, so wrong symbols do not add up. [RsMemoryTest.scala](src/test/scala/ecc/rs/RsMemoryTest.scala) has 9 tests: every
position of the stored word including the parity, bursts of `t` symbols wherever they start, more than `t` wrong symbols (the memory must do what
the model does), scrubbing, and a random mix of 150 writes, damages and reads against a software model of the memory.

**UART link** ([Uart.scala](src/main/scala/ecc/Uart.scala), [RsUartCodec.scala](src/main/scala/ecc/rs/RsUartCodec.scala)): the encoder and the
decoder behind a serial line (8N1, any speed). Every byte is one symbol. The commands are `I` (answers m, t, n and k), `E` and the `k` data
symbols (answers the `n` symbols of the code word, parity first) and `D` and `n` symbols (answers one status byte, the number of corrected
symbols with bit 7 set if the word is uncorrectable, and the `k` data symbols). Text, files and shortened words are the job of the program on
the computer, the hardware always gets whole words. The tests drive the `rx` and `tx` pins bit by bit with a simulated computer
([SerialHost.scala](src/test/scala/ecc/rs/SerialHost.scala)) and compare with the model, for RS(7,5), RS(15,11) and, with Verilator, RS(31,25)
with a damaged channel.

`RsUartHost` is that program: `sbt "Test/runMain ecc.rs.RsUartHost --code 4,2 --cpb 868 --verilator"` sends a text (or `--file`) over the
simulated line, shortens every word, damages it with a burst, sends it back and writes down what comes out. 868 clock cycles per bit is a
real link, 115200 baud with a 100 MHz clock. For RS(15,11) a text of 116 bytes took 22 words and 1,215 bytes on the line: 21 of 22 words
were restored, the last one had a burst that was too long and was flagged. At 115200 baud the line needs 105 ms for that and the
hardware 5 microseconds of it, so the serial line is the limit.

For a board the same Verilog is generated with `sbt "runMain ecc.rs.RsUartCodecGen 4 2 868"` (m, t and the clock cycles per bit: the
clock frequency divided by the baud rate). What is still missing for a board is a top-level wrapper with a reset, the pin constraints of the
board and a program for the computer that uses the serial port.

## Structure

| File | Content |
|------|---------|
| [HammingCode.scala](src/main/scala/ecc/HammingCode.scala) | Code layout (plain Scala): number of check bits, bit positions |
| [Hamming.scala](src/main/scala/ecc/Hamming.scala) | Chisel encoder and decoder generated from the layout, Verilog emitter |
| [HammingDecoupled.scala](src/main/scala/ecc/HammingDecoupled.scala) | Ready/valid (`DecoupledIO`) wrappers for the encoder and decoder |
| [HammingTest.scala](src/test/scala/ecc/HammingTest.scala) | Reference model and tests |
| [rs/GaloisField.scala](src/main/scala/ecc/rs/GaloisField.scala) | GF(2^m) arithmetic (plain Scala), used for constants and the model |
| [rs/GfHardware.scala](src/main/scala/ecc/rs/GfHardware.scala) | Field multiplier, constant multiplier and inverse as hardware |
| [rs/RsCode.scala](src/main/scala/ecc/rs/RsCode.scala) | Reed-Solomon code layout: generator polynomial, parity matrix |
| [rs/RsEncoder.scala](src/main/scala/ecc/rs/RsEncoder.scala) | Reed-Solomon encoder |
| [rs/RsDecoder.scala](src/main/scala/ecc/rs/RsDecoder.scala) | Reed-Solomon decoder (Berlekamp-Massey, Chien search, Forney), Verilog emitter |
| [EccMemory.scala](src/main/scala/ecc/EccMemory.scala) | Hamming ECC memory |
| [rs/RsMemory.scala](src/main/scala/ecc/rs/RsMemory.scala) | Memory of Reed-Solomon code words: write, read, damage a symbol, optional scrubbing |
| [Uart.scala](src/main/scala/ecc/Uart.scala), [rs/RsUartCodec.scala](src/main/scala/ecc/rs/RsUartCodec.scala) | UART transmitter and receiver, and the Reed-Solomon codec behind a serial line |
| [rs/RsSerialShell.scala](src/main/scala/ecc/rs/RsSerialShell.scala), [rs/RsSynthGen.scala](src/main/scala/ecc/rs/RsSynthGen.scala) | Few-pin wrappers and Verilog generators for the synthesis runs |
| [ReedSolomonModel.scala](src/test/scala/ecc/rs/ReedSolomonModel.scala) | Software model of the Reed-Solomon code, the reference of all tests |
| [rs/RsTerminal.scala](src/test/scala/ecc/rs/RsTerminal.scala), [rs/RsDemo.scala](src/test/scala/ecc/rs/RsDemo.scala), [rs/RsUartHost.scala](src/test/scala/ecc/rs/RsUartHost.scala) | The demo programs: terminal session, burst demo, text over the serial line |
| [scripts/](scripts) | Synthesis scripts (`synth.py`, `synth_rs.py`, `synth_fmax.py`), `chart.py` (draws `docs/resources.svg`), the terminal launcher, the Z3 wrapper, the circuit viewer in `digitaljs/` |
| [demos/](demos) | Bat files that start the demos |
| [results/](results) | The measured numbers as CSV: resources, Fmax, formal proofs |
| [docs/demo_runs/](docs/demo_runs) | Saved runs of the demos |

The generator separates *what* the code looks like (`HammingCode`) from the
hardware that implements it (`HammingEncoder`, `HammingDecoder`).

## Results: Hamming hardware used and speed

The Reed-Solomon numbers are in [Reed-Solomon](#results-resources-and-speed). For the Hamming code: how much logic do the encoder and decoder need, and how fast can they run? The
generated Verilog was synthesized with the open source tools Yosys and
nextpnr, no board is needed:

- **LUT4**: number of 4-input look-up tables on a Lattice iCE40 (Yosys `synth_ice40`)
- **LUT6**: number of look-up tables with up to 6 inputs on a Xilinx 7 series (Yosys `synth_xilinx`)
- **Fmax**: maximum clock frequency after place and route on an iCE40 HX8K (nextpnr)

The encoder and the decoder are purely combinational, so for the speed
measurement they are placed between two register stages (`EncoderSynth`,
`DecoderSynth`), and Fmax is the longest register-to-register path.

| Data bits | Module | LUT4 SEC | LUT4 SECDED | LUT4 extra | Fmax SEC (MHz) | Fmax SECDED (MHz) | LUT6 SEC | LUT6 SECDED |
|---|---|---|---|---|---|---|---|---|
| 8 | encoder | 6 | 9 | +50 % | 364 | 289 | 4 | 7 |
| 8 | decoder | 26 | 32 | +23 % | 235 | 226 | 26 | 25 |
| 16 | encoder | 13 | 20 | +54 % | 390 | 228 | 10 | 16 |
| 16 | decoder | 46 | 49 | +7 % | 181 | 185 | 28 | 48 |
| 32 | encoder | 32 | 36 | +12 % | 293 | 225 | 24 | 28 |
| 32 | decoder | 80 | 103 | +29 % | 146 | 120 | 68 | 94 |
| 64 | encoder | 77 | 88 | +14 % | 206 | 163 | 60 | 59 |
| 64 | decoder | 161 | 192 | +19 % | 117 | 118 | 139 | 151 |

![Hardware used and speed, SEC vs SECDED](docs/resources.svg)

What the numbers say:

- The **decoder is two to four times as big as the encoder**: it computes the
  syndrome, decodes it into a one-hot mask and flips the bit.
- The logic grows about **linearly with the data width** (the XOR trees), and the
  maximum clock frequency falls with it: the SEC decoder runs at about 235 MHz
  with 8 data bits and about 117 MHz with 64 (the encoder from 364 to 206 MHz),
  because the XOR trees get deeper.
- **SECDED costs extra**: the decoder needs about 7 to 29 % more LUT4 and the
  encoder 12 to 54 % more, for the overall parity bit and the extra decision.
  The encoder numbers are small, so a single LUT makes a large percentage.
- Treat differences of 10 to 15 % with care. Each value is **one place-and-route run
  with one seed** and unconstrained pins, so the placement adds noise (for
  example, the 8-bit SECDED decoder needs one LUT6 less than the SEC one).

To measure it yourself (needs `pip install yowasp-yosys yowasp-nextpnr-ice40`):

```
sbt "runMain ecc.SynthGen"     # Verilog for SEC and SECDED to generated/synth
python scripts/synth.py        # writes results/resources.csv and prints this table
python scripts/chart.py        # draws docs/resources.svg from the csv file
```

## Testing

- A software **reference model** computes the code in a different way than the
  hardware (the XOR of the positions of all set bits is the syndrome), so the
  tests compare two independent implementations.
- For each tested width (1, 4, 8, 11, 16, 26, 32, 57, 64), the encoder output
  is compared with the model, and **every single bit flip** of the code word is
  checked to be corrected, with the syndrome pointing to the flipped bit. Widths
  up to 8 bits are tested exhaustively.
- For SECDED, the encoder is checked to add the correct parity bit, and the
  decoder is checked to correct every single flip and to report **every pair of
  flipped bits** as uncorrectable.
- The **ready/valid** wrappers are tested with **random stalls** (`StallTest`): in
  every cycle the sender has a word and the receiver is ready at random, for
  four different stall patterns, with and without the pipeline register. 300
  words go through, and each word that comes out is compared with the model in
  order. A lost or a repeated word fails the test, and so does a word that
  changes or disappears while the receiver is not ready.
- **Reed-Solomon**: a software model ([ReedSolomonModel.scala](src/test/scala/ecc/rs/ReedSolomonModel.scala))
  does the encoding and decoding in plain Scala. The hardware must give the same data,
  the same number of corrected symbols and the same `uncorrectable` flag for every word:
  every single wrong symbol and every pair of positions of RS(15,11), every error pattern
  of up to 2 symbols for every message of RS(7,3), bursts, random errors for several codes,
  more errors than the code can fix, and random words that are close to no code word.
- **Reed-Solomon with Verilator** ([RsVerilatorTest.scala](src/test/scala/ecc/rs/RsVerilatorTest.scala)): Verilator
  compiles the generated Verilog to C++, which is fast enough to simulate RS(255,239), the biggest code. The default
  simulator is too slow for that, so the other tests stop at RS(31,25). The test compares the RS(255,239) encoder and decoder
  with the model: 0 to 8 wrong symbols (all corrected), three bursts of 57 bits (the longest burst that is always
  corrected), and 9 to 40 wrong symbols (the hardware must do what the model does). It runs in about 2.5 minutes and
  is skipped when Verilator is not installed. ChiselTest needs Verilator 5.48 or older. How it was installed in WSL, and the
  precompiled-header error that had to be worked around, is in [docs/verilator.md](docs/verilator.md).
- **Formal verification** with Z3 (as in the week 10 lecture). For **Hamming** it is
  proved, for every data word and every flip position at once: SEC and SECDED correct every
  single flipped bit, and SECDED reports every pair of flipped bits as uncorrectable
  (widths 4, 8, 11, 16, 32 and 64, [HammingFormalTest.scala](src/test/scala/ecc/HammingFormalTest.scala)).
  For **Reed-Solomon** the proofs are in [RsFormalTest.scala](src/test/scala/ecc/rs/RsFormalTest.scala) and are run one by one, in parallel
  and with no time limit, by [RsFormalProgress.scala](src/test/scala/ecc/rs/RsFormalProgress.scala): a line when a proof starts and ends and a status line
  every 30 seconds. [scripts/z3_shim.py](scripts/z3_shim.py) goes in front of `z3` and logs every step that is sent to it and every answer.
  Result (Z3 5.3.3 on Linux, [results/formal_progress.csv](results/formal_progress.csv)): **44 proofs finished, all proved, none stopped.**
  - the multiplier axioms identity, commutative, distributive, inverse and constant multipliers for every operand in GF(2^2) to GF(2^8), and the
    associativity for GF(2^2) to GF(2^7) (21 seconds for GF(2^5), 4 minutes for GF(2^6), 102 minutes for GF(2^7)),
  - the encoders of RS(7,5) and RS(7,3) only output code words, for every data word,
  - **the RS(7,3) decoder corrects any single wrong symbol** (4.3 hours).

  **No answer from Z3 after more than 5 hours when this was written:** the associativity in GF(2^8), the RS(7,5) decoder, the RS(7,3) decoder with two
  wrong symbols, and the encoder of RS(15,11). The bigger decoders are verified by the tests against the model above, not by proofs. The formal tests
  are not part of the normal test run, start them with `sbt -Dformal=true "testOnly ecc.rs.FormalProgress*"` (needs `z3` on the `PATH`).
- **Around the decoder**: the Reed-Solomon memory has 9 tests (every stored position including the parity, bursts of `t` symbols
  wherever they start, more than `t` wrong symbols, scrubbing, a random mix of 150 operations against a model), the UART has 4 tests
  (loopback), and the codec behind the serial line is driven bit by bit by a simulated computer for RS(7,5), RS(15,11) and, with Verilator,
  RS(31,25) over a damaged channel.
- **The viewer**: `python scripts/digitaljs/build.py --code M,T --selftest` runs the examples of a code in a headless Chrome or Edge and
  compares the circuit with code words that the script computes itself.
- The **ECC memory** is co-simulated (`EccMemoryRandomTest`): 400 cycles of
  random writes, injections and reads, each read compared with a software memory
  built on the model. Errors pile up, so words with several flips are covered too.
- Tests run automatically on every push with GitHub Actions
  ([ci.yml](.github/workflows/ci.yml)).

## Limitations and what is not done

- **No FPGA board.** Everything is simulated (Treadle, Verilator, DigitalJS) and synthesized (Yosys, nextpnr). The Fmax numbers are
  place-and-route results for an iCE40 HX8K, not measurements on a board, and not for the chips of the boards we could borrow. Artix-7 numbers need
  Vivado, which is not installed. What a board needs: a top level with a reset and the pin constraints (the UART codec is generated by
  `RsUartCodecGen`), and a program on the computer that uses the serial port.
- **The Reed-Solomon decoder is formally proved only in one small case.** The 44 finished proofs are about the field arithmetic, the encoders of RS(7,5)
  and RS(7,3), and the RS(7,3) decoder with one wrong symbol. Z3 gave no answer for the other decoder proofs, the encoder of RS(15,11) and the
  associativity of GF(2^8). The decoder is verified by tests against an independent model, up to RS(255,239) with Verilator.
- **More than `t` wrong symbols.** Some patterns decode to another valid code word and the decoder returns wrong data without a warning. This is
  a property of the code. The hardware does exactly what the model does there, which is tested.
- **Speed and size.** The decoder takes one word at a time and searches serially (one position per cycle): `n + 2t + 4` cycles, 275 for RS(255,239).
  The RS(255,239) decoder needs 41,966 LUT4 and does not fit the iCE40 HX8K, the encoder is a full parity matrix with 29,714 LUT4.
- **Shortened codes are done around the hardware.** A decoder that is shortened itself (fewer positions to search) is not built.
- **Simulation and viewer.** The default simulator is too slow for RS(255,239), so Verilator is needed (built from source in WSL, ChiselTest needs 5.48 or
  older). A browser cannot draw the RS(255,239) circuits, and circuits of more than 2,000 elements are drawn only on request. The demo launchers
  (`demos/*.bat`) are for Windows.

## Team

- Stefan Buzu, s260383 ([StefanBuzu](https://github.com/StefanBuzu))
- Igor Cretu ([igorcretu](https://github.com/igorcretu))

The development process (Scrum, sprints, tasks per person) is documented in
[BACKLOG.md](BACKLOG.md).

## Use of AI

We used Claude (an AI assistant) throughout the project. In sprints 1 and 2 it helped to set up the project, implement the MVP
(generator, reference model and tests), implement the SECDED hardware, write documentation and review pull requests. In sprint 5 it
helped with the Reed-Solomon work: the software model, the encoder and decoder, the tests, the synthesis and proof scripts, the demo
programs, the circuit viewer, the serial link and memory, this documentation and the slides.

We decide what to build and we are responsible for what is in the repository. We did not take its results on trust: the hardware is compared with a
second implementation of the code in plain Scala, small codes are tested exhaustively, RS(255,239) is simulated with Verilator, and every number in this
report comes from a script that writes a CSV or a saved run in `docs/demo_runs`, not from an estimate. Where something is not finished
(the decoder proofs, Fmax of the biggest code, a board) the report says so. We reviewed the code, ran the tests, and made sure we understand how it works.

## License

[BSD 2-Clause](LICENSE)
