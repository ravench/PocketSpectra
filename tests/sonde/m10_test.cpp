// M10 host test: own Meteomodem M10 transmitter (frames with Trimble or Gtop GPS data, the
// Meteomodem checksum, sync pattern and bit coding, 2-FSK 9615 symbols/s) -> channel filter and
// FM discriminator like the app's NFM path -> M10Decoder. Checks the checksum and the coding
// against the tables in the reference notes, all decoded values, both polarities, frequency
// offset, clock error, frames with a wrong checksum, the decode rate over noise, filter width
// and sample rate, and that noise alone gives no frames.
#include "m10.h"
#include "sonde_tx.h"

// The checksum step as the 16 x 24 matrix printed in the reference decoder (rows = new checksum
// bits 0..15, columns = data byte bits 0..7, then old checksum bits 0..15).
static const char* kCheckMatrix[16] = {
    "010100001000000101000000", "001010000100000010100000", "000101000010000001010000", "000010100001000000101000",
    "000001010000100000010100", "100000100000010000001010", "000000011010100000000100", "100000000101010000000010",
    "000000001000000000000000", "000000000100000000000000", "000000000010000000000000", "000000000001000000000000",
    "000000000000100000000000", "000000000000010000000000", "000000000000001000000000", "000000000000000100000000"};

static uint16_t matrixStep(uint16_t c, uint8_t b) {
    const uint32_t x = b | (uint32_t)c << 8;
    uint16_t out = 0;
    for (int row = 0; row < 16; row++) {
        int bit = 0;
        for (int col = 0; col < 24; col++) bit ^= (kCheckMatrix[row][col] == '1') & (x >> col);
        out |= (uint16_t)((bit & 1) << row);
    }
    return out;
}

static double latOf(int k) { return 48.1 + 1e-4 * k; }

// frame number k; type 0x9F = M10 (Trimble), 0xAF = M10+ (Gtop); len > 0x64: with extra bytes
static std::vector<uint8_t> frame(int k, int type = 0x9F, int len = 0x64) {
    std::vector<uint8_t> f(len + 1, 0);
    f[0] = (uint8_t)len;
    f[1] = (uint8_t)type;
    if (type == 0x9F) {
        f[2] = 0x20;
        put16(&f[0x04], (int)lrint(3.5 * 200));
        put16(&f[0x06], (int)lrint(-4.25 * 200));
        put16(&f[0x08], (int)lrint(5.0 * 200));
        put32(&f[0x0A], 123456000 + 1000 * k);
        put32(&f[0x0E], (int32_t)lrint(latOf(k) * 1073741824.0 / 90));
        put32(&f[0x12], (int32_t)lrint(-11.5 * 1073741824.0 / 90));
        put32(&f[0x16], 12000000 + 5250 * k);
        f[0x1E] = 9;
        f[0x1F] = 18;
        put16(&f[0x20], 2395);
    } else if (type == 0xAF) {
        put32(&f[0x04], (int32_t)lrint(latOf(k) * 1e6));
        put32(&f[0x08], (int32_t)lrint(-11.5 * 1e6));
        put24(&f[0x0C], 1200000 + 525 * k);
        put16(&f[0x0F], 350);
        put16(&f[0x11], -425);
        put16(&f[0x13], 500);
    }
    for (int i = 0x32; i < 0x45; i++) f[i] = (uint8_t)(i * 7 + k);  // sensor values
    f[0x45] = 0x3E;  // battery: 830 / 1023 * 2.5 V * 2.709 = 5.49 V
    f[0x46] = 0x03;
    const uint8_t sn[5] = {0x02, 0x00, 0x91, 0x29, 0x29};  // "901 2 12345"
    memcpy(&f[0x5D], sn, 5);
    f[0x62] = (uint8_t)k;
    for (int i = 0x63; i < len - 1; i++) f[i] = (uint8_t)(0xA0 + i);  // extra bytes
    meteomodemSeal(f);
    return f;
}

// n frames, gap symbols of carrier between them
static Symbols transmit(int n, int type = 0x9F, int len = 0x64, int gap = 600, int badBit = -1) {
    Symbols s;
    idle(s, 300);
    for (int k = 0; k < n; k++) {
        auto f = frame(k, type, len);
        if (badBit >= 0) f[badBit / 8] ^= (uint8_t)(0x80 >> (badBit % 8));
        meteomodemFrame(s, f);
        idle(s, gap);
    }
    return s;
}

struct Result {
    std::vector<SondeFrame> got;
    long syncs = 0;
    bool valuesOk = true;
    int hits = 0;  // frames with the right values, each number once; -1 = a wrong one
};

static Result decode(const std::vector<float>& disc, int rate, int n, const char* type = "M10") {
    M10Decoder d(rate);
    for (size_t i = 0; i < disc.size(); i += 4096) d.feed(disc.data() + i, std::min<size_t>(4096, disc.size() - i));
    Result r;
    r.got = d.poll();
    r.syncs = d.syncs();
    std::vector<int> seen(n, 0);
    const bool plus = !strcmp(type, "M10+");
    for (auto& f : r.got) {
        const int k = f.frame;
        bool ok = k >= 0 && k < n && f.type == type && f.serial == "901 2 12345" && f.hasPos;
        ok = ok && std::fabs(f.lat - latOf(k)) < 2e-6 && std::fabs(f.lon + 11.5) < 2e-6 && std::fabs(f.alt - (12000 + 5.25 * k)) < 0.01;
        ok = ok && std::fabs(f.vE - 3.5) < 0.005 && std::fabs(f.vN + 4.25) < 0.005 && std::fabs(f.vU - 5) < 0.005;
        ok = ok && std::fabs(f.batteryV - 5.49f) < 0.01f && f.sats == (plus ? -1 : 9);
        if (ok && !seen[k]++) r.hits++;
        else r.valuesOk = false;
    }
    if (!r.valuesOk) r.hits = -1;
    return r;
}

int main() {
    // ---- checksum and coding against the tables of the reference
    {
        std::mt19937 rng(5);
        bool same = true;
        for (int i = 0; i < 200000 && same; i++) {
            const uint16_t c = (uint16_t)rng();
            const uint8_t b = (uint8_t)rng();
            same = meteomodemCheck(&b, 1, c) == matrixStep(c, b);
        }
        for (int bit = 0; bit < 24 && same; bit++) {  // every input bit alone
            const uint32_t x = 1u << bit;
            const uint8_t b = (uint8_t)x;
            same = meteomodemCheck(&b, 1, (uint16_t)(x >> 8)) == matrixStep((uint16_t)(x >> 8), b);
        }
        CHECK(same, "Prüfsumme: Schritt stimmt mit der Matrix aus der Referenz überein (200000 Zufallswerte, jedes Bit einzeln)");
        // documented start of an M10 frame: sync, then 64 9F 20 as symbols
        Symbols s;
        meteomodemFrame(s, {0x64, 0x9F, 0x20}, 0);
        std::string got, want = "11001100110011001010011001001100" "1101010011010011" "0100110101010101" "0011010011001100";
        for (uint8_t b : s) got += b ? '1' : '0';
        CHECK(got == want && got.substr(1, 32) == MeteomodemRx::kHeader, "Sync und Bitcodierung von 64 9F 20 wie in der Referenz notiert; Kopf des Decoders = dieselben Symbole ab dem zweiten");
    }

    const int rate = 48000;
    // ---- frame logic on a perfect discriminator signal
    {
        auto r = decode(ideal(transmit(8), 9615, rate), rate, 8);
        CHECK(r.hits == 8 && r.syncs == 8, "M10 (Trimble): %d von 8 Rahmen, Serie %s, %.2f V, %d Satelliten, Position/Geschwindigkeit %s", r.hits,
              r.got.empty() ? "-" : r.got[0].serial.c_str(), r.got.empty() ? 0 : r.got[0].batteryV, r.got.empty() ? 0 : r.got[0].sats, r.valuesOk ? "richtig" : "FALSCH");
        auto disc = ideal(transmit(8), 9615, rate);
        for (float& v : disc) v = -0.3f * v + 0.4f;
        r = decode(disc, rate, 8);
        CHECK(r.hits == 8, "umgekehrte Polarität mit Ablage: %d von 8", r.hits);
        r = decode(ideal(transmit(8, 0xAF), 9615, rate), rate, 8, "M10+");
        CHECK(r.hits == 8, "M10+ (Gtop): %d von 8", r.hits);
        r = decode(ideal(transmit(8, 0x9F, 0x76), 9615, rate), rate, 8);
        CHECK(r.hits == 8, "Rahmen mit Zusatzdaten (Länge 0x76): %d von 8", r.hits);
        r = decode(ideal(transmit(8, 0x49), 9615, rate), rate, 8);
        CHECK(r.got.empty() && r.syncs == 8, "Satellitenpegel-Rahmen (Typ 0x49): %zu gemeldet, %ld Rahmenanfänge", r.got.size(), r.syncs);
    }
    {
        // one wrong bit somewhere behind the type byte
        int reported = 0;
        long syncs = 0;
        for (int bit : {16, 37, 200, 407, 640, 791, 800, 807}) {
            auto r = decode(ideal(transmit(3, 0x9F, 0x64, 600, bit), 9615, rate), rate, 3);
            reported += (int)r.got.size();
            syncs += r.syncs;
        }
        CHECK(reported == 0 && syncs == 24, "ein falsches Bit (8 Stellen, je 3 Rahmen): %d Rahmen gemeldet, %ld von 24 Rahmenanfängen gezählt", reported, syncs);
    }

    // ---- through the receiver: 2-FSK +-5.8 kHz (modulation index 1.2), nearly rectangular
    Link link;
    link.symRate = 9615;
    link.dev = 5800;
    link.bt = 1.8;
    const int n = 40;
    const Symbols tx = transmit(n);
    {
        link.ferr = 3000;
        auto r = decode(receive(noisy(modulate(tx, link), 80), rate, 25000, 0.2), rate, n);
        CHECK(r.hits == n, "Empfänger 48 kS/s, 25 kHz, C/N0 80 dBHz, Ablage 3 kHz: %d von %d", r.hits, n);
        link.invert = true;
        r = decode(receive(noisy(modulate(tx, link), 80), rate, 25000), rate, n);
        CHECK(r.hits == n, "dasselbe mit umgekehrtem Hub: %d von %d", r.hits, n);
        link.invert = false;
        link.ferr = 0;
        for (double sr : {9590.0, 9640.0}) {
            Link l2 = link;
            l2.symRate = sr;
            r = decode(receive(noisy(modulate(tx, l2), 80), rate, 25000), rate, n);
            CHECK(r.hits == n, "Takt %.0f statt 9615: %d von %d", sr, r.hits, n);
        }
    }
    // ---- noise: frames decoded of 40 over sample rate and filter width
    printf("   Rahmen von %d mit richtigen Werten (C/N0 in dBHz; SNR in 25 kHz = C/N0 - 44 dB)\n", n);
    printf("   %-22s", "C/N0");
    const double levels[] = {60, 58, 56, 54, 52, 50};
    for (double c : levels) printf("%6.0f", c);
    printf("\n");
    int ref = 0, narrow = 0, worst = 0;
    const auto clean = modulate(tx, link);
    const struct { int rate; double bw; } paths[] = {{48000, 12500}, {48000, 15000}, {48000, 20000}, {48000, 25000}, {48000, 40000}, {96000, 25000}, {192000, 25000}};
    for (auto& p : paths) {
        printf("   %3d kS/s, %4.1f kHz     ", p.rate / 1000, p.bw / 1000);
        for (double c : levels) {
            auto r = decode(receive(noisy(clean, c), p.rate, p.bw), p.rate, n);
            printf("%6d", r.hits);
            worst = std::min(worst, r.hits);
            if (c == 58 && p.rate == 48000 && p.bw == 25000) ref = r.hits;
            if (c == 60 && p.rate == 48000 && p.bw == 15000) narrow = r.hits;
        }
        printf("\n");
    }
    CHECK(ref >= n - 2 && worst >= 0, "48 kS/s, 25 kHz, C/N0 58 dBHz (SNR 14 dB): %d von %d, nirgends falsche Werte", ref, n);
    printf("   (15 kHz wie für die RS41: bei C/N0 60 dBHz %d von %d, aber rund 4 dB schlechter als 20-25 kHz)\n", narrow, n);

    // ---- no signal: 10 minutes of discriminator noise
    {
        auto nz = noiseOnly(600, 25000, 7);
        M10Decoder d(rate);
        d.feed(nz.data(), nz.size());
        CHECK(d.frames() == 0 && d.syncs() <= 1, "10 min Rauschen: %ld Rahmen, %ld Rahmenanfänge", d.frames(), d.syncs());
    }
    printf(fails ? "M10 TEST FAILED (%d)\n" : "sonde_m10: all checks passed\n", fails);
    return fails ? 1 : 0;
}
