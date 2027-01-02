// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// DVB-T2 transmitter for the host test, written from ETSI EN 302 755 V1.4.1 and kept apart from the
// receiver: it goes the standard's way from the packet to the sample, bit by bit and in double
// precision. Shared with the receiver are only the long tables (dvbt2_tables.h) and the encoders of
// dvb_fec, which have their own test.
#include "dvb_fec.h"
#include "dvbt2_tables.h"
#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <deque>
#include <map>
#include <random>
#include <vector>

namespace t2tx {

using cd = std::complex<double>;
using cf = std::complex<float>;

inline void fail(const char* s) { fprintf(stderr, "transmitter: %s\n", s); exit(2); }

// inverse transform, sum of x[k] e^(+j 2 pi k n / N)
inline void ifft(std::vector<cd>& a) {
    const size_t n = a.size();
    for (size_t i = 1, j = 0; i < n; i++) {
        size_t b = n >> 1;
        for (; j & b; b >>= 1) j ^= b;
        j ^= b;
        if (i < j) std::swap(a[i], a[j]);
    }
    std::vector<cd> w(n / 2);
    for (size_t i = 0; i < n / 2; i++) w[i] = std::polar(1.0, 2 * M_PI * (double)i / (double)n);
    for (size_t len = 2; len <= n; len <<= 1)
        for (size_t i = 0; i < n; i += len)
            for (size_t k = 0; k < len / 2; k++) {
                const cd u = a[i + k], v = a[i + k + len / 2] * w[k * (n / len)];
                a[i + k] = u + v;
                a[i + k + len / 2] = u - v;
            }
}

// The PRBS 1 + X^14 + X^15 of 5.2.4
struct Prbs15 {
    int s[16];
    explicit Prbs15(const char* init) { for (int i = 1; i <= 15; i++) s[i] = init[i - 1] - '0'; }
    int next() { const int o = s[14] ^ s[15]; for (int i = 15; i > 1; i--) s[i] = s[i - 1]; s[1] = o; return o; }
};
inline const char* kBb = "100101010000000";

struct Plp {
    int id = 0, type = 1, group = 0;
    int mod = 3, rate = dvb::R2_3;
    bool shortFrame = false, rotation = false;
    int blocks = 1;              // FEC blocks per interleaving frame ...
    int vary = 0;                // ... one less in every vary-th
    int ilLength = 1, ilType = 0, interval = 1, first = 0;
    bool hem = false, issy = false, npd = false;
    double nulls = 0;            // share of null packets in the input
    int pad = 0;                 // bytes of padding in the first BBFRAME of an interleaving frame
    bool commonToo = false;      // null packets where the common PLP has its packets (annex D)
    int bits() const { return 2 * (mod + 1); }
    int cells() const { return (shortFrame ? 16200 : 64800) / bits(); }
};

struct Config {
    int log2n = 15, gi = 4, pp = 7;     // gi as signalled: 1/32 1/16 1/8 1/4 1/128 19/128 19/256
    bool ext = true, tr = false, lite = false;
    int lf = 60, version = 2;
    int l1Mod = 3;
    bool repetition = false, scrambled = false;
    int l1Extension = 0;                // bits
    int subSlices = 1;
    int t2Frames = 2;
    int cellId = 0x1234, networkId = 0x3085, systemId = 0x8001;
    int64_t fefLength = 0;              // noise in between, with a P1 of another kind
    int fefInterval = 1;
    std::vector<Plp> plps{Plp()};
};

// Rows of numbers from the standard that the receiver has too, typed in again
inline int kext(int log2n, bool e) { return !e ? 0 : log2n == 13 ? 48 : log2n == 14 ? 144 : 288; }
inline int ktotal(int log2n) { const int k[] = {853, 1705, 3409, 6817, 13633, 27265}; return k[log2n - 10]; }
inline int guard(int gi, int n) {
    switch (gi) {
        case 0: return n / 32; case 1: return n / 16; case 2: return n / 8; case 3: return n / 4;
        case 4: return n / 128; case 5: return 19 * n / 128; default: return 19 * n / 256;
    }
}

class Tx {
public:
    explicit Tx(const Config& c) : c_(c), noise_(99) {
        n_ = 1 << c.log2n;
        g_ = guard(c.gi, n_);
        kx_ = kext(c.log2n, c.ext);
        kt_ = ktotal(c.log2n) + 2 * kx_;
        const int np[] = {16, 8, 4, 2, 1, 1};
        np2_ = np[c.log2n - 10];
        const int DX[] = {3, 6, 6, 12, 12, 24, 24, 6}, DY[] = {4, 2, 4, 2, 4, 2, 4, 16};
        dx_ = DX[c.pp - 1]; dy_ = DY[c.pp - 1];
        fc_ = hasClosing();
        // 9.2.2.1
        std::vector<int> r(11, 1);
        for (int k = 0; k < 27841; k++) {
            w_.push_back(r[10]);
            const int in = r[8] ^ r[10];
            for (int i = 10; i > 0; i--) r[(size_t)i] = r[(size_t)i - 1];
            r[0] = in;
        }
        st_.resize(c.plps.size());
        for (size_t i = 0; i < c.plps.size(); i++) st_[i].rng.seed((unsigned)(1000 + c.plps[i].id));
        for (int l : {0, np2_, c_.lf - 1}) (void)cellsOf(l);
    }

    // every packet fed to PLP i, null packets included
    std::vector<std::vector<uint8_t>>& sent(int plp) { return st_[(size_t)plp].sent; }
    int activeCells(int l) const { return l < np2_ ? cellCount(l) : fc_ && l == c_.lf - 1 ? closingCells() : cellCount(l); }
    int dataCells(int l) const { return cellCount(l); }
    int closingCells() const {  // table 50
        static const std::map<int, std::vector<int>> t = {
            {100, {402, 654, 490, 707, 544, 0, 0}}, {110, {804, 1309, 980, 1415, 1088, 0, 1396}},
            {120, {1609, 2619, 1961, 2831, 2177, 0, 2792}}, {130, {3218, 5238, 3922, 5662, 4354, 0, 5585}},
            {131, {3264, 5312, 3978, 5742, 4416, 0, 5664}}, {140, {6437, 10476, 7845, 11324, 8709, 11801, 11170}},
            {141, {6573, 10697, 8011, 11563, 8893, 12051, 11406}}, {150, {0, 20952, 0, 22649, 0, 23603, 0}},
            {151, {0, 21395, 0, 23127, 0, 24102, 0}}};
        static const int tr[] = {10, 18, 36, 72, 144, 288};
        return t.at(c_.log2n * 10 + (c_.ext ? 1 : 0))[(size_t)c_.pp - 1] - (c_.tr ? tr[c_.log2n - 10] : 0);
    }
    bool closing() const { return fc_; }
    // cells of a frame for PLPs
    int64_t capacity() const {
        int64_t s = 0;
        for (int l = 0; l < c_.lf; l++) s += activeCells(l);
        return s - l1Cells();
    }
    int l1Cells() const { return 1840 + postCells(); }

    // One T2-frame (and the FEF part behind it), elementary samples, power 1
    void frame(std::vector<cf>& out) {
        const auto& pl = c_.plps;
        const int idx = frame_ % c_.t2Frames;
        // --- scheduler: addresses of this frame and, for the repetition, the next
        auto plan = [&](int f, std::vector<int>& start, std::vector<int>& blocks, int& interval, int& t2) {
            start.assign(pl.size(), 0); blocks.assign(pl.size(), 0);
            int64_t a = 0; interval = 0; t2 = 0;
            for (int type = 0; type < 3; type++) {
                if (type == 2) t2 = (int)a;
                for (size_t i = 0; i < pl.size(); i++) if (pl[i].type == type && mapped(pl[i], f % c_.t2Frames)) {
                    const int pi = pl[i].ilType ? pl[i].ilLength : 1;
                    blocks[i] = blocksIn(pl[i], f / (pi * pl[i].interval));
                    const int64_t d = (int64_t)blocks[i] * pl[i].cells() / pi;
                    if (blocks[i]) start[i] = (int)a;
                    a += type == 2 ? d / c_.subSlices : d;
                    if (type == 2) interval += (int)(d / c_.subSlices);
                }
                if (type == 2) a = t2 + (int64_t)interval * c_.subSlices;
            }
            if (!interval) t2 = 0;
            if (a > capacity()) fail("the PLPs do not fit the frame");
            return a;
        };
        std::vector<int> start, blocks, nstart, nblocks;
        int iv, t2, niv, nt2;
        const int64_t used = plan(frame_, start, blocks, iv, t2);
        plan(frame_ + 1, nstart, nblocks, niv, nt2);

        std::vector<cd> cells((size_t)capacity());
        Prbs15 dummy(kBb);
        for (size_t a = (size_t)used; a < cells.size(); a++) cells[a] = 1.0 - 2.0 * dummy.next();
        for (size_t i = 0; i < pl.size(); i++) if (mapped(pl[i], idx)) {
            const Plp& p = pl[i];
            const int pi = p.ilType ? p.ilLength : 1;
            const int part = idx / p.interval % pi;
            if (part == 0) st_[i].il = interleavingFrame(i, blocks[i]);
            const size_t d = st_[i].il.size() / (size_t)pi, sub = p.type == 2 ? (size_t)c_.subSlices : 1;
            for (size_t j = 0; j < d; j++)
                cells[(size_t)start[i] + j / (d / sub) * (size_t)iv * (sub > 1 ? 1 : 0) + j % (d / sub)] = st_[i].il[(size_t)part * d + j];
        }

        // --- L1
        std::vector<cd> pre, post;
        l1(idx, start, blocks, iv, t2, (idx + 1) % c_.t2Frames, nstart, nblocks, niv, nt2, pre, post);

        // --- symbols
        p1(out, c_.lite ? 3 : 0, s2());
        size_t at = 0;
        const size_t rows = post.size() / (size_t)np2_, prows = (size_t)(1840 / np2_);
        for (int l = 0; l < c_.lf; l++) {
            const int nc = cellCount(l), act = activeCells(l);
            std::vector<cd> x((size_t)nc, cd(0));
            int p = 0;
            if (l < np2_) {
                for (size_t q = 0; q < prows; q++) x[(size_t)p++] = pre[q * (size_t)np2_ + (size_t)l];
                for (size_t q = 0; q < rows; q++) x[(size_t)p++] = post[q * (size_t)np2_ + (size_t)l];
            }
            while (p < act) x[(size_t)p++] = cells[at++];
            symbol(out, l, x);
        }
        if (at != cells.size()) fail("cell count");
        frame_++;
        if (c_.fefLength && frame_ % c_.fefInterval == 0) {
            const size_t begin = out.size();
            p1(out, 2, 1);  // "non-T2"
            std::normal_distribution<double> nd(0, std::sqrt(0.5));
            while (out.size() < begin + (size_t)c_.fefLength) out.push_back(cf((float)nd(noise_), (float)nd(noise_)));
        }
    }
    int s2() const {
        const bool odd = c_.gi >= 4;
        int f = 0;
        switch (c_.log2n) {
            case 11: f = 0; break; case 13: f = odd ? 6 : 1; break; case 12: f = 2; break; case 10: f = 3; break;
            case 14: f = c_.lite && odd ? 3 : 4; break; default: f = odd ? 7 : 5;
        }
        return f << 1 | (c_.fefLength ? 1 : 0);
    }

    // 9.8.2
    static void p1(std::vector<cf>& out, int s1, int s2) {
        auto bitsOf = [](const char* h, std::vector<int>& b) {
            for (; *h; h++) { const int v = *h <= '9' ? *h - '0' : *h - 'A' + 10; for (int i = 3; i >= 0; i--) b.push_back(v >> i & 1); }
        };
        std::vector<int> seq;
        bitsOf(dvb::t2::kP1S1[s1], seq); bitsOf(dvb::t2::kP1S2[s2], seq); bitsOf(dvb::t2::kP1S1[s1], seq);
        if (seq.size() != 384) fail("P1 sequence");
        Prbs15 scr("100111001000110");
        std::vector<cd> a(1024);
        double d = 1;
        for (int i = 0; i < 384; i++) {
            if (seq[(size_t)i]) d = -d;
            a[(size_t)((dvb::t2::kP1Carriers[i] - 426 + 1024) % 1024)] = d * (1 - 2 * scr.next()) / std::sqrt(384.0);
        }
        ifft(a);
        for (int t = 0; t < 2048; t++) {
            const cd sh = std::polar(1.0, 2 * M_PI * t / 1024);
            const cd v = t < 542 ? a[(size_t)t] * sh : t < 1566 ? a[(size_t)t - 542] : a[(size_t)t - 1024] * sh;
            out.push_back(cf(v));
        }
    }

private:
    struct State {
        std::mt19937 rng;
        uint32_t count = 0;
        std::vector<std::vector<uint8_t>> sent;
        std::deque<uint8_t> up;       // bytes of the mode adapted stream not yet framed
        std::deque<size_t> starts;    // where packets start in it
        std::deque<uint32_t> iscr;
        uint8_t crc = 0;
        int nulls = 0;
        std::vector<cd> il;
    };
    static bool mapped(const Plp& p, int idx) { return idx % p.interval == p.first; }
    static int blocksIn(const Plp& p, int ilf) { return p.vary && ilf % p.vary == p.vary - 1 ? p.blocks - 1 : p.blocks; }

    bool hasClosing() const {  // table 64
        static const std::map<int, std::vector<int>> t = {
            {15 * 8 + 0, {6}}, {15 * 8 + 1, {4}}, {15 * 8 + 6, {4}}, {15 * 8 + 2, {2}}, {15 * 8 + 5, {2}},
            {14 * 8 + 0, {7, 6}}, {14 * 8 + 1, {4, 5}}, {14 * 8 + 6, {4, 5}}, {14 * 8 + 2, {2, 3}}, {14 * 8 + 5, {2, 3}}, {14 * 8 + 3, {1}},
            {13 * 8 + 0, {7}}, {13 * 8 + 1, {4, 5}}, {13 * 8 + 6, {4, 5}}, {13 * 8 + 2, {2, 3}}, {13 * 8 + 5, {2, 3}}, {13 * 8 + 3, {1}},
            {12 * 8 + 0, {7}}, {12 * 8 + 1, {4, 5}}, {12 * 8 + 2, {2, 3}}, {12 * 8 + 3, {1}},
            {11 * 8 + 0, {7}}, {11 * 8 + 1, {4, 5}}, {11 * 8 + 2, {2, 3}}, {11 * 8 + 3, {1}},
            {10 * 8 + 1, {4, 5}}, {10 * 8 + 2, {2, 3}}, {10 * 8 + 3, {1}}};
        const auto i = t.find(c_.log2n * 8 + c_.gi);
        return i != t.end() && std::find(i->second.begin(), i->second.end(), c_.pp) != i->second.end();
    }

    // What carrier k of symbol l is: amplitude (0: a data cell, < 0: reserved)
    double pilot(int l, int k) const {
        const int z = c_.log2n - 10, kmax = kt_ - 1;
        auto in = [](const dvb::t2::Table16& t, int v) { return std::binary_search(t.p, t.p + t.n, (uint16_t)v); };
        if (l < np2_) {
            if (k >= kx_ && k - kx_ < 65536 && in(dvb::t2::kTrP2[z], k - kx_)) return -1;
            const int s = c_.log2n == 15 ? 6 : 3;
            if (k % s == 0 || k < kx_ || k > kmax - kx_) return std::sqrt(s == 6 ? 37.0 : 31.0) / 5;
            return 0;
        }
        const double asp = c_.pp <= 2 ? 4.0 / 3 : c_.pp <= 4 ? 7.0 / 4 : 7.0 / 3;
        if (fc_ && l == c_.lf - 1) {
            if (c_.tr && k >= kx_ && in(dvb::t2::kTrP2[z], k - kx_)) return -1;
            if (k == 0 || k == kmax || k % dx_ == 0) return asp;
            if (k == kmax - 1 && ((c_.log2n == 10 && (c_.pp == 4 || c_.pp == 5)) || (c_.log2n == 11 && c_.pp == 7))) return asp;
            return 0;
        }
        if (c_.tr) {
            const int sh = dx_ * ((l + kx_ / dx_) % dy_);
            if (k >= sh && in(dvb::t2::kTrData[z], k - sh)) return -1;
        }
        int m = (k - kx_) % (dx_ * dy_);
        if (m < 0) m += dx_ * dy_;
        if (m == dx_ * (l % dy_) || k == 0 || k == kmax) return asp;
        return cont(k) ? (z < 2 ? 4.0 / 3 : z == 2 ? 4 * std::sqrt(2.0) / 3 : 8.0 / 3) : 0;
    }
    bool cont(int k) const {
        if (cp_.empty()) {
            cp_.assign((size_t)kt_, 0);
            const int groups = c_.log2n - 9, mods[] = {1632, 1632, 3264, 6528, 13056, 65536};
            for (int g = 0; g < groups; g++) {
                const auto& t = dvb::t2::kCp[c_.pp - 1][g];
                for (size_t i = 0; i < t.n; i++) cp_[t.p[i] % (size_t)mods[c_.log2n - 10]] = 1;
            }
            if (c_.ext) { const auto& t = dvb::t2::kCpExt[c_.pp - 1][c_.log2n - 13]; for (size_t i = 0; i < t.n; i++) cp_[t.p[i]] = 1; }
        }
        return cp_[(size_t)k];
    }
    // the symbols repeat: P2, data by l mod dy, closing
    int kind(int l) const { return l < np2_ ? 0 : fc_ && l == c_.lf - 1 ? 1 : 2 + l % dy_; }
    const std::vector<double>& cellsOf(int l) const {
        auto& v = kinds_[kind(l)];
        if (v.empty()) for (int k = 0; k < kt_; k++) v.push_back(pilot(l, k));
        return v;
    }
    int cellCount(int l) const { const auto& v = cellsOf(l); return (int)std::count(v.begin(), v.end(), 0.0); }

    // 8.5
    std::vector<int> permutation(int nd, int odd) const {
        static const char* taps[] = {"04", "03", "02", "0146", "01459b", "012c"};
        static const char* wire[][2] = {{"432105678", "325014786"}, {"0751826934", "3270158496"}, {"7a581249036", "627a8034195"},
            {"5b30a8692417", "8a760521394b"}, {"84320b15ca679", "7953b1402ca86"}, {"650a81bc2943d7", "650a81bc2943d7"}};
        const int z = c_.log2n - 10, nr = c_.log2n;
        auto hex = [](char ch) { return ch <= '9' ? ch - '0' : ch - 'a' + 10; };
        std::vector<int> r((size_t)nr - 1, 0), h;
        for (int i = 0; i < n_; i++) {
            if (i == 2) r[0] = 1;
            else if (i > 2) {
                int x = 0;
                for (const char* t = taps[z]; *t; t++) x ^= r[(size_t)hex(*t)];
                r.erase(r.begin());
                r.push_back(x);
            }
            int v = (i % 2) * (n_ / 2);
            for (int b = 0; b < nr - 1; b++) v += r[(size_t)(nr - 2 - b)] << hex(wire[z][odd][b]);
            if (v < nd) h.push_back(v);
        }
        return h;
    }

    void symbol(std::vector<cf>& out, int l, const std::vector<cd>& x) {
        const auto& what = cellsOf(l);
        const int nd = (int)x.size();
        auto& h = perm_[nd * 2 + l % 2];
        if (h.empty()) h = permutation(nd, l % 2);
        std::vector<cd> a((size_t)nd);
        for (int p = 0; p < nd; p++) {
            if (c_.log2n == 15 && l % 2 == 0) a[(size_t)h[(size_t)p]] = x[(size_t)p];
            else a[(size_t)p] = x[(size_t)h[(size_t)p]];
        }
        const char d = dvb::t2::kFramePn[l / 4];
        const int pn = ((d <= '9' ? d - '0' : d - 'A' + 10) >> (3 - l % 4)) & 1;
        std::vector<cd> f((size_t)n_);
        const int off = c_.ext ? 0 : kext(c_.log2n, true) * (c_.log2n >= 13 ? 1 : 0);
        const double scale = 5 / std::sqrt(27.0 * kt_);
        size_t at = 0;
        for (int k = 0; k < kt_; k++) {
            cd v = 0;
            if (what[(size_t)k] > 0) v = 2 * what[(size_t)k] * (0.5 - (w_[(size_t)(k + off)] ^ pn));
            else if (what[(size_t)k] == 0) v = a[at++];
            f[(size_t)((k - (kt_ - 1) / 2 + n_) % n_)] = v * scale;
        }
        ifft(f);
        for (int t = -g_; t < n_; t++) out.push_back(cf(f[(size_t)((t + n_) % n_)]));
    }

    // --- mode adaptation: more bytes of the stream of PLP i
    void packet(size_t i) {
        const Plp& p = c_.plps[i];
        State& s = st_[i];
        std::vector<uint8_t> k(188);
        std::uniform_real_distribution<double> u(0, 1);
        k[0] = 0x47;
        if (u(s.rng) < p.nulls) {
            k[1] = 0x1f; k[2] = 0xff; k[3] = 0x10;
            for (int j = 4; j < 188; j++) k[(size_t)j] = 0xff;
        } else {
            k[1] = (uint8_t)(1 + p.id / 256); k[2] = (uint8_t)p.id; k[3] = (uint8_t)(0x10 | (s.count & 15));
            for (int j = 0; j < 4; j++) k[(size_t)(4 + j)] = (uint8_t)(s.count >> (24 - 8 * j));
            for (int j = 8; j < 188; j++) k[(size_t)j] = (uint8_t)s.rng();
            s.count++;
        }
        s.sent.push_back(k);
        const uint32_t t = (uint32_t)(s.sent.size() * 700) & 0x3fffff;  // some clock
        if (p.npd && k[1] == 0x1f && k[2] == 0xff && s.nulls < 255) { s.nulls++; return; }
        s.starts.push_back(s.up.size());
        s.iscr.push_back(t);
        std::vector<uint8_t> up(k.begin() + 1, k.end());
        if (p.issy && !p.hem) { up.push_back((uint8_t)(0x80 | t >> 16)); up.push_back((uint8_t)(t >> 8)); up.push_back((uint8_t)t); }
        if (p.npd) up.push_back((uint8_t)s.nulls);
        s.nulls = 0;
        if (!p.hem) s.up.push_back(s.crc);  // of the packet before
        s.crc = dvb::crc8(up.data(), up.size());
        s.up.insert(s.up.end(), up.begin(), up.end());
    }
    std::vector<uint8_t> bbframe(size_t i, int kbch, bool first) {
        const Plp& p = c_.plps[i];
        State& s = st_[i];
        const size_t room = (size_t)(kbch - 80) / 8, n = room - (first ? (size_t)p.pad : 0);
        while (s.up.size() < n) packet(i);
        while (s.starts.empty() || s.starts.back() < n) packet(i);
        const int upl = 187 + (p.issy ? 3 : 0) + (p.npd ? 1 : 0) + 1;
        const size_t syncd = s.starts.front() < n ? s.starts.front() * 8 : 65535;
        std::vector<uint8_t> h(10);
        const bool ccm = c_.plps.size() == 1;
        h[0] = (uint8_t)(0xc0 | (c_.plps.size() == 1 ? 0x20 : 0) | (ccm ? 0x10 : 0) | (p.issy ? 8 : 0) | (p.npd ? 4 : 0));
        h[1] = c_.plps.size() == 1 ? 0 : (uint8_t)p.id;
        h[4] = (uint8_t)(n * 8 >> 8); h[5] = (uint8_t)(n * 8);
        h[7] = (uint8_t)(syncd >> 8); h[8] = (uint8_t)syncd;
        if (p.hem) {
            const uint32_t t = 0x800000 | s.iscr.front();
            if (p.issy) { h[2] = (uint8_t)(t >> 16); h[3] = (uint8_t)(t >> 8); h[6] = (uint8_t)t; }
        } else { h[2] = (uint8_t)(upl * 8 >> 8); h[3] = (uint8_t)(upl * 8); h[6] = 0x47; }
        h[9] = (uint8_t)(dvb::crc8(h.data(), 9) ^ (p.hem ? 1 : 0));
        for (size_t j = 0; j < n; j++) { h.push_back(s.up.front()); s.up.pop_front(); }
        while (!s.starts.empty() && s.starts.front() < n) { s.starts.pop_front(); s.iscr.pop_front(); }
        for (auto& v : s.starts) v -= n;
        h.resize((size_t)kbch / 8, 0);
        std::vector<uint8_t> b;
        for (uint8_t v : h) for (int j = 7; j >= 0; j--) b.push_back(v >> j & 1);
        b.resize((size_t)kbch, 0);
        Prbs15 r(kBb);
        for (auto& v : b) v ^= (uint8_t)r.next();
        return b;
    }

    // 6.1 to 6.3: one FEC block
    std::vector<cd> fecBlock(size_t i, bool first) {
        const Plp& p = c_.plps[i];
        const auto* lc = dvb::LdpcCode::get(p.shortFrame, p.rate, true);
        const auto* bc = dvb::BchCode::get(p.shortFrame, p.rate, true);
        if (!lc || !bc) fail("no such code");
        std::vector<uint8_t> b = bbframe(i, bc->k(), first), l((size_t)lc->n);
        b.resize((size_t)lc->k);
        bc->encode(b.data());
        lc->encode(b.data(), l.data());
        return map(bitInterleave(l, lc->k, lc->q, p.mod, p.rate, p.shortFrame), p.mod, p.mod == 0 ? 2 : -1, p.rate, p.shortFrame, p.rotation);
    }
    static std::vector<uint8_t> bitInterleave(const std::vector<uint8_t>& l, int k, int q, int mod, int rate, bool sh) {
        const int n = (int)l.size();
        std::vector<uint8_t> u = l;
        if (mod > 0 || rate == dvb::R1_3 || rate == dvb::R2_5)
            for (int s = 0; s < 360; s++) for (int t = 0; t < q; t++) u[(size_t)(k + 360 * t + s)] = l[(size_t)(k + q * s + t)];
        if (mod == 0) return u;
        std::vector<int> tc;
        if (mod == 1) tc = sh ? std::vector<int>{0, 0, 0, 1, 7, 20, 20, 21} : std::vector<int>{0, 0, 2, 4, 4, 5, 7, 7};
        if (mod == 2) tc = sh ? std::vector<int>{0, 0, 0, 2, 2, 2, 3, 3, 3, 6, 7, 7} : std::vector<int>{0, 0, 2, 2, 3, 4, 4, 5, 5, 7, 8, 9};
        if (mod == 3) tc = sh ? std::vector<int>{0, 0, 0, 1, 7, 20, 20, 21} : std::vector<int>{0, 2, 2, 2, 2, 3, 7, 15, 16, 20, 22, 22, 27, 27, 28, 32};
        const int nc = (int)tc.size(), nr = n / nc;
        std::vector<uint8_t> v((size_t)n);
        for (int i = 0; i < n; i++) { const int c = i / nr, r = (i + tc[(size_t)c]) % nr; v[(size_t)(r * nc + c)] = u[(size_t)i]; }
        return v;
    }
    // demultiplexer (table 13 and I.3) and constellation (table 14)
    static std::vector<cd> map(const std::vector<uint8_t>& v, int mod, int, int rate, bool sh, bool rotation) {
        const int m = 2 * (mod + 1);
        const char* e = "01";
        const bool n35 = !sh && rate == dvb::R3_5;
        if (mod == 1) e = rate == dvb::R1_3 ? "60345217" : rate == dvb::R2_5 ? "75403126" : n35 ? "05124736" : "71425360";
        if (mod == 2) e = rate == dvb::R1_3 ? "4205613789ab" : rate == dvb::R2_5 ? "401623587a9b" : n35 ? "276903184b5a" : "b73a62951840";
        if (mod == 3) e = sh ? (rate == dvb::R1_3 ? "40125367" : rate == dvb::R2_5 ? "40512367" : "73152640")
                             : n35 ? "2b34091 8ad7e6f5c" : rate == dvb::R2_3 ? "7290 46d3eaf58cb1" : "f1d38b95a647c2e0";
        std::vector<int> d;
        for (; *e; e++) if (*e != ' ') d.push_back(*e <= '9' ? *e - '0' : *e - 'a' + 10);
        const size_t ns = d.size();
        std::vector<cd> f;
        const double norm[] = {2, 10, 42, 170};
        for (size_t at = 0; at + ns <= v.size(); at += ns) {
            std::vector<int> b(ns);
            for (size_t i = 0; i < ns; i++) b[(size_t)d[i]] = v[at + i];
            for (size_t o = 0; o < ns; o += (size_t)m) {
                double c[2];
                for (int q = 0; q < 2; q++) {  // Gray: the first bit is the sign, the next ones halve what is left
                    int lev = 0;
                    for (int j = m - 2 + q; j >= q + 2; j -= 2) lev = (1 << ((m - j - 2 + q) / 2 + 1)) + (b[o + (size_t)j] ? -1 : 1) * (lev ? lev : 1);
                    if (!lev) lev = 1;
                    c[q] = b[o + (size_t)q] ? -lev : lev;
                }
                f.push_back(cd(c[0], c[1]) / std::sqrt(norm[mod]));
            }
        }
        if (!rotation) return f;
        const double phi[] = {29.0 * M_PI / 180, 16.8 * M_PI / 180, 8.6 * M_PI / 180, std::atan(1.0 / 16)};
        std::vector<cd> g(f.size());
        for (size_t q = 0; q < f.size(); q++) {
            const cd a = f[q] * std::polar(1.0, phi[mod]), z = f[(q + f.size() - 1) % f.size()] * std::polar(1.0, phi[mod]);
            g[q] = cd(a.real(), z.imag());
        }
        return g;
    }

    // 6.4, 6.5: the cells of an interleaving frame
    std::vector<cd> interleavingFrame(size_t i, int blocks) {
        const Plp& p = c_.plps[i];
        const int nc = p.cells();
        int nd = 0;
        while (1 << nd < nc) nd++;
        const char* taps = nd == 11 ? "03" : nd == 12 ? "02" : nd == 13 ? "0146" : nd == 14 ? "014 5 9 b" : "012c";
        std::vector<int> l0;
        std::vector<int> r((size_t)nd - 1, 0);
        for (int j = 0; j < 1 << nd; j++) {
            if (j == 2) r[0] = 1;
            else if (j > 2) {
                int x = 0;
                for (const char* t = taps; *t; t++) if (*t != ' ') x ^= r[(size_t)(*t <= '9' ? *t - '0' : *t - 'a' + 10)];
                r.erase(r.begin()); r.push_back(x);
            }
            int v = (j % 2) << (nd - 1);
            for (int b = 0; b < nd - 1; b++) v += r[(size_t)b] << b;
            if (v < nc) l0.push_back(v);
        }
        const bool ti = p.ilLength > 0;
        const int nti = !ti || p.ilType ? 1 : p.ilLength;
        std::vector<cd> out;
        int done = 0;
        for (int s = 0; s < nti; s++) {
            const int nb = blocks / nti + (s >= nti - blocks % nti ? 1 : 0);
            std::vector<std::vector<cd>> d;
            int k = 0;
            for (int b = 0; b < nb; b++) {
                int sh = nc;
                while (sh >= nc) { sh = 0; for (int j = 0; j < nd; j++) sh += ((k >> j) & 1) << (nd - 1 - j); k++; }
                if (!ti) sh = 0;
                const auto g = fecBlock(i, done++ == 0);
                std::vector<cd> x((size_t)nc);
                for (int q = 0; q < nc; q++) x[(size_t)((l0[(size_t)q] + sh) % nc)] = g[(size_t)q];
                d.push_back(x);
            }
            if (!ti) for (auto& x : d) out.insert(out.end(), x.begin(), x.end());
            else for (int row = 0; row < nc / 5; row++) for (int b = 0; b < nb; b++) for (int col = 0; col < 5; col++)
                out.push_back(d[(size_t)b][(size_t)(col * (nc / 5) + row)]);
        }
        return out;
    }

    // --- 7: L1
    using Bv = std::vector<uint8_t>;
    static void put(Bv& b, uint64_t v, int n) { for (int i = n - 1; i >= 0; i--) b.push_back(v >> i & 1); }
    static void crc(Bv& b) {
        uint32_t r = 0xffffffffu;
        for (uint8_t x : b) { const bool t = (r >> 31) ^ x; r <<= 1; if (t) r ^= 0x04C11DB7u; }
        put(b, r, 32);
    }
    int postInfo() const {
        const int np = (int)c_.plps.size();
        const int dyn = 71 + 48 * np + 8;
        return 35 + 35 + (c_.fefLength ? 34 : 0) + 89 * np + 32 + dyn * (c_.repetition ? 2 : 1) + c_.l1Extension;
    }
    // 7.3.1.2 -> blocks, information bits, sent bits, punctured bits
    void postSize(int& nb, int& ksig, int& npost, int& npunc) const {
        const int eta = c_.l1Mod == 0 ? 1 : 2 * c_.l1Mod, k = postInfo() + 32;
        nb = (int)std::ceil(k / 7032.0);
        ksig = (int)std::ceil(k / (double)nb);
        const int m = np2_ == 1 ? 2 * eta : np2_ * eta;
        const int t = std::max(m - 1, (int)std::floor(6.0 * (7032 - ksig) / 5));
        const int nt = ksig + 168 + 9000 - t;
        npost = (int)std::ceil(nt / (double)m) * m;
        npunc = t - (npost - nt);
    }
    int postCells() const { int a, b, c, d; postSize(a, b, c, d); return a * c / (c_.l1Mod == 0 ? 1 : 2 * c_.l1Mod); }

    static Bv shorten(const Bv& info, int kbch, int rate, const std::vector<int>& pad, const std::vector<int>& pun, int npunc) {
        const auto* lc = dvb::LdpcCode::get(true, rate, true);
        const auto* bc = dvb::BchCode::get(true, rate, true);
        const int ng = lc->k / 360, ksig = (int)info.size();
        std::vector<int> role((size_t)kbch, 1);
        const int npad = ksig <= 360 ? ng - 1 : (kbch - ksig) / 360;
        auto size = [&](int g) { return g == ng - 1 ? 192 : 360; };
        int zeros = 0;
        for (int j = 0; j < npad; j++) for (int x = 0; x < size(pad[(size_t)j]); x++) { role[(size_t)(pad[(size_t)j] * 360 + x)] = 0; zeros++; }
        const int g = pad[(size_t)npad], rest = kbch - ksig - zeros;
        for (int x = 0; x < rest; x++) role[(size_t)(g * 360 + size(g) - 1 - x)] = 0;
        Bv b((size_t)lc->k, 0), l((size_t)lc->n), out;
        size_t at = 0;
        for (int x = 0; x < kbch; x++) if (role[(size_t)x]) b[(size_t)x] = info[at++];
        if (at != info.size()) fail("L1 shortening");
        bc->encode(b.data());
        lc->encode(b.data(), l.data());
        for (int x = 0; x < kbch; x++) if (role[(size_t)x]) out.push_back(l[(size_t)x]);
        for (int x = kbch; x < lc->k; x++) out.push_back(l[(size_t)x]);
        std::vector<int> gone((size_t)(lc->n - lc->k), 0);
        const int full = npunc / 360;
        for (int j = 0; j < full; j++) for (int s = 0; s < 360; s++) gone[(size_t)(pun[(size_t)j] + lc->q * s)] = 1;
        for (int s = 0; s < npunc - 360 * full; s++) gone[(size_t)(pun[(size_t)full] + lc->q * s)] = 1;
        for (int x = 0; x < lc->n - lc->k; x++) if (!gone[(size_t)x]) out.push_back(l[(size_t)(lc->k + x)]);
        return out;
    }

    void l1(int idx, const std::vector<int>& start, const std::vector<int>& blocks, int iv, int t2, int nidx, const std::vector<int>& nstart,
            const std::vector<int>& nblocks, int niv, int nt2, std::vector<cd>& pre, std::vector<cd>& post) {
        Bv a;
        const int s1 = c_.lite ? 3 : 0;
        put(a, 0, 8); put(a, c_.ext, 1); put(a, (uint64_t)s1, 3); put(a, (uint64_t)s2(), 4); put(a, c_.repetition, 1);
        put(a, (uint64_t)c_.gi, 3); put(a, c_.tr ? 2 : 0, 4); put(a, (uint64_t)c_.l1Mod, 4); put(a, 0, 2); put(a, 0, 2);
        put(a, (uint64_t)postCells(), 18); put(a, (uint64_t)postInfo(), 18); put(a, (uint64_t)c_.pp - 1, 4); put(a, 0, 8);
        put(a, (uint64_t)c_.cellId, 16); put(a, (uint64_t)c_.networkId, 16); put(a, (uint64_t)c_.systemId, 16);
        put(a, (uint64_t)c_.t2Frames, 8); put(a, (uint64_t)(c_.lf - np2_), 12); put(a, 0, 3); put(a, c_.l1Extension > 0, 1);
        put(a, 1, 3); put(a, 0, 3); put(a, (uint64_t)c_.version, 4); put(a, c_.scrambled, 1); put(a, 0, 1); put(a, 0, 4);
        crc(a);
        if (a.size() != 200) fail("L1-pre size");
        const Bv pc = shorten(a, 3072, dvb::R1_4, {7, 3, 6, 5, 2, 4, 1, 8, 0},
            {27, 13, 29, 32, 5, 0, 11, 21, 33, 20, 25, 28, 18, 35, 8, 3, 9, 31, 22, 24, 7, 14, 17, 4, 2, 26, 16, 34, 19, 10, 12, 23, 1, 6, 30, 15}, 11488);
        if (pc.size() != 1840) fail("L1-pre cells");
        for (uint8_t v : pc) pre.push_back(1.0 - 2.0 * v);

        Bv b;
        put(b, (uint64_t)c_.subSlices, 15); put(b, c_.plps.size(), 8); put(b, 0, 4); put(b, 0, 8);
        put(b, 0, 3); put(b, 474000000, 32);
        if (c_.fefLength) { put(b, 0, 4); put(b, (uint64_t)c_.fefLength & 0x3fffff, 22); put(b, (uint64_t)c_.fefInterval, 8); }
        for (const Plp& p : c_.plps) {
            static const int cod[] = {0, 6, 7, 0, 1, 2, 3, 4, 5};
            put(b, (uint64_t)p.id, 8); put(b, (uint64_t)p.type, 3); put(b, 3, 5); put(b, 0, 1); put(b, 0, 3); put(b, (uint64_t)p.first, 8);
            put(b, (uint64_t)p.group, 8); put(b, (uint64_t)cod[p.rate], 3); put(b, (uint64_t)p.mod, 3); put(b, p.rotation, 1);
            put(b, p.shortFrame ? 0 : 1, 2); put(b, (uint64_t)p.blocks, 10); put(b, (uint64_t)p.interval, 8); put(b, (uint64_t)p.ilLength, 8);
            put(b, (uint64_t)p.ilType, 1); put(b, 0, 1); put(b, 0, 1); put(b, 0, 11); put(b, p.hem ? 2 : 1, 2); put(b, 0, 1); put(b, 0, 1);
        }
        put(b, (uint64_t)c_.fefLength >> 22, 2); put(b, 0, 30);
        auto dyn = [&](int f, const std::vector<int>& st, const std::vector<int>& bl, int i, int t) {
            put(b, (uint64_t)f, 8); put(b, (uint64_t)i, 22); put(b, (uint64_t)t, 22); put(b, 0, 8); put(b, 0, 3); put(b, 0, 8);
            for (size_t j = 0; j < c_.plps.size(); j++) { put(b, (uint64_t)c_.plps[j].id, 8); put(b, (uint64_t)st[j], 22); put(b, (uint64_t)bl[j], 10); put(b, 0, 8); }
            put(b, 0, 8);
        };
        dyn(idx, start, blocks, iv, t2);
        if (c_.repetition) dyn(nidx, nstart, nblocks, niv, nt2);
        if (c_.l1Extension) { put(b, 255, 8); put(b, (uint64_t)c_.l1Extension - 24, 16); for (int i = 24; i < c_.l1Extension; i++) put(b, i % 3 == 0, 1); }
        if ((int)b.size() != postInfo()) fail("L1-post size");
        crc(b);
        int nb, ksig, npost, npunc;
        postSize(nb, ksig, npost, npunc);
        b.resize((size_t)(nb * ksig), 0);
        static const std::vector<int> pads[3] = {{18, 17, 16, 15, 14, 13, 12, 11, 4, 10, 9, 8, 3, 2, 7, 6, 5, 1, 19, 0},
            {18, 17, 16, 15, 14, 13, 12, 11, 4, 10, 9, 8, 7, 3, 2, 1, 6, 5, 19, 0}, {18, 17, 16, 4, 15, 14, 13, 12, 3, 11, 10, 9, 2, 8, 7, 1, 6, 5, 19, 0}};
        static const std::vector<int> puns[3] = {{6, 4, 18, 9, 13, 8, 15, 20, 5, 17, 2, 24, 10, 22, 12, 3, 16, 23, 1, 14, 0, 21, 19, 7, 11},
            {6, 4, 13, 9, 18, 8, 15, 20, 5, 17, 2, 22, 24, 7, 12, 1, 16, 23, 14, 0, 21, 10, 19, 11, 3},
            {6, 15, 13, 10, 3, 17, 21, 8, 5, 19, 2, 23, 16, 24, 7, 18, 1, 12, 20, 0, 4, 14, 9, 11, 22}};
        const size_t set = c_.l1Mod < 2 ? 0 : (size_t)c_.l1Mod - 1;
        for (int i = 0; i < nb; i++) {
            Bv part(b.begin() + i * ksig, b.begin() + (i + 1) * ksig);
            if (c_.scrambled) { Prbs15 r(kBb); for (auto& v : part) v ^= (uint8_t)r.next(); }
            Bv s = shorten(part, 7032, dvb::R1_2, pads[set], puns[set], npunc);
            if ((int)s.size() != npost) fail("L1-post cells");
            if (c_.l1Mod == 0) { for (uint8_t v : s) post.push_back(1.0 - 2.0 * v); continue; }
            if (c_.l1Mod > 1) {
                const int nc = 4 * c_.l1Mod, nr = npost / nc;
                Bv v((size_t)npost);
                for (int x = 0; x < npost; x++) v[(size_t)(x % nr * nc + x / nr)] = s[(size_t)x];
                s = v;
            }
            const auto f = map(s, c_.l1Mod - 1, 0, dvb::R1_2, true, false);
            post.insert(post.end(), f.begin(), f.end());
        }
    }

    Config c_;
    int n_, g_, kx_, kt_, np2_, dx_, dy_;
    bool fc_;
    std::vector<int> w_;
    int frame_ = 0;
    std::vector<State> st_;
    mutable std::map<int, std::vector<double>> kinds_;
    mutable std::vector<uint8_t> cp_;
    std::map<int, std::vector<int>> perm_;
    std::mt19937 noise_;
};

// ---- the way to the receiver ----------------------------------------------------------------------

struct Path { double delay; cd gain; double hz = 0; };  // delay in elementary samples

struct Channel {
    double fe = 64e6 / 7, fs = 10e6;
    double ppm = 0, hz = 0;        // receiver clock slow by ppm: more samples of the signal per its second
    double cn = 100;               // dB, noise in the signal's bandwidth (carriers used)
    double occupied = 0.85;        // of fe
    std::vector<Path> paths{{0, 1}};
    double rms = 0.25;             // of the converter's full scale
    unsigned seed = 1;
};

// Elementary samples in, samples at fs out. Continuous over calls.
class Air {
public:
    explicit Air(const Channel& c) : c_(c), rng_(c.seed) {
        const int P = kPhases;
        for (int p = 0; p <= P; p++) for (int t = 0; t < kTaps; t++) {
            const double x = t - (kTaps / 2 - 1) - (double)p / P;
            const double s = std::abs(x) < 1e-9 ? 1 : std::sin(M_PI * x) / (M_PI * x);
            const double y = x / (kTaps / 2);
            h_.push_back((float)(std::abs(y) >= 1 ? 0 : s * (0.42 + 0.5 * std::cos(M_PI * y) + 0.08 * std::cos(2 * M_PI * y))));
        }
        hist_.assign(kTaps + kBack, cf(0));
        pos_ = kBack;
        double p = 0;
        for (auto& a : c.paths) p += std::norm(a.gain);
        power_ = p;
    }
    void run(const std::vector<cf>& in, std::vector<cf>& out) {
        hist_.insert(hist_.end(), in.begin(), in.end());
        const double step = c_.fe / c_.fs * (1 + c_.ppm * 1e-6);
        const double sigma = std::sqrt(power_ * std::pow(10, -c_.cn / 10) * (c_.fs / (c_.fe * c_.occupied)) / 2);
        std::normal_distribution<float> nd(0, (float)sigma);
        while (pos_ + kTaps < (double)hist_.size()) {
            cd v = 0;
            for (auto& a : c_.paths) {
                const double x = pos_ - a.delay;
                const size_t i = (size_t)x;
                const float* h = &h_[(size_t)std::lround((x - (double)i) * kPhases) * kTaps];
                float re = 0, im = 0;
                const cf* z = &hist_[i - (kTaps / 2 - 1)];
                for (int t = 0; t < kTaps; t++) { re += h[t] * z[t].real(); im += h[t] * z[t].imag(); }
                v += cd(re, im) * a.gain * (a.hz ? std::polar(1.0, 2 * M_PI * a.hz * n_ / c_.fs) : cd(1));
            }
            if (c_.hz) v *= std::polar(1.0, std::fmod(2 * M_PI * c_.hz / c_.fs * n_, 2 * M_PI));
            out.push_back(cf((float)v.real() + nd(rng_), (float)v.imag() + nd(rng_)));
            n_ += 1;
            pos_ += step;
        }
        const size_t drop = (size_t)pos_ - kBack;
        hist_.erase(hist_.begin(), hist_.begin() + (long)drop);
        pos_ -= (double)drop;
    }
    // to the converter's eight bits
    void bytes(const std::vector<cf>& in, std::vector<uint8_t>& out) const {
        const double s = 128 * c_.rms / std::sqrt(power_ * (1 + std::pow(10, -c_.cn / 10) * c_.fs / (c_.fe * c_.occupied)) / 2);
        for (cf z : in) for (float v : {z.real(), z.imag()})
            out.push_back((uint8_t)std::clamp((int)std::lround(127.5 + v * s), 0, 255));
    }
private:
    static constexpr int kTaps = 48, kPhases = 2048, kBack = 12000;
    Channel c_;
    std::mt19937 rng_;
    std::vector<float> h_;
    std::vector<cf> hist_;
    double pos_ = 0, n_ = 0, power_ = 1;
};

}  // namespace t2tx
