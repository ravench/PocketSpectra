// SPDX-License-Identifier: GPL-2.0-or-later
// Transport stream demultiplexer, sound and picture decoders and the player (ts_demux.h, ts_decode.h,
// ts_player.h) on three small streams made with ffmpeg (streams/), whole and with errors put in.
#include "ts_player.h"
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <random>

static int fails = 0;
static std::string f(const char* fmt, ...) { char b[500]; va_list a; va_start(a, fmt); vsnprintf(b, sizeof b, fmt, a); va_end(a); return b; }
static void check(bool ok, const std::string& s) { printf("   %s %s\n", ok ? "OK  " : "FAIL", s.c_str()); fflush(stdout); if (!ok) fails++; }
using Bytes = std::vector<uint8_t>;

static Bytes load(const std::string& p) {
    Bytes o;
    FILE* fp = fopen(p.c_str(), "rb");
    if (!fp) { printf("   %s fehlt\n", p.c_str()); exit(2); }
    uint8_t b[4096];
    size_t n;
    while ((n = fread(b, 1, sizeof b, fp))) o.insert(o.end(), b, b + n);
    fclose(fp);
    return o;
}

struct Got {
    int pictures = 0, sounds = 0, keys = 0, damaged = 0, codecV = 0, codecA = 0, rate = 0, shown = 0;
    TsDemux::Size size;
    std::vector<float> pcm;
    std::vector<uint32_t> px;
    Mpeg2Video::Size soft;
    int64_t firstPts = -1, lastPts = -1;
    TsDemux::Service s;
    uint64_t gaps = 0, scrambled = 0;
};

// (the last of the 60 pictures has no packet behind it that would end it)
static Got decode(const Bytes& ts, int select = 0) {
    Got g;
    TsDemux d;
    TsAudio a;
    Mpeg2Video v;
    a.onPcm = [&](const float* p, size_t n, int r) { g.rate = r; for (size_t i = 0; i < n; i++) g.pcm.push_back(p[2 * i]); };
    d.onPes = [&](TsDemux::Pes&& p) {
        g.damaged += p.damaged;
        if (!p.video) { g.sounds++; g.codecA = p.codec; a.feed(p.codec, p.data.data(), p.data.size()); return; }
        g.pictures++;
        g.codecV = p.codec;
        if (g.firstPts < 0) g.firstPts = p.pts;
        g.lastPts = std::max(g.lastPts, p.pts);
        if (p.codec == TsDemux::Mpeg2Video) { v.feed(p.data.data(), p.data.size(), p.pts); while (v.waiting()) { v.picture(1ll << 60, g.px, &g.soft, nullptr); g.shown++; } }
        else g.keys += TsDemux::videoSize(p.codec, p.data.data(), p.data.size(), &g.size);
    };
    if (select) d.select(select);
    for (size_t i = 0; i + 188 <= ts.size(); i += 188) d.packet(&ts[i]);
    const auto s = d.services().find(d.service());
    if (s != d.services().end()) g.s = s->second;
    g.gaps = d.gaps();
    g.scrambled = d.scrambledPackets();
    return g;
}

// share of a 1 kHz tone in the sound's power
static double tone(const std::vector<float>& x, int rate) {
    if (x.size() < 42000 || !rate) return 0;
    const size_t a = 30000, n = 12000;  // past the start, where ffmpeg's AAC encoder settles
    double re = 0, im = 0, all = 0;
    for (size_t i = 0; i < n; i++) { const double w = 2 * M_PI * 1000 * (double)i / rate; re += x[a + i] * std::cos(w); im += x[a + i] * std::sin(w); all += x[a + i] * x[a + i]; }
    return 2 * (re * re + im * im) / (double)n / (all + 1e-12);
}
static bool near(uint32_t p, int r, int g, int b) { auto c = [](int x, int y) { return std::abs(x - y) < 16; }; return c(p >> 16 & 255, r) && c(p >> 8 & 255, g) && c(p & 255, b); }

int main(int, char** arg) {
    const std::string dir = arg[1];
    const Bytes m2 = load(dir + "/mpeg2_mp2.ts"), h4 = load(dir + "/h264_aac.ts"), h5 = load(dir + "/h265_latm.ts");

    printf("Whole streams\n");
    {
        const Got g = decode(m2);
        check(g.s.name == "Prüfbild" && g.s.provider == "Test" && g.s.id == 77 && !g.s.scrambled && !g.gaps, "names and programme number: " + g.s.name + ", " + g.s.provider);
        check(g.codecV == TsDemux::Mpeg2Video && g.pictures == 59 && g.shown >= 57 && g.soft.w == 176 && g.soft.h == 144 && g.soft.parW * 11 == g.soft.parH * 12, f("MPEG-2: %d pictures, %d decoded, %d x %d, pixels %d:%d", g.pictures, g.shown, g.soft.w, g.soft.h, g.soft.parW, g.soft.parH));
        // the upper bars from the left: grey, yellow, cyan, green, magenta, red, blue at 75 %
        const int c[7][3] = {{191, 191, 191}, {191, 191, 0}, {0, 191, 191}, {0, 191, 0}, {191, 0, 191}, {191, 0, 0}, {0, 0, 191}};
        bool ok = !g.px.empty();
        for (int i = 0; ok && i < 7; i++) ok = near(g.px[(size_t)(40 * 176 + 12 + i * 25)], c[i][0], c[i][1], c[i][2]);
        check(ok, "colours of the seven bars");
        check(g.codecA == TsDemux::MpegAudio && g.rate == 48000 && g.pcm.size() > 100000 && tone(g.pcm, g.rate) > 0.98, f("MPEG audio layer II: %.2f s, 1 kHz with %.1f %% of the power", (double)g.pcm.size() / 48000, 100 * tone(g.pcm, g.rate)));
    }
    for (int k = 0; k < 2; k++) {
        const Got g = decode(k ? h5 : h4);
        check(g.codecV == (k ? TsDemux::H265 : TsDemux::H264) && g.pictures == 59 && g.keys >= 2 && g.size.w == 176 && g.size.h == 144 && g.size.parW * 11 == g.size.parH * 16,
              f("%s: %d access units, %d with parameter sets, %d x %d, pixels %d:%d", k ? "H.265" : "H.264", g.pictures, g.keys, g.size.w, g.size.h, g.size.parW, g.size.parH));
        check(g.codecA == (k ? TsDemux::AacLatm : TsDemux::AacAdts) && g.rate == 48000 && g.pcm.size() > 100000 && tone(g.pcm, g.rate) > 0.98, f("AAC in %s: %.2f s, 1 kHz with %.1f %% of the power", k ? "LATM" : "ADTS", (double)g.pcm.size() / 48000, 100 * tone(g.pcm, g.rate)));
    }

    printf("Scrambled, several programmes, texts\n");
    {
        Bytes s = h4;
        for (size_t i = 0; i < s.size(); i += 188) { const int pid = (s[i + 1] & 31) << 8 | s[i + 2]; if (pid == 0x100 || pid == 0x101) s[i + 3] |= 0x80; }
        const Got g = decode(s);
        check(g.s.scrambled && !g.pictures && !g.sounds && g.scrambled > 50, f("scrambled packets are recognised, nothing is decoded (%llu packets)", (unsigned long long)g.scrambled));
    }
    {
        // both streams in one: the second one's PIDs moved by 0x100, a PAT of our own for the two
        uint8_t pat[188];
        memset(pat, 0xff, 188);
        const uint8_t h[] = {0x47, 0x40, 0, 0x10, 0, 0, 0xb0, 17, 0, 1, 0xc1, 0, 0, 0, 77, 0xf0, 0, 0, 78, 0xf1, 0};
        memcpy(pat, h, sizeof h);
        const uint32_t crc = TsDemux::crc32(pat + 5, 16);
        for (int i = 0; i < 4; i++) pat[21 + i] = (uint8_t)(crc >> (24 - 8 * i));
        Bytes two;
        int cc = 0;
        for (size_t i = 0; i < std::max(m2.size(), h4.size()); i += 188) {
            if (i % (188 * 40) == 0) { pat[3] = (uint8_t)(0x10 | (cc++ & 15)); two.insert(two.end(), pat, pat + 188); }
            for (int k = 0; k < 2; k++) {
                const Bytes& b = k ? h4 : m2;
                if (i >= b.size()) continue;
                Bytes p(b.begin() + (long)i, b.begin() + (long)i + 188);
                const int pid = (p[1] & 31) << 8 | p[2];
                if (pid == 0 || pid == 0x11) continue;
                if (k) {
                    p[1]++;  // PID + 0x100
                    if (pid == 0x1000) {  // the PMT: programme 78, its PIDs moved too
                        uint8_t* t = &p[5];
                        t[4]++; t[8]++;
                        const size_t len = 3 + ((size_t)(t[1] & 15) << 8 | t[2]);
                        for (size_t q = 12 + ((size_t)(t[10] & 15) << 8 | t[11]); q + 5 < len;) { t[q + 1]++; q += 5 + ((size_t)(t[q + 3] & 15) << 8 | t[q + 4]); }
                        const uint32_t c = TsDemux::crc32(t, len - 4);
                        for (size_t q = 0; q < 4; q++) t[len - 4 + q] = (uint8_t)(c >> (24 - 8 * q));
                    }
                }
                two.insert(two.end(), p.begin(), p.end());
            }
        }
        const Got a = decode(two), b = decode(two, 78);
        check(a.s.id == 77 && a.codecV == TsDemux::Mpeg2Video && b.s.id == 78 && b.codecV == TsDemux::H264 && b.pictures > 50 && b.rate == 48000, f("two programmes: first %d (%s), chosen %d (%s)", a.s.id, TsDemux::codecName(a.codecV), b.s.id, TsDemux::codecName(b.codecV)));
    }
    auto text = [](std::initializer_list<int> l) { Bytes b; for (int x : l) b.push_back((uint8_t)x); return TsDemux::text(b.data(), b.size()); };
    check(text({'M', 0xc8, 'u', 'n', 'c', 'h', 'e', 'n'}) == "München" && text({5, 'T', 0xfc, 'r'}) == "Tür" && text({0x15, 0xc3, 0xa9}) == "é" && text({0x10, 0, 2, 0xb3}) == "ł" &&
              text({1, 0xbf}) == "П" && text({'a', 0xc3, 0xbc}) == "aü" && text({0x11, 0x20, 0xac}) == "€" && text({'O', 0x86, 'K', 0x87}) == "OK",
          "ISO 6937, ISO 8859, UTF-8 and UCS-2 names");

    printf("Errors in the stream\n");
    {
        std::mt19937 g(4);
        Bytes b;
        int lost = 0;
        for (size_t i = 0; i < m2.size(); i += 188) { if (g() % 50 == 0) { lost++; continue; } b.insert(b.end(), m2.begin() + (long)i, m2.begin() + (long)i + 188); }
        const Got r = decode(b);
        check(r.gaps > 0 && r.damaged > 0 && r.shown > 40, f("%d packets missing: %llu gaps, %d PES damaged, %d pictures", lost, (unsigned long long)r.gaps, r.damaged, r.shown));
        long pics = 0;
        for (int k = 0; k < 300; k++) for (const Bytes* s : {&m2, &h4, &h5}) {
            b = *s;
            const int n = 1 << (k % 11);
            for (int j = 0; j < n; j++) { const size_t at = g() % b.size(); if (at % 188 || k % 3 == 0) b[at] = (uint8_t)g(); }
            pics += decode(b).pictures;
        }
        check(pics > 10000, f("900 streams with 1 to 1024 wrong bytes: no crash, %ld pictures cut out", pics));
        Bytes junk(188 * 200000);
        for (auto& x : junk) x = (uint8_t)g();
        for (size_t i = 0; i < junk.size(); i += 188) junk[i] = 0x47;
        const Got j = decode(junk);
        check(!j.pictures && j.s.id == 0, "200000 random packets: no programme");
    }

    printf("Player\n");
    for (const Bytes* s : {&m2, &h4}) {
        TsPlayer p;
        std::mutex m;
        auto now = [] { return std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count(); };
        std::vector<float> pcm;
        int64_t firstSound = 0;
        p.onAudio = [&](const float* x, size_t n, int) { std::lock_guard<std::mutex> l(m); if (!firstSound) firstSound = now(); for (size_t i = 0; i < n; i++) pcm.push_back(x[2 * i]); };
        p.start();
        std::vector<uint32_t> px;
        Mpeg2Video::Size sz;
        std::vector<uint8_t> au(1 << 20);
        int pics = 0, late = 0, first = 0;
        const size_t packets = s->size() / 188;
        const int64_t t0 = now();
        size_t sent = 0;
        // in bursts of 0.4 s, as long frames at a low symbol rate bring it
        while (now() - t0 < 4200000000ll) {
            const size_t due = std::min(packets, (size_t)((double)((now() - t0) / 400000000 + 1) * 0.4 / 2.4 * (double)packets));
            if (due > sent) { p.feed(&(*s)[188 * sent], due - sent); sent = due; }
            if (p.picture(px, &sz)) pics++;
            TsPlayer::Unit u;
            while (p.videoUnit(au.data(), au.size(), &u) > 0) { pics++; first += u.key == 2; if (p.showAt(u.pts) < now()) late++; }
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }
        const std::string st = p.state();
        std::lock_guard<std::mutex> l(m);
        check(pics > (s == &m2 ? 45 : 55) && late <= 12 && pcm.size() > 90000 && tone(pcm, 48000) > 0.95,
              f("%s in bursts of 0.4 s: %d pictures, %d of them late, %d start(s), %.2f s of sound from %.2f s on", s == &m2 ? "MPEG-2" : "H.264", pics, late, first, (double)pcm.size() / 48000, (double)(firstSound - t0) * 1e-9));
        check(st.find(s == &m2 ? "Prüfbild" : "H264 AAC") != std::string::npos && st.find("48000") != std::string::npos, "state of the player");
        p.stop();
        check(p.state().empty(), "stopped: nothing left of the stream");
    }
    return fails ? 1 : 0;
}
