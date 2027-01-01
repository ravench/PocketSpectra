# SPDX-License-Identifier: GPL-2.0-or-later
# Pictures whose beginning was missed: PD120 (ISS) and Robot36 through the receiver's FM path, cut or
# weak, into the app's decoder. Checks how many pictures it keeps, the line they start at and their
# error, that a new picture ends an unfinished one, and that noise and packets give none.
# Usage: part.py <work dir with tap, java/out and the pictures of gen_sstv.py>
import re
import subprocess
import sys

import numpy as np
from PIL import Image

D = sys.argv[1]
bad = 0


def tap(name, out, snr):
    subprocess.run([f"{D}/tap", f"{D}/{name}.f32", f"{D}/{out}.f32", "fm", str(snr), "0", "narrow"], check=True, stdout=subprocess.DEVNULL)


def check(label, audio, ref, want, cut=()):
    """want: per picture (mode, whole, first line, tolerance, biggest error), the line None without a reference"""
    global bad
    r = subprocess.run(["java", "-cp", f"{D}/java/out", "-Dstdout.encoding=UTF-8", "SstvPartTest", f"{D}/{audio}.f32", ref, "-", *map(str, cut)],
                       check=True, capture_output=True, text=True).stdout.splitlines()
    ok = r[-1] == f"{len(want)} Bilder"
    for line, (mode, whole, at, tol, most) in zip(r, want):
        ok &= line.startswith(mode) and (" ganz" in line) == whole
        if at is not None:
            m = re.search(r"ab Zeile (-?\d+), Fehler ([\d.]+)", line)
            ok &= bool(m) and abs(int(m[1]) - at) <= tol and float(m[2]) <= most
    bad += not ok
    print(f"   {label}: {'; '.join(r)}{'' if ok else '  SSTV FAIL'}")


for m in ("pd120", "robot36"):
    Image.open(f"{D}/{m}_ref.png").convert("RGB").save(f"{D}/{m}_ref.ppm")
    for snr in (25, 0):
        tap(m, f"{m}_t{snr}", snr)
P, R = "PD 120", "Robot 36"
pd, ro = f"{D}/pd120_ref.ppm", f"{D}/robot36_ref.ppm"
check("PD120, Kopf fehlt", "pd120_t25", pd, [(P, False, 0, 2, 5)], (1.5, 999))
check("PD120 ab 30 s", "pd120_t25", pd, [(P, False, 112, 3, 5)], (30, 999))
check("PD120 ab 80 s", "pd120_t25", pd, [(P, False, 308, 3, 5)], (80, 999))
check("PD120 bei 0 dB", "pd120_t0", pd, [(P, False, 0, 3, 36)])
check("Robot36 ab 20 s", "robot36_t25", ro, [(R, False, 122, 4, 6)], (20, 999))
check("Robot36 bei 0 dB", "robot36_t0", ro, [(R, False, 0, 4, 36)])

a = {m: np.fromfile(f"{D}/{m}_t25.f32", "<f4") for m in ("pd120", "robot36")}
np.concatenate([a["pd120"][:60 * 48000], a["robot36"]]).astype("<f4").tofile(f"{D}/abgebrochen.f32")
check("PD120 abgebrochen, dann Robot36", "abgebrochen", "-", [(P, False, None, 0, 0), (R, True, None, 0, 0)])
np.concatenate([a["pd120"][60 * 48000:], a["robot36"]]).astype("<f4").tofile(f"{D}/ende.f32")
check("Ende von PD120, dann Robot36", "ende", "-", [(P, False, None, 0, 0), (R, True, None, 0, 0)])

# five minutes of an open channel, and 1200 Bd packet tones (they cross 1200 Hz all the time)
np.zeros(300 * 48000, "<f4").tofile(f"{D}/leer.f32")
tap("leer", "leer_fm", 25)
check("Rauschen, 5 min", "leer_fm", "-", [])
bits = np.random.default_rng(1).integers(0, 2, 180 * 1200)
f = np.repeat(np.where(bits, 1200.0, 2200.0), 40)
(0.5 * np.sin(2 * np.pi * np.cumsum(f) / 48000)).astype("<f4").tofile(f"{D}/pakete.f32")
check("Paketfunk, 3 min", "pakete", "-", [])
sys.exit(1 if bad else 0)
