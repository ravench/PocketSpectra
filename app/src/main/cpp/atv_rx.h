// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// Analogue television, receive only: amateur television in FM (23 cm and up) and in AM with
// negative modulation (the old broadcast norm, amateurs on 70 cm). The picture is made by Cvbs
// (cvbs.h), this class turns the samples into its video and plays the sound.
//
//  FM: the whole band of the HackRF (kWideRate) is one channel. Discriminator, de-emphasis after
//      ITU-R F.405-1 (625 or 525 lines), sound from a frequency modulated subcarrier at 5.5, 6.0,
//      6.5 or 4.5 MHz. No tuning error to correct: it is only an offset of the video. An RTL stick
//      is too narrow for it.
//  AM: vision carrier kAmBelowHz under the centre. The carrier is followed by a phase loop and
//      taken to zero, a filter with a slope through the carrier (+-0.75 MHz, Nyquist) evens out
//      the vestigial sideband, the real part is the video. Sound: the difference of the two
//      carriers, 5.5 (B/G), 6.0 (I), 6.5 (D/K) or 4.5 MHz (M), appears in the video itself.
//      With an RTL stick (kNarrowRate) about 1.8 MHz of the picture remain: black and white,
//      soft, no sound.
//
// Sound carriers are tried in turn until one is steady (FM: constant level); the narrow band
// around it is demodulated, 50 us (75 us for 4.5 MHz) de-emphasis, to 48 kHz.
#include "common.h"
#include "cvbs.h"
#include <atomic>
#include <condition_variable>
#include <deque>
#include <functional>
#include <thread>
#include <vector>

class AtvRx : public SampleSink {
public:
    static constexpr int kWideRate = 16000000;     // HackRF
    static constexpr int kNarrowRate = 2400000;    // RTL stick (AM only)
    static constexpr int kAmBelowHz = 2250000;     // the vision carrier in the wide band: 1.25 MHz of
                                                   // sideband below it, sound at 6.5 above
    static constexpr int kAmBelowNarrowHz = 700000;
    static constexpr int kAudioRate = 48000;
    static int amBelow(int rate) { return rate >= 12000000 ? kAmBelowHz : kAmBelowNarrowHz; }

    AtvRx() { setup(kWideRate, true); }
    // Between streams only (the engine's mode change).
    void setup(int rate, bool fm);
    void setDeemphasis(bool on) { deemph_.store(on); }
    // The picture on a thread of its own: demodulation and picture each take about a third of a
    // phone's fast core. stopThread() before setup().
    void startThread();
    void stopThread();
    ~AtvRx() override { stopThread(); }
    void onSamples(const uint8_t* cu8, size_t nBytes) override;
    void process(const cf* z, size_t n);

    Cvbs video;
    bool fm() const { return fm_; }
    int rate() const { return fs_; }
    // The sound carrier found, in Hz above the picture's; 0: none.
    int soundHz() const { return soundHz_.load(); }
    // AM: where the carrier is, against where it should be
    float carrierHz() const { return offHz_.load(); }
    // Stereo pairs at kAudioRate
    std::function<void(const float*, size_t)> onAudio;

private:
    void discriminate(const cf* z, size_t n);
    void coherent(const cf* z, size_t n);
    void sound();
    void pictureFilter(int sound);
    struct Sub { int hz = 0, period = 0; std::vector<float> c, s; };

    void picture(const std::vector<float>& v);
    std::thread th_;
    std::mutex qm_;
    std::condition_variable qc_;
    std::deque<std::vector<float>> q_;
    std::vector<std::vector<float>> spare_;
    bool run_ = false;

    int fs_ = kWideRate;
    bool fm_ = true;
    std::atomic<bool> deemph_{true};
    std::vector<cf> in_;
    std::vector<float> v_, f_;
    // FM
    cf last_{1, 0};
    float deX_ = 0, deY_ = 0;
    // AM
    double hz_ = 0;             // of the carrier in the band, as followed
    float phase_ = 0, pf_ = 0;  // phase of the next block, its turn per sample
    cf car_{};
    bool found_ = false;
    int lostN_ = 0;
    std::vector<cf> seek_, mix_;
    std::vector<float> hr_, hi_;  // the slope filter (complex), real output
    std::vector<float> xr_, xi_;
    // video low pass
    std::vector<float> lp_, lx_;
    int lpFor_ = 0;
    // sound
    std::vector<Sub> subs_;
    int sub_ = 0, tries_ = 0;
    std::atomic<int> soundHz_{0};
    std::atomic<float> offHz_{0};
    std::vector<float> sx_;     // video waiting for the sound's 64-sample windows
    size_t sAt_ = 0;            // samples taken, modulo the carrier's table
    std::vector<cf> nb_;        // 500 kS/s around the sound carrier
    std::vector<float> nt_, at_, ah_;
    cf sLast_{1, 0};
    float sDe_ = 0, level_ = 0, dcA_ = 0;
    double m1_ = 0, m2_ = 0;
    int mN_ = 0;
    double aPos_ = 0;
    std::vector<float> pcm_;
};
