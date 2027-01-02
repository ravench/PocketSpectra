#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Makes app/src/main/assets/js8words.txt, the word list of JS8's compressed text, from the source of JS8Call.

Usage: python3 scripts/make_js8words.py jsc_map.cpp

jsc_map.cpp is a file of JS8Call 2.2.0 (GPL-3.0). The list is part of the protocol: line n (from 0) is what
code word n stands for. UTF-8, with \\n and \\\\ written as such.
"""
import re
import sys
from pathlib import Path

WORDS = 262144
ENTRY = re.compile(r'^\s+\{"((?:[^"\\]|\\.)*)"(?: /\*.*?\*/)?, *(\d+), *(\d+)\}', re.M)
SIMPLE = {"n": "\n", "r": "\r", "t": "\t"}


def unescape(s: str) -> str:
    return re.sub(r"\\(x[0-9A-Fa-f]{2}|.)", lambda m: chr(int(m[1][1:], 16)) if len(m[1]) == 3 else SIMPLE.get(m[1], m[1]), s)


def main() -> None:
    found = ENTRY.findall(Path(sys.argv[1]).read_text("latin-1"))
    if [int(i) for _, _, i in found] != list(range(WORDS)):
        sys.exit(f"{len(found)} entries, expected {WORDS} in order")
    words = [unescape(w) for w, _, _ in found]
    out = Path(__file__).resolve().parent.parent / "app/src/main/assets/js8words.txt"
    out.write_bytes("".join(w.replace("\\", "\\\\").replace("\n", "\\n") + "\n" for w in words).encode())
    print(f"{out}: {len(words)} words, {out.stat().st_size} bytes")


main()
