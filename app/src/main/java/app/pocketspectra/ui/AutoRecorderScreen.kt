// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.pocketspectra.sdr.AutoRecorderFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.pocketspectra.ReportView
import app.pocketspectra.data.Demod
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount
import app.pocketspectra.sat.SATELLITES
import app.pocketspectra.sdr.AutoRecorder
import app.pocketspectra.sdr.FT8_BANDS
import app.pocketspectra.sdr.Ft8Mode
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.RecPlan
import app.pocketspectra.sdr.RecReport
import app.pocketspectra.sdr.RecStart
import app.pocketspectra.sdr.RecStep
import app.pocketspectra.sdr.VoiceChoice
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.delay

/** Date and time of a planned start ("Mi 16.12. 19:14"). */
private fun whenText(ms: Long): String = SimpleDateFormat("EE dd.MM. HH:mm", I18n.locale).format(Date(ms))

/** How long is left ("4:05"). */
private fun leftText(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** How a program starts, for its card. */
private fun startText(p: RecPlan): String {
    val rep = if (p.repeat) " · " + (if (p.start == RecStart.PASS) tr("jeder Überflug") else tr("täglich")) else ""
    return when (p.start) {
        RecStart.NOW -> tr("Start von Hand")
        RecStart.TIME -> (if (p.armed && p.nextAt > 0) tr("Start {0}", whenText(p.nextAt)) else tr("Uhrzeit {0} (nicht geplant)", whenText(p.at))) + rep
        RecStart.PASS -> {
            val sat = SATELLITES.firstOrNull { it.catalog == p.sat }?.name ?: "?"
            (if (p.armed && p.nextAt > 0) tr("Überflug {0}: Start {1}", sat, whenText(p.nextAt)) else tr("Überflug {0} (nicht geplant)", sat)) + rep
        }
    }
}

private fun stepsText(p: RecPlan): String =
    p.steps.joinToString(" → ") { s -> AutoRecorder.stepLabel(s) + if (s.sat != null && p.start == RecStart.PASS && s.sat == p.sat) "" else " ${s.minutes} min" } +
        when (p.rounds) { 1 -> ""; 0 -> " · " + tr("endlos"); else -> " · " + tr("{0} Durchläufe", p.rounds) }

/**
 * Extras → Auto-Recorder: programs of functions (analog or a decoder, frequency, minutes) that run
 * in the background, by hand, at a time or at a satellite pass, and the reports they wrote.
 */
@Composable
fun AutoRecorderScreen() {
    val ctx = LocalContext.current
    val plans by AutoRecorder.plans.collectAsState()
    val live by AutoRecorder.live.collectAsState()
    val reports by AutoRecorder.reports.collectAsState()
    var edit by remember { mutableStateOf<RecPlan?>(null) }
    var delete by remember { mutableStateOf<RecPlan?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { AutoRecorder.refreshReports() }
    // the remaining time ticks only while a program runs
    val running = live != null
    LaunchedEffect(running) { while (running) { now = System.currentTimeMillis(); delay(1_000) } }
    val exact = remember(plans) { AutoRecorder.alarm.exact }

    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text(
                tr("Ein Programm nimmt nacheinander mit Analog oder Decodern auf, auch mit ausgeschaltetem Bildschirm, und schreibt am Ende einen Bericht mit allen Resultaten (HTML, als PDF druckbar)."),
                color = TextDim, fontSize = Type.Label,
            )
        }
        live?.let { l ->
            item {
                Surface(color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Läuft: {0}", l.plan.name), fontWeight = FontWeight.SemiBold, color = Accent)
                            val s = l.plan.steps.getOrNull(l.step)
                            Text(
                                listOfNotNull(
                                    if (l.plan.rounds != 1) tr("Durchlauf {0}", l.round) else null,
                                    tr("Schritt {0}/{1}", l.step + 1, l.plan.steps.size),
                                    s?.let { AutoRecorder.stepLabel(it) },
                                ).joinToString(" · "),
                                fontSize = Type.Caption,
                            )
                            Text(trCount(l.results, N("noch {0} · {1} Resultat"), N("noch {0} · {1} Resultate"), leftText(l.stepEnd - now), l.results), color = TextDim, fontSize = Type.Caption)
                        }
                        FilledTonalButton(onClick = { AutoRecorder.stop() }) {
                            Icon(Icons.Default.Stop, null)
                            Text(tr("Stopp"))
                        }
                    }
                }
            }
        }
        if (plans.any { it.armed } && !exact) {
            item {
                Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(tr("Android erlaubt keine genauen Startzeiten: geplante Programme können einige Minuten zu spät beginnen."), color = Warn, fontSize = Type.Caption)
                        TextButton(onClick = { AutoRecorder.alarm.requestExact(ctx) }) { Text(tr("Genaue Startzeit erlauben")) }
                    }
                }
            }
        }
        if (AutoRecorder.keepAwake != null) item {
            val on by AutoRecorder.keepAwakeOn.collectAsState()
            val err by AutoRecorder.awakeError.collectAsState()
            Column {
                SwitchRow(
                    tr("Wach bleiben, solange ein Programm geplant ist"),
                    tr("Im Ruhezustand (z. B. Laptop zugeklappt) startet kein Programm. Eingeschaltet schläft der Rechner nicht ein, solange ein Programm geplant ist oder läuft; das braucht in dieser Zeit Akku."),
                    on,
                ) { AutoRecorder.setKeepAwake(it) }
                err?.let { Text(tr("Wach halten geht nicht: {0}", it), color = Warn, fontSize = Type.Caption) }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(end = 8.dp)) { FitText(tr("Programme"), fontWeight = FontWeight.Bold, maxSize = Type.Title) }
                FilledTonalButton(onClick = { edit = newPlan() }) {
                    Icon(Icons.Default.Add, null)
                    Text(tr("Neues Programm"))
                }
            }
        }
        item { PlanFile(plans) { error = it } }
        if (plans.isEmpty()) item { Text(tr("Noch keine Programme."), color = TextDim, fontSize = Type.Label) }
        items(plans, key = { it.id }) { p ->
            Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp, end = 4.dp)) {
                    Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                    Text(stepsText(p), color = TextDim, fontSize = Type.Hint)
                    Text(startText(p), color = if (p.armed) Accent else TextDim, fontSize = Type.Hint)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (p.start != RecStart.NOW) {
                            Switch(checked = p.armed, onCheckedChange = { on -> error = AutoRecorder.arm(p.id, on) })
                            Text(tr("geplant"), fontSize = Type.Caption, modifier = Modifier.padding(start = 6.dp))
                        }
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                            IconButton(onClick = { AutoRecorder.start(p) }, enabled = live == null) { Icon(Icons.Default.PlayArrow, tr("Jetzt starten")) }
                            IconButton(onClick = { edit = p }) { Icon(Icons.Default.Edit, tr("Bearbeiten")) }
                            IconButton(onClick = { delete = p }) { Icon(Icons.Default.Delete, tr("Löschen")) }
                        }
                    }
                }
            }
        }
        error?.let { e -> item { Text(e, color = Bad, fontSize = Type.Caption) } }
        item { Text(tr("Berichte"), fontWeight = FontWeight.Bold, fontSize = Type.Title, modifier = Modifier.padding(top = 8.dp)) }
        if (reports.isEmpty()) item { Text(tr("Noch keine Berichte."), color = TextDim, fontSize = Type.Label) }
        items(reports, key = { it.file.path }) { r -> ReportRow(r) }
    }
    edit?.let { p -> PlanDialog(p, onDismiss = { edit = null }, onSaved = { error = it; edit = null }) }
    delete?.let { p ->
        AlertDialog(
            onDismissRequest = { delete = null },
            containerColor = Surface1,
            title = { Text(tr("Programm löschen?")) },
            text = { Text(p.name) },
            confirmButton = { TextButton(onClick = { AutoRecorder.deletePlan(p.id); delete = null }) { Text(tr("Löschen")) } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text(tr("Abbrechen")) } },
        )
    }
}

/** Import and export of the programs as a text file to be edited by hand ([AutoRecorderFile]). */
@Composable
private fun PlanFile(plans: List<RecPlan>, onError: (String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var read by remember { mutableStateOf<AutoRecorderFile.Result?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)!!.use { inp ->
                        val b = inp.readNBytesCompat(AutoRecorderFile.MAX_BYTES + 1)
                        if (b.size > AutoRecorderFile.MAX_BYTES) null else AutoRecorderFile.read(String(b, Charsets.UTF_8))
                    }
                }.getOrNull()
            }
            if (r == null) onError(tr("Datei konnte nicht gelesen werden")) else { onError(null); read = r }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = AutoRecorderFile.write(plans.ifEmpty { AutoRecorderFile.examples() })
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                // "wt": a file chosen to be replaced must not keep the end of a longer old one
                runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess
            }
            onError(if (ok) null else tr("Datei konnte nicht geschrieben werden"))
        }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }) { Text(tr("Import")) }
            TextButton(onClick = { exporter.launch(AutoRecorderFile.FILE_NAME) }) { Text(tr("Export")) }
        }
        Text(
            tr("Export schreibt die Programme in eine Textdatei: was, auf welcher Frequenz, wie lange und wann. Du kannst sie bearbeiten und wieder importieren. Ohne eigene Programme stehen Beispiele darin."),
            color = TextDim, fontSize = Type.Hint,
        )
    }
    read?.let { r -> PlanImportDialog(r, plans, onDismiss = { read = null }) { read = null; onError(AutoRecorder.importPlans(r.plans).joinToString("\n").ifEmpty { null }) } }
}

/** Shows what a program file brings, and its mistakes, before anything is changed. */
@Composable
internal fun PlanImportDialog(r: AutoRecorderFile.Result, plans: List<RecPlan>, onDismiss: () -> Unit, onTake: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(tr("Programme aus der Datei")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                r.plans.forEach { p ->
                    Column {
                        Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = Type.Body)
                        Text(stepsText(p), color = TextDim, fontSize = Type.Caption)
                        if (p.armed) Text(tr("startet von selbst"), color = Accent, fontSize = Type.Caption)
                        if (plans.any { it.name == p.name }) Text(tr("ersetzt das Programm mit diesem Namen"), color = Warn, fontSize = Type.Caption)
                    }
                }
                r.errors.forEach { Text(it, color = Bad, fontSize = Type.Caption) }
            }
        },
        confirmButton = { if (r.plans.isNotEmpty()) TextButton(onClick = onTake) { Text(tr("Übernehmen")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}

private fun newPlan(): RecPlan = RecPlan(
    System.currentTimeMillis(), "",
    listOf(RecStep(Function.ADSB, minutes = 10), RecStep(Function.PAGER, AutoRecorder.defaultFreq(Function.PAGER), minutes = 10)),
)

/** One report: open, share, print (PDF), delete. */
@Composable
private fun ReportRow(r: RecReport) {
    val ctx = LocalContext.current
    val view = ReportView.impl
    var ask by remember { mutableStateOf(false) }
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                Text(r.title, fontSize = Type.Label, fontWeight = FontWeight.SemiBold)
                Text("%.0f kB".format(r.file.length() / 1024.0), color = TextDim, fontSize = Type.Hint)
            }
            if (view != null) {
                TextButton(onClick = { view.open(ctx, r.file) }) { Text(tr("Öffnen")) }
                view.print?.let { p -> TextButton(onClick = { p(ctx, r.file) }) { Text("PDF") } }
                IconButton(onClick = { view.share(ctx, r.file) }) { Icon(Icons.Default.Share, tr("Teilen")) }
            }
            IconButton(onClick = { ask = true }) { Icon(Icons.Default.Delete, tr("Löschen")) }
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        containerColor = Surface1,
        title = { Text(tr("Bericht löschen?")) },
        text = { Text(r.title) },
        confirmButton = { TextButton(onClick = { AutoRecorder.deleteReport(r); ask = false }) { Text(tr("Löschen")) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text(tr("Abbrechen")) } },
    )
}

/** Day chips for a planned start: today, tomorrow, the day after. */
private fun dayStart(offset: Int): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    add(Calendar.DAY_OF_MONTH, offset)
}.timeInMillis

/** "19:14" → minutes of the day, null when not a time. */
internal fun parseClock(s: String): Int? {
    val m = Regex("^\\s*(\\d{1,2})[:.h]?(\\d{2})\\s*$").find(s) ?: return null
    val h = m.groupValues[1].toInt()
    val min = m.groupValues[2].toInt()
    return if (h in 0..23 && min in 0..59) h * 60 + min else null
}

/** Name, steps, rounds and start of a program. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanDialog(p: RecPlan, onDismiss: () -> Unit, onSaved: (String?) -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var steps by remember { mutableStateOf(p.steps) }
    var rounds by remember { mutableStateOf(p.rounds) }
    var start by remember { mutableStateOf(p.start) }
    val at0 = if (p.at > 0) p.at else System.currentTimeMillis() + 3_600_000
    val cal = remember { Calendar.getInstance().apply { timeInMillis = at0 } }
    var day by remember { mutableStateOf(((at0 - dayStart(0)) / 86_400_000L).toInt().coerceIn(0, 2)) }
    var clock by remember { mutableStateOf("%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))) }
    var sat by remember { mutableStateOf(p.sat ?: SATELLITES.first { it.active && it.weather }.catalog) }
    var minEl by remember { mutableStateOf(p.minElevation) }
    var repeat by remember { mutableStateOf(p.repeat) }
    var stepEdit by remember { mutableStateOf<Pair<Int, RecStep>?>(null) }
    val mins = parseClock(clock)
    val at = mins?.let { dayStart(day) + it * 60_000L }
    val draft = RecPlan(
        p.id, name.trim(), steps, rounds, start, at ?: 0, if (start == RecStart.PASS) sat else null, minEl, repeat,
        armed = start != RecStart.NOW,
    )
    val pass = remember(start, sat, minEl) { if (start == RecStart.PASS) AutoRecorder.nextPass(draft) else null }
    val valid = name.isNotBlank() && steps.isNotEmpty() && (start != RecStart.TIME || at != null)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(if (p.name.isEmpty()) tr("Neues Programm") else tr("Programm bearbeiten")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(tr("Name")) }, singleLine = true)
                Text(tr("Schritte"), color = TextDim, fontSize = Type.Caption)
                steps.forEachIndexed { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${i + 1}. " + AutoRecorder.stepLabel(s) + if (s.sat != null && start == RecStart.PASS && s.sat == sat) " · " + tr("ganzer Überflug") else " · ${s.minutes} min",
                            fontSize = Type.Label, modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { steps = steps.toMutableList().apply { add(i - 1, removeAt(i)) } }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, tr("Nach oben")) }
                        IconButton(onClick = { stepEdit = i to s }) { Icon(Icons.Default.Edit, tr("Bearbeiten")) }
                        IconButton(onClick = { steps = steps.filterIndexed { j, _ -> j != i } }) { Icon(Icons.Default.Delete, tr("Löschen")) }
                    }
                }
                TextButton(onClick = { stepEdit = -1 to RecStep(Function.ADSB) }) {
                    Icon(Icons.Default.Add, null)
                    Text(tr("Schritt hinzufügen"))
                }
                Text(tr("Durchläufe"), color = TextDim, fontSize = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(1, 2, 3, 6, 12, 0).forEach { n ->
                        FilterChip(selected = rounds == n, onClick = { rounds = n }, label = { Text(if (n == 0) tr("endlos") else "$n×", fontSize = Type.Caption) })
                    }
                }
                Text(tr("Start"), color = TextDim, fontSize = Type.Caption)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = start == RecStart.NOW, onClick = { start = RecStart.NOW }, label = { Text(tr("Von Hand"), fontSize = Type.Caption) })
                    FilterChip(selected = start == RecStart.TIME, onClick = { start = RecStart.TIME }, label = { Text(tr("Uhrzeit"), fontSize = Type.Caption) })
                    FilterChip(selected = start == RecStart.PASS, onClick = {
                        start = RecStart.PASS
                        // the pass program needs a step that receives the satellite
                        if (steps.none { it.sat == sat }) steps = listOf(RecStep(Function.WXSAT, sat = sat)) + steps
                    }, label = { Text(tr("Satelliten-Überflug"), fontSize = Type.Caption) })
                }
                when (start) {
                    RecStart.TIME -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(tr("Heute"), tr("Morgen"), tr("Übermorgen")).forEachIndexed { i, l ->
                                FilterChip(selected = day == i, onClick = { day = i }, label = { Text(l, fontSize = Type.Caption) })
                            }
                        }
                        OutlinedTextField(
                            clock, { clock = it }, label = { Text(tr("Uhrzeit (HH:MM)")) }, singleLine = true, isError = mins == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(repeat, { repeat = it })
                            Text(tr("Jeden Tag wiederholen"), fontSize = Type.Label)
                        }
                    }
                    RecStart.PASS -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            SATELLITES.filter { it.active }.forEach { s ->
                                FilterChip(selected = sat == s.catalog, onClick = {
                                    val old = sat
                                    sat = s.catalog
                                    steps = steps.map { st -> if (st.sat == old) st.copy(sat = s.catalog) else st }
                                    if (steps.none { it.sat == s.catalog }) steps = listOf(RecStep(Function.WXSAT, sat = s.catalog)) + steps
                                }, label = { Text(s.name, fontSize = Type.Caption) })
                            }
                        }
                        Text(tr("Mindesthöhe über dem Horizont"), color = TextDim, fontSize = Type.Caption)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(10, 20, 30, 45).forEach { e ->
                                FilterChip(selected = minEl == e, onClick = { minEl = e }, label = { Text("$e°", fontSize = Type.Caption) })
                            }
                        }
                        Text(
                            pass?.let { tr("Nächster Überflug: {0}, {1}° hoch, {2} min", whenText(it.aos), it.maxElevation.toInt(), it.durationSec / 60) }
                                ?: if (app.pocketspectra.sdr.Radio.lastLocation() == null) tr("Für Überflüge braucht es den Standort (im Satelliten-Bildschirm).")
                                else tr("Kein passender Überflug in den nächsten 3 Tagen."),
                            fontSize = Type.Caption, color = if (pass != null) Accent else Warn,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(repeat, { repeat = it })
                            Text(tr("Jeden Überflug aufnehmen"), fontSize = Type.Label)
                        }
                    }
                    RecStart.NOW -> {}
                }
                Text(tr("Für geplante Starts muss der Stick angesteckt bleiben (oder der rtl_tcp-Server laufen)."), color = TextDim, fontSize = Type.Hint)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onSaved(AutoRecorder.savePlan(draft)) }) { Text(tr("Speichern")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
    stepEdit?.let { (i, s) ->
        StepDialog(s, onDismiss = { stepEdit = null }) { n ->
            steps = if (i < 0) steps + n else steps.mapIndexed { j, o -> if (j == i) n else o }
            stepEdit = null
        }
    }
}

/** Function, frequency, modulation or satellite and duration of one step. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepDialog(s: RecStep, onDismiss: () -> Unit, onDone: (RecStep) -> Unit) {
    var fn by remember { mutableStateOf(s.fn) }
    var mhz by remember { mutableStateOf((s.freq ?: AutoRecorder.defaultFreq(s.fn))?.let { mhzOf(it) } ?: "") }
    var demod by remember { mutableStateOf(s.demod.takeIf { s.fn == Function.RADIO } ?: Demod.WFM) }
    // the kind a decoder step runs with: as planned, for a new step what is set now
    // a new step searches with Auto; a stored one keeps its choice (NXDN48/NXDN96 show as NXDN)
    var voiceChoice by remember { mutableStateOf(s.voiceChoice ?: VoiceChoice.AUTO) }
    var ft8Mode by remember { mutableStateOf(s.ft8Mode ?: Radio.ft8Mode.value) }
    var sstvDemod by remember { mutableStateOf(s.demod.takeIf { s.fn == Function.SSTV } ?: Radio.sstvDemod.value) }
    var minutes by remember { mutableStateOf(s.minutes.toString()) }
    var sat by remember { mutableStateOf(s.sat ?: SATELLITES.first { it.active }.catalog) }
    val freq = parseFrequency(mhz, 6)
    val tunable = AutoRecorder.tunable(fn)
    val min = minutes.toIntOrNull()?.takeIf { it in 1..1440 }
    val ok = min != null && (!tunable || (freq != null && freq in app.pocketspectra.sdr.MIN_FREQ_HZ..app.pocketspectra.sdr.MAX_FREQ_HZ))
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        title = { Text(tr("Schritt")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    AutoRecorder.STEP_FUNCTIONS.forEach { f ->
                        FilterChip(selected = fn == f, onClick = {
                            if (fn != f) AutoRecorder.defaultFreq(f)?.let { mhz = mhzOf(it) }
                            fn = f
                        }, label = { Text(AutoRecorder.label(f), fontSize = Type.Caption, maxLines = 1, softWrap = false) })
                    }
                }
                if (fn == Function.WXSAT) {
                    Text(tr("Satellit"), color = TextDim, fontSize = Type.Caption)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SATELLITES.filter { it.active }.forEach { st ->
                            FilterChip(selected = sat == st.catalog, onClick = { sat = st.catalog }, label = { Text(st.name, fontSize = Type.Caption) })
                        }
                    }
                }
                if (tunable) MhzTextField(
                    mhz, { mhz = it }, label = { Text(tr("Frequenz (MHz)")) }, singleLine = true, isError = !ok && min != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                if (fn == Function.RADIO) {
                    Text(tr("Modulation"), color = TextDim, fontSize = Type.Caption)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Demod.entries.forEach { d ->
                            FilterChip(selected = demod == d, onClick = { demod = d }, label = { Text(d.label, fontSize = Type.Caption) })
                        }
                    }
                }
                if (fn == Function.DIGIVOICE || fn == Function.FT8) {
                    Text(tr("Modus"), color = TextDim, fontSize = Type.Caption)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (fn == Function.DIGIVOICE) VoiceChoice.entries.forEach { m ->
                            FilterChip(selected = voiceChoice == m, onClick = { voiceChoice = m }, label = { Text(m.label, fontSize = Type.Caption) })
                        } else Ft8Mode.entries.forEach { m ->
                            FilterChip(selected = ft8Mode == m, onClick = {
                                // a band's frequency follows the kind, as in the FT8 screen
                                FT8_BANDS.firstOrNull { it.freq(ft8Mode) == freq }?.freq(m)?.let { mhz = mhzOf(it) }
                                ft8Mode = m
                            }, label = { Text(m.label, fontSize = Type.Caption) })
                        }
                    }
                }
                if (fn == Function.SSTV) {
                    Text(tr("Modulation"), color = TextDim, fontSize = Type.Caption)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(Demod.NFM, Demod.USB, Demod.LSB).forEach { d ->
                            FilterChip(selected = sstvDemod == d, onClick = { sstvDemod = d }, label = { Text(if (d == Demod.NFM) "FM" else d.label, fontSize = Type.Caption) })
                        }
                    }
                }
                OutlinedTextField(
                    minutes, { minutes = it }, label = { Text(tr("Dauer (Minuten)")) }, singleLine = true, isError = min == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(5, 10, 15, 30, 60).forEach { m ->
                        FilterChip(selected = min == m, onClick = { minutes = m.toString() }, label = { Text("$m min", fontSize = Type.Caption) })
                    }
                }
                if (fn == Function.WXSAT) Text(tr("Im Programm „Satelliten-Überflug“ dauert der Schritt den ganzen Überflug."), color = TextDim, fontSize = Type.Hint)
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = {
                onDone(
                    RecStep(
                        fn, if (tunable) freq else null,
                        when (fn) { Function.RADIO -> demod; Function.SSTV -> sstvDemod; else -> null }, min ?: 10,
                        if (fn == Function.WXSAT) sat else null,
                        // the same choice keeps what was stored (a former NXDN96 stays NXDN96)
                        when (fn) { Function.DIGIVOICE -> if (voiceChoice == s.voiceChoice) s.mode else voiceChoice.name; Function.FT8 -> ft8Mode.name; else -> null },
                    ),
                )
            }) { Text(tr("Übernehmen")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Abbrechen")) } },
    )
}
