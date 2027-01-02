// SPDX-License-Identifier: GPL-2.0-or-later
// Error correction and framing of DVB-S, DVB-S2 and DVB-T2, see dvb_fec.h.
#include "dvb_fec.h"
#include "dvb_s2_tables.hh"
#include "dvb_t2_tables.hh"
#include <algorithm>
#include <cstring>
#include <map>
#include <mutex>
#if defined(__SSE2__)
#include <emmintrin.h>
#elif defined(__ARM_NEON)
#include <arm_neon.h>
#endif

namespace dvb {

const char* rateName(int r) {
    static const char* n[] = {"1/4", "1/3", "2/5", "1/2", "3/5", "2/3", "3/4", "4/5", "5/6", "8/9", "9/10", "7/8"};
    return r >= 0 && r < kRates ? n[r] : "";
}

// ---------------------------------------------------------------- LDPC

namespace {

// A bit group's 360 bits go to the checks (x + j q) mod (n - k) for every address x of the group.
// With check c = r + q t the checks of one r form a layer of 360, and bit j meets check t = x / q + j
// of layer x mod q: a rotation. The staircase of the parity bits becomes a rotation by 0 or 1 once
// the parity bits are sorted the same way.
template <class T>
LdpcCode* build() {
    auto* c = new LdpcCode;
    c->n = T::N; c->k = T::K;
    c->q = (T::N - T::K) / 360;
    c->layers.resize((size_t)c->q);
    int g = 0;
    const int* p = T::POS;
    for (int s = 0; T::LEN[s]; s++)
        for (int i = 0; i < T::LEN[s]; i++, g++)
            for (int d = 0; d < T::DEG[s]; d++, p++)
                c->layers[(size_t)(*p % c->q)].push_back({(uint16_t)g, (uint16_t)(*p / c->q), false, false});
    for (int r = 0; r < c->q; r++) {
        auto& l = c->layers[(size_t)r];
        for (auto& a : l) for (auto& b : l) if (&a != &b && a.group == b.group) a.shared = true;
        l.push_back({(uint16_t)(g + r), 0, false, false});
        if (r) l.push_back({(uint16_t)(g + r - 1), 0, false, false});
        else l.push_back({(uint16_t)(g + c->q - 1), 1, false, true});
        c->edges += (int)l.size();
    }
    return c;
}

const LdpcCode* make(bool s, int rate, bool t2) {
    if (s) switch (rate) {
        case R1_4: return build<DVB_S2_TABLE_C1>();
        case R1_3: return build<DVB_S2_TABLE_C2>();
        case R2_5: return build<DVB_S2_TABLE_C3>();
        case R1_2: return build<DVB_S2_TABLE_C4>();
        case R3_5: return t2 ? build<DVB_T2_TABLE_B3>() : build<DVB_S2_TABLE_C5>();
        case R2_3: return build<DVB_S2_TABLE_C6>();
        case R3_4: return build<DVB_S2_TABLE_C7>();
        case R4_5: return build<DVB_S2_TABLE_C8>();
        case R5_6: return build<DVB_S2_TABLE_C9>();
        case R8_9: return build<DVB_S2_TABLE_C10>();
        default: return nullptr;
    }
    switch (rate) {
        case R1_4: return build<DVB_S2_TABLE_B1>();
        case R1_3: return build<DVB_S2_TABLE_B2>();
        case R2_5: return build<DVB_S2_TABLE_B3>();
        case R1_2: return build<DVB_S2_TABLE_B4>();
        case R3_5: return build<DVB_S2_TABLE_B5>();
        case R2_3: return t2 ? build<DVB_T2_TABLE_A3>() : build<DVB_S2_TABLE_B6>();
        case R3_4: return build<DVB_S2_TABLE_B7>();
        case R4_5: return build<DVB_S2_TABLE_B8>();
        case R5_6: return build<DVB_S2_TABLE_B9>();
        case R8_9: return build<DVB_S2_TABLE_B10>();
        case R9_10: return build<DVB_S2_TABLE_B11>();
        default: return nullptr;
    }
}

// sixteen 8-bit lanes
#if defined(__SSE2__)
using V = __m128i;
inline V load(const int8_t* p) { return _mm_loadu_si128((const V*)p); }
inline void store(int8_t* p, V v) { _mm_storeu_si128((V*)p, v); }
inline V all(int8_t v) { return _mm_set1_epi8(v); }
inline V adds(V a, V b) { return _mm_adds_epi8(a, b); }
inline V subs(V a, V b) { return _mm_subs_epi8(a, b); }
inline V vxor(V a, V b) { return _mm_xor_si128(a, b); }
inline V vor(V a, V b) { return _mm_or_si128(a, b); }
inline V minu(V a, V b) { return _mm_min_epu8(a, b); }
inline V maxu(V a, V b) { return _mm_max_epu8(a, b); }
inline V subu(V a, V b) { return _mm_subs_epu8(a, b); }
inline V eq(V a, V b) { return _mm_cmpeq_epi8(a, b); }
inline V sel(V m, V a, V b) { return _mm_or_si128(_mm_and_si128(m, a), _mm_andnot_si128(m, b)); }
inline V neg(V a) { return _mm_cmpgt_epi8(_mm_setzero_si128(), a); }  // all ones where negative
inline bool anyNeg(V a) { return _mm_movemask_epi8(a) != 0; }
#elif defined(__ARM_NEON)
using V = int8x16_t;
inline V load(const int8_t* p) { return vld1q_s8(p); }
inline void store(int8_t* p, V v) { vst1q_s8(p, v); }
inline V all(int8_t v) { return vdupq_n_s8(v); }
inline V adds(V a, V b) { return vqaddq_s8(a, b); }
inline V subs(V a, V b) { return vqsubq_s8(a, b); }
inline V vxor(V a, V b) { return veorq_s8(a, b); }
inline V vor(V a, V b) { return vorrq_s8(a, b); }
inline V minu(V a, V b) { return vreinterpretq_s8_u8(vminq_u8(vreinterpretq_u8_s8(a), vreinterpretq_u8_s8(b))); }
inline V maxu(V a, V b) { return vreinterpretq_s8_u8(vmaxq_u8(vreinterpretq_u8_s8(a), vreinterpretq_u8_s8(b))); }
inline V subu(V a, V b) { return vreinterpretq_s8_u8(vqsubq_u8(vreinterpretq_u8_s8(a), vreinterpretq_u8_s8(b))); }
inline V eq(V a, V b) { return vreinterpretq_s8_u8(vceqq_s8(a, b)); }
inline V sel(V m, V a, V b) { return vbslq_s8(vreinterpretq_u8_s8(m), a, b); }
inline V neg(V a) { return vshrq_n_s8(a, 7); }
inline bool anyNeg(V a) {
    const int64x2_t s = vreinterpretq_s64_s8(vshrq_n_s8(a, 7));
    return (vgetq_lane_s64(s, 0) | vgetq_lane_s64(s, 1)) != 0;
}
#else
struct V { int8_t v[16]; };
template <class F> inline V each(F f) { V r; for (int i = 0; i < 16; i++) r.v[i] = (int8_t)f(i); return r; }
inline int8_t clip8(int x) { return (int8_t)std::max(-128, std::min(127, x)); }
inline V load(const int8_t* p) { V r; memcpy(r.v, p, 16); return r; }
inline void store(int8_t* p, V v) { memcpy(p, v.v, 16); }
inline V all(int8_t v) { return each([&](int) { return v; }); }
inline V adds(V a, V b) { return each([&](int i) { return clip8(a.v[i] + b.v[i]); }); }
inline V subs(V a, V b) { return each([&](int i) { return clip8(a.v[i] - b.v[i]); }); }
inline V vxor(V a, V b) { return each([&](int i) { return a.v[i] ^ b.v[i]; }); }
inline V vor(V a, V b) { return each([&](int i) { return a.v[i] | b.v[i]; }); }
inline V minu(V a, V b) { return each([&](int i) { return std::min((uint8_t)a.v[i], (uint8_t)b.v[i]); }); }
inline V maxu(V a, V b) { return each([&](int i) { return std::max((uint8_t)a.v[i], (uint8_t)b.v[i]); }); }
inline V subu(V a, V b) { return each([&](int i) { return std::max(0, (uint8_t)a.v[i] - (uint8_t)b.v[i]); }); }
inline V eq(V a, V b) { return each([&](int i) { return a.v[i] == b.v[i] ? -1 : 0; }); }
inline V sel(V m, V a, V b) { return each([&](int i) { return (m.v[i] & a.v[i]) | (~m.v[i] & b.v[i]); }); }
inline V neg(V a) { return each([&](int i) { return a.v[i] < 0 ? -1 : 0; }); }
inline bool anyNeg(V a) { int r = 0; for (int i = 0; i < 16; i++) r |= a.v[i] & 0x80; return r != 0; }
#endif
// |a|, 127 at most; m = neg(a)
inline V mag(V a, V m) { return sel(m, subs(all(0), a), a); }

}  // namespace

const LdpcCode* LdpcCode::get(bool s, int rate, bool t2) {
    static std::mutex mtx;
    static std::map<int, const LdpcCode*> codes;
    // only these two differ between the standards
    if (t2 && !(s ? rate == R3_5 : rate == R2_3)) t2 = false;
    std::lock_guard<std::mutex> l(mtx);
    const int key = rate * 4 + (s ? 1 : 0) + (t2 ? 2 : 0);
    auto it = codes.find(key);
    if (it == codes.end()) it = codes.emplace(key, make(s, rate, t2)).first;
    return it->second;
}

void LdpcCode::encode(const uint8_t* info, uint8_t* out) const {
    memcpy(out, info, (size_t)k);
    uint8_t* p = out + k;
    memset(p, 0, (size_t)(n - k));
    for (int r = 0; r < q; r++)
        for (const Edge& e : layers[(size_t)r])
            if (e.group < k / kPar)
                for (int j = 0; j < kPar; j++) p[r + q * ((e.shift + j) % kPar)] ^= info[e.group * kPar + j];
    for (int i = 1; i < n - k; i++) p[i] ^= p[i - 1];
}

int LdpcDecoder::decode(const LdpcCode& c, const int8_t* llr, uint8_t* bits, int maxIter) {
    constexpr int P = LdpcCode::kPar, S = LdpcCode::kStride;
    constexpr int W = (P + 15) / 16 * 16;
    const int groups = c.n / P, info = c.k / P;
    l_.resize((size_t)(groups * S));
    r_.assign((size_t)(c.edges * S), 0);
    v_.resize(64 * (size_t)S);
    for (int g = 0; g < info; g++) memcpy(&l_[(size_t)(g * S)], llr + g * P, P);
    for (int r = 0; r < c.q; r++) {
        int8_t* o = &l_[(size_t)((info + r) * S)];
        const int8_t* in = llr + c.k + r;
        for (int t = 0; t < P; t++) o[t] = in[t * c.q];
    }
    int it = 0;
    bool ok = false;
    alignas(16) int8_t tmp[S], old[S];
    for (; it < maxIter && !ok; it++) {
        ok = true;
        int8_t* R = r_.data();
        for (int r = 0; r < c.q; r++) {
            const auto& layer = c.layers[(size_t)r];
            const int d = (int)layer.size();
            // the values of the bits at their checks
            for (int e = 0; e < d; e++) {
                const auto& ed = layer[(size_t)e];
                const int8_t* L = &l_[(size_t)(ed.group * S)];
                int8_t* v = &v_[(size_t)(e * S)];
                const int s = ed.shift;
                if (s) { memcpy(v, L + P - s, (size_t)s); memcpy(v + s, L, (size_t)(P - s)); }
                else memcpy(v, L, P);
                if (ed.wrap) v[0] = 127;
                memset(v + P, 127, (size_t)(W - P));
            }
            V bad = all(0);
            // offset 1 at the quantisation of LdpcDecoder's callers (an LLR of 1 = 4 steps, dvbs_rx.cpp);
            // checks of high degree need less of it, but the loss is below 0.05 dB
            const V beta = all(1), lim = all(32);
            for (int x = 0; x < W; x += 16) {
                V m1 = all(127), m2 = all(127), sg = all(0), hard = all(0);
                for (int e = 0; e < d; e++) {
                    int8_t* vp = &v_[(size_t)(e * S + x)];
                    const V L = load(vp);
                    hard = vxor(hard, L);
                    const V q = subs(L, load(R + e * S + x));
                    store(vp, q);
                    const V a = mag(q, neg(q));
                    m2 = minu(m2, maxu(m1, a));
                    m1 = minu(m1, a);
                    sg = vxor(sg, q);
                }
                bad = vor(bad, hard);
                const V o1 = minu(subu(m1, beta), lim), o2 = minu(subu(m2, beta), lim);
                for (int e = 0; e < d; e++) {
                    int8_t* vp = &v_[(size_t)(e * S + x)];
                    const V q = load(vp);
                    const V m = eq(mag(q, neg(q)), m1);
                    const V mg = sel(m, o2, o1), s = neg(vxor(sg, q));
                    const V nr = sel(s, subs(all(0), mg), mg);
                    int8_t* rp = R + e * S + x;
                    if (layer[(size_t)e].shared) store(vp, subs(nr, load(rp)));  // the change only
                    else store(vp, adds(q, nr));
                    store(rp, nr);
                }
            }
            if (anyNeg(bad)) ok = false;
            for (int e = 0; e < d; e++) {
                const auto& ed = layer[(size_t)e];
                int8_t* L = &l_[(size_t)(ed.group * S)];
                const int8_t* v = &v_[(size_t)(e * S)];
                const int s = ed.shift;
                if (ed.shared) {
                    // other edges of this layer move the same bits: add this one's change to them
                    memcpy(tmp, v + s, (size_t)(P - s));
                    memcpy(tmp + P - s, v, (size_t)s);
                    memcpy(old, L, P);
                    for (int x = 0; x < W; x += 16) store(tmp + x, adds(load(old + x), load(tmp + x)));
                    memcpy(L, tmp, P);
                } else if (ed.wrap) {
                    memcpy(L, v + 1, P - 1);  // the last bit has no check here
                    R[e * S] = 0;
                } else if (s) {
                    memcpy(L, v + s, (size_t)(P - s));
                    memcpy(L + P - s, v, (size_t)s);
                } else {
                    memcpy(L, v, P);
                }
            }
            R += d * S;
        }
    }
    for (int g = 0; g < info; g++) {
        const int8_t* L = &l_[(size_t)(g * S)];
        for (int j = 0; j < P; j++) bits[g * P + j] = L[j] < 0;
    }
    for (int r = 0; r < c.q; r++) {
        const int8_t* L = &l_[(size_t)((info + r) * S)];
        for (int t = 0; t < P; t++) bits[c.k + r + t * c.q] = L[t] < 0;
    }
    return ok ? it : -1;
}

// ---------------------------------------------------------------- BCH

BchCode::BchCode(int m, int t, int n) : m_(m), t_(t), n_(n), deg_(m * t) {
    const int prim = m == 16 ? 0x1002d : 0x402b;  // x^16+x^5+x^3+x^2+1, x^14+x^5+x^3+x+1
    const int N = (1 << m) - 1;
    exp_.resize((size_t)(2 * N));
    log_.resize((size_t)(N + 1));
    int x = 1;
    for (int i = 0; i < N; i++) {
        exp_[(size_t)i] = exp_[(size_t)(i + N)] = (uint16_t)x;
        log_[(size_t)x] = (uint16_t)i;
        x <<= 1;
        if (x > N) x ^= prim;
    }
    // generator: product of the minimal polynomials of a^1, a^3, ... a^(2t-1)
    g_ = {1};
    for (int i = 1; i < 2 * t; i += 2) {
        std::vector<uint16_t> p{1};  // over the field
        int e = i;
        do {
            std::vector<uint16_t> np(p.size() + 1, 0);
            for (size_t j = 0; j < p.size(); j++) {
                np[j + 1] ^= p[j];
                if (p[j]) np[j] ^= exp_[(size_t)(log_[p[j]] + e)];
            }
            p = np;
            e = (int)((2LL * e) % N);
        } while (e != i);
        std::vector<uint8_t> ng(g_.size() + p.size() - 1, 0);
        for (size_t a = 0; a < g_.size(); a++) if (g_[a]) for (size_t b = 0; b < p.size(); b++) ng[a + b] ^= (uint8_t)p[b];
        g_ = ng;
    }
    // the remainder register: bit deg-1 of the polynomial at the top of rem[2]'s end (left aligned)
    uint64_t gl[3] = {0, 0, 0};  // left aligned, without x^deg
    for (int i = 0; i < deg_; i++) if (g_[(size_t)(deg_ - 1 - i)]) gl[i / 64] |= 1ull << (63 - i % 64);
    table_.resize(256);
    for (int b = 0; b < 256; b++) {
        uint64_t r[3] = {(uint64_t)b << 56, 0, 0};
        for (int j = 0; j < 8; j++) {
            const bool top = r[0] >> 63;
            r[0] = r[0] << 1 | r[1] >> 63; r[1] = r[1] << 1 | r[2] >> 63; r[2] <<= 1;
            if (top) for (int w = 0; w < 3; w++) r[w] ^= gl[w];
        }
        table_[(size_t)b] = {r[0], r[1], r[2]};
    }
}

// bits(x) x^deg mod g, left aligned
void BchCode::remainder(const uint8_t* bits, int len, uint64_t r[3]) const {
    r[0] = r[1] = r[2] = 0;
    auto one = [&](int byte) {
        const auto& t = table_[(size_t)((r[0] >> 56) ^ (uint64_t)byte)];
        r[0] = (r[0] << 8 | r[1] >> 56) ^ t[0];
        r[1] = (r[1] << 8 | r[2] >> 56) ^ t[1];
        r[2] = r[2] << 8 ^ t[2];
    };
    int i = 0;
    // a leading part of a byte is padded with zeros in front, which change nothing
    const int head = len % 8;
    int b = 0;
    for (; i < head; i++) b = b << 1 | bits[i];
    if (head) one(b);
    for (; i < len; i += 8) {
        b = 0;
        for (int j = 0; j < 8; j++) b = b << 1 | bits[i + j];
        one(b);
    }
}

void BchCode::encode(uint8_t* bits) const {
    uint64_t r[3];
    remainder(bits, k(), r);
    for (int i = 0; i < deg_; i++) bits[k() + i] = (r[i / 64] >> (63 - i % 64)) & 1;
}

int BchCode::decode(uint8_t* bits) const {
    uint64_t r[3];
    remainder(bits, k(), r);
    for (int i = 0; i < deg_; i++) if (bits[k() + i]) r[i / 64] ^= 1ull << (63 - i % 64);
    if (!(r[0] | r[1] | r[2])) return 0;
    const int N = (1 << m_) - 1;
    std::vector<uint16_t> s((size_t)(2 * t_ + 1), 0);
    for (int i = 0; i < deg_; i++)
        if (r[i / 64] >> (63 - i % 64) & 1) {
            const long long e = deg_ - 1 - i;
            for (int j = 1; j <= 2 * t_; j++) s[(size_t)j] ^= exp_[(size_t)(e * j % N)];
        }
    auto mul = [&](uint16_t a, uint16_t b) -> uint16_t { return a && b ? exp_[(size_t)(log_[a] + log_[b])] : 0; };
    auto inv = [&](uint16_t a) -> uint16_t { return exp_[(size_t)(N - log_[a])]; };
    // Berlekamp-Massey
    std::vector<uint16_t> c{1}, b{1};
    int L = 0, gap = 1;
    uint16_t bd = 1;
    for (int i = 0; i < 2 * t_; i++) {
        uint16_t d = s[(size_t)(i + 1)];
        for (int j = 1; j <= L && j < (int)c.size(); j++) d ^= mul(c[(size_t)j], s[(size_t)(i + 1 - j)]);
        if (!d) { gap++; continue; }
        const auto old = c;
        const uint16_t f = mul(d, inv(bd));
        if (c.size() < b.size() + (size_t)gap) c.resize(b.size() + (size_t)gap, 0);
        for (size_t j = 0; j < b.size(); j++) c[j + (size_t)gap] ^= mul(f, b[j]);
        if (2 * L <= i) { L = i + 1 - L; b = old; bd = d; gap = 1; } else gap++;
    }
    if (L > t_) return -1;
    while (c.size() > 1 && !c.back()) c.pop_back();
    if ((int)c.size() - 1 != L) return -1;
    // Chien search over the positions the shortened code has
    std::vector<int> at;
    std::vector<int> lg((size_t)L + 1);
    for (int j = 0; j <= L; j++) lg[(size_t)j] = c[(size_t)j] ? log_[c[(size_t)j]] : -1;
    for (int e = 0; e < n_ && (int)at.size() < L; e++) {
        // root a^-e: an error at x^e
        uint16_t v = 0;
        for (int j = 0; j <= L; j++) if (lg[(size_t)j] >= 0) {
            v ^= exp_[(size_t)lg[(size_t)j]];
            lg[(size_t)j] -= j;
            if (lg[(size_t)j] < 0) lg[(size_t)j] += N;
        }
        if (!v) at.push_back(n_ - 1 - e);
    }
    if ((int)at.size() != L) return -1;
    for (int p : at) bits[p] ^= 1;
    return L;
}

const BchCode* BchCode::get(bool s, int rate, bool t2) {
    static std::mutex mtx;
    static std::map<int, const BchCode*> codes;
    const LdpcCode* l = LdpcCode::get(s, rate, t2);
    if (!l) return nullptr;
    const int t = s ? 12 : rate == R2_3 || rate == R5_6 ? 10 : rate == R8_9 || rate == R9_10 ? 8 : 12;
    std::lock_guard<std::mutex> g(mtx);
    const int key = l->k * 2 + (s ? 1 : 0);
    auto it = codes.find(key);
    if (it == codes.end()) it = codes.emplace(key, new BchCode(s ? 14 : 16, t, l->k)).first;
    return it->second;
}

// ---------------------------------------------------------------- BBFRAME

void bbScramble(uint8_t* bits, int len) {
    static const std::vector<uint8_t> seq = [] {
        std::vector<uint8_t> s(64800);
        unsigned r = 0x4a80;  // 100101010000000, bit 1 of the register first
        for (auto& b : s) {
            const unsigned f = ((r >> 1) ^ r) & 1;  // stages 14 and 15
            b = (uint8_t)f;
            r = r >> 1 | f << 14;
        }
        return s;
    }();
    for (int i = 0; i < len; i++) bits[i] ^= seq[(size_t)i];
}

uint8_t crc8(const uint8_t* p, size_t n) {  // x^8+x^7+x^6+x^4+x^2+1
    static const auto tab = [] {
        std::array<uint8_t, 256> t{};
        for (int i = 0; i < 256; i++) {
            int v = i;
            for (int j = 0; j < 8; j++) v = v & 0x80 ? (v << 1) ^ 0xd5 : v << 1;
            t[(size_t)i] = (uint8_t)v;
        }
        return t;
    }();
    uint8_t c = 0;
    for (size_t i = 0; i < n; i++) c = tab[c ^ p[i]];
    return c;
}

void BbDeframer::reset() {
    info_ = Info();
    lost();
    gotIsi_ = -1;
    crcErr_ = 0;
}

bool BbDeframer::frame(const uint8_t* bits, int kbch) {
    auto byteAt = [&](int pos) { int v = 0; for (int j = 0; j < 8; j++) v = v << 1 | bits[pos + j]; return (uint8_t)v; };
    uint8_t h[10];
    for (int i = 0; i < 10; i++) h[i] = byteAt(8 * i);
    if (crc8(h, 9) != h[9]) { lost(); return false; }
    info_.valid = true;
    info_.ts = (h[0] >> 6) == 3;
    info_.single = h[0] >> 5 & 1;
    info_.ccm = h[0] >> 4 & 1;
    info_.issy = h[0] >> 3 & 1;
    info_.npd = h[0] >> 2 & 1;
    static const int ro[] = {35, 25, 20, -1};
    info_.rolloff = ro[h[0] & 3];
    const int isi = info_.single ? 0 : h[1];
    if (gotIsi_ < 0) gotIsi_ = wantIsi_ >= 0 ? wantIsi_ : isi;
    if (!info_.single && isi != (wantIsi_ >= 0 ? wantIsi_ : gotIsi_)) return true;  // another stream's frame
    info_.isi = isi;
    info_.upl = h[2] << 8 | h[3];
    const int dfl = h[4] << 8 | h[5], syncd = h[7] << 8 | h[8];
    if (!info_.ts || dfl > kbch - 80 || dfl % 8) { if (info_.ts) lost(); return true; }
    // user packet: the CRC-8 of the packet before in place of the sync byte, 187 bytes, then the
    // time stamp (ISSY, 2 or 3 bytes) and the count of null packets deleted before it
    const int len = info_.upl >= 188 * 8 ? info_.upl / 8 : 188 + (info_.issy ? 2 : 0) + (info_.npd ? 1 : 0);
    if (up_.size() != (size_t)len) { up_.assign((size_t)len, 0); lost(); }
    const int n = dfl / 8;
    int i = 0;
    if (syncd == 0xffff) {  // no packet starts here
        if (!synced_) return true;
    } else if (!synced_ || (have_ + (size_t)syncd / 8) % (size_t)len != 0) {
        have_ = 0;
        synced_ = true;
        crcKnown_ = false;
        i = syncd / 8;
        if (i > n) { lost(); return true; }
    }
    for (; i < n; i++) {
        up_[have_++] = byteAt(80 + 8 * i);
        if (have_ == (size_t)len) { have_ = 0; upEnd(); }
    }
    return true;
}

void BbDeframer::upEnd() {
    // the CRC of this packet comes with the next one: a wrong one here says the packet before was bad,
    // which has gone out already; after the LDPC and BCH codes that happens only on a lost frame
    const bool bad = crcKnown_ && up_[0] != prevCrc_;
    if (bad) crcErr_++;
    prevCrc_ = crc8(&up_[1], up_.size() - 1);
    crcKnown_ = true;
    uint8_t p[188];
    if (info_.npd) {
        memset(p, 0xff, sizeof p);
        p[0] = 0x47; p[1] = 0x1f; p[2] = 0xff; p[3] = 0x10;
        if (onPacket) for (int i = up_.back(); i > 0; i--) onPacket(p, false);
    }
    memcpy(p, up_.data(), 188);
    p[0] = 0x47;
    if (onPacket) onPacket(p, false);
}

// ---------------------------------------------------------------- convolutional code

const Puncture& puncture(int rate) {
    // EN 300 421, table 2, in the order the coded bits are sent (I first, then Q)
    static const Puncture p12{1, 2, {0, 1}};
    static const Puncture p23{2, 3, {0, 1, 3}};
    static const Puncture p34{3, 4, {0, 1, 3, 4}};
    static const Puncture p56{5, 6, {0, 1, 3, 4, 7, 8}};
    static const Puncture p78{7, 8, {0, 1, 3, 5, 7, 8, 11, 12}};
    switch (rate) {
        case R2_3: return p23;
        case R3_4: return p34;
        case R5_6: return p56;
        case R7_8: return p78;
        default: return p12;
    }
}

void Viterbi::reset() {
    memset(m_, 0, sizeof m_);
    dec_.assign((size_t)(kBlock + kTrace) * 64, 0);
    fill_ = 0;
}

namespace {
typedef uint8_t u8x16 __attribute__((vector_size(16)));  // GCC and Clang: SSE2, NEON
inline u8x16 load16(const uint8_t* p) { u8x16 v; memcpy(&v, p, 16); return v; }
inline void store16(uint8_t* p, u8x16 v) { memcpy(p, &v, 16); }
// every other byte of the two
inline u8x16 evens(u8x16 a, u8x16 b) {
#if defined(__clang__)
    return __builtin_shufflevector(a, b, 0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30);
#else
    typedef uint16_t u16x8 __attribute__((vector_size(16)));
#if defined(__SSE2__)
    return (u8x16)__builtin_ia32_packuswb128((__v8hi)((u16x8)a & 255), (__v8hi)((u16x8)b & 255));
#else
    return __builtin_shuffle(a, b, u8x16{0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30});
#endif
#endif
}
inline u8x16 odds(u8x16 a, u8x16 b) {
#if defined(__clang__)
    return __builtin_shufflevector(a, b, 1, 3, 5, 7, 9, 11, 13, 15, 17, 19, 21, 23, 25, 27, 29, 31);
#else
    typedef uint16_t u16x8 __attribute__((vector_size(16)));
#if defined(__SSE2__)
    return (u8x16)__builtin_ia32_packuswb128((__v8hi)((u16x8)a >> 8), (__v8hi)((u16x8)b >> 8));
#else
    return __builtin_shuffle(a, b, u8x16{1, 3, 5, 7, 9, 11, 13, 15, 17, 19, 21, 23, 25, 27, 29, 31});
#endif
#endif
}
inline u8x16 every(uint8_t x) { return u8x16{} + x; }
inline u8x16 smaller(u8x16 a, u8x16 b, u8x16 m) { return (a & ~m) | (b & m); }
}  // namespace

void Viterbi::decode(const uint8_t* xy, size_t n, std::vector<uint8_t>& bits) {
    // state = the last 6 bits, the newest in bit 5. Predecessors of s: (s << 1 & 63) | 0/1, input bit s >> 5.
    // Butterfly i (0..31): the states 2i and 2i+1 go to i (bit 0) and i + 32 (bit 1).
    static const auto br = [] {
        struct T { alignas(16) uint8_t x[32], y[32]; } t;
        for (unsigned i = 0; i < 32; i++) {  // register (bit 0, state 2i): both generators have their end taps set
            t.x[i] = parity(2 * i & kX) ? 127 : 0;
            t.y[i] = parity(2 * i & kY) ? 127 : 0;
        }
        return t;
    }();
    const u8x16 bx[2] = {load16(br.x), load16(br.x + 16)}, by[2] = {load16(br.y), load16(br.y + 16)};
    const size_t steps = (size_t)(kBlock + kTrace);
    size_t at = 0;
    while (at < n) {
        const size_t todo = std::min(n - at, steps - fill_);
        u8x16 m[4] = {load16(m_), load16(m_ + 16), load16(m_ + 32), load16(m_ + 48)};
        for (size_t k = 0; k < todo; k++) {
            // distance to the branch's code bits, 0..63 for both together
            const int sx = xy[2 * (at + k)] >> 1, sy = xy[2 * (at + k) + 1] >> 1;
            const u8x16 vx = every((uint8_t)sx), vy = every((uint8_t)sy);
            u8x16 nm[4];
            uint8_t* d = &dec_[(fill_ + k) * 64];
            for (int h = 0; h < 2; h++) {
                const u8x16 c0 = (u8x16)(((bx[h] ^ vx) + (by[h] ^ vy)) >> 2), c1 = 63 - c0;
                const u8x16 a = evens(m[2 * h], m[2 * h + 1]), b = odds(m[2 * h], m[2 * h + 1]);
                const u8x16 p0 = a + c0, p1 = b + c1, q0 = a + c1, q1 = b + c0;
                const u8x16 dp = (u8x16)(p1 < p0), dq = (u8x16)(q1 < q0);
                nm[h] = smaller(p0, p1, dp);
                nm[h + 2] = smaller(q0, q1, dq);
                store16(d + 16 * h, dp);
                store16(d + 32 + 16 * h, dq);
            }
            // The metrics spread less than 6 x 63 / 2 and grow by at most 63: taking the least off every
            // time is needed only once one of them is high.
            u8x16 l = smaller(nm[0], nm[1], (u8x16)(nm[1] < nm[0])), l2 = smaller(nm[2], nm[3], (u8x16)(nm[3] < nm[2]));
            l = smaller(l, l2, (u8x16)(l2 < l));
            uint64_t w[2];
            memcpy(w, &l, 16);
            uint8_t q[8], mn = 255;
            for (int i = 0; i < 2; i++) { memcpy(q, &w[i], 8); for (uint8_t v : q) mn = std::min(mn, v); }
            const u8x16 vm = every(mn), top = every(190);
            for (int i = 0; i < 4; i++) { const u8x16 v = nm[i] - vm; m[i] = smaller(v, top, (u8x16)(top < v)); }
        }
        for (int i = 0; i < 4; i++) store16(m_ + 16 * i, m[i]);
        fill_ += todo;
        at += todo;
        if (fill_ < steps) break;
        int s = 0;
        for (int i = 1; i < 64; i++) if (m_[i] < m_[s]) s = i;
        const size_t o = bits.size();
        bits.resize(o + kBlock);
        for (size_t i = steps; i-- > 0;) {
            if (i < kBlock) bits[o + i] = (uint8_t)(s >> 5);
            s = (s << 1 & 63) | (dec_[i * 64 + (size_t)s] & 1);
        }
        memmove(dec_.data(), dec_.data() + kBlock * 64, (size_t)kTrace * 64);
        fill_ = kTrace;
    }
}

// ---------------------------------------------------------------- RS(204,188)

namespace {
struct Gf256 {
    uint8_t e[512], l[256];
    uint8_t g[17];
    Gf256() {
        int x = 1;
        for (int i = 0; i < 255; i++) { e[i] = e[i + 255] = (uint8_t)x; l[x] = (uint8_t)i; x <<= 1; if (x & 256) x ^= 0x11d; }
        l[0] = 0;
        memset(g, 0, sizeof g);
        g[0] = 1;  // g[i] = coefficient of x^i, roots a^0..a^15
        for (int r = 0; r < 16; r++)
            for (int i = r + 1; i >= 0; i--) g[i] = (uint8_t)((i ? g[i - 1] : 0) ^ mul(g[i], e[r]));
    }
    uint8_t mul(uint8_t a, uint8_t b) const { return a && b ? e[l[a] + l[b]] : 0; }
};
const Gf256& gf() { static const Gf256 g; return g; }
}  // namespace

void rs204Encode(uint8_t* p) {
    const Gf256& f = gf();
    uint8_t r[16] = {0};
    for (int i = 0; i < 188; i++) {
        const uint8_t t = p[i] ^ r[0];
        for (int j = 0; j < 15; j++) r[j] = r[j + 1] ^ f.mul(t, f.g[15 - j]);
        r[15] = f.mul(t, f.g[0]);
    }
    memcpy(p + 188, r, 16);
}

int rs204Decode(uint8_t* p) {
    const Gf256& f = gf();
    // the remainder first: zero on a clean packet, at a fraction of the cost of 16 syndromes
    static const auto tab = [] {
        std::array<std::array<uint8_t, 16>, 256> t{};
        for (int v = 0; v < 256; v++) for (int j = 0; j < 16; j++) t[(size_t)v][(size_t)j] = gf().mul((uint8_t)v, gf().g[15 - j]);
        return t;
    }();
    uint8_t r[17] = {0};
    for (int i = 0; i < 188; i++) {
        const auto& t = tab[p[i] ^ r[0]];
        for (int j = 0; j < 16; j++) r[j] = r[j + 1] ^ t[(size_t)j];
    }
    uint8_t any = 0;
    for (int j = 0; j < 16; j++) { r[j] ^= p[188 + j]; any |= r[j]; }
    if (!any) return 0;
    uint8_t s[16];
    for (int i = 0; i < 16; i++) {
        uint8_t v = 0;
        for (int j = 0; j < 16; j++) v = (uint8_t)(f.mul(v, f.e[i]) ^ r[j]);
        s[i] = v;
    }
    uint8_t c[17] = {1}, b[17] = {1};
    int L = 0, gap = 1;
    uint8_t bd = 1;
    for (int i = 0; i < 16; i++) {
        uint8_t d = s[i];
        for (int j = 1; j <= L; j++) d ^= f.mul(c[j], s[i - j]);
        if (!d) { gap++; continue; }
        uint8_t old[17];
        memcpy(old, c, 17);
        const uint8_t k = f.mul(d, f.e[255 - f.l[bd]]);
        for (int j = 0; j + gap < 17; j++) c[j + gap] ^= f.mul(k, b[j]);
        if (2 * L <= i) { L = i + 1 - L; memcpy(b, old, 17); bd = d; gap = 1; } else gap++;
    }
    if (L > 8) return -1;
    uint8_t w[16] = {0};  // evaluator
    for (int i = 0; i < 16; i++) for (int j = 0; j <= std::min(i, L); j++) w[i] ^= f.mul(c[j], s[i - j]);
    int pos[8], n = 0;
    uint8_t val[8];
    for (int e = 0; e < 204; e++) {
        const int inv = (255 - e) % 255;
        uint8_t v = 0;
        for (int j = 0; j <= L; j++) if (c[j]) v ^= f.e[(f.l[c[j]] + inv * j) % 255];
        if (v) continue;
        if (n == L) return -1;
        uint8_t num = 0, den = 0;
        for (int j = 0; j < 16; j++) if (w[j]) num ^= f.e[(f.l[w[j]] + inv * j) % 255];
        for (int j = 1; j <= L; j += 2) if (c[j]) den ^= f.e[(f.l[c[j]] + inv * (j - 1)) % 255];
        if (!den) return -1;
        // first root a^0: the value carries a factor X
        pos[n] = 203 - e;
        val[n++] = f.mul(f.mul(num, f.e[255 - f.l[den]]), f.e[e]);
    }
    if (n != L) return -1;
    for (int i = 0; i < n; i++) p[pos[i]] ^= val[i];
    return n;
}

// ---------------------------------------------------------------- DVB-S outer code

void DvbSOuter::reset() {
    hist_.clear();
    lock_ = 0; pos_ = 0; miss_ = 0; nbit_ = 0; sh_ = 0; inv_ = 0;
    for (int i = 0; i < 12; i++) { fifo_[(size_t)i].assign((size_t)(17 * i), 0); fp_[(size_t)i] = 0; }
    branch_ = 0; nbuf_ = 0; group_ = -1; warm_ = 0;
}

void DvbSOuter::bits(const uint8_t* b, size_t n) {
    constexpr size_t P = 204 * 8;
    for (size_t i = 0; i < n; i++) {
        if (!lock_) {
            // the sync byte 0x47 (0xb8 in every eighth packet) at the same place in seven packets
            hist_.push_back(b[i]);
            if (hist_.size() < 6 * P + 8) continue;
            const uint8_t* h = hist_.data() + hist_.size() - 6 * P - 8;
            int same = 0, other = 0;
            for (int k = 0; k < 7; k++) {
                int v = 0;
                for (int j = 0; j < 8; j++) v = v << 1 | h[(size_t)k * P + (size_t)j];
                same += v == 0x47; other += v == 0xb8;
            }
            if (hist_.size() > 20 * P) hist_.erase(hist_.begin(), hist_.begin() + (long)(12 * P));
            if (same + other < 7 || (same > 1 && other > 1)) continue;
            inv_ = other > same ? 1 : 0;
            lock_ = 1; miss_ = 0; pos_ = 1; nbit_ = 0;
            for (auto& f : fifo_) std::fill(f.begin(), f.end(), 0);
            branch_ = 0; nbuf_ = 0; group_ = -1; warm_ = 0;
            hist_.clear();
            byte(inv_ ? 0xb8 ^ 0xff : 0x47);  // whichever it was, the value matters only after RS
            continue;
        }
        sh_ = (uint8_t)(sh_ << 1 | (b[i] ^ inv_));
        if (++nbit_ < 8) continue;
        nbit_ = 0;
        if (pos_ == 0) {
            if (sh_ == 0x47 || sh_ == 0xb8) miss_ = 0;
            else if (++miss_ > 16) { reset(); continue; }
        }
        if (++pos_ == 204) pos_ = 0;
        byte(sh_);
    }
}

void DvbSOuter::byte(uint8_t v) {
    // branch j is delayed by 17 (11 - j) packets' worth of its own bytes
    auto& f = fifo_[(size_t)(11 - branch_)];
    uint8_t o = v;
    if (!f.empty()) {
        size_t& p = fp_[(size_t)(11 - branch_)];
        o = f[p];
        f[p] = v;
        if (++p == f.size()) p = 0;
    }
    if (++branch_ == 12) branch_ = 0;
    buf_[nbuf_++] = o;
    if (nbuf_ < 204) return;
    nbuf_ = 0;
    if (warm_ < 11) { warm_++; return; }  // the delay lines are not full yet
    packet(buf_);
}

void DvbSOuter::packet(const uint8_t* q) {
    static const auto seq = [] {  // PRBS 1 + x^14 + x^15 over 8 packets, off at the seven sync bytes 0x47
        std::vector<uint8_t> s(188 * 8, 0);
        unsigned r = 0x4a80;
        for (size_t i = 1; i < s.size(); i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) { const unsigned f = ((r >> 1) ^ r) & 1; v = v << 1 | (int)f; r = r >> 1 | f << 14; }
            s[i] = i % 188 ? (uint8_t)v : 0;
        }
        return s;
    }();
    uint8_t p[204];
    memcpy(p, q, 204);
    const int e = rs204Decode(p);
    cnt_[1]++;
    if (e < 0) cnt_[2]++; else cnt_[0] += (uint64_t)e;
    if (e >= 0 && p[0] == 0xb8) group_ = 0;
    else if (group_ >= 0) group_ = (group_ + 1) & 7;
    if (group_ < 0) return;
    if (e >= 0 && p[0] != 0x47 && p[0] != 0xb8) return;
    if (e >= 0 && p[0] == 0x47 && group_ == 0) { group_ = -1; return; }
    for (int i = 1; i < 188; i++) p[i] ^= seq[(size_t)(group_ * 188 + i)];
    p[0] = 0x47;
    if (e < 0) p[1] |= 0x80;  // transport error indicator
    if (onPacket) onPacket(p, e < 0);
}

}  // namespace dvb
