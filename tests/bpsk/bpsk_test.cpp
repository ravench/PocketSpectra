// SPDX-License-Identifier: GPL-3.0-or-later
// BPSK satellite telemetry host test. First the framing alone: the soft symbols of a packet received
// from AO-73 (ao73.txt, from the tests of gr-satellites) must give the 256 bytes in it, and the own
// encoder must send the same symbols. Then an own transmitter at 1.92 MS/s or 240 kS/s -> AnalogRx
// (AM, the channel samples before the detector) -> BpskDecoder: AO-40 FEC and AX.25 (plain and G3RUH)
// at 1200 to 9600 Bd with frequency offset, Doppler drift, clock error, noise; noise and other
// signals give nothing. Eb/N0 counts information bits (FEC) or line bits (AX.25).
//   bpsk_test <ao73.txt>
#include "analog_rx.h"
#include "bpsk.h"
#include "packet_tx.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <random>
#include <string>
#include <vector>
using cf = std::complex<float>;
static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

// ------------------------------------------------------------------ AO-40 FEC encoder

static int gmul(int a, int b) { int r = 0; for (; b; b >>= 1) { if (b & 1) r ^= a; a <<= 1; if (a & 256) a ^= 0x187; } return r; }
static int gpow(int e) { int r = 1; for (e %= 255; e > 0; e--) r = gmul(r, 2); return r; }

// the 5200 symbols of a frame, 1 = no phase change
static std::vector<int> encode(const std::vector<uint8_t>& f) {
    std::vector<int> gen{1};  // generator polynomial, highest power first
    for (int i = 0; i < 32; i++) {
        const int r = gpow(11 * (112 + i));
        gen.push_back(0);
        for (size_t k = gen.size() - 1; k > 0; k--) gen[k] ^= gmul(gen[k - 1], r);
    }
    std::vector<uint8_t> all(320);
    for (int w = 0; w < 2; w++) {
        std::vector<int> m(160, 0);
        for (int i = 0; i < 128; i++) m[(size_t)i] = all[(size_t)(2 * i + w)] = f[(size_t)(2 * i + w)];
        for (size_t i = 0; i < 128; i++) { const int q = m[i]; if (q) for (size_t k = 0; k <= 32; k++) m[i + k] ^= gmul(q, gen[k]); }
        for (int i = 128; i < 160; i++) all[(size_t)(2 * i + w)] = (uint8_t)m[(size_t)i];
    }
    std::vector<int> out(5200, 0);
    for (int i = 0; i < 65; i++) out[(size_t)i * 80] = Ao40Fec::syncBit(i);
    int sr = 0, k = 65;
    auto put = [&](int b) { out[(size_t)(k % 65 * 80 + k / 65)] = b; k++; };
    for (int t = 0; t < 2566; t++) {
        const int b = t < 2560 ? (all[(size_t)t / 8] ^ Ao40Fec::scrambler(t / 8)) >> (7 - t % 8) & 1 : 0;
        sr = (sr << 1 | b) & 127;
        put(__builtin_parity((unsigned)(sr & 0x4F)));
        put(1 ^ __builtin_parity((unsigned)(sr & 0x6D)));
    }
    return out;
}

// ------------------------------------------------------------------ transmitter

struct Tx {
    double baud = 1200, offset = 0, drift = 0, ppm = 0, ebn0 = 100, rate = 1, fs = 240000, carrier = 60000;
    bool rrc = true;        // else rectangular symbols
    double lead = 0.1, tail = 0.1;  // seconds of noise before and after
};

// [diff] 1 = no phase change; to cu8 with noise
static std::vector<uint8_t> modulate(const std::vector<int>& diff, const Tx& t, std::mt19937& rng) {
    std::vector<float> lev{1};
    for (int b : diff) lev.push_back(b ? lev.back() : -lev.back());
    const double spb = t.fs / (t.baud * (1 + t.ppm * 1e-6)), al = 0.35;
    auto pulse = [&](double x) {
        if (!t.rrc) return std::fabs(x) <= 0.5 ? 1.0 : 0.0;
        if (std::fabs(x) < 1e-9) return 1 - al + 4 * al / M_PI;
        if (std::fabs(std::fabs(4 * al * x) - 1) < 1e-6) x += 1e-5;
        return (std::sin(M_PI * x * (1 - al)) + 4 * al * x * std::cos(M_PI * x * (1 + al))) / (M_PI * x * (1 - 16 * al * al * x * x));
    };
    const int span = t.rrc ? 5 : 1, over = 64;
    std::vector<float> table((size_t)(2 * span * over + 1));
    for (size_t i = 0; i < table.size(); i++) table[i] = (float)pulse((double)i / over - span);
    const float amp = 0.25f;
    // energy per symbol amp^2 * spb; noise power per complex sample N0
    const double n0 = amp * amp * spb / (t.rate * std::pow(10, t.ebn0 / 10));
    std::normal_distribution<float> g(0, (float)std::sqrt(n0 / 2));
    const long lead = (long)(t.lead * t.fs), len = (long)((double)lev.size() * spb), tail = (long)(t.tail * t.fs);
    std::vector<uint8_t> iq;
    iq.reserve((size_t)(lead + len + tail) * 2);
    double ph = 1;
    // the noise at low Eb/N0 is much stronger than the signal: scaled so that it fits into 8 bits
    const float scale = (float)std::min(1.0, 0.3 / std::sqrt(n0 / 2 + 1e-12));
    for (long i = -lead; i < len + tail; i++) {
        float a = 0;
        if (i >= 0 && i < len) {
            const double x = (double)i / spb;
            for (long k = std::max(0L, (long)x - span + 1); k <= std::min((long)lev.size() - 1, (long)x + span); k++) {
                const double p = (x - (double)k + span) * over;
                if (p >= 0 && p < (double)table.size() - 1) a += lev[(size_t)k] * table[(size_t)(p + 0.5)];
            }
        }
        const double at = (double)i / t.fs;
        ph = 2 * M_PI * std::fmod((t.carrier + t.offset) * at + 0.5 * t.drift * at * at, 1.0);
        const cf s = scale * (amp * a * cf((float)std::cos(ph), (float)std::sin(ph)) + (n0 > 1e-9 ? cf(g(rng), g(rng)) : cf{}));
        for (float v : {s.real(), s.imag()}) iq.push_back((uint8_t)std::clamp((int)std::lround(127.5f + 127.f * v), 0, 255));
    }
    return iq;
}

struct Rx {
    AudioOut ao;
    AnalogRx rx{ao};
    BpskDecoder dec;
    std::vector<BpskDecoder::Frame> got;
    double q = 0, off = 0;
    Rx(int baud, double fs, double carrier) {
        rx.setInputRate((int)fs);
        rx.setOffset(carrier);
        rx.setAfc(false);
        rx.setDemod(Demod::AM, baud >= 9600 ? 25000 : 12500);
        rx.setSquelch(-200);
        rx.setAudioMuted(true);
        dec.setBaud(baud);
        rx.setIqSink([this](const cf* x, size_t n) { dec.feed(x, n); });
    }
    void run(const std::vector<uint8_t>& iq) {
        for (size_t i = 0; i < iq.size(); i += 32768) {
            rx.onSamples(iq.data() + i, std::min<size_t>(32768, iq.size() - i));
            ao.L.clear(); ao.R.clear();
            for (auto& f : dec.poll()) got.push_back(f);
            if (dec.quality() > q) { q = dec.quality(); off = dec.offsetHz(); }
        }
    }
};

static std::vector<uint8_t> hexBytes(const std::string& s) {
    std::vector<uint8_t> r;
    for (size_t i = 0; i + 1 < s.size(); i += 2) r.push_back((uint8_t)std::stoi(s.substr(i, 2), nullptr, 16));
    return r;
}

static std::vector<uint8_t> randomFrame(std::mt19937& rng) {
    std::vector<uint8_t> f(256);
    for (auto& b : f) b = (uint8_t)rng();
    return f;
}

// [n] FEC frames on end; how many came out right, and whether anything else did
static int fecRun(Tx t, int n, unsigned seed, int* wrong = nullptr, double* off = nullptr) {
    std::mt19937 rng(seed);
    std::vector<int> d(200, 1);
    for (size_t i = 0; i < d.size(); i++) d[i] = (int)(rng() & 1);
    std::vector<std::vector<uint8_t>> sent;
    for (int i = 0; i < n; i++) {
        sent.push_back(randomFrame(rng));
        for (int b : encode(sent.back())) d.push_back(b);
    }
    for (int i = 0; i < 30; i++) d.push_back((int)(rng() & 1));
    t.rate = 2048.0 / 5200;
    Rx r((int)t.baud, t.fs, t.carrier);
    r.run(modulate(d, t, rng));
    int ok = 0;
    for (auto& g : r.got) {
        if (g.fec && std::find(sent.begin(), sent.end(), g.data) != sent.end()) ok++;
        else if (wrong) ++*wrong;
    }
    if (off) *off = r.off;
    return ok;
}

static ptx::Bytes axFrame(int i, size_t len) {
    std::string s = "TLM " + std::to_string(i) + " ";
    while (s.size() < len) s += (char)(' ' + (i * 31 + (int)s.size() * 17) % 95);
    return ptx::ax25({{"CQ", 0, false}, {"ON99XX", 1, false}}, 0x03, 0xF0, ptx::text(s.c_str()));
}

// [n] bursts of one AX.25 frame of 80 bytes; the frames that came out right
static int axRun(Tx t, int n, bool scrambled, unsigned seed, int* wrong = nullptr) {
    std::mt19937 rng(seed);
    Rx r((int)t.baud, t.fs, t.carrier);
    std::vector<ptx::Bytes> sent;
    int ok = 0;
    for (int i = 0; i < n; i++) {
        sent.push_back(axFrame(i, 80));
        auto bits = ptx::hdlcBits({sent.back()}, 40);
        for (int k = 0; k < 12; k++) bits.push_back(k % 8 != 0 && k % 8 != 7);
        // NRZI, scrambler 1 + x^12 + x^17, then BPSK by the level: differential products of the levels
        std::vector<int> d;
        int lev = 0, prev = 0;
        uint32_t sr = 0x1ABCD;
        for (int b : bits) {
            if (!b) lev ^= 1;
            int o = lev;
            if (scrambled) { o = (lev ^ (int)(sr >> 11) ^ (int)(sr >> 16)) & 1; sr = sr << 1 | (uint32_t)o; }
            d.push_back(o == prev);
            prev = o;
        }
        r.run(modulate(d, t, rng));
    }
    for (auto& g : r.got) {
        if (!g.fec && std::find(sent.begin(), sent.end(), g.data) != sent.end()) ok++;
        else if (wrong) ++*wrong;
    }
    return ok;
}

int main(int, char** argv) {
    // ---- the packet from AO-73
    {
        std::ifstream f(argv[1]);
        std::string line, sym, ref;
        bool second = false;
        while (std::getline(f, line)) {
            if (line.empty() || line[0] == '#') continue;
            if (line[0] == '=') second = true; else (second ? ref : sym) += line;
        }
        const auto s = hexBytes(sym), want = hexBytes(ref);
        Ao40Fec dec;
        dec.reset();
        int frames = 0;
        std::vector<uint8_t> got;
        size_t end = 0;
        for (size_t i = 0; i < s.size(); i++)
            if (dec.symbol((int8_t)s[i])) { frames++; got.assign(dec.frame().begin(), dec.frame().end()); end = i + 1; }
        CHECK(want.size() == 256 && frames == 1 && got == want, "Paket von AO-73: %d Rahmen, 256 Bytes %s, %d Bytes berichtigt", frames, got == want ? "richtig" : "falsch", dec.errors());
        if (frames == 1) {
            const auto e = encode(want);
            int diff = 0;
            for (size_t i = 0; i < 5200; i++) diff += ((int8_t)s[end - 5200 + i] > 0) != e[i];
            CHECK(diff < 100, "eigener Sender gegen das empfangene Paket: %d von 5200 Symbolen anders (Empfangsfehler)", diff);
        }
    }
    // ---- Reed-Solomon: up to 16 wrong bytes put right, more refused
    {
        std::mt19937 rng(5);
        int right = 0, refused = 0;
        for (int n = 0; n < 200; n++) {
            const auto f = randomFrame(rng);
            std::vector<uint8_t> cw(160, 0);
            for (size_t i = 0; i < 128; i++) cw[i] = f[i];
            // parity by the generator, as in encode()
            std::vector<int> gen{1};
            for (int i = 0; i < 32; i++) { const int r = gpow(11 * (112 + i)); gen.push_back(0); for (size_t k = gen.size() - 1; k > 0; k--) gen[k] ^= gmul(gen[k - 1], r); }
            std::vector<int> m(cw.begin(), cw.end());
            for (size_t i = 0; i < 128; i++) { const int q = m[i]; if (q) for (size_t k = 0; k <= 32; k++) m[i + k] ^= gmul(q, gen[k]); }
            for (size_t i = 128; i < 160; i++) cw[i] = (uint8_t)m[i];
            const auto good = cw;
            std::vector<int> at(160);
            for (int i = 0; i < 160; i++) at[(size_t)i] = i;
            std::shuffle(at.begin(), at.end(), rng);
            const int k = n % 2 ? 17 + n % 9 : n / 2 % 17;
            for (int i = 0; i < k; i++) cw[(size_t)at[(size_t)i]] ^= (uint8_t)(1 + rng() % 255);
            const int r = Ao40Fec::rsDecode(cw.data(), 160);
            if (k <= 16) right += r == k && cw == good; else refused += r < 0;
        }
        CHECK(right == 100 && refused == 100, "Reed-Solomon: %d von 100 mit 0-16 Fehlern berichtigt, %d von 100 mit mehr abgelehnt", right, refused);
    }
    // ---- FEC over the receiver
    {
        Tx t;
        t.ebn0 = 15;
        int wrong = 0;
        double off = 0;
        int a = fecRun(t, 2, 1, &wrong, &off);
        CHECK(a == 2 && wrong == 0 && std::fabs(off) < 5, "FEC 1200 Bd bei 15 dB: %d von 2, Ablage %.0f Hz", a, off);
        t.fs = 1920000; t.carrier = 200000; t.offset = -2500; t.rrc = false;
        a = fecRun(t, 1, 2, &wrong, &off);
        CHECK(a == 1 && wrong == 0 && std::fabs(off + 2500) < 10, "  bei 1,92 MS/s, 2,5 kHz daneben, eckige Symbole: %d von 1, Ablage %.0f Hz", a, off);
        t = Tx(); t.ebn0 = 8; t.offset = 1500; t.drift = -60; t.ppm = 100;
        a = fecRun(t, 4, 3, &wrong);
        CHECK(a == 4 && wrong == 0, "  mit 60 Hz/s Doppler und 100 ppm Takt bei 8 dB: %d von 4", a);
        for (double e : {7.0, 6.0, 5.5, 5.0}) {
            t = Tx(); t.ebn0 = e; t.offset = 400;
            a = fecRun(t, 10, 10 + (unsigned)e, &wrong);
            printf("   FEC, Eb/N0 %.1f dB: %d von 10\n", e, a);
            if (e == 6.0) CHECK(a >= 9 && wrong == 0, "FEC bei 6 dB: %d von 10, %d falsch", a, wrong);
        }
    }
    // ---- AX.25
    for (int baud : {1200, 2400, 4800, 9600})
        for (bool scr : {false, true}) {
            Tx t;
            t.baud = baud; t.ebn0 = 16; t.offset = baud >= 9600 ? 1500 : 1000; t.lead = t.tail = 0.05;
            int wrong = 0;
            const int a = axRun(t, 10, scr, (unsigned)baud, &wrong);
            t.ebn0 = 12; t.offset = -t.offset;
            const int b = axRun(t, 20, scr, (unsigned)baud + 1, &wrong);
            // the plain flags at 9600 Bd hold few phase changes, so the clock starts late now and then: some first frames are lost
            CHECK(a >= (baud == 9600 && !scr ? 7 : 10) && b >= 16 && wrong == 0, "AX.25 %d Bd %s: %d von 10 bei 16 dB, %d von 20 bei 12 dB, %d falsch", baud, scr ? "G3RUH" : "ohne Verwürfler", a, b, wrong);
        }
    // ---- nothing out of noise, a carrier and FSK
    {
        std::mt19937 rng(77);
        std::normal_distribution<float> g(0, 0.2f);
        int frames = 0;
        for (int baud : {1200, 9600}) {
            BpskDecoder d;
            d.setBaud(baud);
            std::vector<cf> x(48000);
            double q = 0;
            for (int s = 0; s < 120; s++) {
                for (size_t i = 0; i < x.size(); i++) x[i] = cf(g(rng), g(rng)) + (s >= 60 ? std::polar(0.3f, (float)(2 * M_PI * 0.01 * (double)(i % 100) * (s % 2 ? 1 : 0))) : cf{});
                d.feed(x.data(), x.size());
                frames += (int)d.poll().size();
                if (s < 60 && s > 2) q = std::max(q, (double)d.quality());
            }
            CHECK(q < 0.45, "Rauschen %d Bd: Güte höchstens %.2f", baud, q);
        }
        CHECK(frames == 0, "je 1 min Rauschen und Träger bei 1200 und 9600 Bd: %d Rahmen", frames);
        BpskDecoder d;
        d.setBaud(1200);
        std::vector<cf> bad(100, cf(NAN, INFINITY));
        d.feed(bad.data(), bad.size());
        CHECK(std::isfinite(d.quality()) && std::isfinite(d.offsetHz()), "NaN und unendlich im Eingang");
    }
    printf(fails ? "   BPSK FAIL (%d)\n" : "   BPSK OK\n", fails);
    return fails ? 1 : 0;
}
