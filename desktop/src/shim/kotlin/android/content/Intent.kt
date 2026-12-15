// SPDX-License-Identifier: GPL-2.0-or-later
package android.content

import android.net.Uri
import java.io.File

/**
 * Only what the app does with intents: open a link (ACTION_VIEW) and share files (ACTION_SEND).
 * On Linux a link opens in the browser, a shared file is shown in the file manager.
 */
class Intent() {
    var action: String? = null
    var data: Uri? = null
    var type: String? = null
    val extras = HashMap<String, Any?>()
    internal var chooserOf: Intent? = null

    constructor(action: String) : this() { this.action = action }
    constructor(action: String, uri: Uri?) : this() { this.action = action; data = uri }
    constructor(ctx: Context, cls: Class<*>) : this()

    fun putExtra(name: String, v: Any?): Intent = apply { extras[name] = v }
    fun putExtra(name: String, v: ArrayList<*>?): Intent = apply { extras[name] = v }
    fun putParcelableArrayListExtra(name: String, v: ArrayList<*>?): Intent = apply { extras[name] = v }
    fun getIntExtra(name: String, default: Int): Int = extras[name] as? Int ?: default
    fun addFlags(flags: Int): Intent = this
    fun setFlags(flags: Int): Intent = this
    fun setType(t: String?): Intent = apply { type = t }
    fun setDataAndType(uri: Uri?, t: String?): Intent = apply { data = uri; type = t }

    companion object {
        const val ACTION_BATTERY_CHANGED = "android.intent.action.BATTERY_CHANGED"
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val ACTION_SEND = "android.intent.action.SEND"
        const val ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
        const val EXTRA_STREAM = "android.intent.extra.STREAM"
        const val EXTRA_SUBJECT = "android.intent.extra.SUBJECT"
        const val EXTRA_TEXT = "android.intent.extra.TEXT"
        const val EXTRA_EMAIL = "android.intent.extra.EMAIL"
        const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
        const val FLAG_GRANT_READ_URI_PERMISSION = 1

        fun createChooser(target: Intent, title: CharSequence?): Intent = Intent().apply { chooserOf = target }
    }
}

internal object Desktop {
    fun handle(i: Intent) {
        val t = i.chooserOf ?: i
        when (t.action) {
            Intent.ACTION_VIEW -> t.data?.let { open(it.toString()) }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val files = when (val s = t.extras[Intent.EXTRA_STREAM]) {
                    is Uri -> listOfNotNull(s.file)
                    is Collection<*> -> s.mapNotNull { (it as? Uri)?.file }
                    else -> emptyList()
                }
                if (files.isNotEmpty()) showInFileManager(files.first())
                else (t.extras[Intent.EXTRA_TEXT] as? CharSequence)?.let { ClipboardManager().setText(it.toString()) }
            }
        }
    }

    fun open(target: String) {
        runCatching { ProcessBuilder("xdg-open", target).start() }
            .onFailure { runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(target)) } }
    }

    /** Shows the file in the file manager (selected where it supports that), else opens its folder. */
    fun showInFileManager(f: File) {
        val ok = runCatching {
            ProcessBuilder("dbus-send", "--session", "--dest=org.freedesktop.FileManager1", "--type=method_call",
                "/org/freedesktop/FileManager1", "org.freedesktop.FileManager1.ShowItems",
                "array:string:" + f.toURI().toString(), "string:").start().waitFor() == 0
        }.getOrDefault(false)
        if (!ok) open(f.parentFile?.absolutePath ?: f.absolutePath)
    }
}
