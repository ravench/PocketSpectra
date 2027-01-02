// SPDX-License-Identifier: GPL-2.0-or-later
// Output stage for digital voice (DMR/dPMR/NXDN): 8 kHz speech frames from the codec -> 48 kHz audio.
//   - level control like DSD: the gain follows the loudest frame of the last 0.5 s (not every
//     single frame, which pumped and stepped at every 20 ms boundary), it falls at once when
//     speech gets louder and rises slowly, and it is ramped sample by sample across a frame, so
//     there is never a step in the waveform; quiet noise is not blown up (gain limit),
//   - 8 -> 48 kHz with a windowed-sinc polyphase filter (cut at 3.6 kHz) instead of linear
//     interpolation, whose images between 4 and 20 kHz made the speech sound harsh,
//   - a playout buffer: a DMR slot delivers 60 ms of speech every 60 ms in one piece, played
//     directly the buffer ran empty just before the next burst (small gaps = rough sound). Playing
//     starts once 120 ms are buffered and the buffer refills after a lost burst. At the end of a
//     transmission the rest is played when nothing new comes for 150 ms.
// Header only and without codec, so the host test checks the same code the app runs.
#pragma once
#include <algorithm>
#include <cmath>
#include <deque>
#include <vector>

class VoiceOut {
public:
    static constexpr int kUp = 6;            // 8 kHz -> 48 kHz
    static constexpr int kFrame = 160;       // 20 ms at 8 kHz
    static constexpr int kRate = 48000;
    static constexpr int kHalf = 12;         // filter half length in input samples
    static constexpr int kTaps = 2 * kHalf * kUp;
    static constexpr size_t kPrebuffer = kRate * 120 / 1000;
    static constexpr size_t kMaxQueue = kRate * 400 / 1000;
    static constexpr long kEndQuiet = kRate * 150 / 1000;
    static constexpr float kTarget = 0.5f;   // peak level of loud speech
    static constexpr float kMaxGain = kTarget / 200.f;  // mbelib speech peaks ~1000-4000

    VoiceOut() {
        // windowed sinc at 48 kHz, cut-off 3.6 kHz, gain kUp (zero stuffing loses that much)
        taps_ = design(kTaps, kUp, 3600);
        reset();
    }

    // Codecs that hand over more than 60 ms at once (FreeDV: up to 160 ms) need a longer buffer.
    void setPrebuffer(int ms) { prebuffer_ = (size_t)(kRate * ms / 1000); maxQueue_ = prebuffer_ * 10 / 3; }

    void reset() {
        q_.clear();
        hist_.assign(2 * kHalf, 0.f);
        std::fill(wideHist_.begin(), wideHist_.end(), 0.f);
        peaks_.assign(25, 0.f);
        peakIdx_ = 0;
        gain_ = kMaxGain * 0.1f;
        playing_ = false;
        emptied_ = false;
        quiet_ = kEndQuiet;
    }

    // One codec frame (160 samples at 8 kHz) in, 960 samples at 48 kHz into the queue.
    void push(const float* pcm) { push(pcm, kFrame, taps_, hist_, kUp); }
    // The same for 16 kHz speech (RADE): 320 samples in.
    void pushWide(const float* pcm) {
        if (wideTaps_.empty()) {
            wideTaps_ = design(2 * kHalf * kUp / 2, kUp / 2, 7200);
            wideHist_.assign(2 * kHalf, 0.f);
        }
        push(pcm, 2 * kFrame, wideTaps_, wideHist_, kUp / 2);
    }

private:
    static std::vector<float> design(int taps, int up, double cut) {
        std::vector<float> h((size_t)taps);
        const double fc = cut / kRate, mid = (taps - 1) / 2.0;
        for (int i = 0; i < taps; i++) {
            const double t = i - mid, s = std::fabs(t) < 1e-9 ? 2 * fc : std::sin(2 * M_PI * fc * t) / (M_PI * t);
            const double w = 0.42 - 0.5 * std::cos(2 * M_PI * i / (taps - 1)) + 0.08 * std::cos(4 * M_PI * i / (taps - 1));
            h[(size_t)i] = (float)(s * w * up);
        }
        return h;
    }
    void push(const float* pcm, int frame, const std::vector<float>& taps, std::vector<float>& hist, int up) {
        float peak = 1e-6f;
        for (int i = 0; i < frame; i++) peak = std::max(peak, std::fabs(pcm[i]));
        peaks_[peakIdx_] = peak;
        peakIdx_ = (peakIdx_ + 1) % (int)peaks_.size();
        float maxPeak = *std::max_element(peaks_.begin(), peaks_.end());
        float target = std::min(kTarget / maxPeak, kMaxGain);
        // louder: at once (within this frame's ramp); quieter: at most +10 % per frame
        float next = target < gain_ ? target : std::min(target, gain_ * 1.1f);
        for (int i = 0; i < frame; i++) {
            float g = gain_ + (next - gain_) * (float)(i + 1) / (float)frame;
            hist.erase(hist.begin());
            hist.push_back(pcm[i] * g);
            // polyphase: output k uses every up-th tap against the input history
            for (int k = 0; k < up; k++) {
                float y = 0;
                for (int j = 0; j < 2 * kHalf; j++) y += hist[2 * kHalf - 1 - j] * taps[j * up + k];
                q_.push_back(y);
            }
        }
        gain_ = next;
        if (emptied_ && quiet_ < kEndQuiet) underruns_++;  // the speech went on: that was a gap
        emptied_ = false;
        quiet_ = 0;
        if (q_.size() > maxQueue_) q_.erase(q_.begin(), q_.begin() + (long)(q_.size() - prebuffer_));  // too much delay
        if (!playing_ && q_.size() >= prebuffer_) playing_ = true;
    }

public:
    // n samples of output (zeros while buffering or silent). Returns true while speech plays.
    bool pull(float* out, size_t n) {
        // counted only up to kEndQuiet: nothing reads more, and 13 h of a digital voice mode
        // without a call would overflow a 32-bit long (armeabi-v7a)
        quiet_ = std::min(quiet_ + (long)std::min(n, (size_t)kEndQuiet), kEndQuiet);
        if (!playing_ && !q_.empty() && quiet_ >= kEndQuiet) playing_ = true;  // end of a short transmission
        size_t k = 0;
        if (playing_) {
            k = std::min(n, q_.size());
            std::copy(q_.begin(), q_.begin() + (long)k, out);
            q_.erase(q_.begin(), q_.begin() + (long)k);
            if (k < n) {
                playing_ = false;  // ran empty: wait for the buffer again
                emptied_ = true;   // a gap if more speech follows soon, else the end
            }
        }
        std::fill(out + k, out + n, 0.f);
        return k > 0;
    }

    size_t buffered() const { return q_.size(); }
    long underruns() const { return underruns_; }

private:
    std::vector<float> taps_, hist_, peaks_, wideTaps_, wideHist_;
    std::deque<float> q_;
    size_t prebuffer_ = kPrebuffer, maxQueue_ = kMaxQueue;
    int peakIdx_ = 0;
    float gain_ = 0;
    bool playing_ = false, emptied_ = false;
    long quiet_ = 0, underruns_ = 0;
};
