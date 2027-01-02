// SPDX-License-Identifier: GPL-2.0-or-later
// Test transmitter for packet radio with error correction: FX.25 (draft 0.01) and IL2P (draft 0.6, the
// "baseline" level of draft 0.4, with and without CRC) on top of packet_tx.h, and 1200 Bd AFSK on an
// FM carrier. Written from the specifications, independent of app/src/main/cpp/packet_fec.cpp:
// the check bytes come from polynomial division with a carry-less product instead of tables.
#pragma once
#include "packet_tx.h"
#include <numeric>

namespace ptx {

inline int gfMul(int a, int b) {
    int r = 0;
    for (; b; b >>= 1, a = a & 0x80 ? (a << 1) ^ 0x11D : a << 1) if (b & 1) r ^= a;
    return r;
}
// remainder of data * x^parity by the product of (x - alpha^i), i from [first] on
inline Bytes rsParity(const Bytes& data, int parity, int first) {
    Bytes g{1};
    int root = 1;
    for (int i = 0; i < first; i++) root = gfMul(root, 2);
    for (int i = 0; i < parity; i++, root = gfMul(root, 2)) {
        g.push_back(0);
        for (size_t k = g.size() - 1; k > 0; k--) g[k] ^= (uint8_t)gfMul(g[k - 1], root);
    }
    Bytes r = data;
    r.resize(data.size() + parity, 0);
    for (size_t i = 0; i < data.size(); i++)
        if (int c = r[i]) for (int k = 1; k <= parity; k++) r[i + k] ^= (uint8_t)gfMul(c, g[k]);
    return Bytes(r.begin() + data.size(), r.end());
}

struct FecTag { uint64_t value; int data, parity; };
inline const std::vector<FecTag>& fecTags() {
    static const std::vector<FecTag> t = {
        {0xB74DB7DF8A532F3Eull, 239, 16}, {0x26FF60A600CC8FDEull, 128, 16}, {0xC7DC0508F3D9B09Eull, 64, 16},
        {0x8F056EB4369660EEull, 32, 16},  {0x6E260B1AC5835FAEull, 223, 32}, {0xFF94DC634F1CFF4Eull, 128, 32},
        {0x1EB7B9CDBC09C00Eull, 64, 32},  {0xDBF869BD2DBB1776ull, 32, 32},  {0x3ADB0C13DEAE2836ull, 191, 64},
        {0xAB69DB6A543188D6ull, 128, 64}, {0x4A4ABEC4A724B796ull, 64, 64},
    };
    return t;
}

// [errors] bytes at different random places of each block are changed
inline void damage(Bytes& b, size_t from, size_t n, int errors, std::mt19937& rng) {
    std::vector<size_t> at(n);
    std::iota(at.begin(), at.end(), from);
    std::shuffle(at.begin(), at.end(), rng);
    for (int i = 0; i < errors && i < (int)n; i++) b[at[i]] ^= (uint8_t)(1 + rng() % 255);
}

// Data bits (before NRZI) of one FX.25 packet; empty when the frame does not fit the tag's block.
inline std::vector<int> fx25Bits(const Bytes& frame, const FecTag& t, int preamble, int errors, std::mt19937& rng) {
    std::vector<int> h = hdlcBits({frame}, 1);
    h.resize(h.size() - 8);  // one flag at the end, then the pattern of flags goes on
    if ((int)h.size() > t.data * 8) return {};
    for (int i = 0; (int)h.size() < t.data * 8; i++) h.push_back(0x7E >> (i & 7) & 1);
    Bytes data(t.data, 0);
    for (size_t i = 0; i < h.size(); i++) data[i / 8] |= (uint8_t)(h[i] << (i & 7));
    Bytes full = data;
    full.resize(255 - t.parity, 0);
    Bytes sent = data, check = rsParity(full, t.parity, 1);
    sent.insert(sent.end(), check.begin(), check.end());
    damage(sent, 0, sent.size(), errors, rng);
    std::vector<int> b;
    for (int k = 0; k < preamble; k++) for (int i = 0; i < 8; i++) b.push_back(0x7E >> i & 1);
    for (int i = 0; i < 64; i++) b.push_back((int)(t.value >> i & 1));
    for (uint8_t v : sent) for (int i = 0; i < 8; i++) b.push_back(v >> i & 1);
    for (int k = 0; k < 2; k++) for (int i = 0; i < 8; i++) b.push_back(0x7E >> i & 1);
    return b;
}

inline Bytes il2pScramble(const Bytes& d) {
    std::vector<int> s;
    Bytes out(d.size(), 0);
    for (size_t t = 0; t < d.size() * 8; t++) {
        int b = d[t / 8] >> (7 - t % 8) & 1;
        if (t >= 4) b ^= s[t - 4];
        if (t >= 9) b ^= s[t - 9];
        else if (t >= 4) b ^= 1;  // the register starts with ones there
        s.push_back(b);
        out[t / 8] |= (uint8_t)(b << (7 - t % 8));
    }
    return out;
}

struct Il2pOptions {
    bool crc = true, full = true;  // full: 16 check bytes for each block
    bool typeOne = true;           // addresses and control field in the header where they fit
    int errors = 0;                // changed bytes for each payload block
    int headErrors = 0;            // and in the header
    int preamble = 30;
};

// Bits on the air of one IL2P packet.
inline std::vector<int> il2pBits(const Bytes& f, const Il2pOptions& o, std::mt19937& rng) {
    Bytes h(13, 0), body;
    auto put = [&](int bit, int first, int width, int v) {
        for (int i = 0; i < width; i++) if (v >> (width - 1 - i) & 1) h[first + i] |= (uint8_t)(1 << bit);
    };
    const int c = f.size() > 14 ? f[14] : 0, pf = c >> 4 & 1;
    int ctl = -1, pid = 0, ui = 0;
    size_t start = 0;
    if (o.typeOne && f.size() >= 15 && (f[13] & 1)) {  // no digipeaters
        const int cmd = f[6] >> 7;
        if ((c & 3) == 1) { ctl = pf << 6 | (c >> 5) << 3 | cmd << 2 | (c >> 2 & 3); start = 15; }
        else if ((c & 1) == 0 && f[15] == 0xF0) { ctl = pf << 6 | (c >> 5) << 3 | (c >> 1 & 7); pid = 15; start = 16; }
        else if ((c & 0xEF) == 0x03 && f[15] == 0xF0) { ctl = pf << 6 | 5 << 3 | cmd << 2; pid = 15; ui = 1; start = 16; }
        else if ((c & 0xEF) == 0x2F) { ctl = pf << 6 | cmd << 2; pid = 1; start = 15; }
    }
    if (ctl >= 0) {
        for (int i = 0; i < 6; i++) {
            h[i] = (uint8_t)((f[i] >> 1) - 0x20);
            h[6 + i] = (uint8_t)((f[7 + i] >> 1) - 0x20);
        }
        h[12] = (uint8_t)((f[6] >> 1 & 15) << 4 | (f[13] >> 1 & 15));
        put(6, 0, 1, ui);
        put(6, 1, 4, pid);
        put(6, 5, 7, ctl);
        put(7, 1, 1, 1);
    }
    body.assign(f.begin() + start, f.end());
    put(7, 0, 1, o.full);
    put(7, 2, 10, (int)body.size());
    Bytes air = il2pScramble(h), p = rsParity(air, 2, 0);
    air.insert(air.end(), p.begin(), p.end());
    damage(air, 0, air.size(), o.headErrors, rng);
    if (int n = (int)body.size()) {
        const int most = o.full ? 239 : 247, blocks = (n + most - 1) / most, small = n / blocks, large = n % blocks;
        const int parity = o.full ? 16 : small <= 61 ? 2 : small <= 123 ? 4 : small <= 185 ? 6 : 8;
        for (int k = 0, at = 0; k < blocks; k++) {
            const int len = small + (k < large);
            Bytes b = il2pScramble(Bytes(body.begin() + at, body.begin() + at + len)), q = rsParity(b, parity, 0);
            at += len;
            b.insert(b.end(), q.begin(), q.end());
            damage(b, 0, b.size(), o.errors, rng);
            air.insert(air.end(), b.begin(), b.end());
        }
    }
    if (o.crc) {
        Bytes q = f;
        appendFcs(q);
        for (int v : {q[q.size() - 1] >> 4, q[q.size() - 1] & 15, q[q.size() - 2] >> 4, q[q.size() - 2] & 15})
            air.push_back((uint8_t)((v & 1 ? 0x71 : 0) ^ (v & 2 ? 0x62 : 0) ^ (v & 4 ? 0x54 : 0) ^ (v & 8 ? 0x38 : 0)));
    }
    std::vector<int> b;
    for (int i = 0; i < o.preamble * 8; i++) b.push_back(i & 1);
    for (int v : {0xF1, 0x5E, 0x48}) for (int i = 7; i >= 0; i--) b.push_back(v >> i & 1);
    for (uint8_t v : air) for (int i = 7; i >= 0; i--) b.push_back(v >> i & 1);
    return b;
}

inline std::vector<int> nrzi(const std::vector<int>& bits) {
    std::vector<int> out;
    int level = 1;
    for (int b : bits) out.push_back(level ^= !b);
    return out;
}

// Appends [gap] seconds of noise, then the bits as AFSK (1: 1200 Hz, 0: 2200 Hz) on an FM carrier.
// c.baud 1200; [emphasis]: the deviation rises with the tone as after a speech pre-emphasis.
inline void transmitAfsk(std::vector<uint8_t>& iq, const std::vector<int>& level, const Channel& c, bool emphasis, double gap, std::mt19937& rng) {
    std::normal_distribution<float> nd(0, (float)c.noise);
    auto put = [&](double i, double q) {
        iq.push_back((uint8_t)std::clamp((int)lrint(127.4 + i + nd(rng)), 0, 255));
        iq.push_back((uint8_t)std::clamp((int)lrint(127.4 + q + nd(rng)), 0, 255));
    };
    for (size_t i = 0; i < (size_t)(gap * c.fs); i++) put(0, 0);
    double tone = 0, ph = 0;
    for (size_t i = 0, n = (size_t)(level.size() * c.fs / c.baud); i < n; i++) {
        const int b = level[std::min((size_t)(i * c.baud / c.fs), level.size() - 1)];
        tone += 2 * M_PI * (b ? 1200 : 2200) / c.fs;
        ph += 2 * M_PI * (c.carrier + c.ferr + c.dev * (emphasis && b ? 1200.0 / 2200 : 1) * sin(tone)) / c.fs;
        put(c.amp * cos(ph), c.amp * sin(ph));
    }
}

}  // namespace ptx
