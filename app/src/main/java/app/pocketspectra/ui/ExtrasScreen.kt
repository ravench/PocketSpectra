// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketspectra.data.AntennaCalc
import app.pocketspectra.data.AntennaDesign
import app.pocketspectra.sdr.Radio
import java.util.Locale

/** Extras: band plan, antenna calculator (no stick needed), the recordings, the user's own quick-select entries, the auto recorder, the DX cluster spots and a short guide. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtrasScreen(onOpenRadio: () -> Unit = {}) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val a by Radio.analog.collectAsState()
    Column(Modifier.fillMaxSize()) {
        // scrollable: with a large system font the three labels do not fit into thirds of a phone
        androidx.compose.material3.SecondaryScrollableTabRow(selectedTabIndex = page, containerColor = Bg, edgePadding = 8.dp) {
            Tab(selected = page == 0, onClick = { page = 0 }, text = { Text(tr("Bandplan"), maxLines = 1, softWrap = false) })
            Tab(selected = page == 1, onClick = { page = 1 }, text = { Text(tr("Antennen"), maxLines = 1, softWrap = false) })
            Tab(selected = page == 2, onClick = { page = 2 }, text = { Text(tr("Aufnahmen"), maxLines = 1, softWrap = false) })
            Tab(selected = page == 3, onClick = { page = 3 }, text = { Text(tr("Schnellwahl"), maxLines = 1, softWrap = false) })
            Tab(selected = page == 4, onClick = { page = 4 }, text = { Text(tr("Auto-Recorder"), maxLines = 1, softWrap = false) })
            Tab(selected = page == 5, onClick = { page = 5 }, text = { Text(tr("DX-Cluster"), maxLines = 1, softWrap = false) })
            Tab(selected = page == 6, onClick = { page = 6 }, text = { Text(tr("Anleitung"), maxLines = 1, softWrap = false) })
        }
        when (page) {
            0 -> BandPlanList(a.freq, onPicked = onOpenRadio)
            1 -> AntennaCalculator()
            2 -> RecordingsScreen()
            3 -> UserPresetsScreen()
            4 -> AutoRecorderScreen()
            5 -> DxClusterScreen(onPicked = onOpenRadio)
            else -> GuideScreen()
        }
    }
}

/** Quick-pick frequencies for the antenna calculator. */
private val QUICK get() = listOf(
    tr("UKW") to "100", tr("Flugfunk") to "127", tr("Wettersat.") to "137,5", "2 m" to "145", "AIS" to "162",
    "DAB+" to "202", "433 MHz" to "433,92", "868 MHz" to "868", "ADS-B" to "1090",
).map { (name, mhz) -> name to app.pocketspectra.data.localDecimal(mhz) }  // like the field: "137.5" in English
/** Shortening factors: thin wire, tube, theoretical value. */
private val FACTORS get() = listOf(0.95 to tr("0,95 Draht"), 0.97 to tr("0,97 Rohr, Teleskop"), 1.0 to tr("1,00 ideal"))

/** Hz as MHz text for the input field ("1090", "202,928"). */
private fun mhzText(hz: Long): String =
    String.format(app.pocketspectra.i18n.I18n.locale, "%.4f", hz / 1e6).trimEnd('0').trimEnd(',', '.')

/** Frequency input (or take over the radio frequency), factor choice and the list of antenna designs. */
@Composable
private fun AntennaCalculator() {
    // starts on the frequency of the running (or last used) function: ADS-B 1090, DAB+ channel, ...
    val start = remember { Radio.antennaFreq() }
    var text by rememberSaveable(start) { mutableStateOf(start?.let { mhzText(it) } ?: "145") }
    var k by rememberSaveable { mutableDoubleStateOf(0.95) }
    val mhz = AntennaCalc.parseMhz(text)
    val radioFreq = Radio.analog.collectAsState().value.freq

    val cols = listColumns()
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MhzTextField(
                        value = text,
                        onValueChange = { text = it },
                        range = 100_000L..3_000_000_000L,
                        singleLine = true,
                        label = { Text(tr("Frequenz")) },
                        suffix = { Text("MHz") },
                        isError = mhz == null,
                        supportingText = if (mhz == null) ({ Text(tr("0,1 bis 3000 MHz")) }) else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // wraps like the factors below: a row that scrolled sideways was cut in the middle of a chip at large font
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QUICK.forEach { (name, f) ->
                            FilterChip(selected = text == f, onClick = { text = f }, label = { Text(name, maxLines = 1, softWrap = false) })
                        }
                    }
                    TextButton(
                        onClick = { text = mhzText(radioFreq) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    ) { Text(tr("Aktuelle Radiofrequenz übernehmen ({0} MHz)", String.format(app.pocketspectra.i18n.I18n.locale, "%.3f", radioFreq / 1e6))) }
                    Text(tr("Verkürzungsfaktor"), color = TextDim, fontSize = Type.Caption)
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FACTORS.forEach { (v, label) ->
                            FilterChip(selected = k == v, onClick = { k = v }, label = { Text(label, maxLines = 1, softWrap = false) })
                        }
                    }
                    if (mhz != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Wellenlänge λ"), modifier = Modifier.weight(1f))
                            Text(AntennaCalc.format(AntennaCalc.wavelength(mhz)), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        if (mhz != null) {
            cards(cols, AntennaCalc.designs(mhz, k), key = { it.name }) { DesignCard(it) }
            item {
                Text(
                    tr("Richtwerte: länger zuschneiden, dann kürzen. Die Teleskopantenne ist ein Dipol: jedes Element auf „Jedes Element“ ausziehen."),
                    color = TextDim, fontSize = Type.Hint,
                )
            }
        }
    }
}

/** One antenna design with its element lengths and a building hint. */
@Composable
private fun DesignCard(d: AntennaDesign) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(d.name, fontWeight = FontWeight.Bold, fontSize = Type.Lead)
            d.parts.forEach { p ->
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(p.label, fontSize = Type.Body, modifier = Modifier.weight(1f))
                    Text(
                        AntennaCalc.format(p.meters),
                        color = Accent, fontSize = Type.Large, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Text(d.hint, color = TextDim, fontSize = Type.Caption, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp))
        }
    }
}
