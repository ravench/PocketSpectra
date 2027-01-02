// SPDX-License-Identifier: GPL-2.0-or-later
// NXDN decoder, see nxdn.h. Section numbers are those of NXDN TS 1-A version 1.3 unless said otherwise.
#include "nxdn.h"
#include "dmr.h"  // the AMBE+2 frame layout of mbelib (rW/rX/rY/rZ), the same 72 bits in a VCH
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

namespace {
constexpr int64_t kHist = 16384;     // filtered samples kept: more than a frame at 20 samples per symbol
constexpr int kRaw = 256;            // raw samples for the receive filter (more than its taps)
constexpr int kSpan = 3;             // receive filter: +-3 symbols
constexpr int kFrameSyms = 192;      // FSW 10 + LICH 8 + 174
constexpr int kAfter = 182;          // symbols after the last FSW symbol up to the end of the frame
constexpr int kWeakMax = 3;          // a call is followed over at most this many frames in a row without a CRC that fits
// message types (table 6.4-1, 6.4-10)
constexpr int kVcall = 0x01, kVcallIv = 0x03, kTxRel = 0x08, kIdle = 0x10, kSiteInfo = 0x18, kSrvInfo = 0x19;
constexpr int kNoVoiceMax = 3;      // frames of a call in a row without voice or VCALL: the transmission has ended

// the scrambler (4.6): x^9 + x^4 + 1, S8..S0 = 0 1 1 1 0 0 1 0 0 at the start of every frame, the
// output is S0 and S0 + S4 goes into S8; one output per symbol from the first LICH symbol on
struct Pn {
    uint8_t v[kAfter];
    Pn() {
        unsigned r = 0xE4;
        for (int k = 0; k < kAfter; k++) {
            v[k] = (uint8_t)(r & 1);
            unsigned fb = (r ^ (r >> 4)) & 1;
            r = (r >> 1) | (fb << 8);
        }
    }
};
const Pn kPn;

struct ChannelCode {
    int info, crcWidth;
    uint32_t poly;
    int period;          // puncturing matrix length (pairs G1, G2)
    uint8_t keepG2[7];   // second row of the matrix (the first is all ones in all three)
    int rows;            // interleaving depth
};
// 4.5.2.1 SACCH, 4.5.2.2 FACCH1, 4.5.1.1 CAC (outbound): info = layer 3 incl. SR and null bits
const ChannelCode kCodes[3] = {
    {26, 6, NxdnDecoder::kCrc6, 6, {1, 1, 0, 1, 1, 0}, 5},
    {80, 12, NxdnDecoder::kCrc12, 2, {0, 1}, 9},
    {155, 16, NxdnDecoder::kCrc16, 7, {1, 0, 1, 1, 1, 0, 1}, 25},
};
int steps(const ChannelCode& c) { return c.info + c.crcWidth + 4; }  // 4 tail bits
int air(const ChannelCode& c) {
    int n = 0;
    for (int p = 0; p < steps(c); p++) n += 1 + c.keepG2[p % c.period];
    return n;
}

// Viterbi decoder for the code of convEncode: soft[2n] (+ = 1, 0 = erased) -> n bits, ending in state 0
void viterbi(const float* soft, int n, uint8_t* out) {
    std::vector<uint16_t> dec((size_t)n);
    float pm[16], np[16];
    for (int s = 0; s < 16; s++) pm[s] = s ? -1e9f : 0.f;
    for (int i = 0; i < n; i++) {
        const float a = soft[2 * i], b = soft[2 * i + 1];
        uint16_t d = 0;
        for (int ns = 0; ns < 16; ns++) {
            const int u = ns >> 3;
            float best = -1e30f;
            int bb = 0;
            for (int low = 0; low < 2; low++) {
                const int p = ((ns & 7) << 1) | low;  // state before: bit 3 = the bit before u, bit 0 = 4 bits before
                const int g1 = u ^ ((p >> 1) & 1) ^ (p & 1);
                const int g2 = u ^ ((p >> 3) & 1) ^ ((p >> 2) & 1) ^ (p & 1);
                const float m = pm[p] + (g1 ? a : -a) + (g2 ? b : -b);
                if (m > best) { best = m; bb = low; }
            }
            np[ns] = best;
            if (bb) d |= (uint16_t)(1u << ns);
        }
        dec[(size_t)i] = d;
        memcpy(pm, np, sizeof pm);
    }
    int st = 0;
    for (int i = n - 1; i >= 0; i--) {
        out[i] = (uint8_t)(st >> 3);
        st = ((st & 7) << 1) | ((dec[(size_t)i] >> st) & 1);
    }
}

// the symbol level nearest to v (+-1, +-1/3)
float nearest(float v) { return v > 2.f / 3 ? 1.f : v > 0 ? 1.f / 3 : v > -2.f / 3 ? -1.f / 3 : -1.f; }
// dibit of a symbol level (table 3.3-1): +3 = 01, +1 = 00, -1 = 10, -3 = 11
int dibit(float v) { return v > 2.f / 3 ? 1 : v > 0 ? 0 : v > -2.f / 3 ? 2 : 3; }
// soft bits of a symbol (+1 = surely 1): the first bit is the sign, the second says outer level
void softBits(float v, float* s) {
    s[0] = std::clamp(-v, -1.f, 1.f);
    s[1] = std::clamp((std::fabs(v) - 2.f / 3) * 3, -1.f, 1.f);
}
// octets from bits, most significant first
void octets(const uint8_t* bits, int n, uint8_t* o) {
    for (int i = 0; i < n; i++) {
        o[i] = 0;
        for (int b = 0; b < 8; b++) o[i] = (uint8_t)(o[i] << 1 | bits[8 * i + b]);
    }
}
}  // namespace

const int NxdnDecoder::kFsw[10] = {-3, 1, -3, 3, -3, -3, 3, 3, -1, 3};

int NxdnDecoder::pn(int k) { return k >= 0 && k < kAfter ? kPn.v[k] : 0; }

int NxdnDecoder::lichParity(int l) { return ((l >> 6) ^ (l >> 5) ^ (l >> 4) ^ (l >> 3)) & 1; }

// The LICH settings of table 5.2-2 (trunked and conventional systems), as RF channel type (2 bits),
// functional channel type (2), option (2), direction (1)
bool NxdnDecoder::lichValid(int l) {
    if (l < 0 || l > 127) return false;
    const int rf = l >> 5, fct = (l >> 3) & 3, opt = (l >> 1) & 3, dir = l & 1;
    if (rf == 0) {  // RCCH
        if (dir == 0) return opt == 0 && (fct == 1 || fct == 3);  // Long CAC and Short CAC from the SU
        return fct == 0 && opt != 3;                              // CAC: normal, idle, common data
    }
    if (rf == 3 && dir == 0) return false;  // RTCH_C is sent by the repeater only
    switch (fct) {
        case 0: return opt == 0;               // non-superframe SACCH, two FACCH1s
        case 1: return opt == 3 || opt == 0;   // UDCH, FACCH2
        case 2: return true;                   // superframe SACCH with VCH and FACCH1 as the steal flag says
        default: return opt == 0;              // superframe SACCH, idle
    }
}

uint32_t NxdnDecoder::crc(const uint8_t* b, int n, int width, uint32_t poly) {
    const uint32_t mask = (1u << width) - 1;
    uint32_t r = mask;
    for (int i = 0; i < n; i++) {
        const uint32_t fb = ((r >> (width - 1)) & 1) ^ (b[i] & 1);
        r = (r << 1) & mask;
        if (fb) r ^= poly;
    }
    return r;
}

void NxdnDecoder::convEncode(const uint8_t* in, int n, uint8_t* out) {
    int st = 0;
    for (int i = 0; i < n; i++) {
        const int u = in[i] & 1;
        out[2 * i] = (uint8_t)(u ^ ((st >> 1) & 1) ^ (st & 1));                  // G1 = 1 + D^3 + D^4
        out[2 * i + 1] = (uint8_t)(u ^ ((st >> 3) & 1) ^ ((st >> 2) & 1) ^ (st & 1));  // G2 = 1 + D + D^2 + D^4
        st = (u << 3) | (st >> 1);
    }
}

void NxdnDecoder::halfRate(const uint8_t* dibits, char f[2][4][24]) {
    memset(f, 0, sizeof(char[2][4][24]));
    for (int j = 0; j < 2; j++) {
        for (int t = 0; t < 36; t++) {
            const int d = dibits[36 * j + t];
            f[j][DmrDecoder::rW[t]][DmrDecoder::rX[t]] = (char)((d >> 1) & 1);
            f[j][DmrDecoder::rY[t]][DmrDecoder::rZ[t]] = (char)(d & 1);
        }
    }
}

// The interleaving of P25 Phase 1: bit i of the frame is sent at 12 k + r or 12 k + 6 + (r ^ 1)
// (i even or odd; r the row of 24 bits it is in, k the pair in the row)
void NxdnDecoder::fullRate(const uint8_t* dibits, char f[8][23]) {
    memset(f, 0, sizeof(char[8][23]));
    for (int i = 0; i < 144; i++) {
        const int r = i / 24, k = i % 24 / 2;
        const int at = 12 * k + (i % 2 ? 6 + (r ^ 1) : r);
        const char b = (char)((dibits[at / 2] >> (1 - at % 2)) & 1);
        // in mbelib's frame: 4 x 23 (Golay), 3 x 15 (Hamming), 7, each from its highest column
        if (i < 92) f[i / 23][22 - i % 23] = b;
        else if (i < 137) f[4 + (i - 92) / 15][14 - (i - 92) % 15] = b;
        else f[7][6 - (i - 137)] = b;
    }
}

int NxdnDecoder::infoBits(Channel c) { return kCodes[c].info; }
int NxdnDecoder::airBits(Channel c) { return air(kCodes[c]); }

void NxdnDecoder::interleave(const uint8_t* in, int n, int rows, uint8_t* out) {
    const int cols = n / rows;
    for (int r = 0; r < rows; r++)
        for (int c = 0; c < cols; c++) out[c * rows + r] = in[r * cols + c];
}

void NxdnDecoder::encode(Channel ch, const uint8_t* info, uint8_t* out) {
    const ChannelCode& c = kCodes[ch];
    const int n = steps(c);
    std::vector<uint8_t> u((size_t)n, 0), coded((size_t)(2 * n)), punct;
    memcpy(u.data(), info, (size_t)c.info);
    const uint32_t r = crc(info, c.info, c.crcWidth, c.poly);
    for (int i = 0; i < c.crcWidth; i++) u[(size_t)(c.info + i)] = (uint8_t)((r >> (c.crcWidth - 1 - i)) & 1);
    convEncode(u.data(), n, coded.data());
    for (int p = 0; p < n; p++) {
        punct.push_back(coded[(size_t)(2 * p)]);
        if (c.keepG2[p % c.period]) punct.push_back(coded[(size_t)(2 * p + 1)]);
    }
    interleave(punct.data(), (int)punct.size(), c.rows, out);
}

bool NxdnDecoder::decode(Channel ch, const float* soft, uint8_t* info) {
    const ChannelCode& c = kCodes[ch];
    const int n = steps(c), na = air(c), cols = na / c.rows;
    std::vector<float> de((size_t)na), full((size_t)(2 * n), 0.f);
    for (int r = 0; r < c.rows; r++)
        for (int k = 0; k < cols; k++) de[(size_t)(r * cols + k)] = soft[k * c.rows + r];
    for (int p = 0, j = 0; p < n; p++) {
        full[(size_t)(2 * p)] = de[(size_t)j++];
        if (c.keepG2[p % c.period]) full[(size_t)(2 * p + 1)] = de[(size_t)j++];  // else erased: 0
    }
    std::vector<uint8_t> u((size_t)n);
    viterbi(full.data(), n, u.data());
    uint32_t got = 0;
    for (int i = 0; i < c.crcWidth; i++) got = got << 1 | u[(size_t)(c.info + i)];
    memcpy(info, u.data(), (size_t)c.info);
    return crc(u.data(), c.info, c.crcWidth, c.poly) == got;
}

// H(f) * D(f) (receive) or H(f) * P(f) (transmit) by its inverse Fourier transform, f in 1/T
std::vector<float> NxdnDecoder::shaping(int sps, int span, bool transmit) {
    const double pi = 3.14159265358979323846, a = 0.2, fmax = (1 + a) / 2;
    const int taps = 2 * span * sps + 1, steps = 2000;
    std::vector<double> h((size_t)taps, 0.0);
    double sum = 0;
    for (int n = 0; n < taps; n++) {
        const double t = (double)(n - span * sps) / sps;
        double g = 0;
        for (int i = 0; i < steps; i++) {
            const double f = (i + 0.5) * fmax / steps;
            const double H = f < (1 - a) / 2 ? 1.0 : std::cos(pi / (4 * a) * (2 * f - (1 - a)));
            const double x = pi * f, sinc = std::sin(x) / x;
            g += H * (transmit ? sinc : 1 / sinc) * std::cos(2 * pi * f * t);
        }
        // a window keeps the cut ends from ringing
        const double w = 0.5 + 0.5 * std::cos(pi * (n - span * sps) / (span * sps + 1.0));
        h[(size_t)n] = g * w;
        sum += h[(size_t)n];
    }
    std::vector<float> out((size_t)taps);
    for (int n = 0; n < taps; n++) out[(size_t)n] = (float)(h[(size_t)n] / sum);  // gain 1 at DC
    return out;
}

void NxdnDecoder::setRate(int baud) {
    baud_ = baud == 4800 ? 4800 : 2400;
    sps_ = 48000 / baud_;
    fir_.clear();
    reset();
}

void NxdnDecoder::reset() {
    syncDc_.store(0, std::memory_order_relaxed);
    if (fir_.empty()) fir_ = shaping(sps_, kSpan, false);
    raw_.assign(kRaw, 0.f);
    hist_.assign(kHist, 0.f);
    head_ = 0;
    bestEnd_ = -1;
    bestCorr_ = 0;
    pending_.clear();
    inCall_ = false;
    firstAt_ = -1;
    heldN_ = 0;
    prevChecked_ = -1;
    misses_ = 0;
    call_ = Call();
    toldAny_ = false;
    std::lock_guard<std::mutex> l(mtx_);
    out_.clear();
    site_ = Site();
    siteFresh_ = false;
    siteFrom_ = 0;
}

void NxdnDecoder::retuned(int64_t hz) {
    if (std::llabs(hz - tunedHz_) < (baud_ == 4800 ? 12500 : 6250) / 2) return;  // fine tuning: still the same channel
    tunedHz_ = hz;
    endCall();
    pending_.clear();
    bestEnd_ = -1;
    bestCorr_ = 0;
    prevChecked_ = -1;
    std::lock_guard<std::mutex> l(mtx_);
    site_ = Site();
    siteFresh_ = false;
    siteFrom_ = head_ + 48000 * 30 / 1000;
}

float NxdnDecoder::sampleAt(double pos) const {
    const int64_t i = (int64_t)std::floor(pos);
    const float f = (float)(pos - (double)i);
    return hist_[(size_t)(i & (kHist - 1))] * (1 - f) + hist_[(size_t)((i + 1) & (kHist - 1))] * f;
}

// correlation of the 10 symbols ending at `end` with the FSW (its levels add up to zero: no mean needed)
float NxdnDecoder::corrAt(int64_t end) const {
    float c = 0;
    for (int k = 0; k < 10; k++) c += (float)kFsw[k] * hist_[(size_t)((end - (9 - k) * sps_) & (kHist - 1))];
    return c;
}

void NxdnDecoder::feed(const float* x, size_t n) {
    if (hist_.empty()) reset();
    const int taps = (int)fir_.size();
    const int64_t period = (int64_t)kFrameSyms * sps_;
    for (size_t i = 0; i < n; i++) {
        raw_[(size_t)(head_ & (kRaw - 1))] = x[i];
        float y = 0;
        for (int k = 0; k < taps; k++) y += fir_[(size_t)k] * raw_[(size_t)((head_ - k) & (kRaw - 1))];
        hist_[(size_t)(head_ & (kHist - 1))] = y;
        const int64_t end = head_++;
        checkSync(end);
        for (size_t p = 0; p < pending_.size();) {
            // the whole frame and the timing search after it are in the history
            if (pending_[p].se + (int64_t)kAfter * sps_ + sps_ <= end) {
                Pending q = pending_[p];
                pending_.erase(pending_.begin() + (ptrdiff_t)p);
                processFrame(q);
            } else {
                p++;
            }
        }
        // a call without TX_REL ends after 0.5 s without a frame
        if (inCall_ && end - lastFrame_ > 24000 + period) endCall();
    }
}

// Line fit of the FSW symbols ending at `se`: DC offset and level of +3; timing from the parabola
// through the correlation one sample early, in place and one late. False if there is no level.
bool NxdnDecoder::measure(int64_t se, bool inv, float* dc, float* level, float* mu) const {
    const float s = inv ? -1.f : 1.f;
    const float cm = s * corrAt(se - 1), c0 = s * corrAt(se), cp = s * corrAt(se + 1);
    const float den = cm - 2 * c0 + cp;
    *mu = std::fabs(den) > 1e-12f ? std::clamp(0.5f * (cm - cp) / den, -0.5f, 0.5f) : 0.f;
    float sp = 0, ss = 0, spp = 0, sps = 0;
    for (int k = 0; k < 10; k++) {
        const float p = s * (float)kFsw[k] / 3;
        const float v = sampleAt((double)se + *mu - (double)((9 - k) * sps_));
        sp += p; ss += v; spp += p * p; sps += p * v;
    }
    const float L = (sps - sp * ss / 10) / (spp - sp * sp / 10);
    if (!(L > 1e-6f)) return false;
    *level = L;
    *dc = (ss - L * sp) / 10;
    return true;
}

// The FSW is looked for in both polarities (a receiver or transmitter that swaps the sidebands turns
// every symbol over): gate on the normalised correlation, time on the raw one, then every FSW
// symbol must lie near its level. Ten symbols alone match other 4FSK signals now and then: what
// counts is decided by the LICH and the CRCs of the frame (processFrame).
void NxdnDecoder::checkSync(int64_t end) {
    if (end < 10 * sps_ + 2) return;
    if (bestEnd_ >= 0 && end - bestEnd_ > sps_ / 3) {
        const int64_t se = bestEnd_;
        const bool inv = bestCorr_ < 0;
        bestEnd_ = -1;
        bestCorr_ = 0;
        float dc, L, mu;
        if (!measure(se, inv, &dc, &L, &mu)) return;
        const float s = inv ? -1.f : 1.f;
        for (int k = 0; k < 10; k++) {
            const float v = sampleAt((double)se + mu - (double)((9 - k) * sps_));
            if (std::fabs(v - dc - L * s * (float)kFsw[k] / 3) > 0.55f * L) return;
        }
        // one found frame per place; a found one replaces a frame expected there
        for (auto it = pending_.begin(); it != pending_.end(); ++it) {
            if (std::llabs(it->se - se) > 2 * sps_) continue;
            if (!it->expected) return;
            pending_.erase(it);
            break;
        }
        pending_.push_back({se, dc, L, mu, inv, false});
        return;
    }
    float mean = 0, v[10];
    for (int k = 0; k < 10; k++) mean += (v[k] = hist_[(size_t)((end - (9 - k) * sps_) & (kHist - 1))]);
    mean /= 10;
    float e = 0, c = 0;
    for (int k = 0; k < 10; k++) {
        e += (v[k] - mean) * (v[k] - mean);
        c += (float)kFsw[k] * v[k];
    }
    if (e <= 1e-12f) return;
    const float r = c / std::sqrt(74.f * e);  // 74 = sum of the squared FSW levels
    if (std::fabs(r) > 0.8f && std::fabs(c) > std::fabs(bestCorr_)) {
        bestCorr_ = c;
        bestEnd_ = end;
    }
}

// Timing from all symbols of the frame (squared distance to the nearest level, minimum of a parabola
// over offsets within a quarter symbol), then DC and level by a line fit through all 192 symbols
// against their decisions.
void NxdnDecoder::refine(Pending& q) const {
    const int R = std::max(1, sps_ / 4);
    std::vector<float> J((size_t)(2 * R + 1), 0.f);
    const float s = q.inv ? -1.f : 1.f;
    for (int o = -R; o <= R; o++) {
        float j = 0;
        for (int k = -9; k <= kAfter; k++) {
            const float v = (sampleAt((double)q.se + q.mu + o + (double)(k * sps_)) - q.dc) / q.level;
            const float d = v - nearest(v);
            j += d * d;
        }
        J[(size_t)(o + R)] = j;
    }
    int b = 0;
    for (int i = 1; i < 2 * R + 1; i++) if (J[(size_t)i] < J[(size_t)b]) b = i;
    float d = (float)(b - R);
    if (b > 0 && b < 2 * R) {
        const float den = J[(size_t)(b - 1)] - 2 * J[(size_t)b] + J[(size_t)(b + 1)];
        if (den > 1e-9f) d += std::clamp(0.5f * (J[(size_t)(b - 1)] - J[(size_t)(b + 1)]) / den, -0.5f, 0.5f);
    }
    q.mu += d;
    float sp = 0, ss = 0, spp = 0, sps = 0;
    int n = 0;
    for (int k = -9; k <= kAfter; k++) {
        const float x = sampleAt((double)q.se + q.mu + (double)(k * sps_));
        const float p = k <= 0 ? s * (float)kFsw[k + 9] / 3 : s * nearest(s * (x - q.dc) / q.level);
        sp += p; ss += x; spp += p * p; sps += p * x;
        n++;
    }
    const float den = spp - sp * sp / (float)n;
    if (den <= 1e-9f) return;
    const float L = (sps - sp * ss / (float)n) / den;
    if (L > 0.5f * q.level && L < 2 * q.level) {
        q.dc = (ss - L * sp) / (float)n;
        q.level = L;
    }
}

void NxdnDecoder::processFrame(Pending q) {
    frameDc_ = q.dc;
    if (q.expected) {
        // where the FSW should be: the best correlation within two samples, if most of its
        // symbols have their sign; levels from it if they fit the call's
        const float s = q.inv ? -1.f : 1.f;
        int64_t best = q.se;
        float bc = -1e30f;
        for (int64_t d = -2; d <= 2; d++) {
            const float c = s * corrAt(q.se + d);
            if (c > bc) { bc = c; best = q.se + d; }
        }
        int signs = 0;
        for (int k = 0; k < 10; k++)
            signs += (s * (sampleAt((double)best + q.mu - (double)((9 - k) * sps_)) - q.dc) > 0) == (kFsw[k] > 0);
        if (signs < 7) { misses_++; if (misses_ <= kWeakMax) expect(q); return; }
        float dc, L, mu;
        if (measure(best, q.inv, &dc, &L, &mu) && L > 0.5f * q.level && L < 2 * q.level) {
            q.se = best;
            q.dc = dc;
            q.level = L;
            q.mu = mu;
        }
    }
    refine(q);
    // the symbols after the FSW, normalised, turned over if inverted, descrambled (4.6)
    float sv[kAfter];
    const float s = q.inv ? -1.f : 1.f;
    for (int k = 0; k < kAfter; k++) {
        const float v = s * (sampleAt((double)q.se + q.mu + (double)((k + 1) * sps_)) - q.dc) / q.level;
        sv[k] = kPn.v[k] ? -v : v;
    }
    // LICH (4.5.3): +3 = 0, -3 = 1 (the inner levels by their sign), even parity over the 4 MSBs
    int lich = 0;
    for (int i = 0; i < 7; i++) lich = lich << 1 | (sv[i] < 0);
    bool lichOk = (sv[7] < 0) == (lichParity(lich) != 0) && lichValid(lich);
    if (!lichOk && q.expected) {
        // in a call: the setting nearest to what came, if it is clearly one
        float best = -1e30f;
        int bl = -1;
        for (int l = 0; l < 128; l++) {
            if (!lichValid(l) || (l >> 5) == 0) continue;
            float m = 0;
            for (int i = 0; i < 8; i++) m += (i < 7 ? (l >> (6 - i)) & 1 : lichParity(l)) ? -sv[i] : sv[i];
            if (m > best) { best = m; bl = l; }
        }
        if (best > 4.f) { lich = bl; lichOk = true; }
    }
    if (!lichOk) {
        if (q.expected) { misses_++; if (misses_ <= kWeakMax) expect(q); }
        return;
    }
    const int rf = lich >> 5, fct = (lich >> 3) & 3, opt = (lich >> 1) & 3, dir = lich & 1;
    if (rf == 0) {
        // control channel: the outbound CAC (4.4.1, 4.5.1.1), 150 symbols after the LICH
        if (fct != 0 || dir != 1 || q.expected) return;
        float soft[300];
        for (int k = 0; k < 150; k++) softBits(sv[8 + k], &soft[2 * k]);
        uint8_t cac[155];
        if (!decode(Cac, soft, cac)) return;
        syncs_++;
        syncDc_.store(q.dc, std::memory_order_relaxed);
        controlFrame(q.se, cac);
        return;
    }
    if (fct == 1) return;  // data call (UDCH/FACCH2): not decoded
    // voice frame (4.4.2): SACCH 30 symbols, then two halves of 72 symbols: 2 VCHs or one FACCH1
    float soft[288];
    for (int k = 0; k < 30; k++) softBits(sv[8 + k], &soft[2 * k]);
    uint8_t sacch[26];
    const bool sacchOk = decode(Sacch, soft, sacch);
    bool facchOk[2] = {false, false};
    uint8_t facch[2][80];
    // steal flag (table 5.2-1): 11 VCH only, 10 FACCH1 in the second half, 01 in the first, 00 both;
    // with the idle setting (fct 3) the FACCH1s are not to be received (TS 1-B 4.1.2.1)
    const bool isFacch[2] = {(opt & 2) == 0, (opt & 1) == 0};
    for (int h = 0; h < 2; h++) {
        if (!isFacch[h] || fct == 3) continue;
        for (int k = 0; k < 72; k++) softBits(sv[38 + 72 * h + k], &soft[2 * k]);
        facchOk[h] = decode(Facch1, soft, facch[h]);
    }
    handleVoice(q.se, lich, sv, sacchOk || facchOk[0] || facchOk[1], sacchOk, sacch, facchOk, facch);
    if (inCall_ && lastFrame_ == q.se) {
        misses_ = (sacchOk || facchOk[0] || facchOk[1]) ? 0 : misses_ + 1;
        if (misses_ <= kWeakMax) expect(q);
    }
}

// the frame one period after q, where it should be (a call being followed)
void NxdnDecoder::expect(const Pending& q) {
    const double t = (double)q.se + q.mu + (double)kFrameSyms * sps_;
    const int64_t se = llround(t);
    for (auto& p : pending_) if (std::llabs(p.se - se) <= 2 * sps_) return;  // found already
    pending_.push_back({se, q.dc, q.level, (float)(t - (double)se), q.inv, true});
}

// A call starts only with two frames in a row, one frame period apart, each with its LICH and a CRC
// that fits (SACCH, or a FACCH1): this is the receiver's synchronisation of TS 1-A 5.3.1.2 (the FSW
// several times in a row). One of them must carry voice or a VCALL / VCALL_IV: the IDLE frames of a
// repeater's hang time and TX_RELs sent again after the end start nothing (TS 1-B 4.1.3). The voice
// waits until the call's VCALL is known (voice()). Inside a call a frame
// counts when a CRC fits or when it comes one period after the last one (a weak frame of the same
// transmission), at most kWeakMax of those in a row.
void NxdnDecoder::handleVoice(int64_t se, int lich, const float* sv, bool checked, bool sacchOk, const uint8_t* sacch,
                              const bool facchOk[2], const uint8_t facch[2][80]) {
    const int64_t period = (int64_t)kFrameSyms * sps_;
    auto follows = [&](int64_t last) { return last >= 0 && std::llabs(se - last - period) <= 2 * sps_; };
    const int fct = (lich >> 3) & 3, opt = (lich >> 1) & 3;
    // the voice of this frame: the halves that carry no FACCH1
    uint8_t vf[2][72];
    int nv = 0;
    if (fct == 2 || fct == 3) {
        for (int h = 0; h < 2; h++) {
            if ((h == 0 && (opt & 2) == 0) || (h == 1 && (opt & 1) == 0)) continue;
            for (int t = 0; t < 72; t++) vf[nv][t] = (uint8_t)dibit(sv[38 + 72 * h + t]);
            nv++;
        }
    }
    // syncs(): frames that passed their checks, a SACCH alone (6-bit CRC) only as the second of a pair
    if (checked && (facchOk[0] || facchOk[1] || follows(prevChecked_) || inCall_)) {
        syncs_++;
        syncDc_.store(frameDc_, std::memory_order_relaxed);
    }
    if (checked) prevChecked_ = se;

    // what the frame says of the call: its end (TX_REL), a VCALL or VCALL_IV (that a call runs)
    // idle: an IDLE message (6.4.1.33) in a FACCH1, a single SACCH or the first part of a superframe SACCH
    struct Took { bool end = false, call = false, idle = false; };
    auto take = [&]() {
        Took t;
        if (sacchOk) {
            int r = 0;  // RAN: bits 5-0 of the SR (6.3)
            for (int i = 2; i < 8; i++) r = r << 1 | sacch[i];
            int type = 0;  // message type: bits 5-0 of the first octet of the message
            for (int i = 10; i < 16; i++) type = type << 1 | sacch[i];
            const bool first = fct == 0 || (sacch[0] && sacch[1]);  // single SACCH or 1/4
            if (first && type == kIdle) t.idle = true;
            if (call_.ranCand == r) call_.ran = r;
            call_.ranCand = r;
            // superframe SACCH (fct 2, 3): structure 3 = 1/4 ... 0 = 4/4 (table 6.3-2)
            if (fct == 2 || fct == 3) {
                const int part = 3 - (sacch[0] << 1 | sacch[1]);
                if (part == 0) {
                    call_.nPart = 0;
                    call_.partRan = r;
                }
                if (part == call_.nPart && call_.partRan == r && (part == 0 || std::llabs(se - call_.partAt - period) <= 2 * sps_)) {
                    memcpy(call_.part[part], sacch + 8, 18);
                    call_.partAt = se;
                    if (++call_.nPart == 4) {
                        uint8_t bits[72], o[9];
                        for (int p = 0; p < 4; p++) memcpy(bits + 18 * p, call_.part[p], 18);
                        octets(bits, 9, o);
                        if ((o[0] & 0x3F) == kVcall) { takeVcall(o); t.call = true; }
                        else if ((o[0] & 0x3F) == kVcallIv) { call_.encrypted = true; t.call = true; }
                        call_.nPart = 0;
                    }
                } else {
                    call_.nPart = 0;
                }
            }
        }
        for (int h = 0; h < 2; h++) {
            if (!facchOk[h]) continue;
            uint8_t o[10];
            octets(facch[h], 10, o);
            const int type = o[0] & 0x3F;
            if (type == kVcall) { takeVcall(o); t.call = true; }
            else if (type == kVcallIv) { call_.encrypted = true; t.call = true; }
            else if (type == kIdle) t.idle = true;
            else if (type == kTxRel) {
                // the IDs of the transmission that ends (same octets as VCALL, 6.4.1.6); not from
                // a TX_REL heard before a call (a repeated one of the transmission before)
                if (inCall_ && !call_.vcall) {
                    call_.callType = o[2] >> 5;
                    call_.group = call_.callType <= 1;
                    call_.src = (uint32_t)(o[3] << 8 | o[4]);
                    call_.dst = (uint32_t)(o[5] << 8 | o[6]);
                }
                t.end = true;
            }
        }
        return t;
    };

    if (!inCall_) {
        if (!checked) return;
        if (!follows(firstAt_)) {
            // possibly the first frame of a call: keep it, the next one decides
            call_ = Call();
            heldN_ = 0;
            firstCall_ = take().call || nv > 0;
            firstAt_ = se;
            voice(vf, nv);  // held until the call is confirmed and its VCALL known
            return;
        }
        const Took t = take();
        if (!firstCall_ && !t.call && nv == 0) {
            // two frames without voice or VCALL (hang time IDLE, repeated TX_RELs): no call;
            // this one may be the first of one
            firstAt_ = se;
            return;
        }
        firstAt_ = -1;
        inCall_ = true;
        lastFrame_ = se;
        misses_ = 0;
        noVoice_ = 0;
        toldAny_ = false;
        tell(true);
        voice(vf, nv);
        if (t.end) endCall();
        return;
    }
    if (!checked && !follows(lastFrame_)) return;  // a chance sync inside the call, not a frame of it
    lastFrame_ = se;
    const Call before = call_;
    const Took t = take();
    if (nv == 0 && !t.call && (t.idle || ++noVoice_ >= kNoVoiceMax)) {
        // the transmission has ended (TX_REL with its IDLE SACCH, or without TX_REL: hang time IDLE,
        // or no voice for a while)
        endCall();
        return;
    }
    if (nv > 0 || t.call) noVoice_ = 0;
    if (before.vcall && call_.vcall &&
        (call_.src != before.src || call_.dst != before.dst || call_.callType != before.callType || call_.cipher != before.cipher || call_.efr != before.efr)) {
        // a VCALL of another transmission (its TX_REL and the hang time between were missed): the
        // call before ends, this one starts with nothing of it
        Call next = Call();
        next.vcall = true;
        next.callType = call_.callType;
        next.group = call_.group;
        next.src = call_.src;
        next.dst = call_.dst;
        next.cipher = call_.cipher;
        next.efr = call_.efr;
        next.encrypted = call_.cipher != 0;
        next.ran = call_.ran;
        next.ranCand = call_.ranCand;
        call_ = before;
        endCall();
        call_ = next;
        inCall_ = true;
        lastFrame_ = se;
        misses_ = 0;
        noVoice_ = 0;
        toldAny_ = false;
        tell(true);
        voice(vf, nv);
        if (t.end) endCall();
        return;
    }
    tell(false);
    voice(vf, nv);
    if (t.end) endCall();
}

// The voice of a frame joins what is held (the newest kHeld half frames). Once the call runs and its
// VCALL is known, it is played with the call's vocoder if the call is clear, else dropped.
void NxdnDecoder::voice(const uint8_t (*f)[72], int n) {
    for (int i = 0; i < n; i++) {
        if (heldN_ == kHeld) { memmove(held_[0], held_[1], sizeof held_[0] * (kHeld - 1)); heldN_--; }
        memcpy(held_[heldN_++], f[i], sizeof held_[0]);
    }
    if (!inCall_ || !call_.vcall) return;
    if (!call_.encrypted) play();
    heldN_ = 0;
}

// VCALL (6.4.1.1): octet 1 CC option, 2 call type and voice call option, 3-4 source, 5-6 destination,
// 7 cipher type and key ID
void NxdnDecoder::takeVcall(const uint8_t* o) {
    call_.vcall = true;
    call_.callType = o[2] >> 5;
    call_.group = call_.callType <= 1;  // broadcast or conference call (table 6.5-8)
    call_.efr = (o[2] & 7) == 3;        // transmission mode 9600 bit/s EFR (table 6.5-9)
    call_.src = (uint32_t)(o[3] << 8 | o[4]);
    call_.dst = (uint32_t)(o[5] << 8 | o[6]);
    call_.cipher = o[7] >> 6;                       // cipher type (table 6.5-24)
    if (call_.cipher != 0) call_.encrypted = true;
}

// VoiceStart, or a Header when what is known of the call changed since the last event
void NxdnDecoder::tell(bool start) {
    Event e{start ? Event::VoiceStart : Event::Header};
    e.ran = call_.ran;
    e.src = call_.src;
    e.dst = call_.dst;
    e.group = call_.group;
    e.callType = call_.callType;
    e.encrypted = call_.encrypted;
    e.efr = call_.efr;
    if (!start && toldAny_ && e.ran == told_.ran && e.src == told_.src && e.dst == told_.dst && e.group == told_.group &&
        e.callType == told_.callType && e.encrypted == told_.encrypted && e.efr == told_.efr)
        return;
    told_ = e;
    toldAny_ = true;
    std::lock_guard<std::mutex> l(mtx_);
    pushOut(e);
}

void NxdnDecoder::play() {
    for (int i = call_.efr ? 0 : std::max(0, heldN_ - kHeldEhr); i < heldN_; i++) {
        if (call_.efr) {
            char f[8][23];
            fullRate(held_[i], f);
            if (fullSink_) fullSink_(f);
        } else {
            char f[2][4][24];
            halfRate(held_[i], f);
            if (sink_) for (auto& x : f) sink_(1, x);
        }
    }
}

void NxdnDecoder::endCall() {
    if (inCall_) {
        inCall_ = false;
        Event e{Event::VoiceEnd};
        e.ran = call_.ran;
        e.src = call_.src;
        e.dst = call_.dst;
        e.group = call_.group;
        e.callType = call_.callType;
        e.encrypted = call_.encrypted;
        e.efr = call_.efr;
        std::lock_guard<std::mutex> l(mtx_);
        pushOut(e);
    }
    call_ = Call();
    firstAt_ = -1;
    heldN_ = 0;
    misses_ = 0;
    pending_.erase(std::remove_if(pending_.begin(), pending_.end(), [](const Pending& p) { return p.expected; }), pending_.end());
}

// Outbound CAC (6.2.2.1): SR, then one message of 18 octets or two of 9 (structure bit 0).
// SITE_INFO and SRV_INFO carry the Location ID of the site in octets 1-3 (6.4.3.1, 6.4.3.2).
void NxdnDecoder::controlFrame(int64_t se, const uint8_t* cac) {
    if (se < siteFrom_) return;
    int sr = 0;
    for (int i = 0; i < 8; i++) sr = sr << 1 | cac[i];
    uint8_t o[18];
    octets(cac + 8, 18, o);
    const bool dual = (sr >> 6) & 1;
    for (int m = 0; m < (dual ? 2 : 1); m++) {
        const uint8_t* msg = o + 9 * m;
        const int type = msg[0] & 0x3F;
        if (type != kSiteInfo && type != kSrvInfo) continue;
        const uint32_t loc = (uint32_t)(msg[1] << 16 | msg[2] << 8 | msg[3]);
        const int cat = (int)(loc >> 22);
        // table 6.5-1: global 10 + 12 bits, regional 14 + 8, local 17 + 5; 11 reserved
        const int siteBits = cat == 0 ? 12 : cat == 2 ? 8 : cat == 1 ? 5 : 0;
        if (!siteBits) continue;
        const uint32_t system = (loc & 0x3FFFFF) >> siteBits, siteCode = loc & ((1u << siteBits) - 1);
        std::lock_guard<std::mutex> l(mtx_);
        const bool same = site_.category == cat && site_.system == system && site_.site == siteCode && site_.lastAt >= 0 &&
                          se - site_.lastAt < 5 * 48000;
        site_.sightings = same ? site_.sightings + 1 : 1;
        site_.category = cat;
        site_.system = system;
        site_.site = siteCode;
        site_.ran = sr & 0x3F;
        site_.lastAt = se;
        siteFresh_ = true;
    }
}

bool NxdnDecoder::site(Site* out) {
    std::lock_guard<std::mutex> l(mtx_);
    if (!siteFresh_ || site_.sightings < 2) return false;
    siteFresh_ = false;
    *out = site_;
    return true;
}

std::vector<NxdnDecoder::Event> NxdnDecoder::poll() {
    std::lock_guard<std::mutex> l(mtx_);
    std::vector<Event> r;
    r.swap(out_);
    return r;
}
