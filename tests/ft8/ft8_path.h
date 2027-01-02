// SPDX-License-Identifier: GPL-2.0-or-later
// Shared by ft8_test.cpp and ft8_file.cpp: an FT8/FT4 transmitter (messages packed and coded
// by ft8_lib's encoder, GFSK as in the protocol description) and the app's receive path:
// USB signal at 1.92 MS/s -> AnalogRx (USB) -> 48 kHz audio tap -> Ft8Rx (12 kHz, time slots,
// ft8_lib decoder), with a simulated wall clock.
#pragma once
#include "analog_rx.h"
#include "ft8_rx.h"
#include <cstdint>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <complex>
#include <functional>
#include <random>
#include <string>
#include <vector>
extern "C" {
#include <ft8/constants.h>
#include <ft8/encode.h>
#include <ft8/message.h>
}

typedef std::complex<float> cfl;
constexpr int kBaseRate = 48000;

// Adds one transmission to [base] (complex baseband at 48 kHz, 0 Hz = dial frequency):
// tone 0 at [f0] Hz, first symbol at [startS] seconds, amplitude [amp]. False: text not encodable.
inline bool addSignal(std::vector<cfl>& base, bool ft4, const std::string& text, double f0, double startS, double amp) {
    ftx_message_t msg;
    if (ftx_message_encode(&msg, nullptr, text.c_str()) != FTX_MESSAGE_RC_OK) return false;
    uint8_t tones[FT4_NN];
    const int nSym = ft4 ? FT4_NN : FT8_NN;
    if (ft4) ft4_encode(msg.payload, tones); else ft8_encode(msg.payload, tones);
    const int sps = (int)std::lround(kBaseRate * (ft4 ? FT4_SYMBOL_PERIOD : FT8_SYMBOL_PERIOD));
    const double bt = ft4 ? 1.0 : 2.0, k = M_PI * std::sqrt(2.0 / std::log(2.0));
    // frequency pulse of one symbol, three symbols long (Gaussian filtered rectangle)
    std::vector<double> pulse((size_t)(3 * sps));
    for (int i = 0; i < 3 * sps; i++) {
        const double t = (double)i / sps - 1.5;
        pulse[(size_t)i] = (std::erf(k * bt * (t + 0.5)) - std::erf(k * bt * (t - 0.5))) / 2;
    }
    // tone number over time: every symbol adds its pulse, the first and last one are extended
    std::vector<double> tone((size_t)((nSym + 2) * sps), 0.0);
    for (int s = -1; s <= nSym; s++) {
        const int v = tones[std::clamp(s, 0, nSym - 1)];
        for (int j = 0; j < 3 * sps; j++) {
            const long at = (long)(s * sps) + j;
            if (at >= 0 && at < (long)tone.size()) tone[(size_t)at] += v * pulse[(size_t)j];
        }
    }
    const long first = std::lround(startS * kBaseRate), n = (long)nSym * sps, ramp = sps / 8;
    double ph = 0;
    for (long i = 0; i < n; i++) {
        double env = 1;
        if (i < ramp) env = (1 - std::cos(M_PI * i / ramp)) / 2;
        if (n - 1 - i < ramp) env = (1 - std::cos(M_PI * (n - 1 - i) / ramp)) / 2;
        if (first + i >= 0 && first + i < (long)base.size()) base[(size_t)(first + i)] += std::polar((float)(amp * env), (float)ph);
        ph = std::fmod(ph + 2 * M_PI * (f0 + tone[(size_t)(i + sps)] * kBaseRate / sps) / kBaseRate, 2 * M_PI);
    }
    return true;
}

struct Slot {
    int64_t startMs;
    std::vector<Ft8Rx::Message> msgs;
    double decodeMs;
};

// The receive path of the app, fed with a complex baseband (48 kHz) put on a carrier: at the full
// input, or ([narrow]) at the narrow one of "Fokus" (240 kS/s, the carrier 50 kHz beside the
// centre) with the noise scaled to the same density.
struct RadioPath {
    static constexpr double kSigma = 0.1;  // noise per I and Q at the full input, full scale 1 (12.7 LSB)
    const double kFs, kOff, sigma;
    AudioOut ao;
    AnalogRx rx{ao};
    Ft8Rx ft8;
    std::mt19937 rng{11};
    double carrier = 0;
    uint64_t fed = 0;  // samples at kFs so far

    explicit RadioPath(int mode, bool narrow = false, int periodS = 0)  // mode: Ft8Rx::Mode
        : kFs(narrow ? AnalogRx::kNarrowRate : AnalogRx::kInputRate), kOff(narrow ? 50000 : 200000), sigma(kSigma * std::sqrt(kFs / AnalogRx::kInputRate)) {
        rx.setInputRate((int)kFs);
        rx.setOffset(kOff);
        rx.setDemod(Demod::USB, 3400);  // as Radio.startFt8()
        rx.setSquelch(-200);
        rx.setAudioTap(true);
        ft8.start(mode, periodS);
    }

    // Amplitude of a signal with [snrDb] in 2500 Hz against the noise of this path (the same at both inputs).
    static double amp(double snrDb) { return std::sqrt(std::pow(10.0, snrDb / 10) * 2 * kSigma * kSigma * 2500 / AnalogRx::kInputRate); }

    // Receives [base]; the wall clock shows [clockMs] at its first sample ([noise] off: clean signal).
    // Every finished slot is decoded at once and handed to [onSlot].
    void run(const std::vector<cfl>& base, int64_t clockMs, const std::function<void(const Slot&)>& onSlot, bool noise = true) {
        const int up = (int)(kFs / kBaseRate);  // x40 (x5), linear interpolation: its images are far outside the channel
        std::normal_distribution<float> nd(0.f, noise ? (float)sigma : 0.f);
        std::vector<uint8_t> buf;
        std::vector<float> tap(48000);
        const uint64_t fed0 = fed;
        for (size_t k = 0; k + 1 < base.size(); k++) {
            for (int u = 0; u < up; u++) {
                const float fr = (float)u / up;
                const cfl a = base[k] * (1 - fr) + base[k + 1] * fr;
                carrier += 2 * M_PI * kOff / kFs;
                if (carrier > 2 * M_PI) carrier -= 2 * M_PI;
                const cfl iq = a * std::polar(1.f, (float)carrier);
                buf.push_back((uint8_t)std::clamp(std::lround(127.5 + 127 * (iq.real() + nd(rng))), 0L, 255L));
                buf.push_back((uint8_t)std::clamp(std::lround(127.5 + 127 * (iq.imag() + nd(rng))), 0L, 255L));
                fed++;
            }
            if (buf.size() >= 65536 || k + 2 == base.size()) {
                rx.onSamples(buf.data(), buf.size());
                buf.clear();
                // like NativeSdr.ft8Pump(): everything the tap holds, stamped with the clock of now
                const size_t n = rx.readAudioTap(tap.data(), tap.size());
                const int64_t now = clockMs + (int64_t)((fed - fed0) * 1000 / (uint64_t)kFs);
                if (n && ft8.feed(tap.data(), n, now)) {
                    Slot s;
                    const auto t0 = std::chrono::steady_clock::now();
                    s.startMs = ft8.decode(s.msgs);
                    s.decodeMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
                    onSlot(s);
                }
            }
        }
    }
};
