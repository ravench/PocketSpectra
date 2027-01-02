#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""A DVB-T2 signal from GNU Radio's transmitter blocks (gr-dtv 3.10), for the test of our receiver.

  grdtv_tx.py OUT key=value ...    complex float samples at the elementary rate: frames T2-frames and
                                   the start of one more (tail samples)
OUT.nib: four bits each of I and Q in a byte instead, for the samples kept in vectors/:
  grdtv_1k_16qam.nib   n=1 gi=1/16 pp=5 syms=22 blocks=5 mod=16 rate=1/2 l1=4 frames=2 tail=16000
  grdtv_8k_64qam.nib   n=8 gi=1/32 pp=7 ext=1 syms=4 blocks=9 ti=2 mod=64 rate=1/2 rot=1 hem=1 l1=4 frames=2 tail=40000
keys: n (1..32 K) gi pp ext mod (4 16 64 256) rate short rot syms (data symbols) blocks ti l1 (2 4 16 64)
      papr (off ace tr both) hem ver lite miso scr inband t2frames frames tail
The packets carry a number and bytes made from it (dvbt2_test.cpp, grPacket)."""
import os
import sys
import numpy as np
from gnuradio import blocks, digital, dtv, gr


def packets(count):
    k = np.arange(count, dtype=np.uint32)
    p = np.zeros((count, 188), np.uint8)
    p[:, 0] = 0x47
    p[:, 1] = 1
    p[:, 3] = 0x10 | (k & 15)
    for i in range(4):
        p[:, 4 + i] = k >> (24 - 8 * i) & 255
    x = (k * np.uint32(2654435761) + np.uint32(12345)).astype(np.uint32)
    for i in range(8, 188):
        x = (x * np.uint32(1664525) + np.uint32(1013904223)).astype(np.uint32)
        p[:, i] = x >> 24
    return p.reshape(-1)


def build(c, out):
    g = lambda s: getattr(dtv, s)
    n = c["n"] * 1024
    t2gi = c["gi"] in ("1/128", "19/128", "19/256") and c["n"] >= 8 and (c["n"] != 16 or c["lite"])
    fft = g("FFTSIZE_%dK%s" % (c["n"], "_T2GI" if t2gi else ""))
    gi = g("GI_" + c["gi"].replace("/", "_"))
    a, b = map(int, c["gi"].split("/"))
    guard = n * a // b
    frame = dtv.FECFRAME_SHORT if c["short"] else dtv.FECFRAME_NORMAL
    rate = g("C" + c["rate"].replace("/", "_"))
    mod = dtv.MOD_QPSK if c["mod"] == 4 else g("MOD_%dQAM" % c["mod"])
    rot = dtv.ROTATION_ON if c["rot"] else dtv.ROTATION_OFF
    ext = dtv.CARRIERS_EXTENDED if c["ext"] else dtv.CARRIERS_NORMAL
    pp = g("PILOT_PP%d" % c["pp"])
    papr = g("PAPR_" + c["papr"].upper())
    ver = g("VERSION_%d" % c["ver"])
    pre = g("PREAMBLE_T2_%s%s" % ("LITE_" if c["lite"] else "", "MISO" if c["miso"] else "SISO"))
    hem = dtv.INPUTMODE_HIEFF if c["hem"] else dtv.INPUTMODE_NORMAL
    # signalled only from version 1.2.1 on; before that gr-dtv's own examples leave the field at 0
    hem_l1 = hem if c["ver"] > 111 else dtv.INPUTMODE_NORMAL
    inband = dtv.INBAND_ON if c["inband"] else dtv.INBAND_OFF
    l1 = {2: dtv.L1_MOD_BPSK, 4: dtv.L1_MOD_QPSK, 16: dtv.L1_MOD_16QAM, 64: dtv.L1_MOD_64QAM}[c["l1"]]
    t2, syms = dtv.STANDARD_DVBT2, c["syms"]
    np2 = {1: 16, 2: 8, 4: 4, 8: 2, 16: 1, 32: 1}[c["n"]]
    length = 2048 + (np2 + syms) * (n + guard)
    bits = 16200 if c["short"] else 64800
    count = (c["frames"] + 6) * c["blocks"] * bits // 1500 + 1000
    chain = [
        blocks.vector_source_b(packets(count).tolist(), False),
        dtv.dvb_bbheader_bb(t2, frame, rate, dtv.RO_0_35, hem, inband, c["blocks"], 4000000),
        dtv.dvb_bbscrambler_bb(t2, frame, rate),
        dtv.dvb_bch_bb(t2, frame, rate),
        dtv.dvb_ldpc_bb(t2, frame, rate, dtv.MOD_OTHER),
        dtv.dvbt2_interleaver_bb(frame, rate, mod),
        dtv.dvbt2_modulator_bc(frame, mod, rot),
        dtv.dvbt2_cellinterleaver_cc(frame, mod, c["blocks"], c["ti"]),
        dtv.dvbt2_framemapper_cc(frame, rate, mod, rot, c["blocks"], c["ti"], ext, fft, gi, l1, pp, c["t2frames"], syms,
                                 papr, ver, pre, hem_l1, dtv.RESERVED_OFF,
                                 dtv.L1_SCRAMBLED_ON if c["scr"] else dtv.L1_SCRAMBLED_OFF, inband),
        dtv.dvbt2_freqinterleaver_cc(ext, fft, pp, gi, syms, papr, ver, pre),
    ]
    if c["miso"]:
        chain.append(dtv.dvbt2_miso_cc(ext, fft, pp, gi, syms, papr))
    chain.append(dtv.dvbt2_pilotgenerator_cc(ext, fft, pp, gi, syms, papr, ver, pre, dtv.MISO_TX1, dtv.EQUALIZATION_OFF,
                                             dtv.BANDWIDTH_8_0_MHZ, n))
    if c["papr"] != "off":
        chain.append(dtv.dvbt2_paprtr_cc(ext, fft, pp, gi, syms, papr, ver, 3.3, 10, n))
    chain += [
        digital.ofdm_cyclic_prefixer(n, n + guard, 0, ""),
        dtv.dvbt2_p1insertion_cc(ext, fft, gi, syms, pre, dtv.SHOWLEVELS_OFF, 3.3),
        blocks.head(gr.sizeof_gr_complex, c["frames"] * length + c["tail"]),
        blocks.file_sink(gr.sizeof_gr_complex, out),
    ]
    tb = gr.top_block()
    tb.connect(*chain)
    if c["miso"]:
        i = [k for k, x in enumerate(chain) if "miso" in x.name()][0]
        null = blocks.null_sink(gr.sizeof_gr_complex)
        tb.connect((chain[i], 1), null)
    return tb


DEFAULT = dict(n=8, gi="1/32", pp=7, ext=0, mod=4, rate="1/2", short=1, rot=0, syms=20, blocks=4, ti=1, l1=4, papr="off",
               hem=0, ver=131, lite=0, miso=0, scr=0, inband=0, t2frames=2, frames=4, tail=45000)

if __name__ == "__main__":
    conf = dict(DEFAULT)
    for arg in sys.argv[2:]:
        key, value = arg.split("=")
        conf[key] = type(DEFAULT[key])(value)
    path = sys.argv[1]
    if not path.endswith(".nib"):
        build(conf, path).run()
    else:
        build(conf, path + ".tmp").run()
        z = np.fromfile(path + ".tmp", np.complex64)
        os.remove(path + ".tmp")
        z = z / np.sqrt(np.mean(np.abs(z) ** 2) / 2) * 2.4 + (7.5 + 7.5j)
        i, q = (np.clip(np.rint(x), 0, 15).astype(np.uint8) for x in (z.real, z.imag))
        (i << 4 | q).tofile(path)
