// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.i18n

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import java.util.Locale

/**
 * Languages of the app. The German text in the code is the key; assets/i18n.txt holds the
 * translations, one block per key:
 *
 *     @ Empfang starten
 *     en Start receiving
 *     es Iniciar recepción
 *
 * A block without language lines is the same in every language (names, units). "{0}", "{1}" are
 * the arguments of [tr], "\n" a line break. "Text||context" tells apart equal German words with
 * different meanings; the German display drops "||context". The language is a Compose state, so every screen that
 * shows a translated text is drawn again when it changes.
 */
object I18n {
    class Language(val code: String, val name: String, val locale: Locale)

    val LANGUAGES = listOf(
        Language("en", "English", Locale.UK),
        Language("de", "Deutsch", Locale.GERMANY),
        Language("es", "Español", Locale.forLanguageTag("es-ES")),
        Language("fr", "Français", Locale.FRANCE),
        Language("pt", "Português", Locale.forLanguageTag("pt-BR")),
        Language("zh", "中文", Locale.SIMPLIFIED_CHINESE),
    )
    /** Language on the first start (the setup asks right away). */
    const val DEFAULT = "en"

    // German until load() (the unit tests see the keys themselves)
    private val current = mutableStateOf("de")
    @Volatile private var table: Map<String, String> = emptyMap()
    /** Number format of the current language (decimal comma or point). */
    @Volatile var locale: Locale = Locale.GERMANY
        private set

    val lang: String get() = current.value

    fun language(code: String = lang): Language = LANGUAGES.firstOrNull { it.code == code } ?: LANGUAGES[0]

    /** Switches to [code]; reads the translations from the assets. */
    fun load(context: Context, code: String) {
        val l = language(code)
        table = if (l.code == "de") emptyMap()
        else runCatching { context.assets.open(FILE).bufferedReader().use { parse(it.readText(), l.code) } }.getOrDefault(emptyMap())
        locale = l.locale
        // also the JVM default: Compose hands it to TalkBack (spoken in the app language) and
        // formats without an explicit locale follow the app language
        Locale.setDefault(l.locale)
        current.value = l.code
    }

    /** For tests: use the given table directly. */
    internal fun setForTest(code: String, t: Map<String, String>) {
        table = t
        locale = language(code).locale
        current.value = code
    }

    const val FILE = "i18n.txt"

    /** Translations of [code] from the file text. */
    fun parse(text: String, code: String): Map<String, String> {
        val out = HashMap<String, String>(1500)
        var key: String? = null
        val prefix = "$code "
        text.lineSequence().forEach { line ->
            when {
                line.startsWith("@ ") -> key = unescape(line.substring(2))
                key != null && line.startsWith(prefix) -> out[key!!] = unescape(line.substring(prefix.length))
            }
        }
        return out
    }

    fun unescape(s: String): String = if (!s.contains('\\')) s else buildString {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                append(if (s[i + 1] == 'n') '\n' else s[i + 1]); i += 2
            } else { append(c); i++ }
        }
    }

    internal fun lookup(s: String): String {
        current.value  // read the state: a composable calling tr() is redrawn on a language change
        return table[s] ?: s.substringBefore("||")
    }
}

/** Translation of the German text [s]; {0}, {1}, … are replaced by [args]. */
fun tr(s: String, vararg args: Any?): String {
    val t = I18n.lookup(s)
    if (args.isEmpty()) return t
    val sb = StringBuilder(t.length + 16)
    var i = 0
    while (i < t.length) {
        val c = t[i]
        if (c == '{') {
            val end = t.indexOf('}', i)
            val n = if (end > i + 1) t.substring(i + 1, end).toIntOrNull() else null
            if (n != null && n in args.indices) {
                sb.append(args[n]); i = end + 1; continue
            }
        }
        sb.append(c); i++
    }
    return sb.toString()
}

/** Marks a German text for translation where it is stored (lists, enums); tr() is applied when shown. */
@Suppress("FunctionName")
fun N(s: String): String = s
