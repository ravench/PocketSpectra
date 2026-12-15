// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.sdr.AircraftDb
import app.pocketspectra.sdr.AircraftInfo
import app.pocketspectra.sdr.shownInfos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The online lookup of aircraft (adsbdb.com and the photo address it names) is opt-in: off on a new
 * installation, a stored choice of an earlier version stays, and no photo is loaded while it is off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OnlineLookupTest {
    private lateinit var ctx: Context
    private fun stored() = ctx.getSharedPreferences("pocketspectra", Context.MODE_PRIVATE)

    @Before fun clean() {
        ctx = ApplicationProvider.getApplicationContext()
        stored().edit().clear().commit()
    }

    @Test fun newInstallationIsOffAndNotYetAnswered() {
        val p = Prefs(ctx)
        assertFalse(p.adsbOnline)
        assertFalse(p.adsbOnlineChosen)
    }

    @Test fun choiceStoredByAnEarlierVersionStays() {
        stored().edit().putBoolean("adsbOnline", true).commit()
        assertTrue(Prefs(ctx).adsbOnline)
        assertTrue(Prefs(ctx).adsbOnlineChosen)   // no hint for someone who has used the switch
        stored().edit().putBoolean("adsbOnline", false).commit()
        assertFalse(Prefs(ctx).adsbOnline)
        assertTrue(Prefs(ctx).adsbOnlineChosen)
    }

    @Test fun answerIsRemembered() {
        Prefs(ctx).adsbOnline = false   // "Nicht jetzt"
        assertTrue(Prefs(ctx).adsbOnlineChosen)
        assertFalse(Prefs(ctx).adsbOnline)
        Prefs(ctx).adsbOnline = true
        assertTrue(Prefs(ctx).adsbOnline)
    }

    @Test fun lookupIsOffUntilTheStoredChoiceTurnsItOn() {
        val scope = CoroutineScope(Job())
        try {
            val db = AircraftDb(ctx, scope)
            assertFalse(db.enabled)
            db.request("3c6444", "DLH4AB")
            assertTrue(db.infos.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test fun noPhotoWhileTheLookupIsOff() {
        val info = AircraftInfo("D-AILU", "Airbus A319 114", "A319", "Lufthansa", "Germany", "https://example.org/p.jpg", "https://example.org/t.jpg")
        val infos = mapOf("3c6444" to info, "4ca7b1" to null)
        assertEquals(infos, shownInfos(infos, online = true))
        val off = shownInfos(infos, online = false)
        assertNull(off["3c6444"]!!.photoUrl)
        assertNull(off["3c6444"]!!.thumbUrl)
        assertEquals("D-AILU", off["3c6444"]!!.registration)   // details stored earlier stay
        assertTrue(off.containsKey("4ca7b1"))
    }

    @Test fun planespottersPhoto() {
        val o = org.json.JSONObject()
            .put("url", "https://t.plnspttrs.net/07507/1925310_fb32017700_280.jpg")
            .put("thumb", "https://t.plnspttrs.net/07507/1925310_fb32017700_t.jpg")
            .put("by", "A. Spotter")
            .put("link", "https://www.planespotters.net/photo/1925310/hb-jcj")
        val p = app.pocketspectra.sdr.parsePlanespotters(o)!!
        assertEquals("https://t.plnspttrs.net/07507/1925310_fb32017700_280.jpg", p.photoUrl)
        assertEquals("A. Spotter", p.photoBy)
        assertEquals("https://www.planespotters.net/photo/1925310/hb-jcj", p.photoLink)
        org.junit.Assert.assertNull("no photo stored as {}", app.pocketspectra.sdr.parsePlanespotters(org.json.JSONObject()))
        org.junit.Assert.assertNull("photo page elsewhere is not linked", app.pocketspectra.sdr.parsePlanespotters(o.put("link", "https://evil.example/p"))!!.photoLink)
        org.junit.Assert.assertNull("image from another host", app.pocketspectra.sdr.parsePlanespotters(o.put("url", "https://evil.example/x.jpg")))
    }

    @Test fun photoCreditNamesTheHostOfTheAddress() {
        assertEquals("Foto: airport-data.com", app.pocketspectra.ui.photoCredit("https://www.airport-data.com/images/aircraft/001/234/001234567.jpg"))
        assertEquals("Foto: cdn.example.org", app.pocketspectra.ui.photoCredit("https://cdn.example.org/a.jpg"))
        assertEquals("Foto", app.pocketspectra.ui.photoCredit("not an address"))
    }
}
