// SPDX-License-Identifier: GPL-2.0-or-later
// WSPR: the coder against a published transmission, the three kinds of messages, own transmitter
// (4-FSK, random place, time and drift) with noise from -20 to -32 dB, noise alone, a full band
// with strong next to weak stations, and one slot through the app's receive path (ft8_path.h).
// Usage: wspr_test [part], parts 1 to 4 run side by side. Exit code 1 on any failed check.
#include "ft8_path.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>

static int g_fail = 0;
static void check(bool ok, const char* what) {
    if (!ok) { printf("   FAIL: %s\n", what); g_fail++; }
}

static uint32_t value(char c) { return c == ' ' ? 36u : c >= 'A' ? (uint32_t)(c - 'A' + 10) : (uint32_t)(c - '0'); }
// [c]: six characters with the digit of the callsign in the third place
static uint64_t packCall(const std::string& c) {
    uint32_t n = value(c[0]);
    n = n * 36 + value(c[1]);
    n = n * 10 + value(c[2]);
    for (size_t i = 3; i < 6; i++) n = n * 27 + value(c[i]) - 10;
    return n;
}
static uint64_t message(uint64_t call, uint32_t field, int type) { return call << 22 | (field * 128 + (uint32_t)(type + 64)); }
static uint64_t standard(const std::string& c, const std::string& g, int dbm) {
    return message(packCall(c), (uint32_t)((179 - 10 * (g[0] - 'A') - (g[2] - '0')) * 180 + 10 * (g[1] - 'A') + g[3] - '0'), dbm);
}

struct Tx { uint64_t bits; double f, t, drift, snr; };  // f: middle of the tones, t: s in the slot, snr in 2500 Hz

constexpr float kNoise = 0.1f;
static std::vector<float> slot12k(const std::vector<Tx>& txs, std::mt19937& rng) {
    std::vector<float> x(120 * 12000);
    std::normal_distribution<float> nd(0, kNoise);
    for (float& v : x) v = nd(rng);
    for (const Tx& s : txs) {
        uint8_t sym[wspr::kSymbols];
        wspr::encode(s.bits, sym);
        const double amp = kNoise * std::sqrt(2 * std::pow(10, s.snr / 10) * 2500 / 6000);
        const int n = wspr::kSymbols * 8192;
        double ph = 0;
        for (int i = 0; i < n; i++) {
            ph += 2 * M_PI * (s.f + (sym[i / 8192] - 1.5) * 12000 / 8192 + s.drift * ((double)i / n - 0.5)) / 12000;
            const size_t at = (size_t)(s.t * 12000) + (size_t)i;
            if (at < x.size()) x[at] += (float)(amp * std::sin(ph));
        }
    }
    return x;
}

static std::vector<wspr::Decode> run(const std::vector<float>& x, wspr::Hashes& h) { return wspr::decode(x.data(), x.size(), h); }

static void messages() {
    // K1A FN34 33, test vector of the Rust crate "wspr"
    const char* ref = "330022001200111020300301133000020210032120200030130231230203301220013210323210032212110001103232223022001221201312330011232203132202030320112200222132323120031222";
    uint8_t sym[wspr::kSymbols];
    wspr::encode(standard(" K1A  ", "FN34", 33), sym);
    int diff = 0;
    for (int i = 0; i < wspr::kSymbols; i++) diff += sym[i] != ref[i] - '0';
    printf("   Coder gegen veröffentlichte Aussendung: %d von 162 Symbolen anders\n", diff);
    check(diff == 0, "published transmission");

    wspr::Hashes h;
    auto text = [&](uint64_t bits) { std::string s; return wspr::unpack(bits, s, h) ? s : std::string("-"); };
    check(text(standard(" K1ABC", "FN42", 33)) == "K1ABC FN42 33", "callsign with one letter first");
    check(text(standard("DL1ABC", "JN48", 0)) == "DL1ABC JN48 0", "callsign with two letters first");
    check(text(standard("DL1ABC", "RR99", 60)) == "DL1ABC RR99 60", "last locator");
    check(text(standard("DL1ABC", "JN48", 36)) == "-", "a power nobody sends");
    // prefix: three characters, from 32768 on in the second kind; suffix from 60000 on
    const uint32_t pj4 = (value('P') * 37 + value('J')) * 37 + value('4');
    check(text(message(packCall(" K1ABC"), pj4 - 32768, 37 + 2)) == "PJ4/K1ABC 37", "prefix");
    const uint32_t f = (36 * 37 + 36) * 37 + value('F');
    check(text(message(packCall("DL1ABC"), f - 32768, 23 + 2)) == "F/DL1ABC 23", "short prefix");
    const uint32_t a9 = (value('3') * 37 + value('A')) * 37 + value('9');
    check(text(message(packCall("DL1ABC"), a9, 20 + 1)) == "3A9/DL1ABC 20", "prefix with a low number");
    check(text(message(packCall("DL1ABC"), 60000 - 32768 + value('P'), 30 + 2)) == "DL1ABC/P 30", "suffix");
    check(text(message(packCall("DL1ABC"), 60000 - 32768 + 26 + 13, 30 + 2)) == "DL1ABC/13 30", "suffix of two digits");
    // six character locator, its first letter last; the callsign by hash
    check(text(message(packCall("O62QMJ"), wspr::hash15("PJ4/K1ABC"), -(37 + 1))) == "<PJ4/K1ABC> JO62QM 37", "hash of a callsign heard");
    check(text(message(packCall("O62QMJ"), wspr::hash15("W9XYZ"), -(37 + 1))) == "<...> JO62QM 37", "hash of an unknown callsign");
    check(wspr::hash15("K1ABC") == 6521 && wspr::hash15("PJ4/K1ABC") == 19735, "hash (lookup3, start value 146)");
}

// [n] slots with one station each; how many were read
static int sweep(double snr, int n, unsigned seed) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<double> u(-1, 1);
    int ok = 0, wrong = 0;
    double level = 0;
    for (int k = 0; k < n; k++) {
        const Tx s = {standard("DL1ABC", "JN48", 23), 1500 + 95 * u(rng), 1.3 + 0.8 * u(rng), 2 * u(rng), snr};
        wspr::Hashes h;
        for (const auto& d : run(slot12k({s}, rng), h)) {
            if (d.text != "DL1ABC JN48 23") { wrong++; continue; }
            ok++;
            level += d.snr;
            check(std::fabs(d.freq - s.f) < 0.5 && std::fabs(d.dt - (s.t - 1)) < 0.2, "place of the transmission");
        }
    }
    printf("   %.0f dB: %d von %d, falsch %d, gemessen %.1f dB\n", snr, ok, n, wrong, ok ? level / ok : 0.0);
    check(wrong == 0, "no wrong message");
    if (snr >= -28) check(std::fabs(level / std::max(ok, 1) - snr) < 1, "level");
    return ok;
}

static void noiseAlone() {
    std::mt19937 rng(77);
    int wrong = 0;
    for (int k = 0; k < 60; k++) {
        wspr::Hashes h;
        // every third with an unmodulated carrier
        std::vector<float> x = slot12k({}, rng);
        if (k % 3 == 0) for (size_t i = 0; i < x.size(); i++) x[i] += 0.02f * (float)std::sin(2 * M_PI * 1480 / 12000 * (double)i);
        wrong += (int)run(x, h).size();
    }
    printf("   nur Rauschen und Träger, 60 Zeitschlitze: %d Meldungen\n", wrong);
    check(wrong == 0, "noise gives no message");
}

static void fullBand(unsigned seed) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<double> u(-1, 1);
    static const char* calls[20] = {"DL1ABC", "HB9XYZ", "OE3KAB", " F4XYZ", " G4ABC", " I2XYZ", "PA3ABC", "ON4XY ", "SM5ABC", "OK1XYZ",
                                    " K1ABC", " W9XYZ", "VK2DEF", "ZL1GHI", "JA1ABC", "OH1LWZ", "LA2BCD", "EA8XYZ", "CT1ABC", "9A1XYZ"};
    std::vector<Tx> txs;
    for (int i = 0; i < 20; i++) txs.push_back({standard(calls[i], "JN" + std::to_string(40 + i), 23), 1405.0 + 10 * i, 1.3 + 0.5 * u(rng), u(rng), i % 2 ? -22.0 : -3.0});
    // two on the same frequency: the weaker one is read once the other one is taken out
    txs.push_back({standard("SP5ABC", "KO02", 10), 1406.5, 1.1, 0, -16});
    const std::vector<float> x = slot12k(txs, rng);
    wspr::Hashes h;
    const auto t0 = std::chrono::steady_clock::now();
    const auto got = run(x, h);
    const double s = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    int ok = 0;
    for (const Tx& t : txs) {
        std::string text;
        wspr::Hashes o;
        wspr::unpack(t.bits, text, o);
        const bool there = std::any_of(got.begin(), got.end(), [&](const wspr::Decode& d) { return d.text == text; });
        if (!there) printf("   fehlt: %s bei %.1f Hz\n", text.c_str(), t.f);
        ok += there;
    }
    for (const auto& d : got) {
        const bool sent = std::any_of(txs.begin(), txs.end(), [&](const Tx& t) { std::string text; wspr::Hashes o; wspr::unpack(t.bits, text, o); return d.text == text; });
        if (!sent) printf("   nicht gesendet: %s bei %.1f Hz, %.0f dB\n", d.text.c_str(), d.freq, d.snr);
    }
    printf("   volles Band: %d von %zu Stationen, %zu Meldungen, %.1f s\n", ok, txs.size(), got.size(), s);
    check(ok >= 20 && got.size() == (size_t)ok, "stations of a full band");
}

// Through the receiver: the slot starts in the middle of the reception, the clock is 1 s fast.
static void receivePath() {
    RadioPath path(Ft8Rx::WSPR, true);
    std::vector<cfl> base((size_t)(150 * kBaseRate) + 1);
    const double lead = 20;
    const std::vector<Tx> txs = {{standard("DL1ABC", "JN48", 23), 1432, 1.2, 0.5, -20}, {standard(" K1ABC", "FN42", 37), 1571, 1.0, 0, -26}};
    for (const Tx& s : txs) {
        uint8_t sym[wspr::kSymbols];
        wspr::encode(s.bits, sym);
        const int n = wspr::kSymbols * 32768;
        double ph = 0;
        for (int i = 0; i < n; i++) {
            ph = std::fmod(ph + 2 * M_PI * (s.f + (sym[i / 32768] - 1.5) * 12000 / 8192 + s.drift * ((double)i / n - 0.5)) / kBaseRate, 2 * M_PI);
            const size_t at = (size_t)((lead + s.t) * kBaseRate) + (size_t)i;
            if (at < base.size()) base[at] += std::polar((float)RadioPath::amp(s.snr), (float)ph);
        }
    }
    const int64_t start = 1700000040000LL - 1700000040000LL % 120000;
    int slots = 0, found = 0;
    path.run(base, start - (int64_t)(lead * 1000) + 1000, [&](const Slot& s) {
        slots++;
        if (s.startMs != start) { check(s.msgs.empty(), "nothing in the slot before"); return; }
        for (const auto& m : s.msgs) {
            printf("   Empfangsweg: %s, %d dB, %.1f Hz, %+.1f s, %.0f ms\n", m.text.c_str(), m.snr, m.freq, m.dt, s.decodeMs);
            const Tx& t = m.text[0] == 'D' ? txs[0] : txs[1];
            check(std::fabs(m.freq - t.f) < 0.5 && std::fabs(m.snr - t.snr) <= 2 && std::fabs(m.dt - (t.t - 1 + 1)) < 0.2, "place and level");
            found++;
        }
    });
    check(slots == 2 && found == 2, "both stations through the receiver");
}

int main(int argc, char** argv) {
    const int part = argc > 1 ? atoi(argv[1]) : 0;
    if (part == 0 || part == 1) { messages(); fullBand(5); fullBand(6); receivePath(); }
    if (part == 0 || part == 2) { check(sweep(-20, 10, 1) == 10, "all at -20 dB"); check(sweep(-28, 30, 2) >= 28, "nearly all at -28 dB"); fullBand(8); }
    if (part == 0 || part == 3) { check(sweep(-29, 30, 3) >= 24, "most at -29 dB"); sweep(-30, 30, 4); fullBand(7); }
    if (part == 0 || part == 4) { sweep(-32, 40, 5); noiseAlone(); fullBand(9); }
    printf(g_fail ? "   WSPR FAIL (%d)\n" : "   WSPR ok\n", g_fail);
    return g_fail ? 1 : 0;
}
