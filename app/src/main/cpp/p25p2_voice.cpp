// SPDX-License-Identifier: GPL-2.0-or-later
// P25 phase 2 voice, see p25p2_voice.h.
#include "p25p2_voice.h"
#include "dmr.h"
#include "ysf.h"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>

namespace {
constexpr int kSps = 8, kBurst = 180;              // samples per symbol, symbols per burst with its ISCH
constexpr int64_t kRing = 16384;
constexpr int kSeq = 4320;
constexpr int64_t kSuper = 12 * kBurst * kSps;     // 360 ms
constexpr float kPi = 3.14159265f;
constexpr int kVoiceAt[4] = {2, 76, 172, 246};     // the voice frames in a burst (bits)
constexpr int kKindAt[4] = {0, 74, 244, 318};      // the bit pairs that tell its kind
constexpr size_t kWords = 40, kWait = 8;
constexpr uint64_t kSeedBits = (1ULL << 44) - 1;

struct Gf {
    uint8_t exp[126], log[64];
    Gf() {
        int v = 1;
        for (int i = 0; i < 63; i++) {
            exp[i] = exp[i + 63] = (uint8_t)v;
            log[v] = (uint8_t)i;
            v <<= 1;
            if (v & 64) v ^= 0x43;  // x^6 + x + 1
        }
        log[0] = 0;
    }
    int mul(int a, int b) const { return a && b ? exp[log[a] + log[b]] : 0; }
    int inv(int a) const { return exp[(63 - log[a]) % 63]; }
};
const Gf& gf() { static const Gf g; return g; }

uint32_t golaySyndrome(uint32_t w) { return (YsfDecoder::golay(w >> 12) ^ w) & 0xFFF; }
int seqAt(int slot, int bit) { return slot * 2 * kBurst + 20 + bit; }  // a burst's bit in the sequence

// bit of a voice frame -> its place in the first Golay word (23: first), -1: not of it
int firstWord(int i) {
    const int r = i & 1 ? DmrDecoder::rY[i / 2] : DmrDecoder::rW[i / 2];
    return r ? -1 : i & 1 ? DmrDecoder::rZ[i / 2] : DmrDecoder::rX[i / 2];
}

// what a MAC PDU of a SACCH or FACCH takes of its burst: symbol k of the RS word, its six bits
struct MacLayout {
    int from, n;               // first place in the RS(63,35) word, symbols sent
    uint16_t bit[312];
    MacLayout(bool fast) {
        from = fast ? 9 : 5;
        n = fast ? 45 : 52;
        int k = 0;
        for (int b = 2; b < 318; b++) {
            if (b == 74 || b == 75 || b == 244 || b == 245) continue;
            if (fast && b >= 138 && b < 180) continue;  // the FACCH has a sync word here
            bit[k++] = (uint16_t)b;
        }
    }
};
const MacLayout& layout(bool fast) { static const MacLayout s(false), f(true); return fast ? f : s; }
}  // namespace

// which seed bits each of the 12 checks of a voice frame's first word sums up
struct P25Phase2Decoder::Checks {
    uint64_t m[12] = {};
    uint32_t of(uint64_t seed) const {
        uint32_t s = 0;
        for (int k = 0; k < 12; k++) s |= (uint32_t)(__builtin_popcountll(m[k] & seed) & 1) << k;
        return s;
    }
};
const P25Phase2Decoder::Checks& P25Phase2Decoder::checks(int slot, int frame) {
    static const std::vector<Checks> all = [] {
        std::vector<Checks> v(48);
        for (int slot = 0; slot < 12; slot++)
            for (int f = 0; f < 4; f++)
                for (int i = 0; i < 72; i++) {
                    const int c = firstWord(i);
                    if (c < 0) continue;
                    const uint32_t s = golaySyndrome(1u << c);
                    for (int k = 0; k < 12; k++) if (s >> k & 1) v[(size_t)(slot * 4 + f)].m[k] ^= seedMask(seqAt(slot, kVoiceAt[f] + i));
                }
        return v;
    }();
    return all[(size_t)(slot * 4 + frame)];
}

uint64_t P25Phase2Decoder::isch(int v) {
    static const uint64_t row[7] = {0x343D8597, 0x58CBAA4E, 0x9DA3A171, 0x9048D9B72, 0x20807F7FF, 0xC00DED18E, 0x100F4B1758};
    uint64_t c = 0x184229D461ULL;
    for (int i = 0; i < 7; i++) if (v >> i & 1) c ^= row[i];
    return c;
}

uint64_t P25Phase2Decoder::seedMask(int bit) {
    static const std::vector<uint64_t> m = [] {
        std::vector<uint64_t> v(kSeq);
        for (int i = 0; i < kSeq; i++)
            v[(size_t)i] = i < 44 ? 1ULL << (43 - i)
                                  : v[(size_t)i - 44] ^ v[(size_t)i - 34] ^ v[(size_t)i - 20] ^ v[(size_t)i - 15] ^ v[(size_t)i - 9] ^ v[(size_t)i - 4];
        return v;
    }();
    return m[(size_t)bit];
}

uint8_t P25Phase2Decoder::kindCode(int k) {
    static const uint8_t c[16] = {0x00, 0x17, 0x2E, 0x39, 0x4B, 0x5C, 0x65, 0x72, 0x8D, 0x9A, 0xA3, 0xB4, 0xC6, 0xD1, 0xE8, 0xFF};
    return c[k & 15];
}

uint32_t P25Phase2Decoder::crc12(const uint8_t* b, int n) {
    uint32_t r = 0;  // x^12 + x^11 + x^7 + x^4 + x^2 + x + 1, sent inverted
    for (int i = 0; i < n; i++) {
        r = r << 1 ^ (uint32_t)(b[i] & 1) << 12;
        if (r & 0x1000) r ^= 0x1897;
    }
    return r ^ 0xFFF;
}

int P25Phase2Decoder::rsDecode(uint8_t c[63], const bool erased[63], int from) {
    constexpr int R = 28;
    const Gf& g = gf();
    int s[R + 1] = {};
    bool any = false;
    for (int i = 1; i <= R; i++) {
        for (int k = 0; k < 63; k++) s[i] = g.mul(s[i], g.exp[i]) ^ c[k];
        any = any || s[i];
    }
    if (!any) return 0;
    int loc[R + 2] = {1}, old[R + 2], er = 0;
    for (int k = 0; k < 63; k++) {
        if (!erased[k]) continue;
        if (++er > R) return -1;
        for (int j = er; j > 0; j--) loc[j] ^= g.mul(loc[j - 1], g.exp[62 - k]);
    }
    // Berlekamp-Massey from the erasure locator on
    memcpy(old, loc, sizeof old);
    int len = er;
    for (int r = er + 1; r <= R; r++) {
        int d = s[r];
        for (int k = 1; k <= std::min(len, r - 1); k++) d ^= g.mul(loc[k], s[r - k]);
        for (int k = R + 1; k > 0; k--) old[k] = old[k - 1];
        old[0] = 0;
        if (!d) continue;
        int t[R + 2];
        for (int k = 0; k < R + 2; k++) t[k] = loc[k] ^ g.mul(d, old[k]);
        if (2 * len <= r + er - 1) {
            len = r + er - len;
            const int q = g.inv(d);
            for (int k = 0; k < R + 2; k++) old[k] = g.mul(q, loc[k]);
        }
        memcpy(loc, t, sizeof loc);
    }
    if (2 * (len - er) + er > R) return -1;
    int omega[R] = {};
    for (int i = 0; i < R; i++)
        for (int k = 0; k <= std::min(i, len); k++) omega[i] ^= g.mul(loc[k], s[i + 1 - k]);
    uint8_t fixed[63];
    memcpy(fixed, c, 63);
    int found = 0;
    for (int k = 0; k < 63; k++) {
        const int xi = g.exp[(63 - (62 - k)) % 63];  // inverse of the locator of place k
        int v = 0, dv = 0, o = 0, p = 1;
        for (int i = 0; i <= len; i++) {
            v ^= g.mul(loc[i], p);
            if (i + 1 <= len && !(i & 1)) dv ^= g.mul(loc[i + 1], p);
            if (i < R) o ^= g.mul(omega[i], p);
            p = g.mul(p, xi);
        }
        if (v) continue;
        if (!dv || k < from) return -1;
        fixed[k] ^= (uint8_t)g.mul(o, g.inv(dv));
        found++;
    }
    if (found != len) return -1;
    memcpy(c, fixed, 63);
    return len - er;
}

void P25Phase2Decoder::reset() {
    u_.assign((size_t)kRing, cf(1, 0));
    c_.assign((size_t)kRing, cf(0, 0));
    memset(raw_, 0, sizeof raw_);
    head_ = 0;
    words_.clear();
    goodAt_ = 0;
    tries_ = 0;
    for (Talk& t : talk_) t = Talk();
    unlock();
    syncDc_.store(0, std::memory_order_relaxed);
    std::lock_guard<std::mutex> l(mtx_);
    out_.clear();
}

void P25Phase2Decoder::unlock() {
    locked_ = confirmed_ = false;
    base_ = count_ = -1;
    bad_ = wrong_ = unplaced_ = 0;
    held_.clear();
    wait_.clear();
    words_.clear();
    for (Talk& t : talk_) std::fill(std::begin(t.have), std::end(t.have), false);
    publish();
}

P25Phase2Decoder::cf P25Phase2Decoder::at(double pos) const {
    const int64_t i = (int64_t)std::floor(pos);
    const float r = (float)(pos - (double)i);
    return u_[(size_t)(i & (kRing - 1))] * (1 - r) + u_[(size_t)((i + 1) & (kRing - 1))] * r;
}

// 20 known symbols from pos: near 20 when they are there; its phase is the carrier offset
P25Phase2Decoder::cf P25Phase2Decoder::correlate(double pos, uint64_t w) const {
    static const float a = std::sqrt(0.5f);
    static const cf back[4] = {cf(a, -a), cf(-a, -a), cf(a, a), cf(-a, a)};  // 00, 01, 10, 11
    cf s = 0;
    cf same = 0;  // a steady tone or no signal at all: every step alike
    for (int k = 0; k < 20; k++) {
        const cf v = at(pos + k * kSps);
        s += v * back[w >> (38 - 2 * k) & 3];
        same += v;
    }
    return std::abs(same) > std::abs(s) ? cf(0, 0) : s;
}

void P25Phase2Decoder::feed(const float* x, size_t n) {
    if (u_.empty()) reset();
    for (size_t i = 0; i < n; i++) {
        raw_[head_ & 7] = std::isfinite(x[i]) ? x[i] : 0.f;
        float y = 0;
        for (float v : raw_) y += v;
        y *= 2 * kPi * 10000.f / 48000.f;
        u_[(size_t)(head_ & (kRing - 1))] = cf(std::cos(y), std::sin(y));
        const int64_t now = head_++;
        if (!locked_) {
            search(now);
        } else if ((double)now >= pos_ + (kBurst - 1) * kSps + 3) {
            burst();
        }
        for (Talk& t : talk_)
            if (t.in && now - t.last > 2 * kSuper) endCall(t);  // no end was heard
    }
}

// Two sync words one burst apart, turned by the same carrier offset
void P25Phase2Decoder::search(int64_t now) {
    static const float a = std::sqrt(0.5f);
    cf p = 0, m = 0;
    for (int k = 0; k < 20; k++) {
        const cf v = u_[(size_t)((now - (19 - k) * kSps) & (kRing - 1))];
        if (kSync >> (39 - 2 * k) & 1) m += v; else p += v;
    }
    const cf c = p * cf(-a, -a) + m * cf(-a, a);
    c_[(size_t)(now & (kRing - 1))] = std::abs(p + m) > std::abs(c) ? cf(0, 0) : c;
    // the pair whose second word ended two samples ago: is it the best around?
    if (now < 400) return;
    auto pair = [&](int64_t e) {
        const cf c2 = c_[(size_t)(e & (kRing - 1))];
        float best = 0;
        for (int64_t d = -1; d <= 1; d++) {
            const cf c1 = c_[(size_t)((e - kBurst * kSps + d) & (kRing - 1))];
            best = std::max(best, std::abs(c1 + c2) * (std::min(std::abs(c1), std::abs(c2)) > 11 ? 1.f : 0.f));
        }
        return best;
    };
    const int64_t e = now - 2;
    const float q = pair(e);
    if (q < 27) return;
    if (pair(e - 1) > q || pair(e + 1) >= q || pair(e + 2) > q || pair(e - 2) > q) return;
    if (e < (kBurst + 20) * kSps) return;
    unlock();
    locked_ = true;
    pos_ = (double)(e - (kBurst + 19) * kSps);
    rel_ = 0;
    if (e >= (3 * kBurst + 20) * kSps) { pos_ -= 2 * kBurst * kSps; rel_ = 2; }  // the two bursts before it are still in the ring
    const cf both = c_[(size_t)(e & (kRing - 1))] + c_[(size_t)((e - kBurst * kSps) & (kRing - 1))];
    turn_ = both / std::abs(both);
}

// The burst that began at pos_ is received, with the ISCH before it.
void P25Phase2Decoder::burst() {
    const bool s = (rel_ & 3) < 2;  // counted from one behind a sync word
    static const uint64_t sync = kSync;
    const uint64_t* word = nullptr;
    static const std::vector<uint64_t> all = [] { std::vector<uint64_t> v; for (int i = 0; i < 128; i++) v.push_back(isch(i)); return v; }();
    int v = -1;
    if (s) {
        word = &sync;
    } else {
        uint64_t hard = 0;
        for (int k = 0; k < 20; k++) {
            const cf z = at(pos_ + k * kSps) * std::conj(turn_);
            hard = hard << 2 | (uint64_t)(z.imag() < 0) << 1 | (uint64_t)(z.real() < 0);
        }
        int best = 7;
        for (int i = 0; i < 128; i++) {
            const int d = __builtin_popcountll(hard ^ all[(size_t)i]);
            if (d < best) { best = d; v = i; }
        }
        if (v >= 0) word = &all[(size_t)v];
    }
    float q = 0;
    if (word) {
        float m[3];
        cf mid = 0;
        for (int k = 0; k < 3; k++) {
            const cf c = correlate(pos_ + (k - 1) * 1.0, *word);
            m[k] = std::abs(c);
            if (k == 1) mid = c;
        }
        q = m[1];
        if (q > 11) {
            const float den = m[0] - 2 * m[1] + m[2];
            const float d = m[2] > m[1] && m[2] > m[0] ? 1.f : m[0] > m[1] ? -1.f : std::fabs(den) > 1e-6f ? std::clamp(0.5f * (m[0] - m[2]) / den, -1.f, 1.f) : 0.f;
            pos_ += 0.25 * d;
            turn_ += (mid / q - turn_) * 0.3f;
            turn_ /= std::abs(turn_);
        }
    }
    bad_ = q > 9 ? 0 : bad_ + 1;
    if (v >= 0) {
        const int slot = (v >> 3 & 3) * 4 + (v >> 5 & 3), b = ((slot - rel_) % 12 + 12) % 12;
        if ((v >> 5 & 3) == (rel_ & 1) && slot < 10) {
            if (base_ == b) wrong_ = 0;
            else if (base_ < 0) { base_ = b; unplaced_ = 0; }
            else wrong_++;
            if (base_ == b) {
                count_ = v & 3;
                syncs_++;
                syncDc_.store(std::arg(turn_) / (2 * kPi) * 6000.f / 10000.f, std::memory_order_relaxed);
            }
        } else {
            wrong_++;
        }
    } else if (!s && base_ < 0) {
        unplaced_++;
    }
    if (bad_ >= 9 || wrong_ >= 3 || unplaced_ >= 6) { unlock(); return; }

    Burst b;
    b.end = head_;
    b.rel = rel_;
    b.count = count_;
    for (int k = 0; k < 160; k++) {
        const cf z = at(pos_ + (20 + k) * kSps) * std::conj(turn_);
        b.soft[2 * k] = -z.imag();
        b.soft[2 * k + 1] = -z.real();
    }
    float best = -1e9f;
    for (int kind : {Voice4, SacchS, Voice2, FacchS, Datch, SacchU, Lcch, FacchU}) {
        float c = 0;
        for (int i = 0; i < 8; i++) {
            const float x = b.soft[kKindAt[i / 2] + (i & 1)];
            c += kindCode(kind) >> (7 - i) & 1 ? x : -x;
        }
        if (c > best) { best = c; b.kind = kind; }
    }
    pos_ += kBurst * kSps;
    rel_ = (rel_ + 1) % 12;
    held_.push_back(b);
    if (base_ < 0) return;
    std::vector<Burst> now;
    now.swap(held_);
    for (Burst& one : now) place(one);
    publish();
}

void P25Phase2Decoder::place(Burst& b) {
    b.slot = (b.rel + base_) % 12;
    if (b.kind == SacchU || b.kind == FacchU) read(b);
    else if (b.kind == Voice4 || b.kind == Voice2 || b.kind == SacchS || b.kind == FacchS) scrambled(b);
}

void P25Phase2Decoder::unscramble(const Burst& b, uint8_t* bits) const {
    for (int i = 0; i < 320; i++) bits[i] = (uint8_t)((b.soft[i] > 0) ^ seq_[(size_t)seqAt(b.slot, i)]);
}

// A scrambled burst: decoded at once when the values are known, else they are looked for first
void P25Phase2Decoder::scrambled(const Burst& b) {
    const bool speech = b.kind == Voice4 || b.kind == Voice2;
    size_t fresh = 0;
    if (speech) {
        fresh = b.kind == Voice4 ? 4 : 2;
        for (size_t v = 0; v < fresh; v++) {
            Word w{&checks(b.slot, (int)v), 0, 1e9f};
            uint32_t bits = 0;
            for (int i = 0; i < 72; i++) {
                const int c = firstWord(i);
                if (c < 0) continue;
                const float s = b.soft[kVoiceAt[v] + i];
                bits |= (uint32_t)(s > 0) << c;
                w.weak = std::min(w.weak, std::fabs(s));
            }
            w.sum = golaySyndrome(bits);
            words_.push_back(w);
        }
        if (words_.size() > kWords) words_.erase(words_.begin(), words_.end() - (long)kWords);
    }
    wait_.push_back(b);
    if (wait_.size() > kWait) wait_.pop_front();
    // how the values in use do: words without an error among the last ones
    auto clean = [&](size_t last) {
        int c = 0;
        for (size_t i = words_.size() - std::min(last, words_.size()); i < words_.size(); i++) c += words_[i].checks->of(seed_) == words_[i].sum;
        return c;
    };
    if (speech) {
        if (haveSeed_ && !confirmed_ && clean(kWords) >= 3) confirm();
        if (haveSeed_ && confirmed_ && clean(fresh) > 0) goodAt_ = head_;
        if (!confirmed_ || (words_.size() >= 16 && clean(16) == 0)) solveWords(fresh);
    } else {
        const bool fast = b.kind == FacchS;
        uint8_t bits[320], o[21];
        bool ok = false;
        if (haveSeed_) {
            unscramble(b, bits);
            ok = pdu(bits, fast, o);
        }
        if (ok) confirm(); else solveMac(b, fast);
    }
    if (!confirmed_) return;
    std::deque<Burst> w;
    w.swap(wait_);
    for (const Burst& one : w) read(one);
}

void P25Phase2Decoder::confirm() {
    confirmed_ = true;
    goodAt_ = head_;
}

void P25Phase2Decoder::setSeed(uint64_t s) {
    seed_ = s & kSeedBits;
    haveSeed_ = true;
    seq_.resize(kSeq);
    for (int i = 0; i < kSeq; i++) seq_[(size_t)i] = (uint8_t)(__builtin_popcountll(seedMask(i) & seed_) & 1);
}

// Four Golay words without an error give the 44 bits, the others decide whether it is so.
bool P25Phase2Decoder::solveWords(size_t fresh) {
    const size_t n = words_.size();
    if (n < 8) return false;
    struct One { const Checks* e; uint32_t s; float weak; bool fresh; };
    std::vector<One> w;
    for (size_t i = 0; i < n; i++) w.push_back({words_[i].checks, words_[i].sum, words_[i].weak, i + fresh >= n});
    std::sort(w.begin(), w.end(), [](const One& a, const One& b) { return a.weak > b.weak; });
    const size_t top = std::min<size_t>(n, 14);
    // rows with their leading bit; the right side in bit 63
    auto add = [](uint64_t* piv, uint64_t row) {
        while (row & kSeedBits) {
            const int b = 63 - __builtin_clzll(row & kSeedBits);
            if (!piv[b]) { piv[b] = row; return 1; }
            row ^= piv[b];
        }
        return row >> 63 ? -1 : 0;
    };
    auto put = [&](uint64_t* piv, int& rank, const One& o) {
        for (int k = 0; k < 12; k++) {
            const int r = add(piv, o.e->m[k] | (uint64_t)(o.s >> k & 1) << 63);
            if (r < 0) return false;
            rank += r;
        }
        return true;
    };
    uint64_t p1[44], p2[44], p3[44];
    for (size_t d = 3; d < top; d++)
        for (size_t c = 2; c < d; c++) {
            memset(p1, 0, sizeof p1);
            int r1 = 0;
            if (!put(p1, r1, w[d]) || !put(p1, r1, w[c])) continue;
            for (size_t b = 1; b < c; b++) {
                memcpy(p2, p1, sizeof p2);
                int r2 = r1;
                if (!put(p2, r2, w[b])) continue;
                for (size_t a = 0; a < b; a++) {
                    if (!(w[a].fresh || w[b].fresh || w[c].fresh || w[d].fresh)) continue;  // tried before
                    memcpy(p3, p2, sizeof p3);
                    int r3 = r2;
                    tries_++;
                    if (!put(p3, r3, w[a]) || r3 < 44) continue;
                    uint64_t seed = 0;
                    for (int i = 0; i < 44; i++) {
                        const uint64_t v = (uint64_t)(p3[i] >> 63) ^ (uint64_t)(__builtin_popcountll(p3[i] & seed & ((1ULL << i) - 1)) & 1);
                        seed |= v << i;
                    }
                    int zero = 0;
                    for (size_t i = 0; i < n; i++) {
                        if (i == a || i == b || i == c || i == d) continue;
                        zero += w[i].e->of(seed) == w[i].s;
                    }
                    if (zero < 4) continue;
                    setSeed(seed);
                    confirm();
                    return true;
                }
            }
        }
    return false;
}

// One MAC PDU: the 28 syndromes of its RS word are linear in the 44 bits and the symbols left out.
bool P25Phase2Decoder::solveMac(const Burst& b, bool fast) {
    const MacLayout& l = layout(fast);
    const Gf& g = gf();
    std::vector<std::pair<float, int>> weak;
    for (int k = 0; k < l.n; k++) {
        float w = 1e9f;
        for (int i = 0; i < 6; i++) w = std::min(w, std::fabs(b.soft[l.bit[6 * k + i]]));
        weak.push_back({w, k});
    }
    std::sort(weak.begin(), weak.end());
    const int punctured = 63 - l.from - l.n;
    for (int drop : {0, fast ? 7 : 10}) {
        tries_++;
        bool out[63] = {};
        int unknown[63], left = 0;
        for (int k = l.from + l.n; k < 63; k++) out[k] = true;
        for (int i = 0; i < drop; i++) out[l.from + weak[(size_t)i].second] = true;
        for (int k = 0; k < 63; k++) unknown[k] = out[k] ? left++ : -1;
        struct Row { uint64_t w[3]; };        // bits 0-43 the seed, from 44 the symbols left out, bit 191 the right side
        std::vector<Row> rows(168, Row{{0, 0, 0}});
        for (int k = l.from; k < 63; k++)
            for (int i = 0; i < 6; i++) {
                uint64_t m = 0;
                int v = 0, x = -1;
                if (out[k]) {
                    x = 44 + 6 * unknown[k] + i;
                } else {
                    const int bit = l.bit[6 * (k - l.from) + i];
                    m = seedMask(seqAt(b.slot, bit));
                    v = b.soft[bit] > 0;
                }
                for (int s = 1; s <= 28; s++) {
                    const int e = g.mul(32 >> i, g.exp[s * (62 - k) % 63]);
                    for (int c = 0; c < 6; c++) {
                        if (!(e >> c & 1)) continue;
                        Row& r = rows[(size_t)(6 * (s - 1) + c)];
                        r.w[0] ^= m;
                        if (x >= 0) r.w[x >> 6] ^= 1ULL << (x & 63);
                        r.w[2] ^= (uint64_t)v << 63;
                    }
                }
            }
        // the symbols left out first, so the rows that remain are about the seed alone
        const int cols = 44 + 6 * (punctured + drop);
        size_t done = 0;
        for (int c = cols - 1; c >= 44; c--) {
            size_t p = done;
            while (p < rows.size() && !(rows[p].w[c >> 6] >> (c & 63) & 1)) p++;
            if (p == rows.size()) continue;
            std::swap(rows[done], rows[p]);
            for (size_t r = done + 1; r < rows.size(); r++)
                if (rows[r].w[c >> 6] >> (c & 63) & 1)
                    for (int q = 0; q < 3; q++) rows[r].w[q] ^= rows[done].w[q];
            done++;
        }
        uint64_t piv[44] = {};
        int rank = 0;
        bool ok = true;
        for (size_t r = done; ok && r < rows.size(); r++) {
            uint64_t row = (rows[r].w[0] & kSeedBits) | (rows[r].w[2] & 1ULL << 63);
            while (row & kSeedBits) {
                const int h = 63 - __builtin_clzll(row & kSeedBits);
                if (!piv[h]) { piv[h] = row; rank++; row = 0; break; }
                row ^= piv[h];
            }
            ok = row == 0;
        }
        if (!ok || rank < 44) continue;
        uint64_t seed = 0;
        for (int i = 0; i < 44; i++)
            seed |= ((piv[i] >> 63) ^ (uint64_t)(__builtin_popcountll(piv[i] & seed & ((1ULL << i) - 1)) & 1)) << i;
        const uint64_t was = seed_;
        const bool had = haveSeed_;
        setSeed(seed);
        uint8_t bits[320], o[21];
        unscramble(b, bits);
        if (pdu(bits, fast, o)) { confirm(); return true; }
        haveSeed_ = had;
        if (had) setSeed(was);
    }
    return false;
}

void P25Phase2Decoder::read(const Burst& b) {
    uint8_t bits[320];
    if (b.kind == SacchU || b.kind == FacchU) {
        for (int i = 0; i < 320; i++) bits[i] = b.soft[i] > 0;
        mac(b, bits, b.kind == FacchU);
        return;
    }
    unscramble(b, bits);
    if (b.kind == SacchS || b.kind == FacchS) mac(b, bits, b.kind == FacchS);
    else voice(b, bits);
}

static int channelOf(int slot) { return slot < 10 ? slot & 1 : 11 - slot; }

void P25Phase2Decoder::voice(const Burst& b, const uint8_t* bits) {
    Talk& t = talk_[channelOf(b.slot)];
    const bool four = b.kind == Voice4;
    char fr[4][4][24];
    bool plausible = false;
    for (int v = 0; v < (four ? 4 : 2); v++) {
        memset(fr[v], 0, sizeof fr[v]);
        uint32_t w = 0;
        for (int i = 0; i < 36; i++) {
            const uint8_t* p = bits + kVoiceAt[v] + 2 * i;
            fr[v][DmrDecoder::rW[i]][DmrDecoder::rX[i]] = (char)p[0];
            fr[v][DmrDecoder::rY[i]][DmrDecoder::rZ[i]] = (char)p[1];
        }
        for (int i = 0; i < 24; i++) w |= (uint32_t)fr[v][0][i] << i;
        uint32_t d = 0;
        plausible = plausible || (YsfDecoder::golayDecode(w, &d) && __builtin_popcount(YsfDecoder::golay(d) ^ w) <= 1);
    }
    if (four) {
        // the encryption sync's four parts, the last one in place 3
        memmove(t.essB[0], t.essB[1], 12);
        memmove(&t.have[0], &t.have[1], 3 * sizeof(bool));
        for (int k = 0; k < 4; k++) {
            t.essB[3][k] = 0;
            for (int i = 0; i < 6; i++) t.essB[3][k] = (uint8_t)(t.essB[3][k] << 1 | bits[148 + 6 * k + i]);
        }
        t.have[3] = plausible;
    }
    if (!plausible) return;  // noise where a burst was expected
    t.last = b.end;
    if (!t.in) start(t);
    if (!four) ess(t, bits);
    if (!sink_ || t.call.encrypted || t.call.algorithm < 0) return;
    for (int v = 0; v < (four ? 4 : 2); v++) {
        sink_(talk_ == &t ? 1 : 2, fr[v], !t.spoke);
        t.spoke = true;
    }
}

void P25Phase2Decoder::ess(Talk& t, const uint8_t* bits) {
    uint8_t c[63] = {};
    bool er[63] = {};
    int lost = 0;
    for (int k = 0; k < 16; k++) {
        c[19 + k] = t.essB[k / 4][k % 4];
        if (!t.have[k / 4]) { er[19 + k] = true; c[19 + k] = 0; lost++; }
    }
    for (int k = 0, p = 148; k < 28; k++)
        for (int i = 0; i < 6; i++, p++) {
            if (p == 244) p += 2;  // the kind's bits
            c[35 + k] = (uint8_t)(c[35 + k] << 1 | bits[p]);
        }
    std::fill(std::begin(t.have), std::end(t.have), false);
    const int e = rsDecode(c, er, 19);
    if (e < 0 || e > (lost ? (28 - lost) / 2 - 1 : 13)) return;
    t.call.algorithm = c[19] << 2 | c[20] >> 4;
    t.call.key = (c[20] & 15) << 12 | c[21] << 6 | c[22];
    t.call.encrypted = t.call.algorithm != 0x80;
    emit(t, Event::Update);
}

// The octets of a SACCH's (21) or FACCH's (18) MAC PDU; false: Reed-Solomon or CRC wrong
bool P25Phase2Decoder::pdu(const uint8_t* bits, bool fast, uint8_t* o) {
    const MacLayout& l = layout(fast);
    uint8_t c[63] = {}, info[180];
    bool er[63] = {};
    for (int k = 0; k < l.n; k++)
        for (int i = 0; i < 6; i++) c[l.from + k] = (uint8_t)(c[l.from + k] << 1 | bits[l.bit[6 * k + i]]);
    for (int k = l.from + l.n; k < 63; k++) er[k] = true;
    if (rsDecode(c, er, l.from) < 0) return false;
    const int size = fast ? 156 : 180;
    for (int i = 0; i < size; i++) info[i] = (uint8_t)(c[l.from + i / 6] >> (5 - i % 6) & 1);
    uint32_t crc = 0;
    for (int i = size - 12; i < size; i++) crc = crc << 1 | info[i];
    if (crc != crc12(info, size - 12)) return false;
    for (int i = 0; i < (size - 12) / 8; i++) {
        o[i] = 0;
        for (int k = 0; k < 8; k++) o[i] = (uint8_t)(o[i] << 1 | info[8 * i + k]);
    }
    return true;
}

void P25Phase2Decoder::mac(const Burst& b, const uint8_t* bits, bool fast) {
    uint8_t o[21];
    if (!pdu(bits, fast, o)) return;
    const int len = fast ? 18 : 21;
    if (o[0] & 1) return;  // protected: the messages are encrypted
    Talk& t = talk_[channelOf(b.slot)];
    const uint32_t src = (uint32_t)(o[13] << 16 | o[14] << 8 | o[15]), dst = (uint32_t)(o[16] << 8 | o[17]);
    switch (o[0] >> 5) {
        case 1:  // push to talk, sent several times
            if (t.in && ((src && t.call.src && src != t.call.src) || (dst && t.call.dst && dst != t.call.dst))) endCall(t);
            t.last = b.end;
            if (!t.in) start(t);
            if (src) t.call.src = src;
            if (dst) { t.call.dst = dst; t.call.group = true; }
            t.call.algorithm = o[10];
            t.call.key = o[11] << 8 | o[12];
            t.call.encrypted = o[10] != 0x80;
            emit(t, Event::Update);
            break;
        case 2:  // its end
            if (t.in) {
                if (src && src != 0xFFFFFF && !t.call.src) t.call.src = src;
                if (dst && !t.call.dst && t.call.group) t.call.dst = dst;
            }
            endCall(t);
            break;
        case 3: case 6:  // idle, hang time
            endCall(t);
            message(t, o + 1, len - 1, false);
            break;
        case 0:
            message(t, o + 1, len - 1, false);
            break;
        case 4:
            message(t, o + 1, len - 1, fast || b.count != 3);
            break;
        default: break;
    }
}

void P25Phase2Decoder::user(Talk& t, int service, bool group, uint32_t dst, uint32_t src) {
    if (!t.in) return;
    if (dst) { t.call.dst = dst; t.call.group = group; }
    if (src) t.call.src = src;
    t.call.emergency = service & 0x80;
    if (service & 0x40 && t.call.algorithm < 0) t.call.encrypted = true;  // later the algorithm tells
    emit(t, Event::Update);
}

// The messages of a PDU in turn, as far as their lengths are known
void P25Phase2Decoder::message(Talk& t, const uint8_t* m, int n, bool talker) {
    auto be = [&](int p, int k) { uint32_t v = 0; while (k--) v = v << 8 | m[p++]; return v; };
    // lengths of the messages a traffic channel sends beside the ones below (0: not known, the rest is skipped)
    static const uint8_t kAbbreviated[64] = {
        9, 7, 9, 0, 9, 8, 9, 0, 10, 10, 9, 0, 10, 0, 0, 0, 0, 0, 0, 0, 9, 7, 0, 0, 10, 0, 7, 0, 10, 8, 14, 7,
        9, 9, 0, 0, 9, 0, 0, 9, 10, 0, 7, 10, 10, 7, 0, 9, 9, 0, 9, 9, 9, 9, 10, 13, 9, 9, 9, 11, 9, 9, 0, 0};
    while (n > 0) {
        const int op = m[0];
        int len = 0;
        if (op == 0) return;
        if (op >= 0x40 && op < 0x80) len = kAbbreviated[op - 0x40];
        else switch (op) {
            case 0x01: case 0x90: case 0x03: len = 7; break;
            case 0x02: len = 8; break;
            case 0x05: len = 16; break;
            case 0x08: len = n > 1 ? m[1] & 63 : 0; break;
            case 0x11: len = n > 1 ? ((m[1] & 3) + 1) * 2 + 2 : 0; break;
            case 0x12: len = n > 1 ? ((m[1] & 3) + 1) * 3 + 2 : 0; break;
            case 0x21: len = 14; break;
            case 0x22: case 0x25: len = 15; break;
            case 0x30: len = 5; break;
            case 0x31: len = 7; break;
            case 0xC0: case 0xFA: case 0xFC: len = 11; break;
            case 0xC3: case 0xE9: len = 8; break;
            case 0xD6: len = 9; break;
            case 0xF3: len = 14; break;
            case 0xFB: len = 13; break;
            default:
                if (op >= 0x80 && op < 0xC0 && n > 2) len = op == 0x80 && m[1] == 0x90 ? 8 : op == 0x83 && m[1] == 0x90 ? 7 : m[2] & 63;
        }
        if (len == 0 || len > n) return;
        if (op == 0x7B || op == 0xFB) {
            const uint64_t wacn = be(2, 3) >> 4, sys = be(4, 2) & 0xFFF, nac = be(op == 0x7B ? 9 : 11, 2) & 0xFFF;
            const uint64_t s = wacn << 24 | sys << 12 | nac;
            if (!haveSeed_ || (!confirmed_ && s != seed_)) setSeed(s);  // tried on the next bursts
        }
        if (talker) {
            if (op == 0x01 || op == 0x21 || op == 0x90) user(t, m[1], true, be(2, 2), be(4, 3));
            else if (op == 0x02 || op == 0x22) user(t, m[1], false, be(2, 3), be(5, 3));
            else if (op == 0x80 && m[1] == 0x90) user(t, m[2], true, be(3, 2), be(5, 3));
            else if (op == 0xA0 && m[1] == 0x90 && len >= 9) user(t, m[3], true, be(4, 2), be(6, 3));
        }
        m += len;
        n -= len;
    }
}

void P25Phase2Decoder::start(Talk& t) {
    t.in = true;
    t.spoke = false;
    t.call = Event();
    t.call.slot = &t == talk_ ? 1 : 2;
    t.call.nac = (int)(seed_ & 0xFFF);
    t.call.kind = Event::Start;
    emit(t, Event::Start);
}

void P25Phase2Decoder::emit(Talk& t, Event::Kind k) {
    const Event &a = t.call, &b = t.told;
    if (k == Event::Update && a.group == b.group && a.dst == b.dst && a.src == b.src && a.emergency == b.emergency && a.encrypted == b.encrypted &&
        a.algorithm == b.algorithm && a.key == b.key) return;
    t.call.kind = k;
    t.told = t.call;
    std::lock_guard<std::mutex> l(mtx_);
    if (out_.size() >= 256) out_.erase(out_.begin());
    out_.push_back(t.call);
}

void P25Phase2Decoder::endCall(Talk& t) {
    if (!t.in) return;
    t.in = false;
    emit(t, Event::End);
}

void P25Phase2Decoder::publish() {
    Status s;
    if (locked_ && base_ >= 0) {
        const bool good = confirmed_ && head_ - goodAt_ < 4 * kSuper;
        s.state = good ? Status::Read : Status::Unread;
        if (good) { s.wacn = (int)(seed_ >> 24); s.sysid = (int)(seed_ >> 12 & 0xFFF); s.nac = (int)(seed_ & 0xFFF); }
    }
    std::lock_guard<std::mutex> l(mtx_);
    st_ = s;
}

P25Phase2Decoder::Status P25Phase2Decoder::status() const {
    std::lock_guard<std::mutex> l(mtx_);
    return st_;
}

void P25Phase2Decoder::retuned(int64_t hz) {
    if (std::llabs(hz - tunedHz_) < P25VoiceDecoder::kChannelHz / 2) return;
    tunedHz_ = hz;
    for (Talk& t : talk_) endCall(t);
    unlock();
    if (!c_.empty()) std::fill(c_.begin(), c_.end(), cf(0, 0));
}

std::vector<P25Phase2Decoder::Event> P25Phase2Decoder::poll() {
    std::lock_guard<std::mutex> l(mtx_);
    std::vector<Event> r;
    r.swap(out_);
    return r;
}
