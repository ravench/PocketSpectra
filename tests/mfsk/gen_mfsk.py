# Own MFSK transmitter for the host test: text -> varicode -> convolutional code (K = 7, rate 1/2) -> the
# bits of a symbol spread over the symbols -> one of 16 (MFSK8: 32) tones in Gray code -> 48 kHz float32
# audio, as a USB receiver tuned 1000 Hz below the middle of the signal hears it; pictures as FM. Written
# after fldigi's source (what is sent) in other ways than the app's decoder.
# Usage: gen_mfsk.py <out.f32> <ref.txt> [key=value ...]   (the picture sent goes to <ref.txt>.rgb)
#   kind=32        8, 16, 32 or 64
#   pic=60x40C     a picture after the first line of text (C: colour, p4: 4 samples of 8 kHz a point)
#   pickind=64     the picture and its announcement in a kind of its own, as Shortwave Radiogram does
#   tune=<Hz>      tuning error: the signal that much higher
#   drift=<Hz>     it drifts up by that much from start to end
#   bauderr=<%>    the transmitter's symbol rate that much off
#   fade=<dB>      fades by up to that much and back, every 7.3 s
#   cut=<0..1>     the transmitter goes off after this part of the picture
#   lead=<s>       nothing on air before it (default 1.3)
#   parts=carrier|idle|none  a steady carrier, a transmission without text, or silence instead;  seconds=<s>
import sys

import numpy as np

FS = 48000
KINDS = {8: (7.8125, 5, 5, 107), 16: (15.625, 4, 10, 107), 32: (31.25, 4, 10, 107), 64: (62.5, 4, 10, 180)}
opt = dict(a.split("=", 1) for a in sys.argv[3:])
KIND = int(opt.get("kind", 32))
CENTER, DRIFT, FADE = 1000 + float(opt.get("tune", 0)), float(opt.get("drift", 0)), float(opt.get("fade", 0))
RATE = 1 + float(opt.get("bauderr", 0)) / 100
PARTS = opt.get("parts", "text")

TEXT = ("CQ CQ de DL0XYZ DL0XYZ pse k\n"
        "HB9XYZ de DL0XYZ = Guten Tag! QTH Musterstadt (JN47), 5 W @ dipole? 73 + tnx\n"
        "Grüße aus Zürich, à bientôt!\n")

# characters 0, 2, 4, 10, 13, 32-126 and those of TEXT above: as they are sent, in hexadecimal
CODES = dict(zip([0, 2, 4, 10, 13] + list(range(32, 127)) + [ord(c) for c in "üßàô"], (int(h, 16) for h in (
    "75c 768 770 7a0 0ac 004 1c0 1fc 2d8 2a8 2a0 200 1bc 1f4 1f0 2b4 1e0 0a0 1d8 1d4 1e8 0e0 0f0 140 154 174 160 16c "
    "1a0 180 1ac 1ec 1f8 2c0 1dc 2bc 1d0 280 0bc 100 0d4 0dc 0b8 0f8 150 158 0c0 1b4 17c 0f4 0e8 0fc 0d0 0ec 1b0 0d8 "
    "0b4 0b0 15c 1a8 168 170 178 1b8 2e8 2d0 2ec 2d4 2b0 2ac 014 060 038 034 008 050 058 030 018 080 070 02c 040 01c "
    "010 054 078 020 028 00c 03c 06c 068 074 05c 07c 2dc 2b8 2e0 2f0 740 5e0 5e8 6e0").split())))


class Transmitter:
    """The bits and tones of one over."""

    def __init__(self, kind):
        self.spacing, self.bits, self.depth, self.pre = KINDS[kind]
        self.tones = 1 << self.bits
        self.reg, self.sent, self.pending = 0, [], []

    def bit(self, b):
        self.reg = (self.reg << 1 | b) & 127
        for poly in (0b1101101, 0b1001111):
            self.pending.append(bin(self.reg & poly).count("1") & 1)
            if len(self.pending) == self.bits:
                self.sent.append(self.pending)
                self.pending = []

    def text(self, s):
        for c in s:
            for b in bin(CODES[ord(c)])[2:]:
                self.bit(int(b))

    def flush(self):
        for b in [1] + [0] * self.pre:
            self.bit(b)
        self.pending = []

    def start(self):
        for _ in range(self.pre // 3):
            self.bit(0)
        self.text("\r\x02\r")

    def freqs(self):
        """Frequency of every sample of what was sent since the last call; the spreading goes on."""
        done = getattr(self, "done", 0)
        out = []
        n = FS / (self.spacing * RATE)
        for t in range(done, len(self.sent)):
            v = 0
            for i in range(self.bits):  # bit i goes out depth * i symbols later
                at = t - self.depth * i
                v = v << 1 | (self.sent[at][i] if at >= 0 else 0)
            tone = v
            for s in (1, 2, 4):
                tone ^= tone >> s
            edge = [int(round((t - done + k) * n)) for k in (0, 1)]
            out.append(np.full(edge[1] - edge[0], (tone - (self.tones - 1) / 2) * self.spacing))
        self.done = len(self.sent)
        return np.concatenate(out) if out else np.zeros(0)


def picture(w, h, colour):
    y, x = np.mgrid[0:h, 0:w] / np.array([h, w]).reshape(2, 1, 1)
    p = np.stack([x, y, 0.5 + 0.5 * np.sin(6 * x + 5 * y)], 2)
    p[h // 5:h // 2, w // 8:w // 3] = 1
    p[h // 2:4 * h // 5, w // 2:3 * w // 4] = 0
    if not colour:
        p = p[:, :, 2:]
    return np.round(255 * p).astype(np.uint8)


def over(kind, text, announce=None):
    """One transmission, with a picture after its first line if [announce] names one."""
    t = Transmitter(kind)
    t.start()
    parts = []
    if announce:
        size = announce.split("p")[0]
        w, h = (int(v) for v in size.rstrip("C").split("x"))
        colour, spp = "C" in size, int(announce.split("p")[1]) if "p" in announce else 8
        first, text = text.split("\n", 1)
        t.text(first + "\nSending Pic:" + announce + ";")
        t.flush()
        img = picture(w, h, colour)
        np.repeat(img, 3 if not colour else 1, axis=2).tofile(sys.argv[2] + ".rgb")
        points = img.transpose(0, 2, 1).ravel()
        cut = float(opt.get("cut", 1))
        width = (t.tones - 1) * t.spacing
        fm = np.repeat((points[:int(len(points) * cut)] - 128.0) * width / 256, spp * FS // 8000)
        parts += [t.freqs(), np.full(int(0.044 * FS), -width / 2), fm]
        if cut < 1:
            return np.concatenate(parts), first + "\nSending Pic:" + announce + ";"
        t.flush()
        shown = first + "\nSending Pic:" + announce + ";" + text
    else:
        shown = text
    t.text(text + "\r\x04\r")
    t.flush()
    parts.append(t.freqs())
    return np.concatenate(parts), shown


out, ref = sys.argv[1], sys.argv[2]
seconds = float(opt.get("seconds", 60))
shown = ""
silence = np.zeros(0)
if PARTS == "text":
    if "pickind" in opt:
        a, sa = over(KIND, TEXT)
        b, sb = over(int(opt["pickind"]), "Bild\nEnde\n", opt["pic"])
        gap = np.full(FS, np.nan)
        f, shown = np.concatenate([a, gap, b, gap, a]), sa + sb + sa
    else:
        f, shown = over(KIND, TEXT * int(opt.get("repeat", 1)), opt.get("pic"))
    lead = np.full(int(float(opt.get("lead", 1.3)) * FS), np.nan)
    f = np.concatenate([lead, f, np.full(int((25 if "cut" in opt else 5) * FS), np.nan)])
elif PARTS == "idle":
    t = Transmitter(KIND)
    while len(t.sent) < seconds * t.spacing:
        t.text("\0")
        for b in [1] + [0] * 32:
            t.bit(b)
    f = t.freqs()
elif PARTS == "carrier":
    f = np.full(int(seconds * FS), 13.0)
else:
    f = np.full(int(seconds * FS), np.nan)
on = ~np.isnan(f)
f = np.where(on, f, 0) + CENTER + DRIFT * np.arange(len(f)) / len(f)
audio = on * np.cos(2 * np.pi * np.cumsum(f) / FS)
if FADE:
    audio *= 10 ** (-FADE * 0.5 * (1 - np.cos(2 * np.pi * np.arange(len(audio)) / FS / 7.3)) / 20)
open(ref, "w", encoding="utf-8").write(shown)
(0.8 * audio).astype("<f4").tofile(out)
print("%.0f s" % (len(audio) / FS))
