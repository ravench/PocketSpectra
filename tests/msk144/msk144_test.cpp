// SPDX-License-Identifier: GPL-3.0-or-later
// MSK144: own transmitter against frames coded by WSJT-X, every kind of message, pings of a decaying meteor trail in
// noise, ten minutes of noise, short messages, time stamps, and the whole receive path of the app (../ft8/ft8_path.h).
// msk144_test <part 1-4> <vectors.txt>. Exit code 1 on any failed check.
#include "ft8_path.h"
#include "msk144_tables.h"
#include <cstdio>
#include <cstring>
#include <fstream>
#include <map>
#include <set>

using namespace msk144;
typedef std::vector<uint8_t> Bits;
constexpr int64_t kT0 = 1700000010000LL - 1700000010000LL % 15000;

static int g_fail = 0;
static void check(bool ok, const std::string& what) {
    if (!ok) { printf("   FAIL: %s\n", what.c_str()); g_fail++; }
}

// ---- transmitter

// Code word of [n] bits with [known] bits given (-1: open), from the parity checks (rows of bit numbers from 1, 0 ends)
template <int M, int W>
static Bits complete(const uint8_t (&parity)[M][W], std::vector<int> word) {
    std::vector<int> open;
    for (int i = 0; i < (int)word.size(); i++) if (word[(size_t)i] < 0) open.push_back(i);
    std::vector<std::vector<int>> eq(M, std::vector<int>(open.size() + 1));
    for (int m = 0; m < M; m++)
        for (int w = 0; w < W && parity[m][w]; w++) {
            const int b = parity[m][w] - 1;
            if (word[(size_t)b] >= 0) eq[(size_t)m].back() ^= word[(size_t)b];
            else eq[(size_t)m][(size_t)(std::find(open.begin(), open.end(), b) - open.begin())] = 1;
        }
    for (size_t c = 0; c < open.size(); c++) {
        size_t p = c;
        while (p < M && !eq[p][c]) p++;
        if (p == M) { check(false, "code word can be solved"); break; }
        std::swap(eq[p], eq[c]);
        for (size_t r = 0; r < M; r++)
            if (r != c && eq[r][c]) for (size_t k = 0; k <= open.size(); k++) eq[r][k] ^= eq[c][k];
    }
    for (size_t c = 0; c < open.size(); c++) word[(size_t)open[c]] = eq[c].back();
    return Bits(word.begin(), word.end());
}

// The tone of every bit time: offset MSK of the bits, the odd ones on I, the even ones on Q
static Bits tones(const Bits& b) {
    Bits t(b.size());
    for (size_t i = 0; i < b.size(); i++) {
        const bool same = b[i] == b[(i + 1) % b.size()];
        t[i] = i % 2 ? same : !same;
    }
    return t;
}

static Bits frame(const std::string& text) {
    ftx_message_t msg;
    check(ftx_message_encode(&msg, nullptr, text.c_str()) == FTX_MESSAGE_RC_OK, "encodable: " + text);
    std::vector<int> w(128, -1);
    for (int i = 0; i < 77; i++) w[(size_t)i] = msg.payload[i / 8] >> (7 - i % 8) & 1;
    // CRC of 13 bits over the message and six zeros
    int crc = 0;
    for (int i = 0; i < 77 + 6 + 13; i++) {
        crc = crc << 1 | (i < 77 ? w[(size_t)i] : 0);
        if (crc & 0x2000) crc ^= 0x35D7;
    }
    for (int i = 0; i < 13; i++) w[(size_t)(77 + i)] = crc >> (12 - i) & 1;
    const Bits c = complete(kParity, w);
    Bits b(kSyncWord, kSyncWord + 8);
    b.insert(b.end(), c.begin(), c.begin() + 48);
    b.insert(b.end(), kSyncWord, kSyncWord + 8);
    b.insert(b.end(), c.begin() + 48, c.end());
    return tones(b);
}

static Bits shortFrame(const std::string& calls, const std::string& report) {
    const int r = (int)(std::find(kReports, kReports + 16, report) - kReports);
    const int bits = pairHash(calls) << 4 | r;
    std::vector<int> w(32, -1);
    for (int i = 0; i < 16; i++) w[kShortBits[i]] = bits >> i & 1;
    const Bits c = complete(kParityShort, w);
    Bits b(kSyncShort, kSyncShort + 8);
    b.insert(b.end(), c.begin(), c.end());
    return tones(b);
}

// A ping: from [at] s on, rises to [amp] after [width] s and decays, as msk144sim of WSJT-X makes them. The frames run
// on with the clock of the station all the time.
struct Ping { double at, width, amp; };
static void send(std::vector<cfl>& base, const Bits& t, double freq, const std::vector<Ping>& pings) {
    double ph = 0;
    for (size_t i = 0; i < base.size(); i++) {
        double a = 0;
        for (const Ping& p : pings) {
            const double x = ((double)i / kBaseRate - p.at) / p.width;
            if (x > 0 && x < 10) a += p.amp * M_E * x * std::exp(-x);
        }
        if (a > 0) base[i] += std::polar((float)a, (float)ph);
        ph = std::fmod(ph + 2 * M_PI * (freq + (t[i / 24 % t.size()] ? 500 : -500)) / kBaseRate, 2 * M_PI);
    }
}

// ---- receivers

struct Heard { double t; Ft8Rx::Message m; };  // t: s since kT0

// Straight into Ft8Rx: the audio at 48 kHz in noise of density 1 per 2500 Hz ([amp] 1 = 0 dB)
struct Audio {
    Ft8Rx rx;
    std::mt19937 rng;
    double worst = 0, sum = 0;
    int blocks = 0;
    explicit Audio(uint32_t seed = 1) : rng(seed) { rx.start(Ft8Rx::MSK144); }
    std::vector<Heard> run(const std::vector<cfl>& base, int64_t startMs = kT0, float noise = 1) {
        std::vector<Heard> out;
        std::normal_distribution<float> nd(0.f, noise * std::sqrt(24000.f / 2500));
        std::vector<float> a(4800);
        std::vector<Ft8Rx::Message> msgs;
        for (size_t p = 0; p + a.size() <= base.size(); p += a.size()) {
            for (size_t i = 0; i < a.size(); i++) a[i] = 0.02f * ((float)M_SQRT2 * base[p + i].real() + nd(rng));
            if (!rx.feed(a.data(), a.size(), startMs + (int64_t)((p + a.size()) / 48))) continue;
            const auto t0 = std::chrono::steady_clock::now();
            const int64_t s = rx.decode(msgs);
            const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            worst = std::max(worst, ms); sum += ms; blocks++;
            for (const auto& m : msgs) out.push_back({(double)(s - kT0) / 1000 + m.dt, m});
        }
        return out;
    }
};

static std::vector<cfl> silence(double s) { return std::vector<cfl>((size_t)(s * kBaseRate)); }
static double level(double db) { return std::pow(10, db / 20); }

int main(int argc, char** argv) {
    if (argc < 3) return 2;
    const int part = atoi(argv[1]);
    std::map<std::string, Bits> vec;
    std::vector<std::string> order;
    std::ifstream in(argv[2]);
    for (std::string l; std::getline(in, l);) {
        const size_t p = l.find('|');
        if (l.empty() || l[0] == '#' || p == std::string::npos) continue;
        order.push_back(l.substr(0, p));
        for (char c : l.substr(p + 1)) vec[order.back()].push_back(c == '1');
    }
    if (part == 1) {
        // ---- our frames against those of WSJT-X
        int same = 0, whole = 0;
        for (const auto& t : order) {
            const size_t e = t.find('>');
            Bits own;
            if (vec[t].size() == 40) own = shortFrame(t.substr(1, e - 1), t.substr(e + 2));
            // ft8_lib does not code these or, for a CQ of a long callsign and RR73, codes them in the other valid way
            else if (t[0] == '<' || t.find(" R JN") != t.npos || t.find("PJ4/") != t.npos || t.find("RR73") != t.npos) continue;
            else own = frame(t);
            whole++;
            same += own == vec[t];
            check(own == vec[t], "frame as in WSJT-X: " + t);
        }
        printf("   Sender: %d von %d Rahmen wie von WSJT-X\n", same, whole);

        // ---- every kind of message, with every offset a station may have
        int ok = 0, all = 0;
        for (double off : {-190., -101., -3.3, 0., 77., 190.})
            for (const auto& t : order) {
                if (vec[t].size() == 40) continue;
                Audio a;
                auto base = silence(4.3);
                // the contest message carries its callsigns as hashes: they have to be heard before
                if (t[0] == '<') {
                    send(base, frame("CQ PA3XYZ/P JO22"), 1500, {{0.3, 0.1, level(12)}});
                    send(base, frame("CQ G4XYZ IO91"), 1500, {{1.5, 0.1, level(12)}});
                }
                send(base, vec[t], 1500 + off, {{2.8, 0.1, level(10)}});
                all++;
                bool got = false;
                for (const auto& h : a.run(base)) {
                    if (h.m.text == t) {
                        got = true;
                        check(std::fabs(h.m.freq - 1500 - off) < 8, "frequency");
                        check(h.t > 2.75 && h.t < 3.3, "time of the ping " + std::to_string(h.t));
                    } else check(t[0] == '<' && h.m.text.substr(0, 2) == "CQ", "wrong text: " + h.m.text);
                }
                ok += got;
                if (!got) printf("   fehlt: %s bei %+.0f Hz\n", t.c_str(), off);
            }
        printf("   Meldungsarten: %d von %d\n", ok, all);
        check(ok == all, "every message");
    } else if (part == 2) {
        // ---- pings in noise: decoded at least once
        const std::string text = "DL1ABC HB9XYZ R-07";
        struct Row { double width; int from, to; int all, none; };
        for (const Row& r : {Row{0.12, -5, 4, 1, -5}, Row{0.05, -2, 8, 5, -2}, Row{0.5, -8, 0, -3, -8}}) {
            printf("   %3.0f ms:", r.width * 1000);
            for (int db = r.from; db <= r.to; db++) {
                Audio a((uint32_t)(db + 100));
                const double gap = std::max(1.5, 10 * r.width);
                const int n = r.width < 0.2 ? 40 : 20;
                auto base = silence(1 + n * gap);
                std::vector<Ping> p;
                for (int i = 0; i < n; i++) p.push_back({1 + i * gap, r.width, level(db)});
                send(base, frame(text), 1530, p);
                std::set<int> got;
                double err = 0;
                int count = 0;
                for (const auto& h : a.run(base)) {
                    check(h.m.text == text, "wrong text: " + h.m.text);
                    got.insert((int)((h.t - 1) / gap));
                    err += h.m.snr - db; count++;
                }
                printf(" %d dB %.0f%%", db, 100. * (double)got.size() / n);
                if (db >= r.all) check((double)got.size() >= 0.95 * n, "pings at this level");
                if (db == r.none) check((double)got.size() <= 0.3 * n, "hardly any below the threshold");
                if (db == r.to) printf("   (SNR im Mittel %+.1f dB daneben)", err / std::max(count, 1));
            }
            printf("\n");
        }
    } else if (part == 3) {
        // ---- ten minutes of noise, with callsigns known, so that short messages count as well
        Audio a(77);
        auto start = silence(3);
        send(start, frame("DL1ABC HB9XYZ JN47"), 1500, {{1, 0.1, level(12)}});
        check(!a.run(start).empty(), "callsigns heard");
        const auto h = a.run(silence(600), kT0 + 3000);
        printf("   10 min Rauschen: %zu Dekodierungen, %.1f ms je Block, längster %.0f ms (alle %.0f ms einer)\n", h.size(), a.sum / a.blocks, a.worst, kStep / 12.);
        for (const auto& m : h) printf("   %s\n", m.m.text.c_str());
        check(h.empty(), "nothing in noise");

        // ---- short messages: count from the second on, when both callsigns were heard, and only then
        const std::string t = "<DL1ABC HB9XYZ> R+03";
        for (int known = 0; known < 2; known++)
            for (int db = known ? 0 : 12; db <= (known ? 8 : 12); db += 2) {
                Audio s((uint32_t)db + 5);
                auto base = silence(3 + 30);
                if (known) send(base, frame("DL1ABC HB9XYZ JN47"), 1500, {{1, 0.1, level(12)}});
                std::vector<Ping> p;
                for (int i = 0; i < 20; i++) p.push_back({3 + 1.5 * i, 0.05, level(db)});
                send(base, shortFrame("DL1ABC HB9XYZ", "R+03"), 1520, p);
                std::set<int> got;
                for (const auto& m : s.run(base)) {
                    if (m.t < 2.9) continue;
                    check(m.m.text == t, "wrong text: " + m.m.text);
                    got.insert((int)((m.t - 3) / 1.5));
                }
                printf("   Kurzmeldung, Rufzeichen %s, 50 ms, %d dB: %zu von 20 Pings\n", known ? "bekannt" : "unbekannt", db, got.size());
                if (!known) check(got.empty(), "no short message of unknown stations");
                if (known && db >= 6) check(got.size() >= 17, "short messages");
            }
    } else {
        // ---- the way through the receiver: carrier, USB, its level control; noise as in ft8_path.h
        for (int narrow = 0; narrow < 2; narrow++) {
            for (int db = narrow ? 1 : -3; db <= 3; db += 2) {
                RadioPath path(Ft8Rx::MSK144, narrow == 1);
                const int n = narrow ? 13 : 6;
                auto base = silence(1.5 + n);
                std::vector<Ping> p;
                for (int i = 0; i < n; i++) p.push_back({1 + i * 1., 0.12, RadioPath::amp(db)});
                send(base, frame("CQ DL1ABC JN48"), 1440, p);
                std::set<int> got;
                double late = 0;
                size_t fed = 0;
                path.run(base, kT0 + 7000, [&](const Slot& s) {
                    fed = path.fed;
                    for (const auto& m : s.msgs) {
                        check(m.text == "CQ DL1ABC JN48", "wrong text: " + m.text);
                        check(std::fabs(m.freq - 1440) < 12, "frequency");
                        const double t = (double)(s.startMs - kT0) / 1000 - 7 + m.dt;
                        check(t > 0.95 && std::fmod(t, 1) < 0.6, "time of the ping " + std::to_string(t));
                        got.insert((int)t);
                        late = std::max(late, (double)fed / path.kFs - t);
                    }
                });
                printf("   USB-Träger, %.2f MS/s, 120 ms, %+d dB: %zu von %d Pings, spätestens %.1f s danach\n", path.kFs / 1e6, db, got.size(), n, late);
                if (db >= 1) check((int)got.size() >= n - 1, "pings through the receiver");
                check(late < 1.0, "shown at once");
            }
        }
        // ---- a gap in the samples: the time stamps follow the clock
        Audio a;
        auto base = silence(2);
        send(base, frame("CQ DL1ABC JN48"), 1500, {{1, 0.1, level(10)}});
        const auto h1 = a.run(base), h2 = a.run(base, kT0 + 5000);
        check(!h1.empty() && std::fabs(h1[0].t - 1.1) < 0.2, "time before the gap");
        check(!h2.empty() && std::fabs(h2[0].t - 6.1) < 0.2, "time after the gap");
        printf("   Lücke im Empfang: Pings bei %.1f und %.1f s\n", h1.empty() ? 0 : h1[0].t, h2.empty() ? 0 : h2[0].t);
    }
    printf(g_fail ? "   MSK144 Teil %d FAIL (%d)\n" : "   MSK144 Teil %d ok\n", part, g_fail);
    return g_fail ? 1 : 0;
}
