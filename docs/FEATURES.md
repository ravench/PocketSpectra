# Pocket Spectra – Was die App kann

Pocket Spectra macht aus einem Android-Handy und einem RTL-SDR-Stick einen vollwertigen Funkempfänger. Empfang und Dekodierung laufen auf dem Handy und ohne Internet. Online geht die App nur für die Zugriffe, die unter *Einstellungen → Über* stehen: Kartenkacheln, solange eine Karte offen ist, Satelliten-Bahndaten beim Öffnen der Satellitenseite (höchstens alle 12 Stunden), Flugzeugfotos und -daten nur wenn eingeschaltet, Offline-Straßenkarten auf Wunsch, „Pulse online“ in der Signalanalyse nur auf Tipp (öffnet triq.org im Browser, die Pulsdaten stehen in der Adresse), der rtl_tcp-Server, den du einträgst oder in der Suche antippst (er kann auch außerhalb des eigenen Netzes stehen), Projektseiten unter „Lizenzen und Quellcode“ nur auf Tipp (im Browser) und – nur in der Testversion – die Update-Prüfung. Im eigenen lokalen Netz sucht die App einmal beim Start ohne Stick und auf Knopfdruck nach rtl_tcp-Servern.

Auch für **Linux** (Debian, Ubuntu, Raspberry Pi) mit denselben Empfangsfunktionen; die Unterschiede stehen in [LINUX.md](LINUX.md); dort zusätzlich eine Kommandozeile und ein Headless-Betrieb ohne Fenster (Ergebnisse als Text oder JSON)

Bedienung Schritt für Schritt: [BEDIENUNGSANLEITUNG.md](BEDIENUNGSANLEITUNG.md) · Technische Liste mit den zugehörigen Tests: [FUNKTIONSLISTE.md](FUNKTIONSLISTE.md)

**Inhalt:** [Empfänger](#empfänger) · [Radio](#radio-ukw-am-kurzwelle) · [Spektrum](#spektrum-und-wasserfall) · [Scanner](#scanner-und-speicherkanäle) · [DAB+](#dab) · [Digitaler Sprechfunk](#digitaler-sprechfunk) · [Flugzeuge](#flugzeuge) · [Funksensoren](#funksensoren-433868315915-mhz) · [Schiffe und APRS](#schiffe-und-aprs) · [Satelliten und Wetter](#satelliten-und-wetter) · [Radiosonden](#radiosonden) · [Digitale Betriebsarten](#digitale-betriebsarten) · [Netzanzeige Behördenfunk](#netzanzeige-behörden--und-betriebsfunk) · [Extras](#extras) · [Einstellungen](#einstellungen) · [Bedienung](#bedienung-und-darstellung) · [Datenschutz](#offline-und-datenschutz)

---

## Empfänger

- **RTL-SDR-Stick am USB** (über OTG-Adapter): Erlaubnis einmal erteilen, danach verbindet die App selbst, auch nach kurzem Wackelkontakt. Liefert ein Stick keine Daten mehr und hilft neu Öffnen nicht, setzt die App ihn am USB zurück (wie Ab- und Anstecken, höchstens dreimal); hängt er innerhalb einer Minute wieder, gleich beim ersten Versuch.
- **Stick im Netzwerk (rtl_tcp)**: Stick an einem Raspberry Pi, BeagleBone oder PC. Ohne angesteckten Stick sucht die App selbst nach Servern im eigenen WLAN (DNS-SD und Adressen, beides nur im eigenen privaten Netz) und bietet sie an; verbunden wird erst auf Tipp. Anzeige der Datenrate und Warnung bei zu langsamer Verbindung.
- **HackRF One und rad1o am USB, nur Empfang**: Die App erkennt sie an den USB-IDs und öffnet sie mit libhackrf; sie ruft keine Sendefunktion auf. Der HackRF läuft mit einem ganzzahligen Vielfachen der Rate, die die Funktion braucht (mindestens 2 MS/s, z. B. 3,84 MS/s für die 1,92 MS/s des Radios, 2,16 MS/s für den Fokus mit 240 kS/s); ein Tiefpass teilt auf die Rate der Funktion herunter, so laufen alle Funktionen wie mit einem RTL-Stick. Die Linie, die der HackRF selbst in der Mitte zeigt, zieht die App ab. Verstärkung als eine Tabelle von 0 bis 116 dB über LNA, VGA und den 14-dB-Verstärker an der Antenne (der nur für die obersten Stufen über 102 dB zugeschaltet wird); der HackRF hat keine eigene Regelung, bei „Automatisch“ regelt immer die App (wie bei FC0012 und FC2580). Sie arbeitet mit dieser Tabelle, ist aber nicht für die drei Stufen abgestimmt; übersteuerte Werte zählt sie am Wandler des HackRF, auch wenn der Tiefpass das Signal danach entfernt hat. Bias-T schaltet die Antennenspannung, aus, bis du sie einschaltest. Frequenzen wie beim RTL-Stick bis 1766 MHz; unter 24 MHz ohne Direct Sampling.
- **Kurzwelle**: Lang-, Mittel- und Kurzwelle mit RTL-SDR Blog V4 oder mit Direct Sampling (V3), oder mit einem HackRF.
- **Verstärkungsregelung, wählbar**: Bei Gain „Automatisch“ wählt die Einstellung „Gain-Regelung“: „App“ (Standard, die eigene Regelung der App) oder „Stick“ (die Regelung des Tuners, wie bis 1.15); ein fester Wert gilt immer; Tuner ohne eigene Regelung (FC0012, FC2580): immer die App.
- **Eigene Verstärkungsregelung**: Regelt die App, tut sie es statt der Tuner-Automatik mit einem Profil je Signalart (ADS-B, DAB+, Pakete, Digital, Satellit, Analog, UKW; UKW-Rundfunk (WFM) wird tiefer gehalten als die anderen Analog-Arten, weil RDS dort am besten dekodiert; digitaler Sprechfunk wie DMR, dPMR und M17 unter „Digital“, mit dem Rauschen so tief gehalten wie bei Analog). Sie misst Pegel und Übersteuerung der Abtastwerte, die der Stick liefert, also hinter dem Tunerfilter und bei der eingestellten Abtastrate: Was daneben im Band liegt und nur Vorverstärker und Mischer belastet, sieht sie nicht. Im DAB+-Suchlauf regelt sie nicht, solange der Decoder auf einem Kanal nach einem Ensemble sucht: Jeder Kanal beginnt mit seinem eigenen gespeicherten Wert oder mit 40 dB (nicht mit dem, was der Kanal davor hinterlassen hat), und nur ein Kanal, der dabei übersteuert, wird eingemessen und dann noch einmal abgesucht, auch wenn der Decoder ihn schon gefunden hat. Nach einem Wechsel von Funktion, Band, Abtastrate oder Stick misst sie kurz und stellt die Verstärkung in einem Sprung ein, meist in 1–2 s (der Fokus wechselt die Abtastrate im Radio außer WFM und im Pager; in WFM und bei DMR/dPMR/M17 ändert er nur das Tunerfilter, dann wird ohne Einmessen neu gemessen, und wird das Filter dabei weiter, geht es höchstens einmal kurz nach unten). Bleibt der Pegel dabei auch auf der höchsten Stufe unter dem Regelfenster (ein ruhiger Kanal bei schmaler Abtastrate, z. B. im Fokus oder bei DMR), endet das Einmessen auf der höchsten Stufe, und dieser Wert wird gespeichert. Danach führt sie bewusst langsam nach, damit sie weder der AM-Modulation folgt noch in den Pausen zwischen Durchgängen (z. B. PMR) hochregelt: Starke Durchgänge merkt sie sich und regelt nicht über die Stufe, bei der der lauteste der letzten 10 Minuten nicht übersteuert; bei anhaltender Übersteuerung geht sie nach etwa 2 s auf diese Stufe herunter. Kommt danach nichts Ähnliches mehr (bis 15 dB schwächer), hängt die Zeit davon ab, was der Schutz kostet: bis 20 dB unter der Verstärkung, die das Band sonst hätte, 10 Minuten, bei mehr fließend weniger bis zur Haltezeit (meist 1 Minute, DAB+ 30 s, Satelliten 20 s). Hinauf geht es erst nach dieser Haltezeit, nie im Takt des Funkverkehrs: zurück zum Wert des Bandes, wenn in der Haltezeit nichts übersteuert hat, und nur so weit, dass alles in der Haltezeit Gehörte dort höchstens an den oberen Rand des Regelfensters reicht, wo die langsame Regelung es lässt (ein schwächerer Sender, der weiter sendet, hält sie nicht unten, und ein Anstieg wird nicht gleich wieder zurückgenommen); darüber hinaus nur, wenn das Band selbst (die leiseren Messungen der Haltezeit) eine Stufe höher noch unter dem Regelfenster läge. Ein starker, sauberer Durchgang senkt den Wert des Bandes nicht, nur ein Band, das eine ganze Haltezeit lang auch zwischen den Durchgängen zu laut ist. Sie merkt sich den Wert je Stick und Funktion. Mit „Direct Sampling“ regelt sie nur dort nicht, wo die Direktabtastung wirklich arbeitet (unter 24 MHz).
- **Frequenzkorrektur** je Stick, automatisch kalibriert an UKW-RDS- und DAB+-Sendern.
- **Spektrum oder Fokus**: Ein Knopf über jedem Spektrum der Demodulatoren schaltet zwischen dem ganzen Band und dem Fokus auf das eingestellte Signal. Im Fokus zeigt das Spektrum nur den Kanal und das Tunerfilter wird so eng wie möglich gestellt; Radio (außer WFM) und Pager (ohne Breitband) nehmen dann nur noch den Kanal auf (schmale Abtastrate, DMR/dPMR/M17 ohnehin), Störungen daneben hält das Tunerfilter vom ZF-Verstärker und vom Wandler fern. Vorverstärker und Mischer liegen vor dem Filter: Deren Übersteuerung durch sehr starke Sender verhindert es nicht.
- **Tunerfilter**: Bei Sticks mit R820T/R828D (z. B. RTL-SDR Blog V3/V4) stellt die App das ZF-Filter im Tuner so eng, wie die laufende Funktion es braucht (350 kHz bis zur vollen Bandbreite). Es hält starke Signale außerhalb davon vom ZF-Verstärker und vom Wandler fern, nahe an seinen Rändern dämpft es nur wenig; was im Empfangskanal liegt, lässt es durch.
- **Tiefste Frequenz des R820T/R828D**: Sein Oszillator kommt nicht unter 27,66 MHz, darunter empfängt der Tuner ohne Direct Sampling nichts. Die App hält die Stick-Mitte über dieser Grenze (etwa 26 MHz) und empfängt so auch das ganze 11-m-Rundfunkband (Sender bis etwa 25,3–25,5 MHz); noch tiefer sagt sie es, statt ein leeres Band zu zeigen.
- **Störlinien-Filter**: erkennt Störträger, die im Stick oder im Ladegerät entstehen, und zeigt sie an; einzelne Störungen per Knopf „Störung“ von Hand entfernen, nie auf dem Träger des Senders.
- **Werksabgleich**: mit 50-Ω-Abschluss statt Antenne fährt der Stick seinen ganzen Bereich ab und merkt sich seine eigenen Störlinien. Die App legt danach die Stick-Mitte so, dass das Tunerfilter sie fernhält, und filtert feste Linien heraus, ohne ein Signal zu verlieren (nie auf einem Träger, nie wenn dort etwas Stärkeres liegt).
- **Umstimm-Prüfung**: im Dialog von „Störung“ prüft die App, ob eine Linie von außen kommt oder vom Empfänger selbst: Sie stimmt den Stick kurz um etwa die halbe Bandbreite um und wieder zurück. Was mit der Mitte wandert oder verschwindet und zurück wieder da ist, macht der Empfänger (eigene Linien, Spiegel, Übersteuerung); was an seiner Frequenz bleibt, ist kein Spiegel und keine eigene Linie des Sticks (ein Signal, eine Störung aus der Nähe oder ein Mischprodukt starker Sender). Kurze Sendungen werden nicht geprüft.
- **SNR-Anzeige** (Signal-Rausch-Abstand) der laufenden Funktion oben in der App und in der Benachrichtigung.
- **Empfang im Hintergrund** mit Benachrichtigung, Sperrbildschirm-Steuerung, Kopfhörer- und Autotasten. Beenden: App in der Übersicht wegwischen oder „Stopp“ in der Benachrichtigung; das stoppt alles und gibt den Stick frei.
- **Widgets** (Android): Radio mit Start, Stopp und Senderwechsel auch bei geschlossener App; die nächsten Satelliten-Überflüge mit dem nächsten Start des Auto-Recorders; Favoriten zum Antippen; Flugzeuge in der Nähe; letzte Sensorwerte; Programme des Auto-Recorders.

## Radio (UKW, AM, Kurzwelle)

- Modulationen **WFM (UKW-Stereo), NFM, AM, AM-Sync, USB, LSB, CW, DSB**; die App schlägt die passende Modulation zum Band vor.
- **RDS**: Sendername (meist nach unter 1 s), Radiotext, Programmart, Verkehrsfunk (TP/TA), Alternativfrequenzen, Senderzeit.
- UKW mit automatischer Bandbreite, festen Breiten und weicher Stereo-Überblendung; Deemphasis 50/75 µs.
- **Rauschsperre** für alle Modulationen (bei NFM und AM hält sie einen schwankenden Träger 0,2 s lang offen, schliesst aber sofort, wenn er weg ist), mit **CTCSS** (50 Töne) und **DCS** (104 Codes); ein gehörter Ton lässt sich übernehmen und hält auch bei lauter Sprache.
- **Auto-Feinabstimmung (AFC)** und Einrasten beim Tippen.
- **Rauschunterdrückung** in drei Stufen (Leicht, Mittel, Stark).
- **Morse-Decoder** bei CW: schreibt den Text mit und zeigt das Tempo (WPM).
- **FreeDV** bei USB/LSB: digitale Sprache der Funkamateure auf Kurzwelle (RADE V1 und V2, 700C, 700D, 700E, 1600), von selbst erkannt, mit SNR und dem Text der Station; sonst bleibt der SSB-Ton.
- **CB-Funk** in NFM mit 10 kHz Bandbreite (Kanalraster) und auf ±2 kHz Hub abgestimmter Lautstärke, so laut wie andere FM-Kanäle.
- **Tonsignale** bei NFM: DTMF, Fünftonfolgen (ZVEI1/2/3, DZVEI, PZVEI, CCIR, EEA, EIA) und Doppeltöne (TR-BOS), einzeln oder mehrere zugleich; Liste mit Zeit, Frequenz, Norm und Folge (der Wiederholton als die Ziffer davor), auch beim Scannen; auf Wunsch bleibt der Ton stumm bis zur eigenen Adresse oder zum DTMF-Code (Selektivruf-Sperre).
- **Aufnahme** als WAV.
- Frequenz eingeben per Tastenfeld, Ziffern wischen, Pfeiltasten oder Tippen und Ziehen im Spektrum.

## Spektrum und Wasserfall

- Spektrum und Wasserfall mit **Bandplan-Streifen** und Bandname.
- **Ebenen im Spektrum**: Amateurfunk-Bandplan DL (Teilbänder, Anruf-, FT8-, Notfunkfrequenzen; Daten: Bandplan DL von DM6AX, MIT), CB-Kanäle 1–80 (DL), PMR446, Freenet, LPD, Seefunk-Kanäle und DX-Spots, einzeln einblendbar.
- **DX-Cluster** (Extras): Spots von DX Summit, nur lesen, ab Werk aus; Filter nach Band und Betriebsart, Antippen stellt das Radio ein.
- **Anleitung** (Extras): die wichtigsten Abläufe als aufklappbare Themenkarten mit Suche, in allen sechs Sprachen.
- **Zoom** per Lupe und zwei Fingern; großes Spektrum im Querformat und auf Tablets.
- Hinweis „… empfohlen“, wenn die Modulation nicht zum Band passt.

## Scanner und Speicherkanäle

- **Speicherkanäle** mit Gruppen, Favoriten-Stern, Bearbeiten, Export und Import.
- **Scanner** über das sichtbare Spektrum, die Speicherkanäle, ein Band oder einen freien Bereich.
- Schwelle automatisch (Signaldetektor) oder von Hand; Nachlauf. Störträger (z. B. Oberwellen des Stick-Quarzes): unmodulierte Kanäle werden beim zweiten Besuch gesperrt; bei Sonden- und Kanalsuche wird ein Kanal, dessen Prüfung wiederholt scheitert, einige Minuten übersprungen und dann wieder geprüft.
- Bedienleiste mit Stopp, Weiter, Halten und Sperren; Trefferliste mit „Speichern“.
- Schnellwahl der Bänder, nach Frequenzbereich sortiert (ebenso die Decoder in Digital); nur die Einträge unter 24 MHz brauchen einen KW-fähigen Stick, CB-Funk (27 MHz) geht mit jedem.

## DAB+

- **Sendersuchlauf** über alle Kanäle 5A–13F; neue Sender kommen bei jedem Suchlauf dazu.
- Wiedergabe mit **Radiotext (DLS)**, **Slideshow** (Bilder), Audioformat und SNR.
- Favoriten, Suchfeld, Kennzeichnung „nicht empfangbar“.

## Digitaler Sprechfunk

- **Digitale Sprache, Auto** (ab Werk): erkennt bei jeder Sendung, ob DMR, dPMR, NXDN48, NXDN96, D-STAR, YSF, M17, P25 (Phase 1 und 2) oder TETRA (Direktmodus und Basisstation) sendet (alle Decoder suchen nebeneinander, eine Betriebsart gilt erst mit Sync und bestandener Prüfung), dann nur ihr Decoder mit ihrem Filter und ihrer Sprache; gemischte Relais und geteilte Kanäle Sendung für Sendung. TETRA ohne Gespräch (Basisstation; im 70-cm-Band als Amateurfunk; Direktmodus), Tetrapol und P25-Steuerkanäle nur nach der Netzart, ohne Sprache und Verkehr, mit Sprung in die Netzanzeige. Ein Kanal nur mit analogem FM spielt in Auto als „FM (analog)“, mit dem empfangenen CTCSS- oder DCS-Ton; Daten (2FSK, 4FSK) und die nur erkannten Netze nie. Oder eine Betriebsart fest wählen; „NXDN“ erkennt die Rate.
- **DMR** mit Sprache: Zeitschlitze, Sprechgruppe, Teilnehmer-ID, Farbcode, Sprecher-Alias und Position; verschlüsselte Gespräche werden gekennzeichnet und stumm geschaltet.
- **DMR Capacity Plus** (Motorola): erkennt „Capacity Plus“ und „Linked Capacity Plus“ und zeigt Ruhekanal, Standort, Nachbarstandorte und die belegten Kanäle mit Sprechgruppe oder Ziel-ID; folgt dem Ruhekanal nicht.
- **dPMR** mit Sprache, die 32 dPMR446-Kanäle in 446,0–446,2 MHz; dekodiert schon ab etwa 10–12 dB Signal-Rausch-Abstand.
- **NXDN48 und NXDN96** mit Sprache (NXDN96 auch mit Vollraten-Vocoder, EFR): Quelle, Ziel (Sprechgruppe oder Einzelruf), RAN; verschlüsselte Rufe stumm; auf dem Steuerkanal System- und Standortcode.
- **M17** mit Sprache (Codec 2): Rufzeichen, Text, Position, Reflektor.
- **D-STAR** und **System Fusion (YSF)** mit Sprache: wer sendet (Rufzeichen, Ziel, Text, Position); YSF in V/D-Modus 1 und 2 („DN“) und Voice FR („VW“); Fast Data und Data FR bleiben stumm.
- **Kanalsuche** auf 70 cm, 2 m, PMR446 oder in einem eigenen Bereich (Anfang, Ende, Raster 6,25/12,5/25 kHz oder „Frei“ ohne Raster, je Betriebsart gespeichert, mit Dauer eines Durchlaufs) mit Trefferliste; Gesprächsliste mit Frequenz, Dauer und Zeitschlitz.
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
- Bänder 433,92 / 868,3 / 315 / 915 MHz, jede andere Frequenz (z. B. 27 MHz) über das Frequenzfeld.
- Zeigt, wie viele Funksignale ankommen und wie viele davon von einem bekannten Gerät stammen.
- **Signalanalyse** unbekannter Sender: Modulation (OOK/FSK), Pulsbreiten, Pegel, Frequenzversatz, Decoder-Vorschlag; Rohsignal speichern und teilen.

## Schiffe und APRS

- **AIS** auf beiden Kanälen, Schiffe auf der Karte.
- **APRS** mit 1200 und 9600 Baud, auf Kurzwelle mit 300 Baud (30 m, Network 105 auf 20 m), alle Formate (auch Mic-E), Karte mit Spur; Packet-Radio auch auf CB-Kanal 24/25 (27,235/27,245 MHz) und jeder anderen Frequenz über das Frequenzfeld.
- **Packet-Radio**-Monitor: jeder AX.25-Rahmen mit Rufzeichen, Weg und Text, auch mit Fehlerkorrektur gesendete (FX.25, IL2P); Frequenzen u. a. für die ISS.

## Satelliten und Wetter

- **Sat-Telemetrie** in BPSK (1200 bis 9600 Baud): Akku, Solarstrom, Temperaturen und Nachrichten der FUNcube-Satelliten (FUNcube-1, JY1SAT) und AX.25-Pakete von TEVEL2, ITASAT-1 und anderen, mit Doppler-Nachführung.
- **Überflugvorhersage** (SGP4) für den eigenen Standort, Bahndaten eingebaut; Abgleich mit CelesTrak beim Öffnen der Satellitenseite und durch den Auto-Recorder bei Satelliten-Programmen (höchstens alle 12 Stunden) und über „Abgleichen“.
- **NOAA-Wetterbilder (APT)** aus WAV-Aufnahmen; die NOAA-Satelliten selbst sind seit August 2025 abgeschaltet.
- **Meteor-Wetterbilder (LRPT)**.
- **Automatischer Empfang am Überflug** (Meteor): startet rechtzeitig und stoppt selbst.
- **Amateurfunk-Satelliten** aus der SatNOGS-Datenbank (nur kürzlich gehörte Sender): wählen, je Sender Decoder (SSTV, Pakete 1200/9600 Bd, FM, Morse-Baken in CW) mit eigener Wahl, Überflug mit dem Auto-Recorder planen.
- **Doppler-Nachführung**: Der Empfänger folgt dem Satelliten jede Sekunde (SGP4), Anzeige der Verschiebung über dem Decoder.

## Radiosonden

- **RS41, Graw DFM (06/09/17), Meteomodem M10 und M20**, alle Decoder gleichzeitig.
- Position, Höhe, Flugbahn und **Landeplatz-Schätzung** auf der Karte.
- **Frequenzsuche** 400–406 MHz, bleibt bei der ersten Sonde stehen; Feinabstimmung auf Sonden neben dem Raster.

## Digitale Betriebsarten

- **Pager**: POCSAG 512/1200/2400 und FLEX, Liste bekannter Kanäle, mehrere Kanäle gleichzeitig (Breitband).
- **SSTV** mit automatischer Moduserkennung und Galerie: Robot (auch Schwarzweiß), Martin 1–4, Scottie 1–4 und DX, PD, Wraase SC2, Pasokon und die MMSSTV-Modi MP, MR und ML; auch Teilbilder, wenn der Anfang fehlt oder im Rauschen liegt.
- **Wetterfax** (Kurzwelle, DWD und Northwood) mit automatischem Start und Stopp, Galerie.
- **RTTY**: 45,45/50/75 Baud, alle üblichen Shifts, Abstimmhilfe, Sender des DWD.
- **PSK31** (auch PSK63 und PSK125): geschriebene Funkgespräche auf Kurzwelle, Spitze antippen und mitlesen.
- **Olivia** und Contestia: langsame Fernschreibgespräche, lesbar auch tief im Rauschen.
- **Hellschreiber**: Fernschreiben als Bild auf einem Papierstreifen (Feld-Hell, FSK-Hell und Verwandte).
- **MFSK** (MFSK8 bis MFSK64): Texte und Bilder der Kurzwellensendung „Shortwave Radiogram“ und Gespräche der Funkamateure; Art wird erkannt, Bilder werden gespeichert.
- **DominoEX** und **Thor**: Fernschreibgespräche mit 18 Tönen, unempfindlich gegen Echos und ungenaues Abstimmen, Thor mit Fehlerkorrektur; auch der Nebentext mit Rufzeichen und Locator.
- **MT63** (500, 1000 und 2000 Hz): Fernschreibgespräche auf 64 Trägern zugleich, unempfindlich gegen Knackser und Störträger.
- **NAVTEX** (518, 490 und 4209,5 kHz, SITOR-B): Warnungen und Wetterberichte der Küstenstationen als einzelne Nachrichten mit Art und Station; Wiederholungen werden zusammengefasst.
- **LoRa** (868 und 433 MHz in Europa, 906,875 und 910,525 MHz in den USA, eigene Frequenzen von 62,5 bis 500 kHz Bandbreite und SF7 bis SF12): Meshtastic, MeshCore und LoRa-APRS gleichzeitig, das Netz wird je Paket erkannt. Nachrichten der öffentlichen Kanäle und der Kanäle, deren Schlüssel man einträgt (auch per Link), Geräte mit Position, Akku und Messwerten in Liste und Karte, alle Pakete mit Signalstärke und Zahl der Zwischenstationen. LoRaWAN wird nur erkannt.
- **Analog-TV**: Amateurfunk-Fernsehen (ATV) in FM mit HackRF One oder rad1o bis 6 GHz und Fernsehsender in AM, Bild in Farbe (PAL, NTSC) mit Ton; 625 und 525 Zeilen, Polarität und Tonträger erkennt die App selbst. Vollbild, Standbild speichern und teilen. Ein RTL-Stick ist für FM zu schmal; AM zeigt er ohne Farbe und Ton.
- **DVB-S/S2**: digitales Amateurfunk-Fernsehen vom Breitbandtransponder auf QO-100 und von Relais, mit RTL-Stick bis 2 MS/s, mit HackRF One oder rad1o darüber. Findet Signal und Symbolrate selbst, zeigt Coderate, MER und Reserve, spielt Bild und Ton (H.264, H.265, MPEG-2; AAC, MPEG-Audio) mit Programmwahl und Vollbild.
- **DVB-T**: digitales Antennenfernsehen in 8, 7, 6 und 5 MHz breiten Kanälen mit HackRF One oder rad1o, schmale Amateurfunk-Aussendungen (2 MHz bis 150 kHz) auch mit RTL-Stick. Erkennt 2K/8K, Schutzabstand, Modulation und Coderate, verträgt Echos, spielt Bild und Ton wie DVB-S/S2.
- **DVB-T2** und **T2-Lite**: digitales Antennenfernsehen der zweiten Generation in 8, 7, 6 und 5 MHz breiten Kanälen mit HackRF One oder rad1o, 1,7 MHz auch mit RTL-Stick. Erkennt 1K bis 32K, alle Schutzabstände und Pilotmuster, QPSK bis 256QAM, mehrere Datenströme (PLP) mit Auswahl; spielt Bild und Ton wie DVB-S/S2.
- **FT8, FT4 und WSPR**: Dekodierung jedes Zeitschlitzes, Rufzeichen und Locator mit Entfernung und Richtung, Liste gehörter Stationen; Arbeitsfrequenzen 160 m bis 2 m (WSPR auch 630 m und 60 m).
- **JS8** (JS8Call): Unterhaltungen, Baken und CQ-Rufe im Klartext, alle vier Geschwindigkeiten gleichzeitig; die Teile einer Nachricht werden zusammengesetzt.
- **Q65**: schwache Signale über Streuausbreitung und Mond auf 6 m und höher, Zeitschlitze von 15 bis 120 s mit allen üblichen Submodi, Mittelung über mehrere Durchgänge.
- **MSK144**: Meteorscatter auf 6 m, 4 m, 2 m und 70 cm; Meldungen erscheinen gleich nach dem Ping, auch die Kurzmeldungen (Sh) bekannter Stationen.
- **FST4 und FST4W**: die langsamen Betriebsarten von WSJT-X für Lang- und Mittelwelle (2200, 630 und 160 m), Zeitschlitze von 15 s bis 30 min, bis etwa −44 dB in 2500 Hz; FST4W-Baken mit Rufzeichen, Locator, Leistung, Entfernung und Richtung wie bei WSPR.
- **DCF77-Zeitzeichen** auf 77,5 kHz: Uhrzeit, Datum, MEZ/MESZ, Ankündigungen.

## Netzanzeige Behörden- und Betriebsfunk

Zeigt nur, welches Netz sendet (keine Gespräche, keine Inhalte):

- **TETRA**: Netz (Land, Betreiber), Farbcode, Ortsbereich, Dienste, Verschlüsselung mit der angekündigten Sicherheitsklasse und die übrigen Kenndaten der Zelle (Haupt- und Uplink-Frequenz, Duplexabstand, Zugangs- und Leistungswerte). Zum Prüfen eigener Stationen je Träger: Pegel, SNR, Modulationsfehler (EVM), Anteil empfangener Bursts und SYNC, CRC-Fehler der Rundsendekanäle mit einem Verlauf über 2 Minuten; gefundene Träger je Zelle, ein angekündigter, aber nicht empfangener Hauptträger ist markiert. Nur Rundsendedaten: keine Gespräche, Teilnehmer, Kurznachrichten oder Statusmeldungen.
- **Tetrapol** (UHF): Netz- und Zellkennung.
- **P25 Phase 1**: Netzzugangscode, Art des Trägers; vom Steuerkanal einer Station außerdem Netz- und Stationskennung, Kanalplan, Nachbarstationen und Systemdienste.
- **Suche** für TETRA, Tetrapol und P25 im Spektrum: das Band in wenigen Stick-Fenstern angesehen, jeder Träger der passenden Breite einmal mit dem Decoder geprüft, auch neben dem Kanalraster, und alle Träger in einer Liste (Zelle bzw. Steuerkanal mit Kennung, Träger ohne Kennung, kein Signal der Betriebsart); die bisherige Suche Schritt für Schritt bleibt wählbar.
- **MPT1327**: ob ein Steuerkanal eingerastet ist, Kanalart, Systemkennung und die Anzahl der Codewörter je Nachrichtenart.
- **HDLC 4800**: erkennt Datenfunk mit 4800 bit/s in HDLC-Rahmen (NRZI, X.25-Prüfsumme) auf einem 12,5-kHz-Kanal, phasen- oder frequenzmoduliert, und zählt nur: Rahmen mit gültiger Prüfsumme, Rahmen pro Sekunde, Längen, Zeitraster der Rahmenanfänge, SNR. Kein Inhalt, keine Adressen.
- **Wireless M-Bus** (Funk-Zähler für Wasser, Wärme, Strom, EN 13757-4, Modus T1 und C1 auf 868,95 MHz): erkennt die Telegramme an Präambel, Synchronwort und Prüfsumme und zählt nur: Telegramme mit gültiger CRC, Telegramme pro Sekunde, Modus, Anteil gültiger CRC, SNR. Keine Zählernummern, Hersteller oder Zählerstände.
- **Iridium** (1624,5–1626,5 MHz): erkennt die Bursts der Satelliten an Länge, Breite, dem Träger am Anfang und dem 90-ms-Rahmen und zählt nur: Bursts pro Sekunde, belegte Kanäle, Anteil im Rahmen, Kanalraster mit den Ablagen (Doppler je Satellit), SNR. Nichts wird demoduliert.
- **DECT-Belegung** (1880–1900 MHz, nur mit HackRF One oder rad1o; RTL-Sticks empfangen bis 1766 MHz): wie belegt die zehn europäischen DECT-Träger sind, **nur aus der Energie der Bursts**. Je Träger der Zeitanteil, in dem er belegt ist, die belegten Slots je 10-ms-Rahmen (von 24) und der Pegel der Bursts, für das ganze Band die belegten Slots je Rahmen (von 240) mit einem Verlauf der letzten Minute. Die App stimmt fünf Fenster aus je zwei Trägern reihum ab (3,456 MS/s, der HackRF mit 6,912 MS/s, je 0,25 s); ein Rauschboden je Träger, belegt ist, was 10 dB darüber liegt. Nichts wird demoduliert oder dekodiert (kein Feld eines Bursts, keine Kennung einer Basis, kein Gespräch), eine Rohsignal-Aufnahme ist in dieser Funktion gesperrt, gespeichert wird nichts außer den Zählern: DECT überträgt private Telefonate, die Ansicht zeigt nur, wie voll das Band ist.

## Extras

- **Bandplan** mit Filter; Antippen stellt das Band im Radio ein.
- **Antennenrechner** (Dipol, Monopol, 5/8, V-Dipol, J-Pole, Koax) mit Verkürzungsfaktor; startet mit der Frequenz der laufenden Funktion.
- **Aufnahmen**: Ton (WAV) und Rohsignal, Speicherplatz, Teilen, Löschen.
- **Rohsignal abspielen**, als wäre der Stick angeschlossen.
- **Eigene Schnellwahl**: eigene Einträge (Frequenz, Modulation, Bandbreite, Schritt) für Analog und Pro, auch als Favorit unten; ebenso Frequenz-Einträge für die einstellbaren Digital-Decoder.
- **Auto-Recorder**: Programme aus Schritten (Analog oder Decoder, Frequenz, Minuten, Satellit), von Hand, zu einer Uhrzeit oder beim nächsten Satelliten-Überflug gestartet, im Hintergrund; eine Minute vor einem geplanten Start ein Hinweis mit „Überspringen“, wenn gerade etwas läuft; am Ende ein Bericht (HTML, als PDF druckbar) mit allen Resultaten; Programme als Datei exportieren, bearbeiten und importieren ([Regeln](AUTORECORDER-DATEI.md)).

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
- Handy und Tablet, Hoch- und Querformat, große Schrift; auf dem Tablet hochkant großes Spektrum und zweispaltige Listen.
- Einführung beim ersten Start, jederzeit wieder aufrufbar.
- Laufende Funktion im Reiter markiert.
- **Frequenzen kopieren und einfügen**: langer Druck auf eine Frequenz (in der großen Anzeige auf „MHz“) kopiert sie („145.500 MHz“), Tastenfeld und Frequenzfelder lesen eingefügte Frequenzen in den üblichen Schreibweisen (MHz, kHz, Hz, GHz, Komma oder Punkt, Tausender mit Leerzeichen oder Apostroph, Text drumherum, Bereiche).

## Offline und Datenschutz

- Kein Konto, kein Tracking, keine Werbung.
- Alle Decoder laufen auf dem Gerät. Ins Internet geht die App nur für Kartenkacheln, Satelliten-Bahndaten, Offline-Karten, – erst nach dem Einschalten – die Flugzeugabfrage und die DX-Cluster-Spots, auf Tipp „Pulse online“ (triq.org im Browser, mit den Pulsdaten in der Adresse) den rtl_tcp-Server, den du einträgst oder antippst, und auf Tipp Projektseiten unter „Lizenzen und Quellcode“ (im Browser); die Testversion vom Branch `apk` prüft außerdem beim Start auf Updates (abschaltbar). Im eigenen lokalen Netz sucht die App einmal beim Start ohne Stick und auf Knopfdruck nach rtl_tcp-Servern. Welche Dienste wann was erhalten, steht in der App unter *Einstellungen → Über*.
- Der Standort bleibt auf dem Gerät; neu bestimmt wird er nur auf Tipp auf „Zum eigenen Standort“ auf einer Karte (einmal, über den Standortdienst des Geräts, ungefähr).
- Fehlerbericht nur auf Knopfdruck und ohne Standort, Serveradressen und Nachrichten.
- Quelloffen (GPL), alle Fremdbibliotheken mit Lizenz unter *Einstellungen → Über → Lizenzen*.
- Rechtlicher Hinweis unter *Einstellungen → Über → Rechtliches*: allgemein und am Beispiel Deutschlands; was die Gesetze von elf europäischen Ländern sagen, steht in [RECHTSLAGE.md](RECHTSLAGE.md).
