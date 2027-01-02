// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.data.Licenses
import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// "Über" dialog: version, purpose, privacy notes and the list of third-party components with licences.

/** A row of the short list: entries of assets/licenses.json (the first one gives the name), what the app uses them for. */
private data class Component(val ids: List<String>, val name: String, val use: String)

private fun with(name: String, parts: String) = tr("{0} (mit {1})", name, parts)

/**
 * Third-party code shipped in the app (sources in third_party/, see docs/THIRD_PARTY.md), in short.
 * The licence tags come from assets/licenses.json; "Lizenzen und Quellcode" shows every entry in full.
 */
private val COMPONENTS get() = listOf(
    Component(listOf("rtl-sdr"), tr("librtlsdr (Osmocom)"), tr("Treiber für RTL2832U-Sticks")),
    Component(listOf("libusb"), "libusb", tr("USB-Zugriff")),
    Component(listOf("welle.io", "faad2", "mpg123", "kiss_fft", "fec", "portaudio-ringbuffer"), with("welle.io", "FAAD2, mpg123, KISS FFT, libfec"), "DAB+"),
    Component(listOf("rtl_433", "mongoose", "jsmn", "microtar"), with("rtl_433", "Mongoose, jsmn, microtar"), tr("Funksensoren, Signalanalyse")),
    Component(listOf("dump1090"), tr("dump1090-fa (FlightAware)"), "ADS-B"),
    Component(listOf("multimon-ng", "cjson"), with("multimon-ng", "cJSON"), "POCSAG, FLEX"),
    Component(listOf("meteor_demod", "meteor_decode"), tr("meteor_demod, meteor_decode"), tr("Meteor-LRPT")),
    Component(listOf("robot36"), tr("Robot36 (xdsopl)"), "SSTV"),
    Component(listOf("mbelib"), "mbelib", tr("Sprachdekodierung DMR/dPMR (AMBE+2)")),
    Component(listOf("ft8_lib", "kiss_fft-ft8"), with("ft8_lib", "KISS FFT"), "FT8, FT4"),
    Component(listOf("js8call"), "JS8Call", "JS8"),
    Component(listOf("q65"), tr("Q65-Code (WSJT-X)"), "Q65"),
    Component(listOf("wsjtx-msk144"), "WSJT-X", "MSK144"),
    Component(listOf("wsjtx-fst4"), "WSJT-X", "FST4, FST4W"),
    Component(listOf("codec2", "kiss_fft-codec2"), with("Codec 2", "KISS FFT"), tr("Sprachdekodierung M17 (Codec 2)")),
    Component(listOf("libcxx"), "LLVM libc++", tr("C++-Laufzeitbibliothek")),
    Component(listOf("osmdroid"), "osmdroid", tr("Karten")),
    Component(listOf("osmdroid-mapsforge", "mapsforge", "androidsvg"), with("osmdroid-mapsforge, mapsforge", "AndroidSVG"), tr("Offline-Karten")),
    Component(listOf("coil", "okhttp", "accompanist"), with("Coil", "OkHttp, Okio, Accompanist"), tr("Flugzeugfotos")),
    Component(listOf("androidx", "kotlin", "listenablefuture"), tr("AndroidX, Jetpack Compose, Kotlin"), tr("Oberfläche")),
)

/** Licence tag of a row: the SPDX expression of a single entry, or every licence of the entries named. */
private fun Component.license(l: Licenses?): String {
    val c = ids.mapNotNull { l?.component(it) }
    return if (c.size == 1) c[0].license else c.flatMap { it.licenseIds }.distinct().joinToString(", ")
}

/** External data and services (shown with their licence/attribution). */
private val DATA get() = listOf(
    tr("Karten © OpenStreetMap-Mitwirkende (ODbL), Kacheln von tile.openstreetmap.org"),
    tr("Offline-Straßenkarten: download.mapsforge.org (© OpenStreetMap-Mitwirkende)"),
    tr("Grundkarte: Natural Earth (gemeinfrei)"),
    tr("Airlines: OpenFlights (Open Database License 1.0, opendatacommons.org/licenses/odbl/1-0)"),
    tr("Flugzeugtyp, Kennzeichen, Route: adsbdb.com; Fotos von der Adresse, die adsbdb.com nennt"),
    tr("Satelliten-Bahndaten: CelesTrak"),
    tr("Amateurfunk-Bandplan: Bandplan DL von Max Sammet, DM6AX (MIT), bandplan-dl.sammet.me"),
    tr("DX-Cluster-Spots: DX Summit (dxsummit.fi, OH8X)"),
    tr("Amateurfunk-Satelliten und ihre Sender: SatNOGS DB, Libre Space Foundation (CC BY-SA 4.0, creativecommons.org/licenses/by-sa/4.0)"),
)

private data class Service(val host: String, val use: String, val contacted: String)

/** Every internet access of the app: host, purpose, and when it happens and what is sent. */
private val SERVICES get() = listOf(
    Service(
        "tile.openstreetmap.org", tr("Kartenkacheln"),
        tr("Solange eine Karte geöffnet ist und Internet da ist. Übertragen wird der angezeigte Kartenausschnitt. Anderer Server: Einstellungen → Karten."),
    ),
    Service(
        "celestrak.org", tr("Satelliten-Bahndaten"),
        tr("Beim Öffnen von Digital → Satelliten, wenn die gespeicherten Bahndaten älter als 12 Stunden sind, ebenso wenn der Auto-Recorder ein Programm mit Satellit plant oder startet, und über „Abgleichen“. Abgefragt werden die Satellitengruppen (Amateurfunk, Wetter, Stationen, Cubesats) und einzeln die Katalognummern bekannter Satelliten, die darin fehlen."),
    ),
    Service(
        "www.dxsummit.fi", tr("DX-Cluster-Spots"),
        tr("Ausgeschaltet, bis du unter Extras → DX-Cluster den Abruf einschaltest. Dann alle 2 Minuten, solange die Seite oder die Ebene „DX-Spots“ zu sehen ist. Übertragen wird nur die Anfrage selbst: kein Rufzeichen, kein Standort, keine Anmeldung."),
    ),
    Service(
        "adsbdb.com", tr("Flugzeugtyp, Kennzeichen, Route"),
        tr("Ausgeschaltet, bis du es im Tab ADS-B einschaltest. Dann für jedes empfangene Flugzeug, auch im Hintergrund. Übertragen werden die 24-Bit-Adresse (ICAO-Hexcode) und das Rufzeichen."),
    ),
    Service(
        tr("Fotoserver, den adsbdb.com nennt"), tr("Flugzeugfotos"),
        tr("Nur bei eingeschalteter Flugzeugabfrage, wenn du die Details eines Flugzeugs mit Foto öffnest."),
    ),
    Service(
        "download.mapsforge.org", tr("Offline-Straßenkarten"),
        tr("Wenn du die Liste der Offline-Karten öffnest (Dateigrößen) und wenn du eine Karte herunterlädst."),
    ),
    Service(
        "triq.org", tr("Pulsanzeige der Signalanalyse"),
        tr("Nur wenn du „Pulse online“ antippst: der Browser öffnet die Seite, die Pulsdaten stehen in der Adresse."),
    ),
    Service(
        tr("Projektseiten"), tr("Quellcode und Komponenten"),
        tr("Nur wenn du unter „Lizenzen und Quellcode“ eine Adresse antippst: der Browser öffnet die Seite."),
    ),
    Service(
        "rtl_tcp", tr("Stick im Netzwerk"),
        tr("Der Server, den du in den Einstellungen einträgst oder aus der Suche antippst. Die Suche fragt die Adressen deines lokalen Netzes (WLAN oder Ethernet, nur private Netze) nach rtl_tcp ab: einmal, wenn die App ohne Stick startet, und wenn du „Server im Netzwerk suchen“ antippst. Sie verbindet nie von selbst."),
    ),
) + listOfNotNull(updateService()?.let { (host, use, contacted) -> Service(host, use, contacted) })

/** "Über Pocket Spectra": version, licence, components, data sources, privacy. */
@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val lic = rememberLicenses()
    var licenses by remember { mutableStateOf(false) }
    val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    FullScreenDialog(onDismiss) {
        Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier.fillMaxHeight().widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Pocket Spectra", fontSize = Type.Display, fontWeight = FontWeight.Bold)
                            Text(tr("Version {0}", version), color = TextDim, fontSize = Type.Label)
                        }
                        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, tr("Schließen")) }
                    }
                    Text(
                        tr("Funkempfänger für RTL-SDR-Sticks am USB-Anschluss oder im Netzwerk. Funktioniert ohne Internet."),
                        fontSize = Type.Body,
                    )
                    SectionTitle(tr("Lizenz"))
                    Text(appLicenseSentence(lic), fontSize = Type.Label, color = TextDim)
                    OutlinedButton(onClick = { licenses = true }) { Text(tr("Lizenzen und Quellcode")) }
                    Text(
                        tr("Eigene Decoder in der App: Radio-DSP mit RDS, automatischer UKW-Bandbreite, Stereo-Überblendung, Rauschunterdrückung, Auto-Feinabstimmung und Stick-Kalibrierung, AIS, ACARS, VDL2, APRS-Auswertung, Packet Radio mit 9600 Bd (G3RUH), Radiosonden (RS41, DFM, M10, M20), DMR, dPMR, D-STAR, System Fusion, M17, die Netzanzeigen für TETRA, Tetrapol und P25, NOAA-APT, Morse, RTTY, PSK31, NAVTEX, LoRa (Meshtastic, MeshCore, LoRa-APRS), Wetterfax, DCF77, rtl_tcp-Anbindung und der Antennenrechner. Zum Abgleich von Konstanten und Rahmenaufbau wurden dumpvdl2, dsd-fme, SDRTrunk, OP25, tetrapol-kit, MMDVM/MMDVMHost, ircDDBGateway, libm17 und die Sonden-Decoder von rs1729 gelesen (keines davon ist enthalten)."),
                        fontSize = Type.Label, color = TextDim,
                    )
                    SectionTitle(tr("Enthaltene Software"))
                    COMPONENTS.forEach { c ->
                        Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                            // the licence under the name: several tags do not fit beside it
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text(c.name, fontSize = Type.Body, fontWeight = FontWeight.SemiBold)
                                Text(c.use, fontSize = Type.Caption, color = TextDim)
                                Text(c.license(lic), fontSize = Type.Caption, color = Accent)
                            }
                        }
                    }
                    SectionTitle(tr("Daten und Dienste"))
                    DATA.forEach { Text("• $it", fontSize = Type.Label, color = TextDim) }
                    SectionTitle(tr("Internetzugriffe"))
                    Text(
                        tr("Die App nutzt das Internet und das lokale Netz nur für das Folgende; wann, steht bei jedem Eintrag. Der jeweilige Dienst sieht dabei deine IP-Adresse."),
                        fontSize = Type.Label, color = TextDim,
                    )
                    SERVICES.forEach { s ->
                        Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text("${s.host} · ${s.use}", fontSize = Type.Body, fontWeight = FontWeight.SemiBold)
                                Text(s.contacted, fontSize = Type.Caption, color = TextDim)
                            }
                        }
                    }
                    SectionTitle(tr("Datenschutz"))
                    Text(
                        tr("Pocket Spectra hat kein Konto, keine Werbung und keine Statistik. Empfangene Daten bleiben auf dem Gerät, ausgenommen das, was oben unter „Internetzugriffe“ als gesendet genannt ist; die Flugzeugabfrage ist ausgeschaltet, bis du sie einschaltest. Dein Standort (Satelliten, Entfernungen, Karten) bleibt auf dem Gerät; neu bestimmt nur über „Zum eigenen Standort“ auf einer Karte, einmal per Standortdienst des Geräts (der dafür online gehen kann)."),
                        fontSize = Type.Label, color = TextDim,
                    )
                    SectionTitle(tr("Rechtliches"))
                    Text(
                        tr("Viele Länder verbieten, Aussendungen abzuhören oder zu dekodieren, die nicht für dich bestimmt sind. Auch wo der Empfang selbst nicht verboten ist, darfst du solche Aussendungen oft weder verwenden noch weitergeben. Einzelne Länder verlangen für den Empfang bestimmter Frequenzen eine Genehmigung, Frankreich etwa für Frequenzen, die der Landesverteidigung oder der öffentlichen Sicherheit zugewiesen sind. Für die Einhaltung der Gesetze am Ort der Nutzung bist allein du verantwortlich. Dieser Hinweis ist keine Rechtsberatung und sagt nicht, dass eine Nutzung erlaubt ist."),
                        fontSize = Type.Label, color = TextDim,
                    )
                    Text(
                        tr("In Deutschland darfst du mit einem Funkempfänger nur Nachrichten abhören oder in vergleichbarer Weise zur Kenntnis nehmen (zum Beispiel als dekodierten Text), die für dich, für Funkamateure, für die Allgemeinheit oder für einen unbestimmten Personenkreis bestimmt sind, etwa Rundfunk und Amateurfunk (§ 5 Abs. 1 TDDDG); bei anderen Nachrichten ist das strafbar (§ 27 Abs. 1 Nr. 1 TDDDG). Den Inhalt anderer Nachrichten und die Tatsache ihres Empfangs darfst du niemandem mitteilen, auch wenn du sie unbeabsichtigt empfangen hast; auch das ist strafbar (§ 5 Abs. 2, § 27 Abs. 1 Nr. 2 TDDDG). Unabhängig davon stellt § 201 Abs. 1 Nr. 1 StGB unter Strafe, unbefugt das nichtöffentlich gesprochene Wort eines anderen auf einen Tonträger aufzunehmen."),
                        fontSize = Type.Label, color = TextDim,
                    )
                    Text(
                        tr("Einzelheiten zu elf europäischen Ländern, mit den Fundstellen in den Gesetzen: Datei docs/RECHTSLAGE.md im Quellcode (siehe „Lizenzen und Quellcode“)."),
                        fontSize = Type.Label, color = TextDim,
                    )
                    Spacer(Modifier.padding(8.dp))
                }
            }
        }
    }
    if (licenses) LicensesDialog { licenses = false }
}
