// SPDX-License-Identifier: GPL-2.0-or-later
// TETRA Direct Mode burst recogniser, see tetra_dmo.h.
#include "tetra_dmo.h"
#include <algorithm>
#include <cmath>

// EN 300 396-2 V1.4.1 clause 9.4.3.3.3 (equations 61-64) and 9.4.3.3.4 (65, 66)
const uint8_t TetraDmoDetector::kP1[12] = {0,0,1,1,0,0,1,0,0,0,1,1};
const uint8_t TetraDmoDetector::kP2[12] = {1,0,0,1,1,0,1,0,1,0,0,1};
const uint8_t TetraDmoDetector::kP3[12] = {0,0,0,1,0,1,0,0,0,1,1,1};
const uint8_t TetraDmoDetector::kNormal1[22] = {1,1,0,1,0,0,0,0,1,1,1,0,1,0,0,1,1,1,0,1,0,0};
const uint8_t TetraDmoDetector::kNormal2[22] = {0,1,1,1,1,0,1,0,0,1,0,0,0,0,1,1,0,1,1,1,1,0};
const uint8_t TetraDmoDetector::kSyncSeq[38] = {1,1,0,0,0,0,0,1,1,0,0,1,1,1,0,0,1,1,1,0,1,0,0,1,1,1,0,0,0,0,0,1,1,0,0,1,1,1};

namespace {
constexpr int kTrainEnd = 125;     // 0-based symbol of the last training symbol (bits 251-252)
constexpr float kTrainMin = 0.75f; // DSB: synchronization training sequence
constexpr float kFcMin = 0.75f;    // DSB: frequency correction field
constexpr float kPreMin = 0.6f;    // preamble (5 known steps)
constexpr float kNormalMin = 0.8f; // DNB: normal training sequence (11 steps)
constexpr int kSlot = TetraDmoDetector::kSlotSyms * TetraDmoDetector::kSps;  // 1020 samples at 72 kHz
constexpr float kMinLevel = 0.25f; // DNB: at least this share of the power of the bursts taken (-6 dB)
constexpr int kWindow = 3;         // samples either side of the slot timing a DNB is looked for at
constexpr long long kAnchorAge = 10LL * 72000;  // slot timing kept this long after the last burst
}

TetraDmoDetector::Pattern TetraDmoDetector::make(const uint8_t* bits, int firstSym, int nSyms, bool skipFirst) {
    Pattern p;
    for (int k = skipFirst ? 1 : 0; k < nSyms; k++) {
        p.sym.push_back(firstSym + k);
        const float a = (float)(dphi(bits[2 * k], bits[2 * k + 1]) * M_PI / 4);
        p.w.emplace_back(std::cos(a), -std::sin(a));  // conjugate of the expected step
    }
    return p;
}

void TetraDmoDetector::reset() {
    // DSB: P3 at symbols 0-5 (the step into symbol 0 comes from the ramp: not known), the frequency
    // correction at 7-46, the training at 107-125; DNB: P1/P2 at 0-5, the training at 115-125
    static const uint8_t fc[80] = {1,1,1,1,1,1,1,1, 0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,
                                   0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0, 1,1,1,1,1,1,1,1};
    y_ = make(kSyncSeq, 107, 19, false);
    fc_ = make(fc, 7, 40, false);
    p3_ = make(kP3, 0, 6, true);
    n1_ = make(kNormal1, 115, 11, false);
    n2_ = make(kNormal2, 115, 11, false);
    p1_ = make(kP1, 0, 6, true);
    p2_ = make(kP2, 0, 6, true);
    x_.assign(kRing, cf(0, 0));
    d_.assign(kRing, cf(0, 0));
    out_ = 0;
    prev_ = cf(0, 0);
    in_ = 0;
    candR_ = 0;
    candAt_ = -1;
    anchor_ = -1;
    level_ = 0;
    dnbCand_ = -1;
    dnbBest_ = 0;
    dnbBestAt_ = -1;
    st_ = Stats();
}

float TetraDmoDetector::corr(const Pattern& p, long long end) const {
    const long long first = end - (long long)kSps * (kTrainEnd - p.sym.front());
    if (first < kSps || out_ - first >= kRing) return 0;
    // the phase steps alone, each of the same weight: one strong sample (a click, the edge of a
    // pulse) must not make any pattern fit
    cf acc(0, 0);
    for (size_t k = 0; k < p.sym.size(); k++) {
        const cf d = d_[(size_t)((end - (long long)kSps * (kTrainEnd - p.sym[k])) & (kRing - 1))];
        const float m = std::abs(d);
        if (m > 1e-20f) acc += d / m * p.w[k];
    }
    return std::abs(acc) / (float)p.sym.size();
}

float TetraDmoDetector::power(const Pattern& p, long long end) const {
    float e = 0;
    for (int s : p.sym) e += std::norm(x_[(size_t)((end - (long long)kSps * (kTrainEnd - s)) & (kRing - 1))]);
    return e / (float)p.sym.size();
}

bool TetraDmoDetector::aligned(long long i) const {
    if (anchor_ < 0 || i - anchor_ > kAnchorAge) return false;
    const long long k = (i - anchor_ + kSlot / 2) / kSlot;
    return k >= 1 && std::llabs(i - (anchor_ + k * kSlot)) <= kWindow;
}

void TetraDmoDetector::step(long long i) {
    auto taken = [&](long long at, bool dsb) {
        (dsb ? st_.dsbs : st_.dnbs)++;
        const float p = power(dsb ? y_ : n1_, at);
        level_ = level_ <= 0 ? p : level_ + 0.25f * (p - level_);
        st_.lastAt = (long long)std::llround((double)at * 2.0 / 3.0);
        anchor_ = at;
        if (sink_) sink_(at);
    };
    // DSB: the peak of the training correlation, then the frequency correction and P3 at it
    const float r = corr(y_, i);
    if (r > kTrainMin && (candAt_ < 0 || r > candR_)) {
        candR_ = r;
        candAt_ = i;
    }
    if (candAt_ >= 0 && i - candAt_ > kWindow) {
        if (corr(fc_, candAt_) > kFcMin && corr(p3_, candAt_) > kPreMin) taken(candAt_, true);
        candAt_ = -1;
        candR_ = 0;
    }
    // DNB: only at the slot timing of a burst taken before (its own fixed fields are short)
    if (aligned(i)) {
        const float a = corr(n1_, i) * (corr(p1_, i) > kPreMin);
        const float b = corr(n2_, i) * (corr(p2_, i) > kPreMin);
        // and about the power of the bursts taken: not noise in an empty timeslot
        const float best = power(n1_, i) > kMinLevel * level_ ? std::max(a, b) : 0.f;
        if (best > dnbBest_) { dnbBest_ = best; dnbBestAt_ = i; }
        dnbCand_ = i;
    } else if (dnbCand_ >= 0) {
        if (dnbBest_ > kNormalMin && dnbBestAt_ != anchor_) taken(dnbBestAt_, false);
        dnbCand_ = -1;
        dnbBest_ = 0;
        dnbBestAt_ = -1;
    }
    if (anchor_ >= 0 && i - anchor_ > kAnchorAge) anchor_ = -1;
}

void TetraDmoDetector::feed(const cf* x, size_t n) {
    // 48 -> 72 kHz by linear interpolation: output j lies at input time 2j/3
    auto at = [&](long long k) { return k < in_ ? prev_ : x[k - in_]; };
    const long long end = in_ + (long long)n;
    while (true) {
        const double t = (double)out_ * 2.0 / 3.0;
        const long long k = (long long)t;
        if (k + 1 >= end) break;
        const float f = (float)(t - (double)k);
        const cf s = at(k) * (1.f - f) + at(k + 1) * f;
        const size_t j = (size_t)(out_ & (kRing - 1));
        x_[j] = s;
        d_[j] = s * std::conj(x_[(size_t)((out_ - kSps) & (kRing - 1))]);
        step(out_);
        out_++;
    }
    if (n) prev_ = x[n - 1];
    in_ = end;
    st_.samples = end;
}
