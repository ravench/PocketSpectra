// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import android.os.Build
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * What the system bars and the camera cutout take from the height and width a dialog is given. For
 * apps made for Android 15 the screen size includes the bars from Android 15 on, but a dialog window
 * still lies between them: a dialog of the full size ended below the navigation bar and its last
 * line could not be seen. Before Android 15 the screen size leaves the bars out: nothing to take.
 */
val LocalDialogBars = compositionLocalOf { WindowInsets(0, 0, 0, 0) }

/** The value of [LocalDialogBars], read in the window of the activity (see PocketSpectraTheme). */
@Composable
internal fun dialogBars(): WindowInsets =
    if (Build.VERSION.SDK_INT >= 35) WindowInsets.systemBars.union(WindowInsets.displayCutout) else WindowInsets(0, 0, 0, 0)

/** A dialog over the whole screen between the system bars. */
@Composable
fun FullScreenDialog(onDismiss: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val bars = LocalDialogBars.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.layout { m, c ->
                val w = bars.getLeft(this, layoutDirection) + bars.getRight(this, layoutDirection)
                val h = bars.getTop(this) + bars.getBottom(this)
                val p = m.measure(c.offset(-w, -h))
                layout(p.width, p.height) { p.place(0, 0) }
            }.fillMaxSize(),
            content = content,
        )
    }
}

/** At the lower edge of a scrolled text: it fades out with an arrow while there is more below. */
@Composable
fun BoxScope.MoreBelow(scroll: ScrollState) {
    if (!scroll.canScrollForward) return
    Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp).background(Brush.verticalGradient(listOf(Bg.copy(alpha = 0f), Bg))),
        contentAlignment = Alignment.BottomCenter,
    ) { Icon(Icons.Default.KeyboardArrowDown, null, tint = Accent) }
}
