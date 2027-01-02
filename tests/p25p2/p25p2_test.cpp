// SPDX-License-Identifier: GPL-2.0-or-later
// P25 phase 2 voice: scrambler, I-ISCH and codes against known values and own encoders, then an own
// transmitter (p25p2_tx.h) through noise, the 12.5 kHz channel filter and the discriminator -> P25Phase2Decoder,
// which is never told WACN, system ID and NAC; the voice frames through mbelib's error correction.
#include "p25p2_tx.h"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <string>
extern "C" {
#include "mbelib.h"
}
using D = P25Phase2Decoder;
using Tx = P25P2Tx;
using cf = std::complex<float>;
static int bad = 0;
static void check(bool ok, const std::string& s) { printf("   %s   %s\n", ok ? "OK" : "FEHLER", s.c_str()); bad += !ok; }

// noise at cn dB (carrier to noise in 12.5 kHz; 99: none), the receiver's channel filter (12.5 kHz), FM discriminator
static std::vector<float> receive(std::vector<cf> x, double cn = 99, unsigned seed = 1) {
    if (cn < 90) {
        std::mt19937 g(seed);
        double p = 0; size_t k = 0;
        for (auto& v : x) if (std::norm(v) > 0) { p += std::norm(v); k++; }
        std::normal_distribution<float> N(0, (float)std::sqrt((k ? p / (double)k : 1) / std::pow(10, cn / 10) * 48000 / 12500 / 2));
        for (auto& v : x) v += cf(N(g), N(g));
    }
    static std::vector<float> h;
    if (h.empty()) {
        float s = 0;
        for (int i = -63; i <= 63; i++) {
            const double u = 2 * 6250.0 / 48000 * i, w = 0.42 + 0.5 * std::cos(M_PI * i / 64) + 0.08 * std::cos(2 * M_PI * i / 64);
            h.push_back((float)((i ? std::sin(M_PI * u) / (M_PI * u) : 1) * w));
            s += h.back();
        }
        for (float& v : h) v /= s;
    }
    std::vector<float> o(x.size());
    cf last(1, 0);
    for (size_t i = 0; i < x.size(); i++) {
        cf y = 0;
        for (size_t k = 0; k < h.size() && k <= i; k++) y += x[i - k] * h[k];
        const cf d = y * std::conj(last);
        last = y;
        o[i] = std::arg(d) * 48000.f / (2 * (float)M_PI * 10000.f);
    }
    return o;
}

struct Got {
    std::vector<D::Event> ev;
    std::vector<Tx::Bits> v[2];
    int firsts[2] = {}, errors = 0, frames = 0;
    D::Status st;
    int64_t syncs = 0, tries = 0;
    float dc = 0;
    double firstAt = -1;  // s, when the first voice frame came
};
static Got run(const std::vector<float>& x, D* use = nullptr) {
    D own;
    D& d = use ? *use : own;
    Got g;
    size_t at = 0;
    d.setVoiceSink([&](int slot, const char f[4][24], bool first) {
        char c[4][24], b[49] = {};
        memcpy(c, f, sizeof c);
        g.errors += mbe_eccAmbe3600x2450C0(c);
        mbe_demodulateAmbe3600x2450Data(c);
        g.errors += mbe_eccAmbe3600x2450Data(c, b);
        g.v[slot - 1].emplace_back(b, b + 49);
        g.firsts[slot - 1] += first;
        g.frames++;
        if (g.firstAt < 0) g.firstAt = (double)at / 48000;
    });
    if (!use) d.reset();
    for (; at < x.size(); at += 777) d.feed(x.data() + at, std::min<size_t>(777, x.size() - at));
    g.ev = d.poll(); g.syncs = d.syncs(); g.dc = d.syncDc(); g.st = d.status(); g.tries = d.tries();
    return g;
}
static std::string kinds(const Got& g, int slot) { std::string s; for (auto& e : g.ev) if (e.slot == slot) s += e.kind == 0 ? 'S' : e.kind == 1 ? 'U' : 'E'; return s; }
static D::Event last(const Got& g, int slot) { D::Event r; for (auto& e : g.ev) if (e.slot == slot) r = e; return r; }
// the received frames are those sent from frame `from` on, all equal
static bool same(const std::vector<Tx::Bits>& got, const std::vector<Tx::Bits>& sent, size_t from) {
    for (size_t i = 0; i < got.size(); i++) if (got[i] != sent[(from + i) % sent.size()]) return false;
    return true;
}

int main() {
    char b[300];
    {   // against values made by OP25's lfsr.py and its I-ISCH table
        auto seq = [](uint64_t seed, int from) { std::string s; for (int i = from; i < from + 128; i += 4) { int v = 0; for (int k = 0; k < 4; k++) v = v << 1 | (__builtin_popcountll(D::seedMask(i + k) & seed) & 1); s += "0123456789abcdef"[v]; } return s; };
        const uint64_t a = 1ULL << 24 | 0x18ULL << 12 | 0x293, c = 0xBEE00ULL << 24 | 0x4A2ULL << 12 | 0x3A1;
        check(seq(a, 0) == "0000101829362d3d7a7cc98feb8258b4" && seq(a, 4192) == "f0eefbab140208c9b16083bfccabbd73" &&
              seq(c, 0) == "bee004a23a11aad2ce2ac25dc493797f" && seq(c, 4192) == "c5d51ec789b5f4a0e60dfd20cad6858d", "Verwürfelung wie in OP25 (zwei Anlagen, Anfang und Ende)");
        int dmin = 40;
        for (int i = 0; i < 128; i++) { dmin = std::min(dmin, __builtin_popcountll(D::isch(i) ^ D::kSync)); for (int k = 0; k < i; k++) dmin = std::min(dmin, __builtin_popcountll(D::isch(i) ^ D::isch(k))); }
        check(D::isch(0) == 0x184229D461ULL && D::isch(77) == 0x01E0717CADULL && D::isch(127) == 0x0FB063F092ULL && dmin == 14, "I-ISCH wie in OP25, Abstand " + std::to_string(dmin));
        std::mt19937 g(3);
        bool ok = true; int wrong = 0, over = 0;
        for (int t = 0; t < 4000; t++) {  // RS(63,35) shortened to 16 + 28: erasures and errors to the limit and beyond
            std::vector<int> h(16);
            for (int& v : h) v = (int)(g() & 63);
            auto p = Tx::parity(h);
            h.insert(h.end(), p.begin(), p.end());
            uint8_t c[63] = {}, w[63];
            for (int i = 0; i < 44; i++) c[19 + i] = (uint8_t)h[(size_t)i];
            memcpy(w, c, 63);
            bool er[63] = {};
            const int e = (int)(g() % 20), n = (28 - e) / 2 + (t % 4 == 0 ? 1 + (int)(g() % 3) : -(int)(g() % 3));
            std::vector<int> pos;
            while ((int)pos.size() < e + std::max(0, n)) { const int k = 19 + (int)(g() % 44); if (std::find(pos.begin(), pos.end(), k) == pos.end()) pos.push_back(k); }
            for (size_t i = 0; i < pos.size(); i++) { if ((int)i < e) { er[pos[i]] = true; w[pos[i]] = (uint8_t)(g() & 63); } else w[pos[i]] ^= (uint8_t)(1 + g() % 63); }
            const int r = D::rsDecode(w, er, 19);
            if (t % 4 == 0) { over++; wrong += r >= 0; } else ok = ok && r >= 0 && !memcmp(w, c, 63);
        }
        check(ok && wrong * 100 < over, "Reed-Solomon mit Auslöschungen: bis zur Grenze richtig, darüber " + std::to_string(wrong) + " von " + std::to_string(over) + " falsch angenommen");
    }
    // both slots talk; the decoder knows nothing of the site
    auto two = [](Tx& t, int cycles, std::vector<Tx::Bits>& a, std::vector<Tx::Bits>& c) {
        a = t.speech(18 * cycles); c = t.speech(18 * cycles);
        t.run(12);
        t.send(Tx::mac(Tx::ptt(0x80, 0, 2620001, 4711), true));
        t.begin(0, 0x80, 0, a);
        t.send(Tx::mac(Tx::ptt(0x80, 0, 123, 99), true));
        t.begin(1, 0x80, 0, c);
        for (int i = 0; i < cycles * 12 - 2; i++) {
            if (t.burstNo == 11) t.send(Tx::mac(Tx::active(0x80, 4711, 2620001), false));  // slot 1: emergency
            else t.send();
        }
        t.slot[0].on = t.slot[1].on = false;
        while (t.burstNo != 0) t.send();
        t.send(Tx::mac(t.endPtt(2620001, 4711), true));
        t.send(Tx::mac(t.endPtt(123, 99), true));
        t.run(4);
    };
    {
        Tx t(0xBEE00, 0x4A2, 0x3A1);
        std::vector<Tx::Bits> a, c;
        two(t, 6, a, c);
        Got g = run(receive(t.signal(400, 20)));
        const auto e = last(g, 1), f = last(g, 2);
        snprintf(b, sizeof b, "zwei Gespräche, 400 Hz daneben, 20 ppm: %zu + %zu Rahmen, Bitfehler %d, %05X/%03X/%03X, %u -> %u%s, %u -> %u, DC %.3f, %s %s", g.v[0].size(), g.v[1].size(), g.errors, g.st.wacn, g.st.sysid, g.st.nac, e.src, e.dst, e.emergency ? " Notruf" : "", f.src, f.dst, g.dc, kinds(g, 1).c_str(), kinds(g, 2).c_str());
        check(g.v[0].size() >= 100 && g.v[1].size() >= 100 && same(g.v[0], a, 0) && same(g.v[1], c, 0) && g.errors == 0 && g.st.state == D::Status::Read && g.st.wacn == 0xBEE00 && g.st.sysid == 0x4A2 && g.st.nac == 0x3A1 &&
              e.src == 2620001 && e.dst == 4711 && e.emergency && e.algorithm == 0x80 && !e.encrypted && e.nac == 0x3A1 && f.src == 123 && f.dst == 99 && !f.emergency && e.kind == 2 && f.kind == 2 &&
              std::fabs(g.dc - 0.04) < 0.004 && g.firsts[0] == 1 && g.firsts[1] == 1, b);
    }
    {   // only one slot talks, joined in the middle, no word about the site
        Tx t(1, 0x18, 0x293);
        auto a = t.speech(18 * 8);
        t.begin(0, 0x80, 0, a);
        t.run(5 * 12);
        auto x = t.signal();
        x.erase(x.begin(), x.begin() + 4000 + 9000);
        Got g = run(receive(x));
        size_t from = 0;
        while (from < a.size() && !g.v[0].empty() && a[from] != g.v[0][0]) from++;
        snprintf(b, sizeof b, "mitten im Gespräch, nur ein Zeitschlitz: %zu Rahmen ab Rahmen %zu, Bitfehler %d, %05X/%03X/%03X, %s, %lld Lösungen versucht", g.v[0].size(), from, g.errors, g.st.wacn, g.st.sysid, g.st.nac, kinds(g, 1).c_str(), (long long)g.tries);
        check(g.v[0].size() > 50 && from < 40 && same(g.v[0], a, from) && g.st.state == D::Status::Read && g.st.sysid == 0x18 && g.v[1].empty(), b);
    }
    for (int join : {0, 1}) {  // encrypted: marked, silent
        Tx t(0x92000, 0x123, 0x456);
        auto a = t.speech(18 * 6);
        if (!join) t.send(Tx::mac(Tx::ptt(0x84, 0x1234, 77, 88), true));
        else t.send();
        t.begin(0, 0x84, 0x1234, a);
        t.run(4 * 12);
        Got g = run(receive(t.signal()));
        const auto e = last(g, 1);
        check(g.frames == 0 && e.encrypted && e.algorithm == 0x84 && e.key == 0x1234 && (join || (e.src == 77 && e.dst == 88)) && g.st.state == D::Status::Read, std::string("verschlüsselt: stumm und angezeigt, ") + (join ? "mitten hinein: " : "mit Anfang: ") + kinds(g, 1));
    }
    {   // an idle traffic channel: only MAC PDUs; one of them alone gives the values
        Tx t(0xABCDE, 0xF01, 0x7E7);
        t.run(24);
        Got g = run(receive(t.signal(), 14, 4));
        snprintf(b, sizeof b, "Kanal ohne Sprache, C/N 14 dB: %05X/%03X/%03X, %zu Ereignisse", g.st.wacn, g.st.sysid, g.st.nac, g.ev.size());
        check(g.st.state == D::Status::Read && g.st.wacn == 0xABCDE && g.st.sysid == 0xF01 && g.st.nac == 0x7E7 && g.ev.empty(), b);
    }
    {   // there, but not to be read: the codes do not fit what is sent (scrambled otherwise, all data)
        Tx t(0xBEE00, 0x4A2, 0x3A1);
        for (int i = 0; i < 48; i++) { Tx::Bits r(320); for (int& v : r) v = (int)(t.rnd() & 1); Tx::kind(r, i % 12 < 10 ? D::Voice4 : D::SacchS); t.send(r); }
        Got g = run(receive(t.signal()));
        check(g.st.state == D::Status::Unread && g.ev.empty() && g.frames == 0, "erkannt, aber nicht zu entwürfeln: Zustand gemeldet, kein Ton (" + std::to_string(g.tries) + " Lösungen versucht)");
        Tx n(0, 0, 0);
        n.run(12);
        Got h = run(receive(n.signal(0, 0, 4000, 48000)));
        check(h.st.state == D::Status::None, "Träger weg: kein Phase-2-Signal mehr gemeldet");
    }
    {   // the values stay for the next channel; a channel of another site gives new ones
        D d;
        d.reset();
        Tx t(0xBEE00, 0x4A2, 0x3A1);
        std::vector<Tx::Bits> a, c;
        two(t, 3, a, c);
        const auto x = receive(t.signal());
        d.retuned(855000000);
        Got g1 = run(x, &d);
        d.retuned(856000000);
        const bool none = d.status().state == D::Status::None;
        const int64_t before = d.tries();
        Got g2 = run(x, &d);
        Tx o(0xBEE00, 0x4A2, 0x3A5);
        std::vector<Tx::Bits> a2, c2;
        two(o, 3, a2, c2);
        d.retuned(857000000);
        Got g3 = run(receive(o.signal()), &d);
        Got g4 = run(x, &d);  // the first one again on the same channel, without a retune
        snprintf(b, sizeof b, "Kanalwechsel: %d, %d, %d, %d Rahmen; beim zweiten %lld Lösungen versucht", g1.frames, g2.frames, g3.frames, g4.frames, (long long)(g2.tries - before));
        check(none && g1.frames > 90 && g2.frames == g1.frames && g2.tries == before && g3.frames == g1.frames && g3.st.nac == 0x3A5 && g4.st.nac == 0x3A1 && g4.frames > 90, b);
        d.retuned(857002000);
        const bool still = d.status().state != D::Status::None;
        d.retuned(145000000);
        check(still && d.status().state == D::Status::None, "Feinabstimmung hält, anderer Kanal beginnt neu");
    }
    {   // carrier lost in a call; the next one
        Tx t(0xBEE00, 0x4A2, 0x3A1);
        auto a = t.speech(180);
        t.send(Tx::mac(Tx::ptt(0x80, 0, 5, 6), true));
        t.begin(0, 0x80, 0, a);
        t.run(30);
        auto x = t.signal(0, 0, 4000, 60000);
        Got g = run(receive(x));
        check(kinds(g, 1).back() == 'E' && kinds(g, 1).front() == 'S' && g.v[0].size() > 40, "Träger bricht ab: Gespräch endet nach der Wartezeit, " + kinds(g, 1));
        Tx u(0xBEE00, 0x4A2, 0x3A1);
        for (int k = 0; k < 2; k++) {
            u.send(Tx::mac(Tx::ptt(0x80, 0, 100 + k, 6), true));
            u.begin(0, 0x80, 0, a);
            u.run(23);
        }
        g = run(receive(u.signal()));
        check(g.firsts[0] == 2 && last(g, 1).src == 101, "zwei Durchgänge ohne Ende dazwischen: " + kinds(g, 1));
    }
    {   // the talker of the uplink in the fourth superframe is not the one heard
        Tx t(0xBEE00, 0x4A2, 0x3A1);
        auto a = t.speech(180);
        t.begin(0, 0x80, 0, a);
        for (int i = 0; i < 96; i++) t.send(t.burstNo == 11 ? Tx::mac(Tx::active(0x40, 6, (t.superframe & 3) == 3 ? 999 : 100), false) : Tx::Bits());
        Got g = run(receive(t.signal()));
        bool never = true;
        for (auto& e : g.ev) never = never && e.src != 999;
        check(never && last(g, 1).src == 100 && last(g, 1).dst == 6 && !last(g, 1).encrypted && g.v[0].size() > 100, "Sprecher des Uplinks im vierten Superrahmen wird nicht genommen; Algorithmus „unverschlüsselt“ gilt vor der Dienstangabe");
    }
    {   // false alarms
        std::mt19937 g(5);
        std::normal_distribution<float> N(0, 1);
        int64_t syncs = 0; size_t ev = 0;
        D d;
        d.reset();
        std::vector<cf> z(48000 * 10);
        for (int m = 0; m < 60; m++) {
            for (auto& v : z) v = cf(N(g), N(g));
            // the filter's band without computing it 60 times over: noise of 12.5 kHz from white by a short mean
            std::vector<float> o(z.size());
            cf y1 = 0, y2 = 0, l(1, 0);
            for (size_t i = 0; i < z.size(); i++) { y1 += 0.6f * (z[i] - y1); y2 += 0.6f * (y1 - y2); o[i] = std::arg(y2 * std::conj(l)) * 0.76394f; l = y2; }
            d.feed(o.data(), o.size());
            if (d.status().state != D::Status::None) syncs += 1000;
        }
        syncs += d.syncs(); ev = d.poll().size();
        check(syncs == 0 && ev == 0, "10 min Rauschen: nichts");
        Tx t(0, 0, 0);
        for (int i = 0; i < 6000 * 60; i++) t.sym.push_back((int)(g() & 3));
        Got r = run(receive(t.signal()));
        check(r.ev.empty() && r.syncs == 0 && r.frames == 0, "zufälliges H-DQPSK (1 min): nichts");
        std::vector<float> nan(20000, NAN);
        run(nan);
    }
    printf("   Rauschen (Träger/Rauschen in 12,5 kHz), Verbindung zweier Gespräche, 7,2 s: Bitfehler der geschützten Bits, Rahmen von 720, erste Sprache, Kennungen, Lösungen\n");
    for (double cn : {12.0, 10.0, 8.0, 7.0, 6.0, 5.0, 4.0}) {
        Tx t(0xBEE00, 0x4A2, 0x3A1);
        std::vector<Tx::Bits> a, c;
        two(t, 20, a, c);
        Got g = run(receive(t.signal(150, 10), cn, 7));
        const bool ids = std::any_of(g.ev.begin(), g.ev.end(), [](auto& e) { return e.src == 2620001 && e.dst == 4711; }) && std::any_of(g.ev.begin(), g.ev.end(), [](auto& e) { return e.src == 123 && e.dst == 99; });
        snprintf(b, sizeof b, "%4.1f dB: %.1f %%, %d Rahmen, ab %.2f s, IDs %s, %05X/%03X/%03X, %lld, Gespräche %zu", cn, 100.0 * g.errors / 47 / std::max(1, g.frames), g.frames, g.firstAt, ids ? "ja" : "nein", g.st.wacn, g.st.sysid, g.st.nac, (long long)g.tries, (size_t)std::count_if(g.ev.begin(), g.ev.end(), [](auto& e) { return e.kind == 0; }));
        if (cn >= 7) check(g.frames >= 700 && ids && g.st.wacn == 0xBEE00, b); else printf("        %s\n", b);
    }
    printf("   mitten in ein Gespräch (ein Zeitschlitz, 5 s, 12 Versuche): Kennungen gefunden, erste Sprache im Mittel / spätestens nach\n");
    for (double cn : {10.0, 8.0, 7.0, 6.0, 5.0}) {
        int found = 0, wrong = 0, spoke = 0;
        double sum = 0, worst = 0;
        for (int k = 0; k < 12; k++) {
            Tx t(0x12345, 0x100 + k, 0x200 + k);
            t.begin(0, 0x80, 0, t.speech(180));
            t.run(168 + k);
            auto x = t.signal();
            x.erase(x.begin(), x.begin() + 4000 + 2000 * k);
            Got g = run(receive(std::move(x), cn, 50 + (unsigned)k));
            if (g.st.state == D::Status::Read) { if (g.st.wacn == 0x12345 && g.st.sysid == 0x100 + k && g.st.nac == 0x200 + k) found++; else wrong++; }
            if (g.firstAt >= 0) { spoke++; sum += g.firstAt; worst = std::max(worst, g.firstAt); }
        }
        snprintf(b, sizeof b, "%4.1f dB: %d von 12, falsch %d, %.2f / %.2f s", cn, found, wrong, spoke ? sum / spoke : -1, worst);
        if (cn >= 7) check(found == 12 && wrong == 0 && worst < 1.5, b); else printf("        %s\n", b);
    }
    {   // time: searching in vain costs the most
        Tx t(0xBEE00, 0x4A2, 0x3A1);
        for (int i = 0; i < 396; i++) { Tx::Bits r(320); for (int& v : r) v = (int)(t.rnd() & 1); Tx::kind(r, i % 12 < 10 ? D::Voice4 : D::SacchS); t.send(r); }
        const auto x = receive(t.signal());
        const auto t0 = std::chrono::steady_clock::now();
        Got g = run(x);
        const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count() / ((double)x.size() / 48000);
        snprintf(b, sizeof b, "Rechenzeit bei vergeblicher Suche: %.1f ms je Sekunde Signal", ms);
        check(ms < 400, b);
    }
    printf("   %s\n", bad ? "P25 Phase 2 FEHLER" : "P25 Phase 2 OK");
    return bad != 0;
}
