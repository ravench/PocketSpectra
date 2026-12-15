// SPDX-License-Identifier: GPL-2.0-or-later
// Pager wideband: several NFM channels out of the one stick window at once. Each channel is
// mixed to 0 Hz from the full input, decimated to 48 kHz, FM-demodulated and handed to its own
// multimon-ng as the same 22050 Hz s16 discriminator stream the single-channel tap writes
// (AnalogRx::setPcmTap). Fed by AnalogRx with the raw input before its own NCO.
#pragma once
#include "common.h"
#include "dsp.h"
#include "fifo_writer.h"
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

class MultiNfm {
public:
    static constexpr int kChannelRate = 48000;
    static constexpr int kTapRate = 22050;
    static constexpr int kMaxChannels = 8;
    // Channels as absolute frequencies with one FIFO each; empty lists stop all.
    void set(const std::vector<int64_t>& hz, const std::vector<std::string>& fifos);
    bool active() const { return on_.load(std::memory_order_relaxed); }
    // [x]: n input samples at [rate] around the stick centre [center]
    void process(const cf* x, size_t n, int64_t center, int rate);
    // per channel: carrier level (dB, -200 = outside the window, not decoded)
    std::vector<float> levels();
    // bytes each channel dropped because its multimon-ng did not read fast enough
    std::vector<uint64_t> dropped();
private:
    struct Channel {
        int64_t hz = 0;
        double off = 1e18;       // offset the decimators were set up for
        int rate = 0;
        bool inside = false;
        dsp::Nco nco;
        dsp::DecimatorC d1, d2;
        dsp::DecimatorR lp;
        cf last{1.f, 0.f};
        float dc = 0, prev = 0;
        double phase = 0;
        float levelDb = -200;
        double pw = 0;
        size_t pwN = 0;
        FifoWriter fifo;
        std::vector<cf> buf, mid, nar;
        std::vector<float> disc, filt;
        std::vector<int16_t> out;
    };
    void setup(Channel& c, double off, int rate);
    void run(Channel& c, const cf* x, size_t n);
    std::mutex mtx_;
    std::vector<std::unique_ptr<Channel>> ch_;
    std::atomic<bool> on_{false};
};
