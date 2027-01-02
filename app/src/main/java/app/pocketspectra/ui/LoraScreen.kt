// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.countOf
import app.pocketspectra.data.countPackets
import app.pocketspectra.data.formatFreq
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount
import app.pocketspectra.mesh.Bytes
import app.pocketspectra.mesh.LoraConfig
import app.pocketspectra.mesh.LoraSetting
import app.pocketspectra.mesh.LoraWindow
import app.pocketspectra.mesh.MeshChannel
import app.pocketspectra.mesh.MeshCore
import app.pocketspectra.mesh.MeshKind
import app.pocketspectra.mesh.MeshNet
import app.pocketspectra.mesh.Meshtastic
import app.pocketspectra.sdr.AprsStation
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.LoraStats
import app.pocketspectra.sdr.MeshNode
import app.pocketspectra.sdr.MeshPacket
import app.pocketspectra.sdr.Radio
import java.text.SimpleDateFormat
import java.util.Date

private enum class LoraTab(val nameDe: String) {
    MESSAGES(N("Nachrichten")), NODES(N("Geräte")), MAP(N("Karte")), CHANNELS(N("Kanäle")), PACKETS(N("Pakete"))
}

/**
 * LoRa: Meshtastic, MeshCore and LoRa-APRS at the same time; messages, devices (list and map),
 * every packet, and the channels whose keys the user entered.
 */
@Composable
fun LoraScreen() {
    val cols = listColumns()
    val ctx = LocalContext.current
    val fn by Radio.function.collectAsState()
    val cfg by Radio.loraConfig.collectAsState()
    val stats by Radio.lora.stats.collectAsState()
    val messages by Radio.lora.messages.collectAsState()
    val nodes by Radio.lora.nodes.collectAsState()
    val packets by Radio.lora.packets.collectAsState()
    val active = fn == Function.LORA
    var tab by rememberSaveable { mutableStateOf(LoraTab.MESSAGES) }
    var net by rememberSaveable { mutableStateOf<MeshNet?>(null) }  // null: all networks
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var custom by rememberSaveable { mutableStateOf(false) }
    var bigMap by rememberSaveable { mutableStateOf(false) }
    val big = bigMap && tab == LoraTab.MAP  // the map alone, with the tabs
    ReportMapSheet(big)
    androidx.activity.compose.BackHandler(big) { bigMap = false }

    // the location is only used for the distance; without permission LoRa works too
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Radio.startLora() }
    fun start() {
        val granted = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (granted) Radio.startLora() else location.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    Column(Modifier.fillMaxSize()) {
        if (!big) Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BigActionButton(if (active) tr("Stopp") else tr("Empfang starten"), active, onClick = { if (active) Radio.stop() else start() })
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    if (active) heard(stats) else tr("LoRa-Netze · Meshtastic und MeshCore"),
                    fontWeight = FontWeight.SemiBold, fontSize = Type.Lead, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (active && stats.tooSlow) Text(tr("Handy zu langsam, Daten gehen verloren"), color = Warn, fontSize = Type.Hint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                else if (active && stats.starts > 0) Text(quality(stats), color = TextDim, fontSize = Type.Hint, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!big) Chips {
            LoraWindow.entries.forEach { w ->
                Chip(cfg.window == w, if (w == LoraWindow.CUSTOM) tr("Eigene Frequenz …") else w.title) {
                    if (w == LoraWindow.CUSTOM) custom = true else Radio.setLora(cfg.copy(window = w))
                }
            }
        }
        Chips { LoraTab.entries.forEach { t -> Chip(tab == t, tr(t.nameDe)) { tab = t } } }
        val nets = (packets.map { it.net } + nodes.map { it.net }).distinct().sorted()
        if (!big && tab != LoraTab.CHANNELS && (nets.size > 1 || net != null)) Chips {
            Chip(net == null, tr("Alle Netze")) { net = null }
            (nets + listOfNotNull(net)).distinct().forEach { n -> Chip(net == n, n.label) { net = n } }
        }
        val shownNodes = nodes.filter { net == null || it.net == net }
        if (tab == LoraTab.MAP) NodeMap(shownNodes, selected, bigMap, { bigMap = !bigMap }) { selected = it }
        else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (tab) {
                LoraTab.MESSAGES -> messageList(cols, messages.filter { net == null || it.net == net }, active)
                LoraTab.NODES -> nodeList(cols, shownNodes, active) { n -> if (n.lat != null) { selected = nodeId(n); tab = LoraTab.MAP } }
                LoraTab.PACKETS -> packetList(cols, packets.filter { net == null || it.net == net }, active)
                else -> channelList(cfg)
            }
        }
    }
    if (custom) CustomDialog(cfg) { custom = false }
}

@Composable
private fun Chips(content: @Composable () -> Unit) {
    ScrollRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun Chip(on: Boolean, label: String, onClick: () -> Unit) =
    FilterChip(selected = on, modifier = Modifier.keepVisible(on), onClick = onClick, label = { Text(label, fontSize = Type.Caption, maxLines = 1, softWrap = false) })

/** The networks heard since the start, the busiest first. */
private fun heard(s: LoraStats): String =
    s.nets.entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key.label} ${it.value}" }.ifEmpty { tr("Warte auf Pakete …") }

private fun quality(s: LoraStats): String = listOf(
    countOf(s.good, tr("Paket gut"), tr("Pakete gut")),
    if (s.bad > 0) tr("{0} gestört", s.bad) else null,
    (s.starts - s.headers).takeIf { it > 0 }?.let { tr("{0} abgebrochen", it) },
).filterNotNull().joinToString(" · ")

private fun clock(t: Long): String = SimpleDateFormat("dd.MM. HH:mm:ss", I18n.locale).format(Date(t))
private fun db(v: Float) = String.format(I18n.locale, "%.0f\u00a0dB", v)
private fun nodeId(n: MeshNode) = "${n.net}/${n.key}"

private fun hopsText(h: Int?): String? = when (h) {
    null -> null
    0 -> tr("direkt")
    else -> trCount(h, N("über {0} Station"), N("über {0} Stationen"), h)
}

@Composable
private fun Hint(text: String) = Text(text, color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(vertical = 4.dp))

private fun LazyListScope.messageList(cols: Int, list: List<MeshPacket>, active: Boolean) {
    if (list.isEmpty()) item {
        Hint(
            if (active) tr("Noch keine lesbare Nachricht. Lesbar sind die öffentlichen Kanäle und die, deren Schlüssel unter „Kanäle“ steht. Direktnachrichten bleiben immer verschlüsselt.")
            else tr("Empfang starten. Die Netze im gewählten Band werden gleichzeitig empfangen und von selbst erkannt."),
        )
    }
    cards(cols, list, key = { it.id }) { m ->
        Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row {
                    Text(m.fromName ?: m.from ?: tr("Unbekannt"), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(m.channel ?: m.net.label, color = Accent, fontSize = Type.Label, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                }
                SelectionContainer { Text(m.text.orEmpty(), fontSize = Type.Body) }
                Text(
                    listOfNotNull(clock(m.time), m.net.label, m.to?.let { tr("an {0}", m.toName ?: it) }, hopsText(m.hops), db(m.snrDb)).joinToString(" · "),
                    color = TextDim, fontSize = Type.Hint,
                )
            }
        }
    }
}

private fun LazyListScope.nodeList(cols: Int, list: List<MeshNode>, active: Boolean, onPick: (MeshNode) -> Unit) {
    if (list.isEmpty()) item { Hint(if (active) tr("Noch kein Gerät gehört. Viele melden sich nur alle paar Stunden.") else tr("Empfang starten, um Geräte zu sehen")) }
    cards(cols, list, key = { nodeId(it) }) { n ->
        Surface(onClick = { onPick(n) }, color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row {
                    Text(n.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    n.distanceKm?.let { Text(String.format(I18n.locale, "%.1f km", it), fontSize = Type.Label, modifier = Modifier.padding(start = 8.dp)) }
                }
                Text(nodeDetail(n), color = TextDim, fontSize = Type.Hint)
            }
        }
    }
}

private fun nodeDetail(n: MeshNode): String = listOfNotNull(
    n.net.label, n.role, n.short, n.key.takeIf { n.name != null && it != n.name },
    n.battery?.let { if (it > 100) tr("Netzbetrieb") else tr("Akku {0} %", it) },
    n.sensors, n.altM?.let { tr("{0} m Höhe", it) }, if (n.lat == null) tr("ohne Position") else null,
    clock(n.lastSeen), hopsText(n.hops), n.snrDb?.let(::db), countPackets(n.packets), n.comment,
).joinToString(" · ")

private fun LazyListScope.packetList(cols: Int, list: List<MeshPacket>, active: Boolean) {
    if (list.isEmpty()) item { Hint(if (active) tr("Warte auf Pakete …") else tr("Empfang starten, um Pakete zu sehen")) }
    else item {
        TextButton(onClick = { Radio.lora.clear() }) {
            Icon(Icons.Default.DeleteSweep, null, tint = TextDim)
            Text(tr("Alles leeren"), modifier = Modifier.padding(start = 6.dp))
        }
    }
    cards(cols, list, key = { it.id }) { p ->
        Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Row {
                    Text(
                        listOfNotNull(p.fromName ?: p.from, (p.toName ?: p.to)?.let { "→ $it" }).joinToString(" ").ifEmpty { p.net.label },
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text(kindName(p.kind), fontSize = Type.Label, color = if (p.kind == MeshKind.ENCRYPTED) TextDim else Accent, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                }
                if (!p.text.isNullOrBlank()) Text(p.text, fontSize = Type.Label, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        clock(p.time), p.net.label, p.channel, settingText(p.set), db(p.snrDb), hopsText(p.hops),
                        if (p.copies > 1) tr("{0}× gehört", p.copies) else null, if (p.viaInternet) tr("aus dem Internet") else null,
                        trCount(p.size, N("{0} Byte"), N("{0} Bytes"), p.size),
                    ).joinToString(" · "),
                    color = TextDim, fontSize = Type.Hint,
                )
            }
        }
    }
}

private fun kindName(k: MeshKind): String = when (k) {
    MeshKind.TEXT -> tr("Nachricht")
    MeshKind.NODE -> tr("Vorstellung")
    MeshKind.POSITION -> tr("Position")
    MeshKind.TELEMETRY -> tr("Messwerte")
    MeshKind.WAYPOINT -> tr("Wegpunkt")
    MeshKind.ROUTING -> tr("Netzsteuerung")
    MeshKind.REQUEST -> tr("Anfrage")
    MeshKind.ENCRYPTED -> tr("Verschlüsselt")
    MeshKind.OTHER -> tr("Sonstiges")
}

/** "SF11 · 250 kHz · 869,525 MHz" */
private fun settingText(s: LoraSetting): String = "SF${s.sf}/${bwText(s.bw)}"
private fun bwText(bw: Int): String = (if (bw == 62_500) String.format(I18n.locale, "%.1f", 62.5) else "${bw / 1000}") + "\u00a0kHz"

@Composable
private fun NodeMap(nodes: List<MeshNode>, selected: String?, big: Boolean, onBig: () -> Unit, onSelect: (String?) -> Unit) {
    val ctx = LocalContext.current
    val offline by Radio.offlineMaps.installed.collectAsState()
    var maps by rememberSaveable { mutableStateOf(false) }
    var focus by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var focusKey by remember { mutableIntStateOf(0) }
    val placed = nodes.filter { it.lat != null && it.lon != null }
    val sel = placed.firstOrNull { nodeId(it) == selected }
    // the map draws by the station's call: two devices may have the same name, so the place decides
    val byCall = placed.groupBy { it.title }.flatMap { (t, l) -> l.mapIndexed { i, n -> (if (i == 0) t else "$t (${i + 1})") to n } }
    val layer = remember { AprsOverlay(ctx.resources.displayMetrics.density) }
    layer.stations = byCall.map { (call, n) -> AprsStation(call, n.lat, n.lon, symbol = if (n.role != null) '#' else ' ') }
    layer.selected = byCall.firstOrNull { it.second === sel }?.first
    layer.onSelect = { c -> onSelect(byCall.firstOrNull { it.first == c }?.second?.let(::nodeId)) }
    val first = sel ?: placed.firstOrNull()
    LaunchedEffect(first != null, selected) {
        if (first != null && (focus == null || sel != null)) { focus = first.lat!! to first.lon!!; focusKey++ }
    }
    Column(Modifier.fillMaxSize()) {
        if (sel != null) Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(sel.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(nodeDetail(sel), color = TextDim, fontSize = Type.Hint, maxLines = 3, overflow = TextOverflow.Ellipsis)
        } else Text(
            if (placed.isEmpty()) tr("Noch kein Gerät mit Position gehört") else trCount(placed.size, N("{0} Gerät mit Position"), N("{0} Geräte mit Position"), placed.size),
            color = TextDim, fontSize = Type.Hint, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            AircraftMap(
                Modifier.matchParentSize(), emptyList(), emptyMap(), Radio.lora.home, null,
                onSelect = { if (it == null) onSelect(null) }, offlineMaps = offline, focus = focus, focusKey = focusKey,
                extra = layer, rings = intArrayOf(5, 10, 25),
            )
            MapButtons(offline.size, onMaps = { maps = true }, beside = {
                Surface(onClick = onBig, color = Surface1.copy(alpha = 0.92f), shape = RoundedCornerShape(Corner.M)) {
                    Icon(if (big) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, if (big) tr("Karte verkleinern") else tr("Karte vergrößern"), modifier = Modifier.padding(6.dp).size(20.dp))
                }
            }) { focus = it; focusKey++ }
        }
    }
    if (maps) OfflineMapsSheet { maps = false }
}

private fun LazyListScope.channelList(cfg: LoraConfig) {
    item { AddChannel(cfg) }
    items(cfg.channels) { c ->
        Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(c.name.ifEmpty { tr("Ohne Namen (heißt wie die Voreinstellung)") }, fontWeight = FontWeight.Bold)
                    Text(listOfNotNull(c.net.label, keyText(c), c.radio?.let { formatFreq(it.hz) + " · " + settingText(it) }).joinToString(" · "), color = TextDim, fontSize = Type.Hint)
                    if (c.radio != null && !cfg.covers(c.radio)) {
                        Text(tr("Liegt außerhalb des gewählten Bands"), color = Warn, fontSize = Type.Hint)
                        TextButton(onClick = { Radio.setLora(cfg.copy(window = LoraWindow.CUSTOM, custom = c.radio)) }) { Text(tr("Dorthin wechseln")) }
                    }
                }
                IconButton(onClick = { Radio.setLora(cfg.copy(channels = cfg.channels - c)) }) { Icon(Icons.Default.Delete, tr("Löschen"), tint = TextDim) }
            }
        }
    }
    item {
        Hint(tr("Immer dabei: der öffentliche Kanal von Meshtastic (jede Voreinstellung) und „Public“ von MeshCore."))
        Hint(tr("Gib nur Schlüssel ein, die du kennen darfst. Sie bleiben auf diesem Gerät."))
    }
}

private fun keyText(c: MeshChannel): String = when {
    c.key.b.size <= 1 && c.net == MeshNet.MESHTASTIC -> when (c.key.b.firstOrNull()?.toInt() ?: 0) {
        0 -> tr("ohne Schlüssel")
        else -> tr("öffentlicher Schlüssel")
    }
    else -> "AES-${if (c.net == MeshNet.MESHCORE) 128 else c.key.b.size * 8}"
}

/** The fields of a channel; a link in the first one fills in everything by itself. */
@Composable
private fun AddChannel(cfg: LoraConfig) {
    var net by rememberSaveable { mutableStateOf(MeshNet.MESHTASTIC) }
    var name by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf("") }  // not saved with the screen's state: it is a secret
    var note by remember { mutableStateOf<String?>(null) }
    var bad by remember { mutableStateOf(false) }

    fun add(l: List<MeshChannel>) {
        val new = l.filter { it !in cfg.channels }
        Radio.setLora(cfg.copy(channels = cfg.channels + new))
        name = ""; key = ""; bad = false
        note = if (new.isEmpty()) tr("Schon in der Liste") else trCount(new.size, N("{0} Kanal hinzugefügt"), N("{0} Kanäle hinzugefügt"), new.size)
    }
    fun save() {
        val link = Meshtastic.parseLink(name) ?: MeshCore.parseLink(name)?.let(::listOf)
        if (link != null) return add(link)
        val k = if (net == MeshNet.MESHTASTIC) Meshtastic.parseKey(key) else MeshCore.parseKey(name, key)
        when {
            "://" in name -> { bad = true; note = tr("Der Link enthält keinen lesbaren Kanal.") }
            k == null -> { bad = true; note = if (net == MeshNet.MESHCORE) tr("Schlüssel fehlt oder ist falsch: 32 Hex-Zeichen, Base64, oder leer bei einem Namen mit #.") else tr("Der Schlüssel ist falsch: Base64 wie in der Meshtastic-App, Hex, „default“ oder „none“.") }
            net == MeshNet.MESHCORE && name.isBlank() -> { bad = true; note = tr("Name fehlt") }
            else -> add(listOf(MeshChannel(net, name.trim(), Bytes(k))))
        }
    }

    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Kanal hinzufügen"), fontWeight = FontWeight.Bold)
            ChipRow(tr("Netz"), listOf(MeshNet.MESHTASTIC, MeshNet.MESHCORE), net, { it.label }) { net = it; note = null; bad = false }
            OutlinedTextField(name, { name = it; note = null; bad = false }, label = { Text(tr("Kanalname oder Kanal-Link")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                key, { key = it; note = null; bad = false }, label = { Text(tr("Schlüssel")) }, singleLine = true, isError = bad,
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, color = TextMain), modifier = Modifier.fillMaxWidth(),
            )
            Text(
                note ?: if (net == MeshNet.MESHTASTIC) tr("Leer heißt öffentlicher Schlüssel. Ein Link (https://meshtastic.org/e/#…) bringt Name, Schlüssel und Funk-Voreinstellung mit.")
                else tr("Bei Namen mit # (z. B. #test) ergibt sich der Schlüssel von selbst. Auch Links (meshcore://channel/add?…) gehen."),
                color = if (bad) Warn else TextDim, fontSize = Type.Hint,
            )
            TextButton(onClick = { save() }, enabled = name.isNotBlank() || key.isNotBlank()) { Text(tr("Hinzufügen")) }
        }
    }
}

/** Own frequency, bandwidth and spreading factor. */
@Composable
private fun CustomDialog(cfg: LoraConfig, onDismiss: () -> Unit) {
    var mhz by remember { mutableStateOf(String.format(I18n.locale, "%.4f", cfg.custom.hz / 1e6)) }
    var bw by remember { mutableStateOf(cfg.custom.bw) }
    var sf by remember { mutableStateOf(cfg.custom.sf) }
    val hz = mhz.trim().replace(',', '.').toDoubleOrNull()?.let { Math.round(it * 1e6) }?.takeIf { it in 24_000_000L..1_766_000_000L }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(tr("Eigene Frequenz")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(mhz, { mhz = it }, label = { Text("MHz") }, singleLine = true, isError = hz == null)
                ChipRow(tr("Bandbreite"), LoraSetting.BANDWIDTHS, bw, ::bwText) { bw = it }
                ChipRow(tr("Spreizfaktor"), (7..12).toList(), sf, { "SF$it" }) { sf = it }
                Hint(tr("Es wird nur diese Einstellung empfangen, dazu die deiner Kanäle in der Nähe."))
            }
        },
        confirmButton = {
            TextButton(onClick = { Radio.setLora(cfg.copy(window = LoraWindow.CUSTOM, custom = LoraSetting(hz!!, bw, sf))); onDismiss() }, enabled = hz != null) { Text(tr("Übernehmen")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}
