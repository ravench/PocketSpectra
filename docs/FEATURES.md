# Pocket Spectra – Was die App kann

Pocket Spectra macht aus einem Android-Handy und einem RTL-SDR-Stick einen vollwertigen Funkempfänger. Empfang und Dekodierung laufen auf dem Handy und ohne Internet. Online geht die App nur für die Zugriffe, die unter *Einstellungen → Über* stehen: Kartenkacheln, solange eine Karte offen ist, Satelliten-Bahndaten beim Öffnen der Satellitenseite (höchstens alle 12 Stunden), Flugzeugfotos und -daten nur wenn eingeschaltet, Offline-Straßenkarten auf Wunsch, „Pulse online“ in der Signalanalyse nur auf Tipp (öffnet triq.org im Browser, die Pulsdaten stehen in der Adresse), der rtl_tcp-Server, den du einträgst oder in der Suche antippst (er kann auch außerhalb des eigenen Netzes stehen), Projektseiten unter „Lizenzen und Quellcode“ nur auf Tipp (im Browser) und – nur in der Testversion – die Update-Prüfung. Im eigenen lokalen Netz sucht die App einmal beim Start ohne Stick und auf Knopfdruck nach rtl_tcp-Servern.

Auch für **Linux** (Debian, Ubuntu, Raspberry Pi) mit denselben Empfangsfunktionen; die Unterschiede stehen in [LINUX.md](LINUX.md); dort zusätzlich eine Kommandozeile und ein Headless-Betrieb ohne Fenster (Ergebnisse als Text oder JSON)

Bedienung Schritt für Schritt: [BEDIENUNGSANLEITUNG.md](BEDIENUNGSANLEITUNG.md) · Technische Liste mit den zugehörigen Tests: [FUNKTIONSLISTE.md](FUNKTIONSLISTE.md)

**Inhalt:** [Empfänger](#empfänger) · [Radio](#radio-ukw-am-kurzwelle) · [Spektrum](#spektrum-und-wasserfall) · [Scanner](#scanner-und-speicherkanäle) · [DAB+](#dab) · [Digitaler Sprechfunk](#digitaler-sprechfunk) · [Flugzeuge](#flugzeuge) · [Funksensoren](#funksensoren-433868315915-mhz) · [Schiffe und APRS](#schiffe-und-aprs) · [Satelliten und Wetter](#satelliten-und-wetter) · [Radiosonden](#radiosonden) · [Digitale Betriebsarten](#digitale-betriebsarten) · [Netzanzeige Behördenfunk](#netzanzeige-behörden--und-betriebsfunk) · [Extras](#extras) · [Einstellungen](#einstellungen) · [Bedienung](#bedienung-und-darstellung) · [Datenschutz](#offline-und-datenschutz)

---

## Empfänger

- **RTL-SDR-Stick am USB** (über OTG-Adapter): Erlaubnis einmal erteilen, danach verbindet die App selbst, auch nach kurzem Wackelkontakt. Liefert ein Stick keine Daten mehr und hilft neu Öffnen nicht, setzt die App ihn am USB zurück (wie Ab- und Anstecken, höchstens dreimal); hängt er innerhalb einer Minute wieder, gleich beim ersten Versuch.
- **Stick im Netzwerk (rtl_tcp)**: Stick an einem Raspberry Pi, BeagleBone oder PC. Ohne angesteckten Stick sucht die App selbst nach Servern im eigenen WLAN (DNS-SD und Adressen des eigenen Netzes) und bietet sie an; verbunden wird erst auf Tipp. Anzeige der Datenrate und Warnung bei zu langsamer Verbindung.
- **Kurzwelle**: Lang-, Mittel- und Kurzwelle mit RTL-SDR Blog V4 oder mit Direct Sampling (V3).
- **Verstärkungsregelung, wählbar**: Bei Gain „Automatisch“ wählt die Einstellung „Gain-Regelung“: „App“ (Standard, die eigene Regelung der App) oder „Stick“ (die Regelung des Tuners, wie bis 1.15); ein fester Wert gilt immer; Tuner ohne eigene Regelung (FC0012, FC2580): immer die App.
- **Eigene Verstärkungsregelung**: Regelt die App, tut sie es statt der Tuner-Automatik mit einem Profil je Signalart (ADS-B, DAB+, Pakete, Digital, Satellit, Analog, UKW; UKW-Rundfunk (WFM) wird tiefer gehalten als die anderen Analog-Arten, weil RDS dort am besten dekodiert; digitaler Sprechfunk wie DMR, dPMR und M17 unter „Digital“, mit dem Rauschen so tief gehalten wie bei Analog). Sie misst Pegel und Übersteuerung der Rohdaten. Im DAB+-Suchlauf regelt sie nicht, solange der Decoder auf einem Kanal nach einem Ensemble sucht: Jeder Kanal beginnt mit seinem eigenen gespeicherten Wert oder mit 40 dB (nicht mit dem, was der Kanal davor hinterlassen hat), und nur ein Kanal, der dabei übersteuert, wird eingemessen und dann noch einmal abgesucht, auch wenn der Decoder ihn schon gefunden hat. Nach einem Wechsel von Funktion, Band, Abtastrate oder Stick misst sie kurz und stellt die Verstärkung in einem Sprung ein, meist in 1–2 s. Danach führt sie bewusst langsam nach, damit sie weder der AM-Modulation folgt noch in den Pausen zwischen Durchgängen (z. B. PMR) hochregelt: Starke Durchgänge merkt sie sich und regelt nicht über die Stufe, bei der der lauteste der letzten 10 Minuten nicht übersteuert; bei anhaltender Übersteuerung geht sie nach etwa 2 s auf diese Stufe herunter. Kommt danach nichts Ähnliches mehr (bis 15 dB schwächer), hängt die Zeit davon ab, was der Schutz kostet: bis 20 dB unter der Verstärkung, die das Band sonst hätte, 10 Minuten, bei mehr fließend weniger bis zur Haltezeit (meist 1 Minute, DAB+ 30 s, Satelliten 20 s). Hinauf geht es erst nach dieser Haltezeit, nie im Takt des Funkverkehrs: zurück zum Wert des Bandes, wenn in der Haltezeit nichts übersteuert hat, und nur so weit, dass alles in der Haltezeit Gehörte dort höchstens an den oberen Rand des Regelfensters reicht, wo die langsame Regelung es lässt (ein schwächerer Sender, der weiter sendet, hält sie nicht unten, und ein Anstieg wird nicht gleich wieder zurückgenommen); darüber hinaus nur, wenn das Band selbst (die leiseren Messungen der Haltezeit) eine Stufe höher noch unter dem Regelfenster läge. Ein starker, sauberer Durchgang senkt den Wert des Bandes nicht, nur ein Band, das eine ganze Haltezeit lang auch zwischen den Durchgängen zu laut ist. Sie merkt sich den Wert je Stick und Funktion. Für Signale, die kommen und gehen (Pakete wie Pager, ACARS, APRS und 433 MHz, ADS-B, digitaler Sprechfunk, MPT1327), regelt sie nach dem Einmessen nach den Durchgängen selbst statt nach dem Rauschen dazwischen: Eine Stufe bleibt, solange dort höchstens 5 % der Messungen der letzten 2 Minuten übersteuern; reißt ein Durchgang diese Grenze, geht sie sofort herunter, bis er passt, und die Stufe bleibt 10 Minuten gesperrt (bei Wiederholung länger), solange solche Durchgänge weiterkommen auch über lange Pausen hinweg. Hinauf eine Stufe je 30 s, bis das Rauschen zwischen den Durchgängen an der Obergrenze des Profils liegt (Pakete −14, ADS-B −24, Sprechfunk −22, MPT1327 −28 dBFS); eine Stufentabelle braucht sie dafür nicht. Gespeichert wird der Wert, den die Durchgänge zuließen, je Funktion und 5-MHz-Band; ein Start mit gespeichertem Wert senkt ihn nur bei Übersteuerung. Die erste Messung nach dem Start wird bei starker Übersteuerung noch einmal gemessen (über rtl_tcp ist das oft noch die Tuner-AGC des Servers). Mit „Direct Sampling“ regelt sie nur dort nicht, wo die Direktabtastung wirklich arbeitet (unter 24 MHz).
- **Frequenzkorrektur** je Stick, automatisch kalibriert an UKW-RDS- und DAB+-Sendern.
- **Spektrum oder Fokus**: Ein Knopf über jedem Spektrum der Demodulatoren schaltet zwischen dem ganzen Band und dem Fokus auf das eingestellte Signal. Im Fokus zeigt das Spektrum nur den Kanal und das Tunerfilter wird so eng wie möglich gestellt; Radio (außer WFM) und Pager (ohne Breitband) nehmen dann nur noch den Kanal auf (schmale Abtastrate, DMR/dPMR/M17 ohnehin), Störungen daneben werden in Hardware abgehalten.
- **Tunerfilter**: Bei Sticks mit R820T/R828D (z. B. RTL-SDR Blog V3/V4) stellt die App das ZF-Filter im Tuner so eng, wie die laufende Funktion es braucht (350 kHz bis zur vollen Bandbreite). Es hält starke Signale außerhalb davon vom ZF-Verstärker und vom Wandler fern, nahe an seinen Rändern dämpft es nur wenig; was im Empfangskanal liegt, lässt es durch.
- **Störlinien-Filter**: erkennt Störträger, die im Stick oder im Ladegerät entstehen, und zeigt sie an; einzelne Störungen per Knopf „Störung“ von Hand entfernen, nie auf dem Träger des Senders.
- **Werksabgleich**: mit 50-Ω-Abschluss statt Antenne fährt der Stick seinen ganzen Bereich ab und merkt sich seine eigenen Störlinien. Die App legt danach die Stick-Mitte so, dass das Tunerfilter sie fernhält, und filtert feste Linien heraus, ohne ein Signal zu verlieren (nie auf einem Träger, nie wenn dort etwas Stärkeres liegt).
- **SNR-Anzeige** (Signal-Rausch-Abstand) der laufenden Funktion oben in der App und in der Benachrichtigung.
- **Empfang im Hintergrund** mit Benachrichtigung, Sperrbildschirm-Steuerung, Kopfhörer- und Autotasten.

## Radio (UKW, AM, Kurzwelle)

- Modulationen **WFM (UKW-Stereo), NFM, AM, AM-Sync, USB, LSB, CW, DSB**; die App schlägt die passende Modulation zum Band vor.
- **RDS**: Sendername (meist nach unter 1 s), Radiotext, Programmart, Verkehrsfunk (TP/TA), Alternativfrequenzen, Senderzeit.
- UKW mit automatischer Bandbreite, festen Breiten und weicher Stereo-Überblendung; Deemphasis 50/75 µs.
- **Rauschsperre** für alle Modulationen, mit **CTCSS** (50 Töne) und **DCS** (104 Codes); ein gehörter Ton lässt sich übernehmen und hält auch bei lauter Sprache.
- **Auto-Feinabstimmung (AFC)** und Einrasten beim Tippen.
- **Rauschunterdrückung** in drei Stufen (Leicht, Mittel, Stark).
- **Morse-Decoder** bei CW: schreibt den Text mit und zeigt das Tempo (WPM).
- **Tonsignale** bei NFM: DTMF, Fünftonfolgen (ZVEI1/2/3, DZVEI, PZVEI, CCIR, EEA, EIA) und Doppeltöne (TR-BOS), einzeln oder mehrere zugleich; Liste mit Zeit, Frequenz, Norm und Folge, auch beim Scannen.
- **Aufnahme** als WAV.
- Frequenz eingeben per Tastenfeld, Ziffern wischen, Pfeiltasten oder Tippen und Ziehen im Spektrum.

## Spektrum und Wasserfall

- Spektrum und Wasserfall mit **Bandplan-Streifen** und Bandname.
- **Zoom** per Lupe und zwei Fingern; großes Spektrum im Querformat und auf Tablets.
- Hinweis „… empfohlen“, wenn die Modulation nicht zum Band passt.

## Scanner und Speicherkanäle

- **Speicherkanäle** mit Gruppen, Favoriten-Stern, Bearbeiten, Export und Import.
- **Scanner** über das sichtbare Spektrum, die Speicherkanäle, ein Band oder einen freien Bereich.
- Schwelle automatisch (Signaldetektor) oder von Hand; Nachlauf. Störträger (z. B. Oberwellen des Stick-Quarzes): unmodulierte Kanäle werden beim zweiten Besuch gesperrt; bei Sonden- und Kanalsuche wird ein Kanal, dessen Prüfung wiederholt scheitert, einige Minuten übersprungen und dann wieder geprüft.
- Bedienleiste mit Stopp, Weiter, Halten und Sperren; Trefferliste mit „Speichern“.
- Schnellwahl der Bänder.

## DAB+

- **Sendersuchlauf** über alle Kanäle 5A–13F; neue Sender kommen bei jedem Suchlauf dazu.
- Wiedergabe mit **Radiotext (DLS)**, **Slideshow** (Bilder), Audioformat und SNR.
- Favoriten, Suchfeld, Kennzeichnung „nicht empfangbar“.

## Digitaler Sprechfunk

- **DMR** mit Sprache: Zeitschlitze, Sprechgruppe, Teilnehmer-ID, Farbcode, Sprecher-Alias und Position; verschlüsselte Gespräche werden gekennzeichnet und stumm geschaltet.
- **DMR Capacity Plus** (Motorola): erkennt „Capacity Plus“ und „Linked Capacity Plus“ und zeigt Ruhekanal, Standort, Nachbarstandorte und die belegten Kanäle mit Sprechgruppe oder Ziel-ID; folgt dem Ruhekanal nicht.
- **dPMR** mit Sprache, die 32 dPMR446-Kanäle in 446,0–446,2 MHz; dekodiert schon ab etwa 10–12 dB Signal-Rausch-Abstand.
- **NXDN48 und NXDN96** mit Sprache: Quelle, Ziel (Sprechgruppe oder Einzelruf), RAN; verschlüsselte Rufe stumm; auf dem Steuerkanal System- und Standortcode.
- **M17** mit Sprache (Codec 2): Rufzeichen, Text, Position, Reflektor.
- **D-STAR** und **System Fusion (YSF)**: wer sendet (Rufzeichen, Ziel, Text, Position), ohne Sprache.
- **Kanalsuche** auf 70 cm, 2 m, PMR446 oder in einem eigenen Bereich (Anfang, Ende, Raster 6,25/12,5/25 kHz, je Betriebsart gespeichert, mit Dauer eines Durchlaufs) mit Trefferliste; Gesprächsliste mit Frequenz, Dauer und Zeitschlitz.
- Filter Auto oder 6,25–25 kHz.

## Flugzeuge

- **ADS-B** auf 1090 MHz: Liste aller Flugzeuge mit Rufzeichen, Höhe, Geschwindigkeit, Kurs, Steigrate und Squawk.
- **Karte** mit Flugspuren (Farbe nach Höhe), eingebauter Grundkarte offline und ladbaren Offline-Straßenkarten; ein Knopf setzt sie zurück auf den eigenen Standort (auch auf den Karten von AIS, APRS und Sonden).
- **Radar** mit Entfernung und Richtung zum eigenen Standort.
- **Foto, Typ, Kennzeichen, Airline und Route** (online, nur wenn eingeschaltet).
- **Notfall-Codes** 7500/7600/7700 rot markiert; SNR je Flugzeug.
- Flugzeuge bleiben **10 Minuten** nach der letzten Nachricht sichtbar, mit „Zuletzt gehört vor n min“.
- **ACARS** auf vier Kanälen gleichzeitig, Suche und Filter je Flugzeug.
- **VDL2** mit ACARS-Inhalt.

## Funksensoren (433/868/315/915 MHz)

- Erkennt **über 250 Gerätetypen**: Funk-Thermometer, Wetterstationen, Funkschalter, Reifendrucksensoren, Rauchmelder und mehr (rtl_433).
- Bänder 433,92 / 868,3 / 315 / 915 MHz.
- Zeigt, wie viele Funksignale ankommen und wie viele davon von einem bekannten Gerät stammen.
- **Signalanalyse** unbekannter Sender: Modulation (OOK/FSK), Pulsbreiten, Pegel, Frequenzversatz, Decoder-Vorschlag; Rohsignal speichern und teilen.

## Schiffe und APRS

- **AIS** auf beiden Kanälen, Schiffe auf der Karte.
- **APRS** mit 1200 und 9600 Baud, alle Formate (auch Mic-E), Karte mit Spur.
- **Packet-Radio**-Monitor: jeder AX.25-Rahmen mit Rufzeichen, Weg und Text; Frequenzen u. a. für die ISS.

## Satelliten und Wetter

- **Überflugvorhersage** (SGP4) für den eigenen Standort, Bahndaten eingebaut; Abgleich mit CelesTrak beim Öffnen der Satellitenseite (höchstens alle 12 Stunden) und über „Abgleichen“.
- **NOAA-Wetterbilder (APT)** aus WAV-Aufnahmen; die NOAA-Satelliten selbst sind seit August 2025 abgeschaltet.
- **Meteor-Wetterbilder (LRPT)**.
- **Automatischer Empfang am Überflug** (Meteor): startet rechtzeitig und stoppt selbst.

## Radiosonden

- **RS41, Graw DFM (06/09/17), Meteomodem M10 und M20**, alle Decoder gleichzeitig.
- Position, Höhe, Flugbahn und **Landeplatz-Schätzung** auf der Karte.
- **Frequenzsuche** 400–406 MHz, bleibt bei der ersten Sonde stehen; Feinabstimmung auf Sonden neben dem Raster.

## Digitale Betriebsarten

- **Pager**: POCSAG 512/1200/2400 und FLEX, Liste bekannter Kanäle, mehrere Kanäle gleichzeitig (Breitband).
- **SSTV** mit automatischer Moduserkennung und Galerie.
- **Wetterfax** (Kurzwelle, DWD und Northwood) mit automatischem Start und Stopp, Galerie.
- **RTTY**: 45,45/50/75 Baud, alle üblichen Shifts, Abstimmhilfe, Sender des DWD.
- **FT8 und FT4**: Dekodierung jedes Zeitschlitzes, Rufzeichen und Locator mit Entfernung und Richtung, Liste gehörter Stationen; Arbeitsfrequenzen 160 m bis 2 m.
- **DCF77-Zeitzeichen** auf 77,5 kHz: Uhrzeit, Datum, MEZ/MESZ, Ankündigungen.

## Netzanzeige Behörden- und Betriebsfunk

Zeigt nur, welches Netz sendet (keine Gespräche, keine Inhalte):

- **TETRA**: Netz (Land, Betreiber), Farbcode, Ortsbereich, Dienste, Verschlüsselung.
- **Tetrapol** (UHF): Netz- und Zellkennung.
- **P25 Phase 1**: Netzzugangscode, Art des Trägers; vom Steuerkanal einer Station außerdem Netz- und Stationskennung, Kanalplan, Nachbarstationen und Systemdienste.
- **MPT1327**: ob ein Steuerkanal eingerastet ist, Kanalart, Systemkennung und die Anzahl der Codewörter je Nachrichtenart.

## Extras

- **Bandplan** mit Filter; Antippen stellt das Band im Radio ein.
- **Antennenrechner** (Dipol, Monopol, 5/8, V-Dipol, J-Pole, Koax) mit Verkürzungsfaktor; startet mit der Frequenz der laufenden Funktion.
- **Aufnahmen**: Ton (WAV) und Rohsignal, Speicherplatz, Teilen, Löschen.
- **Rohsignal abspielen**, als wäre der Stick angeschlossen.
- **Eigene Schnellwahl**: eigene Einträge (Frequenz, Modulation, Bandbreite, Schritt) für Analog und Pro, auch als Favorit unten; ebenso Frequenz-Einträge für die einstellbaren Digital-Decoder.
- **Auto-Recorder**: Programme aus Schritten (Analog oder Decoder, Frequenz, Minuten, Satellit), von Hand, zu einer Uhrzeit oder beim nächsten Satelliten-Überflug gestartet, im Hintergrund; am Ende ein Bericht (HTML, als PDF druckbar) mit allen Resultaten.

## Einstellungen

- Verstärkung automatisch (eigene Regelung je Funktion) oder fest.
- Frequenzkorrektur (ppm) je Stick, automatische Kalibrierung.
- UKW-Stereo, Deemphasis, Bias-T (Strom für aktive Antennen), Direct Sampling.
- Tunerfilter eng stellen (Standard: an), mit Anzeige der Breite.
- Störlinien-Filter automatisch und von Hand, Werksabgleich mit Abschlusswiderstand.
- Eigener Kartenserver statt OpenStreetMap.
- Update in der App (Testversion vom Branch `apk`), mit Prüfung von Version, Prüfsumme und Signatur; die Anfrage nennt weder Gerätemodell noch Android-Version.

## Bedienung und Darstellung

- **6 Sprachen**: Englisch, Deutsch, Spanisch, Französisch, Portugiesisch, Chinesisch; Umstellung sofort.
- **5 Designs** (Standard, Kontrast, Feuilleton, Magazin, Terminal), jeweils hell, dunkel oder wie das System.
- Handy und Tablet, Hoch- und Querformat, große Schrift.
- Einführung beim ersten Start, jederzeit wieder aufrufbar.
- Laufende Funktion im Reiter markiert.

## Offline und Datenschutz

- Kein Konto, kein Tracking, keine Werbung.
- Alle Decoder laufen auf dem Gerät. Ins Internet geht die App nur für Kartenkacheln, Satelliten-Bahndaten, Offline-Karten, – erst nach dem Einschalten – die Flugzeugabfrage, auf Tipp „Pulse online“ (triq.org im Browser, mit den Pulsdaten in der Adresse) den rtl_tcp-Server, den du einträgst oder antippst, und auf Tipp Projektseiten unter „Lizenzen und Quellcode“ (im Browser); die Testversion vom Branch `apk` prüft außerdem beim Start auf Updates (abschaltbar). Im eigenen lokalen Netz sucht die App einmal beim Start ohne Stick und auf Knopfdruck nach rtl_tcp-Servern. Welche Dienste wann was erhalten, steht in der App unter *Einstellungen → Über*.
- Der Standort bleibt auf dem Gerät; neu bestimmt wird er nur auf Tipp auf „Zum eigenen Standort“ auf einer Karte (einmal, über den Standortdienst des Geräts, ungefähr).
- Fehlerbericht nur auf Knopfdruck und ohne Standort, Serveradressen und Nachrichten.
- Quelloffen (GPL), alle Fremdbibliotheken mit Lizenz unter *Einstellungen → Über → Lizenzen*.
- Rechtlicher Hinweis unter *Einstellungen → Über → Rechtliches*: allgemein und am Beispiel Deutschlands; was die Gesetze von elf europäischen Ländern sagen, steht in [RECHTSLAGE.md](RECHTSLAGE.md).
