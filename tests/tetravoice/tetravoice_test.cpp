// SPDX-License-Identifier: GPL-2.0-or-later
// TETRA speech: own transmitter (OpenACELP's encoder -> channel coding -> bursts -> pi/4-DQPSK with
// noise and frequency offset) -> TetraVoice. Direct Mode, a repeater, a base station with calls in
// several slots, stolen half slots, encrypted calls, noise.
// Optional argument: a file of 16-bit speech at 8 kHz to send instead of the synthetic voice.
#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdio>
#include <functional>
#include <random>
#include <vector>
#include "tetra_voice.h"
#include "tetra_voice_tx.h"

using namespace tetravtx;
static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

struct Out { std::vector<TetraVoice::Event> ev; std::vector<int16_t> pcm; int firsts = 0; double beat = 0, firstS = -1; };
// how much of the voice's three swells a second is in the speech received (about 0.5: all)
static double beat3(const std::vector<int16_t>& s) {
    std::complex<double> c = 0;
    double sum = 0;
    for (size_t i = 0; (i + 1) * 160 <= s.size(); i++) {
        double e = 0;
        for (size_t j = 0; j < 160; j++) e += (double)s[i * 160 + j] * s[i * 160 + j];
        e = std::sqrt(e / 160);
        sum += e;
        c += e * std::polar(1., -2 * M_PI * 3 * (double)i / 50);
    }
    return sum > 0 ? std::abs(c) / sum : 0;
}
static Out run(const std::vector<cf>& x) {
    TetraVoice v;
    Out o;
    size_t at = 0;
    v.setVoiceSink([&](const float* p, bool first) {
        o.firsts += first;
        if (o.firstS < 0) o.firstS = (double)at / 48000;
        for (int i = 0; i < 160; i++) o.pcm.push_back((int16_t)p[i]);
    });
    for (; at < x.size(); at += 1000) v.feed(&x[at], std::min((size_t)1000, x.size() - at));
    o.ev = v.poll();
    o.beat = beat3(o.pcm);
    return o;
}
static int count(const Out& o, TetraVoice::Event::Kind k) { return (int)std::count_if(o.ev.begin(), o.ev.end(), [&](auto& e) { return e.kind == k; }); }
using E = TetraVoice::Event;

int main(int argc, char** argv) {
    std::mt19937 g(5);
    const bool real = argc > 1;
    if (real) if (FILE* f = fopen(argv[1], "rb")) { int16_t s; while (fread(&s, 2, 1, f) == 1) gSpeech.push_back(s); fclose(f); }
    const double beat = real ? -1 : 0.3;
    auto sec = [](const Out& o) { return (double)o.pcm.size() / 8000; };

    // channel coding: both kinds of slot, with errors
    {
        B a(137), b(137);
        int full = 0, half = 0, wrong = 0;
        std::normal_distribution<float> N(0, 0.6f);
        for (int k = 0; k < 200; k++) {
            for (int i = 0; i < 137; i++) { a[(size_t)i] = g() & 1; b[(size_t)i] = g() & 1; }
            uint8_t t[432], x[137], y[137];
            float s[432];
            const uint32_t code = g() & 0x3FFFFFFF;
            tetra::speechEncode(a.data(), b.data(), code, t);
            for (int i = 0; i < 432; i++) s[i] = (t[i] ? 1.f : -1.f) + N(g);
            full += tetra::speechDecode(s, true, code, x, y);
            wrong += tetra::speechDecode(s, true, code ^ 1, x, y);
            tetra::speechEncode(a.data(), nullptr, code, t);
            for (int i = 0; i < 216; i++) s[i] = t[i] ? 1.f : -1.f;
            half += tetra::speechDecode(s, false, code, x, nullptr) && std::equal(a.begin(), a.end(), x);
        }
        CHECK(full >= 195 && half == 200 && wrong <= 6, "Kanalcodierung: ganzer Zeitschlitz bei 4 dB %d/200, halber %d/200, mit falschem Code %d", full, half, wrong);
    }
    const Dm d;
    for (double hz : {0., 600., -600.}) {
        Tx tx; tx.gap(9); dmCall(tx, d, 6); tx.gap(20);
        const Out o = run(channel(tx, 20, hz, g));
        const bool ids = !o.ev.empty() && o.ev[0].direct && o.ev[0].src == d.src && o.ev[0].dst == d.dst && o.ev[0].mcc == 262 && o.ev[0].mnc == 1001;
        CHECK(ids && !o.ev[0].encrypted && count(o, E::Start) == 1 && count(o, E::End) == 1 && o.firsts == 1 && std::fabs(sec(o) - 6) < 0.05 && o.beat > beat,
              "Direktbetrieb, %+.0f Hz: %u an %u, %.1f von 6 s Sprache nach %.2f s, Sprachtakt %.2f", hz, o.ev.empty() ? 0 : o.ev[0].src, o.ev.empty() ? 0 : o.ev[0].dst, sec(o), o.firstS, o.beat);
    }
    for (double snr : {12., 9., 7., 5.}) {
        Tx tx; tx.gap(9); dmCall(tx, d, 6); tx.gap(20);
        const Out o = run(channel(tx, snr, 200, g));
        if (snr >= 9) CHECK(sec(o) > 5.7 && o.beat > beat * 0.7, "Direktbetrieb, %.0f dB: %.1f von 6 s, Sprachtakt %.2f", snr, sec(o), o.beat);
        else printf("        Direktbetrieb, %.0f dB: %.1f von 6 s, Sprachtakt %.2f\n", snr, sec(o), o.beat);
    }
    {
        Tx tx; tx.gap(9); dmCall(tx, d, 5, nullptr, true, false, 12); tx.gap(40);
        const Out o = run(channel(tx, 20, 0, g));
        CHECK(sec(o) > 4.3 && count(o, E::Start) == 1 && count(o, E::End) == 1 && o.beat > beat, "spaet dazu, gestohlene Halbschlitze, Ende ohne Schlusszeichen: %.1f von 5 s", sec(o));
    }
    {
        Dm r; r.repeater = true;
        Tx tx; tx.gap(9); dmCall(tx, r, 5); tx.gap(20);
        const Out o = run(channel(tx, 20, 0, g));
        CHECK(std::fabs(sec(o) - 5) < 0.05 && count(o, E::Start) == 1 && o.beat > beat, "Repeater auf einer Frequenz: jede Sprache einmal (%.1f von 5 s), Sprachtakt %.2f", sec(o), o.beat);
    }
    {
        Dm b; b.src = 77; b.dst = 1;
        Tx tx; tx.gap(9); dmCall(tx, d, 3); tx.gap(4); dmCall(tx, b, 3, nullptr, false, false); tx.gap(40);
        const Out o = run(channel(tx, 20, 0, g));
        std::vector<uint32_t> who;
        for (auto& e : o.ev) if (e.kind == E::Start) who.push_back(e.src);
        CHECK(who == std::vector<uint32_t>({d.src, 77}) && std::fabs(sec(o) - 6) < 0.3, "zwei Stationen nacheinander: %zu Rufe, %.1f von 6 s", who.size(), sec(o));
    }
    for (int enc : {0, 1, 2}) {  // 0: end to end, which Direct Mode does not announce
        std::mt19937 key(9);
        Dm c; c.enc = enc;
        Tx tx; tx.gap(9); dmCall(tx, c, 5, &key); tx.gap(20);
        const Out o = run(channel(tx, 20, 0, g));
        bool said = false;
        for (auto& e : o.ev) said |= e.encrypted;
        CHECK(said && o.pcm.empty() && count(o, E::Start) == 1 && (o.ev[0].src != 0) == (enc != 1), "verschluesselt (%s): gemeldet %s, %.1f s zu hoeren", enc == 0 ? "nicht angekuendigt" : enc == 1 ? "mit Adressen" : "angekuendigt", said ? "ja" : "nein", sec(o));
    }
    {
        Tx tx;
        base(tx, 12, {{2, 4, coded(5), 14}, {3, 5.5, coded(3)}}, g);
        const Out o = run(channel(tx, 20, 300, g));
        CHECK(!o.ev.empty() && !o.ev[0].direct && o.ev[0].slot == 2 && o.ev[0].mcc == 262 && o.ev[0].mnc == 2003 && std::fabs(sec(o) - 5) < 0.3 && count(o, E::Start) == 1 && count(o, E::End) == 1 && o.beat > beat,
              "Basisstation: Zeitschlitz %d, %.1f von 5 s Sprache, der zweite Ruf daneben nicht, Sprachtakt %.2f", o.ev.empty() ? 0 : o.ev[0].slot, sec(o), o.beat);
    }
    {
        std::mt19937 key(3);
        Tx tx;
        base(tx, 12, {{4, 4, coded(5, &key)}, {3, 9.7, coded(2)}}, g);
        const Out o = run(channel(tx, 20, 0, g));
        CHECK(count(o, E::Start) == 2 && o.ev[0].encrypted && o.ev[0].slot == 4 && o.ev.back().slot == 3 && std::fabs(sec(o) - 2) < 0.3, "Basisstation: verschluesselter Ruf stumm, der naechste offene zu hoeren (%.1f von 2 s)", sec(o));
    }
    {
        Tx tx; base(tx, 25, {}, g);
        const Out o = run(channel(tx, 20, 0, g));
        CHECK(o.ev.empty() && o.pcm.empty(), "Basisstation ohne Ruf, 25 s: nichts gemeldet (%zu)", o.ev.size());
        Tx no; no.gap(18000 / 255 * 25);
        const Out q = run(channel(no, 0, 0, g));
        CHECK(q.ev.empty() && q.pcm.empty(), "25 s Rauschen: nichts gemeldet");
    }
    printf(fails ? "failed: %d\n" : "   TETRA-Sprache OK\n", fails);
    return fails != 0;
}
