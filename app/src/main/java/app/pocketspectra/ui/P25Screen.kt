// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.data.formatMhz
import app.pocketspectra.sdr.CarrierState
import app.pocketspectra.sdr.FoundCarrier
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.P25Site
import app.pocketspectra.sdr.P25Stats
import app.pocketspectra.sdr.Radio
import java.text.SimpleDateFormat

private fun hex(v: Int, digits: Int) = "%0${digits}X".format(v)

/** Channel number as the plan writes it: identifier and channel, e.g. 1-291. */
private fun channelText(ch: Int) = "${(ch shr 12) and 15}-${ch and 0xFFF}"

/**
 * P25: network display of trunked radio sites (APCO Project 25 phase 1). Shows the network access
 * code, what kinds of data units the carrier sends, and on a control channel only the broadcasts in
 * which the site describes itself; no grants, no registrations, no unit or talkgroup IDs, no voice.
 */
/** The P25 search range last shown, kept while the app runs (the screen is built anew when another decoder was shown in between). */
private var p25Range: Pair<Long, Long>? = null

@Composable
fun P25Screen() {
    val inFrame = LocalDigitalFrame.current  // the digital frame shows frequency and spectrum
    val fn by Radio.function.collectAsState()
    val freq by Radio.p25Freq.collectAsState()
    val raster by Radio.p25Raster.collectAsState()
    val searching by Radio.p25Searching.collectAsState()
    val site by Radio.p25.site.collectAsState()
    val st by Radio.p25.stats.collectAsState()
    val seen by Radio.p25.seen.collectAsState()
    val active = fn == Function.P25
    val stepSearch by Radio.p25StepSearch.collectAsState()
    val carriers by Radio.p25Carriers.collectAsState()
    val progress by Radio.p25SearchProgress.collectAsState()
    // what runs, or would run on «Suchen»: a search chosen as spectrum search goes step by step
    // during playback and at a low rate (the same rule as the start)
    val spectrumRunning by Radio.p25SearchSpectrum.collectAsState()
    val playing = Radio.playback.collectAsState().value != null
    val rate = Radio.analog.collectAsState().value.sampleRate
    val spectrum = if (searching) spectrumRunning else !stepSearch && Radio.spectrumSearchPossible(playing, rate)
    var keypad by rememberSaveable { mutableStateOf(0) }
    var from by rememberSaveable { mutableLongStateOf(p25Range?.first ?: (freq - 1_000_000)) }
    var to by rememberSaveable { mutableLongStateOf(p25Range?.second ?: (freq + 1_000_000)) }
    androidx.compose.runtime.SideEffect { p25Range = from to to }

    val cols = listColumns()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        item {
            ScreenHeader(
                icon = Icons.Default.CellTower,
                title = "P25",
                description = tr("P25-Netzanzeige (Phase 1): Netzzugangscode, Trägerart, Netzdaten. Ohne Gespräche und Teilnehmer."),
                running = active,
                startLabel = tr("Empfang starten"),
                onStart = { Radio.startP25() },
                onStop = { Radio.stop() },
                status = when {
                    !active -> null
                    searching && spectrum -> progress?.let { p ->
                        p.checkingHz?.let { tr("Suche läuft · prüfe {0}", formatMhz(it, 4)) } ?: tr("Suche läuft · Fenster {0} von {1}", p.window, p.windows)
                    } ?: tr("Suche läuft · {0}", formatMhz(freq, 4))
                    searching -> tr("Suche läuft · {0}", formatMhz(freq, 4))
                    site.valid && site.sysid != null -> tr("System {0} · NAC {1}", hex(site.sysid!!, 3), hex(site.nac, 3))
                    st.locked && site.nac >= 0 -> tr("P25-Träger · NAC {0}", hex(site.nac, 3))
                    st.locked -> tr("P25-Träger")
                    else -> tr("Kein P25-Träger")
                },
            )
        }
        item {
            FrequencyField(formatFreq(freq), freq) { keypad = 1 }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                val step = app.pocketspectra.data.localDecimal(if (raster == 6_250) "6,25 kHz" else "12,5 kHz")
                OutlinedButton(onClick = { Radio.setP25Freq(freq - raster) }, modifier = Modifier.weight(1f)) { Text("−$step") }
                OutlinedButton(onClick = { Radio.setP25Freq(freq + raster) }, modifier = Modifier.weight(1f)) { Text("+$step") }
            }
        }
        if (!inFrame) item { P25Spectrum() }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(tr("Kanalraster"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f))
                listOf(6_250 to "6,25 kHz", 12_500 to "12,5 kHz").forEach { (hz, label) ->
                    val sel = raster == hz
                    Surface(
                        selected = sel,  // announced, not only drawn
                        onClick = { Radio.setP25Raster(hz) },
                        color = if (sel) Selected else Surface1, border = selectedBorder(sel),
                        shape = RoundedCornerShape(Corner.S),
                    ) {
                        Text(label, fontSize = Type.Caption, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(tr("Suche"), color = TextDim, fontSize = Type.Caption, modifier = Modifier.weight(1f))
                listOf(false to tr("Spektrum"), true to tr("Schrittweise")).forEach { (step, label) ->
                    val sel = stepSearch == step
                    Surface(
                        selected = sel,  // announced, not only drawn
                        onClick = { Radio.setP25StepSearch(step) }, enabled = !searching,
                        color = if (sel) Selected else Surface1, border = selectedBorder(sel),
                        shape = RoundedCornerShape(Corner.S), modifier = Modifier.alpha(if (searching) 0.5f else 1f),
                    ) {
                        Text(label, fontSize = Type.Caption, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                    }
                }
            }
        }
        item {
            SearchRange(
                from, to, searching, onFrom = { keypad = 2 }, onTo = { keypad = 3 }, onAround = { from = freq - 1_000_000; to = freq + 1_000_000 },
                onSearch = { Radio.searchP25Chosen(from, to) }, onStop = { Radio.stopP25Search() },
                hint = if (!spectrum) null else tr("Sieht sich den Bereich im Spektrum an, prüft jeden Träger einmal mit dem Decoder und listet alle."),
            )
        }
        if (spectrum && (carriers.isNotEmpty() || progress != null)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(tr("Gefundene Träger ({0})", carriers.size), Modifier.weight(1f))
                    if (carriers.isNotEmpty() && !searching) IconButton(onClick = { Radio.clearP25Carriers() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
                }
                progress?.takeIf { it.done }?.let { p ->
                    val s = (p.elapsedMs + 500) / 1000
                    val inSync = carriers.count { it.state != CarrierState.NO_SYNC }
                    Text(
                        if (p.skipped > 0) trCount(inSync, N("{0} Fenster ({1} ohne Messung) in {2} s, davon {3} Träger in Sync||Einzahl"), N("{0} Fenster ({1} ohne Messung) in {2} s, davon {3} Träger in Sync"), p.windows, p.skipped, s, inSync)
                        else trCount(inSync, N("{0} Fenster in {1} s, davon {2} Träger in Sync||Einzahl"), N("{0} Fenster in {1} s, davon {2} Träger in Sync"), p.windows, s, inSync),
                        color = TextDim, fontSize = Type.Hint,
                    )
                }
            }
            cards(cols, carriers, key = { "c${it.measuredHz}" }) { c -> FoundCarrierRow(c, c.freqHz == freq && active && !searching) }
        }
        if (active && st.syncs > 0) item { CarrierCard(site, st) }
        if (site.valid) item { SiteCard(site) }
        if (site.plan.isNotEmpty()) {
            item { SectionTitle(tr("Kanalplan ({0})", site.plan.size)) }
            cards(cols, site.plan, key = { "iden-${it.iden}" }) { p ->
                Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(tr("Kennung {0} · ab {1}", p.iden, formatMhz(p.baseHz, 5)), fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                        Text(
                            listOfNotNull(
                                tr("Raster {0} kHz", "%.3f".format(app.pocketspectra.i18n.I18n.locale, p.spacingHz / 1000.0).trimEnd('0').trimEnd(',', '.')),
                                tr("Sendeversatz {0} MHz", "%+.4f".format(app.pocketspectra.i18n.I18n.locale, p.offsetHz / 1e6)),
                                if (p.bandwidthHz > 0) tr("Bandbreite {0} kHz", "%.2f".format(app.pocketspectra.i18n.I18n.locale, p.bandwidthHz / 1000.0).trimEnd('0').trimEnd(',', '.')) else null,
                                if (p.tdma) tr("TDMA (Phase 2), {0} Zeitschlitze", p.slots) else "FDMA",
                            ).joinToString(" · "),
                            color = TextDim, fontSize = Type.Caption,
                        )
                    }
                }
            }
        }
        if (site.neighbours.isNotEmpty()) {
            item { SectionTitle(tr("Nachbarstationen ({0})", site.neighbours.size)) }
            cards(cols, site.neighbours, key = { "adj-${it.sysid}-${it.rfss}-${it.site}" }) { a ->
                Surface(
                    onClick = { if (a.freqHz > 0) Radio.setP25Freq(a.freqHz) },
                    color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            tr("RFSS {0} · Station {1}", a.rfss, a.site) + (if (a.freqHz > 0) " · ${formatMhz(a.freqHz, 5)}" else ""),
                            fontWeight = FontWeight.SemiBold, fontSize = Type.Body,
                        )
                        Text(
                            listOfNotNull(
                                tr("System {0}", hex(a.sysid, 3)), tr("Kanal {0}", channelText(a.channel)),
                                if (a.flags and 4 != 0) tr("ausgefallen") else null, if (a.flags and 8 != 0) tr("konventionell") else null,
                            ).joinToString(" · "),
                            color = TextDim, fontSize = Type.Caption,
                        )
                    }
                }
            }
        }
        if (active) {
            item {
                Text(
                    tr("{0} Rahmen · {1} Steuerblöcke · {2} Prüfsummenfehler · {3} nicht gelesen · Ablage {4} Hz", st.syncs, st.tsbks, st.crcErrors, st.dropped.sum(), st.freqErrHz),
                    color = TextDim, fontSize = Type.Hint,
                )
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(tr("Gefundene Stationen ({0})", seen.size), Modifier.weight(1f))
                if (seen.isNotEmpty()) IconButton(onClick = { Radio.p25.clear() }) { Icon(Icons.Default.DeleteSweep, tr("Liste leeren"), tint = TextDim) }
            }
        }
        if (seen.isEmpty()) {
            item { Text(tr("Starte den Empfang, gib einen Bereich ein und tippe auf „Suchen“."), color = TextDim, fontSize = Type.Body) }
        }
        cards(cols, seen, key = { "${it.nac}-${it.tunedHz}" }) { c ->
            FrequencySurface(
                c.tunedHz,
                onClick = { Radio.setP25Freq(c.tunedHz) },
                color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row {
                        Text("NAC ${hex(c.nac, 3)} · ${formatMhz(c.tunedHz, 4)}", fontWeight = FontWeight.SemiBold, fontSize = Type.Body, modifier = Modifier.weight(1f))
                        Text(SimpleDateFormat("HH:mm:ss", app.pocketspectra.i18n.I18n.locale).format(c.last), color = TextDim, fontSize = Type.Caption)
                    }
                    Text(
                        listOfNotNull(
                            c.wacn?.let { "WACN ${hex(it, 5)}" }, c.sysid?.let { tr("System {0}", hex(it, 3)) },
                            if (c.rfss != null && c.site != null) tr("RFSS {0} · Station {1}", c.rfss, c.site) else null,
                        ).joinToString(" · "),
                        color = TextDim, fontSize = Type.Caption,
                    )
                }
            }
        }
        item {
            Text(
                tr("Liest nur die Rundsendungen des Steuerkanals. Keine Zuteilungen, Kennungen, Schlüssel oder Sprache. Die Liste wird nicht gespeichert; was 30 Minuten nicht gehört wurde, verschwindet."),
                color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }

    when (keypad) {
        1 -> FrequencyKeypadDialog(freq, onDismiss = { keypad = 0 }) {
            keypad = 0
            Radio.setP25Freq(it)
        }
        2 -> FrequencyKeypadDialog(from, onDismiss = { keypad = 0 }) {
            keypad = 0
            from = it
            if (to < it) to = it
        }
        3 -> FrequencyKeypadDialog(to, onDismiss = { keypad = 0 }) {
            keypad = 0
            to = it
            if (from > it) from = it
        }
    }
}

/** One carrier of the spectrum search: frequency, level and what the decoder made of it; a tap tunes to it. */
@Composable
private fun FoundCarrierRow(c: FoundCarrier<P25Site>, tuned: Boolean) {
    FrequencySurface(
        c.freqHz,
        selected = tuned,  // announced, not only drawn
        onClick = { Radio.setP25Freq(c.freqHz) },
        color = if (tuned) Selected else Surface1, border = selectedBorder(tuned), shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row {
                Text(formatMhz(c.freqHz, 4), fontWeight = FontWeight.SemiBold, fontSize = Type.Body, modifier = Modifier.weight(1f))
                Text("%.0f dB".format(app.pocketspectra.i18n.I18n.locale, c.levelDb), color = TextDim, fontSize = Type.Caption)
            }
            Text(p25CarrierText(c), color = if (c.state == CarrierState.NO_SYNC) TextDim else androidx.compose.ui.graphics.Color.Unspecified, fontSize = Type.Caption)
        }
    }
}

/**
 * What the decoder made of a carrier of the spectrum search, in one line: on a control channel
 * only what the site broadcasts about itself; of any other P25 carrier nothing but that it is one.
 */
internal fun p25CarrierText(c: FoundCarrier<P25Site>): String {
    val s = c.info
    return when {
        c.state == CarrierState.NO_SYNC -> tr("kein P25-Rahmen erkannt")
        c.state == CarrierState.IN_SYNC -> tr("P25-Träger, kein Steuerkanal")
        s == null -> tr("Steuerkanal, Station nicht bestätigt")
        else -> listOfNotNull(
            tr("Steuerkanal") + " NAC ${hex(s.nac, 3)}", s.wacn?.let { "WACN ${hex(it, 5)}" }, s.sysid?.let { tr("System {0}", hex(it, 3)) },
            if (s.rfss != null && s.site != null) tr("RFSS {0} · Station {1}", s.rfss, s.site) else null,
        ).joinToString(" · ")
    }
}

/** What the carrier sends, by the kinds of data units seen (their contents are not read). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CarrierCard(site: P25Site, st: P25Stats) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (site.nac >= 0) NetInfoRow(tr("Netzzugangscode (NAC)"), hex(site.nac, 3))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOfNotNull(
                    if (st.controlChannel) tr("Steuerkanal") else null,
                    if (st.voice) tr("Sprache||TETRA") else null,
                    if (st.data) tr("Paketdaten") else null,
                    if (site.hasTdma) tr("Phase-2-Kanäle im Plan") else null,
                ).forEach { s ->
                    Surface(color = Surface2, shape = RoundedCornerShape(Corner.S)) {
                        Text(s, fontSize = Type.Caption, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            }
        }
    }
}

/** The site's identity, as broadcast on its control channel. */
@Composable
private fun SiteCard(s: P25Site) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                listOfNotNull(s.wacn?.let { "WACN ${hex(it, 5)}" }, s.sysid?.let { tr("System {0}", hex(it, 3)) }).joinToString(" · "),
                fontSize = Type.Title, fontWeight = FontWeight.SemiBold,
            )
            if (s.rfss != null && s.site != null) NetInfoRow(tr("Teilsystem (RFSS) und Station"), "${s.rfss} · ${s.site}")
            s.lra?.let { NetInfoRow(tr("Anmeldebereich (LRA)"), hex(it, 2)) }
            s.channel?.let { NetInfoRow(tr("Steuerkanal"), channelText(it) + if (s.ccHz > 0) " · ${formatMhz(s.ccHz, 5)}" else "") }
            if (s.rfss != null) NetInfoRow(tr("Verbindung zum Netz"), if (s.netActive) tr("ja") else tr("nein"))
            s.ssc?.let { NetInfoRow(tr("Dienstklasse der Station"), hex(it, 2)) }
            if (s.svcAvail != null) NetInfoRow(tr("Dienste verfügbar/unterstützt"), "${hex(s.svcAvail, 6)}/${hex(s.svcSupp ?: 0, 6)}")
            Text(tr("Werte wie gesendet (hexadezimal)"), color = TextDim, fontSize = Type.Caption, fontFamily = FontFamily.Monospace)
        }
    }
}

/** The P25 control channel in the stick's band, on the chosen raster. */
@Composable
fun P25Spectrum() {
    val active = Radio.function.collectAsState().value == Function.P25
    val freq by Radio.p25Freq.collectAsState()
    val raster by Radio.p25Raster.collectAsState()
    NetworkSpectrum(active, freq, 12_500, raster, { Radio.p25Freq.value }, focusable = true) { Radio.setP25Freq(it) }
}
