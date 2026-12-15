// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

import app.pocketspectra.i18n.N
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Kind of an MPT1327 channel by its codeword synchronisation (MPT 1327 3.2.1). */
enum class Mpt1327Channel { NONE, CONTROL, TRAFFIC }

/**
 * Message types of MPT1327 address codewords (MPT 1327 5.3), in the order of jni.cpp mpt1327Poll:
 * the standard's mnemonic and a German description for tr().
 */
enum class Mpt1327Message(val mnemonic: String, val description: String) {
    GTC("GTC", N("Zuweisung eines Verkehrskanals")),
    ALOHA("ALH", N("Aloha: Einladung zum Senden")),
    ACK("ACK", N("Quittung")),
    AHOY("AHY/RQ", N("Ahoy oder Anfrage")),
    MARK("MARK", N("Steuerkanal-Marke")),
    MAINT("MAINT", N("Verbindungserhalt")),
    CLEAR("CLEAR", N("Kanalfreigabe")),
    MOVE("MOVE", N("Wechsel des Steuerkanals")),
    BCAST("BCAST", N("Rundsendung von Systemparametern")),
    MISC_RESERVED("MISC", N("Reserviert")),
    SINGLE("SAM", N("Einzeladressnachricht")),
    SHORT_DATA("HEAD", N("Kurzdatennachricht")),
    STANDARD_DATA("DATA", N("Standarddaten")),
    SPARE("CAT", N("Frei belegbare oder reservierte Kategorie")),
}

data class Mpt1327Stats(
    /** On the slot structure of a control channel, confirmed by a control channel system codeword. */
    val locked: Boolean = false,
    val channel: Mpt1327Channel = Mpt1327Channel.NONE,
    /** System identity code (15 bits), the same twice in a row; null before. */
    val sys: Int? = null,
    val syncs: Long = 0,
    val good: Long = 0,
    val bad: Long = 0,
    val systemCodewords: Long = 0,
    val dataCodewords: Long = 0,
    /** Address codewords per [Mpt1327Message]. */
    val messages: List<Long> = List(Mpt1327Message.entries.size) { 0L },
)

/** Polls the native MPT1327 decoder while the function runs. Nothing is stored. */
class Mpt1327Runner(private val scope: CoroutineScope) {
    private val _stats = MutableStateFlow(Mpt1327Stats())
    val stats: StateFlow<Mpt1327Stats> = _stats
    private var job: Job? = null

    /** Starts the decoder with fresh counts. */
    fun start() {
        stop()
        _stats.value = Mpt1327Stats()
        Engine.setMpt1327Decoder(true)
        job = scope.launch {
            while (isActive) {
                pollRound("MPT1327") { handle(String(Engine.mpt1327Poll(), Charsets.ISO_8859_1)) }
                delay(400)
            }
        }
    }

    /** Stops polling. */
    fun stop() {
        job?.cancel()
        job = null
        if (Engine.loaded) Engine.setMpt1327Decoder(false)
    }

    /** One state record from jni.cpp mpt1327Poll (fields separated by 0x1F). */
    internal fun handle(raw: String) {
        val f = raw.split('\u001f')
        val types = Mpt1327Message.entries.size
        if (f.size < 8 + types) return
        fun i(k: Int) = f[k].toIntOrNull() ?: 0
        fun l(k: Int) = f[k].toLongOrNull() ?: 0L
        _stats.value = Mpt1327Stats(
            locked = i(0) == 1,
            channel = Mpt1327Channel.entries.getOrElse(i(1)) { Mpt1327Channel.NONE },
            sys = i(2).takeIf { it in 0..0x7FFF },
            syncs = l(3), good = l(4), bad = l(5), systemCodewords = l(6), dataCodewords = l(7),
            messages = List(types) { l(8 + it) },
        )
    }
}
