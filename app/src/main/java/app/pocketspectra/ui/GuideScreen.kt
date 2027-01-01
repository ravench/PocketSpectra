// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.i18n.tr

/** One topic of the guide: a card that opens to its steps and an optional tip. */
internal class GuideTopic(val key: String, val icon: ImageVector, val title: String, val teaser: String, val steps: List<String>, val tip: String? = null)

/** A group of topics with its heading. */
internal class GuideSection(val title: String, val topics: List<GuideTopic>)

/** The guide's content: short and in the order a new user needs it (the long manual stays in docs/). */
internal fun guideSections(): List<GuideSection> = listOf(
    GuideSection(tr("Erste Schritte"), listOf(
        GuideTopic("stick", Icons.Default.Usb, tr("Stick anschließen"), tr("RTL-SDR-Stick per USB-OTG ans Handy"), listOf(
            tr("Den Stick über einen OTG-Adapter ans Handy stecken."),
            tr("Die Frage, ob Pocket Spectra den Stick benutzen darf, mit OK beantworten. Oben steht dann „Stick bereit“."),
            tr("Trennt das Handy den Stick nach einigen Minuten: die OTG-Abschaltung und die Akku-Optimierung für die App ausschalten."),
            tr("Der Empfang läuft im Hintergrund weiter. „Stopp“ in der Benachrichtigung beendet ihn."),
        ), tr("Kurzwelle unter 24 MHz geht mit dem V4 oder beim V3 mit „Direct Sampling“.")),
        GuideTopic("net", Icons.Default.Router, tr("Stick im Netzwerk"), tr("Ein Stick an einem anderen Rechner (rtl_tcp)"), listOf(
            tr("Einstellungen → Stick-Anschluss → „Netzwerk (rtl_tcp)“ wählen."),
            tr("„Server im Netzwerk suchen“ tippen oder IP-Adresse und Port eintragen."),
            tr("„Verbinden“ tippen. Alle Funktionen arbeiten dann wie mit dem Stick am Handy."),
        ), tr("rtl_tcp nur im eigenen Netz betreiben, nie offen ins Internet.")),
        GuideTopic("layout", Icons.Default.Apps, tr("Aufbau der App"), tr("Analog, Digital, Favoriten und Extras"), listOf(
            tr("Analog: der Empfänger für alle Bänder, mit Spektrum, Speicher und Scanner."),
            tr("Digital: alle Decoder nach Frequenz geordnet, z. B. DAB+, ADS-B, Pager und Satelliten."),
            tr("Der Stern legt einen Decoder oder ein Band unten als Favorit ab (höchstens drei)."),
            tr("Extras: Bandplan, Antennen, Aufnahmen, Schnellwahl, Auto-Recorder, DX-Cluster und diese Anleitung."),
        )),
    )),
    GuideSection(tr("Empfangen"), listOf(
        GuideTopic("tune", Icons.Default.Radio, tr("Radio hören"), tr("Frequenz einstellen und starten"), listOf(
            tr("▶ unter dem Spektrum startet, ■ stoppt."),
            tr("Auf die große Frequenz tippen und eintippen, einzelne Ziffern hoch- oder runterwischen oder mit ‹ › einen Schritt weiter."),
            tr("Im Spektrum auf ein Signal tippen oder seitlich ziehen; zwei Finger zoomen."),
            tr("Passt die Modulation nicht zum Band, schlägt die App die richtige vor."),
        ), tr("Die Rauschsperre (Squelch) hält den Ton stumm, bis ein Signal über der Schwelle liegt.")),
        GuideTopic("memory", Icons.Default.Search, tr("Speicher und Scanner"), tr("Kanäle merken und Bänder absuchen"), listOf(
            tr("Das Lesezeichen neben der Modulation speichert Frequenz und Modulation."),
            tr("„Scanner“ sucht das Spektrum, den Speicher, ein Band oder einen freien Bereich ab."),
            tr("Bei einem Fund: Weiter, Halten, Sperren oder Stopp. Treffer lassen sich speichern."),
        )),
        GuideTopic("layers", Icons.Default.Layers, tr("Ebenen im Spektrum"), tr("Bandplan, CB, PMR446 und DX-Spots einblenden"), listOf(
            tr("Der Knopf mit den Lagen oben rechts im Spektrum blendet Ebenen ein."),
            tr("Zur Wahl stehen der Amateurfunk-Bandplan DL, CB, PMR446, Freenet, LPD, Seefunk und die DX-Spots."),
            tr("Die Auswahl gilt auch unter Einstellungen → „Ebenen im Spektrum“."),
        )),
        GuideTopic("digital", Icons.Default.Sensors, tr("Digitale Decoder"), tr("Text, Bilder und Daten aus dem Äther"), listOf(
            tr("Unter Digital den Bereich wählen (z. B. VHF) und dann den Decoder."),
            tr("Frequenz antippen, wo sie frei wählbar ist; sonst ist sie fest."),
            tr("SSTV- und Faxbilder werden mit Frequenz und Zeit gespeichert."),
        ), tr("Viele Decoder brauchen ein sauberes Signal: SNR oben grün (ab 15 dB) ist ideal.")),
        GuideTopic("adsb", Icons.Default.FlightTakeoff, tr("Flugzeuge (ADS-B)"), tr("Flugzeuge auf der Karte"), listOf(
            tr("Unter Digital „ADS-B“ starten; die Flugzeuge erscheinen auf der Karte."),
            tr("Ein Flugzeug antippen zeigt Rufzeichen, Höhe, Kurs und Geschwindigkeit."),
            tr("Eine kurze Antenne (etwa 7 cm pro Element) möglichst hoch und frei aufstellen."),
        )),
        GuideTopic("sat", Icons.Default.SatelliteAlt, tr("Satelliten"), tr("Überflüge, Bilder und Doppler"), listOf(
            tr("Den Standort setzen; die App berechnet die nächsten Überflüge."),
            tr("„Jetzt empfangen“ startet einen laufenden Überflug, die Frequenz folgt dem Doppler."),
            tr("Ein künftiger Überflug lässt sich im Auto-Recorder planen."),
            tr("„Abgleichen“ bei den Bahndaten holt aktuelle Daten (Internet nötig)."),
        )),
    )),
    GuideSection(tr("Extras"), listOf(
        GuideTopic("autorec", Icons.Default.Schedule, tr("Auto-Recorder"), tr("Programme, die zu einer Zeit von selbst starten"), listOf(
            tr("Ein Programm besteht aus Schritten: Analog, ein Decoder oder ein Satellit, je für einige Minuten."),
            tr("Start von Hand, zu einer Uhrzeit (auch täglich) oder bei einem Überflug."),
            tr("Eine Minute vor dem Start fragt die App, wenn du gerade etwas empfängst: „Überspringen“ lässt diesen einen Start aus."),
            tr("Am Ende steht ein Bericht mit allem, was empfangen wurde, Bilder eingeschlossen."),
        ), tr("Geplante Programme bleiben auch nach einem Update oder Neustart geplant.")),
        GuideTopic("rec", Icons.Default.FiberManualRecord, tr("Aufnahmen"), tr("Ton und Rohsignal aufnehmen und abspielen"), listOf(
            tr("Der rote Punkt nimmt den Ton als WAV auf; das Rohsignal nimmt alles vom Stick auf."),
            tr("▶ spielt ein Rohsignal ab, als wäre der Stick angeschlossen."),
            tr("Teilen schickt die Datei an andere Apps."),
        ), tr("Rohsignale sind groß: das Radio braucht etwa 230 MB pro Minute.")),
        GuideTopic("antenna", Icons.Default.SettingsInputAntenna, tr("Antennenrechner"), tr("Die richtige Länge für jede Frequenz"), listOf(
            tr("Frequenz eingeben oder aus der Schnellwahl wählen."),
            tr("Die App rechnet Dipol, Groundplane, 5/8 λ, V-Dipol, J-Pole und Koax-Viertelwelle."),
            tr("Lieber etwas länger zuschneiden und dann kürzen."),
        )),
        GuideTopic("dx", Icons.Default.Public, tr("DX-Cluster"), tr("Wer gerade wo gehört wird"), listOf(
            tr("„Spots abrufen“ einschalten; die App holt die Spots alle 2 Minuten."),
            tr("Ein Spot antippen stellt seine Frequenz im Radio ein."),
            tr("Die App liest nur; sie sendet nichts an den Cluster."),
        )),
    )),
    GuideSection(tr("Hilfe"), listOf(
        GuideTopic("settings", Icons.Default.Tune, tr("Wichtige Einstellungen"), tr("Gain, Frequenzkorrektur, Darstellung"), listOf(
            tr("Verstärkung „Automatisch“ ist für den Anfang richtig; bei starken Sendern in der Nähe einen kleineren Wert wählen."),
            tr("Liegen Sender neben der Anzeige: kurz UKW mit RDS oder DAB+ hören, die App kalibriert sich selbst."),
            tr("Darstellung: Stil, hell oder dunkel und „Auch kopfüber drehen (180°)“."),
        )),
        GuideTopic("trouble", Icons.Default.Build, tr("Probleme und Lösungen"), tr("Kein Stick, nur Rauschen, verzerrt"), listOf(
            tr("„Kein Stick“: OTG einschalten, anderen Adapter probieren, „Erneut suchen“ tippen."),
            tr("Nur Rauschen: Antenne auf die Frequenz abstimmen, ans Fenster oder nach draußen gehen."),
            tr("UKW verzerrt, viele Geistersignale: die Verstärkung verringern."),
            tr("Die App stürzt ab: Einstellungen → „Fehlerbericht teilen“."),
        )),
        GuideTopic("law", Icons.Default.Gavel, tr("Rechtliches"), tr("Was du hören und weitergeben darfst"), listOf(
            tr("Viele Länder verbieten, Aussendungen abzuhören, die nicht für dich bestimmt sind."),
            tr("Auch wo der Empfang erlaubt ist, darfst du den Inhalt oft weder verwenden noch weitergeben."),
            tr("Mehr dazu in den Einstellungen unter „Über“."),
        )),
    )),
)

/** Whether [t] matches the search [q] (title, teaser, steps or tip; case ignored). */
internal fun GuideTopic.matches(q: String): Boolean {
    val s = q.trim()
    if (s.isEmpty()) return true
    return (listOf(title, teaser) + steps + listOfNotNull(tip)).any { it.contains(s, ignoreCase = true) }
}

/** Extras → Anleitung: the topics as cards that open; a search narrows them down. */
@Composable
fun GuideScreen(initiallyOpen: String = "") {
    var query by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val sections = guideSections().map { s -> GuideSection(s.title, s.topics.filter { it.matches(query) }) }.filter { it.topics.isNotEmpty() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(tr("Kurz erklärt: Thema antippen zum Aufklappen."), color = TextDim, fontSize = Type.Caption)
        }
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text(tr("Thema suchen")) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, tr("Suche leeren")) }
                },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "guide-search" },
            )
        }
        if (sections.isEmpty()) item {
            Text(tr("Nichts gefunden."), color = TextDim, modifier = Modifier.padding(top = 16.dp))
        }
        sections.forEach { s ->
            item(key = "h-" + s.title) {
                Text(s.title, color = Accent, fontWeight = FontWeight.SemiBold, fontSize = Type.Label, modifier = Modifier.padding(top = 8.dp))
            }
            items(s.topics, key = { it.key }) { t ->
                // a search shows every hit open
                val expanded = open == t.key || query.isNotBlank()
                TopicCard(t, expanded) { open = if (open == t.key) "" else t.key }
            }
        }
    }
}

@Composable
private fun TopicCard(t: GuideTopic, expanded: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).background(AccentDim, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(t.icon, null, tint = TextMain, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(t.title, fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
                    Text(t.teaser, color = TextDim, fontSize = Type.Caption)
                }
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null, tint = TextDim)
            }
            AnimatedVisibility(expanded) {
                Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    t.steps.forEachIndexed { i, step ->
                        Row {
                            Box(Modifier.size(20.dp).background(Surface1, CircleShape), contentAlignment = Alignment.Center) {
                                Text("${i + 1}", fontSize = Type.Caption, color = TextDim)
                            }
                            Text(step, fontSize = Type.Body, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    t.tip?.let {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp).background(Surface1, RoundedCornerShape(Corner.S)).padding(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(Icons.Default.Lightbulb, null, tint = Warn, modifier = Modifier.size(16.dp))
                            Text(it, fontSize = Type.Caption, color = TextDim, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
            }
        }
    }
}
