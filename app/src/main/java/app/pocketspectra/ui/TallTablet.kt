// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

// A tablet held upright: the navigation at the bottom, a large spectrum, the controls and the
// decoders' lists in two columns.

/** The window is a tablet's (or an unfolded phone's), higher than wide. */
internal fun tallTablet(widthDp: Int, heightDp: Int): Boolean = widthDp >= 600 && heightDp > widthDp && heightDp >= 800

@Composable
internal fun tallTablet(): Boolean = LocalConfiguration.current.let { tallTablet(it.screenWidthDp, it.screenHeightDp) }

/** Columns of the lists and the radio's controls: two on a tall tablet where each is as wide as a phone. */
internal fun listColumns(widthDp: Int, heightDp: Int): Int = if (tallTablet(widthDp, heightDp) && widthDp >= 720) 2 else 1

@Composable
internal fun listColumns(): Int = LocalConfiguration.current.let { listColumns(it.screenWidthDp, it.screenHeightDp) }

/** Key of a spectrum's stored height: upright a tablet has its own, the one chosen sideways would be far too low. */
@Composable
internal fun spectrumKey(id: String): String = if (tallTablet()) "$id-hoch" else id

/** As [items], with [columns] cards beside each other, in reading order. */
internal fun <T> LazyListScope.cards(columns: Int, list: List<T>, key: (T) -> Any, content: @Composable (T) -> Unit) {
    if (columns <= 1) items(list, key) { content(it) }
    else cardsIndexed(columns, list, { _, x -> key(x) }) { _, x -> content(x) }
}

/** As [itemsIndexed], with [columns] cards beside each other, in reading order. */
internal fun <T> LazyListScope.cardsIndexed(columns: Int, list: List<T>, key: (Int, T) -> Any, content: @Composable (Int, T) -> Unit) {
    if (columns <= 1) return itemsIndexed(list, key) { i, x -> content(i, x) }
    items(list.indices.chunked(columns), { row -> key(row.first(), list[row.first()]) }) { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { i -> key(key(i, list[i])) { Box(Modifier.weight(1f)) { content(i, list[i]) } } }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
