# ECC Generator

A Chisel generator for error correcting code (ECC) hardware: **Hamming codes** (SEC and SECDED, for any data width) and
**Reed-Solomon codes** (any symbol size from 2 to 8 bits and any number of correctable symbols, up to RS(255,239)).

Memories and communication links occasionally flip bits, for example because of
radiation or noise. An error correcting code adds a few **check bits** to each
data word, so that a flipped bit can be detected and corrected when the word is
read back. This is used in server memory (ECC RAM), caches, space hardware, CDs, QR codes and storage systems.

Instead of writing the encoder and decoder by hand for one size, this
project provides a **generator**: given the data width or the symbol size and the number of
correctable symbols, it computes the code layout and produces the matching encoder and decoder circuits.


## At a glance

- **Team:** Stefan Buzu (s260383, [StefanBuzu](https://github.com/StefanBuzu)) and Igor Cretu ([igorcretu](https://github.com/igorcretu)). 
- **Status:** everything is **simulated and synthesized**. There is **no FPGA board result** yet: the Fmax numbers are place-and-route results for an iCE40 HX8K. 
- **Verified by:** tests against an independent software model, exhaustive tests of small codes, Verilator for RS(255,239), and 44 Z3 proofs (one of them a decoder).


## Quick start



```
sbt test                               # all tests (several minutes)
sbt "runMain ecc.rs.RsGen 4 2"         # Reed-Solomon RS(15,11): Verilog in generated/rs/
demos\2_terminal_demo.bat              # terminal: encode text agile hardware design, flip random 2, decode
demos\1_browser_demo.bat               # the circuits in the browser (DigitalJS), needs Node.js and Python
```

## Status

| Sprint | What | State |
|---|---|---|
| 1 (MVP) | Hamming single error correction (SEC) for any data width, Verilog generation, CI | done |
| 2 | SECDED (also detects double bit errors), error outputs (`corrected`, `uncorrectable`, `syndrome`), reference model and tests | done |
| 3 | Ready/valid wrappers, pipeline option, ECC memory, error injection, random-stall tests, resource and speed measurements, Hamming formal proofs with Z3 | done |
| 4 | **Reed-Solomon** model and hardware:  encoder, decoder , tests up to RS(255,239). A code that corrects wrong *symbols*. | done |
| 5 | Reed-Solomon synthesis script, formal proofs |  done |
| 6 | Circuit viewer in the browser (DigitalJS) for any RS(n,k)| done |
| 7 | Verilator simulation, `RsDemo` and terminal sessions for every code size | done |
| 8 | Final report |  done |


The Hamming generator alone was judged too small for the course, so we went into one strong algorithm instead of more variants.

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
sbt "run 8 16 32"     
sbt test              # all tests
```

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



<!-- ### RS(255,239) or RS(255,223)?

Neither is better, they trade protection against overhead. Both use bytes and a 255 byte word:

| | RS(255,239) | RS(255,223) |
|---|---|---|
| Parity bytes (2t) | 16 | 32 |
| Wrong bytes corrected (t) | 8 | 16 |
| Burst that is always corrected, (t - 1) * 8 + 1 bits | 57 bits | 121 bits |
| Data share of the word | 93.7 % | 87.5 % |
| Parity per data byte | 6.7 % | 14.3 % |

RS(255,223) corrects twice as many bytes for twice the parity, which suits a very noisy link. RS(255,239) wastes less bandwidth on a cleaner channel.  -->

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


### A worked example: RS(255,239), 8 wrong bytes

The code of real standards at its limit (`t = 8`). The data is the text **"agile hardware design"** (21 bytes), sent as a shortened word of 37 bytes: 16 parity + 21 data. 

![RS(255,239): 8 wrong bytes corrected, 9 detected](docs/rs_example255.svg)

**Eight wrong bytes** (positions 0, 6, 7, 8 in the parity and 18, 19, 25, 36 in the text) are corrected:

| Step | Result |
|---|---|
| Syndromes `S0 ... S15` | `f1 7e 4a 87 5e cb d3 b7 a6 db a0 d6 63 e0 c3 c3` (all zero for the sent word) |
| Berlekamp-Massey, 16 steps | length 8, `Lambda(x) = 01 + 8d x + a7 x^2 + 2d x^3 + 85 x^4 + 4e x^5 + 64 x^6 + 3a x^7 + 93 x^8` |
| Chien search, all 255 positions | 8 roots: positions **0, 6, 7, 8, 18, 19, 25, 36**, equal to the degree, so the answer is accepted |
| Forney's formula | the error values `83, ff, 51, 28, a3, 10, 53, 88` |
| Result | each byte XORed with its error value, all 16 syndromes zero, the text is back, 275 clock cycles (`n + 2t + 4`) |

**Nine wrong bytes** are one too many: Berlekamp-Massey again gives a polynomial of degree 8, but the Chien search finds **no root** in the 255 positions, so the verify stage reports
`UNCORRECTABLE` and returns the data as received ("agile har..are d.s.gn"). A decoder does not always notice: in a small code such as RS(15,11) three wrong symbols can be turned into
another valid word, which the hardware did in [docs/demo_runs/rs_15_11.txt](docs/demo_runs/rs_15_11.txt). For a random pattern with more than `t` wrong symbols the chance is roughly
`1 / t!`: about 1 in 2 for `t = 2` and 1 in 40,320 for `t = 8`.

### Encoder

`RsEncoder` takes `k` data symbols and returns the code word of `n = 2^m - 1` symbols (the
`2t` parity symbols first, then the data). The parity is a linear function of the data
over GF(2^m), so every parity symbol is an XOR of constant multiples of the data symbols
(`RsCode.parityMatrix`, computed at elaboration time).

### Decoder

`RsDecoder` decodes one word at a time with a state machine:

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



<!-- ### Design decisions and alternatives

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
(the position of a wrong symbol is known, so a symbol costs one parity symbol instead of two). -->

### Results: resources and speed

Yosys `synth_ice40` (4-input LUTs and flip-flops, Lattice iCE40), Yosys `synth_xilinx` (LUTs of up to 6 inputs, Xilinx 7 series) and nextpnr-ice40 (maximum clock, HX8K).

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

* Fmax is n/a from RS(31,25) up in this table: those designs have more ports than the 206 usable pins of the chip. The next subsection measures it with a serial shell.
* RS(255,239) does not fit the iCE40 HX8K (7,680 LUT4): the decoder needs 41,966, the encoder 29,714 (a full parity matrix of constant multipliers).
* The RS(15,11) decoder runs at 99.6 MHz and needs 23 cycles per word, about 0.23. The largest decoder took about
  6.5 hours in Yosys.

<!-- ### Fmax of the larger codes, through a serial shell

The whole code word on the ports does not fit the pins of a small chip, so `RsEncoderShell` and `RsDecoderShell` ([RsSerialShell.scala](src/main/scala/ecc/rs/RsSerialShell.scala)) shift the
word in and the result out one bit at a time (8 pins). The path through the encoder or decoder is the same, so Fmax is a fair measure, but the flip-flops of the shell are counted too.
`RsUartCodec` (4 pins, 104 clock cycles per bit: 115200 baud at 12 MHz) is the top of the serial link. `sbt "runMain ecc.rs.RsShellGen"`, then `python scripts/synth_fmax.py`; the numbers are in
[results/fmax.csv](results/fmax.csv) and [results/fmax_small.csv](results/fmax_small.csv).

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

* The chip is an iCE40 HX8K, not the board we would use. Artix-7 numbers need Vivado, which we did not have, so they are not measured.
* A design that does not fit the HX8K is placed on a larger ECP5 as a labelled stand-in. "Not finished" means the run was still going when this was written. -->

### Charts of the Reed-Solomon results

![Reed-Solomon: size and speed](docs/rs_resources.svg)

From RS(7,5) to RS(255,239) the encoder grows about 1,350 times and the decoder about 190 times, so the decoder is 10 times the encoder for RS(7,5) and only 1.4 times for RS(255,239). Fmax falls with the size.


![Reed-Solomon codes: protection and cost](docs/rs_codes.svg)

A bigger code protects against longer bursts (1 to 57 bits) and costs less parity per word (29 % to 6.3 %), at the price of the size and time of the decoder.

![Formal proofs with Z3: how long they took](docs/rs_proofs.svg)

The Z3 proofs get much slower as the field grows: the associativity takes 0.4 seconds in GF(2^2), 6,146 seconds in GF(2^7) and has no answer in GF(2^8). The one decoder proof that finished took 4.3 hours.

### What the demos and measurements need

| Tool | Needed for |
|---|---|
| JDK 17 and [sbt](https://www.scala-sbt.org/) | everything |
| Verilator 5.48 or older (in WSL on Windows) | RS(31,25) and bigger in simulation; |
| Python 3 with `pip install yowasp-yosys yowasp-nextpnr-ice40` (and `yowasp-nextpnr-ecp5` for the stand-in chip) | synthesis, Fmax, the browser demo |
| Node.js  | the browser demo |
| Z3 and WSL | only the formal proofs and `demos\3_terminal_rs255_wsl.bat` |



### The terminal demo, shortened codes and bursts

`scripts/rs_terminal.sh --code m,t [--verilator]` simulates the generated encoder and decoder and you type commands: `encode example|random|text ...|bytes ...`, `flip random N` or `flip POS:VALUE`,
`decode`. The codes: 3,1 is RS(7,5), 4,2 RS(15,11), 5,3 RS(31,25), 6,4 RS(63,55), 8,8 RS(255,239). The default simulator is fine up to RS(31,25), RS(255,239) needs `--verilator`
(about 2.5 minutes to start). All five sizes were run: `t` wrong symbols are always corrected, `t + 1` give UNCORRECTABLE. 

```
rs> encode text agile hardware design
code word out  e1 1b 6c fd 43 9e c6 2b b7 61 32 ce 28 9f e5 8e | 61 67 69 6c 65 20 68 61 72 64 77 61 72 65 20 64 65 73 69 67 6e
37 symbols are sent: 16 parity + 21 data. The other 218 data symbols are zeros that are not sent (shortened code RS(37,21)).
rs> flip random 8
rs> decode
decoded text   agile hardware design
result         corrected 8 wrong symbols
```



### Demo: the circuit in the browser (DigitalJS)

`demos\1_browser_demo.bat` builds RS(7,5) to RS(63,55) and starts the pages. RS(255,239) is not in the browser, its circuit is too big to draw. Converting the four sizes takes about 5 seconds the first time; after that the build skips every circuit whose Verilog has not changed, so a second start takes under a second. Drawing is what makes a page slow: the simulation is ready in about 2 seconds, but drawing RS(15,11) blocked the browser for minutes in our headless test. So only the smallest circuit is drawn at once, and the others have a **Draw the circuit** button.

```
sbt "runMain ecc.rs.RsGen 3 1"                                  # Verilog of RS(7,5), in generated/rs
python scripts/digitaljs/build.py --code 3,1 --code 4,2 --serve   # converts the codes and starts a web server on port 8765
python scripts/digitaljs/build.py --code 3,1 --selftest           # optional: checks the circuits in a headless Chrome or Edge
```



- **Encoder page:** the word to send, parity in orange, with a button that copies it, optionally damaged (the wrong symbols in red).
- **Decoder page:** paste the received word, or let the page make a word from a text and damage a number of symbols. It shows what a receiver without the code would read, the decoded
  text and the clock cycles.


### A system around the decoder, in simulation: a memory and a serial link

![The blocks of the design and how they are connected](docs/rs_system.svg)

Two systems are built around the decoder and tested in simulation.

**Reed-Solomon memory**  stores every word as a code word: `write`, `read` (data, number of corrected symbols, `uncorrectable`), `inject` (damages one stored
symbol) and an optional `scrub` that writes the corrected word back. 

**UART link**: the codec behind a serial line (8N1, protocol above). The tests drive `rx` and `tx` bit by
bit with a simulated computer for RS(7,5), RS(15,11) and, with Verilator, RS(31,25) over a damaged channel. `RsUartHost` sends a text over the simulated line and damages it with bursts: RS(15,11), 116 bytes, 22 words, 21 restored and the last one flagged.



## Testing

Each layer is compared with something independent of the hardware: a model, a table, or a proof.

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

- **Verilator** runs RS(255,239) in about 2.5 minutes (0 to 8 wrong symbols corrected, bursts of 57 bits, and the hardware equals the model above that). Needs Verilator 5.48 or older.
- **Formal proofs** with Z3: 44 finished, all proved.
- Tests run on every push with GitHub Actions ([ci.yml](.github/workflows/ci.yml)).


## Limitations and what is not done

- **No FPGA board.** Everything is simulated and synthesized. Fmax is a place-and-route result for an iCE40 HX8K, not a measurement on a board. 
- **More than `t` wrong symbols.** Some patterns decode to another valid code word with no warning. This is a property of the code, the hardware does what the model does.
- **Speed and size.** One word at a time and a serial search: `n + 2t + 4` cycles (275 for RS(255,239)). 
- **Simulation and viewer.** The default simulator viewer (DigitalJS) is too slow for RS(255,239). 




## Use of AI

We used Anthropic Claude during the project.

| Part | What the AI did | What we checked |
|---|---|---|
|  Hamming and SECDED |  the tests and the documentation; review of pull requests | the tests, and the hardware compared with the model |
| Reed-Solomon model and hardware | first drafts of the field arithmetic, encoder, decoder and tests | every hardware test compares with a second implementation in plain Scala; exhaustive tests of RS(15,11) and RS(7,3) |
| Synthesis, Fmax and charts | scripts that run Yosys and nextpnr, and the chart and diagram scripts | the numbers in the README come from the CSV files the scripts write|
| Formal proofs | the Z3 wrapper and the proof runner | 44 finished proofs|
| Readme | the first drafts of the README along with formating in Markdown | the worked examples were computed separately in Python and compared with the hardware runs |




