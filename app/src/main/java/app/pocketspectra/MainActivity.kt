// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Android entry point: the activity. The frame of the UI (tabs, navigation, device hint) is in
 * AppUi.kt and shared with the Linux build.
 */
package app.pocketspectra


import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Radio
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import app.pocketspectra.sdr.Radio
import app.pocketspectra.ui.PocketSpectraTheme

/** The only activity. Also started by Android when a stick is plugged in (USB_DEVICE_ATTACHED). */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.pocketspectra.ui.AppTheme.load(Radio.prefs)
        app.pocketspectra.ui.AppTheme.systemDark =
            (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        applySystemBars()
        if (savedInstanceState == null) openFromWidget(intent)
        // all four directions on request (fullUser keeps Android's rotation lock), else as usual
        val self = java.lang.ref.WeakReference(this)  // the setting outlives a recreated activity
        val rotate = { all: Boolean ->
            self.get()?.requestedOrientation = if (all) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        app.pocketspectra.ui.ScreenRotation.apply = rotate
        app.pocketspectra.ui.ScreenAwake.apply = { on ->
            if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        rotate(Radio.prefs.rotate180)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            // status and navigation bar icons follow the theme's brightness
            val dark = app.pocketspectra.ui.AppTheme.isDark
            androidx.compose.runtime.LaunchedEffect(dark) { applySystemBars() }
            PocketSpectraTheme { App() }
        }
    }

    private fun applySystemBars() {
        val style = if (app.pocketspectra.ui.AppTheme.isDark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    /** A stick was plugged in while the app was open: connect right away. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) Radio.connect()
        openFromWidget(intent)
    }

    /** A tap on a widget: the page it belongs to. */
    private fun openFromWidget(i: Intent?) {
        when (i?.action) {
            Widgets.OPEN_SATELLITES -> AppNav.open.value = AppNav.SATELLITES
            Widgets.OPEN_EXTRAS -> AppNav.open.value = AppNav.EXTRAS
            else -> i?.action?.takeIf { it.startsWith(Widgets.OPEN_DECODER) }?.let { AppNav.open.value = AppNav.DECODER + it.removePrefix(Widgets.OPEN_DECODER) }
        }
    }

    /** On screen: "Stopp" in the notification leaves the stick open for the app's own start buttons. */
    override fun onStart() {
        super.onStart()
        Radio.screenShown = true
    }

    /** Home, Back, screen off: reception goes on in the background. */
    override fun onStop() {
        Radio.screenShown = false
        Widgets.refresh(this)  // satellites, location or language may have been changed
        super.onStop()
    }

    /** Back in the foreground: look for a stick again if none was found before. */
    override fun onResume() {
        super.onResume()
        Radio.connectOnResume()
    }
}
