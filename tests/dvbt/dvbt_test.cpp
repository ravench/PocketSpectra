// SPDX-License-Identifier: GPL-2.0-or-later
// DVB-T: own transmitter (dvbt_tx.h) -> tuning error, clock error, echoes, noise, 8-bit samples -> DvbtRx.
// Every packet handed out is compared with those sent.
#include <chrono>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <map>
#include <string>
#include <time.h>
#include "dvbt_rx.h"
#include "dvbt_tx.h"
using namespace dvb;
typedef std::complex<double> cd;
static int fails = 0;
static double cpu() { timespec t; clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t); return (double)t.tv_sec + 1e-9 * (double)t.tv_nsec; }

struct Case {
    const char* name;
    bool k8; int guard, bits, rate;
    double cn = 40, secs = 0.6, offs = 0, ppm = 0;       // dB in the used band, Hz, clock
    double bw = 8e6, fs = 0;                              // 0: 8/7 of the width
    std::vector<std::pair<double, cd>> echo;              // share of the guard interval, amplitude
    int alpha = 0, rateLp = 0; bool low = false;
    bool mustFail = false;
    double level = 0.25;
    double beside = 0;                                    // the receiver is told the channel is there
};

static bool run(const Case& c, bool check = true) {
    DvbtTx tx(c.k8, c.guard, c.bits, c.rate, c.alpha, c.rateLp);
    const double fe = DvbtRx::elementary(c.bw), fs = c.fs > 0 ? c.fs : fe;
    DvbtRx rx;
    rx.setup(fs, c.bw, c.beside);
    rx.setLowPriority(c.low);
    std::vector<std::vector<uint8_t>> got;
    uint64_t bad = 0;
    rx.onPacket = [&](const uint8_t* p, bool b) { if (b) bad++; else got.emplace_back(p, p + 188); };
    std::mt19937 rng(5);
    std::normal_distribution<double> g(0, 1);
    const double noise = std::sqrt(std::pow(10, -c.cn / 10) * tx.N / tx.K / 2 * fs / fe);
    // resampling with a windowed sinc: what the receiver sees at its own rate and clock
    const double step = fe / fs * (1 + c.ppm * 1e-6);
    std::vector<cd> s;
    double pos = 40, t = 0, first = -1, load = 0;
    const size_t total = (size_t)(c.secs * fs);
    size_t done = 0;
    double ew = 1;
    for (auto& e : c.echo) ew += std::norm(e.second);
    std::vector<uint8_t> out;
    while (done < total) {
        while (s.size() < 60000) { auto y = tx.symbol(); s.insert(s.end(), y.begin(), y.end()); }
        std::vector<cd> e = s;
        for (auto& x : c.echo) { const size_t d = (size_t)std::lround(x.first * tx.G); for (size_t i = d; i < s.size(); i++) e[i] += x.second * s[i - d]; }
        out.clear();
        const double keep = 3000;
        while (pos < (double)s.size() - 40) {
            const int i0 = (int)pos;
            const double fr = pos - i0;
            cd v(0, 0);
            if (fr < 1e-9 && c.ppm == 0 && fs == fe) v = e[(size_t)i0];
            else for (int k = -15; k <= 16; k++) { const double x = k - fr, w = 0.5 + 0.5 * std::cos(M_PI * x / 17); v += e[(size_t)(i0 + k)] * (std::fabs(x) < 1e-12 ? 1.0 : std::sin(M_PI * x) / (M_PI * x)) * w; }
            v = v / std::sqrt(ew) * std::polar(1.0, 2 * M_PI * std::fmod(c.offs * t, 1.0)) + cd(g(rng), g(rng)) * noise;
            t += 1 / fs;
            v *= c.level;
            for (double x : {v.real(), v.imag()}) out.push_back((uint8_t)std::clamp(std::lround(x * 127 + 127.4), 0L, 255L));
            pos += step;
        }
        done += out.size() / 2;
        const double c0 = cpu();
        for (size_t i = 0; i < out.size(); i += 32768) {
            rx.onSamples(&out[i], std::min<size_t>(32768, out.size() - i));
            if (first < 0 && rx.status().stage == 3) first = (double)(done - out.size() / 2 + i / 2) / fs;
        }
        load += cpu() - c0;
        const size_t cut = (size_t)(pos - keep);
        s.erase(s.begin(), s.begin() + (long)cut);
        pos -= (double)cut;
    }
    std::map<std::string, size_t> idx;
    const auto& sent = tx.sent[c.low ? 1 : 0];
    for (size_t i = 0; i < sent.size(); i++) idx[std::string(sent[i].begin(), sent[i].end())] = i;
    size_t right = 0, order = 0, lastI = 0;
    for (auto& p : got) {
        auto it = idx.find(std::string(p.begin(), p.end()));
        if (it == idx.end()) continue;
        right++;
        if (it->second == lastI + 1 || right == 1) order++;
        lastI = it->second;
    }
    const auto st = rx.status();
    const size_t want = first < 0 ? 0 : (size_t)((double)sent.size() * (1 - (first + 0.03 + 12 * 204.0 / (double)sent.size() * c.secs / 12) / c.secs));
    const bool params = st.fft == tx.N && st.guard == c.guard && st.p.bits == c.bits && st.p.hierarchy == c.alpha;
    const bool ok = first >= 0 && params && right == got.size() && order == right && bad == 0 && right > want * 8 / 10 && right > 50;
    const bool offOk = std::fabs(st.offsetHz + c.beside - c.offs) < 30 + 1e-6 * std::fabs(c.offs);
    const bool pass = c.mustFail ? got.empty() : ok && offOk;
    printf("%s %s: %s, %zu Pakete richtig, %zu falsch, %llu nicht korrigierbar, %.0f Bytes/Paket korrigiert, Beginn nach %.0f ms, SNR %.1f dB, Ablage %.0f Hz, Takt %.1f ppm, Echo %.1f us, Last %.0f %%\n",
           !check ? "       " : pass ? "   OK  " : "   FAIL", c.name, st.stage == 3 ? "Bild" : st.stage == 2 ? "TPS" : st.stage == 1 ? "OFDM" : "nichts", right, got.size() - right,
           (unsigned long long)bad, st.packets ? (double)st.corrected / (double)st.packets : 0, first * 1e3, st.snrDb, st.offsetHz, st.clockPpm, st.delayUs, 100 * load / c.secs);
    fflush(stdout);
    if (check && !pass) fails++;
    return ok;
}

int main(int argc, char** argv) {
    const std::string part = argc > 1 ? argv[1] : "modes";
    if (part == "modes") {
        run({.name = "8K 1/4 64QAM 2/3", .k8 = true, .guard = 4, .bits = 6, .rate = 1});
        run({.name = "2K 1/32 QPSK 1/2", .k8 = false, .guard = 32, .bits = 2, .rate = 0});
        run({.name = "2K 1/8 16QAM 3/4", .k8 = false, .guard = 8, .bits = 4, .rate = 2});
        run({.name = "8K 1/16 16QAM 5/6", .k8 = true, .guard = 16, .bits = 4, .rate = 3});
        run({.name = "8K 1/32 64QAM 7/8", .k8 = true, .guard = 32, .bits = 6, .rate = 4});
        run({.name = "8K 1/8 64QAM hierarchisch alpha 2, hohe Prioritaet", .k8 = true, .guard = 8, .bits = 6, .rate = 0, .alpha = 2, .rateLp = 2});
        run({.name = "8K 1/8 64QAM hierarchisch alpha 2, niedrige Prioritaet", .k8 = true, .guard = 8, .bits = 6, .rate = 0, .alpha = 2, .rateLp = 2, .low = true});
    } else if (part == "channel") {
        run({.name = "8K 64QAM 2/3, 97,3 kHz und 80 ppm daneben", .k8 = true, .guard = 8, .bits = 6, .rate = 1, .cn = 25, .offs = 97300, .ppm = 80});
        run({.name = "2K 16QAM 1/2, -61 kHz und -100 ppm", .k8 = false, .guard = 16, .bits = 4, .rate = 0, .cn = 18, .offs = -61000, .ppm = -100});
        run({.name = "8K 64QAM 2/3, Echo -6 dB bei 80 % des Schutzabstands", .k8 = true, .guard = 4, .bits = 6, .rate = 1, .cn = 27, .echo = {{0.8, cd(0.3, 0.4)}}});
        run({.name = "8K 16QAM 1/2, Echo 0,5 dB, Gleichwellennetz", .k8 = true, .guard = 4, .bits = 4, .rate = 0, .cn = 22, .echo = {{0.5, cd(0, 0.944)}}});
        run({.name = "2 MHz breit mit 2,4 MS/s, QPSK 1/2", .k8 = false, .guard = 32, .bits = 2, .rate = 0, .cn = 12, .secs = 1.6, .offs = 9000, .ppm = 20, .bw = 2e6, .fs = 2.4e6});
        run({.name = "333 kHz breit mit 1,142857 MS/s, QPSK 1/2", .k8 = false, .guard = 8, .bits = 2, .rate = 0, .cn = 12, .secs = 4, .offs = -3000, .ppm = 5, .bw = 333333.333, .fs = 1142857});
        run({.name = "8K 64QAM 2/3 mit 10 MS/s", .k8 = true, .guard = 8, .bits = 6, .rate = 1, .cn = 25, .offs = 12000, .ppm = 20, .fs = 10e6});
        run({.name = "250 kHz breit mit 2,4 MS/s, 187,5 kHz neben der Mitte", .k8 = false, .guard = 8, .bits = 2, .rate = 1, .cn = 14, .secs = 4, .offs = 185500, .ppm = 5, .bw = 250e3, .fs = 2.4e6, .beside = 187500});
    } else if (part == "change") {
        // the sender changes its mode, stops, and comes back; decoding on the receiver's own thread
        DvbtRx rx;
        rx.setup(DvbtRx::elementary(8e6), 8e6);
        std::map<std::string, int> idx;
        size_t right = 0, wrong = 0, per[3] = {0, 0, 0};
        rx.onPacket = [&](const uint8_t* p, bool bad) { if (bad) return; auto it = idx.find(std::string(p, p + 188)); if (it == idx.end()) wrong++; else { right++; per[it->second]++; } };
        std::vector<std::vector<uint8_t>> cu(3);
        for (int k = 0; k < 3; k++) {
            DvbtTx tx(k != 1, k == 1 ? 16 : 4, k == 1 ? 4 : 2, k, 0, 0);
            tx.rng.seed(100 + (unsigned)k);
            while (cu[(size_t)k].size() < 2 * 4000000) for (auto v : tx.symbol()) { cu[(size_t)k].push_back((uint8_t)std::lround(127.4 + 30 * v.real())); cu[(size_t)k].push_back((uint8_t)std::lround(127.4 + 30 * v.imag())); }
            for (auto& q : tx.sent[0]) idx[std::string(q.begin(), q.end())] = k;
        }
        rx.startThread();
        for (int k = 0; k < 3; k++) {
            for (size_t i = 0; i + 65536 <= cu[(size_t)k].size(); i += 65536) { rx.onSamples(&cu[(size_t)k][i], 65536); if (i % (65536 * 8) == 0) std::this_thread::sleep_for(std::chrono::milliseconds(5)); }
            std::vector<uint8_t> none(65536, 127);
            if (k == 1) for (int i = 0; i < 40; i++) rx.onSamples(none.data(), none.size());
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        rx.stopThread();
        const bool ok = wrong == 0 && per[0] > 500 && per[1] > 1000 && per[2] > 500;
        printf("%s Senderwechsel: %zu, %zu und %zu Pakete richtig, %zu falsch\n", ok ? "   OK  " : "   FAIL", per[0], per[1], per[2], wrong);
        if (!ok) fails++;
    } else if (part == "quick") {
        run({.name = "2K 1/8 16QAM 3/4", .k8 = false, .guard = 8, .bits = 4, .rate = 2, .cn = 20, .secs = 0.14, .offs = 20000, .ppm = 10});
        run({.name = "8K 1/32 64QAM 7/8", .k8 = true, .guard = 32, .bits = 6, .rate = 4, .secs = 0.17});
    } else if (part == "noise") {
        // the standard's values for a quasi error free picture without echoes, and the margin allowed here
        struct { const char* n; int bits, rate; double cn; } t[] = {{"QPSK 1/2", 2, 0, 3.1}, {"QPSK 3/4", 2, 2, 5.9}, {"16QAM 1/2", 4, 0, 8.8}, {"16QAM 3/4", 4, 2, 12.5}, {"64QAM 2/3", 6, 1, 16.5}, {"64QAM 3/4", 6, 2, 18.0}, {"64QAM 7/8", 6, 4, 20.1}};
        const int from = argc > 2 ? atoi(argv[2]) : 0, to = argc > 3 ? atoi(argv[3]) : 7;
        for (int i = from; i < to; i++) {
            double lim = 99;
            for (double m = 1.5; m > 0; m -= 0.5) {
                char nm[80]; snprintf(nm, sizeof nm, "8K 1/8 %s bei C/N %.1f dB", t[i].n, t[i].cn + m);
                Case c{.name = nm, .k8 = true, .guard = 8, .bits = t[i].bits, .rate = t[i].rate, .cn = t[i].cn + m, .secs = 0.7, .level = 0.2};
                if (!run(c, false)) break;
                lim = m;
            }
            const bool ok = lim <= 1.5;
            printf("%s %s: fehlerfrei ab %.1f dB (Norm %.1f)\n", ok ? "   OK  " : "   FAIL", t[i].n, t[i].cn + lim, t[i].cn);
            if (!ok) fails++;
        }
    } else if (part == "false") {
        DvbtRx rx;
        rx.setup(DvbtRx::elementary(8e6), 8e6);
        std::mt19937 rng(9);
        std::vector<uint8_t> tab(65536), b(65536);
        std::normal_distribution<double> g(0, 28);
        for (auto& x : tab) x = (uint8_t)std::clamp(std::lround(127.4 + g(rng)), 0L, 255L);
        size_t pk = 0, ofdm = 0, n = 0;
        rx.onPacket = [&](const uint8_t*, bool) { pk++; };
        for (int k = 0; k < 280 * 10; k++) {  // 10 s
            for (size_t i = 0; i < b.size(); i += 2) { const uint32_t r = rng(); b[i] = tab[r & 0xffff]; b[i + 1] = tab[r >> 16]; }
            rx.onSamples(b.data(), b.size());
            ofdm += rx.status().stage > 0; n++;
        }
        const bool ok = pk == 0 && ofdm < n / 50;
        printf("%s 10 s Rauschen: %zu Pakete, OFDM vermeintlich erkannt in %.2f %% der Zeit\n", ok ? "   OK  " : "   FAIL", pk, 100.0 * (double)ofdm / (double)n);
        if (!ok) fails++;
    }
    if (fails) { printf("FAILED: %d\n", fails); return 1; }
    printf("dvbt %s: all checks passed\n", part.c_str());
}
