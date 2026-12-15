// SPDX-License-Identifier: GPL-2.0-or-later
#include "mpt1327.h"
#include <algorithm>
#include <cmath>

namespace {
constexpr float kPi = 3.14159265358979f;
constexpr int kDecim = Mpt1327Decoder::kRate / Mpt1327Decoder::kInnerRate;
constexpr int kDecTaps = 48, kLpTaps = 41;
constexpr float kToneShift = 300.f;  // 1200 and 1800 Hz lie 300 Hz either side of 1500 Hz

// windowed-sinc lowpass (Hamming), unity gain at DC
std::vector<float> lowpass(int taps, float cutoff, float fs) {
    std::vector<float> h((size_t)taps);
    const float m = (taps - 1) / 2.f, fc = cutoff / fs;
    float sum = 0;
    for (int i = 0; i < taps; i++) {
        const float t = i - m;
        const float s = std::fabs(t) < 1e-6f ? 2 * fc : std::sin(2 * kPi * fc * t) / (kPi * t);
        h[(size_t)i] = s * (0.54f - 0.46f * std::cos(2 * kPi * i / (taps - 1)));
        sum += h[(size_t)i];
    }
    for (auto& v : h) v /= sum;
    return h;
}

inline int popcount16(unsigned v) { return __builtin_popcount(v & 0xFFFF); }
}  // namespace

Mpt1327Decoder::Mpt1327Decoder() {
    hDec_ = lowpass(kDecTaps, 2600.f, (float)kRate);
    hLp_ = lowpass(kLpTaps, 1250.f, (float)kInnerRate);
    reset();
}

void Mpt1327Decoder::reset() {
    prev_ = cf(1, 0);
    histDec_.assign(2 * kDecTaps, 0.f);
    posDec_ = phaseDec_ = 0;
    dcIn_ = dcOut_ = 0;
    histLp_.assign(2 * kLpTaps, cf(0, 0));
    posLp_ = 0;
    prevZ_ = cf(1, 0);
    std::fill(box_, box_ + kSpb, 0.f);
    boxSum_ = 0;
    n_ = 0;
    soft_.assign(kRing, 0.f);
    std::fill(reg_, reg_ + kSpb, 0ULL);
    candAt_ = -1;
    candScore_ = 0;
    candSync_ = 0;
    candPrev_ = 0;
    receiving_ = false;
    sync_ = 0;
    bitAt_ = 0;
    el_ = 0;
    cw_ = 0;
    cwBits_ = cwCount_ = 0;
    badRun_ = noSystem_ = 0;
    lastSys_ = -1;
    st_ = Stats();
    publish();
}

void Mpt1327Decoder::publish() {
    std::lock_guard<std::mutex> l(mtx_);
    pub_ = st_;
    lastFeed_ = std::chrono::steady_clock::now();
}

Mpt1327Decoder::Stats Mpt1327Decoder::stats() const {
    std::lock_guard<std::mutex> l(mtx_);
    Stats s = pub_;
    // the lock ends on bad codewords, which need samples: when they stop (a stalled stick), it
    // would stay on forever
    if (std::chrono::steady_clock::now() - lastFeed_ > std::chrono::milliseconds(kStallMs)) s.locked = false;
    return s;
}

uint16_t Mpt1327Decoder::checkBits(uint64_t info48) {
    // division of the information polynomial times X^15 by X^15+X^14+X^13+X^11+X^4+X^2+1
    unsigned r = 0;
    for (int i = 47; i >= 0; i--) {
        const unsigned fb = ((r >> 14) ^ (unsigned)(info48 >> i)) & 1;
        r = (r << 1) & 0x7FFF;
        if (fb) r ^= 0x6815;
    }
    r ^= 1;  // codeword bit 63 inverted
    const int ones = __builtin_popcountll(info48 & 0xFFFFFFFFFFFFULL) + __builtin_popcount(r);
    return (uint16_t)((r << 1) | (unsigned)(ones & 1));  // bit 64: even parity of the whole codeword
}

bool Mpt1327Decoder::codewordOk(uint64_t cw) { return checkBits(cw >> 16) == (uint16_t)(cw & 0xFFFF); }

int Mpt1327Decoder::messageType(uint64_t cw) {
    // bit k (1 = first sent) is bit 64 - k of cw
    if (!((cw >> 42) & 1)) return MsgGtc;  // bit 22
    const int cat = (int)((cw >> 39) & 7);  // bits 23-25
    switch (cat) {
        case 0: {
            const int type = (int)((cw >> 37) & 3);  // bits 26-27
            const int func = (int)((cw >> 34) & 7);  // bits 28-30
            if (type == 0) return MsgAloha;
            if (type == 1) return MsgAck;
            if (type == 2) return MsgAhoy;
            return func <= 4 ? MsgMark + func : MsgMiscReserved;
        }
        case 1: return ((cw >> 38) & 1) ? MsgShortData : MsgSingle;  // bit 26
        case 2:
        case 5: return MsgStandardData;
        default: return MsgSpare;
    }
}

int Mpt1327Decoder::systemIdentity(uint64_t cw, uint16_t sync) {
    if (isAddress(cw) || (uint16_t)(cw & 0xFFFF) != sync || (uint16_t)((cw >> 16) & 0xFFFF) != kPreamble || !codewordOk(cw)) return -1;
    return (int)((cw >> 48) & 0x7FFF);  // bits 2-16
}

void Mpt1327Decoder::feed(const cf* x, size_t n) {
    for (size_t i = 0; i < n; i++) {
        const cf d = x[i] * std::conj(prev_);
        prev_ = x[i];
        float a = std::atan2(d.imag(), d.real());
        if (!std::isfinite(a)) a = 0;
        audio(a);
    }
    publish();
}

void Mpt1327Decoder::feedAudio(const float* x, size_t n) {
    for (size_t i = 0; i < n; i++) audio(std::isfinite(x[i]) ? x[i] : 0.f);
    publish();
}

void Mpt1327Decoder::audio(float a) {
    histDec_[(size_t)posDec_] = histDec_[(size_t)(posDec_ + kDecTaps)] = a;
    posDec_ = (posDec_ + 1) % kDecTaps;
    if (++phaseDec_ < kDecim) return;
    phaseDec_ = 0;
    float y = 0;
    const float* h = histDec_.data() + posDec_;  // oldest first
    for (int k = 0; k < kDecTaps; k++) y += hDec_[(size_t)k] * h[k];
    inner(y);
}

void Mpt1327Decoder::inner(float a) {
    // DC block (carrier offset), then the band around 1500 Hz shifted to 0 and low-passed
    const float y = a - dcIn_ + 0.995f * dcOut_;
    dcIn_ = a;
    dcOut_ = y;
    static const cf kMix[8] = {
        {1, 0}, {0.70710678f, -0.70710678f}, {0, -1}, {-0.70710678f, -0.70710678f},
        {-1, 0}, {-0.70710678f, 0.70710678f}, {0, 1}, {0.70710678f, 0.70710678f},
    };  // exp(-j 2 pi 1500 n / 12000)
    const cf z = y * kMix[n_ & 7];
    histLp_[(size_t)posLp_] = histLp_[(size_t)(posLp_ + kLpTaps)] = z;
    posLp_ = (posLp_ + 1) % kLpTaps;
    cf zf(0, 0);
    const cf* hz = histLp_.data() + posLp_;
    for (int k = 0; k < kLpTaps; k++) zf += hLp_[(size_t)k] * hz[k];
    // tone frequency: 1200 Hz -> -300 Hz -> +1 (binary one), 1800 Hz -> +300 Hz -> -1
    const cf d = zf * std::conj(prevZ_);
    prevZ_ = zf;
    float v = -std::atan2(d.imag(), d.real()) / (2 * kPi * kToneShift / kInnerRate);
    if (!std::isfinite(v)) v = 0;
    v = std::clamp(v, -3.f, 3.f);
    const int k = (int)(n_ % kSpb);
    boxSum_ += v - box_[k];
    box_[k] = v;
    const float s = boxSum_ / kSpb;  // integral over the last bit
    soft_[(size_t)n_ & kMask] = s;
    reg_[k] = (reg_[k] << 1) | (s > 0 ? 1u : 0u);
    const long long n = n_++;

    if (receiving_) {
        if (n != bitAt_ + 1) return;  // the bit ending at bitAt_, one sample later for the late side
        const float e = std::fabs(softAt(bitAt_ - 1)), l = std::fabs(softAt(bitAt_ + 1));
        el_ += 0.2f * (l - e);
        int adj = 0;
        if (el_ > 0.1f) { adj = 1; el_ = 0; }
        else if (el_ < -0.1f) { adj = -1; el_ = 0; }
        cw_ = (cw_ << 1) | (softAt(bitAt_) > 0 ? 1u : 0u);
        bitAt_ += kSpb + adj;
        if (++cwBits_ == 64) {
            const uint64_t c = cw_;
            cw_ = 0;
            cwBits_ = 0;
            codeword(c);
        }
        return;
    }

    // search: preamble (up to two bits wrong) and SYNC or SYNT exact, on every sampling phase;
    // of the phases that match one bit period, the one with the widest eye is taken
    const uint32_t w = (uint32_t)reg_[k];
    if (n >= 32 * kSpb && popcount16((w >> 16) ^ kPreamble) <= 2) {
        const uint16_t lo = (uint16_t)w;
        if (lo == kSync || lo == kSynt) {
            float score = 0;
            for (int i = 0; i < 32; i++) score += std::fabs(softAt(n - (long long)i * kSpb));
            if (candAt_ < 0 || score > candScore_) {
                if (candAt_ < 0) candDeadline_ = n + kSpb - 1;
                candAt_ = n;
                candScore_ = score;
                candSync_ = lo;
                candPrev_ = reg_[k];
            }
        }
    }
    if (candAt_ >= 0 && n >= candDeadline_) {
        st_.syncs++;
        receiving_ = true;
        sync_ = candSync_;
        bitAt_ = candAt_ + kSpb;
        el_ = 0;
        cw_ = 0;
        cwBits_ = cwCount_ = 0;
        badRun_ = noSystem_ = 0;
        candAt_ = -1;
        // the 64 bits ending with the synchronisation are a system codeword on a running channel
        // (preamble and sync are its last 32 bits), or a start-up preamble: only a good one counts
        systemCodeword(candPrev_, sync_);
    }
}

void Mpt1327Decoder::systemCodeword(uint64_t cw, uint16_t sync) {
    const int sys = systemIdentity(cw, sync);
    if (sys < 0) return;
    st_.good++;
    st_.systemCodewords++;
    if (sys == lastSys_) st_.sys = sys;
    lastSys_ = sys;
}

void Mpt1327Decoder::unlock() {
    receiving_ = false;
    st_.locked = false;
    badRun_ = noSystem_ = 0;
    candAt_ = -1;
}

void Mpt1327Decoder::codeword(uint64_t cw) {
    cwCount_++;
    if (!codewordOk(cw)) {
        st_.bad++;
        // after a synchronisation the first codeword must be good; a SYNT message is read only to its
        // address codeword; on a control channel a few bad codewords in a row end the lock
        if (cwCount_ == 1 || sync_ == kSynt || ++badRun_ >= kMaxBadRun) unlock();
        else if (++noSystem_ > kMaxNoSystem) unlock();
        return;
    }
    st_.good++;
    badRun_ = 0;
    if (cwCount_ == 1) st_.channel = sync_ == kSync ? ChannelControl : ChannelTraffic;
    bool system = false;
    if (isAddress(cw)) {
        st_.msg[messageType(cw)]++;
    } else if (systemIdentity(cw, sync_) >= 0) {
        system = true;
        st_.good--;  // counted once, in systemCodeword()
        systemCodeword(cw, sync_);
        if (sync_ == kSync) st_.locked = true;
    } else {
        st_.dataCodewords++;
    }
    if (sync_ == kSynt) { unlock(); return; }
    noSystem_ = system ? 0 : noSystem_ + 1;
    if (noSystem_ > kMaxNoSystem) unlock();
}
