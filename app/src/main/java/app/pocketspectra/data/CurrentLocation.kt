// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/** A position with its accuracy in metres (null if the provider gives none) and when it was measured (ms). */
data class OwnFix(val lat: Double, val lon: Double, val accuracyM: Float? = null, val time: Long = System.currentTimeMillis())

/**
 * Providers for one current position with the coarse permission, best first, among the
 * [enabled] ones. Android 12+ (API 31): fused, then network, then GPS (coarse apps may use every
 * provider there and get a coarse position). Android 9-11: network only, GPS needs the fine
 * permission; a phone without a network location provider (no Google services) gets none.
 */
internal fun providerOrder(sdk: Int, enabled: Collection<String>): List<String> =
    (if (sdk >= 31) listOf("fused", "network", "gps") else listOf("network")).filter { it in enabled }

/**
 * The phone's position for the own-position button on the maps, with the platform location
 * service only (no Play services) and the coarse permission the manifest already holds. Android
 * only; the Linux edition has a counterpart with the same API and no location service.
 */
object CurrentLocation {
    /** There is a location service on this platform at all (false on Linux). */
    const val SERVICE = true

    private fun lm(ctx: Context) = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    fun granted(ctx: Context) =
        ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Location switched on in the system settings. */
    fun enabled(ctx: Context) = LocationManagerCompat.isLocationEnabled(lm(ctx))

    /** The newest last fix of any provider (nothing is measured), or null. */
    @SuppressLint("MissingPermission")
    fun lastKnown(ctx: Context): OwnFix? {
        if (!granted(ctx)) return null
        val lm = lm(ctx)
        return lm.getProviders(true)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.toFix()
    }

    /**
     * One current position, then the request ends (no tracking); the provider from
     * [providerOrder]. [onResult] gets null when no provider answers (the platform gives up after
     * about 30 s) and runs on the main thread. Returns the cancel: after it, [onResult] is not called.
     */
    @SuppressLint("MissingPermission")
    fun requestOnce(ctx: Context, onResult: (OwnFix?) -> Unit): () -> Unit {
        val lm = lm(ctx)
        val on = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val provider = providerOrder(Build.VERSION.SDK_INT, on).firstOrNull()
        if (!granted(ctx) || provider == null) { onResult(null); return {} }
        val signal = CancellationSignal()
        var cancelled = false
        runCatching {
            LocationManagerCompat.getCurrentLocation(lm, provider, signal, ContextCompat.getMainExecutor(ctx)) { if (!cancelled) onResult(it?.toFix()) }
        }.onFailure { onResult(null); return {} }
        return { cancelled = true; signal.cancel() }
    }

    private fun Location.toFix() = OwnFix(latitude, longitude, if (hasAccuracy()) accuracy else null, time)
}
