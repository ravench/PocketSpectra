# Own DominoEX and Thor transmitter for the host test: text -> 4-bit symbols -> steps from tone to tone
# (18 tones, never the same twice running) -> 48 kHz float32 audio, as a USB receiver tuned 1000 Hz below
# the middle of the signal hears it. After ZL1BPU's description of DominoEX and fldigi's source; that the
# alphabets, code and order of the bits are right was checked with signals made by fldigi's own modulator.
# Usage: gen_domino.py <out.f32> <ref.txt> [key=value ...]
#   mode=DOMINO_11 baud=11025/1024 spread=1 depth=0 k=0   kind, symbol rate, tone spacing in symbol rates; Thor: interleaver, code
#   tune=<Hz>      tuning error: the signal that much higher
#   drift=<Hz>     it drifts up by that much from start to end
#   bauderr=<%>    the transmitter's symbol rate that much off
#   fade=<dB>      fades by up to that much and back, every 7.3 s
#   echo=<ms>      a second path half as strong, that much later
#   jam=<dB>       a carrier in the signal, that much stronger than it
#   latin=1        a text with letters of the upper half
#   second=1       a pause in the text, filled with the text of the second alphabet
#   lead=<s>       nothing on air before it (default 1.3)
#   parts=carrier|idle|none  a steady carrier, a transmission without text, or silence instead;  seconds=<s>
import sys
from fractions import Fraction

import numpy as np

FS = 48000
opt = dict(a.split("=", 1) for a in sys.argv[3:])
MODE = opt.get("mode", "DOMINO_11")
BAUD, SPREAD = float(Fraction(opt.get("baud", "11025/1024"))), int(opt.get("spread", 1))
FEC = not MODE.startswith("DOMINO")
DEPTH, K = int(opt.get("depth", 4)), int(opt.get("k", 7))
CENTER = 1000 + float(opt.get("tune", 0))
DRIFT, FADE = float(opt.get("drift", 0)), float(opt.get("fade", 0))
PARTS = opt.get("parts", "text")
SECOND = "DL0XYZ JN47 "

TEXT = ("CQ CQ de DL0XYZ DL0XYZ pse k\r"
        "HB9XYZ de DL0XYZ = Guten Tag! QTH Musterstadt (JN47), 5 W @ dipole? 73 + tnx\r")
LATIN = "Grüße aus Zürich, à bientôt!\r"

# the characters from the shortest code to the longest
ORDER = (" etoainrslhdcumfpgybwvkxqzj,\b\rTSEAIOCRD0MP1LFNB2G3HU5W6X4YK87V9QJZ'!?.-=+/:)(;\"&@%$`_*|><\\^#{}[]~"
         + "".join(map(chr, [*range(160, 256), *range(8), 9, 10, 11, 12, *range(14, 32), *range(127, 160)])))


def nibbles(ch, second=False):
    """DominoEX: 1 to 3 symbols, those after the first with the top bit set."""
    i = ORDER.index(ch)
    if second:
        return [3, 8, 8 + i] if i < 8 else [4, 8 + (i - 8) // 8, 8 + i % 8] if i < 72 else [5 + (i - 72) // 64, 8 + (i - 72) // 8 % 8, 8 + i % 8]
    return [i] if i < 8 else [(i - 8) // 8, 8 + i % 8] if i < 72 else [(i - 72) // 64, 8 + (i - 72) // 8 % 8, 8 + i % 8]


CODES = [b for b in (bin(v)[2:] for v in range(4, 4096)) if b.endswith("00") and "001" not in b]


def varicode(ch, second=False):
    """Thor and DominoEX with error correction: every code ends with 00, which no code holds before a 1."""
    if not second:
        return CODES[ORDER.index(ch)]
    if MODE.startswith("THOR"):                          # blank to z in order, two codes left out
        c = ord(ch) - 32
        return CODES[256 + c + (ch > "6") + (ch > "W")]
    # MultiPSK: control characters in place of capitals, digits and signs
    low = "\0 !\"_$%&\0'()*\0" + "0123456789+,-./:;<"
    high = "ABCDEFGHIJKLMNOPQRSTUVWXYZ=>?@[\\]"
    return CODES[ORDER.index(chr(low.index(ch) if ch in low else 127 + high.index(ch)))]


def encode(chars):
    """(character, second alphabet) -> symbols of 4 bits"""
    if not FEC:
        return [n for c in chars for n in nibbles(*c)]
    bits = [int(b) for c in chars for b in varicode(*c)]
    polys, reg, sent = ((0o44735, 0o63057) if K == 15 else (0x6d, 0x4f)), 0, []
    for b in bits:
        reg = (reg << 1 | b) & ((1 << K) - 1)
        sent += [bin(reg & p).count("1") & 1 for p in polys]
    sent += [0] * (-len(sent) % 4)
    rows = [sent[i:i + 4] for i in range(0, len(sent), 4)]
    # interleaver: every bit of a symbol DEPTH symbols later than the one before it
    return [0] * 16 + [sum((rows[n - b * DEPTH][b] if n >= b * DEPTH else 0) << 3 - b for b in range(4)) for n in range(len(rows))]


def signal(symbols):
    n = FS / (BAUD * (1 + float(opt.get("bauderr", 0)) / 100))
    tones, t = [], 0
    for s in [0] + symbols:
        t = (t + 2 + s) % 18
        tones.append(t)
    at = np.arange(int(len(tones) * n))
    f = CENTER + (np.array(tones)[(at / n).astype(int)] - 8.5) * BAUD * SPREAD + DRIFT * at / len(at)
    return np.sin(2 * np.pi * np.cumsum(f) / FS)


out, ref = sys.argv[1], sys.argv[2]
shown = ""
IDLE = [("\0", False)] if FEC else [("\0", True)]
if PARTS == "text":
    text = LATIN if "latin" in opt else TEXT
    chars = [(c, False) for c in text]
    if "second" in opt:
        chars[29:29] = [(c, True) for c in SECOND * 3]
    shown = text.replace("\r", "\n")
    flush = 4 if not FEC else 12 + (3 * DEPTH + 6 * K) // 5
    x = signal(encode(IDLE * 2 + chars + IDLE * flush))
elif PARTS == "idle":
    x = signal(encode(IDLE * int(float(opt.get("seconds", 60)) * BAUD / (6 if FEC else 3))))
elif PARTS == "carrier":
    x = np.sin(2 * np.pi * (CENTER + 13) * np.arange(int(float(opt.get("seconds", 60)) * FS)) / FS)
else:
    x = np.zeros(int(float(opt.get("seconds", 60)) * FS))
if "echo" in opt:
    d = int(float(opt["echo"]) * FS / 1000)
    x[d:] += 0.5 * x[:-d]
    x /= 1.5
if "jam" in opt:
    a = 10 ** (float(opt["jam"]) / 20)
    x = (x + a * np.sin(2 * np.pi * (CENTER + 21) * np.arange(len(x)) / FS)) / (1 + a)
if FADE:
    x *= 10 ** (-FADE * 0.5 * (1 - np.cos(2 * np.pi * np.arange(len(x)) / FS / 7.3)) / 20)
if PARTS in ("text", "idle"):
    x = np.concatenate([np.zeros(int(float(opt.get("lead", 1.3)) * FS)), x, np.zeros(int(30 / BAUD * FS))])
open(ref, "w").write(shown)
(0.8 * x).astype("<f4").tofile(out)
print("%.0f s" % (len(x) / FS))
