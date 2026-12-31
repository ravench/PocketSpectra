// SPDX-License-Identifier: GPL-2.0-or-later
// Own TETRA transmitter with speech, for the tests of TetraVoice and of the automatic voice choice:
// OpenACELP's encoder -> channel coding -> bursts of a Direct Mode radio or a base station -> symbols.
#pragma once
#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdint>
#include <random>
#include <vector>
#include "tetra_dmo.h"
#include "tetra_speech.h"
#include "tetra.h"
extern "C" {
#include "openacelp.h"
}

namespace tetravtx {

using cf = std::complex<float>;
using B = std::vector<uint8_t>;
inline void put(B& b, long v, int n) { for (int i = n - 1; i >= 0; i--) b.push_back((uint8_t)((v >> i) & 1)); }
inline void field(B& b, int from1, const uint8_t* s, int n) { std::copy(s, s + n, b.begin() + from1 - 1); }
inline void field(B& b, int from1, const B& s) { field(b, from1, s.data(), (int)s.size()); }

inline std::vector<int16_t> gSpeech;
// a voice of a gliding pitch and moving formants, louder and softer three times a second
inline std::vector<int16_t> voice(size_t n) {
    std::vector<int16_t> o(n);
    if (!gSpeech.empty()) { for (size_t i = 0; i < n; i++) o[i] = gSpeech[i % gSpeech.size()]; return o; }
    double ph = 0;
    for (size_t i = 0; i < n; i++) {
        const double t = i / 8000.0, f0 = 120 + 20 * std::sin(2 * M_PI * 0.7 * t);
        ph += 2 * M_PI * f0 / 8000;
        double v = 0;
        for (int h = 1; h * f0 < 3500; h++) {
            const double f = h * f0;
            auto bump = [&](double c, double w) { return std::exp(-(f - c) * (f - c) / (w * w)); };
            v += (bump(600 + 200 * std::sin(5 * t), 250) + 0.4 * bump(1700, 300) + 0.15 * bump(2700, 400)) * std::sin(h * ph);
        }
        o[i] = (int16_t)(4000 * (0.5 + 0.5 * std::sin(2 * M_PI * 3 * t)) * v);
    }
    return o;
}
// speech -> frames of 137 bits; crypt: with a key stream over them
inline std::vector<B> coded(double seconds, std::mt19937* crypt = nullptr) {
    const size_t n = (size_t)(seconds * 8000 / 240);
    auto v = voice(n * 240);
    static oa_enc_t e;
    oa_enc_init(&e, &oa_tables_tetra);
    std::vector<B> o(n, B(137));
    for (size_t i = 0; i < n; i++) {
        oa_enc_frame(&e, &v[i * 240], o[i].data());
        if (crypt) for (auto& b : o[i]) b ^= (uint8_t)((*crypt)() & 1);
    }
    return o;
}

inline int dphi(int a, int b) { return a == 0 ? (b == 0 ? 1 : 3) : (b == 1 ? -3 : -1); }
struct Tx {
    std::vector<cf> sym;  // 18 kSym/s, 0 = no carrier
    double ph = 0.4;
    void gap(int slots) { sym.insert(sym.end(), (size_t)slots * 255, cf(0, 0)); }
    void burst(const B& b, int from = 1, int to = 255) {  // symbols from..to of the slot
        for (int j = 1; j <= 255; j++) {
            ph += dphi(b[(size_t)(2 * j - 2)], b[(size_t)(2 * j - 1)]) * M_PI / 4;
            sym.push_back(j >= from && j <= to ? cf(std::polar(1.0, ph)) : cf(0, 0));
        }
    }
};

// ---- Direct Mode (EN 300 396-2 tables 15 and 16, 396-3 tables 21 and 22)
struct Dm { uint32_t src = 2621001, dst = 9; int mcc = 262, mnc = 1001, enc = 0; bool repeater = false; };
inline uint32_t dmCode(const Dm& d) { return (uint32_t)(d.mnc & 0x3F) << 24 | d.src; }
inline B dsb(const Dm& d, int message, int slot, int frame) {
    B s, h, b(510, 0);
    put(s, 12, 4); put(s, 0, 2); put(s, d.repeater ? 1 : 0, 2); put(s, 0, 2); put(s, 0, 2); put(s, slot, 2); put(s, frame, 5);
    put(s, d.enc, 2); put(s, d.enc ? 0x1234567 : 0, 39);
    put(h, 0, 10); put(h, 0, 2); put(h, 0, 2); put(h, 0, 2); put(h, d.dst, 24); put(h, 0, 2); put(h, d.src, 24);
    put(h, d.mcc, 10); put(h, d.mnc, 14); put(h, message, 5);
    h.resize(124, 0);
    field(b, 1, TetraDmoDetector::kP3, 12);
    for (int i = 15; i <= 94; i++) b[(size_t)i - 1] = i < 23 || i > 86;
    field(b, 95, TetraDecoder::encodeBlock(s, 0));
    field(b, 215, TetraDecoder::kSyncSeq, 38);
    field(b, 253, TetraDecoder::encodeBlock(h, 0));
    return b;
}
inline B dnb(const Dm& d, const B* a, const B& c) {
    B b(510, 0);
    uint8_t t[432];
    field(b, 1, a ? TetraDmoDetector::kP1 : TetraDmoDetector::kP2, 12);
    if (a) {
        tetra::speechEncode(a->data(), c.data(), dmCode(d), t);
        field(b, 15, t, 216);
        field(b, 253, t + 216, 216);
    } else {
        field(b, 15, TetraDecoder::encodeBlock(B(124, 1), dmCode(d)));
        tetra::speechEncode(c.data(), nullptr, dmCode(d), t);
        field(b, 253, t, 216);
    }
    field(b, 231, a ? TetraDecoder::kNormal1 : TetraDecoder::kNormal2, 22);
    return b;
}
// a call: set-up, speech in slot 1 of frames 1-17, OCCUPIED in slot 3 of every sixth frame; lateFrom: the first
// slots not sent (joined late). A repeater sends each speech slot again two slots later. stolen: every so many.
inline void dmCall(Tx& tx, const Dm& d, double seconds, std::mt19937* crypt = nullptr, bool late = false, bool ceased = true, int stolen = 0) {
    const auto v = coded(seconds, crypt);
    const int kEnd = 235;
    if (!late) for (int i = 0; i < 4; i++) tx.burst(dsb(d, 8, i, 17), 1, kEnd);
    size_t f = 0;
    for (int fr = 1; f + 2 <= v.size(); fr = fr % 18 + 1) {
        const bool talk = fr != 18;
        B b(510, 0);
        if (talk) { b = dnb(d, stolen && (f / 2) % (size_t)stolen == 5 ? nullptr : &v[f], v[f + 1]); f += 2; }
        if (talk) tx.burst(b, 1, kEnd); else tx.gap(1);
        tx.gap(1);
        if (fr % 6 == 0) tx.burst(dsb(d, 13, 2, fr), 1, kEnd);
        else if (d.repeater && talk) tx.burst(b, 1, kEnd);
        else tx.gap(1);
        tx.gap(1);
    }
    if (ceased) for (int i = 0; i < 2; i++) tx.burst(dsb(d, 15, i, 1), 1, kEnd);
}

// ---- base station: slot 1 signalling, calls in slots 2-4 (EN 300 392-2 table 9.7)
struct Call { int slot; double from; std::vector<B> v; int stolen = 0; size_t at = 0; };
inline void base(Tx& tx, double seconds, std::vector<Call> calls, std::mt19937& g) {
    const int mcc = 262, mnc = 2003, cc = 11;
    const uint32_t ecc = TetraDecoder::extendedColour(mcc, mnc, cc);
    int fn = 15, mn = 3;
    const int n = (int)(seconds * 18000 / 255);
    for (int s = 0; s < n; s++) {
        const int tn = s % 4 + 1;
        if (s && tn == 1 && ++fn > 18) { fn = 1; mn = mn % 60 + 1; }
        B b(510, 0);
        for (auto& x : b) x = g() & 1;
        field(b, 1, TetraDecoder::kNormal3 + 10, 12);
        auto pdu = [&] { B r; put(r, 0, 2); while (r.size() < 124) r.push_back(g() & 1); return TetraDecoder::encodeBlock(r, ecc); };
        Call* c = nullptr;
        for (auto& x : calls) if (x.slot == tn && s * 255 / 18000.0 >= x.from && x.at + 2 <= x.v.size()) c = &x;
        if (fn == 18 && (mn + tn) % 4 == 3) {
            B y;
            put(y, 3, 4); put(y, cc, 6); put(y, tn - 1, 2); put(y, fn, 5); put(y, mn, 6); put(y, 0, 8);
            put(y, mcc, 10); put(y, mnc, 14); put(y, 2, 2); put(y, 1, 2); put(y, 1, 1);
            for (int i = 15; i <= 94; i++) b[(size_t)i - 1] = i < 23 || i > 86;
            field(b, 95, TetraDecoder::encodeBlock(y, 0));
            field(b, 215, TetraDecoder::kSyncSeq, 38);
            field(b, 283, pdu());
        } else if (c && fn != 18) {
            const bool st = c->stolen && (c->at / 2) % (size_t)c->stolen == 5;
            uint8_t t[432];
            if (st) {
                field(b, 15, pdu());
                tetra::speechEncode(c->v[c->at + 1].data(), nullptr, ecc, t);
                field(b, 283, t, 216);
            } else {
                tetra::speechEncode(c->v[c->at].data(), c->v[c->at + 1].data(), ecc, t);
                field(b, 15, t, 216);
                field(b, 283, t + 216, 216);
            }
            field(b, 245, st ? TetraDecoder::kNormal2 : TetraDecoder::kNormal1, 22);
            c->at += 2;
        } else {
            field(b, 15, pdu());
            field(b, 283, pdu());
            // half of the idle slots as one block over the slot (other coding, random here)
            field(b, 245, s % 2 ? TetraDecoder::kNormal2 : TetraDecoder::kNormal1, 22);
        }
        field(b, 501, TetraDecoder::kNormal3, 10);
        tx.burst(b);
    }
}

inline double rrc(double t) {
    const double a = 0.35;
    if (std::fabs(t) < 1e-9) return 1 - a + 4 * a / M_PI;
    if (std::fabs(std::fabs(t) - 1 / (4 * a)) < 1e-6)
        return a / std::sqrt(2.0) * ((1 + 2 / M_PI) * std::sin(M_PI / (4 * a)) + (1 - 2 / M_PI) * std::cos(M_PI / (4 * a)));
    return (std::sin(M_PI * t * (1 - a)) + 4 * a * t * std::cos(M_PI * t * (1 + a))) / (M_PI * t * (1 - 16 * a * a * t * t));
}
// to 48 kHz with an offset of hz; snr in dB in 18 kHz (while the carrier is on)
inline std::vector<cf> channel(const Tx& tx, double snr, double hz, std::mt19937& g) {
    static std::vector<float> h;  // 8 phases (48 kHz / 18 kSym/s = 8 / 3), 17 symbols
    if (h.empty()) for (int i = 0; i < 17 * 8 * 8; i++) h.push_back((float)rrc((i - 8 * 64) / 64.0));
    const size_t n = tx.sym.size() * 8 / 3;
    std::normal_distribution<float> N(0, (float)std::sqrt(std::pow(10, -snr / 10) * 48 / 18 / 2));
    std::vector<cf> y(n);
    for (size_t i = 0; i < n; i++) {
        const double t = (double)i * 3 / 8;
        const long k = (long)t;
        cf a = 0;
        for (long j = k - 7; j <= k + 8; j++)
            if (j >= 0 && j < (long)tx.sym.size()) a += tx.sym[(size_t)j] * h[(size_t)std::lround((t - (double)j + 8) * 64)];
        y[i] = a * cf(std::polar(1.0, 2 * M_PI * std::fmod(hz * (double)i / 48000, 1.0))) + cf(N(g), N(g));
    }
    return y;
}

}  // namespace tetravtx
