// Shared parts of the DFM / M10 / M20 host tests: a 2-FSK transmitter for half-bit symbols
// (complex baseband with noise given as C/N0), a receiver front end like the app's narrow path
// (decimation, channel filter of a chosen width, FM discriminator) at 48, 96 or 192 kS/s, and
// the frame coding of the Meteomodem sondes.
#pragma once
#include "dsp.h"
#include "sonde_fsk.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <random>
#include <string>

static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

// half-bit symbols: 0 = lower, 1 = higher frequency, 2 = carrier only
typedef std::vector<uint8_t> Symbols;
static const double kTxRate = 192000;

static void add(Symbols& s, const char* bits) { for (; *bits; bits++) if (*bits != ' ') s.push_back(*bits == '1'); }
static void idle(Symbols& s, int n) { s.insert(s.end(), n, 2); }

struct Link {
    double symRate = 2500, dev = 3000, bt = 0.5;  // symbols/s, deviation in Hz, Gaussian shaping
    double ferr = 0;                              // frequency offset in Hz
    bool invert = false;
};

// Complex baseband at kTxRate, carrier power 1, without noise. The frequency is the symbol
// sequence smoothed by a Gaussian (sum of the step responses of the neighbouring symbols).
static std::vector<cf> modulate(const Symbols& s, const Link& l) {
    const double sps = kTxRate / l.symRate, sig = std::sqrt(std::log(2.0)) / (2 * M_PI * l.bt) * std::sqrt(2.0);
    const size_t ns = (size_t)(s.size() * sps);
    std::vector<cf> out(ns);
    double ph = 0;
    for (size_t i = 0; i < ns; i++) {
        const double t = i / sps;
        const long k0 = (long)t;
        double f = 0;
        for (long k = k0 - 3; k <= k0 + 3; k++) {
            if (k < 0 || k >= (long)s.size() || s[k] == 2) continue;
            f += (s[k] ? 1 : -1) * 0.5 * (std::erf((t - k) / sig) - std::erf((t - k - 1) / sig));
        }
        if (l.invert) f = -f;
        ph += 2 * M_PI * (l.ferr + l.dev * f) / kTxRate;
        out[i] = cf((float)std::cos(ph), (float)std::sin(ph));
    }
    return out;
}

// White noise for a carrier to noise density of cn0 dB-Hz.
static std::vector<cf> noisy(const std::vector<cf>& iq, double cn0, unsigned seed = 1) {
    std::mt19937 rng(seed);
    std::normal_distribution<float> nd(0, (float)std::sqrt(kTxRate / std::pow(10.0, cn0 / 10) / 2));
    std::vector<cf> out(iq.size());
    for (size_t i = 0; i < iq.size(); i++) out[i] = iq[i] + cf(nd(rng), nd(rng));
    return out;
}

// Front end: 192 kS/s -> rate, channel filter of the width bw (Hz, both sides together), FM
// discriminator. At 48 kS/s these are the filters of AnalogRx (second decimator with 20 kHz
// cutoff, 127-tap channel filter); the higher rates use the same filter slope.
static std::vector<float> receive(const std::vector<cf>& iq, int rate, double bw, double dc = 0) {
    const int decim = (int)(kTxRate / rate);
    std::vector<cf> mid(iq.size() / decim + 8);
    size_t m = iq.size();
    if (decim > 1) {
        dsp::DecimatorC dec;
        dec.init(decim, 64, 20000.f * 4 / decim, (float)kTxRate);
        m = dec.process(iq.data(), iq.size(), mid.data());
    } else {
        std::copy(iq.begin(), iq.end(), mid.begin());
    }
    std::vector<cf> taps;
    for (float v : dsp::lowpass(127 * 4 / decim, (float)std::min(bw / 2, 0.48 * rate), (float)rate)) taps.emplace_back(v, 0.f);
    dsp::FirCC chan;
    chan.init(taps);
    std::vector<float> out(m);
    cf last(1, 0);
    const float scale = (float)(rate / (2 * M_PI * 10000));  // 1.0 = 10 kHz, as in AnalogRx
    for (size_t i = 0; i < m; i++) {
        const cf x = chan.step(mid[i]);
        out[i] = std::arg(x * std::conj(last)) * scale + (float)dc;
        last = x;
    }
    return out;
}

// Discriminator output of a perfect receiver at the given rate: the symbols as +-1, each sample
// the average over its time. For the tests of the frame logic.
static std::vector<float> ideal(const Symbols& s, double symRate, int rate) {
    const double sps = rate / symRate;
    std::vector<float> out((size_t)(s.size() * sps));
    for (size_t i = 0; i < out.size(); i++) {
        const double a = i / sps, b = (i + 1) / sps;
        double v = 0;
        for (long k = (long)a; k <= (long)b && k < (long)s.size(); k++) {
            const double w = std::min(b, k + 1.0) - std::max(a, (double)k);
            if (s[k] != 2) v += (s[k] ? w : -w);
        }
        out[i] = (float)(v * sps);
    }
    return out;
}

// Discriminator output without a signal: complex noise through the channel filter at 48 kS/s.
static std::vector<float> noiseOnly(double seconds, double bw, unsigned seed) {
    const int rate = 48000;
    std::vector<cf> taps;
    for (float v : dsp::lowpass(127, (float)(bw / 2), (float)rate)) taps.emplace_back(v, 0.f);
    dsp::FirCC chan;
    chan.init(taps);
    std::mt19937 rng(seed);
    std::normal_distribution<float> nd(0, 1);
    std::vector<float> out((size_t)(seconds * rate));
    cf last(1, 0);
    for (float& o : out) {
        const cf x = chan.step(cf(nd(rng), nd(rng)));
        o = std::arg(x * std::conj(last)) * (float)(rate / (2 * M_PI * 10000));
        last = x;
    }
    return out;
}

// ---------------------------------------------------------------- Meteomodem M10 / M20
// Sync pattern as documented for the M10; the frame bytes follow in cells of two symbols: every
// cell starts with a change, a 1 changes again in the middle.
static const char* kMeteomodemSync = "11001100110011001010011001001100";

static void meteomodemFrame(Symbols& s, const std::vector<uint8_t>& bytes, int preambleCells = 16) {
    for (int i = 0; i < preambleCells; i++) add(s, i & 1 ? "00" : "11");
    add(s, kMeteomodemSync);
    for (uint8_t b : bytes)
        for (int i = 7; i >= 0; i--) {
            const uint8_t first = !s.back();
            s.push_back(first);
            s.push_back(((b >> i) & 1) ? !first : first);
        }
}

static void put16(uint8_t* p, int v) { p[0] = (uint8_t)(v >> 8); p[1] = (uint8_t)v; }
static void put24(uint8_t* p, int32_t v) { p[0] = (uint8_t)(v >> 16); p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)v; }
static void put32(uint8_t* p, int32_t v) { p[0] = (uint8_t)(v >> 24); put24(p + 1, v); }

// sets the two checksum bytes at the end of a frame whose byte 0 is its length
static void meteomodemSeal(std::vector<uint8_t>& f) {
    const int len = f[0];
    put16(&f[len - 1], meteomodemCheck(f.data(), len - 1));
}
