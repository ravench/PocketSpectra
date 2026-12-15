# Pocket Spectra für Linux (Debian, Ubuntu, Raspberry Pi OS)

Die Linux-Ausgabe ist dieselbe App wie auf Android. Bedienung, Empfangsfunktionen, Decoder und Engine sind dieselben (was anders ist, steht unter „Unterschiede zu Android“), nur die Fensteroberfläche läuft mit Compose Desktop statt auf Android.

## Installieren

Ab dem ersten Versions-Tag mit Linux-Build hängt das passende Paket an den [Releases](https://github.com/Krypt0pr0xy/PocketSpectra/releases); bis dahin selbst bauen (siehe unten):

| Rechner | Paket |
|---|---|
| PC/Laptop (64 Bit, Intel/AMD) | `pocketspectra_<version>_amd64.deb` |
| Raspberry Pi 4/5 (Raspberry Pi OS 64 Bit) | `pocketspectra_<version>_arm64.deb` |

```sh
sudo apt install ./pocketspectra_<version>_amd64.deb
```

Danach findet sich Pocket Spectra im Startmenü (je nach Oberfläche unter *Multimedia* oder *Amateurfunk*). Im Terminal startet es mit `pocketspectra`.

Voraussetzung ist Debian 12, Raspberry Pi OS (Bookworm), Ubuntu 24.04 oder neuer. Java muss nicht installiert sein, das Paket bringt seine eigene Laufzeit mit.

## Stick

Das Paket richtet den Zugriff auf den RTL-SDR-Stick ein:

- Eine udev-Regel (`/usr/lib/udev/rules.d/60-pocketspectra.rules`) gibt dem angemeldeten Benutzer den Stick frei. Ohne Desktop-Sitzung, etwa per SSH auf dem Pi, gilt die Freigabe für die Gruppe `plugdev`.
- Die Kernel-Treiber für DVB-T (`dvb_usb_rtl28xxu`, `rtl2832_sdr`, `rtl2832`, `r820t`) werden für das ganze System gesperrt (`/etc/modprobe.d/pocketspectra-blacklist.conf`), sonst belegt der Fernsehtreiber den Stick; `dvb_usb_rtl28xxu` wird bei der Installation gleich entladen. Danach geht Fernsehen (DVB-T) an diesem Rechner mit keinem Stick mehr, der diese Treiber braucht, auch nicht mit anderen DVB-T-Sticks mit diesen Chips. Die Datei bleibt nach `apt remove` liegen und verschwindet erst mit `apt purge`. Ist der Treiber noch geladen, löst die App ihn beim Öffnen vom Stick.

Ein Stick, der vor der Installation angesteckt war, kann einmal ab- und wieder angesteckt werden müssen. Ein rtl_tcp-Server im Netz geht ebenso wie auf Android (Einstellungen → Stick-Anschluss).

## Unterschiede zu Android

- Kein Hintergrunddienst: Der Empfang läuft, solange das Fenster offen ist.
- Kein Update in der App. Neue Versionen gibt es als neues Paket unter Releases.
- Ton über PulseAudio oder PipeWire.
- Kein Standortdienst: Den eigenen Standort (Entfernungen, Überflüge, Knopf „Zum eigenen Standort“ auf den Karten) von Hand eintragen.
- Offline-Straßenkarten werden unter Linux noch nicht gezeichnet; ohne Internet zeigt die Karte nur die eingebaute Grundkarte.
- „Teilen“ öffnet den Ordner der Datei im Dateimanager; Text landet in der Zwischenablage.
- Daten liegen unter `~/.local/share/pocketspectra` (Einstellungen, Aufnahmen, Karten), der Cache unter `~/.cache/pocketspectra`.

## Kommandozeile und Headless-Betrieb

Mit Argumenten startet `pocketspectra` ohne Fenster: dieselbe Empfangstechnik, dieselben Decoder, nur die Ergebnisse kommen als Zeilen ins Terminal. Das geht auch per SSH auf einem Pi ohne Bildschirm.

```sh
pocketspectra functions                                   # alle Funktionen
pocketspectra run pager --freq 147.325M --secs 60         # 60 s Funkrufe
pocketspectra run adsb --json                             # Flugzeuge als JSON-Zeilen, bis Strg+C
pocketspectra run radio --freq 103.5M --demod WFM         # UKW mit Ton, RDS als Zeilen
pocketspectra run ism --server 192.168.1.20               # Sensoren über einen rtl_tcp-Server
pocketspectra run ism --file aufnahme.cu8 --center 433.92M --rate 250000   # Rohaufnahme statt Stick
pocketspectra autorec adsb:10,pager@466.075M:10,radio@100.6M:5   # Auto-Recorder, am Ende HTML-Bericht
pocketspectra help                                        # alle Optionen
```

- **Auto-Recorder:** `autorec` nimmt die Schritte `funktion[@frequenz]:minuten` nacheinander auf (auch mit `--server`, `--name`) und gibt am Ende den Pfad des HTML-Berichts aus (im Profil `cli`, Ordner `files/autorec`). Programme mit Startzeit oder Satelliten-Überflug plant das Fenster (Extras → Auto-Recorder); dort läuft der Start, solange das Fenster offen ist.

- **Ausgabe:** Jedes neue oder geänderte Ergebnis (Sensor, Funkruf, Flugzeug, Schiff, APRS-Paket, RDS, DAB+-Zustand …) ist eine Zeile auf der Standardausgabe; mit `--json` ein JSON-Objekt je Zeile (`t`, `type`, `data`). Ein Flugzeug erscheint einmal, wenn es zum ersten Mal gehört wird.
- **Status:** Alle 10 s (`--status <n>`, 0 = aus) eine Zeile auf der Fehlerausgabe: Funktion, Stick, Mitte, Abtastrate, Pegel, Übersteuerung, Gain, SNR, Überläufe. Die Fehlerausgabe enthält auch das Protokoll.
- **Dauer:** `--secs <n>` beendet nach n Sekunden; ohne läuft es bis Strg+C oder SIGTERM (Headless-Betrieb, z. B. als systemd-Dienst). Eine Rohaufnahme (`--file`) wird einmal abgespielt.
- **Frequenzen:** `147.325M`, `145800k`, `1.09G` oder Hz; eine Zahl unter 100 000 gilt als MHz.
- **Einstellungen:** Die Kommandozeile hat ein eigenes Profil (`~/.local/share/pocketspectra/cli`), beim ersten Start eine Kopie der Fenster-Einstellungen (Frequenzkorrektur, Gain, Stick). So ändert ein Testlauf nichts am Fenster. `--shared-settings` nimmt die Einstellungen des Fensters.
- **Gain:** `--gain auto` oder ein fester Wert in dB, `--gain-control app|stick` wählt bei „Automatisch“, wer regelt; beides gilt nur für diesen Lauf. Beim Radio zeigt die Statuszeile auch die RDS-Blöcke (alle / fehlerfrei).
- **Ton:** Radio, DAB+ und Sprechfunk spielen Ton über PulseAudio/PipeWire; `--mute` schaltet ihn ab. Ohne Tonausgabe (Server) läuft der Empfang trotzdem.
- Noch nicht in der Kommandozeile: Wettersatelliten (APT, LRPT), DCF77.

Headless als Dienst, Beispiel `/etc/systemd/system/pocketspectra-adsb.service`:

```ini
[Unit]
Description=Pocket Spectra ADS-B
After=network-online.target

[Service]
ExecStart=/usr/bin/pocketspectra run adsb --json --status 60
StandardOutput=append:/var/log/pocketspectra-adsb.jsonl
User=pi
Restart=always

[Install]
WantedBy=multi-user.target
```

## Selbst bauen

Auf dem Rechner, für den das Paket sein soll (amd64 oder arm64):

```sh
sudo apt install build-essential cmake pkg-config libpulse-dev dpkg-dev openjdk-21-jdk   # Debian 13, Ubuntu 24.04; unter Debian 12 / Bookworm JDK 21 von Adoptium (Paket temurin-21-jdk) installieren
scripts/build-linux.sh        # -> build/linux/pocketspectra_<version>_<arch>.deb
```

Das Skript baut die Engine (`app/src/main/cpp`, über `desktop/native`) und die Decoder rtl_433, dump1090, multimon-ng und meteor aus `third_party/`. Danach baut es die Anwendung (`desktop/`) mit eigener Java-Laufzeit und packt alles in ein .deb.

Zum Entwickeln ohne Paket: `desktop/native` mit CMake nach `build/linux-native` bauen, die Decoder nach `build/linux-tools` legen, dann `cd desktop && ../gradlew -p . runLocal` (Kommandozeile: `runLocal --args='run adsb --secs 30'`). Tests der Linux-Ausgabe: `cd desktop && ../gradlew -p . test`.

Der Workflow `.github/workflows/linux.yml` baut beide Pakete bei jedem Versions-Tag `v*` in Debian 12 und hängt sie an das GitHub-Release.

## Aufbau

- `desktop/build.gradle.kts` übersetzt den Kotlin-Code der App (`app/src/main/java`) für den Desktop. Ausgenommen sind die wenigen Android-Dateien, die `desktop/src/main/kotlin` mit gleichem Namen und gleicher Schnittstelle ersetzt: Hauptfenster, USB-Suche über sysfs, Netzwerksuche über Avahi, Karte, Standort (ohne Standortdienst), Hintergrunddienst.
- `desktop/src/shim/kotlin` enthält schlanke Gegenstücke der benutzten Android-Klassen (Context, SharedPreferences, Bitmap, Canvas, Uri, …).
- `desktop/native` baut die unveränderte Engine. Anstelle von AAudio steht eine kleine Schicht auf PulseAudio, anstelle von logcat die Standardfehlerausgabe.
