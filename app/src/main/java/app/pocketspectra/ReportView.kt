// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import android.content.Context
import java.io.File

/** Opens, shares and prints a report file; the Android app and the desktop set their own. */
object ReportView {
    interface Impl {
        fun open(ctx: Context, f: File)
        fun share(ctx: Context, f: File)
        /** null: no printing (then PDF is not offered) */
        val print: ((Context, File) -> Unit)?
    }

    var impl: Impl? = null
}
