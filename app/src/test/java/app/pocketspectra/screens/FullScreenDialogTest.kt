// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.screens

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.pocketspectra.sdr.Radio
import app.pocketspectra.ui.LocalDialogBars
import app.pocketspectra.ui.OnboardingDialog
import app.pocketspectra.ui.PocketSpectraTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** From Android 15 on the screen size includes the system bars, the dialog window does not: its buttons lay below the edge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h780dp-xhdpi")
class FullScreenDialogTest {
    @get:Rule(order = 0) val activity = ComposeActivityRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    @Test fun theIntroductionLeavesTheSystemBarsOut() {
        app.pocketspectra.Diagnostics.install(ApplicationProvider.getApplicationContext())
        Radio.init(ApplicationProvider.getApplicationContext())
        app.pocketspectra.i18n.I18n.setForTest("de", emptyMap())
        compose.setContent {
            PocketSpectraTheme {
                // 24 dp status bar, 48 dp navigation bar (xhdpi: 2 pixels each)
                CompositionLocalProvider(LocalDialogBars provides WindowInsets(0, 48, 0, 96)) { OnboardingDialog {} }
            }
        }
        compose.onNodeWithText("Weiter").assertIsDisplayed()
        val b = compose.onNodeWithText("Weiter").getBoundsInRoot()
        assertTrue("button ends at ${b.bottom}", b.bottom <= (780 - 24 - 48).dp && b.bottom > 600.dp)
    }
}
