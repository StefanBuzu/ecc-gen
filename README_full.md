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


## Contents

1. [Status](#status)
2. [Hamming and SECDED](#hamming-and-secded)
3. [Reed-Solomon](#reed-solomon): [where it is used](#where-reed-solomon-is-used), [how it works](#how-reed-solomon-works), [a worked example](#a-worked-example-rs75), [a bigger one](#a-bigger-example-rs1511-two-and-three-wrong-symbols), [the biggest](#an-even-bigger-example-rs255239-8-wrong-bytes),
   [encoder](#encoder), [decoder](#decoder), [interfaces](#interfaces-and-parameters), [design decisions](#design-decisions-and-alternatives),
   [results](#results-resources-and-speed), [charts](#charts-of-the-reed-solomon-results), [demos](#start-the-demos-with-one-click-windows), [system](#a-system-around-the-decoder-in-simulation-a-memory-and-a-serial-link)
4. [Structure](#structure)
5. [Testing](#testing), [Reproducing the numbers](#reproducing-the-numbers)
6. [Limitations](#limitations-and-what-is-not-done), [Future work](#future-work), [Lessons learned](#lessons-learned)
7. [Course concepts used](#course-concepts-used), [Team](#team), [Use of AI](#use-of-ai), [License](#license)

## Status

| Sprint | What | State |
|---|---|---|
| 1 (MVP) | Hamming single error correction (SEC) for any data width | done |
| 2 | SECDED (also detects double bit errors), error outputs | done |
| 3 and 4 | Ready/valid wrappers, pipeline option, ECC memory, resource and speed measurements, formal proofs of the Hamming code | done |
| 5 | **Reed-Solomon**: a code that corrects wrong *symbols*, so also bursts of bit errors. Model, encoder, decoder, tests up to RS(255,239), synthesis, demos in the browser and the terminal, a memory and a serial link around the decoder, formal proofs. See [Reed-Solomon](#reed-solomon) | done, with the limits in [Limitations](#limitations-and-what-is-not-done) |

The Hamming generator alone was judged too small for the course, so we went into one strong algorithm instead of more variants.

Sprint 5 in detail, from the commit history (the backlog items of [BACKLOG.md](BACKLOG.md); the commits are the record of the work):

| Item | What | State | Commits (first to last) |
|---|---|---|---|
| 21 | GF(2^m) arithmetic and the Reed-Solomon model in Scala | done | 4e891c3, d1be860, c660c75 |
| 22 | Field arithmetic as hardware, tested exhaustively | done | cc30333, 4f01eed |
| 23 | Encoder with ready/valid, compared with the model | done | 514f144, 6ef21ae |
| 24 | Decoder: syndromes, inversionless Berlekamp-Massey, Chien search, Forney, verify | done | a03e5bb, 33a901e, 378a3d7 |
| 25 | Resources and speed from Yosys and nextpnr, resumable script | done | 847c68f, c51dbc2 |
| 26 | Burst demo: text, noisy channel, decoder | done | fa8f6d3 |
| 27 | README section for Reed-Solomon | done | b4f7368 |
| 28 | Formal proofs with Z3 | partly: 44 proofs finished, the others have no answer | c577b8a, 633f769, f814689 |
| 29 | Pull requests, review, final slides | open | merges of PR #19 to #33 |
| 30 | RS(255,239) simulated with Verilator | done | a4a7244, 8507a6f |
| 31 | Terminal and text demo for every size | done | 4287988, bc61df8, 069862a |
| 32 | Reed-Solomon memory with scrubbing and tests | done | a8605ee, 419939d |
| 33 | UART link with the Reed-Solomon codec | done | 6946950, acad046 |
| 34 | Fmax of the larger codes through a serial shell | partly: the RS(255,239) decoder shell was not finished | ca7052c, 24ff9e7 |
| 35 | One-click demos (bat files) and the circuit viewer | done | ca7052c, 2df6d22, 849f2dd |

The commits of Sprint 5 are all from 29 and 30 November 2026. No work after Sprint 5 is in the history.

See [BACKLOG.md](BACKLOG.md) for the tasks of every sprint.

## Hamming and SECDED 

The first version of the generator, kept short because the project went on to Reed-Solomon. A **Hamming code** puts the check bits at the positions that are powers of two
(1, 2, 4, 8, ...) and the data bits in the others. Check bit `ci` is the XOR of all positions whose number has bit `i` set. When decoding, the failing checks form a binary
number, the **syndrome**, which is the position of the flipped bit (0 means no error), and the decoder flips that bit back. **SECDED** adds one overall parity bit, so two flipped bits are
detected (`uncorrectable`) instead of being "corrected" into wrong data. This is the code of ECC RAM: 64 data bits are stored as 72. For 8, 16, 32 and 64 data bits the code
word has 12, 21, 38 and 71 bits (SEC), one more with SECDED.

| Flipped bits | SEC | SECDED |
|--------------|-----|--------|
| 0 | no flags | no flags |
| 1 | fixed, `corrected` | fixed, `corrected` |
| 2 | usually not detected: the wrong bit is "fixed", `data` is wrong | **detected**: `uncorrectable`, `data` is not touched |
| 3 or more | no guarantee | no guarantee |

The decoder outputs are `data`, `corrected`, `uncorrectable` and `syndrome` (only meaningful when `corrected` is set). With three or more flipped bits neither variant can be trusted,
which is why the project went on to Reed-Solomon.

```
sbt "run 8 16 32"     # Verilog for the data widths 8, 16 and 32 (default 8, 32, 64), SEC and SECDED, in generated/sec and generated/secded
sbt test              # all tests
```

```scala
val code = HammingCode(32)                                           // SEC layout for 32 data bits (38 bit code word)
val enc = Module(new HammingEncoder(code))                           // io.data -> io.codeword
val dec = Module(new HammingDecoderDecoupled(code, pipeline = true)) // ready/valid ports, optional register stage
```

Also built: ready/valid wrappers (`HammingEncoderDecoupled`, `HammingDecoderDecoupled`) with an optional pipeline register, and `EccMemory(depth, dataWidth, secded)`, which encodes on write and
decodes on read, with error injection (`injectEn`, `injectAddr`, `injectMask`) to flip bits of a stored word on purpose. Synthesis on an iCE40 (Yosys, nextpnr, numbers in
[results/resources.csv](results/resources.csv)): the decoder is two to four times the size of the encoder, and SECDED costs about 7 to 29 % more LUT4 in the decoder.

![Hardware used and speed, SEC vs SECDED](docs/resources.svg)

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

### Where Reed-Solomon is used

Every use below is the same idea in a different size. The sizes of CD, DVD and the QR levels were checked against public sources
while writing this report. The DVB and RS(255,223) sizes are the standard values and were not looked up again, check them before citing.

| Use | Code | What it protects against |
|---|---|---|
| CD | CIRC: two RS codes on bytes, RS(32,28) and RS(28,24), with an interleaver between them | scratches (bursts): the interleaver spreads a burst over many words |
| DVD | RS product code: RS(182,172) along the rows and RS(208,192) along the columns of a block | scratches, every word is checked twice |
| Blu-ray | built on Reed-Solomon (a long-distance code and a burst indicator subcode), sizes not given here | scratches and dirt |
| QR code | RS over GF(256), levels L, M, Q, H restore about 7, 15, 25 and 30 % of the code words | a damaged or covered code, a logo in the middle |
| Digital TV (DVB) | RS(204,188), a shortened RS(255,239), 16 parity bytes | noise on the radio or cable link |
| Space links | RS(255,223), 32 parity bytes | very noisy links where a lost word is expensive |
| RAID 6, cloud storage | RS over GF(2^8): 2 parity blocks (RAID 6), 17 data + 3 parity shards (Backblaze) | failed disks and nodes |
| Server memory | chipkill: one symbol is one DRAM chip, so a failed chip is one correctable error | a whole failed memory chip |

Plain ECC RAM is Hamming SECDED, the first version of this project. SSDs mostly use other codes (BCH and LDPC), so they are not in the table.

### RS(255,239) or RS(255,223)?

Neither is better, they trade protection against overhead. Both use bytes and a 255 byte word:

| | RS(255,239) | RS(255,223) |
|---|---|---|
| Parity bytes (2t) | 16 | 32 |
| Wrong bytes corrected (t) | 8 | 16 |
| Burst that is always corrected, (t - 1) * 8 + 1 bits | 57 bits | 121 bits |
| Data share of the word | 93.7 % | 87.5 % |
| Parity per data byte | 6.7 % | 14.3 % |

RS(255,223) corrects twice as many bytes for twice the parity, which suits a very noisy link. RS(255,239) wastes less bandwidth on a cleaner channel. 

### How Reed-Solomon works

The five steps, without the proofs:

1. **Symbols in a finite field.** A symbol is `m` bits, a number from 0 to `2^m - 1`. The symbols form the field GF(2^m): **adding** two symbols is a XOR,
   **multiplying** is done with the powers of a number `alpha`. Every non-zero symbol is `alpha^i` for one `i`, so a product is a sum of exponents, which the
   generator turns into tables. Multiplying by a *constant* is a fixed set of XORs, so the encoder needs no multiplier circuit. The field is built from a primitive polynomial:

   | m | 2 | 3 | 4 | 5 | 6 | 7 | 8 |
   |---|---|---|---|---|---|---|---|
   | polynomial | x^2+x+1 | x^3+x+1 | x^4+x+1 | x^5+x^2+1 | x^6+x+1 | x^7+x^3+1 | x^8+x^4+x^3+x^2+1 |

2. **A code word is a polynomial.** The `n = 2^m - 1` symbols are the coefficients of `c(x)`. A word is a code word when `c(x)` is divisible by the **generator polynomial**
   `g(x) = (x - alpha^b)(x - alpha^(b+1)) ... (x - alpha^(b+2t-1))`, so `c(alpha^j) = 0` for the `2t` roots. The first root `b` is a parameter, the default is 1.
3. **Encoding is a division.** The data `d(x)` is shifted up by `2t` places and the remainder of the division by `g(x)` is the **parity**. Then `c(x)` is the parity followed
   by the data, which is unchanged (a *systematic* code). The division is linear, so every parity symbol is a XOR of constant multiples of the data symbols, a fixed
   XOR network in hardware (`RsCode.parityMatrix`).
4. **Decoding finds the errors.** The received word is `r(x) = c(x) + e(x)`, where `e(x)` has a non-zero coefficient at every wrong symbol. The **syndromes** `r(alpha^j)` are
   `e(alpha^j)` because the code word part is zero. All zero means no errors. Otherwise:
   - the **error locator polynomial** `Lambda(x)` has one root for every wrong position. **Berlekamp-Massey** finds it from the `2t` syndromes in `2t` iterations,
   - the **Chien search** tries every position and checks whether it is a root of `Lambda`,
   - **Forney's formula** gives the size of the error at each found position, and a XOR repairs the symbol.
5. **Why `2t` parity symbols for `t` errors.** Every wrong symbol has two unknowns, its position and its value, and every syndrome is one equation. So `t` wrong
   symbols need `2t` equations. If the word has more than `t` wrong symbols the equations have no answer that fits, and the decoder notices (`uncorrectable`), or,
   for some patterns, finds another valid code word and returns wrong data. That is a property of the code, not of this design.


### An even bigger example: RS(255,239), 8 wrong bytes

The code of real standards, at its limit: `t = 8`, so up to 8 of the 255 bytes can be wrong. GF(2^8) with `x^8 + x^4 + x^3 + x^2 + 1`, first root `alpha^1`, 16 parity bytes. The data is the
text **"agile hardware design"**, 21 bytes, sent as a shortened word of 37 bytes (the other 218 data bytes are zeros that are not sent). Everything below was calculated separately in
Python and **is the same as the hardware's** in [docs/demo_runs/rs_255_239_text.txt](docs/demo_runs/rs_255_239_text.txt): the parity, the error positions and values, and the result.

![RS(255,239): 8 wrong bytes corrected, 9 detected](docs/rs_example255.svg)

**Eight wrong bytes.** The channel damages positions 0, 6, 7, 8 (parity bytes) and 18, 19, 25, 36 (text bytes). The received word is
`62 1b 6c fd 43 9e 39 7a 9f 61 32 ce 28 9f e5 8e | 61 67 ca 7c 65 20 68 61 72 37 77 61 72 65 20 64 65 73 69 67 e6`.

| Step | Result |
|---|---|
| Syndromes `S0 ... S15` = `r(alpha^1) ... r(alpha^16)` | `f1 7e 4a 87 5e cb d3 b7 a6 db a0 d6 63 e0 c3 c3` (16 equations, all zero for the sent word) |
| Berlekamp-Massey, 16 steps | length 8, `Lambda(x) = 01 + 8d x + a7 x^2 + 2d x^3 + 85 x^4 + 4e x^5 + 64 x^6 + 3a x^7 + 93 x^8` (a polynomial of degree 8 with 8 roots, one per wrong byte) |
| Chien search, all 255 positions | 8 roots: positions **0, 6, 7, 8, 18, 19, 25, 36**, the degree is 8, so the answer is accepted |
| Forney's formula | the error values `83, ff, 51, 28, a3, 10, 53, 88` |
| Repair | each of the 8 bytes is XORed with its error value |
| Check | all 16 syndromes of the result are zero, the text reads **"agile hardware design"** again |

The hardware needed 275 clock cycles (`n + 2t + 4 = 255 + 16 + 4`) and reported `corrected 8 wrong symbols`. All 255 positions are searched, also for a word that was shortened.

**Nine wrong bytes, one more than the code can correct.** The damage is at positions 0, 1, 2, 5, 9 (parity) and 25, 26, 32, 34 (text). The syndromes are not zero and Berlekamp-Massey again ends with length 8
and a polynomial of degree 8, but **the Chien search finds no root at all** in the 255 positions. A polynomial that is supposed to have 8 roots and has none cannot be an error locator, so the verify stage reports `UNCORRECTABLE` and
returns the data as received: "agile har..are d.s.gn". This is the other outcome of "more than `t` wrong symbols": here the decoder notices.

**Why the big code notices and the small one did not.** In the RS(15,11) example three wrong symbols were turned into a different valid word. For a random pattern with more than `t` wrong symbols, the chance that the decoder lands on
another code word is roughly `1 / t!` (a standard estimate, not measured here): about 1 in 2 for `t = 2`, and about 1 in 40,320 for `t = 8`. So the larger the code, the more likely it is that too many errors are reported. It is
still not impossible, and no Reed-Solomon decoder can rule it out.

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

![The five stages of the decoder](docs/rs_decoder.svg)

### Interfaces and parameters

`RsCode(m, t, firstRoot = 1)` is plain Scala and describes the code. Everything else is built from it:

| Value | Meaning |
|---|---|
| `m`, `t`, `firstRoot` | symbol size (2 to 8), correctable symbols, first root `alpha^firstRoot` of the generator polynomial |
| `n`, `k`, `parity` | `2^m - 1`, `n - 2t`, `2t` |
| `generator` | the coefficients of `g(x)`, lowest first |
| `parityOf(data)`, `parityMatrix` | the parity of a data word by long division, and the same as a matrix of constants (what the encoder uses) |

| Module | Ports | Behaviour |
|---|---|---|
| `RsEncoder(code)` | `in`: `Decoupled(Vec(k, UInt(m)))`, `out`: `Decoupled(Vec(n, UInt(m)))` | the code word (parity symbols 0 to 2t-1, then the data) comes out one cycle later; takes the next word when empty or when `out.ready` |
| `RsDecoder(code)` | `in`: `Decoupled(Vec(n, UInt(m)))`, `out`: `Decoupled(RsDecoded)` | one word at a time, `n + 2t + 4` cycles; `RsDecoded` has `data` (k symbols), `errors` (number of corrected symbols) and `uncorrectable` |
| `RsMemory(code, depth, scrub)` | `write`, `read`, `readData`, `inject`, all `Decoupled` | stores code words, one operation at a time, the decoder corrects on read, `inject` XORs a value into one stored symbol (only when idle), `scrub` writes the corrected word back |
| `RsUartCodec(code, clocksPerBit)` | `rx`, `tx` | the serial protocol below |

Serial protocol of `RsUartCodec` (every byte is one symbol, only the low `m` bits are used): the computer sends `I` and gets `m, t, n, k`; sends `E` and `k` data symbols and
gets the `n` symbols of the code word, parity first; sends `D` and `n` symbols and gets one status byte (the number of corrected symbols, bit 7 set if the word is
uncorrectable) and the `k` data symbols. Any other byte is answered with `?`.

How to generate Verilog (the files go to `generated/`):

| What | Command |
|---|---|
| encoder and decoder of a code | `sbt "runMain ecc.rs.RsGen m t [firstRoot]"` |
| a memory | `sbt "runMain ecc.rs.RsMemoryGen m t depth [scrub]"` |
| the serial codec | `sbt "runMain ecc.rs.RsUartCodecGen m t clocksPerBit"` (clock frequency divided by the baud rate) |
| the synthesis inputs | `sbt "runMain ecc.rs.RsSynthGen"` and `sbt "runMain ecc.rs.RsShellGen"` |

### Design decisions and alternatives

| Decision | Why | What it costs |
|---|---|---|
| Inversionless Berlekamp-Massey | no divider in the hardware, one multiplication more per step | a few more multipliers |
| Serial Chien search, one position per cycle | the area stays small, the Forney division is one table lookup | `n` cycles per word (275 for RS(255,239)) |
| One word at a time | simple control, easy to verify | no overlap of words, the next word waits |
| A `verify` stage | the decoder checks its own result and reports `uncorrectable` instead of a clean answer for a word it could not fix | one cycle |
| Encoder as a full parity matrix | simple, one cycle, easy to compare with the model | big for large codes: 29,714 LUT4 for RS(255,239) |
| Ready/valid on every module | the same interface as the Hamming blocks, so the memory and the serial link reuse it | a few registers |
| Parity first, data after | the same layout for every size, the data stays unchanged | none |
| Shortening around the hardware | one hardware for all message lengths | the decoder still goes through all `n` positions |

**Alternatives we did not build**, so there are no numbers for them. They are the next steps if speed or size matters:
a parallel Chien search (several positions per cycle, faster and bigger), an LFSR encoder (one data symbol per cycle, much smaller than the matrix),
a pipelined decoder that works on several words at once, a hardware shortened decoder that skips the positions that are never sent, and erasure decoding
(the position of a wrong symbol is known, so a symbol costs one parity symbol instead of two).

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

### Charts of the Reed-Solomon results

Drawn from the CSV files by `python scripts/chart_rs.py` (standard library only, like `scripts/chart.py` for the Hamming chart).

![Reed-Solomon: size and speed](docs/rs_resources.svg)

The encoder grows from 22 LUT4 (RS(7,5)) to 29,714 (RS(255,239)), about 1,350 times, the decoder from 223 to 41,966, about 190 times. So the decoder is
10 times the size of the encoder for RS(7,5) and only 1.4 times for RS(255,239): the encoder is a full parity matrix of constant multipliers and grows with
`k * 2t`. Fmax falls with the size, the decoder shell from 143 MHz (RS(7,5)) to 56 MHz (RS(63,55)).

![Reed-Solomon decoder: time for one word](docs/rs_latency.svg)

The cycles per word are `n + 2t + 4`, so they grow linearly with the length of the word: 13, 23, 41, 75 and 275. At the Fmax of the decoder shell this is an estimated
0.09 microseconds for RS(7,5) and 1.3 microseconds for RS(63,55). There is no Fmax for the RS(255,239) decoder yet, so no time for it.

![Reed-Solomon codes: protection and cost](docs/rs_codes.svg)

A bigger code protects against longer bursts (1 bit for RS(7,5), 57 bits for RS(255,239)) and costs less parity per word (29 % against 6.3 %). The price is the
size and the time of the decoder above.

![Formal proofs with Z3: how long they took](docs/rs_proofs.svg)

The time of the Z3 proofs grows steeply: the associativity of the multiplier takes 0.4 seconds in GF(2^2), 21 seconds in GF(2^5) and 6,146 seconds (1.7 hours)
in GF(2^7), and has no answer in GF(2^8). The RS(7,3) decoder, the one decoder proof that finished, took 15,517 seconds (4.3 hours).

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

**Bursts.** `RsDemo` is the text version of this: `sbt "Test/runMain ecc.rs.RsDemo --code 8,8 --verilator Hello"` sends a text through the encoder, a channel that flips a burst of
neighbouring bits in every word, and the decoder, and prints the sent, damaged and restored text. Bursts of up to `(t - 1) * m + 1` bits (57 bits for RS(255,239)) are always
corrected, the last word gets a burst that is too long. The default run (RS(15,11), 19 words, 57 bits flipped in bursts):

```
Plain, after channel: Rits flip. Er2or correctinc codes fi?d 4hem ?nd put zhem badk, even w`?n severa? in a ?ow are wsong.
With RS, decoded:     Bits flip. Error correcting codes find them and put them back, even when several in a row are wrong&
word 19: burst of 9 bit(s) at bit 38, 3 symbol(s) wrong -> corrected 2 symbol(s), data NOT restored
18 of 19 words restored. Every burst of up to 5 bits is corrected, it touches at most 2 symbols.
```

The 19th burst is too long for `t = 2`: the decoder either reports the word as uncorrectable or, for some patterns, returns a wrong word without a warning (the `&` at the end). No
Reed-Solomon decoder can avoid the second case.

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

![The blocks of the design and how they are connected](docs/rs_system.svg)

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

| Files | Content |
|------|---------|
| [HammingCode](src/main/scala/ecc/HammingCode.scala), [Hamming](src/main/scala/ecc/Hamming.scala), [HammingDecoupled](src/main/scala/ecc/HammingDecoupled.scala), [EccMemory](src/main/scala/ecc/EccMemory.scala) | Hamming: the code layout (plain Scala), the Chisel encoder and decoder, the ready/valid wrappers, the ECC memory |
| [rs/GaloisField](src/main/scala/ecc/rs/GaloisField.scala), [rs/GfHardware](src/main/scala/ecc/rs/GfHardware.scala), [rs/RsCode](src/main/scala/ecc/rs/RsCode.scala) | GF(2^m) in software and as hardware (multiplier, constant multiplier, inverse), the code layout: generator polynomial and parity matrix |
| [rs/RsEncoder](src/main/scala/ecc/rs/RsEncoder.scala), [rs/RsDecoder](src/main/scala/ecc/rs/RsDecoder.scala) | The Reed-Solomon encoder and decoder (Berlekamp-Massey, Chien search, Forney), with the Verilog emitters |
| [rs/RsMemory](src/main/scala/ecc/rs/RsMemory.scala), [Uart](src/main/scala/ecc/Uart.scala), [rs/RsUartCodec](src/main/scala/ecc/rs/RsUartCodec.scala) | The memory of code words, the UART, and the codec behind a serial line |
| [rs/RsSerialShell](src/main/scala/ecc/rs/RsSerialShell.scala), [rs/RsSynthGen](src/main/scala/ecc/rs/RsSynthGen.scala) | Few-pin wrappers and Verilog generators for the synthesis runs |
| [src/test/scala/ecc](src/test/scala/ecc), [ReedSolomonModel](src/test/scala/ecc/rs/ReedSolomonModel.scala) | All tests, the software models are the reference; the demo programs `RsTerminal`, `RsDemo` and `RsUartHost` are there too |
| [scripts/](scripts) | Synthesis (`synth*.py`), charts and diagrams (`chart*.py`, `diagram_rs.py`), the terminal launcher, the Z3 wrapper, the circuit viewer (`digitaljs/`) |
| [demos/](demos), [results/](results), [docs/](docs) | The bat files that start the demos, the measured numbers as CSV, the charts, diagrams and saved demo runs |

The generator separates *what* the code looks like (`HammingCode`, `RsCode`) from the hardware that implements it.

## Testing

The tests are organised in layers, from the arithmetic up to the system. Each layer is compared with something independent of the hardware: a model, a table, or a proof.

| Layer | Test files | What is checked | Against |
|---|---|---|---|
| Field arithmetic (software) | `GaloisFieldTest` | tables, axioms for every element of GF(2^4), inverse and division | the definitions |
| Field arithmetic (hardware) | `GfHardwareTest` | the multiplier, the constant multiplier and the inverse for every pair of GF(2^4), GF(2^3), GF(2^5), random pairs of GF(2^8) | the software field |
| Reed-Solomon model | `ReedSolomonEncoderTest`, `ReedSolomonDecoderTest` | generator polynomial, systematic code words, zero syndromes, every single and double error of RS(15,11), every pattern up to `t` in RS(7,3) | the maths |
| Encoder hardware | `RsEncoderHardwareTest` | RS(7,3), RS(15,11), RS(15,9), RS(31,25) with first root 0, RS(63,55), random stalls | the model |
| Decoder hardware | `RsDecoderHardwareTest` | clean words, every single error, every pair, bursts over two symbols, more errors than `t`, random words | the model |
| The biggest code | `RsVerilatorTest` | RS(7,5), RS(255,239) encoder and decoder, 0 to 8 and 9 to 40 wrong symbols, bursts of 57 bits | the model, with Verilator |
| Memory | `RsMemoryTest`, `EccMemoryTest`, `ErrorInjectionTest`, `EccMemoryRandomTest` | every stored position, bursts, scrubbing, random mixes, injection | a software memory |
| Serial link | `UartTest`, `RsUartCodecTest` | bit timing, back to back bytes, wrong stop bit, the commands, a damaged channel | the model, a simulated computer |
| Hamming | `HammingTest`, `SecdedTest`, `DecoderModelTest`, `StallTest`, `PipelineTest`, `DecoupledTest`, `SynthTopTest`, `GeneratorTest` | layout, every single flip, every pair, handshake, pipeline | a model |
| Proofs | `HammingFormalTest`, `RsFormalTest`, `RsFormalProgress` | see the formal bullet below | Z3 |

- **Hamming**: a reference model computes the code in a different way (the XOR of the positions of all set bits is the syndrome). For the widths 1 to 64 every single bit flip is
  checked to be corrected, with SECDED every pair of flips is reported as uncorrectable, and the ready/valid wrappers and the pipeline option are tested with random stalls.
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
- Tests run automatically on every push with GitHub Actions
  ([ci.yml](.github/workflows/ci.yml)).

## Reproducing the numbers

Every number in this report comes from a command and a file. The CSV files are in `results/`, the charts in `docs/`.

| Result | Command | Output |
|---|---|---|
| Hamming resources and speed | `sbt "runMain ecc.SynthGen"`, `python scripts/synth.py`, `python scripts/chart.py` | `results/resources.csv`, `docs/resources.svg` |
| Reed-Solomon resources and speed | `sbt "runMain ecc.rs.RsSynthGen"`, `python scripts/synth_rs.py` | `results/resources_rs.csv` |
| Fmax of the larger codes | `sbt "runMain ecc.rs.RsShellGen"`, `python scripts/synth_fmax.py` | `results/fmax.csv`, `results/fmax_small.csv` |
| Reed-Solomon charts and diagrams | `python scripts/chart_rs.py`, `python scripts/diagram_rs.py` | `docs/rs_*.svg` |
| All tests | `sbt test` (also on every push, [ci.yml](.github/workflows/ci.yml)) | the test report |
| RS(255,239) and the serial link with Verilator | the Verilator tests of `sbt test` inside WSL or Linux, see [docs/verilator.md](docs/verilator.md) | the test report |
| Formal proofs | `sbt -Dformal=true "testOnly ecc.rs.FormalProgress*"` (also [formal.yml](.github/workflows/formal.yml), started by hand) | `generated/formal_progress.csv`, copied to `results/formal_progress.csv` |
| Demo sessions | the bat files in [demos/](demos), or `scripts/rs_terminal.sh --code M,T --verilator` | [docs/demo_runs/](docs/demo_runs) |
| The text over the serial line | `sbt "Test/runMain ecc.rs.RsUartHost --code 4,2 --cpb 868 --verilator"` | [docs/demo_runs/uart_rs_15_11.txt](docs/demo_runs/uart_rs_15_11.txt) |

Rough times on a laptop: the Reed-Solomon tests of `sbt test` take several minutes (the serial link tests are the slowest), the RS(255,239) Verilator test about 2.5 minutes, the synthesis of RS(255,239) hours
(the decoder about 6.5 hours with the Xilinx pass), the Fmax run of the biggest shells hours, and the longest formal proof so far 4.3 hours.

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

## Future work

In the order we would do it:

1. **Run it on a board.** The serial codec for RS(15,11) needs about 1,000 LUT4, which should fit the 8,000 logic elements of the MAX1000 board (not tried). It needs a top
   level with a reset, the pin file, and a PC program that uses the serial port instead of the simulated one. At 12 MHz and 115200 baud that is 104 clock cycles per bit.
2. **Fmax on the real chips.** Run the shells through Vivado for the Artix-7 boards and through Quartus for the MAX 10.
3. **A smaller encoder** (LFSR, one symbol per cycle) and **a faster decoder** (parallel Chien search, several words in flight).
4. **More proofs.** The unfinished decoder proofs with another solver, or for the pieces of the decoder (one stage at a time) instead of the whole.
5. **Erasures and interleaving**, as in the CD code: known bad symbols cost half as much parity, and an interleaver turns a long burst into a few short ones.
6. **RS(255,223)** and the other sizes of the standards, with tests, and the shortened sizes (RS(204,188)) as ready-made configurations.

## Lessons learned

- **Stacked pull requests.** The Reed-Solomon work was split into 12 pull requests (#23 to #34) that were each merged into the branch below them, not into `main`. All of them showed as
  merged, but `main` did not have the hardware, the demos or this README until the last step. Merge into `main`, or change the base branch before merging.
- **Proofs without a time limit, and a log.** The first formal runs had time limits and gave no information. Running every proof on its own, without a limit, with a line when it
  starts and ends and a wrapper that logs what Z3 is sent, showed which proofs finish. Z3 5.3.3 on Linux finished proofs that 5.1.0 on Windows had not.
- **The simulator decides what can be tested.** The default simulator is too slow for RS(255,239), and slow already for the serial link: a text of 8 bytes through the RS(15,11) codec took about 2 minutes. Verilator can, but ChiselTest needs 5.48 or older and the
  big design needed a workaround in the installed Verilator ([docs/verilator.md](docs/verilator.md)).
- **A circuit viewer must not freeze.** DigitalJS blocked the browser for minutes on the RS(31,25) decoder, 2,453 elements. The page now shows the inputs first and draws the circuit only on request.
- **Pins limit what can be measured.** The whole code word on the ports does not fit the pins of a small FPGA, so Fmax from RS(31,25) up could not be placed. The serial shell fixed that without changing the design.
- **Long runs need care.** Synthesis of the largest decoder takes hours and cannot be predicted from the smaller ones. Write the result of every step to a file when it is done, make the run resumable, and keep the machine awake.
- **Say what is not measured.** Vivado was not available, so there are no Artix-7 numbers, and a larger ECP5 was used only as a labelled stand-in.

## Course concepts used

| Concept from the course | Where it is in the project |
|---|---|
| A generator, not just hardware | `HammingCode` and `RsCode` compute the layout, the constants and the widths from parameters; one command writes the Verilog for any size |
| Scala for the generator, Chisel for the hardware | the field tables, the generator polynomial and the parity matrix are plain Scala at elaboration time; `RsEncoder` and `RsDecoder` are Chisel |
| Type parameters and `Decoupled` | ready/valid ports on every encoder, decoder, memory and the pipeline option |
| Golden model and co-simulation | `ReedSolomonModel` and the Hamming reference model; every hardware test compares with it |
| Test-driven development, random tests | exhaustive tests of small codes, random stalls, random mixes of writes, damages and reads |
| Continuous integration | GitHub Actions runs `sbt test` on every push; the proofs have their own workflow |
| Formal verification with Z3 | proofs for Hamming (all widths 4 to 64) and for Reed-Solomon (the field, the encoders and one decoder) |
| Scrum | [BACKLOG.md](BACKLOG.md): sprints, tasks per person, pull requests with review |
| Open source tools and a licence | Yosys, nextpnr, Verilator, DigitalJS; BSD 2-clause |
| Stating the use of AI | the section "Use of AI" |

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
