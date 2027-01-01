# SPDX-License-Identifier: GPL-2.0-or-later
# Own encoder for the SSTV modes of MoreModes.java: the test card of gen_sstv.py as 48 kHz float32
# plus the picture the receiver should show (modes with half the lines: each line twice).
# Timings: sstv-handbook.com, chapters 4 and 5; Pasokon: Dayton paper.  Usage: gen_modes.py <out dir> <mode>
import sys

import numpy as np
from PIL import Image, ImageDraw

FS = 48000
G = dict(  # name: VIS code, width, height sent
    martin3=(36, 320, 128), martin4=(32, 320, 128), scottie3=(52, 320, 128), scottie4=(48, 320, 128),
    robot24=(4, 320, 120), bw8=(2, 160, 120), bw12=(6, 160, 120), bw24=(10, 320, 240), bw36=(14, 320, 240),
    sc30=(51, 320, 128), sc60=(59, 320, 256), sc120=(63, 320, 256),
    p3=(113, 640, 496), p5=(114, 640, 496), p7=(115, 640, 496),
    mp73=(0x2523, 320, 256), mp115=(0x2923, 320, 256), mp140=(0x2A23, 320, 256), mp175=(0x2C23, 320, 256),
    mr73=(0x4523, 320, 256), mr90=(0x4623, 320, 256), mr115=(0x4923, 320, 256), mr140=(0x4A23, 320, 256), mr175=(0x4C23, 320, 256),
    ml180=(0x8523, 640, 496), ml240=(0x8623, 640, 496), ml280=(0x8923, 640, 496), ml320=(0x8A23, 640, 496))


def card(w, h):
    im = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(im)
    bars = [(255, 255, 255), (255, 255, 0), (0, 255, 255), (0, 255, 0), (255, 0, 255), (255, 0, 0), (0, 0, 255), (0, 0, 0)]
    for i, c in enumerate(bars):
        d.rectangle([i * w / 8, 0, (i + 1) * w / 8, h * 0.6], fill=c)
    for x in range(w):
        gr = int(255 * x / (w - 1))
        d.line([x, h * 0.6, x, h * 0.8], fill=(gr, gr, gr))
    d.rectangle([0, h * 0.8, w, h], fill=(20, 40, 90))
    d.ellipse([w * 0.35, h * 0.82, w * 0.65, h * 0.98], fill=(250, 200, 40))
    return im


out, name = sys.argv[1:3]
code, w, h = G[name]
im = card(w, h)
a = np.asarray(im, float)
yuv = np.stack([16 + a @ [65.738, 129.057, 25.064] / 256, 128 + a @ [112.439, -94.154, -18.285] / 256, 128 + a @ [-37.945, -74.494, 112.439] / 256], 2)
seg = []  # (frequency, ms)
tone = lambda f, ms: seg.append((np.array([f], float), np.array([ms], float)))
scan = lambda v, ms: seg.append((1500 + np.asarray(v) * 800 / 255, np.full(len(v), ms / len(v))))

tone(1900, 300); tone(1200, 10); tone(1900, 300); tone(1200, 30)
if code > 255:
    bits = [code >> i & 1 for i in range(16)]
else:
    bits = [code >> i & 1 for i in range(7)]
    bits.append(sum(bits) % 2)
for b in bits: tone(1100 if b else 1300, 30)
tone(1200, 30)

ref = im
if name.startswith("scottie"): tone(1200, 9)
for y in range(0, h, 2 if name.startswith("mp") else 1):
    r, g, b = a[y].T
    Y, V, U = yuv[y].T
    if name.startswith("martin"):
        ms = 146.432 if name[-1] == "3" else 73.216
        tone(1200, 4.862); tone(1500, .572)
        for c in (g, b, r): scan(c, ms); tone(1500, .572)
    elif name.startswith("scottie"):
        ms = 138.24 if name[-1] == "3" else 88.064
        tone(1500, 1.5); scan(g, ms); tone(1500, 1.5); scan(b, ms); tone(1200, 9); tone(1500, 1.5); scan(r, ms)
    elif name == "robot24":
        tone(1200, 9); tone(1500, 3); scan(Y, 88)
        tone(1500, 4.5); tone(1900, 1.5); scan(V, 44); tone(2300, 4.5); tone(1900, 1.5); scan(U, 44)
    elif name.startswith("bw"):
        sync, ms = {"8": (7, 59.7), "12": (7, 93), "24": (7, 93), "36": (12, 138)}[name[2:]]
        tone(1200, sync); scan(a[y] @ [.299, .587, .114], ms)
    elif name.startswith("sc"):
        q = (60000 / (126.175 if name == "sc120" else 249.6) - 6.0225) / 4
        tone(1200, 5.5225); tone(1500, .5); scan(r, q); scan(g, 2 * q); scan(b, q)
    elif name[0] == "p":
        k = {"3": 1, "5": 1.5, "7": 2}[name[1]] / 4.8
        tone(1200, 25 * k)
        for c in (r, g, b): tone(1500, 5 * k); scan(c, 640 * k)
        tone(1500, 5 * k)
    elif name.startswith("mp"):
        ms = {"73": 140, "115": 223, "140": 270, "175": 340}[name[2:]]
        n = yuv[y + 1].T
        tone(1200, 9); tone(1500, 1); scan(Y, ms); scan((V + n[1]) / 2, ms); scan((U + n[2]) / 2, ms); scan(n[0], ms)
    else:
        ms = {"mr73": 138, "mr90": 171, "mr115": 220, "mr140": 269, "mr175": 337, "ml180": 176.5, "ml240": 236.5, "ml280": 277.5, "ml320": 317.5}[name]
        tone(1200, 9); tone(1500, 1)
        for c, t in ((Y, ms), (V, ms / 2), (U, ms / 2)): scan(c, t); tone(1500 + c[-1] * 800 / 255, .1)

if name.startswith("bw"): ref = im.convert("L").convert("RGB")
if h == 128 or name == "robot24": ref = im.resize((w, 2 * h), Image.NEAREST)
ref.save(f"{out}/{name}_ref.png")
f = np.concatenate([s[0] for s in seg])
end = np.round(np.cumsum(np.concatenate([s[1] for s in seg])) * FS / 1000).astype(int)
x = 0.8 * np.sin(2 * np.pi / FS * np.cumsum(np.repeat(f, np.diff(end, prepend=0))))
z = np.zeros(FS)
np.concatenate([z, x, z]).astype("<f4").tofile(f"{out}/{name}.f32")
