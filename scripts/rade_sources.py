#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
"""Copies what the RADE receiver needs into third_party/rade.

  python3 -I scripts/rade_sources.py <rade_c checkout> <opus-1.6.1 source folder>

From rade_c (https://github.com/freedv/rade_c): the receivers of RADE V1 and V2 with their networks.
From Opus: the FARGAN vocoder and the neural network code both use. Two things are changed, nothing
else: the float copies of the quantised weights are left out (#ifndef DISABLE_DEBUG_FLOAT; they are
most of each weight file, and the int8 weights beside them are what Opus itself computes with), and
nnet.c gets the larger scratch buffer that rade_c's cmake/PatchOpus.cmake sets.
"""
import pathlib
import re
import shutil
import subprocess
import sys

RADE = "rade_acq rade_bpf rade_dec rade_dec_data rade_dec_v2 rade_dec_v2_data rade_dsp rade_ofdm rade_rx rade_rx_v2 rade_sync rade_sync_data rade_v2_ofdm".split()
OPUS = "fargan fargan_data nnet nnet_default parse_lpcnet_weights".split()


def without_float_copies(text):
    out, depth, skip = [], 0, 0
    for line in text.splitlines(keepends=True):
        s = line.strip()
        if s == "#undef DISABLE_DEBUG_FLOAT":
            continue
        if s.startswith("#if"):
            depth += 1
            if not skip and s == "#ifndef DISABLE_DEBUG_FLOAT":
                skip = depth
        ends = s.startswith("#endif")
        if not skip:
            out.append(line)
        if ends:
            if skip == depth:
                skip = 0
            depth -= 1
    return "".join(out)


def main():
    rade, opus = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
    dst = pathlib.Path(__file__).resolve().parent.parent / "third_party" / "rade"
    config = dst / "config.h"
    src = [rade / "src" / (n + ".c") for n in RADE] + [opus / "dnn" / (n + ".c") for n in OPUS]
    inc = ["-I" + str(p) for p in (dst, opus / "include", opus / "dnn", opus / "celt", opus / "silk", opus, rade / "src")]
    deps = subprocess.run(["gcc", "-MM", "-DHAVE_CONFIG_H", *inc, *map(str, src)], check=True, capture_output=True, text=True).stdout
    # the headers only some CPUs include
    files = set(re.findall(r"[^\s\\:]+\.[ch]\b", deps)) | {str(opus / "dnn" / n) for n in ("vec_neon.h", "vec_avx.h", "vec.h")}
    for f in sorted(map(pathlib.Path, files)):
        f = f.resolve()
        if f == config.resolve():
            continue
        try:
            rel = pathlib.Path("opus") / f.relative_to(opus.resolve())
        except ValueError:
            rel = f.relative_to(rade.resolve())
        text = f.read_text(encoding="utf-8")
        if f.name.endswith("_data.c"):
            text = without_float_copies(text)
        if f.name == "nnet.c":
            text, n = re.subn(r"#define MAX_CONV_INPUTS_ALL .*", "#define MAX_CONV_INPUTS_ALL 2048  /* RADE V2's decoder: up to 1792 */", text)
            assert n == 1
        out = dst / rel
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(text, encoding="utf-8")
    shutil.copy(rade / "LICENSE", dst / "LICENSE")
    shutil.copy(opus / "COPYING", dst / "opus" / "COPYING")


main()
