// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Colour of an SNR: below 6 dB hardly usable, below 15 dB noisy, from 15 dB good. */
fun snrColor(db: Float): Color = when {
    db < 6f -> Bad
    db < 15f -> Warn
    else -> Good
}

/** Global SNR next to the app name ("SNR 23 dB"), coloured by quality. */
@Composable
fun SnrBadge(db: Float, modifier: Modifier = Modifier) {
    val c = snrColor(db)
    Text(
        "SNR ${db.toInt()} dB",
        color = c,
        fontSize = Type.Caption,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .semantics { contentDescription = tr("Signal-Rausch-Abstand {0} dB", db.toInt()) }
            .clip(RoundedCornerShape(Corner.S))
            .background(c.copy(alpha = 0.15f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Same value for the narrow side bar of a phone held sideways: two short lines. */
@Composable
fun SnrBadgeCompact(db: Float, modifier: Modifier = Modifier) {
    val c = snrColor(db)
    Column(
        modifier
            .semantics(mergeDescendants = true) { contentDescription = tr("Signal-Rausch-Abstand {0} dB", db.toInt()) }
            .clip(RoundedCornerShape(Corner.S))
            .background(c.copy(alpha = 0.15f))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("SNR", color = c, fontSize = Type.Caption, maxLines = 1, softWrap = false)
        Text("${db.toInt()} dB", color = c, fontSize = Type.Hint, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}
