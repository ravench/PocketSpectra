#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-2.0-or-later
# Builds app/src/main/assets/satellites.tsv: amateur satellites whose downlink one of the app's
# decoders reads (packet AX.25 1200 Bd AFSK and 9600 Bd G3RUH, SSTV, FM voice, CW beacons, telemetry in BPSK 1200 and 9600 Bd), from the SatNOGS
# DB (transmitters, CC BY-SA 4.0, https://db.satnogs.org). Only downlinks the SatNOGS network
# heard (an observation rated "good") in the last DAYS days are kept. Then appends the orbital
# elements of those satellites (CelesTrak) to app/src/main/assets/tle.txt.
# Usage: make_satellites.py <repo root>
import datetime
import json
import sys
import time
import urllib.error
import urllib.request

DAYS = 60
UA = {"User-Agent": "PocketSpectra-build (+https://github.com/Krypt0pr0xy/PocketSpectra)"}
# satellites the app lists itself (weather satellites, ISS): not taken from the catalogue
BUILT_IN = {57166, 59051, 33591, 25338, 28654, 25544}


def get(url, required=True):
    for i in range(5):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
                return r.read().decode("utf-8")
        except urllib.error.HTTPError as e:  # rate limit: wait as long as the server asks
            if e.code == 404 and not required:
                return None
            wait = int(e.headers.get("Retry-After", "60")) + 5 if e.code == 429 else 30 * (i + 1)
            print(f"  retry in {wait} s {url}: {e}", file=sys.stderr, flush=True)
            time.sleep(wait)
        except Exception as e:  # a slow answer: try again after a pause
            print(f"  retry {url}: {e}", file=sys.stderr, flush=True)
            time.sleep(30 * (i + 1))
    if required:
        raise SystemExit(f"failed: {url}")
    return None


def decoder(t):
    """The app's decoder for a SatNOGS transmitter, or None."""
    mode, baud, desc = t["mode"] or "", t["baud"] or 0, (t["description"] or "").lower()
    if mode == "AFSK" and baud == 1200:
        return "PACKET_1200"
    if mode in ("FSK", "GMSK") and baud == 9600 and ("ax.25" in desc or "ax25" in desc or "g3ruh" in desc):
        return "PACKET_9600"
    # AO-40 FEC (FUNcube) and AX.25 are both looked for; other framings in BPSK come to nothing
    if mode in ("BPSK", "DBPSK") and baud == 1200:
        return "BPSK_1200"
    if mode in ("BPSK", "DBPSK") and baud == 9600 and ("ax.25" in desc or "ax25" in desc or "g3ruh" in desc):
        return "BPSK_9600"
    if mode == "SSTV":
        return "SSTV"
    if mode == "FM" and (t["type"] == "Transponder" or "repeater" in desc or "voice" in desc):
        return "FM"
    # Morse beacons in the amateur satellite bands; the bare carriers listed as CW say nothing
    if mode == "CW" and t["type"] == "Transmitter" and not any(w in desc for w in ("carrier", "psk", "fsk")) and any(
            lo <= (t["downlink_low"] or 0) <= hi for lo, hi in ((29_300_000, 29_510_000), (144_000_000, 146_000_000), (435_000_000, 438_000_000))):
        return "CW"
    return None


def main(root):
    if "--tle-only" in sys.argv:  # the catalogue as it is, new orbital elements only
        rows = [l.rstrip("\n").split("\t") for l in open(f"{root}/app/src/main/assets/satellites.tsv", encoding="utf-8") if not l.startswith("#") and l.strip()]
        rows = [(int(r[0]), *r[1:]) for r in rows]
        head = open(f"{root}/app/src/main/assets/satellites.tsv", encoding="utf-8").readline()
        return elements(root, rows, head)
    tx = json.loads(get("https://db.satnogs.org/api/transmitters/?format=json&alive=true&status=active"))
    sats = {s["sat_id"]: s for s in json.loads(get("https://db.satnogs.org/api/satellites/?format=json&in_orbit=true"))}
    now = datetime.datetime.now(datetime.timezone.utc)
    start = (now - datetime.timedelta(days=DAYS)).strftime("%Y-%m-%dT%H:%M:%SZ")
    end = now.strftime("%Y-%m-%dT%H:%M:%SZ")
    cand = []
    for t in tx:
        s = sats.get(t["sat_id"])
        f = t["downlink_low"] or 0
        d = decoder(t)
        if s and d and 24_000_000 < f < 1_766_000_000 and t["norad_cat_id"] not in BUILT_IN:
            cand.append((t, s, f, d))
    # transmitters the network heard: one request per satellite (its latest good observations),
    # the anonymous API allows only a few requests
    heard = set()
    for cat in sorted({t["norad_cat_id"] for t, _, _, _ in cand}):
        obs = json.loads(get(f"https://network.satnogs.org/api/observations/?format=json&norad_cat_id={cat}&status=good&start={start}&end={end}"))
        heard |= {o["transmitter"] for o in obs}
        print(f"  {cat}: {len(obs)} good observations", flush=True)
        time.sleep(10)
    rows = []
    seen = set()
    for t, s, f, d in cand:
        key = (t["norad_cat_id"], f, d)
        if t["uuid"] not in heard or key in seen:
            continue
        seen.add(key)
        name = s["name"].strip()
        desc = " ".join((t["description"] or "").split())[:60]
        rows.append((t["norad_cat_id"], name, f, d, desc))
    rows.sort(key=lambda r: (r[1].lower(), r[2]))
    elements(root, rows, f"# NORAD\tName\tFrequenz\tDecoder\tBeschreibung  (Quelle: SatNOGS DB, CC BY-SA 4.0; gehört {now:%Y-%m-%d})\n")


def elements(root, rows, head):
    # orbital elements: the CelesTrak groups hold nearly all of them; a missing one by its number
    want = {r[0] for r in rows} | BUILT_IN
    tles = {}
    for group in ("amateur", "weather", "stations", "cubesat"):
        lines = [l.rstrip() for l in get(f"https://celestrak.org/NORAD/elements/gp.php?GROUP={group}&FORMAT=TLE").splitlines() if l.strip()]
        for i in range(0, len(lines) - 2, 3):
            cat = int(lines[i + 1][2:7])
            if cat in want:
                tles[cat] = "\n".join(lines[i:i + 3])
    for cat in sorted(want - tles.keys()):
        lines = [l.rstrip() for l in (get(f"https://celestrak.org/NORAD/elements/gp.php?CATNR={cat}&FORMAT=TLE", required=False) or "").splitlines() if l.strip()]
        if len(lines) >= 3 and lines[1].startswith("1 "):
            tles[cat] = "\n".join(lines[:3])
        time.sleep(1)
    with open(f"{root}/app/src/main/assets/tle.txt", "w", encoding="utf-8") as o:
        o.write("\n".join(tles[c] for c in sorted(tles)) + "\n")
    print(f"{len(rows)} downlinks of {len({r[0] for r in rows})} satellites, {len(tles)} element sets")
    missing = {r[0] for r in rows} - tles.keys()
    if missing:  # without orbital elements no passes: left out
        print(f"no elements, left out: {sorted(missing)}")
    with open(f"{root}/app/src/main/assets/satellites.tsv", "w", encoding="utf-8") as o:
        o.write(head)
        for r in rows:
            if r[0] in tles:
                o.write("\t".join(str(x) for x in r) + "\n")


main(sys.argv[1])
