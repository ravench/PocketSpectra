// SPDX-License-Identifier: GPL-3.0-or-later
// JS8: the transmissions of tests/js8/vectors.txt (made with the source code of JS8Call, so the
// receiver is not checked against a transmitter of its own) through the decoder and the app's receive path.
// Usage: js8_test part vectors.txt
#include "ft8_path.h"
#include "js8.h"
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>

struct Frame { int speed, bits; std::string frame, tones; };
static int fails = 0;
static void check(bool ok, const std::string& what) {
    printf("   %s %s\n", ok ? "OK  " : "FAIL", what.c_str());
    if (!ok) fails++;
}

static std::vector<Frame> load(const char* path) {
    std::vector<Frame> v;
    std::ifstream f(path);
    for (std::string l; std::getline(f, l);) {
        if (l.empty() || l[0] == '#') continue;
        std::stringstream s(l);
        std::string part[4];
        for (auto& p : part) std::getline(s, p, '|');
        v.push_back({atoi(part[0].c_str()), atoi(part[1].c_str()), part[2], part[3]});
    }
    return v;
}

static const js8::Speed& speedOf(int id) {
    for (const auto& s : js8::kSpeed) if (s.id == id) return s;
    abort();
}

static std::vector<Frame> of(const std::vector<Frame>& all, int speed) {
    std::vector<Frame> v;
    for (const Frame& f : all) if (f.speed == speed) v.push_back(f);
    return v;
}

// One slot at 12 kHz: noise of 1 per sample, one frame with [snr] in 2500 Hz, [dt] s late.
static std::vector<float> slotAudio(const js8::Speed& sp, const Frame* f, double snr, double dt, double f0, std::mt19937& rng) {
    std::vector<float> a((size_t)(sp.slotMs * 12));
    std::normal_distribution<float> nd(0, 1);
    for (float& x : a) x = nd(rng);
    if (!f) return a;
    const double amp = std::sqrt(2 * std::pow(10, snr / 10) * 2500 / 6000);
    const long at = std::lround(((js8::kLeadMs + sp.startMs) / 1000.0 + dt) * js8::kRate);
    double ph = 0;
    for (long i = 0; i < (long)js8::kSymbols * sp.symbol; i++) {
        ph += 2 * M_PI * (f0 / js8::kRate + (double)(f->tones[(size_t)(i / sp.symbol)] - '0') / sp.symbol);
        if (at + i >= 0 && at + i < (long)a.size()) a[(size_t)(at + i)] += (float)(amp * std::sin(ph));
    }
    return a;
}

static const char* kName[] = {"Normal", "Fast", "Turbo", "", "Slow"};

static int partFrames(const std::vector<Frame>& all) {
    printf("== js8: every frame, 20 dB down to -10 dB, up to 0.4 s off\n");
    std::mt19937 rng(1);
    std::uniform_real_distribution<double> u(0, 1);
    for (const auto& sp : js8::kSpeed) {
        const auto v = of(all, sp.id);
        int ok = 0, other = 0, n = 0;
        double dSnr = 0, dT = 0, dF = 0;
        const double snrs[] = {20, 0, -10};
        for (const Frame& f : v) {
            const double snr = snrs[n % 3], dt = u(rng) * 0.8 - 0.4, f0 = 300 + u(rng) * 2400;
            const auto a = slotAudio(sp, &f, snr, dt, f0, rng);
            n++;
            for (const auto& d : js8::decode(sp, a.data(), a.size())) {
                if (d.frame != f.frame || d.bits != f.bits) { other++; continue; }
                ok++;
                if (snr < 10) dSnr = std::max(dSnr, std::abs(d.snr - snr));  // strong ones raise the noise beside them
                dT = std::max(dT, std::abs(d.dt - dt));
                dF = std::max(dF, std::abs(d.freq - f0));
            }
        }
        char s[200];
        snprintf(s, sizeof s, "%s: %d of %d, others %d; off by up to %.1f dB, %.3f s, %.2f Hz", kName[sp.id], ok, n, other, dSnr, dT, dF);
        check(n > 0 && ok == n && other == 0 && dSnr < 2 && dT < 0.02 && dF < 1.5, s);
    }
    return 0;
}

static void partNoise(const std::vector<Frame>& all) {
    printf("== js8: noise\n");
    std::mt19937 rng(2);
    std::uniform_real_distribution<double> u(0, 1);
    // SNR in 2500 Hz at which nearly every frame has to come through, and two more to look at
    const double good[] = {-18, -16, -13, 0, -21};
    for (const auto& sp : js8::kSpeed) {
        const auto v = of(all, sp.id);
        for (int less = 0; less < 3; less++) {
            const double snr = good[sp.id] - less;
            const int n = 24;
            int ok = 0, other = 0;
            for (int k = 0; k < n; k++) {
                const Frame& f = v[(size_t)k % v.size()];
                const auto a = slotAudio(sp, &f, snr, u(rng) * 0.6 - 0.3, 500 + u(rng) * 1800, rng);
                for (const auto& d : js8::decode(sp, a.data(), a.size())) (d.frame == f.frame ? ok : other)++;
            }
            char s[120];
            snprintf(s, sizeof s, "%s %.0f dB: %d of %d, others %d", kName[sp.id], snr, ok, n, other);
            check(other == 0 && (less > 0 || ok >= n * 9 / 10), s);
        }
    }
}

static void partEmpty() {
    printf("== js8: an empty band\n");
    std::mt19937 rng(3);
    for (const auto& sp : js8::kSpeed) {
        int n = 0, slots = 40;
        for (int k = 0; k < slots; k++) {
            const auto a = slotAudio(sp, nullptr, 0, 0, 0, rng);
            n += (int)js8::decode(sp, a.data(), a.size()).size();
        }
        check(n == 0, std::string(kName[sp.id]) + ": " + std::to_string(n) + " messages in " + std::to_string(slots) + " slots of noise");
    }
    // speech-like: a carrier and steady tones are no message either
    const auto& sp = js8::kSpeed[1];
    auto a = slotAudio(sp, nullptr, 0, 0, 0, rng);
    for (size_t i = 0; i < a.size(); i++) a[i] += 5 * std::sin(0.5 * (double)i) + 3 * std::sin(0.61 * (double)i) * std::sin(0.0007 * (double)i);
    check(js8::decode(sp, a.data(), a.size()).empty(), "carriers");
}

static void partPath(const std::vector<Frame>& all) {
    printf("== js8: a band with all speeds over USB carrier -> AnalogRx -> Ft8Rx\n");
    struct Tx { int64_t slot; Frame f; double f0; };
    const int64_t t0 = 1700000040000;  // full minute
    std::vector<Tx> sent;
    std::vector<cfl> base((size_t)(61 * kBaseRate));
    // every speed: its first two frames in two slots following each other
    for (const auto& sp : js8::kSpeed) {
        const auto v = of(all, sp.id);
        const double f0 = sp.id == 4 ? 600 : sp.id == 0 ? 1000 : sp.id == 1 ? 1400 : 1900;
        for (int k = 0; k < 2; k++) {
            const Frame& f = v[(size_t)k];
            const int64_t slot = (int64_t)k * sp.slotMs;
            sent.push_back({t0 + slot, f, f0});
            const double amp = RadioPath::amp(-6), sps = sp.symbol * 4.0;
            const long at = (long)((slot + sp.startMs) * kBaseRate / 1000);
            double ph = 0;
            for (long i = 0; i < (long)(js8::kSymbols * sps); i++) {
                ph += 2 * M_PI * (f0 / kBaseRate + (f.tones[(size_t)(i / sps)] - '0') / sps);
                if (at + i < (long)base.size()) base[(size_t)(at + i)] += std::polar((float)amp, (float)std::fmod(ph, 2 * M_PI));
            }
        }
    }
    for (int late : {0, 400}) {
        RadioPath p(Ft8Rx::JS8, late != 0);  // the second time at the narrow input of "Fokus"
        int ok = 0, other = 0;
        double slowest = 0;
        std::vector<std::string> heard;
        p.run(base, t0 + late, [&](const Slot& s) {
            slowest = std::max(slowest, s.decodeMs);
            for (const auto& m : s.msgs) {
                bool hit = false;
                heard.push_back(m.text + " " + std::to_string(m.freq) + " " + std::to_string(m.dt));
                for (const Tx& t : sent)
                    if (m.text == std::to_string(t.f.speed) + "|" + std::to_string(t.slot) + "|" + std::to_string(t.f.bits) + "|" + t.f.frame && std::abs(m.freq - t.f0) < 3) hit = true;
                (hit ? ok : other)++;
                if (!hit) printf("        %s\n", m.text.c_str());
            }
        });
        char s[120];
        snprintf(s, sizeof s, "clock %d ms ahead: %d of %d, others %d; slots decoded in up to %.0f ms", late, ok, (int)sent.size(), other, slowest);
        check(ok == (int)sent.size() && other == 0, s);
        if (ok != (int)sent.size()) for (const auto& m : heard) printf("        %s\n", m.c_str());
    }
    // the pump alone: a gap of 1 s inside a slot, then the clock jumps back by a minute
    const Frame f = of(all, 0)[0];
    std::mt19937 rng(4);
    const auto a12 = slotAudio(speedOf(0), &f, 0, 0, 1200, rng);
    std::vector<float> a(a12.size() * 4 + 48000);
    for (size_t i = 0; i < a12.size() * 4; i++) a[i] = 0.05f * (a12[i / 4] * (1 - (float)(i % 4) / 4) + a12[std::min(i / 4 + 1, a12.size() - 1)] * (float)(i % 4) / 4);
    Ft8Rx rx;
    rx.start(Ft8Rx::JS8);
    int got = 0;
    auto play = [&](int64_t start) {
        for (size_t i = 0; i < a.size(); i += 4800) {
            if (i >= 5 * 48000 && i < 6 * 48000) continue;
            if (rx.feed(a.data() + i, 4800, start - js8::kLeadMs + (int64_t)(i + 4800) / 48)) {
                std::vector<Ft8Rx::Message> m;
                rx.decode(m);
                for (const auto& x : m) got += x.text == "0|" + std::to_string(start) + "|" + std::to_string(f.bits) + "|" + f.frame;
            }
        }
    };
    play(t0);
    check(got == 1, "one second lost inside a slot");
    play(t0 - 60000);
    check(got == 2, "clock set back by a minute");
}

int main(int argc, char** argv) {
    if (argc < 3) return 2;
    const auto all = load(argv[2]);
    switch (atoi(argv[1])) {
        case 1: partFrames(all); break;
        case 2: partNoise(all); break;
        case 3: partEmpty(); break;
        default: partPath(all);
    }
    return fails != 0;
}
