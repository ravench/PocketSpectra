# Own MT63 transmitter for the host test: text -> Walsh functions, spread over 32 or 64 symbols -> 64 carriers
# side by side, each turned over or not from one symbol to the next -> 48 kHz float32 audio, as a USB
# receiver tuned 1500 Hz below the middle of the signal hears it. Signal format after fldigi (GPL-3.0-or-later,
# SP9VRC and W1HKJ); the Walsh functions are given by a formula, the carriers are added up one by one.
# Usage: gen_mt63.py <out.f32> <ref.txt> [key=value ...]
#   bw=1000 long=1 center=1500   signal
#   tune=<Hz>      tuning error: the signal that much higher
#   drift=<Hz>     it drifts up by that much from start to end
#   bauderr=<%>    the transmitter's symbol rate that much off
#   fade=<dB>      fades by up to that much and back, every 7.3 s
#   selective=<dB> a notch that deep and 200 Hz wide wanders through the signal every 9 s
#   carrier=<dB>   a steady carrier within the signal, that much stronger than all of it
#   crash=<dB>     crashes of static of 0.1 s every 1.5 s, that much stronger than the signal
#   text=utf8|latin1   letters outside ASCII, as fldigi sends them or as older programs did
#   lead=<s>       nothing on air before it (default 1.3);  repeat=<n>  the text that many times
#   parts=carrier|idle|none  a steady carrier, a transmission without text, or silence instead;  seconds=<s>
import sys

import numpy as np

FS, CARRIERS = 48000, 64
opt = dict(a.split("=", 1) for a in sys.argv[3:])
num = lambda k, d=0.0: float(opt.get(k, d))
BW, LENGTH = num("bw", 1000), 64 if opt.get("long", "1") == "1" else 32
CENTER = num("center", 1500) + num("tune")
SPACING, SYMBOL = BW / CARRIERS, 100 / BW
SHAPE = [0.2487825, 0.416434, 0.210799, 0.045966, 0.034483, 0.043677, 0.010955, -0.004581, -0.005125, -0.001095, 0.000101, -0.000407]
STEP = [1 + i if LENGTH == 64 else 4 + i % 4 for i in range(CARRIERS)]  # each carrier that many symbols earlier than the one below
LATE = [-sum(STEP[:i]) % LENGTH for i in range(CARRIERS)]

TEXT = ("CQ CQ de DL0XYZ DL0XYZ pse k\r\n"
        "HB9XYZ de DL0XYZ = Guten Tag! QTH Musterstadt (JN47), 5 W @ dipole? 73 + tnx\r\n") * int(num("repeat", 1))
LATIN = "Grüße aus Zürich, à bientôt!\r\n"


def codes(data):
    for b in data:
        if b > 127:
            yield 127
        yield b % 128


def signal(chars):
    """An idling stretch, the characters, and another one until the last bit is out."""
    chars = [0] * LENGTH + list(chars) + [0] * LENGTH
    bits = np.zeros((len(chars) + LENGTH, CARRIERS), int)
    for n, c in enumerate(chars):
        for i in range(CARRIERS):
            bits[n + LATE[i], i] = bin(c % 64 & ~i & 63).count("1") + c // 64 & 1
    bits = bits[:len(chars)]
    win = int(round(4 / SPACING * FS))
    t = np.arange(win) / win
    shape = sum(a * np.cos(2 * np.pi * k * (t - 0.5)) for k, a in enumerate(SHAPE))
    f = CENTER - BW / 2 + SPACING * np.arange(CARRIERS)
    waves = np.exp(2j * np.pi * np.outer(f, np.arange(win)) / FS) * shape
    turn = np.exp(2j * np.pi * np.random.default_rng(3).random(CARRIERS))
    clock = SYMBOL / (1 + num("bauderr") / 100) * FS
    x = np.zeros(int((len(bits) + 1) * clock) + win, complex)
    for k, row in enumerate(bits):
        turn = turn * np.where(row, 1, -1)
        for odd in (0, 1):                               # every second carrier half a symbol later
            at = int(round((k + odd / 2) * clock))
            c = turn[odd::2] * np.exp(2j * np.pi * f[odd::2] * at / FS)
            x[at:at + win] += c @ waves[odd::2]
    s = np.arange(len(x)) / FS
    x *= np.exp(1j * np.pi * num("drift") / s[-1] * s * s)
    x *= 0.8 / np.sqrt(np.mean(np.abs(x) ** 2))          # the power of a steady tone of 0.8
    if "selective" in opt:
        low, n = 10 ** (-num("selective") / 20), 4096
        w = np.hanning(n + 1)[:n]
        y = np.zeros(len(x) + n, complex)
        for a in range(0, len(x), n // 2):
            mid = CENTER + BW / 2 * np.sin(2 * np.pi * a / FS / 9)
            part = np.fft.fft(np.pad(x[a:a + n], (0, max(0, n - len(x[a:a + n])))) * w)
            part *= 1 - (1 - low) * (abs(np.fft.fftfreq(n, 1 / FS) - mid) < 100)
            y[a:a + n] += np.fft.ifft(part)
        x = y[:len(x)]
    return x.imag


out, ref = sys.argv[1], sys.argv[2]
shown, parts, seconds = "", opt.get("parts", "text"), num("seconds", 60)
time = np.arange(int(seconds * FS)) / FS
if parts == "text":
    text = LATIN if "text" in opt else TEXT
    shown = text.replace("\r\n", "\n")
    audio = signal(codes(text.encode({"latin1": "latin-1"}.get(opt.get("text"), "utf-8"))))
    audio = np.concatenate([np.zeros(int(num("lead", 1.3) * FS)), audio, np.zeros(int(25 * SYMBOL * FS))])
elif parts == "idle":
    audio = signal([0] * int(seconds / SYMBOL))
elif parts == "carrier":
    audio = 0.8 * np.sin(2 * np.pi * (CENTER + 13) * time)
else:
    audio = np.zeros(len(time))
t = np.arange(len(audio)) / FS
if "fade" in opt:
    audio *= 10 ** (-num("fade") * 0.5 * (1 - np.cos(2 * np.pi * t / 7.3)) / 20)
if "carrier" in opt:
    audio += 0.8 * 10 ** (num("carrier") / 20) * np.sin(2 * np.pi * (CENTER + 0.17 * BW) * t)
if "crash" in opt:
    audio += 0.57 * 10 ** (num("crash") / 20) * np.random.default_rng(4).normal(size=len(t)) * (t % 1.5 < 0.1)
open(ref, "w").write(shown)
audio.astype("<f4").tofile(out)
print("%.0f s, peak %.1f" % (len(audio) / FS, abs(audio).max()))
