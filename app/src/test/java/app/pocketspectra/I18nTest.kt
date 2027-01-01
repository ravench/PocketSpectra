// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import app.pocketspectra.data.countOf
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.tr
import app.pocketspectra.sat.compass
import app.pocketspectra.sat.formatPosition
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Translations: lookup and arguments, and the translation file against the texts in the code. */
class I18nTest {
    private val file = File("src/main/assets/${I18n.FILE}").readText()

    @After fun german() = I18n.setForTest("de", emptyMap())

    @Test fun germanIsTheKey() {
        I18n.setForTest("de", emptyMap())
        assertEquals("Empfang starten", tr("Empfang starten"))
        assertEquals("Kanal 7 · 3 Sender gefunden", tr("Kanal {0} · {1} Sender gefunden", "7", 3))
        assertEquals("Nachrichten", tr("Nachrichten||PTY"))
        assertEquals("3 Kanäle", app.pocketspectra.data.countChannels(3))
        assertEquals("87,5–108 MHz", app.pocketspectra.data.localDecimal("87,5–108 MHz"))
        // recording file names keep the station name in any script
        assertEquals("Radio-España", app.pocketspectra.data.safeLabel("Radio España"))
        assertEquals("中国之声", app.pocketspectra.data.safeLabel("中国之声"))
        assertEquals("a-b", app.pocketspectra.data.safeLabel("a_/b"))
        assertEquals("O", compass(90.0))
        // widths without zeros at the end
        assertEquals("12,5 kHz", app.pocketspectra.data.formatBandwidth(12_500))
        assertEquals("6,25 kHz", app.pocketspectra.data.formatBandwidth(6_250))
        assertEquals("8,33 kHz", app.pocketspectra.data.formatBandwidth(8_333))
        assertEquals("10 kHz", app.pocketspectra.data.formatBandwidth(10_000))
        assertEquals("100 kHz", app.pocketspectra.data.formatBandwidth(100_000))
        assertEquals("1 kHz", app.pocketspectra.data.formatBandwidth(1_004))
        assertEquals("500 Hz", app.pocketspectra.data.formatBandwidth(500))
        assertEquals("47,400° N, 8,500° O", formatPosition(47.4, 8.5, I18n.locale))
    }

    @Test fun englishWithArguments() {
        I18n.setForTest("en", I18n.parse(file, "en"))
        assertEquals("Start receiving", tr("Empfang starten"))
        assertEquals("Channel 7 · 3 stations found", tr("Kanal {0} · {1} Sender gefunden", "7", 3))
        assertEquals("News", tr("Nachrichten||PTY"))
        // the TETRA voice service is not the language setting
        assertEquals("Voice", tr("Sprache||TETRA"))
        assertEquals("Language", tr("Sprache"))
        // one form and several: "1 time", "2 times"
        assertEquals("1 time", countOf(1, tr("Mal||einmal"), tr("Mal")))
        assertEquals("2 times", countOf(2, tr("Mal||einmal"), tr("Mal")))
        assertEquals("3 carriers", app.pocketspectra.data.countCarriers(3))
        assertEquals("TALKING", tr("SPRICHT"))
        // numbers written with a decimal comma in the code follow the language
        assertEquals("87.5–108 MHz", app.pocketspectra.data.localDecimal("87,5–108 MHz"))
        assertEquals("Kanal 1, 2", app.pocketspectra.data.localDecimal("Kanal 1, 2"))
        assertEquals("12.5 kHz", app.pocketspectra.data.formatBandwidth(12_500))
        assertEquals("Messages", tr("Nachrichten"))
        assertEquals("3 channels", app.pocketspectra.data.countChannels(3))
        assertEquals("Rise 12:00 in the N (3°)\nHighest point 12:05: 40° in the E\nSet 12:10 in the S (2°)\n",
            tr("Aufgang {0} im {1} ({2}°)\nHöchster Punkt {3}: {4}° im {5}\nUntergang {6} im {7} ({8}°)\n", "12:00", "N", 3, "12:05", 40, "E", "12:10", "S", 2))
        assertEquals("E", compass(90.0))
        assertEquals("33.900° S, 70.600° W", formatPosition(-33.9, -70.6, I18n.locale))
        // unknown text (a name) stays as it is
        assertEquals("NAVTEX", tr("NAVTEX"))
        assertEquals(java.util.Locale.UK, I18n.locale)
    }

    @Test fun everyLanguageIsComplete() {
        val en = I18n.parse(file, "en").keys
        assertTrue(en.size > 900)
        for (l in I18n.LANGUAGES.filter { it.code != "de" }) {
            val t = I18n.parse(file, l.code)
            assertEquals("${l.code}: same texts as English", en, t.keys)
            t.forEach { (k, v) ->
                assertTrue("${l.code}: empty translation of $k", v.isNotBlank())
                // "zuletzt " + time: the space stays, except next to full-width punctuation ("静噪：")
                val g = k.substringBefore("||")
                assertTrue("${l.code}: space at the start of '$k'", v.first() in "（" || v.startsWith(" ") == g.startsWith(" "))
                assertTrue("${l.code}: space at the end of '$k'", v.last() in "）：" || v.endsWith(" ") == g.endsWith(" "))
            }
        }
    }

    /** Every text marked in the code (tr/N) is in the translation file: run tools/i18n/merge.py after changes. */
    @Test fun codeTextsAreInTheFile() {
        val keys = Regex("^@ (.*)$", RegexOption.MULTILINE).findAll(file).map { I18n.unescape(it.groupValues[1]) }.toSet()
        val lit = Regex("""(?<![\w.])(?:tr|N)\(\s*"((?:[^"\\]|\\.)*)"""")
        // main and the two distributions (src/direct, src/store)
        val missing = listOf("main", "direct", "store").asSequence().flatMap { File("src/$it/java").walkTopDown() }.filter { it.extension == "kt" }.flatMap { f ->
            lit.findAll(f.readText()).map { I18n.unescape(it.groupValues[1].replace("\\\"", "\"")) }.filter { it !in keys }.map { "${f.name}: $it" }
        }.toList()
        assertTrue("not translated (tools/i18n: number.py, tr/*.txt, merge.py):\n" + missing.joinToString("\n"), missing.isEmpty())
    }
}
