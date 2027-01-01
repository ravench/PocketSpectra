// SPDX-License-Identifier: GPL-2.0-or-later
package android.content

import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.DisplayMetrics
import android.content.res.Resources
import java.io.File

class ApplicationInfo(@JvmField val nativeLibraryDir: String)

/**
 * The application on Linux: data under $XDG_DATA_HOME/pocketspectra (~/.local/share), cache
 * under $XDG_CACHE_HOME/pocketspectra (~/.cache), decoder programs next to the native library
 * (/usr/lib/pocketspectra, or what -Dpocketspectra.libdir names).
 */
open class Context {
    companion object {
        const val MODE_PRIVATE = 0
        const val AUDIO_SERVICE = "audio"
        const val LOCATION_SERVICE = "location"
        const val CONNECTIVITY_SERVICE = "connectivity"
        const val CLIPBOARD_SERVICE = "clipboard"

        private fun xdg(env: String, fallback: String): File =
            File(System.getenv(env)?.takeIf { it.isNotBlank() } ?: (System.getProperty("user.home") + "/" + fallback), "pocketspectra")

        /**
         * Creates [d] if needed, closed for other accounts (0700) as an app's folders are on
         * Android: the settings hold the own position and server addresses, next to them are the
         * log and the recordings. Under the usual umask they would be readable by every local
         * account. A folder that exists keeps its mode: who opened it on purpose keeps it open
         * (docs/LINUX.md says how to close one).
         */
        fun privateDir(d: File): File {
            if (!d.exists() && d.mkdirs()) {
                runCatching { java.nio.file.Files.setPosixFilePermissions(d.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")) }
            }
            d.mkdirs()
            return d
        }

        // the command line sets pocketspectra.data to its own profile (see Cli)
        val dataDir: File by lazy { privateDir(System.getProperty("pocketspectra.data")?.let(::File) ?: xdg("XDG_DATA_HOME", ".local/share")) }
        // the command line sets pocketspectra.cache to a folder of its own run (see Cli)
        val cache: File by lazy { privateDir(System.getProperty("pocketspectra.cache")?.let(::File) ?: xdg("XDG_CACHE_HOME", ".cache")) }
        val libDir: String get() = System.getProperty("pocketspectra.libdir") ?: "/usr/lib/pocketspectra"

        /** Density of the screen in Android's sense (1 = 160 dpi); set by the window. */
        @Volatile var density: Float = 1f
        private val prefs = HashMap<String, SharedPreferences>()
    }

    open val applicationContext: Context get() = this
    val filesDir: File get() = File(dataDir, "files").apply { mkdirs() }
    val cacheDir: File get() = cache
    val packageName: String get() = "app.pocketspectra"
    val packageManager: PackageManager get() = PackageManager()
    val assets = AssetManager()
    val resources: Resources get() = Resources(DisplayMetrics(density))
    val applicationInfo: ApplicationInfo get() = ApplicationInfo(libDir)

    fun getExternalFilesDir(type: String?): File = if (type == null) filesDir else File(filesDir, type).apply { mkdirs() }

    fun getSharedPreferences(name: String, mode: Int): SharedPreferences = synchronized(prefs) {
        prefs.getOrPut(name) { FilePreferences(File(dataDir, "$name.properties")) }
    }

    fun checkSelfPermission(permission: String): Int = PackageManager.PERMISSION_GRANTED

    fun getSystemService(name: String): Any? = when (name) {
        AUDIO_SERVICE -> android.media.AudioManager()
        LOCATION_SERVICE -> android.location.LocationManager()
        CONNECTIVITY_SERVICE -> android.net.ConnectivityManager()
        CLIPBOARD_SERVICE -> ClipboardManager()
        else -> null
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> getSystemService(c: Class<T>): T = when (c) {
        ClipboardManager::class.java -> ClipboardManager()
        android.net.ConnectivityManager::class.java -> android.net.ConnectivityManager()
        android.media.AudioManager::class.java -> android.media.AudioManager()
        android.location.LocationManager::class.java -> android.location.LocationManager()
        else -> throw IllegalArgumentException("no service $c on Linux")
    } as T

    /** Opens links and shares files with the desktop: see [Intent]. */
    fun startActivity(i: Intent) = Desktop.handle(i)

    fun stopService(i: Intent): Boolean = true

    /** No system broadcasts on Linux: a sticky query (receiver null) finds nothing. */
    fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? = null

    val contentResolver: ContentResolver get() = ContentResolver()
}

/** Opens files the user picked ([android.net.Uri] of a file). */
class ContentResolver {
    fun openInputStream(u: android.net.Uri): java.io.InputStream? = u.file?.inputStream()
    fun openOutputStream(u: android.net.Uri, @Suppress("UNUSED_PARAMETER") mode: String = "w"): java.io.OutputStream? = u.file?.outputStream()
}
