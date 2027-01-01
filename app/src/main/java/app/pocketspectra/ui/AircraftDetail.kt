// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import app.pocketspectra.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pocketspectra.sdr.Aircraft
import app.pocketspectra.sdr.AircraftInfo
import app.pocketspectra.sdr.RouteInfo
import coil.compose.AsyncImage

/** Credit under the photo: the address comes from the adsbdb answer, so it names the host actually loaded ("Foto" alone if the address has none). */
internal fun photoCredit(url: String): String =
    runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotBlank() }
        ?.let { tr("Foto: {0}", it) } ?: tr("Foto")

/** Flightradar-style card: photo, airline, route, type, registration and live values. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AircraftDetail(a: Aircraft, info: AircraftInfo?, route: RouteInfo?, modifier: Modifier = Modifier) {
    Surface(color = Surface1.copy(alpha = 0.96f), shape = RoundedCornerShape(Corner.L), modifier = modifier.fillMaxWidth()) {
        Column {
            val photo = info?.photoUrl ?: info?.thumbUrl
            if (photo != null) {
                Box {
                    AsyncImage(
                        model = photo,
                        contentDescription = tr("Foto {0}", info?.registration ?: a.hex),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)),
                    )
                    val uri = androidx.compose.ui.platform.LocalUriHandler.current
                    Text(
                        info?.photoBy?.let { tr("Foto: {0} / planespotters.net", it) } ?: photoCredit(photo),
                        fontSize = Type.Caption,
                        color = TextMain,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomEnd).background(Bg.copy(alpha = 0.75f))
                            // planespotters.net: the credit links to the photo's page
                            .then(info?.photoLink?.let { l -> Modifier.clickable { runCatching { uri.openUri(l) } } } ?: Modifier)
                            .padding(horizontal = 4.dp),
                    )
                }
            }
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(a.callsign ?: a.hex, fontWeight = FontWeight.Bold, fontSize = Type.Large, fontFamily = FontFamily.Monospace)
                    Text(
                        "  " + listOfNotNull(route?.airline ?: app.pocketspectra.data.Airlines.name(a.callsign) ?: info?.owner).joinToString(),
                        color = TextDim,
                        fontSize = Type.Label,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    a.emergency?.let { Badge(it.uppercase(), Bad) }
                }
                if (route?.fromCode != null && route.toCode != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        Column {
                            Text(route.fromCode, fontWeight = FontWeight.Bold, fontSize = Type.Heading)
                            Text(route.fromCity ?: "", color = TextDim, fontSize = Type.Hint, maxLines = 1)
                        }
                        Text("  ✈  ", fontSize = Type.Large, color = Accent)
                        Column {
                            Text(route.toCode, fontWeight = FontWeight.Bold, fontSize = Type.Heading)
                            Text(route.toCity ?: "", color = TextDim, fontSize = Type.Hint, maxLines = 1)
                        }
                    }
                }
                Text(
                    listOfNotNull(info?.type, info?.registration, info?.country, "ICAO ${a.hex}").joinToString(" · "),
                    color = TextDim,
                    fontSize = Type.Caption,
                    modifier = Modifier.padding(top = 4.dp),
                )
                // the values below are the last ones heard
                if (a.stale) Text(lastHeard(a.seenSec), color = Warn, fontSize = Type.Caption, modifier = Modifier.padding(top = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 6.dp)) {
                    LiveValue(tr("Höhe"), when {
                        a.onGround -> tr("Boden")
                        a.altitudeFt != null -> String.format(app.pocketspectra.i18n.I18n.locale, "%,d m", (a.altitudeFt * 0.3048).toInt())
                        else -> "–"
                    })
                    LiveValue(tr("Tempo"), a.speedKt?.let { String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km/h", it * 1.852) } ?: "–")
                    LiveValue(tr("Kurs"), a.trackDeg?.let { "${it.toInt()}°" } ?: "–")
                    a.verticalRateFpm?.let { v -> if (v > 200 || v < -200) LiveValue(if (v > 0) tr("Steigt") else tr("Sinkt"), String.format(app.pocketspectra.i18n.I18n.locale, "%.1f m/s", kotlin.math.abs(v) * 0.00508)) }
                    a.distanceKm?.let { LiveValue(tr("Entfernung"), String.format(app.pocketspectra.i18n.I18n.locale, "%.0f km", it)) }
                    a.squawk?.let { LiveValue(tr("Squawk"), it) }
                }
            }
        }
    }
}

/** Small label/value pair in the map's info box. */
@Composable
private fun LiveValue(label: String, value: String) {
    Column {
        Text(value, fontSize = Type.Body, fontWeight = FontWeight.SemiBold)
        Text(label, color = TextDim, fontSize = Type.Caption)
    }
}
