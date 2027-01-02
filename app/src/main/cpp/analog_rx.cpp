// SPDX-License-Identifier: GPL-2.0-or-later
// Analog demodulators (WFM stereo + RDS, NFM, AM, synchronous AM, SSB, CW, DSB), see analog_rx.h.
#include "analog_rx.h"
#ifdef PS_WITH_MBE
#include "dmr_voice.h"
#endif

using namespace dsp;

// FM stereo pilot PLL parameters (loop bandwidth ~20 Hz at 192 kHz)
static constexpr float kPilotW0 = 2 * kPi * 19000.f / AnalogRx::kMidRate;
static constexpr float kPllKp = 0.02f;
static constexpr float kPllKi = 9.4e-6f;
static constexpr float kSubcarrierGain = 1.077f;
static constexpr float kPllMaxDev = 2 * kPi * 60.f / AnalogRx::kMidRate;

// 2nd-order Butterworth highpass at 300 Hz (48 kHz) for the tone squelch: removes CTCSS/DCS from
// the speech, like the audio filter of a PMR radio.
float AnalogRx::highpass(float x, float* z) const {
    float y = hpB0_ * x + z[0];
    z[0] = -2 * hpB0_ * x - hpA1_ * y + z[1];
    z[1] = hpB0_ * x - hpA2_ * y;
    return y;
}

AnalogRx::AnalogRx(AudioOut& audio) : audio_(audio) {
    // CTCSS opens only on a tone of 100 Hz peak deviation or more (the discriminator gives 1.0 for
    // 10 kHz): hum of a few tens of Hz on a carrier is no tone
    tone_.setMinTone(100.f / 10000.f);
    {
        const double K = std::tan(kPi * 300.0 / kAudioRate), q = std::sqrt(0.5), n = 1 / (1 + K / q + K * K);
        hpB0_ = (float)n;
        hpA1_ = (float)(2 * (K * K - 1) * n);
        hpA2_ = (float)((1 - K / q + K * K) * n);
    }
#ifdef PS_WITH_MBE
    // DMR/dPMR/NXDN speech: frames of the slot that talks first go through mbelib, then voicePcm()
    auto voice = std::make_shared<DmrVoice>();
    dmrVoice_ = voice;
    auto fullRate = std::make_shared<bool>(false);  // the codec's last frame was NXDN full rate
    auto sink = [this, voice, fullRate](int slot, const char f[4][24]) {
        if (slot != dmrPlaySlot_.load() && dmrPlaySlot_.load() != 0 && samplesIn_ - dmrLastVoice_ <= kAudioRate / 2)
            return;  // the other slot talks
        if (slot != dmrPlaySlot_.load() || *fullRate) voice->reset();  // codec state belongs to one speaker and one codec
        *fullRate = false;
        float pcm[160];
        voice->frame(f, pcm);
        voicePcm(slot, pcm);
    };
    // in the automatic voice choice only the mode that won speaks (setVoiceAuto)
    auto gated = [this, sink](int kind) {
        return [this, sink, kind](int slot, const char f[4][24]) { if (!autoPlays_ || autoPlays_(kind)) sink(slot, f); };
    };
    dmr.setVoiceSink(gated(0));
    dpmr.setVoiceSink(gated(1));
    nxdn.setVoiceSink(gated(2));
    nxdnHi.setVoiceSink(gated(3));
    // NXDN with the full rate vocoder (NXDN96 only): the same output, mbelib's IMBE 7200x4400
    auto full = [this, voice, fullRate](int kind) {
        return [this, voice, fullRate, kind](const char f[8][23]) {
            if (autoPlays_ && !autoPlays_(kind)) return;
            if (dmrPlaySlot_.load() != 1 || !*fullRate) voice->reset();
            *fullRate = true;
            float pcm[160];
            voice->imbe(f, pcm);
            voicePcm(1, pcm);
        };
    };
    nxdn.setFullRateSink(full(2));  // a single NXDN decoder may run at NXDN96 (setNxdnDecoder)
    nxdnHi.setFullRateSink(full(3));
#endif
    nxdnHi.setRate(4800);
    std::lock_guard<std::mutex> l(mtx_);
    rebuild();
}

void AnalogRx::voicePcm(int slot, const float* pcm8k) {
    bool idle = samplesIn_ - dmrLastVoice_ > kAudioRate / 2;
    if (dmrPlaySlot_.load() == 0 || idle) dmrPlaySlot_.store(slot);
    if (slot != dmrPlaySlot_.load()) return;
    dmrLastVoice_ = samplesIn_;
    voiceOut_.push(pcm8k);
}

// Starts/stops the discriminator tap for multimon-ng (pager, tone signalling): 8 kHz lowpass, DC
// removal, resampling to 22050 Hz, 16 bit into the FIFOs at paths (each gets every sample).
void AnalogRx::setPcmTaps(const std::vector<std::string>& paths) {
    std::lock_guard<std::mutex> l(mtx_);
    tapOn_.store(false);
    taps_.clear();  // closing a FIFO ends its reader (EOF)
    if (paths.empty()) return;
    tapLp_.init(1, 63, 8000.f, kAudioRate);
    tapDc_ = 0;
    tapPhase_ = 0;
    for (const auto& p : paths) {
        taps_.push_back(std::make_unique<FifoWriter>());
        taps_.back()->setPath(p);
    }
    tapOn_.store(true);
}

void AnalogRx::feedTap(size_t n) {
    if (tapFilt_.size() < n) tapFilt_.resize(n);
    tapLp_.process(tapIn_.data(), n, tapFilt_.data());
    tapOut_.clear();
    const double step = (double)kAudioRate / kTapRate;
    for (size_t i = 0; i < n; i++) {
        float x = tapFilt_[i];
        tapDc_ += 0.0002f * (x - tapDc_);  // ~1.5 Hz highpass
        x -= tapDc_;
        // linear interpolation between tapPrev_ (t=-1) and x (t=0)
        while (tapPhase_ <= 1.0) {
            float v = tapPrev_ + (float)tapPhase_ * (x - tapPrev_);
            tapOut_.push_back((int16_t)std::clamp(v * 20000.f, -32767.f, 32767.f));
            tapPhase_ += step;
        }
        tapPhase_ -= 1.0;
        tapPrev_ = x;
    }
    for (auto& t : taps_) t->write(tapOut_.data(), tapOut_.size() * sizeof(int16_t));
}

void AnalogRx::setInputRate(int rate) {
    std::lock_guard<std::mutex> l(mtx_);
    inRate_ = rate == kNarrowRate ? kNarrowRate : kInputRate;
    nco_.setFreq(-(offsetHz_ + afcHz_.load()), inRate_);
    rebuild();
}

void AnalogRx::setAudioTap(bool on) {
    std::lock_guard<std::mutex> l(mtx_);
    // start empty: the reader clears the ring (it may be inside readAudioTap right now, and only
    // the consumer may move the tail)
    if (on && !audioTapOn_.load()) audioTapClear_.store(true);
    audioTapOn_.store(on);
}

// The NCO moves the wanted station from +hz down to 0 Hz before the first decimator.
void AnalogRx::setOffset(double hz) {
    std::lock_guard<std::mutex> l(mtx_);
    offsetHz_ = hz;
    afcHz_.store(0);  // new station: start the fine tuning from zero
    afcAcc_ = afcLagAcc_ = {0, 0};
    afcPow_ = afcPow4_ = 0;
    afcCount_ = 0;
    afcPeak_ = afcWidePeak_ = afcWidePow_ = 0;
    afcLocked_ = false;
    afcSteps_.clear();
    afcWide_.clear();
    nco_.setFreq(-hz, inRate_);
    if (cwOn_.load()) cw.reset();
    // new station: measure from scratch (automatic width starts wide)
    wfmMon_.reset();
    tone_.reset();
    // what was heard belongs to the station before: not shown until this one has been heard (the
    // first samples after a start or retune may take a while, the gain settles first)
    heardCtcss_.store(-1);
    heardDcs_.store(0);
    resetDetector();
    resetCarrier();
    if (demod_ == Demod::WFM && bandwidth_ <= 0) setWfmWidth(WfmMonitor::kWidths[0]);
}

void AnalogRx::followOffset(double hz) {
    std::lock_guard<std::mutex> l(mtx_);
    offsetHz_ = hz;
    nco_.setFreq(-(hz + afcHz_.load()), inRate_);
}

void AnalogRx::resetDetector() {
    SignalDetector::Kind k = demod_ == Demod::NFM ? SignalDetector::kFm
        : (demod_ == Demod::AM || demod_ == Demod::SAM) ? SignalDetector::kAm : SignalDetector::kNone;
    det_.reset(k, bandwidth_);
    detResetSeq_ = det_.seq();
    sqPrev_ = {0, 0};
    sqLp_ = sqHf_ = 0;
    sqHfN_ = sqNoiseWins_ = 0;
}

// NFM squelch: the discriminator noise above 8 kHz of the channel samples, as the signal detector
// measures it, but over windows of kSqWin and before the squelch decides on the block (the
// detector's 50 ms blocks would come up to a block late). Noise alone gives 0-1 dB of quieting.
void AnalogRx::sqNoiseWindow(size_t m) {
    for (size_t i = 0; i < m; i++) {
        const cf d = nar_[i] * std::conj(sqPrev_);
        sqPrev_ = nar_[i];
        float hz = fastAtan2(d.imag(), d.real()) * (kAudioRate / (2 * kPi));
        if (!std::isfinite(hz)) hz = 0.f;
        sqLp_ += 0.65f * (hz - sqLp_);  // 8 kHz lowpass: the rest is the noise above it
        sqHf_ += (hz - sqLp_) * (hz - sqLp_);
    }
    sqHfN_ += (int)m;
    if (sqHfN_ < kSqWin) return;
    const float quiet = 20.f * std::log10(0.3f * std::max(bandwidth_, 1000) / 2.f / (std::sqrt(sqHf_ / sqHfN_) + 1e-3f));
    sqNoiseWins_ = quiet < kSqNoiseDb ? sqNoiseWins_ + 1 : 0;
    sqHf_ = 0;
    sqHfN_ = 0;
}

void AnalogRx::resetCarrier() {
    dcAcc_ = 0;
    dcN_ = 0;
    dcSkip_ = kMidRate / 2;  // filters and the station settle first
    carrierHz_.store(NAN);
}

// FM channel filter at 192 kHz behind the (fixed, wide) first decimator. The cutoffs give a flat
// passband of about +-width/2; 200 kHz needs no extra filter.
void AnalogRx::setWfmWidth(int bw) {
    if (bw >= 180000) bw = 200000;  // 180 kHz was the fixed width before 1.4 (stored memories)
    wfmBwEff_.store(bw);
    wfmChanOn_ = bw < 200000;
    if (!wfmChanOn_) return;
    float fc = bw >= 150000 ? 75000.f : bw >= 110000 ? 55000.f : 42000.f;
    wfmChan_.init(1, 63, fc, kMidRate);
}

// AFC: the mean phase step between consecutive channel samples is the frequency of the
// dominant signal in the channel (AM/CW carrier, centre of an FM signal). Every 50 ms a quarter
// of the measured error is corrected; the limit is half the channel filter, so a neighbouring
// channel can never be captured (it is outside the filter anyway).
// Only a block with a signal counts. Consecutive samples do not tell: the channel filter makes
// noise alike from one sample to the next (8 kHz filter at 48 kHz: 0.95 of the power), and its
// random phase would move the correction in a random walk whenever the squelch is open. So the
// samples are compared afcLag_ apart, where the filter's noise has lost its likeness (about one
// over the bandwidth, from the taps in rebuild()): a carrier still agrees with itself there, with
// modulation less (NFM at full deviation 0.4 to 0.55), noise gives about 1/sqrt(samples / lag)
// (measured: 8 kHz 0.05 to 0.15, CW 500 Hz 0.1 to 0.4). The block counts above kAfcCoherence;
// in the narrow filters, where 50 ms hold few independent samples, above three times that noise
// value, at most kAfcCoherenceNarrow (a CW signal as strong as the noise in the filter gives 0.5).
// NFM with a deviation large for the filter (a steady tone or AFSK at 0.3 of the filter width and
// more) has turned its phase so far at that lag that it no longer agrees with itself (0.05 to
// 0.35). Its envelope tells instead: FM keeps it constant, noise does not. E|z|^4 / (E|z|^2)^2 is 1
// for a constant envelope and 2 for noise; an NFM block also counts below kAfcEnvelope (measured
// over 50 ms: FM at 0.4 of the filter width 1.0 to 1.35, about 1.4 at 6 dB SNR in the channel;
// noise in the 6.25 to 46 kHz filters 1.74 at the lowest, its spread about 1.35 sqrt(lag / samples),
// so a narrower filter asks for less: 2 - 8 sqrt(lag / samples)).
//
// Sondes (sonde decoders on, NFM): only the frames of the sonde count. Between its frames an RS41
// switches the carrier off, and an M10 or M20 idles on one of its two tones, 6 kHz beside the
// centre and about 10 dB weaker (recordings of real sondes); the mean frequency over everything
// would follow the noise or that tone. A 50 ms block counts when
//   - its power is within 3 dB of the strongest blocks of the last seconds (a frame, not the gap),
//   - its frequency moves, but not all over the filter: standard deviation between 1 and 6 kHz
//     (measured: frames of RS41 2 kHz, DFM 2.5-3.5 kHz, M10/M20 5-5.7 kHz; noise 6.1 kHz after
//     a 15 kHz filter and 7-8 kHz after a 20 kHz filter), and
//   - the frequency sits on two tones, not around one value: at most a third of the samples lie
//     within half a standard deviation of the mean (measured: frames 0.18-0.30, the idle tone
//     and noise 0.4-0.6; a single value with Gaussian noise gives 0.38).
// The middle between the two tones of such a block is the centre of the signal. Half of it is
// corrected. Without such blocks the value stays (fading).
// A sonde more than about 4 kHz beside the channel has one tone outside the channel filter and
// no block counts. Until the first block has counted after a tuning, the signal before the
// channel filter (40 kHz wide) is asked as well: there both tones show. Its test is coarser,
// because noise is spread evenly over that width: standard deviation below 9 kHz (noise 12-14)
// and mean deviation over standard deviation above 0.75. It brings the sonde into the filter;
// from then on only the filtered signal counts, and a stronger sonde on a neighbour channel
// cannot pull the receiver away.
bool AnalogRx::afcFrameBlock(const std::vector<float>& steps, float& peak, float power, bool filtered, float& meanHz) const {
    const size_t n = steps.size();
    const float toHz = kAudioRate / (2 * kPi);
    double mean = 0, var = 0, dev = 0;
    for (float v : steps) mean += v;
    mean /= n;
    for (float v : steps) {
        var += (v - mean) * (v - mean);
        dev += std::fabs(v - mean);
    }
    const double sd = std::sqrt(var / n);
    peak = std::max(peak * 0.97f, power);  // forgets about 2.6 dB per second
    // centre = middle between the two tones (the samples above and below the mean). The mean
    // itself would lean to the idle tone in a block that holds the start or end of a frame.
    double up = 0, low = 0;
    size_t nUp = 0;
    for (float v : steps) {
        if (v > mean) { up += v; nUp++; }
        else low += v;
    }
    if (nUp == 0 || nUp == n) return false;
    meanHz = (float)((up / nUp + low / (n - nUp)) / 2) * toHz;
    if (power <= 0.5f * peak || sd * toHz <= 1000) return false;
    if (!filtered) return sd * toHz < 9000 && dev / n > 0.75 * sd;
    if (sd * toHz >= 6000) return false;
    size_t central = 0;
    for (float v : steps) central += std::fabs(v - mean) < 0.5 * sd;
    return 3 * central < n;
}

void AnalogRx::afcUpdate(size_t m) {
    const bool usable = demod_ == Demod::AM || demod_ == Demod::SAM || demod_ == Demod::NFM || demod_ == Demod::CW;
    if (!afcOn_.load(std::memory_order_relaxed) || !usable) {
        if (afcHz_.load() != 0.f) {  // switched off: back to the nominal frequency
            afcHz_.store(0);
            nco_.setFreq(-offsetHz_, inRate_);
        }
        afcPrev_ = {0, 0};
        afcSteps_.clear();
        afcWide_.clear();
        return;
    }
    if (demod_ == Demod::NFM && sondeOn_.load(std::memory_order_relaxed)) {
        for (size_t i = 0; i < m; i++) {
            afcSteps_.push_back(std::arg(nar_[i] * std::conj(afcPrev_)));
            afcPow_ += std::norm(nar_[i]);
            afcPrev_ = nar_[i];
        }
        const size_t n = afcSteps_.size();
        if (n < (size_t)kAudioRate / 20) return;
        float mean = 0, wide = 0;
        const bool frame = afcFrameBlock(afcSteps_, afcPeak_, afcPow_ / n, true, mean);
        const bool wideFrame = afcWide_.size() == n && afcFrameBlock(afcWide_, afcWidePeak_, afcWidePow_ / n, false, wide);
        if (frame) afcLocked_ = true;
        if (frame || (wideFrame && !afcLocked_)) {
            const float limit = bandwidth_ / 2.f;
            const float a = std::clamp(afcHz_.load() + 0.5f * (frame ? mean : wide), -limit, limit);
            afcHz_.store(a);
            nco_.setFreq(-(offsetHz_ + a), inRate_);
        }
        afcSteps_.clear();
        afcWide_.clear();
        afcPow_ = afcWidePow_ = 0;
        return;
    }
    for (size_t i = 0; i < m; i++) {
        afcAcc_ += nar_[i] * std::conj(afcPrev_);
        afcLagAcc_ += nar_[i] * std::conj(afcRing_[afcRingPos_]);
        const float p = std::norm(nar_[i]);
        afcPow_ += p;
        afcPow4_ += p * p;
        afcPrev_ = nar_[i];
        afcRing_[afcRingPos_] = nar_[i];
        if (++afcRingPos_ >= afcLag_) afcRingPos_ = 0;
    }
    afcCount_ += (int)m;
    if (afcCount_ < kAudioRate / 20) return;
    const float coherence = std::abs(afcLagAcc_) / (afcPow_ + 1e-20f);
    const float need = std::clamp(3.f * std::sqrt((float)afcLag_ / afcCount_), kAfcCoherence, kAfcCoherenceNarrow);
    afcLagAcc_ = {0, 0};
    const float envelope = std::min(kAfcEnvelope, 2.f - 8.f * std::sqrt((float)afcLag_ / afcCount_));
    const bool fm = demod_ == Demod::NFM && afcPow4_ * afcCount_ < envelope * afcPow_ * afcPow_;
    if ((coherence > need || fm) && sqOpen_.load()) {
        float err = std::arg(afcAcc_) * kAudioRate / (2 * kPi);
        float limit = demod_ == Demod::CW ? 500.f : bandwidth_ / 2.f;
        float a = std::clamp(afcHz_.load() + 0.25f * err, -limit, limit);
        afcHz_.store(a);
        nco_.setFreq(-(offsetHz_ + a), inRate_);
    }
    afcAcc_ = {0, 0};
    afcPow_ = afcPow4_ = 0;
    afcCount_ = 0;
}

void AnalogRx::setDemod(Demod d, int bw) {
    std::lock_guard<std::mutex> l(mtx_);
    if (d != demod_) {  // the tone squelch only hears NFM: back in NFM it starts afresh
        tone_.reset();
        heardCtcss_.store(-1);
        heardDcs_.store(0);
    }
    demod_ = d;
    bandwidth_ = bw;
    demodPub_.store((int)d);
    bwPub_.store(bw);
    rebuild();
}

void AnalogRx::setDeemphasis(float tauUs) {
    std::lock_guard<std::mutex> l(mtx_);
    tau_ = tauUs * 1e-6f;
    rebuild();
}

void AnalogRx::rebuild() {
    // stage 1: 1.92 MHz -> 192 kHz. WFM: flat to +-95 kHz (RDS at 57 kHz needs the outer FM
    // sidebands) and steep enough that a station 200 kHz away does not fold back into the channel
    // (everything above 192 - 75 kHz would alias); narrow modes only need the inner part.
    // Narrow input (kNarrowRate, digital voice on one channel): 240 kHz -> 48 kHz in one step,
    // flat to +-13 kHz; the channel filter after it does the rest.
    if (inRate_ == kNarrowRate)
        dec1_.init(kNarrowRate / kAudioRate, 96, 22000.f, (float)kNarrowRate);
    else if (demod_ == Demod::WFM)
        dec1_.init(10, 192, 112000.f, kInputRate);
    else
        dec1_.init(10, 128, 120000.f, kInputRate);
    wfmMon_.setRate(inRate_);
    // channel for the SNR display: the part of the spectrum the demodulator really uses
    {
        float b = (float)bandwidth_;
        switch (demod_) {
            case Demod::WFM: wfmMon_.setChannel(-60000.f, 60000.f); break;
            case Demod::USB: wfmMon_.setChannel(100.f, 100.f + b); break;
            case Demod::LSB: wfmMon_.setChannel(-100.f - b, -100.f); break;
            case Demod::CW: wfmMon_.setChannel(-std::min(b, 500.f), std::min(b, 500.f)); break;
            default: wfmMon_.setChannel(-b / 2, b / 2); break;
        }
        wfmMon_.reset();
        snrOut_.store(NAN);
    }
    if (demod_ == Demod::WFM) {
        int bw = bandwidth_ <= 0 ? WfmMonitor::kWidths[0] : bandwidth_;
        setWfmWidth(bw);
        resetCarrier();
        share_ = 1.f;
    }
    // stage 2 (narrow modes): 192 kHz -> 48 kHz
    dec2_.init(4, 64, 20000.f, kMidRate);
    // FM stereo: mono & L-R lowpass 15 kHz, decimate to 48 kHz
    monoDec_.init(4, 160, 15500.f, kMidRate);
    diffDec_.init(4, 160, 15500.f, kMidRate);
    deL_.init(tau_, kAudioRate);
    deR_.init(tau_, kAudioRate);

    // channel filter at 48 kHz
    const float fs = kAudioRate;
    std::vector<cf> taps;
    int ntaps = 127;
    // narrow modes: at least 500 Hz (0 or less would give a filter with tap sum 0 -> NaN audio);
    // WFM uses 0 for "automatic"
    float bw = demod_ == Demod::WFM ? (float)bandwidth_ : (float)std::max(bandwidth_, 500);
    switch (demod_) {
        case Demod::USB:
        case Demod::LSB: {
            // complex bandpass from 100 Hz to bw+100 Hz (USB) or mirrored (LSB)
            float half = bw / 2.f;
            float centre = 100.f + half;
            if (demod_ == Demod::LSB) centre = -centre;
            auto lp = lowpass(ntaps, half, fs);
            for (int i = 0; i < ntaps; i++) {
                float ph = 2 * kPi * centre * (i - (ntaps - 1) / 2.f) / fs;
                taps.emplace_back(lp[i] * std::cos(ph), lp[i] * std::sin(ph));
            }
            break;
        }
        // narrow real lowpass around 0 Hz; the BFO then shifts the carrier to a 700 Hz tone
        case Demod::CW: {
            auto lp = lowpass(255, bw / 2.f, fs);
            for (float v : lp) taps.emplace_back(v, 0.f);
            bfo_.setFreq(kCwPitch, fs);
            break;
        }
        // AM, SAM, DSB, NFM: symmetric lowpass of half the channel bandwidth
        default: {
            auto lp = lowpass(ntaps, std::min(bw / 2.f, 23000.f), fs);
            for (float v : lp) taps.emplace_back(v, 0.f);
            break;
        }
    }
    chan_.init(taps);
    // AFC: the first lag at which noise through this filter no longer agrees with itself (the
    // filter's autocorrelation crosses zero), see afcUpdate
    afcLag_ = kAfcMaxLag;
    for (int lag = 1; lag < kAfcMaxLag && lag < (int)taps.size(); lag++) {
        float r = 0;
        for (size_t k = lag; k < taps.size(); k++) r += (taps[k] * std::conj(taps[k - lag])).real();
        if (r <= 0) {
            afcLag_ = lag;
            break;
        }
    }
    std::fill(afcRing_.begin(), afcRing_.end(), cf(0, 0));
    afcRingPos_ = 0;
    afcLagAcc_ = {0, 0};
    agcPeak_ = 1e-3f;
    resetDetector();
}

// The channel as the filters of rebuild() pass it, relative to the tuned frequency. The guard: AM,
// AM-Sync and DSB have their carrier there (a few hundred Hz of tuning or station error), NFM and
// the modes decoded from it their centre (transmitter tolerance, a tenth of the channel), WFM its
// carrier (a twentieth); SSB and CW none. resHz is added to a guard: a line is measured in the
// spectrum to about a bin. In those modes the carrier the engine found in the channel gets the same
// guard (setCarrier): the station may lie beside the tuned frequency.
ChannelBand AnalogRx::band(float resHz) const {
    ChannelBand b;
    const float bw = (float)std::max(bandwidth_, 500);
    switch (demod_) {
        case Demod::WFM: {
            const float w = inRate_ == kInputRate ? (float)wfmBwEff_.load() : 2.f * 23000.f;
            b.lo = -w / 2; b.hi = w / 2; b.guard = std::max(2000.f, 0.05f * w);
            break;
        }
        case Demod::USB: b.lo = 100.f; b.hi = 100.f + bw; break;
        case Demod::LSB: b.lo = -100.f - bw; b.hi = -100.f; break;
        case Demod::CW: b.lo = -bw / 2; b.hi = bw / 2; break;
        case Demod::NFM: {
            const float h = std::min(bw / 2, 23000.f);
            b.lo = -h; b.hi = h; b.guard = std::max(1000.f, 0.1f * bw);
            break;
        }
        default: {  // AM, SAM, DSB
            const float h = std::min(bw / 2, 23000.f);
            b.lo = -h; b.hi = h; b.guard = 300.f;
            break;
        }
    }
    if (b.guard > 0) {
        b.guard += std::max(resHz, 0.f);
        b.carrierKnown = carrierKnown_;
        b.carrier = carrierRel_ - (offsetHz_ + afcHz_.load());  // NaN stays NaN
    }
    return b;
}

// Entry point from the engine: convert, mix the station to 0 Hz, decimate to 192 kHz, demodulate.
void AnalogRx::onSamples(const uint8_t* cu8, size_t nBytes) {
    std::lock_guard<std::mutex> l(mtx_);
    size_t n = nBytes / 2;
    if (buf_.size() < n) {
        buf_.resize(n);
        mid_.resize(n / 5 + 16);
        nar_.resize(n / 5 + 16);
        mpx_.resize(n / 10 + 16);
        diffIn_.resize(n / 10 + 16);
        mono_.resize(n / 40 + 16);
        diff_.resize(n / 40 + 16);
        stereoOut_.resize(2 * (n / 5 + 16));
    }
    cu8ToComplex(cu8, buf_.data(), n);
    if (multi.active()) multi.process(buf_.data(), n, stickCenter_.load(std::memory_order_relaxed), inRate_);
    nco_.mix(buf_.data(), n);
    size_t m = dec1_.process(buf_.data(), n, mid_.data());
    // Lines marked by hand are removed from the channel before any demodulation (and before the WFM
    // channel filter), also inside the passband: the user chose them. Automatic lines never come here.
    {
        const float fsMid = inRate_ == kNarrowRate ? (float)kAudioRate : (float)kMidRate;
        spur_.process(mid_.data(), m, fsMid, offsetHz_ + afcHz_.load(), band(spurResHz_));
        spursActive_.store(spur_.working());
    }
    if (demod_ == Demod::WFM && inRate_ == kInputRate) {  // UKW needs the full input
        // channel monitor on the wide input; automatic width with hysteresis
        wfmMon_.setPassband(passHalf_.load(std::memory_order_relaxed));
        if (wfmMon_.feed(buf_.data(), n, -offsetHz_)) {
            snrOut_.store(wfmMon_.snrDb());
            cnrOut_.store(wfmMon_.cnrDb());
            adjOut_.store(wfmMon_.adjDb());
            nearOut_.store(wfmMon_.nearDb());
            if (bandwidth_ <= 0) {
                int w = wfmMon_.autoWidth();
                if (w != wfmBwEff_.load()) setWfmWidth(w);
            }
        }
        if (wfmChanOn_) wfmChan_.process(mid_.data(), m, mid_.data());
        processWfm(mid_.data(), m);
    }
    else {
        // the monitor only measures here (no automatic width outside UKW)
        wfmMon_.setPassband(passHalf_.load(std::memory_order_relaxed));
        if (wfmMon_.feed(buf_.data(), n, -offsetHz_)) snrOut_.store(wfmMon_.snrDb());
        processNarrow(mid_.data(), m, inRate_ == kNarrowRate);
    }
}

// Wideband FM. MPX spectrum after the discriminator: 0-15 kHz L+R, 19 kHz pilot,
// 23-53 kHz L-R on a suppressed 38 kHz carrier, 57 kHz RDS. The PLL locks to the pilot;
// mixing the MPX with cos(2 * pilot phase) recovers L-R, then L = M + S, R = M - S.
void AnalogRx::processWfm(const cf* in, size_t n) {
    // signal level of the channel
    float p = 0;
    for (size_t i = 0; i < n; i++) p += std::norm(in[i]);
    const float db = 10.f * std::log10(p / std::max<size_t>(n, 1) + 1e-12f);
    signalDb_.store(db);
    // squelch with 3 dB hysteresis like the narrow modes (off = -200 dB)
    {
        float sq = squelchDb_.load();
        bool open = sqOpen_.load();
        if (open && db < sq - 1.5f) open = false;
        else if (!open && db > sq + 1.5f) open = true;
        sqOpen_.store(open);
    }

    // FM demodulation; scale so that 75 kHz deviation ~ 1.0
    const float scale = (float)kMidRate / (2 * kPi * 75000.f);
    for (size_t i = 0; i < n; i++) {
        cf d = in[i] * std::conj(lastFm_);
        lastFm_ = in[i];
        mpx_[i] = fastAtan2(d.imag(), d.real()) * scale;
    }
    rds_.process(mpx_.data(), n);

    // carrier offset: the mean of the discriminator is the frequency error (audio has no DC).
    // Averaged over 2 s; only with a clean station (good CNR, no strong neighbour in the filter).
    if (dcSkip_ > 0) {
        dcSkip_ -= (long)n;
    } else {
        for (size_t i = 0; i < n; i++) dcAcc_ += mpx_[i];
        dcN_ += (long)n;
        if (dcN_ >= 2L * kMidRate) {
            bool clean = wfmMon_.ready() && wfmMon_.cnrDb() > 20.f && wfmMon_.adjDb() < -20.f;
            carrierHz_.store(clean ? (float)(dcAcc_ / dcN_ * 75000.0) : NAN);
            carrierSeq_.fetch_add(1);
            dcAcc_ = 0;
            dcN_ = 0;
        }
    }

    // pilot PLL + stereo difference signal
    for (size_t i = 0; i < n; i++) {
        float s = std::sin(pllPhase_), c = std::cos(pllPhase_);
        float x = mpx_[i];
        float err = -x * s;
        pllFreq_ = std::clamp(pllFreq_ + kPllKi * err, -kPllMaxDev, kPllMaxDev);
        pllPhase_ += kPilotW0 + pllFreq_ + kPllKp * err;
        if (pllPhase_ > 2 * kPi) pllPhase_ -= 2 * kPi;
        pilotLevel_ += 2e-5f * (x * c - pilotLevel_);
        pilotPower_ += 2e-5f * (x * x - pilotPower_);
        // The PLL locks with the pilot as cos(phase). By the standard (ITU-R BS.450) the 38 kHz
        // subcarrier is sin(2θ) for a pilot sin(θ), i.e. -sin(2*phase) = -2*s*c here. The gain
        // compensates the high-frequency roll-off of the discriminator at 192 kHz (boxcar) and the
        // channel filter around 38 kHz (measured).
        diffIn_[i] = x * (2.f * kSubcarrierGain) * (-2.f * s * c);
    }
    // stereo only with a clear pilot (in-phase pilot component vs. total MPX power)
    bool locked = pilotLevel_ > 0.04f * std::sqrt(pilotPower_ + 1e-9f) && pilotLevel_ > 0.01f;
    stereoLocked_.store(locked);
    bool stereo = locked && stereoEnabled_.load();
    // Stereo blend: the L-R signal carries ~20 dB more noise than L+R, so with a weak station
    // the stereo share goes down smoothly instead of switching hard to mono. Filters of
    // 110 kHz and below cut into the L-R band (23-53 kHz), so they are mono.
    float target = stereo ? (blendOn_.load() ? wfmMon_.stereoShare() : 1.f) : 0.f;
    if (wfmBwEff_.load() <= 110000) target = 0.f;
    const size_t a = monoDec_.process(mpx_.data(), n, mono_.data());
    diffDec_.process(diffIn_.data(), n, diff_.data());
    // ~0.3 s time constant, per output sample
    const float k = 1.f / (0.3f * kAudioRate);
    const float sqTarget = sqOpen_.load() ? 1.f : 0.f, sqK = 1.f / (0.01f * kAudioRate);
    for (size_t i = 0; i < a; i++) {
        share_ += k * (target - share_);
        wfmSqGain_ += sqK * (sqTarget - wfmSqGain_);
        if (sqTarget == 0.f && wfmSqGain_ < 1e-3f) wfmSqGain_ = 0.f;  // really silent, not -60 dB
        float s = share_ * diff_[i];
        float L = deL_.step(mono_[i] + s);
        float R = deR_.step(mono_[i] - s);
        stereoOut_[2 * i] = 0.7f * L * wfmSqGain_;
        stereoOut_[2 * i + 1] = 0.7f * R * wfmSqGain_;
    }
    shareOut_.store(share_);
    audio_.write(stereoOut_.data(), a);
}

float AnalogRx::agc(float x) {
    float ax = std::fabs(x);
    if (ax > agcPeak_)
        agcPeak_ += 0.05f * (ax - agcPeak_);  // fast attack
    else
        agcPeak_ *= 0.99995f;                 // slow decay
    return 0.4f * x / std::max(agcPeak_, 1e-5f);
}

// All narrowband modes: 192 kHz -> 48 kHz, channel filter, squelch, then per-sample demodulation.
void AnalogRx::processNarrow(const cf* in, size_t n, bool atAudioRate) {
    if (nrLevel_.load(std::memory_order_relaxed) != nr_.level()) nr_.setLevel(nrLevel_.load());
    size_t m = n;
    if (atAudioRate) std::copy(in, in + n, nar_.begin());  // narrow input: already at 48 kHz
    else m = dec2_.process(in, n, nar_.data());
    // channel filter
    float p = 0;
    // sondes: the fine tuning also looks at the signal before the channel filter (see afcUpdate)
    const bool afcWide = afcOn_.load(std::memory_order_relaxed) && sondeOn_.load(std::memory_order_relaxed) && demod_ == Demod::NFM;
    // the automatic voice choice also looks at the channel before the filter (its narrow filter, TETRA)
    const bool autoOn = autoSink_ && demod_ == Demod::NFM;
    if (autoOn) autoPre_.assign(nar_.begin(), nar_.begin() + (long)m);
    for (size_t i = 0; i < m; i++) {
        if (afcWide) {
            afcWide_.push_back(std::arg(nar_[i] * std::conj(afcWidePrev_)));
            afcWidePow_ += std::norm(nar_[i]);
            afcWidePrev_ = nar_[i];
        }
        nar_[i] = chan_.step(nar_[i]);
        p += std::norm(nar_[i]);
    }
    float db = 10.f * std::log10(p / std::max<size_t>(m, 1) + 1e-12f);
    signalDb_.store(db);
    if (demod_ == Demod::NFM) sqNoiseWindow(m);
    afcUpdate(m);
    if (vdl2On_.load(std::memory_order_relaxed)) vdl2.feed(nar_.data(), m);
    if (iqSink_) iqSink_(nar_.data(), m);
    if (voiceIqSink_) voiceIqSink_(nar_.data(), m);

    // squelch with 3 dB hysteresis and, in NFM, AM and AM-Sync, a hang time: a dip under the
    // threshold (a carrier fading as its source moves) closes only once it lasted kSqHang. Only
    // where the carrier can be told from noise: with a threshold close to the noise floor, noise
    // alone crosses it again and again and would keep a hang from ever ending. A carrier that is
    // gone closes at once, so the tail after a transmission stays about as it was: the level lies
    // kSqDropDb under the threshold, or
    //   NFM: the discriminator noise shows no quieting for kSqGoneWins windows (67 ms), or for one
    //        with the level kSqStepNfmDb under its own recent level (sqRef_, ~150 ms). A level step
    //        alone is no proof there: a weak carrier fading fast (Rayleigh, walking or driving at
    //        446 MHz) drops 5 dB and more in a block, yet still quiets the discriminator;
    //   AM, AM-Sync: the detector's last 50 ms show no carrier (quality under 0.5), or the level
    //        falls kSqStepDb or more under its own recent level in a block or two.
    // USB, LSB, CW and DSB close at the first block under the threshold, as before.
    float sq = squelchDb_.load();
    bool open = sqOpen_.load();
    if (!open) {
        if (db > sq + 1.5f) {
            open = true;
            sqBelow_ = 0;
            sqRef_ = db;
            // the windows so far held the noise before the carrier: start counting afresh, or a
            // call that begins in a fade would close in its first syllable
            sqHf_ = 0;
            sqHfN_ = sqNoiseWins_ = 0;
        }
    } else {
        if (db >= sq - 1.5f) {
            sqBelow_ = 0;
        } else if (det_.kind() == SignalDetector::kNone) {
            open = false;
        } else {
            sqBelow_ += (int64_t)m;
            bool gone = db < sq - 1.5f - kSqDropDb;
            if (demod_ == Demod::NFM)
                gone = gone || sqNoiseWins_ >= kSqGoneWins || (sqNoiseWins_ >= 1 && db < sqRef_ - kSqStepNfmDb);
            else
                gone = gone || det_.quality() < 0.5f || db < sqRef_ - kSqStepDb;
            if (gone || sqBelow_ >= kSqHang) open = false;
        }
        sqRef_ += (float)m / ((float)m + 0.15f * kAudioRate) * (db - sqRef_);
    }
    sqOpen_.store(open);

    const float nfmScale = (float)kAudioRate / (2 * kPi * 5000.f) * 0.5f;
    const float nfmGain = nfmAudioGain_.load(std::memory_order_relaxed);  // speaker only (setNfmDeviation)
    const bool tap = tapOn_.load() && demod_ == Demod::NFM;
    if (tap && tapIn_.size() < m) tapIn_.resize(m);
    const bool muted = audioMuted_.load();
    const bool digitalVoice = dmrOn_.load() || dpmrOn_.load() || nxdnOn_.load() || sigSink_ || voiceIqSink_ || autoOn;
    // tone squelch: decided per block (the detector itself works in 0.1 s steps)
    const int tm = demod_ == Demod::NFM ? toneMode_.load() : 0, tv = toneValue_.load();
    // DCS: the same bit stream has two names (023 inverted = 047 normal), the detector knows one
    const bool dcsMine = tm == 2 && tone_.dcs() != 0 && tone_.dcs() == tone_.dcsName(tv);
    const bool toneOk = (tm == 0 || (tm == 1 && tone_.ctcss() == tv) || dcsMine) &&
                        !(demod_ == Demod::NFM && callClosed_.load());  // selcall/DTMF squelch
    tone_.setCarrier(open);  // the speaker closes with the carrier at once (below); this ends the long tone hold
    // with the carrier squelch fully open: no quieting of the discriminator noise means no carrier,
    // and the tone hold must not live on in it
    tone_.setQuiet(det_.lastMetric() >= 1.5f);  // dB of quieting; receiver noise alone gives 0-1 dB
    const bool sonde = (sondeOn_.load() || digitalVoice || discSink_) && demod_ == Demod::NFM;
    const bool tapRaw = audioTapRaw_.load(std::memory_order_relaxed);
    sondeBuf_.clear();
    const bool cwDec = cwOn_.load(std::memory_order_relaxed) && demod_ == Demod::CW;
    cwBuf_.clear();
    const bool ssb = ssbVoice_ && (demod_ == Demod::USB || demod_ == Demod::LSB);
    ssbBuf_.clear();
    for (size_t i = 0; i < m; i++) {
        cf x = nar_[i];
        float y = 0, pre = 0;  // pre: before the AGC (raw audio tap)
        switch (demod_) {
            case Demod::NFM: {
                cf d = x * std::conj(lastNfm_);
                lastNfm_ = x;
                float disc = fastAtan2(d.imag(), d.real()) * nfmScale;
                if (!std::isfinite(disc)) disc = 0.f;  // once for every decoder behind the taps
                if (tap) tapIn_[i] = disc;  // unsquelched, not DC-blocked
                if (sonde) sondeBuf_.push_back(disc);
                det_.feedFm(disc * 10000.f);  // nfmScale: 1.0 = 10 kHz
                tone_.feed(disc);
                y = pre = dc_.step(disc);
                if (toneMode_.load(std::memory_order_relaxed) != 0) y = highpass(highpass(y, hp1_), hp2_);
                break;
            }
            // envelope detector
            case Demod::AM:
                det_.feedAm(x);
                pre = dc_.step(std::abs(x));
                y = agc(pre);
                break;
            // the complex sideband filter already removed the other side: real part = audio
            case Demod::USB:
            case Demod::LSB:
                pre = x.real();
                if (ssb) ssbBuf_.push_back(pre);
                y = agc(pre);
                break;
            case Demod::CW: {
                cf t = x;
                bfo_.mix(&t, 1);
                pre = t.real();
                if (cwDec) cwBuf_.push_back(pre);  // true level: the AGC would lift the noise in the gaps
                y = agc(pre);
                break;
            }
            case Demod::SAM:
            case Demod::DSB: {
                if (demod_ == Demod::SAM) det_.feedAm(x);
                // Carrier PLL with frequency-lock assist: rotate the signal onto the real axis, the
                // real part is then the audio. Immune to the selective fading that distorts
                // envelope AM on shortwave. DSB (suppressed carrier) works on the squared signal
                // (Costas principle), which removes the sign of the modulation.
                cf lo(std::cos(samPhase_), -std::sin(samPhase_));
                cf b = x * lo;
                samAmp_ += 0.002f * (std::abs(b) - samAmp_);
                float amp = std::max(samAmp_, 1e-6f);
                float pe, fe;
                if (demod_ == Demod::SAM) {
                    pe = b.imag() / amp;                       // ~ carrier/amp * sin(phase error)
                    cf d = b * std::conj(samPrev_);
                    fe = fastAtan2(d.imag(), d.real());       // residual frequency
                    samPrev_ = b;
                } else {
                    cf b2 = b * b;
                    pe = 0.5f * b2.imag() / (amp * amp);
                    cf d = b2 * std::conj(samPrev_);
                    fe = 0.5f * fastAtan2(d.imag(), d.real());
                    samPrev_ = b2;
                }
                pe = std::clamp(pe, -1.f, 1.f);
                fe = std::clamp(fe, -0.1f, 0.1f);
                samFreq_ = std::clamp(samFreq_ + 1e-4f * pe + 2e-4f * fe, -0.2f, 0.2f);  // ±1.5 kHz
                samPhase_ += samFreq_ + 0.02f * pe;
                if (samPhase_ > kPi) samPhase_ -= 2 * kPi;
                if (samPhase_ < -kPi) samPhase_ += 2 * kPi;
                pre = dc_.step(b.real());
                y = agc(pre);
                break;
            }
            default:
                break;
        }
        if (audioTapOn_.load(std::memory_order_relaxed)) audioTapTmp_.push_back(tapRaw ? pre : y);  // decoders get it unfiltered
        y = nr_.step(y);
        if (demod_ == Demod::NFM) y *= nfmGain;
        if (!open || muted || !toneOk) y = 0;
        stereoOut_[2 * i] = y;
        stereoOut_[2 * i + 1] = y;
    }
    samplesIn_ += (int64_t)m;
    if (demod_ == Demod::NFM) {
        heardCtcss_.store(tone_.ctcss());
        // under the name that is set when it is that code's bit stream ("Empfangen: D047N", not its twin D023I)
        const int hd = tone_.dcs();
        heardDcs_.store(tm == 2 && hd != 0 && hd == tone_.dcsName(tv) ? tv : hd);
    }
    // the automatic voice choice: a carrier is there when the squelch is open and the signal detector
    // sees one; right after the detector started afresh (a new channel filter) and before its first
    // decision, when the squelch's noise windows have not seen it go
    const bool autoCarrier = autoOn && open && (det_.present() || (det_.seq() == detResetSeq_ && sqNoiseWins_ == 0));
    if (digitalVoice) {
        // digital voice replaces the (noise of the) FM audio; the squelch mutes weak signals, the
        // decoder keeps running so the call list still shows who talks. The automatic choice may
        // find analogue FM only: then the FM audio stays, while the carrier is there and this very
        // block's discriminator is quieted (no burst of noise at the end of a call)
        if (voiceTmp_.size() < m) voiceTmp_.resize(m);
        voiceOut_.pull(voiceTmp_.data(), m);
        bool fmPlays = autoCarrier && autoFm_ && autoFm_();
        if (fmPlays) {
            double hf = 0;
            for (float d : sondeBuf_) {
                const float hz = d * 10000.f;  // nfmScale: 1.0 = 10 kHz
                autoHfLp_ += 0.65f * (hz - autoHfLp_);  // as the squelch's noise windows: above ~8 kHz
                hf += (double)(hz - autoHfLp_) * (hz - autoHfLp_);
            }
            const double rms = std::sqrt(hf / (double)std::max<size_t>(sondeBuf_.size(), 1));
            fmPlays = 20 * std::log10(0.3 * std::max(bandwidth_, 1000) / 2 / (rms + 1e-3)) >= kAutoFmQuietDb;
        }
        // a radio that sends in one of four timeslots (TETRA Direct Mode) is off for 42 ms in between
        if (open) voiceOpenAt_ = samplesIn_;
        const bool on = samplesIn_ - voiceOpenAt_ < kAudioRate * 8 / 100;
        if (!fmPlays)
            for (size_t i = 0; i < m; i++) stereoOut_[2 * i] = stereoOut_[2 * i + 1] = on ? voiceTmp_[i] : 0.f;
        if (samplesIn_ - dmrLastVoice_ > kAudioRate) dmrPlaySlot_.store(0);
    }
    if (ssb && ssbVoice_(ssbBuf_.data(), ssbBuf_.size())) {
        if (voiceTmp_.size() < m) voiceTmp_.resize(m);
        voiceOut_.pull(voiceTmp_.data(), m);
        for (size_t i = 0; i < m; i++) stereoOut_[2 * i] = stereoOut_[2 * i + 1] = open && !muted ? voiceTmp_[i] : 0.f;
    }
    audio_.write(stereoOut_.data(), m);
    if (tap) feedTap(m);
    if (sonde && !sondeBuf_.empty()) {
        if (sondeOn_.load()) {
            this->sonde.feed(sondeBuf_.data(), sondeBuf_.size());
            dfm.feed(sondeBuf_.data(), sondeBuf_.size());
            m10.feed(sondeBuf_.data(), sondeBuf_.size());
            m20.feed(sondeBuf_.data(), sondeBuf_.size());
        }
        if (autoOn) {
            autoSink_(autoPre_.data(), nar_.data(), sondeBuf_.data(), sondeBuf_.size(), bandwidth_, autoCarrier);
        } else {
            if (dmrOn_.load()) dmr.feed(sondeBuf_.data(), sondeBuf_.size());
            if (dpmrOn_.load()) dpmr.feed(sondeBuf_.data(), sondeBuf_.size());
            if (nxdnOn_.load()) nxdn.feed(sondeBuf_.data(), sondeBuf_.size());
        }
        if (discSink_) discSink_(sondeBuf_.data(), sondeBuf_.size());
        if (sigSink_) sigSink_(sondeBuf_.data(), sondeBuf_.size());
    }
    if (!cwBuf_.empty()) cw.feed(cwBuf_.data(), cwBuf_.size());
    if (!audioTapTmp_.empty()) {
        audioTap_.write(audioTapTmp_.data(), audioTapTmp_.size());  // drops if the reader stalls
        audioTapTmp_.clear();
    }
}
