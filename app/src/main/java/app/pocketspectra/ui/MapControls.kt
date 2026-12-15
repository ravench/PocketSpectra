// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationSearching
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.pocketspectra.data.CurrentLocation
import app.pocketspectra.data.OwnFix
import app.pocketspectra.i18n.tr
import app.pocketspectra.sdr.Radio
import kotlinx.coroutines.flow.MutableStateFlow

/** Short message after a tap on the own-position button. */
internal enum class MapHint { NONE, NO_POSITION, OFF_LAST, OFF_NONE, DENIED_LAST, DENIED_NONE, NO_FIX_LAST }

/** What a tap does: centre on [centre] at once (if any), then ask for one current position ([request]), and the message. */
internal data class CentrePlan(val centre: OwnFix?, val request: Boolean, val hint: MapHint)

/**
 * A tap with the location permission (on Linux always): centre at once on the last known
 * position ([immediate]: the phone's last fix, else the stored or entered one), and, where the
 * platform has a location service and it is switched on, ask for one current position.
 */
internal fun planTap(service: Boolean, enabled: Boolean, immediate: OwnFix?): CentrePlan = when {
    !service -> CentrePlan(immediate, false, if (immediate == null) MapHint.NO_POSITION else MapHint.NONE)
    !enabled -> CentrePlan(immediate, false, if (immediate == null) MapHint.OFF_NONE else MapHint.OFF_LAST)
    else -> CentrePlan(immediate, true, MapHint.NONE)
}

/** Permission refused: the stored (entered) position if there is one; the message says where to allow it. */
internal fun planDenied(stored: OwnFix?) = CentrePlan(stored, false, if (stored == null) MapHint.DENIED_NONE else MapHint.DENIED_LAST)

/** The answer to the one request: a fix moves the map once more; none leaves it where it is, with a message. */
internal fun hintAfterRequest(fix: OwnFix?, hadImmediate: Boolean) = when {
    fix != null -> MapHint.NONE
    hadImmediate -> MapHint.NO_FIX_LAST
    else -> MapHint.NO_POSITION
}

/** The own-position dot is drawn for this long after its fix (a tap refreshes it). */
internal const val OWN_FIX_MAX_AGE_MS = 5 * 60_000L

/** A fix recent enough to draw as the own position. */
internal fun ownFixFresh(f: OwnFix, now: Long) = now - f.time <= OWN_FIX_MAX_AGE_MS

/** What a fix that arrives does: move the map there, or (after the user moved the map) only the dot. */
internal enum class Arrival { MOVE, DOT_ONLY }

/**
 * The one current-position request of a map's button. One at a time: a new tap cancels the one
 * still running, and so does leaving the screen. A cancelled request's answer is dropped, and a
 * fix that comes after the user panned or zoomed only moves the dot ([gestures] counts the
 * user's moves of the map, [OwnPosition.gestures]).
 */
internal class CentreRequest {
    var pending by mutableStateOf(false)
        private set
    private var token = 0
    private var gesturesAtStart = 0
    private var cancelHandle: (() -> Unit)? = null

    /** Starts a request (cancelling one still running) and returns its token. */
    fun start(gestures: Int): Int {
        cancel()
        pending = true
        gesturesAtStart = gestures
        return token
    }

    /** The platform's cancel for request [t]; called at once if [t] is no longer running. */
    fun attach(t: Int, cancel: () -> Unit) {
        if (t == token && pending) cancelHandle = cancel else if (t != token) cancel()
    }

    fun cancel() {
        token++
        pending = false
        cancelHandle?.invoke()
        cancelHandle = null
    }

    /** The answer to request [t]: null when it was cancelled or replaced (then nothing happens). */
    fun arrive(t: Int, gestures: Int): Arrival? {
        if (t != token || !pending) return null
        pending = false
        cancelHandle = null
        return if (gestures == gesturesAtStart) Arrival.MOVE else Arrival.DOT_ONLY
    }
}

/** The own position the maps draw (dot with accuracy circle) after a tap on the button; shared by all maps. */
internal object OwnPosition {
    val fix = MutableStateFlow<OwnFix?>(null)

    /** Counts the user's own pans and zooms of a map (not the moves the app makes). */
    @Volatile var gestures = 0
    fun userMoved() { gestures++ }
}

/**
 * The buttons in the top-right corner of every map: "Karten" (offline maps) and, below it, the
 * own position as in other map apps: the map moves to the last known position at once, then once
 * more to a current position when the phone has one (one request, no tracking; while it runs the
 * button shows it). Without the permission the tap asks for it, like "Bestimmen" on the
 * satellites page. [onCentre] moves the map there (the screens' focus: zoom and selection stay).
 * Nothing is stored: the satellites page and the receivers read the phone's last fix themselves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoxScope.MapButtons(offlineCount: Int, onMaps: () -> Unit, onCentre: (Pair<Double, Double>) -> Unit) {
    val ctx = LocalContext.current
    val request = remember { CentreRequest() }
    DisposableEffect(Unit) { onDispose { request.cancel() } }
    fun say(h: MapHint) {
        val text = when (h) {
            MapHint.NONE -> return
            MapHint.NO_POSITION -> tr("Kein Standort bekannt. Eingeben: Digital → Satelliten → Standort.")
            MapHint.OFF_LAST -> tr("Standort aus. Die Karte zeigt den letzten bekannten.")
            MapHint.OFF_NONE -> tr("Standort aus. Einschalten oder eingeben: Digital → Satelliten → Standort.")
            MapHint.DENIED_LAST -> tr("Ohne Standort-Erlaubnis zeigt die Karte den letzten bekannten Standort. Erlauben: Einstellungen → Apps → Pocket Spectra → Berechtigungen.")
            MapHint.DENIED_NONE -> tr("Ohne Standort-Erlaubnis kein Standort. Erlauben: Einstellungen → Apps → Pocket Spectra → Berechtigungen; oder eingeben: Digital → Satelliten → Standort.")
            MapHint.NO_FIX_LAST -> tr("Kein aktueller Standort. Die Karte zeigt den letzten bekannten.")
        }
        Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
    }
    fun show(f: OwnFix) {
        OwnPosition.fix.value = f
        onCentre(f.lat to f.lon)
    }
    // the position entered by hand or taken by "Bestimmen" (read only)
    fun stored(): OwnFix? = Radio.prefs.obsLat.let { la -> Radio.prefs.obsLon.let { lo -> if (la.isNaN() || lo.isNaN()) null else OwnFix(la, lo) } }
    fun perform(plan: CentrePlan) {
        request.cancel()
        plan.centre?.let(::show)
        say(plan.hint)
        if (!plan.request) return
        val t = request.start(OwnPosition.gestures)
        val cancel = CurrentLocation.requestOnce(ctx) { fix ->
            val a = request.arrive(t, OwnPosition.gestures) ?: return@requestOnce
            if (fix != null) {
                OwnPosition.fix.value = fix
                if (a == Arrival.MOVE) onCentre(fix.lat to fix.lon)
            }
            say(hintAfterRequest(fix, plan.centre != null))
        }
        request.attach(t, cancel)
    }
    fun tap() = perform(planTap(CurrentLocation.SERVICE, CurrentLocation.enabled(ctx), CurrentLocation.lastKnown(ctx) ?: stored()))
    // the same permission request as "Bestimmen" (coarse, while the app is open)
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) tap() else perform(planDenied(stored()))
    }
    Column(
        Modifier.align(Alignment.TopEnd).padding(8.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            onClick = onMaps,
            color = Surface1.copy(alpha = 0.92f),
            shape = RoundedCornerShape(Corner.M),
        ) {
            Text(tr("Karten") + if (offlineCount > 0) " ($offlineCount)" else "", fontSize = Type.Label, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
        }
        Surface(
            onClick = { if (CurrentLocation.granted(ctx)) tap() else locLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION) },
            color = Surface1.copy(alpha = 0.92f),
            shape = RoundedCornerShape(Corner.M),
        ) {
            if (request.pending) Icon(Icons.Default.LocationSearching, tr("Standort wird bestimmt …"), modifier = Modifier.padding(6.dp).size(20.dp), tint = Accent)
            else Icon(Icons.Default.MyLocation, tr("Zum eigenen Standort"), modifier = Modifier.padding(6.dp).size(20.dp))
        }
    }
}
