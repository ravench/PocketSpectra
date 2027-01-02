// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Engine
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/** Whether the developer panel is shown (Prefs.devMode, switched in the settings). */
object DevPanelState {
    val on = MutableStateFlow(false)
    fun load() { on.value = Radio.prefs.devMode }
}

/**
 * Developer mode: the receiver's technical values in two compact columns, read twice a second.
 * There is no temperature sensor in the RTL-SDR chips; the phone's battery temperature stands in.
 */
@Composable
fun DevPanel() {
    val on by DevPanelState.on.collectAsState()
    if (!on) return
    val fn by Radio.function.collectAsState()
    val settings by Radio.settings.collectAsState()
    val device by Radio.device.collectAsState()
    val tf by Radio.tunerFilter.collectAsState()
    val agDb by Radio.autoGainDb.collectAsState()
    val agProfile by Radio.autoGainProfile.collectAsState()
    val stick by Radio.gainStick.collectAsState()
    val level by Radio.inputLevel.collectAsState()
    val snr by Radio.snr.collectAsState()
    val link by Radio.netLink.collectAsState()
    val analog by Radio.analog.collectAsState()
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(500); Radio.pollInputLevel(); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick  // read: the engine values below are polled
    val loaded = Engine.loaded
    val center = if (loaded) Engine.centerFrequency() else 0L
    val rate = if (loaded) Engine.sampleRate() else 0
    val overruns = if (loaded) Engine.overruns() else 0L
    val battery = remember(tick / 20) {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }
    }
    val gain = when {
        settings.gain != Engine.GAIN_AUTO -> "%.1f dB".format(settings.gain / 10f)
        stick -> tr("Stick-AGC")
        agDb != null -> "App %.1f dB".format(agDb) + if (agProfile.isNotBlank()) " · $agProfile" else ""
        else -> "Auto · " + settings.gainMode.name
    }
    val rows = listOf(
        tr("Funktion") to (fn.name + if (fn == Function.RADIO) " " + analog.demod.name else ""),
        tr("Frequenz") to (dialOf(fn, Radio.frequencyOf(fn))?.let { app.pocketspectra.data.formatMhz(it, 4).removeSuffix(" MHz") + " M" } ?: "–"),
        tr("Stick-Mitte") to (if (center > 0) app.pocketspectra.data.formatMhz(center, 4).removeSuffix(" MHz") + " M" else "–"),
        tr("Abtastrate") to (if (rate > 0) "%.3f MS/s".format(rate / 1e6) else "–"),
        tr("Tunerfilter") to (tf?.let { if (it.state == 1) "%.0f kHz".format(it.widthHz / 1e3) else if (it.state == 0) tr("voll") else tr("unbekannt") } ?: "–"),
        tr("Bandbreite") to (if (fn == Function.RADIO) app.pocketspectra.data.formatBandwidth(analog.bandwidth) else "–"),
        "Gain" to gain,
        tr("Pegel") to (level?.let { "%.1f dBFS · %.2f %% clip".format(it[1], it[0] * 100) } ?: "–"),
        "SNR" to (snr?.let { "%.1f dB".format(it) } ?: "–"),
        "ppm" to settings.ppm.toString(),
        tr("Überläufe") to overruns.toString(),
        tr("Stick") to ((device as? DeviceState.Connected)?.info ?: device::class.simpleName.orEmpty()),
        tr("Netz") to (link?.let { "%.1f / %.1f Mbit/s".format(it.mbit, it.neededMbit) } ?: "–"),
        tr("Akku") to (battery?.let { "%.1f °C".format(it) } ?: "–"),
    )
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            // short values two per line, long ones (gain, stick) on their own line
            val long = setOf("Gain", tr("Stick"), tr("Pegel"))
            val (wide, narrow) = rows.partition { it.first in long }
            narrow.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { (k, v) -> Row(Modifier.weight(1f)) { DevCell(k, v) } }
                    if (pair.size == 1) Row(Modifier.weight(1f)) {}
                }
            }
            wide.forEach { (k, v) -> Row { DevCell(k, v) } }
        }
    }
}

@Composable
private fun DevCell(k: String, v: String) {
    Text(k, color = TextDim, fontSize = Type.Hint, maxLines = 1, softWrap = false, modifier = Modifier.width(80.dp))
    Text(v, fontSize = Type.Hint, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

/**
 * What the receiver is tuned to for [fn] showing [freq]: fax, RTTY, PSK31, Olivia, Hell, MFSK, DominoEX, MT63 and NAVTEX show the assigned frequency
 * and receive in USB below it; this panel shows the dial.
 */
internal fun dialOf(fn: Function, freq: Long?): Long? = when (fn) {
    Function.FAX -> freq?.let { app.pocketspectra.sdr.FaxStations.dialHz(it) }
    Function.RTTY, Function.PSK, Function.OLIVIA, Function.HELL, Function.MFSK, Function.DOMINO, Function.NAVTEX -> freq?.let { app.pocketspectra.sdr.TextRunner.dialHz(it) }
    Function.MT63 -> freq?.let { app.pocketspectra.sdr.Mt63Bands.dialHz(it) }
    else -> freq
}
