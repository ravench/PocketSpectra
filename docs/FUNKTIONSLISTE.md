# Funktionsliste Pocket Spectra

Stand 1.8.2 (28.11.2026). Diese Liste enthält jede Funktion der App mit fester Nummer und sagt, womit sie geprüft wird. Sie soll sicherstellen, dass bei Änderungen nichts Bestehendes verloren geht und dass bei neuen Funktionen auch die alten wieder getestet werden.

## Regeln

1. **Vor jeder neuen Version** laufen alle automatischen Prüfungen. Eine Version wird nur ausgeliefert, wenn alle grün sind:
   - `./gradlew testDebugUnitTest`: JUnit, Oberflächentest, Galerie und der Abgleich dieser Liste,
   - `tests/run_all.sh`: Signaltests mit eigenen Testsendern und echten Aufnahmen,
   - `./gradlew lintDebug`: nur der bekannte Hinweis „GradleDependency“ ist erlaubt.
2. **Neue Funktion:** Sie bekommt eine neue Zeile mit der nächsten freien Nummer im passenden Bereich und mindestens eine automatische Prüfung. Bedienelemente kommen in den Oberflächentest (`ControlsPresentTest`, Aufruf `see("Nummer", …)`). Was nur am Gerät prüfbar ist, kommt in den Gerätetest und wird hier mit „nur Gerät:“ begründet.
3. **Geänderte Funktion:** Ihre Zeile wird angepasst, ihre Prüfungen bleiben erhalten oder werden schärfer. Eine Prüfung wird nie gelöscht, nur weil sie nach einer Änderung fehlschlägt. Erst muss geklärt sein, ob die Änderung die Funktion kaputt gemacht hat.
4. **Entfernte Funktion:** Nur auf ausdrücklichen Wunsch des Nutzers. Die Zeile bleibt unter „Entfernt“ mit Datum und Grund stehen.
5. **Gerätetest:** Vor einer Version, die Empfang, USB oder Ton berührt, geht der Nutzer den Gerätetest (`docs/GERAETETEST.md`) für die betroffenen Bereiche durch. Bei größeren Versionen geht er ihn ganz durch.
6. Die Nummern bleiben fest, auch wenn eine Funktion verschoben wird.

Der JUnit-Test **`FeatureListTest`** prüft diese Liste bei jedem Testlauf:
- jede Nummer kommt nur einmal vor;
- jede genannte Prüfung gibt es wirklich;
- jede Zeile hat eine automatische Prüfung oder ist mit „nur Gerät:“ begründet;
- jeder Signaltest, jede JUnit-Testklasse und jede Nummer im Oberflächentest steht hier in der Liste;
- Gerätetest und Liste passen zusammen: Jede Zeile mit „ja“ hat einen Punkt im Gerätetest, jeder Punkt dort gehört zu einer Nummer hier.

Fehlt etwas, schlägt der Testlauf fehl.

Die Spalte **Gerätetest** steht auf „ja“, wenn es im Gerätetest (`docs/GERAETETEST.md`, Abschnitt „Alle Funktionen“) eine Zeile mit derselben Nummer gibt. „–“ heißt: am Gerät nichts zusätzlich zu prüfen. „nur Gerät: …“ steht bei Funktionen ohne automatische Prüfung, mit Begründung.

**Schreibweise der Prüfungen:**

| Schreibweise | Bedeutung |
|---|---|
| `host:name` | Signaltest in `tests/run_all.sh` |
| `junit:Klasse` | JUnit-Testklasse in `app/src/test` |
| `ui:V-05` | Oberflächentest: Bedienelement in der echten Handy-Oberfläche vorhanden |
| `galerie:g01_radio` | Bildschirmfoto der Galerie (5 Größen) wird erzeugt, ohne dass etwas abstürzt |

## A – Allgemein

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| A-01 | Sprachen (EN, DE, ES, FR, PT, ZH), Wahl in der Einführung und in den Einstellungen, sofortige Umstellung, Zahlenformat je Sprache | Einführung, Einstellungen | `junit:I18nTest` `ui:A-01` `galerie:g40_en_einfuehrung` `galerie:g41_zh_433` | ja |
| A-02 | Stick am USB: Erlaubnis, „Stick bereit“, automatisches Neuverbinden, Stick-Fehler | oben rechts | `host:engine` `galerie:g20_kein_stick` `galerie:g32_verbinde_neu` `galerie:g32b_stick_fehler` | ja |
| A-03 | Stick im Netzwerk (rtl_tcp): Verbinden, Fehlermeldungen, Datenrate | Einstellungen | `host:engine` `ui:A-03` `galerie:g18b_einstellungen_netzwerk` `galerie:g32c_rtl_tcp_belegt` `galerie:g32d_wlan_langsam` | ja |
| A-04 | Empfang im Hintergrund, Benachrichtigung und Sperrbildschirm mit Sendername und Knöpfen, Kopfhörer- und Autotasten | Benachrichtigung | `junit:MediaTextTest` | ja |
| A-05 | SNR-Anzeige neben dem App-Namen für alle Funktionen mit einem Kanal, DAB+ und ADS-B | oben | `host:snr` `ui:F-06` `galerie:g01_radio` | ja |
| A-06 | Hochformat, Querformat, Tablet, große Schrift (130 %) | überall | `junit:GalleryTest` | ja |
| A-07 | Update von älteren Versionen: Einstellungen, ppm und Speicher bleiben erhalten | – | `junit:UpdateTest` | ja |
| A-08 | Protokoll und Fehlerbericht ohne Standort, Serveradresse und Nachrichten | Einstellungen | `junit:AppLogTest` `ui:A-08` | – |
| A-09 | „Über“: Version, Lizenzen, Datenquellen, Internetzugriffe (Dienst, Zweck, wann und was gesendet wird), Datenschutz | Einstellungen | `ui:A-09` `galerie:g24_ueber` | – |
| A-10 | Einführung beim ersten Start, erneut aufrufbar | Einführung | `galerie:g21_einfuehrung_1` `ui:A-01` | ja |
| A-11 | „Lizenzen“: jede Komponente der App mit Version, Lizenz, Urheberzeilen und Hinweisen, Lizenztexte im Volltext, Link zum Quellcode | Einstellungen → Über | `junit:LicensesTest` `galerie:g24b_lizenzen` `galerie:g24c_lizenz_komponente` | – |

## V – Voice: Analog

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| V-01 | Frequenz eingeben: Tippen (Tastenfeld), Ziffern wischen, ‹ ›, im Spektrum tippen und ziehen | Analog | `ui:V-01` `galerie:g06_frequenz_eingabe` | ja |
| V-02 | Spektrum und Wasserfall, Zoom per Lupe und zwei Fingern, Bandplan-Leiste | Analog | `ui:V-02` `galerie:g01_radio` | ja |
| V-03 | Modulationen WFM, NFM, AM, AM-Sync, USB, LSB, CW, DSB; Vorschlag der passenden Modulation zum Band | Analog | `host:dsp` `ui:V-03` | ja |
| V-04 | Spektrum zeigt den Bandnamen, „… empfohlen“ bei falscher Modulation | Analog | `galerie:g34b_radio_squelch_zu` | ja |
| V-05 | Rauschsperre (Squelch) für alle Modulationen, WFM mit eigenem Wert, SQUELCH-Anzeige, Schwelle in der Pegelanzeige | Analog | `host:dsp` `host:wfm` `ui:V-05` `galerie:g34b_radio_squelch_zu` | ja |
| V-06 | Squelch-Typ CTCSS (50 Töne) und DCS (104 Codes), gehörter Ton mit „Übernehmen“ | Analog, NFM | `host:tone` `ui:V-06` `galerie:g01f_radio_ctcss` | ja |
| V-07 | UKW: automatische Bandbreite, feste Breiten, weiche Stereo-Überblendung | Analog, WFM | `host:wfm` `ui:V-07` `galerie:g01c_radio_ukw_auto` `galerie:g34c_radio_ukw_110` | ja |
| V-08 | Auto-Feinabstimmung (AFC), Einrasten beim Tippen, ppm-Vorschlag | Analog | `host:afc` `ui:V-08` `galerie:g01b_radio_am_afc` | ja |
| V-09 | Rauschunterdrückung (Aus, Leicht, Mittel, Stark) | Analog | `host:nr` `ui:V-09` | ja |
| V-10 | RDS: Sendername, Radiotext, Programmart, TP/TA, AF, Senderzeit | Analog, WFM | `host:rds` `galerie:g01_radio` | ja |
| V-11 | Ton aufnehmen (WAV), „● REC“ | Analog | `host:engine` `ui:V-11` `galerie:g34_radio_aufnahme` | ja |
| V-12 | Speicherkanäle: Stern, Gruppen, Bearbeiten, Scan-Haken, Export und Import | Analog | `junit:UpdateTest` `ui:V-12` `galerie:g04_speicher` `galerie:g05_speichern_dialog` | ja |
| V-13 | Scanner-Quellen: Spektrum, Speicher, Band, Bereich | Analog → Scanner | `ui:V-13` `galerie:g03_radio_scanner_einstellungen` `galerie:g35b_scanner_band` `galerie:g35c_scanner_bereich` | ja |
| V-14 | Scanner-Schwelle Auto (Signaldetektor, Fehlalarme, Störträger lernen) oder von Hand, Nachlauf | Analog → Scanner | `host:scan` `junit:AutoSquelchTest` `ui:V-14` `galerie:g35_scanner_pruefe` | ja |
| V-15 | Scanner-Bedienleiste (Stopp, Weiter, Halten, Sperren), Trefferliste mit „Speichern“ | Analog → Scanner | `galerie:g02_radio_scanner` `galerie:g03b_scanner_treffer` | ja |
| V-16 | Schnellwahl der Bänder | Analog | `ui:V-16` | ja |
| V-17 | Großes Spektrum im Querformat und auf Tablets | Analog quer | `junit:GalleryTest` | ja |
| V-18 | Fester schmaler Kanal: Stick mit 240 kS/s statt 1,92 MS/s | Analog | `host:dmr` `galerie:g34c_radio_ukw_110` | ja |

## D – Voice: DMR / dPMR

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| D-01 | DMR: Sync, Zeitschlitze, Kennungen (TG, ID, Farbcode; bei Späteinstieg aus der eingebetteten Signalisierung), Sprache über mbelib, saubere Sprachausgabe | DMR / dPMR | `host:dmr` `ui:D-01` `galerie:g01e_voice_dmr` | ja |
| D-02 | dPMR: Kennungen, Sprache, PMR446-Kanäle 1–16 | DMR / dPMR | `host:dpmr` `ui:D-02` | ja |
| D-03 | Filter (Auto, 6,25–25 kHz) | DMR / dPMR | `ui:D-03` | ja |
| D-04 | Rauschsperre: stummt den Ton, Gesprächsliste läuft weiter | DMR / dPMR | `host:dmr` `ui:D-04` | ja |
| D-05 | Kanalsuche (70 cm, 2 m, PMR446, ±500 kHz), Weiter, Hier bleiben, Trefferliste | DMR / dPMR | `ui:D-05` `galerie:g15g_dmr_kanalsuche` | ja |
| D-06 | Gesprächsliste mit Frequenz, Dauer, Zeitschlitz; verschlüsselte DMR-Gespräche gekennzeichnet und stumm; DMR-Sprecher-Alias und Position, wenn gesendet | DMR / dPMR | `junit:DigitalVoiceRunnerTest` `ui:D-06` `galerie:g15e_dmr` | ja |

## B – DAB+

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| B-01 | Suchlauf 5A–13F, neue Sender kommen dazu | DAB+ | `ui:B-01` `galerie:g31_dab_suchlauf` | ja |
| B-02 | Wiedergabe mit Radiotext (DLS), Slideshow, Audioformat, SNR | DAB+ | `host:dab` `galerie:g07_dab` | ja |
| B-03 | Favoriten, Suchfeld, „nicht empfangbar“ | DAB+ | `galerie:g07_dab` `galerie:g31b_dab_nicht_empfangbar` | ja |

## F – ADS-B (Flugzeuge)

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| F-01 | Empfang mit dump1090, Liste der Flugzeuge, Nachrichtenrate | ADS-B | `host:adsb` `ui:F-01` `galerie:g08_fluege` | ja |
| F-02 | Karte mit Flugspur, Farbe nach Höhe, eingebaute Grundkarte offline | ADS-B | `ui:F-02` `galerie:g08_fluege` | ja |
| F-03 | Foto, Typ, Kennzeichen, Route online (adsbdb.com, airport-data.com): aus, bis es eingeschaltet wird; einmaliger Hinweis mit „Einschalten“ auf der Flugseite, Schalter in der Radar-Ansicht | ADS-B | `junit:OnlineLookupTest` `ui:F-03` | ja |
| F-04 | Radar mit Entfernung und Richtung | ADS-B | `ui:F-04` | ja |
| F-05 | Notfall-Codes 7500/7600/7700 rot | ADS-B | `junit:AdsbTest` | – |
| F-06 | SNR in der Titelleiste und je Flugzeug | ADS-B | `junit:AdsbTest` `ui:F-06` | ja |
| F-07 | Offline-Straßenkarten laden | ADS-B → Karten | `ui:F-07` `galerie:g19_offline_karten` | ja |

## I – 433 MHz

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| I-01 | Funksensoren erkennen (rtl_433, über 250 Arten) | 433 MHz | `host:ism` `ui:I-01` `galerie:g09_433` | ja |
| I-02 | Bänder 433,92 / 868,3 / 315 / 915 MHz | 433 MHz | `ui:I-02` | ja |
| I-03 | Signalanalyse (OOK/FSK, Pulse, Decoder-Vorschlag), Rohsignal teilen | 433 MHz | `ui:I-03` `galerie:g10_433_analyse` | ja |

## G – Digital

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| G-01 | Pager POCSAG 512/1200/2400 und FLEX | Digital → Pager | `host:pager` `junit:UniqueKeysTest` `ui:G-01` `galerie:g11_digital_pager` | ja |
| G-02 | Liste bekannter Pager-Kanäle (DAPNET, e*Message, P2000) | Digital → Pager | `ui:G-02` | ja |
| G-03 | SSTV mit automatischer Moduserkennung, Galerie | Digital → SSTV | `host:sstv` `ui:G-03` `galerie:g12_sstv` | ja |
| G-04 | Satelliten: Standort, Überflüge (SGP4), Bahndaten eingebaut; Abgleich mit CelesTrak nur beim Öffnen der Satellitenseite (höchstens alle 12 h) und über „Abgleichen“, nie beim App-Start | Digital → Satelliten | `junit:Sgp4Test` `junit:TleStoreTest` `ui:G-04` `galerie:g13_satelliten` | ja |
| G-05 | NOAA-Wetterbilder (APT), auch aus WAV | Digital → Satelliten | `host:apt` `ui:G-05` | ja |
| G-06 | Meteor-Wetterbilder (LRPT) | Digital → Satelliten | `host:lrpt` `ui:G-06` | ja |
| G-07 | Empfang am Überflug: startet rechtzeitig, stoppt selbst | Digital → Satelliten | `ui:G-07` | ja |
| G-08 | AIS-Schiffe auf der Karte | Digital → AIS | `host:ais` `junit:AisParserTest` `ui:G-08` `galerie:g14_ais` | ja |
| G-09 | ACARS, vier Kanäle gleichzeitig, Suche, Filter je Flugzeug | Digital → ACARS | `host:acars` `junit:AcarsParserTest` `junit:UniqueKeysTest` `ui:G-09` `galerie:g15_acars` | ja |
| G-10 | APRS mit allen Formaten (auch Mic-E), Karte mit Spur | Digital → APRS | `host:aprs` `junit:AprsParserTest` `ui:G-10` `galerie:g15b_aprs` | ja |
| G-11 | Radiosonden RS41: Position, Höhe, Flugbahn, Landeplatz | Digital → Sonden | `host:sonde` `junit:SondeRunnerTest` `ui:G-11` `galerie:g15c_sonden` | ja |
| G-12 | VDL2 mit ACARS-Inhalt, „Nur ACARS“ | Digital → VDL2 | `host:vdl2` `junit:Vdl2RunnerTest` `junit:UniqueKeysTest` `ui:G-12` `galerie:g15d_vdl2` | ja |
| G-13 | Laufende Funktion im Reiter markiert | Digital | `galerie:g15f_digital_reiter` | – |
| G-14 | Radiosonden Graw DFM (DFM-06/09/17), Meteomodem M10 und M20: Decoder (noch nicht an die Oberfläche angeschlossen) | – | `host:sonde_dfm` `host:sonde_m10` `host:sonde_m20` | – |

## E – Einstellungen

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| E-01 | Verstärkung (Gain) automatisch oder fest | Einstellungen | `ui:E-01` `galerie:g18_einstellungen` | ja |
| E-02 | Frequenzkorrektur (ppm), pro Stick gespeichert | Einstellungen | `junit:UpdateTest` `ui:E-02` | ja |
| E-03 | Automatische Kalibrierung an UKW-RDS und DAB+ | Einstellungen | `junit:CalibrationTest` `host:wfm` `ui:E-03` `galerie:g18d_einstellungen_kalibrierung_neu` | ja |
| E-04 | UKW Stereo ein/aus, Deemphasis 50/75 µs | Einstellungen | `ui:E-04` | ja |
| E-05 | Bias-T | Einstellungen | `ui:E-05` | ja |
| E-06 | Direct Sampling (Kurzwelle mit V3) | Einstellungen | `ui:E-06` | ja |
| E-07 | DAB+-Senderliste löschen | Einstellungen | `ui:E-07` | – |
| E-08 | Karten: eigener Kachelserver statt tile.openstreetmap.org (https, {z}/{x}/{y}) | Einstellungen | `junit:TileServerTest` `ui:E-08` | ja |

## X – Extras

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| X-01 | Bandplan mit Filter, Antippen stellt das Band im Radio ein | Extras → Bandplan | `ui:X-01` `galerie:g16_extras_bandplan` | ja |
| X-02 | Antennenrechner (Dipol, Monopol, 5/8, V-Dipol, J-Pole, Koax), Verkürzungsfaktor | Extras → Antennen | `junit:AntennaCalcTest` `ui:X-02` `galerie:g17_extras_antennen` | ja |
| X-03 | Aufnahmen: Ton (WAV) und Rohsignal, Speicherplatz, Teilen, Löschen | Extras → Aufnahmen | `host:engine` `ui:X-03` `galerie:g17b_extras_aufnahmen` `galerie:g18c_aufnahmen` | ja |
| X-04 | Rohsignal abspielen, als wäre der Stick angeschlossen | Extras → Aufnahmen | `host:engine` `galerie:g33_wiedergabe` | ja |

## T – Technik im Hintergrund

| Nr | Funktion | Wo | Automatisch geprüft | Gerätetest |
|---|---|---|---|---|
| T-01 | Rechenlast aller Signalwege, 10-Minuten-Langlauf UKW (Speicher, Tonlücken) | – | `host:perf` | ja |
| T-02 | Jeder Text in allen Sprachen vorhanden | – | `junit:I18nTest` | – |
| T-03 | Leere Zustände ohne Absturz (keine Daten, kein Empfang) | alle Bereiche | `galerie:g30_leer_fluege` `galerie:g30_leer_dab` `galerie:g30_leer_dmr` | – |
| T-04 | Diese Liste stimmt mit den Tests überein | – | `junit:FeatureListTest` | – |
| T-05 | Bedienelemente in der echten Handy-Oberfläche erreichbar | – | `junit:ControlsPresentTest` | – |
| T-06 | Versionsnummer: versionCode und versionName stehen für F-Droid lesbar in der Build-Datei und passen zusammen (ab 1.8.3: Haupt × 10000 + Neben × 100 + Patch) | – | `junit:VersionCodeTest` | – |
| T-07 | Decoder-Programme laufen auf Geräten mit 16-KB-Speicherseiten (Android 15+, Google Play) und enthalten keine Pfade des Build-Rechners | – | `junit:NativeLibsTest` | – |

## Entfernt

| Nr | Funktion | Datum | Grund |
|---|---|---|---|
| – | (bisher nichts) | – | – |
