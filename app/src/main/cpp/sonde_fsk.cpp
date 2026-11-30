// SPDX-License-Identifier: GPL-2.0-or-later
// Manchester FSK receiver and Meteomodem checksum, see sonde_fsk.h.
#include "sonde_fsk.h"
#include <algorithm>
#include <cmath>
#include <cstring>

ManchesterRx::ManchesterRx(double sampleRate, double symbolRate, const char* header, float threshold)
    : sym_(sampleRate / symbolRate), thr_(threshold) {
    int ones = 0;
    for (const char* p = header; *p && hdr_.size() < 64; p++) {
        hdr_.push_back(*p == '1' ? 1 : -1);
        ones += *p == '1';
    }
    // energy of the mean-free header pattern
    const double n = (double)hdr_.size(), mean = (2.0 * ones - n) / n;
    hdrNorm_ = n * (1 - mean * mean);
    // history: the header, the wait for the best correlation and a few bits
    size_t need = (size_t)((hdr_.size() + 24) * sym_) + 16, size = 64;
    while (size < need) size *= 2;
    sum_.assign(size, 0.0);
    mask_ = size - 1;
    pts_.resize(hdr_.size() + 1);
    reset();
}

void ManchesterRx::reset() {
    std::fill(sum_.begin(), sum_.end(), 0.0);
    now_ = 0;
    acc_ = 0;
    pending_ = wantNext_ = inFrame_ = headerDue_ = false;
    last_ = level_ = 0;
    sign_ = 1;
}

double ManchesterRx::at(double t) const {
    const double f = std::floor(t);
    const int64_t k = (int64_t)f;
    const double a = sum_[(size_t)k & mask_], b = sum_[(size_t)(k + 1) & mask_];
    return a + (t - f) * (b - a);
}

void ManchesterRx::push(float x) {
    if (!std::isfinite(x)) x = 0;
    acc_ += x;
    now_++;
    sum_[(size_t)now_ & mask_] = acc_;
    // keep the running sum small: only differences are used
    if (std::fabs(acc_) > 1e9) {
        for (double& v : sum_) v -= acc_;
        acc_ = 0;
    }
    search();
}

// Correlation of the last symbols with the header. The best value within the next symbols after
// the threshold was passed is the header. The search goes on during a frame: a clearly better
// header replaces a frame that began with a weak one (noise looks like a header now and then).
void ManchesterRx::search() {
    const int n = (int)hdr_.size();
    if (now_ < (int64_t)(n * sym_) + 2) return;
    for (int j = 0; j <= n; j++) pts_[j] = at((double)now_ - j * sym_);
    const double mean = (pts_[0] - pts_[n]) / n;
    double corr = 0, energy = 0;
    for (int k = 0; k < n; k++) {
        const double v = pts_[n - k - 1] - pts_[n - k] - mean;  // symbol k, oldest first
        corr += hdr_[k] * v;
        energy += v * v;
    }
    const double r = corr / std::sqrt(hdrNorm_ * energy + 1e-30);
    if (wantNext_) {
        bestNext_ = r;
        wantNext_ = false;
    }
    if (std::fabs(r) >= thr_ && (!pending_ || std::fabs(r) > std::fabs(best_))) {
        pending_ = wantNext_ = true;
        best_ = r;
        bestPrev_ = last_;
        bestNext_ = r;
        bestAt_ = now_;
    }
    last_ = r;
    if (!pending_ || now_ - bestAt_ < (int64_t)(6 * sym_) + 1) return;
    pending_ = false;
    if (inFrame_ && std::fabs(best_) < quality_ + 0.1) return;
    quality_ = std::fabs(best_);
    // peak between the samples: parabola through the three values around the best one
    sign_ = best_ > 0 ? 1 : -1;
    const double a = sign_ * bestPrev_, b = sign_ * best_, c = sign_ * bestNext_;
    const double den = a - 2 * b + c;
    const double frac = den < -1e-9 ? std::clamp(0.5 * (a - c) / den, -0.5, 0.5) : 0.0;
    t0_ = (double)bestAt_ + frac;
    inFrame_ = headerDue_ = true;
    level_ = 0;
}

ManchesterRx::Event ManchesterRx::next(float& soft) {
    if (!inFrame_) return kNone;
    if (headerDue_) {
        headerDue_ = false;
        return kHeader;
    }
    const double end = t0_ + 2 * sym_;
    if ((double)now_ < end + 1) return kNone;
    const double a = at(t0_), m = at(t0_ + sym_), b = at(end);
    const double s = (b - m) - (m - a);
    // Bit clock: a window of one symbol around the middle of the bit holds as much of the first
    // half as of the second when the clock is right. (b - a) / 2 takes the frequency offset out.
    const double w = at(t0_ + 1.5 * sym_) - at(t0_ + 0.5 * sym_) - 0.5 * (b - a);
    level_ = level_ == 0 ? std::fabs(s) : level_ + 0.1 * (std::fabs(s) - level_);
    const double late = std::clamp((s > 0 ? w : -w) / (level_ + 1e-30), -0.5, 0.5);
    t0_ = end - 0.15 * sym_ * late;
    soft = (float)(sign_ * s);
    return kBit;
}

const char MeteomodemRx::kHeader[33] = "10011001100110010100110010011001";

// Per byte: the old low byte moves up; the new low byte mixes the rotated data byte with the
// old checksum.
uint16_t meteomodemCheck(const uint8_t* p, size_t n, uint16_t c) {
    for (size_t i = 0; i < n; i++) {
        uint8_t b = (uint8_t)((p[i] >> 1) | (p[i] << 7));
        b ^= b >> 2;
        // low 6 bits kept, bits 6 and 7 = parity of the even and of the odd ones among them
        uint8_t t = c & 0x3F;
        t |= (uint8_t)((((c ^ (c >> 2) ^ (c >> 4)) & 1) << 6) | ((((c >> 1) ^ (c >> 3) ^ (c >> 5)) & 1) << 7));
        uint8_t s = (uint8_t)(c >> 7);
        s ^= s >> 2;
        c = (uint16_t)((c << 8) | (uint8_t)(b ^ t ^ s));
    }
    return c;
}
