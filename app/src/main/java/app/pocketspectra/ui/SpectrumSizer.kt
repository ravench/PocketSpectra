// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.Radio

/** Height of the spectrum chosen with [SpectrumSizer]; null = the caller's own. */
val LocalSpectrumHeight = compositionLocalOf<Dp?> { null }

/** Below this the spectrum closes when the finger lifts. */
private const val MIN_DP = 50f

/**
 * A spectrum whose height the user sets per screen ([key]): drag the handle below it, a tap on
 * the handle closes it or opens it again. Closed, only the handle with [closedLabel] remains
 * (and [header] is left out too, so a map or list gets the room). Stored in the settings.
 */
@Composable
fun SpectrumSizer(
    key: String, defaultDp: Int, closedLabel: String? = null, maxFraction: Float = 0.75f,
    header: (@Composable () -> Unit)? = null,
    /** shown at the right of the closed bar (Digital: the favourite star, which sits in [header] when open) */
    closedTrailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // at most part of the window: the handle must stay above the screen below (a map draws over
    // what lies under it, the handle could not be reached there again)
    val maxDp = LocalConfiguration.current.screenHeightDp * maxFraction
    var h by remember(key) { mutableFloatStateOf((Radio.prefs.spectrumHeight(key)?.toFloat() ?: defaultDp.toFloat()).coerceAtMost(maxDp)) }
    var lastOpen by remember(key) { mutableFloatStateOf(if (h >= MIN_DP) h else defaultDp.toFloat()) }
    val density = LocalDensity.current
    val open = h > 0f
    Column(Modifier.fillMaxWidth()) {
        if (open) {
            header?.invoke()
            CompositionLocalProvider(LocalSpectrumHeight provides h.coerceAtLeast(MIN_DP).dp) { content() }
        }
        Row(
            Modifier.fillMaxWidth().height(if (open) 18.dp else 44.dp)
                .semantics { contentDescription = if (open) tr("Spektrum kleiner oder größer ziehen, antippen schließt es") else tr("Spektrum öffnen") }
                .clickable {
                    if (open) { lastOpen = h.coerceAtLeast(MIN_DP); h = 0f } else h = lastOpen
                    Radio.prefs.setSpectrumHeight(key, h.toInt())
                }
                .draggable(
                    rememberDraggableState { px -> h = (h + with(density) { px.toDp().value }).coerceIn(0f, maxDp) },
                    Orientation.Vertical,
                    onDragStopped = {
                        if (h < MIN_DP) h = 0f else lastOpen = h
                        Radio.prefs.setSpectrumHeight(key, h.toInt())
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        ) {
            if (open) Box(Modifier.width(40.dp).height(4.dp).background(TextDim.copy(alpha = 0.6f), RoundedCornerShape(2.dp)))
            else Row(
                // closed: a bar like a collapsed card, the label on the left, "Spektrum ⌄" on the right
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().height(36.dp)
                    .background(Surface1, RoundedCornerShape(Corner.M)).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.GraphicEq, null, Modifier.size(18.dp), tint = Accent)
                Text(
                    closedLabel ?: "", color = TextMain, fontSize = Type.Label, maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp).weight(1f),
                )
                Text(tr("Spektrum"), color = TextDim, fontSize = Type.Caption, maxLines = 1)
                Icon(Icons.Default.ExpandMore, null, Modifier.size(20.dp), tint = TextDim)
                closedTrailing?.invoke()
            }
        }
    }
}
