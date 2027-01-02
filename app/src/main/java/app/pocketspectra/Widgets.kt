// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import app.pocketspectra.data.formatMhz
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import app.pocketspectra.sat.DEFAULT_CHOSEN_SATELLITES
import app.pocketspectra.sat.Observer
import app.pocketspectra.sat.Pass
import app.pocketspectra.sat.SATELLITES
import app.pocketspectra.sat.compass
import app.pocketspectra.sat.findPasses
import app.pocketspectra.sdr.AutoRecorder
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.RecPlan
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The home screen widgets: [RadioWidget] (station, start/stop, station back/forward) and
 * [PassWidget] (next satellite passes, the auto recorder's next start); those with a list are in
 * [WidgetLists]. The app updates them when
 * something they show changes; there is no periodic update, only one alarm that does not wake the
 * phone, at the end of the first pass shown. Nothing is downloaded and no location is requested:
 * the passes come from the stored elements and the stored location.
 */
object Widgets {
    const val OPEN_SATELLITES = "app.pocketspectra.OPEN_SATELLITES"
    const val OPEN_EXTRAS = "app.pocketspectra.OPEN_EXTRAS"
    /** followed by the decoder's id */
    const val OPEN_DECODER = "app.pocketspectra.OPEN_DECODER."

    /** What the radio widget shows. */
    internal data class RadioView(val title: String, val sub: String, val playing: Boolean, val skip: Boolean)

    /** The start button found no stick; shown until something receives or a stick is open. */
    internal val noStick = MutableStateFlow(false)

    private fun ids(ctx: Context, c: Class<*>): IntArray =
        AppWidgetManager.getInstance(ctx)?.getAppWidgetIds(ComponentName(ctx, c)) ?: IntArray(0)

    /** Follows the radio, the programs and the orbital elements for as long as the process lives. */
    fun watch(ctx: Context) {
        val app = ctx.applicationContext
        Radio.scope.launch(Dispatchers.Default) {
            // the texts only, not every reading: a change is drawn at once, then at most two a second
            combine(
                combine(Radio.function, Radio.device, noStick) { f, d, n -> Triple(f, d, n) },
                Radio.analog.map { it.freq to it.demod }.distinctUntilChanged(),
                Radio.dab.map { it.current }.distinctUntilChanged(),
                Radio.rds.map { it.ps }.distinctUntilChanged(),
                Radio.memories,
            ) { (f, d, _), _, _, _, _ ->
                rememberSound(f)
                if (f != Function.IDLE || d is DeviceState.Connected) noStick.value = false
                radioView()
            }.distinctUntilChanged().conflate().collect { v ->
                runCatching { drawRadio(app, v) }.onFailure { AppLog.w("Widget: $it") }
                delay(500)
            }
        }
        WidgetLists.watch(app)
        Radio.scope.launch(Dispatchers.Default) {
            combine(Radio.satellites.tles, AutoRecorder.plans, AutoRecorder.live.map { it?.plan?.name }.distinctUntilChanged()) { _, _, _ -> }
                .collectLatest { drawPasses(app) }
        }
    }

    /** Draws all anew (new widget, app left, language changed). */
    fun refresh(ctx: Context, done: () -> Unit = {}) {
        val app = ctx.applicationContext
        Radio.scope.launch(Dispatchers.Default) {
            try {
                runCatching { drawRadio(app, radioView()) }.onFailure { AppLog.w("Widget: $it") }
                drawPasses(app)
                WidgetLists.drawAll(app)
            } finally { done() }
        }
    }

    // ------------------------------------------------------------------ radio

    /** Keeps which sound ran last, radio or a DAB+ station: the start button brings it back also after the app was closed. */
    private fun rememberSound(f: Function) {
        val sid = when (f) {
            Function.RADIO -> null
            Function.DAB -> Radio.dab.value.current?.sid ?: return
            else -> return
        }
        if (Radio.prefs.lastDabSid != sid) Radio.prefs.lastDabSid = sid
    }

    private fun lastStation() = Radio.prefs.lastDabSid?.let { sid -> Radio.dab.value.stations.firstOrNull { it.sid == sid } }

    internal fun radioView(): RadioView {
        val f = Radio.function.value
        val a = Radio.analog.value
        val tuned = "${a.demod.label} · ${formatMhz(a.freq)}"
        val name = Radio.memories.value.firstOrNull { it.freq == a.freq }?.name
        return when (f) {
            Function.RADIO -> RadioView(Radio.mediaTitle(), tuned, playing = true, skip = true)
            Function.DAB -> RadioView(Radio.mediaTitle(), "DAB+", playing = true, skip = true)
            Function.IDLE -> {
                val dab = lastStation()
                val state = when (val d = Radio.device.value) {
                    is DeviceState.Connecting -> tr("Verbinde …")
                    is DeviceState.Reconnecting -> tr("Verbinde …")
                    DeviceState.WaitingForPermission -> tr("Zugriff auf den Stick in der App erlauben")
                    is DeviceState.Error -> d.message
                    else -> if (noStick.value) tr("Kein Stick") else tr("Gestoppt")
                }
                RadioView(dab?.label ?: name ?: formatMhz(a.freq), state, playing = false, skip = false)
            }
            else -> RadioView(AutoRecorder.label(f), tr("Empfang läuft"), playing = true, skip = false)
        }
    }

    /** The start button: what was heard last, a DAB+ station or the radio. */
    internal fun start() = startWith {
        val dab = lastStation()
        if (dab != null) Radio.dabPlay(dab) else Radio.startRadio()
    }

    /** Runs [go], the start of a reception, and notes when there was no stick for it. */
    internal fun startWith(go: () -> Unit) {
        noStick.value = false
        go()
        if (Radio.function.value == Function.IDLE && Radio.device.value == DeviceState.NoDevice) noStick.value = true
    }

    internal fun radioViews(ctx: Context, v: RadioView) = RemoteViews(ctx.packageName, R.layout.widget_radio).apply {
        setTextViewText(R.id.widget_title, v.title)
        setTextViewText(R.id.widget_sub, v.sub)
        setImageViewResource(R.id.widget_play, if (v.playing) R.drawable.widget_stop else R.drawable.widget_play)
        setContentDescription(R.id.widget_play, if (v.playing) tr("Stopp") else tr("Start"))
        setContentDescription(R.id.widget_prev, tr("Sender zurück"))
        setContentDescription(R.id.widget_next, tr("Sender weiter"))
        for (b in listOf(R.id.widget_prev, R.id.widget_next)) setViewVisibility(b, if (v.skip) View.VISIBLE else View.GONE)
        fun act(id: Int, action: String) = setOnClickPendingIntent(
            id, PendingIntent.getBroadcast(ctx, 0, Intent(ctx, RadioWidget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        )
        act(R.id.widget_play, if (v.playing) RadioWidget.STOP else RadioWidget.START)
        act(R.id.widget_prev, RadioWidget.PREV)
        act(R.id.widget_next, RadioWidget.NEXT)
        setOnClickPendingIntent(R.id.widget_open, open(ctx, Intent.ACTION_MAIN))
    }

    private fun drawRadio(ctx: Context, v: RadioView) {
        val ids = ids(ctx, RadioWidget::class.java)
        if (ids.isNotEmpty()) AppWidgetManager.getInstance(ctx).updateAppWidget(ids, radioViews(ctx, v))
    }

    /** The app at the page [action] asks for ([OPEN_SATELLITES], [OPEN_EXTRAS]) or as it was left. */
    internal fun open(ctx: Context, action: String) =
        PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    /** The app at the decoder [id]. */
    internal fun openDecoder(ctx: Context, id: String) = open(ctx, OPEN_DECODER + id)

    // ------------------------------------------------------------------ passes

    /** Clock time of [t], with the weekday when it is not the day of [now]. */
    internal fun clock(t: Long, now: Long): String {
        fun day(x: Long) = Calendar.getInstance().apply { timeInMillis = x }.let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
        val time = DateFormat.getTimeInstance(DateFormat.SHORT, I18n.locale).format(Date(t))
        return if (day(t) == day(now)) time else SimpleDateFormat("EEE", I18n.locale).format(Date(t)) + " " + time
    }

    /** "ISS · 19:42–19:52 · 62° · SW → O" */
    internal fun passLine(name: String, p: Pass, now: Long): String =
        "$name · ${clock(p.aos, now)}–${DateFormat.getTimeInstance(DateFormat.SHORT, I18n.locale).format(Date(p.los))} · ${p.maxElevation.toInt()}° · ${compass(p.aosAzimuth)} → ${compass(p.losAzimuth)}"

    /** The auto recorder's line: the running program or the next planned start, null without either. */
    internal fun recorderLine(plans: List<RecPlan>, running: String?, now: Long): String? {
        if (running != null) return tr("Auto-Recorder läuft: {0}", running)
        val next = plans.filter { it.armed && it.nextAt > now }.minByOrNull { it.nextAt } ?: return null
        return tr("Auto-Recorder {0}: {1}", clock(next.nextAt, now), next.name)
    }

    /** The next passes of the chosen satellites, as on the satellite page; null without a location. */
    internal fun nextPasses(now: Long): List<Pair<String, Pass>>? {
        // the stored location only: a widget does not ask the phone for its position in the background
        val lat = Radio.prefs.obsLat
        val lon = Radio.prefs.obsLon
        if (lat.isNaN() || lon.isNaN()) return null
        val chosen = Radio.prefs.satChosen ?: DEFAULT_CHOSEN_SATELLITES
        val tles = Radio.satellites.tles.value
        return SATELLITES.filter { it.catalog in chosen && (Radio.prefs.satShowInactive || it.active) }.flatMap { s ->
            val tle = tles[s.catalog] ?: return@flatMap emptyList()
            runCatching { findPasses(tle, Observer(lat, lon), now - 20 * 60_000L, 36, Radio.prefs.satMinEl.toDouble()) }.getOrDefault(emptyList()).map { s.name to it }
        }.filter { it.second.los > now }.sortedBy { it.second.aos }.take(3)
    }

    internal fun passViews(ctx: Context, passes: List<Pair<String, Pass>>?, rec: String?, now: Long) = RemoteViews(ctx.packageName, R.layout.widget_pass).apply {
        setTextViewText(R.id.widget_title, tr("Nächste Überflüge"))
        val lines = when {
            passes == null -> listOf(tr("Standort fehlt: antippen und eingeben"))
            passes.isEmpty() -> listOf(tr("Kein Überflug in den nächsten 36 Stunden"))
            else -> passes.map { (n, p) -> passLine(n, p, now) }
        }
        listOf(R.id.widget_pass1, R.id.widget_pass2, R.id.widget_pass3).forEachIndexed { i, id ->
            setTextViewText(id, lines.getOrElse(i) { "" })
            setViewVisibility(id, if (i < lines.size) View.VISIBLE else View.GONE)
        }
        setTextViewText(R.id.widget_rec, rec.orEmpty())
        setViewVisibility(R.id.widget_rec, if (rec != null) View.VISIBLE else View.GONE)
        setOnClickPendingIntent(android.R.id.background, open(ctx, OPEN_SATELLITES))
        setOnClickPendingIntent(R.id.widget_rec, open(ctx, OPEN_EXTRAS))
    }

    private fun drawPasses(ctx: Context) {
        val ids = ids(ctx, PassWidget::class.java)
        if (ids.isEmpty()) return
        runCatching {
            val now = System.currentTimeMillis()
            val passes = nextPasses(now)
            val rec = recorderLine(AutoRecorder.plans.value, AutoRecorder.live.value?.plan?.name, now)
            AppWidgetManager.getInstance(ctx).updateAppWidget(ids, passViews(ctx, passes, rec, now))
            // when the first pass is over (or later, with none) the next ones move up; the phone is not woken for it
            val at = passes?.minOfOrNull { it.second.los }?.plus(1_000) ?: (now + 6 * 3_600_000L)
            ctx.getSystemService(AlarmManager::class.java).set(
                AlarmManager.RTC, at,
                PendingIntent.getBroadcast(ctx, 0, Intent(ctx, PassWidget::class.java).setAction(PassWidget.REFRESH), PendingIntent.FLAG_IMMUTABLE),
            )
        }.onFailure { AppLog.w("Widget: $it") }
    }

    /** Draws from a receiver: Android keeps the process until the drawing is done. */
    internal fun refresh(ctx: Context, r: BroadcastReceiver) {
        val pending = r.goAsync()
        refresh(ctx) { pending?.finish() }
    }
}

/** Station, start/stop and station back/forward. */
class RadioWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.refresh(context, this)

    /** The buttons. A tap on a widget may start the stick service although the app is closed. */
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            START -> Widgets.start()
            // as "Stopp" in the notification
            STOP -> Radio.shutdown(release = !Radio.screenShown)
            PREV -> Radio.skipStation(-1)
            NEXT -> Radio.skipStation(1)
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        const val START = "app.pocketspectra.WIDGET_START"
        const val STOP = "app.pocketspectra.WIDGET_STOP"
        const val PREV = "app.pocketspectra.WIDGET_PREV"
        const val NEXT = "app.pocketspectra.WIDGET_NEXT"
    }
}

/** The next satellite passes and the auto recorder's next start. */
class PassWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.refresh(context, this)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == REFRESH) Widgets.refresh(context, this) else super.onReceive(context, intent)
    }

    /** The last one was taken off the home screen: no more alarm. */
    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(
            PendingIntent.getBroadcast(context, 0, Intent(context, PassWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE),
        )
    }

    companion object {
        const val REFRESH = "app.pocketspectra.WIDGET_REFRESH"
    }
}
