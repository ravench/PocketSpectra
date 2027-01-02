# SPDX-License-Identifier: GPL-2.0-or-later
# Test transmitter for packet radio on shortwave: AX.25 frames at 300 Bd as two audio tones 200 Hz
# apart (48 kHz float32), written from the AX.25 description, independent of HfPacketDecoder.
# usage: gen_hfpacket.py <out.f32> <out.txt> [key=value ...]
#   tune=Hz spread=Hz (each packet at another place within +-spread) swap=1 (tones the other way round)
#   bauderr=% weak=dB (upper tone weaker) repeat=n parts=frames|none|carrier|badcrc seconds=s
#   bits=file (a packet for each line of 0 and 1, as sent on the air, in place of the frames)
import random, sys
import numpy as np

FS, CENTER = 48000, 1000.0
opt = dict(a.split('=') for a in sys.argv[3:])
num = lambda k, d=0.0: float(opt.get(k, d))
FRAMES = [
    ('DL1ABC-9', 'APRS', ['WIDE1-1*', 'WIDE2-1'], 0x03, 0xF0, b'!4903.50N/07201.75W-HF 30 m 5 W'),
    ('HB9XYZ', 'BEACON', [], 0x03, 0xF0, b'NET105 de HB9XYZ mail drop, connect any time ' + bytes(range(32, 96))),
    ('N0CALL-1', 'DB0XYZ-7', [], 0x22, 0xF0, b'\xff\xff\xff\x7e\x7e\x00\x00\x00 bits'),   # I frame, stuffing
    ('DB0XYZ-7', 'N0CALL-1', [], 0x31, None, b''),                                         # RR
]

def addr(c, last, star=False):
    c, _, ssid = c.partition('-')
    return bytes(ord(x) << 1 for x in c.ljust(6)) + bytes([0x60 | (0x80 if star else 0) | int(ssid or 0) << 1 | last])

def fcs(data):  # X.25: division of the bits in sending order
    r = 0xFFFF
    for byte in data:
        for i in range(8):
            top = r >> 15 & 1
            r = r << 1 & 0xFFFF
            if (byte >> i & 1) ^ top: r ^= 0x1021
    r = int(f'{r ^ 0xFFFF:016b}'[::-1], 2)
    return bytes([r & 255, r >> 8])

def frame(src, dst, path, ctl, pid, info):
    a = [(dst, False), (src, False)] + [(p.rstrip('*'), p.endswith('*')) for p in path]
    return b''.join(addr(c, int(i == len(a) - 1), s) for i, (c, s) in enumerate(a)) + bytes([ctl]) + (b'' if pid is None else bytes([pid])) + info

def tones(body, f0, rnd):
    flag = [0, 1, 1, 1, 1, 1, 1, 0]
    data = body + fcs(body)
    if opt.get('parts') == 'badcrc': data = data[:-3] + bytes([data[-3] ^ 4]) + data[-2:]
    bits, ones = flag * 12, 0
    for byte in data:
        for i in range(8):
            b = byte >> i & 1
            bits.append(b)
            ones = ones + 1 if b else 0
            if ones == 5: bits.append(0); ones = 0
    bits += flag * 2
    lev, l = [], 1
    for b in bits:
        if not b: l = -l
        lev.append(l)
    return keyed(lev, f0, rnd)

def keyed(lev, f0, rnd):
    baud = 300 * (1 + num('bauderr') / 100)
    k = (np.arange(int(len(lev) * FS / baud)) * baud / FS).astype(int)
    x = np.array(lev, float)[k] * (-1 if opt.get('swap') else 1)
    amp = np.where(x > 0, 10 ** (-num('weak') / 20), 1.0)
    return amp * np.cos(2 * np.pi * np.cumsum(f0 + 100 * x) / FS + rnd.random() * 6)

rnd = random.Random(3)
parts, out, txt = opt.get('parts', 'frames'), [np.zeros(FS)], []
if parts == 'none':
    out = [np.zeros(int(num('seconds', 60) * FS))]
elif parts == 'carrier':
    out = [np.cos(2 * np.pi * (CENTER + num('tune')) * np.arange(int(num('seconds', 60) * FS)) / FS)]
elif 'bits' in opt:
    for l in open(opt['bits']):
        s = num('spread')
        out += [keyed([1 if c == '1' else -1 for c in l.strip()], CENTER + num('tune') + rnd.uniform(-s, s), rnd), np.zeros(int(FS * rnd.uniform(0.3, 0.9)))]
    out.append(np.zeros(FS))
else:
    for _ in range(int(num('repeat', 1))):
        for f in FRAMES:
            b = frame(*f)
            s = num('spread')
            out += [tones(b, CENTER + num('tune') + rnd.uniform(-s, s), rnd), np.zeros(int(FS * rnd.uniform(0.3, 0.9)))]
            if parts == 'frames': txt.append(b.hex())
    out.append(np.zeros(FS))
(0.8 * np.concatenate(out)).astype('<f4').tofile(sys.argv[1])
open(sys.argv[2], 'w').write('\n'.join(txt) + ('\n' if txt else ''))
