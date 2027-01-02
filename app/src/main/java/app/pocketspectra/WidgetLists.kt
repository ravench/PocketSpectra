// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import app.pocketspectra.data.formatMhz
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import app.pocketspectra.sdr.Aircraft
import app.pocketspectra.sdr.AutoRecorder
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.IsmDevice
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.RecPlan
import app.pocketspectra.ui.mainValues
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The widgets with a list: [FavoritesWidget], [AircraftWidget], [SensorWidget] and [RecorderWidget].
 * They show as many rows as their height has room for. As the others ([Widgets]) they are drawn
 * only when something they show changes, and only while one is on the home screen.
 */
object WidgetLists {
    /** A row: a name, what stands beside it, whether it is the one running and what a tap does. */
    internal data class Line(val title: String, val value: String = "", val on: Boolean = false, val uri: String? = null)

    /** What a list widget shows: its title, the rows (or [hint] without any) and the start/stop button. */
    internal data class ListView(val title: String, val lines: List<Line>, val hint: String, val playing: Boolean? = null)

    private const val MAX = 12

    fun watch(ctx: Context) {
        val app = ctx.applicationContext
        fun follow(c: Class<*>, pauseMs: Long, changes: Flow<*>) = Radio.scope.launch(Dispatchers.Default) {
            changes.conflate().collect { draw(app, c); delay(pauseMs) }
        }
        val running = combine(Radio.function, Radio.device, Widgets.noStick) { f, d, n -> Triple(f, d, n) }
        follow(FavoritesWidget::class.java, 500, combine(
            running, Radio.memories,
            Radio.dab.map { d -> Triple(d.current?.sid, d.favorites, d.stations) }.distinctUntilChanged(),
            Radio.analog.map { it.freq to it.demod }.distinctUntilChanged(),
        ) { r, _, _, _ -> r })
        // dump1090 reports every second: the widget follows every ten
        follow(AircraftWidget::class.java, 10_000, combine(running, Radio.adsb.aircraft) { _, _ -> aircraft() }.distinctUntilChanged())
        follow(RecorderWidget::class.java, 500, combine(AutoRecorder.plans, AutoRecorder.live.map { it?.plan?.id }.distinctUntilChanged()) { p, l -> p to l })
        Radio.scope.launch(Dispatchers.Default) {
            var before = emptyList<IsmDevice>()
            combine(running, Radio.rtl433.devices) { _, d -> d }.conflate().collect { d ->
                if (ids(app, SensorWidget::class.java).isNotEmpty()) {
                    // the process does not live as long as the widget: the last values are kept.
                    // Emptied by the user ("Liste leeren"): here too; empty after a start: not yet heard
                    if (d.isNotEmpty()) Radio.prefs.widgetSensors = remember(Radio.prefs.widgetSensors, d)
                    else if (before.isNotEmpty()) Radio.prefs.widgetSensors = ""
                    draw(app, SensorWidget::class.java)
                }
                before = d
                delay(5_000)
            }
        }
    }

    private val ALL = listOf(FavoritesWidget::class.java, AircraftWidget::class.java, SensorWidget::class.java, RecorderWidget::class.java)

    internal fun drawAll(ctx: Context) = ALL.forEach { draw(ctx, it) }

    private fun ids(ctx: Context, c: Class<*>): IntArray =
        AppWidgetManager.getInstance(ctx)?.getAppWidgetIds(ComponentName(ctx, c)) ?: IntArray(0)

    private fun draw(ctx: Context, c: Class<*>) = runCatching {
        for (id in ids(ctx, c)) {
            val m = AppWidgetManager.getInstance(ctx)
            m.updateAppWidget(id, views(ctx, c, heightDp(ctx, m.getAppWidgetOptions(id))))
        }
    }.onFailure { AppLog.w("Widget: $it") }.let { }

    /**
     * Height the launcher gives: the larger number is the upright one. A tablet is turned without a
     * word to the widget, it gets what fits both ways.
     */
    private fun heightDp(ctx: Context, o: Bundle?): Int {
        val cfg = ctx.resources.configuration
        val upright = cfg.smallestScreenWidthDp < 600 && cfg.orientation == Configuration.ORIENTATION_PORTRAIT
        return o?.getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            ?.takeIf { it > 0 } ?: 110
    }

    /** Rows of [rowDp] under the title line. */
    internal fun rows(heightDp: Int, rowDp: Int): Int = ((heightDp - 46) / rowDp).coerceIn(1, MAX)

    internal fun views(ctx: Context, c: Class<*>, heightDp: Int): RemoteViews = when (c) {
        FavoritesWidget::class.java -> favoriteViews(ctx, favorites(), rows(heightDp, 48))
        AircraftWidget::class.java -> listViews(ctx, aircraft(), rows(heightDp, 23), c, "ADSB")
        SensorWidget::class.java -> listViews(ctx, sensors(), rows(heightDp, 23), c, "ISM")
        else -> recorderViews(ctx, recorder(AutoRecorder.plans.value, AutoRecorder.live.value?.plan?.id, System.currentTimeMillis()), rows(heightDp, 40))
    }

    // ------------------------------------------------------------------ contents

    /** The DAB+ favourites and the stored channels; with many of both, half the room for each. */
    internal fun favorites(): ListView {
        val f = Radio.function.value
        val d = Radio.dab.value
        val a = Radio.analog.value
        val dab = d.stations.filter { it.sid in d.favorites }.map {
            Line(it.label, "DAB+", on = f == Function.DAB && d.current?.sid == it.sid, uri = "dab:${it.sid}")
        }
        val mem = Radio.memories.value.map {
            Line(it.name, formatMhz(it.freq), on = f == Function.RADIO && a.freq == it.freq && a.demod == it.demod, uri = "mem:${it.id}")
        }
        // as many as the widget may ever show (two in a row)
        val n = MAX * 2
        val fromDab = dab.take(maxOf(n / 2, n - mem.size))
        val state = Widgets.radioView()
        return ListView(
            tr("Favoriten") + if (state.playing) "" else " · " + state.sub,
            fromDab + mem.take(n - fromDab.size),
            tr("Noch keine Favoriten: Kanal mit dem Lesezeichen oder DAB+-Sender mit dem Stern merken"),
            playing = f != Function.IDLE,
        )
    }

    /** The nearest aircraft first, as in the app's list; the lost ones are left out. */
    internal fun aircraft(list: List<Aircraft> = Radio.adsb.aircraft.value, on: Boolean = Radio.function.value == Function.ADSB): ListView {
        val seen = if (on) list.filter { !it.stale } else emptyList()
        return ListView(
            tr("Flugzeuge") + if (seen.isEmpty()) "" else " · ${seen.size}",
            seen.take(MAX).map { a ->
                Line(
                    a.callsign ?: a.hex,
                    listOfNotNull(
                        if (a.onGround) tr("Boden") else a.altitudeFt?.let { String.format(I18n.locale, "%,d m", (it * 0.3048).toInt()) },
                        a.distanceKm?.let { String.format(I18n.locale, "%.0f km", it) },
                    ).joinToString(" · "),
                )
            },
            if (on) tr("Warte auf Flugzeuge …") else if (Widgets.noStick.value) tr("Kein Stick") else tr("Gestoppt"),
            playing = on,
        )
    }

    /** The stored values [old] with those of [devices], the ones heard last, as JSON. */
    internal fun remember(old: String, devices: List<IsmDevice>): String {
        val all = LinkedHashMap<String, JSONObject>()
        runCatching { JSONArray(old) }.getOrNull()?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { all[it.getString("k")] = it } }
        for (d in devices) {
            val battery = tr("Batterie")
            val level = tr("Pegel")
            val v = mainValues(d.fields).filter { it.first != battery && it.first != level }.take(3).joinToString(" · ") { it.second }
            if (v.isEmpty()) continue
            val name = d.model.replace('-', ' ') + (d.channel?.let { " " + tr("Kanal {0}", it) } ?: "")
            all[d.key] = JSONObject().put("k", d.key).put("n", name).put("v", v).put("t", d.lastSeen)
        }
        return JSONArray(all.values.sortedByDescending { it.getLong("t") }.take(MAX)).toString()
    }

    internal fun sensors(stored: String = Radio.prefs.widgetSensors, on: Boolean = Radio.function.value == Function.ISM, now: Long = System.currentTimeMillis()): ListView {
        val a = runCatching { JSONArray(stored) }.getOrNull()
        val lines = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map { Line(it.getString("n"), it.getString("v") + " · " + age(it.getLong("t"), now)) }
        return ListView(
            tr("Sensoren"), lines,
            if (on) tr("Warte auf Sensoren …") else if (Widgets.noStick.value) tr("Kein Stick") else tr("Noch keine Werte: mit ▶ den Empfang starten"),
            playing = on,
        )
    }

    /** When a value was heard: always with the weekday (the widget is not drawn anew at midnight), the date after six days. */
    private fun age(t: Long, now: Long): String =
        if (now - t < 6 * 86_400_000L) SimpleDateFormat("EEE", I18n.locale).format(Date(t)) + " " + DateFormat.getTimeInstance(DateFormat.SHORT, I18n.locale).format(Date(t))
        else DateFormat.getDateInstance(DateFormat.SHORT, I18n.locale).format(Date(t))

    /** The running program first, then the planned ones by their start, then the others. */
    internal fun recorder(plans: List<RecPlan>, running: Long?, now: Long): ListView {
        fun next(p: RecPlan) = p.nextAt.takeIf { p.armed && it > now }
        return ListView(
            tr("Auto-Recorder"),
            plans.sortedWith(compareBy({ it.id != running }, { next(it) ?: Long.MAX_VALUE })).take(MAX).map { p ->
                Line(p.name, if (p.id == running) tr("Empfang läuft") else next(p)?.let { Widgets.clock(it, now) } ?: "", on = p.id == running, uri = "rec:${p.id}")
            },
            tr("Noch keine Programme."),
        )
    }

    // ------------------------------------------------------------------ views

    /** A tap on a row ([uri] tells them apart) or on a button of the widget [c]. */
    private fun tap(ctx: Context, c: Class<*>, action: String, uri: String? = null) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, c).setAction(action).apply { uri?.let { data = Uri.parse("pocketspectra:$it") } }, PendingIntent.FLAG_IMMUTABLE,
    )

    private fun frame(ctx: Context, v: ListView, open: PendingIntent) = RemoteViews(ctx.packageName, R.layout.widget_list).apply {
        setTextViewText(R.id.widget_title, v.title)
        setOnClickPendingIntent(android.R.id.background, open)
        removeAllViews(R.id.widget_rows)
        setTextViewText(R.id.widget_hint, v.hint)
        setViewVisibility(R.id.widget_hint, if (v.lines.isEmpty()) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.widget_play, if (v.playing == null) View.GONE else View.VISIBLE)
        setImageViewResource(R.id.widget_play, if (v.playing == true) R.drawable.widget_stop else R.drawable.widget_play)
        setContentDescription(R.id.widget_play, if (v.playing == true) tr("Stopp") else tr("Start"))
    }

    private fun listViews(ctx: Context, v: ListView, rows: Int, c: Class<*>, page: String) = frame(ctx, v, Widgets.openDecoder(ctx, page)).apply {
        setOnClickPendingIntent(R.id.widget_play, tap(ctx, c, if (v.playing == true) ListWidget.STOP else ListWidget.START))
        for (l in v.lines.take(rows)) addView(R.id.widget_rows, RemoteViews(ctx.packageName, R.layout.widget_row_value).apply {
            setTextViewText(R.id.widget_row_title, l.title)
            setTextViewText(R.id.widget_row_value, l.value)
        })
    }

    internal fun favoriteViews(ctx: Context, v: ListView, rows: Int) = frame(ctx, v, Widgets.open(ctx, Intent.ACTION_MAIN)).apply {
        // starting is what the rows do; the button stops
        setViewVisibility(R.id.widget_play, if (v.playing == true) View.VISIBLE else View.GONE)
        setOnClickPendingIntent(R.id.widget_play, tap(ctx, FavoritesWidget::class.java, ListWidget.STOP))
        for (pair in v.lines.take(rows * 2).chunked(2)) addView(R.id.widget_rows, RemoteViews(ctx.packageName, R.layout.widget_row_pair).apply {
            val cells = listOf(Triple(R.id.widget_cell1, R.id.widget_cell1_title, R.id.widget_cell1_sub), Triple(R.id.widget_cell2, R.id.widget_cell2_title, R.id.widget_cell2_sub))
            cells.forEachIndexed { i, (cell, title, sub) ->
                val l = pair.getOrNull(i)
                setViewVisibility(cell, if (l == null) View.INVISIBLE else View.VISIBLE)
                if (l != null) {
                    setTextViewText(title, l.title)
                    setTextViewText(sub, l.value)
                    setInt(cell, "setBackgroundResource", if (l.on) R.drawable.widget_cell_on else R.drawable.widget_cell)
                    setOnClickPendingIntent(cell, tap(ctx, FavoritesWidget::class.java, if (l.on) ListWidget.STOP else ListWidget.PICK, l.uri))
                }
            }
        })
    }

    internal fun recorderViews(ctx: Context, v: ListView, rows: Int) = frame(ctx, v, Widgets.open(ctx, Widgets.OPEN_EXTRAS)).apply {
        for (l in v.lines.take(rows)) addView(R.id.widget_rows, RemoteViews(ctx.packageName, R.layout.widget_row_button).apply {
            setTextViewText(R.id.widget_row_title, l.title)
            setTextViewText(R.id.widget_row_value, l.value)
            setImageViewResource(R.id.widget_row_play, if (l.on) R.drawable.widget_stop else R.drawable.widget_play)
            setContentDescription(R.id.widget_row_play, l.title + ": " + if (l.on) tr("Stopp") else tr("Jetzt starten"))
            // one program at a time: the others cannot be started while one runs
            val free = l.on || v.lines.none { it.on }
            setViewVisibility(R.id.widget_row_play, if (free) View.VISIBLE else View.INVISIBLE)
            setOnClickPendingIntent(R.id.widget_row_play, tap(ctx, RecorderWidget::class.java, if (l.on) ListWidget.STOP else ListWidget.PICK, l.uri))
        })
    }

    /** A row was tapped: the station, channel or program [uri] names; gone by now: nothing. */
    internal fun pick(uri: String) {
        val id = uri.substringAfter(':')
        when (uri.substringBefore(':')) {
            "dab" -> Radio.dab.value.stations.firstOrNull { it.sid.toString() == id }?.let { Widgets.startWith { Radio.dabPlay(it) } }
            "mem" -> Radio.memories.value.firstOrNull { it.id.toString() == id }?.let { Widgets.startWith { Radio.tuneMemory(it) } }
            "rec" -> AutoRecorder.plans.value.firstOrNull { it.id.toString() == id }?.let { AutoRecorder.start(it) }
        }
    }
}

/** What the list widgets share: drawn when added or resized; the taps. */
abstract class ListWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = Widgets.refresh(context, this)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) = Widgets.refresh(context, this)

    /** The start button. */
    protected open fun start() {}

    /** As "Stopp" in the notification. */
    protected open fun stop() = Radio.shutdown(release = !Radio.screenShown)

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            START -> Widgets.startWith { start() }
            STOP -> stop()
            PICK -> intent.data?.schemeSpecificPart?.let { WidgetLists.pick(it) }
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        const val START = "app.pocketspectra.LIST_START"
        const val STOP = "app.pocketspectra.LIST_STOP"
        const val PICK = "app.pocketspectra.LIST_PICK"
    }
}

/** The DAB+ favourites and the stored channels as buttons. */
class FavoritesWidget : ListWidget()

/** The nearest aircraft while ADS-B runs. */
class AircraftWidget : ListWidget() {
    override fun start() = Radio.startAdsb()
}

/** The last values of the radio sensors. */
class SensorWidget : ListWidget() {
    override fun start() {
        Radio.startIsm()
    }

    /** The last one is gone from the home screen: nothing needs the stored values any more. */
    override fun onDisabled(context: Context) {
        Radio.prefs.widgetSensors = ""
    }
}

/** The auto recorder's programs, each with a start button. */
class RecorderWidget : ListWidget() {
    override fun stop() = AutoRecorder.stop()
}
