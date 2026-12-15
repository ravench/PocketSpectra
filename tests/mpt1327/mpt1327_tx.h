// SPDX-License-Identifier: GPL-2.0-or-later
// MPT1327 test transmitter, written independently of the decoder (app/src/main/cpp/mpt1327.cpp)
// after MPT 1327 (1997 issue): codewords with the check bits of 3.2.3 by polynomial long division
// on a bit list, system codewords with the completion sequence found by trying all 65536 values and
// by the algorithm of Appendix 3, the forward control channel of 3.3.3 (start-up sequence, slots of
// CCSC and address codeword, data codewords displacing both, fillers), single messages with SYNT,
// and 1200 bit/s FFSK audio (MPT 1317: 1200 Hz binary one, 1800 Hz binary zero).
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <map>
#include <random>
#include <vector>

namespace mpttx {

using Bits = std::vector<uint8_t>;

constexpr uint16_t kSync = 0xC4D7, kSynt = 0x3B28;

inline void put(Bits& b, uint64_t v, int n) { for (int i = n - 1; i >= 0; i--) b.push_back((uint8_t)((v >> i) & 1)); }

// 48 information bits (bit 1 first) -> 16 check bits: remainder of M(x) * X^15 by
// X^15+X^14+X^13+X^11+X^4+X^2+1 written out as long division, bit 63 inverted, even parity
inline Bits checkBits(const Bits& info) {
    static const uint8_t g[16] = {1, 1, 1, 0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 1};  // X^15 ... X^0
    Bits r(info);
    r.resize(63, 0);
    for (int i = 0; i < 48; i++)
        if (r[(size_t)i])
            for (int j = 0; j < 16; j++) r[(size_t)(i + j)] ^= g[j];
    Bits c(r.begin() + 48, r.begin() + 63);
    c[14] ^= 1;
    int ones = 0;
    for (auto v : info) ones += v;
    for (auto v : c) ones += v;
    c.push_back((uint8_t)(ones & 1));
    return c;
}

inline Bits codeword(const Bits& info) {
    Bits cw(info);
    Bits c = checkBits(info);
    cw.insert(cw.end(), c.begin(), c.end());
    return cw;
}

inline uint64_t value(const Bits& b, size_t from, int n) {
    uint64_t v = 0;
    for (int i = 0; i < n; i++) v = (v << 1) | b[from + (size_t)i];
    return v;
}

// System codeword (5.1): 0, SYS, completion sequence, preamble 1010...10, check bits = sync.
// The completion sequence by trying every value.
inline Bits systemCodeword(int sys, uint16_t sync) {
    static std::map<std::pair<int, int>, Bits> cache;
    auto& hit = cache[{sys, sync}];
    if (!hit.empty()) return hit;
    for (uint32_t ccs = 0; ccs < 65536; ccs++) {
        Bits info;
        put(info, 0, 1);
        put(info, (uint64_t)sys, 15);
        put(info, ccs, 16);
        put(info, 0xAAAA, 16);
        if (value(checkBits(info), 0, 16) == sync) return hit = codeword(info);
    }
    return {};
}

// Appendix 3: preamble, '1100010011010100', SYS in bits 1-47; bit 48 = 0, check bits; if the
// parity bit is 0, bit 48 = 1; the completion sequence is bits 48-63 with bit 63 inverted
inline uint16_t completionAppendix3(int sys) {
    Bits b;
    put(b, 0xAAAA, 16);
    put(b, 0xC4D4, 16);
    put(b, (uint64_t)sys, 15);
    b.push_back(0);
    Bits c = checkBits(b);
    if (c[15] == 0) { b[47] = 1; c = checkBits(b); }
    Bits s;
    s.push_back(b[47]);
    s.insert(s.end(), c.begin(), c.begin() + 15);
    s[15] ^= 1;
    return (uint16_t)value(s, 0, 16);
}

// Address codewords (5.2-5.8) with random fields where the type does not fix them
enum Kind { Gtc, Aloha, Ack, Ahoy, Mark, Maint, Clear, Move, Bcast, MiscRsvd, Single, Head, StdData, Spare, KindCount };

inline Bits address(Kind k, std::mt19937& rng) {
    Bits info;
    put(info, 1, 1);                   // A: address codeword
    put(info, rng() & 0xFFFFF, 20);    // PFIX/IDENT1 or other parameters
    if (k == Gtc) {
        put(info, 0, 1);               // bit 22
        put(info, rng() & 0x3FFFFFF, 26);  // D, CHAN, IDENT2, N
        return codeword(info);
    }
    put(info, 1, 1);
    int cat = 0, rest = 0, restBits = 0;
    switch (k) {
        case Aloha: case Ack: case Ahoy: cat = 0; rest = (k - Aloha) << 3 | (int)(rng() & 7); restBits = 5; break;
        case Mark: case Maint: case Clear: case Move: case Bcast: cat = 0; rest = 3 << 3 | (k - Mark); restBits = 5; break;
        case MiscRsvd: cat = 0; rest = 3 << 3 | (5 + (int)(rng() % 3)); restBits = 5; break;
        case Single: cat = 1; rest = 0; restBits = 1; break;
        case Head: cat = 1; rest = 1; restBits = 1; break;
        case StdData: cat = (rng() & 1) ? 2 : 5; restBits = 0; break;
        default: { static const int c[4] = {3, 4, 6, 7}; cat = c[rng() & 3]; restBits = 0; break; }
    }
    put(info, (uint64_t)cat, 3);
    put(info, (uint64_t)rest, restBits);
    put(info, rng(), 48 - (int)info.size());
    return codeword(info);
}

// A data codeword with random contents that is no system codeword
inline Bits data(std::mt19937& rng) {
    Bits info;
    put(info, 0, 1);
    put(info, rng() & 0x7FFF, 15);
    put(info, rng() & 0xFFFF, 16);
    put(info, (rng() & 0xFFFF) | 1, 16);  // never the preamble pattern 0xAAAA (ends with 0)
    return codeword(info);
}

inline void flip(Bits& cw, int errors, std::mt19937& rng) {
    std::vector<int> pos(64);
    for (int i = 0; i < 64; i++) pos[(size_t)i] = i;
    std::shuffle(pos.begin(), pos.end(), rng);
    for (int i = 0; i < errors; i++) cw[(size_t)pos[(size_t)i]] ^= 1;
}

// What a channel carried, for the checks
struct Sent {
    long long msg[KindCount] = {};
    long long good = 0, bad = 0, system = 0, data = 0;
};

// Forward control channel: start-up sequence (preamble, SYNC, address codeword), then `slots`
// slots of CCSC and address codeword. Every `displaceEvery`-th message takes two data codewords
// that displace the next CCSC and address codeword; every `badEvery`-th codeword after the
// start-up gets `errors` bit errors (never two slots in a row, never the first address codeword).
inline Bits controlChannel(int sys, int slots, Sent& s, std::mt19937& rng, int displaceEvery = 7, int badEvery = 0, int errors = 1) {
    Bits b;
    put(b, 0xAAAAAAAA, 32);            // preamble, ends with a zero
    put(b, kSync, 16);
    const Bits ccsc = systemCodeword(sys, kSync);
    int n = 0, msgs = 0;
    auto add = [&](Bits cw, int kind) {
        n++;
        if (badEvery > 0 && n > 1 && n % badEvery == 0) {
            flip(cw, errors, rng);
            s.bad++;
        } else {
            s.good++;
            if (kind == -1) s.system++;
            else if (kind == -2) s.data++;
            else s.msg[kind]++;
        }
        b.insert(b.end(), cw.begin(), cw.end());
    };
    auto message = [&]() {
        const Kind k = (Kind)(rng() % KindCount);
        add(address(k, rng), k);
        msgs++;
        return displaceEvery > 0 && msgs % displaceEvery == 0;
    };
    bool displaced = message();
    for (int i = 0; i < slots; i++) {
        if (displaced) {  // the message's two data codewords take this slot
            add(data(rng), -2);
            add(data(rng), -2);
            displaced = false;
            continue;
        }
        add(ccsc, -1);
        displaced = message();
    }
    return b;
}

// Single messages on a traffic or data channel: preamble, SYNT and an address codeword, bursts with
// silence between; with `sys` >= 0 each preceded by a DCSC (data channel slot structure)
inline Bits trafficBursts(int sys, int bursts, Sent& s, std::mt19937& rng, std::vector<int>* gaps = nullptr) {
    Bits b;
    const Bits dcsc = sys >= 0 ? systemCodeword(sys, kSynt) : Bits();
    for (int i = 0; i < bursts; i++) {
        put(b, 0xAAAAAAAA, 32);
        if (sys >= 0) {
            // a DCSC ends with the preamble and SYNT of the following address codeword
            b.resize(b.size() - 16);
            b.insert(b.end(), dcsc.begin(), dcsc.end());
            s.system++;
            s.good++;
        } else {
            put(b, kSynt, 16);
        }
        const Kind k = (Kind)(rng() % KindCount);
        const Bits a = address(k, rng);
        b.insert(b.end(), a.begin(), a.end());
        s.msg[k]++;
        s.good++;
        if (gaps) gaps->push_back((int)b.size());
        put(b, rng(), 32);  // hang-over and what follows: not a codeword of this message
        for (int j = 0; j < 40; j++) b.push_back(2);  // 2 = silence (no tone)
    }
    return b;
}

// FFSK audio at fs (amplitude 1): continuous phase, 1200 Hz for a one, 1800 Hz for a zero, the bit
// clock off by `clockPpm`; bit value 2 sends silence. With `preemphasis` a first-order 750 us
// pre-emphasis as an FM transmitter's audio stage may have.
inline std::vector<double> ffsk(const Bits& bits, double fs, double clockPpm = 0, bool preemphasis = false) {
    std::vector<double> y;
    const double spb = fs / 1200.0 * (1 + clockPpm * 1e-6);
    const size_t n = (size_t)(bits.size() * spb);
    y.reserve(n + 1);
    double ph = 0;
    for (size_t i = 0; i < n; i++) {
        const size_t k = std::min(bits.size() - 1, (size_t)(i / spb));
        if (bits[k] == 2) { y.push_back(0); continue; }
        ph += 2 * M_PI * (bits[k] ? 1200.0 : 1800.0) / fs;
        y.push_back(std::sin(ph));
    }
    if (preemphasis) {  // H(s) = 1 + s tau, normalised to 1 at 1500 Hz
        const double tau = 750e-6, g = 1 / std::hypot(1.0, 2 * M_PI * 1500 * tau);
        double last = 0;
        for (auto& v : y) { const double d = v - last; last = v; v = g * (v + tau * fs * d); }
    }
    return y;
}

}  // namespace mpttx
