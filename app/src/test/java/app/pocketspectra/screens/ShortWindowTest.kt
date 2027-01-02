// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.ui.DECODER_ROW_TAG
import app.pocketspectra.ui.PocketSpectraTheme
import app.pocketspectra.ui.digitalSpectrumFraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Low windows: a phone held sideways (640 x 360 dp) and a car radio (1024 x 600 dp). What is
 * needed stays reachable there, and what is selected is announced, not only drawn.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w640dp-h360dp")
class ShortWindowTest {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    companion object {
        private var ready = false
    }

    private fun set(owner: Any, name: String, value: Any?) {
        val f = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
    }

    @Before fun setUp() {
        if (!ready) {
            app.pocketspectra.Diagnostics.install(ApplicationProvider.getApplicationContext())
            Radio.init(ApplicationProvider.getApplicationContext())
            ready = true
        }
        app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())
        Radio.prefs.onboardingDone = true
        Radio.prefs.digitalFavorites = emptyList()
        Radio.prefs.digitalMode = "PAGER"
        Radio.prefs.lastTab = 1
        set(Radio, "_function", Function.IDLE)
        set(Radio, "_source", app.pocketspectra.sdr.SourceConfig(false, "", 1234))
        set(Radio, "_device", DeviceState.Connected("RTL-SDR Blog V4", listOf(0, 90, 200, 496)))
    }

    private var backOwner: androidx.activity.OnBackPressedDispatcherOwner? = null

    private fun showApp() {
        compose.setContent { backOwner = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current; PocketSpectraTheme { app.pocketspectra.App() } }
        repeat(5) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
    }

    private val androidx.compose.ui.semantics.SemanticsNode.laidOut get() = androidx.compose.ui.geometry.Rect(positionInRoot, size.toSize())
    private fun count(m: SemanticsMatcher) = compose.onAllNodes(m).fetchSemanticsNodes().size

    /** Phone held sideways, the spectrum as high as it goes: the decoder keeps more than a third of the window. */
    @Test fun digitalLeavesRoomForTheDecoder() {
        Radio.prefs.setSpectrumHeight("PAGER", 2_000)
        showApp()
        val window = compose.onRoot().fetchSemanticsNode().laidOut.height
        val row = compose.onNodeWithTag(DECODER_ROW_TAG).fetchSemanticsNode().laidOut
        assertTrue("decoder row ends at ${row.bottom} of $window", row.bottom <= window * 0.65f)
    }

    /** Tablet held sideways, spectrum open: the question about the online lookup sits in the list beside the map, which keeps its height. */
    @Config(qualifiers = "w1333dp-h800dp")
    @Test fun adsbQuestionBesideTheMap() {
        Radio.prefs.digitalMode = "ADSB"
        Radio.prefs.adsbView = 0
        Radio.prefs.setSpectrumHeight("ADSB", 2_000)
        ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSharedPreferences("pocketspectra", android.content.Context.MODE_PRIVATE).edit().remove("adsbOnline").commit()
        showApp()
        val window = compose.onRoot().fetchSemanticsNode().laidOut
        val question = compose.onAllNodesWithText("Flugzeugdetails online nachschlagen?").fetchSemanticsNodes().single().laidOut
        val maps = compose.onAllNodesWithText("Karten").fetchSemanticsNodes().first().laidOut
        assertTrue("question $question beside the map", question.left > window.width * 0.6f)
        assertTrue("map from ${maps.top} of ${window.height}", window.height - maps.top > window.height * 0.4f)
    }

    @Test fun spectrumShareOfTheWindow() {
        assertEquals(0.4f, digitalSpectrumFraction(640))
        assertEquals(0.4f, digitalSpectrumFraction(480))
        // 360 dp: 144 dp for the frequency line and the spectrum together
        assertEquals(88f, digitalSpectrumFraction(360) * 360, 0.5f)
        assertTrue(digitalSpectrumFraction(120) > 0f)
    }

    /** Car radio: the decoders are one row that scrolls, not half the window of wrapped chips. */
    @Test
    @Config(qualifiers = "w1024dp-h600dp")
    fun twoPaneDecodersInOneRow() {
        showApp()
        val window = compose.onRoot().fetchSemanticsNode().laidOut.height
        val row = compose.onNodeWithTag(DECODER_ROW_TAG).fetchSemanticsNode().laidOut
        assertTrue("decoder row ${row.height} of $window high", row.height <= window * 0.12f)
    }

    /** A tablet held sideways: one row too, the decoder's own list gets the height; a tap shows all. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun tabletSidewaysDecodersInOneRow() {
        showApp()
        val window = compose.onRoot().fetchSemanticsNode().laidOut.height
        val row = compose.onNodeWithTag(DECODER_ROW_TAG).fetchSemanticsNode().laidOut
        assertTrue("decoder row ends at ${row.bottom} of $window", row.bottom <= window * 0.25f)
        compose.onNode(hasContentDescription("Alle nach Frequenz anzeigen")).performClick()
        compose.waitForIdle()
        app.pocketspectra.ui.DIGITAL_MODES.forEach { d -> assertTrue(d.title, compose.onAllNodesWithText(d.title, substring = true).fetchSemanticsNodes().isNotEmpty()) }
    }

    /** "Back" closes the overview by frequency; without one the app is left. */
    @Test fun backClosesTheOverview() {
        showApp()
        app.pocketspectra.ui.BandNav.digital.value = true
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(androidx.compose.ui.test.hasTestTag(app.pocketspectra.ui.BAND_OVERVIEW_TAG)).fetchSemanticsNodes().size)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        backOwner!!.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasTestTag(app.pocketspectra.ui.BAND_OVERVIEW_TAG)).fetchSemanticsNodes().size)
    }

    /** The handle beside the spectrum: dragged, the spectrum gets narrower and stays so; a tap resets it. */
    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun spectrumWidthByTheHandle() {
        Radio.prefs.setSpectrumHeight("quer-digital", 0)
        showApp()
        val handle = compose.onNodeWithTag(app.pocketspectra.ui.PANE_HANDLE_TAG)
        fun left() = handle.fetchSemanticsNode().laidOut.left
        val before = left()
        handle.performTouchInput { down(center); repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(-20f, 0f)) }; up() }
        compose.waitForIdle()
        assertTrue("$before -> ${left()}", left() < before - 100)
        assertTrue(Radio.prefs.spectrumHeight("quer-digital")!! > 0)
        handle.performClick()
        compose.waitForIdle()
        assertEquals(before, left(), 1f)
        assertEquals(0, Radio.prefs.spectrumHeight("quer-digital"))
    }

    /** The start button grows with the window, never below the size of a finger or out of a narrow column. */
    @Test fun startButtonFollowsTheWindow() {
        assertEquals(48f, app.pocketspectra.ui.playButtonDp(360, 280f)); assertEquals(80f, app.pocketspectra.ui.playButtonDp(800, 340f), 0.1f)
        assertEquals(96f, app.pocketspectra.ui.playButtonDp(1400, 600f)); assertEquals(52.8f, app.pocketspectra.ui.playButtonDp(800, 220f), 0.1f)
    }

    @Test fun bothPanesKeepTheirWidth() {
        assertEquals(240f, app.pocketspectra.ui.paneWidth(10f, 1000f)); assertEquals(760f, app.pocketspectra.ui.paneWidth(990f, 1000f))
        assertEquals(500f, app.pocketspectra.ui.paneWidth(500f, 1000f)); assertEquals(200f, app.pocketspectra.ui.paneWidth(300f, 400f))
    }

    /** A large monitor has the height: all the decoders at once, as wrapping chips (no row to scroll). */
    @Test
    @Config(qualifiers = "w1920dp-h1080dp")
    fun monitorKeepsAllDecodersInView() {
        showApp()
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasTestTag(DECODER_ROW_TAG)).fetchSemanticsNodes().size)
        app.pocketspectra.ui.DIGITAL_MODES.forEach { d -> assertTrue(d.title, compose.onAllNodesWithText(d.title, substring = true).fetchSemanticsNodes().isNotEmpty()) }
    }

    /** Phone held sideways: the stick's state in words on the rail, and a tap opens "Kein Stick". */
    @Test fun stickChipOnTheRail() {
        set(Radio, "_device", DeviceState.NoDevice)
        showApp()
        compose.onNode(hasContentDescription("Kein Stick")).performClick()
        compose.waitForIdle()
        assertEquals(1, count(hasText("Erneut suchen") and hasAnyAncestor(isDialog())))
    }

    /** Phone held sideways: every key of the keypad can be reached (the dialog scrolls). */
    @Test fun keypadScrolls() {
        var got = 0L
        compose.setContent { PocketSpectraTheme { app.pocketspectra.ui.FrequencyKeypadDialog(100_000_000, onDismiss = {}) { got = it } } }
        compose.waitForIdle()
        listOf("1", "4", "5", "0").forEach { compose.onNode(hasText(it) and hasAnyAncestor(isDialog())).performScrollTo().performClick() }
        compose.onNode(hasText("Abstimmen")).performClick()
        assertEquals(1_450_000_000L, got)
    }

    private val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    /** The tab that is open is announced as selected, on the rail and on the bottom bar. */
    @Test fun openTabIsSelectedOnTheRail() {
        showApp()
        assertEquals(1, count(tab and isSelected()))
        assertTrue(count(tab) >= 3)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun openTabIsSelectedOnTheBottomBar() {
        showApp()
        assertEquals(1, count(tab and isSelected()))
        assertTrue(count(tab) >= 3)
    }

    /** A row drawn as selected (here the pager frequency in use) says so. */
    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun selectedRowIsAnnounced() {
        Radio.setPagerFreq(439_987_500)   // DAPNET, the first of the known channels
        compose.setContent { PocketSpectraTheme { app.pocketspectra.ui.PagerScreen() } }
        compose.waitForIdle()
        val scrollers = compose.onAllNodes(androidx.compose.ui.test.hasScrollAction())
        for (i in scrollers.fetchSemanticsNodes().indices) {
            if (runCatching { scrollers[i].performScrollToNode(hasText("DAPNET")) }.isSuccess) break
        }
        compose.waitForIdle()
        assertEquals(1, count(isSelected() and hasText("DAPNET")))
        assertEquals(0, count(isSelected() and hasText("e*Message 1")))
    }
}
