// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include "audio_out.h"
#include "cw.h"
#include "dsp.h"
#include "fifo_writer.h"
#include "noise_reduction.h"
#include "rs41.h"
#include "dfm.h"
#include "m10.h"
#include "m20.h"
#include "vdl2.h"
#include "pager_multi.h"
#include "dmr.h"
#include "dpmr.h"
#include "nxdn.h"
#include <functional>
#include <memory>
#include "rds.h"
#include "voice_out.h"
#include "tone_squelch.h"
#include "wfm_monitor.h"
#include "signal_detector.h"
#include "spur_filter.h"
#include <string>
#include <cstdint>
#include <mutex>

// Demodulation modes; the numbers match Demod in Kotlin (sdr/Radio.kt) and are passed through JNI.
enum class Demod : int { WFM = 0, NFM = 1, AM = 2, USB = 3, LSB = 4, CW = 5, SAM = 6, DSB = 7 };

// Analog receiver: input 1.92 MS/s from the stick, output 48 kHz stereo audio.
// Signal path: NCO shifts the wanted station to 0 Hz -> decimate to 192 kHz (mid rate).
//   WFM: FM discriminator -> MPX (mono, 19 kHz pilot PLL for stereo, RDS at 57 kHz) -> 48 kHz.
//   Narrow modes: further decimation to 48 kHz -> channel filter -> NFM / AM / SAM / SSB / CW / DSB.
// All setters may be called from the UI thread; the DSP state is rebuilt under mtx_.
// Peak FM deviation (Hz) to scale the NFM audio for at a frequency: CB radio (channels 1-80,
// 26.565-27.405 MHz) uses +-2 kHz (ETSI EN 300 433), heard on the 5 kHz scale about 8 dB quieter
// than other FM; everything else keeps 5 kHz.
inline float nfmDeviationAt(int64_t hz) { return hz >= 26'560'000 && hz <= 27'410'000 ? 2000.f : 5000.f; }

class AnalogRx : public SampleSink {
public:
    static constexpr int kInputRate = 1920000;
    // reduced input for one narrow channel (digital voice): 1/8 of the USB data and computing
    static constexpr int kNarrowRate = 240000;
    static constexpr int kMidRate = 192000;
    static constexpr int kAudioRate = 48000;
    // CW: the BFO turns the carrier on the tuned frequency into this tone
    static constexpr float kCwPitch = 700.f;

    explicit AnalogRx(AudioOut& audio);
    void onSamples(const uint8_t* cu8, size_t nBytes) override;

    void setOffset(double hz);           // tuned frequency minus stick centre frequency
    // The same station a little further on (Doppler shift of a satellite): only the NCO moves; the
    // fine tuning, the Morse decoder's tone and speed and all the rest go on, unlike in setOffset().
    void followOffset(double hz);
    // Half the width (Hz) around the tuned frequency that the demodulator and its decoders use,
    // including how far the AFC may pull (the tuner filter must let it through). Any thread.
    //   WFM: the multiplex up to RDS and the outer FM sidebands (+-100 kHz), no AFC
    //   USB/LSB: 100 Hz + filter width on one side; DSB: half the filter
    //   AM, AM-Sync, NFM: half the filter plus the AFC's limit (half the filter again)
    //   CW: half the filter plus 500 Hz AFC
    //   sondes (NFM with the sonde decoders): the wide AFC looks at the +-24 kHz before the filter
    int usedHalfWidth() const {
        const int bw = std::max(bwPub_.load(), 500);
        switch ((Demod)demodPub_.load()) {
            case Demod::WFM: return 100000;
            case Demod::USB: case Demod::LSB: return bw + 100;
            case Demod::DSB: return bw / 2;
            case Demod::CW: return bw / 2 + 500;
            case Demod::NFM: return sondeOn_.load() ? std::max(bw, kAudioRate / 2 + bw / 2) : bw;
            default: return bw;
        }
    }
    // Half width of the tuner filter around the stick centre (0 = as wide as the band), for the
    // noise floor of the SNR measurement. Any thread.
    void setTunerPassband(int halfHz) { passHalf_.store(halfHz); }
    // kInputRate (all modes) or kNarrowRate (narrow modes only); the engine restarts the stream
    void setInputRate(int rate);
    int inputRate() const { return inRate_; }
    // For WFM a bandwidth of 0 means automatic (WfmMonitor picks 200/150/110/80 kHz).
    void setDemod(Demod d, int bandwidthHz);
    void setSquelch(float db) { squelchDb_.store(db); }
    // Peak deviation (Hz) the NFM speaker audio is scaled for: 5 kHz everywhere, 2 kHz for CB FM
    // (nfmDeviationAt). Only the speaker: the taps and decoders keep the 5 kHz scale.
    void setNfmDeviation(float hz) { nfmAudioGain_.store(5000.f / std::max(hz, 500.f)); }
    void setStereo(bool on) { stereoEnabled_.store(on); }
    // Stereo blend by noise and neighbours (on by default; off only for tests/comparisons)
    void setStereoBlend(bool on) { blendOn_.store(on); }
    void setDeemphasis(float tauUs);
    // Data tap for digital decoders (multimon-ng): raw FM discriminator output,
    // 22050 Hz signed 16 bit mono into a FIFO. Empty path disables it.
    void setPcmTap(const std::string& path) { setPcmTaps(path.empty() ? std::vector<std::string>{} : std::vector<std::string>{path}); }
    // The same samples into several FIFOs, one per decoder process (tone signalling runs one
    // multimon-ng per tone set: in one process the lines of two sets would mix). Empty disables.
    void setPcmTaps(const std::vector<std::string>& paths);
    // Pager wideband: further NFM channels from the raw input (pager_multi.h), each to its own
    // FIFO. The engine tells the stick centre (setStickCenter) so they find their offsets.
    MultiNfm multi;
    void setStickCenter(int64_t hz) { stickCenter_.store(hz); }
    void setAudioMuted(bool m) { audioMuted_.store(m); }
    // Selcall/DTMF squelch (the app decides with multimon-ng): closed keeps the NFM speaker silent
    // until the own call was heard. Its own flag, so the scanner's muting does not undo it; the PCM
    // taps are read before it, the decoders go on hearing the channel.
    void setCallSquelch(bool closed) { callClosed_.store(closed); }
    // Noise reduction for NFM/AM/SSB/CW: 0 off, 1 light, 2 medium, 3 strong (not for WFM).
    void setNoiseReduction(int level) { nrLevel_.store(level); }
    // Automatic fine tuning (AFC) for AM, AM-Sync, NFM and CW: pulls the carrier into the centre
    // of the channel, at most half the filter width. Reset by every setOffset() (new station).
    // With the sonde decoders on it follows the frames of an FSK sonde only (see afcUpdate).
    void setAfc(bool on) { afcOn_.store(on); }
    float afcHz() const { return afcHz_.load(); }
    // The decoder switches below reset the decoder under mtx_: onSamples() feeds them under the
    // same lock, so a reset never meets a feed() half way.
    // Radiosonde decoders on the NFM discriminator: Vaisala RS41, Graw DFM, Meteomodem M10 and
    // M20 run side by side (the type on a frequency is not known beforehand); frames of all of
    // them are taken with sondePoll().
    void setSondeDecoder(bool on) {
        std::lock_guard<std::mutex> l(mtx_);
        if (on && !sondeOn_.load()) { sonde.reset(); dfm.reset(); m10.reset(); m20.reset(); }
        sondeOn_.store(on);
    }
    Rs41Decoder sonde;
    DfmDecoder dfm;
    M10Decoder m10;
    M20Decoder m20;
    static constexpr int kSondeTypes = 4;
    // Frame starts found so far per decoder, in the order RS41, DFM, M10, M20: the frequency
    // search asks "is a sonde on this channel?", and the type decides the channel filter.
    void sondeSyncs(long out[kSondeTypes]) const { out[0] = sonde.syncs(); out[1] = dfm.syncs(); out[2] = m10.syncs(); out[3] = m20.syncs(); }
    // all types together
    long sondeSyncs() const { return sonde.syncs() + dfm.syncs() + m10.syncs() + m20.syncs(); }
    // frames of all decoders since the last call
    std::vector<SondeFrame> sondePoll() {
        std::vector<SondeFrame> r = sonde.poll();
        for (auto& f : dfm.poll()) r.push_back(f);
        for (auto& f : m10.poll()) r.push_back(f);
        for (auto& f : m20.poll()) r.push_back(f);
        return r;
    }
    // VDL2 decoder on the complex channel samples (use with an AM 25 kHz channel filter).
    void setVdl2Decoder(bool on) { std::lock_guard<std::mutex> l(mtx_); if (on && !vdl2On_.load()) vdl2.reset(); vdl2On_.store(on); }
    Vdl2Decoder vdl2;
    // Decoders kept outside this class (TETRA in jni.cpp) get the complex channel samples here: 48 kHz,
    // after the channel filter, unsquelched. Called from onSamples() under mtx_.
    void setIqSink(std::function<void(const std::complex<float>*, size_t)> f) { std::lock_guard<std::mutex> l(mtx_); iqSink_ = std::move(f); }
    // The same samples for a digital voice decoder (TETRA speech, 25 kHz channel filter): while it is
    // set the output plays what voicePcm() is given, as with setSignallingSink().
    void setVoiceIqSink(std::function<void(const std::complex<float>*, size_t)> f) { std::lock_guard<std::mutex> l(mtx_); voiceIqSink_ = std::move(f); }
    // Decoded digital speech (160 samples at 8 kHz) of time slot [slot] for the output; the
    // slot that talks first is played until it has been quiet for 0.5 s.
    void voicePcm(int slot, const float* pcm8k);
    void voicePcm16(const float* pcm16k) { voiceOut_.pushWide(pcm16k); }  // 320 samples, from setSsbVoice()'s f
    long voiceUnderruns() const { return voiceOut_.underruns(); }
    // DMR decoder on the NFM discriminator; voice frames go to dmr's voice sink.
    void setDmrDecoder(bool on) { std::lock_guard<std::mutex> l(mtx_); if (on && !dmrOn_.load()) dmr.reset(); dmrOn_.store(on); }
    DmrDecoder dmr;
    // Discriminator samples of the NFM receiver (48 kHz, unsquelched, not DC-blocked) for a
    // decoder kept outside this class (9600 Bd packet radio); called from onSamples() under mtx_.
    void setDiscriminatorSink(std::function<void(const float*, size_t)> f) { std::lock_guard<std::mutex> l(mtx_); discSink_ = std::move(f); }
    // dPMR decoder (PMR446 digital), same voice path as DMR
    void setDpmrDecoder(bool on) { std::lock_guard<std::mutex> l(mtx_); if (on && !dpmrOn_.load()) dpmr.reset(); dpmrOn_.store(on); }
    DpmrDecoder dpmr;
    // NXDN decoder, same voice path as DMR: baud 2400 (NXDN48), 4800 (NXDN96), 0 = off
    void setNxdnDecoder(int baud) {
        std::lock_guard<std::mutex> l(mtx_);
        if (baud > 0 && (!nxdnOn_.load() || nxdn.rate() != baud)) nxdn.setRate(baud);
        nxdnOn_.store(baud > 0);
    }
    NxdnDecoder nxdn;
    // the second NXDN decoder of the automatic voice choice: NXDN96 beside nxdn at NXDN48
    NxdnDecoder nxdnHi;
    // The automatic choice of the digital voice mode (voice_auto.h, kept in jni.cpp) gets every NFM
    // block here instead of the decoder switches above: the channel samples before and after the
    // channel filter, the discriminator (as the decoders get it), the filter width and whether a
    // carrier is there (squelch open, the signal detector sees one). plays(kind) says whether the
    // speech of DMR (0), dPMR (1), NXDN48 (2, nxdn) or NXDN96 (3, nxdnHi) may be played: only the
    // mode that won speaks. fm() true: the channel carries analogue FM only, and the NFM audio plays
    // as without a decoder. All are called under mtx_; null sink = off.
    using VoiceBlockSink = std::function<void(const cf* pre, const cf* chan, const float* disc, size_t n, int chanHz, bool carrier)>;
    void setVoiceAuto(VoiceBlockSink sink, std::function<bool(int)> plays, std::function<bool()> fm = nullptr) {
        std::lock_guard<std::mutex> l(mtx_);
        autoSink_ = std::move(sink);
        autoPlays_ = std::move(plays);
        autoFm_ = std::move(fm);
    }
    // Morse decoder on the CW audio before the AGC; text is taken with cw.poll().
    void setCwDecoder(bool on) { std::lock_guard<std::mutex> l(mtx_); if (on && !cwOn_.load()) cw.reset(); cwOn_.store(on); }
    CwDecoder cw{kCwPitch};
    // Digital voice decoders kept outside this class (in jni.cpp: D-STAR, System Fusion, M17) get the
    // discriminator samples (48 kHz, unsquelched, not DC-blocked) here, called from onSamples() under
    // mtx_. While a sink is set the output plays what voicePcm() is given, as for DMR/dPMR: M17 hands
    // over its Codec 2 speech, D-STAR and System Fusion theirs from mbelib.
    void setSignallingSink(std::function<void(const float*, size_t)> f) { std::lock_guard<std::mutex> l(mtx_); sigSink_ = std::move(f); }
    // Digital voice inside an SSB channel (FreeDV): f gets the USB/LSB audio (48 kHz, before the AGC)
    // under mtx_, hands its speech to voicePcm() and returns whether that speech replaces the audio.
    void setSsbVoice(std::function<bool(const float*, size_t)> f) {
        std::lock_guard<std::mutex> l(mtx_);
        ssbVoice_ = std::move(f);
        voiceOut_.setPrebuffer(ssbVoice_ ? 240 : 120);
        voiceOut_.reset();
    }
    // Audio tap for decoders running in Kotlin/Java (SSTV): demodulated 48 kHz mono audio,
    // taken before squelch and mute. Read with readAudioTap() from one consumer thread.
    void setAudioTap(bool on);
    // With raw on, the tap carries the demodulator output before the AGC, so a decoder can measure
    // the signal's amplitude (DCF77 in CW: the carrier as a 700 Hz tone at its received level).
    void setAudioTapRaw(bool on) { audioTapRaw_.store(on); }
    size_t readAudioTap(float* out, size_t max) {
        // one reader at a time: a restarted decoder's loop may overlap the old one for a moment,
        // and the ring is made for a single consumer
        std::lock_guard<std::mutex> l(audioTapReadMtx_);
        if (audioTapClear_.exchange(false)) audioTap_.clear();  // consumer side: start empty
        return audioTap_.read(out, max);
    }
    float signalDb() const { return signalDb_.load(); }
    bool stereoLocked() const { return stereoLocked_.load(); }
    // WFM: filter width in use (also when automatic), stereo share 0..1 of the blend,
    // carrier to noise and neighbour level from the monitor
    int wfmBandwidth() const { return wfmBwEff_.load(); }
    float stereoShare() const { return shareOut_.load(); }
    float wfmCnrDb() const { return cnrOut_.load(); }
    float wfmAdjDb() const { return adjOut_.load(); }
    float wfmNearDb() const { return nearOut_.load(); }
    // WFM: carrier offset of the station against the tuned frequency (mean of the discriminator
    // over 2 s), NaN while no clean estimate exists (weak, strong neighbour, just retuned).
    float wfmCarrierHz() const { return carrierHz_.load(); }
    int wfmCarrierSeq() const { return carrierSeq_.load(); }  // counts the 2 s estimates
    bool squelchOpen() const { return sqOpen_.load(); }
    // NFM tone squelch: mode 0 = noise only, 1 = CTCSS (value = tone index into
    // ToneSquelch::kTones), 2 = DCS (value = code, negative = inverted). The audio opens only when
    // the noise squelch is open and the selected tone/code is received; the tone is filtered out.
    void setToneSquelch(int mode, int value) { toneValue_.store(value); toneMode_.store(mode); }
    // what the receiver hears right now (also with mode 0): CTCSS index or -1, DCS code or 0
    int heardCtcss() const { return heardCtcss_.load(); }
    int heardDcs() const { return heardDcs_.load(); }
    // SNR of the channel in dB (every mode, see WfmMonitor::snrDb), NaN right after a change
    float snrDb() const { return snrOut_.load(); }
    RdsDecoder::Info rdsInfo() { return rds_.info(); }
    // Scanner's automatic squelch: is there a real (and modulated) signal in the channel?
    // NFM via noise quieting, AM/AM-Sync via carrier coherence; other modes: quality -1.
    const SignalDetector& detector() const { return det_; }
    void rdsReset() { std::lock_guard<std::mutex> l(mtx_); rds_.reset(); }
    // The station is at hz now. Every digital voice decoder is told (also the ones switched off: each
    // keeps the frequency its channel began at) and decides by its own channel spacing: half of it or
    // more away is another channel, a running call ends there and its IDs are not taken over; less
    // is fine tuning and the call goes on. The decoders kept outside this class are told through
    // the retune sink (called under mtx_, as their feed is).
    void voiceRetuned(int64_t hz) {
        std::lock_guard<std::mutex> l(mtx_);
        dpmr.retuned(hz);
        dmr.retuned(hz);
        nxdn.retuned(hz);
        nxdnHi.retuned(hz);
        if (retuneSink_) retuneSink_(hz);
    }
    void setRetuneSink(std::function<void(int64_t)> f) { std::lock_guard<std::mutex> l(mtx_); retuneSink_ = std::move(f); }
    // Lines marked by hand, relative to the stick centre: removed from the channel, also inside its
    // passband, but not in the guard around the tuned carrier (automatic lines are never given here,
    // see spur_filter.h). resHz: frequency resolution of the spectrum the lines were measured in.
    void setSpurs(const std::vector<SpurLine>& rel, float resHz) {
        std::lock_guard<std::mutex> l(mtx_);
        spur_.setLines(rel);
        spurResHz_ = resHz;
    }
    // The station's carrier found in the channel by the engine (SpurDetector::carrier), relative to
    // the stick centre: the notches leave it alone wherever it lies. known = false: not looked at
    // yet (a mode with a carrier then notches nothing in the passband); relHz NaN: no line.
    void setCarrier(bool known, double relHz) {
        std::lock_guard<std::mutex> l(mtx_);
        carrierKnown_ = known;
        carrierRel_ = relHz;
    }
    // The channel around the tuned frequency (+ AFC) as the demodulator uses it, with the guard of
    // the wanted signal's carrier or centre widened by resHz (where a measured line may lie off).
    ChannelBand channelBand(float resHz) {
        std::lock_guard<std::mutex> l(mtx_);
        return band(resHz);
    }
    // tuned frequency relative to the stick centre, with the AFC's correction
    double tunedHz() {
        std::lock_guard<std::mutex> l(mtx_);
        return offsetHz_ + afcHz_.load();
    }
    // marked lines being removed now (relative Hz): by a notch in the channel, or by the channel filter
    std::vector<double> spursRemoved() {
        std::lock_guard<std::mutex> l(mtx_);
        return spur_.removed();
    }
    // notches removing a marked line inside the channel now
    int spursActive() const { return spursActive_.load(); }

private:
    // Recomputes filters and decimators after a change of demodulator, bandwidth or deemphasis.
    void rebuild();
    void processWfm(const cf* in, size_t n);
    // FM channel filter after the first decimator (none at 200 kHz)
    void setWfmWidth(int bw);
    void resetCarrier();
    void processNarrow(const cf* in, size_t n, bool atAudioRate);
    void sqNoiseWindow(size_t m);
    float highpass(float x, float* z) const;
    // Peak-following AGC for AM/SSB/CW audio.
    float agc(float x);

    AudioOut& audio_;
    std::mutex mtx_;
    Demod demod_ = Demod::WFM;
    int bandwidth_ = 180000;
    std::atomic<int> demodPub_{0}, bwPub_{180000}, passHalf_{0};
    float tau_ = 50e-6f;

    dsp::Nco nco_;
    dsp::DecimatorC dec1_, dec2_;
    dsp::DecimatorC wfmChan_;  // decim 1 at 192 kHz
    bool wfmChanOn_ = false;
    WfmMonitor wfmMon_;
    SignalDetector det_;
    void resetDetector();
    std::atomic<int> wfmBwEff_{200000};
    float share_ = 1.f;  // smoothed stereo share (processing thread)
    double dcAcc_ = 0;
    long dcN_ = 0, dcSkip_ = 0;
    std::atomic<float> shareOut_{1.f}, cnrOut_{0.f}, adjOut_{-60.f}, nearOut_{-60.f}, carrierHz_{NAN}, snrOut_{NAN};
    dsp::FirCC chan_;
    dsp::Nco bfo_;
    dsp::DecimatorR monoDec_, diffDec_;
    dsp::Deemphasis deL_, deR_;
    dsp::DcBlock dc_;
    ToneSquelch tone_;
    std::atomic<int> toneMode_{0}, toneValue_{0}, heardCtcss_{-1}, heardDcs_{0};
    float hp1_[2] = {0, 0}, hp2_[2] = {0, 0};  // 300 Hz highpass (tone squelch on)
    float hpB0_ = 0, hpA1_ = 0, hpA2_ = 0;
    RdsDecoder rds_;
    NoiseReducer nr_;  // used only on the processing thread
    ChannelSpurs spur_;  // under mtx_
    float spurResHz_ = 0;  // under mtx_
    bool carrierKnown_ = false;  // under mtx_, see setCarrier()
    double carrierRel_ = NAN;    // under mtx_
    ChannelBand band(float resHz) const;  // under mtx_
    std::atomic<int> spursActive_{0};
    std::atomic<int> nrLevel_{0};
    // AFC state (processing thread, under mtx_)
    void afcUpdate(size_t m);
    bool afcFrameBlock(const std::vector<float>& steps, float& peak, float power, bool filtered, float& meanHz) const;
    double offsetHz_ = 0;
    int inRate_ = kInputRate;
    std::atomic<bool> afcOn_{false};
    std::atomic<bool> sondeOn_{false};
    std::atomic<bool> vdl2On_{false};
    std::atomic<bool> dmrOn_{false};
    std::atomic<bool> dpmrOn_{false};
    std::atomic<bool> nxdnOn_{false};
    std::atomic<bool> cwOn_{false};
    std::vector<float> cwBuf_;
    std::atomic<int> dmrPlaySlot_{0};
    int64_t dmrLastVoice_ = 0, samplesIn_ = 0;  // 64 bits: a 32-bit long overflows after 12 h
    VoiceOut voiceOut_;
    std::vector<float> voiceTmp_;  // synthesized speech: level, 8 -> 48 kHz, playout buffer
    std::shared_ptr<void> dmrVoice_;
    std::vector<float> sondeBuf_;
    std::function<void(const float*, size_t)> discSink_;
    std::function<void(const float*, size_t)> sigSink_;
    std::function<bool(const float*, size_t)> ssbVoice_;
    std::vector<float> ssbBuf_;
    std::function<void(int64_t)> retuneSink_;
    VoiceBlockSink autoSink_;
    std::function<bool(int)> autoPlays_;
    std::function<bool()> autoFm_;
    std::vector<cf> autoPre_;  // the channel samples before the channel filter, for autoSink_
    float autoHfLp_ = 0;       // the FM noise of the block, while the automatic choice plays FM
    // the automatic choice's FM plays only in blocks quieted this much (dB, as the squelch's noise
    // windows: noise alone 0-1 dB, the end of a call within a block no more than a few)
    static constexpr float kAutoFmQuietDb = 6.f;
    int detResetSeq_ = 0;      // det_.seq() when the detector started afresh
    std::function<void(const std::complex<float>*, size_t)> iqSink_, voiceIqSink_;
    int64_t voiceOpenAt_ = INT64_MIN / 2;  // digital voice: when the squelch was open last
    std::atomic<float> afcHz_{0};
    cf afcPrev_{0, 0}, afcAcc_{0, 0};
    // the signal test of the AFC: the channel samples against those afcLag_ samples earlier
    static constexpr float kAfcCoherence = 0.35f, kAfcCoherenceNarrow = 0.5f, kAfcEnvelope = 1.5f;
    static constexpr int kAfcMaxLag = 256;
    int afcLag_ = 1, afcRingPos_ = 0;
    std::vector<cf> afcRing_ = std::vector<cf>(kAfcMaxLag);
    cf afcLagAcc_{0, 0};
    float afcPow_ = 0, afcPow4_ = 0, afcPeak_ = 0;
    int afcCount_ = 0;
    // sondes: phase steps of the current 50 ms block after and before the channel filter
    std::vector<float> afcSteps_, afcWide_;
    cf afcWidePrev_{0, 0};
    float afcWidePow_ = 0, afcWidePeak_ = 0;
    bool afcLocked_ = false;  // a block after the channel filter has counted since the last tuning

    // FM state
    cf lastFm_{1, 0}, lastNfm_{1, 0};
    // stereo pilot PLL
    float pllPhase_ = 0, pllFreq_ = 0, pilotLevel_ = 0, pilotPower_ = 0;
    float agcPeak_ = 1e-3f;
    // synchronous AM carrier PLL (48 kHz)
    float samPhase_ = 0, samFreq_ = 0, samAmp_ = 0;
    cf samPrev_{1, 0};

    std::vector<cf> buf_, mid_, nar_;
    std::vector<float> mpx_, diffIn_, mono_, diff_, stereoOut_;

    // data tap state
    static constexpr int kTapRate = 22050;
    std::atomic<int64_t> stickCenter_{0};
    std::vector<std::unique_ptr<FifoWriter>> taps_;  // under mtx_
    std::atomic<bool> tapOn_{false};
    dsp::DecimatorR tapLp_;      // 8 kHz anti-alias lowpass at 48 kHz (decim 1)
    float tapDc_ = 0;            // very slow DC removal (keeps NRZ data intact)
    double tapPhase_ = 0;        // fractional resampler 48000 -> 22050
    float tapPrev_ = 0;
    std::vector<float> tapIn_, tapFilt_;
    std::vector<int16_t> tapOut_;
    // Resamples the last n discriminator samples to 22050 Hz and writes them into the tap FIFOs.
    void feedTap(size_t n);

    SpscRing<float> audioTap_{kAudioRate * 8};  // 8 s
    std::atomic<bool> audioTapClear_{false};  // set by setAudioTap(true), done by the reader
    std::mutex audioTapReadMtx_;
    std::atomic<bool> audioTapOn_{false}, audioTapRaw_{false};
    std::vector<float> audioTapTmp_;

    std::atomic<float> squelchDb_{-200.f}, signalDb_{-120.f};
    std::atomic<float> nfmAudioGain_{1.f};  // setNfmDeviation
    float wfmSqGain_ = 1.f;  // WFM squelch fades over ~10 ms instead of clicking
    std::atomic<bool> audioMuted_{false}, callClosed_{false};
    std::atomic<bool> blendOn_{true};
    std::atomic<int> carrierSeq_{0};
    std::atomic<bool> stereoEnabled_{true}, stereoLocked_{false}, sqOpen_{true};
    // squelch hang time (processNarrow)
    static constexpr int64_t kSqHang = kAudioRate / 5;  // squelch hang time, 200 ms
    static constexpr float kSqDropDb = 8.f;  // this far under the close threshold: carrier gone
    static constexpr float kSqStepDb = 5.f;  // AM: this far under the recent level: carrier gone
    // NFM: the discriminator noise above 8 kHz in windows of kSqWin (sqNoiseWindow). Noise alone
    // reads 0-1 dB of quieting, a carrier more; a window under kSqNoiseDb counts as no carrier.
    // That is not absolute: heavy over-deviation cuts the quieting of even a strong carrier (7.5 kHz
    // in the 12.5 kHz filter: 5-9 dB with a 1-3 kHz tone in the host model, near 2 dB in another
    // check), so such a signal may close at a dip after 67 ms instead of 0.2 s. No regression: the
    // 5 dB step closed it at once before. kSqGoneWins such windows in a row, or one
    // with the level kSqStepNfmDb under its recent level, mean the carrier is gone
    static constexpr int kSqWin = kAudioRate / 30;  // 33 ms
    static constexpr float kSqNoiseDb = 2.f;
    static constexpr int kSqGoneWins = 2;
    static constexpr float kSqStepNfmDb = 10.f;
    int64_t sqBelow_ = 0;  // samples the open squelch has been under its close threshold
    float sqRef_ = -120.f;  // the open squelch's recent level
    cf sqPrev_{0, 0};
    float sqLp_ = 0, sqHf_ = 0;
    int sqHfN_ = 0, sqNoiseWins_ = 0;  // samples in the window so far, windows without quieting in a row
};
