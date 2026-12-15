// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import android.app.Application
import app.pocketspectra.sdr.Radio

/** Application: sets up crash handling, the log, offline maps and the [app.pocketspectra.sdr.Radio] controller before any screen opens. */
class PocketSpectraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.install(this)
        AppLog.init(this)
        org.osmdroid.mapsforge.MapsForgeTileSource.createInstance(this)  // offline street maps
        AppLog.i("App gestartet, Version ${packageManager.getPackageInfo(packageName, 0).versionName}")
        // language: a new installation starts in English (the setup asks), an update keeps German
        val prefs = app.pocketspectra.data.Prefs(this)
        val lang = prefs.language ?: (if (prefs.onboardingDone) "de" else app.pocketspectra.i18n.I18n.DEFAULT).also { if (prefs.onboardingDone) prefs.language = it }
        app.pocketspectra.i18n.I18n.load(this, lang)
        Radio.init(this)
        app.pocketspectra.sdr.AutoRecorder.alarm = AutoRecAlarm(this)
        ReportView.impl = AndroidReportView
        app.pocketspectra.sdr.AutoRecorder.load()
    }
}
