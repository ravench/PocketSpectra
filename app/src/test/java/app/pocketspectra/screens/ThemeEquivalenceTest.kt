// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.data.Demod
import app.pocketspectra.sdr.AnalogState
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Function
import app.pocketspectra.sdr.Radio
import app.pocketspectra.sdr.ScanState
import app.pocketspectra.ui.AppTheme
import app.pocketspectra.ui.PocketSpectraTheme
import app.pocketspectra.ui.ThemeMode
import app.pocketspectra.ui.ThemeStyle
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A theme changes colours, shapes and fonts, nothing else. For every main screen and the settings,
 * the app is drawn in the original theme (Standard, dark) and then switched live to every other
 * theme, light and dark. Each time:
 *   - the semantics tree must be the same: every text, icon label, button, switch and its state
 *   - no text may be shortened or clipped that is not also shortened in the original theme
 * Screenshots of every screen in every theme: app/build/theme-preview/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class ThemeEquivalenceTest {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private fun set(owner: Any, name: String, value: Any?) {
        var c: Class<*>? = owner.javaClass
        while (c != null) {
            c.declaredFields.firstOrNull { it.name == name }?.let { f ->
                f.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<Any?>).value = value
                return
            }
            c = c.superclass
        }
        error("no $name")
    }

    private val themes = ThemeStyle.entries.flatMap { s -> listOf(s to true, s to false) }

    private fun apply(style: ThemeStyle, dark: Boolean) {
        AppTheme.style = style
        AppTheme.mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    /** What the user can read and operate on the screen, independent of colours and positions. */
    private fun signature(): List<String> =
        compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().map { n ->
            val c = n.config
            listOfNotNull(
                c.getOrNull(SemanticsProperties.Text)?.joinToString("|") { it.text }?.let { "t=$it" },
                c.getOrNull(SemanticsProperties.EditableText)?.text?.let { "e=$it" },
                c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("|")?.let { "d=$it" },
                c.getOrNull(SemanticsProperties.Role)?.let { "r=$it" },
                c.getOrNull(SemanticsProperties.ToggleableState)?.let { "s=$it" },
                c.getOrNull(SemanticsProperties.Selected)?.let { "sel=$it" },
                if (c.contains(SemanticsProperties.Disabled)) "disabled" else null,
                if (c.contains(SemanticsActions.OnClick)) "click" else null,
                if (c.contains(SemanticsActions.SetProgress)) "slider" else null,
            ).joinToString(" ")
        }.filter { it.isNotEmpty() }.sorted()

    private fun layoutOf(n: SemanticsNode): TextLayoutResult? {
        val out = ArrayList<TextLayoutResult>()
        n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
        return out.firstOrNull()
    }

    /** Texts that are cut off (…, missing lines, clipped at the side or bottom). */
    private fun clipped(): Set<String> {
        val out = HashSet<String>()
        for (n in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()) {
            val text = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } ?: continue
            if (text.isBlank() || n.boundsInRoot.width <= 0f) continue
            val l = layoutOf(n) ?: continue
            val cut = (0 until l.lineCount).any { l.isLineEllipsized(it) } || l.multiParagraph.didExceedMaxLines ||
                l.didOverflowHeight || (0 until l.lineCount).any { l.getLineRight(it) > l.size.width + 1f }
            if (cut) out += text
        }
        return out
    }

    private val problems = mutableListOf<String>()

    private fun screen(name: String, open: () -> Unit) {
        apply(ThemeStyle.STANDARD, true)
        open()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(3000)  // sheets and dialogs finish their animation
        compose.waitForIdle()
        apply(ThemeStyle.STANDARD, true)       // the reference goes through the same steps as every theme
        val ref = signature()
        val refCut = clipped()
        for ((style, dark) in themes) {
            apply(style, dark)
            val t = "${style.name.lowercase()}-${if (dark) "dunkel" else "hell"}"
            captureScreenRoboImage("build/theme-preview/$name/$t.png", RoborazziOptions(taskType = RoborazziTaskType.Record))
            val sig = signature()
            if (sig != ref) {
                val missing = ref - sig.toSet(); val extra = sig - ref.toSet()
                problems += "$name/$t: Bedienelemente anders\n    fehlt: ${missing.take(8)}\n    zusätzlich: ${extra.take(8)}"
            }
            val cut = clipped() - refCut
            if (cut.isNotEmpty()) problems += "$name/$t: abgeschnitten: ${cut.map { it.take(50) }}"
        }
        apply(ThemeStyle.STANDARD, true)
    }

    /**
     * An entry of the overview may lie below the window's edge. performScrollTo() would wait for ever here, because
     * the clock stands still; so the page is pushed step by step.
     */
    private fun scrollTo(node: SemanticsNodeInteraction) {
        repeat(5) {
            val n = node.fetchSemanticsNode()
            val page = generateSequence(n.parent) { it.parent }
                .firstOrNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null } ?: return
            val below = n.positionInRoot.y + n.size.height - (page.positionInRoot.y + page.size.height)
            if (below <= 0f) return
            compose.runOnUiThread { page.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, below) }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
        }
    }

    private fun click(text: String, icon: Boolean = false) {
        val m = if (icon) hasContentDescription(text) else hasText(text)
        val node = compose.onAllNodes(m and hasClickAction())[0]
        scrollTo(node)
        node.performClick()
        compose.waitForIdle()
    }

    /** Digital: all decoders by frequency (the clock stands still here, so the page needs a push). */
    private fun overview() {
        click("Alle nach Frequenz anzeigen", icon = true)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    @Test fun everyThemeSameControlsNoNewCuts() {
        app.pocketspectra.Diagnostics.install(ApplicationProvider.getApplicationContext())
        Radio.init(ApplicationProvider.getApplicationContext())
        app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())
        Radio.prefs.onboardingDone = true
        Radio.prefs.lastTab = 0
        set(Radio, "_device", DeviceState.Connected("RTL-SDR Blog V4", listOf(0, 90, 200, 496)))
        set(Radio, "_function", Function.RADIO)
        set(Radio, "_analog", AnalogState(145_500_000, Demod.NFM, 12_500, 12_500, -60f))
        set(Radio.scanner, "_state", ScanState())
        apply(ThemeStyle.STANDARD, true)
        compose.setContent { PocketSpectraTheme { app.pocketspectra.App() } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        screen("analog") { }
        screen("digital") { click("Digital") }
        screen("sensoren") { click("Sensoren") }
        screen("dab") { overview(); click("DAB+") }
        screen("adsb") { overview(); click("ADS-B") }
        screen("extras") { click("Extras") }
        screen("settings") { click("Einstellungen", icon = true) }

        assertTrue("${problems.size} Unterschied(e) zwischen den Themes:\n" + problems.joinToString("\n"), problems.isEmpty())
    }
}
