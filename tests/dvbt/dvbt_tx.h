// SPDX-License-Identifier: GPL-2.0-or-later
// Own DVB-T transmitter for the test, written from EN 300 744 in the order the standard describes it:
// packets, dispersal, RS(204,188), outer interleaver, convolutional code, bit and symbol
// interleavers, constellation, pilots and TPS, OFDM with guard interval.
#pragma once
#include <complex>
#include <cstdint>
#include <deque>
#include <random>
#include <vector>

struct DvbtTx {
    typedef std::complex<double> cd;
    int N, K, G, v, alpha, rate, rateLp;  // rate: 0..4 = 1/2 2/3 3/4 5/6 7/8; alpha 0 = not hierarchical
    int cell;
    bool nul[3] = {false, false, false};
    std::mt19937 rng{1};
    std::vector<std::vector<uint8_t>> sent[2];  // packets of the (high, low priority) streams

    DvbtTx(bool k8, int guard, int bits, int rate_, int alpha_ = 0, int rateLp_ = 0, int cell_ = 0x1234)
        : N(k8 ? 8192 : 2048), K(k8 ? 6817 : 1705), G(N / guard), v(bits), alpha(alpha_), rate(rate_), rateLp(rateLp_), cell(cell_), guardDiv(guard) {
        // RS generator over GF(256), x^8 + x^4 + x^3 + x^2 + 1, roots a^0 .. a^15
        int x = 1;
        for (int i = 0; i < 255; i++) { ex[i] = (uint8_t)x; lg[x] = i; x <<= 1; if (x & 256) x ^= 0x11d; }
        gen.assign(1, 1);
        for (int i = 0; i < 16; i++) {
            std::vector<uint8_t> n(gen.size() + 1, 0);
            for (size_t j = 0; j < gen.size(); j++) { n[j] ^= gen[j]; n[j + 1] ^= mul(gen[j], ex[i]); }
            gen = n;
        }
        // pilot PRBS X^11 + X^2 + 1
        std::deque<int> r(11, 1);
        for (int k = 0; k < K; k++) { const int o = r[10]; w.push_back(o); r.push_front(r[8] ^ r[10]); r.pop_back(); }
        symbolTable();
        for (auto& s : st) { s.fifo.resize(12); for (size_t j = 0; j < 12; j++) s.fifo[j].assign(17 * j, 0); }
        tpsPhase.assign((size_t)K, 1);
    }

    // One OFDM symbol (guard and useful part), mean power 1
    std::vector<cd> symbol() {
        const int nd = N == 8192 ? 6048 : 1512, l = sym % 68;
        std::vector<std::vector<int>> b((size_t)v, std::vector<int>((size_t)nd));  // bit e of the carrier's word, before the bit interleaver
        if (!alpha) {
            static const int map[7][6] = {{}, {}, {0, 1}, {}, {0, 2, 1, 3}, {}, {0, 2, 4, 1, 3, 5}};
            for (int d = 0; d < nd; d++) for (int i = 0; i < v; i++) b[(size_t)map[v][i]][(size_t)d] = coded(0);
        } else {
            for (int d = 0; d < nd; d++) {
                b[0][(size_t)d] = coded(0); b[1][(size_t)d] = coded(0);
                if (v == 4) { b[2][(size_t)d] = coded(1); b[3][(size_t)d] = coded(1); }
                else { b[2][(size_t)d] = coded(1); b[4][(size_t)d] = coded(1); b[3][(size_t)d] = coded(1); b[5][(size_t)d] = coded(1); }
            }
        }
        static const int sh[6] = {0, 63, 105, 42, 21, 84};
        std::vector<int> yp((size_t)nd, 0), y((size_t)nd);
        for (int q = 0; q < nd; q++) for (int e = 0; e < v; e++)
            yp[(size_t)q] |= b[(size_t)e][(size_t)(q / 126 * 126 + (q % 126 + sh[e]) % 126)] << e;
        for (int q = 0; q < nd; q++) { if (l % 2 == 0) y[(size_t)H[(size_t)q]] = yp[(size_t)q]; else y[(size_t)q] = yp[(size_t)H[(size_t)q]]; }
        if (l == 0) tpsWord();
        std::vector<cd> X((size_t)N, 0);
        double pw = 0;
        int at = 0;
        for (int k = 0; k < K; k++) {
            cd c;
            const double pil = 4.0 / 3 * 2 * (0.5 - w[(size_t)k]);
            if (isTps(k)) {
                if (l == 0) tpsPhase[(size_t)k] = 2 * (0.5 - w[(size_t)k]);
                else if (tps[(size_t)l]) tpsPhase[(size_t)k] = -tpsPhase[(size_t)k];
                c = tpsPhase[(size_t)k];
            } else if (isCont(k) || k % 12 == 3 * (l % 4)) c = pil;
            else c = point(y[(size_t)at++]);
            pw += std::norm(c);
            X[(size_t)((k - (K - 1) / 2 + N) % N)] = c;
        }
        fft(X);
        std::vector<cd> o((size_t)(N + G));
        const double g = 1 / std::sqrt(pw);
        for (int i = 0; i < N + G; i++) o[(size_t)i] = X[(size_t)((i - G + N) % N)] * g;
        sym++;
        return o;
    }

private:
    struct Stream { std::vector<std::vector<uint8_t>> fifo; std::deque<uint8_t> bytes, bits; int pkt = 0, br = 0, sr = 0, pi = 0; unsigned prbs = 0; } st[2];
    int guardDiv, sym = 0, frame = 0;
    uint8_t ex[256]; int lg[256];
    std::vector<uint8_t> gen;
    std::vector<int> w, H, tps;
    std::vector<double> tpsPhase;

    uint8_t mul(int a, int b) { return a && b ? ex[(lg[a] + lg[b]) % 255] : 0; }
    static bool isCont(int k) {
        static const int c[] = {0, 48, 54, 87, 141, 156, 192, 201, 255, 279, 282, 333, 432, 450, 483, 525, 531, 618, 636, 714, 759, 765, 780, 804, 873, 888, 918, 939, 942, 969, 984, 1050, 1101, 1107, 1110, 1137, 1140, 1146, 1206, 1269, 1323, 1377, 1491, 1683, 1704};
        if (k == 6816 || k == 1704) return true;
        for (int x : c) if (x < 1704 && k % 1704 == x) return true;
        return false;
    }
    static bool isTps(int k) {
        static const int c[] = {34, 50, 209, 346, 413, 569, 595, 688, 790, 901, 1073, 1219, 1262, 1286, 1469, 1594, 1687};
        for (int x : c) if (k % 1704 == x && k != 6816) return true;
        return false;
    }
    void packet(int s) {
        auto& q = st[s];
        std::vector<uint8_t> p(188);
        p[0] = 0x47; p[1] = (uint8_t)(s ? 0x02 : 0x01); p[2] = 0; p[3] = (uint8_t)(0x10 | (sent[s].size() & 15));
        for (int i = 4; i < 188; i++) p[(size_t)i] = (uint8_t)rng();
        sent[s].push_back(p);
        if (q.pkt == 0) { p[0] = 0xb8; q.prbs = 0; const char* i = "100101010000000"; for (int j = 0; j < 15; j++) q.prbs |= (unsigned)(i[j] - '0') << j; }
        auto next = [&] { int x = 0; for (int i = 0; i < 8; i++) { const unsigned o = (q.prbs >> 13 ^ q.prbs >> 14) & 1; x = x << 1 | (int)o; q.prbs = (q.prbs << 1 | o) & 0x7fff; } return x; };
        if (q.pkt) next();  // the sync bytes stay, the sequence runs on
        for (int i = 1; i < 188; i++) p[(size_t)i] ^= (uint8_t)next();
        q.pkt = (q.pkt + 1) % 8;
        std::vector<uint8_t> r = p;
        r.resize(204, 0);
        for (int i = 0; i < 188; i++) if (const uint8_t f = r[(size_t)i]) for (int j = 1; j <= 16; j++) r[(size_t)(i + j)] ^= mul(f, gen[(size_t)j]);
        p.insert(p.end(), r.begin() + 188, r.end());
        for (uint8_t b : p) {
            auto& f = q.fifo[(size_t)q.br];
            q.br = (q.br + 1) % 12;
            if (f.empty()) q.bytes.push_back(b);
            else { q.bytes.push_back(f.front()); f.erase(f.begin()); f.push_back(b); }
        }
    }
    int coded(int s) {
        static const char* pat[5] = {"XY", "XYY", "XYYX", "XYYXYX", "XYYYYXYX"};
        static const char* idx[5] = {"11", "112", "1123", "112345", "11234567"};
        static const int per[5] = {1, 2, 3, 5, 7};
        auto& q = st[s];
        if (q.bits.empty()) {
            const int r = s ? rateLp : rate;
            int X[8], Y[8];
            for (int i = 1; i <= per[r]; i++) {
                if (q.pi == 0) { if (q.bytes.empty()) packet(s); }
                const int in = q.bytes.front() >> (7 - q.pi) & 1;
                if (++q.pi == 8) { q.pi = 0; q.bytes.pop_front(); }
                const int reg = in << 6 | q.sr;  // newest bit in the highest place
                X[i] = __builtin_parity((unsigned)(reg & 0171)); Y[i] = __builtin_parity((unsigned)(reg & 0133));
                q.sr = reg >> 1;
            }
            for (int i = 0; pat[r][i]; i++) q.bits.push_back((uint8_t)(pat[r][i] == 'X' ? X[idx[r][i] - '0'] : Y[idx[r][i] - '0']));
        }
        const int b = q.bits.front();
        q.bits.pop_front();
        return b;
    }
    void symbolTable() {
        const bool k8 = N == 8192;
        const int Nr = k8 ? 13 : 11, nd = k8 ? 6048 : 1512;
        // table 13/14 of the standard: R' bit positions from the highest to 0 and where they go
        static const int p2[] = {0, 7, 5, 1, 8, 2, 6, 9, 3, 4}, p8[] = {5, 11, 3, 0, 10, 8, 6, 9, 2, 4, 1, 7};
        std::vector<int> R((size_t)(Nr - 1), 0);
        for (int i = 0; i < 1 << Nr; i++) {
            if (i == 2) R[0] = 1;
            if (i > 2) {
                const int t = k8 ? R[0] ^ R[1] ^ R[4] ^ R[6] : R[0] ^ R[3];
                R.erase(R.begin()); R.push_back(t);
            }
            int h = i % 2 << (Nr - 1);
            for (int j = 0; j < Nr - 1; j++) h += R[(size_t)(Nr - 2 - j)] << (k8 ? p8[j] : p2[j]);
            if (h < nd) H.push_back(h);
        }
    }
    // Gray code: first bit of a direction the sign, then the amplitudes from the outside in
    std::complex<double> point(int word) {
        auto bit = [&](int i) { return word >> i & 1; };
        const double a = alpha ? alpha : 1;
        auto axis = [&](int o) {
            double m = 1;
            if (v == 4) m = bit(2 + o) ? a : a + 2;
            if (v == 6) m = bit(2 + o) ? (bit(4 + o) ? a + 2 : a) : (bit(4 + o) ? a + 4 : a + 6);
            return bit(o) ? -m : m;
        };
        double e = 2;
        if (v == 4) e = a * a + (a + 2) * (a + 2);
        if (v == 6) e = (a * a + (a + 2) * (a + 2) + (a + 4) * (a + 4) + (a + 6) * (a + 6)) / 2;
        return cd(axis(0), axis(1)) / std::sqrt(e);
    }
    void tpsWord() {
        tps.assign(68, 0);
        const char* s = frame % 2 == 0 ? "0011010111101110" : "1100101000010001";
        for (int i = 0; i < 16; i++) tps[(size_t)(1 + i)] = s[i] - '0';
        auto put = [&](int at, int n, int x) { for (int i = 0; i < n; i++) tps[(size_t)(at + i)] = x >> (n - 1 - i) & 1; };
        put(17, 6, 31);
        put(23, 2, frame % 4);
        put(25, 2, v / 2 - 1);
        put(27, 3, alpha == 0 ? 0 : alpha == 1 ? 1 : alpha == 2 ? 2 : 3);
        put(30, 3, rate); put(33, 3, rateLp);
        put(36, 2, guardDiv == 32 ? 0 : guardDiv == 16 ? 1 : guardDiv == 8 ? 2 : 3);
        put(38, 2, N == 8192);
        put(40, 8, frame % 2 == 0 ? cell >> 8 : cell & 255);
        std::vector<int> r(tps.begin() + 1, tps.begin() + 54);
        r.resize(67, 0);
        static const int g[15] = {1, 0, 0, 0, 0, 1, 1, 0, 1, 1, 1, 0, 1, 1, 1};
        for (int i = 0; i < 53; i++) if (r[(size_t)i]) for (int j = 0; j < 15; j++) r[(size_t)(i + j)] ^= g[j];
        for (int i = 0; i < 14; i++) tps[(size_t)(54 + i)] = r[(size_t)(53 + i)];
        frame++;
    }
    static void fft(std::vector<cd>& x) {  // inverse, without scaling
        const size_t n = x.size();
        for (size_t i = 1, j = 0; i < n; i++) { size_t b = n >> 1; for (; j & b; b >>= 1) j ^= b; j ^= b; if (i < j) std::swap(x[i], x[j]); }
        for (size_t len = 2; len <= n; len <<= 1) {
            std::vector<cd> t(len / 2);
            for (size_t i = 0; i < len / 2; i++) t[i] = std::polar(1.0, 2 * M_PI * (double)i / (double)len);
            for (size_t i = 0; i < n; i += len) for (size_t j = 0; j < len / 2; j++) { const cd u = x[i + j], q = x[i + j + len / 2] * t[j]; x[i + j] = u + q; x[i + j + len / 2] = u - q; }
        }
    }
};
