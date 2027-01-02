# Gerätetest Pocket Spectra

Abhaken, was funktioniert. Bei Problemen: Einstellungen → „Fehlerbericht teilen“ und dazuschreiben, welcher Punkt.
**(neu)** = auf einem echten Gerät noch nie getestet.

Handy: ______________________ · Android: ____ · Stick: ______________________

## Alle Funktionen (Durchgang vor jeder größeren Version)

Ein Punkt pro Funktion aus `docs/FUNKTIONSLISTE.md` (gleiche Nummer). Bei kleinen Versionen reichen die Bereiche, die die Version berührt.

**Allgemein**
- [ ] **A-01** Einstellungen → Sprache → English: alles sofort Englisch; zurück auf Deutsch
- [ ] **A-02** Stick anstecken: Erlaubnis, „Stick bereit“; Stick kurz ziehen und wieder stecken: verbindet selbst neu. Hängt der Stick (keine Daten, z. B. am schwachen Hub): oben kurz „Stick wird zurückgesetzt …“, danach läuft der Empfang wieder; im Fehlerbericht „USB-Reset des Sticks (1.): ok“
- [ ] **A-03** Einstellungen → Netzwerk (rtl_tcp) → Verbinden: Radio läuft über WLAN; **(neu)** „Trennen“: Empfang stoppt, rtl_tcp am Server ist frei (ein zweites Gerät kann sich verbinden), „Verbinden“ oder ein Start verbindet wieder
- [ ] **A-04** Radio starten, Bildschirm sperren: Ton läuft, Sperrbildschirm zeigt Sender und Knöpfe; Kopfhörertaste „weiter“ wechselt den Sender. Home und Zurück: Ton läuft weiter. App in der Übersicht wegwischen: Ton aus, Benachrichtigung weg; eine andere SDR-App öffnet den Stick; App wieder starten: „Stick bereit“, Radio spielt nach Start. Dasselbe mit „Stopp“ in der Benachrichtigung bei App im Hintergrund, und mit dem Stick im Netzwerk (rtl_tcp)
- [ ] **A-05** Bei Radio, DAB+ und ADS-B steht oben „SNR … dB“
- [ ] **A-06** Handy quer drehen: Leiste links, nichts abgeschnitten; **(neu)** Tablet hochkant: Navigation unten, großes Spektrum, darunter zwei Spalten; Spektrum am Griff kleiner ziehen, quer und zurück drehen: jede Lage behält ihre Höhe; DAB+ und Sensoren zweispaltig
- [ ] **A-07** Update über die alte Version: Speicherkanäle, ppm und Einstellungen sind noch da
- [ ] **A-10** Einstellungen → Einführung anzeigen: 4 Seiten, „Los geht’s“ schließt; **(neu)** ab Android 15 sind unten die Punkte und „Weiter“ ganz zu sehen (mit Gesten und mit drei Tasten, hoch und quer), ein Pfeil zeigt weiteren Text; ebenso das Ende von „Über“ und „Lizenzen“
- [ ] **A-13** **(neu)** Testversion (Branch `apk`) mit älterer Version installiert: Einstellungen → „Nach Updates suchen“ → „Installieren“: Fortschritt, „Abbrechen“ bricht ab; erneut: Android fragt nach der Installation, danach läuft die neue Version mit allen Einstellungen; dasselbe einmal auf einem Gerät mit Android 9 oder 10 (dort wird die Signatur des geladenen Pakets anders gelesen); mit „Beim Start nach Updates suchen“ die App neu starten, bei „Update verfügbar“ das Handy drehen: der Dialog bleibt (bzw. kommt wieder), „Später“ schließt ihn, nach erneutem Drehen kommt er nicht wieder Der Dialog zeigt „Neu in …“ mit der Zusammenfassung in der App-Sprache.
- [ ] **A-14** **(neu)** rtl_tcp-Server im WLAN, kein Stick: „Server im Netzwerk suchen“ findet ihn; ein Server mit Avahi-Ankündigung (docs/RTL_TCP_SERVER.md) erscheint mit seinem Namen; im Mobilfunknetz oder einem Netz mit öffentlichen Adressen wird nicht gesucht; Anschluss auf „USB“, früher benutzter Server läuft: App bleibt bei USB, ein angesteckter Stick verbindet
- [ ] **A-15** **(neu)** Radio läuft, Anruf annehmen (oder Sprachassistent), während des Anrufs „Stopp“, nach dem Anruf Radio starten: Ton ist da. Radio NFM, Digital → Pager „Mithören“ ein und aus, zurück zum Radio: Ton ist da. Morse-Decoder an, eine Minute DCF77, zurück zu Radio CW: Text unverändert. Stick abziehen, während „Verbinde …“ „Abbrechen“ und sofort neu verbinden: Empfang läuft
- [ ] **A-17** **(neu)** rad1o oder HackRF One per USB-OTG anstecken: Android bietet Pocket Spectra an und fragt nach der Erlaubnis; oben steht der Name (z. B. „rad1o“), im Protokoll „hackrf: rad1o, firmware …“. Radio UKW, 2 m NFM, Flugfunk AM: Ton wie mit dem RTL-Stick; Fokus an und aus; DAB+, ADS-B, 433 MHz, AIS je einmal: läuft. Verstärkung von Hand durch die Stufen ziehen (über 102 dB schaltet der Verstärker zu), Pegel und Übersteuerung beobachten, zurück auf „Automatisch“. ppm ändern: die Ablage im Radio wandert. Bias-T: tut die Antennenbuchse etwas (der rad1o hat womöglich keine Antennenspannung)? Ein starker Sender 1–2 MHz neben der Frequenz: kein Geistersignal im Spektrum. Stick beim Empfang ziehen: „Verbindung gestört“, wieder einstecken: läuft weiter. Unter 24 MHz (Kurzwelle AM) ohne Direct Sampling: Empfang (der HackRF ist dort schwächer)

**Analog**
- [ ] **V-01** Frequenz per Tastenfeld, Wischen, ‹ › und Tippen ins Spektrum ändern
- [ ] **V-02** Spektrum mit zwei Fingern und der Lupe zoomen; Spektrum zu Wasserfall etwa 2:1 (Spektrum oben doppelt so hoch); Pegelskala: Radio UKW, Pager, DAB+ und ADS-B (Spektrum aufgeklappt): rechts gestrichelte Linien mit „… dB“, ein starker Sender liegt sichtbar viele dB über dem Rauschen; Spektrum flach gezogen: Linien alle 20 dB, Zahlen überdecken die Frequenzen nicht
- [ ] **V-23** Ebenen: Knopf mit den Lagen im Spektrum → Liste mit sechs Ebenen; 7,030 MHz: unter dem Bandstreifen farbige Teilbänder (CW, Digimodes, SSB) und Linien „CW QRP“, „FT8“; 27,065 MHz: CB-Kanalnummern, beim Zoomen „CB 9“; 446,1 MHz: PMR 1–16; Ebene ausschalten → verschwindet, bleibt nach Neustart aus
- [ ] **V-03** Jede Modulation einmal: UKW (WFM), Flugfunk (AM), 2 m (NFM), Kurzwelle (AM-Sync, LSB/USB)
- [ ] **V-04** UKW-Frequenz mit NFM: Hinweis „WFM empfohlen“
- [ ] **V-05** Squelch bei NFM und WFM über den Pegel ziehen: Ton aus, „SQUELCH“ oben; „Aus“: Ton wieder da; Squelch knapp unter einem schwankenden Signal (auch einem schwachen PMR446-Gerät, mit dem jemand geht oder fährt): bleibt offen, nach dem Ende der Sendung schliesst er ohne längeren Rauschschwanz (NFM höchstens etwa 0,1 s)
- [ ] **V-06** PMR446 mit CTCSS-Funkgerät: gehörter Ton wird angezeigt, „Übernehmen“ öffnet nur für diesen Ton; danach auf einen leeren Kanal (nur Rauschen) wechseln oder Radio stoppen und neu starten: kein Ton mehr angezeigt, auch nicht in der ersten Sekunde
- [ ] **V-07** UKW: „Auto · 200 kHz“, Stereo bei starkem Sender; schwacher Sender: weich auf Mono
- [ ] **V-08** Flugfunk AM neben der Frequenz: „AFC +… Hz“ erscheint, Ton klar
- [ ] **V-09** NFM mit Rauschen: Rauschunterdrückung Mittel macht es leiser, Stimme bleibt
- [ ] **V-10** UKW-Sender mit RDS: Name nach ca. 1 s, Radiotext folgt; **(neu)** Sender mit wechselndem Namen (z. B. SRF 1, 101,5 MHz in der Ostschweiz) eine Minute hören: nur ganze Wörter oder „SRF 1 SG“, keine Mischungen wie „YEH 1 SG“ oder „BIAATT“
- [ ] **V-11** Roter Punkt: „● REC“, nach Stopp steht die WAV unter Extras → Aufnahmen und spielt ab
- [ ] **V-12** Stern speichert Kanal; Speicher → Export und Import
- [ ] **V-13** Scanner mit Quelle Spektrum, Speicher, Band und Bereich je einmal starten
- [ ] **V-14** Scanner Auto auf 2 m: hält nur bei echten Aussendungen
- [ ] **V-15** Während des Scans Weiter, Halten, Sperren; Treffer speichern
- [ ] **V-16** Schnellwahl „Flugfunk“: Frequenz und AM gesetzt
- [ ] **V-17** Radio quer: großes Spektrum, Bedienung rechts
- [ ] **V-18** NFM-Kanal fest: Stick läuft mit 240 kS/s (Spektrum 240 kHz breit), Ton sauber
- [ ] **V-19** CW-Sender (z. B. Bake oder Amateurfunk auf Kurzwelle) einstellen, Morse-Decoder ein: Text und Tempo (WPM) erscheinen; neben dem Sender im Rauschen bleibt das Feld leer
- [ ] **V-20** NFM-Kanal mit Fünftonfolge oder DTMF (z. B. Relais-Steuerung, Funkgerät mit Selektivruf), Tonsignale mit der passenden Norm ein: Folge erscheint mit Zeit und Frequenz (eine doppelte Ziffer wie 12245 als 12245, nicht 12E45), der Ton läuft ohne Aussetzer weiter; Frequenz wechseln oder Radio stoppen beendet die multimon-ng-Prozesse
- [ ] **V-21** R820T-Stick (kein V4), Direct Sampling aus: 25,9 MHz einstellen, Rauschen und Linien wie auf 26,5 MHz (Stick-Mitte über etwa 26 MHz); 25,0 MHz: Hinweis „Unter … empfängt dieser Tuner nichts.“
- [ ] **V-22** Wie V-20, dazu unter „Ton erst bei Ruf“ die Adresse (oder den DTMF-Code) eines Funkgeräts eintragen, das selbst gerufen werden kann: der Ton bleibt bei Sprache ohne Ruf stumm („Ton stumm bis Ruf …“), öffnet nach dem Ruf und schließt etwa 2 s nach dem Ende der Aussendung; eine andere Adresse öffnet nicht

**Digital: Digitale Sprache**
- [ ] **D-01** DMR-Relais: Sprache verständlich, TG/ID/Farbcode angezeigt
- [ ] **D-02** dPMR-Funkgerät auf PMR446: Sprache und Kennung
- [ ] **D-03** Filter 6,25 und 25 kHz umschalten: gilt sofort
- [ ] **D-04** DMR-Squelch über den Pegel: Ton stumm, Gespräch trotzdem in der Liste
- [ ] **D-05** Kanalsuche 70 cm: hält bei Gesprächen, „Weiter“ und „Hier bleiben“
- [ ] **D-06** Gesprächsliste zeigt Frequenz, Dauer und Zeitschlitz
- [ ] **D-07** D-STAR (Relais oder Funkgerät, Betriebsart D-STAR): Rufzeichen MY/UR und RPT1/RPT2 stimmen, Text und Position erscheinen, wenn gesendet; **(neu)** die Sprache ist verständlich, ohne Knacken an den Superrahmen (alle 420 ms), und klingt wie am Funkgerät; mitten in einer Sendung einschalten: Rufzeichen kommen nach, die Sprache nach spätestens einer knappen Sekunde; eine Sendung mit Fast Data (z. B. ein Bild von einem Icom-Gerät, falls vorhanden) bleibt stumm; die Rauschsperre stummt schwache Sendungen; Kanalsuche hält bei D-STAR
- [ ] **D-08** System Fusion (Relais oder Funkgerät, Betriebsart YSF, digital schmal „DN“ und breit „VW“): Quelle, Ziel, Downlink/Uplink stimmen; mitten in einer Sendung einschalten: Rufzeichen kommen nach; **(neu)** die Sprache ist in „DN“ (V/D 2) und in „VW“ (Voice FR) verständlich und gleich laut wie bei DMR, ohne Aussetzer zwischen den 100-ms-Rahmen; mitten in einer Sendung einschalten: Sprache nach einem Rahmen; ein Bild oder eine Datei (Data FR, falls das Funkgerät es kann) bleibt stumm; die Rauschsperre stummt schwache Sendungen; Kanalsuche hält bei C4FM
- [ ] **D-09** M17-Relais oder -Funkgerät (2 m / 70 cm): Rufzeichen und Sprache verständlich; beim Einschalten mitten in einer Sendung erscheinen die Rufzeichen nach einer knappen halben Sekunde
- [ ] **D-10** DMR-Relais eines Capacity-Plus-Systems (nur wo eines in Reichweite ist; auf den Ruhekanal stellen, er sendet dauernd): nach wenigen Sekunden „Capacity Plus“ (bei mehreren verbundenen Standorten „Linked Capacity Plus“) mit dem Ruhekanal, der zum Relais passt; während auf anderen Kanälen gesprochen wird, stehen sie mit ihrer Sprechgruppe darunter und verschwinden nach dem Gespräch; ein Amateurfunk-Relais zeigt nie „Capacity Plus“; nach dem Wechsel auf eine andere Frequenz ist die Anzeige weg
- [ ] **D-11** Kanalsuche „Eigener Bereich“ über einen Bereich mit einem bekannten aktiven DMR-Kanal (z. B. 2 MHz um ihn, 12,5 kHz): die Suche hält dort, der Kanal steht in der Trefferliste; ein Bereich mit 6,25-kHz-Versatz (Anfang auf dem ersten Kanal) trifft die Kanäle; die angezeigte Dauer passt ungefähr zum Durchlauf ohne Funde (Stick und rtl_tcp); nach Neustart der App steht der Bereich je Betriebsart wieder da
- [ ] **D-12** NXDN-Funkgerät oder -Relais (NXDN48 in 6,25 kHz oder NXDN96 in 12,5 kHz; nur wo eines in Reichweite ist): in der passenden Betriebsart erscheinen Quelle, Ziel und RAN, die Sprache ist verständlich, bei NXDN96 auch mit Vollraten-Vocoder (in der Liste „EFR“; noch nie mit einem echten Gerät gehört); ein verschlüsseltes Gespräch ist gekennzeichnet und stumm; in der anderen NXDN-Betriebsart und bei DMR erscheint kein Gespräch; ein NXDN-Steuerkanal zeigt nach wenigen Sekunden RAN, System und Standort
- [ ] **D-13** **(neu)** Digitale Sprache, Auto: DMR-Relais, dPMR446, M17, D-STAR, YSF und NXDN (was in Reichweite ist) werden je Sendung erkannt (oben „Auto · DMR“ usw.), Sprache von DMR/dPMR/NXDN/M17/D-STAR/YSF setzt ein, sobald die Betriebsart erkannt ist, und nicht vorher (kein Knacken oder Geräusch aus einem anderen Decoder, während Auto sucht); ein Relais mit wechselnden Betriebsarten wird jedes Mal neu erkannt; nur Rauschen: „Sucht die Betriebsart …“, nichts erkannt (analoges FM: D-15); feste Betriebsart über das Menü läuft wie vorher; „NXDN“ findet NXDN48 und NXDN96; nach dem Update ist eine gespeicherte Betriebsart noch gewählt, Programme der Aufnahme-Automatik laufen mit ihrer Betriebsart; Akku/Wärme mit Auto ähnlich wie mit einer festen Betriebsart
- [ ] **D-14** **(neu)** Auto bei einem TETRA-Hauptträger (Basisstation; im 70-cm-Band ein Amateurfunk-Relais): „TETRA · Amateurfunk-Band“ bzw. „TETRA-Netz“ nach wenigen Sekunden, kein Ton, solange niemand spricht, „Netzanzeige öffnen“ zeigt die Netzanzeige auf dieser Frequenz; Tetrapol und P25 (nur wo in Reichweite): ihr Name; nie eine Sprech-Betriebsart
- [ ] **D-15** **(neu)** Auto auf einem Kanal mit analogem FM (PMR446-Funkgerät oder FM-Relais, einmal mit CTCSS-Ton): etwa eine Sekunde nach dem Beginn der Sprache oben „Auto · FM (analog)“, die Sprache ist zu hören, der Ton steht daneben (z. B. „CTCSS 88,5 Hz“), auch mit ausgeschaltetem Bildschirm; nach dem Ende der Sendung wieder „Sucht die Betriebsart …“; ein DMR- oder anderes Digitalfunk-Relais auf demselben Kanal wird als seine Betriebsart erkannt und spielt nie als FM-Rauschen; fest gewählt „DMR“ bleibt FM stumm
- [ ] **D-16** **(neu)** P25-Funkgerät oder -Relais (nur wo eines in Reichweite ist), fest „P25“ und mit Auto: Sprechgruppe, Kennung und NAC stimmen, die Sprache ist verständlich, gleich laut wie bei DMR und ohne Aussetzer zwischen den 180-ms-Rahmen; mitten in einer Sendung einschalten: die Sprache kommt nach spätestens einer halben Sekunde; ein verschlüsseltes Gespräch ist gekennzeichnet und stumm; auf einem P25-Steuerkanal zeigt Auto weiter „P25 erkannt“
- [ ] **D-20** **(neu)** P25-Sprechkanal mit Phase 2 (TDMA; nur wo ein solches Netz in Reichweite ist, etwa in Nordamerika oder Australien), fest „P25“ und mit Auto: Die Karte „P25 Phase 2“ nennt nach spätestens einer Sekunde Gespräch WACN, System und NAC, dieselben wie die Netzanzeige P25 auf dem Steuerkanal; beide Zeitschlitze erscheinen als eigene Gespräche mit richtiger Sprechgruppe und Kennung, die Sprache ist verständlich; ein verschlüsseltes Gespräch ist gekennzeichnet und stumm; bei sehr schwachem Empfang steht „Signal erkannt, noch nicht lesbar“
- [ ] **D-17** **(neu)** Kurzwelle (V4 oder Direct Sampling), eine FreeDV-Runde einstellen (häufig um 14,236 MHz USB und 7,177 MHz LSB), Schalter „FreeDV“ ein: Betriebsart und SNR erscheinen, die Sprache ist zu hören und ohne Lücken; nach dem Durchgang wieder SSB-Rauschen; bei Sprache in SSB und auf leerem Kanal erscheint keine Betriebsart; Ton stockt auch auf dem Telefon nicht
- [ ] **D-18** **(neu)** wie D-17 mit einer Station in RADE (die meisten FreeDV-Runden senden heute RADE V1): „FreeDV RADE V1“ bzw. „V2“ erscheint, die Sprache klingt voll und ohne Lücken, auch wenn das Signal kaum zu hören ist; auf einem älteren Telefon eine Minute mit eingeschaltetem Schalter ohne Signal: der SSB-Ton stockt nicht, das Telefon wird nicht heiß
- [ ] **D-19** **(neu)** Zwei TETRA-Funkgeräte im Direktmodus (DMO), fest „TETRA“ und mit Auto: Rufer, Gruppe und Netz stimmen, die Sprache ist verständlich, gleich laut wie bei DMR und ohne Aussetzer; mitten in einer Sendung einschalten: die Sprache kommt nach spätestens einer Sekunde; mit eingeschalteter Rauschsperre keine Lücken zwischen den Bursts; ein Amateurfunk-Relais (70 cm, wo in Reichweite): Sprache eines Gesprächs mit Zeitschlitz; ein verschlüsseltes Gespräch ist gekennzeichnet und stumm

**DAB+**
- [ ] **G-13** Digital öffnen ohne Empfang: Übersicht nach Frequenz; VDL2 wählen und starten, nochmals auf „Digital“ tippen: VDL2 steht oben, „Stopp“ beendet den Empfang; in Analog dasselbe mit „VHF ▾“
- [ ] **G-29** Digital: oben Frequenz und Spektrum für jeden Decoder, darunter die Decoder-Reihe; Stern bei DAB+ → unten erscheint „DAB+“ zwischen Digital und Extras, ein vierter Stern meldet „Höchstens 3 Favoriten“; Stern an „Flugfunk“ in der Analog-Schnellwahl → unten „Flugfunk“, öffnet Analog auf 121,5 MHz AM; Griff unter dem Spektrum ziehen und antippen, nach Neustart gleiche Höhe; Symbole: Analog/Pro – Lesezeichen neben der Modulation speichert den Kanal (gefüllt = gespeichert), „Speicher“ mit Lesezeichen-Symbol; Stern nur noch für „unten anzeigen“; Digital → ADS-B mit zugeklapptem Spektrum: Stern rechts in der Leiste setzt ADS-B unten in die Navigation, ebenso DAB+; **(neu)** Tablet quer, Analog und Digital: Bänder und Decoder stehen rechts in einer Reihe (Bereich antippen zeigt alle); Griff zwischen Spektrum und rechter Spalte ziehen: das Spektrum wird breiter oder schmaler und bleibt es nach einem Neustart; Antippen stellt die Breite zurück
- [ ] **E-20** Entwicklermodus an: oben Abtastrate, Stick-Mitte, Tunerfilter und Pegel laufen mit; bei Gain „App“ steht der Wert der App, bei „Stick“ „Stick-AGC“
- [ ] **E-16** Einstellungen → Darstellung → „Auch kopfüber drehen (180°)“ an, Handy auf den Kopf drehen: Bild dreht mit; aus: dreht nicht kopfüber; Android-Drehsperre an: dreht gar nicht
- [ ] **(neu)** TETRA-, Tetrapol- und P25-Suche ohne Träger im Bereich: läuft immer wieder von vorn, bis „Stopp“ oder ein Träger gefunden ist
- [ ] **B-01** DAB+ Suchlauf: Sender werden gefunden, die Zahl zählt während des Suchlaufs hoch
- [ ] **B-02** DAB+-Sender: Ton, Radiotext, Slideshow
- [ ] **B-03** Favorit setzen, Suchfeld filtert
- [ ] **B-04** Gain „Automatisch“: unter dem Sender steht „Gain auto xx dB“; beim Start einer schon benutzten Funktion sofort der gespeicherte Wert (je Stick und Funktion, DAB+ je Kanal); nach einem Wechsel der Funktion oder des DAB+-Kanals (jeder Kanal wird neu eingemessen) springt er in höchstens vier Schritten und steht nach 1–3 s (über rtl_tcp nach wenigen Sekunden), danach ändert er sich nur noch selten; SNR nicht schlechter als mit festem Gain

**ADS-B**
- [ ] **F-01** ADS-B starten: Flugzeuge in der Liste
- [ ] **F-02** Karte mit Flugspur; ohne Internet Grundkarte
- [ ] **F-03** Hinweis „Flugzeugdetails online nachschlagen?“ → „Einschalten“; Flugzeug antippen, ▲: Foto und Route (mit Internet). Ausgeschaltet: kein Foto, keine Route. Flugzeug ohne adsbdb-Foto (z. B. HB-JCU): Foto von planespotters.net mit Fotograf, Antippen der Zeile öffnet die Fotoseite
- [ ] **F-04** Radar zeigt Entfernung und Richtung
- [ ] **F-06** ADS-B: oben SNR (ohne Flugzeuge 0 dB); Flugzeug-Details mit SNR
- [ ] **F-07** Karten → Offline-Straßenkarte laden, danach ohne Netz sichtbar
- [ ] **F-09** Gain „Automatisch“: Titelzeile zeigt „Gain auto xx dB“; nach 1–2 min mindestens so viele Nachrichten/s wie mit festem Gain
- [ ] **F-10** Karte verschieben, Knopf „Zum eigenen Standort“ (unter „Karten“): Karte springt auf den letzten bekannten Standort und nach einigen Sekunden auf den aktuellen, blauer Punkt mit Genauigkeitskreis, Zoom bleibt; beim ersten Mal Frage nach der Erlaubnis; während der Suche zeigt der Knopf „Standort wird bestimmt …“; Karte gleich nach dem Tipp verschieben: der Punkt rückt, die Karte nicht; Standort ausgeschaltet: Hinweis; Erlaubnis abgelehnt: Hinweis mit Weg zu den Berechtigungen; Android 9–11 ohne Netzwerk-Ortung (ohne Google-Dienste): kein aktueller Standort, nur der Hinweis; auch auf AIS, APRS, Sonden

**Digital → Sensoren**
- [ ] **I-01** 433 MHz Geräte erkennen: Funkthermometer erscheint
- [ ] **I-02** Band 868,3 MHz wählen und starten
- [ ] **I-03** Signalanalyse mit Funkfernbedienung: Pulse und Vorschlag
- [ ] **I-04** 433 MHz „Geräte erkennen“, Funkfernbedienung drücken: nach ≤10 s „n Funksignale empfangen, davon 0 …“ mit Knopf „Signalanalyse“

**Digital**
- [ ] **G-01** Pager auf DAPNET 439,9875 MHz: Funkrufe kommen an
- [ ] **G-30** Pager 147,325 MHz, „Mehrere Kanäle gleichzeitig“ ein: vier Kanäle mit Pegel; innerhalb weniger Minuten Nachrichten von mehr als einem Kanal (Kanal in der Nachricht); Akku/Temperatur im Entwicklermodus nach 10 min beobachten
- [ ] **G-02** Bekannte Kanäle: e*Message antippen stellt die Frequenz ein
- [ ] **G-03** SSTV-Aufnahme oder ISS-Aktion: Bild entsteht; erst mitten im Bild starten: „Teilbild“ erscheint, nach dem Ende liegt der empfangene Teil in der Galerie; Stopp mitten im Bild: der Teil ist gespeichert; 10 min Rauschen: kein Bild
- [ ] **G-21** Wetterfax DWD 7880 kHz (V4 oder Direct Sampling, Sendeplan beachten): Startton startet das Bild, Rand stimmt, Stoppton beendet es; Schräglage am Bild einstellen
- [ ] **G-22** RTTY DWD 10 100,8 kHz (V4 oder Direct Sampling): Text kommt, Polarität wird gefunden; nur Rauschen gibt keinen Text
- [ ] **G-23** RTTY: DWD-Knopf stellt Frequenz, 50 Baud und 450 Hz ein; Abstimmhilfe zeigt beide Töne, Antippen neben die Töne stimmt nach
- [ ] **G-04** Standort bestimmen: Überflüge werden berechnet
- [ ] **G-05** APT aus einer Aufnahme: eine WAV-Datei eines früheren NOAA-Überflugs öffnen → APT-Bild in der Galerie (die NOAA-Satelliten sind seit 2025 abgeschaltet; in der Überflugliste stehen sie als abgeschaltet)
- [ ] **G-06** Meteor-Überflug: LRPT-Bild
- [ ] **G-07** Knopf am Überflug: App startet selbst und stoppt danach
- [ ] **G-08** In Küstennähe: AIS-Schiffe auf der Karte
- [ ] **G-09** ACARS: Nachrichten kommen, Suche filtert
- [ ] **G-10** APRS 144,800 MHz: Stationen auf der Karte
- [ ] **G-31** APRS: Karte füllt fast den Bildschirm, mit einem Finger verschieben und mit zwei zoomen; Blatt unten mit dem Pfeil auf- und zuklappen; Station antippen → Details im Blatt
- [ ] **G-19** APRS mit 9600 Bd (432,500 MHz oder ein Satellit mit 9600-Bd-Bake): Pakete erscheinen unter „Pakete“; zurück auf 1200 Bd kommen die Stationen auf 144,800 MHz wie vorher; „10,1493 (APRS 30 m)“ (Stick mit Kurzwelle, Antenne dafür): Geschwindigkeit springt auf 300 Bd, unter „Pakete“ erscheinen Rahmen; ein Sender mit FX.25 oder IL2P (zum Beispiel Dire Wolf mit `FX25TX 1` oder `IL2PTX 1`): sein Paket erscheint einmal, mit „FX.25“ oder „IL2P“ in der Zeile
- [ ] **G-11** Radiosonde zur Startzeit: Position und Höhe
- [ ] **G-12** VDL2 136,975 MHz: Nachrichten
- [ ] **G-15** Radiosonde eines anderen Typs (DFM, M10, M20), falls in Reichweite: Typ steht in der Liste, Position erscheint; DFM zeigt nach einigen Sekunden die Seriennummer
- [ ] **G-14** Radiosonde zur Startzeit, „Suchen“: bleibt auf der Frequenz der Sonde stehen, Position erscheint, auch wenn „AFC“ eine Ablage von einigen kHz zeigt; ohne Sonde läuft die Suche weiter
- [ ] **G-16** FT8 auf 20 m (14 074 kHz, V4 oder V3 mit Direct Sampling, Drahtantenne): Uhr und Balken laufen, nach jedem Zeitschlitz kommen Meldungen; „Mithören“ macht die Töne hörbar; WSPR auf 20 m (14 095,6 kHz) oder 40 m (7 038,6 kHz): der Balken läuft über zwei Minuten, zur geraden Minute kommen Rufzeichen, Locator und Leistung in dBm; mit https://www.wsprnet.org vergleichen; JS8 auf 40 m (7 078 kHz) oder 20 m (14 078 kHz), abends oder am Wochenende: CQ-Rufe und „HEARTBEAT“ erscheinen, längere Nachrichten wachsen mit jedem Zeitschlitz („läuft noch“), „Stationen“ zeigt die Absender; wenn möglich mit JS8Call am PC vergleichen
- [ ] **G-17** FT8: Band 40 m antippen stellt 7 074 kHz ein, FT4 wechselt auf 7 047,5 kHz; ohne KW-fähigen Stick steht der Hinweis da
- [ ] **G-18** FT8 → Stationen: Rufzeichen mit Locator, Entfernung und Richtung; Pause hält die Liste an
- [ ] **G-25** TETRA (Band 390–395 oder 420–430 MHz, „Suchen“): Zelle wird gefunden, Netz und Land plausibel (z. B. 262 = Deutschland), Hauptträger gleich der eingestellten Frequenz, Ablage unter 1 kHz; auf leerer Frequenz kein Eintrag. Stationsprüfung (eigene Station oder eine in Reichweite, Verstärkung fest): Karte „Träger“ zeigt auf dem Hauptträger „Hauptträger“, Bursts nahe 100 %, SYNC an ihrer Stelle nahe 100 %, CRC-Fehler nahe 0; EVM bei starkem Signal unter etwa 10 %, mit abgeschraubter oder abgeschirmter Antenne steigt sie und der Pegel fällt; die Kurven laufen alle 2 s weiter. Auf einem Zweitträger derselben Zelle (falls es einen gibt, ±25-kHz-Schritte): „Zweitträger“, „Einstellen“ führt zum Hauptträger. In der Liste stehen beide Träger unter einer Zelle; ein Zweitträger allein zeigt den Hauptträger als „angekündigt, nicht empfangen“. Uplink-Frequenz und Duplexabstand passen zum Netz (Behördenfunk: 10 MHz darunter); Verschlüsselung mit Klasse wie vom Betreiber angegeben
- [ ] **G-26** Tetrapol (nur wo ein Tetrapol-Netz in Reichweite ist; Bereich eingeben oder „±1 MHz“, „Suchen“): Zelle wird gefunden, Land, Netz und Zelle bleiben bei jeder Systeminformation gleich, Ablage unter 1 kHz; auf leerer Frequenz und auf TETRA-, DMR- oder Analogträgern kein Eintrag
- [ ] **G-27** P25 (nur wo ein P25-Netz in Reichweite ist; Bereich eingeben, „Suchen“): Steuerkanal wird gefunden, NAC, WACN, System, RFSS und Station bleiben gleich, Kanalplan ergibt die eingestellte Frequenz als Steuerkanal; Sprachträger zeigen nur NAC und „Sprache“; auf leerer Frequenz kein Eintrag
- [ ] **G-32** MPT1327 (nur wo ein MPT1327-Netz in Reichweite ist; Frequenz des Steuerkanals eingeben): „Steuerkanal eingerastet“, Systemkennung bleibt gleich, gute Codewörter steigen gleichmäßig (etwa 18 je Sekunde), kaum fehlerhafte; auf leerer Frequenz, DMR- oder Analogträgern keine guten Codewörter
- [ ] **G-33** HDLC 4800 (nur wo ein solches Datennetz in Reichweite ist; Frequenz eingeben): „HDLC-4800-Daten (NRZI, X.25-FCS)“, Rahmen steigen gleichmäßig, bei einem Sender mit festem Takt ein Zeitraster (z. B. 60,0 ms), Längen und SNR plausibel; auf leerer Frequenz, Analog-, DMR- oder Pagerträgern keine Rahmen
- [ ] **G-34** Wireless M-Bus (nur wo Funk-Zähler in Reichweite sind, z. B. in einem Wohnhaus): nach einigen Minuten „Wireless M-Bus erkannt“, Telegramme mit gültiger CRC steigen, Modus T1 und/oder C1, CRC gültig meist über 80 %, SNR plausibel; keine Zählernummer, kein Hersteller und kein Zählerstand irgendwo in der App, im Protokoll oder in der Linux-Ausgabe; Extras → Aufnahmen bietet während Wireless M-Bus kein Rohsignal an, nur den Hinweis; ohne Antenne oder auf 433 MHz-Sensoren keine Telegramme
- [ ] **G-35** Iridium (Antenne mit Sicht zum Himmel, am besten draussen; einige Minuten laufen lassen): „Iridium erkannt“, Bursts im 90-ms-Rahmen meist über 80 %, wenige Kanäle (die Zahl ist mit mehr als zwei Satelliten in Sicht nur ungefähr), Kanalraster mit einer oder zwei Ablagen (je Satellit sein Doppler), die sich über Minuten langsam ändern; der Anteil im Kanalraster ist nur ein Hinweis und fällt mit drei oder mehr Satelliten, letzter Burst etwa 8 oder 20 ms lang und rund 30 kHz breit; ohne Antenne, mit Antenne auf eine Wand gerichtet oder bei leerem Himmel keine Erkennung
- [ ] **G-45** Sat-Telemetrie (draussen, Antenne für 2 m): Überflug von FUNcube-1 (145,935 MHz) oder JY1SAT (145,840 MHz) abwarten, Digital → Sat-Telemetrie → Satellit antippen → „Empfang starten“: Status zeigt „Signal“, alle fünf Sekunden kommt ein Paket, bei FUNcube-1 mit Akkuspannung um 8 V; mit einer Antenne für 70 cm TEVEL2 (436,400 MHz, 9600 Bd)
- [ ] **G-36** Satelliten (draussen, Antenne für 2 m): „Satelliten wählen“ zeigt die Liste, Suche „ISS“ findet sie; ISS-Überflug → „APRS-Digipeater“ → „Jetzt empfangen“: APRS öffnet auf 145,825 MHz, darüber „ISS · Doppler … kHz nachgeführt“, die Zahl läuft von etwa +3 über 0 nach −3 kHz; Pakete erscheinen; Decoder auf 9600 Bd umstellen → bleibt beim nächsten Öffnen; „Planen“ → Programm im Auto-Recorder; Doppler-Schalter aus → keine Nachführung; ein Satellit mit „Telegrafie-Bake“ (Antenne für 70 cm oder 2 m) → „Jetzt empfangen“: Radio in CW, Pfeifton bleibt während des Überflugs in der Tonhöhe, der Morse-Decoder schreibt das Rufzeichen mit
- [ ] **G-37** **(neu)** DECT-Belegung, nur mit rad1o oder HackRF One (Antenne für 1,9 GHz, nicht die 2,5-GHz-Leiterplattenantenne des rad1o; ein DECT-Telefon mit Basis in der Nähe): ohne HackRF steht nur der Hinweis da, mit ihm „Empfang starten“; der Träger der Basis zeigt etwa 1 Slot je Rahmen (ihre Bake), während eines Gesprächs der benutzte Träger 2 (Hin- und Rückrichtung); Pegel steigt, wenn das Telefon näher kommt; leere Träger 0 Slots und 0 %; „Belegte Slots je Rahmen“ und der Verlauf bewegen sich mit dem Gespräch; Aufnahmen → Rohsignal ist gesperrt, solange DECT läuft; im Protokoll keine Überläufe bei 6,912 MS/s (sonst: zu langsames Handy)
- [ ] **G-38** **(neu)** Spektrumsuche TETRA und P25 (Stick per USB, dann dasselbe über rtl_tcp): „Suche: Spektrum“, TETRA ein Band wählen bzw. P25 einen Bereich eingeben, „Suchen“: oben „Fenster … von …“, dann „prüfe …“; nach dem Durchgang „Gefundene Träger“ mit jedem Träger der Betriebsart einmal, auch Träger, die neben den 25-kHz-Schritten liegen (TETRA mit Kanalversatz ±6,25 oder +12,5 kHz), Frequenz im 6,25-kHz-Raster bzw. im gewählten Raster, Ablage unter 1 kHz; TETRA-Zellen mit Netz, Farbcode, Ortsbereich und Haupt-/Zweitträger wie auf der Karte „Zelle“; P25-Steuerkanäle mit NAC, System und Station wie auf der Karte; Träger ohne Steuerkanal nur als „kein Steuerkanal“ bzw. „keine Kennung gelesen“; Tetrapol-, DMR- und Analogträger bei TETRA gar nicht, bei P25 als „kein P25-Rahmen erkannt“; danach steht der Empfang auf einem Hauptträger bzw. Steuerkanal, ohne einen solchen wieder auf der Frequenz von vorher. Zeit für ein leeres Band notieren (USB etwa 1 s je MHz, rtl_tcp mehr) und gegen „Schrittweise“ vergleichen; „Stopp“ während „prüfe …“: bleibt auf diesem Träger, Frequenz wie in der Liste; Wechsel in eine andere Funktion während der Suche: kein Umstimmen danach; im „Fokus“ nimmt die Suche das ganze Band und kehrt danach in den Fokus zurück
- [ ] **G-39** Kanalsuche „Frei“ (Digital → DMR, „Eigener Bereich“, Raster „Frei“; dieselben Bereiche einmal mit 12,5 kHz zum Vergleich): über einen Bereich mit bekannten DMR-Relais oder -Funkgeräten findet „Frei“ jedes, das die Rastersuche findet, und eines neben dem Raster dazu; die Trefferliste zeigt die Frequenz bis auf etwa 100 Hz (mit der Ablage des Decoders); die angezeigte Dauer passt ungefähr zum Durchlauf ohne Funde (Stick und rtl_tcp: die Einschwingzeit je Fenster ist geschätzt); Linien des Sticks halten die Suche nicht bei jedem Durchlauf an (nach zwei gescheiterten Prüfungen übersprungen); dPMR auf PMR446 mit „Frei“; ein zu grosser Bereich nennt die 35 s
- [ ] **G-40** **(neu)** PSK31 (V4 oder Direct Sampling, Kurzwellenantenne; tagsüber 20 m): „20 m“ antippen, „Empfangen“; im Band der Abstimmhilfe eine schmale Spitze antippen: die Linien werden grün und lesbarer Text erscheint; ±10 Hz verschiebt nur wenig, der Text läuft weiter; ohne Signal erscheint kein Text; mit „Fokus“ dasselbe
- [ ] **G-43** **(neu)** Olivia (V4 oder Direct Sampling, Kurzwellenantenne): „20 m“ antippen (14 072,9 kHz, 8/250), „Empfangen“; bei einem Signal seine Mitte antippen und die Breite wählen: die Linien werden grün, nach einigen Sekunden kommt Text; ohne Signal erscheint kein Text. Ersatzweise eine Aufnahme oder fldigi am Lautsprecher eines Senders
- [ ] **G-44** **(neu)** Hellschreiber (V4 oder Direct Sampling, Kurzwellenantenne): „20 m“ antippen (14 063 kHz), „Empfangen“; ohne Signal bleibt der Streifen leer, mit ausgeschalteter Rauschsperre läuft graues Rauschen; bei einem Signal die Spitze antippen: lesbare Schrift, zweimal übereinander; „Teilen“ gibt ein Bild. Ersatzweise fldigi am Lautsprecher eines Senders
- [ ] **G-47** **(neu)** MFSK (V4 oder Direct Sampling, Kurzwellenantenne): zur Sendezeit von „Shortwave Radiogram“ (Plan auf swradiogram.net, für Europa meist 15 770 kHz) die Frequenz antippen, „Empfangen“: während der Ansage kommt kein Text, danach werden die Linien grün, die Art wird genannt und Text läuft; Bilder bauen sich Zeile für Zeile auf und stehen danach unter „Empfangene Bilder“, gerade und in richtigen Farben; „Stopp“ mitten im Bild behält den Anfang. Ersatzweise fldigi am Mikrofon eines Senders (MFSK32, Bild mit „Send Clr“)
- [ ] **G-49** **(neu)** MT63 (V4 oder Direct Sampling, Kurzwellenantenne): „20 m“ antippen, „Empfangen“; bei einem Signal (gleichmäßig rauschendes, scharf begrenztes Band) seine Mitte antippen und die Breite wählen: die Linien werden grün, nach einigen Sekunden kommt Text, sonst „Verschachtelung“ umstellen; ohne Signal erscheint kein Text; das Handy bleibt auch bei 2000 Hz flüssig und wird nicht heiß. Ersatzweise eine Aufnahme oder fldigi am Lautsprecher eines Senders
- [ ] **G-41** **(neu)** NAVTEX 518 kHz (V4 oder Direct Sampling, lange Drahtantenne oder Aktivantenne; am besten abends, 1 bis 4 Stunden laufen lassen): während eine Station sendet, steht „Gleichlauf“ und Text läuft; nach dem Ende erscheint die Nachricht als Karte mit Art, Kennung (z. B. SE12) und Station; die Wiederholung nach 4 Stunden ergibt keine zweite Karte; in Sendepausen erscheint kein Text
- [ ] **G-42** LoRa (868-MHz-Antenne am Fenster oder im Freien, 10 bis 30 Minuten; am besten mit einem Meshtastic- oder MeshCore-Gerät in der Nähe): „868 MHz (Europa)“, „Empfang starten“: Pakete erscheinen, oben zählt jedes Netz für sich; Text auf dem öffentlichen Kanal ist lesbar; „Geräte“ und „Karte“ zeigen Namen und Positionen; die Karte verdeckt beim Schieben und Zoomen keine Knöpfe und lässt sich mit dem Knopf neben dem Standort-Knopf vergrößern; einen eigenen Kanal per Link eintragen, eine Nachricht darauf erscheint; ohne Sender in der Nähe erscheint nichts; das Handy bleibt bedienbar und wird nicht heiß
- [ ] **G-48** **(neu)** DominoEX und Thor (V4 oder Direct Sampling, Kurzwellenantenne): „20 m“ antippen, „Empfangen“; bei einem Signal seine Mitte antippen, Art und Tempo wählen: die Linien werden grün, Text kommt (Thor nach einigen Sekunden), darunter „Nebentext der Station“, wenn sie einen sendet; ohne Signal erscheint kein Text. Ersatzweise eine Aufnahme oder fldigi am Lautsprecher eines Senders
- [ ] **G-50** **(neu)** Q65 (Digital → FT8 → „Q65“): „30 s“ und „A“ wählen, „6 m“ antippen (50 275 kHz), am besten morgens oder am Wochenende mit einer 6-m-Antenne; nach jedem Zeitschlitz läuft der Balken neu an, Meldungen erscheinen mit −10 bis −25 dB; nach zwei bis vier Durchgängen kommen auch schwächere mit „2× gemittelt“. Bei „15 s“ fehlen die Submodi D und E, bei „30 s“ E. Ersatzweise WSJT-X am PC (Q65, gleiche Einstellung) über den Lautsprecher eines Senders oder einen Signalgenerator
- [ ] **G-51** MSK144 auf 2 m (144,360 MHz, Richtantenne, am besten früh am Morgen oder bei einem Meteorstrom; auf https://www.pskreporter.info nach MSK144 sehen, wann gesendet wird): der Balken läuft über 15 s, nach einem hörbaren Ping steht die Meldung sofort da, mit Sekunde und SNR; mit WSJT-X am selben Signal vergleichen; ohne Signal bleibt die Liste leer
- [ ] **G-52** **(neu)** FST4W auf 630 m (474,2 kHz) oder 160 m (1836,8 kHz), abends und nachts, V4 oder Direct Sampling, lange Drahtantenne: „FST4W“ und „2 min“ antippen, der Balken zählt den Schlitz herunter, danach Baken mit Rufzeichen, Locator und Leistung in dBm; mit den Meldungen auf https://www.wsprnet.org (Mode FST4W) vergleichen. Dasselbe mit 5, 15 und 30 min: Es kommt etwas an, obwohl der Stick frei läuft? Dabei den Speicher und die Rechenzeit im Protokoll ansehen (erster Zeitschlitz „dekodiert in … ms“). FST4 mit 60 s auf 160 m (1839 kHz). Ohne Gegenstation: WSJT-X am PC sendet FST4W-120 über einen Messsender oder kurz und leise in eine Kunstantenne
- [ ] **G-53** **(neu)** Analog-TV: mit HackRF One oder rad1o ein FM-Fernsehsender auf 23, 13 oder 6 cm (ATV-Relais, eigene Station oder ein FPV-Kamerasender): Frequenz eingeben, „Empfang starten“: Bild steht still, Farben stimmen, Ton zu hören, „625 Zeilen · PAL“; Bild antippen → Vollbild; „Bild speichern“ → Teilen und Löschen gehen; im Protokoll keine Überläufe bei 16 MS/s (sonst: zu langsames Handy oder USB), das Handy bleibt bedienbar; ohne Signal bleibt das Bild schwarz; AM mit einem Modulator (Videorekorder, Spielkonsole) auf dem Bildträger; mit einem RTL-Stick erscheint der Hinweis zu FM, AM zeigt ein graues Bild ohne Ton
- [ ] **G-54** **(neu)** DVB-T: mit HackRF One oder rad1o und Antenne einen DVB-T-Sender wählen (8 MHz, UHF-Kanal; wo keiner mehr sendet, ein DVB-T-Modulator mit Dämpfungsglied): „Empfang starten“ → nach wenigen Sekunden Modulation, SNR und Programme, Bild und Ton laufen ruckelfrei; „zu langsam“ erscheint nicht; anderes Programm wählen, Bild antippen → Vollbild; mit RTL-Stick steht bei 8 MHz der Hinweis auf den HackRF und der Start bewirkt nichts; eine schmale Amateurfunk-Aussendung (2 MHz oder 333 kHz) mit dem RTL-Stick
- [ ] **G-55** **(neu)** DVB-S/S2: Bake von QO-100 (10491,5 MHz, 1500 kS/s, DVB-S2 QPSK 4/5) über Schüssel und LNB, LNB-Oszillator 9750 MHz, Einspeiseweiche nötig, falls der Stick den LNB nicht speist; mit RTL-Stick und mit HackRF: „Empfang starten“ → nach wenigen Sekunden Norm, Coderate, MER und Programmname, Bild läuft ruckelfrei und lippensynchron; Bild antippen → Vollbild; Symbolrate „Automatisch“ findet auch schmale Signale (333, 500 kS/s) im Suchbereich; ein Relais auf 23 oder 13 cm mit „ohne“ LNB; ein HackRF mit 4 MS/s: „zu langsam“ erscheint nicht; bei einem MPEG-2-Signal kommt das Bild aus dem eingebauten Decoder
- [ ] **G-56** **(neu)** DVB-T2: mit HackRF One oder rad1o und Antenne einen DVB-T2-Kanal wählen (8 MHz, UHF-Kanal): „Empfang starten“ → nach wenigen Sekunden Modulation, SNR und Programme, ein unverschlüsseltes Programm läuft ruckelfrei mit Ton (H.265); erscheint „zu langsam“ bei einem 32K-Kanal, Handy, Modulation und Datenrate notieren, auch ob es heiß wird; bei mehreren Datenströmen einen anderen wählen: die Programme wechseln; Bild antippen → Vollbild; mit RTL-Stick steht bei 8 MHz der Hinweis auf den HackRF und der Start bewirkt nichts; T2-Lite mit 1,7 MHz (Amateurfunk oder Modulator) mit dem RTL-Stick
- [ ] **G-22/G-23** RTTY nach dem Umbau für PSK31 und NAVTEX noch einmal: DWD 10 100,8 kHz, Text kommt wie vorher, Antippen der Abstimmhilfe stimmt nach
- [ ] **G-28** Spektrum in den Digitalfunktionen: Pager, DMR, TETRA, Tetrapol und P25 starten, im Spektrum neben den Träger tippen: Frequenzfeld springt dorthin (TETRA in 25-kHz-Schritten ab der eingestellten Frequenz, Tetrapol/P25 im gewählten Kanalraster), Wasserfall läuft weiter; mit dem Finger ziehen: Frequenz wandert in Rasterschritten, nach dem Loslassen gleitet die Ansicht zurück auf den Träger; während einer TETRA-Suche tippen beendet die Suche; DMR-Kanalsuche: Tippen und Ziehen tun nichts; mit zwei Fingern auseinanderziehen (Pager, DMR, TETRA, ein Decoder ohne eigene Frequenzwahl wie AIS): das Spektrum zeigt weniger Band um den Kanal, die Frequenz bleibt, danach Tippen und Ziehen wie vorher; zusammenschieben: wieder das ganze Band; im „Fokus“ (Pager, DMR) tun zwei Finger nichts
- [ ] **G-24** DCF77 (V4 oder V3 mit Direct Sampling, lange Drahtantenne): Träger gefunden, Sekundentakt rastet ein, nach 2–3 min bestätigte Uhrzeit wie die Handy-Uhr (±1 s); ohne Antenne keine Uhrzeit

**Einstellungen**
- [ ] **E-01** Gain von Automatisch auf einen festen Wert: Pegel ändert sich
- [ ] **E-02** ppm ändern: Sender rückt; zweiter Stick hat eigenen Wert
- [ ] **E-03** UKW mit RDS hören: unter „Automatisch kalibrieren“ steht die letzte Messung
- [ ] **E-04** Stereo aus: MONO
- [ ] **E-05** Bias-T an mit aktivem Verstärker: Empfang besser
- [ ] **E-06** V3 mit Direct Sampling: Kurzwelle hörbar
- [ ] **A-12** Themes: Einstellungen → Darstellung, jedes Theme hell und dunkel antippen: sofort umgestellt, Statusleiste lesbar, Wasserfall/Spektrum/Radar/Karte lesbar, nach Neustart gleiches Theme; „System“ folgt dem Dunkelmodus des Handys
- [ ] **A-16** **(neu)** TalkBack an, Radio: die Frequenzanzeige wird als ein Knopf mit der Frequenz vorgelesen, Doppeltipp öffnet das Tastenfeld; TalkBack-Menü → Aktionen → „100 kHz höher“: Frequenz springt, die neue wird genannt. Spektrum antippen: „Spektrum und Wasserfall, … bis …“, Aktionen → „Nächstes Signal höher“: die Frequenz springt auf den nächsten Sender. ADS-B mit Radar: „Radar: Flugzeuge mit Position: …“. RTTY mit einem Signal: das Tonspektrum nennt das stärkste Signal, Aktionen → „Stärkstes Signal in die Mitte holen“ stimmt darauf ab. Satelliten → ein Überflug: die Bahn nennt Auf- und Untergang. DECT: die Balken nennen die belegten Kanäle, eine Kanalzeile wird als ein Satz gelesen. TETRA: die Kurven unter den Werten werden übersprungen
- [ ] **A-18** **(neu)** Radio: lange auf „MHz“ der Frequenzanzeige drücken, in einer anderen App (Notizen) einfügen: „145.500 MHz“ o. ä.; ab Android 13 zeigt das System die Kopie an, darunter eine kurze Meldung. Auf einer Ziffer ruhen und dann wischen: stimmt ab, kopiert nichts. Text „Freq: 446.00625 MHz“ in einer anderen App kopieren, im Tastenfeld das Einfügen-Symbol: 446,00625 erscheint, „Abstimmen“ stimmt ab; das Kopier-Symbol daneben kopiert die Frequenz. Scanner → Bereich: „von MHz“ ganz markieren → Einfügen von „1 090,000 MHz“: 1090
- [ ] **A-19** **(neu)** Widgets: Startbildschirm lange drücken → Widgets → Pocket Spectra: alle sechs lassen sich ablegen und größer ziehen (mehr Höhe zeigt mehr Zeilen); **(neu)** Favoriten bei geschlossener App: Tipp auf einen Sender startet ihn, er wird farbig, zweiter Tipp stoppt; Flugzeuge ▶ zeigt Flugnummer, Höhe, Entfernung; Sensoren ▶ zeigt Werte, sie bleiben nach ■ und nach dem Wegwischen der App stehen; Auto-Recorder ▶ startet ein Programm, ■ beendet es; Radio-Widget bei geschlossener App (Stick angesteckt und erlaubt) ▶: Ton kommt, Benachrichtigung da, Knöpfe zurück/weiter wechseln den Sender, ■ stoppt; ohne Stick ▶: „Kein Stick“; nach DAB+ startet ▶ das letzte Programm; Überflug-Widget zeigt dieselben Zeiten wie die Satelliten-Seite, Tippen öffnet sie, die Zeile des Auto-Recorders öffnet Extras; Systemthema hell/dunkel; nach einem Neustart des Handys stimmen beide
- [ ] **E-08** Karten → Kachelserver: eigene Adresse eintragen, Karte neu öffnen: Kacheln kommen von dort; Feld leeren: wieder OpenStreetMap
- [ ] **E-09** Störlinien automatisch (Schalter an): Stick am Handy, Bereich um 144,000 MHz (5 × 28,8 MHz), auch mit eingestellter ppm-Korrektur: nach etwa 10 s Quarz-Oberwelle erkannt, falls der Stick eine zeigt; sie bleibt im Wasserfall sichtbar und im Kanal hörbar (wird nur gemeldet), im Spektrum leeres Dreieck mit gestrichelter Linie, in den Einstellungen unter dem Schalter gezählt; der Scanner hält auf ihr nicht an; TETRA-Band, Flugfunk und 403 MHz je fünf Minuten: keine Linie erkannt; DAB+ mit Ladegerät: Linien außerhalb des Ensembles „entfernt“, Empfang mindestens so gut wie mit Schalter aus
- [ ] **E-10** Störsignal von Hand: im Radio (AM oder SSB) einen Pfeifton im Kanal suchen (z. B. Ladegerät neben dem Stick), auf den Sender einstellen (in SSB so, dass der Pfeifton im Durchlass liegt), „Störung“ über dem Spektrum: Meldung mit der Frequenz des Pfeiftons (nicht der des Trägers) und Breite, Linie in den Einstellungen unter Störungen gelistet; ein Pfeifton, der mindestens etwa 2 kHz neben dem Träger liegt oder höchstens etwa 12 dB schwächer ist, ist nach etwa einer Sekunde weg, der Sender bleibt gleich laut, Linie im Wasserfall ausgeblendet, im Spektrum gefülltes Dreieck darüber, im Radio „FILTER 1“; ein schwächerer Pfeifton näher am Träger darf bleiben, dann aber ohne FILTER-Anzeige, im Wasserfall sichtbar und im Spektrum mit leerer Raute statt gefülltem Dreieck (nicht als entfernt gemeldet); auf einem UKW-Sender: „Zu breit“; auf einem AM-Sender ohne Pfeifton, auch 2–4 kHz daneben eingestellt, und auf einem NFM-Träger ohne Modulation: „Träger des Senders“, nichts markiert; einen lauten Pfeifton allein im AM-Kanal: in AM „Träger des Senders“, in CW genau darauf eingestellt markiert und entfernt, zurück in AM bleibt er hörbar (gilt dort als Träger); eine früher (anders eingestellt) markierte Linie, die auf dem Träger des jetzt eingestellten Senders liegt, auch wenn 2–4 kHz daneben eingestellt ist: Sender bleibt gleich laut, kein „FILTER“, leere Raute über dem Träger, Scanner hält auf dem Sender; Löschen wirkt (Pfeifton wieder da); nach Neustart weiter gelistet und entfernt; automatische Erkennung dabei aus: markierte Linie wirkt trotzdem, „FILTER 1“ steht da, und Markieren wie „Rückgängig“ lassen den Schalter aus
- [ ] **E-11** Gain „Automatisch“, „Gain-Regelung“ steht anfangs auf „App“: unter dem Schalter „Regelt die App selbst: xx dB, Profil …“. Auf „Stick“: „Jetzt regelt der Stick selbst (Tuner-AGC)“, bei DAB+ „Gain auto (Stick)“; Empfang mindestens so gut wie mit festem Gain. Im Fehlerbericht beim Wechsel „Gain auto: Stick (Tuner-AGC) für …“, zurück eine Zeile „Gain auto …: … (App)“. UKW (WFM) mit „Automatisch“/App: Profil „UKW“, Wert um 20–25 dB, RDS mindestens so gut wie vorher; NFM/AM: Profil „Analog“
- [ ] **E-12** Tunerfilter (Stick mit R820T/R828D, z. B. V3/V4): Radio NFM auf 145 MHz: unter „Tunerfilter eng stellen“ „Jetzt 0,90 MHz breit, eng …“, im Spektrum gestrichelte Linien an den Kanten, außerhalb davon das Band gedämpft; Bildschirm aus und an, Zoom und Ziehen ändern nichts (kein Knacken, keine Lücke im Wasserfall); in 12,5-kHz-Schritten durchs Band: höchstens ein kurzer Knacks, wenn das Filter einmal breiter wird (dann 1,55 MHz), danach keiner bis zum nächsten Umstimmen des Sticks; UKW in 100-kHz-Schritten ebenso; TETRA-, Tetrapol- und P25-Suche: während der Suche 1,95 MHz, danach wieder eng; Schalter aus: 1,95 MHz, ganzes Band gleichmäßig; je ein Sender knapp innerhalb jeder Filterkante (z. B. nach Einstellen so, dass er 30–50 kHz vor der Kante liegt): gleich laut wie mit Schalter aus (Kanten nicht steiler als angenommen); ohne Antenne (nur Rauschen) beide Seiten des Rauschbodens innerhalb der Linien gleich hoch (Durchlass mittig); UKW-Stereo und RDS wie mit Schalter aus; ACARS mit 0,55 MHz mindestens so gut wie mit Schalter aus; DAB+ und ADS-B: automatisch; Scanner, Sondensuche, Kanalsuche: vom Start an 1,95 MHz, Scanner hält wie vorher, danach wieder eng; Rohsignal-Aufnahme: ganze Breite in der Datei; Gain „Automatisch“ findet nach einem Funktionswechsel wieder einen ruhigen Wert; ein starker Sender 1 MHz neben dem gehörten übersteuert weniger als mit Schalter aus; V4 auf Kurzwelle (Aufwärtsmischung, z. B. 7 MHz AM): hörbar, gleiche Breite angezeigt; Direct Sampling, rtl_tcp und ein Stick mit E4000/FC0012: der Text sagt, dass nichts eingestellt wird
- [ ] **E-13** Fokus (Stick mit R820T/R828D): Radio NFM 145,500 MHz, Knopf „Spektrum“ → „Fokus“: Spektrum zeigt nur noch den Kanal, Einstellungen → Tunerfilter zeigt eine enge Breite (0,35 MHz), Ton läuft ohne Aussetzer weiter; auf WFM umstellen: Ton bleibt, Filter eng; zurück auf „Spektrum“: ganzes Band, Zoom wieder bedienbar; Pager und DMR ebenso; TETRA, Tetrapol oder P25 auf einem Träger im Fokus: Zelle wird weiter angezeigt, „Suchen“ läuft über das ganze Band und bleibt danach auf dem gefundenen Träger im Fokus (Zelle bleibt stehen); Pager mit „Mehrere Kanäle gleichzeitig“ und weiteren Kanälen: kein Knopf „Fokus“, ganzes Band; MPT1327, HDLC 4800, VDL2, APRS (1200 und 9600 Bd), Sonden, SSTV, Fax, RTTY und FT8 im Fokus: Knopf da, dekodieren so wie mit „Spektrum“; Sondensuche im Fokus über das ganze Band, danach wieder Fokus; Akku und Wärme des Sticks im Fokus gegen „Spektrum“ vergleichen (bisher nicht gemessen)
- [ ] **E-14** Werksabgleich: Antenne ab, 50-Ω-Abschluss auf (SMA, z. B. V3/V4), Einstellungen → Störungen → „Werksabgleich starten“, Rückfrage bestätigen: Fortschritt läuft in etwa 5 min durch, „Abbrechen“ hält ihn an (nichts gespeichert), ein Radio-Start mittendrin beendet ihn; danach „Abgleich vom …: n feste, m mitlaufende“, die Liste zeigt u. a. Oberwellen von 28,8 MHz, kein Hinweis auf eine Antenne; dasselbe mit Antenne: Hinweis „Antenne angeschlossen?“; Antenne wieder dran, Radio auf eine Frequenz mit gelisteter Linie (z. B. 144,000 MHz in USB): Linie im Spektrum gefüllt markiert und nicht mehr hörbar, ein Sender genau dort (z. B. Signalgenerator 20 dB stärker) bleibt voll hörbar; NFM 145,500 MHz mit einer gelisteten Linie 300–600 kHz daneben: Stick-Mitte liegt auf der anderen Seite (Linie außerhalb der gestrichelten Filterkanten); Schalter „Werksabgleich verwenden“ aus: Linie wieder hörbar, Mitte wie ohne Abgleich; anderer Stick: kein Abgleich angezeigt; „Abgleich löschen“ wirkt; nach Neustart weiter gespeichert
- [ ] **E-15** **(neu)** Umstimm-Prüfung: Radio auf einen Dauerträger von außen (z. B. Bake, Relais in Ruhe mit Träger, Signalgenerator), „Störung“ → „Träger des Senders“ → „Umstimmen und prüfen“: Spektrum springt kurz zur Seite, Ton kurz stumm, Ergebnis „Bleibt bei … MHz“, danach gleiche Frequenz, gleicher Ton, Stick-Mitte wie vorher; eine Linie des Sticks selbst (z. B. eine Linie, die nur in einem Abstand zur Mitte auftritt, oder der Spiegel eines starken Senders) markieren und prüfen: „Wandert mit der Mitte“ oder „weg, zurück wieder da“; ein Pager-Kanal mit Sendungen: „Kommt und geht“; über rtl_tcp dauert die Prüfung höchstens wenige Sekunden; im Pager oder bei schmalem Eingang (Fokus, 240 kS/s) kein Knopf


**Extras**
- [ ] **X-01** Bandplan-Eintrag antippen: Radio stellt das Band ein
- [ ] **X-02** Antennenrechner 145 MHz: Werte plausibel (Dipol ca. 98 cm)
- [ ] **X-03** Rohsignal aufnehmen, teilen, löschen
- [ ] **X-04** Rohsignal abspielen: passende Funktion startet ohne Stick
- [ ] **X-05** Extras → Schnellwahl: „Aktuelle Einstellung“ speichern, erscheint in Analog und Pro; Stern → unten eigener Bereich, öffnet Analog mit Frequenz und Modulation; umbenennen, Favorit bleibt; löschen, Favorit weg; Digital → Pager: „+ Schnellwahl“ speichert die Frequenz, Chip erscheint und stellt nach Frequenzwechsel wieder zurück; Eintrag mit „Für: Pager“ steht nicht in Analog/Pro
- [ ] **X-06** Extras → Auto-Recorder: „Neues Programm“ mit ADS-B 2 min und Pager 2 min, Start von Hand: Karte „Läuft“ zählt Resultate, Bildschirm aus, nach 4 min Bericht in der Liste; „Öffnen“ zeigt Übersicht und Inhalte, „PDF“ öffnet den Druckdialog (Als PDF speichern), Teilen geht; Stopp mittendrin schreibt einen Bericht „Von Hand gestoppt“; Programm mit Uhrzeit in 3 min: startet von selbst (App im Hintergrund, Bildschirm aus), Hinweis „Genaue Startzeit erlauben“ falls angezeigt; Programm „Satelliten-Überflug“ Meteor-M2-4: nächster Überflug wird angezeigt, Schalter „geplant“ an, nach dem Überflug Bericht mit Bild (oder Hinweis); während eines Programms eine andere Funktion von Hand starten: Programm endet mit Hinweis; Radio hören und ein Programm mit Uhrzeit in 3 min planen: nach 2 min Hinweis „Auto-Recorder startet um …“ in der App und als Benachrichtigung (auch mit App im Hintergrund), „Überspringen“ → Radio läuft weiter, kein Bericht; nochmal mit „OK“ → Programm startet; Linux-Laptop: Schalter „Wach bleiben …“ an, Programm in 5 min planen, Deckel zu → Programm startet, Bericht vorhanden; Schalter aus → Laptop schläft beim Zuklappen wieder; „Export“ schreibt eine Datei, eine Frequenz darin ändern, „Import“: Vorschau zeigt sie, nach dem Übernehmen steht sie im Programm; ein Tippfehler (`"minuten"`) wird mit Programm und Schritt genannt; Programm „Jeden Überflug“ mit Bahndaten älter als 12 h planen, mit Internet: danach zeigt die Satelliten-Seite einen neuen Abgleich; im Flugmodus planen: geht mit den gespeicherten
- [ ] **X-07** Extras → DX-Cluster: ab Werk aus, nichts abgerufen; „Spots abrufen“ an → nach einigen Sekunden Liste mit Rufzeichen, Land, Frequenz; Filter 20 m und CW; Spot antippen → Radio auf der Frequenz mit CW/LSB/USB; „Im Spektrum zeigen“ → Rufzeichen im Spektrum; Abruf aus → Liste leer
- [ ] **X-08** Extras → Anleitung: Karten aufklappen und zuklappen, Suche „Satellit“ zeigt nur passende Karten offen, ✕ leert; Sprache wechseln: Texte übersetzt

**Technik**
- [ ] **T-01** 30 Minuten UKW im Hintergrund: keine Aussetzer, Akku normal

## Verstärkungsregelung: schnelles Einmessen, langsames Nachführen

Gain „Automatisch“. Der Fehlerbericht (Einstellungen → „Fehlerbericht teilen“) zeigt jede Änderung als „Gain auto …“, beim Einmessen mit „(Einmessen)“.

- [ ] **(neu)** Radio NFM auf einem ruhigen Band (z. B. 70 cm ohne Relais) einige Minuten hören, dann um mehr als 5 MHz auf ein Band mit starkem Sender wechseln (UKW-Ortssender in WFM, Relais in der Nähe): nach 1–3 s keine Verzerrung mehr, der Wert unter dem Schalter springt in einem oder zwei Schritten. Zurück auf das ruhige Band: nach 1–3 s ist die Verstärkung wieder hoch, schwache Signale sind zu hören (mit 1.16.2 dauerte das Minuten)
- [ ] **(neu)** PMR 446 mit einem Handfunkgerät in einigen Metern (Gegenstation): Durchgänge von einigen Sekunden, Pausen von wenigen Sekunden bis fünf Minuten. Der erste Durchgang darf kurz verzerrt beginnen (die Verstärkung geht nach etwa 2 s herunter), alle späteren beginnen sauber; in den Pausen steigt die Verstärkung nicht über den Wert, bei dem die Gegenstation passt, das Rauschen pumpt nicht. Nach 10 Minuten ohne Durchgang geht sie in einem Schritt wieder auf den Wert des Bandes (sendet ein schwächerer Sender weiter, nur so weit, dass er dort am oberen Rand des Regelfensters liegt)
- [ ] **(neu)** Eigenes Handfunkgerät direkt neben dem Stick, 5 s senden, dann Ruhe: während des Sendens geht die Verstärkung herunter (nach etwa 2 s), etwa eine Minute nach dem Ende ist in einem Schritt wieder der alte Wert da (nicht minutenlang taub). Mehrmals kurz hintereinander senden: die Verstärkung bleibt unten, solange gesendet wird, und springt nicht im Takt der Durchgänge
- [ ] **(neu)** Starke Station in der Nähe (Relais oder Funkgerät in einigen zehn Metern, nicht neben dem Stick) mit kurzen Pausen (1–10 s, z. B. ein lebhaftes Gespräch): nach dem ersten oder zweiten Durchgang beginnt keiner mehr verzerrt, die Verstärkung ändert sich in einer Stunde nur wenige Male (Fehlerbericht: „Gain auto“-Zeilen zählen)
- [ ] **(neu)** Ein starker Durchgang (Funkgerät in einigen Metern), danach eine halbe Stunde nur ein schwächerer Sender, der regelmäßig sendet (Relais oder Gegenstation weiter weg, Durchgänge alle 30–60 s): nach etwa 10 Minuten geht die Verstärkung in einem Schritt hoch, auf den Wert des Bandes oder bis dorthin, wo der schwächere Sender am oberen Rand des Regelfensters liegt, und bleibt dort; keiner seiner Durchgänge beginnt verzerrt
- [ ] **(neu)** Eine Station mit langen Durchgängen (10–30 s) und Pausen von 10–50 s, z. B. ein Relais mit Gesprächsrunde: nach den ersten zwei Minuten ändert sich die Verstärkung nicht mehr, insbesondere geht sie nicht hoch und bald darauf wieder herunter
- [ ] **(neu)** Eine Station, deren Durchgänge unterschiedlich laut ankommen (Mobilstation, die sich bewegt), eine Stunde: die Verstärkung sinkt nicht immer weiter, sondern folgt dem lautesten Durchgang der letzten 10 Minuten; nur wenige Änderungen in der Stunde, höchstens einzelne Durchgänge beginnen verzerrt
- [ ] **(neu)** Ein einzelner starker Durchgang (Funkgerät in einigen Metern, 3 s): die Verstärkung geht auf die Stufe, bei der er passt (nicht tiefer), bleibt dort bis 10 Minuten (je stärker der Sender, desto kürzer, mindestens eine Minute) und geht dann in einem Schritt hoch
- [ ] **(neu)** Flugfunk oder Mittelwelle in AM, eine Minute ein Sender mit viel Modulation: der Wert bleibt gleich (höchstens ein Schritt herunter, wenn der Sender sehr stark ist)
- [ ] **(neu)** ADS-B neben einem Flughafen starten: nach wenigen Sekunden keine Übersteuerung, Nachrichten/s mindestens wie mit festem Gain
- [ ] **(neu)** DAB+ zuerst einen starken Ortssender hören, dann Suchlauf mit Gain „Automatisch“: die Zahl der gefundenen Sender zählt während des Suchlaufs hoch, am Ende mindestens so viele wie mit 1.17.0 oder einem festen Gain; der Suchlauf dauert über USB etwa 40–50 s (leerer Kanal etwa 0,7 s), über rtl_tcp etwas länger; im Fehlerbericht je Kanal höchstens eine Zeile „Gain auto DAB+: … (Suchlauf …)“ und „(Einmessen)“-Zeilen nur bei einem Kanal, der übersteuert. Danach einen gefundenen Sender abspielen: Ton nach wenigen Sekunden
- [ ] **(neu)** V3 mit „Direct Sampling“ an: Kurzwelle unter 24 MHz ohne eigene Regelung (keine Zeile unter dem Schalter); ADS-B, DAB+, 433 MHz und UKW zeigen „Regelt die App selbst …“ bzw. „Gain auto“; vom UKW-Band auf Kurzwelle und zurück abstimmen: die Zeile verschwindet und kommt wieder
- [ ] **(neu)** Über rtl_tcp (WLAN, am besten mit Last im Netz) wie im ersten Punkt das Band wechseln: Einmessen in wenigen Sekunden, ohne Hin und Her (Fehlerbericht: höchstens zwei „(Einmessen)“-Zeilen je Wechsel)
- [ ] **(neu)** Stick mit R820T/R828D, Radio NFM: „Spektrum“ → „Fokus“ und zurück: je Umschalten ein Einmessen (Fehlerbericht: eine Folge von „(Einmessen)“-Zeilen, nicht zwei); im Spektrum hinein- und herauszoomen und verschieben (Tunerfilter wechselt die Breite): die Verstärkung springt nicht und es kommen keine „(Einmessen)“-Zeilen dazu, außer höchstens einmal kurz nach unten, wenn das Filter weiter wird als je seit dem Einmessen und daneben ein starker Sender liegt
- [ ] **(neu)** 433 MHz mit eigenem Funkthermometer in der Nähe, eine halbe Stunde: die Verstärkung ändert sich nach den ersten Minuten kaum noch
- [ ] **(neu)** Stick mit E4000, FC0012 oder FC0013 (falls vorhanden): Regelung und Schieber dürfen Stufen unter 0 dB wählen; dabei bleibt der Schalter „Automatisch“ so, wie er steht, und der Tuner regelt nicht selbst
- [ ] **(neu)** DMR/dPMR simplex: der erste Durchgang nach dem Start darf kurz verzerrt beginnen, spätere nicht
- [ ] **(neu)** „Stick“: DMR auf einem guten Signal: Sync, Sprechgruppe, Ton (mit 1.17.1 nichts); UKW mit RDS nach 10 Minuten noch RDS; DAB+-Suchlauf findet Sender und zählt hoch
- [ ] **(neu)** ADS-B 10 Minuten mit „Stick“ und 10 Minuten mit „App“ (Nachrichten/s vergleichen); Flugfunk (AM) nahe einem starken Tower mit „Stick“ erzwungen: pumpt das Rauschen? PMR (NFM) mit „Stick“ erzwungen: Rauschstoß am Anfang eines Durchgangs?
- [ ] **(neu)** Über rtl_tcp mit „Stick“: das Protokoll des Servers zeigt Gain-Modus 0 (automatisch); ein Stick mit FC0012/FC0013 (falls vorhanden): FC0012 zeigt „Dieser Tuner hat keine eigene Regelung …“, FC0013 regelt selbst

## Version 1.8.3: Korrekturen aus dem Review

Was sich nur am Gerät prüfen lässt:

- [ ] UKW-Stereo: Sender mit deutlichem Links/Rechts-Jingle hören (Kopfhörer). Links und rechts sind klar getrennt und nicht vertauscht. Vorher war es trotz Stereo-Anzeige fast Mono.
- [ ] Anruf während Radio oder DAB+: der Ton ist während des Gesprächs stumm und kommt danach zurück. Eine Navigationsansage macht ihn nur leiser.
- [ ] Stick abziehen, wieder anstecken, die USB-Erlaubnis **ablehnen**: Meldung „USB-Zugriff wurde verweigert“, die Benachrichtigung verschwindet.
- [ ] Während „Verbinde neu …“ auf Stopp tippen: „Verbinden abgebrochen“, kein Ton, keine Benachrichtigung. Mit rtl_tcp: Der Server ist danach wieder frei.
- [ ] Scanner läuft, dann direkt zu Digital → APRS wechseln: kein Pfeifen der APRS-Töne aus dem Lautsprecher.
- [ ] Scanner läuft, dann auf eine Frequenz tippen: die App bleibt auf der getippten Frequenz.
- [ ] Rohsignal aufnehmen und dabei einmal weit wegstimmen: die Aufnahme endet von selbst.
- [ ] Offline-Karte mit schlechtem Netz laden und abbrechen lassen: „Download fehlgeschlagen“ bleibt stehen, bis neu geladen wird.
- [ ] Frequenz 1,005 MHz eintippen und als Kanal speichern, dann neu eintippen: der Stern zeigt „gespeichert“.
- [ ] Sprache auf Englisch: Gruppe „General“ statt „Allgemein“, Datumsformat im Satelliten-Tab englisch. TalkBack liest Englisch.
- [ ] Flugfunk ab 118,000 MHz mit 8,33-kHz-Schritt dreimal weiter: genau 118,025 MHz, auch nach vielen Schritten kein Versatz.

## Version 1.11.0: Störlinienfilter

Neu war E-09: automatischer Störlinienfilter in den Einstellungen (in 1.17.0 entfernt, seit 1.18.0 wieder da, neben dem Tunerfilter E-12 und dem Werksabgleich E-14). Mit dem Stick, bei dem der Störkamm (Abstand 731,7 kHz) auftrat, prüfen: Linien werden erkannt und verschwinden, Sender klingen sauberer, echte Sender werden nie als Störung gezählt.

## Version 1.10.0: TETRA-Netzanzeige

Neu ist G-25 (oben unter „Alle Funktionen“): TETRA-Netzanzeige im Reiter Digital. Prüfen, ob echte Zellen gefunden werden und Netz, Land und Hauptträger stimmen.

## Version 1.9.0: neue Decoder

Die neuen Funktionen stehen oben unter „Alle Funktionen“ mit ihrer Nummer: V-19 (Morse), D-07 (D-STAR), D-08 (System Fusion), D-09 (M17), G-11/G-14/G-15 (Radiosonden), G-16–G-18 (FT8/FT4), G-19 (Packet 9600 Bd), G-21 (Wetterfax), G-22/G-23 (RTTY), G-24 (DCF77). Kurzwelle und DCF77 brauchen einen V4 oder Direct Sampling.

## Neu gebaute Decoder-Programme (16-KB-Speicherseiten, nach dem Review vom 29.11.2026)

Die fünf mitgelieferten Programme wurden neu gebaut (16 KB ausgerichtet, ohne Build-Pfade). Auf dem PC lassen sie sich nicht starten, deshalb hier kurz jedes einmal:

- [ ] ADS-B starten: Flugzeuge erscheinen (dump1090)
- [ ] 433 MHz starten: Sensoren oder die Signalanalyse zeigen etwas (rtl_433)
- [ ] Digital → Pager starten: Meldungen kommen an (multimon-ng)
- [ ] Digital → APRS starten (144,800 MHz): Stationen erscheinen (multimon-ng)
- [ ] Digital → Satelliten → Meteor: Empfang startet ohne Fehlermeldung „Programm nicht startbar“ (meteor_demod, meteor_decode)

## Installation (neu in 1.0)
- [ ] 1.0 installiert, App heißt „Pocket Spectra“, Kanäle per Import zurückgeholt

## Start und Stick
- [ ] **(neu)** Erster Start zeigt die Einführung (4 Seiten), „Überspringen“ und „Los geht’s“ schließen sie
- [ ] Einstellungen → „Einführung anzeigen“ öffnet sie erneut
- [ ] Stick anstecken → Zugriff erlauben → „Stick bereit“
- [ ] Stick abziehen und wieder anstecken → verbindet von selbst neu
- [ ] App in den Hintergrund → Empfang läuft weiter (Benachrichtigung sichtbar)

## Radio
- [ ] UKW-Sender mit Stereo, RDS zeigt Sendername und Radiotext
- [ ] Flugfunk (AM) und 2 m (NFM) mit Squelch
- [ ] Speicherkanal anlegen, Speicherkanal aufrufen
- [ ] **(neu)** Knöpfe „Speicher“ und „Scanner“ einzeilig, kein Lautstärkeregler mehr (Handytasten regeln)
- [ ] **(neu)** Scanner läuft: Leiste mit Stopp/Weiter/Halten/Sperren direkt unter dem Wasserfall, Wasserfall sichtbar
- [ ] **(neu)** Scanner „Band“ (z. B. Flugfunk 118–137 MHz) läuft durch das ganze Band, nicht nur durch den sichtbaren Ausschnitt
- [ ] **(neu)** Handy quer: großes Spektrum, schmale Leiste links mit allen 6 Bereichen; Tippen/Ziehen im Spektrum stimmt ab; Zoom −/+; Speicher und Scanner rechts erreichbar
- [ ] **(neu)** Drehen hoch/quer unterbricht den Ton nicht
- [ ] **(neu)** Frequenzanzeige hochkant: „MHz“ steht in einer Zeile

## DAB+
- [ ] Suchlauf findet Sender, Ton und Slideshow
- [ ] Zweiter Suchlauf: bisherige Sender bleiben in der Liste
- [ ] Favorit setzen (Stern), Suche im Suchfeld
- [ ] Einstellungen → DAB+-Senderliste löschen (mit Rückfrage)

## Flugzeuge (ADS-B)
- [ ] Flugzeuge auf der Karte, Foto und Route (mit Internet)
- [ ] Flugzeug antippen: Kurzinfo unten, Karte bleibt sichtbar; Pfeil ▲ zeigt Foto und Details, ▼ klappt zu
- [ ] **(neu)** Ohne Internet mit geladener Offline-Karte: Straßen und Gebäude sichtbar

## 433 MHz
- [ ] Funksensoren (Thermometer o. ä.) erscheinen
- [ ] Signalanalyse zeigt Funkfernbedienung

## Digital
- [ ] Pager (DAPNET 439,9875 MHz) oder andere Funkrufe
- [ ] SSTV (wenn die ISS sendet oder von einem Funkamateur)
- [ ] **(neu)** Satelliten: „Empfang starten“-Karte und Knopf am Überflug sichtbar
- [ ] **(neu)** Meteor-LRPT bei einem Überflug mit mindestens 30° Höhe → Bild in der Galerie (sonst „LRPT 80k“ versuchen)
- [ ] **(neu)** AIS (nur in Wassernähe): Schiffe auf der Karte, Details mit Name und Ziel
- [ ] **(neu)** ACARS: Nachrichten auf 131,525 / 131,725 MHz (in Flughafennähe am häufigsten)

## Extras
- [ ] **(neu)** Bandplan: Eintrag antippen → wechselt ins Radio mit passender Frequenz und Modulation
- [ ] **(neu)** Antennenrechner: Frequenz eingeben → Längen für Dipol, Monopol usw.

## Version 1.8.2: Squelch bei UKW, ADS-B-SNR immer sichtbar
- [ ] Analog, WFM (UKW-Radio): unter „Bandbreite“ steht „Rauschsperre (Squelch)“; Regler über den Pegel ziehen: Ton blendet aus, oben „SQUELCH“; „Aus“: Ton wieder da, ohne Knacken
- [ ] Auf NFM wechseln: dort gilt wieder der alte Squelch-Wert, zurück auf WFM der UKW-Wert
- [ ] ADS-B starten: nach 1–2 s steht oben „SNR … dB“ (ohne Flugzeuge 0 dB, mit Flugzeugen meist 10–25 dB)

## Version 1.8.1: Squelch bei DMR/dPMR, SNR bei ADS-B
- [ ] Digital → DMR / dPMR: Pegelanzeige und Regler „Rauschsperre (Squelch)“; Schwelle über den Pegel ziehen: Ton stumm, Gespräch erscheint trotzdem in der Liste; „Aus“: Ton wieder da
- [ ] ADS-B: oben neben dem App-Namen steht ein SNR (nach 1–2 s mit Flugzeugen); Flugzeug antippen: „SNR … dB“ neben dem Pegel

## Version 1.8: Sprachen
- [ ] Update über 1.7.1: die App bleibt Deutsch; Einstellungen → Sprache · Language → English: alles sofort Englisch, auch nach Neustart der App; zurück auf Deutsch
- [ ] Neu installiert (oder App-Daten gelöscht): Einführung auf Englisch, oben die Sprachen; ein Tipp stellt die Einführung sofort um
- [ ] Jede Sprache einmal kurz: Voice, DAB+, ADS-B, 433 MHz, Digital, Extras, Einstellungen – kein Text abgeschnitten oder übereinander
- [ ] Englisch/Chinesisch: Frequenzen mit Punkt (100.400 MHz), sonst mit Komma; Frequenzeingabe nimmt beides
- [ ] Sprache wechseln, während der Empfang läuft: Ton läuft weiter, die Anzeige wechselt
- [ ] Benachrichtigung (Stopp, Lauter …) in der gewählten Sprache (nach dem nächsten Start des Empfangs)

## Version 1.7.1: Pager-Kanäle
- [ ] Digital → Pager: Liste „Bekannte Kanäle“, e*Message 465,970 MHz antippen und dekodieren: Funkrufe kommen an

## Version 1.7: Voice, Squelch-Typ, Scanner im Spektrum
- [ ] Unten stehen die Bereiche „Analog“, „Digital“, „DAB+“, „ADS-B“, „Extras“; Digital beginnt mit „Sensoren“ (früher 433 MHz) und „DMR / dPMR / M17“; nach dem Update öffnet die App den zuletzt benutzten Bereich
- [ ] PMR446-Funkgerät mit Unterkanal (CTCSS, z. B. 88,5 Hz): im Radio NFM auf dem Kanal, „Empfangen: CTCSS …“ erscheint, „Übernehmen“ → Ton nur bei diesem Gerät
- [ ] Falschen Ton einstellen: stumm; Funkgerät mit DCS-Code: „Empfangen: DCS D…“, nach Übernehmen offen
- [ ] Mit CTCSS ist kein Brummen des Pilottons im Lautsprecher zu hören
- [ ] Scanner, Quelle „Spektrum“: scannt den sichtbaren Bereich um die Frequenz; mit Zoom wird er kleiner; „Weiter“ springt zum nächsten aktiven Kanal

## Version 1.7: DMR
- [ ] DMR-Relais in der Nähe (repeatermap.de) einstellen: Sprache klar, nicht mehr rau oder abgehackt
- [ ] Unter dem Spektrum steht „Fester Kanal: Stick nur 240 kHz breit“, das Spektrum zeigt den Kanal
- [ ] Kanalsuche 70 cm starten: bleibt bei einem aktiven Relais stehen, Ton kommt, nach dem Gespräch geht es weiter
- [ ] „Hier bleiben“: Suche endet, Kanal bleibt, Hinweis wieder „Fester Kanal“
- [ ] Filter 8 / 12,5 / 16 kHz umschalten: Markierung im Spektrum wird schmaler/breiter, Sprache bleibt verständlich
- [ ] Gefundenen Kanal in der Liste antippen: Empfang dort
- [ ] dPMR: Kanalsuche PMR446 mit einem dPMR-Funkgerät

## Version 1.6.1: RDS und SNR-Anzeige
- [ ] UKW-Sender mit RDS antippen: Sendername erscheint nach etwa 1 s (vorher mehrere Sekunden)
- [ ] Mehrere UKW-Sender nacheinander durchschalten: RDS kommt jedes Mal schnell
- [ ] Oben neben „Pocket Spectra“ steht „SNR … dB“, Antenne abziehen → Wert fällt und wird gelb/rot
- [ ] DAB+ hören: SNR erscheint ebenfalls (ab 1.8.1 auch bei ADS-B, später auch bei 433 MHz, AIS, ACARS und Meteor)
- [ ] Handy quer: SNR steht links in der Leiste unter dem Zahnrad

## Version 1.6: Final Design
- [ ] Alle Bereiche einmal durchtippen: nichts abgeschnitten, keine Wörter mitten im Wort umgebrochen, markierte Zeilen gut lesbar (feiner Rahmen)
- [ ] Systemschrift auf „groß“ stellen (Einstellungen → Anzeige): Radio, 433 MHz, Extras, Aufnahmen und Satelliten bleiben bedienbar
- [ ] DAB+ im Querformat: Senderbild, Stopp und Text sind gleichzeitig zu sehen
- [ ] Aufnahme im Radio starten: oben erscheint „● REC“
- [ ] Fehlerbericht mit rtl_tcp teilen: im Bericht steht „rtl_tcp (Server)“ statt der IP-Adresse
- [ ] Meteor-M2-3/M2-4 bei einem hohen Überflug (über 30°): Bild kommt in der Galerie an

## Version 1.5: Automatische Rauschsperre im Scanner
- [ ] Scanner, Schwelle „Auto“, Band 2 m oder 70 cm: bleibt nur bei echten Funksprüchen stehen, kaum Stopps auf Rauschen; unten in der Leiste steht „Auto … dB“
- [ ] Flugfunk-Band (AM): Funksprüche werden gefunden, auch schwache
- [ ] Ein Störträger (z. B. Vielfache von 28,8 MHz beim Stick oder ein dauerhaft unmodulierter Kanal): wird nach zwei Durchläufen als „Störträger“ gesperrt, „Freigeben“ hebt das auf; auch mit Schwelle von Hand; Sondensuche 400–406 MHz: 403,200 MHz (14 × 28,8 MHz) nach drei gescheiterten Prüfungen übersprungen (Hinweis unter der Suche mit „Freigeben“), nach etwa einer Minute wieder geprüft; eine echte Sonde dort wird trotzdem gefunden
- [ ] „Von Hand“: Schieber wirkt wie in 1.4

## Version 1.4: UKW und Kalibrierung
- [ ] UKW, Bandbreite „Auto“: starker Ortssender → „Auto · 200 kHz“ und STEREO; schwacher Sender → „STEREO … %“ oder „MONO“, weniger Rauschen als früher
- [ ] Ein schwacher Sender direkt neben einem starken (100 kHz): Auto wird schmaler (110/80 kHz), Zwitschern/Übersprechen weniger; Bandbreite springt nicht ständig hin und her
- [ ] Feste Bandbreiten 200/150/110/80 kHz: lassen sich wählen, Spektrum zeigt die Breite
- [ ] Automatisch kalibrieren (Einstellungen, an): einige Minuten UKW mit RDS hören → Zeile „Zuletzt … ppm korrigiert · gemessen an …“ oder „Stick stimmt“; danach liegen Flugfunk-Sender ohne AFC mittig
- [ ] DAB+ ein Programm hören → Kalibrierung zeigt „DAB …“ als Quelle
- [ ] Zweiter Stick oder rtl_tcp: eigener ppm-Wert, der erste Stick behält seinen

## Version 1.3: Feinabstimmung und neue Decoder
- [ ] Radio, Flugfunk AM: „Auto-Feinabstimmung“ ein, einen Sender knapp daneben einstellen: „AFC …“ erscheint, Ton wird klarer; im Rauschen läuft nichts weg
- [ ] Spektrum mit Auto-Feinabstimmung: knapp neben ein Signal tippen → rastet auf den Kanal ein
- [ ] Nach einigen Sendern: Vorschlag zur Frequenzkorrektur (nur wenn der Stick wirklich daneben liegt), „Übernehmen“ setzt ppm
- [ ] Sonden: Frequenz einer DWD-Station (z. B. Stuttgart, München) zur Startzeit, Sonde erscheint mit Höhe und Bahn
- [ ] VDL2 auf 136,975 MHz: ACARS-Nachrichten und (Schalter aus) Verbindungsrahmen
- [ ] DMR an einem Amateurfunk-Relais (438–439 MHz): Sprache verständlich, TG/ID/Zeitschlitz/Farbcode stimmen (mit Relaisliste vergleichen)
- [ ] dPMR: zwei dPMR-Funkgeräte auf PMR446 Kanal 1: Sprache und IDs

## Version 1.2: Neue Funktionen
- [ ] Sperrbildschirm beim Radio: Sendername/Radiotext, Knöpfe Leiser, Sender zurück, Stopp, Sender weiter, Lauter funktionieren
- [ ] Bluetooth-Kopfhörer oder Auto: Weiter/Zurück-Tasten wechseln den Sender
- [ ] DAB+: Sperrbildschirm zeigt Sender und DAB-Text, Weiter/Zurück springt durch die Favoriten
- [ ] Spektrum mit zwei Fingern zoomen, danach mit einem Finger ziehen und tippen
- [ ] Rauschunterdrückung bei NFM (Relais) und AM (Flugfunk) in allen Stufen anhören
- [ ] Ton aufnehmen (roter Punkt) im Radio und bei DAB+, unter Extras → Aufnahmen anhören (Teilen → Player)
- [ ] Rohsignal aufnehmen (Radio, 433 MHz), danach ▶: Funktion startet mit der Aufnahme, Hinweis oben, „Beenden“ schaltet zurück zum Stick
- [ ] APRS auf 144,800 MHz: Stationen auf Karte und Liste, Details mit Kommentar und Entfernung

## Version 1.1: Spektrum und Netzwerk-Stick
- [ ] Radio: Im Spektrum mit dem Finger langsam und schnell hin und her ziehen (Zoom 1× und 4×): Die rote Markierung bleibt unter dem Finger und springt nicht zurück; nach dem Loslassen gleitet die Ansicht zur Mitte
- [ ] Radio: Mit den Pfeiltasten über mehrere MHz abstimmen: Spektrum und Wasserfall springen nicht hin und her
- [ ] Server (z. B. BeagleBone, Raspberry Pi) nach `docs/RTL_TCP_SERVER.md` einrichten
- [ ] Einstellungen → Stick-Anschluss → „Netzwerk (rtl_tcp)“, IP und Port eintragen, „Verbinden“: oben „Stick bereit“, in den Einstellungen „rtl_tcp …, Tuner …“
- [ ] Über WLAN: 433 MHz, ACARS, UKW-Radio (Ton ohne Aussetzer?), DAB+, Flüge
- [ ] Über WLAN: Verstärkung und Bias-Tee ändern wirken
- [ ] Netzwerk weg (rtl_tcp auf dem Server neu starten): App meldet „Netzwerkverbindung unterbrochen“, verbindet selbst neu, Radio läuft weiter
- [ ] Einstellungen zeigen während des Empfangs die Datenrate („… von … Mbit/s“); bei schwachem WLAN erscheint oben „WLAN zu langsam“
- [ ] Radio über WLAN mit ausgeschaltetem Bildschirm 10 Minuten hören: keine Aussetzer
- [ ] Scanner über WLAN: findet Sender an der richtigen Frequenz
- [ ] Falsche IP: Meldung „nicht erreichbar“ nach etwa 12 Sekunden
- [ ] Zurück auf „USB“: Stick am Handy funktioniert wie vorher

## Tablet (falls vorhanden)

- [ ] **(neu)** Hochkant: Navigation unten, Inhalte gut lesbar
- [ ] **(neu)** Quer: Radio mit großem Spektrum, Karten über die volle Breite

## Aussehen
- [ ] **(neu)** Alle Texte gut lesbar (kein dunkler Text auf dunklem Grund), auch quer
- [ ] **(neu)** Untere Leiste: 6 Symbole gleichmäßig, Beschriftungen mittig und vollständig, auch mit großer Systemschrift
- [ ] **(neu)** Knöpfe „Speicher“/„Scanner“ und die Scanner-Leiste einzeilig
- [ ] **(neu)** Einstellungen → „Über Pocket Spectra“ zeigt die installierte Version (wie im Dateinamen der APK) und „Lizenzen und Quellcode“
- [ ] **(neu)** Pager, SSTV, 433 MHz und ACARS haben oben die gleiche Kopfkarte mit Startknopf
