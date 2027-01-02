// SPDX-License-Identifier: GPL-2.0-or-later
// Analogue television (atv_rx.h, cvbs.h) against a transmitter of its own (atv_tx.h).
#include "atv_rx.h"
#include "atv_tx.h"
#include <ctime>
#include <cstdio>
#include <cstdlib>
#include <string>

static int fails = 0;
static double cpu() { timespec t; clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t); return (double)t.tv_sec + 1e-9 * (double)t.tv_nsec; }
static void check(bool ok, const std::string& s) { printf("   %s %s\n", ok ? "OK  " : "FAIL", s.c_str()); fflush(stdout); if (!ok) fails++; }
static std::string f(const char* fmt, ...) { char b[400]; va_list a; va_start(a, fmt); vsnprintf(b, sizeof b, fmt, a); va_end(a); return b; }

struct Out { std::vector<uint32_t> px; int h = 0; Cvbs::Status st; int sound = 0; double tone = 0, toneShare = 0; double firstS = -1; uint32_t seq = 0; float off = 0; double load = 0; };

static void write(const Out& o, const char* name) {
    const char* d = getenv("ATV_PPM");
    if (!d || !o.h) return;
    FILE* fp = fopen((std::string(d) + "/" + name + ".ppm").c_str(), "wb");
    fprintf(fp, "P6\n%d %d\n255\n", Cvbs::kW, o.h);
    for (uint32_t p : o.px) { const uint8_t b[3] = {(uint8_t)(p >> 16), (uint8_t)(p >> 8), (uint8_t)p}; fwrite(b, 1, 3, fp); }
    fclose(fp);
}

// seconds of a transmission with noise (carrier to noise in the whole band), through 8 bits
template <class Tx> Out run(Tx& tx, bool fm, double seconds, double cnDb, double amp = 0.5) {
    static AtvRx rx;
    rx.setup((int)tx.tv.fs, fm);
    std::vector<float> audio;
    rx.onAudio = [&](const float* p, size_t n) { for (size_t i = 0; i < n; i++) audio.push_back(p[2 * i]); };
    std::mt19937 g(5);
    std::normal_distribution<float> nd;
    std::vector<float> noise(1 << 20);
    for (auto& x : noise) x = nd(g);
    const float s = (float)(amp * std::pow(10, -cnDb / 20) / std::sqrt(2));
    const size_t chunk = 65536;
    std::vector<uint8_t> b(2 * chunk);
    Out o;
    const size_t blocks = (size_t)(seconds * tx.tv.fs / chunk);
    double busy = 0;
    for (size_t k = 0; k < blocks; k++) {
        auto z = tx.run(chunk);
        const size_t at = g() & 0x7ffff;
        for (size_t i = 0; i < chunk; i++) {
            const float re = (float)amp * z[i].real() + s * noise[at + 2 * i], im = (float)amp * z[i].imag() + s * noise[at + 2 * i + 1];
            b[2 * i] = (uint8_t)std::max(0.f, std::min(255.f, std::floor(re * 127 + 128)));
            b[2 * i + 1] = (uint8_t)std::max(0.f, std::min(255.f, std::floor(im * 127 + 128)));
        }
        const double t0 = cpu();
        for (size_t i = 0; i < 2 * chunk; i += 16384) rx.onSamples(b.data() + i, 16384);
        busy += cpu() - t0;
        if (o.firstS < 0 && rx.video.status().fields) o.firstS = (double)(k + 1) * chunk / tx.tv.fs;
    }
    o.load = busy / ((double)blocks * chunk / tx.tv.fs);
    o.st = rx.video.status();
    rx.video.picture(o.px, &o.h, &o.seq);
    o.sound = rx.soundHz();
    o.off = rx.carrierHz();
    const size_t n = std::min<size_t>(audio.size(), 9600);
    double best = 0, all = 1e-12;
    for (size_t i = audio.size() - n; i < audio.size(); i++) all += audio[i] * audio[i];
    for (int hz = 200; hz < 4000; hz += 20) {
        std::complex<double> a{};
        for (size_t i = 0; i < n; i++) a += (double)audio[audio.size() - n + i] * std::polar(1.0, -2 * M_PI * hz * (double)i / 48000);
        if (std::norm(a) > best) { best = std::norm(a); o.tone = hz; }
    }
    o.toneShare = n ? 2 * best / (double)n / all : 0;
    return o;
}

// The mean colour error over the middles of the eight bars, and of the grey steps
static double errorOf(const Out& o, bool colour, double* worst = nullptr) {
    double sum = 0, w = 0;
    int n = 0;
    for (int part = 0; part < 2; part++)
        for (int k = 0; k < (part ? 4 : 8); k++) {
            const double cx = (k + 0.5) / (part ? 4 : 8), cy = part ? 0.88 : 0.4;
            double c[3], m[3] = {0, 0, 0};
            TvTx::rgb(cx, cy, c);
            if (!colour) { const double y = 0.299 * c[0] + 0.587 * c[1] + 0.114 * c[2]; c[0] = c[1] = c[2] = y; }
            int cnt = 0;
            for (int y = -20; y < 20; y++) for (int x = -15; x < 15; x++) {
                const uint32_t p = o.px[(size_t)((int)(cy * o.h) + y) * Cvbs::kW + (size_t)((int)(cx * Cvbs::kW) + x)];
                m[0] += (p >> 16) & 255; m[1] += (p >> 8) & 255; m[2] += p & 255; cnt++;
            }
            for (int i = 0; i < 3; i++) { const double e = std::fabs(m[i] / cnt / 255 - c[i]); sum += e; w = std::max(w, e); n++; }
        }
    if (worst) *worst = w;
    return sum / n;
}
// Where the edge between the first two grey steps lies in the lower quarter (columns; as sent: 180)
static double edgeAt(const Out& o, double* jitter) {
    std::vector<double> e;
    for (int y = (int)(0.8 * o.h); y < (int)(0.97 * o.h); y++)
        for (int x = 150; x < 215; x++) {
            const int a = (o.px[(size_t)y * Cvbs::kW + (size_t)x] >> 8) & 255, b = (o.px[(size_t)y * Cvbs::kW + (size_t)x + 1] >> 8) & 255;
            if (a >= 191 && b < 191) { e.push_back(x + (a - 191.0) / std::max(1, a - b)); break; }
        }
    double m = 0, s = 0;
    for (double x : e) m += x;
    m /= std::max<size_t>(1, e.size());
    for (double x : e) s += (x - m) * (x - m);
    *jitter = std::sqrt(s / std::max<size_t>(1, e.size()));
    return m;
}

static void report(const char* name, const Out& o, bool colour, double maxMean, int lines, int sound, const char* file) {
    write(o, file);
    if (!o.h) { check(false, f("%s: kein Bild (Zeilen %d, Halbbilder %d)", name, o.st.locked, o.st.fields)); return; }
    double w, j;
    const double e = errorOf(o, colour, &w), x = edgeAt(o, &j);
    const bool ok = o.st.lines == lines && o.st.colour == colour && e < maxMean && std::fabs(x - 180) < 6 && o.sound == sound &&
                    (!sound || (std::fabs(o.tone - 1000) < 30 && o.toneShare > 0.7));
    check(ok, f("%s: %d Zeilen, %s, Farbfehler %.1f %% (hoechstens %.1f), Kante bei %.1f +- %.2f, SNR %.0f dB, erstes Bild nach %.2f s, %u Bilder, Ton %.1f MHz %.0f Hz (%.0f %%), Last %.0f %%",
                      name, o.st.lines, o.st.colour ? "Farbe" : "schwarzweiss", 100 * e, 100 * w, x, j, o.st.snrDb, o.firstS, o.st.frames, o.sound / 1e6, o.tone, 100 * o.toneShare, 100 * o.load));
}

int main(int argc, char** argv) {
    const std::string part = argc > 1 ? argv[1] : "all";
    const auto want = [&](const char* p) { return part == "all" || part == p; };
    if (want("fm")) {
        { FmTx t; auto o = run(t, true, 0.5, 30); report("FM PAL", o, true, 0.05, 625, 5500000, "fm_pal"); }
        { FmTx t; t.tv.l525 = true; t.tv.soundHz = 4.5e6; t.offHz = 400e3; auto o = run(t, true, 0.9, 30); report("FM NTSC, 400 kHz daneben, Ton 4,5 MHz", o, true, 0.05, 525, 4500000, "fm_ntsc"); }
        { FmTx t; t.tv.invert = true; t.tv.soundHz = 6e6; t.tv.clockPpm = 40; auto o = run(t, true, 0.6, 25); report("FM PAL umgepolt, Takt +40 ppm, Ton 6 MHz", o, true, 0.05, 625, 6000000, "fm_inv"); check(o.st.inverted, "  Umpolung erkannt"); }
        { FmTx t; t.tv.colour = false; t.tv.interlaced = false; t.tv.soundHz = 0; auto o = run(t, true, 0.4, 25); report("FM schwarzweiss ohne Zeilensprung (312 Zeilen), ohne Ton", o, false, 0.05, 625, 0, "fm_bw"); check(!o.st.interlaced, "  ohne Zeilensprung erkannt"); }
        { FmTx t; t.tv.black = true; auto o = run(t, true, 0.4, 25); check(o.h && o.st.fields, f("FM schwarzes Bild: Gleichlauf, %u Bilder", o.st.frames)); }
    }
    if (want("noise")) {
        for (double cn : {15.0, 12.0, 10.0, 8.0, 6.0, 4.0}) {
            FmTx t; auto o = run(t, true, 0.5, cn);
            double j = 0; const double e = o.h ? errorOf(o, o.st.colour) : 1; const double x = o.h ? edgeAt(o, &j) : 0;
            write(o, f("fm_cn%.0f", cn).c_str());
            const std::string s = f("FM PAL, Traeger/Rauschen %.0f dB in 16 MHz: %s, %s, Farbfehler %.1f %%, Kante %.1f +- %.1f, SNR %.0f dB, %u Bilder, Ton %.1f MHz", cn, o.st.fields ? "Bild" : "kein Bild", o.st.colour ? "Farbe" : "schwarzweiss", 100 * e, x, j, o.st.snrDb, o.st.frames, o.sound / 1e6);
            if (cn >= 10) check(o.st.fields && o.st.colour && e < 0.09, s); else printf("        %s\n", s.c_str());
        }
        // noise alone: no lock for longer than a moment
        AtvRx rx; std::mt19937 g(1); int locked = 0, pics = 0, n = 0;
        std::vector<uint8_t> b(16384);
        for (int m = 0; m < 2; m++) {
            rx.setup(AtvRx::kWideRate, m == 0);
            for (int k = 0; k < 2000; k++) {
                for (auto& x : b) x = (uint8_t)(128 + (int)(((int)(g() & 63) + (int)((g() >> 7) & 63) - 63) / 2));
                rx.onSamples(b.data(), b.size());
                n++; locked += rx.video.status().locked;
            }
            pics += (int)rx.video.status().frames;
            check(rx.soundHz() == 0, m ? "AM Rauschen: kein Ton" : "FM Rauschen: kein Ton");
        }
        check(pics == 0 && locked < n / 50, f("je 1 s Rauschen in FM und AM: %d Bilder, Zeilen %.1f %% der Zeit", pics, 100.0 * locked / n));
    }
    if (want("am")) {
        { AmTx t; auto o = run(t, false, 0.6, 35, 0.6); report("AM PAL B/G", o, true, 0.07, 625, 5500000, "am_pal"); }
        { AmTx t; t.tv.soundHz = 6.5e6; t.carrierHz += 37000; auto o = run(t, false, 0.9, 30, 0.6); report("AM PAL D/K, 37 kHz daneben, Ton 6,5 MHz", o, true, 0.07, 625, 6500000, "am_dk"); check(std::fabs(o.off - 37000) < 200, f("  Ablage %.0f Hz", o.off)); }
        { AmTx t; t.tv.l525 = true; t.tv.soundHz = 4.5e6; t.carrierHz -= 60000; auto o = run(t, false, 1.0, 30, 0.6); report("AM NTSC M, 60 kHz daneben", o, true, 0.07, 525, 4500000, "am_ntsc"); }
    }
    if (want("rtl")) {
        AmNarrowTx t; t.tx.carrierHz = -AtvRx::kAmBelowNarrowHz + 11000;
        auto o = run(t, false, 0.7, 30, 0.6);
        report("AM PAL mit RTL-Stick (2,4 MS/s)", o, false, 0.12, 625, 0, "am_rtl");
    }
    printf(fails ? "atv: %d FAIL\n" : "atv: all checks passed\n", fails);
    return fails != 0;
}
