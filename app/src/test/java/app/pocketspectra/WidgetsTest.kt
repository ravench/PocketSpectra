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

    /** Declared so that only the system and the app reach them, and without an update that wakes the phone. */
    @Test fun manifestAndProviders() {
        val m = File("src/main/AndroidManifest.xml").readText()
        for ((n, x) in listOf("RadioWidget" to "widget_radio", "PassWidget" to "widget_pass")) {
            val r = m.substringAfter("android:name=\".$n\"").substringBefore("</receiver>")
            assertTrue(n, "android:exported=\"false\"" in r && "APPWIDGET_UPDATE" in r && "@xml/$x" in r)
            assertTrue(x, "updatePeriodMillis=\"0\"" in File("src/main/res/xml/$x.xml").readText())
        }
    }
}
