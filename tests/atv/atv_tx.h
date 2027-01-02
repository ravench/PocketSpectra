// SPDX-License-Identifier: GPL-2.0-or-later
// A transmitter for analogue television, for the test only (ITU-R BT.470-6 and BT.1700): 625 lines
// with PAL or 525 lines with NTSC, interlaced or not, a test picture, a sound carrier, FM or AM.
#pragma once
#include <cmath>
#include <complex>
#include <cstdint>
#include <random>
#include <vector>

struct TvTx {
    double fs = 16e6;
    bool l525 = false, colour = true, interlaced = true, invert = false, preemph = true, black = false;
    double clockPpm = 0;        // of the picture's clocks against the receiver
    double fscPpm = 0;          // of the colour carrier alone
    double soundHz = 5.5e6, toneHz = 1000, soundLevel = 0.1;  // of the video's 1 V
    // The test picture: eight bars (white yellow cyan green magenta red blue black, 75 %), under
    // them from 3/4 of the height a grey step, and a white block at the left in the last quarter.
    static void rgb(double x, double y, double* c) {
        static const double b[8][3] = {{1, 1, 1}, {1, 1, 0}, {0, 1, 1}, {0, 1, 0}, {1, 0, 1}, {1, 0, 0}, {0, 0, 1}, {0, 0, 0}};
        if (y < 0.75) { const int k = std::min(7, (int)(x * 8)); for (int i = 0; i < 3; i++) c[i] = 0.75 * b[k][i]; }
        else { const double g = x < 0.25 ? 1.0 : x < 0.5 ? 0.5 : x < 0.75 ? 0.25 : 0.0; c[0] = c[1] = c[2] = g; }
    }
    // The composite signal at time t (s): sync -0.3 (-0.286), black 0, white 0.7 (0.714)
    double cvbs(double t) const {
        const double line = l525 ? 1e6 / (4500000.0 / 286) : 64.0, tt = t * 1e6 * (1 + clockPpm * 1e-6);
        const int n = l525 ? 525 : 625, half = n;  // half lines in a picture: 2 n
        const int64_t hl = (int64_t)std::floor(tt / (line / 2));
        // without interlace: fields of 312 (262) whole lines, all of them first fields
        const int nHalf = interlaced ? 2 * half : 2 * (n / 2);
        const int64_t pic = hl / nHalf;
        const int h = (int)(hl % nHalf);            // half line of the picture, 0 = start of line 1
        const double u = tt - (double)hl * (line / 2);     // us in the half line
        const int L = h / 2 + 1;
        const double sync = l525 ? -0.286 : -0.3, white = l525 ? 0.714 : 0.7;
        // vertical interval: 625: 5 broad, 5 equalising, before them 5; 525: 6, 6, 6
        int vh = -1;  // half line since the interval's start (first equalising pulse)
        const int eq = l525 ? 6 : 5, field2 = n;
        const int start1 = l525 ? 0 : -5, start2 = start1 + field2;
        const int a = h - start1, b = h - start2, c = h - nHalf - start1;
        if (a >= 0 && a < 3 * eq) vh = a;
        else if (interlaced && b >= 0 && b < 3 * eq) vh = b;
        else if (c >= 0 && c < 3 * eq) vh = c;
        if (vh >= 0) {
            const bool broad = vh >= eq && vh < 2 * eq;
            return u < (broad ? line / 2 - 4.7 : 2.35) ? sync : 0;
        }
        const double x = tt - (double)(hl - (h & 1)) * (line / 2);  // us in the line
        if (x < 4.7) return sync;
        const double act = l525 ? 9.4 : 10.5, len = l525 ? 52.6 : 51.95;
        const double fsc = (l525 ? 315e6 / 88 : 4433618.75) * (1 + clockPpm * 1e-6) * (1 + fscPpm * 1e-6), w = 2 * M_PI * fsc * t;
        const int64_t absLine = (pic * nHalf + h) / 2;
        const double sw = l525 ? 1 : (absLine & 1 ? 1 : -1);
        const double b0 = l525 ? 5.3 : 5.6, b1 = b0 + (l525 ? 2.5 : 2.25);
        if (x >= b0 && x < b1) {
            if (!colour) return 0;
            const double A = l525 ? 0.143 : 0.15;
            return l525 ? -A * std::sin(w) : A * M_SQRT1_2 * (-std::sin(w) + sw * std::cos(w));
        }
        const int f1 = 23, f2 = l525 ? 286 : 336, rows = l525 ? 240 : 288;
        int r = -1;
        if (L >= f1 && L < f1 + rows) r = L - f1;
        else if (interlaced && L >= f2 && L < f2 + rows) r = L - f2;
        if (r < 0 || x < act || x >= act + len || black) return 0;
        double k[3];
        rgb((x - act) / len, (r + 0.5) / rows, k);
        const double Y = 0.299 * k[0] + 0.587 * k[1] + 0.114 * k[2];
        double v = Y;
        if (colour) v += 0.493 * (k[2] - Y) * std::sin(w) + sw * 0.877 * (k[0] - Y) * std::cos(w);
        return white * v;
    }
    // n samples of the video from sample at on, limited to 5.5 MHz
    std::vector<double> video(int64_t at, size_t n) const {
        const int nt = 31, H = nt / 2;
        std::vector<double> h(nt), raw(n + nt), y(n);
        double s = 0;
        for (int i = 0; i < nt; i++) {
            const double t = i - H, fc = std::min(0.45, 5.5e6 / fs);
            h[(size_t)i] = (t == 0 ? 2 * fc : std::sin(2 * M_PI * fc * t) / (M_PI * t)) * (0.54 + 0.46 * std::cos(M_PI * t / (H + 1)));
            s += h[(size_t)i];
        }
        for (size_t i = 0; i < raw.size(); i++) raw[i] = cvbs(std::max(0.0, (double)(at + (int64_t)i - H) / fs));
        for (size_t i = 0; i < n; i++) { double a = 0; for (int k = 0; k < nt; k++) a += h[(size_t)k] * raw[i + (size_t)k]; y[i] = a / s; }
        return y;
    }
};

// FM: deviation in Hz per volt of the video (before pre-emphasis, at its neutral frequency's gain
// taken as 1 at low frequencies: -11 dB (625) or -10 dB (525) are in devPerVolt)
struct FmTx {
    TvTx tv;
    double dev = 1.7e6;     // Hz per volt at low frequencies: 6 MHz per volt at the top of the band
    double offHz = 0;
    double ph = 0, sp = 0, x1 = 0, y1 = 0;
    int64_t at = 0;
    std::vector<std::complex<float>> run(size_t n) {
        std::vector<double> v = tv.video(at, n);
        std::vector<std::complex<float>> o(n);
        const double p = 1e6 / std::sqrt(tv.l525 ? 28.58 : 10.21), z = 1e6 / std::sqrt(tv.l525 ? 1.81 : 0.4083);
        const double kp = std::tan(M_PI * p / tv.fs), kz = std::tan(M_PI * z / tv.fs), g = kz / kp;
        const double b0 = g * (1 + kp) / (1 + kz), b1 = g * (kp - 1) / (1 + kz), a1 = (kz - 1) / (1 + kz);
        for (size_t i = 0; i < n; i++) {
            const double t = (double)(at + (int64_t)i) / tv.fs;
            double x = tv.invert ? -v[i] : v[i];
            if (tv.preemph) { const double y = b0 * x + b1 * x1 - a1 * y1; x1 = x; y1 = y; x = y; }
            if (tv.soundHz > 0) {
                sp += 2 * M_PI * (tv.soundHz + 50000 * 0.6 * std::sin(2 * M_PI * tv.toneHz * t)) / tv.fs;
                x += tv.soundLevel * 5 * std::sin(sp);
            }
            ph += 2 * M_PI * (offHz + dev * x) / tv.fs;
            o[i] = std::complex<float>((float)std::cos(ph), (float)std::sin(ph));
        }
        ph = std::fmod(ph, 2 * M_PI);
        at += (int64_t)n;
        return o;
    }
};

// AM, negative modulation: sync 100 %, black 75 %, white 14 % of the carrier; vestigial sideband
// (0.75 MHz below the carrier, gone at 1.25 MHz), a second carrier with the sound, FM, 10 dB below.
struct AmTx {
    TvTx tv;
    double carrierHz = -2.25e6;
    double sp = 0;
    int64_t at = 0;
    std::vector<std::complex<double>> hist;
    std::vector<std::complex<float>> run(size_t n) {
        const int nt = tv.fs > 8e6 ? 95 : 31, H = nt / 2;
        static thread_local std::vector<std::complex<double>> h;
        if ((int)h.size() != nt) {
            h.assign((size_t)nt, {});
            const int G = 4096;
            const double top = tv.fs > 8e6 ? 5.6e6 : 0.45 * tv.fs + 0.7e6;
            for (int i = 0; i < nt; i++) {
                std::complex<double> s{};
                for (int k = -G / 2; k < G / 2; k++) {
                    const double f = (double)k / G * tv.fs;
                    const double g = f < -1.25e6 ? 0 : f < -0.75e6 ? (f + 1.25e6) / 0.5e6 : f < top ? 1 : 0;
                    s += g * std::polar(1.0, 2 * M_PI * (double)k / G * (i - H));
                }
                h[(size_t)i] = s / (double)G * (0.54 + 0.46 * std::cos(M_PI * (i - H) / (H + 1)));
            }
        }
        std::vector<double> v = tv.video(at, n);
        if (hist.empty()) hist.assign((size_t)nt - 1, {0.75, 0});
        for (double x : v) hist.push_back({0.75 - 0.8667 * x, 0});
        std::vector<std::complex<float>> o(n);
        for (size_t i = 0; i < n; i++) {
            std::complex<double> s{};
            for (int k = 0; k < nt; k++) s += h[(size_t)k] * hist[i + (size_t)(nt - 1 - k)];
            const double t = (double)(at + (int64_t)i) / tv.fs;
            if (tv.soundHz > 0 && tv.fs > 8e6) {
                sp += 2 * M_PI * (tv.soundHz + 50000 * 0.6 * std::sin(2 * M_PI * tv.toneHz * t)) / tv.fs;
                s += 0.3 * std::polar(1.0, sp);
            }
            s *= std::polar(1.0, 2 * M_PI * std::fmod(carrierHz * t, 1.0) + 0.7);
            o[i] = std::complex<float>((float)s.real(), (float)s.imag());
        }
        hist.erase(hist.begin(), hist.end() - (nt - 1));
        at += (int64_t)n;
        return o;
    }
};

// The same through a stick: made at five times its rate, then only the stick's band of it
struct AmNarrowTx {
    AmTx tx;
    struct { double fs = 2.4e6; } tv;
    std::vector<std::complex<float>> hist;
    AmNarrowTx() { tx.tv.fs = 12e6; }
    std::vector<std::complex<float>> run(size_t n) {
        const int nt = 81, H = nt / 2;
        if (hist.empty()) hist.assign((size_t)nt - 1, {});
        const auto z = tx.run(5 * n);
        hist.insert(hist.end(), z.begin(), z.end());
        std::vector<std::complex<float>> o(n);
        std::vector<float> h((size_t)nt);
        float s = 0;
        for (int i = 0; i < nt; i++) {
            const double t = i - H, fc = 1.05 / 12;
            s += h[(size_t)i] = (float)((t == 0 ? 2 * fc : std::sin(2 * M_PI * fc * t) / (M_PI * t)) * (0.54 + 0.46 * std::cos(M_PI * t / (H + 1))));
        }
        for (size_t i = 0; i < n; i++) { std::complex<float> a{}; for (int k = 0; k < nt; k++) a += h[(size_t)k] * hist[5 * i + (size_t)k]; o[i] = a / s; }
        hist.erase(hist.begin(), hist.end() - (nt - 1));
        return o;
    }
};
