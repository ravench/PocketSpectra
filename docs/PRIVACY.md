# Datenschutzerklärung · Privacy policy

Stand 23.12.2026 (Version 1.18.31). Gilt für die Android-App Pocket Spectra (`app.pocketspectra`).
English version [below](#privacy-policy-english).

## Kurz gesagt

Pocket Spectra hat kein Benutzerkonto, keine Werbung, keine Nutzungsstatistik und lädt keine
Absturzberichte hoch. Das Projekt betreibt keinen eigenen Server und erhält keine Daten von dir.
Alle Decoder laufen auf dem Gerät, und alles funktioniert ohne Internet. Ins Internet geht die App
nur für die unten genannten Abrufe bei Diensten Dritter.

## Wer verantwortlich ist

Pocket Spectra ist freie Software von Krypt0pr0xy:
<https://github.com/Krypt0pr0xy/PocketSpectra>. Fragen zum Datenschutz:
<https://github.com/Krypt0pr0xy/PocketSpectra/issues> (öffentlich; schreibe dort nichts
Persönliches).

## Was auf dem Gerät gespeichert wird

Alles Folgende liegt im privaten Speicher der App (die Offline-Karten im App-eigenen Ordner des
gemeinsamen Speichers, `Android/data/app.pocketspectra`, den zum Beispiel ein per USB verbundener
Computer sehen kann) und verlässt das Gerät nicht von selbst:

- Einstellungen, darunter der zuletzt verwendete Standort, die Adresse eines eingetragenen
  rtl_tcp-Servers, ein eigener Kachelserver und die Namen und Schlüssel eingetragener LoRa-Kanäle,
- Speicherkanäle, Aufnahmen (Ton und Rohdaten), empfangene Bilder und Protokolle der Decoder
  (zum Beispiel das Pager-Protokoll), die letzten Werte der Funksensoren, solange das Sensor-Widget
  auf dem Startbildschirm liegt,
- heruntergeladene Daten: Kartenkacheln (Zwischenspeicher, höchstens 150 MB), Offline-Karten,
  Satelliten-Bahndaten, Flugzeugdetails,
- das Protokoll der App und, nach einem Absturz, dessen Ursache.

Die App nimmt nicht an Androids Sicherung und Geräteübertragung teil: Nichts davon wird in eine
Cloud gesichert. Du löschst alles, indem du die Daten der App in den Android-Einstellungen löschst
oder die App deinstallierst; Aufnahmen lassen sich auch einzeln in der App löschen.

Etwas weitergegeben wird nur, wenn du „Teilen“ antippst (eine Aufnahme, ein Bild, den Text von RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, MT63 oder NAVTEX,
die Speicherkanäle, den Bericht des Auto-Recorders, den Fehlerbericht) und in Androids Auswahl ein
Ziel wählst. Der Fehlerbericht
enthält das Protokoll der App, Absturzursachen und Angaben zu Handy und Stick, aber keinen
Standort, keine Serveradressen und keine empfangenen Nachrichten.

## Standort

Der Standort bleibt auf dem Gerät. Die App fragt nur nach dem ungefähren Standort, und zwar beim
Start von ADS-B, APRS, LoRa, Sonden, FT8 und AIS, bei „Zum eigenen Standort“ auf einer Karte und bei
„Bestimmen“ auf der Satellitenseite; ohne Erlaubnis läuft alles weiter, nur ohne Standort.

Hast du die Erlaubnis gegeben, liest die App den letzten bekannten Standort des Handys (ohne ihn
neu zu bestimmen) beim Start von ADS-B, APRS, LoRa, Sonden, FT8 und AIS, beim Öffnen der Satellitenseite
und für Aufnahmen des Auto-Recorders zu Satellitenüberflügen, und speichert ihn in den
Einstellungen. Neu bestimmt wird er nur, wenn du auf einer Karte „Zum eigenen Standort“ tippst,
einmal über den Standortdienst des Handys (der dafür je nach Einstellung selbst online gehen
kann). „Bestimmen“ auf der Satellitenseite übernimmt den letzten bekannten Standort. Du kannst den
Standort auch von Hand eintragen; dann verwendet die App diesen, bis du „Bestimmen“ tippst.

## Internetzugriffe

Bei jedem Abruf sieht der jeweilige Dienst, wie bei jedem Internetzugriff, deine IP-Adresse und die
Kennung „PocketSpectra-Android“ (kein Gerätemodell, keine Android-Version). Für das, was der Dienst
damit tut, gilt dessen eigene Datenschutzerklärung.

| Dienst | Wann | Was gesendet wird |
|---|---|---|
| tile.openstreetmap.org (oder der Kachelserver aus Einstellungen → Karten) | solange eine Karte geöffnet ist | welcher Kartenausschnitt angezeigt wird |
| celestrak.org | beim Öffnen der Satellitenseite, wenn die gespeicherten Bahndaten älter als 12 Stunden sind, ebenso wenn der Auto-Recorder ein Programm mit Satellit plant oder startet, und über „Abgleichen“ | die Gruppen „amateur“, „weather“, „stations“ und „cubesat“, dazu einzeln die Katalognummern bekannter Satelliten, die darin fehlen |
| download.mapsforge.org | wenn du die Liste der Offline-Karten öffnest oder eine Karte lädst | welche Karte geladen wird |
| www.dxsummit.fi | **nur wenn du unter Extras → DX-Cluster den Abruf einschaltest** (ab Werk aus); dann alle 2 Minuten, solange die Seite oder die Ebene „DX-Spots“ zu sehen ist | nur die Anfrage nach den neuesten Spots; kein Rufzeichen, kein Standort, keine Anmeldung |
| adsbdb.com | **nur wenn du die Abfrage auf der Flugseite einschaltest** (ab Werk aus) | die 24-Bit-Adresse (ICAO-Hexcode) und das Rufzeichen jedes empfangenen Flugzeugs; daraus lässt sich ungefähr ableiten, wo dein Empfänger steht |
| die Fotoadresse, die adsbdb.com nennt, sonst planespotters.net | wie oben, für das Foto | die Fotoadresse; an planespotters.net die ICAO-Adresse |
| der rtl_tcp-Server, den du einträgst oder in der Suche antippst | während des Empfangs über das Netz | Steuerbefehle für den Stick (Frequenz, Verstärkung); der Server kann auch außerhalb des eigenen Netzes stehen |
| raw.githubusercontent.com und github.com | **nur in der Testversion vom Branch `apk`**, nicht in der Ausgabe für F-Droid, Google Play und die GitHub-Releases: wenn du „Nach Updates suchen“ antippst oder „Beim Start nach Updates suchen“ eingeschaltet ist | die Anfrage nach der neuesten Version; das Paket erst nach „Installieren“ |

Im eigenen lokalen Netz sucht die App einmal beim Start ohne Stick und auf Knopfdruck nach
rtl_tcp-Servern. Diese Suche verlässt das lokale Netz nicht.

Drei Stellen öffnen auf Tipp den Browser, der dann selbst ins Internet geht: „Pulse online“ in der
Signalanalyse (triq.org; die Pulsdaten des Signals stehen in der Adresse), der Fotonachweis unter
einem Flugzeugfoto von planespotters.net (die Seite des Fotos) und die Adressen unter
Einstellungen → Über → „Lizenzen und Quellcode“ (Projektseiten).

Dieselbe Liste steht in der App unter Einstellungen → Über („Internetzugriffe“).

## Berechtigungen

- **Internet, Netzwerkstatus und Netzwerk ändern:** für die Abrufe oben und den Stick im Netzwerk
  (Android verlangt „Netzwerk ändern“ für den Vordergrunddienst mit einem rtl_tcp-Server; die App
  ändert damit keine Einstellungen).
- **WLAN-Multicast:** für die Suche nach rtl_tcp-Servern im lokalen Netz (Android 13 und älter).
- **Ungefährer Standort:** siehe „Standort“ oben.
- **Benachrichtigungen, Vordergrunddienst, Wachbleiben:** damit der Empfang bei ausgeschaltetem
  Bildschirm weiterläuft.
- **Exakte Wecker, Start nach dem Einschalten:** für geplante Aufnahmen.
- **Pakete installieren:** nur in der Testversion vom Branch `apk`, für das Update in der App.

Die App verlangt keinen Zugriff auf Kontakte, Kamera, Mikrofon, Fotos oder Dateien.

## Empfangene Funksignale

Was die App empfängt und dekodiert, bleibt auf dem Gerät, ausgenommen die Flugzeugabfrage und
„Pulse online“ (siehe oben). Funksignale können Daten anderer Personen enthalten. Was du damit tun
darfst, regeln die Gesetze am Ort der Nutzung; dafür bist du verantwortlich
([RECHTSLAGE.md](RECHTSLAGE.md)).

## Kinder

Die App richtet sich nicht an Kinder und erhebt von niemandem Daten.

## Änderungen

Diese Seite wird mit der App geändert. Frühere Fassungen stehen in der
[Versionsgeschichte](https://github.com/Krypt0pr0xy/PocketSpectra/commits/main/docs/PRIVACY.md).

---

# Privacy policy (English)

As of 23 December 2026 (version 1.18.31). Applies to the Android app Pocket Spectra
(`app.pocketspectra`). If the two versions differ, the German one above counts.

## In short

Pocket Spectra has no user account, no advertising, no usage statistics, and uploads no crash
reports. The project runs no server of its own and receives no data from you. All decoders run on
the device, and everything works without the internet. The app goes online only for the requests
to third-party services listed below.

## Who is responsible

Pocket Spectra is free software by Krypt0pr0xy:
<https://github.com/Krypt0pr0xy/PocketSpectra>. Privacy questions:
<https://github.com/Krypt0pr0xy/PocketSpectra/issues> (public; do not write anything personal
there).

## What is stored on the device

All of the following is in the app's private storage (the offline maps in the app's own folder on
shared storage, `Android/data/app.pocketspectra`, which for example a computer connected over USB
can see) and does not leave the device by itself:

- settings, including the last position used, the address of an rtl_tcp server you entered, your own
  tile server, and the names and keys of the LoRa channels you added,
- memory channels, recordings (audio and raw data), received pictures and decoder logs (for
  example the pager log), the last values of radio sensors while the sensor widget is on the
  home screen,
- downloaded data: map tiles (a cache of at most 150 MB), offline maps, satellite orbital
  elements, aircraft details,
- the app's log and, after a crash, its cause.

The app takes no part in Android's backup and device-to-device transfer: none of this is backed
up to a cloud. You delete everything by clearing the app's data in the Android settings or by
uninstalling the app; recordings can also be deleted one by one in the app.

Something is passed on only when you tap "Share" (a recording, a picture, the text of RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, MT63 or NAVTEX, the
memory channels, the auto recorder's report, the error report) and pick a target in Android's
share sheet. The error report contains the app's
log, crash causes and details of the phone and the stick, but no position, no server addresses
and no received messages.

## Location

Your position stays on the device. The app asks for the approximate location only, namely when
ADS-B, APRS, LoRa, sondes, FT8 or AIS start, on "Go to my location" on a map and on "Locate" on the
satellite page; without the permission everything goes on, only without a position.

Once you have given the permission, the app reads the phone's last known position (without
determining it anew) when ADS-B, APRS, LoRa, sondes, FT8 and AIS start, when the satellite page opens
and for the auto recorder's recordings of satellite passes, and stores it in the settings. It is
determined anew only when you tap "Go to my location" on a map, once, through the phone's location
service (which may go online itself, depending on its settings). "Locate" on the satellite page
takes the last known position. You can also enter the position by hand; the app then uses that
one until you tap "Locate".

## Internet access

With each request the service sees, as with any internet access, your IP address and the
identifier "PocketSpectra-Android" (no device model, no Android version). What the service does
with that is covered by its own privacy policy.

| Service | When | What is sent |
|---|---|---|
| tile.openstreetmap.org (or the tile server from Settings → Maps) | while a map is open | which part of the map is shown |
| celestrak.org | when the satellite page is opened and the stored orbital elements are older than 12 hours, likewise when the auto recorder plans or starts a program with a satellite, and on "Update" | the groups "amateur", "weather", "stations" and "cubesat", plus single catalogue numbers of known satellites missing from them |
| download.mapsforge.org | when you open the list of offline maps or download a map | which map is downloaded |
| www.dxsummit.fi | **only if you switch the fetch on** under Extras → DX-Cluster (off by default); then every 2 minutes while the page or the "DX-Spots" layer is shown | only the request for the latest spots; no call sign, no location, no login |
| adsbdb.com | **only if you switch the lookup on** on the aircraft page (off by default) | the 24-bit address (ICAO hex code) and the callsign of every received aircraft; from these, roughly where your receiver is can be worked out |
| the photo address that adsbdb.com names, otherwise planespotters.net | as above, for the photo | the photo address; to planespotters.net the ICAO address |
| the rtl_tcp server you enter or tap in the search | while receiving over the network | control commands for the stick (frequency, gain); the server may be outside your own network |
| raw.githubusercontent.com and github.com | **only in the test build from the `apk` branch**, not in the edition for F-Droid, Google Play and the GitHub releases: when you tap "Check for updates" or "Check for updates at start" is on | the request for the newest version; the package only after "Install" |

In your own local network the app searches for rtl_tcp servers once at a start without a stick,
and when you press the button. This search does not leave the local network.

Three places open the browser on a tap, which then goes online itself: "Pulses online" in the
signal analysis (triq.org; the signal's pulse data is in the address), the credit under an
aircraft photo from planespotters.net (the photo's page) and the addresses under Settings → About →
"Licences and source code" (project pages).

The same list is in the app under Settings → About ("Internet access").

## Permissions

- **Internet, network state and change network state:** for the requests above and a stick in
  the network (Android requires "change network state" for the foreground service with an rtl_tcp
  server; the app changes no settings with it).
- **Wi-Fi multicast:** for the search for rtl_tcp servers in the local network (Android 13 and
  older).
- **Approximate location:** see "Location" above.
- **Notifications, foreground service, wake lock:** so that reception goes on with the screen
  off.
- **Exact alarms, start after boot:** for scheduled recordings.
- **Install packages:** only in the test build from the `apk` branch, for the in-app update.

The app asks for no access to contacts, camera, microphone, photos or files.

## Received radio signals

What the app receives and decodes stays on the device, except for the aircraft lookup and "Pulses
online" (see above). Radio signals can contain other people's data. What you may do with them is
set by the law where you use the app; that is your responsibility
([RECHTSLAGE.md](RECHTSLAGE.md), in German).

## Children

The app is not directed at children and collects data from no one.

## Changes

This page changes together with the app. Earlier versions are in the
[history](https://github.com/Krypt0pr0xy/PocketSpectra/commits/main/docs/PRIVACY.md).
