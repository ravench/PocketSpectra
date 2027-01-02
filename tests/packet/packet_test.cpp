// Packet radio host test: own G3RUH transmitter (packet_tx.h) at 1.92 MS/s -> AnalogRx NFM 20 kHz
// -> PacketDecoder. Frames must come out byte for byte: bursts with a frequency offset, frames
// sharing one flag, inverted deviation, bit clock off by 0.5 %, damaged frames, noise alone, a
// noise sweep (also at 240 kS/s, the input in "Fokus") and the loss with a too narrow channel filter.
//   packet_test                 runs the checks
//   packet_test bits out.raw    writes the reference frames as 22050 Hz s16 baseband (for the
//                               comparison with multimon-ng's FSK9600 decoder in run_all.sh)
#include "analog_rx.h"
#include "packet.h"
#include "packet_tx.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <random>
#include <string>
#include <utility>
#include <vector>
using namespace ptx;
static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

// The frames every check sends: APRS position through two digipeaters, a connected-mode I frame,
// supervisory and unnumbered frames, and 256 bytes of every value (long runs of ones: stuffing).
static std::vector<Bytes> reference() {
    Bytes all;
    for (int i = 0; i < 256; i++) all.push_back((uint8_t)(255 - i));
    return {
        ax25({{"APRS", 0, false}, {"N0CALL", 9, false}, {"DB0XYZ", 0, true}, {"WIDE2", 1, false}}, 0x03, 0xF0, text("!4903.50N/07201.75W-Test 9600")),
        ax25({{"N0CALL", 0, true}, {"DB0XYZ", 7, false}}, 0x54, 0xF0, text("Hello over a connection\r")),
        ax25({{"DB0XYZ", 7, true}, {"N0CALL", 0, false}}, 0x71, -1, {}),   // RR, N(R) 3, poll
        ax25({{"DB0XYZ", 7, true}, {"N0CALL", 0, false}}, 0x3F, -1, {}),   // SABM
        ax25({{"TLM", 0, false}, {"N0CALL", 11, false}}, 0x03, 0xF0, all),
    };
}

struct Rx {
    AudioOut ao;
    AnalogRx rx{ao};
    PacketDecoder dec;
    std::vector<Bytes> got;
    explicit Rx(int bw = 20000, double carrier = 200000, double fs = 1920000) {
        rx.setInputRate((int)fs);
        rx.setOffset(carrier);
        rx.setDemod(Demod::NFM, bw);
        rx.setSquelch(-200);
        rx.setAudioMuted(true);
        dec.reset();
        rx.setDiscriminatorSink([this](const float* x, size_t n) { dec.feed(x, n); });
    }
    void run(const std::vector<uint8_t>& iq) {
        for (size_t i = 0; i < iq.size(); i += 65536) {
            rx.onSamples(iq.data() + i, std::min<size_t>(65536, iq.size() - i));
            ao.L.clear(); ao.R.clear();
            for (auto& f : dec.poll()) { if (f.kind != PacketFrame::Plain) fails++; got.push_back(f.data); }
        }
    }
};

// [bursts] transmissions of the reference frames, one frame each ([each] = false: all in one,
// sharing single flags), 40 ms of noise before each; returns the frames received
static std::vector<Bytes> receive(const Channel& c, int bursts, bool each, int bw = 20000, int corrupt = -1) {
    auto ref = reference();
    std::mt19937 rng(c.seed);
    Rx r(bw, c.carrier, c.fs);
    std::vector<uint8_t> iq;
    for (int b = 0; b < bursts; b++) {
        if (each)
            for (auto& f : ref) transmit(iq, line(hdlcBits({f}, 30)), c, 0.04, rng);
        else
            transmit(iq, line(hdlcBits(ref, 30, 1, corrupt)), c, 0.04, rng);
        if (iq.size() > (32u << 20)) { r.run(iq); iq.clear(); }
    }
    transmit(iq, {0, 1}, c, 0.05, rng);  // noise to flush the filters
    r.run(iq);
    return r.got;
}

// frames of the noise sweep at 1.92 MS/s, step by step, for the same sweep at 240 kS/s
static int narrowRef[7];

static int matching(const std::vector<Bytes>& got) {
    auto ref = reference();
    int n = 0;
    for (auto& g : got) n += std::count(ref.begin(), ref.end(), g) > 0;
    return n;
}
static bool exact(const std::vector<Bytes>& got, int bursts) {
    auto ref = reference();
    if (got.size() != ref.size() * bursts) return false;
    for (size_t i = 0; i < got.size(); i++) if (got[i] != ref[i % ref.size()]) return false;
    return true;
}

static void writeRaw(const char* path, const std::vector<int16_t>& s) {
    FILE* f = fopen(path, "wb");
    if (!f) { perror(path); exit(2); }
    fwrite(s.data(), 2, s.size(), f);
    fclose(f);
}

// one sample that is not a number (NaN or infinite) straight into the decoder must not silence it:
// the same five frames before and after it, as ideal discriminator samples (5 per bit)
static void nanCheck() {
    std::vector<float> x;
    for (int b : line(hdlcBits(reference(), 40))) for (int k = 0; k < 5; k++) x.push_back(b ? 0.3f : -0.3f);
    for (float bad : {NAN, INFINITY}) {
        PacketDecoder d;
        d.reset();
        d.feed(x.data(), x.size());
        size_t before = d.poll().size();
        d.feed(&bad, 1);
        d.feed(x.data(), x.size());
        size_t after = d.poll().size();
        CHECK(before == 5 && after == 5, "ein Abtastwert %s: %zu Rahmen davor, %zu danach", std::isnan(bad) ? "NaN" : "unendlich", before, after);
    }
}

int main(int argc, char** argv) {
    if (argc >= 3 && !strcmp(argv[1], "bits")) {
        // ideal baseband at 22050 Hz: only the framing, scrambler and CRC are compared
        auto lb = line(hdlcBits(reference(), 60, 3));
        std::vector<int16_t> s(11025, 0);
        const double spb = 22050.0 / 9600, w = 0.8;
        for (size_t i = 0; i < (size_t)(lb.size() * spb); i++) {
            // each sample averages the level over 0.8 bit around it (the edges are not steps)
            double a = 0;
            for (int k = 0; k < 16; k++) {
                double t = i / spb + w * ((k + 0.5) / 16 - 0.5);
                a += lb[std::clamp((long)floor(t), 0L, (long)lb.size() - 1)] ? 1 : -1;
            }
            s.push_back((int16_t)(12000 * a / 16));
        }
        s.resize(s.size() + 11025, 0);
        writeRaw(argv[2], s);
        return 0;
    }
    auto ref = reference();
    nanCheck();
    // --- the two halves of the CRC agree with each other and with the catalogue value
    {
        Bytes v = text("123456789");
        uint16_t c = PacketDecoder::crc16(v.data(), v.size());
        appendFcs(v);
        CHECK(c == 0x906E && v[9] == 0x6E && v[10] == 0x90, "CRC-16/X.25 von \"123456789\": Decoder %04X, Sender %02X %02X (Soll 906E)", c, v[9], v[10]);
    }
    // --- scrambler: one changed line bit changes the descrambled stream at +0, +12 and +17
    {
        std::vector<int> zeros(64, 1);  // ones: NRZI level constant
        auto a = line(zeros);
        bool period = true;  // constant input: the line repeats what it sent 12 and 17 bits before
        for (size_t i = 17; i < a.size(); i++) period &= a[i] == (a[i - 12] ^ a[i - 17]);
        CHECK(period, "Scrambler: Dauer-Eins gibt s[n] = s[n-12] xor s[n-17]");
    }
    Channel clean;
    // --- clean signal, one frame per transmission
    {
        auto got = receive(clean, 4, true);
        CHECK(exact(got, 4), "sauberes Signal (%.0f dB): %zu von %zu Rahmen bytegenau", snrDb(clean), got.size(), ref.size() * 4);
    }
    // --- all frames in one transmission, single flags between them
    {
        auto got = receive(clean, 4, false);
        CHECK(exact(got, 4), "Rahmen dicht an dicht (eine Flagge dazwischen): %zu von %zu", got.size(), ref.size() * 4);
    }
    // --- frequency offset of the sender, inverted deviation, bit clock off
    for (double ferr : {-2000.0, 2000.0}) {
        Channel c = clean;
        c.ferr = ferr;
        auto got = receive(c, 4, true);
        CHECK(exact(got, 4), "Ablage %+.0f Hz: %zu von %zu", ferr, got.size(), ref.size() * 4);
    }
    {
        Channel c = clean;
        c.dev = -3000;
        auto got = receive(c, 4, true);
        CHECK(exact(got, 4), "Hub umgekehrt (invertiert): %zu von %zu", got.size(), ref.size() * 4);
    }
    for (double k : {0.995, 1.005}) {
        Channel c = clean;
        c.baud = 9600 * k;
        auto got = receive(c, 4, true);
        CHECK(exact(got, 4), "Takt %.0f Bd (%+.1f %%): %zu von %zu", c.baud, (k - 1) * 100, got.size(), ref.size() * 4);
    }
    for (double dev : {2400.0, 3500.0}) {
        Channel c = clean;
        c.dev = dev;
        c.ferr = 1000;
        auto got = receive(c, 4, true);
        CHECK(exact(got, 4), "Hub %.1f kHz, Ablage +1 kHz: %zu von %zu", dev / 1000, got.size(), ref.size() * 4);
    }
    // --- a frame with one wrong bit is dropped, its neighbours stay
    {
        auto got = receive(clean, 2, false, 20000, 1);
        bool ok = got.size() == 2 * (ref.size() - 1) && std::count(got.begin(), got.end(), ref[1]) == 0 && matching(got) == (int)got.size();
        CHECK(ok, "Rahmen mit falschem Bit: verworfen, %zu von %zu übrigen empfangen", got.size(), 2 * (ref.size() - 1));
    }
    // --- right CRC, but not AX.25 (address bytes with the low bit set): not reported
    {
        Bytes odd(40, 0x55);
        std::mt19937 rng(2);
        Rx r;
        std::vector<uint8_t> iq;
        transmit(iq, line(hdlcBits({odd, ref[0]}, 30)), clean, 0.04, rng);
        transmit(iq, {0, 1}, clean, 0.05, rng);
        r.run(iq);
        CHECK(r.got.size() == 1 && r.got[0] == ref[0], "Rahmen ohne AX.25-Adressfeld (CRC stimmt): nicht gemeldet, der folgende schon");
    }
    // --- noise sweep: share of frames received (25 transmissions of the 5 frames per step)
    {
        printf("   Rauschreihe, 20-kHz-Filter (S/N in 25 kHz Bandbreite -> Rahmen von %zu):\n", ref.size() * 25);
        std::vector<std::pair<double, int>> row;
        for (double amp : {6.5, 7.5, 9.0, 11.0, 14.0, 20.0, 50.0}) {
            Channel c = clean;
            c.noise = 30;
            c.amp = amp;
            c.seed = 11;
            auto got = receive(c, 25, true);
            int n = matching(got);
            row.push_back({snrDb(c), n});
            narrowRef[row.size() - 1] = n;
            printf("     %5.1f dB  %3d  (%3.0f %%)%s\n", snrDb(c), n, 100.0 * n / (ref.size() * 25), (int)got.size() != n ? "  FALSCHER RAHMEN" : "");
            if ((int)got.size() != n) fails++;
        }
        CHECK(row[6].second == (int)ref.size() * 25, "bei %.0f dB alle Rahmen", row[6].first);
        CHECK(row[5].second >= (int)(ref.size() * 25 * 0.95), "bei %.0f dB mindestens 95 %%: %d", row[5].first, row[5].second);
        CHECK(row[4].second >= (int)(ref.size() * 25 * 0.8), "bei %.0f dB mindestens 80 %%: %d", row[4].first, row[4].second);
    }
    // --- the same sweep at 240 kS/s, the input in "Fokus" (the station 50 kHz beside the centre),
    //     the noise scaled to the same S/N: at least as many frames at every step (5 % less at most)
    {
        printf("   dieselbe Rauschreihe bei 240 kS/s (Rahmen bei 1,92 MS/s -> 240 kS/s):\n");
        int k = 0;
        bool close = true;
        for (double amp : {6.5, 7.5, 9.0, 11.0, 14.0, 20.0, 50.0}) {
            Channel c = clean;
            c.fs = 240000;
            c.carrier = 50000;
            c.noise = 30 * std::sqrt(c.fs / 1920000);
            c.amp = amp;
            c.seed = 11;
            auto got = receive(c, 25, true);
            int n = matching(got);
            printf("     %5.1f dB  %3d -> %3d%s\n", snrDb(c), narrowRef[k], n, (int)got.size() != n ? "  FALSCHER RAHMEN" : "");
            if ((int)got.size() != n) fails++;
            close &= n >= narrowRef[k] - (int)(ref.size() * 25 * 0.05);
            k++;
        }
        CHECK(close, "240 kS/s mindestens wie 1,92 MS/s: höchstens 5 %% der Rahmen weniger je Stufe");
    }
    // --- channel filter: the 12.5 kHz of APRS at 1200 Bd is too narrow once the sender is off
    //     frequency; 25 kHz lets more noise in than the signal needs
    {
        printf("   Kanalfilter bei 2 kHz Ablage (Rahmen von %zu):\n", ref.size() * 20);
        int at9[3] = {0}, strong[3] = {0}, k = 0;
        for (int bw : {12500, 20000, 25000}) {
            Channel c = clean;
            c.noise = 30;
            c.ferr = 2000;
            c.seed = 12;
            c.amp = 14;
            at9[k] = matching(receive(c, 20, true, bw));
            double snr = snrDb(c);
            c.amp = 50;
            c.dev = 3500;
            strong[k] = matching(receive(c, 20, true, bw));
            printf("     %4.1f kHz: %3d bei %.0f dB und 3 kHz Hub, %3d bei %.0f dB und 3,5 kHz Hub\n", bw / 1000.0, at9[k], snr, strong[k], snrDb(c));
            k++;
        }
        CHECK(strong[1] == (int)ref.size() * 20 && at9[1] >= at9[0] + 10, "20-kHz-Filter: starkes Signal vollständig, bei 9 dB %d Rahmen mehr als mit 12,5 kHz", at9[1] - at9[0]);
    }
    // --- noise alone: 3 minutes through the receiver, 30 minutes straight into the decoder
    {
        Rx r;
        std::mt19937 rng(7);
        std::normal_distribution<float> nd(0, 30);
        std::vector<uint8_t> pool(1 << 24), iq(1 << 20);
        for (auto& v : pool) v = (uint8_t)std::clamp((int)lrint(127.4 + nd(rng)), 0, 255);
        const size_t total = (size_t)(180 * 2 * 1920000.0);
        for (size_t done = 0; done < total; done += iq.size()) {
            size_t at = (rng() % (pool.size() - iq.size())) & ~(size_t)1;
            std::copy(pool.begin() + at, pool.begin() + at + iq.size(), iq.begin());
            r.run(iq);
        }
        CHECK(r.got.empty(), "nur Rauschen, 3 Minuten durch den Empfänger: %zu Rahmen", r.got.size());
        PacketDecoder d;
        std::uniform_real_distribution<float> ud(-1, 1);  // the discriminator of noise is evenly spread
        std::vector<float> x(48000);
        for (int s = 0; s < 1800; s++) {
            for (auto& v : x) v = ud(rng);
            d.feed(x.data(), x.size());
        }
        CHECK(d.frames() == 0, "nur Rauschen, 30 Minuten direkt in den Decoder: %ld Rahmen", d.frames());
    }
    printf(fails ? "PACKET TEST FAILED (%d)\n" : "packet: all checks passed\n", fails);
    return fails ? 1 : 0;
}
