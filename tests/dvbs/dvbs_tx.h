// SPDX-License-Identifier: GPL-2.0-or-later
// Transmitter for the DVB-S/S2 test: transport stream packets with a running number, both standards'
// error correction and framing, root raised cosine shaping, and a channel with frequency offset, clock
// error, phase noise and white noise, down to the 8 bits of a stick.
#pragma once
#include "dvbs_demod.h"
#include <cmath>
#include <random>

namespace tx {
using dvb::Rate;

// packet k: PID 0x100, its number twice, the rest pseudo random from it
inline void packet(uint32_t k, uint8_t p[188]) {
    p[0] = 0x47; p[1] = 0x01; p[2] = 0x00; p[3] = (uint8_t)(0x10 | (k & 15));
    uint32_t x = k * 2654435761u + 1;
    for (int i = 0; i < 4; i++) p[4 + i] = p[8 + i] = (uint8_t)(k >> (24 - 8 * i));
    for (int i = 12; i < 188; i++) { x ^= x << 13; x ^= x >> 17; x ^= x << 5; p[i] = (uint8_t)x; }
}
inline bool good(const uint8_t* p, uint32_t* k) {
    *k = (uint32_t)p[4] << 24 | (uint32_t)p[5] << 16 | (uint32_t)p[6] << 8 | p[7];
    uint8_t q[188];
    packet(*k, q);
    return !memcmp(p, q, 188);
}

// ---- DVB-S2 --------------------------------------------------------------------------------------
class S2 {
public:
    S2(int modcod, bool sh, bool pilots, int rolloff) : m_(modcod), sh_(sh), pil_(pilots), ro_(rolloff) {}
    uint32_t sent() const { return n_; }
    void frame(std::vector<cf>& out) {
        const auto& mc = dvb::modcod(m_);
        const auto* L = dvb::LdpcCode::get(sh_, mc.rate);
        const auto* B = dvb::BchCode::get(sh_, mc.rate);
        const int kb = B->k(), dfl = kb - 80;
        std::vector<uint8_t> bits((size_t)L->k), code((size_t)L->n);
        uint8_t h[10] = {(uint8_t)(0xf0 | (ro_ == 35 ? 0 : ro_ == 25 ? 1 : 2)), 0, 1504 >> 8, 1504 & 255, (uint8_t)(dfl >> 8), (uint8_t)dfl, 0x47, 0, 0, 0};
        const int syncd = have_ ? have_ : 0;
        h[7] = (uint8_t)(syncd >> 8); h[8] = (uint8_t)syncd;
        h[9] = dvb::crc8(h, 9);
        for (int i = 0; i < 80; i++) bits[(size_t)i] = h[i / 8] >> (7 - i % 8) & 1;
        for (int i = 0; i < dfl; i++) {
            if (!have_) {
                packet(n_++, up_);
                const uint8_t c = dvb::crc8(up_ + 1, 187);
                up_[0] = crc_;
                crc_ = c;
                have_ = 1504;
            }
            const int at = 1504 - have_--;
            bits[(size_t)(80 + i)] = up_[at / 8] >> (7 - at % 8) & 1;
        }
        dvb::bbScramble(bits.data(), kb);
        B->encode(bits.data());
        L->encode(bits.data(), code.data());
        const auto& con = dvb::constellation(mc.bits, mc.rate);
        const size_t b = (size_t)mc.bits, rows = code.size() / b;
        const int pls = m_ << 2 | (sh_ ? 2 : 0) | (pil_ ? 1 : 0);
        header(pls, out);
        size_t g = 0;  // place in the scrambling sequence
        auto put = [&](cf v) { static const cf t[4] = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}}; out.push_back(v * t[gold()[g++]]); };
        for (size_t s = 0; s < rows; s++) {
            if (pil_ && s && s % 1440 == 0) for (int i = 0; i < 36; i++) put({(float)std::sqrt(0.5), (float)std::sqrt(0.5)});
            unsigned v = 0;
            for (size_t k = 0; k < b; k++) {
                // read out of the interleaver's columns; 8PSK 3/5 takes them the other way round
                const size_t c = b == 3 && mc.rate == dvb::R3_5 ? 2 - k : k;
                v = v << 1 | (b == 2 ? code[2 * s + k] : code[c * rows + s]);
            }
            put(con[v]);
        }
    }
private:
    static void header(int pls, std::vector<cf>& out) {
        // the Reed-Muller code written out, unlike the receiver's tables
        const uint32_t sof = 0x18d2e82;
        std::vector<int> b;
        for (int i = 25; i >= 0; i--) b.push_back(sof >> i & 1);
        static const char* scr = "0111000110011101100000111100100101010011010000100010110111111010";
        static const char* g[6] = {"01010101010101010101010101010101", "00110011001100110011001100110011", "00001111000011110000111100001111",
                                   "00000000111111110000000011111111", "00000000000000001111111111111111", "11111111111111111111111111111111"};
        for (int i = 0; i < 32; i++) {
            int y = 0;
            for (int r = 0; r < 6; r++) if (pls >> (6 - r) & 1) y ^= g[r][i] - '0';
            b.push_back(y ^ (scr[2 * i] - '0'));
            b.push_back(y ^ (pls & 1) ^ (scr[2 * i + 1] - '0'));
        }
        const float h = (float)std::sqrt(0.5);
        for (size_t i = 0; i < b.size(); i++) { const float a = b[i] ? -h : h; out.push_back(i % 2 ? cf(-a, a) : cf(a, a)); }
    }
    static const std::vector<uint8_t>& gold() {
        static const auto r = [] {
            std::vector<uint8_t> o;
            uint32_t x = 1, y = 0x3ffff;
            auto par = [](uint32_t v) { return (uint32_t)__builtin_parity(v); };
            for (int i = 0; i < 33282; i++) {
                const uint32_t z = (x ^ y) & 1, w = par(x & 0x8050) ^ par(y & 0xff60);
                o.push_back((uint8_t)(2 * w + z));
                x = x >> 1 | par(x & 0x81) << 17;
                y = y >> 1 | par(y & 0x4a1) << 17;
            }
            return o;
        }();
        return r;
    }
    int m_; bool sh_, pil_; int ro_;
    uint32_t n_ = 0;
    uint8_t up_[188] = {}, crc_ = 0;
    int have_ = 0;
};

// ---- DVB-S ---------------------------------------------------------------------------------------
class S1 {
public:
    explicit S1(int rate) : p_(dvb::puncture(rate)) { for (int i = 0; i < 12; i++) fifo_[i].assign((size_t)(17 * i), 0); }
    uint32_t sent() const { return k_; }
    void packets(int n, std::vector<cf>& out) {
        const float h = (float)std::sqrt(0.5);
        while (n--) {
            uint8_t b[204];
            packet(k_, b);
            const int g = (int)(k_ % 8);
            if (g == 0) { prbs_ = 0b100101010000000; b[0] = 0xb8; }
            // 1 + x^14 + x^15, loaded with 100101010000000; it runs over the sync bytes, but not onto them
            for (int i = g == 0 ? 1 : 0; i < 188; i++) {
                uint8_t v = 0;
                for (int j = 0; j < 8; j++) { const unsigned f = (prbs_ ^ prbs_ >> 1) & 1; prbs_ = prbs_ >> 1 | f << 14; v = (uint8_t)(v << 1 | f); }
                if (i) b[i] ^= v;
            }
            k_++;
            dvb::rs204Encode(b);
            for (int i = 0; i < 204; i++) {
                const int br = i % 12;
                fifo_[br].push_back(b[i]);
                const uint8_t v = fifo_[br].front();
                fifo_[br].erase(fifo_[br].begin());
                for (int j = 7; j >= 0; j--) {
                    sr_ = (sr_ << 1 | (v >> j & 1)) & 127;
                    // newest bit lowest here: 171 and 133 octal read backwards
                    mother_[2 * at_] = (uint8_t)__builtin_parity(sr_ & 0x4f);
                    mother_[2 * at_ + 1] = (uint8_t)__builtin_parity(sr_ & 0x6d);
                    if (++at_ == p_.n) {
                        at_ = 0;
                        for (int c = 0; c < p_.out; c++) {
                            const float s = mother_[p_.pos[c]] ? -h : h;
                            if (half_) out.push_back({i_, s}); else i_ = s;
                            half_ = !half_;
                        }
                    }
                }
            }
        }
    }
private:
    const dvb::Puncture& p_;
    uint32_t k_ = 0;
    unsigned prbs_ = 0, sr_ = 0;
    std::vector<uint8_t> fifo_[12];
    uint8_t mother_[16];
    int at_ = 0;
    bool half_ = false;
    float i_ = 0;
};

// ---- channel -------------------------------------------------------------------------------------
struct Channel {
    double fs = 2.4e6, rs = 333e3, offset = 0, alpha = 0.35;
    double esn0 = 20, ppm = 0, linewidth = 0;
    bool mirror = false;
    float level = 0.25f;   // rms of signal and noise together, full scale 1
    unsigned seed = 7;
};

inline double rrc(double t, double a) {
    if (std::fabs(t) < 1e-9) return 1 + a * (4 / M_PI - 1);
    const double q = 4 * a * t;
    if (std::fabs(std::fabs(q) - 1) < 1e-6) return a / std::sqrt(2.) * ((1 + 2 / M_PI) * std::sin(M_PI / 4 / a) + (1 - 2 / M_PI) * std::cos(M_PI / 4 / a));
    return (std::sin(M_PI * t * (1 - a)) + q * std::cos(M_PI * t * (1 + a))) / (M_PI * t * (1 - q * q));
}

// symbols of mean power 1 -> cu8 samples; the noise density is that of Es/N0 at this symbol rate
inline std::vector<uint8_t> send(const std::vector<cf>& s, const Channel& c) {
    constexpr int kSpan = 10, Q = 256;
    std::vector<float> h((2 * kSpan) * Q + Q + 1);
    for (size_t i = 0; i < h.size(); i++) h[i] = (float)rrc((double)i / Q - kSpan, c.alpha);
    const double sps = c.fs / (c.rs * (1 + c.ppm * 1e-6));
    const size_t n = (size_t)((double)s.size() * sps);
    std::vector<uint8_t> out(2 * n);
    std::mt19937 g(c.seed);
    std::normal_distribution<float> nd;
    // unit symbol energy is sps samples of mean power 1: noise power a sample is N0
    const float sg = (float)std::sqrt(0.5 * sps * std::pow(10, -c.esn0 / 10));
    const float gain = c.level / std::sqrt(1 + 2 * sg * sg);
    const double w = 2 * M_PI * c.offset / c.fs, pn = std::sqrt(2 * M_PI * c.linewidth / c.fs);
    double ph = 0.7;
    for (size_t i = 0; i < n; i++) {
        const double t = (double)i / sps + 0.31;
        const long k0 = (long)std::floor(t);
        cf v = 0;
        for (long k = std::max(0L, k0 - kSpan + 1); k <= std::min((long)s.size() - 1, k0 + kSpan); k++) v += s[(size_t)k] * h[(size_t)std::lrint((t - (double)k + kSpan) * Q)];
        ph += w + (pn > 0 ? pn * nd(g) : 0);
        if (ph > M_PI) ph -= 2 * M_PI; else if (ph < -M_PI) ph += 2 * M_PI;
        v = v * cf((float)std::cos(ph), (float)std::sin(ph)) + cf(sg * nd(g), sg * nd(g));
        if (c.mirror) v = std::conj(v);
        auto q = [&](float x) { return (uint8_t)std::max(0.f, std::min(255.f, std::floor(x * gain * 127.5f + 128))); };
        out[2 * i] = q(v.real()); out[2 * i + 1] = q(v.imag());
    }
    return out;
}
}  // namespace tx
