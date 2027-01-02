// SPDX-License-Identifier: GPL-2.0-or-later
// FST4 and FST4W: coder and messages against transmissions made with WSJT-X (vectors.txt), then an own
// transmitter (4-GFSK, any place in the band, own start) with noise around the limit for every slot length,
// noise and carriers alone, a full band, a weak station heard before, and slots through the app's receive
// path (ft8_path.h). Usage: fst4_test vectors.txt part, parts 1 to 4 run side by side. Exit code 1 on any
// failed check.
#include "ft8_path.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>

static int g_fail = 0;
static void check(bool ok, const char* what) {
    if (!ok) { printf("   FAIL: %s\n", what); g_fail++; }
}

typedef std::vector<uint8_t> Bits;  // one per byte

static Bits messageBits(const std::string& text) {
    ftx_message_t m;
    Bits b;
    if (ftx_message_encode(&m, nullptr, text.c_str()) != FTX_MESSAGE_RC_OK) return b;
    for (int i = 0; i < 77; i++) b.push_back(m.payload[i / 8] >> (7 - i % 8) & 1);
    return b;
}
static std::string textF(const uint8_t* bits) {
    ftx_message_t m = {};
    memcpy(m.payload, bits, sizeof m.payload);
    char t[FTX_MAX_MESSAGE_LENGTH + 1] = {0};
    ftx_message_offsets_t o;
    return ftx_message_decode(&m, nullptr, t, &o) == FTX_MESSAGE_RC_OK ? t : "";
}
static void pack(const Bits& b, uint8_t out[10]) {
    memset(out, 0, 10);
    for (size_t i = 0; i < b.size(); i++) if (b[i]) out[i / 8] |= (uint8_t)(0x80 >> (i % 8));
}
// "CALL GRID dBm" of FST4W, callsign of the form letter(s) digit letters
static Bits beacon(const std::string& call, const std::string& grid, int dbm) {
    std::string c = call;
    if (c[1] >= '0' && c[1] <= '9') c = " " + c;
    c.resize(6, ' ');
    auto v = [](char x) { return x >= 'A' ? (uint32_t)(x - 'A' + 10) : (uint32_t)(x - '0'); };
    uint32_t n = c[0] == ' ' ? 0 : v(c[0]) + 1;
    n = n * 36 + v(c[1]);
    n = n * 10 + v(c[2]);
    for (size_t i = 3; i < 6; i++) n = n * 27 + (c[i] == ' ' ? 0 : (uint32_t)(c[i] - 'A' + 1));
    n += 2063592 + 4194304;
    const uint32_t g = (uint32_t)((grid[0] - 'A') * 1800 + (grid[1] - 'A') * 100 + (grid[2] - '0') * 10 + grid[3] - '0');
    const uint64_t all = ((uint64_t)n << 20 | g << 5 | (uint32_t)std::lround(0.3 * dbm)) << 2;
    Bits b;
    for (int i = 49; i >= 0; i--) b.push_back(all >> i & 1);
    return b;
}

struct Tx { Bits bits; double f, t, snr; };  // f: lowest tone (Hz audio), t: s against the nominal start, snr in 2500 Hz

// Adds the transmission to [x] (one complex sample per 1 / rate s, 0 Hz = [centre] Hz of audio), amplitude 1 = [amp].
static void transmit(std::vector<cfl>& x, double rate, double centre, int seconds, bool w, const Tx& s, double amp) {
    const fst4::Period* p = fst4::period(seconds, w);
    uint8_t tones[fst4::kSymbols];
    fst4::encode(s.bits.data(), w, tones);
    const double sym = p->nsps / 12000.0, start = s.t + (seconds == 15 ? 0.5 : 1.0), len = fst4::kSymbols * sym;
    const double k = M_PI * std::sqrt(2 / std::log(2.0)) * 2;  // GFSK, BT = 2
    double ph = 0;
    for (long i = (long)std::ceil(start * rate); i < (long)((start + len) * rate); i++) {
        const double t = (double)i / rate - start, at = t / sym;
        const int n = (int)at;
        double tone = 0;
        for (int j = n - 1; j <= n + 1; j++) {
            if (j < 0 || j >= fst4::kSymbols) continue;
            const double u = at - j - 0.5;
            tone += tones[j] * (std::erf(k * (u + 0.5)) - std::erf(k * (u - 0.5))) / 2;
        }
        const double edge = std::min(t, len - t) / (sym / 4), env = edge < 1 ? (1 - std::cos(M_PI * edge)) / 2 : 1;
        if (i >= 0 && i < (long)x.size()) x[(size_t)i] += std::polar((float)(amp * env), (float)ph);
        ph = std::fmod(ph + 2 * M_PI * (s.f - centre + tone / sym) / rate, 2 * M_PI);
    }
}

// The slot as Front hands it over: noise and signals made at its rate, which saves the 12 kHz for half an hour.
static std::vector<float> slot(const std::vector<Tx>& txs, int seconds, bool w, const fst4::Front& front, std::mt19937& rng, bool carriers = false) {
    std::vector<cfl> x((size_t)front.rate() * (size_t)seconds);
    std::normal_distribution<float> nd(0, 0.1f);
    for (cfl& v : x) v = {nd(rng), nd(rng)};
    for (const Tx& s : txs) transmit(x, front.rate(), front.centre(), seconds, w, s, 0.1 * std::sqrt(2 * std::pow(10, s.snr / 10) * 2500 / front.rate()));
    if (carriers) for (size_t i = 0; i < x.size(); i++) x[i] += std::polar(0.02f, (float)std::fmod(0.3 * (double)i, 2 * M_PI)) + std::polar(0.05f, (float)std::fmod(-0.7 * (double)i, 2 * M_PI));
    const float* f = reinterpret_cast<const float*>(x.data());
    return std::vector<float>(f, f + 2 * x.size());
}

struct Receiver {
    std::map<uint32_t, std::string> calls;
    std::vector<std::string> heard;
    double ms = 0;
    std::vector<fst4::Decode> run(std::vector<float> x, int seconds, bool w, const fst4::Front& front) {
        const auto t0 = std::chrono::steady_clock::now();
        auto r = fst4::decode(x, front, seconds, w, [&](const uint8_t* b, std::string& t) {
            if (w) return fst4::unpackW(b, t, calls);
            t = textF(b);
            return !t.empty();
        }, heard);
        ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        return r;
    }
};

static void vectors(const char* file) {
    std::ifstream in(file);
    std::string line;
    int n = 0, coder = 0, words = 0;
    std::map<uint32_t, std::string> calls;
    while (std::getline(in, line)) {
        if (line.empty() || line[0] == '#') continue;
        std::vector<std::string> f;
        std::stringstream ss(line);
        for (std::string t; std::getline(ss, t, '|');) f.push_back(t);
        const bool w = f[0] == "W";
        Bits b;
        for (char c : f[2]) b.push_back(c == '1');
        n++;
        uint8_t p[10], tones[fst4::kSymbols] = {};
        pack(b, p);
        std::string text;
        if (w) fst4::unpackW(p, text, calls); else text = textF(p);
        fst4::encode(b.data(), w, tones);
        const bool same = std::equal(tones, tones + fst4::kSymbols, f[3].begin(), [](uint8_t a, char c) { return a == c - '0'; });
        // a callsign that is only sent as its hash is not known without the message before
        if (!same) printf("   Töne anders: %s\n", f[1].c_str());
        if (text != f[1] && text.find("<...>") == std::string::npos) printf("   Text anders: %s statt %s\n", text.c_str(), f[1].c_str()); else words++;
        coder += same;
    }
    printf("   gegen WSJT-X: %d von %d Aussendungen gleich, %d von %d Texte\n", coder, n, words, n);
    check(n == 20 && coder == n && words == n, "transmissions of WSJT-X");
    // nothing a beacon sends: "CQ" as callsign, a power of 63 and more, a locator beyond RR99
    std::string t;
    uint8_t p[10];
    Bits b = beacon("K1ABC", "FN42", 30);
    std::fill(b.begin(), b.begin() + 28, 0);
    pack(b, p);
    check(!fst4::unpackW(p, t, calls), "CQ is no beacon");
    b = beacon("K1ABC", "FN42", 30);
    for (int i = 43; i < 48; i++) b[(size_t)i] = 1;
    pack(b, p);
    check(!fst4::unpackW(p, t, calls), "power out of range");
    b = beacon("K1ABC", "FN42", 30);
    for (int i = 28; i < 43; i++) b[(size_t)i] = 1;
    pack(b, p);
    check(!fst4::unpackW(p, t, calls), "locator out of range");
    check(fst4::unpackW((pack(beacon("K1ABC", "FN42", 30), p), p), t, calls) && t == "K1ABC FN42 30", "own beacon");
}

// [n] slots with one station each; how many were read
static int sweep(int seconds, bool w, double snr, int n, unsigned seed) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<double> u(-1, 1);
    fst4::Front front;
    front.init(seconds, w);
    int ok = 0, wrong = 0;
    double level = 0, ms = 0;
    const std::string text = w ? "DL1ABC JN48 23" : "HB9XYZ DL1ABC -07";
    for (int k = 0; k < n; k++) {
        const Tx s = {w ? beacon("DL1ABC", "JN48", 23) : messageBits(text), front.centre() + 0.8 * front.halfWidth() * u(rng), 0.3 + 0.7 * u(rng), snr};
        Receiver r;
        for (const auto& d : r.run(slot({s}, seconds, w, front, rng), seconds, w, front)) {
            if (d.text != text) { wrong++; continue; }
            ok++;
            level += d.snr;
            check(std::fabs(d.freq - s.f) < 0.3 * 12000 / fst4::period(seconds, w)->nsps && std::fabs(d.dt - s.t) < 0.3 * fst4::period(seconds, w)->nsps / 12000.0, "place of the transmission");
        }
        ms += r.ms;
    }
    printf("   %s-%d, %.1f dB: %d von %d, falsch %d, gemessen %.1f dB, %.0f ms\n", w ? "FST4W" : "FST4", seconds, snr, ok, n, wrong, ok ? level / ok : 0.0, ms / n);
    check(wrong == 0, "no wrong message");
    check(ok == 0 || std::fabs(level / ok - snr) < 1.2, "level");
    return ok;
}

static void noiseAlone(int seconds, bool w, int n, bool carriers) {
    std::mt19937 rng((unsigned)(seconds + w));
    fst4::Front front;
    front.init(seconds, w);
    int wrong = 0;
    double ms = 0;
    Receiver r;
    r.heard = {"DL1ABC JN48", "K1ABC FN42"};
    for (int k = 0; k < n; k++) {
        for (const auto& d : r.run(slot({}, seconds, w, front, rng, carriers), seconds, w, front)) { wrong++; printf("   erfunden: %s %.0f dB %.1f Hz\n", d.text.c_str(), d.snr, d.freq); }
        ms = std::max(ms, r.ms);
    }
    printf("   %s-%d, nur Rauschen%s, %d Zeitschlitze (%d min): %d Meldungen, bis %.0f ms\n", w ? "FST4W" : "FST4", seconds, carriers ? " und Träger" : "", n, n * seconds / 60, wrong, ms);
    check(wrong == 0, "noise gives no message");
}

static void fullBand(int seconds, bool w, int n, double from, double step) {
    static const char* calls[20] = {"DL1ABC", "HB9XYZ", "OE3KAB", "F4XYZ", "G4ABC", "I2XYZ", "PA3ABC", "ON4XY", "SM5ABC", "OK1XYZ",
                                    "K1ABC", "W9XYZ", "VK2DEF", "ZL1GHI", "JA1ABC", "OH1LWZ", "LA2BCD", "EA8XYZ", "CT1ABC", "SP5XYZ"};
    std::mt19937 rng(5);
    // in slots of 15 s half a second is all there is before the nominal start
    std::uniform_real_distribution<double> u(seconds == 15 ? -0.4 : -0.8, 0.8);
    fst4::Front front;
    front.init(seconds, w);
    std::vector<Tx> txs;
    std::vector<std::string> want;
    const double limit = -20.7 - 10 * std::log10(fst4::period(seconds, w)->nsps / 720.0);
    for (int i = 0; i < n; i++) {
        const std::string g = "JN" + std::to_string(40 + i);
        txs.push_back({w ? beacon(calls[i], g, 23) : messageBits(std::string("CQ ") + calls[i] + " " + g), from + step * i, u(rng), limit + (i % 2 ? 3 : 20)});
        want.push_back(w ? std::string(calls[i]) + " " + g + " 23" : std::string("CQ ") + calls[i] + " " + g);
    }
    Receiver r;
    const auto got = r.run(slot(txs, seconds, w, front, rng), seconds, w, front);
    int ok = 0;
    for (size_t i = 0; i < want.size(); i++) {
        const bool there = std::any_of(got.begin(), got.end(), [&](const fst4::Decode& d) { return d.text == want[i]; });
        if (!there) printf("   fehlt: %s, %.0f dB\n", want[i].c_str(), txs[i].snr);
        ok += there;
    }
    printf("   %s-%d, volles Band: %d von %d Stationen, %zu Meldungen, %.0f ms\n", w ? "FST4W" : "FST4", seconds, ok, n, got.size(), r.ms);
    check(ok >= n - 1 && got.size() == (size_t)ok, "stations of a full band");
}

// Below the limit: the same station with and without having been heard before.
static void heardBefore() {
    std::mt19937 rng(9);
    fst4::Front front;
    front.init(120, true);
    int fresh = 0, known = 0;
    const int n = 40;
    for (int k = 0; k < n; k++) {
        const auto x = slot({{beacon("DL1ABC", "JN48", 23), 1470 + 1.7 * k, 0.1, -33.5}}, 120, true, front, rng);
        Receiver a, b;
        b.heard = {"DL1ABC JN48"};
        for (const auto& d : a.run(x, 120, true, front)) fresh += d.text == "DL1ABC JN48 23";
        for (const auto& d : b.run(x, 120, true, front)) known += d.text == "DL1ABC JN48 23";
    }
    printf("   FST4W-120, -33.5 dB: %d von %d, nach einem früheren Empfang der Station %d\n", fresh, n, known);
    check(known >= fresh, "a station heard before is read no worse");
}

// Through the receiver: reception starts before the slot, the clock is [fast] s fast.
static void receivePath(int mode, int seconds, double fast, const std::vector<Tx>& txs, const std::vector<std::string>& want) {
    const bool w = mode == Ft8Rx::FST4W;
    RadioPath path(mode, true, seconds);
    const double lead = 5;
    std::vector<cfl> base((size_t)((lead + seconds + 1) * kBaseRate) + 1), one(base.size() - (size_t)(lead * kBaseRate));
    for (const Tx& s : txs) transmit(one, kBaseRate, 0, seconds, w, s, RadioPath::amp(s.snr));
    std::copy(one.begin(), one.end(), base.begin() + (long)(lead * kBaseRate));
    const int64_t start = 1700000040000LL - 1700000040000LL % 1800000;
    int slots = 0, found = 0;
    path.run(base, start - (int64_t)(lead * 1000) + (int64_t)(fast * 1000), [&](const Slot& s) {
        slots++;
        if (s.startMs != start) { check(s.msgs.empty(), "nothing in the slot before"); return; }
        for (const auto& m : s.msgs) {
            printf("   Empfangsweg: %s, %d dB, %.1f Hz, %+.2f s, %.0f ms\n", m.text.c_str(), m.snr, m.freq, m.dt, s.decodeMs);
            const size_t i = (size_t)(std::find(want.begin(), want.end(), m.text) - want.begin());
            if (i == want.size()) { check(false, "a message nobody sent"); continue; }
            check(std::fabs(m.freq - txs[i].f) < 4 && std::fabs(m.snr - txs[i].snr) <= 2 && std::fabs(m.dt - txs[i].t - fast) < 0.05, "place and level");
            found++;
        }
    });
    check(slots == 2 && found == (int)want.size(), "stations through the receiver");
}

int main(int argc, char** argv) {
    if (argc < 2) return 2;
    const int part = argc > 2 ? atoi(argv[2]) : 0;
    if (part == 0 || part == 1) {
        vectors(argv[1]);
        check(sweep(15, false, -19, 40, 1) >= 38, "nearly all of FST4-15 at -19 dB");
        sweep(15, false, -20.7, 40, 2);
        check(sweep(30, false, -23, 40, 3) >= 38, "nearly all of FST4-30 at -23 dB");
        sweep(30, false, -24.5, 40, 4);
        noiseAlone(15, false, 80, false);
        noiseAlone(15, false, 40, true);
        noiseAlone(30, false, 40, true);
        fullBand(15, false, 20, 300, 130);
    }
    if (part == 0 || part == 2) {
        check(sweep(60, false, -26.5, 30, 5) >= 28, "nearly all of FST4-60 at -26.5 dB");
        sweep(60, false, -28.1, 40, 6);
        check(sweep(120, false, -30, 30, 7) >= 28, "nearly all of FST4-120 at -30 dB");
        sweep(120, false, -31.4, 40, 8);
        noiseAlone(60, false, 30, true);
        noiseAlone(120, false, 15, false);
        fullBand(60, false, 20, 1100, 40);
        // the clock is 0.6 s fast
        receivePath(Ft8Rx::FST4, 15, 0.6, {{messageBits("CQ DL1ABC JN48"), 420, 0.2, -10}, {messageBits("HB9XYZ K1ABC RR73"), 2650, -0.1, -17}}, {"CQ DL1ABC JN48", "HB9XYZ K1ABC RR73"});
    }
    if (part == 0 || part == 3) {
        check(sweep(120, true, -31, 40, 9) >= 37, "nearly all of FST4W-120 at -31 dB");
        sweep(120, true, -32.8, 60, 10);
        heardBefore();
        noiseAlone(120, true, 60, true);
        fullBand(120, true, 20, 1405, 9.5);
        receivePath(Ft8Rx::FST4W, 120, 0, {{beacon("DL1ABC", "JN48", 23), 1432, 0.2, -20}, {beacon("K1ABC", "FN42", 37), 1571, 0, -30}}, {"DL1ABC JN48 23", "K1ABC FN42 37"});
    }
    if (part == 0 || part == 4) {
        check(sweep(300, true, -35.5, 30, 11) >= 28, "nearly all of FST4W-300 at -35.5 dB");
        check(sweep(900, true, -40.5, 20, 12) >= 18, "nearly all of FST4W-900 at -40.5 dB");
        check(sweep(1800, true, -43.5, 20, 13) >= 18, "nearly all of FST4W-1800 at -43.5 dB");
        sweep(1800, true, -44.8, 30, 14);
        check(sweep(300, false, -34, 20, 15) >= 18, "nearly all of FST4-300 at -34 dB");
        check(sweep(900, false, -39, 10, 16) >= 9, "nearly all of FST4-900 at -39 dB");
        check(sweep(1800, false, -42, 10, 17) >= 9, "nearly all of FST4-1800 at -42 dB");
        noiseAlone(300, true, 24, true);
        noiseAlone(1800, true, 8, true);
        noiseAlone(300, false, 8, true);
        noiseAlone(1800, false, 3, false);
        fullBand(1800, true, 20, 1405, 9.5);
    }
    printf(g_fail ? "   FST4 FAIL (%d)\n" : "   FST4 ok\n", g_fail);
    return g_fail ? 1 : 0;
}
