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
| Digitale Sprache | Auto erkennt DMR, dPMR, NXDN, D-STAR, YSF, M17, P25 und TETRA (auch DMO) je Sendung, Tetrapol und P25-Steuerkanäle nur nach Netzart; Sprache und Kennungen, auch bei D-STAR, YSF, P25 und TETRA (dort Kennungen nur im Direktmodus). | Frequenz oder Kanalsuche (70 cm, 2 m, PMR446, eigener Bereich mit Raster); ins Spektrum tippen oder ziehen. | Verschlüsseltes bleibt stumm. Eigener Bereich, auch „Frei“ (ohne Raster): ein Durchlauf ohne Funde höchstens 35 s. |
| Pager | POCSAG 512/1200/2400 und FLEX. | Bekannten Kanal wählen; ins Spektrum tippen oder ziehen. | – |
| SSTV | Bilder mit automatischer Moduserkennung. | Frequenz wählen, Galerie. | – |
| Fax | Wetterfax 120 Zeilen/min. | DWD oder Northwood; Start/Stopp automatisch oder von Hand. | Kurzwelle. |
| RTTY | 45–75 Baud, Shift 85–850 Hz. | Sender wählen; Abstimmhilfe antippen. | Kurzwelle, USB. |
| PSK31 | BPSK 31/63/125 Baud. | Band wählen; Spitze in der Abstimmhilfe antippen. | Kurzwelle, USB. |
| NAVTEX | Warnungen und Wetter für die Schifffahrt (SITOR-B). | Frequenz wählen und laufen lassen. | 518 / 490 kHz; Sendezeiten alle 4 h. |
| LoRa | Meshtastic, MeshCore und LoRa-APRS zugleich, Netz wird erkannt. | Band wählen und starten; eigene Kanäle unter „Kanäle“. | 868 / 433 MHz; nur öffentliche Kanäle und solche mit eingegebenem Schlüssel. |
| Satelliten | Überflüge, Meteor-Bilder (LRPT). | Standort setzen; Empfang startet zum Überflug. | NOAA seit 08/2025 aus. |
| AIS | Schiffe auf der Karte. | Start. | – |
| ACARS / VDL2 | Flugzeug-Datenfunk, 4 Kanäle. | Start; Suche, Filter je Flugzeug. | – |
| APRS | Positionen auf Karte, Stationen, Paketmonitor. | 1200 oder 9600 Bd. | – |
| Sonden | RS41, DFM, M10, M20: Position, Höhe, Landeplatz. | „Suchen“ 400–406 MHz. | – |
| FT8 / FT4 | Dekodiert je Zeitschlitz, Entfernung zur Station. | Band wählen. | Handy-Uhr muss stimmen; Kurzwelle. |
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
