// SPDX-License-Identifier: GPL-2.0-or-later
// FreeDV: codec2's own transmitter -> offset, noise, fading -> 48 kHz audio -> FreedvReceiver.
#include "freedv_rx.h"
#include "analog_rx.h"
#include <chrono>
#include <cmath>
#include <complex>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <random>
extern "C" {
#include "freedv_api.h"
}
static int bad = 0;
static void check(bool ok, const char* what) { printf("   %s   %s\n", ok ? "OK" : "FEHLER", what); if (!ok) bad++; }
static const char* kName[6] = {"1600", "700C", "700D", "700E", "RADE V1", "RADE V2"};
static const char* dataDir = "tests/data";
static constexpr int kModes = 6, kRest = 6;
static const int kApi[4] = {FREEDV_MODE_1600, FREEDV_MODE_700C, FREEDV_MODE_700D, FREEDV_MODE_700E};
static int txPos;
static char nextChar(void*) { static const char t[] = "ON99XX TEST\r"; const char c = t[txPos++ % 12]; return c; }

// speech-like input: a buzz with moving formants (codec2 only needs something voiced)
static std::vector<short> voice(int n) {
    std::vector<short> s((size_t)n);
    double p = 0;
    for (int i = 0; i < n; i++) {
        const double t = i / 8000.0, f0 = 120 + 20 * std::sin(2 * M_PI * 0.7 * t), env = 0.5 + 0.5 * std::sin(2 * M_PI * 3 * t);
        p += 2 * M_PI * f0 / 8000;
        double v = 0;
        for (int h = 1; h < 25; h++) { const double f = h * f0, a = std::exp(-std::pow((f - 600 - 200 * std::sin(5 * t)) / 250, 2)) + 0.4 * std::exp(-std::pow((f - 1700) / 300, 2)); v += a * std::sin(h * p); }
        s[(size_t)i] = (short)(6000 * env * v);
    }
    return s;
}
// complex modem signal at 8 kHz
static std::vector<std::complex<float>> tx(int m, double sec) {
    if (m >= FreedvReceiver::RadeV1) {
        // RADE: recorded from its own transmitter (tests/data, 10 s of the same voice at 16 kHz)
        char p[300];
        snprintf(p, sizeof p, "%s/rade_v%d_8k.cs8", dataDir, m - FreedvReceiver::RadeV1 + 1);
        std::vector<std::complex<float>> o;
        if (FILE* g = fopen(p, "rb")) {
            int8_t q[2];
            while (fread(q, 1, 2, g) == 2) o.push_back({(float)q[0], (float)q[1]});
            fclose(g);
        }
        if (o.empty()) { printf("   FEHLER   %s fehlt\n", p); exit(1); }
        return o;
    }
    struct freedv* f = freedv_open(kApi[m]);
    txPos = 0;
    freedv_set_callback_txt(f, nullptr, nextChar, nullptr);
    const int ns = freedv_get_n_speech_samples(f), nm = freedv_get_n_nom_modem_samples(f);
    auto v = voice((int)(sec * 8000));
    std::vector<std::complex<float>> o;
    std::vector<COMP> b((size_t)nm);
    for (size_t i = 0; i + (size_t)ns <= v.size(); i += (size_t)ns) {
        freedv_comptx(f, b.data(), v.data() + i);
        for (auto& c : b) o.push_back({c.real, c.imag});
    }
    freedv_close(f);
    return o;
}
// snrDb in 3 kHz; fade: two paths 2 ms apart, 1 Hz Doppler spread
static std::vector<float> channel(std::vector<std::complex<float>> x, double snrDb, double offHz, bool fade, unsigned seed) {
    std::mt19937 g(seed);
    std::normal_distribution<float> N(0, 1);
    double p = 0;
    for (auto& c : x) p += std::norm(c);
    p /= (double)x.size();
    if (fade) {
        auto y = x;
        std::complex<float> h[2] = {}, a[2], b[2] = {{N(g), N(g)}, {N(g), N(g)}};
        const int seg = 8000 / 2;
        double e = 0;
        for (size_t i = 0; i < x.size(); i++) {
            if (i % seg == 0) for (int k = 0; k < 2; k++) { a[k] = b[k]; b[k] = {N(g), N(g)}; }
            const float u = 0.5f - 0.5f * std::cos((float)M_PI * (float)(i % seg) / seg);
            for (int k = 0; k < 2; k++) h[k] = a[k] * (1 - u) + b[k] * u;
            y[i] = h[0] * x[i] + (i >= 16 ? h[1] * x[i - 16] : 0.f);
            e += std::norm(y[i]);
        }
        const float s = (float)std::sqrt(p / (e / (double)y.size()));
        for (auto& c : y) c *= s;
        x = y;
    }
    // real noise over 0..4 kHz: power in 3 kHz is 3/4 of it; the real part of x has p / 2
    const double sig = p / 2, sn = std::sqrt(sig / std::pow(10, snrDb / 10) * 4 / 3), scale = 0.1 / std::sqrt(sig + sn * sn);
    std::vector<float> o(x.size() * 6);
    float last = 0;
    for (size_t i = 0; i < x.size(); i++) {
        const float v = (float)(scale * ((x[i] * std::polar(1.f, (float)std::fmod(2 * M_PI * offHz * (double)i / 8000, 2 * M_PI))).real() + sn * N(g)));
        for (int k = 0; k < 6; k++) o[i * 6 + (size_t)k] = last + (v - last) * (float)(k + 1) / 6;
        last = v;
    }
    return o;
}
struct Out { int mode = -1; double share = 0; std::string text; float snr = 0; double firstS = -1, beat = 0; };
// the voice sent swells three times a second: how much of that is in the speech received (0.5: all)
static double beat3(const std::vector<int16_t>& s, int rate) {
    const size_t k = (size_t)rate / 50;
    std::complex<double> c = 0;
    double sum = 0;
    for (size_t i = 0; (i + 1) * k <= s.size(); i++) {
        double e = 0;
        for (size_t j = 0; j < k; j++) e += (double)s[i * k + j] * s[i * k + j];
        e = std::sqrt(e / (double)k);
        sum += e;
        c += e * std::polar(1., -2 * M_PI * 3 * (double)i / 50);
    }
    return sum > 0 ? std::abs(c) / sum : 0;
}
static Out run(const std::vector<float>& a, unsigned mask = 63) {
    FreedvReceiver r;
    r.start(mask);
    Out o;
    std::vector<int16_t> s;
    for (size_t i = 0; i < a.size(); i += 4800) {
        r.feed(a.data() + i, std::min<size_t>(4800, a.size() - i), s);
        auto st = r.state();
        if (st.mode >= 0) { if (o.firstS < 0) o.firstS = (double)i / 48000; o.mode = st.mode; o.snr = st.snrDb; if (!st.text.empty()) o.text = st.text; }
    }
    const int rate = r.wide() ? 16000 : 8000;
    o.beat = beat3(s, rate);
    o.share = (double)s.size() / rate / ((double)a.size() / 48000);
    return o;
}
// the whole way: IQ of the stick at 240 kS/s -> AnalogRx in USB -> FreeDV -> speech at the output
static void receiver(int m) {
    auto x = tx(m, 8);
    double p = 0;
    for (auto& c : x) p += std::norm(c);
    const float amp = (float)(4 / std::sqrt(p / (double)x.size()));  // 4 of 127 steps: a weak signal
    std::mt19937 g(5);
    std::normal_distribution<float> N(0, 2);
    std::vector<uint8_t> iq;
    const int off = 40000;
    std::complex<float> last = 0;
    long n = 0;
    x.resize(x.size() + 8000 * 4);  // then the carrier is gone
    for (auto c : x) {
        for (int k = 0; k < 30; k++, n++) {
            const auto v = (last + (c - last) * ((float)(k + 1) / 30)) * amp * std::polar(1.f, (float)(2 * M_PI * (double)(n * off % 240000) / 240000));
            iq.push_back((uint8_t)std::lround(std::clamp(127.5f + v.real() + N(g), 0.f, 255.f)));
            iq.push_back((uint8_t)std::lround(std::clamp(127.5f + v.imag() + N(g), 0.f, 255.f)));
        }
        last = c;
    }
    AudioOut ao;
    AnalogRx a(ao);
    a.setInputRate(240000);
    a.setDemod(Demod::USB, 2700);
    a.setOffset(off);
    a.setSquelch(-200);
    FreedvReceiver r;
    r.start(63);
    std::vector<int16_t> s;
    int seen = -1;
    size_t speech = 0;
    a.setSsbVoice([&](const float* y, size_t k) {
        r.feed(y, k, s);
        size_t i = 0;
        const size_t fr = r.wide() ? 320 : 160;
        for (; s.size() - i >= fr; i += fr) {
            float f[320];
            for (size_t j = 0; j < fr; j++) f[j] = s[i + j];
            if (r.wide()) a.voicePcm16(f); else a.voicePcm(1, f);
            speech += 160;
        }
        s.erase(s.begin(), s.begin() + (long)i);
        const int w = r.state().mode;
        if (w >= 0) seen = w;
        return w >= 0;
    });
    for (size_t i = 0; i < iq.size(); i += 16384) a.onSamples(iq.data() + i, std::min<size_t>(16384, iq.size() - i));
    char b[200];
    snprintf(b, sizeof b, "%s durch AnalogRx (USB, 240 kS/s): erkannt %s, %.1f s Sprache, %ld Luecken, danach frei %s", kName[m], seen < 0 ? "-" : kName[seen], (double)speech / 8000, a.voiceUnderruns(), r.state().mode < 0 ? "ja" : "nein");
    check(seen == m && speech > 8000 * 5 && a.voiceUnderruns() == 0 && r.state().mode < 0, b);
}
// [0-5]: that mode only, [6]: the rest; without: all. Then the folder of the RADE signals
int main(int argc, char** argv) {
    const int part = argc > 1 ? atoi(argv[1]) : -1;
    if (argc > 2) dataDir = argv[2];
    char b[200];
    for (int m = 0; m < kModes; m++) {
        if (part >= 0 && part != m) continue;
        receiver(m);
        const auto x = tx(m, 12);
        for (double off : m == FreedvReceiver::RadeV2 ? std::vector<double>{0., 25., -25.} : std::vector<double>{0., 40., -40.}) {
            Out o = run(channel(x, 15, off, false, 1));
            snprintf(b, sizeof b, "%s, 15 dB, %+.0f Hz: erkannt %s nach %.1f s, Sprache %.0f %%, SNR %.0f, Text \"%s\", Sprachtakt %.2f", kName[m], off, o.mode < 0 ? "-" : kName[o.mode], o.firstS, 100 * o.share, o.snr, o.text.c_str(), o.beat);
            check(o.mode == m && o.share > 0.75 && o.beat > 0.2, b);
        }
        for (double snr : {8., 4., 2., 0., -2., -4.}) {
            Out o = run(channel(x, snr, 10, false, 2)), q = run(channel(x, snr, 10, true, 3));
            printf("        %s, %+.0f dB: %s %.0f %%; mit Schwund: %s %.0f %%\n", kName[m], snr, o.mode < 0 ? "-" : kName[o.mode], 100 * o.share, q.mode < 0 ? "-" : kName[q.mode], 100 * q.share);
        }
    }
    if (part >= 0 && part != kRest) return bad != 0;
    {
        auto a = channel(tx(FreedvReceiver::M700D, 8), 15, 10, false, 4);
        for (float g : {1e-5f, 8.f}) {
            auto y = a;
            for (float& v : y) v *= g;
            Out o = run(y);
            snprintf(b, sizeof b, "Pegel x %g: erkannt %s, Sprache %.0f %%", g, o.mode < 0 ? "-" : kName[o.mode], 100 * o.share);
            check(o.mode == FreedvReceiver::M700D && o.share > 0.75, b);
        }
        // another station right after: the old mode is let go at once, the new one is found
        FreedvReceiver r;
        r.start(63);
        std::vector<int16_t> s;
        r.feed(a.data(), 48000 * 4, s);
        const bool had = r.state().mode == FreedvReceiver::M700D;
        r.retuned();
        const bool gone = r.state().mode < 0;
        auto c = channel(tx(FreedvReceiver::M1600, 5), 15, 10, false, 5);
        r.feed(c.data(), c.size(), s);
        check(had && gone && r.state().mode == FreedvReceiver::M1600, "Frequenzwechsel: 700D sofort los, dann 1600 erkannt");
        FreedvReceiver q;
        q.start(63);
        std::vector<float> z(48000 * 20);
        std::mt19937 g(9);
        std::normal_distribution<float> N(0, 0.1f);
        for (float& v : z) v = N(g);
        const auto t0 = std::chrono::steady_clock::now();
        q.feed(z.data(), z.size(), s);
        const double t = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
        printf("        alle suchen: %.1f %% eines Kerns\n", 100 * t / 20);
    }
    int wrong = 0;
    for (unsigned s = 0; s < 4; s++) {
        std::vector<std::complex<float>> z(8000 * 30, {1e-4f, 0});
        Out o = run(channel(z, -60, 0, false, 10 + s));
        wrong += o.mode >= 0;
        if (o.mode >= 0) printf("        Rauschen %u: %s nach %.1f s, %.1f %%\n", s, kName[o.mode], o.firstS, 100 * o.share);
    }
    check(wrong == 0, "2 Minuten Rauschen: keine Betriebsart");
    // ordinary SSB speech is none of them
    {
        auto v = voice(8000 * 40);
        std::vector<std::complex<float>> z(v.size());
        for (size_t i = 0; i < v.size(); i++) z[i] = (float)v[i];
        Out o = run(channel(z, 20, 0, false, 20));
        snprintf(b, sizeof b, "40 s Sprache in SSB: keine Betriebsart (%s)", o.mode < 0 ? "-" : kName[o.mode]);
        check(o.mode < 0, b);
    }
    std::vector<float> nan(48000, NAN);
    run(nan);
    check(true, "NaN-Eingang");
    printf("   %s\n", bad ? "FreeDV FEHLER" : "FreeDV OK");
    return bad != 0;
}
