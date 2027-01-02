<p align="center">
  <img src="docs/icon.png" width="96" alt="Pocket-Spectra-Icon">
</p>

<h1 align="center">Pocket Spectra</h1>

<p align="center">
  <b>Funkempfänger für Android mit RTL-SDR-Stick: Radio, DAB+, Flugzeuge, Funksensoren, Satelliten, Schiffe und mehr in einer App.</b><br>
  Stick am USB-Anschluss oder im Netzwerk (rtl_tcp). Treiber eingebaut, kein Konto, funktioniert komplett ohne Internet.
</p>

<p align="center">
  <a href="https://github.com/Krypt0pr0xy/PocketSpectra/raw/apk/PocketSpectra.apk"><img src="https://img.shields.io/badge/Download-APK-2EA66F?style=for-the-badge&logo=android&logoColor=white" alt="APK herunterladen"></a>
  <img src="https://img.shields.io/badge/Android-9%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 9+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/C%2B%2B-eigene%20DSP-00599C?style=for-the-badge&logo=cplusplus&logoColor=white" alt="C++">
</p>

<p align="center">
  <img src="docs/screens.png" alt="UKW mit RDS, DAB+, Flugzeuge, Funksensoren 433 MHz und FT8">
</p>

## Funktionen

| | |
|---|---|
| 📻 **Radio** | UKW-Stereo mit RDS (Sendername meist nach unter 1 s, Radiotext, Verkehrsfunk), NFM, AM, AM-Sync, USB, LSB, CW, DSB; Lang-, Mittel- und Kurzwelle mit RTL-SDR Blog V4 oder Direct Sampling |
| 📈 **Spektrum & Wasserfall** | Mit dB-Skala, Bandplan-Streifen und einblendbaren Ebenen (Amateurfunk-Bandplan DL, CB, PMR446, Freenet, LPD, Seefunk, DX-Spots), Zwei-Finger-Zoom, großes Spektrum im Querformat; Filter im Tuner so eng wie nötig (R820T/R828D); Störlinien von Hand oder per Werksabgleich herausfiltern |
| 🔎 **Scanner** | Sichtbares Spektrum, Speicherkanäle, Bänder und Bereiche, mit automatischer Rauschsperre; CTCSS und DCS; Tonsignale DTMF, Fünftonruf und Doppelton |
| 🎶 **DAB+** | Sendersuchlauf 5A–13F, Favoriten, Radiotext und Slideshow |
| ✈️ **Flugzeuge** | ADS-B auf 1090 MHz mit Karte, Flugspuren, Radar, Foto, Airline und Route; ACARS (4 Kanäle) und VDL2 |
| 🌡️ **Funksensoren** | Über 250 Sensortypen auf 433 / 868 / 315 / 915 MHz (rtl_433), dazu Signalanalyse mit Rohsignal |
| 🎙️ **Digitaler Sprechfunk** | DMR, dPMR, NXDN, D-STAR, System Fusion, M17, P25 und TETRA mit Sprache |
| 🛰️ **Satelliten & Wetter** | Überflugvorhersage, Meteor-LRPT, Amateurfunk-Satelliten mit Doppler-Nachführung, automatischer Empfang am Überflug; Radiosonden (RS41, DFM, M10/M20) mit Flugbahn und Landeschätzung |
| 🚢 **Schiffe & APRS** | AIS auf beiden Kanälen, APRS 300/1200/9600 Bd (auch FX.25 und IL2P) mit Karte und Paket-Monitor |
| 📟 **Digitale Betriebsarten** | Pager (POCSAG, FLEX), SSTV, Wetterfax, RTTY, PSK31, Olivia, Hell, MFSK (Shortwave Radiogram, mit Bildern), DominoEX, Thor, MT63, NAVTEX, LoRa (Meshtastic, MeshCore, LoRa-APRS), FT8/FT4, WSPR, JS8, Satelliten-Telemetrie (BPSK, FUNcube), Q65, MSK144 (Meteorscatter), FST4/FST4W, DCF77-Zeitzeichen, Netzanzeige für TETRA, Tetrapol und P25, MPT1327-Kanalanzeige, Erkennung von HDLC-Datenfunk mit 4800 bit/s, Erkennung von Funk-Zählern (Wireless M-Bus), Erkennung der Iridium-Satelliten, DECT-Belegung (mit HackRF/rad1o), Analog-TV (ATV in FM mit HackRF/rad1o, AM), digitales Amateurfunk-Fernsehen (DVB-S/S2, QO-100), DVB-T, Morse-Decoder, FreeDV (mit RADE) |
| 📶 **SNR-Anzeige** | Signal-Rausch-Abstand der laufenden Funktion oben in der App und in der Benachrichtigung |
| 🎚️ **Eigene Gain-Regelung** | Ein Profil je Signalart (UKW, Analog, DAB+, ADS-B, Pakete, Digital, Satellit), auf echten Sticks eingemessen; wahlweise die Tuner-AGC |
| 🔌 **Stabil am USB** | Verbindet nach Wackelkontakt selbst neu; ein hängender Stick wird zurückgesetzt wie Ab- und Anstecken |
| ⭐ **Favoriten-Leiste** | Jede Funktion, auch DAB+ oder ADS-B, und eigene Frequenzen als Favorit unten in der Leiste |
| 🌐 **Stick im Netzwerk** | Stick an einem Raspberry Pi oder BeagleBone mit rtl_tcp; die App sucht Server im eigenen WLAN und bietet sie an, verbunden wird nur auf Tipp |
| 📐 **Extras** | Bandplan, Antennenrechner (startet mit der Frequenz der aktuellen Funktion), Aufnahmen als WAV und Rohsignal, Auto-Recorder (Programme im Hintergrund, geplant oder beim Satelliten-Überflug, Bericht als HTML/PDF), DX-Cluster (nur lesen, ab Werk aus), Anleitung mit Suche, Widgets für Radio und Satelliten-Überflüge |
| 🎨 **5 Designs** | Standard, Kontrast, Feuilleton, Magazin, Terminal, jeweils hell und dunkel, gleich wie in allen Pocket-Apps |
| 🌍 **6 Sprachen** | Englisch, Deutsch, Spanisch, Französisch, Portugiesisch, Chinesisch; Handy und Tablet, hoch und quer |
| ⬆️ **Update in der App** | Testversion vom Branch `apk`: *Einstellungen → Nach Updates suchen* lädt die neue Version und prüft Paket, Version und Signatur, bevor Android installiert |

**Alles, was die App kann: [docs/FEATURES.md](docs/FEATURES.md)** · Technik und Tests: [docs/FUNKTIONSLISTE.md](docs/FUNKTIONSLISTE.md) · Bedienung: [docs/BEDIENUNGSANLEITUNG.md](docs/BEDIENUNGSANLEITUNG.md) · Rechtslage beim Empfang in elf europäischen Ländern: [docs/RECHTSLAGE.md](docs/RECHTSLAGE.md)

## Designs

<p align="center">
  <img src="docs/themes.png" alt="Die fünf Designs in hell und dunkel">
</p>

## Installation

1. [**PocketSpectra.apk**](https://github.com/Krypt0pr0xy/PocketSpectra/raw/apk/PocketSpectra.apk) auf dem Handy herunterladen und öffnen.
2. Falls gefragt: *Installation aus unbekannten Quellen* erlauben.
3. RTL-SDR-Stick über einen USB-OTG-Adapter anstecken, oder einen rtl_tcp-Server im WLAN verwenden ([docs/RTL_TCP_SERVER.md](docs/RTL_TCP_SERVER.md)).
4. Spätere Versionen: Die Testversion sucht beim Start selbst nach Updates (abschaltbar unter *Einstellungen* mit „Beim Start nach Updates suchen“) und auf *Einstellungen → Nach Updates suchen*. Nur diese Testversion hat ein Update in der App; Store- und F-Droid-Versionen enthalten es nicht.

Die neueste Version ist immer die APK oben. Die [Releases](https://github.com/Krypt0pr0xy/PocketSpectra/releases) mit Versions-Tag (z. B. `v1.18.15`) sind getestete Stände, auf die sich Fehlerberichte beziehen können; bitte im Bericht die Version aus *Einstellungen → Über* angeben.

### Linux (Debian, Ubuntu, Raspberry Pi, Arch, CachyOS)

Am einfachsten über die **Paketquelle** für pacman oder apt: einmal einrichten, danach kommt jede neue Version mit dem System-Update. Anleitung: [docs/LINUX.md, „Updates“](docs/LINUX.md#updates).

Die gleiche App lässt sich als .deb für PC (amd64) und Raspberry Pi (arm64) bauen: `scripts/build-linux.sh`, dann `sudo apt install ./build/linux/pocketspectra_<version>_<arch>.deb`; für Arch und CachyOS entsteht daneben ein pacman-Paket (`sudo pacman -U ./pocketspectra-<version>-1-x86_64.pkg.tar.zst`). Fertige Pakete hängen ab dem ersten Versions-Tag mit Linux-Build an den [Releases](https://github.com/Krypt0pr0xy/PocketSpectra/releases). Unter Linux gibt es zusätzlich eine Kommandozeile ohne Fenster (`pocketspectra run adsb --json`, auch als Dienst auf einem Pi ohne Bildschirm). Mehr dazu in [docs/LINUX.md](docs/LINUX.md).

## Offline und Datenschutz

Alles funktioniert ohne Internet. Mit Internet kommen dazu: Kartenkacheln, solange eine Karte offen ist
(tile.openstreetmap.org oder ein eigener Kachelserver), aktuelle Satelliten-Bahndaten beim Öffnen der
Satellitenseite (celestrak.org), auf Wunsch Offline-Straßenkarten (download.mapsforge.org), nur wenn
eingeschaltet Flugzeugtyp und -route (adsbdb.com) und das Foto von der Adresse, die adsbdb.com nennt (ohne Foto dort: planespotters.net, nur mit der ICAO-Adresse), nur wenn eingeschaltet die DX-Cluster-Spots (dxsummit.fi), und in der Testversion die
Update-Prüfung bei GitHub (beim Start, abschaltbar). „Pulse online“ in der Signalanalyse öffnet nur auf Tipp
triq.org im Browser, die Pulsdaten des Signals stehen in der Adresse; ebenso öffnet ein Tipp auf eine Adresse
unter „Lizenzen und Quellcode“ die Projektseite im Browser. Ein rtl_tcp-Server, den du einträgst,
kann auch außerhalb des eigenen Netzes stehen. Ohne Stick sucht die App einmal beim Start und auf Knopfdruck
im eigenen privaten Netz nach rtl_tcp-Servern; das bleibt im lokalen Netz. Der Standort bleibt auf dem Gerät; neu bestimmt wird er nur
auf Tipp auf „Zum eigenen Standort“ auf einer Karte (einmal, über den Standortdienst des Geräts). Keine Werbung,
kein Tracking, kein Konto. Liste in der App unter *Einstellungen → Über* und in [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md).
Datenschutzerklärung (deutsch und englisch): [docs/PRIVACY.md](docs/PRIVACY.md).

## Für Entwickler

```bash
scripts/setup_toolchain.sh            # einmalig: JDK, Android SDK/NDK
scripts/build_tools.sh                # nur nach Änderungen an rtl_433 / dump1090 / multimon-ng / meteor
./gradlew build                       # App, Lint und alle JUnit-/UI-Tests
./gradlew assembleStoreRelease        # -> app/build/outputs/apk/store/release/app-store-release.apk (F-Droid, Stores: ohne Updater)
./gradlew assembleDirectRelease       # -> app/build/outputs/apk/direct/release/app-direct-release.apk (Testversion mit Update in der App)
./gradlew assembleRelease             # beide
scripts/build-linux.sh                # Linux-Paket -> build/linux/pocketspectra_<version>_<arch>.deb
scripts/publish-apk.sh                # Testversion bauen und auf Branch apk veröffentlichen (version.json fürs Update)
```

**Signatur:** Release-APKs werden mit dem eigenen Schlüssel `keystore/pocketspectra-release.jks` signiert. Passwörter stehen in `keystore.properties`. Beide liegen nicht in Git und müssen sicher aufbewahrt werden: Ohne sie lassen sich keine Updates mehr ausliefern, die über eine installierte Version passen. Fehlt `keystore.properties`, ist das Release-APK unsigniert (`app-store-release-unsigned.apk`) und lässt sich so nicht installieren; der Build sagt das in einer Zeile. Das ist Absicht: Ein versehentlich mit dem Debug-Schlüssel signiertes Release ließe sich später nicht aktualisieren, und F-Droid braucht einen unsignierten Build. Nur zum Ausprobieren am eigenen Gerät signiert `./gradlew assembleRelease -PallowDebugSigning` mit dem Debug-Schlüssel.

### Tests

```
tests/run_all.sh                                   # Signalpfade: dsp wfm snr tone scan tunerfilter perf nr afc sonde sonde_dfm sonde_m10 sonde_m20 sonde_types vdl2 dmr dpmr rds ais acars engine dab ism adsb pager aprs sstv apt lrpt ft8 js8 q65 fst4 cw packet bpsk dstar ysf m17 fax freedv rtty psk olivia hell mfsk domino mt63 navtex lora dcf77 tetra tetrapol p25 p25voice p25p2 mbelib atv dvbt ts dvbs dvbt2
./gradlew :app:testDebugUnitTest                    # JUnit (Parser, Antennenrechner, …) beider Ausgaben (store, direct)
./gradlew :app:testStoreDebugUnitTest --tests '*Gallery*' -Proborazzi.test.record=true
                                                   # Bildschirmfotos aller Ansichten in 4 Größen + Schrift 130 % -> app/build/gallery
```

Die Signaltests erzeugen eigene Testsignale (z. B. RDS-, AIS- und ACARS-Sender) oder nutzen echte Aufnahmen aus `tests/data` und prüfen, ob die App sie dekodiert. Drei dieser Aufnahmen haben an ihrer Quelle keine Lizenzangabe und liegen deshalb nicht im Repository; `tests/run_all.sh` lädt sie beim ersten Lauf mit `scripts/fetch_testdata.sh` (Quellen: [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md)).

### Projektordner

```
├── app/                      Android-App (Kennung app.pocketspectra)
│   └── src/
│       ├── main/cpp/         Engine: USB/rtl_tcp, DSP, RDS, AIS, ACARS, Audio, DAB (C++)
│       ├── main/java/app/pocketspectra/
│       │   ├── sdr/          Steuerung: Radio.kt, Runner für die Decoder
│       │   ├── ui/           Bildschirme (Jetpack Compose)
│       │   ├── data/         Bänder, Kanäle, Einstellungen, Antennenrechner, Karten
│       │   ├── sat/          Bahnberechnung (SGP4)
│       │   └── apt/          NOAA-APT-Decoder
│       ├── main/jniLibs/     vorgebaute Decoder (lib*.so je ABI)
│       └── test/             JUnit-Tests und Bildschirmfotos aller Ansichten
├── desktop/                  Linux-Ausgabe: Compose Desktop, Ersatz der Android-Teile, Engine-Build (docs/LINUX.md)
├── third_party/              alle Fremdbibliotheken als Quellcode (siehe docs/THIRD_PARTY.md)
├── scripts/                  Toolchain, Decoder-Build, Grundkarte, Airline-Tabelle
├── tests/run_all.sh          Tests aller Signalpfade auf dem PC
├── releases/                 fertige APKs, nur lokal (nicht in Git; veröffentlicht als GitHub-Release)
└── docs/                     Bedienungsanleitung, Funktionsliste, Projektplan, Gerätetest, Fremdbibliotheken, Bildschirmfotos
```

### Architektur

```
USB-Stick ──fd──▶ librtlsdr (rtlsdr_open_fd) ──┐
rtl_tcp-Server ──TCP──▶ TcpSdr (sdr_device.cpp) ┴─▶ Engine (C++)
                                                  ├─ Spektrum (FFT) ──────────────────▶ UI
                                                  ├─ AnalogRx 1,92 MS/s ─▶ 48 kHz ────▶ AAudio
                                                  │     ├─ RDS-Decoder
                                                  │     ├─ NFM-Abgriff ─FIFO─▶ multimon-ng (Pager), SSTV, APT
                                                  │     └─ Ton-Abgriff 48 kHz ─▶ 12 kHz, Zeitschlitze ─▶ ft8_lib (FT8/FT4), eigene Decoder (WSPR, JS8, Q65, MSK144, FST4/FST4W)
                                                  ├─ DabRx 2,048 MS/s ─▶ welle.io ────▶ AAudio
                                                  ├─ AisRx 288 kS/s (2 Kanäle)
                                                  ├─ AcarsRx 960 kS/s (4 Kanäle)
                                                  └─ Roh-FIFO ─┬─ 250 kS/s ─▶ rtl_433  (JSON / Analyse)
                                                               ├─ 2,4 MS/s ─▶ dump1090 (aircraft.json)
                                                               └─ 250 kS/s ─▶ meteor_demod ─▶ meteor_decode
```

Die externen Decoder laufen als eigene Prozesse. Stürzt einer ab, läuft die App weiter.

## Lizenz

Die App (Oberfläche und `libpocketspectra.so`) steht als Ganzes unter **GPL-3.0-or-later**, Lizenztext in [LICENSE](LICENSE). Der Grund: In `libpocketspectra.so` sind Dateien aus welle.io gelinkt, die unter GPL-3.0-or-later stehen, und die Bibliotheken unter Apache-2.0 und LGPL-3.0 vertragen sich mit GPLv3, aber nicht mit GPLv2. Die fünf mitgelieferten Programme (rtl_433, dump1090, multimon-ng, meteor_demod, meteor_decode) sind eigenständige Programme unter ihren eigenen Lizenzen; rtl_433 steht wegen des enthaltenen Mongoose insgesamt nur unter GPL Version 2.

Der eigene Code von Pocket Spectra (alle Dateien mit `SPDX-License-Identifier: GPL-2.0-or-later`) bleibt unter GPL-2.0-or-later: Wer nur diese Dateien übernimmt, darf sie weiterhin nach GPL Version 2 oder später verwenden. Der Text der GPLv2 liegt in [LICENSES/GPL-2.0-or-later.txt](LICENSES/GPL-2.0-or-later.txt).

Die enthaltene Software hat eigene Lizenzen: librtlsdr, rtl_433 und dump1090 GPL-2.0-or-later; welle.io und multimon-ng GPL-2.0-or-later mit Teilen unter GPL-3.0-or-later (die DABlin-Dateien in welle.io, die FLEX-Decoder in multimon-ng); Mongoose in rtl_433 GPL-2.0-only; libusb, mpg123 und libfec LGPL-2.1; mapsforge LGPL-3.0; AndroidX, Compose, Kotlin, osmdroid, Coil Apache-2.0; dazu MIT (u. a. ft8_lib), ISC, BSD und 0BSD. Die Tabelle steht in [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md), die vollständige Liste mit Urheberzeilen in [app/src/main/assets/licenses.json](app/src/main/assets/licenses.json), die Lizenztexte in [LICENSES/](LICENSES). In der App: Einstellungen → „Über Pocket Spectra“ → „Lizenzen und Quellcode“.
