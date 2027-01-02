# Own Olivia and Contestia transmitter for the host test: text -> Walsh functions, scrambled and spread
# over the bits of the symbols -> one of the tones at a time -> 48 kHz float32 audio, as a USB receiver
# tuned 1000 Hz below the middle of the signal hears it. Written from the draft specification by
# SP9VRC (www.arrl.org/olivia); the Walsh functions are given by a formula, not by a transform as in the app.
# Usage: gen_olivia.py <out.f32> <ref.txt> [key=value ...]
#   tones=32 bw=1000 contestia=0 center=1000   signal
#   tune=<Hz>      tuning error: the signal that much higher
#   drift=<Hz>     it drifts up by that much from start to end
#   bauderr=<%>    the transmitter's symbol rate that much off
#   fade=<dB>      fades by up to that much and back, every 7.3 s
#   latin=1        a text with letters of the upper half (sent after character 127)
#   lead=<s>       nothing on air before it (default 1.3)
#   parts=carrier|idle|none  a steady carrier, a transmission without text, or silence instead;  seconds=<s>
import sys

import numpy as np

FS = 48000
opt = dict(a.split("=", 1) for a in sys.argv[3:])
TONES, BW = int(opt.get("tones", 32)), float(opt.get("bw", 1000))
CONTESTIA = opt.get("contestia", "0") == "1"
CENTER = float(opt.get("center", 1000)) + float(opt.get("tune", 0))
DRIFT, FADE = float(opt.get("drift", 0)), float(opt.get("fade", 0))
PARTS = opt.get("parts", "text")
BITS, BLOCK = int(np.log2(TONES)), 32 if CONTESTIA else 64
CODE, SHIFT = (0xEDB88320, 5) if CONTESTIA else (0xE257E6D0291574EC, 13)

TEXT = ("CQ CQ de DL0XYZ DL0XYZ pse k\r\n"
        "HB9XYZ de DL0XYZ = Guten Tag! QTH Musterstadt (JN47), 5 W @ dipole? 73 + tnx\r\n")
LATIN = "Grüße aus Zürich, à bientôt!\r\n"


def codes(text):
    for ch in text.upper() if CONTESTIA else text:
        c = ord(ch)
        if CONTESTIA:
            yield {" ": 59, "\r": 60, "\n": 0}.get(ch, c - 32)
        elif c > 127:
            yield 127
            yield c - 128
        else:
            yield c


def symbols(chars):
    """Tone numbers: one block for BITS characters."""
    chars = chars + [0] * (-len(chars) % BITS)
    out = []
    for i in range(0, len(chars), BITS):
        for t in range(BLOCK):
            v = 0
            for f in range(BITS):
                c = chars[i + f]
                neg = bin((c % BLOCK) & ~t & (BLOCK - 1)).count("1") + c // BLOCK + (CODE >> ((SHIFT * f + t) % BLOCK) & 1)
                v |= (neg & 1) << ((f + t) % BITS)
            out.append(v ^ v >> 1)
    return out


def signal(sym):
    """Every symbol two symbol lengths long in a raised cosine, a quarter turn of phase at random between them."""
    spacing = BW / TONES
    n = FS / (spacing * (1 + float(opt.get("bauderr", 0)) / 100))
    x = np.zeros(int((len(sym) + 2) * n) + 2)
    rng, phase = np.random.default_rng(3), 0.0
    for k, s in enumerate(sym):
        first = int(round(k * n))
        i = np.arange(int(2 * n))
        f = CENTER + (s - (TONES - 1) / 2) * spacing + DRIFT * k / len(sym)
        x[first:first + len(i)] += (0.5 - 0.5 * np.cos(np.pi * i / n)) * np.sin(2 * np.pi * f * i / FS + phase)
        phase += 2 * np.pi * f * n / FS + rng.choice([-1, 1]) * np.pi / 2
    return x


out, ref = sys.argv[1], sys.argv[2]
shown = ""
if PARTS == "text":
    text = LATIN if "latin" in opt else TEXT
    shown = (text.upper() if CONTESTIA else text).replace("\r\n", "\n")
    audio = signal(symbols(list(codes(text))))
    audio = np.concatenate([np.zeros(int(float(opt.get("lead", 1.3)) * FS)), audio, np.zeros(int(1.5 * BLOCK * TONES / BW * FS))])
elif PARTS == "idle":
    audio = signal(symbols([0] * int(float(opt.get("seconds", 60)) * BW / TONES / BLOCK * BITS)))
elif PARTS == "carrier":
    audio = np.sin(2 * np.pi * (CENTER + 13) * np.arange(int(float(opt.get("seconds", 60)) * FS)) / FS)
else:
    audio = np.zeros(int(float(opt.get("seconds", 60)) * FS))
if FADE:
    audio *= 10 ** (-FADE * 0.5 * (1 - np.cos(2 * np.pi * np.arange(len(audio)) / FS / 7.3)) / 20)
open(ref, "w").write(shown)
(0.8 * audio).astype("<f4").tofile(out)
print("%.0f s" % (len(audio) / FS))
