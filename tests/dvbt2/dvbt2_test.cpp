// SPDX-License-Identifier: GPL-2.0-or-later
// Host test of the DVB-T2 receiver with its own transmitter (dvbt2_tx.h) and signals of GNU Radio's.
//   dvbt2_test            the test run (every third of the frame shapes)
//   dvbt2_test all        with every shape; or one part: tables shapes [3: every third] special lite offsets echoes nothing threads
//   dvbt2_test vectors DIR   signals of GNU Radio's transmitter (gr-dtv), made with grdtv_tx.py
//   dvbt2_test iq FILE bandwidth(1..5) C/N Hz ppm rate bytes   the same from a file of grdtv_tx.py
//   dvbt2_test sens       block errors over C/N for some usual settings
//   dvbt2_test load [n]   processor time per stage with n FEC threads
#include "dvbt2_frame.h"
#include "dvbt2_rx.h"
#include "dvbt2_tx.h"
#include <chrono>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>

using dvb::DvbT2Rx;
using namespace t2tx;

static int bad = 0, done = 0;
static void check(bool ok, const char* what) {
    done++;
    if (!ok) { bad++; printf("  FAILED: %s\n", what); }
}

struct Result {
    uint64_t good = 0, wrong = 0, holes = 0, nulls = 0, common = 0;
    int64_t first = -1;
    double seconds = 0, signal = 0;
    DvbT2Rx::Status st;
    std::array<double, 8> load{};
};
struct Options {
    int frames = 5, bw = DvbT2Rx::k8, profile = DvbT2Rx::kAny, plp = -1, threads = 0, iterations = 25;
    bool bytes = true, autoBw = false;
    double lead = 0.01;     // seconds of noise in front
    double hz = 0;          // where the receiver is told to look
};

static Result run(const Config& c, Channel ch, const Options& o) {
    Tx tx(c);
    ch.fe = DvbT2Rx::elementaryRate(o.bw);
    ch.occupied = ktotal(c.log2n) / std::pow(2.0, c.log2n);
    Air air(ch);
    DvbT2Rx rx;
    rx.setOffset(o.hz);
    rx.setup(ch.fs, o.autoBw ? DvbT2Rx::kAuto : o.bw, o.profile);
    rx.setPlp(o.plp);
    rx.setMaxIterations(o.iterations);
    Result r;
    size_t at = 0, commonAt = c.plps.size();
    for (size_t i = c.plps.size(); i-- > 0;) {
        if (o.plp >= 0 ? c.plps[i].id == o.plp : c.plps[i].type > 0) at = i;
        if (c.plps[i].type == 0) commonAt = i;
    }
    const int id = c.plps[at].id;
    int64_t last = -1, lastC = -1;
    std::vector<size_t> index[2];
    std::mutex mx;
    rx.onTs = [&](const uint8_t* p, size_t n) {
        std::lock_guard<std::mutex> lk(mx);
        for (; n; n--, p += 188) {
            const int pid = (p[1] & 0x1f) << 8 | p[2];
            if (pid == 0x1fff) { r.nulls++; continue; }
            const bool com = pid - 256 != id;
            if (com && (commonAt == c.plps.size() || pid - 256 != c.plps[commonAt].id)) { r.wrong++; continue; }
            const auto& s = tx.sent((int)(com ? commonAt : at));
            auto& ix = index[com];
            for (size_t j = ix.empty() ? 0 : ix.back() + 1; j < s.size(); j++) if (s[j][1] != 0x1f) ix.push_back(j);
            const int64_t k = (int64_t)p[4] << 24 | p[5] << 16 | p[6] << 8 | p[7];
            if (k >= (int64_t)ix.size() || memcmp(s[ix[(size_t)k]].data(), p, 188)) { r.wrong++; continue; }
            int64_t& l = com ? lastC : last;
            if (l >= 0 && k != l + 1) r.holes++;
            l = k;
            if (com) r.common++; else { if (r.first < 0) r.first = k; r.good++; }
        }
    };
    std::vector<cf> x, y;
    std::vector<uint8_t> b;
    std::vector<std::vector<uint8_t>> stream;
    auto send = [&](const std::vector<cf>& e) {
        y.clear();
        air.run(e, y);
        r.signal += (double)y.size() / ch.fs;
        for (size_t i = 0; i < y.size(); i += 40000) {
            const std::vector<cf> part(y.begin() + (long)i, y.begin() + (long)std::min(y.size(), i + 40000));
            b.clear();
            if (o.bytes || o.threads) air.bytes(part, b);
            if (o.threads) stream.push_back(b);
            else if (o.bytes) rx.onSamples(b.data(), b.size());
            else rx.process(part.data(), part.size());
        }
    };
    send(std::vector<cf>((size_t)(o.lead * ch.fe), cf(0)));
    for (int f = 0; f < o.frames; f++) { x.clear(); tx.frame(x); send(x); }
    const auto before = rx.status();  // what follows is not a whole frame
    x.clear();
    Tx::p1(x, c.lite ? 3 : 0, tx.s2());
    x.resize(x.size() + 40000);
    send(x);
    if (o.threads) {
        rx.start(o.threads);
        const auto t0 = std::chrono::steady_clock::now();
        size_t fed = 0;
        for (auto& v : stream) {
            rx.onSamples(v.data(), v.size());
            if (++fed * 40000 > 0.3 * ch.fs) { rx.flush(); fed = 0; }  // a speed test must not lose anything
        }
        rx.flush();
        r.seconds = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    }
    r.st = rx.status();
    if (!o.threads) r.st.snr = before.snr;
    r.load = rx.load();
    return r;
}

static void show(const char* name, const Result& r) {
    printf("%-36s %s%dK GI %-6s PP%d%s %5llu packets, %llu wrong, %llu gaps, %llu/%llu blocks bad, it %.1f, SNR %.1f MER %.1f, %+.0f Hz %+.1f ppm, L1 err %llu\n",
           name, r.st.locked ? "" : "NO LOCK ", r.st.fft / 1024, dvb::t2::guardName(r.st.gi), r.st.pp, r.st.extended ? "e" : " ",
           (unsigned long long)r.good, (unsigned long long)r.wrong, (unsigned long long)r.holes, (unsigned long long)r.st.blockErrors,
           (unsigned long long)r.st.blocks, r.st.iterations, r.st.snr, r.st.mer, r.st.cfoHz, r.st.ppm, (unsigned long long)r.st.l1Errors);
    fflush(stdout);
}

// ---- cells per symbol, tables 47 to 49 typed in from the standard ---------------------------------

static void tables() {
    const int cP2[6] = {558, 1118, 2236, 4472, 8944, 22432}, cP2Miso[6] = {546, 1098, 2198, 4398, 8814, 17612};
    const int data[6][2][8] = {
        {{764, 768, 798, 804, 818, 0, 0, 0}, {}}, {{1522, 1532, 1596, 1602, 1632, 0, 1646, 0}, {}}, {{3084, 3092, 3228, 3234, 3298, 0, 3328, 0}, {}},
        {{6208, 6214, 6494, 6498, 6634, 0, 6698, 6698}, {6296, 6298, 6584, 6588, 6728, 0, 6788, 6788}},
        {{12418, 12436, 12988, 13002, 13272, 13288, 13416, 13406}, {12678, 12698, 13262, 13276, 13552, 13568, 13698, 13688}},
        {{0, 24886, 0, 26022, 0, 26592, 26836, 26812}, {0, 25412, 0, 26572, 0, 27152, 27404, 27376}}};
    const int fc[6][2][7] = {
        {{568, 710, 710, 780, 780, 0, 0}, {}}, {{1136, 1420, 1420, 1562, 1562, 0, 1632}, {}}, {{2272, 2840, 2840, 3124, 3124, 0, 3266}, {}},
        {{4544, 5680, 5680, 6248, 6248, 0, 6532}, {4608, 5760, 5760, 6336, 6336, 0, 6624}},
        {{9088, 11360, 11360, 12496, 12496, 13064, 13064}, {9280, 11600, 11600, 12760, 12760, 13340, 13340}},
        {{0, 22720, 0, 24992, 0, 26128, 0}, {0, 23200, 0, 25520, 0, 26680, 0}}};
    const int tr[6] = {10, 18, 36, 72, 144, 288};
    int n = 0;
    bool ok = true;
    for (int z = 0; z < 6; z++) for (int e = 0; e < (z >= 3 ? 2 : 1); e++) for (int pp = 1; pp <= 8; pp++) if (data[z][e][pp - 1])
        for (int t = 0; t < 2; t++) for (int gi = 0; gi < dvb::t2::kGis; gi++) {
            const bool closing = dvb::t2::closingSymbol(10 + z, gi, pp, false);
            if ((gi && !closing) || (closing && !fc[z][e][pp - 1])) continue;
            dvb::t2::Mode m;
            m.log2n = 10 + z; m.pp = pp; m.ext = e; m.tr = t; m.lf = dvb::t2::p2Symbols(m.log2n) + 19; m.gi = gi;
            const dvb::t2::FrameMap f(m);
            n++;
            for (int l = 0; l < m.lf; l++) {
                const bool last = closing && l == m.lf - 1;
                const int want = l < f.np2 ? cP2[z] : (last ? fc[z][e][pp - 1] : data[z][e][pp - 1]) - t * tr[z];
                if ((int)f.map(l).cell.size() == want) continue;
                ok = false;
                printf("  %dK PP%d e%d tr%d l %d: %zu cells, not %d\n", 1 << z, pp, e, t, l, f.map(l).cell.size(), want);
                break;
            }
        }
    for (int z = 0; z < 6; z++) {
        dvb::t2::Mode m;
        m.log2n = 10 + z; m.pp = z == 5 ? 4 : 1; m.miso = true; m.lf = 40; m.gi = 1;
        if ((int)dvb::t2::FrameMap(m).map(0).cell.size() != cP2Miso[z]) { ok = false; printf("  P2 MISO %dK\n", 1 << z); }
    }
    printf("cells per symbol: %d settings\n", n);
    check(ok, "cells per symbol as in tables 47 to 49");
}

static Config config(int log2n, int gi, int pp, bool ext, int lf, Plp p) {
    Config c;
    c.log2n = log2n; c.gi = gi; c.pp = pp; c.ext = ext; c.lf = lf; c.plps = {p};
    return c;
}
static Plp plp(int mod, int rate, bool shortFrame, bool rotation) {
    Plp p;
    p.mod = mod; p.rate = rate; p.shortFrame = shortFrame; p.rotation = rotation;
    return p;
}
// as many blocks as the frame holds
static void fill(Config& c, size_t i = 0) {
    c.plps[i].blocks = 1;
    const Tx t(c);
    int64_t used = 0;
    for (size_t j = 0; j < c.plps.size(); j++) if (j != i) used += (int64_t)c.plps[j].blocks * c.plps[j].cells() / (c.plps[j].ilType ? c.plps[j].ilLength : 1);
    const int pi = c.plps[i].ilType ? c.plps[i].ilLength : 1;
    c.plps[i].blocks = (int)std::min<int64_t>((t.capacity() - used) * pi / c.plps[i].cells(), 1023);
}
static bool clean(const Result& r, uint64_t least) { return r.st.locked && r.good >= least && !r.wrong && !r.holes && !r.st.blockErrors; }
static Result one(const char* name, const Config& c, const Channel& ch, const Options& o, uint64_t least = 20) {
    const Result r = run(c, ch, o);
    show(name, r);
    check(clean(r, least), name);
    return r;
}


// ---- the run -------------------------------------------------------------------------------------

static Channel at(double cn, double fs = 10e6) { Channel c; c.cn = cn; c.fs = fs; return c; }

// every FFT size, guard interval and pilot pattern with its modulation, rate, rotation and frame size
static void shapes(bool all) {
    struct S { int log2n, gi, pp, ext, tr, mod, rate, sh, rot, l1; double cn; };
    using namespace dvb;
    static const S s[] = {
        {15, 4, 7, 1, 0, 3, R2_3, 0, 1, 3, 27}, {15, 0, 6, 0, 1, 3, R3_4, 0, 0, 3, 30}, {15, 1, 8, 1, 0, 2, R3_5, 0, 1, 2, 21},
        {15, 6, 4, 0, 0, 2, R5_6, 0, 0, 2, 24}, {15, 2, 2, 1, 1, 1, R3_5, 0, 0, 1, 16}, {15, 5, 2, 0, 0, 0, R1_2, 0, 1, 0, 8},
        {14, 4, 7, 1, 0, 3, R3_5, 0, 0, 3, 26}, {14, 0, 7, 0, 0, 3, R4_5, 1, 0, 2, 30}, {14, 1, 5, 1, 1, 2, R2_3, 1, 1, 2, 22},
        {14, 6, 5, 0, 0, 1, R4_5, 0, 1, 1, 18}, {14, 2, 3, 1, 0, 2, R1_2, 1, 0, 1, 19}, {14, 5, 3, 0, 1, 1, R1_2, 1, 1, 1, 13},
        {14, 3, 1, 1, 0, 0, R3_4, 0, 0, 1, 10}, {13, 4, 7, 1, 1, 3, R1_2, 0, 1, 3, 24}, {13, 0, 7, 0, 0, 2, R3_4, 0, 1, 2, 23},
        {13, 1, 4, 1, 0, 3, R3_5, 1, 0, 2, 26}, {13, 6, 8, 0, 0, 2, R4_5, 1, 0, 2, 25}, {13, 2, 3, 0, 1, 1, R3_4, 1, 0, 1, 18},
        {13, 5, 2, 1, 0, 0, R5_6, 1, 0, 1, 12}, {13, 3, 1, 0, 0, 1, R2_3, 0, 1, 1, 17}, {12, 0, 7, 0, 1, 2, R2_3, 0, 0, 2, 22},
        {12, 1, 5, 0, 0, 1, R5_6, 1, 1, 1, 19}, {12, 2, 2, 0, 0, 0, R3_5, 1, 1, 1, 9}, {12, 3, 1, 0, 0, 1, R1_2, 0, 0, 0, 13},
        {11, 0, 7, 0, 0, 1, R3_5, 0, 0, 1, 15}, {11, 1, 4, 0, 1, 0, R2_3, 0, 1, 1, 10}, {11, 2, 3, 0, 0, 2, R2_3, 1, 0, 1, 22},
        {11, 3, 1, 0, 0, 0, R1_2, 1, 0, 0, 7}, {10, 1, 5, 0, 0, 0, R4_5, 1, 1, 1, 12}, {10, 2, 3, 0, 1, 1, R1_2, 1, 0, 1, 14},
        {10, 3, 1, 0, 0, 0, R1_2, 0, 0, 0, 8}};
    int n = 0;
    for (const S& x : s) {
        if (!all && n++ % 3) continue;
        static const int lf[] = {190, 120, 70, 40, 24, 12};
        Config c = config(x.log2n, x.gi, x.pp, x.ext, lf[x.log2n - 10], plp(x.mod, x.rate, x.sh, x.rot));
        c.tr = x.tr; c.l1Mod = x.l1;
        fill(c);
        char name[80];
        snprintf(name, sizeof name, "%s %s%s%s L1 %s", t2::modName(x.mod), rateName(x.rate), x.sh ? " short" : "", x.rot ? " rotated" : "", x.l1 ? t2::modName(x.l1 - 1) : "BPSK");
        Options o;
        o.frames = 4;
        one(name, c, at(x.cn), o, 20);
    }
}

static void special() {
    using namespace dvb;
    Options o;
    // several PLPs: common, type 1, type 2 with sub-slices; null packets left out, the high efficiency mode
    Config c = config(13, 0, 7, true, 60, plp(2, R2_3, false, true));
    c.plps.clear();
    Plp p = plp(0, R1_2, true, false);
    p.id = 7; p.type = 0; p.group = 1; p.blocks = 2; p.npd = true; p.nulls = 0.3; p.issy = true;
    c.plps.push_back(p);
    p = plp(1, R3_5, false, true); p.id = 1; p.group = 1; p.blocks = 4; p.vary = 3; p.npd = true; p.nulls = 0.4; p.issy = true;
    c.plps.push_back(p);
    p = plp(2, R3_4, false, false); p.id = 2; p.type = 2; p.blocks = 6; p.hem = true; p.npd = true; p.nulls = 0.3; p.issy = true; p.ilLength = 2; p.pad = 100;
    c.plps.push_back(p);
    p = plp(3, R2_3, false, true); p.id = 3; p.type = 2; p.group = 1; p.blocks = 8; p.hem = true;
    c.plps.push_back(p);
    c.subSlices = 180; c.repetition = true; c.scrambled = true; c.l1Extension = 100;
    for (int id : {1, 2, 3, 7}) {
        o.plp = id;
        const std::string name = "four PLPs, number " + std::to_string(id);
        const Result r = one(name.c_str(), c, at(28), o, 20);
        check(r.st.plps.size() == 4 && r.st.plp == id && r.st.cellId == 0x1234 && r.st.networkId == 0x3085, "PLP list and network");
        if (id == 1 || id == 3) check(r.common > 10, "the common PLP comes along");
    }
    o = Options();
    // an interleaving frame over two T2-frames, in every second one, starting with the second
    p = plp(2, R2_3, false, false);
    p.ilType = 1; p.ilLength = 2; p.interval = 2; p.first = 1;
    c = config(14, 2, 3, false, 24, p);
    c.t2Frames = 8;
    fill(c);
    o.frames = 11;
    one("interleaved over two frames of four", c, at(22), o);
    // none at all
    p.ilType = 0; p.ilLength = 0; p.interval = 1; p.first = 0; p.hem = true;
    c = config(12, 1, 4, false, 60, p);
    fill(c);
    o.frames = 5;
    one("no time interleaving", c, at(22), o);
    Config many = config(12, 1, 5, false, 500, plp(0, R4_5, true, true));  // more than an interleaver may hold
    many.plps[0].ilLength = 0;
    fill(many);
    o.frames = 3;
    one("no time interleaving, 200 blocks", many, at(12), o, 1000);
    o.frames = 5;
    p.ilLength = 3;
    c.plps[0] = p;
    fill(c);
    one("three TI blocks a frame", c, at(22), o);
    // something else between the frames
    c = config(13, 1, 4, false, 40, plp(1, R2_3, false, false));
    c.fefLength = 200000;
    fill(c);
    o.frames = 6;
    const Result r = one("future extension frames", c, at(20), o);
    check(r.st.fef, "FEF shown");
    // the first of the standard's versions
    c = config(14, 0, 7, true, 20, plp(3, R3_5, false, false));
    c.version = 0;
    fill(c);
    one("version 1.1.1", c, at(27), Options());
}

static void lite() {
    using namespace dvb;
    struct S { int log2n, gi, pp, ext, mod, rate, rot; double cn; };
    static const S s[] = {{13, 0, 7, 0, 0, R1_2, 1, 7}, {14, 4, 7, 1, 0, R1_3, 0, 6}, {11, 1, 5, 0, 1, R2_5, 1, 12},
                          {12, 2, 3, 0, 2, R1_3, 1, 15}, {13, 1, 4, 1, 3, R2_5, 0, 20}, {14, 1, 5, 0, 2, R2_5, 0, 16}, {13, 5, 3, 0, 1, R1_3, 0, 11}, {13, 6, 4, 1, 3, R1_3, 0, 19}};
    Options o;
    o.bw = DvbT2Rx::k1_7;
    for (const S& x : s) {
        static const int lf[] = {0, 90, 50, 30, 18};
        Config c = config(x.log2n, x.gi, x.pp, x.ext, lf[x.log2n - 10], plp(x.mod, x.rate, true, x.rot));
        c.lite = true; c.l1Mod = 1;
        fill(c);
        char name[80];
        snprintf(name, sizeof name, "T2-Lite 1.7 MHz %s %s%s", t2::modName(x.mod), rateName(x.rate), x.rot ? " rotated" : "");
        Channel ch = at(x.cn, 2.4e6);
        ch.ppm = 60; ch.hz = -26000;
        const Result r = one(name, c, ch, o, 5);
        check(r.st.lite, "T2-Lite shown");
    }
}

static void offsets() {
    using namespace dvb;
    Options o;
    Config c = config(15, 4, 7, true, 12, plp(3, R2_3, false, false));
    fill(c);
    for (double ppm : {-100.0, 100.0}) {
        Channel ch = at(28);
        ch.ppm = ppm; ch.hz = -ppm * 600;  // the tuner's error at 600 MHz
        char name[60];
        snprintf(name, sizeof name, "32K 256-QAM, stick %+.0f ppm", ppm);
        const Result r = one(name, c, ch, o);
        check(std::abs(r.st.cfoHz - ch.hz) < 5 && std::abs(r.st.ppm + ppm) < 1.5, "offsets measured");
    }
    c = config(13, 1, 4, false, 40, plp(1, R3_5, false, true));
    fill(c);
    Channel ch = at(15, 12.5e6);
    ch.hz = 1.6e6 + 140000; ch.ppm = 37;
    o.hz = 1.6e6; o.bw = DvbT2Rx::k6;
    one("6 MHz beside the middle, 12.5 MS/s", c, ch, o);
    o.hz = 0;
    for (int bw : {DvbT2Rx::k5, DvbT2Rx::k7}) { o.bw = bw; ch = at(15, bw == DvbT2Rx::k5 ? 8e6 : 20e6); one(bw == DvbT2Rx::k5 ? "5 MHz at 8 MS/s" : "7 MHz at 20 MS/s", c, ch, o); }
    o.bw = DvbT2Rx::k7; o.autoBw = true; o.frames = 30;
    const Result r = one("bandwidth found by itself", c, at(18), o);
    check(r.st.bandwidth == DvbT2Rx::k7, "7 MHz found");
}

static void echoes() {
    using namespace dvb;
    Options o;
    o.frames = 6;
    // 0 dB echo at most of the guard interval, 90 degrees apart
    Config c = config(13, 2, 3, false, 40, plp(1, R1_2, false, false));
    fill(c);
    Channel ch = at(18);
    ch.paths = {{0, 1}, {0.85 * 1024, cd(0, 0.98)}};
    one("8K GI 1/8, 0 dB echo", c, ch, o);
    c.plps[0].rotation = true;
    one("the same, rotated", c, ch, o);
    c = config(15, 2, 2, false, 14, plp(2, R3_5, false, false));
    fill(c);
    ch = at(26);
    ch.paths = {{0, 0.4}, {700, 1}, {3300, cd(0.2, -0.3)}, {3500, 0.2}};
    one("32K GI 1/8, early and late echoes", c, ch, o);
    c = config(15, 4, 7, true, 14, plp(3, R3_5, false, true));
    fill(c);
    ch = at(30);
    ch.paths = {{0, 1}, {60.5, cd(0.2, 0.3)}, {190, -0.25}};
    one("32K GI 1/128, three paths", c, ch, o);
    // moving: 60 Hz between two equal paths
    c = config(11, 1, 5, false, 200, plp(0, R1_2, true, true));
    c.l1Mod = 1;
    fill(c);
    ch = at(14);
    ch.paths = {{0, 1}, {20, 0.9, 60}, {70, 0.5, -45}};
    one("2K moving, +-60 Hz", c, ch, o);
}

static void nothing() {
    // noise, a carrier, an OFDM signal of another kind: no lock
    std::mt19937 rng(5);
    std::normal_distribution<float> nd(0, 0.2f);
    for (int kind = 0; kind < 3; kind++) {
        DvbT2Rx rx;
        rx.setup(10e6, DvbT2Rx::k8);
        uint64_t packets = 0;
        rx.onTs = [&](const uint8_t*, size_t n) { packets += n; };
        std::vector<cf> x(100000), sym;
        double t = 0;
        bool p1 = false;
        for (int b = 0; b < 100; b++) {  // one second
            for (auto& z : x) {
                z = cf(nd(rng), nd(rng)) * (kind ? 0.1f : 1.f);
                if (kind == 1) { z += std::polar(0.5f, (float)t); t = std::fmod(t + 0.3, 2 * M_PI); }
            }
            if (kind == 2) for (size_t i = 0; i + 8448 <= x.size(); i += 8448) {
                std::vector<cd> f(8192);
                for (int k = -3400; k <= 3400; k++) f[(size_t)((k + 8192) % 8192)] = cd(rng() & 1 ? 1 : -1, rng() & 1 ? 1 : -1) * 0.004;
                ifft(f);
                for (int j = 0; j < 8448; j++) x[i + (size_t)j] += cf(f[(size_t)((j + 7936) % 8192)]);
            }
            rx.process(x.data(), x.size());
            p1 |= rx.status().p1;
        }
        const char* name[] = {"noise", "a carrier", "OFDM without P1"};
        printf("%-36s p1 %d locked %d packets %llu\n", name[kind], p1, rx.status().locked, (unsigned long long)packets);
        check(!rx.status().locked && !packets && !p1, name[kind]);
    }
}

static void threads() {
    Config c = config(14, 0, 7, true, 40, plp(3, dvb::R2_3, false, false));
    fill(c);
    Options o;
    o.threads = 2; o.frames = 4;
    one("with threads", c, at(30), o);
}

// ---- measurements --------------------------------------------------------------------------------

static void sensitivity() {
    using namespace dvb;
    struct S { const char* name; Config c; int bw; double fs, from, step; int n; };
    std::vector<S> all;
    Config c = config(15, 4, 7, true, 60, plp(3, R2_3, false, true));
    c.plps[0].ilLength = 3; fill(c); all.push_back({"8 MHz 32Ke 1/128 PP7 256-QAM 2/3 rotated", c, DvbT2Rx::k8, 10e6, 17.4, 0.3, 8});
    c.plps[0].rotation = false; all.push_back({"the same, not rotated", c, DvbT2Rx::k8, 10e6, 17.4, 0.3, 8});
    c = config(15, 0, 6, true, 40, plp(2, R2_3, false, false));
    c.plps[0].ilLength = 2; fill(c); all.push_back({"8 MHz 32Ke 1/32 PP6 64-QAM 2/3", c, DvbT2Rx::k8, 10e6, 13.0, 0.3, 8});
    c = config(13, 1, 4, false, 60, plp(1, R3_5, false, true));
    c.l1Mod = 1; fill(c); all.push_back({"8 MHz 8K 1/16 PP4 16-QAM 3/5 rotated", c, DvbT2Rx::k8, 10e6, 7.0, 0.3, 8});
    c = config(13, 0, 7, false, 50, plp(0, R1_2, true, true));
    c.lite = true; c.l1Mod = 0; fill(c); all.push_back({"T2-Lite 1.7 MHz 8K 1/32 PP7 QPSK 1/2", c, DvbT2Rx::k1_7, 2.4e6, 0.6, 0.3, 7});
    c = config(13, 0, 7, false, 50, plp(0, R1_3, true, true));
    c.lite = true; c.l1Mod = 0; fill(c); all.push_back({"T2-Lite 1.7 MHz 8K 1/32 PP7 QPSK 1/3", c, DvbT2Rx::k1_7, 2.4e6, -1.6, 0.3, 7});
    for (auto& s : all) {
        printf("%s, %d blocks per frame\n", s.name, s.c.plps[0].blocks);
        for (int i = 0; i < s.n; i++) {
            Options o;
            o.bw = s.bw; o.frames = 6;
            Channel ch = at(s.from + i * s.step, s.fs);
            ch.ppm = 20; ch.hz = 3000;
            const Result r = run(s.c, ch, o);
            printf("  C/N %5.1f dB: %s%4llu of %4llu blocks bad, L1 errors %llu of %llu, iterations %.1f, SNR shown %.1f\n", ch.cn, r.st.locked ? "" : "no lock, ",
                   (unsigned long long)r.st.blockErrors, (unsigned long long)r.st.blocks, (unsigned long long)r.st.l1Errors, (unsigned long long)r.st.frames, r.st.iterations, r.st.snr);
            fflush(stdout);
            if (r.st.blocks && !r.st.blockErrors) break;
        }
    }
}

static void load(int n) {
    using namespace dvb;
    struct S { const char* name; Config c; int bw; double fs, cn; };
    std::vector<S> all;
    Config c = config(15, 4, 7, true, 60, plp(3, R2_3, false, true));
    c.plps[0].ilLength = 3; fill(c);
    all.push_back({"8 MHz 32Ke 256-QAM 2/3 rotated, 25 dB", c, DvbT2Rx::k8, 10e6, 25});
    all.push_back({"the same at 21 dB", c, DvbT2Rx::k8, 10e6, 21.3});
    c.plps[0].rotation = false; all.push_back({"the same, not rotated, 25 dB", c, DvbT2Rx::k8, 10e6, 25});
    c = config(13, 0, 7, false, 50, plp(0, R1_2, true, true));
    c.lite = true; c.l1Mod = 1; fill(c); all.push_back({"1.7 MHz T2-Lite 8K QPSK 1/2, 5 dB", c, DvbT2Rx::k1_7, 2.4e6, 5});
    for (auto& s : all) {
        Options o;
        o.bw = s.bw; o.frames = 5; o.threads = n;
        const Result r = run(s.c, at(s.cn, s.fs), o);
        double sum = 0;
        for (double v : r.load) sum += v;
        const double t = r.signal;
        printf("%s: %.1f Mbit/s, %.1f iterations, %llu of %llu blocks bad, %llu dropped\n", s.name, r.st.bitrate / 1e6, r.st.iterations,
               (unsigned long long)r.st.blockErrors, (unsigned long long)r.st.blocks, (unsigned long long)r.st.dropped);
        printf("  processor time per second of signal: resampling %.3f, P1 %.3f, FFT %.3f | channel %.3f, cells %.3f | soft bits %.3f, LDPC %.3f, BCH and packets %.3f; all %.3f; run in %.2f s for %.2f s\n",
               r.load[0] / t, r.load[1] / t, r.load[2] / t, r.load[3] / t, r.load[4] / t, r.load[5] / t, r.load[6] / t, r.load[7] / t, sum / t, r.seconds, t);
        fflush(stdout);
    }
}

// ---- signals of GNU Radio's transmitter (grdtv_tx.py) ---------------------------------------------

static std::array<uint8_t, 188> grPacket(uint32_t k) {
    std::array<uint8_t, 188> p{};
    p[0] = 0x47; p[1] = 1; p[3] = (uint8_t)(0x10 | (k & 15));
    for (int i = 0; i < 4; i++) p[(size_t)(4 + i)] = (uint8_t)(k >> (24 - 8 * i));
    uint32_t x = k * 2654435761u + 12345u;
    for (size_t i = 8; i < 188; i++) { x = x * 1664525u + 1013904223u; p[i] = (uint8_t)(x >> 24); }
    return p;
}

// Elementary samples through the channel into the receiver, the packets against what was sent.
static Result received(const std::vector<cf>& e, Channel ch, const Options& o) {
    ch.fe = DvbT2Rx::elementaryRate(o.bw);
    Air air(ch);
    DvbT2Rx rx;
    rx.setOffset(o.hz);
    rx.setup(ch.fs, o.autoBw ? DvbT2Rx::kAuto : o.bw, o.profile);
    rx.setMaxIterations(o.iterations);
    Result r;
    int64_t last = -1;
    rx.onTs = [&](const uint8_t* p, size_t n) {
        for (; n; n--, p += 188) {
            const uint32_t k = (uint32_t)p[4] << 24 | (uint32_t)p[5] << 16 | (uint32_t)p[6] << 8 | p[7];
            if (memcmp(grPacket(k).data(), p, 188)) { r.wrong++; continue; }
            if (last >= 0 && k != last + 1) r.holes++;
            if (r.first < 0) r.first = k;
            last = k;
            r.good++;
        }
    };
    double power = 0;
    for (cf z : e) power += std::norm(z);
    const float a = (float)(1 / std::sqrt(power / (double)std::max<size_t>(e.size(), 1)));
    std::vector<cf> x((size_t)(o.lead * ch.fe), cf(0)), y;
    std::vector<uint8_t> b;
    for (size_t i = 0; i < e.size() || !x.empty(); ) {
        y.clear(); b.clear();
        air.run(x, y);
        if (o.bytes) { air.bytes(y, b); rx.onSamples(b.data(), b.size()); }
        else rx.process(y.data(), y.size());
        x.clear();
        for (; i < e.size() && x.size() < 40000; i++) x.push_back(e[i] * a);
    }
    r.st = rx.status();
    return r;
}

// iq FILE bandwidth(1..5) C/N Hz ppm rate bytes: one line, exit 0 when every packet was right
static int iq(char** v) {
    std::vector<cf> e;
    FILE* f = fopen(v[0], "rb");
    if (!f) return 2;
    fseek(f, 0, SEEK_END);
    e.resize((size_t)ftell(f) / sizeof(cf));
    rewind(f);
    const bool ok = fread(e.data(), sizeof(cf), e.size(), f) == e.size();
    fclose(f);
    if (!ok) return 2;
    Options o;
    o.bw = atoi(v[1]);
    o.bytes = atoi(v[6]);
    Channel c = at(atof(v[2]), atof(v[5]));
    c.hz = atof(v[3]); c.ppm = atof(v[4]);
    const Result r = received(e, c, o);
    show("", r);
    for (auto& p : r.st.plps) printf("PLP %d type %d %s rate %d short %d rot %d hem %d blocks %d ti %d/%d; miso %d unsupported %d lite %d first %lld\n", p.id, p.type, dvb::t2::modName(p.mod), p.rate,
        p.shortFrame, p.rotated, p.hem, p.blocks, p.tiBlocks, p.tiFrames, r.st.miso, r.st.unsupported, r.st.lite, (long long)r.first);
    if (r.st.miso) printf("MISO\n");
    return clean(r, 1) ? 0 : 1;
}

// two short ones kept here, four bits each of I and Q
static void vectors(const std::string& dir) {
    struct V { const char* file; int log2n, gi, pp, mod; bool ext, rotated, hem; double cn, hz, ppm; };
    static const V v[] = {{"grdtv_1k_16qam.nib", 10, dvb::t2::G1_16, 5, 1, false, false, false, 15, 0, 0},
                          {"grdtv_8k_64qam.nib", 13, dvb::t2::G1_32, 7, 2, true, true, true, 100, 9000, 12}};
    for (const V& x : v) {
        std::vector<cf> e;
        FILE* f = fopen((dir + "/" + x.file).c_str(), "rb");
        check(f != nullptr, x.file);
        if (!f) continue;
        for (int c; (c = fgetc(f)) != EOF;) e.push_back(cf((float)(c >> 4) - 7.5f, (float)(c & 15) - 7.5f));
        fclose(f);
        Channel c = at(x.cn);
        c.hz = x.hz; c.ppm = x.ppm;
        const Result r = received(e, c, Options());
        show(x.file, r);
        const bool shape = r.st.plps.size() == 1 && r.st.fft == 1 << x.log2n && r.st.gi == x.gi && r.st.pp == x.pp && r.st.extended == x.ext &&
                           r.st.plps[0].mod == x.mod && r.st.plps[0].rotated == x.rotated && r.st.plps[0].hem == x.hem;
        check(shape && clean(r, 15), "GNU Radio's transmitter");
    }
}

// plan log2n gi pp ext tr miso bits of the L1 modulation: cells of P2, data and closing symbol (all, used), of L1
static int plan(char** v) {
    dvb::t2::Mode m;
    m.log2n = atoi(v[0]); m.gi = atoi(v[1]); m.pp = atoi(v[2]); m.ext = atoi(v[3]); m.tr = atoi(v[4]); m.miso = atoi(v[5]);
    m.lf = 40;
    const dvb::t2::FrameMap f(m);
    const int bits = atoi(v[6]);
    printf("%d %d %d %d %d %d %d\n", f.np2, f.cP2, f.cData, f.closing, f.nFc, f.cFc, dvb::t2::kL1PreCells + dvb::t2::l1PostSize(420, bits, f.np2).post / bits + 200);
    return 0;
}

int main(int argc, char** argv) {
    if (argc == 3 && !strcmp(argv[1], "vectors")) {
        vectors(argv[2]);
        printf("%d checks, %d failed\n", done, bad);
        return bad != 0;
    }
    if (argc == 9 && !strcmp(argv[1], "iq")) return iq(argv + 2);
    if (argc == 9 && !strcmp(argv[1], "plan")) return plan(argv + 2);
    const std::string mode = argc > 1 ? argv[1] : "";
    const auto is = [&](const char* s) { return mode.empty() || mode == s || mode == "all"; };
    if (mode == "sens") { sensitivity(); return 0; }
    if (mode == "load") { load(argc > 2 ? atoi(argv[2]) : 2); return 0; }
    if (is("tables")) tables();
    if (is("shapes")) shapes((mode == "shapes" && argc < 3) || mode == "all");
    if (is("special")) special();
    if (is("lite")) lite();
    if (is("offsets")) offsets();
    if (is("echoes")) echoes();
    if (is("nothing")) nothing();
    if (is("threads")) threads();
    printf("%d checks, %d failed\n", done, bad);
    return bad != 0;
}
