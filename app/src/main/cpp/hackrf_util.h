// SPDX-License-Identifier: GPL-2.0-or-later
// What Pocket Spectra needs to know of a HackRF One or a rad1o without libhackrf, so that the host
// tests can check it: USB IDs, sample rates and the decimation to the engine's rate, the gain
// table, the frequency correction. Used by HackRfSdr (hackrf_sdr.h).
#pragma once
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace hackrf {

constexpr uint16_t kVendor = 0x1d50;  // libhackrf: hackrf_usb_vid
constexpr uint16_t kJawbreaker = 0x604b, kHackRfOne = 0x6089, kRad1o = 0xcc15;
inline const char* name(uint16_t product) {
    return product == kHackRfOne ? "HackRF One" : product == kRad1o ? "rad1o" : product == kJawbreaker ? "Jawbreaker" : nullptr;
}

// Sample rates. The engine asks for the rate of each function (1.92 MS/s for the radio, 240 kS/s
// for Fokus, 250 kS/s for 433 MHz, 2.048 MS/s for DAB+, 2.4 MS/s for ADS-B and so on). The HackRF
// cannot run below 2 MS/s, and its only filter in front of the ADC (MAX2837) is no narrower than
// 1.75 MHz. So it runs at an integer multiple k of the asked rate, at least twice it and at least
// 2 MS/s, and Decimator below filters and takes every k-th sample: what the engine gets has no
// alias of a signal outside its band, at every rate, Fokus included (k = 9: 2.16 MS/s).
constexpr uint32_t kMinHwRate = 2000000, kMaxHwRate = 20000000;
// Television takes the samples as they are (k = 1, from kWideRate on): twice its rate does not
// exist, its signal fills the band, and its receivers have filters of their own.
constexpr uint32_t kWideRate = 6000000;
inline int factor(uint32_t rate) {
    if (rate == 0) return 0;
    if (rate >= kWideRate) return rate <= kMaxHwRate ? 1 : 0;
    const int k = std::max<int>(2, (int)((kMinHwRate + rate - 1) / rate));
    return (uint64_t)rate * (uint64_t)k <= kMaxHwRate ? k : 0;  // 0: not possible
}
inline uint32_t hwRate(uint32_t rate) { return rate * (uint32_t)factor(rate); }

// Baseband filter (MAX2837) that libhackrf sets with a rate, hackrf_compute_baseband_filter_bw():
// the widest of its settings that is no wider than 75 % of the rate, at least the narrowest one.
// The wide rates have their signal up to the band's edges: 95 % (HackRfSdr sets that itself).
inline uint32_t filter(uint32_t rate, double share = 0.75) {
    static const uint32_t kBw[] = {1750000, 2500000, 3500000, 5000000, 5500000, 6000000, 7000000, 8000000,
                                   9000000, 10000000, 12000000, 14000000, 15000000, 20000000, 24000000, 28000000};
    const double want = share * rate;
    uint32_t r = kBw[0];
    for (uint32_t b : kBw) if (b <= want) r = b;
    return r;
}

// Gain: three stages, LNA 0-40 dB in 8 dB steps, VGA 0-62 dB in 2 dB steps and a 14 dB amplifier
// at the antenna. The engine knows one gain in tenths of a dB: the table runs from 0 to 116 dB in
// 2 dB steps. The LNA comes first, as far as it goes (the front stages set the noise figure),
// the VGA makes up the rest; the amplifier only for the top entries, above 102 dB, as it is the
// easiest to overload (off by default).
struct Gain { int lna = 0, vga = 0; bool amp = false; int db() const { return lna + vga + (amp ? 14 : 0); } };
inline Gain gainFor(int db) {
    Gain g;
    db = std::max(0, std::min(116, db & ~1));
    if (db > 102) { g.amp = true; db -= 14; }
    g.lna = std::min(40, db / 8 * 8);
    g.vga = db - g.lna;  // at most 62: 102 - 40
    return g;
}
inline std::vector<int> gains() { std::vector<int> r; for (int db = 0; db <= 116; db += 2) r.push_back(db * 10); return r; }
// The nearest entry to a value in tenths of a dB
inline Gain gainNear(int tenthDb) { return gainFor((int)std::lround(tenthDb / 20.0) * 2); }
// The HackRF has no automatic gain of its own: "the tuner's AGC" (Engine::setGain(-1)) is this
// fixed middle setting (LNA 16, VGA 20 dB, amplifier off, as hackrf_transfer starts). The app's
// own gain control (AutoGain.kt) moves through the table above instead.
inline Gain autoGain() { Gain g; g.lna = 16; g.vga = 20; return g; }

// Frequency correction: libhackrf has no ppm setter. Read as rtl-sdr does (the crystal runs ppm
// fast), the HackRF is asked for hz / (1 + ppm 1e-6), so that it lands on hz. Its sample clock
// comes from the same crystal, so the rate is corrected the same way (as librtlsdr does).
inline uint64_t tuneHz(uint64_t hz, int ppm) { return (uint64_t)std::llround((double)hz / (1.0 + ppm * 1e-6)); }
inline double rateHz(uint32_t rate, int ppm) { return (double)rate / (1.0 + ppm * 1e-6); }

// Low-pass filter and decimation by k from the HackRF's rate to the engine's, with the signed
// 8-bit I/Q of the HackRF in and the unsigned 8-bit I/Q of an RTL stick out.
//  - Kaiser-windowed sinc, cut at half the output rate. Flat (+-0.05 dB) up to kPass of the output
//    rate from the centre; from kStop on at least kStopDb down, so whatever folds onto the band
//    within +-kPass of the output rate is at least kStopDb below (in the edges, between kPass and
//    half the rate, it may be less: an RTL stick's own filter has such edges too).
//  - The HackRF's own line at its centre (zero IF: the leakage of its LO) is taken off before the
//    filter: the mean of each transfer, followed with a time constant of about ten transfers
//    (0.3 to 1.3 s). Nothing that moves is touched.
//  - Out: floor(y + 128), so the mean of the output sits at 127.5, the engine's zero.
//  - The share of clipped ADC values (-128, 127) is counted at the input, before the filter took
//    away what clipped outside the band (see Engine::takeLevel).
class Decimator {
public:
    static constexpr double kPass = 0.42, kStop = 0.58, kStopDb = 60;
    void setup(int k) {
        k_ = std::max(1, k);
        phase_ = 0;
        pos_ = 0;
        dcSet_ = false;
        dcI_ = dcQ_ = 0;
        if (k_ == 1) { h_.assign(1, 1.f); n_ = 1; }
        else {
            // Kaiser: beta and length for kStopDb over the transition kPass..kStop (of the output rate)
            const double a = kStopDb + 2, beta = 0.1102 * (a - 8.7);  // 2 dB to spare: the length formula is an estimate
            const double dw = 2 * M_PI * (kStop - kPass) / k_;
            int n = (int)std::ceil((a - 7.95) / (2.285 * dw)) + 1;
            n |= 1;  // odd: symmetric about one tap
            n_ = n;
            h_.resize((size_t)n);
            const double fc = 0.5 / k_, mid = 0.5 * (n - 1);
            double sum = 0;
            for (int i = 0; i < n; i++) {
                const double t = i - mid, r = t / mid;
                const double s = t == 0 ? 2 * fc : std::sin(2 * M_PI * fc * t) / (M_PI * t);
                const double w = i0(beta * std::sqrt(std::max(0.0, 1 - r * r))) / i0(beta);
                h_[(size_t)i] = (float)(s * w);
                sum += s * w;
            }
            for (auto& v : h_) v = (float)(v / sum);  // gain 1 at the centre
        }
        hi_.assign(2 * (size_t)n_, 0.f);
        hq_.assign(2 * (size_t)n_, 0.f);
    }
    int factor() const { return k_; }
    int taps() const { return n_; }
    const std::vector<float>& coefficients() const { return h_; }
    // Adds clipped values and values seen to the counters (Engine's, see SdrDevice::setLevelTap).
    void setTap(std::atomic<uint64_t>* clipped, std::atomic<uint64_t>* seen) { clipped_ = clipped; seen_ = seen; }
    // n bytes of int8 I/Q (n even) in; writes n / k bytes or fewer to out and returns their number.
    size_t process(const int8_t* in, size_t n, uint8_t* out) {
        const size_t pairs = n / 2;
        if (!pairs) return 0;
        long si = 0, sq = 0;
        uint64_t clip = 0;
        for (size_t i = 0; i < pairs; i++) {
            const int a = in[2 * i], b = in[2 * i + 1];
            si += a; sq += b;
            clip += (a == -128 || a == 127) + (b == -128 || b == 127);
        }
        if (clipped_) clipped_->fetch_add(clip, std::memory_order_relaxed);
        if (seen_) seen_->fetch_add(2 * pairs, std::memory_order_relaxed);
        const float mi = (float)si / (float)pairs, mq = (float)sq / (float)pairs;
        if (!dcSet_) { dcI_ = mi; dcQ_ = mq; dcSet_ = true; }
        const float di = dcI_, dq = dcQ_;
        dcI_ += 0.1f * (mi - dcI_);
        dcQ_ += 0.1f * (mq - dcQ_);
        if (k_ == 1) {  // up to 20 MS/s: nothing but the offset, whole numbers
            const int oi = 128 - (int)std::lround(di), oq = 128 - (int)std::lround(dq);
            for (size_t i = 0; i < pairs; i++) {
                const int a = in[2 * i] + oi, b = in[2 * i + 1] + oq;
                out[2 * i] = (uint8_t)(a < 0 ? 0 : a > 255 ? 255 : a);
                out[2 * i + 1] = (uint8_t)(b < 0 ? 0 : b > 255 ? 255 : b);
            }
            return 2 * pairs;
        }
        size_t o = 0;
        const size_t n2 = (size_t)n_;
        const float* h = h_.data();
        for (size_t i = 0; i < pairs; i++) {
            const float x = (float)in[2 * i] - di, y = (float)in[2 * i + 1] - dq;
            hi_[pos_] = hi_[pos_ + n2] = x;
            hq_[pos_] = hq_[pos_ + n2] = y;
            if (++pos_ == n2) pos_ = 0;
            if (++phase_ < k_) continue;
            phase_ = 0;
            // the window from the oldest sample (pos_) on; the filter is symmetric
            const float* wi = &hi_[pos_];
            const float* wq = &hq_[pos_];
            float ai = 0, aq = 0;
            for (size_t j = 0; j < n2; j++) { ai += h[j] * wi[j]; aq += h[j] * wq[j]; }
            out[o++] = u8(ai);
            out[o++] = u8(aq);
        }
        return o;
    }
    static uint8_t u8(float v) {
        const float y = std::floor(v + 128.f);
        return (uint8_t)(y < 0.f ? 0.f : y > 255.f ? 255.f : y);
    }

private:
    static double i0(double x) {  // modified Bessel function of the first kind, order 0
        double s = 1, t = 1;
        for (int k = 1; k < 40; k++) { t *= (x / (2 * k)) * (x / (2 * k)); s += t; }
        return s;
    }
    int k_ = 1, n_ = 1, phase_ = 0;
    size_t pos_ = 0;
    std::vector<float> h_{1.f}, hi_, hq_;
    bool dcSet_ = false;
    float dcI_ = 0, dcQ_ = 0;
    std::atomic<uint64_t>* clipped_ = nullptr;
    std::atomic<uint64_t>* seen_ = nullptr;
};

}  // namespace hackrf
