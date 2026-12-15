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
    void setStereo(bool on) { stereoEnabled_.store(on); }
    // Stereo blend by noise and neighbours (on by default; off only for tests/comparisons)
    void setStereoBlend(bool on) { blendOn_.store(on); }
    void setDeemphasis(float tauUs);
    // Data tap for digital decoders (multimon-ng): raw FM discriminator output,
    // 22050 Hz signed 16 bit mono into a FIFO. Empty path disables it.
    void setPcmTap(const std::string& path);
    // Pager wideband: further NFM channels from the raw input (pager_multi.h), each to its own
    // FIFO. The engine tells the stick centre (setStickCenter) so they find their offsets.
    MultiNfm multi;
    void setStickCenter(int64_t hz) { stickCenter_.store(hz); }
    void setAudioMuted(bool m) { audioMuted_.store(m); }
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
    // Decoded digital speech (160 samples at 8 kHz) of time slot [slot] for the output; the
    // slot that talks first is played until it has been quiet for 0.5 s.
    void voicePcm(int slot, const float* pcm8k);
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
    // Morse decoder on the CW audio before the AGC; text is taken with cw.poll().
    void setCwDecoder(bool on) { std::lock_guard<std::mutex> l(mtx_); if (on && !cwOn_.load()) cw.reset(); cwOn_.store(on); }
    CwDecoder cw{kCwPitch};
    // Digital voice decoders kept outside this class (in jni.cpp: D-STAR, System Fusion, M17) get the
    // discriminator samples (48 kHz, unsquelched, not DC-blocked) here, called from onSamples() under
    // mtx_. While a sink is set the output plays what voicePcm() is given, as for DMR/dPMR: M17 hands
    // over its Codec 2 speech, D-STAR and System Fusion (signalling only) hand over none and stay silent.
    void setSignallingSink(std::function<void(const float*, size_t)> f) { std::lock_guard<std::mutex> l(mtx_); sigSink_ = std::move(f); }
    // Audio tap for decoders running in Kotlin/Java (SSTV): demodulated 48 kHz mono audio,
    // taken before squelch and mute. Read with readAudioTap() from one consumer thread.
    void setAudioTap(bool on);
    // With raw on, the tap carries the demodulator output before the AGC, so a decoder can measure
    // the signal's amplitude (DCF77 in CW: the carrier as a 700 Hz tone at its received level).
    void setAudioTapRaw(bool on) { audioTapRaw_.store(on); }
    size_t readAudioTap(float* out, size_t max) {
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
    // another station: a dPMR call of the old one ends, its IDs are not taken over (the other
    // voice decoders end a call by themselves within 0.5 s)
    void voiceRetuned() { std::lock_guard<std::mutex> l(mtx_); dpmr.retuned(); dmr.retuned(); }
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
    std::function<void(const std::complex<float>*, size_t)> iqSink_;
    std::atomic<float> afcHz_{0};
    cf afcPrev_{0, 0}, afcAcc_{0, 0};
    float afcPow_ = 0, afcPeak_ = 0;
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
    FifoWriter tap_;
    std::atomic<bool> tapOn_{false};
    dsp::DecimatorR tapLp_;      // 8 kHz anti-alias lowpass at 48 kHz (decim 1)
    float tapDc_ = 0;            // very slow DC removal (keeps NRZ data intact)
    double tapPhase_ = 0;        // fractional resampler 48000 -> 22050
    float tapPrev_ = 0;
    std::vector<float> tapIn_, tapFilt_;
    std::vector<int16_t> tapOut_;
    // Resamples the last n discriminator samples to 22050 Hz and writes them into the pager FIFO.
    void feedTap(size_t n);

    SpscRing<float> audioTap_{kAudioRate * 8};  // 8 s
    std::atomic<bool> audioTapClear_{false};  // set by setAudioTap(true), done by the reader
    std::atomic<bool> audioTapOn_{false}, audioTapRaw_{false};
    std::vector<float> audioTapTmp_;

    std::atomic<float> squelchDb_{-200.f}, signalDb_{-120.f};
    float wfmSqGain_ = 1.f;  // WFM squelch fades over ~10 ms instead of clicking
    std::atomic<bool> audioMuted_{false};
    std::atomic<bool> blendOn_{true};
    std::atomic<int> carrierSeq_{0};
    std::atomic<bool> stereoEnabled_{true}, stereoLocked_{false}, sqOpen_{true};
};
