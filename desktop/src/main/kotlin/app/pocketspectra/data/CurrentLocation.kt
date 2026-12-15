// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import android.content.Context

/** A position with its accuracy in metres (null if the provider gives none) and when it was measured (ms). */
data class OwnFix(val lat: Double, val lon: Double, val accuracyM: Float? = null, val time: Long = System.currentTimeMillis())

/**
 * Linux: no location service. The own-position button uses the position entered by hand
 * (Digital → Satelliten → Standort); nothing is measured. Same API as on Android.
 */
object CurrentLocation {
    const val SERVICE = false

    fun granted(ctx: Context) = true
    fun enabled(ctx: Context) = false
    fun lastKnown(ctx: Context): OwnFix? = null
    fun requestOnce(ctx: Context, onResult: (OwnFix?) -> Unit): () -> Unit { onResult(null); return {} }
}
