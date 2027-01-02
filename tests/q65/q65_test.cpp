// SPDX-License-Identifier: GPL-2.0-or-later
// Q65: the coder against transmissions of WSJT-X (vectors.txt), every slot length and submode, noise and Doppler,
// averaging over several slots, noise alone, and the app's receive path (USB carrier -> AnalogRx -> Ft8Rx).
// q65_test <part 1-4> <vectors.txt>; exit code 1 on any failed check.
#include "ft8_path.h"
#include "q65.h"
#include <cstdio>
#include <cstring>
#include <fstream>
#include <sstream>
#include <thread>

static int g_fail = 0;
static void check(bool ok, const char* what) {
    if (!ok) { printf("   FAIL: %s\n", what); g_fail++; }
}

static std::string textOf(const std::array<uint8_t, 10>& payload) {
    ftx_message_t msg = {};
    std::copy(payload.begin(), payload.end(), msg.payload);
    char text[FTX_MAX_MESSAGE_LENGTH + 1] = {0};
    ftx_message_offsets_t offsets;
    ftx_callsign_hash_interface_t none = {[](ftx_callsign_hash_type_t, uint32_t, char* c) { c[0] = 0; return false; }, [](const char*, uint32_t) {}};
    return ftx_message_decode(&msg, &none, text, &offsets) == FTX_MESSAGE_RC_OK ? text : "";
}

static std::vector<int> tonesOf(const char* text) {
    ftx_message_t msg;
    check(ftx_message_encode(&msg, nullptr, text) == FTX_MESSAGE_RC_OK, "message encodable");
    std::vector<int> tones(q65::kSymbols);
    q65::encode(msg.payload, tones.data());
    return tones;
}

typedef std::vector<float> Audio;
static std::mt19937 g_rng(5);
static double uniform() { return std::uniform_real_distribution<double>(0, 1)(g_rng); }

// Noise of variance 1 over one slot.
static Audio noise(q65::Mode m) {
    std::normal_distribution<float> nd;
    Audio a((size_t)(m.period * q65::kRate));
    for (float& v : a) v = nd(g_rng);
    return a;
}

// Adds one transmission: [snr] dB in 2500 Hz, [freq] of the lowest tone, [dt] s late. [doppler] Hz: Rayleigh fading
// from 40 paths whose shifts follow the cut-off Lorentz curve of q65sim, ninety percent of the power within it.
static void add(Audio& a, q65::Mode m, const char* text, double freq, double dt, double snr, double doppler = 0) {
    const std::vector<int> tones = tonesOf(text);
    const double amp = std::sqrt(2 * std::pow(10, snr / 10) * 2500 / (q65::kRate / 2.0));
    const int kPaths = 40;
    double shift[kPaths], phase[kPaths];
    for (int i = 0; i < kPaths; i++) {
        do shift[i] = std::tan(M_PI * (uniform() - 0.5)); while (std::fabs(shift[i]) > 3);
        shift[i] *= doppler / 6;
        phase[i] = 2 * M_PI * uniform();
    }
    const long start = std::lround((m.start() + dt) * q65::kRate);
    std::complex<double> path(1, 0);
    double ph = 2 * M_PI * uniform();
    for (long i = 0; i < (long)q65::kSymbols * m.symbol(); i++) {
        ph += 2 * M_PI * (freq + tones[(size_t)(i / m.symbol())] * m.spacing()) / q65::kRate;
        if (ph > 2 * M_PI) ph -= 2 * M_PI;
        if (doppler > 0 && i % 32 == 0) {
            path = 0;
            for (int p = 0; p < kPaths; p++) path += std::polar(1 / std::sqrt(kPaths), phase[p] + 2 * M_PI * shift[p] * (double)i / q65::kRate);
        }
        if (start + i >= 0 && start + i < (long)a.size()) a[(size_t)(start + i)] += (float)(amp * (path * std::polar(1.0, ph)).real());
    }
}

static const char* name(q65::Mode m) {
    static char s[8];
    snprintf(s, sizeof s, "%d%c", m.period, 'A' + m.submode);
    return s;
}

static double g_worst[4] = {};  // decode time of a slot by period, ms
static std::vector<q65::Decode> run(q65::Decoder& d, const Audio& a, int64_t slot) {
    const q65::Mode m = d.mode();
    const auto t0 = std::chrono::steady_clock::now();
    auto r = d.decode(a.data(), a.size(), slot * m.period * 1000);
    double& worst = g_worst[m.period == 15 ? 0 : m.period == 30 ? 1 : m.period == 60 ? 2 : 3];
    worst = std::max(worst, std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count());
    return r;
}

// [runs] times a station over up to [slots] slots of its turn: how often it is read. Nothing else may come out.
static int sweep(q65::Mode m, double snr, int runs, double doppler = 0, int slots = 1) {
    static const char* texts[4] = {"K1ABC W9XYZ EN37", "HB9XYZ DL1ABC -17", "CQ DL1ABC JN48", "W1AW K9AN R-22"};
    int ok = 0;
    for (int i = 0; i < runs; i++) {
        q65::Decoder d(m);
        const double freq = 300 + uniform() * std::max(300.0, 2300 - m.width()), dt = uniform() - 0.5;
        bool got = false;
        for (int s = 0; s < slots && !got; s++) {
            Audio a = noise(m);
            add(a, m, texts[i % 4], freq, dt, snr, doppler);
            for (const auto& r : run(d, a, 2 * s)) {
                if (textOf(r.payload) == texts[i % 4]) got = true;
                else check(false, "a message nobody sent");
            }
        }
        ok += got;
    }
    return ok;
}

struct Point { double snr; int atLeast; };
static void table(q65::Mode m, int runs, const std::vector<Point>& points, double doppler = 0, int slots = 1) {
    printf("   %s", name(m));
    if (doppler > 0) printf(", Doppler %.0f Hz", doppler);
    if (slots > 1) printf(", bis %d Durchgänge gemittelt", slots);
    printf(" (von %d):", runs);
    for (const Point& p : points) {
        const int ok = sweep(m, p.snr, runs, doppler, slots);
        printf(" %.0f dB %d", p.snr, ok);
        check(ok >= p.atLeast, "read at this level");
    }
    printf("\n");
}

static void part1(const char* vectors) {
    std::ifstream f(vectors);
    int n = 0, same = 0, text = 0;
    for (std::string line; std::getline(f, line);) {
        const size_t bar = line.find('|');
        if (line.empty() || line[0] == '#' || bar == std::string::npos) continue;
        std::istringstream in(line.substr(bar + 1));
        std::vector<int> want;
        for (int v; in >> v;) want.push_back(v);
        if (want.size() != (size_t)q65::kSymbols) continue;
        n++;
        // the code is systematic: the first 13 data symbols are the message itself
        std::array<uint8_t, 10> payload{};
        for (int k = 0, bit = 0; k < q65::kSymbols && bit < 77; k++)
            for (int b = 5; want[(size_t)k] > 0 && b >= 0 && bit < 77; b--, bit++)
                if ((want[(size_t)k] - 1) >> b & 1) payload[(size_t)(bit / 8)] |= (uint8_t)(0x80 >> (bit % 8));
        std::vector<int> tones(q65::kSymbols);
        q65::encode(payload.data(), tones.data());
        same += tones == want;
        text += textOf(payload) == line.substr(0, bar);
    }
    printf("   Coder: %d von %d Aussendungen wie WSJT-X, %d Texte\n", same, n, text);
    check(n == 10 && same == n && text == n, "channel symbols as WSJT-X sends them");

    // ---- every slot length and submode: text, frequency, time and level
    int modes = 0, good = 0;
    double worstF = 0, worstT = 0, worstS = 0;
    for (int period : {15, 30, 60, 120})
        for (int sub = 0; sub < 5; sub++) {
            const q65::Mode m{period, sub};
            if (!m.valid()) continue;
            modes++;
            q65::Decoder d(m);
            Audio a = noise(m);
            const double freq = 500 + 10 * uniform(), snr = -8;
            add(a, m, "DL1ABC HB9XYZ JN47", freq, 0.3, snr);
            const auto r = run(d, a, 0);
            if (r.size() != 1 || textOf(r[0].payload) != "DL1ABC HB9XYZ JN47" || r[0].periods != 1) { printf("   %s: fehlt\n", name(m)); continue; }
            good++;
            worstF = std::max(worstF, std::fabs(r[0].freq - freq) / m.baud());
            worstT = std::max(worstT, std::fabs(r[0].dt - 0.3) * m.baud());
            worstS = std::max(worstS, std::fabs(r[0].snr - snr));
        }
    printf("   %d von %d Betriebsarten; Frequenz ±%.2f, Zeit ±%.2f einer Symbolrate/-länge, SNR ±%.1f dB\n", good, modes, worstF, worstT, worstS);
    check(modes == 17 && good == modes && worstF < 0.6 && worstT < 0.15 && worstS < 2.5, "every mode read");

    // ---- a strong one and moon bounce, 2.5 s late, in a full band
    {
        const q65::Mode m{60, 0};
        q65::Decoder d(m);
        Audio a = noise(m);
        const struct { const char* text; double freq, dt, snr; } txs[] = {
            {"CQ DL1ABC JN48", 400, 0, 10}, {"DL1ABC HB9XYZ JN47", 700, 2.5, -20}, {"K1ABC W9XYZ EN37", 1000, -0.6, -22}, {"W1AW K9AN R-22", 1800, 2.8, -24}, {"HB9XYZ DL1ABC RR73", 2600, 0.4, -15}};
        for (const auto& t : txs) add(a, m, t.text, t.freq, t.dt, t.snr);
        const auto r = run(d, a, 0);
        size_t ok = 0;
        for (const auto& t : txs)
            for (const auto& g : r) ok += textOf(g.payload) == t.text && std::fabs(g.freq - t.freq) < 1.7 && std::fabs(g.dt - t.dt) < 0.12 && std::fabs(g.snr - t.snr) < 4;
        for (const auto& g : r) printf("   %+.1f dB, DT %.2f s, %.1f Hz, %s\n", g.snr, g.dt, g.freq, textOf(g.payload).c_str());
        printf("   60A, volles Band: %zu von 5\n", ok);
        check(ok == 5 && r.size() == 5, "five stations");
    }
}

static void part2() {
    table({15, 0}, 20, {{-19, 19}, {-20, 15}, {-21, 5}, {-22, 0}, {-23, 0}});
    table({30, 0}, 20, {{-22, 19}, {-23, 15}, {-24, 5}, {-25, 0}, {-26, 0}});
    table({60, 0}, 16, {{-25, 15}, {-26, 12}, {-27, 4}, {-28, 0}});
    table({120, 0}, 8, {{-28, 7}, {-29, 5}, {-31, 0}});
    // scatter and moon bounce on the microwave bands
    table({60, 2}, 12, {{-22, 10}, {-23, 7}, {-25, 0}}, 10);
    table({60, 3}, 10, {{-19, 8}, {-22, 0}}, 40);
}

static void part3() {
    // ---- averaging: what is too weak for one slot
    table({30, 0}, 16, {{-25, 13}, {-26, 8}, {-27, 8}}, 0, 4);
    table({60, 0}, 8, {{-28, 6}, {-29, 3}}, 0, 4);
    // two stations take turns on one frequency: neither spoils the average of the other
    const q65::Mode m{30, 0};
    int ok = 0;
    for (int i = 0; i < 6; i++) {
        q65::Decoder d(m);
        bool first = false, second = false;
        for (int s = 0; s < 8; s++) {
            Audio a = noise(m);
            add(a, m, s % 2 ? "DL1ABC HB9XYZ JN47" : "HB9XYZ DL1ABC -17", 1200, 0.1, -25);
            for (const auto& r : run(d, a, s)) {
                const std::string t = textOf(r.payload);
                if (t == "DL1ABC HB9XYZ JN47") second = true;
                else if (t == "HB9XYZ DL1ABC -17") first = true;
                else check(false, "a message nobody sent");
            }
        }
        ok += first && second;
    }
    printf("   30A, zwei Stationen im Wechsel bei -25 dB, je 4 Durchgänge: %d von 6 mal beide\n", ok);
    check(ok >= 4, "both sides of a contact");
    // a decode that is cancelled ends at once
    {
        q65::Decoder d(m);
        Audio a = noise(m);
        add(a, m, "K1ABC W9XYZ EN37", 1000, 0, -15);
        d.cancel();
        check(run(d, a, 0).empty(), "cancelled");
    }
    // ---- noise alone: ten minutes and more of each
    int found = 0;
    const struct { q65::Mode m; int slots; } quiet[] = {{{15, 0}, 40}, {{15, 2}, 40}, {{30, 0}, 20}, {{30, 3}, 20}, {{60, 0}, 10}, {{60, 2}, 10}, {{60, 4}, 10}, {{120, 1}, 5}, {{120, 4}, 5}};
    double minutes = 0;
    for (const auto& q : quiet) {
        q65::Decoder d(q.m);
        for (int s = 0; s < q.slots; s++) found += (int)run(d, noise(q.m), s).size();
        minutes += q.slots * q.m.period / 60.0;
    }
    printf("   nur Rauschen, %.0f min in 9 Betriebsarten (mit Mittelung): %d Dekodierungen\n", minutes, found);
    check(found == 0, "noise gives no decodes");
}

// Adds a transmission to the complex baseband of the receive path (48 kHz, 0 Hz = dial frequency).
static void addBase(std::vector<cfl>& base, q65::Mode m, const char* text, double freq, double at, double snr) {
    const std::vector<int> tones = tonesOf(text);
    const long sps = 4L * m.symbol(), first = std::lround(at * kBaseRate);
    double ph = 0;
    for (long i = 0; i < sps * q65::kSymbols; i++) {
        if (first + i >= 0 && first + i < (long)base.size()) base[(size_t)(first + i)] += std::polar((float)RadioPath::amp(snr), (float)ph);
        ph = std::fmod(ph + 2 * M_PI * (freq + tones[(size_t)(i / sps)] * m.spacing()) / kBaseRate, 2 * M_PI);
    }
}

static void part4() {
    // ---- the app's path: three slots of 15 s, the phone's clock 0.4 s fast; a weak station that sends twice
    const q65::Mode m{15, 1};
    RadioPath path(Ft8Rx::Q65 + 16 * m.submode + 256 * m.period);
    check(path.ft8.slotMs() == 15000, "slot length");
    const int64_t slot0 = 1700000010000LL - 1700000010000LL % 30000;
    std::vector<cfl> base((size_t)(45.5 * kBaseRate) + 1);
    addBase(base, m, "CQ DL1ABC JN48", 600, 0.5, -5);
    addBase(base, m, "K1ABC W9XYZ EN37", 1700, 0.5, -21.5);
    addBase(base, m, "DL1ABC HB9XYZ JN47", 600, 15.5, -15);
    addBase(base, m, "K1ABC W9XYZ EN37", 1700, 30.5, -21.5);
    int slots = 0, strong = 0, reply = 0, weak = 0, other = 0;
    path.run(base, slot0 + 400, [&](const Slot& s) {
        for (const auto& r : s.msgs) {
            printf("   Slot %d: %+d dB, DT %.2f s, %.1f Hz, %s\n", slots, r.snr, r.dt, r.freq, r.text.c_str());
            const bool near600 = std::fabs(r.freq - 600) < 4 && std::fabs(r.dt - 0.4) < 0.1;
            if (r.text == "1|CQ DL1ABC JN48" && s.startMs == slot0 && near600 && std::abs(r.snr + 5) <= 3) strong++;
            else if (r.text == "1|DL1ABC HB9XYZ JN47" && s.startMs == slot0 + 15000 && near600 && std::abs(r.snr + 15) <= 3) reply++;
            else if (r.text.size() > 2 && r.text.substr(2) == "K1ABC W9XYZ EN37" && std::fabs(r.freq - 1700) < 4) weak++;
            else other++;
        }
        slots++;
    });
    printf("   USB-Empfangsweg, 15B: %d Slots, CQ %d, Antwort %d, schwache Station %d, andere %d\n", slots, strong, reply, weak, other);
    check(slots == 3 && strong == 1 && reply == 1 && weak >= 1 && other == 0, "through the receiver");

    // an unknown setting falls back to 30A
    path.ft8.start(Ft8Rx::Q65 + 16 * 4 + 256 * 15);
    check(path.ft8.slotMs() == 30000, "fallback");
    path.ft8.start(Ft8Rx::FT8);
    check(path.ft8.slotMs() == 15000, "back to FT8");
}

int main(int argc, char** argv) {
    const int part = argc > 1 ? atoi(argv[1]) : 1;
    if (part == 1) part1(argc > 2 ? argv[2] : "vectors.txt");
    if (part == 2) part2();
    if (part == 3) part3();
    if (part == 4) part4();
    if (part < 4) printf("   Teil %d: längste Dekodierung je Slot 15 s %.0f, 30 s %.0f, 60 s %.0f, 120 s %.0f ms\n", part, g_worst[0], g_worst[1], g_worst[2], g_worst[3]);
    printf("   Teil %d: %s\n", part, g_fail ? "FEHLER" : "alles in Ordnung");
    return g_fail ? 1 : 0;
}
