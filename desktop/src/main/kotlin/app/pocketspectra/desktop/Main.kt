// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.Configuration
import androidx.compose.ui.platform.DesktopContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.pocketspectra.App
import app.pocketspectra.PocketSpectraApp
import app.pocketspectra.sdr.DeviceState
import app.pocketspectra.sdr.Radio
import app.pocketspectra.ui.AppTheme
import app.pocketspectra.ui.PocketSpectraTheme
import kotlinx.coroutines.delay

fun main(args: Array<String>) {
    if (Cli.handles(args)) return Cli.main(args)
    val ctx = DesktopContext.app
    PocketSpectraApp.start(ctx)
    app.pocketspectra.ReportView.impl = DesktopReportView
    app.pocketspectra.sdr.AutoRecorder.load()
    AppTheme.load(Radio.prefs)
    AppTheme.systemDark = desktopPrefersDark()
    application {
        val state = rememberWindowState(size = DpSize(1100.dp, 760.dp))
        Window(
            onCloseRequest = { Radio.stop(); exitApplication() },
            state = state,
            title = "Pocket Spectra",
            icon = painterResource("pocketspectra-icon.png"),
        ) {
            android.content.Context.density = LocalDensity.current.density
            LaunchedEffect(Unit) { if (Radio.device.value == DeviceState.NoDevice) Radio.connect() }
            BoxWithConstraints {
                CompositionLocalProvider(LocalConfiguration provides Configuration(maxWidth.value.toInt(), maxHeight.value.toInt())) {
                    PocketSpectraTheme { App() }
                }
                ToastHost(Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/** Shows android.widget.Toast messages for 2.5 s. */
@androidx.compose.runtime.Composable
private fun ToastHost(modifier: Modifier) {
    val t by android.widget.Toast.current.collectAsState()
    LaunchedEffect(t) { if (t != null) { delay(2500); android.widget.Toast.current.value = null } }
    t?.let { (text, _) ->
        Box(modifier.padding(bottom = 96.dp).background(androidx.compose.ui.graphics.Color(0xE0303540), RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(text, color = androidx.compose.ui.graphics.Color.White)
        }
    }
}

/** GNOME/GTK dark preference (color-scheme or a "-dark" theme name); light when unknown. */
private fun desktopPrefersDark(): Boolean = runCatching {
    fun q(vararg a: String) = ProcessBuilder(*a).start().inputStream.bufferedReader().readText()
    val scheme = q("gsettings", "get", "org.gnome.desktop.interface", "color-scheme")
    scheme.contains("dark") || q("gsettings", "get", "org.gnome.desktop.interface", "gtk-theme").contains("dark", ignoreCase = true)
}.getOrDefault(false)

/** Reports on Linux: the desktop's browser opens them (and prints them to PDF). */
private object DesktopReportView : app.pocketspectra.ReportView.Impl {
    override fun open(ctx: android.content.Context, f: java.io.File) {
        runCatching { java.awt.Desktop.getDesktop().browse(f.toURI()) }
            .recoverCatching { ProcessBuilder("xdg-open", f.absolutePath).start() }
    }
    override fun share(ctx: android.content.Context, f: java.io.File) {
        runCatching { java.awt.Desktop.getDesktop().open(f.parentFile) }
            .recoverCatching { ProcessBuilder("xdg-open", f.parentFile.absolutePath).start() }
    }
    override val print: ((android.content.Context, java.io.File) -> Unit)? = null
}
