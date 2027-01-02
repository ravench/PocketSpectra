// SPDX-License-Identifier: GPL-2.0-or-later
// P25 phase 2 test transmitter, the downlink of a trunked traffic channel: bursts of both slots with
// their codes, I-ISCH and sync words, scrambler, H-DQPSK (raised cosine of roll-off 1, 3600 Hz).
#pragma once
#include "p25p2_voice.h"
#include "dmr.h"
#include "ysf.h"
#include <cmath>
#include <complex>
#include <cstring>
#include <random>
#include <vector>

struct P25P2Tx {
    using Bits = std::vector<int>;
    using cf = std::complex<float>;
    using D = P25Phase2Decoder;
    uint64_t seed = 0;
    int wacn, sysid, nac;
    std::mt19937 rnd{1};
    P25P2Tx(int w, int s, int n) : seed((uint64_t)w << 24 | (uint64_t)s << 12 | (uint64_t)n), wacn(w), sysid(s), nac(n) {}

    static void put(Bits& b, uint64_t v, int n) { for (int k = n - 1; k >= 0; k--) b.push_back((int)(v >> k & 1)); }
    static int mul(int a, int b) { int r = 0; for (int i = 0; i < 6; i++) { if (b >> i & 1) r ^= a; a <<= 1; if (a & 64) a ^= 0x43; } return r; }
    // 28 check symbols of RS(63,35), generator (x + 2)(x + 2^2) ... (x + 2^28)
    static std::vector<int> parity(const std::vector<int>& d) {
        std::vector<int> g{1};  // highest power first
        int a = 1;
        for (int i = 1; i <= 28; i++) { a = mul(a, 2); std::vector<int> n(g.size() + 1); for (size_t j = 0; j < g.size(); j++) { n[j] ^= g[j]; n[j + 1] ^= mul(g[j], a); } g = n; }
        std::vector<int> m = d;
        m.resize(d.size() + 28);
        for (size_t i = 0; i < d.size(); i++) { const int c = m[i]; for (int j = 0; j <= 28; j++) m[i + (size_t)j] ^= mul(c, g[(size_t)j]); }
        return {m.end() - 28, m.end()};
    }
    static std::vector<int> hexbits(const Bits& b) { std::vector<int> h; for (size_t i = 0; i < b.size(); i += 6) { int v = 0; for (int k = 0; k < 6; k++) v = v << 1 | b[i + (size_t)k]; h.push_back(v); } return h; }

    // one burst of 320 bits, not yet scrambled; the kind's bits in place
    static void kind(Bits& b, int k) { const int c = D::kindCode(k), at[4] = {0, 74, 244, 318}; for (int i = 0; i < 8; i++) b[(size_t)(at[i / 2] + (i & 1))] = c >> (7 - i) & 1; }
    static bool isKind(int i) { return i < 2 || i == 74 || i == 75 || i == 244 || i == 245 || i >= 318; }
    // SACCH (21 octets) or FACCH (18)
    static Bits mac(std::vector<int> o, bool fast, bool scrambled = true) {
        o.resize(fast ? 18 : 21);
        Bits i;
        for (int v : o) put(i, (uint64_t)v, 8);
        std::vector<uint8_t> u(i.begin(), i.end());
        put(i, D::crc12(u.data(), (int)u.size()), 12);
        std::vector<int> h = hexbits(i);
        std::vector<int> p = parity(h);
        h.insert(h.end(), p.begin(), p.end() - (fast ? 9 : 6));
        Bits s;
        for (int v : h) put(s, (uint64_t)v, 6);
        Bits b(320, 0);
        size_t k = 0;
        for (int j = 0; j < 320; j++) if (!isKind(j) && !(fast && j >= 138 && j < 180)) b[(size_t)j] = s[k++];
        kind(b, fast ? (scrambled ? D::FacchS : D::FacchU) : (scrambled ? D::SacchS : D::SacchU));
        return b;
    }
    // the 49 bits of an AMBE+2 frame -> 72 bits on air: Golay (24,12), Golay (23,12) under the PN of the first word, 25 bits
    static Bits ambe(const Bits& d) {
        int u0 = 0, u1 = 0;
        for (int i = 0; i < 12; i++) { u0 = u0 << 1 | d[(size_t)i]; u1 = u1 << 1 | d[(size_t)(12 + i)]; }
        char f[4][24] = {};
        const uint32_t c0 = YsfDecoder::golay((uint32_t)u0);
        uint32_t c1 = YsfDecoder::golay((uint32_t)u1) >> 1;
        unsigned pr = (unsigned)(16 * u0) & 0xFFFF;
        for (int i = 22; i >= 0; i--) { pr = (173 * pr + 13849) & 0xFFFF; c1 ^= (pr >> 15) << i; }
        for (int i = 0; i < 24; i++) f[0][i] = (char)(c0 >> i & 1);
        for (int i = 0; i < 23; i++) f[1][i] = (char)(c1 >> i & 1);
        for (int i = 0; i < 11; i++) f[2][10 - i] = (char)d[(size_t)(24 + i)];
        for (int i = 0; i < 14; i++) f[3][13 - i] = (char)d[(size_t)(35 + i)];
        Bits b;
        for (int i = 0; i < 36; i++) { b.push_back(f[DmrDecoder::rW[i]][DmrDecoder::rX[i]]); b.push_back(f[DmrDecoder::rY[i]][DmrDecoder::rZ[i]]); }
        return b;
    }

    // ---- one slot's course: what it sends in each voice burst and SACCH
    struct Slot {
        bool on = false;
        std::vector<Bits> frames;      // 49 bits each, taken in turn
        size_t next = 0;
        std::vector<int> essB;         // 16 symbols
        std::vector<int> essA;
        int turn = 0;                  // 0-3: 4V, 4: 2V
    };
    Slot slot[2];
    std::vector<int> sym;              // the symbols sent
    int burstNo = 0;                   // 0-11 in the superframe
    int superframe = 0;

    static std::vector<int> ptt(int alg, int key, int src, int group, int offset = 0) {
        std::vector<int> o{1 << 5 | offset << 2};
        for (int i = 0; i < 9; i++) o.push_back(alg == 0x80 ? 0 : 17 * i + 3);
        for (int v : {alg, key >> 8, key & 255, src >> 16, src >> 8 & 255, src & 255, group >> 8, group & 255}) o.push_back(v);
        return o;
    }
    std::vector<int> endPtt(int src, int group) const {
        std::vector<int> o{2 << 5, nac >> 8, nac & 255};
        o.resize(13);
        for (int v : {src >> 16, src >> 8 & 255, src & 255, group >> 8, group & 255}) o.push_back(v);
        return o;
    }
    static std::vector<int> active(int service, int group, int src, int pdu = 4) { return {pdu << 5, 0x01, service, group >> 8, group & 255, src >> 16, src >> 8 & 255, src & 255}; }

    void begin(int s, int alg, int key, std::vector<Bits> frames) {
        Slot& t = slot[s];
        t = Slot();
        t.on = true;
        t.frames = std::move(frames);
        Bits b;
        put(b, (uint64_t)alg, 8); put(b, (uint64_t)key, 16); put(b, alg == 0x80 ? 0 : 0x1234567, 36); put(b, alg == 0x80 ? 0 : 0x89ABCDE, 36);
        t.essB = hexbits(b);
        t.essA = parity(t.essB);
    }
    Bits voice(int s) {
        Slot& t = slot[s];
        const bool four = t.turn < 4;
        Bits b(320, 0);
        static const int at[4] = {2, 76, 172, 246};
        for (int v = 0; v < (four ? 4 : 2); v++) {
            const Bits a = ambe(t.frames[t.next++ % t.frames.size()]);
            std::copy(a.begin(), a.end(), b.begin() + at[v]);
        }
        Bits e;
        if (four) for (int k = 0; k < 4; k++) put(e, (uint64_t)t.essB[(size_t)(4 * t.turn + k)], 6);
        else for (int v : t.essA) put(e, (uint64_t)v, 6);
        size_t p = 148;
        for (int v : e) { if (p == 244) p = 246; b[p++] = v; }
        kind(b, four ? D::Voice4 : D::Voice2);
        t.turn = (t.turn + 1) % 5;
        return b;
    }
    // next burst; b empty: what its slot sends (voice, idle SACCH/FACCH)
    int channel() const { return burstNo < 10 ? burstNo & 1 : 11 - burstNo; }
    void send(Bits b = {}, bool scrambled = true) {
        const int c = channel();
        if (b.empty()) {
            if (burstNo < 10 && slot[c].on) b = voice(c);
            else b = mac({(slot[c].on ? 4 : 3) << 5}, burstNo < 10);
        }
        const uint64_t w = (burstNo & 3) < 2 ? D::isch((burstNo & 1) << 5 | (burstNo >> 2) << 3 | (superframe & 3)) : D::kSync;
        for (int k = 0; k < 20; k++) sym.push_back((int)(w >> (38 - 2 * k) & 3));
        for (int i = 0; i < 320; i += 2) {
            int d = 0;
            for (int h = 0; h < 2; h++) {
                int v = b[(size_t)(i + h)];
                if (scrambled && !isKind(i + h)) v ^= __builtin_popcountll(D::seedMask(burstNo * 360 + 20 + i + h) & seed) & 1;
                d = d << 1 | v;
            }
            sym.push_back(d);
        }
        if (++burstNo == 12) { burstNo = 0; superframe++; }
    }
    void run(int bursts) { for (int i = 0; i < bursts; i++) send(); }

    // ---- H-DQPSK at 48 kHz; hz: carrier offset, ppm: symbol clock, lead: samples of silence before
    std::vector<cf> signal(double hz = 0, double ppm = 0, int lead = 4000, int tail = 4000) const {
        static std::vector<double> pulse;  // 1/40 symbol steps, +-6 symbols
        if (pulse.empty())
            for (int i = -240; i <= 240; i++) {
                double s = 0;
                for (int f = 25; f < 7200; f += 50) s += (0.5 + 0.5 * std::cos(M_PI * f / 7200)) * std::cos(2 * M_PI * f * i / 40 / 6000);
                pulse.push_back(s * 50 * 2 / 6000);
            }
        std::vector<std::complex<double>> p;
        double ph = 0;
        for (int d : sym) { static const double a[4] = {1, 3, -1, -3}; ph += a[d] * M_PI / 4; p.push_back(std::polar(1.0, ph)); }
        std::vector<cf> o((size_t)lead + p.size() * 8 + (size_t)tail);
        for (size_t i = 0; i < o.size(); i++) {
            const double t = ((double)i - lead) / 8 * (1 + ppm * 1e-6);
            std::complex<double> v = 0;
            for (int k = std::max(0, (int)t - 5); k <= std::min((int)p.size() - 1, (int)t + 6); k++) {
                const double u = (t - k) * 40 + 240;
                if (u < 0 || u >= 480) continue;
                const int j = (int)u;
                v += p[(size_t)k] * (pulse[(size_t)j] * (1 - (u - j)) + pulse[(size_t)j + 1] * (u - j));
            }
            o[i] = cf(v * std::polar(1.0, 2 * M_PI * hz * (double)i / 48000));
        }
        return o;
    }
    std::vector<Bits> speech(int n) { std::vector<Bits> f; for (int i = 0; i < n; i++) { Bits b; for (int k = 0; k < 49; k++) b.push_back((int)(rnd() & 1)); f.push_back(b); } return f; }
};
