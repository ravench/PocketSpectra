// SPDX-License-Identifier: GPL-2.0-or-later
// See tetra_speech.h; clause numbers: ETSI EN 300 395-2 V1.3.3.
#include "tetra_speech.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <vector>
#include "tetra.h"
extern "C" {
#include "openacelp.h"
}

namespace tetra {
namespace {
constexpr int kC0 = 51, kC1 = 56, kC2 = 30;
// Table 6: the order of the bits of a speech frame (B1 = 1), class 0, 1 and 2. In a full slot (table
// 5) each position holds that bit of the first frame and then the same of the second.
constexpr uint8_t kOrder[kSpeechBits] = {
    35, 36, 37, 38, 39, 40, 41, 42, 43, 47, 48, 56, 61, 62, 63, 64, 65, 66, 67, 68, 69, 70, 74, 75, 83, 88, 89, 90, 91, 92,
    93, 94, 95, 96, 97, 101, 102, 110, 115, 116, 117, 118, 119, 120, 121, 122, 123, 124, 128, 129, 137,
    58, 85, 112, 54, 81, 108, 135, 50, 77, 104, 131, 45, 72, 99, 126, 55, 82, 109, 136, 5, 13, 34, 8, 16, 17, 22, 23, 24,
    25, 26, 6, 14, 7, 15, 60, 87, 114, 46, 73, 100, 127, 44, 71, 98, 125, 33, 49, 76, 103, 130, 59, 86, 113, 57, 84, 111,
    18, 19, 20, 21, 31, 32, 53, 80, 107, 134, 1, 2, 3, 4, 9, 10, 11, 12, 27, 28, 29, 30, 52, 79, 106, 133, 51, 78, 105, 132};
// clause 5.4.3.1: bit j = coefficient of D^j
constexpr uint8_t kGen[3] = {0x1F, 0x1B, 0x15};
inline int parity(unsigned v) { return __builtin_popcount(v) & 1; }

struct Punct { int t, period; uint8_t p[17]; };
constexpr Punct kR23 = {3, 6, {1, 2, 4}};                                                                // 5.5.2.1
constexpr Punct kR818 = {9, 12, {1, 2, 3, 4, 5, 7, 8, 10, 11}};                                          // 5.5.2.2
constexpr Punct kR817 = {17, 24, {1, 2, 3, 4, 5, 7, 8, 10, 11, 13, 14, 16, 17, 19, 20, 22, 23}};         // 5.6.2.1

// a slot's layout: frames, bits of classes 0-2 with checksum and tail, coded bits
struct Layout {
    int frames, c0, c1, crc, k2, n3;  // k2 = coded input bits (classes 1 and 2, checksum, 4 tail bits)
    explicit Layout(bool full) : frames(full ? 2 : 1), c0(kC0 * frames), c1(kC1 * frames), crc(full ? 8 : 4),
        k2(c1 + kC2 * frames + crc + 4), n3(full ? 432 : 216) {}
    // where coded bit i (0-based, behind class 0) lies in the output of the mother code (0-based)
    int mother(int i, bool full) const {
        const int n1 = c1 * 3 / 2;
        const Punct& p = i < n1 ? kR23 : full ? kR818 : kR817;
        const int from = i < n1 ? 0 : 3 * c1;
        if (i >= n1) i -= n1;
        return from + p.period * (i / p.t) + p.p[i % p.t] - 1;
    }
    // type-3 bit i (0-based) -> its place in the slot: 5.5.3, or as the half slot signalling (5.6.3)
    static int place(int i, bool full) { return full ? (i % 18) * 24 + i / 18 : TetraDecoder::interleaveIndex(i + 1, 216, 101) - 1; }
};

// clauses 5.5.1 and 5.6.1: the remainder of the class 2 bits, the first of them the lowest power
void checksum(const uint8_t* c2, int n, bool full, uint8_t* out) {
    const int deg = full ? 7 : 4;
    const unsigned g = full ? 0x89 : 0x13;  // 1 + X^3 + X^7, 1 + X + X^4
    unsigned r = 0;
    for (int i = n - 1; i >= 0; i--) {
        r = (r << 1) ^ ((unsigned)c2[i] << deg);
        if (r >> deg & 1) r ^= g;
    }
    int sum = 0;
    for (int i = 0; i < deg; i++) sum ^= out[i] = r >> i & 1;
    if (full) {
        for (int i = 0; i < n; i++) sum ^= c2[i];
        out[7] = (uint8_t)sum;
    }
}
}  // namespace

void speechEncode(const uint8_t* a, const uint8_t* b, uint32_t ecc30, uint8_t* out) {
    const bool full = b != nullptr;
    const Layout l(full);
    std::vector<uint8_t> t2;  // type-2 bits
    for (uint8_t o : kOrder) {
        t2.push_back(a[o - 1] & 1);
        if (full) t2.push_back(b[o - 1] & 1);
    }
    uint8_t crc[8];
    checksum(&t2[(size_t)(l.c0 + l.c1)], kC2 * l.frames, full, crc);
    t2.insert(t2.end(), crc, crc + l.crc);
    t2.insert(t2.end(), 4, 0);
    std::vector<uint8_t> v((size_t)(3 * l.k2)), p((size_t)l.n3);
    unsigned reg = 0;
    for (int k = 0; k < l.k2; k++) {
        reg = (reg << 1 | t2[(size_t)(l.c0 + k)]) & 0x1F;
        for (int i = 0; i < 3; i++) v[(size_t)(3 * k + i)] = (uint8_t)parity(reg & kGen[i]);
    }
    TetraDecoder::scrambleSeq(ecc30, p.data(), l.n3);
    for (int i = 0; i < l.n3; i++) {
        const int at = Layout::place(i, full);
        out[at] = (uint8_t)((i < l.c0 ? t2[(size_t)i] : v[(size_t)l.mother(i - l.c0, full)]) ^ p[(size_t)at]);
    }
}

bool speechDecode(const float* soft, bool full, uint32_t ecc30, uint8_t* a, uint8_t* b, float* metric) {
    const Layout l(full);
    uint8_t p[432], t2[286];
    float m[3 * 184] = {};  // the mother code's bits, 0 = not sent
    TetraDecoder::scrambleSeq(ecc30, p, l.n3);
    float all = 1e-9f;
    for (int i = 0; i < l.n3; i++) {
        const int at = Layout::place(i, full);
        const float s = p[at] ? -soft[at] : soft[at];
        if (i < l.c0) { t2[i] = s > 0; continue; }
        m[l.mother(i - l.c0, full)] = s;
        all += std::fabs(s);
    }
    // Viterbi, 16 states (the last four bits), from and to state 0
    float pm[16], nm[16];
    std::fill(pm, pm + 16, -1e30f);
    pm[0] = 0;
    uint16_t surv[184];  // bit s: the bit that left the register on the way to state s
    for (int k = 0; k < l.k2; k++) {
        std::fill(nm, nm + 16, -1e30f);
        uint16_t sv = 0;
        for (unsigned reg = 0; reg < 32; reg++) {
            const unsigned from = reg >> 1 & 0xF, to = reg & 0xF;
            float v = pm[from];
            for (int i = 0; i < 3; i++) v += parity(reg & kGen[i]) ? m[3 * k + i] : -m[3 * k + i];
            if (v > nm[to]) {
                nm[to] = v;
                sv = (uint16_t)((sv & ~(1u << to)) | (reg >> 4) << to);
            }
        }
        surv[k] = sv;
        std::copy(nm, nm + 16, pm);
    }
    if (metric) *metric = pm[0] / all;
    unsigned s = 0;
    for (int k = l.k2 - 1; k >= 0; k--) {
        t2[l.c0 + k] = s & 1;
        s = s >> 1 | (surv[k] >> s & 1u) << 3;
    }
    uint8_t crc[8];
    const uint8_t* c2 = t2 + l.c0 + l.c1;
    checksum(c2, kC2 * l.frames, full, crc);
    if (!std::equal(crc, crc + l.crc, c2 + kC2 * l.frames)) return false;
    for (int i = 0; i < kSpeechBits; i++) {
        a[kOrder[i] - 1] = t2[l.frames * i];
        if (full) b[kOrder[i] - 1] = t2[2 * i + 1];
    }
    return true;
}

void SpeechJudge::frame(const uint8_t* bits) {
    oa_params_t p;
    oa_unpack_params(bits, &p);
    const oa_tables_t& t = oa_tables_tetra;
    int q[10];  // in the cosine domain: falling from the first to the last
    for (int i = 0; i < 3; i++) q[i] = t.lsp1[3 * p.lsp[0] + i], q[3 + i] = t.lsp2[3 * p.lsp[1] + i];
    for (int i = 0; i < 4; i++) q[6 + i] = t.lsp3[4 * p.lsp[2] + i];
    float s = 0;
    // The weights are rounded logarithms of how often each happens in ten people's speech through a
    // TETRA coder against random bits (order wrong at the first border: never against 35 %).
    for (int i : {2, 5}) s += q[i] < q[i + 1] ? (i == 2 ? -3.f : -2.f) : 0.4f;
    if (n_ > 0) {
        int d = 0;
        for (int i = 0; i < 10; i++) d += std::abs(q[i] - last_[i]);
        d /= 10;
        s += d < 1600 ? 3.5f : d < 2500 ? 1.5f : d < 3500 ? -0.3f : d < 5000 ? -2.f : -3.3f;
    }
    std::copy(q, q + 10, last_);
    n_++;
    sum_ = std::max(-kMax, std::min(kMax, sum_ + s));
}
}  // namespace tetra
