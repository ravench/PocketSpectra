// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.sat.Pass
import app.pocketspectra.sdr.AutoRecorder
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Engine
import app.pocketspectra.sdr.EngineApi
import app.pocketspectra.sdr.FakeEngine
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.RecPlan
import app.pocketspectra.sdr.RecStart
import java.io.File
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The home screen widgets: what they show, their buttons against the real [Radio] on a fake engine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetsTest {
    private val fake = FakeEngine()
    private var engineBefore: EngineApi? = null
    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Suppress("UNCHECKED_CAST")
    private fun flow(name: String) = Radio.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(Radio) as kotlinx.coroutines.flow.MutableStateFlow<Any?>

    @Before fun setUp() {
        app.pocketspectra.i18n.I18n.load(ctx, "de")
        Radio.init(ctx)
        engineBefore = Engine.impl
        Engine.impl = fake.api
        flow("_device").value = DeviceState.Connected("Test", listOf(0, 100, 200))
    }

    @After fun tearDown() {
        Radio.stop(); idle()
        flow("_device").value = DeviceState.NoDevice
        Engine.impl = engineBefore!!
        Radio.prefs.lastDabSid = null
        Widgets.noStick.value = false
    }

    private fun send(action: String) { RadioWidget().onReceive(ctx, android.content.Intent(ctx, RadioWidget::class.java).setAction(action)); idle() }

    /** "Stopp" closes the stick in the background; a start before that is done waits for it ("Verbinde …"). */
    private fun stickClosed() {
        val job = Radio.javaClass.getDeclaredField("netClosing").apply { isAccessible = true }.get(Radio) as kotlinx.coroutines.Job?
        val end = System.nanoTime() + 10_000_000_000
        while (job?.isCompleted == false && System.nanoTime() < end) { idle(); Thread.sleep(5) }
        assertTrue("stick still closing", job?.isCompleted != false)
    }

    /** The widget as the launcher draws it (pictures in build/widgets). */
    private fun draw(v: android.widget.RemoteViews, w: Int, h: Int, name: String): View {
        val view = v.apply(ctx, FrameLayout(ctx))
        val d = ctx.resources.displayMetrics.density
        view.measure(View.MeasureSpec.makeMeasureSpec((w * d).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((h * d).toInt(), View.MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val dir = File("build/widgets").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return view
    }

    private fun View.text(id: Int) = findViewById<TextView>(id).text.toString()

    @Test fun radioButtonsStartSkipAndStop() {
        Radio.applyPreset(100_300_000, app.pocketspectra.data.Demod.WFM, 100_000, 0); idle()
        send(RadioWidget.STOP)
        flow("_device").value = DeviceState.Connected("Test", listOf(0, 100, 200))
        assertEquals(Function.IDLE, Radio.function.value)
        val off = Widgets.radioView()
        assertFalse(off.playing); assertFalse(off.skip)
        assertEquals("Gestoppt", off.sub)
        send(RadioWidget.START)
        assertEquals(Function.RADIO, Radio.function.value)
        val on = Widgets.radioView()
        assertTrue(on.playing); assertTrue(on.skip)
        assertTrue(on.sub, "WFM" in on.sub && "100,300 MHz" in on.sub)
        val before = Radio.analog.value.freq
        send(RadioWidget.NEXT)
        assertTrue(Radio.analog.value.freq != before)
        send(RadioWidget.PREV)
        val v = draw(Widgets.radioViews(ctx, on), 320, 64, "radio_an")
        assertEquals(on.sub, v.text(R.id.widget_sub))
        assertEquals("Stopp", v.findViewById<View>(R.id.widget_play).contentDescription)
        assertEquals(View.VISIBLE, v.findViewById<View>(R.id.widget_next).visibility)
        val o = draw(Widgets.radioViews(ctx, off), 320, 64, "radio_aus")
        assertEquals("Start", o.findViewById<View>(R.id.widget_play).contentDescription)
        assertEquals(View.GONE, o.findViewById<View>(R.id.widget_next).visibility)
    }

    @Test fun startWithoutAStickSaysSo() {
        flow("_device").value = DeviceState.NoDevice
        send(RadioWidget.START)
        assertEquals(Function.IDLE, Radio.function.value)
        assertEquals("Kein Stick", Widgets.radioView().sub)
    }

    @Test fun aDecoderIsNamedAndCanBeStopped() {
        Radio.startAdsb(); idle()
        val v = Widgets.radioView()
        assertEquals("ADS-B", v.title)
        assertTrue(v.playing); assertFalse(v.skip)
        send(RadioWidget.STOP)
        assertEquals(Function.IDLE, Radio.function.value)
    }

    private val now = Calendar.getInstance().apply { clear(); set(2027, 2, 10, 19, 0) }.timeInMillis
    private fun pass(inMin: Int) = Pass(now + inMin * 60_000L, now + (inMin + 10) * 60_000L, now + (inMin + 5) * 60_000L, 62.7, 225.0, 90.0)

    @Test fun passesAndTheRecorder() {
        val passes = listOf("ISS" to pass(42), "METEOR-M2 4" to pass(130), "ISS" to pass(12 * 60))
        val plan = RecPlan(1, "ISS SSTV", emptyList(), start = RecStart.PASS, armed = true, nextAt = now + 41 * 60_000)
        val rec = Widgets.recorderLine(listOf(plan.copy(id = 2, name = "spät", nextAt = now + 90 * 60_000), plan, plan.copy(id = 3, armed = false, nextAt = now + 1)), null, now)
        assertEquals("Auto-Recorder 19:41: ISS SSTV", rec)
        assertNull(Widgets.recorderLine(listOf(plan.copy(armed = false)), null, now))
        assertEquals("Auto-Recorder läuft: ISS SSTV", Widgets.recorderLine(emptyList(), "ISS SSTV", now))
        val v = draw(Widgets.passViews(ctx, passes, rec, now), 320, 130, "pass")
        assertEquals("ISS · 19:42–19:52 · 62° · SW → O", v.text(R.id.widget_pass1))
        assertTrue(v.text(R.id.widget_pass3), Regex("ISS · Do\\.? 07:00–07:10 .*").matches(v.text(R.id.widget_pass3)))
        assertEquals(rec, v.text(R.id.widget_rec))
        val none = draw(Widgets.passViews(ctx, null, null, now), 320, 130, "pass_leer")
        assertTrue("Standort" in none.text(R.id.widget_pass1))
        assertEquals(View.GONE, none.findViewById<View>(R.id.widget_rec).visibility)
    }

    @Test fun passesComeFromTheStoredLocation() {
        val (lat, lon) = Radio.prefs.obsLat to Radio.prefs.obsLon
        try {
            Radio.prefs.obsLat = Double.NaN
            assertNull(Widgets.nextPasses(System.currentTimeMillis()))
            Radio.prefs.obsLat = 47.5; Radio.prefs.obsLon = 8.7
            Radio.prefs.satChosen = setOf(25544)
            val t = ((Radio.satellites.tles.value.getValue(25544).epochJd - 2440587.5) * 86_400_000).toLong()
            val p = assertNotNull(Widgets.nextPasses(t)).let { Widgets.nextPasses(t)!! }
            assertEquals(3, p.size)
            assertTrue(p.all { it.second.los > t } && p.zipWithNext().all { (a, b) -> a.second.aos <= b.second.aos })
        } finally { Radio.prefs.obsLat = lat; Radio.prefs.obsLon = lon; Radio.prefs.satChosen = null }
    }

    private fun rows(v: View) = v.findViewById<android.widget.LinearLayout>(R.id.widget_rows)

    @Test fun favoritesStartAndStop() {
        val mem = Radio.memories.value
        val d = Radio.dab.value
        try {
            val m = listOf(
                app.pocketspectra.data.Memory(1, "SWR3", 100_400_000, app.pocketspectra.data.Demod.WFM, 0),
                app.pocketspectra.data.Memory(2, "Tower Stuttgart mit langem Namen", 118_800_000, app.pocketspectra.data.Demod.AM, 8_000),
            )
            flow("_memories").value = m
            flow("_dab").value = d.copy(stations = listOf(app.pocketspectra.data.DabStation(77, "Radio BOB!", "Antenne DE", "5D"), app.pocketspectra.data.DabStation(78, "DLF", "DR", "5C")), favorites = setOf(77))
            val v = WidgetLists.favorites()
            assertEquals(listOf("dab:77", "mem:1", "mem:2"), v.lines.map { it.uri })
            FavoritesWidget().onReceive(ctx, android.content.Intent(ctx, FavoritesWidget::class.java).setAction(ListWidget.PICK).setData(android.net.Uri.parse("pocketspectra:mem:2"))); idle()
            assertEquals(Function.RADIO, Radio.function.value)
            assertEquals(118_800_000, Radio.analog.value.freq)
            assertEquals(listOf("mem:2"), WidgetLists.favorites().lines.filter { it.on }.map { it.uri })
            val w = draw(WidgetLists.favoriteViews(ctx, WidgetLists.favorites(), 2), 320, 136, "favoriten")
            assertEquals(2, rows(w).childCount)
            assertEquals(View.INVISIBLE, rows(w).getChildAt(1).findViewById<View>(R.id.widget_cell2).visibility)
            assertEquals(1, rows(draw(WidgetLists.favoriteViews(ctx, WidgetLists.favorites(), 1), 320, 90, "favoriten_klein")).childCount)
            FavoritesWidget().onReceive(ctx, android.content.Intent(ctx, FavoritesWidget::class.java).setAction(ListWidget.STOP)); idle()
            assertEquals(Function.IDLE, Radio.function.value)
            stickClosed()
            flow("_device").value = DeviceState.NoDevice
            WidgetLists.pick("mem:1"); WidgetLists.pick("mem:99"); idle()
            assertTrue(WidgetLists.favorites().title, "Kein Stick" in WidgetLists.favorites().title)
            flow("_memories").value = emptyList<Any>()
            flow("_dab").value = d.copy(stations = emptyList(), favorites = emptySet())
            val e = draw(WidgetLists.favoriteViews(ctx, WidgetLists.favorites(), 2), 320, 136, "favoriten_leer")
            assertEquals(View.VISIBLE, e.findViewById<View>(R.id.widget_hint).visibility)
        } finally { flow("_memories").value = mem; flow("_dab").value = d }
    }

    private fun plane(hex: String, call: String?, ft: Int?, km: Double?, seen: Double = 1.0, ground: Boolean = false) =
        app.pocketspectra.sdr.Aircraft(hex, call, ft, ground, null, null, null, null, null, null, seen, null, null, 5, null, distanceKm = km)

    @Test fun aircraft() {
        val l = listOf(plane("3c6444", "DLH4AB", 36_000, 12.3), plane("4ca123", null, null, null), plane("4b1234", "SWR1", 0, 3.0, ground = true), plane("400000", "ALT", 1000, 1.0, seen = 100.0))
        val v = WidgetLists.aircraft(l, on = true)
        assertEquals("Flugzeuge · 3", v.title)
        assertEquals(listOf("10.972 m · 12 km", "", "Boden · 3 km"), v.lines.map { it.value })
        assertTrue(WidgetLists.aircraft(l, on = false).lines.isEmpty())
        assertEquals("Gestoppt", WidgetLists.aircraft(l, on = false).hint)
        val w = draw(WidgetLists.views(ctx, AircraftWidget::class.java, 110), 320, 110, "flugzeuge_aus")
        assertEquals("Start", w.findViewById<View>(R.id.widget_play).contentDescription)
        AircraftWidget().onReceive(ctx, android.content.Intent(ctx, AircraftWidget::class.java).setAction(ListWidget.START)); idle()
        assertEquals(Function.ADSB, Radio.function.value)
        assertEquals("Warte auf Flugzeuge …", WidgetLists.aircraft(emptyList()).hint)
    }

    private fun sensor(key: String, t: Long, vararg f: Pair<String, Any>) = app.pocketspectra.sdr.IsmDevice(key, key, "1", null, mapOf(*f), t, t, 1)

    @Test fun sensorsKeepTheirLastValues() {
        val a = WidgetLists.remember("", listOf(sensor("Nexus-TH", now, "temperature_C" to 21.4, "humidity" to 48, "battery_ok" to 1), sensor("Taste", now + 1)))
        // another reception, the first sensor not heard again: still there; nothing readable: left out
        val b = WidgetLists.remember(a, listOf(sensor("Bresser-6in1", now + 60_000, "temperature_C" to 7.9)))
        val v = WidgetLists.sensors(b, on = false, now = now + 120_000)
        assertEquals(listOf("Bresser 6in1", "Nexus TH"), v.lines.map { it.title })
        assertTrue(v.lines[1].value, Regex("21,4 °C · 48 % · Mi\\.? 19:00").matches(v.lines[1].value))
        assertTrue("10.03.27" in WidgetLists.sensors(b, false, now + 8 * 86_400_000L).lines[1].value)
        assertEquals(12, org.json.JSONArray(WidgetLists.remember("", (1..30).map { sensor("S$it", now + it, "temperature_C" to it) })).length())
        assertTrue(WidgetLists.sensors("kaputt").lines.isEmpty())
        val before = Radio.prefs.widgetSensors
        try {
            Radio.prefs.widgetSensors = b
            assertEquals(2, rows(draw(WidgetLists.views(ctx, SensorWidget::class.java, 110), 320, 110, "sensoren")).childCount)
            SensorWidget().onDisabled(ApplicationProvider.getApplicationContext())
            assertEquals("", Radio.prefs.widgetSensors)
        } finally { Radio.prefs.widgetSensors = before }
    }

    @Test fun recorderPrograms() {
        val p = listOf(RecPlan(1, "Abendrunde", emptyList()), RecPlan(2, "ISS SSTV", emptyList(), start = RecStart.PASS, armed = true, nextAt = now + 60_000), RecPlan(3, "Wetterfax", emptyList()))
        val v = WidgetLists.recorder(p, null, now)
        assertEquals(listOf("ISS SSTV" to "19:01", "Abendrunde" to "", "Wetterfax" to ""), v.lines.map { it.title to it.value })
        val run = WidgetLists.recorder(p, 3, now)
        assertEquals("rec:3", run.lines[0].uri); assertTrue(run.lines[0].on)
        val w = draw(WidgetLists.recorderViews(ctx, v, 3), 320, 170, "recorder")
        assertEquals("ISS SSTV: Jetzt starten", rows(w).getChildAt(0).findViewById<View>(R.id.widget_row_play).contentDescription)
        val r = draw(WidgetLists.recorderViews(ctx, run, 3), 320, 170, "recorder_laeuft")
        assertEquals("Wetterfax: Stopp", rows(r).getChildAt(0).findViewById<View>(R.id.widget_row_play).contentDescription)
        assertEquals(View.INVISIBLE, rows(r).getChildAt(1).findViewById<View>(R.id.widget_row_play).visibility)
    }

    @Test fun asManyRowsAsTheHeightHasRoomFor() {
        assertEquals(1, WidgetLists.rows(40, 42)); assertEquals(1, WidgetLists.rows(110, 42)); assertEquals(3, WidgetLists.rows(180, 42))
        assertEquals(2, WidgetLists.rows(110, 23)); assertEquals(12, WidgetLists.rows(900, 23))
    }

    /** The launcher's widget picker shows these. */
    @Test fun previews() {
        for ((n, l) in listOf("favoriten" to R.layout.widget_preview_favorites, "flugzeuge" to R.layout.widget_preview_aircraft, "sensoren" to R.layout.widget_preview_sensors, "recorder" to R.layout.widget_preview_recorder))
            draw(android.widget.RemoteViews(ctx.packageName, l), 320, 110, "vorschau_$n")
    }

    /** Declared so that only the system and the app reach them, and without an update that wakes the phone. */
    @Test fun manifestAndProviders() {
        val m = File("src/main/AndroidManifest.xml").readText()
        for ((n, x) in listOf("RadioWidget" to "widget_radio", "PassWidget" to "widget_pass", "FavoritesWidget" to "widget_favorites",
            "AircraftWidget" to "widget_aircraft", "SensorWidget" to "widget_sensors", "RecorderWidget" to "widget_recorder")) {
            val r = m.substringAfter("android:name=\".$n\"").substringBefore("</receiver>")
            assertTrue(n, "android:exported=\"false\"" in r && "APPWIDGET_UPDATE" in r && "@xml/$x" in r)
            assertTrue(x, "updatePeriodMillis=\"0\"" in File("src/main/res/xml/$x.xml").readText())
        }
    }
}
