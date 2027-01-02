// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** One page of the introduction. */
private class Page(val icon: ImageVector, val title: String, val body: @Composable () -> Unit)

/** Which antenna length suits which use (shown on the antenna page). */
private val ANTENNAS get() = listOf(
    tr("UKW-Radio (88–108 MHz)") to tr("ca. 75 cm"),
    tr("Flugfunk, ACARS (118–137 MHz)") to tr("ca. 55 cm"),
    tr("Wettersatelliten (137 MHz)") to tr("ca. 53 cm, V-Dipol"),
    tr("2-m-Band, ISS, Pager (145 MHz)") to tr("ca. 50 cm"),
    tr("AIS Schiffe (162 MHz)") to tr("ca. 46 cm"),
    "DAB+ (174–240 MHz)" to tr("ca. 37 cm"),
    tr("433 MHz Sensoren") to tr("ca. 17 cm"),
    tr("868 MHz Sensoren") to tr("ca. 9 cm"),
    tr("ADS-B Flugzeuge (1090 MHz)") to tr("ca. 7 cm"),
)

/** First-start introduction (also reachable from the settings). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingDialog(onDone: () -> Unit) {
    val pages = listOf(
        Page(Icons.Default.CellTower, tr("Willkommen bei Pocket Spectra")) {
            LanguagePicker()
            Para(tr("Pocket Spectra macht dein Gerät mit einem RTL-SDR-Stick zum Funkempfänger:"))
            Bullet(tr("Analog"), tr("UKW mit RDS, Flugfunk, Amateurfunk, Kurzwelle, Speicher, Scanner, CTCSS/DCS"))
            Bullet(tr("Digital"), tr("Funksensoren (433/868 MHz), DMR, dPMR, M17, D-STAR und YSF, Pager, SSTV-Bilder, Wetterfax, RTTY, PSK31, NAVTEX, LoRa (Meshtastic, MeshCore), Wettersatelliten, Schiffe (AIS), ACARS, APRS, Wetterballons, VDL2, FT8, DCF77 sowie die Netzanzeigen für TETRA, Tetrapol und P25"))
            Bullet("DAB+", tr("Digitalradio mit Senderliste, Favoriten und Slideshow"))
            Bullet("ADS-B", tr("Flugzeuge auf der Karte mit Foto und Route"))
            Bullet(tr("Extras"), tr("Bandplan und Antennenrechner – auch ohne Stick"))
            Para(tr("Tipp: Halte das Handy im Radio quer – dann siehst du das Spektrum groß."))
        },
        Page(Icons.Default.Usb, tr("Stick anschließen")) {
            Para(tr("Stick anstecken, am Handy per USB-OTG-Adapter; unter Android die Frage mit „OK“ bestätigen."))
            Para(tr("Manche Handys schalten OTG ab (z. B. Ulefone, Oppo, Realme): Einstellungen → Weitere Verbindungen → OTG."))
            Para(tr("Der Empfang läuft im Hintergrund weiter. Bricht die Verbindung kurz ab, verbindet die App selbst neu."))
            Para(tr("RTL2832U-Sticks, z. B. RTL-SDR Blog V3/V4, Nooelec. Kurzwelle unter 24 MHz: V4 oder V3 mit Direct Sampling."))
        },
        Page(Icons.Default.SettingsInputAntenna, tr("Die richtige Antenne")) {
            Para(tr("Die Teleskopantenne passt, wenn du sie auf die Frequenz einstellst. Länge je Element (genau: Extras → Antennen):"))
            ANTENNAS.forEach { (band, len) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(band, fontSize = Type.Label, modifier = Modifier.weight(1f))
                    Text(len, fontSize = Type.Label, color = Accent, fontWeight = FontWeight.SemiBold)
                }
            }
            Para(tr("Am Fenster oder draußen ist der Empfang viel besser. Ein USB-Verlängerungskabel hält Störungen des Geräts fern."))
        },
        Page(Icons.Default.CloudOff, tr("Offline und Datenschutz")) {
            Para(tr("Alles geht offline. Mit Internet zusätzlich: Kartenkacheln, Satelliten-Bahndaten und – nur wenn eingeschaltet – Flugzeugdetails. Liste: Einstellungen → Über."))
            if (app.pocketspectra.data.OFFLINE_MAPS_DRAWN) Para(tr("Für unterwegs kannst du Straßenkarten für deine Region herunterladen (Karte → „Karten“)."))
            Para(tr("Nachrichten bleiben auf dem Gerät. Fremde Aussendungen abzuhören oder weiterzugeben ist in vielen Ländern verboten; dafür bist du verantwortlich. Mehr: Einstellungen → Über."))
            Para(tr("Bei Problemen: Einstellungen → „Fehlerbericht teilen“. Den Bericht verschickst nur du selbst."))
        },
    )
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    FullScreenDialog(onDone) {
        Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.fillMaxHeight().widthIn(max = 620.dp).fillMaxWidth().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDone) { Text(tr("Überspringen")) }
                }
                HorizontalPager(pager, modifier = Modifier.weight(1f)) { i ->
                    val p = pages[i]
                    val scroll = rememberScrollState()
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                Modifier.size(72.dp).clip(CircleShape).background(Surface1).align(Alignment.CenterHorizontally),
                                contentAlignment = Alignment.Center,
                            ) { Icon(p.icon, null, tint = Accent, modifier = Modifier.size(40.dp)) }
                            Text(
                                p.title, fontSize = Type.Hero, fontWeight = FontWeight.Bold, lineHeight = 30.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            p.body()
                        }
                        MoreBelow(scroll)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                    repeat(pages.size) { i ->
                        Box(
                            Modifier.padding(end = 6.dp).size(if (i == pager.currentPage) 10.dp else 8.dp).clip(CircleShape)
                                .background(if (i == pager.currentPage) Accent else Surface2),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (pager.currentPage > 0) {
                        TextButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }) { Text(tr("Zurück")) }
                        Spacer(Modifier.width(4.dp))
                    }
                    val last = pager.currentPage == pages.lastIndex
                    Button(onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }) {
                        Text(if (last) tr("Los geht’s") else tr("Weiter"))
                    }
                }
            }
            }
        }
    }
}

/** Paragraph text. */
@Composable
private fun Para(text: String) {
    Text(text, fontSize = Type.Lead, lineHeight = 21.sp)
}

/** Bold title with explanation, used for the list of areas. */
@Composable
private fun Bullet(title: String, text: String) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = Type.Lead)
            Text(text, color = TextDim, fontSize = Type.Label)
        }
    }
}
