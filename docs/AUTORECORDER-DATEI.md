# Programmdatei des Auto-Recorders

Die Datei legt fest, **was** (Funktion), **wo** (Frequenz oder Satellit), **wie** (Modulation, Modus, Dauer) und **wann** (von Hand, Uhrzeit, Überflug) der Auto-Recorder aufnimmt. In der App: Extras → Auto-Recorder → **Export** und **Import** (ab Version 1.29.0). Ohne eigene Programme enthält der Export Beispiele.

Vorlage zum Bearbeiten: [autorecorder-beispiel.json](autorecorder-beispiel.json)

## Gliederung

```
Datei
├─ format      immer "pocketspectra-autorecorder"
├─ version     immer 1
├─ help        Erklärungen, werden beim Import überlesen
└─ programs    Liste der Programme
   ├─ name, start, …      ein Programm
   └─ steps               seine Schritte, der Reihe nach
      └─ function, mhz, … ein Schritt
```

## Regeln

1. Die Datei ist JSON, Zeichensatz UTF-8, Endung `.json`, höchstens 1 MB, höchstens 200 Programme mit je höchstens 200 Schritten.
2. Namen und Texte stehen in geraden Anführungszeichen `"…"`, Zahlen und `true`/`false` ohne. Zwischen zwei Einträgen steht ein Komma, nach dem letzten keines.
3. Feldnamen genau wie unten, mit Gross- und Kleinschreibung. Ein unbekanntes Feld ist ein Fehler, damit ein Tippfehler auffällt. Eigene Bemerkungen: ein Feld, das mit `_` beginnt, z. B. `"_notiz": "nur am Wochenende"`.
4. Frequenzen immer in MHz mit Punkt: `145.8`, `438.4125`, `3.855`. Erlaubt sind 0.01 bis 1766.
5. Ein Programm mit einem Fehler wird nicht übernommen; die App nennt Programm, Schritt und Feld. Die anderen Programme lassen sich trotzdem übernehmen.
6. Vor dem Übernehmen zeigt die App, was in der Datei steht. Ein Programm mit dem Namen eines vorhandenen ersetzt dieses, die anderen kommen dazu. Gelöscht wird nichts.

## Programm

| Feld | Pflicht | Werte | Ohne Angabe |
|---|---|---|---|
| `name` | ja | Text, höchstens 100 Zeichen | |
| `start` | nein | `"manual"` von Hand, `"time"` Uhrzeit, `"pass"` Satelliten-Überflug | `"manual"` |
| `time` | bei `time` | `"HH:MM"`, Ortszeit | |
| `date` | nein | `"JJJJ-MM-TT"`, Tag des (ersten) Starts | der nächste Tag, an dem die Uhrzeit kommt |
| `satellite` | bei `pass` | Name wie in der App (`"ISS"`) oder Katalognummer (`25544`) | |
| `minElevation` | nein | 0 bis 90, Mindesthöhe des Überflugs in Grad | 20 |
| `repeat` | nein | `true`: jeden Tag bzw. jeden Überflug | `false` |
| `planned` | nein | `true`: startet von selbst; `false`: erst mit dem Schalter „geplant“ | `false` |
| `rounds` | nein | wie oft die Schritte durchlaufen werden, `0` = endlos | 1 |
| `steps` | ja | Liste der Schritte; darf bei `pass` fehlen | bei `pass`: der Satellit |

Für `pass` braucht die App den Standort (Satelliten-Bildschirm).

## Schritt mit einer Funktion

| Feld | Pflicht | Werte |
|---|---|---|
| `function` | ja | siehe unten |
| `mhz` | je nach Funktion | Frequenz in MHz |
| `modulation` | bei `RADIO` | `WFM` `NFM` `AM` `SAM` `USB` `LSB` `CW` `DSB`; bei `SSTV` freiwillig: `NFM` `USB` `LSB` |
| `mode` | nein | `DIGIVOICE`: `AUTO` `DMR` `DPMR` `NXDN` `DSTAR` `YSF` `M17` `P25` `TETRA`; `FT8`: `FT8` `FT4` `WSPR` `JS8` `Q65` (mit dem Zeitschlitz und Tonabstand, die im Bereich FT8 eingestellt sind) `MSK144` `FST4` `FST4W` |
| `minutes` | ja | 1 bis 1440 |

| Funktionen | `mhz` |
|---|---|
| `RADIO` `PAGER` `ISM` (Sensoren) `APRS` `SONDE` `DIGIVOICE` `TETRA` `TETRAPOL` `P25` `MPT1327` `FT8` `SSTV` `FAX` `RTTY` `PSK` `OLIVIA` `MFSK` `DOMINO` `MT63` `NAVTEX` | Pflicht |
| `ADSB` `DAB` `AIS` `ACARS` `VDL2` `LORA` `DCF77` | keine, die Funktion kennt ihre Frequenzen |

## Schritt mit einem Satelliten

| Feld | Pflicht | Werte |
|---|---|---|
| `satellite` | ja | Name oder Katalognummer, statt `function` |
| `decoder` | nein | `APT` `LRPT` `SSTV` `PACKET_1200` `PACKET_9600` `FM` `CW` `BPSK_1200` `BPSK_9600`; sonst der übliche des Satelliten |
| `mhz` | nein | eine Sendefrequenz dieses Satelliten |
| `minutes` | ja, ausser beim Satelliten des Überflugs | 1 bis 1440; beim Satelliten des Überflugs zählt der ganze Überflug |

## Beispiel: SSTV-Bilder bei jedem ISS-Überflug

```json
{
  "format": "pocketspectra-autorecorder",
  "version": 1,
  "programs": [
    {
      "name": "ISS SSTV",
      "start": "pass",
      "satellite": "ISS",
      "minElevation": 10,
      "repeat": true,
      "planned": true,
      "steps": [
        { "satellite": "ISS", "decoder": "SSTV", "mhz": 145.8 }
      ]
    }
  ]
}
```
