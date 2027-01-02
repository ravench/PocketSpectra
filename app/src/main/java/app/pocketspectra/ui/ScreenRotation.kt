// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.ui

/**
 * Turning the screen upside down too (setting „Auch kopfüber drehen“). [apply] is set by the
 * Android activity; null where there is no such choice (the Linux edition): no switch then.
 */
object ScreenRotation {
    var apply: ((Boolean) -> Unit)? = null
}

/** Keeping the display on while a television picture runs; set by the Android activity, null in the Linux edition. */
object ScreenAwake {
    var apply: ((Boolean) -> Unit)? = null
}
