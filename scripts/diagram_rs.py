#!/usr/bin/env python3
"""Draw the architecture diagrams of the Reed-Solomon design (standard library only):

    docs/rs_decoder.svg  the five stages of the decoder with their cycles
    docs/rs_system.svg   encoder, decoder, memory and serial link around them

Run `python scripts/diagram_rs.py`. The numbers come from the design (n + 2t + 4 cycles) and from README.md.
"""
from pathlib import Path

DOCS = Path(__file__).resolve().parent.parent / "docs"
BLUE, ORANGE, GREEN, GRAY, DARK, LIGHT = "#2f6db5", "#e07b20", "#23704a", "#4a5568", "#14213d", "#eef1f6"
FONT = 'font-family="Arial, Helvetica, sans-serif"'


class Svg:
    def __init__(self, w, h, title):
        self.w, self.h, self.parts = w, h, []
        self.parts.append(f'<rect width="{w}" height="{h}" fill="#ffffff"/>')
        self.text(w / 2, 26, title, 17, bold=True, anchor="middle")
        self.parts.append('<defs><marker id="a" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto">'
                          f'<path d="M0,0 L10,5 L0,10 z" fill="{DARK}"/></marker></defs>')

    def text(self, x, y, s, size=13, bold=False, anchor="start", color=DARK):
        s = s.replace("&", "&amp;")
        self.parts.append(f'<text x="{x}" y="{y}" font-size="{size}" {"font-weight=\"bold\" " if bold else ""}text-anchor="{anchor}" fill="{color}">{s}</text>')

    def box(self, x, y, w, h, fill, lines, color="#ffffff", size=13, stroke=None):
        st = f' stroke="{stroke}" stroke-width="1.5"' if stroke else ""
        self.parts.append(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="7" fill="{fill}"{st}/>')
        n = len(lines)
        for i, line in enumerate(lines):
            self.text(x + w / 2, y + h / 2 + (i - (n - 1) / 2) * (size + 3) + size / 3, line, size, bold=(i == 0), anchor="middle", color=color)

    def arrow(self, x1, y1, x2, y2, dashed=False):
        d = ' stroke-dasharray="5,4"' if dashed else ""
        self.parts.append(f'<line x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}" stroke="{DARK}" stroke-width="1.8"{d} marker-end="url(#a)"/>')

    def save(self, name):
        svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {self.w} {self.h}" width="{self.w}" height="{self.h}" {FONT}>\n'
               + "\n".join(self.parts) + "\n</svg>")
        (DOCS / name).write_text(svg, encoding="utf-8")
        print("written", DOCS / name)


def decoder():
    s = Svg(980, 330, "Reed-Solomon decoder: five stages, one state machine")
    stages = [
        ("1 Syndromes", "1 cycle", ["2t syndromes at once,", "all zero: clean word, done"], GRAY),
        ("2 Berlekamp-Massey", "2t cycles", ["error locator Λ(x),", "no divider"], GRAY),
        ("3 Omega", "1 cycle", ["error evaluator", "Ω(x) = S(x) Λ(x) mod x^2t"], GRAY),
        ("4 Chien + Forney", "n cycles", ["one position per cycle:", "root of Λ = error position,", "Forney gives the value"], BLUE),
        ("5 Verify", "1 cycle", ["syndromes zero,", "roots = degree of Λ,", "else UNCORRECTABLE"], GRAY),
    ]
    x0, w, gap, y = 20, 168, 28, 80
    s.text(20, 62, "received word, n symbols", 12, color=GRAY)
    for i, (name, cycles, lines, color) in enumerate(stages):
        x = x0 + i * (w + gap)
        s.box(x, y, w, 64, color, [name], size=14)
        s.text(x + w / 2, y + 90, cycles, 16, bold=True, anchor="middle", color=ORANGE)
        for j, line in enumerate(lines):
            s.text(x + w / 2, y + 112 + j * 17, line, 12, anchor="middle", color=GRAY)
        if i < len(stages) - 1:
            s.arrow(x + w + 2, y + 32, x + w + gap - 2, y + 32)
    # a clean word skips the rest
    s.parts.append(f'<path d="M{x0 + 8},{y + 64} L{x0 + 8},{y + 190} L{x0 + 5 * (w + gap) - gap - 8},{y + 190} L{x0 + 5 * (w + gap) - gap - 8},{y + 66}" '
                   f'fill="none" stroke="{GREEN}" stroke-width="1.8" stroke-dasharray="6,4" marker-end="url(#a)"/>')
    s.text(x0 + 2.5 * (w + gap), y + 184, "clean word: the data goes out at once", 12, anchor="middle", color=GREEN)
    s.box(20, 285, 940, 34, LIGHT,
          ["Latency n + 2t + 4 cycles:  RS(7,5) = 13  |  RS(15,11) = 23  |  RS(31,25) = 41  |  RS(63,55) = 75  |  RS(255,239) = 275"], color=DARK, size=14, stroke="#c5cbd8")
    s.save("rs_decoder.svg")


def system():
    s = Svg(980, 470, "Reed-Solomon design: the blocks and how they are connected")
    # row 1: the serial link
    s.box(20, 60, 150, 70, GRAY, ["Computer", "RsUartHost,", "terminal tool"], size=12)
    s.text(215, 70, "serial line", 12, anchor="middle", color=GRAY)
    s.text(215, 84, "8N1, any speed", 11, anchor="middle", color=GRAY)
    s.arrow(172, 95, 258, 95)
    s.arrow(258, 112, 172, 112)
    s.parts.append(f'<rect x="260" y="48" width="700" height="110" rx="9" fill="{LIGHT}" stroke="#c5cbd8" stroke-width="1.5"/>')
    s.text(272, 68, "RsUartCodec (4 pins: clock, reset, rx, tx)", 13, bold=True)
    s.box(275, 82, 100, 60, GRAY, ["UartRx"], size=13)
    s.box(405, 82, 150, 60, GRAY, ["command state", "machine: I, E, D"], size=12)
    s.box(585, 82, 130, 60, BLUE, ["RsEncoder"], size=13)
    s.box(745, 82, 130, 60, ORANGE, ["RsDecoder"], size=13)
    s.box(890, 82, 60, 60, GRAY, ["UartTx"], size=12)
    s.arrow(375, 112, 403, 112)
    s.arrow(555, 100, 583, 100)
    s.parts.append(f'<path d="M555,132 L555,150 L810,150 L810,144" fill="none" stroke="{DARK}" stroke-width="1.8" marker-end="url(#a)"/>')
    s.arrow(715, 112, 743, 112, dashed=True) if False else None
    s.arrow(875, 112, 888, 112)
    s.text(490, 172, "E + k symbols: encode, the code word comes back.   D + n symbols: decode, status byte and k data symbols come back.   I: m, t, n, k.", 11.5, anchor="middle", color=GRAY)
    # row 2: the memory
    s.parts.append(f'<rect x="20" y="205" width="940" height="170" rx="9" fill="{LIGHT}" stroke="#c5cbd8" stroke-width="1.5"/>')
    s.text(32, 226, "RsMemory(code, depth, scrub)", 13, bold=True)
    s.box(40, 250, 130, 60, GRAY, ["write", "address + k symbols"], size=12)
    s.box(215, 250, 130, 60, BLUE, ["RsEncoder"], size=13)
    s.box(395, 250, 200, 60, GREEN, ["stored code words", "depth x n symbols"], size=12)
    s.box(645, 250, 130, 60, ORANGE, ["RsDecoder"], size=13)
    s.box(820, 250, 125, 60, GRAY, ["read data,", "errors, uncorrectable"], size=11)
    s.arrow(170, 280, 213, 280)
    s.arrow(345, 280, 393, 280)
    s.arrow(595, 280, 643, 280)
    s.arrow(775, 280, 818, 280)
    s.box(395, 330, 200, 34, DARK, ["inject: XOR a value into one symbol"], size=11)
    s.arrow(495, 328, 495, 312)
    s.parts.append(f'<path d="M710,248 L710,232 L495,232 L495,248" fill="none" stroke="{GREEN}" stroke-width="1.8" stroke-dasharray="6,4" marker-end="url(#a)"/>')
    s.text(602, 226, "scrub: the corrected word is encoded again and written back", 11.5, anchor="middle", color=GREEN)
    s.text(490, 400, "One operation at a time: the decoder needs n + 2t + 4 cycles, so the interfaces are ready/valid.", 12, anchor="middle", color=GRAY)
    # row 3: the shells
    s.box(20, 415, 940, 40, LIGHT, ["For the Fmax runs only: RsEncoderShell and RsDecoderShell put a bit-serial shift register around the encoder or the decoder (8 pins)"],
          color=GRAY, size=12, stroke="#c5cbd8")
    s.save("rs_system.svg")


def example():
    """RS(15,11): the code word, the received word and the decoder output for two and for three wrong symbols (real hardware run, docs/demo_runs/rs_15_11.txt)"""
    sent = "4 e d 7 3 a 1 8 f 6 d 4 b 2 9".split()
    cases = [
        ("Two wrong symbols (t = 2): corrected", "4 e 0 7 3 a 4 8 f 6 d 4 b 2 9".split(), sent, "the decoder finds positions 2 and 6 and repairs them: the sent word comes back"),
        ("Three wrong symbols (more than t): wrong data, no warning", "4 e d 7 3 a 1 d f d d 4 b 3 9".split(),
         "4 e c 7 3 a 9 d f d d 4 b 3 9".split(), "the decoder finds a valid code word 2 symbols away, positions 2 and 6, but it is not the one that was sent"),
    ]
    cw, cell, left, rowh = 46, 40, 150, 34
    width = left + 15 * cw + 20
    s = Svg(width, 120 + len(cases) * (3 * rowh + 70), "RS(15,11): what the decoder does with the word, positions 0 to 14")
    s.text(left, 52, "parity (4 symbols)", 12, color=ORANGE, bold=True)
    s.text(left + 4 * cw, 52, "data (11 symbols)", 12, color=BLUE, bold=True)
    y = 66
    for title, rx, out, note in cases:
        s.text(12, y + 14, title, 14, bold=True)
        y += 24
        for r, (label, word) in enumerate((("sent", sent), ("received", rx), ("decoder output", out))):
            s.text(12, y + r * rowh + 22, label, 12, color=GRAY)
            for i, sym in enumerate(word):
                base = ORANGE if i < 4 else BLUE
                if r == 0:
                    fill = base
                elif sym != sent[i]:
                    fill = "#b42318"  # wrong: damaged by the channel, or wrong after decoding
                elif r == 2 and sym != rx[i]:
                    fill = GREEN  # repaired by the decoder
                else:
                    fill = base
                s.box(left + i * cw, y + r * rowh + 4, cell, 28, fill, [sym], size=14)
        for i in range(15):
            s.text(left + i * cw + cell / 2, y + 3 * rowh + 14, str(i), 10, anchor="middle", color=GRAY)
        s.text(12, y + 3 * rowh + 34, note, 12, color=GRAY)
        y += 3 * rowh + 52
    s.box(12, y - 6, 560, 22, "#ffffff", ["red = wrong symbol, green = repaired correctly, orange and blue = parity and data as sent"], color=GRAY, size=11)
    s.save("rs_example.svg")


def example255():
    """RS(255,239) with a text: 8 wrong bytes are corrected, 9 are flagged (real hardware run, docs/demo_runs/rs_255_239_text.txt)"""
    hexw = lambda t: t.replace("|", " ").split()
    sent = hexw("e1 1b 6c fd 43 9e c6 2b b7 61 32 ce 28 9f e5 8e | 61 67 69 6c 65 20 68 61 72 64 77 61 72 65 20 64 65 73 69 67 6e")
    rx8 = hexw("62 1b 6c fd 43 9e 39 7a 9f 61 32 ce 28 9f e5 8e | 61 67 ca 7c 65 20 68 61 72 37 77 61 72 65 20 64 65 73 69 67 e6")
    rx9 = hexw("65 97 e4 fd 43 6a c6 2b b7 7f 32 ce 28 9f e5 8e | 61 67 69 6c 65 20 68 61 72 de bb 61 72 65 20 64 c6 73 cc 67 6e")
    cw, cell, left, rowh = 31, 27, 130, 32
    width = left + 37 * cw + 10
    s = Svg(width, 520, "RS(255,239): the text \"agile hardware design\" as a shortened word of 37 bytes (16 parity + 21 data)")
    s.text(left, 50, "16 parity bytes", 12, color=ORANGE, bold=True)
    s.text(left + 16 * cw, 50, "21 data bytes = the text (the other 218 bytes are zeros that are not sent)", 12, color=BLUE, bold=True)

    def row(y, label, word, ref, mark_fixed=None, color_wrong="#b42318"):
        s.text(10, y + 20, label, 12, color=GRAY)
        for i, sym in enumerate(word):
            base = ORANGE if i < 16 else BLUE
            if sym is None:
                continue
            fill = color_wrong if sym != ref[i] else base
            if mark_fixed is not None and i in mark_fixed:
                fill = GREEN
            s.box(left + i * cw, y + 2, cell, 26, fill, [sym], size=11)

    y = 62
    s.text(10, y + 12, "8 wrong bytes (t = 8): corrected", 14, bold=True)
    y += 22
    row(y, "sent", sent, sent)
    row(y + rowh, "received", rx8, sent)
    wrong = [i for i in range(37) if rx8[i] != sent[i]]
    s.text(10, y + 2 * rowh + 20, "error value found", 12, color=GRAY)
    for i in wrong:
        s.box(left + i * cw, y + 2 * rowh + 2, cell, 26, DARK, [format(int(rx8[i], 16) ^ int(sent[i], 16), "02x")], size=11)
    row(y + 3 * rowh, "decoder output", sent, sent, mark_fixed=set(wrong))
    for i in range(37):
        s.text(left + i * cw + cell / 2, y + 4 * rowh + 14, str(i), 9, anchor="middle", color=GRAY)
    s.text(10, y + 4 * rowh + 36, "the decoder finds positions 0 6 7 8 18 19 25 36 and repairs them: the text is back, after 275 clock cycles", 12, color=GRAY)

    y += 4 * rowh + 60
    s.text(10, y + 12, "9 wrong bytes (more than t): detected, nothing is changed", 14, bold=True)
    y += 22
    row(y, "sent", sent, sent)
    row(y + rowh, "received", rx9, sent)
    s.box(left, y + 2 * rowh + 2, 37 * cw - 5, 26, "#fdecea", ["no root of the locator polynomial in 255 positions: UNCORRECTABLE, the data is returned as received"], color="#b42318", size=12, stroke="#b42318")
    s.box(10, y + 3 * rowh + 12, 640, 22, "#ffffff", ["red = wrong byte, green = repaired, dark = error value found by Forney's formula"], color=GRAY, size=11)
    s.save("rs_example255.svg")


if __name__ == "__main__":
    DOCS.mkdir(exist_ok=True)
    decoder()
    system()
    example()
    example255()
