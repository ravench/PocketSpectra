// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Keys for a LazyColumn built from the items' content. Two equal items (the same message decoded
 * twice within a millisecond) would give the same key, which LazyColumn answers with a crash,
 * so every repetition of a key gets a counter appended.
 */
fun <T> uniqueKeys(items: List<T>, key: (T) -> String): List<String> {
    val seen = HashMap<String, Int>()
    return items.map {
        val k = key(it)
        val n = seen[k] ?: 0
        seen[k] = n + 1
        if (n == 0) k else "$k#$n"
    }
}

/**
 * The same head for every receiving screen: icon, title, one-sentence description, the
 * screen's own settings ([options]) and the start/stop button with a status line.
 */
@Composable
fun ScreenHeader(
    icon: ImageVector,
    title: String,
    description: String,
    running: Boolean,
    startLabel: String,
    onStart: () -> Unit,
    onStop: () -> Unit,
    status: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    options: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Surface(color = Surface1, shape = RoundedCornerShape(Corner.L), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(if (running) Accent.copy(alpha = 0.25f) else Surface2),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, null, tint = Accent, modifier = Modifier.size(20.dp)) }
                Text(title, fontSize = Type.Large, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(start = 10.dp))
            }
            // full width below the title: reads better than a narrow column next to the icon
            Text(description, color = TextDim, fontSize = Type.Caption, lineHeight = 16.sp)
            options?.invoke(this)
            Row(verticalAlignment = Alignment.CenterVertically) {
                BigActionButton(if (running) tr("Stopp") else startLabel, running, onClick = { if (running) onStop() else onStart() })
                Text(
                    status ?: "",
                    color = if (running) Good else TextDim,
                    fontSize = Type.Caption,
                    maxLines = 2,
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                )
                trailing?.invoke(this)
            }
        }
    }
}

/** "Mithören" switch used next to the start button. */
@Composable
fun ListenSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Switch(checked = checked, onCheckedChange = onChange)
        Text(tr("Mithören"), color = TextDim, fontSize = Type.Hint)
    }
}

/** Tappable frequency field inside a header. */
@Composable
fun FrequencyField(text: String, onClick: () -> Unit) {
    // the digital frame above the decoder shows the frequency
    if (LocalDigitalFrame.current) return
    Surface(onClick = onClick, color = Surface2, shape = RoundedCornerShape(Corner.M), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, fontSize = Type.Display, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(tr("ändern"), color = Accent, fontSize = Type.Label)
        }
    }
}

/**
 * Single-line text that shrinks (down to [minSize]) instead of wrapping or being cut off,
 * for buttons and tab labels that must fit on small phones with enlarged system font.
 */
@Composable
fun FitText(
    text: String,
    modifier: Modifier = Modifier,
    maxSize: androidx.compose.ui.unit.TextUnit = 14.sp,
    minSize: androidx.compose.ui.unit.TextUnit = 9.sp,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: androidx.compose.ui.text.style.TextAlign? = null,
) {
    androidx.compose.foundation.layout.BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val style = androidx.compose.material3.LocalTextStyle.current.copy(fontWeight = fontWeight)
        val maxPx = constraints.maxWidth
        val size = androidx.compose.runtime.remember(text, maxPx, maxSize, style) {
            var s = maxSize.value
            if (maxPx < androidx.compose.ui.unit.Constraints.Infinity) {
                while (s > minSize.value &&
                    measurer.measure(text, style.copy(fontSize = s.sp), maxLines = 1, softWrap = false).size.width > maxPx
                ) s -= 0.5f
            }
            s.sp
        }
        Text(text, fontSize = size, color = color, fontWeight = fontWeight, maxLines = 1, softWrap = false, textAlign = textAlign)
    }
}

/**
 * [Radio.hfCapable] as state: follows the stick (a V4 plugged in or pulled) and the direct
 * sampling switch, so the "needs a HF stick" hints update without leaving the screen.
 */
@Composable
fun hfCapable(): Boolean {
    val d by app.pocketspectra.sdr.Radio.device.collectAsState()
    val s by app.pocketspectra.sdr.Radio.settings.collectAsState()
    val src by app.pocketspectra.sdr.Radio.source.collectAsState()
    return remember(d, s, src) { app.pocketspectra.sdr.Radio.hfCapable }
}

