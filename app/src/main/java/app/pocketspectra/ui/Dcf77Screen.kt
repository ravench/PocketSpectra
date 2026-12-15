// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketspectra.data.formatFreq
import app.pocketspectra.i18n.I18n
import app.pocketspectra.sdr.DCF77_HZ
import app.pocketspectra.sdr.Dcf77State
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.timecode.Dcf77Code
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay

/** DCF77 sub-screen: decoded time and date, announcements, the seconds of the current minute, reception. */
@Composable
fun Dcf77Screen() {
    val fn by Radio.function.collectAsState()
    val s by Radio.dcf77.state.collectAsState()
    val listen by Radio.dcf77Listen.collectAsState()
    val active = fn == Function.DCF77

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader(
                icon = Icons.Default.Schedule,
                title = "DCF77",
                description = tr("Zeitzeichen der PTB (Mainflingen, 77,5 kHz): Uhrzeit, Datum, Ankündigungen."),
                running = active,
                startLabel = tr("Empfangen"),
                onStart = { Radio.startDcf77() },
                onStop = { Radio.stop() },
                status = if (active) "${formatFreq(DCF77_HZ)} · CW" else null,
                trailing = { ListenSwitch(listen) { Radio.setDcf77Listen(it) } },
            ) {
                if (!hfCapable()) {
                    Text(
                        tr("Langwelle: V4 oder V3 mit Direct Sampling und eine lange Drahtantenne. Der Sender ist stark, oft reicht weniger."),
                        color = Warn,
                        fontSize = Type.Hint,
                        lineHeight = 15.sp,
                    )
                }
            }
        }
        if (active || s.confirmed != null) {
            item { TimeCard(s) }
            item { SecondsCard(s) }
            item { ReceptionCard(s) }
        }
    }
}

/** Big time and date, running on from the last confirmed minute; announcements and the phone clock. */
@Composable
private fun TimeCard(s: Dcf77State) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val running = s.utcMs != null
    LaunchedEffect(running) {
        while (running) {
            now = System.currentTimeMillis()
            delay(250)
        }
    }
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val m = s.confirmed
            val utc = s.utcMs
            if (m != null && utc != null) {
                val shown = utc + (now - s.wallMs).coerceAtLeast(0)
                val local = Instant.ofEpochMilli(shown).atOffset(ZoneOffset.ofHours(if (m.cest) 2 else 1))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "%02d:%02d:%02d".format(local.hour, local.minute, local.second),
                        fontSize = Type.Keypad,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(if (m.cest) tr("MESZ") else tr("MEZ"), color = TextDim, fontSize = Type.Title, modifier = Modifier.padding(start = 8.dp, bottom = 4.dp))
                }
                Text(
                    local.toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(I18n.locale)),
                    fontSize = Type.Lead,
                    textAlign = TextAlign.Center,
                )
                Text(
                    if (s.sinceConfirmed <= 0) tr("bestätigt") else tr("läuft weiter, zuletzt bestätigt vor {0} min", s.sinceConfirmed),
                    color = if (s.sinceConfirmed <= 0) Good else Warn,
                    fontSize = Type.Caption,
                )
                s.phoneDiffMs?.let { d ->
                    Text(
                        tr("Geräteuhr gegenüber DCF77: {0} s (nur Anzeige, ±0,1 s)", "%+.1f".format(I18n.locale, -d / 1000.0)),
                        color = TextDim,
                        fontSize = Type.Caption,
                        lineHeight = 16.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                Announcements(m)
            } else {
                Text("--:--:--", fontSize = Type.Keypad, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = TextDim)
                val p = s.pending
                Text(
                    if (p != null) tr("Gelesen: {0}, wird mit der nächsten Minute bestätigt", "%02d:%02d".format(p.hour, p.minute))
                    else tr("Noch keine Uhrzeit. Die erste braucht zwei bis drei Minuten."),
                    color = TextDim,
                    fontSize = Type.Caption,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** The status bits of the last confirmed minute. */
@Composable
private fun Announcements(m: Dcf77Code.Minute) {
    val lines = buildList {
        if (m.announceZone) add(tr("Angekündigt: Wechsel zwischen MEZ und MESZ am Ende dieser Stunde"))
        if (m.announceLeap) add(tr("Angekündigt: Schaltsekunde am Ende dieser Stunde"))
        if (m.leapSecond) add(tr("Diese Minute hatte eine Schaltsekunde"))
        if (m.callBit) add(tr("Rufbit gesetzt: Unregelmäßigkeit beim Sender"))
    }
    if (lines.isEmpty()) Text(tr("Keine Ankündigungen"), color = TextDim, fontSize = Type.Caption)
    lines.forEach { Text(it, color = Warn, fontSize = Type.Caption, lineHeight = 16.sp, textAlign = TextAlign.Center) }
}

/** 60 cells, one per second of the current minute: 0, 1, unclear, or the minute marker. */
@Composable
private fun SecondsCard(s: Dcf77State) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (s.minuteSync) tr("Sekunden dieser Minute") else tr("Sekunden (Minutenanfang noch nicht gefunden)"),
                fontSize = Type.Title,
                fontWeight = FontWeight.Bold,
            )
            for (row in 0 until 6) {
                Row(Modifier.widthIn(max = 440.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {  // tablets: no giant cells
                    for (col in 0 until 10) {
                        val i = row * 10 + col
                        Cell(i, s.cells.getOrNull(i), s.quality.getOrNull(i) ?: 0f, Modifier.weight(1f))
                    }
                }
            }
            Text(
                tr("1–14 Fremddaten (Warnungen, Wetter), nicht angezeigt · 15 Rufbit · 16 Ankündigung Zeitzone · 17/18 MESZ/MEZ · 19 Ankündigung Schaltsekunde · 21–28 Minute · 29–35 Stunde · 36–58 Datum · 59 ohne Absenkung: Minutenanfang"),
                color = TextDim,
                fontSize = Type.Hint,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun Cell(i: Int, sym: Byte?, q: Float, modifier: Modifier) {
    val unclear = sym != null && (sym == Dcf77Code.UNCLEAR || q < 0.4f)
    val text = when {
        sym == null -> ""
        unclear -> "?"
        i in 1..14 -> "·"  // third-party data: received, contents not shown
        sym == Dcf77Code.ONE -> "1"
        else -> "0"
    }
    val fill = when {
        sym == null -> Color.Transparent
        unclear -> Warn.copy(alpha = 0.25f)
        sym == Dcf77Code.ONE && i !in 1..14 -> Accent.copy(alpha = 0.35f)
        else -> Surface2
    }
    Box(
        modifier.aspectRatio(1f).background(fill, RoundedCornerShape(Corner.XS)).border(1.dp, Surface2, RoundedCornerShape(Corner.XS)),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = Type.Caption, fontFamily = FontFamily.Monospace, color = if (unclear) Warn else TextMain, maxLines = 1)
    }
}

/** Carrier, second clock, depth of the reductions. */
@Composable
private fun ReceptionCard(s: Dcf77State) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tr("Empfang"), fontSize = Type.Title, fontWeight = FontWeight.Bold)
            InfoRow(
                tr("Träger"),
                if (s.carrier && !s.snrDb.isNaN()) tr("{0} dB über Rauschen · {1} Hz Ablage", "%.0f".format(s.snrDb), "%+.0f".format(s.offsetHz))
                else if (s.running) tr("nicht gefunden") else "–",
                if (s.carrier) Good else Warn,
            )
            InfoRow(tr("Sekundentakt"), if (s.locked) tr("eingerastet") else tr("sucht"), if (s.locked) Good else Warn)
            if (s.locked) InfoRow(tr("Absenkung"), tr("auf {0} % (Soll etwa 15 %)", "%.0f".format(s.lowLevel * 100)), TextMain)
            InfoRow(tr("Minutenanfang"), if (s.minuteSync) tr("gefunden") else tr("sucht"), if (s.minuteSync) Good else Warn)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TextDim, fontSize = Type.Label, modifier = Modifier.weight(0.4f))
        Text(value, color = color, fontSize = Type.Label, modifier = Modifier.weight(0.6f))
    }
}
