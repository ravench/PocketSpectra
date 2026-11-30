// DFM host test: own Graw DFM transmitter (configuration and GPS packets, Hamming (8,4),
// interleaving, Manchester, 2-FSK 2500 symbols/s) -> channel filter and FM discriminator like
// the app's NFM path -> DfmDecoder. Checks the code, type and serial of DFM-09, DFM-17 and
// DFM-06 (serial only after the frames that carry it), position and velocity, frequency offset,
// both polarities, lost and damaged frames, the decode rate over noise, filter width and sample
// rate, and that noise alone gives no frames.
#include "dfm.h"
#include "sonde_tx.h"

// ---------------------------------------------------------------- transmitter
struct Sonde {
    int channels = 11;         // configuration channels 0..channels-1, the last one = serial
    int kind = 9;              // 9 = DFM-09 (xC + halves), 6 = DFM-06 (six digits)
    uint32_t serial = 514835;  // example of the reference notes: AC00070 + ACDB131
    int mode = 2;              // 2 = classic packets, 3 = packed (newer firmware)
};

static void nibbles(uint8_t* n, int count, uint64_t v) { for (int i = 0; i < count; i++) n[i] = (v >> (4 * (count - 1 - i))) & 15; }

// one block: code words interleaved bit by bit
static void block(std::vector<uint8_t>& bits, const uint8_t* nib, int words) {
    for (int j = 0; j < 8; j++)
        for (int i = 0; i < words; i++) bits.push_back((DfmDecoder::codeword(nib[i]) >> (7 - j)) & 1);
}

static double latOf(int sec) { return 48.1 + 1e-4 * sec; }
static double altOf(int sec) { return 12000 + 5.25 * sec; }

// data packet number id of the given second
static void packet(uint8_t* nib, const Sonde& s, int id, int sec) {
    uint32_t a = 0;
    uint16_t b = 0;
    const int32_t lat = (int32_t)lrint(latOf(sec) * 1e7), lon = (int32_t)lrint(-11.5 * 1e7), alt = (int32_t)lrint(altOf(sec) * 100);
    const uint16_t speed = 1234, course = 21000, climb = (uint16_t)(int16_t)-345;  // 12.34 m/s, 210 deg, -3.45 m/s
    if (id == 0) { a = (uint32_t)(s.mode << 8 | (sec & 255)); if (s.mode >= 3) b = speed; }
    if (id == 8) { a = 2026u << 20 | 11u << 16 | 30u << 11 | 12u << 6 | 34u; b = 11 << 8; }
    if (s.mode < 3) {
        if (id == 1) { a = 0x00F0F0F1; b = (uint16_t)(1000 * (sec % 60)); }
        if (id == 2) { a = (uint32_t)lat; b = speed; }
        if (id == 3) { a = (uint32_t)lon; b = course; }
        if (id == 4) { a = (uint32_t)alt; b = climb; }
        if (id == 5) a = 4700u << 16;
    } else {
        if (id == 1) { a = (uint32_t)lat; b = course; }
        if (id == 2) { a = (uint32_t)lon; b = climb; }
        if (id == 3) a = (uint32_t)alt;
    }
    nibbles(nib, 12, (uint64_t)a << 16 | b);
    nib[12] = (uint8_t)id;
}

// configuration channel of frame number f
static void config(uint8_t* nib, const Sonde& s, int f) {
    const int ch = f % s.channels, round = f / s.channels;
    uint32_t v = 0x0A1230 + 0x1110 * ch;  // some measurement
    if (ch == 3) v = 0x2C3500;            // reference resistors
    if (ch == 4) v = 0x035B60;            // 220000 / 2^0
    if (ch == 5) v = 5300 << 4;           // battery 5.3 V
    if (ch == 6) v = 0x035B60;
    if (s.kind == 6) {
        if (ch == 5) v = 0xA00000;        // "5A00000": end of the measurements
        if (ch == 6) v = s.serial;        // serial as hex digits
    } else {
        if (ch == s.channels - 2) v = 0;  // empty channel before the serial
        if (ch == s.channels - 1) v = 0xC00000 | ((round & 1 ? s.serial : s.serial >> 16) & 0xFFFF) << 4 | (round & 1);
    }
    nibbles(nib, 7, (uint64_t)ch << 24 | v);
}

// bits of frame f: header, configuration, the two data packets 2f and 2f+1 (nine per second)
static std::vector<uint8_t> frameBits(const Sonde& s, int f) {
    std::vector<uint8_t> bits;
    for (int i = 15; i >= 0; i--) bits.push_back((0x45CF >> i) & 1);
    uint8_t nib[13];
    config(nib, s, f);
    block(bits, nib, 7);
    for (int k = 2 * f; k < 2 * f + 2; k++) {
        packet(nib, s, k % 9, k / 9);
        block(bits, nib, 13);
    }
    return bits;
}

static void manchester(Symbols& sym, const std::vector<uint8_t>& bits) {
    for (uint8_t b : bits) { sym.push_back(!b); sym.push_back(b); }  // 1 -> 01, 0 -> 10
}

// what a test may change: (frame number, its 280 bits)
typedef void (*Damage)(int f, std::vector<uint8_t>& bits, bool& drop);

static Symbols transmit(const Sonde& s, int frames, Damage damage = nullptr) {
    Symbols sym;
    idle(sym, 100);
    for (int f = 0; f < frames; f++) {
        auto bits = frameBits(s, f);
        bool drop = false;
        if (damage) damage(f, bits, drop);
        if (drop) idle(sym, 2 * DfmDecoder::kFrameBits);
        else manchester(sym, bits);
    }
    idle(sym, 100);
    return sym;
}

// ---------------------------------------------------------------- checks
struct Result {
    std::vector<SondeFrame> got;
    long syncs = 0;
    int firstSerial = -1;  // index of the first frame with a serial
    bool valuesOk = true;  // every reported frame has the right values
    std::vector<int> secs;
};

static Result decode(const std::vector<float>& disc, int rate, const char* type, const char* serial) {
    DfmDecoder d(rate);
    for (size_t i = 0; i < disc.size(); i += 4096) d.feed(disc.data() + i, std::min<size_t>(4096, disc.size() - i));
    Result r;
    r.got = d.poll();
    r.syncs = d.syncs();
    for (size_t i = 0; i < r.got.size(); i++) {
        const SondeFrame& f = r.got[i];
        const int sec = f.frame;
        r.secs.push_back(sec);
        bool ok = f.hasPos && std::fabs(f.lat - latOf(sec)) < 1e-6 && std::fabs(f.lon + 11.5) < 1e-6 && std::fabs(f.alt - altOf(sec)) < 0.01;
        ok &= std::fabs(f.vU + 3.45) < 0.005 && std::fabs(f.vE - 12.34 * std::sin(210 * M_PI / 180)) < 0.005 && std::fabs(f.vN - 12.34 * std::cos(210 * M_PI / 180)) < 0.005;
        ok &= f.sats == 11;
        if (f.serial.empty()) ok &= f.type == "DFM";
        else {
            ok &= f.type == type && f.serial == serial;
            if (r.firstSerial < 0) r.firstSerial = (int)i;
        }
        r.valuesOk &= ok;
    }
    return r;
}

static std::string list(const std::vector<int>& v) {
    std::string s;
    for (int x : v) s += (s.empty() ? "" : ",") + std::to_string(x);
    return s;
}

static int hits(const Result& r, int seconds) {
    int n = 0;
    for (int s = 0; s < seconds; s++) n += std::count(r.secs.begin(), r.secs.end(), s) == 1;
    return r.valuesOk && (int)r.secs.size() == n ? n : -1;  // -1: a wrong or doubled frame
}

int main() {
    // ---- the code itself
    {
        int minDist = 8;
        bool systematic = true;
        for (int a = 0; a < 16; a++) {
            systematic &= DfmDecoder::codeword(a) >> 4 == a;
            for (int b = a + 1; b < 16; b++) minDist = std::min(minDist, __builtin_popcount(DfmDecoder::codeword(a) ^ DfmDecoder::codeword(b)));
        }
        // parity rows of the generator matrix in the reference: p0 = d1^d2^d3 ... -> code word of 0001 is 0001 1110
        CHECK(minDist == 4 && systematic && DfmDecoder::codeword(1) == 0x1E && DfmDecoder::codeword(8) == 0x87,
              "Hamming (8,4): Abstand %d, Datenbits zuerst, 1 -> %02X, 8 -> %02X", minDist, DfmDecoder::codeword(1), DfmDecoder::codeword(8));
        Symbols h;
        manchester(h, {0, 1, 0, 0, 0, 1, 0, 1, 1, 1, 0, 0, 1, 1, 1, 1});
        std::string hs;
        for (uint8_t b : h) hs += b ? '1' : '0';
        CHECK(hs == DfmDecoder::kHeader, "Kopf 0x45CF in Manchester = %s", hs.c_str());
    }

    const int rate = 48000;
    const Sonde dfm09;
    // ---- frame logic on a perfect discriminator signal
    {
        // 45 frames = 10 s. The serial halves come in frames 10 and 21: known from second 4 on.
        auto r = decode(ideal(transmit(dfm09, 45), 2500, rate), rate, "DFM09", "514835");
        CHECK(hits(r, 10) == 10 && r.firstSerial == 4 && r.syncs == 45 && r.got.back().batteryV > 5.29f && r.got.back().batteryV < 5.31f,
              "DFM-09: %d von 10 Sekunden, Position/Geschwindigkeit %s, Serie %s ab Sekunde %d (erwartet 4), %.2f V, %ld von 45 Rahmenanfängen",
              hits(r, 10), r.valuesOk ? "richtig" : "FALSCH", r.got.empty() ? "-" : r.got.back().serial.c_str(), r.firstSerial, r.got.empty() ? 0 : r.got.back().batteryV, r.syncs);
    }
    {
        auto disc = ideal(transmit(dfm09, 45), 2500, rate);
        for (float& v : disc) v = -0.3f * v + 0.4f;  // other polarity, level and a frequency offset
        auto r = decode(disc, rate, "DFM09", "514835");
        CHECK(hits(r, 10) == 10 && r.firstSerial == 4, "umgekehrte Polarität mit Ablage: %d von 10, Serie ab Sekunde %d", hits(r, 10), r.firstSerial);
    }
    {
        // DFM-17: serial channel B, 12 channels (halves in frames 11 and 23 -> second 5), packed packets
        Sonde s;
        s.channels = 12;
        s.serial = 23012345;
        s.mode = 3;
        auto r = decode(ideal(transmit(s, 45), 2500, rate), rate, "DFM17", "23012345");
        CHECK(hits(r, 10) == 10 && r.firstSerial == 5, "DFM-17 (Kanal B, gepackte Pakete): %d von 10, Serie %s ab Sekunde %d (erwartet 5)", hits(r, 10),
              r.got.empty() ? "-" : r.got.back().serial.c_str(), r.firstSerial);
        // early DFM-17: channel A like the DFM-09, told apart by the serial and the polarity
        s.channels = 11;
        auto disc = ideal(transmit(s, 45), 2500, rate);
        auto r1 = decode(disc, rate, "DFM09", "23012345");
        for (float& v : disc) v = -v;
        auto r2 = decode(disc, rate, "DFM17", "23012345");
        CHECK(hits(r1, 10) == 10 && hits(r2, 10) == 10 && r1.firstSerial == 4 && r2.firstSerial == 4,
              "Kanal A mit Serie 23...: %s, mit umgekehrter Polarität %s", r1.got.back().type.c_str(), r2.got.back().type.c_str());
    }
    {
        // DFM-06: 7 channels, serial 324695 as digits in channel 6 (reference notes: 6324695), twice
        Sonde s;
        s.channels = 7;
        s.kind = 6;
        s.serial = 0x324695;
        auto r = decode(ideal(transmit(s, 45), 2500, rate), rate, "DFM06", "324695");
        // frames 6 and 13 carry it; second 2 ends in frame 13
        CHECK(hits(r, 10) == 10 && r.firstSerial == 2, "DFM-06: %d von 10, Serie %s ab Sekunde %d (erwartet 2)", hits(r, 10), r.got.empty() ? "-" : r.got.back().serial.c_str(), r.firstSerial);
    }
    {
        // lost frames: 5 carries packets 1 and 2 of second 1; 21 the lower half of the serial
        // (and packets 6, 7 that are not needed); the next lower half comes in frame 43
        auto r = decode(ideal(transmit(dfm09, 54, [](int f, std::vector<uint8_t>&, bool& drop) { drop = f == 5 || f == 21; }), 2500, rate), rate, "DFM09", "514835");
        CHECK(hits(r, 12) == 11 && list(r.secs) == "0,2,3,4,5,6,7,8,9,10,11" && r.firstSerial == 8,
              "zwei Rahmen verloren: Sekunden %s (ohne 1), Werte %s, Serie erst ab Sekunde %d (erwartet 9 = Eintrag 8)", list(r.secs).c_str(), r.valuesOk ? "richtig" : "FALSCH",
              r.firstSerial + 1);
    }
    {
        // one wrong bit in four code words of both packets of frame 4 (packets 8 and 0): corrected.
        // two wrong bits in one code word of the latitude packet (frame 10, second 2): no frame for that second
        auto r = decode(ideal(transmit(dfm09, 45, [](int f, std::vector<uint8_t>& bits, bool&) {
            if (f == 4) for (int i = 0; i < 4; i++) { bits[72 + 13 * (i % 8) + i] ^= 1; bits[176 + 13 * ((i + 3) % 8) + i] ^= 1; }
            if (f == 10) { bits[72 + 13 * 0 + 2] ^= 1; bits[72 + 13 * 5 + 2] ^= 1; }
        }), 2500, rate), rate, "DFM09", "514835");
        CHECK(hits(r, 10) == 9 && list(r.secs) == "0,1,3,4,5,6,7,8,9", "Bitfehler: 1 je Codewort korrigiert, 2 in einem Codewort verworfen: Sekunden %s (ohne 2), Werte %s",
              list(r.secs).c_str(), r.valuesOk ? "richtig" : "FALSCH");
    }

    // ---- through the receiver: 2-FSK +-3 kHz, channel filter 15 kHz (the NFM setting of the RS41), 48 kS/s
    Link link;
    link.symRate = 2500;
    link.dev = 3000;
    link.bt = 0.5;
    const Symbols tx = transmit(dfm09, 90);  // 20 s
    {
        link.ferr = 2500;
        auto r = decode(receive(noisy(modulate(tx, link), 70), rate, 15000, 0.2), rate, "DFM09", "514835");
        CHECK(hits(r, 20) == 20 && r.firstSerial == 4, "Empfänger 48 kS/s, 15 kHz, C/N0 70 dBHz, Ablage 2,5 kHz: %d von 20, Serie ab Sekunde %d", hits(r, 20), r.firstSerial);
        link.invert = true;
        r = decode(receive(noisy(modulate(tx, link), 70), rate, 15000), rate, "DFM09", "514835");
        CHECK(hits(r, 20) == 20, "dasselbe mit umgekehrtem Hub: %d von 20", hits(r, 20));
        link.invert = false;
        link.ferr = 0;
    }
    {
        // clock of the sonde 0.2 % fast
        Link l2 = link;
        l2.symRate = 2505;
        auto r = decode(receive(noisy(modulate(tx, l2), 70), rate, 15000), rate, "DFM09", "514835");
        CHECK(hits(r, 20) == 20, "Takt 2505 statt 2500: %d von 20", hits(r, 20));
    }
    // ---- noise: seconds decoded of 20 (wrong values would show as -1)
    printf("   Sekunden von 20 mit richtiger Position (C/N0 in dBHz; SNR in 15 kHz = C/N0 - 41,8 dB)\n");
    printf("   %-22s", "C/N0");
    const double levels[] = {50, 48, 46, 45, 44, 43};
    for (double c : levels) printf("%6.0f", c);
    printf("\n");
    int at50 = 0, worst = 0;
    const auto clean = modulate(tx, link);
    const struct { int rate; double bw; } paths[] = {{48000, 8000}, {48000, 12000}, {48000, 15000}, {48000, 25000}, {96000, 15000}};
    for (auto& p : paths) {
        printf("   %3d kS/s, %4.0f kHz     ", p.rate / 1000, p.bw / 1000);
        for (double c : levels) {
            auto r = decode(receive(noisy(clean, c), p.rate, p.bw), p.rate, "DFM09", "514835");
            const int n = hits(r, 20);
            printf("%6d", n);
            worst = std::min(worst, n);
            if (c == 50 && p.rate == 48000 && p.bw == 15000) at50 = n;
        }
        printf("\n");
    }
    CHECK(at50 >= 18 && worst >= 0, "48 kS/s, 15 kHz, C/N0 50 dBHz (SNR 8 dB): %d von 20, nirgends falsche Werte", at50);

    // ---- no signal: 10 minutes of discriminator noise
    {
        auto nz = noiseOnly(600, 15000, 7);
        DfmDecoder d(rate);
        d.feed(nz.data(), nz.size());
        CHECK(d.frames() == 0 && d.syncs() == 0, "10 min Rauschen: %ld Rahmen, %ld Rahmenanfänge", d.frames(), d.syncs());
    }
    printf(fails ? "DFM TEST FAILED (%d)\n" : "sonde_dfm: all checks passed\n", fails);
    return fails ? 1 : 0;
}
