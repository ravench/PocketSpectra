# Mitgelieferte Fremdbibliotheken

Die Quellen aller nativen Bibliotheken liegen vollständig in `third_party/` (vendored). Die Kotlin-/Java-Bibliotheken der letzten Tabellenzeilen lädt Gradle von Maven Central und Google.

| Bibliothek | Upstream | Commit / Version | Lizenz (SPDX) | Zweck |
|---|---|---|---|---|
| libusb | https://github.com/libusb/libusb.git | a46f434 (1.0.30) | LGPL-2.1-or-later | USB-Zugriff |
| rtl-sdr | https://gitea.osmocom.org/sdr/rtl-sdr.git | 797f814 | GPL-2.0-or-later | RTL2832U-Treiber |
| libhackrf | https://github.com/greatscottgadgets/hackrf.git, nur `host/libhackrf/src` | 1cfe7df (v2026.01.3) | BSD-3-Clause (Dateiköpfe; das HackRF-Repository als Ganzes GPL-2.0, `COPYING` liegt bei) | HackRF One, rad1o (nur Empfang) |
| welle.io | https://github.com/AlbrechtL/welle.io.git | 512558d (2.7) | GPL-2.0-or-later, die aus DABlin übernommenen Dateien (`dab_decoder`, `dabplus_decoder`, `pad_decoder`, `mot_manager`, `tools`, `subchannel_sink`) GPL-3.0-or-later | DAB/DAB+ |
| – FAAD2 | in welle.io, `src/libs/faad2` | 2.11.3 | GPL-2.0-or-later, mit dem Hinweis „Code from FAAD2 is copyright (c) Nero AG, www.nero.com“ | AAC-Decoder (DAB+) |
| – mpg123 | in welle.io, `src/libs/mpg123` | 1.34.1 | LGPL-2.1-only, `icy2utf8.c` MirOS | MP2-Decoder (DAB) |
| – KISS FFT | in welle.io, `src/libs/kiss_fft` | 1.3.0 | BSD-3-Clause | FFT |
| – libfec (KA9Q) | in welle.io, `src/libs/fec` | – | LGPL-2.1-or-later (Dateiköpfe: „LGPL“ ohne Version, README: 2.1) | Reed-Solomon |
| – PortAudio-Ringpuffer | in welle.io, `src/various/ringbuffer.h` | – | MIT | Ringpuffer |
| rtl_433 | https://github.com/merbanan/rtl_433.git | 3962dd9 | GPL-2.0-or-later | 433/868-MHz-Sensoren, Signalanalyse |
| – Mongoose | in rtl_433, `src/mongoose.c` | 6.16 | **GPL-2.0-only** (Teile Apache-2.0, `queue.h` BSD-3-Clause) | Netzwerk-Ausgaben von rtl_433 (von der App nicht benutzt) |
| – jsmn, microtar | in rtl_433, `src/jsmn.c`, `src/microtar.c` | – | MIT | JSON, tar |
| dump1090 | https://github.com/flightaware/dump1090.git | 465e063 | GPL-2.0-or-later, mit Teilen unter BSD-2-Clause (antirez, FlightAware) und BSD-3-Clause (`anet.c`) | ADS-B (dump1090-fa) |
| multimon-ng | https://github.com/EliasOenal/multimon-ng.git | 10c0aeb (1.6.2) | GPL-2.0-or-later, die FLEX-Decoder `demod_flex.c` und `demod_flex_next.c` GPL-3.0-or-later, `bch.c` Unlicense | POCSAG/FLEX |
| – cJSON | in multimon-ng, `cJSON.c` | 1.7.18 | MIT | JSON |
| meteor_demod | https://github.com/dbdexter-dev/meteor_demod.git | bf8f6eb (1.0) | MIT | Meteor-LRPT QPSK-Demodulator |
| meteor_decode | https://github.com/dbdexter-dev/meteor_decode.git | e7ca456 (1.1.2) | MIT | Meteor-LRPT-Decoder (Bild als BMP) |
| Robot36 | https://github.com/xdsopl/robot36.git | 2af2390 (2.17) | 0BSD | SSTV-Decoder (Java, Klassen in `app/src/main/java/xdsopl/robot36/`) |
| mbelib | https://github.com/lwvmobile/mbelib.git | 34adf9f (1.3.0) | ISC | Sprachsynthese für DMR/dPMR/NXDN (AMBE+2), D-STAR (AMBE), System Fusion (AMBE+2, IMBE) und P25 (IMBE) (in `libpocketspectra` gelinkt). Hinweis: Nach dem Patenthinweis von mbelib können daraus gebaute Programme von Patenten erfasst sein (Wortlaut in `notices/mbelib.txt`); geprüft ist das nicht. Seit 1.8.2 sind veröffentlichte APKs mit mbelib im Umlauf; ob es in Store-Ausgaben bleibt oder entfernt wird, ist noch nicht entschieden |
| ft8_lib | https://github.com/kgoba/ft8_lib.git | 9fec6ca (2.0 + 1 Commit) | MIT | FT8/FT4-Decoder (in `libpocketspectra` gelinkt) |
| – KISS FFT | in ft8_lib, `fft` | – | BSD-3-Clause | FFT mit reeller Eingabe (fehlt in der Kopie von welle.io) |
| Codec 2 | https://github.com/drowe67/codec2.git | 06d4c11 (1.2.0) | LGPL-2.1-only | Sprachsynthese für M17, Betriebsarten 3200 und 1600 (in `libpocketspectra` gelinkt) |
| OpenACELP | https://github.com/sp5wwp/OpenACELP | 5499915 | GPL-3.0-or-later | Sprachsynthese für TETRA (ACELP nach EN 300 395-2, in `libpocketspectra` gelinkt; der Kodierer nur im Hosttest). Eigene Umsetzung ohne Code der ETSI; die Zahlentabellen des Codecs stammen aus der Norm. Mit ihr gilt für das gebaute Programm die GPL ab Version 3, wie für die App insgesamt |
| – KISS FFT | in Codec 2, `src/kiss_fft*` | – | BSD-3-Clause | FFT |
| LLVM libc++ | Android NDK 27.0.12077973 (`libc++_shared.so`) | – | Apache-2.0 WITH LLVM-exception, ältere Teile MIT | C++-Laufzeitbibliothek |
| AndroidX, Jetpack Compose | Maven `androidx.*` (Compose BOM 2024.09.03) | – | Apache-2.0 | Oberfläche |
| Kotlin, kotlinx.coroutines | Maven `org.jetbrains.kotlin`, `org.jetbrains.kotlinx` | – | Apache-2.0 | Sprache, Nebenläufigkeit |
| osmdroid | Maven `org.osmdroid:osmdroid-android:6.1.20` | – | Apache-2.0 | OpenStreetMap-Karte |
| osmdroid-mapsforge | Maven `org.osmdroid:osmdroid-mapsforge:6.1.20` | – | LGPL-3.0-only (POM: „LGPLv3“) | Offline-Straßenkarten |
| mapsforge | Maven `org.mapsforge:mapsforge-*:0.21.0` | – | LGPL-3.0-or-later | Offline-Straßenkarten |
| AndroidSVG | Maven `com.caverock:androidsvg:1.4` (über mapsforge) | – | Apache-2.0 | Kartensymbole |
| Coil | Maven `io.coil-kt:coil-compose:2.7.0` | – | Apache-2.0 | Flugzeugfotos laden |
| OkHttp, Okio, Accompanist | Maven, über Coil | – | Apache-2.0; die Public Suffix List in OkHttp MPL-2.0 | Netzwerk für Coil |

Die vollständige Liste mit Urheberzeilen und Hinweisen ist `app/src/main/assets/licenses.json`; die App zeigt sie unter Einstellungen → „Über Pocket Spectra“ → „Lizenzen und Quellcode“. Die Lizenztexte liegen in `LICENSES/` (Dateiname = SPDX-Kennung) und werden beim Bauen als Assets in die App gepackt; die Hinweistexte der Komponenten stehen wörtlich in `app/src/main/assets/notices/`. `LicensesTest` prüft, dass jedes Verzeichnis, aus dem `app/src/main/cpp/CMakeLists.txt` und `scripts/build_tools.sh` bauen, und jede Abhängigkeit aus `app/build.gradle.kts` in der Liste steht.

Die fünf Programme rtl_433, dump1090, multimon-ng, meteor_demod und meteor_decode sind eigene ausführbare Dateien, die die App startet. In `libpocketspectra.so` gelinkt sind libusb, rtl-sdr, libhackrf, welle.io mit seinen Bibliotheken, mbelib, ft8_lib und Codec 2. Die LGPL-2.1 von Codec 2 (wie die von libusb und mpg123) ist mit der GPL-3.0-or-later der App vereinbar: Abschnitt 3 der LGPL-2.1 erlaubt, den Code unter der GPL (Version 2 oder später) weiterzugeben, und die Quellen liegen vollständig bei.

Die eingecheckten Programme in `app/src/main/jniLibs` sind die, die der GitHub-Runner (Ubuntu, NDK für Linux) mit `scripts/build_tools.sh` aus diesen Quellen baut; die CI baut sie bei jedem Lauf neu und vergleicht Bit für Bit. Das Ergebnis hängt nicht vom Verzeichnis ab, in dem gebaut wird. Das NDK für macOS liefert denselben Code mit einer anderen Build-ID (seine Laufzeitobjekte nennen einen anderen Compiler-Stand), ein Build auf dem Mac weicht deshalb in 20 Bytes je Programm ab.

## Zusätzlich im Linux-Paket

| Bibliothek | Upstream | Version | Lizenz (SPDX) | Zweck |
|---|---|---|---|---|
| OpenJDK-Laufzeit (per jlink aus dem JDK 21, mit dem gebaut wird; in der CI Eclipse Temurin 21) | https://adoptium.net, https://openjdk.org | 21 | GPL-2.0-only WITH Classpath-exception-2.0 | Java-Laufzeit im Paket |
| Compose Multiplatform | Maven `org.jetbrains.compose` | 1.10.3 | Apache-2.0 | Oberfläche |
| Skiko | Maven `org.jetbrains.skiko` (von Compose 1.10.3 verlangt) | 0.9.37.4 | Apache-2.0 | Zeichnen mit Skia |
| Skia | in Skiko | – | BSD-3-Clause | Zeichnen |
| JetBrains Runtime API | Maven `org.jetbrains.runtime:jbr-api` (von Skiko verlangt) | 1.5.0 | Apache-2.0 | Fensterfunktionen |
| AndroidX (annotation, collection, Compose-Laufzeit, lifecycle, navigationevent, savedstate) | Maven `androidx.*` (von Compose 1.10.3 verlangt) | – | Apache-2.0 | Unterbau von Compose |
| JSpecify | Maven `org.jspecify:jspecify` (von AndroidX verlangt) | 1.0.0 | Apache-2.0 | Annotationen |
| Kotlin, kotlinx (coroutines mit -swing, atomicfu, datetime, serialization) | Maven `org.jetbrains.kotlin`, `org.jetbrains.kotlinx` | 2.3.21, coroutines 1.10.2 | Apache-2.0 | Sprache, Nebenläufigkeit |
| JSON-java (org.json) | Maven `org.json:json` | 20240303 | Public Domain | JSON (ersetzt Androids org.json) |

osmdroid, mapsforge, Coil und die Android-Teile von AndroidX sind nicht im Linux-Paket; an ihrer Stelle stehen eigene Ersatzklassen in `desktop/src/shim`. libc++ aus dem NDK fehlt ebenfalls (unter Linux die libstdc++ des Systems).

In `licenses.json` trägt jede Komponente, die nur eine der beiden Ausgaben enthält, das Feld `platform` (`android` oder `linux`); die Lizenzseite zeigt die Liste der eigenen Ausgabe. Die Lizenztexte aus `LICENSES/` liegen unter Linux als Ressourcen in der Anwendung. Das Paket installiert nach `/usr/share/doc/pocketspectra/` die Datei `copyright` (alle Komponenten des Pakets mit Lizenz, Urheberzeilen und Hinweisen, erzeugt von `scripts/linux-copyright.pl` aus `licenses.json`), die Lizenztexte (`LICENSES/`) und die Hinweistexte der Komponenten (`notices/`). `LicensesTest` in `app/` prüft die Abhängigkeiten aus `desktop/build.gradle.kts` gegen die Linux-Liste, `LicensesTest` in `desktop/` jede Bibliothek auf dem Klassenpfad der Linux-Ausgabe und dass Texte und Hinweise dort zu öffnen sind.

Die Java-Laufzeit steht unter der GPL-2.0 (mit Classpath-Ausnahme). Abschnitt 3 der GPL-2.0 verlangt, dass ein Programm in ausführbarer Form zusammen mit seinem vollständigen Quelltext weitergegeben wird oder mit einem schriftlichen, mindestens drei Jahre gültigen Angebot, ihn zu liefern; wer das Programm an einem Ort zum Herunterladen anbietet, erfüllt das, indem er den Quelltext am selben Ort genauso anbietet. Der Quelltext der Laufzeit, die die CI verwendet (Eclipse Temurin 21), liegt bei Adoptium unter https://github.com/adoptium/jdk21u (Spiegel des OpenJDK-Quelltexts, Tag der jeweiligen Version), der von OpenJDK unter https://github.com/openjdk/jdk21u; mit einem anderen JDK gebaut gilt dessen Quelle. Die Lizenz- und Drittanbieterhinweise der Laufzeit (Verzeichnis `legal/` des jlink-Abbilds) liegen im Paket bei der Laufzeit unter `/opt/pocketspectra/lib/runtime/legal/`; `linux.yml` prüft das an jedem gebauten Paket. Welche Laufzeit genau im Paket steckt, steht in `/opt/pocketspectra/lib/runtime/release` und in der Datei `copyright` des Pakets. Ob das Release den Quelltext der Laufzeit am selben Ort anbieten muss, entscheidet der Entwickler.

## Lokale Änderungen

- **rtl-sdr** `src/librtlsdr.c`, `include/rtl-sdr.h`: neue Funktion `rtlsdr_open_fd(dev, fd)`. Sie übernimmt den Dateideskriptor des Android-`UsbDeviceConnection` per `libusb_wrap_sys_device()`. Der gemeinsame Teil von `rtlsdr_open()` steckt jetzt in `rtlsdr_open_common()`. Der Test-Schreibzugriff beim Öffnen wird bis zu fünfmal wiederholt, bevor der Stick per USB-Reset zurückgesetzt wird (ein Reset kann unter Android den Dateideskriptor ungültig machen). Neue Funktion `rtlsdr_mark_lost(dev)`: markiert einen hängenden Stick, damit `rtlsdr_close()` keine Register mehr schreibt, die nur in Zeitüberschreitungen laufen würden.
- **libhackrf** `libhackrf/src/hackrf.c`, `hackrf.h` (markiert mit `[pocketspectra]`): neue Funktion `hackrf_open_by_fd(fd, device)`. Sie übernimmt den Dateideskriptor des Android-`UsbDeviceConnection` per `libusb_wrap_sys_device()` in einem libusb-Kontext ohne Gerätesuche (`LIBUSB_OPTION_NO_DEVICE_DISCOVERY`), der Rest ist das `hackrf_open_setup()` von upstream. Steuerbefehle geben nach einer Sekunde auf (`HACKRF_CONTROL_TIMEOUT_MS`) statt ewig zu warten (upstream: 0). Die App ruft nur Empfangsfunktionen auf; `tests/run_all.sh engine` prüft, dass im nativen Code der App keine Sendefunktion von libhackrf vorkommt. Einzelheiten: `third_party/hackrf/README.md`.
- **welle.io** `src/libs/faad2`, `src/libs/mpg123`: die beiden mitgelieferten Decoder sind durch die aktuellen Fassungen ersetzt (welle.io 2.7 liefert FAAD2 2.7 und mpg123 1.25.10 mit, beide mit bekannten Sicherheitslücken). FAAD2 2.11.3: `libfaad/`, `include/` und `COPYING` aus dem Quellpaket, `config.h` wie bisher mit neuer Versionsnummer und `APPLY_DRC` (Voreinstellung des CMake-Builds von FAAD2). Nicht 2.11.4: Seit dieser Fassung meldet `NeAACDecInit2` bei HE-AAC v2 (Mono-Kern mit Parametric Stereo) einen Kanal statt zwei, die dekodierten Rahmen sind aber Stereo; `dabplus_decoder.cpp` übernimmt die Kanalzahl aus `NeAACDecInit2`, der Ton käme doppelt so lang heraus (`tests/run_all.sh dab`: 11,92 s statt 6,08 s). 2.11.4 enthält gegenüber 2.11.3 keine Sicherheitskorrektur im Decoder. mpg123 1.34.1: `src/libmpg123`, `src/compat`, `src/common`, `src/include/mpg123.h` und `fmt123.h`, `src/version.h` in der Ordnerstruktur des Quellpakets (die Dateien binden einander mit `../common/…` ein); `config.h` ist von Hand nach `ports/cmake/src/config.cmake.h.in` geschrieben und gilt für alle Zielplattformen. Der Quelltext beider Bibliotheken ist unverändert; `welle.io/CMakeLists.txt` nennt die neuen Pfade; `src/backend.pri` (qmake-Build von welle-gui, hier nicht gebaut) nennt noch die alten.
- **rtl_433** `src/output_rtltcp.c`: `pthread_cancel` gibt es in Bionic nicht, daher unter `__ANDROID__` ausgeklammert (der rtl_tcp-Server wird nicht benutzt).
- **dump1090**: unverändert. Für Android gebaut mit leerem curses-Stub (`scripts/android_stubs/curses.h`) und ohne `-Werror`. ARMv7 nutzt die generische DSP-Variante.
- **libusb**: unverändert, `version_describe.h` liegt statisch unter `app/src/main/cpp/gen/`.
- **mbelib** `ambe3600x2450.c` (`mbe_decodeAmbe2450Parms`, Gleichungen 43 und Teil 3), ebenso `ambe3600x2400.c` (`mbe_decodeAmbe2400Parms`, D-STAR) und `imbe7200x4400.c` (`mbe_decodeImbe4400Parms`, System Fusion Voice FR und P25): Bei zwei Rahmen mit der tiefsten Tonhöhe (L = 56) hintereinander las die Interpolation `prev_mp->log2Ml[intkl[l] + 1]` den Index 57 hinter dem Feld `log2Ml[57]` (mit dem Gewicht `deltal[l]` = 0, oder einem Rundungsfehler, wenn L(vorher) / L(jetzt) · l knapp über 56 ergibt). Der zweite Summand wird jetzt nur für `intkl[l] < 56` gelesen, sonst ist er 0; das Ergebnis ist dasselbe (bis auf den Rundungsfehler), nur ohne Lesen hinter dem Feld. In `ambe3600x2400.c` stehen außerdem die Ausgaben der Tonrahmen auf stderr unter `AMBE_DEBUG` wie die übrigen Debug-Ausgaben. Hosttest `tests/run_all.sh mbelib` (auch mit Zufallsrahmen durch alle vier Decoder). `ecc.c` / `ecc_const.h`: `mbe_hamming1511` (IMBE 7200x4400, also bei P25 Phase 1 und System Fusion Voice FR) hat eine eigene Tabelle `imbe7200x4400hammingMatrix` vom Syndrom auf das falsche Bit; die bisherige nannte für sechs der 15 Stellen ein anderes, ein einzelner Fehler dort bekam einen zweiten dazu.

- **Codec 2**: Quelltext unverändert. `generated/` enthält, was der Build von Codec 2 sonst auf dem Bau-Rechner erzeugt: die Codebuch-Tabellen (`codebook*.c`, mit Codec 2s eigenem `src/generate_codebook.c` aus `src/codebook/*.txt`, Aufrufe wie in seiner `src/CMakeLists.txt`) und `codec2/version.h` (aus `cmake/version.h.in`). Erzeugt mit `scripts/codec2_generated.sh`; `tests/run_all.sh m17` erzeugt sie neu und vergleicht. `app/src/main/cpp/CMakeLists.txt` schaltet nur die Betriebsarten 3200 und 1600 ein (`CODEC2_MODE_EN_DEFAULT=0`; der Code der anderen bleibt in `codec2.c`, deshalb werden ihre Tabellen zum Linken gebraucht) und gibt den acht Funktionen seiner KISS-FFT-Kopie die Vorsilbe `c2_` (welle.io hat eine eigene Kopie mit denselben Namen).
- **OpenACELP**: Quelltext unverändert.
- **meteor_demod / meteor_decode** `CMakeLists.txt`: `-march=native` nur noch außerhalb von Android, bei meteor_demod `pthread` unter Android nicht extra gelinkt (steckt in der bionic libc).
- **ft8_lib**: unverändert. `app/src/main/cpp/CMakeLists.txt` gibt den fünf Funktionen, die seine KISS-FFT-Kopie und die von welle.io beide definieren (`kiss_fft`, `kiss_fft_alloc`, `kiss_fft_stride`, `kiss_fft_cleanup`, `kiss_fft_next_fast_size`), beim Übersetzen die Vorsilbe `ft8_` und schaltet die Meldungen auf stderr ab (`LOG_PRINTF`).
- **Robot36**: nur die Decoder-Klassen (ohne Activity/Audioquellen) übernommen. Geändert ist `Decoder.java`: `finish()`, Teilbilder ohne Kopf (Beginn mitten im Bild am Zeilentakt), dazu die eigenen weiteren Modi aus `MoreModes.java` und der 16-Bit-VIS-Code von MMSSTV. Neu ist `SstvBridge.java` als öffentliche Schnittstelle, weil die Decoder-Klassen paketintern sind.

## Gekürzt (nicht gebaut, nicht getestet)

Die Quellbäume entsprechen dem Upstream-Stand der Tabelle, ohne diese Teile (Repository 32 MB kleiner):

- welle.io: `src/welle-gui` (Qt-Oberfläche mit Symbolarchiv)
- HackRF: alles außer `host/libhackrf/src/hackrf.c` und `hackrf.h` und der `COPYING` (Firmware, Werkzeuge, Build-Dateien)
- dump1090: `public_html` (Web-Karte), `bladerf` (FPGA-Datei), `tools` (Flugzeug-Datenbank als CSV, Hilfsskripte), `debian` (Paketierung)
- multimon-ng: `demo`, `test` (Beispielaufnahmen)
- ft8_lib: `demo` (Beispielprogramme), `test` (Aufnahmen), `utils`, `ft4_ft8_public`, aus `common` die Audio- und WAV-Dateien; übernommen sind `ft8`, `fft`, `common/monitor.*` und `common/common.h`
- Codec 2: alles außer dem Sprachcodec. Übernommen sind `COPYING`, `README.md`, `cmake/version.h.in`, aus `src` die 42 Dateien, die der Codec selbst braucht (Kodierer und Dekodierer, KISS FFT, `generate_codebook.c`), und aus `src/codebook` die Eingaben der benutzten Tabellen. Weggelassen: FreeDV-API, Modems (FDMDV, COHPSK, OFDM, FSK), LDPC, Kommandozeilenprogramme, `octave`, `stm32`, `unittest`, `demo`, `doc`, `raw`, `wav`
- OpenACELP: `Makefile`, `apps`, `scripts`, `tests` und `tools`. Übernommen sind `LICENSE`, `README.md`, `docs`, `include` und `src`.
- Robot36: der ganze Baum; die benutzten Decoder-Klassen liegen (bis auf die genannten Änderungen) in `app/src/main/java/xdsopl/robot36/` (mit `LICENSE-robot36.txt`)

## Daten

- **Bandplan DL** von Max Sammet, DM6AX (MIT, https://github.com/mooxle/bandplan-dl, Stand e72787d): Teilbänder und Anruffrequenzen des deutschen Amateurfunk-Bandplans für die Ebene im Spektrum, umgewandelt mit `scripts/make_bandplan_dl.py` nach `app/src/main/java/app/pocketspectra/data/BandPlanDl.kt`.

## Online-Dienste

- **OpenStreetMap**-Kacheln (tile.openstreetmap.org) für die Karten (Flugzeuge, Schiffe, APRS, Sonden), nur während eine Karte geöffnet ist und Internet da ist, mit Cache auf dem Gerät und Quellenangabe. Unter Einstellungen → Karten lässt sich stattdessen ein eigener Kachelserver eintragen.
- **CelesTrak** (celestrak.org) für aktuelle Satelliten-Bahndaten (TLE): beim Öffnen der Satellitenseite, wenn die gespeicherten älter als 12 Stunden sind, ebenso wenn der Auto-Recorder ein Programm mit Satellit plant oder startet, und über „Abgleichen“; nie beim App-Start. Abgefragt werden die Gruppen amateur, weather, stations und cubesat, und einzeln die Katalognummern bekannter Satelliten, die darin fehlen. Eingebaute Bahndaten dienen als Offline-Rückfall.
- **SatNOGS DB** (db.satnogs.org, Libre Space Foundation, CC BY-SA 4.0): Liste der Amateurfunksatelliten mit Frequenzen und Betriebsart, beim Bau der App eingebaut (`app/src/main/assets/satellites.tsv`, erstellt mit `scripts/make_satellites.py`); die App fragt SatNOGS selbst nie ab.
- **DX Summit** (www.dxsummit.fi, OH8X) für die Spots des DX-Clusters: ausgeschaltet, bis du es unter Extras → DX-Cluster einschaltest; dann alle 2 Minuten, solange die Seite oder die Ebene „DX-Spots“ zu sehen ist. Nur lesen: gesendet wird nur die Anfrage, kein Rufzeichen, kein Standort, keine Anmeldung.
- **download.mapsforge.org** für Offline-Straßenkarten, nur auf Wunsch des Nutzers.
- **triq.org**: Die Signalanalyse (433 MHz) zeigt einen Link auf den Pulse-Viewer von rtl_433. Er öffnet sich nur, wenn du darauf tippst.
- **adsbdb.com** für Flugzeugtyp, Kennzeichen, Route und Foto-Adresse (die Fotos lädt die App von der Adresse, die adsbdb.com nennt). Ausgeschaltet, bis du es auf der Flugseite einschaltest (Hinweis beim ersten Öffnen oder Schalter in der Radar-Ansicht). Dann werden die 24-Bit-Adresse (ICAO-Hexcode) und das Rufzeichen jedes empfangenen Flugzeugs gesendet.
- **planespotters.net** für ein Foto, wenn adsbdb.com keines hat (gleicher Schalter). Gesendet wird nur die 24-Bit-Adresse; die Fotos kommen von t.plnspttrs.net, mit Fotograf und Link zur Fotoseite, wie planespotters.net es verlangt.
- **Projektseiten** unter Einstellungen → Über → „Lizenzen und Quellcode“ (Quellcode der App und Seiten der Komponenten): Der Browser öffnet sie nur, wenn du eine Adresse antippst.
- **GitHub** (raw.githubusercontent.com, github.com), nur Testversion vom Branch `apk`: Update-Prüfung beim Start (abschaltbar) und auf Knopfdruck; gesendet wird nur die Anfrage mit der Kennung „PocketSpectra-Android“. Die Store-Ausgabe enthält das nicht.
- **Eigenes Netz**: Suche nach rtl_tcp-Servern (DNS-SD `_rtl_tcp._tcp` und Port 1234 an den Adressen des eigenen privaten Netzes), einmal beim Start ohne Stick und auf Knopfdruck; nichts davon verlässt das lokale Netz.

## Eingebaute Daten (offline)

- **Natural Earth** (gemeinfrei, https://www.naturalearthdata.com): Küsten, Grenzen, Regionen, Seen, Städte, Flughäfen als Offline-Grundkarte `app/src/main/assets/basemap.bin`, erzeugt mit `scripts/make_basemap.py` (Europa 1:10 Mio., Welt 1:50 Mio.). Den geschlossenen Flughafen TXL ersetzt das Skript durch BER.
- **OpenFlights Airlines** (Open Database License 1.0, https://opendatacommons.org/licenses/odbl/1-0/, Text in `LICENSES/ODbL-1.0.txt`; Inhalte: Database Contents License; Quelle https://openflights.org/data): ICAO-Kürzel → Airline als `app/src/main/assets/airlines.tsv`, erzeugt mit `scripts/make_airlines.py`.
- **Mapsforge-Karten** (download.mapsforge.org, © OpenStreetMap-Mitwirkende, ODbL): werden auf Wunsch des Nutzers pro Region heruntergeladen und offline gerendert.

## Testaufnahmen (`tests/data`, nur für die Signaltests, nicht in der App)

| Datei | Quelle | Lizenz | Im Repository |
|---|---|---|---|
| `adsb_modes1_2400k.cu8` | dump1090 von antirez, `testfiles/modes1.bin` (https://github.com/antirez/dump1090), mit `tests/adsb_resample.py` von 2,0 auf 2,4 MS/s umgerechnet | BSD-3-Clause, © Salvatore Sanfilippo | ja |
| `nexus_433.92M_250k.cu8` | rtl_433_tests, `tests/nexus/03/g027_433.92M_250k.cu8` (https://github.com/merbanan/rtl_433_tests) | keine Angabe | nein, Download |
| `acurite3n1_433.92M_250k.cu8` | rtl_433_tests, `tests/acurite/Acurite_3-in-1/02/g001_433.92M_250k.cu8` | keine Angabe | nein, Download |
| `dab_melbourne_9A_2048k.cu8` | Signal Identification Wiki, `DABplus9A.zip` (https://www.sigidwiki.com/wiki/File:DABplus9A.zip), DAB+ Melbourne Kanal 9A, mit `tests/dab/convert_sdrsharp_wav.py` auf 2,048 MS/s umgerechnet | keine Angabe | nein, Download |

Aufnahmen ohne Lizenzangabe liegen nicht im Repository. `scripts/fetch_testdata.sh` lädt sie von der Quelle, prüft die SHA-256-Prüfsumme des Downloads und rechnet sie um; `tests/run_all.sh` ruft das Skript vor den Tests `dab` und `ism` selbst auf.

## Eigene Komponenten (GPL-2.0-or-later)

Radio-DSP (WFM/NFM/AM/SSB, Stereo, Squelch), Rauschunterdrückung, FT8/FT4-Zeitschlitze und -Auswertung (Decoder: ft8_lib), Auto-Feinabstimmung (AFC), RDS-Decoder, AIS-Empfänger, ACARS-Empfänger, VDL2-Decoder, APRS-Auswertung, Radiosonden-Decoder (RS41, DFM, M10, M20), DMR- und dPMR-Decoder (ohne Sprachsynthese), D-STAR- und System-Fusion-Decoder (nur Signalisierung, kein Sprachcodec), M17-Decoder (Bitübertragung und Sicherungsschicht, ohne Sprachsynthese), rtl_tcp-Client, Aufnahme/Wiedergabe, NOAA-APT-Decoder, Morse-Decoder (CW), RTTY-Decoder, PSK31-Decoder (nach ITU-R M.2034), NAVTEX-Decoder (nach ITU-R M.625 und M.540), LoRa-Empfänger mit Meshtastic-, MeshCore- und LoRa-APRS-Auswertung (Rahmenformate nach den Projekten Meshtastic, MeshCore und gr-lora_sdr, nur gelesen, kein Code übernommen), Wetterfax-Decoder, DCF77-Decoder, 9600-Baud-Packet-Radio (G3RUH), TETRA-Netzanzeige (nach ETSI EN 300 392-2, nur Synchronisation und Systeminformation der Zelle), TETRA-Sprache (Direktmodus nach EN 300 396-2 und -3, Basisstation nach EN 300 392-2, Kanalcodierung nach EN 300 395-2; ohne Sprachsynthese), Tetrapol-Netzanzeige (nach PAS 0001-2, -3-2 und -3-3, nur der Rundsendekanal BCH), P25-Netzanzeige (Phase 1, NID und Rundsendungen des Steuerkanals), P25-Sprachdecoder (Phase 1, nach TIA-102.BAAA-A, ohne Sprachsynthese), Capacity-Plus-Erkennung im DMR-Decoder, eigene Verstärkungsregelung, Steuerung des Tunerfilters, Spektrum, Scanner, Bahnberechnung (SGP4) und Antennenrechner sind für Pocket Spectra geschrieben. Die Prüfsignale dazu erzeugen eigene Testsender in `tests/`.

**Referenzen (nur gelesen, nicht enthalten):** dumpvdl2 (GPL-3.0, VDL2-Konstanten: Präambel, Scrambler, Kopf-FEC, Verschachtelung, AVLC) und dsd-fme (ISC/GPL-2.0, DMR/dPMR-Tabellen: Sync-Wörter, AMBE-Verschachtelung, Hamming-Matrizen, CACH, CCH). Für D-STAR und System Fusion: MMDVM und MMDVMHost (GPL-2.0-or-later; Sync-Wörter, Kopf-Code, Verschachtelung, Scrambler, Slow Data, FICH, Datenkanäle, Whitening, CRC), ircDDBGateway (GPL-2.0; GPS-Zeilen, D-PRS-Prüfsumme) und die Sync-Zeichenketten von dsd-fme; die Konstanten sind im Test gegen deren Tabellen geprüft. Für M17: libm17 (GPL-2.0, Gegenprobe der M17-Konstanten; der M17-Decoder ist nach der M17 Protocol Specification 2.1, https://github.com/M17-Project/M17_spec, geschrieben). Die Decoder sind eigene Implementierungen. Der M17-Test enthält als Prüfwerte einige Hex-Folgen, die libm17 1.4.3 erzeugt hat (veröffentlicht mit pyM17, `tests/vectors.json`).
