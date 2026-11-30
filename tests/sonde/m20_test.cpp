// M20 host test: own Meteomodem M20 transmitter (frame with GPS data and the Meteomodem
// checksum, sync pattern and bit coding as for the M10, 2-FSK 9600 symbols/s) -> channel filter
// and FM discriminator like the app's NFM path -> M20Decoder. Checks all decoded values, both
// polarities, frequency offset, clock error, frames with a wrong checksum, that M10 and M20 do
// not take each other's frames, the decode rate over noise, and that noise alone gives no frames.
// (The checksum and the bit coding are checked against the reference tables in m10_test.cpp.)
#include "m10.h"
#include "m20.h"
#include "sonde_tx.h"

static double latOf(int k) { return -33.9 + 1e-4 * k; }

static std::vector<uint8_t> frame(int k, int len = 0x45) {
    std::vector<uint8_t> f(len + 1, 0);
    f[0] = (uint8_t)len;
    f[1] = 0x20;
    for (int i = 0x02; i < 0x08; i++) f[i] = (uint8_t)(i * 5 + k);  // sensor values
    put24(&f[0x08], 2800000 + 525 * k);                             // 28 km: needs all 24 bits
    put16(&f[0x0B], 350);
    put16(&f[0x0D], -425);
    put24(&f[0x0F], 345600 + k);
    const uint32_t sn = 40u | 1u << 7 | 2345u << 10 | 1u << 23;      // "305-2-12345"
    f[0x12] = (uint8_t)sn;
    f[0x13] = (uint8_t)(sn >> 8);
    f[0x14] = (uint8_t)(sn >> 16);
    f[0x15] = (uint8_t)k;
    put16(&f[0x18], -500);
    put16(&f[0x1A], 2395);
    put32(&f[0x1C], (int32_t)lrint(latOf(k) * 1e6));
    put32(&f[0x20], (int32_t)lrint(151.2 * 1e6));
    f[0x26] = 200;  // 200 / 255 * 3.3 V = 2.59 V
    for (int i = 0x27; i < len - 1; i++) f[i] = (uint8_t)(0x30 + i);
    meteomodemSeal(f);
    return f;
}

static Symbols transmit(int n, int len = 0x45, int badBit = -1) {
    Symbols s;
    idle(s, 300);
    for (int k = 0; k < n; k++) {
        auto f = frame(k, len);
        if (badBit >= 0) f[badBit / 8] ^= (uint8_t)(0x80 >> (badBit % 8));
        meteomodemFrame(s, f);
        idle(s, 600);
    }
    return s;
}

struct Result {
    std::vector<SondeFrame> got;
    long syncs = 0;
    int hits = 0;  // frames with the right values, each number once; -1 = a wrong one
};

static Result decode(const std::vector<float>& disc, int rate, int n) {
    M20Decoder d(rate);
    for (size_t i = 0; i < disc.size(); i += 4096) d.feed(disc.data() + i, std::min<size_t>(4096, disc.size() - i));
    Result r;
    r.got = d.poll();
    r.syncs = d.syncs();
    std::vector<int> seen(n, 0);
    bool allOk = true;
    for (auto& f : r.got) {
        const int k = f.frame;
        bool ok = k >= 0 && k < n && f.type == "M20" && f.serial == "305-2-12345" && f.hasPos && f.sats == -1;
        ok = ok && std::fabs(f.lat - latOf(k)) < 1e-6 && std::fabs(f.lon - 151.2) < 1e-6 && std::fabs(f.alt - (28000 + 5.25 * k)) < 0.01;
        ok = ok && std::fabs(f.vE - 3.5) < 0.005 && std::fabs(f.vN + 4.25) < 0.005 && std::fabs(f.vU + 5) < 0.005 && std::fabs(f.batteryV - 2.588f) < 0.01f;
        if (ok && !seen[k]++) r.hits++;
        else allOk = false;
    }
    if (!allOk) r.hits = -1;
    return r;
}

int main() {
    const int rate = 48000;
    // ---- frame logic on a perfect discriminator signal
    {
        auto r = decode(ideal(transmit(8), 9600, rate), rate, 8);
        CHECK(r.hits == 8 && r.syncs == 8, "M20: %d von 8 Rahmen, Serie %s, %.2f V, Position/Geschwindigkeit %s", r.hits, r.got.empty() ? "-" : r.got[0].serial.c_str(),
              r.got.empty() ? 0 : r.got[0].batteryV, r.hits == 8 ? "richtig" : "FALSCH");
        auto disc = ideal(transmit(8), 9600, rate);
        for (float& v : disc) v = -0.3f * v + 0.4f;
        r = decode(disc, rate, 8);
        CHECK(r.hits == 8, "umgekehrte Polarität mit Ablage: %d von 8", r.hits);
        r = decode(ideal(transmit(8, 0x43), 9600, rate), rate, 8);
        CHECK(r.hits == 8, "kurzer Rahmen älterer Firmware (Länge 0x43): %d von 8", r.hits);
        int reported = 0;
        long syncs = 0;
        for (int bit : {16, 37, 200, 407, 543, 544, 559}) {
            auto rb = decode(ideal(transmit(3, 0x45, bit), 9600, rate), rate, 3);
            reported += (int)rb.got.size();
            syncs += rb.syncs;
        }
        CHECK(reported == 0 && syncs == 21, "ein falsches Bit (7 Stellen, je 3 Rahmen): %d Rahmen gemeldet, %ld von 21 Rahmenanfängen gezählt", reported, syncs);
    }
    {
        // each decoder ignores the other type (same header and coding)
        auto m20 = ideal(transmit(8), 9600, rate);
        M10Decoder d10(rate);
        d10.feed(m20.data(), m20.size());
        std::vector<uint8_t> f(0x65, 0);
        f[0] = 0x64;
        f[1] = 0x9F;
        meteomodemSeal(f);
        Symbols s;
        idle(s, 300);
        for (int k = 0; k < 8; k++) { meteomodemFrame(s, f); idle(s, 600); }
        auto m10 = ideal(s, 9615, rate);
        M20Decoder d20(rate);
        d20.feed(m10.data(), m10.size());
        M10Decoder d10b(rate);
        d10b.feed(m10.data(), m10.size());
        CHECK(d10.syncs() == 0 && d10.frames() == 0 && d20.syncs() == 0 && d20.frames() == 0 && d10b.frames() == 8,
              "M10-Decoder an M20: %ld Rahmenanfänge; M20-Decoder an M10: %ld (M10-Decoder dort: %ld Rahmen)", d10.syncs(), d20.syncs(), d10b.frames());
    }

    // ---- through the receiver: 2-FSK +-5.8 kHz, 48 kS/s, channel filter 25 kHz
    Link link;
    link.symRate = 9600;
    link.dev = 5800;
    link.bt = 1.8;
    const int n = 40;
    const Symbols tx = transmit(n);
    {
        link.ferr = -3000;
        auto r = decode(receive(noisy(modulate(tx, link), 80), rate, 25000, -0.2), rate, n);
        CHECK(r.hits == n, "Empfänger 48 kS/s, 25 kHz, C/N0 80 dBHz, Ablage -3 kHz: %d von %d", r.hits, n);
        link.ferr = 0;
        Link l2 = link;
        l2.symRate = 9625;
        l2.invert = true;
        r = decode(receive(noisy(modulate(tx, l2), 80), rate, 25000), rate, n);
        CHECK(r.hits == n, "Takt 9625 statt 9600, umgekehrter Hub: %d von %d", r.hits, n);
    }
    printf("   Rahmen von %d mit richtigen Werten, 48 kS/s (C/N0 in dBHz; SNR in 25 kHz = C/N0 - 44 dB)\n", n);
    printf("   %-22s", "C/N0");
    const double levels[] = {60, 58, 56, 54, 52, 50};
    for (double c : levels) printf("%6.0f", c);
    printf("\n");
    int ref = 0, worst = 0;
    const auto clean = modulate(tx, link);
    for (double bw : {15000.0, 20000.0, 25000.0}) {
        printf("   %4.1f kHz               ", bw / 1000);
        for (double c : levels) {
            auto r = decode(receive(noisy(clean, c), rate, bw), rate, n);
            printf("%6d", r.hits);
            worst = std::min(worst, r.hits);
            if (c == 58 && bw == 25000) ref = r.hits;
        }
        printf("\n");
    }
    CHECK(ref >= n - 2 && worst >= 0, "25 kHz, C/N0 58 dBHz (SNR 14 dB): %d von %d, nirgends falsche Werte", ref, n);
    {
        auto nz = noiseOnly(600, 25000, 9);
        M20Decoder d(rate);
        d.feed(nz.data(), nz.size());
        CHECK(d.frames() == 0 && d.syncs() <= 1, "10 min Rauschen: %ld Rahmen, %ld Rahmenanfänge", d.frames(), d.syncs());
    }
    printf(fails ? "M20 TEST FAILED (%d)\n" : "sonde_m20: all checks passed\n", fails);
    return fails ? 1 : 0;
}
