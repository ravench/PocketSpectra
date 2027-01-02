// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Counterpart of the Android file: no decoder for H.264 and H.265 here, the screen says so. */
@Composable
fun TsVideoSurface(@Suppress("UNUSED_PARAMETER") modifier: Modifier) = Unit

object TsVideo {
    const val PLATFORM = false
    val error: StateFlow<String?> = MutableStateFlow(null)
}
