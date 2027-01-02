#!/usr/bin/env python3
# Hellschreiber transmitter for tests/run_all.sh hell, written from the description of the modes by
# ZL1BPU (www.qsl.net/zl1bpu/HELL) with a dot font of its own: 5x7 dots, each dot two half dots high,
# one empty column before and after each character, a space five columns.
# Usage: gen_hell.py <out.f32> <out.txt> [key=value ...]     48 kHz audio, amplitude 0.8, middle 1000 Hz
#   mode=FELD|SLOW|X5|FSK105|FSK245|HELL80   shift=<Hz> (FSK, else the usual)   invert=1 swaps black and white
#   text=...  repeat=<n>  tune=<Hz>  clock=<%>  fade=<dB>  lead=<s> silence before  tail=<s> after
#   parts=text|carrier|none  seconds=<s> for carrier and none
import sys
import numpy as np

FONT = {  # rows from the top, "#" is black
    'A': ' ### |#   #|#   #|#####|#   #|#   #|#   #', 'B': '#### |#   #|#   #|#### |#   #|#   #|#### ',
    'C': ' ### |#   #|#    |#    |#    |#   #| ### ', 'D': '#### |#   #|#   #|#   #|#   #|#   #|#### ',
    'E': '#####|#    |#    |#### |#    |#    |#####', 'F': '#####|#    |#    |#### |#    |#    |#    ',
    'G': ' ### |#   #|#    |# ###|#   #|#   #| ### ', 'H': '#   #|#   #|#   #|#####|#   #|#   #|#   #',
    'I': ' ### |  #  |  #  |  #  |  #  |  #  | ### ', 'K': '#   #|#  # |# #  |##   |# #  |#  # |#   #',
    'L': '#    |#    |#    |#    |#    |#    |#####', 'M': '#   #|## ##|# # #|# # #|#   #|#   #|#   #',
    'N': '#   #|##  #|# # #|#  ##|#   #|#   #|#   #', 'O': ' ### |#   #|#   #|#   #|#   #|#   #| ### ',
    'P': '#### |#   #|#   #|#### |#    |#    |#    ', 'Q': ' ### |#   #|#   #|#   #|# # #|#  # | ## #',
    'R': '#### |#   #|#   #|#### |# #  |#  # |#   #', 'S': ' ####|#    |#    | ### |    #|    #|#### ',
    'T': '#####|  #  |  #  |  #  |  #  |  #  |  #  ', 'U': '#   #|#   #|#   #|#   #|#   #|#   #| ### ',
    'V': '#   #|#   #|#   #|#   #|#   #| # # |  #  ', 'W': '#   #|#   #|#   #|# # #|# # #|# # #| # # ',
    'X': '#   #|#   #| # # |  #  | # # |#   #|#   #', 'Y': '#   #|#   #| # # |  #  |  #  |  #  |  #  ',
    'Z': '#####|    #|   # |  #  | #   |#    |#####', '0': ' ### |#   #|#  ##|# # #|##  #|#   #| ### ',
    '3': '#####|    #|   # |  ## |    #|#   #| ### ', '5': '#####|#    |#### |    #|    #|#   #| ### ',
    '7': '#####|    #|   # |  #  | #   | #   | #   ', '9': ' ### |#   #|#   #| ####|    #|   # | ##  ',
    '=': '     |     |#####|     |#####|     |     ', '?': ' ### |#   #|    #|   # |  #  |     |  #  ', ' ': '|||||||',
}
MODES = {'FELD': (17.5, 0), 'SLOW': (17.5 / 8, 0), 'X5': (87.5, 0), 'FSK105': (17.5, 55), 'FSK245': (17.5, 245), 'HELL80': (35, 300)}

o = dict(a.split('=', 1) for a in sys.argv[3:])
rate = 48000
columns, shift = MODES[o.get('mode', 'FELD')]
shift = float(o.get('shift', shift))
rng = np.random.default_rng(1)
parts = o.get('parts', 'text')
text = ' '.join([o.get('text', 'CQ CQ DE DL0XYZ DL0XYZ PSE K = HB9XYZ DE DL0XYZ UR RST 599 QTH BERN 73')] * int(o.get('repeat', 1)))
if parts == 'text':
    bits = [0] * 14 * 3
    for c in text:
        rows = [r.ljust(5) for r in FONT[c].split('|')[:7]]
        bits += [0] * 14
        for x in range(3 if c == ' ' else 5):
            for y in range(7):
                bits += [int(rows[6 - y][x] == '#')] * 2
        bits += [0] * 14
    bits = np.array(bits + [0] * 14 * 3)
    if o.get('invert') == '1' and shift: bits = 1 - bits
    half = rate / (14 * columns * (1 + float(o.get('clock', 0)) / 100))
    n = int(len(bits) * half)
    key = bits[np.minimum((np.arange(n) / half).astype(int), len(bits) - 1)].astype(float)
    if shift == 0:
        # edges as a raised cosine, half a half dot long on each side
        m = int(half) | 1
        w = np.hanning(m + 2)[1:-1]
        key = np.convolve(key, w / w.sum(), 'same')
        f, amp = np.zeros(n), key
    else:
        f, amp = (0.5 - key) * shift, np.ones(n)
else:
    n = int(float(o.get('seconds', 60)) * rate)
    f, amp = np.zeros(n), np.full(n, 1.0 if parts == 'carrier' else 0.0)
x = 0.8 * amp * np.sin(2 * np.pi * np.cumsum(1000 + float(o.get('tune', 0)) + f) / rate)
if 'fade' in o: x *= 10 ** (-float(o['fade']) * (0.5 - 0.5 * np.cos(2 * np.pi * np.arange(n) / rate / 7)) / 20)
x = np.concatenate([np.zeros(int(float(o.get('lead', 2)) * rate)), x, np.zeros(int(float(o.get('tail', 2)) * rate))])
x.astype('<f4').tofile(sys.argv[1])
with open(sys.argv[2], 'w') as h:
    h.write((text if parts == 'text' else '') + '\n')
    for c, r in FONT.items(): h.write(c + r + '\n')
