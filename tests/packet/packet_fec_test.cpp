// SPDX-License-Identifier: GPL-2.0-or-later
// Packet radio with error correction, host test: own FX.25 and IL2P transmitter (packet_fec_tx.h).
//   packet_fec_test                       runs the checks on bits, at 9600 Bd (G3RUH) and at 1200 Bd (AFSK)
//                                         through AnalogRx, and on noise
//   packet_fec_test hftx out.bits out.txt packets for 300 Bd: a line of 0 and 1 for each (as sent on the
//                                         air), and what has to come out
//   packet_fec_test hfrx in.bits in.txt [share]
//                                         the bits of HfPacketDecoder's receivers (HfPacketTest bits=…)
//                                         against that
#include "analog_rx.h"
#include "packet.h"
#include "packet_fec_tx.h"
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
using namespace ptx;
static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

static Bytes reference(int i) {
    Bytes all;
    for (int k = 0; k < 256; k++) all.push_back((uint8_t)(255 - k));
    switch (i) {
        case 0: return ax25({{"APRS", 0, true}, {"N0CALL", 9, false}, {"DB0XYZ", 0, true}, {"WIDE2", 1, false}}, 0x03, 0xF0, text("!4903.50N/07201.75W-Test FEC"));
        case 1: return ax25({{"N0CALL", 0, true}, {"DB0XYZ", 7, false}}, 0x54, 0xF0, text("Hello over a connection\r"));
        case 2: return ax25({{"DB0XYZ", 7, false}, {"N0CALL", 0, true}}, 0x71, -1, {});  // RR response, N(R) 3, P/F
        case 3: return ax25({{"DB0XYZ", 7, true}, {"N0CALL", 0, false}}, 0x3F, -1, {});  // SABM
        case 4: return ax25({{"TLM", 0, true}, {"N0CALL", 11, false}}, 0x03, 0xF0, all);
        case 5: return ax25({{"BEACON", 0, false}, {"N0CALL", 0, false}}, 0x03, 0xF0, text("UI, both C bits 0"));
    }
    Bytes big;  // four IL2P blocks
    for (int k = 0; k < 800; k++) big.push_back((uint8_t)(k * 37 >> 3));
    return ax25({{"FILE", 0, true}, {"N0CALL", 11, false}}, 0x03, 0xF0, big);
}
constexpr int kRefs = 7;

static const char* name(int kind) { static const char* n[] = {"AX.25", "FX.25", "IL2P", "IL2P+CRC"}; return n[kind]; }

static std::vector<PacketFrame> decode(const std::vector<int>& raw) {
    PacketFec d;
    std::vector<PacketFrame> out;
    for (int b : raw) d.bit(b, out);
    for (int i = 0; i < 40; i++) d.bit(i & 1, out);
    return out;
}
static bool one(const std::vector<PacketFrame>& g, const Bytes& f, int kind, int fixed) {
    return g.size() == 1 && g[0].data == f && g[0].kind == kind && g[0].fixed == fixed;
}

static void bitChecks() {
    std::mt19937 rng(1);
    // --- Reed-Solomon alone: up to half of the check bytes wrong, and one more
    int bad = 0, silent = 0, over = 0;
    for (int parity : {2, 4, 6, 8, 16, 32, 64})
        for (int first : {0, 1})
            for (int e = 0; e <= parity / 2 + 1; e++)
                for (int r = 0; r < 20; r++) {
                    Bytes d(1 + rng() % (255 - parity));
                    for (auto& v : d) v = (uint8_t)rng();
                    Bytes w = d, p = rsParity(d, parity, first);
                    w.insert(w.end(), p.begin(), p.end());
                    const Bytes good = w;
                    if (e > (int)w.size()) continue;
                    damage(w, 0, w.size(), e, rng);
                    int k = rsCorrect(w.data(), (int)w.size(), parity, first);
                    if (e <= parity / 2) bad += k != e || w != good;
                    else if (parity >= 16) { over++; silent += k >= 0; }
                }
    CHECK(bad == 0, "Reed-Solomon mit 2 bis 64 Prüfbytes: bis zur halben Zahl der Prüfbytes alles berichtigt");
    CHECK(silent == 0, "ein Fehler mehr (ab 16 Prüfbytes): %d von %d als nicht lesbar erkannt", over - silent, over);

    // --- FX.25: every tag, no error, all the block can take, one more
    int n = 0, clean = 0, full = 0, more = 0;
    for (auto& t : fecTags())
        for (int i = 0; i < kRefs; i++) {
            const Bytes f = reference(i);
            auto b = fx25Bits(f, t, 8, 0, rng);
            if (b.empty()) continue;
            n++;
            clean += one(decode(nrzi(b)), f, PacketFrame::Fx25, 0);
            full += one(decode(nrzi(fx25Bits(f, t, 8, t.parity / 2, rng))), f, PacketFrame::Fx25, t.parity / 2);
            more += decode(nrzi(fx25Bits(f, t, 8, t.parity / 2 + 1, rng))).empty();
        }
    CHECK(n > 30 && clean == n && full == n && more == n, "FX.25, 11 Kennungen: %d von %d ohne Fehler, %d mit 8/16/32 falschen Bytes, %d mit einem mehr verworfen", clean, n, full, more);
    {
        int ok = 0;
        for (int r = 0; r < 100; r++) {  // eight wrong bits in the tag
            auto b = fx25Bits(reference(0), fecTags()[r % 2], 8, 2, rng);
            std::vector<int> at(64);
            std::iota(at.begin(), at.end(), 64);
            std::shuffle(at.begin(), at.end(), rng);
            for (int k = 0; k < 8; k++) b[at[k]] ^= 1;
            ok += one(decode(nrzi(b)), reference(0), PacketFrame::Fx25, 2);
        }
        CHECK(ok == 100, "8 falsche Bits in der Kennung: %d von 100", ok);
        // a sender that breaks off in its block, then a whole packet
        auto b = fx25Bits(reference(4), fecTags()[8], 8, 0, rng);
        b.resize(600);
        auto next = fx25Bits(reference(0), fecTags()[1], 8, 0, rng);
        b.insert(b.end(), next.begin(), next.end());
        CHECK(b.empty() || one(decode(nrzi(b)), reference(0), PacketFrame::Fx25, 0), "abgebrochener Block kostet das nächste Paket nicht");
    }

    // --- IL2P: with and without CRC, both FEC levels, both header types, either polarity
    for (bool crc : {true, false})
        for (bool strong : {true, false}) {
            int all = 0, plain = 0, hurt = 0, turned = 0, typeZero = 0, lost = 0;
            for (int i = 0; i < kRefs; i++) {
                Bytes f = reference(i);
                if (i == 5 && !crc) f[6] |= 0x80, f[13] &= 0x7F;  // the two equal C bits need the CRC
                Il2pOptions o;
                o.crc = crc;
                o.full = strong;
                const int kind = crc ? PacketFrame::Il2pCrc : PacketFrame::Il2p;
                all++;
                auto bits = il2pBits(f, o, rng);
                plain += one(decode(bits), f, kind, 0);
                for (int& b : bits) b ^= 1;
                turned += one(decode(bits), f, kind, 0);
                o.typeOne = false;
                typeZero += one(decode(il2pBits(f, o, rng)), f, kind, 0);
                o.typeOne = true;
                o.headErrors = 1;
                if (strong) {  // 8 bytes in each block and one in the header
                    o.errors = 8;
                    auto g = decode(il2pBits(f, o, rng));
                    hurt += g.size() == 1 && g[0].data == f && g[0].kind == kind && (g[0].fixed == 1 || (g[0].fixed - 1) % 8 == 0);
                    o.errors = 9;
                    const bool payload = i != 2 && i != 3;  // these have a header only
                    lost += payload ? decode(il2pBits(f, o, rng)).empty() : 1;
                } else {
                    hurt += one(decode(il2pBits(f, o, rng)), f, kind, 1);
                    lost++;
                }
            }
            CHECK(plain == all && turned == all && typeZero == all && hurt == all && lost == all,
                  "%s, %s: %d von %d, umgepolt %d, Kopf ohne Adressen %d, mit Fehlern %d, zu viele verworfen %d",
                  crc ? "IL2P+CRC" : "IL2P ohne CRC", strong ? "16 Prüfbytes" : "2 bis 8 Prüfbytes", plain, all, turned, typeZero, hurt, lost);
        }
    {
        // packets without CRC right after each other: the bytes behind one belong to the next
        std::vector<int> b;
        Il2pOptions o;
        o.crc = false;
        o.preamble = 0;
        for (int i = 0; i < 4; i++) { auto p = il2pBits(reference(i), o, rng); b.insert(b.end(), p.begin(), p.end()); }
        CHECK(decode(b).size() == 4, "IL2P ohne CRC ohne Pause dazwischen: %zu von 4", decode(b).size());
    }
    // --- random bits
    PacketFec d;
    std::vector<PacketFrame> out;
    const long total = 3L * 3600 * 9600;
    uint64_t r = 0;
    std::mt19937_64 r64(5);
    for (long i = 0; i < total; i++, r >>= 1) {
        if (i % 64 == 0) r = r64();
        d.bit((int)(r & 1), out);
    }
    CHECK(out.empty(), "Zufallsbits, 3 Stunden zu 9600 Bd: %zu Rahmen", out.size());
}

static Channel channel(double amp, bool slow, double dev = 3000) {
    Channel c;
    c.fs = 240000;
    c.carrier = 50000;
    c.noise = 30 * std::sqrt(c.fs / 1920000);
    c.amp = amp;
    c.dev = dev;
    if (slow) c.baud = 1200;
    return c;
}

struct Rx {
    AudioOut ao;
    AnalogRx rx{ao};
    PacketDecoder fast;
    AfskFecDecoder afsk;
    std::vector<PacketFrame> got;
    const bool slow;
    explicit Rx(bool slow) : slow(slow) {
        rx.setInputRate(240000);  // the input in "Fokus": packet_test compares it with 1.92 MS/s
        rx.setOffset(50000);
        rx.setDemod(Demod::NFM, slow ? 12500 : 20000);
        rx.setSquelch(-200);
        rx.setAudioMuted(true);
        fast.reset();
        rx.setDiscriminatorSink([this](const float* x, size_t n) { if (this->slow) afsk.feed(x, n); else fast.feed(x, n); });
    }
    void run(const std::vector<uint8_t>& iq) {
        for (size_t i = 0; i < iq.size(); i += 65536) {
            rx.onSamples(iq.data() + i, std::min<size_t>(65536, iq.size() - i));
            ao.L.clear(); ao.R.clear();
            for (auto& f : slow ? afsk.poll() : fast.poll()) got.push_back(std::move(f));
        }
    }
};

enum Mode { Plain, Fx16, Fx32, Fx64, IlCrc, Il };
static const char* modeName[] = {"AX.25", "FX.25/16", "FX.25/32", "FX.25/64", "IL2P+CRC", "IL2P"};

static std::vector<int> packet(const Bytes& f, Mode m, bool slow, std::mt19937& rng) {
    const int pre = slow ? 25 : 30;
    if (m >= IlCrc) {
        Il2pOptions o;
        o.crc = m == IlCrc;
        o.preamble = pre;
        return il2pBits(f, o, rng);
    }
    std::vector<int> b;
    if (m == Plain) b = hdlcBits({f}, pre);
    else for (auto& t : fecTags()) {  // the smallest block that takes the frame
        if (t.parity != 8 << m) continue;
        auto c = fx25Bits(f, t, pre, 0, rng);
        if (!c.empty()) b = c;
    }
    return slow ? nrzi(b) : line(b);
}

struct Result { int right = 0, wrong = 0; };
// 60 packets (a position report over 128 bytes of block) in noise
static Result sweep(Mode m, bool slow, double amp, bool emphasis = false, int count = 60, double dev = 3000) {
    std::mt19937 rng(11);
    Rx r(slow);
    const Channel c = channel(amp, slow, dev);
    std::vector<Bytes> sent;
    std::vector<uint8_t> iq;
    for (int i = 0; i <= count; i++) {
        Bytes f = reference(i % 2);
        f.push_back((uint8_t)('0' + i % 10));
        f.push_back((uint8_t)(0x20 + i / 10));
        if (i < count) sent.push_back(f);
        const auto b = i < count ? packet(f, m, slow, rng) : std::vector<int>(4, 1);
        if (slow) transmitAfsk(iq, b, c, emphasis, 0.06, rng);
        else transmit(iq, b, c, 0.04, rng);
        r.run(iq);
        iq.clear();
    }
    Result s;
    const int kind = m == Plain ? PacketFrame::Plain : m <= Fx64 ? PacketFrame::Fx25 : m == IlCrc ? PacketFrame::Il2pCrc : PacketFrame::Il2p;
    for (auto& g : r.got) {
        auto at = std::find(sent.begin(), sent.end(), g.data);
        // Plain: the frame inside an unreadable FX.25 block; Il2p: the CRC itself was not readable
        const bool less = g.kind == (m <= Fx64 ? PacketFrame::Plain : PacketFrame::Il2p);
        if (at == sent.end() || (g.kind != kind && !less)) { s.wrong++; continue; }
        sent.erase(at);
        s.right++;
    }
    return s;
}

static void radioChecks() {
    std::mt19937 rng(3);
    // --- 9600 Bd: an FX.25 packet once and marked, also with neighbours of the other kinds
    {
        Rx r(false);
        const Channel c = channel(100, false);
        std::vector<uint8_t> iq;
        std::vector<int> kinds;
        for (int i = 0; i < 6; i++)
            for (Mode m : {Plain, Fx16, IlCrc, Il}) {
                Bytes f = reference(i);
                if (m == Fx16 && i == 4) f.resize(150);
                if (m == Il && i == 5) f[6] |= 0x80;
                transmit(iq, packet(f, m, false, rng), c, 0.02, rng);
                kinds.push_back(m == Plain ? PacketFrame::Plain : m == Fx16 ? PacketFrame::Fx25 : m == IlCrc ? PacketFrame::Il2pCrc : PacketFrame::Il2p);
            }
        transmit(iq, {0, 1}, c, 0.05, rng);
        r.run(iq);
        bool ok = r.got.size() == kinds.size();
        for (size_t i = 0; ok && i < kinds.size(); i++) ok = r.got[i].kind == kinds[i] && r.got[i].fixed == 0;
        CHECK(ok, "9600 Bd, vier Arten im Wechsel: %zu von %zu, jedes einmal und richtig benannt", r.got.size(), kinds.size());
        // the check bytes destroyed: the plain frame inside still counts, once
        auto b = fx25Bits(reference(0), fecTags()[1], 30, 0, rng);
        for (size_t i = b.size() - 16 - 128; i < b.size() - 16; i++) b[i] ^= (int)(rng() & 1);
        Rx q(false);
        iq.clear();
        transmit(iq, line(b), c, 0.02, rng);
        transmit(iq, {0, 1}, c, 0.05, rng);
        q.run(iq);
        CHECK(q.got.size() == 1 && q.got[0].kind == PacketFrame::Plain && q.got[0].data == reference(0), "FX.25-Block nicht lesbar: der einfache Rahmen darin kommt trotzdem, einmal");
    }
    for (bool slow : {false, true}) {
        const std::vector<Mode> modes = slow ? std::vector<Mode>{Fx16, Fx32, Fx64, IlCrc, Il} : std::vector<Mode>{Plain, Fx16, Fx32, Fx64, IlCrc, Il};
        printf("   Rauschreihe %s Bd, Pakete von 60 (S/N in 25 kHz):\n            ", slow ? "1200" : "9600");
        for (Mode m : modes) printf("%10s", modeName[m]);
        printf("\n");
        int wrong = 0, sum[6] = {0}, last[6] = {0};
        for (double amp : slow ? std::vector<double>{4.5, 5.5, 6.5, 7.5, 9, 14, 50} : std::vector<double>{6.5, 7.5, 9, 11, 14, 20, 50}) {
            printf("     %5.1f dB", snrDb(channel(amp, slow)));
            for (Mode m : modes) {
                const Result s = sweep(m, slow, amp);
                printf("%10d", s.right);
                wrong += s.wrong;
                sum[m] += last[m] = s.right;
            }
            printf("\n");
        }
        CHECK(wrong == 0, "kein falsches und kein doppeltes Paket");
        bool all = true;
        for (Mode m : modes) all &= last[m] == 60;
        CHECK(all, "starkes Signal: jede Art vollständig");
        if (!slow) CHECK(sum[Fx16] > sum[Plain] && sum[IlCrc] > sum[Plain], "mehr Pakete als ohne Fehlerkorrektur");
        else
            for (double dev : {2000.0, 3000.0, 4500.0})
                for (bool e : {false, true}) {
                    const int f = sweep(Fx16, true, 20, e, 20, dev).right, i = sweep(IlCrc, true, 20, e, 20, dev).right;
                    CHECK(f == 20 && i == 20, "Hub %.1f kHz%s: FX.25 %d, IL2P %d von 20", dev / 1000, e ? ", mit Preemphasis" : "", f, i);
                }
    }
    // --- noise
    AfskFecDecoder d;
    PacketDecoder f;
    f.reset();
    std::uniform_real_distribution<float> ud(-1, 1);
    std::vector<float> x(48000), y(48000);
    size_t n = 0, k = 0;
    float lp = 0;
    for (int s = 0; s < 1200; s++) {
        for (size_t i = 0; i < x.size(); i++) y[i] = lp += 0.3f * ((x[i] = ud(rng)) - lp);
        d.feed(s < 600 ? x.data() : y.data(), x.size());  // even, and falling towards high tones
        f.feed(x.data(), x.size());
        n += d.poll().size();
        k += f.poll().size();
    }
    CHECK(n == 0 && k == 0, "nur Rauschen, 20 Minuten: 1200 Bd %zu, 9600 Bd %zu Rahmen", n, k);
}

static std::string hexOf(const Bytes& f) {
    std::string s;
    char h[3];
    for (uint8_t v : f) { snprintf(h, sizeof h, "%02x", v); s += h; }
    return s;
}

int main(int argc, char** argv) {
    if (argc >= 4 && !strcmp(argv[1], "hftx")) {
        std::mt19937 rng(4);
        std::ofstream bits(argv[2]), want(argv[3]);
        for (int i = 0; i < 24; i++) {
            Bytes f = reference(i % 6 == 4 ? 1 : i % 6);
            const Mode m = std::vector<Mode>{Fx16, IlCrc, Il, Fx32}[i % 4];
            if (m == Il && i % 6 == 5) f[6] |= 0x80;
            if (f.size() > 16) f.push_back((uint8_t)('a' + i));  // no two alike
            for (int b : packet(f, m, true, rng)) bits << b;
            bits << "\n";
            want << hexOf(f) << " " << (m == IlCrc ? "IL2P+CRC" : m == Il ? "IL2P" : "FX.25") << "\n";
        }
        return 0;
    }
    if (argc >= 4 && !strcmp(argv[1], "hfrx")) {
        std::ifstream in(argv[2], std::ios::binary), want(argv[3]);
        std::vector<std::string> sent;
        for (std::string l; std::getline(want, l);) sent.push_back(l);
        const double min = argc > 4 ? atof(argv[4]) : 1;
        const size_t n = sent.size();
        size_t right = 0, wrong = 0;
        long fixed = 0;
        HfFecDecoder d;
        for (uint8_t h[3]; in.read((char*)h, 3);) {  // receiver, number of bits (high byte first), bits
            Bytes b(h[1] << 8 | h[2]);
            in.read((char*)b.data(), (long)b.size());
            d.bits(h[0], b.data(), b.size());
            for (auto& f : d.poll()) {
                auto at = std::find(sent.begin(), sent.end(), hexOf(f.data) + " " + name(f.kind));
                if (at == sent.end()) { wrong++; continue; }
                sent.erase(at);
                right++;
                fixed += f.fixed;
            }
        }
        const bool ok = wrong == 0 && right >= min * n;
        printf("%s %zu von %zu Paketen mit FX.25 oder IL2P, %ld Bytes berichtigt, %zu falsche oder doppelte\n", ok ? "OK  " : "FAIL", right, n, fixed, wrong);
        return ok ? 0 : 1;
    }
    bitChecks();
    radioChecks();
    printf(fails ? "PACKET FEC TEST FAILED (%d)\n" : "packet fec: all checks passed\n", fails);
    return fails ? 1 : 0;
}
