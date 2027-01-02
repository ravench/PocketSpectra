// SPDX-License-Identifier: GPL-2.0-or-later
// DVB-S and DVB-S2 receiver (dvb_fec.h, dvbs_demod.h, dvbs_rx.h) against a transmitter of its own
// (dvbs_tx.h) and against symbols made by GNU Radio's gr-dtv and by leandvbtx (vectors/).
//   dvbs_test fec | vectors DIR | rx | table | noise | gen N FILE
#include "dvbs_rx.h"
#include "dvbs_tx.h"
#include <cstdarg>
#include <cstdio>
#include <ctime>
#include <set>

using namespace dvb;
static int fails = 0;
static double cpuAll() { timespec t; clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &t); return (double)t.tv_sec + 1e-9 * (double)t.tv_nsec; }
static std::string f(const char* fmt, ...) { char b[500]; va_list a; va_start(a, fmt); vsnprintf(b, sizeof b, fmt, a); va_end(a); return b; }
static void check(bool ok, const std::string& s) { printf("   %s %s\n", ok ? "OK  " : "FAIL", s.c_str()); fflush(stdout); if (!ok) fails++; }

struct Result {
    DvbsRx::Status st;
    size_t good = 0, bad = 0;   // packets as sent, others
    uint32_t first = 0, last = 0;
    double lockS = -1, load = 0;
    size_t gaps = 0;            // packets missing between the first and the last
};

static Result receive(const std::vector<uint8_t>& u8, double fs, int rs, double at, double range = 100000) {
    static DvbsRx rx;
    Result r;
    std::mutex m;
    std::set<uint32_t> got;
    rx.onTs = [&](const uint8_t* p, size_t n) {
        std::lock_guard<std::mutex> l(m);
        for (size_t i = 0; i < n; i++) { uint32_t k; if (tx::good(p + 188 * i, &k)) { r.good++; got.insert(k); } else { r.bad++; if (getenv("V")) {
            uint8_t want[188]; int d = 0;
            const uint32_t k0 = got.empty() ? 0 : *got.rbegin();
            int bestD = 999; uint32_t bk = 0;
            for (uint32_t q = k0; q < k0 + 40; q++) { tx::packet(q, want); d = 0; for (int j = 0; j < 188; j++) d += want[j] != p[188 * i + (size_t)j]; if (d < bestD) { bestD = d; bk = q; } }
            printf("      wrong after %u: like %u, %d bytes differ, %02x %02x\n", k0, bk, bestD, p[188 * i], p[188 * i + 1]);
        } } }
    };
    rx.setLossless(true);
    rx.configure((uint32_t)fs, rs, at, range);
    const double t0 = cpuAll();
    for (size_t i = 0; i < u8.size(); i += 16384) {
        rx.onSamples(&u8[i], std::min<size_t>(16384, u8.size() - i));
        if (r.lockS < 0 && rx.status().phase == 2) r.lockS = (double)i / 2 / fs;
    }
    rx.drain();
    r.load = (cpuAll() - t0) / ((double)u8.size() / 2 / fs);
    r.st = rx.status();
    rx.reset();
    if (!got.empty()) { r.first = *got.begin(); r.last = *got.rbegin(); r.gaps = r.last - r.first + 1 - got.size(); }
    return r;
}

static double sent = 0;  // packets in the last signal made
static std::vector<cf> s2(int modcod, bool sh, bool pil, int ro, size_t symbols) {
    tx::S2 t(modcod, sh, pil, ro);
    std::vector<cf> o;
    while (o.size() < symbols) t.frame(o);
    sent = t.sent();
    return o;
}
static std::vector<cf> s1(int rate, size_t symbols) { tx::S1 t(rate); std::vector<cf> o; while (o.size() < symbols) t.packets(8, o); sent = t.sent(); return o; }

// ---------------------------------------------------------------- error correction alone
static void fec() {
    printf("LDPC and BCH: every code, noise 0.6 dB above the standard's threshold (QPSK)\n");
    // thresholds: EN 302 307-1 table 13
    std::mt19937 g(1);
    std::normal_distribution<float> nd;
    LdpcDecoder ld;
    for (int t2 = 0; t2 < 2; t2++) for (int sh = 0; sh < 2; sh++) {
        std::string line;
        bool all = true;
        for (int r = 0; r < kRates; r++) {
            const auto* L = LdpcCode::get(sh, r, t2);
            const auto* B = BchCode::get(sh, r, t2);
            if (!L || !B) continue;
            static const float th[kRates] = {-2.35f, -1.24f, -.3f, 1, 2.23f, 3.1f, 4.03f, 4.68f, 5.18f, 6.2f, 6.42f, 0};
            const float es = th[r] + (sh ? 0.9f : 0.6f), n0 = (float)std::pow(10, -es / 10);
            int bad = 0, its = 0;
            for (int k = 0; k < 3; k++) {
                std::vector<uint8_t> in((size_t)L->k), c((size_t)L->n), out((size_t)L->n);
                for (int i = 0; i < B->k(); i++) in[(size_t)i] = g() & 1;
                B->encode(in.data());
                L->encode(in.data(), c.data());
                std::vector<int8_t> llr(c.size());
                for (size_t i = 0; i < c.size(); i++) {
                    const float y = (c[i] ? -1.f : 1.f) * (float)std::sqrt(0.5) + std::sqrt(n0 / 2) * nd(g);
                    llr[i] = (int8_t)std::max(-120.f, std::min(120.f, 4 * 4 * y * (float)std::sqrt(0.5) / n0));
                }
                const int it = ld.decode(*L, llr.data(), out.data(), 50);
                its += it < 0 ? 50 : it;
                if (B->decode(out.data()) < 0 || memcmp(out.data(), in.data(), (size_t)B->k())) bad++;
            }
            all &= bad == 0;
            line += f(" %s%s(%d)", rateName(r), bad ? "!" : "", its / 3);
        }
        check(all, f("%s %s:%s", t2 ? "DVB-T2" : "DVB-S2", sh ? "short " : "normal", line.c_str()));
    }
    bool ok = true;
    for (int sh = 0; sh < 2; sh++) for (int r : {R1_2, R2_3, R8_9}) {
        const auto* B = BchCode::get(sh, r);
        const int t = sh ? 12 : r == R1_2 ? 12 : r == R2_3 ? 10 : 8;
        for (int e = 0; e <= t; e++) {
            std::vector<uint8_t> a((size_t)B->n());
            for (int i = 0; i < B->k(); i++) a[(size_t)i] = g() & 1;
            B->encode(a.data());
            auto b = a;
            std::set<int> at;
            while ((int)at.size() < e) at.insert((int)(g() % (unsigned)B->n()));
            for (int i : at) b[(size_t)i] ^= 1;
            ok &= B->decode(b.data()) == e && a == b;
        }
    }
    check(ok, "BCH: up to 8, 10 and 12 errors a block");
    ok = true;
    int beyond = 0;
    for (int e = 0; e <= 10; e++) for (int k = 0; k < 20; k++) {
        uint8_t a[204], b[204];
        for (auto& x : a) x = (uint8_t)g();
        rs204Encode(a);
        memcpy(b, a, 204);
        std::set<int> at;
        while ((int)at.size() < e) at.insert((int)(g() % 204));
        for (int i : at) b[i] = (uint8_t)(b[i] ^ (1 + g() % 255));
        const int n = rs204Decode(b);
        if (e <= 8) ok &= n == e && !memcmp(a, b, 204); else beyond += n < 0;
    }
    check(ok && beyond >= 39, f("Reed-Solomon: 8 wrong bytes corrected, 9 and more refused (%d of 40)", beyond));
}

// ---------------------------------------------------------------- symbols from other encoders
static std::vector<cf> load(const std::string& p) {
    std::vector<cf> o;
    FILE* fp = fopen(p.c_str(), "rb");
    if (!fp) return o;
    int8_t b[2];
    while (fread(b, 1, 2, fp) == 2) o.push_back(cf(b[0], b[1]) / 80.f);
    fclose(fp);
    return o;
}

static void vectors(const std::string& dir) {
    printf("Symbols made by other encoders\n");
    static const struct { const char* file; int modcod; bool pil; size_t want; } v[] = {
        {"grdtv_qpsk12_short_pilots.bin", 4, true, 8}, {"grdtv_8psk35_short.bin", 12, false, 10}, {"grdtv_16apsk34_short.bin", 19, false, 14}, {"grdtv_32apsk56_short.bin", 26, false, 16}};
    for (const auto& c : v) {
        const auto s = load(dir + "/" + c.file);
        S2Demod d;
        d.reset(1e6);
        LdpcDecoder ld;
        BbDeframer bb;
        size_t good = 0, wrong = 0, frames = 0, fixed = 0;
        bb.onPacket = [&](const uint8_t* p, bool) { uint32_t k; if (tx::good(p, &k)) good++; else wrong++; };
        d.onFrame = [&](S2Frame&& fr) {
            if (fr.modcod != c.modcod || !fr.shortFrame || fr.pilots != c.pil) return;
            const auto* L = LdpcCode::get(true, modcod(fr.modcod).rate);
            const auto* B = BchCode::get(true, modcod(fr.modcod).rate);
            std::vector<uint8_t> bits((size_t)L->n);
            const int it = ld.decode(*L, fr.llr.data(), bits.data(), 5);
            const int e = B->decode(bits.data());
            if (it < 0 || e < 0) return;
            fixed += (size_t)e;
            bbScramble(bits.data(), B->k());
            if (bb.frame(bits.data(), B->k())) frames++;
        };
        d.feed(s.data(), s.size());
        check(good >= c.want && !wrong, f("gr-dtv %-9s short%s: %zu frames, %zu packets, %zu wrong, roll-off %d", modcodName(c.modcod).c_str(), c.pil ? " pilots" : "", frames, good, wrong, bb.info().rolloff));
    }
    const auto s = load(dir + "/leandvbtx_34.bin");
    S1Demod d;
    d.reset(1e6);
    size_t good = 0, wrong = 0;
    d.onPacket = [&](const uint8_t* p, bool) { uint32_t k; if (tx::good(p, &k)) good++; else wrong++; };
    for (size_t i = 0; i < s.size(); i += 1000) d.feed(&s[i], std::min<size_t>(1000, s.size() - i));
    check(good >= 20 && !wrong && d.rate() == R3_4, f("leandvbtx DVB-S 3/4: %zu packets, %zu wrong", good, wrong));
}

// ---------------------------------------------------------------- the whole receiver
static void rx() {
    printf("Whole receiver from 8-bit samples\n");
    struct Case { int modcod; bool sh, pil; int ro; double fs, rs; bool given; double off, ppm, lw, over; bool mirror; };
    // modcod < 0: DVB-S with that rate; over: dB above the threshold
    static const Case c[] = {
        {-R1_2, 0, 0, 35, 2.4e6, 250000, false, 37000, 20, 5, 1.5, false},
        {-R3_4, 0, 0, 35, 2.4e6, 1e6, false, -41000, -30, 20, 2, true},
        {-R7_8, 0, 0, 35, 2.4e6, 333000, true, 60000, 0, 5, 2, false},
        {4, false, true, 35, 2.4e6, 333000, false, 52000, 25, 10, 1, false},
        {6, false, false, 20, 2.4e6, 1.5e6, false, -80000, 10, 20, 1.5, false},
        {5, true, false, 20, 2.4e6, 66000, false, 12000, 0, 2, 1.5, false},
        {14, false, true, 25, 2.4e6, 500000, false, 30000, -20, 2, 1, true},
        {12, false, false, 20, 2.4e6, 1e6, true, 30000, 0, 2, 2, false},
        {19, false, true, 20, 5e6, 2e6, false, 90000, 5, 5, 1.5, false},
        {25, false, true, 20, 5e6, 2e6, true, 90000, 5, 5, 2, false},
        {4, false, true, 20, 2.4e6, 35000, false, 9000, 20, 1, 1.5, false},
        {13, false, true, 20, 6e6, 4e6, true, 50000, 5, 20, 1, false},
        {7, false, false, 20, 20e6, 10e6, true, 50000, 5, 20, 1.5, false},
        {-R3_4, 0, 0, 35, 20e6, 10e6, true, 50000, 5, 20, 1.5, false},
    };
    static const float th1[kRates] = {0, 0, 0, 4.1f, 0, 5.9f, 6.9f, 0, 7.9f, 0, 0, 8.5f};
    static const int only = getenv("ONLY") ? atoi(getenv("ONLY")) : -1;  // one case while looking for a fault
    int at = -1;
    for (const auto& k : c) {
        if (++at != only && only >= 0) continue;
        const bool one = k.modcod < 0;
        const size_t n = (size_t)std::max(k.rs * (k.given ? 0.8 : 1.4), one ? 200000.0 : 330000.0);
        const auto s = one ? s1(-k.modcod, n) : s2(k.modcod, k.sh, k.pil, k.ro, n);
        tx::Channel ch;
        ch.fs = k.fs; ch.rs = k.rs; ch.offset = k.off; ch.ppm = k.ppm; ch.linewidth = k.lw; ch.mirror = k.mirror; ch.alpha = k.ro / 100.0;
        ch.esn0 = (one ? th1[-k.modcod] : s2Threshold(k.modcod)) + k.over;
        // one frame may be lost while the filter changes to the roll-off just read
        const size_t oneFrame = one ? 0 : 40;
        const auto r = receive(tx::send(s, ch), k.fs, k.given ? (int)k.rs : 0, 0, 120000);
        const double off = k.mirror ? -k.off : k.off;
        const std::string mode = one ? std::string("QPSK ") + rateName(-k.modcod) : modcodName(k.modcod);
        check(r.st.phase == 2 && r.st.mode == mode && r.st.standard == (one ? 1 : 2) && r.last > 0.88 * sent && (double)r.good > (k.given ? 0.3 : 0.2) * sent && r.bad == 0 && r.gaps <= oneFrame && std::fabs(r.st.offsetHz - off) < 0.01 * k.rs &&
                  std::fabs(r.st.symbolRate / k.rs - 1) < 2e-4 && (r.st.inverted == k.mirror || one),
              f("%-6s %-11s %s%s %4.0f kS/s %+3.0f kHz %+3.0f ppm%s, Es/N0 %.1f dB: %s, lock %.2f s, %zu packets, %zu wrong, %zu missing of %.0f sent, MER %.1f, offset %+.0f, %.1f it, roll-off %d, CPU %.2f",
                one ? "DVB-S" : "DVB-S2", mode.c_str(), k.sh ? "short" : "normal", k.pil ? " pilots" : "", k.rs / 1e3, k.off / 1e3, k.ppm, k.mirror ? " mirrored" : "", ch.esn0, k.given ? "given" : "found", r.lockS, r.good, r.bad, r.gaps, sent,
                (double)r.st.mer, r.st.offsetHz, (double)r.st.iterations, r.st.rolloff, r.load));
    }
}

static void table() {
    printf("Packets received of those sent after the lock, by Es/N0 over the standard's threshold (333 kS/s, oscillator 2 Hz wide, APSK 0.3 Hz)\n");
    static const float th1[kRates] = {0, 0, 0, 4.1f, 0, 5.9f, 6.9f, 0, 7.9f, 0, 0, 8.5f};
    for (int m : {-R1_2, -R3_4, -R7_8, 1, 4, 7, 11, 14, 17, 19, 23, 26}) {
        const bool one = m < 0;
        const auto s = one ? s1(-m, 400000) : s2(m, false, true, 20, 500000);
        std::string line;
        double at1 = 0;
        for (double over : {0.0, 0.5, 1.0, 2.0}) {
            tx::Channel ch;
            ch.linewidth = m > 17 ? 0.3 : 2; ch.offset = 20000; ch.alpha = one ? 0.35 : 0.2;
            ch.esn0 = (one ? th1[-m] : s2Threshold(m)) + over;
            const auto r = receive(tx::send(s, ch), ch.fs, (int)ch.rs, 0, 50000);
            // packets there should be between the first one and the end of the signal
            const double share = r.good ? (double)r.good / (double)(r.good + r.gaps) : 0;
            line += f("  %+.1f dB %3.0f %%", over, 100 * share);
            if (over == 1) at1 = share;
        }
        check(at1 > 0.99, f("%-6s %-11s (%5.2f dB)%s", one ? "DVB-S" : "DVB-S2", one ? (std::string("QPSK ") + rateName(-m)).c_str() : modcodName(m).c_str(), (double)(one ? th1[-m] : s2Threshold(m)), line.c_str()));
    }
}

static void noise() {
    printf("Nothing but noise\n");
    std::mt19937 g(3);
    std::normal_distribution<float> nd;
    std::vector<uint8_t> n(1 << 24);
    for (auto& x : n) x = (uint8_t)std::max(0.f, std::min(255.f, 128 + 25 * nd(g)));
    for (int rs : {0, 333000}) {
        DvbsRx rx;
        size_t packets = 0;
        rx.onTs = [&](const uint8_t*, size_t k) { packets += k; };
        rx.setLossless(true);
        rx.configure(2400000, rs, 0, 250000);
        const double t0 = cpuAll();
        size_t locks = 0, tries = 0, blocks = 0;
        for (double t = 0; t < 600 * 2.4e6; t += 65536) {
            rx.onSamples(&n[2 * (g() % (n.size() / 2 - 65536))], 131072);
            const int p = rx.status().phase;
            locks += p == 2; tries += p == 1; blocks++;
        }
        check(!packets && !locks, f("10 minutes at 2.4 MS/s, symbol rate %s: %zu packets, %zu locks, %.1f %% of the time a try, CPU %.2f", rs ? "333 kS/s" : "automatic", packets, locks, 100.0 * (double)tries / (double)blocks, (cpuAll() - t0) / 600));
    }
    // the demodulators themselves
    std::vector<cf> z(1 << 22);
    for (auto& v : z) v = cf(nd(g), nd(g));
    S2Demod a; S1Demod b;
    size_t fr = 0, pk = 0;
    a.onFrame = [&](S2Frame&&) { fr++; };
    b.onPacket = [&](const uint8_t*, bool) { pk++; };
    a.reset(1e5); b.reset(1e5);
    const double t0 = cpuAll();
    for (int k = 0; k < 14; k++) for (size_t i = 0; i < z.size(); i += 4096) a.feed(&z[i], 4096);
    const double t1 = cpuAll();
    for (int k = 0; k < 14; k++) for (size_t i = 0; i < z.size(); i += 4096) b.feed(&z[i], 4096);
    const double all = 14.0 * (double)z.size();
    check(!pk && fr < 5, f("%.0f million symbols of noise: %zu DVB-S packets, %zu DVB-S2 frames; %.1f and %.1f million symbols a second", all / 1e6, pk, fr, all / (cpuAll() - t1) / 1e6, all / (t1 - t0) / 1e6));
}

// packets for the other encoders: dvbs_test gen 400 in.ts
static void gen(int n, const char* path) {
    FILE* fp = fopen(path, "wb");
    for (int i = 0; i < n; i++) { uint8_t p[188]; tx::packet((uint32_t)i, p); fwrite(p, 1, 188, fp); }
    fclose(fp);
}

int main(int c, char** v) {
    const std::string w = c > 1 ? v[1] : "";
    if (w == "fec") fec();
    else if (w == "vectors") vectors(v[2]);
    else if (w == "rx") rx();
    else if (w == "table") table();
    else if (w == "noise") noise();
    else if (w == "gen") gen(atoi(v[2]), v[3]);
    else return 2;
    return fails ? 1 : 0;
}
