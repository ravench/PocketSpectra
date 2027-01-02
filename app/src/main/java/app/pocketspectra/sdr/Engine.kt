// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.sdr

/**
 * Every call into the native engine, as an interface. The app talks to [Engine], which forwards
 * to [NativeSdr] (JNI); a test sets [Engine.impl] to a fake that records the calls (see
 * RadioFunctionTest), so the state one function leaves for the next can be checked on the JVM.
 * Generated from the external functions of NativeSdr.kt: keep both in step.
 */
interface EngineApi {
    fun open(fd: Int): Int
    fun openHackRf(fd: Int): Int
    fun openTcp(host: String, port: Int, timeoutMs: Int): Int
    fun close()
    fun openFile(path: String, rate: Int, centerHz: Long): Int
    fun playbackProgress(): Float
    fun recordAudio(path: String?): Boolean
    fun recordIq(path: String?): Boolean
    fun recordBytes(): LongArray
    fun netBytes(): Long
    fun isStreamError(): Boolean
    fun msSinceData(): Int
    fun usbReset(fd: Int): Int
    fun overruns(): Long
    fun takeLevel(): DoubleArray
    fun isLost(): Boolean
    fun setLogFile(path: String)
    fun info(): String
    fun gains(): IntArray
    fun setGain(tenthDb: Int)
    fun setPpm(ppm: Int)
    fun setBiasTee(on: Boolean)
    fun setDirectSampling(on: Boolean)
    fun setTunerFilter(on: Boolean)
    fun setTunerFilterWhole(whole: Boolean)
    fun tunerFilter(): IntArray
    fun setMode(mode: Int)
    fun setVolume(v: Float)
    fun analogTune(hz: Long): Long
    /** The tuned station moved to [hz] (Doppler shift): its decoders go on. */
    fun analogFollow(hz: Long): Long
    fun setAnalogNarrow(on: Boolean, restart: Boolean)
    fun setToneSquelch(mode: Int, value: Int)
    fun toneHeard(): IntArray
    fun voiceSyncs(): Long
    fun voiceOffsetHz(decoder: Int): Float
    fun setHwFrequency(hz: Long)
    fun centerFrequency(): Long
    fun sampleRate(): Int
    fun setDemod(demod: Int, bandwidthHz: Int)
    fun setSquelch(db: Float)
    fun setNoiseReduction(level: Int)
    fun setSondeDecoder(on: Boolean)
    fun setCwDecoder(on: Boolean)
    fun cwPoll(): String
    fun setFreedvDecoder(on: Boolean)
    fun freedvState(): String
    fun cwWpm(): Int
    fun setVdl2Decoder(on: Boolean)
    fun setDmrDecoder(on: Boolean)
    fun setDpmrDecoder(on: Boolean)
    fun setNxdnDecoder(baud: Int)
    fun setSignallingDecoder(which: Int)
    fun setM17Decoder(on: Boolean)
    fun digitalVoicePoll(): String
    fun setVoiceAuto(mask: Int)
    fun voiceAutoPoll(): FloatArray
    fun vdl2Poll(): ByteArray
    fun setTetraDecoder(on: Boolean)
    fun tetraPoll(): ByteArray
    fun setTetrapolDecoder(on: Boolean)
    fun tetrapolPoll(): ByteArray
    fun setP25Decoder(on: Boolean)
    fun p25Poll(): ByteArray
    fun setMpt1327Decoder(on: Boolean)
    fun mpt1327Poll(): ByteArray
    fun setHdlc4800Decoder(on: Boolean)
    fun hdlc4800Poll(): ByteArray
    fun wmbusPoll(): ByteArray
    fun iridiumPoll(): ByteArray
    fun tvConfig(fm: Boolean, deemphasis: Boolean)
    fun tvStatus(): IntArray
    fun dvbsConfig(rate: Int, symbolRate: Int, offsetHz: Int, rangeHz: Int)
    fun dvbsPoll(): ByteArray
    fun dvbsPoints(): FloatArray
    fun dvbtConfig(rate: Int, widthHz: Int, offsetHz: Int, low: Boolean)
    fun dvbtPoll(): ByteArray
    fun dvbt2Config(rate: Int, widthHz: Int, offsetHz: Int, plp: Int)
    fun dvbt2Poll(): ByteArray
    fun tsPoll(): ByteArray
    fun tsSelect(service: Int)
    fun tsVideoUnit(buf: java.nio.ByteBuffer, info: LongArray): Int
    fun tsClock(): Long
    fun tsPicture(info: IntArray): IntArray?
    fun tvPicture(px: IntArray, seq: Long): Long
    fun loraPoll(): ByteArray
    fun loraConfig(settings: String)
    fun dectPoll(): ByteArray
    fun setPacketDecoder(baud: Int)
    fun packetBits(branch: Int, bits: ByteArray)
    fun packetPoll(): String
    fun setBpskDecoder(baud: Int)
    fun bpskPoll(): String
    fun bpskState(): FloatArray
    fun sondePoll(): String
    fun sondeSyncs(): Long
    fun sondeSyncCounts(): LongArray
    fun setAfc(on: Boolean)
    fun afcHz(): Float
    fun setStereo(on: Boolean)
    fun setDeemphasis(us: Float)
    fun signalDb(): Float
    fun stereoLocked(): Boolean
    fun wfmStatus(): FloatArray
    fun channelSnr(): Float
    fun setSpurFilter(on: Boolean)
    fun spurCount(): Int
    fun spursActive(): Int
    fun spurCombHz(): Double
    fun spurReset()
    fun spurMark(hz: Double, searchHz: Double): DoubleArray
    fun spurManualAdd(hz: Double, widthHz: Float)
    fun spurManualRemove(hz: Double)
    fun spurManualList(): DoubleArray
    /** Listed lines, five values each: [hz, width Hz, level dBFS, origin (0 automatic, 1 by hand), filtered (0/1)] */
    fun spurLines(): DoubleArray
    fun spurFactorySet(lines: DoubleArray)
    fun setFactoryTable(fixed: DoubleArray, tuning: DoubleArray)
    fun calStart()
    fun calTune(hz: Long): Boolean
    fun calWindowDone(): Boolean
    fun calStep(): Double
    fun calFinish(): DoubleArray
    fun scanDetect(): FloatArray
    fun squelchOpen(): Boolean
    fun aisPoll(): ByteArray
    fun acarsSetChannels(center: Long, freqs: LongArray)
    fun acarsPoll(): ByteArray
    fun acarsLevels(): FloatArray
    fun rdsInfo(): String
    fun getSpectrum(out: FloatArray): Boolean
    fun spectrumCenter(): Long
    fun peekSpectrum(out: FloatArray): Int
    fun searchSpectrumBegin(dwellMs: Int): Int
    fun searchSpectrumRead(id: Int, mean: FloatArray, max: FloatArray): Int
    fun setAudioTap(on: Boolean)
    fun setAudioTapRaw(on: Boolean)
    fun readAudioTap(out: FloatArray): Int
    fun ft8Start(mode: Int, periodS: Int)
    fun ft8Pump(utcMs: Long): Boolean
    fun ft8Decode(): String
    fun dabTune(hz: Long, scan: Boolean)
    fun dabPlay(sid: Int): Boolean
    fun dabStopAudio()
    fun dabState(): ByteArray
    fun dabSlide(): ByteArray
    fun rawSetFifo(path: String?)
    fun setPcmTap(path: String?)
    /** The same NFM discriminator PCM into several FIFOs (tone signalling); empty stops. */
    fun setPcmTaps(fifos: Array<String>)
    /** Pager wideband: decodes these channels (Hz) at once, each into its FIFO; empty stops. */
    fun setPagerChannels(hz: LongArray, fifos: Array<String>)
    /** Carrier level per wideband pager channel (dB; -200 = outside the stick's band). */
    fun pagerLevels(): FloatArray
    fun setAudioMuted(muted: Boolean)
    /** Selcall/DTMF squelch: true keeps the NFM speaker silent until the own call; the taps go on. */
    fun setCallSquelch(closed: Boolean)
}

object Engine : EngineApi {
    /**
     * [setGain] with this value hands the gain to the tuner's AGC; every other value, negative ones
     * too (E4000, FC0012 and FC0013 have steps below 0 dB), is a fixed gain in 0.1 dB.
     */
    const val GAIN_AUTO = -1

    /** The real engine; tests replace it. */
    @Volatile var impl: EngineApi = Native

    /** False on the PC (tests), where the native engine does not exist, unless a fake is set. */
    val loaded: Boolean get() = impl !== Native || NativeSdr.loaded

    override fun open(fd: Int): Int = impl.open(fd)
    override fun openHackRf(fd: Int): Int = impl.openHackRf(fd)
    override fun openTcp(host: String, port: Int, timeoutMs: Int): Int = impl.openTcp(host, port, timeoutMs)
    override fun close() = impl.close()
    override fun openFile(path: String, rate: Int, centerHz: Long): Int = impl.openFile(path, rate, centerHz)
    override fun playbackProgress(): Float = impl.playbackProgress()
    override fun recordAudio(path: String?): Boolean = impl.recordAudio(path)
    override fun recordIq(path: String?): Boolean = impl.recordIq(path)
    override fun recordBytes(): LongArray = impl.recordBytes()
    override fun netBytes(): Long = impl.netBytes()
    override fun isStreamError(): Boolean = impl.isStreamError()
    override fun msSinceData(): Int = impl.msSinceData()
    override fun usbReset(fd: Int): Int = impl.usbReset(fd)
    override fun overruns(): Long = impl.overruns()
    override fun takeLevel(): DoubleArray = impl.takeLevel()
    override fun isLost(): Boolean = impl.isLost()
    override fun setLogFile(path: String) = impl.setLogFile(path)
    override fun info(): String = impl.info()
    override fun gains(): IntArray = impl.gains()
    override fun setGain(tenthDb: Int) = impl.setGain(tenthDb)
    override fun setPpm(ppm: Int) = impl.setPpm(ppm)
    override fun setBiasTee(on: Boolean) = impl.setBiasTee(on)
    override fun setDirectSampling(on: Boolean) = impl.setDirectSampling(on)
    override fun setTunerFilter(on: Boolean) = impl.setTunerFilter(on)
    override fun setTunerFilterWhole(whole: Boolean) = impl.setTunerFilterWhole(whole)
    override fun tunerFilter(): IntArray = impl.tunerFilter()
    override fun setMode(mode: Int) = impl.setMode(mode)
    override fun setVolume(v: Float) = impl.setVolume(v)
    override fun analogTune(hz: Long): Long = impl.analogTune(hz)
    override fun analogFollow(hz: Long): Long = impl.analogFollow(hz)
    override fun setAnalogNarrow(on: Boolean, restart: Boolean) = impl.setAnalogNarrow(on, restart)
    override fun setToneSquelch(mode: Int, value: Int) = impl.setToneSquelch(mode, value)
    override fun toneHeard(): IntArray = impl.toneHeard()
    override fun voiceSyncs(): Long = impl.voiceSyncs()
    override fun voiceOffsetHz(decoder: Int): Float = impl.voiceOffsetHz(decoder)
    override fun setHwFrequency(hz: Long) = impl.setHwFrequency(hz)
    override fun centerFrequency(): Long = impl.centerFrequency()
    override fun sampleRate(): Int = impl.sampleRate()
    override fun setDemod(demod: Int, bandwidthHz: Int) = impl.setDemod(demod, bandwidthHz)
    override fun setSquelch(db: Float) = impl.setSquelch(db)
    override fun setNoiseReduction(level: Int) = impl.setNoiseReduction(level)
    override fun setSondeDecoder(on: Boolean) = impl.setSondeDecoder(on)
    override fun setCwDecoder(on: Boolean) = impl.setCwDecoder(on)
    override fun cwPoll(): String = impl.cwPoll()
    override fun setFreedvDecoder(on: Boolean) = impl.setFreedvDecoder(on)
    override fun freedvState(): String = impl.freedvState()
    override fun cwWpm(): Int = impl.cwWpm()
    override fun setVdl2Decoder(on: Boolean) = impl.setVdl2Decoder(on)
    override fun setDmrDecoder(on: Boolean) = impl.setDmrDecoder(on)
    override fun setDpmrDecoder(on: Boolean) = impl.setDpmrDecoder(on)
    override fun setNxdnDecoder(baud: Int) = impl.setNxdnDecoder(baud)
    override fun setSignallingDecoder(which: Int) = impl.setSignallingDecoder(which)
    override fun setM17Decoder(on: Boolean) = impl.setM17Decoder(on)
    override fun digitalVoicePoll(): String = impl.digitalVoicePoll()
    override fun setVoiceAuto(mask: Int) = impl.setVoiceAuto(mask)
    override fun voiceAutoPoll(): FloatArray = impl.voiceAutoPoll()
    override fun vdl2Poll(): ByteArray = impl.vdl2Poll()
    override fun setTetraDecoder(on: Boolean) = impl.setTetraDecoder(on)
    override fun tetraPoll(): ByteArray = impl.tetraPoll()
    override fun setTetrapolDecoder(on: Boolean) = impl.setTetrapolDecoder(on)
    override fun tetrapolPoll(): ByteArray = impl.tetrapolPoll()
    override fun setP25Decoder(on: Boolean) = impl.setP25Decoder(on)
    override fun p25Poll(): ByteArray = impl.p25Poll()
    override fun setMpt1327Decoder(on: Boolean) = impl.setMpt1327Decoder(on)
    override fun mpt1327Poll(): ByteArray = impl.mpt1327Poll()
    override fun setHdlc4800Decoder(on: Boolean) = impl.setHdlc4800Decoder(on)
    override fun hdlc4800Poll(): ByteArray = impl.hdlc4800Poll()
    override fun wmbusPoll(): ByteArray = impl.wmbusPoll()
    override fun iridiumPoll(): ByteArray = impl.iridiumPoll()
    override fun tvConfig(fm: Boolean, deemphasis: Boolean) = impl.tvConfig(fm, deemphasis)
    override fun tvStatus(): IntArray = impl.tvStatus()
    override fun dvbsConfig(rate: Int, symbolRate: Int, offsetHz: Int, rangeHz: Int) = impl.dvbsConfig(rate, symbolRate, offsetHz, rangeHz)
    override fun dvbsPoll(): ByteArray = impl.dvbsPoll()
    override fun dvbsPoints(): FloatArray = impl.dvbsPoints()
    override fun dvbtConfig(rate: Int, widthHz: Int, offsetHz: Int, low: Boolean) = impl.dvbtConfig(rate, widthHz, offsetHz, low)
    override fun dvbtPoll(): ByteArray = impl.dvbtPoll()
    override fun dvbt2Config(rate: Int, widthHz: Int, offsetHz: Int, plp: Int) = impl.dvbt2Config(rate, widthHz, offsetHz, plp)
    override fun dvbt2Poll(): ByteArray = impl.dvbt2Poll()
    override fun tsPoll(): ByteArray = impl.tsPoll()
    override fun tsSelect(service: Int) = impl.tsSelect(service)
    override fun tsVideoUnit(buf: java.nio.ByteBuffer, info: LongArray): Int = impl.tsVideoUnit(buf, info)
    override fun tsClock(): Long = impl.tsClock()
    override fun tsPicture(info: IntArray): IntArray? = impl.tsPicture(info)
    override fun tvPicture(px: IntArray, seq: Long): Long = impl.tvPicture(px, seq)
    override fun loraPoll(): ByteArray = impl.loraPoll()
    override fun loraConfig(settings: String) = impl.loraConfig(settings)
    override fun dectPoll(): ByteArray = impl.dectPoll()
    override fun setPacketDecoder(baud: Int) = impl.setPacketDecoder(baud)
    override fun packetBits(branch: Int, bits: ByteArray) = impl.packetBits(branch, bits)
    override fun packetPoll(): String = impl.packetPoll()
    override fun setBpskDecoder(baud: Int) = impl.setBpskDecoder(baud)
    override fun bpskPoll(): String = impl.bpskPoll()
    override fun bpskState(): FloatArray = impl.bpskState()
    override fun sondePoll(): String = impl.sondePoll()
    override fun sondeSyncs(): Long = impl.sondeSyncs()
    override fun sondeSyncCounts(): LongArray = impl.sondeSyncCounts()
    override fun setAfc(on: Boolean) = impl.setAfc(on)
    override fun afcHz(): Float = impl.afcHz()
    override fun setStereo(on: Boolean) = impl.setStereo(on)
    override fun setDeemphasis(us: Float) = impl.setDeemphasis(us)
    override fun signalDb(): Float = impl.signalDb()
    override fun stereoLocked(): Boolean = impl.stereoLocked()
    override fun wfmStatus(): FloatArray = impl.wfmStatus()
    override fun channelSnr(): Float = impl.channelSnr()
    override fun setSpurFilter(on: Boolean) = impl.setSpurFilter(on)
    override fun spurCount(): Int = impl.spurCount()
    override fun spursActive(): Int = impl.spursActive()
    override fun spurCombHz(): Double = impl.spurCombHz()
    override fun spurReset() = impl.spurReset()
    override fun spurMark(hz: Double, searchHz: Double): DoubleArray = impl.spurMark(hz, searchHz)
    override fun spurManualAdd(hz: Double, widthHz: Float) = impl.spurManualAdd(hz, widthHz)
    override fun spurManualRemove(hz: Double) = impl.spurManualRemove(hz)
    override fun spurManualList(): DoubleArray = impl.spurManualList()
    override fun spurLines(): DoubleArray = impl.spurLines()
    override fun spurFactorySet(lines: DoubleArray) = impl.spurFactorySet(lines)
    override fun setFactoryTable(fixed: DoubleArray, tuning: DoubleArray) = impl.setFactoryTable(fixed, tuning)
    override fun calStart() = impl.calStart()
    override fun calTune(hz: Long): Boolean = impl.calTune(hz)
    override fun calWindowDone(): Boolean = impl.calWindowDone()
    override fun calStep(): Double = impl.calStep()
    override fun calFinish(): DoubleArray = impl.calFinish()
    override fun scanDetect(): FloatArray = impl.scanDetect()
    override fun squelchOpen(): Boolean = impl.squelchOpen()
    override fun aisPoll(): ByteArray = impl.aisPoll()
    override fun acarsSetChannels(center: Long, freqs: LongArray) = impl.acarsSetChannels(center, freqs)
    override fun acarsPoll(): ByteArray = impl.acarsPoll()
    override fun acarsLevels(): FloatArray = impl.acarsLevels()
    override fun rdsInfo(): String = impl.rdsInfo()
    override fun getSpectrum(out: FloatArray): Boolean = impl.getSpectrum(out)
    override fun spectrumCenter(): Long = impl.spectrumCenter()
    override fun peekSpectrum(out: FloatArray): Int = impl.peekSpectrum(out)
    override fun searchSpectrumBegin(dwellMs: Int): Int = impl.searchSpectrumBegin(dwellMs)
    override fun searchSpectrumRead(id: Int, mean: FloatArray, max: FloatArray): Int = impl.searchSpectrumRead(id, mean, max)
    override fun setAudioTap(on: Boolean) = impl.setAudioTap(on)
    override fun setAudioTapRaw(on: Boolean) = impl.setAudioTapRaw(on)
    override fun readAudioTap(out: FloatArray): Int = impl.readAudioTap(out)
    override fun ft8Start(mode: Int, periodS: Int) = impl.ft8Start(mode, periodS)
    override fun ft8Pump(utcMs: Long): Boolean = impl.ft8Pump(utcMs)
    override fun ft8Decode(): String = impl.ft8Decode()
    override fun dabTune(hz: Long, scan: Boolean) = impl.dabTune(hz, scan)
    override fun dabPlay(sid: Int): Boolean = impl.dabPlay(sid)
    override fun dabStopAudio() = impl.dabStopAudio()
    override fun dabState(): ByteArray = impl.dabState()
    override fun dabSlide(): ByteArray = impl.dabSlide()
    override fun rawSetFifo(path: String?) = impl.rawSetFifo(path)
    override fun setPcmTap(path: String?) = impl.setPcmTap(path)
    override fun setPcmTaps(fifos: Array<String>) = impl.setPcmTaps(fifos)
    override fun setPagerChannels(hz: LongArray, fifos: Array<String>) = impl.setPagerChannels(hz, fifos)
    override fun pagerLevels(): FloatArray = impl.pagerLevels()
    override fun setAudioMuted(muted: Boolean) = impl.setAudioMuted(muted)
    override fun setCallSquelch(closed: Boolean) = impl.setCallSquelch(closed)

    private object Native : EngineApi {
        override fun open(fd: Int): Int = NativeSdr.open(fd)
        override fun openHackRf(fd: Int): Int = NativeSdr.openHackRf(fd)
        override fun openTcp(host: String, port: Int, timeoutMs: Int): Int = NativeSdr.openTcp(host, port, timeoutMs)
        override fun close() = NativeSdr.close()
        override fun openFile(path: String, rate: Int, centerHz: Long): Int = NativeSdr.openFile(path, rate, centerHz)
        override fun playbackProgress(): Float = NativeSdr.playbackProgress()
        override fun recordAudio(path: String?): Boolean = NativeSdr.recordAudio(path)
        override fun recordIq(path: String?): Boolean = NativeSdr.recordIq(path)
        override fun recordBytes(): LongArray = NativeSdr.recordBytes()
        override fun netBytes(): Long = NativeSdr.netBytes()
        override fun isStreamError(): Boolean = NativeSdr.isStreamError()
        override fun msSinceData(): Int = NativeSdr.msSinceData()
        override fun usbReset(fd: Int): Int = NativeSdr.usbReset(fd)
        override fun overruns(): Long = NativeSdr.overruns()
        override fun takeLevel(): DoubleArray = NativeSdr.takeLevel()
        override fun isLost(): Boolean = NativeSdr.isLost()
        override fun setLogFile(path: String) = NativeSdr.setLogFile(path)
        override fun info(): String = NativeSdr.info()
        override fun gains(): IntArray = NativeSdr.gains()
        override fun setGain(tenthDb: Int) = NativeSdr.setGain(tenthDb)
        override fun setPpm(ppm: Int) = NativeSdr.setPpm(ppm)
        override fun setBiasTee(on: Boolean) = NativeSdr.setBiasTee(on)
        override fun setDirectSampling(on: Boolean) = NativeSdr.setDirectSampling(on)
        override fun setTunerFilter(on: Boolean) = NativeSdr.setTunerFilter(on)
        override fun setTunerFilterWhole(whole: Boolean) = NativeSdr.setTunerFilterWhole(whole)
        override fun tunerFilter(): IntArray = NativeSdr.tunerFilter()
        override fun setMode(mode: Int) = NativeSdr.setMode(mode)
        override fun setVolume(v: Float) = NativeSdr.setVolume(v)
        override fun analogTune(hz: Long): Long = NativeSdr.analogTune(hz)
        override fun analogFollow(hz: Long): Long = NativeSdr.analogFollow(hz)
        override fun setAnalogNarrow(on: Boolean, restart: Boolean) = NativeSdr.setAnalogNarrow(on, restart)
        override fun setToneSquelch(mode: Int, value: Int) = NativeSdr.setToneSquelch(mode, value)
        override fun toneHeard(): IntArray = NativeSdr.toneHeard()
        override fun voiceSyncs(): Long = NativeSdr.voiceSyncs()
        override fun voiceOffsetHz(decoder: Int): Float = NativeSdr.voiceOffsetHz(decoder)
        override fun setHwFrequency(hz: Long) = NativeSdr.setHwFrequency(hz)
        override fun centerFrequency(): Long = NativeSdr.centerFrequency()
        override fun sampleRate(): Int = NativeSdr.sampleRate()
        override fun setDemod(demod: Int, bandwidthHz: Int) = NativeSdr.setDemod(demod, bandwidthHz)
        override fun setSquelch(db: Float) = NativeSdr.setSquelch(db)
        override fun setNoiseReduction(level: Int) = NativeSdr.setNoiseReduction(level)
        override fun setSondeDecoder(on: Boolean) = NativeSdr.setSondeDecoder(on)
        override fun setCwDecoder(on: Boolean) = NativeSdr.setCwDecoder(on)
        override fun cwPoll(): String = NativeSdr.cwPoll()
        override fun setFreedvDecoder(on: Boolean) = NativeSdr.setFreedvDecoder(on)
        override fun freedvState(): String = NativeSdr.freedvState()
        override fun cwWpm(): Int = NativeSdr.cwWpm()
        override fun setVdl2Decoder(on: Boolean) = NativeSdr.setVdl2Decoder(on)
        override fun setDmrDecoder(on: Boolean) = NativeSdr.setDmrDecoder(on)
        override fun setDpmrDecoder(on: Boolean) = NativeSdr.setDpmrDecoder(on)
        override fun setNxdnDecoder(baud: Int) = NativeSdr.setNxdnDecoder(baud)
        override fun setSignallingDecoder(which: Int) = NativeSdr.setSignallingDecoder(which)
        override fun setM17Decoder(on: Boolean) = NativeSdr.setM17Decoder(on)
        override fun digitalVoicePoll(): String = NativeSdr.digitalVoicePoll()
        override fun setVoiceAuto(mask: Int) = NativeSdr.setVoiceAuto(mask)
        override fun voiceAutoPoll(): FloatArray = NativeSdr.voiceAutoPoll()
        override fun vdl2Poll(): ByteArray = NativeSdr.vdl2Poll()
        override fun setTetraDecoder(on: Boolean) = NativeSdr.setTetraDecoder(on)
        override fun tetraPoll(): ByteArray = NativeSdr.tetraPoll()
        override fun setTetrapolDecoder(on: Boolean) = NativeSdr.setTetrapolDecoder(on)
        override fun tetrapolPoll(): ByteArray = NativeSdr.tetrapolPoll()
        override fun setP25Decoder(on: Boolean) = NativeSdr.setP25Decoder(on)
        override fun p25Poll(): ByteArray = NativeSdr.p25Poll()
        override fun setMpt1327Decoder(on: Boolean) = NativeSdr.setMpt1327Decoder(on)
        override fun mpt1327Poll(): ByteArray = NativeSdr.mpt1327Poll()
        override fun setHdlc4800Decoder(on: Boolean) = NativeSdr.setHdlc4800Decoder(on)
        override fun hdlc4800Poll(): ByteArray = NativeSdr.hdlc4800Poll()
        override fun wmbusPoll(): ByteArray = NativeSdr.wmbusPoll()
        override fun iridiumPoll(): ByteArray = NativeSdr.iridiumPoll()
        override fun tvConfig(fm: Boolean, deemphasis: Boolean) = NativeSdr.tvConfig(fm, deemphasis)
        override fun tvStatus(): IntArray = NativeSdr.tvStatus()
        override fun dvbsConfig(rate: Int, symbolRate: Int, offsetHz: Int, rangeHz: Int) = NativeSdr.dvbsConfig(rate, symbolRate, offsetHz, rangeHz)
        override fun dvbsPoll(): ByteArray = NativeSdr.dvbsPoll()
        override fun dvbsPoints(): FloatArray = NativeSdr.dvbsPoints()
        override fun dvbtConfig(rate: Int, widthHz: Int, offsetHz: Int, low: Boolean) = NativeSdr.dvbtConfig(rate, widthHz, offsetHz, low)
        override fun dvbtPoll(): ByteArray = NativeSdr.dvbtPoll()
        override fun dvbt2Config(rate: Int, widthHz: Int, offsetHz: Int, plp: Int) = NativeSdr.dvbt2Config(rate, widthHz, offsetHz, plp)
        override fun dvbt2Poll(): ByteArray = NativeSdr.dvbt2Poll()
        override fun tsPoll(): ByteArray = NativeSdr.tsPoll()
        override fun tsSelect(service: Int) = NativeSdr.tsSelect(service)
        override fun tsVideoUnit(buf: java.nio.ByteBuffer, info: LongArray): Int = NativeSdr.tsVideoUnit(buf, info)
        override fun tsClock(): Long = NativeSdr.tsClock()
        override fun tsPicture(info: IntArray): IntArray? = NativeSdr.tsPicture(info)
        override fun tvPicture(px: IntArray, seq: Long): Long = NativeSdr.tvPicture(px, seq)
        override fun loraPoll(): ByteArray = NativeSdr.loraPoll()
        override fun loraConfig(settings: String) = NativeSdr.loraConfig(settings)
        override fun dectPoll(): ByteArray = NativeSdr.dectPoll()
        override fun setPacketDecoder(baud: Int) = NativeSdr.setPacketDecoder(baud)
        override fun packetBits(branch: Int, bits: ByteArray) = NativeSdr.packetBits(branch, bits)
        override fun packetPoll(): String = NativeSdr.packetPoll()
        override fun setBpskDecoder(baud: Int) = NativeSdr.setBpskDecoder(baud)
        override fun bpskPoll(): String = NativeSdr.bpskPoll()
        override fun bpskState(): FloatArray = NativeSdr.bpskState()
        override fun sondePoll(): String = NativeSdr.sondePoll()
        override fun sondeSyncs(): Long = NativeSdr.sondeSyncs()
        override fun sondeSyncCounts(): LongArray = NativeSdr.sondeSyncCounts()
        override fun setAfc(on: Boolean) = NativeSdr.setAfc(on)
        override fun afcHz(): Float = NativeSdr.afcHz()
        override fun setStereo(on: Boolean) = NativeSdr.setStereo(on)
        override fun setDeemphasis(us: Float) = NativeSdr.setDeemphasis(us)
        override fun signalDb(): Float = NativeSdr.signalDb()
        override fun stereoLocked(): Boolean = NativeSdr.stereoLocked()
        override fun wfmStatus(): FloatArray = NativeSdr.wfmStatus()
        override fun channelSnr(): Float = NativeSdr.channelSnr()
        override fun setSpurFilter(on: Boolean) = NativeSdr.setSpurFilter(on)
        override fun spurCount(): Int = NativeSdr.spurCount()
        override fun spursActive(): Int = NativeSdr.spursActive()
        override fun spurCombHz(): Double = NativeSdr.spurCombHz()
        override fun spurReset() = NativeSdr.spurReset()
        override fun spurMark(hz: Double, searchHz: Double): DoubleArray = NativeSdr.spurMark(hz, searchHz)
        override fun spurManualAdd(hz: Double, widthHz: Float) = NativeSdr.spurManualAdd(hz, widthHz)
        override fun spurManualRemove(hz: Double) = NativeSdr.spurManualRemove(hz)
        override fun spurManualList(): DoubleArray = NativeSdr.spurManualList()
        override fun spurLines(): DoubleArray = NativeSdr.spurLines()
        override fun spurFactorySet(lines: DoubleArray) = NativeSdr.spurFactorySet(lines)
        override fun setFactoryTable(fixed: DoubleArray, tuning: DoubleArray) = NativeSdr.setFactoryTable(fixed, tuning)
        override fun calStart() = NativeSdr.calStart()
        override fun calTune(hz: Long): Boolean = NativeSdr.calTune(hz)
        override fun calWindowDone(): Boolean = NativeSdr.calWindowDone()
        override fun calStep(): Double = NativeSdr.calStep()
        override fun calFinish(): DoubleArray = NativeSdr.calFinish()
        override fun scanDetect(): FloatArray = NativeSdr.scanDetect()
        override fun squelchOpen(): Boolean = NativeSdr.squelchOpen()
        override fun aisPoll(): ByteArray = NativeSdr.aisPoll()
        override fun acarsSetChannels(center: Long, freqs: LongArray) = NativeSdr.acarsSetChannels(center, freqs)
        override fun acarsPoll(): ByteArray = NativeSdr.acarsPoll()
        override fun acarsLevels(): FloatArray = NativeSdr.acarsLevels()
        override fun rdsInfo(): String = NativeSdr.rdsInfo()
        override fun getSpectrum(out: FloatArray): Boolean = NativeSdr.getSpectrum(out)
        override fun spectrumCenter(): Long = NativeSdr.spectrumCenter()
        override fun peekSpectrum(out: FloatArray): Int = NativeSdr.peekSpectrum(out)
        override fun searchSpectrumBegin(dwellMs: Int): Int = NativeSdr.searchSpectrumBegin(dwellMs)
        override fun searchSpectrumRead(id: Int, mean: FloatArray, max: FloatArray): Int = NativeSdr.searchSpectrumRead(id, mean, max)
        override fun setAudioTap(on: Boolean) = NativeSdr.setAudioTap(on)
        override fun setAudioTapRaw(on: Boolean) = NativeSdr.setAudioTapRaw(on)
        override fun readAudioTap(out: FloatArray): Int = NativeSdr.readAudioTap(out)
        override fun ft8Start(mode: Int, periodS: Int) = NativeSdr.ft8Start(mode, periodS)
        override fun ft8Pump(utcMs: Long): Boolean = NativeSdr.ft8Pump(utcMs)
        override fun ft8Decode(): String = NativeSdr.ft8Decode()
        override fun dabTune(hz: Long, scan: Boolean) = NativeSdr.dabTune(hz, scan)
        override fun dabPlay(sid: Int): Boolean = NativeSdr.dabPlay(sid)
        override fun dabStopAudio() = NativeSdr.dabStopAudio()
        override fun dabState(): ByteArray = NativeSdr.dabState()
        override fun dabSlide(): ByteArray = NativeSdr.dabSlide()
        override fun rawSetFifo(path: String?) = NativeSdr.rawSetFifo(path)
        override fun setPcmTap(path: String?) = NativeSdr.setPcmTap(path)
        override fun setPcmTaps(fifos: Array<String>) = NativeSdr.setPcmTaps(fifos)
        override fun setPagerChannels(hz: LongArray, fifos: Array<String>) = NativeSdr.setPagerChannels(hz, fifos)
        override fun pagerLevels(): FloatArray = NativeSdr.pagerLevels()
        override fun setAudioMuted(muted: Boolean) = NativeSdr.setAudioMuted(muted)
        override fun setCallSquelch(closed: Boolean) = NativeSdr.setCallSquelch(closed)
    }
}
