// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import app.pocketspectra.data.countAircraft
import app.pocketspectra.data.countCarriers
import app.pocketspectra.data.countChannels
import app.pocketspectra.data.countMessages
import app.pocketspectra.data.countOf
import app.pocketspectra.data.countPackets
import app.pocketspectra.data.countShips
import app.pocketspectra.data.countSondes
import app.pocketspectra.data.countStations
import app.pocketspectra.i18n.I18n
import app.pocketspectra.i18n.N
import app.pocketspectra.i18n.isOne
import app.pocketspectra.i18n.tr
import app.pocketspectra.i18n.trCount
import app.pocketspectra.sdr.VoiceRange
import app.pocketspectra.ui.skippedText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Texts with a count: one thing and several read right in every language. */
class PluralPairsTest {
    private val file = File("src/main/assets/${I18n.FILE}").readText()

    private fun lang(code: String) = I18n.setForTest(code, if (code == "de") emptyMap() else I18n.parse(file, code))

    @After fun german() = I18n.setForTest("de", emptyMap())

    private fun imported(n: Int) = trCount(n, N("{0} importiert||Einzahl"), N("{0} importiert"), countChannels(n))
    private fun discarded(n: Int) = trCount(n, N("Letzter Scan: {0} verworfen||Einzahl"), N("Letzter Scan: {0} verworfen"), countOf(n, tr("Fehlalarm"), tr("Fehlalarme")))
    private fun carriers(n: Int) = trCount(n, N(", {0} Störträger gesperrt||Einzahl"), N(", {0} Störträger gesperrt"), n)
    private fun locked(n: Int) = trCount(n, N(" · {0} gesperrt||Einzahl"), N(" · {0} gesperrt"), n)
    private fun undecoded(n: Int) = trCount(n, N("{0} nicht dekodiert||Einzahl"), N("{0} nicht dekodiert"), countCarriers(n))
    private fun handMarked(n: Int) = trCount(n, N("{0} von Hand markierte Störlinie wird im Empfangskanal entfernt."), N("{0} von Hand markierte Störlinien werden im Empfangskanal entfernt."), n)
    private fun found(n: Int) = trCount(n, N("Kanal {0} · {1} Sender gefunden||Einzahl"), N("Kanal {0} · {1} Sender gefunden"), "7", n)

    /** The singular is for 1; French and Portuguese use it for 0 as well, Chinese has one form. */
    @Test fun whichCountsAreOne() {
        for (code in listOf("de", "en", "es", "zh")) {
            lang(code)
            assertEquals("$code 1", true, isOne(1))
            assertEquals("$code 2", false, isOne(2))
            assertEquals("$code 0", false, isOne(0))
        }
        for (code in listOf("fr", "pt")) {
            lang(code)
            assertEquals("$code 1", true, isOne(1))
            assertEquals("$code 2", false, isOne(2))
            assertEquals("$code 0", true, isOne(0))
        }
        lang("en")
        assertEquals(true, isOne(1L))
        assertEquals(false, isOne(11))
        assertEquals(false, isOne(21))
        assertEquals(false, isOne(-1))
    }

    @Test fun helperPicksThePairAndFillsTheArguments() {
        lang("de")
        assertEquals("1 Zeile, 2 Zeilen, 0 Zeilen", listOf(1, 2, 0).joinToString { trCount(it, N("Bild: {0} Zeile"), N("Bild: {0} Zeilen"), it).removePrefix("Bild: ") })
        // the context after "||" is not shown
        assertEquals("1 Kanal importiert", imported(1))
        assertEquals("5 Kanäle importiert", imported(5))
        assertEquals("1 Kanal vorübergehend übersprungen, wird in einigen Minuten neu geprüft", skippedText(1))
        assertEquals("3 Kanäle vorübergehend übersprungen, werden in einigen Minuten neu geprüft", skippedText(3))
    }

    @Test fun countOfFollowsTheSameRule() {
        lang("en"); assertEquals("0 lines", countOf(0, tr("Zeile"), tr("Zeilen")))
        lang("es"); assertEquals("0 líneas", countOf(0, tr("Zeile"), tr("Zeilen")))
        lang("fr"); assertEquals("0 ligne", countOf(0, tr("Zeile"), tr("Zeilen")))
        assertEquals("1 ligne", countOf(1, tr("Zeile"), tr("Zeilen")))
        assertEquals("2 lignes", countOf(2, tr("Zeile"), tr("Zeilen")))
        lang("pt"); assertEquals("0 linha", countOf(0, tr("Zeile"), tr("Zeilen")))
        assertEquals("2 linhas", countOf(2, tr("Zeile"), tr("Zeilen")))
        lang("de"); assertEquals("0 Zeilen", countOf(0, tr("Zeile"), tr("Zeilen")))
    }

    /** The counts with a text per noun read as countOf did with the noun alone, except in Chinese. */
    @Test fun nounCountsReadAsBeforeOutsideChinese() {
        val nouns = listOf<Triple<(Int) -> String, String, String>>(
            Triple(::countMessages, "Nachricht", "Nachrichten"),
            Triple(::countAircraft, "Flugzeug", "Flugzeuge"),
            Triple(::countStations, "Station", "Stationen"),
            Triple(::countPackets, "Paket", "Pakete"),
            Triple(::countShips, "Schiff", "Schiffe"),
        )
        for (code in listOf("de", "en", "es", "fr", "pt")) {
            lang(code)
            for ((count, one, many) in nouns) for (n in 0..3) assertEquals("$code $one $n", countOf(n, tr(one), tr(many)), count(n))
        }
        val others = listOf(::countChannels, ::countSondes, ::countCarriers)
        fun all(n: Int) = others.joinToString { it(n) }
        lang("de"); assertEquals("1 Kanal, 1 Sonde, 1 Träger", all(1)); assertEquals("0 Kanäle, 0 Sonden, 0 Träger", all(0))
        lang("en"); assertEquals("1 channel, 1 sonde, 1 carrier", all(1)); assertEquals("0 channels, 0 sondes, 0 carriers", all(0))
        assertEquals("2 channels, 2 sondes, 2 carriers", all(2))
        lang("es"); assertEquals("1 canal, 1 sonda, 1 portadora", all(1)); assertEquals("2 canales, 2 sondas, 2 portadoras", all(2))
        lang("fr"); assertEquals("0 canal, 0 sonde, 0 porteuse", all(0)); assertEquals("2 canaux, 2 sondes, 2 porteuses", all(2))
        lang("pt"); assertEquals("0 canal, 0 sonda, 0 portadora", all(0)); assertEquals("2 canais, 2 sondas, 2 portadoras", all(2))
    }

    /** Chinese counts with a measure word between number and noun. */
    @Test fun measureWordsInChinese() {
        lang("zh")
        assertEquals("3 条消息", countMessages(3))
        assertEquals("1 条消息", countMessages(1))
        assertEquals("2 架飞机", countAircraft(2))
        assertEquals("4 个站", countStations(4))
        assertEquals("7 个数据包", countPackets(7))
        assertEquals("2 艘船", countShips(2))
        assertEquals("1 个探空仪", countSondes(1))
        assertEquals("12 个信道", countChannels(12))
        assertEquals("3 个载波", countCarriers(3))
        assertEquals("已导入 5 个信道", imported(5))
        assertEquals("3 个载波 未解码", undecoded(3))
    }

    @Test fun english() {
        lang("en")
        assertEquals("1 channel imported", imported(1))
        assertEquals("5 channels imported", imported(5))
        assertEquals("0 channels imported", imported(0))
        assertEquals(", 1 interfering carrier locked", carriers(1))
        assertEquals(", 2 interfering carriers locked", carriers(2))
        assertEquals("Channel 7 · 1 station found", found(1))
        assertEquals("Channel 7 · 0 stations found", found(0))
        assertEquals("1 channel skipped for now, checked again in a few minutes", skippedText(1))
        assertEquals("1 frame · 1 participant", "${countOf(1, tr("Rahmen||Einzahl"), tr("Rahmen"))} · ${countOf(1, tr("Teilnehmer||Einzahl"), tr("Teilnehmer||Mehrzahl"))}")
        assertEquals("12 frames · 3 participants", "${countOf(12, tr("Rahmen||Einzahl"), tr("Rahmen"))} · ${countOf(3, tr("Teilnehmer||Einzahl"), tr("Teilnehmer||Mehrzahl"))}")
    }

    @Test fun spanish() {
        lang("es")
        assertEquals("1 canal importado", imported(1))
        assertEquals("5 canales importados", imported(5))
        assertEquals("0 canales importados", imported(0))
        assertEquals("Último escaneo: 1 falsa alarma descartada", discarded(1))
        assertEquals("Último escaneo: 3 falsas alarmas descartadas", discarded(3))
        assertEquals(", 1 portadora parásita bloqueada", carriers(1))
        assertEquals(", 2 portadoras parásitas bloqueadas", carriers(2))
        // after "N canales": masculine
        assertEquals(" · 1 bloqueado", locked(1))
        assertEquals(" · 4 bloqueados", locked(4))
        assertEquals("Canal 7 · 1 emisora encontrada", found(1))
    }

    @Test fun french() {
        lang("fr")
        assertEquals("1 canal importé", imported(1))
        assertEquals("5 canaux importés", imported(5))
        assertEquals("0 canal importé", imported(0))
        assertEquals("Dernier balayage : 1 fausse alerte écartée", discarded(1))
        assertEquals("Dernier balayage : 0 fausse alerte écartée", discarded(0))
        assertEquals("Dernier balayage : 3 fausses alertes écartées", discarded(3))
        assertEquals(", 1 porteuse parasite bloquée", carriers(1))
        assertEquals(" · 1 bloqué", locked(1))
        assertEquals(" · 4 bloqués", locked(4))
        assertEquals("1 porteuse non décodée", undecoded(1))
        assertEquals("2 porteuses non décodées", undecoded(2))
        // the singular takes the count, so none reads right too
        assertEquals("0 canal ignoré pour l’instant, revérifié dans quelques minutes", skippedText(0))
        assertEquals("1 canal ignoré pour l’instant, revérifié dans quelques minutes", skippedText(1))
        assertEquals("0 raie parasite marquée à la main est supprimée dans le canal de réception.", handMarked(0))
    }

    @Test fun portuguese() {
        lang("pt")
        assertEquals("1 canal importado", imported(1))
        assertEquals("5 canais importados", imported(5))
        assertEquals("0 canal importado", imported(0))
        assertEquals("Última varredura: 1 alarme falso descartado", discarded(1))
        assertEquals("Última varredura: 3 alarmes falsos descartados", discarded(3))
        assertEquals(", 1 portadora interferente bloqueada", carriers(1))
        assertEquals(" · 1 bloqueado", locked(1))
        assertEquals("1 portadora sem decodificar", undecoded(1))
        assertEquals("2 portadoras sem decodificar", undecoded(2))
        assertEquals("0 canal ignorado por enquanto, verificado de novo em alguns minutos", skippedText(0))
        assertEquals("0 linha de interferência marcada à mão está sendo removida no canal de recepção.", handMarked(0))
    }

    /** One form in Chinese: the count behaves as before. */
    @Test fun chinese() {
        lang("zh")
        assertEquals(imported(5).replace("5", "1"), imported(1))
        assertEquals("，屏蔽 1 个干扰载波", carriers(1))
        assertEquals("，屏蔽 2 个干扰载波", carriers(2))
    }

    @Test fun stickWindowsOfAVoiceRange() {
        lang("en")
        val one = VoiceRange.summary(VoiceRange(446_006_250L, 446_093_750L, 12_500), network = false)
        assertEquals(one, true, one.contains(" · 1 stick window · "))
    }
}
