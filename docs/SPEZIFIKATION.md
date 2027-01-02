# Spezifikation

Was jede Funktion kann, kurz. Details und Testbezug: [FUNKTIONSLISTE.md](FUNKTIONSLISTE.md).

## Allgemein

| Funktion | Kann | Bedienung | Grenzen |
|---|---|---|---|
| Stick | Verbindet RTL-SDR per USB-OTG oder über rtl_tcp im WLAN. | Stick anstecken, Android-Erlaubnis bestätigen. Netzwerk: Einstellungen → Stick-Anschluss. | Eine Funktion zur Zeit. rtl_tcp ohne Passwort, nur im eigenen Netz. |
| Hintergrund | Empfang läuft mit gesperrtem Bildschirm weiter. | Benachrichtigung mit Sendername und Tasten; Kopfhörer- und Autotasten. | – |
| SNR | Zeigt den Signal-Rausch-Abstand der laufenden Funktion. | Kopfleiste neben dem App-Namen. | Nur Funktionen mit einem Kanal, DAB+ und ADS-B. |
| Sprachen | EN, DE, ES, FR, PT, ZH; Zahlenformat folgt der Sprache. | Einführung oder Einstellungen → Sprache. | – |
| Eigener Standort | Knopf auf jeder Karte (ADS-B, AIS, APRS, Sonden): zuerst letzter bekannter, dann aktueller Standort. | „Zum eigenen Standort“ unter „Karten“. | Eine Anfrage je Tipp, ungefähr, kein Nachführen. |
| Fehlerbericht | App-Log, Abstürze, Gerät, Stick. | Einstellungen → Hilfe → Fehlerbericht teilen. | Ohne Standort, Serveradresse, Nachrichten. |

## Analog

| Funktion | Kann | Bedienung | Grenzen |
|---|---|---|---|
| Abstimmen | Frequenz von 24 MHz bis 1,766 GHz (Kurzwelle mit V4 oder Direct Sampling). | Tippen = Tastenfeld, Ziffern wischen, ‹ ›, ins Spektrum tippen oder ziehen. | – |
| Modulation | WFM, NFM, AM, AM-Sync, USB, LSB, CW, DSB; schlägt die passende zum Band vor. | Chips unter der Frequenz. | – |
| Spektrum | Spektrum + Wasserfall mit Bandnamen. | Lupe oder zwei Finger; „Fokus“ zeigt nur den Kanal und stellt den Tuner eng. | Fokus: Kanal ×2, mindestens 25 kHz. |
| Rauschsperre | Stummt ohne Signal; Typ Rauschen, CTCSS (50 Töne), DCS (104 Codes). | Regler in der Pegelanzeige; gehörter Ton → „Übernehmen“. | CTCSS/DCS nur NFM. |
| Rauschunterdrückung | Mindert Rauschen im Ton. | Aus · Leicht · Mittel · Stark. | – |
| AFC | Rastet auf den Träger ein, schlägt ppm vor. | Schalter; Tippen ins Spektrum rastet ein. | – |
| UKW | Automatische Bandbreite, Stereo mit weicher Überblendung, RDS (Name, Radiotext, PTY, TP/TA, AF, Zeit). | WFM wählen. | – |
| Morse | Schreibt CW mit, zeigt WPM. | CW wählen. | Folgt Ton ±100 Hz; schreibt ohne klaren Ton nichts. |
| FreeDV | Digitale Sprache in USB/LSB: RADE V1/V2, 700C, 700D, 700E, 1600; Betriebsart, SNR, Text. | USB oder LSB wählen, Schalter FreeDV. | Ohne FreeDV-Signal bleibt der SSB-Ton. |
| Speicher | Kanäle mit Gruppen, Scan-Haken, Export/Import. | Stern; „Alle verwalten“. | – |
| Scanner | Sucht Signale in Spektrum, Speicher, Band oder Bereich. | Schwelle Auto oder von Hand; Stopp, Weiter, Halten, Sperren; Treffer speichern. | Störträger werden nach 4 s verlassen, beim zweiten Mal gesperrt. |
| Aufnahme | Ton als WAV, Rohsignal als .cu8. | „● REC“. | Rohsignal ca. 230 MB/min. |

## Digital

| Funktion | Kann | Bedienung | Grenzen |
|---|---|---|---|
| Rahmen | Frequenz und Spektrum des gewählten Decoders oben, Decoder-Reihe darunter. | Frequenz antippen (wo abstimmbar); Stern: als Favorit unten. | Höchstens 3 Favoriten. |
| DAB+ | Digitalradio mit Radiotext und Slideshow. | Suchlauf, dann Sender antippen; Favoriten, Suche. | Kanäle 5A–13F. |
| ADS-B | Flugzeuge in Liste, Karte und Radar. | Start; Flugzeug antippen für Details. | Foto/Route online erst nach „Einschalten“. Notfall-Codes rot. |
| Offline-Karten | Straßenkarten ohne Internet. | Karten → laden. | – |
| Sensoren | Erkennt über 250 Funksensoren (rtl_433). | Band wählen → „Geräte erkennen“; „Signalanalyse“ für Unbekanntes. | 433,92 / 868,3 / 315 / 915 MHz. |
| Digitale Sprache | Auto erkennt DMR, dPMR, NXDN, D-STAR, YSF, M17, P25 und TETRA (auch DMO) je Sendung, Tetrapol und P25-Steuerkanäle nur nach Netzart; Sprache und Kennungen, auch bei D-STAR, YSF, P25 und P25 (Phase 1 und 2)TETRA (dort Kennungen nur im Direktmodus). | Frequenz oder Kanalsuche (70 cm, 2 m, PMR446, eigener Bereich mit Raster); ins Spektrum tippen oder ziehen. | Verschlüsseltes bleibt stumm. Eigener Bereich, auch „Frei“ (ohne Raster): ein Durchlauf ohne Funde höchstens 35 s. |
| Pager | POCSAG 512/1200/2400 und FLEX. | Bekannten Kanal wählen; ins Spektrum tippen oder ziehen. | – |
| SSTV | Bilder mit automatischer Moduserkennung. | Frequenz wählen, Galerie. | – |
| Fax | Wetterfax 120 Zeilen/min. | DWD oder Northwood; Start/Stopp automatisch oder von Hand. | Kurzwelle. |
| RTTY | 45–75 Baud, Shift 85–850 Hz. | Sender wählen; Abstimmhilfe antippen. | Kurzwelle, USB. |
| PSK31 | BPSK 31/63/125 Baud. | Band wählen; Spitze in der Abstimmhilfe antippen. | Kurzwelle, USB. |
| Olivia | Olivia und Contestia, 4–64 Töne, 125–1000 Hz. | Band wählen; Mitte des Signals antippen, Töne/Hz einstellen. | Kurzwelle, USB. |
| Hellschreiber | Feld-Hell, Slow-Hell, X5, FSK-Hell, Hell 80 als gedruckter Streifen. | Band wählen; Signal antippen. | Kurzwelle, USB. |
| MFSK | Texte und Bilder in MFSK8/16/32/64, u. a. „Shortwave Radiogram“. | Sender oder Band wählen; Art wird erkannt (MFSK8 von Hand). | Kurzwelle, USB; Sendeplan auf swradiogram.net. |
| DominoEX | DominoEX (auch mit FEC) und Thor, alle Tempi. | Band wählen; Mitte des Signals antippen, Art und Tempo einstellen. | Kurzwelle, USB. |
| MT63 | 64 Träger in 500, 1000 oder 2000 Hz, kurze und lange Verschachtelung. | Band wählen; Mitte des Signals antippen, Bandbreite und Verschachtelung einstellen. | Kurzwelle, USB. |
| NAVTEX | Warnungen und Wetter für die Schifffahrt (SITOR-B). | Frequenz wählen und laufen lassen. | 518 / 490 kHz; Sendezeiten alle 4 h. |
| LoRa | Meshtastic, MeshCore und LoRa-APRS zugleich, Netz wird erkannt. | Band wählen und starten; eigene Kanäle unter „Kanäle“. | 868 / 433 MHz; nur öffentliche Kanäle und solche mit eingegebenem Schlüssel. |
| Analog-TV | ATV in FM und Fernsehsender in AM, PAL und NTSC, mit Ton. | Frequenz eingeben (FM: Mitte, AM: Bildträger), starten; Bild antippen: Vollbild. | FM nur mit HackRF One oder rad1o; RTL-Stick: AM ohne Farbe und Ton. |
| DVB-S/S2 | Digitales Amateurfunk-Fernsehen (QO-100, Relais) mit Bild und Ton. | Frequenz, Symbolrate (oder automatisch) und LNB-Oszillator wählen, starten; Bild antippen: Vollbild. | RTL-Stick bis 2 MS/s; verschlüsselte Programme werden nicht gezeigt. |
| DVB-T | Digitales Antennenfernsehen und schmale Amateurfunk-Aussendungen mit Bild und Ton. | Kanalbreite und UHF-Kanal oder Frequenz wählen, starten; Bild antippen: Vollbild. | Über 2 MHz Breite nur mit HackRF One/rad1o und schnellem Handy; verschlüsselte Programme werden nicht gezeigt. |
| DVB-T2 / T2-Lite | Digitales Antennenfernsehen der zweiten Generation mit Bild und Ton. | Kanalbreite und UHF-Kanal oder Frequenz wählen, starten; bei mehreren Datenströmen (PLP) einen wählen. | Über 1,7 MHz Breite nur mit HackRF One/rad1o und schnellem Handy; kein MISO, kein TFS; verschlüsselte Programme werden nicht gezeigt. |
| Satelliten | Überflüge, Meteor-Bilder (LRPT). | Standort setzen; Empfang startet zum Überflug. | NOAA seit 08/2025 aus. |
| AIS | Schiffe auf der Karte. | Start. | – |
| ACARS / VDL2 | Flugzeug-Datenfunk, 4 Kanäle. | Start; Suche, Filter je Flugzeug. | – |
| Sat-Telemetrie | BPSK 1200–9600 Baud: FUNcube-Messwerte und Nachrichten, AX.25-Pakete. | Satellit antippen oder Überflug unter Satelliten. | Nur während eines Überflugs. |
| APRS | Positionen auf Karte, Stationen, Paketmonitor. | 300 (Kurzwelle), 1200 oder 9600 Bd; dazu FX.25 und IL2P. | – |
| Sonden | RS41, DFM, M10, M20: Position, Höhe, Landeplatz. | „Suchen“ 400–406 MHz. | – |
| FT8 / FT4 / WSPR / JS8 | Dekodiert je Zeitschlitz, Entfernung zur Station. | Band wählen. | Handy-Uhr muss stimmen; Kurzwelle. |
| Q65 | Schwache Signale ab 6 m (Streuung, Mondecho), Mittelung über mehrere Durchgänge. | Zeitschlitz und Tonabstand wie die Gegenstation. | Im Bereich FT8; Handy-Uhr muss stimmen. |
| MSK144 | Meteorscatter: Meldungen gleich nach dem Ping, je Zeitschlitz ein Eintrag. | FT8 → MSK144, Band wählen. | Richtantenne; Geduld, bis ein Meteor passt. |
| FST4 / FST4W | Langsame Betriebsarten für Lang- und Mittelwelle, FST4W als Baken. | Band und Schlitzlänge (15 s bis 30 min) wählen. | Muss zur Länge der Gegenstation passen; stabile Frequenz nötig; ab 5 min FST4 nur 730–1970 Hz. |
| DCF77 | Uhrzeit und Datum vom Zeitzeichen. | Start; Mithören. | Kurzwelle-fähiger Stick. |
| TETRA / Tetrapol / P25 | Netzanzeige ohne Sprache. | „Suchen“; ins Spektrum tippen oder ziehen. | Keine Sprache, kein Entschlüsseln. |

## Extras

| Funktion | Kann | Bedienung | Grenzen |
|---|---|---|---|
| Bandplan | Bänder mit Filter. | Antippen stellt das Band im Analog ein. | – |
| Antennen | Dipol, Monopol, 5/8, V-Dipol, J-Pole, Koax. | Frequenz eingeben. | – |
| Aufnahmen | WAV und Rohsignale. | Abspielen (wie ein Stick), Teilen, Löschen. | – |

## Einstellungen

| Funktion | Kann | Bedienung | Grenzen |
|---|---|---|---|
| Gain | Automatisch (App regelt je Signalart) oder fest. | Schalter, Regler. | – |
| Frequenzkorrektur | ppm je Stick; automatisch an UKW-RDS und DAB+. | +/−, Schalter. | – |
| Tunerfilter | Stellt das ZF-Filter im Tuner so eng wie nötig. | Schalter (Standard an). | Nur R820T/R828D. |
| Störlinien | Findet und entfernt feste Störlinien. | Schalter; von Hand mit „Störung“. | Nie auf dem Träger, nie im gehörten Kanal (automatisch). |
| Werksabgleich | Lernt die eigenen Störlinien des Sticks. | 50-Ω-Abschluss statt Antenne → starten (ca. 5 min). | Nur USB-Stick am Handy. |
| Hardware | Bias-T 4,5 V, Direct Sampling (V3, Kurzwelle). | Schalter. | Bias-T nur für aktive Antennen. |
