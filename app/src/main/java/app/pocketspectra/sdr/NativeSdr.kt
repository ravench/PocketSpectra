// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

/** JNI bridge to the native engine (librtlsdr + DSP + welle.io). */
object NativeSdr {
    /** False only on the PC (UI screenshot tests), where the native engine does not exist. */
    val loaded: Boolean = try {
        System.loadLibrary("pocketspectra")
        true
    } catch (e: UnsatisfiedLinkError) {
        false
    }

    const val MODE_IDLE = 0
    const val MODE_ANALOG = 1
    const val MODE_DAB = 2
    const val MODE_ISM = 3
    const val MODE_ADSB = 4
    const val MODE_AIS = 5
    const val MODE_ACARS = 6
    /** factory calibration: 1.92 MS/s into the sweep analysis, no receiver */
    const val MODE_CAL = 7
    /** Wireless M-Bus recogniser: 1.2 MS/s, the channel 868.95 MHz 250 kHz above the centre */
    const val MODE_WMBUS = 8
    /** Iridium recogniser: 2.4 MS/s around 1625.5 MHz */
    const val MODE_IRIDIUM = 9
    /** DECT band occupancy: 3.456 MS/s, five windows in turn, burst energy only (HackRF/rad1o) */
    const val MODE_DECT = 10
    /** LoRa receiver: 2.0 MS/s, the settings of loraConfig */
    const val MODE_LORA = 11
    /** analogue television: 16 MS/s with a HackRF, 2.4 MS/s (AM only) with an RTL stick */
    const val MODE_TV = 12
    /** DVB-S/S2 television: input rate by symbol rate (DvbsSettings.inputRate) */
    const val MODE_DVBS = 13
    /** DVB-T television: input rate by channel width (DvbtSettings.inputRate) */
    const val MODE_DVBT = 14
    /** DVB-T2 television: input rate by channel width (Dvbt2Settings.inputRate) */
    const val MODE_DVBT2 = 15

    const val SPECTRUM_BINS = 1024
    /** bins of the searches' spectrum ([searchSpectrumRead]) */
    const val SEARCH_BINS = 4096
    /** analog input: normal and reduced (one narrow channel, AnalogRx::kNarrowRate) */
    const val RATE_ANALOG = 1_920_000
    const val RATE_NARROW = 240_000

    external fun open(fd: Int): Int
    /** Opens a HackRF One or rad1o (USB IDs in [HackRf]), receive only. 0 = ok, < 0 = cannot open. */
    external fun openHackRf(fd: Int): Int
    /**
     * Connects to an rtl_tcp server (blocks up to [timeoutMs]: never on the main thread).
     * Returns the tuner type (>= 0), -1 no connection, -2 the address is not an rtl_tcp server,
     * -3 the server is busy (another client is connected).
     */
    external fun openTcp(host: String, port: Int, timeoutMs: Int): Int
    external fun close()
    /** Plays a raw cu8 recording as sample source. 0 = ok, < 0 = cannot open. */
    external fun openFile(path: String, rate: Int, centerHz: Long): Int
    /** Position 0..1 in the played recording, -1 when no recording is playing. */
    external fun playbackProgress(): Float
    /** WAV recording of what is heard; null stops. False = file could not be created. */
    external fun recordAudio(path: String?): Boolean
    /** Raw sample recording (cu8); null stops. */
    external fun recordIq(path: String?): Boolean
    /** [audio bytes, raw bytes, dropped bytes] of the running recordings. */
    external fun recordBytes(): LongArray
    /** Bytes received from the rtl_tcp server so far (0 with the USB stick). */
    external fun netBytes(): Long
    external fun isStreamError(): Boolean
    /** ms since the stick delivered data, -1 when not streaming. */
    external fun msSinceData(): Int
    /** USB port reset of the stick behind [fd] (USBDEVFS_RESET); 0 = done, else -errno. Only with the engine closed. */
    external fun usbReset(fd: Int): Int
    external fun overruns(): Long
    /** Input level since the last call: [clipped share, RMS dBFS, samples] (gain control). */
    external fun takeLevel(): DoubleArray
    /** The stick stopped answering register accesses. */
    external fun isLost(): Boolean
    external fun setLogFile(path: String)
    external fun info(): String
    external fun gains(): IntArray
    external fun setGain(tenthDb: Int)
    external fun setPpm(ppm: Int)
    external fun setBiasTee(on: Boolean)
    external fun setDirectSampling(on: Boolean)
    /** Tuner IF filter: as narrow as the running function needs (false: as wide as the sample rate) */
    external fun setTunerFilter(on: Boolean)
    /** The whole band is needed (scanner, searches): automatic width, in force when this returns */
    external fun setTunerFilterWhole(whole: Boolean)
    /** [state (1 narrowed, 0 automatic, -1 tuner without filter control, -2 rtl_tcp, -3 direct sampling, -4 playback, -5 no stick, -6 last write failed), width Hz] */
    external fun tunerFilter(): IntArray
    external fun setMode(mode: Int)
    external fun setVolume(v: Float)

    external fun analogTune(hz: Long): Long
    external fun analogFollow(hz: Long): Long
    /** Analog mode at 240 kS/s for one narrow channel ([restart]: switch a running stream now). */
    external fun setAnalogNarrow(on: Boolean, restart: Boolean)
    /** NFM tone squelch: [mode] 0 noise, 1 CTCSS ([value] = tone index), 2 DCS ([value] = code, negative = inverted) */
    external fun setToneSquelch(mode: Int, value: Int)
    /** heard signalling: [CTCSS tone index or -1, DCS code (negative = inverted) or 0] */
    external fun toneHeard(): IntArray
    /** Sync words of the digital voice decoders found so far: DMR, dPMR, D-STAR, System Fusion; M17 and NXDN frames that passed their checks (channel scan) */
    external fun voiceSyncs(): Long
    /**
     * How far beside the tuned frequency the carrier was at the last sync of [decoder] (Hz,
     * positive: above; 0 before one): 0 DMR, 1 dPMR, 2 NXDN, 3 D-STAR, 4 System Fusion, 5 M17, 6 P25.
     */
    external fun voiceOffsetHz(decoder: Int): Float
    external fun setHwFrequency(hz: Long)
    external fun centerFrequency(): Long
    external fun sampleRate(): Int

    external fun setDemod(demod: Int, bandwidthHz: Int)
    external fun setSquelch(db: Float)
    /** 0 off, 1 light, 2 medium, 3 strong; NFM/AM/SSB/CW only. */
    external fun setNoiseReduction(level: Int)
    /** Radiosonde decoders (RS41, DFM, M10, M20) on the NFM receiver. */
    external fun setSondeDecoder(on: Boolean)
    /** Morse decoder on the CW demodulator (works in CW mode only). */
    external fun setCwDecoder(on: Boolean)
    /** Text decoded since the last call; prosigns as "<AR>", unknown characters as "*". */
    external fun cwPoll(): String
    /** Speed of the last characters in words per minute, 0 while nothing is decoded. */
    external fun cwWpm(): Int
    /** FreeDV on the USB/LSB audio of the radio: its speech plays while a mode is held. */
    external fun setFreedvDecoder(on: Boolean)
    /** "mode|SNR in dB|text of the station" (mode: 0 1600, 1 700C, 2 700D, 3 700E, 4 RADE V1, 5 RADE V2), empty while none is held. */
    external fun freedvState(): String
    /** VDL2 decoder on the AM channel (25 kHz). */
    external fun setVdl2Decoder(on: Boolean)
    /** DMR / dPMR decoders on the NFM discriminator; their speech replaces the FM audio. */
    external fun setDmrDecoder(on: Boolean)
    external fun setDpmrDecoder(on: Boolean)
    /** NXDN decoder on the NFM discriminator: [baud] 2400 (NXDN48), 4800 (NXDN96), 0 off; its speech replaces the FM audio. */
    external fun setNxdnDecoder(baud: Int)
    /** D-STAR, System Fusion or P25 voice decoder on the NFM discriminator: 0 off, 1 D-STAR, 2 System Fusion (YSF), 3 P25; its speech (mbelib) replaces the FM audio. */
    external fun setSignallingDecoder(which: Int)
    /** M17 decoder on the NFM discriminator; its Codec 2 speech replaces the FM audio. */
    external fun setM17Decoder(on: Boolean)
    /**
     * Events, one per line. DMR: D|H/V/E|slot|cc|src|dst|group  dPMR: P|V/I/E|called|calling
     * D-STAR: S|V/H/E|MY|suffix|UR|RPT1|RPT2|latitude|longitude|text
     * System Fusion: Y|V/H/E|source|destination|downlink|uplink|data type|call mode|DG-ID
     * M17: M|V/H/E|source|destination|type|CAN|encrypted|signed|latitude|longitude|originator|reflector|text
     * P25: A|V/H/E|NAC|caller|talk group or called unit|group|encrypted|emergency|time slot (phase 2; 0: phase 1)
     * P25 phase 2: T|1 not readable, 2 read|WACN|system ID|NAC
     * NXDN: N|V/H/E|RAN|source|destination|group|encrypted|EFR  NXDN control channel: Q|RAN|category|system code|site code
     */
    external fun digitalVoicePoll(): String
    /**
     * Automatic choice of the digital voice mode: [mask] bit = VoiceMode ordinal of a candidate,
     * bit 8 = recognise TETRA, Tetrapol and P25 too, bit 9 = play a channel with analogue FM only
     * as FM; 0 = off (the decoder switches above apply).
     */
    external fun setVoiceAuto(mask: Int)
    /** What it found: [mode ordinal + 1 or 0, system ordinal (VoiceSystem) + 1 or 0, DMO bursts/s, ms since the last DMO burst or -1, 1 analogue FM plays or 0]. */
    external fun voiceAutoPoll(): FloatArray
    /** VDL2 frames: records 0x1E, fields 0x1F: src|srcType|dst|dstType|kind|acars|reg|label|flight|text|level */
    external fun vdl2Poll(): ByteArray
    /** TETRA network display on the complex channel samples (AM 25 kHz). */
    external fun setTetraDecoder(on: Boolean)
    /** TETRA cell and decoder state, fields separated by 0x1F (see jni.cpp tetraPoll). */
    external fun tetraPoll(): ByteArray
    /** Tetrapol network display on the complex channel samples (NFM 12.5 kHz). */
    external fun setTetrapolDecoder(on: Boolean)
    /** Tetrapol cell and decoder state, fields separated by 0x1F (see jni.cpp tetrapolPoll). */
    external fun tetrapolPoll(): ByteArray
    /** P25 network display on the complex channel samples (NFM 12.5 kHz). */
    external fun setP25Decoder(on: Boolean)
    /** P25 site and decoder state, records separated by 0x1E, fields by 0x1F (see jni.cpp p25Poll). */
    external fun p25Poll(): ByteArray
    /** MPT1327 control channel display on the complex channel samples (NFM 12.5 kHz). */
    external fun setMpt1327Decoder(on: Boolean)
    /** MPT1327 decoder state, fields separated by 0x1F (see jni.cpp mpt1327Poll). */
    external fun mpt1327Poll(): ByteArray
    /** HDLC 4800 data recogniser on the complex channel samples (NFM 12.5 kHz). */
    external fun setHdlc4800Decoder(on: Boolean)
    /** HDLC 4800 recogniser counts, fields separated by 0x1F (see jni.cpp hdlc4800Poll). */
    external fun hdlc4800Poll(): ByteArray
    /** Wireless M-Bus recogniser counts (MODE_WMBUS), fields separated by 0x1F (see jni.cpp wmbusPoll). */
    external fun wmbusPoll(): ByteArray
    /** Iridium recogniser counts (MODE_IRIDIUM), fields separated by 0x1F (see jni.cpp iridiumPoll). */
    external fun iridiumPoll(): ByteArray
    /** Television (MODE_TV): FM or AM, FM with de-emphasis; a running receiver starts anew. */
    external fun tvConfig(fm: Boolean, deemphasis: Boolean)
    /** State of the television receiver, ten numbers (see jni.cpp tvStatus and TvStats). */
    external fun tvStatus(): IntArray
    /** The last picture into [px] (720 x 576 ARGB) if newer than [seq]: number * 1000 + height, else 0. */
    external fun tvPicture(px: IntArray, seq: Long): Long
    /** DVB-S/S2 (MODE_DVBS): input rate, symbol rate (0: automatic), the signal's place from the stick's centre, how far around it to look. A running receiver starts anew. */
    external fun dvbsConfig(rate: Int, symbolRate: Int, offsetHz: Int, rangeHz: Int)
    /** State of the DVB-S/S2 receiver, fields separated by 0x1F (dvbs_rx.h, DvbsStats). */
    external fun dvbsPoll(): ByteArray
    /** Some symbols after the carrier recovery: x, y, x, y … */
    external fun dvbsPoints(): FloatArray
    /** DVB-T (MODE_DVBT): input rate, channel width, the channel's middle from the stick's centre, the second stream of a hierarchical signal. A running receiver starts anew. */
    external fun dvbtConfig(rate: Int, widthHz: Int, offsetHz: Int, low: Boolean)
    /** State of the DVB-T receiver, fields separated by 0x1F (dvbt_rx.h, DvbtStats). */
    external fun dvbtPoll(): ByteArray
    /** DVB-T2 (MODE_DVBT2): input rate, channel width, the channel's middle from the stick's centre, the PLP to follow (-1: the first with data). A running receiver starts anew. */
    external fun dvbt2Config(rate: Int, widthHz: Int, offsetHz: Int, plp: Int)
    /** State of the DVB-T2 receiver, fields separated by 0x1F (dvbt2_rx.h, Dvbt2Stats). */
    external fun dvbt2Poll(): ByteArray
    /** State of the transport stream player (ts_player.h, TsInfo), UTF-8. */
    external fun tsPoll(): ByteArray
    /** Programme to play, 0: the first one with a picture. */
    external fun tsSelect(service: Int)
    /**
     * The next H.264 or H.265 access unit into the direct buffer; [info]: stream type, time stamp in
     * 90 kHz, 1 with parameter sets (2: first after a gap), width, height. Its size, 0: none, -size: too large.
     */
    external fun tsVideoUnit(buf: java.nio.ByteBuffer, info: LongArray): Int
    /** System.nanoTime() of the time stamp 0. */
    external fun tsClock(): Long
    /** The MPEG-1/2 picture due now (ARGB), null: no new one; [info]: width, height, pixel aspect w, h. */
    external fun tsPicture(info: IntArray): IntArray?
    /** What the LoRa receiver (MODE_LORA) listens to: "hz,bandwidth,SF;…". */
    external fun loraConfig(settings: String)
    /** LoRa counts and the packets since the last call, records separated by 0x1E, fields by 0x1F (see lora.h). */
    external fun loraPoll(): ByteArray
    /** DECT band occupancy counters (MODE_DECT), see jni.cpp dectPoll and DectRunner.handle. */
    external fun dectPoll(): ByteArray
    /** Sonde frames of all types, one per line: type|serial|frame|lat|lon|alt|vE|vN|vU|sats|battery|hasPos (sats, battery empty = not sent) */
    /**
     * Packet radio on the NFM receiver: 9600 Bd (G3RUH) every frame, 1200 Bd (AFSK) those with FX.25
     * or IL2P; 300 those with FX.25 or IL2P among the bits given to [packetBits]; 0 off.
     */
    external fun setPacketDecoder(baud: Int)
    /** The next bits (0 or 1) of one receiver of HfPacketDecoder, receiver 0 first. */
    external fun packetBits(branch: Int, bits: ByteArray)
    /** AX.25 frames since the last call, one per line, see [Ax25Frame.parseLine]. */
    external fun packetPoll(): String
    /** BPSK telemetry of satellites on the channel samples (AM filter): 1200, 2400, 4800 or 9600 Bd, 0 off. */
    external fun setBpskDecoder(baud: Int)
    /** Frames since the last call, one per line: "F errors hex" (AO-40 FEC) or "A 0 hex" (AX.25). */
    external fun bpskPoll(): String
    /** quality 0..1, offset in the channel in Hz */
    external fun bpskState(): FloatArray
    external fun sondePoll(): String
    /** Frame starts of sondes found so far, all sonde decoders together (frequency search) */
    external fun sondeSyncs(): Long
    /** The same per type: RS41, DFM, M10, M20 (the type decides the channel filter) */
    external fun sondeSyncCounts(): LongArray
    /** Automatic fine tuning for AM, AM-Sync, NFM, CW (follows the carrier within half the filter). */
    external fun setAfc(on: Boolean)
    /** Current AFC correction in Hz (0 when off). */
    external fun afcHz(): Float
    external fun setStereo(on: Boolean)
    external fun setDeemphasis(us: Float)
    external fun signalDb(): Float
    external fun stereoLocked(): Boolean
    /** UKW: [width Hz, stereo share, CNR dB, neighbour 200k dB, neighbour 100k dB, carrier Hz (NaN), counter] */
    external fun wfmStatus(): FloatArray
    /** SNR of the analog channel in dB, every mode; NaN right after tuning or a mode change */
    external fun channelSnr(): Float
    /** Spur filter: on/off, confirmed interference lines, lines removed in the current channel, comb spacing (Hz, 0 = none), forget all */
    external fun setSpurFilter(on: Boolean)
    external fun spurCount(): Int
    external fun spursActive(): Int
    external fun spurCombHz(): Double
    external fun spurReset()
    /** Marks the signal near [hz] (absolute) as interference: [code (0 ok, 1 no signal, 2 too wide, 3 no data, 4 centre, 5 already), hz, width Hz, dB above noise] */
    external fun spurMark(hz: Double, searchHz: Double): DoubleArray
    external fun spurManualAdd(hz: Double, widthHz: Float)
    external fun spurManualRemove(hz: Double)
    /** Active spur lines for the display, five values per line: [hz, width Hz, level dBFS, origin (0 automatic, 1 marked by hand),
     *  filtered (1 removed from the signal now and hidden in the waterfall, 0 listed only)] */
    external fun spurLines(): DoubleArray
    /** Lines marked by hand: [hz, width, hz, width, …] */
    external fun spurManualList(): DoubleArray
    /** Lines of the factory calibration for the notches: [hz, width Hz, level dBFS, …] (empty: none) */
    external fun spurFactorySet(lines: DoubleArray)
    /** Factory table for placing the stick centre: fixed [hz, dB above noise, …], moving [Hz from the centre, …] */
    external fun setFactoryTable(fixed: DoubleArray, tuning: DoubleArray)
    /** Factory calibration in MODE_CAL: start, tune to a centre (false: no stick), window taken, step between centres (Hz) */
    external fun calStart()
    external fun calTune(hz: Long): Boolean
    external fun calWindowDone(): Boolean
    external fun calStep(): Double
    /** [windows, wide windows, unstable, noise floor dBFS, antenna suspect, then per line hz, width, level dBFS, dB above noise, kind (0 fixed, 1 moving), seen, looked] */
    external fun calFinish(): DoubleArray
    /** Scanner squelch: [quality 0..1 or -1, present, modulated, decision counter] */
    external fun scanDetect(): FloatArray
    external fun squelchOpen(): Boolean
    /** AIS frames since the last call: [channel][level dB][len u16 LE][payload]... */
    external fun aisPoll(): ByteArray
    external fun acarsSetChannels(center: Long, freqs: LongArray)
    /** ACARS messages: [freq i64 LE][level i8][parity errors][more][len u16 LE][text]... */
    external fun acarsPoll(): ByteArray
    /** Carrier level above noise per channel (dB). */
    external fun acarsLevels(): FloatArray
    /** RDS state, fields separated by 0x1F (see jni.cpp). */
    external fun rdsInfo(): String

    external fun getSpectrum(out: FloatArray): Boolean
    /** Centre frequency the spectrum of the last [getSpectrum] was taken at (0 = unknown). */
    external fun spectrumCenter(): Long
    /** Latest spectrum without consuming it; returns the frame number. */
    external fun peekSpectrum(out: FloatArray): Int
    /**
     * Starts one dwell of the searches' spectrum ([SEARCH_BINS] bins, every sample, from the first
     * sample after the last retune); returns its id for [searchSpectrumRead]. A retune, a change
     * of the tuner filter or of the sample rate drops it. While the engine receives nothing (no
     * stick, stopped) a dwell never completes: callers must time out.
     */
    external fun searchSpectrumBegin(dwellMs: Int): Int
    /**
     * Mean and maximum power (dB, DC in the middle) of dwell [id]: 1 = copied, 0 = still running,
     * -1 = dropped (retuned or rate changed meanwhile, a newer dwell asked for) or unknown.
     */
    external fun searchSpectrumRead(id: Int, mean: FloatArray, max: FloatArray): Int
    /** 48 kHz demodulated audio (before squelch/mute) for decoders in Kotlin/Java. */
    external fun setAudioTap(on: Boolean)
    /** true: the tap carries the narrow-mode audio before the AGC (amplitude measurements, DCF77). */
    external fun setAudioTapRaw(on: Boolean)
    external fun readAudioTap(out: FloatArray): Int

    /**
     * Slot collector of FT8 and its relatives on the audio tap: starts with an empty slot. [mode] is Ft8Mode.id, for Q65 with
     * submode and slot length (Q65Setup.id); [periodS]: slot of FST4 and FST4W.
     */
    external fun ft8Start(mode: Int, periodS: Int)
    /** Files the audio received since the last call into the time slot of [utcMs] (now). True: a slot is ready for [ft8Decode]. */
    external fun ft8Pump(utcMs: Long): Boolean
    /** Decodes the ready slot, off the pump's thread. "" if none; else the slot start (UTC ms) and one line "snr|dt|freq|text" per message. */
    external fun ft8Decode(): String

    external fun dabTune(hz: Long, scan: Boolean)
    external fun dabPlay(sid: Int): Boolean
    external fun dabStopAudio()
    external fun dabState(): ByteArray
    external fun dabSlide(): ByteArray

    /** Raw cu8 samples into a FIFO (rtl_433, dump1090). null closes it. */
    external fun rawSetFifo(path: String?)
    /** NFM discriminator as 22050 Hz s16 PCM into a FIFO (multimon-ng). null/"" disables. */
    external fun setPcmTap(path: String?)
    /** The same PCM into several FIFOs (one multimon-ng per tone set); empty disables. */
    external fun setPcmTaps(fifos: Array<String>)
    external fun setPagerChannels(hz: LongArray, fifos: Array<String>)
    external fun pagerLevels(): FloatArray
    external fun setAudioMuted(muted: Boolean)
    /** Selcall/DTMF squelch: true keeps the NFM speaker silent (taps and decoders go on), apart from [setAudioMuted]. */
    external fun setCallSquelch(closed: Boolean)
}
