# Product Backlog

Ordered by priority. Items move to a sprint at sprint planning (start of each
sprint). At the sprint review (end of each sprint) we tick off what is done and
move unfinished items back to the backlog.

- Team: Stefan Buzu, Igor Cretu
- Sprint length: 2 weeks, weekly meeting
- Size: **S** = a few hours, **M** = about a day, **L** = several days
- Dates are approximate (week 13 = final presentation and demo, the exam)

One person writes the hardware and the other one writes the tests for it, so
every feature is checked by someone who did not write it. Every change goes
through a pull request into `main`, and CI must pass before merging.

## Sprint 1 (MVP), done

- [x] Code layout for any data width (`HammingCode`)
- [x] Generated Hamming SEC encoder and decoder
- [x] Software reference model
- [x] Tests for many widths, all single bit errors corrected
- [x] Verilog generation from the command line
- [x] CI with GitHub Actions

## MVP presentation

**Stefan:**
- [x] 0.1 Fill in the team names in the README (S)
- [ ] 0.2 Add our group (topic + repo link) to the course Google Doc (S)
- [ ] 0.3 Slides: the problem (bits flip), how a Hamming code works with a small 4-bit example, what our generator does (M)

**Igor:**
- [x] 0.4 Accept the GitHub invite, clone the repo, run `sbt test` and `sbt run` (S)
- [ ] 0.5 Slides: demo (tests running, generated Verilog), how we test, backlog and plan (M)

**Together:**
- [ ] 0.6 Practice the presentation once (S)

## Sprint 2: SECDED and error outputs, done

**Stefan** (hardware):
- [x] 1 SECDED layout: `secded` parameter in `HammingCode`, extra overall parity bit as MSB (S) (#2)
- [x] 2 SECDED encoder: add the overall parity bit (S) (#3)
- [x] 3 Decoder error outputs: `corrected`, `uncorrectable`, `syndrome` (error position) (M) (#4)
- [x] 4 README: explain SECDED and the decoder outputs, add a figure (SVG) (M) (#4)

**Igor** (tests):
- [x] 5 Reference model: SECDED encode and decode in the test model (M) (#7)
- [x] 6 Tests: every single bit flip is corrected, every double flip is reported as uncorrectable, widths 1 to 64 (M) (#6)
- [x] 7 Verilog generator: generate both the SEC and the SECDED variant (S) (#5)

**Together:**
- [x] 8 Sprint review (notes below)

### Sprint 2 review

- Done: all planned items, 6 pull requests, 35 tests passing in CI.
- Went well: hardware and tests were written in parallel by different people,
  small pull requests were easy to review and merge.
- To improve: the review of #4 found two documentation points that were merged
  without a fix (moved to sprint 3, item 11b). Next time we fix review comments
  before merging.

## Sprint 3 (about weeks 10–11): interfaces and memory, intermediate presentation

**Stefan:**
- [x] 9 Ready/valid interface: `DecoupledIO` versions of the encoder and decoder (M)
- [x] 10 Pipeline option: parameter to add a register stage in the decoder (M)
- [ ] 11 Tests for Igor's ECC memory (12, 13): write, inject 1 or 2 errors, read, check data and error flags (M)
- [x] 11b README: SECDED gives no guarantee for 3 or more flipped bits; `syndrome` is only meaningful when `corrected` is set (S, from the #4 review)

**Igor:**
- [x] 12 ECC memory: memory with encoder on write and decoder on read, depth and width as parameters (L)
- [x] 13 Error injection: input that flips chosen bits of a stored word (S)
- [x] 14 Tests for Stefan's ready/valid and pipeline (9, 10): random stalls (`ready` low), check no data is lost or duplicated (M)

**Together:**
- [ ] 15 Intermediate presentation and demo (M)

## Sprint 4 (about weeks 12–13): results and final exam

**Stefan:**
- [x] 16 Formal verification: prove every single error is corrected for a small width (L, optional). Done with Z3 for
  widths 4 to 64, SEC and SECDED, plus the double error flag of SECDED (the Hamming proofs took from 4 to 36 minutes each)

**Igor:**
- [x] 17 Resource comparison: synthesize several widths (SEC vs SECDED), collect LUTs and timing (M)
- [x] 18 Chart of the results (SVG) in the README (S)

**Together:**
- [ ] 19 Final README: usage, figures, results, AI usage, check all links (M)
- [ ] 20 Final slides and demo, practice (M)

## Sprint 5: Reed-Solomon, one strong decoder

The Hamming generator was too small for the course, so the last sprint goes into one strong algorithm: a Reed-Solomon
encoder and decoder that corrects wrong symbols and so also bursts of bit errors. One decoder with one architecture,
not several variants.

**Igor (branch `rs-golden-model`):**
- [x] 21 Galois field GF(2^m) in plain Scala and the Reed-Solomon software model (encoder, syndromes, Berlekamp-Massey, decode), with tests (L)
- [x] 22 Field arithmetic as hardware: multiplier, constant multiplier, inverse, tested exhaustively (M)
- [x] 23 Encoder: ready/valid, parameters m, t and first root, compared with the model (M)
- [x] 24 Decoder: syndromes, inversionless Berlekamp-Massey, Chien search with Forney, verify; compared with the model for clean words, single and double errors, bursts and more errors than the code can fix (XL)
- [x] 25 Resources and speed from Yosys and nextpnr for RS(7,5) to RS(255,239), script with elapsed time and resumable rows (M)
- [x] 26 Burst demo: a text through the encoder, a noisy channel and the decoder (S)
- [x] 27 README section for Reed-Solomon with the results and the limits (S)
- [x] 30 RS(255,239), the biggest code, simulated with Verilator and compared with the model, since the default simulator is too slow for it (M)
- [x] 31 Demo for every size, RS(7,5) to RS(255,239): terminal session (`rs_terminal.sh`) and text demo (`RsDemo`) with Verilator (M)
- [x] 32 Reed-Solomon memory: stores code words, corrects symbols on read, damage input, scrubbing, 9 tests incl. a random mix against a model (M)
- [x] 33 UART link: transmitter, receiver and the Reed-Solomon codec behind a serial line, tested with a simulated computer, text and files through it in simulation (L)
- [ ] 28 Formal proofs for Reed-Solomon: 43 proofs are done and proved (field axioms up to GF(2^7) with associativity, GF(2^8) except associativity, the encoders of RS(7,5) and RS(7,3)), see `results/formal_progress.csv`. Not finished after more than 2 hours: GF(2^8) associativity, the decoders of RS(7,5) and RS(7,3), the encoder of RS(15,11) (L, partly done)
- [x] 34 Fmax of the larger codes: encoder and decoder behind a bit-serial shell (8 pins) and the UART codec (4 pins) on an iCE40 HX8K, `scripts/synth_fmax.py`, `results/fmax*.csv`. RS(255,239) is slow in Yosys and was not finished; Artix-7 needs Vivado and is not measured (M, partly done)
- [x] 35 Demos with one click: bat files in `demos/` for the browser, terminal, RS(255,239) in WSL and serial link demos; the circuit viewer draws circuits of more than 2,000 elements only on request, so RS(31,25) loads at once (M)

**Together:**
- [ ] 29 Pull requests, review, final slides with the Reed-Solomon results (M)

Known limit, written in the README: with more wrong symbols than t, a decoder can return a wrong word without a
warning. The hardware does exactly what the model does in that case, which is tested.

## Stretch (only if time is left)

- FPGA demo: flip bits with switches, show corrected data and error LEDs. Needs a wrapper (UART) because the decoder has too many ports for the pins
- Faster decoder: a parallel Chien search (several positions per cycle) for more speed at more area
- Other codes, e.g. Hsiao SECDED (balanced XOR trees, less hardware)
