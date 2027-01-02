// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.pocketspectra.i18n.tr
import app.pocketspectra.sdr.Radio

/** Width of the handle between the two panes. */
private const val HANDLE_DP = 20f

/** Neither pane gets narrower than this (on a small phone held sideways: than what there is). */
internal const val MIN_PANE_DP = 240f

/** Test tag of the handle between spectrum and controls. */
internal const val PANE_HANDLE_TAG = "paneHandle"

/** Width of the spectrum: [want] dp, but both panes keep [MIN_PANE_DP] of the [room] they share. */
internal fun paneWidth(want: Float, room: Float): Float {
    val min = minOf(MIN_PANE_DP, room / 2)
    return want.coerceIn(min, room - min)
}

/**
 * Wide windows: the spectrum on the left, what belongs to it on the right, between them a handle.
 * Dragging it makes the spectrum wider or narrower, a tap goes back to the width of the layout
 * ([controls]: the right pane's share of the given width, in dp). Kept per [key] as a share, so it
 * also fits a window of another size.
 */
@Composable
internal fun TwoPanes(key: String, controls: (Float) -> Float, left: @Composable () -> Unit, right: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = (maxWidth.value - HANDLE_DP).coerceAtLeast(1f)
        // per mille of the room, null = not set by the user
        var share by remember(key) { mutableStateOf(Radio.prefs.spectrumHeight(key)?.takeIf { it > 0 }?.let { it / 1000f }) }
        val width = paneWidth(share?.let { it * room } ?: (room - controls(room)), room)
        val now by androidx.compose.runtime.rememberUpdatedState(width to room)
        val density = LocalDensity.current
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.width(width.dp).fillMaxHeight()) { left() }
            Box(
                Modifier.width(HANDLE_DP.dp).fillMaxHeight().testTag(PANE_HANDLE_TAG)
                    .semantics { contentDescription = tr("Spektrum breiter oder schmaler ziehen, antippen stellt die Breite zurück") }
                    .clickable { share = null; Radio.prefs.setSpectrumHeight(key, 0) }
                    .draggable(
                        rememberDraggableState { px ->
                            val (w, r) = now
                            share = paneWidth((share?.times(r) ?: w) + with(density) { px.toDp().value }, r) / r
                        },
                        Orientation.Horizontal,
                        onDragStopped = { share?.let { Radio.prefs.setSpectrumHeight(key, (it * 1000).toInt()) } },
                    ),
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.width(4.dp).height(40.dp).background(TextDim.copy(alpha = 0.6f), RoundedCornerShape(2.dp))) }
            Box(Modifier.weight(1f).fillMaxHeight()) { right() }
        }
    }
}
