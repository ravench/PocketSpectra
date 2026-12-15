// SPDX-License-Identifier: GPL-2.0-or-later
// MPT1327 host test: own transmitter (mpt1327_tx.h) -> FFSK audio straight into Mpt1327Decoder,
// and FM-modulated as u8 I/Q at 240 kS/s -> AnalogRx NFM 12.5 kHz -> complex channel samples ->
// Mpt1327Decoder (as the app runs it).
//   - building blocks: check bits against the transmitter's long division, the completion sequence
//     of a system codeword found by trying all values against the algorithm of Appendix 3, message
//     types of every kind, 1 to 5 bit errors always detected,
//   - a control channel: lock, system identity code, counts per message type, system and data
//     codewords exact; offset, clock error, pre-emphasis; bit errors counted and dropped; a fade in
//     the middle; noise table,
//   - single messages with SYNT on a traffic or data channel, with and without DCSC,
//   - noise alone, 1200 Bd AFSK (APRS tones) and random input give no good codeword.
// Usage: mpt1327_test [--noise seconds] [--fuzz seconds]
#include "dv_signal.h"
#include "mpt1327.h"
#include "mpt1327_tx.h"
#include <chrono>
#include <thread>

static std::mt19937 rng(1327);
using St = Mpt1327Decoder::Stats;

static const char* kName[mpttx::KindCount] = {"GTC", "ALOHA", "ACK", "AHOY", "MARK", "MAINT", "CLEAR", "MOVE", "BCAST", "MISC-RSVD", "SAM", "HEAD", "DATA", "SPARE"};

static uint64_t word(const mpttx::Bits& cw) { return mpttx::value(cw, 0, 64); }

// the signal ends with a few bits of preamble, so the last codeword is through the filters
static mpttx::Bits tail(mpttx::Bits b) { mpttx::put(b, 0xAAAA, 16); return b; }

static St fromAudio(const std::vector<double>& a, bool* lockedEver = nullptr) {
    Mpt1327Decoder dec;
    std::vector<float> f(a.begin(), a.end());
    for (size_t i = 0; i < f.size(); i += 4096) {
        dec.feedAudio(f.data() + i, std::min<size_t>(4096, f.size() - i));
        if (lockedEver) *lockedEver |= dec.stats().locked;
    }
    return dec.stats();
}

// The samples stop on a locked control channel (a stalled stick): no bad codewords end the lock,
// so it must end by time; it is reported again as soon as samples of the channel come back
static void stall() {
    printf("-- Stillstand der Abtastwerte\n");
    mpttx::Sent s;
    auto a = mpttx::ffsk(tail(mpttx::controlChannel(0x1357, 200, s, rng)), 48000);
    std::vector<float> f(a.begin(), a.end());
    Mpt1327Decoder dec;
    const size_t half = f.size() / 2;
    for (size_t i = 0; i < half; i += 4096) dec.feedAudio(f.data() + i, std::min<size_t>(4096, half - i));
    const bool before = dec.stats().locked;
    std::this_thread::sleep_for(std::chrono::milliseconds(Mpt1327Decoder::kStallMs / 2));
    const bool shortPause = dec.stats().locked;
    std::this_thread::sleep_for(std::chrono::milliseconds(Mpt1327Decoder::kStallMs / 2 + 200));
    const bool stalled = dec.stats().locked;
    dec.feedAudio(f.data() + half, 4096);
    const bool back = dec.stats().locked;
    CHECK(before && shortPause && !stalled && back, "eingerastet %d, nach %d ms ohne Abtastwerte %d, nach %d ms %d, mit neuen Abtastwerten %d",
          before, Mpt1327Decoder::kStallMs / 2, shortPause, Mpt1327Decoder::kStallMs + 200, stalled, back);
}

// FFSK at 1.5 kHz deviation -> u8 I/Q -> AnalogRx NFM 12.5 kHz -> complex channel samples
static St fromIq(const mpttx::Bits& bits, double ferr, float noise, double clockPpm = 0, bool pre = false, bool* lockedEver = nullptr) {
    auto dev = mpttx::ffsk(bits, kFs, clockPpm, pre);
    for (auto& v : dev) v *= 1500;
    auto cu8 = fmIq(dev, ferr, noise, rng);
    AudioOut ao;
    AnalogRx rx(ao);
    Mpt1327Decoder dec;
    rx.setInputRate(AnalogRx::kNarrowRate);
    rx.setOffset(kOff);
    rx.setDemod(Demod::NFM, 12500);
    rx.setSquelch(-200.f);
    rx.setIqSink([&](const std::complex<float>* p, size_t n) { dec.feed(p, n); });
    for (size_t i = 0; i < cu8.size(); i += 16384) {
        rx.onSamples(cu8.data() + i, std::min<size_t>(16384, cu8.size() - i));
        if (lockedEver) *lockedEver |= dec.stats().locked;
    }
    return dec.stats();
}

static bool sameCounts(const St& st, const mpttx::Sent& s, std::string& why) {
    char b[256];
    for (int k = 0; k < mpttx::KindCount; k++)
        if (st.msg[k] != s.msg[k]) { snprintf(b, sizeof b, "%s %lld statt %lld", kName[k], st.msg[k], s.msg[k]); why = b; return false; }
    if (st.good != s.good || st.bad != s.bad || st.systemCodewords != s.system || st.dataCodewords != s.data) {
        snprintf(b, sizeof b, "gut %lld/%lld, schlecht %lld/%lld, System %lld/%lld, Daten %lld/%lld", st.good, s.good, st.bad, s.bad,
                 st.systemCodewords, s.system, st.dataCodewords, s.data);
        why = b;
        return false;
    }
    why = "";
    return true;
}

static void constants() {
    printf("-- Bausteine\n");
    int wrong = 0;
    for (int i = 0; i < 2000; i++) {
        mpttx::Bits info;
        mpttx::put(info, rng(), 16);
        mpttx::put(info, rng(), 32);
        if (Mpt1327Decoder::checkBits(mpttx::value(info, 0, 48)) != mpttx::value(mpttx::checkBits(info), 0, 16)) wrong++;
    }
    CHECK(wrong == 0, "Prüfbits wie die Polynomdivision des Senders (2000 Codewörter, %d falsch)", wrong);
    CHECK((uint16_t)~Mpt1327Decoder::kSync == Mpt1327Decoder::kSynt && Mpt1327Decoder::kSync == mpttx::kSync, "SYNC C4D7, SYNT ist sein Komplement");

    // A codeword whose check bits come from outside this code: the CRC catalogue of Greg Cook
    // (reveng, "CRC-15/MPT1327": poly 0x6815, init 0, not reflected, xorout 0x0001, check 0x2566 for
    // the ASCII string "123456789"). The 72 message bits and the 15 CRC bits form a word of the
    // cyclic code; as X^63 = 1 modulo the generator (a (63,48) cyclic code), folding it to 63 bits
    // (bit i XOR bit i+63) keeps it a code word, the catalogue's xorout is the inverted bit 63, and an
    // even parity bit (3.2.3) completes it: 0x34353637385B2EAA, folded by hand from the catalogue
    // entry, not with this code.
    {
        const uint64_t ext = 0x34353637385B2EAAULL;
        int flips = 0;
        for (int i = 0; i < 64; i++) flips += Mpt1327Decoder::codewordOk(ext ^ (1ULL << i));
        CHECK(Mpt1327Decoder::codewordOk(ext) && flips == 0, "Codewort aus dem CRC-Katalog (CRC-15/MPT1327, Prüfwert 0x2566) angenommen, mit jedem einzelnen falschen Bit abgelehnt (%d angenommen)", flips);
        // MPT 1327 Appendix 4, step 4: bit 6, 31 or 32 changed together with the printed sequence in
        // bits 33-48 leaves the check bits as they are (here as a change of any codeword)
        auto bit = [](int k) { return 1ULL << (64 - k); };
        auto field = [&](unsigned p) { uint64_t m = 0; for (int i = 0; i < 16; i++) if ((p >> (15 - i)) & 1) m |= bit(33 + i); return m; };
        const bool a4 = Mpt1327Decoder::codewordOk(ext ^ bit(6) ^ field(0x402E)) && Mpt1327Decoder::codewordOk(ext ^ bit(31) ^ field(0x707E)) &&
                        Mpt1327Decoder::codewordOk(ext ^ bit(32) ^ field(0x383F)) && !Mpt1327Decoder::codewordOk(ext ^ bit(6));
        CHECK(a4, "Folgen aus Anhang 4 des Standards (0100000000101110, 0111000001111110, 0011100000111111) erhalten die Prüfbits");
    }

    int sysOk = 0, appOk = 0, decOk = 0;
    const int sysList[] = {1, 0x1234, 0x2AAA, 0x5555, 0x7FFE, (int)(rng() & 0x7FFF), (int)(rng() & 0x7FFF), (int)(rng() & 0x7FFF)};
    for (int sys : sysList) {
        const mpttx::Bits c = mpttx::systemCodeword(sys, mpttx::kSync);
        if (c.size() != 64) continue;
        sysOk++;
        if (mpttx::value(c, 16, 16) == mpttx::completionAppendix3(sys)) appOk++;
        const uint64_t w = word(c);
        if (Mpt1327Decoder::codewordOk(w) && Mpt1327Decoder::systemIdentity(w, Mpt1327Decoder::kSync) == sys &&
            Mpt1327Decoder::systemIdentity(w, Mpt1327Decoder::kSynt) == -1) decOk++;
        const uint64_t d = word(mpttx::systemCodeword(sys, mpttx::kSynt));
        if (Mpt1327Decoder::systemIdentity(d, Mpt1327Decoder::kSynt) != sys) decOk--;
    }
    CHECK(sysOk == 8, "CCSC: Ergänzungsfolge für jeden Systemcode gefunden (%d/8)", sysOk);
    CHECK(appOk == 8, "CCSC: Ergänzungsfolge gleich dem Verfahren aus Anhang 3 (%d/8)", appOk);
    CHECK(decOk == 8, "CCSC und DCSC: Systemcode gelesen, nur mit der passenden Synchronisation (%d/8)", decOk);

    int typeWrong = 0;
    for (int k = 0; k < mpttx::KindCount; k++)
        for (int i = 0; i < 50; i++) {
            const uint64_t w = word(mpttx::address((mpttx::Kind)k, rng));
            if (!Mpt1327Decoder::codewordOk(w) || !Mpt1327Decoder::isAddress(w) || Mpt1327Decoder::messageType(w) != k) typeWrong++;
        }
    CHECK(typeWrong == 0, "Nachrichtenart aller %d Arten (je 50 Adresscodewörter, %d falsch)", (int)mpttx::KindCount, typeWrong);

    for (int e = 1; e <= 5; e++) {
        int missed = 0;
        for (int i = 0; i < 20000; i++) {
            mpttx::Bits cw = mpttx::address((mpttx::Kind)(rng() % mpttx::KindCount), rng);
            mpttx::flip(cw, e, rng);
            if (Mpt1327Decoder::codewordOk(word(cw))) missed++;
        }
        CHECK(missed == 0, "%d Bitfehler immer erkannt (20000 Codewörter, %d übersehen)", e, missed);
    }
}

static void controlChannel() {
    printf("-- Steuerkanal\n");
    const int sys = 0x2B5C;
    {
        mpttx::Sent s;
        auto bits = tail(mpttx::controlChannel(sys, 300, s, rng));
        bool locked = false;
        St st = fromAudio(mpttx::ffsk(bits, 48000), &locked);
        std::string why;
        CHECK(locked && st.channel == Mpt1327Decoder::ChannelControl && st.sys == sys && sameCounts(st, s, why),
              "FFSK-Ton direkt: Steuerkanal %s, Systemcode %d, %lld gute Codewörter %s", locked ? "gefunden" : "NICHT gefunden", st.sys, st.good, why.c_str());
    }
    struct Case { const char* name; double ferr; float noise; double ppm; bool pre; };
    const Case cases[] = {
        {"I/Q über AnalogRx", 0, 0.02f, 0, false},
        {"Ablage +1,5 kHz", 1500, 0.02f, 0, false},
        {"Ablage -2 kHz", -2000, 0.02f, 0, false},
        {"Bittakt +200 ppm", 0, 0.02f, 200, false},
        {"Bittakt -200 ppm", 0, 0.02f, -200, false},
        {"Vorverzerrung 750 us", 0, 0.02f, 0, true},
        {"Vorverzerrung, Ablage, Takt", 800, 0.02f, -100, true},
    };
    for (const auto& c : cases) {
        mpttx::Sent s;
        auto bits = tail(mpttx::controlChannel(sys, 300, s, rng));
        bool locked = false;
        St st = fromIq(bits, c.ferr, c.noise, c.ppm, c.pre, &locked);
        std::string why;
        CHECK(locked && st.sys == sys && sameCounts(st, s, why), "%s: %lld gut, %lld schlecht, Systemcode %d %s", c.name, st.good, st.bad, st.sys, why.c_str());
    }
    // bit errors: counted, dropped, the lock holds
    for (int e : {1, 2, 3, 5}) {
        mpttx::Sent s;
        auto bits = tail(mpttx::controlChannel(sys, 300, s, rng, 7, 5, e));
        bool locked = false;
        St st = fromIq(bits, 0, 0.02f, 0, false, &locked);
        std::string why;
        CHECK(locked && st.sys == sys && sameCounts(st, s, why), "%d Bitfehler in jedem 5. Codewort: %lld schlecht gezählt (gesendet %lld), %lld gut %s",
              e, st.bad, s.bad, st.good, why.c_str());
    }
    // a fade in the middle: the lock is lost and found again on the next CCSC
    {
        mpttx::Sent s1, s2;
        auto bits = mpttx::controlChannel(sys, 150, s1, rng);
        for (int i = 0; i < 600; i++) bits.push_back(2);
        auto more = mpttx::controlChannel(sys, 150, s2, rng);
        bits.insert(bits.end(), more.begin() + 48 + 64, more.end());  // no new start-up sequence
        bits = tail(bits);
        St st = fromIq(bits, 0, 0.02f);
        const long long sent = s1.good + s2.good - 1;
        CHECK(st.locked && st.sys == sys && st.good >= sent - 4 && st.good <= sent && st.bad <= Mpt1327Decoder::kMaxBadRun,
              "Schwund von 0,5 s: wieder gefunden, %lld von %lld guten Codewörtern, %lld schlecht", st.good, sent, st.bad);
    }
}

static void traffic() {
    printf("-- Verkehrs- und Datenkanal (SYNT)\n");
    {
        mpttx::Sent s;
        auto bits = tail(mpttx::trafficBursts(-1, 40, s, rng));
        St st = fromIq(bits, 500, 0.02f);
        std::string why;
        CHECK(!st.locked && st.channel == Mpt1327Decoder::ChannelTraffic && st.sys == -1 && sameCounts(st, s, why),
              "einzelne Nachrichten mit SYNT: Verkehrskanal, %lld Adresscodewörter, kein Systemcode %s", st.good, why.c_str());
    }
    {
        const int sys = 0x0F0F;
        mpttx::Sent s;
        auto bits = tail(mpttx::trafficBursts(sys, 40, s, rng));
        St st = fromIq(bits, -500, 0.02f);
        std::string why;
        CHECK(!st.locked && st.channel == Mpt1327Decoder::ChannelTraffic && st.sys == sys && sameCounts(st, s, why),
              "mit DCSC: Systemcode %d aus dem DCSC, %lld gute Codewörter %s", st.sys, st.good, why.c_str());
    }
}

static void noiseTable() {
    printf("-- Rauschen (Steuerkanal, 300 Zeitschlitze, Anteil guter Codewörter)\n");
    const int sys = 0x3141;
    bool wrong = false;
    for (float noise : {0.2f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f}) {
        mpttx::Sent s;
        auto bits = tail(mpttx::controlChannel(sys, 300, s, rng));
        St st = fromIq(bits, 300, noise);
        long long msgs = 0, sentMsgs = 0;
        for (int k = 0; k < mpttx::KindCount; k++) { msgs += st.msg[k]; sentMsgs += s.msg[k]; }
        printf("   Rauschen %.1f: %5.1f %% gut, %lld schlecht, Systemcode %s, %lld/%lld Nachrichten\n", noise, 100.0 * st.good / s.good, st.bad,
               st.sys == sys ? "richtig" : st.sys < 0 ? "keiner" : "FALSCH", msgs, sentMsgs);
        if ((st.sys >= 0 && st.sys != sys) || st.good > s.good) wrong = true;
        if (noise <= 0.2f) CHECK(st.good >= s.good * 98 / 100 && st.sys == sys, "Rauschen %.1f: mindestens 98 %% der Codewörter", noise);
    }
    CHECK(!wrong, "kein falscher Systemcode, nie mehr gute Codewörter als gesendet");
}

static void notOurs(double noiseSeconds) {
    printf("-- Fremde Signale\n");
    {
        std::vector<double> dev((size_t)(noiseSeconds * kFs), 0.0);
        auto cu8 = fmIq(dev, 0, 0.0f, rng);
        // no carrier at all: pure receiver noise
        std::normal_distribution<float> nd(0, 0.3f);
        for (auto& v : cu8) v = (uint8_t)std::clamp((int)lrint(127.4 + 100 * nd(rng)), 0, 255);
        AudioOut ao;
        AnalogRx rx(ao);
        Mpt1327Decoder dec;
        rx.setInputRate(AnalogRx::kNarrowRate);
        rx.setOffset(kOff);
        rx.setDemod(Demod::NFM, 12500);
        rx.setSquelch(-200.f);
        rx.setIqSink([&](const std::complex<float>* p, size_t n) { dec.feed(p, n); });
        bool locked = false;
        for (size_t i = 0; i < cu8.size(); i += 16384) {
            rx.onSamples(cu8.data() + i, std::min<size_t>(16384, cu8.size() - i));
            locked |= dec.stats().locked;
        }
        St st = dec.stats();
        CHECK(st.good == 0 && st.sys == -1 && !locked, "Rauschen allein (%.0f s): %lld Synchronisationen, %lld gute Codewörter", noiseSeconds, st.syncs, st.good);
    }
    {
        // 1200 Bd AFSK with the APRS tones 1200/2200 Hz, random bits, with flags as preambles
        mpttx::Bits bits;
        for (int i = 0; i < 1200 * 20; i++) bits.push_back((uint8_t)(rng() & 1));
        std::vector<double> a;
        double ph = 0;
        for (size_t i = 0; i < bits.size() * 40; i++) {
            ph += 2 * M_PI * (bits[i / 40] ? 1200.0 : 2200.0) / 48000;
            a.push_back(std::sin(ph));
        }
        St st = fromAudio(a);
        CHECK(st.good == 0 && st.sys == -1, "AFSK 1200 Bd (APRS-Töne, 20 s): %lld gute Codewörter", st.good);
    }
}

static long long fuzz(double seconds) {
    long long blocks = 0;
    const auto t0 = std::chrono::steady_clock::now();
    Mpt1327Decoder dec;
    std::vector<float> a(4096);
    std::vector<std::complex<float>> c(4096);
    std::normal_distribution<float> nd(0, 1);
    while (std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count() < seconds) {
        for (auto& v : a) v = (rng() % 50 == 0) ? (rng() & 1 ? INFINITY : NAN) : nd(rng) * 3;
        dec.feedAudio(a.data(), a.size());
        for (auto& v : c) v = {nd(rng), nd(rng)};
        if (rng() % 7 == 0) c[rng() % c.size()] = {NAN, 0};
        dec.feed(c.data(), c.size());
        if (rng() % 50 == 0) dec.reset();
        blocks += 2;
    }
    // codewords with random bit errors through the building blocks
    for (int i = 0; i < 200000; i++) {
        const uint64_t w = ((uint64_t)rng() << 32) | rng();
        Mpt1327Decoder::codewordOk(w);
        Mpt1327Decoder::messageType(w);
        Mpt1327Decoder::systemIdentity(w, Mpt1327Decoder::kSync);
    }
    return blocks;
}

int main(int argc, char** argv) {
    double noiseSeconds = 30, fuzzSeconds = 3;
    for (int i = 1; i + 1 < argc; i++) {
        std::string o = argv[i];
        if (o == "--noise") noiseSeconds = atof(argv[++i]);
        else if (o == "--fuzz") fuzzSeconds = atof(argv[++i]);
    }
    constants();
    controlChannel();
    traffic();
    stall();
    noiseTable();
    notOurs(noiseSeconds);
    long long n = fuzz(fuzzSeconds);
    printf("   OK   Zufallseingaben mit NaN und Unendlich: %lld Blöcke in %.0f s ohne Absturz\n", n, fuzzSeconds);
    printf(fails ? "MPT1327 TEST FAILED (%d)\n" : "mpt1327: all checks passed\n", fails);
    return fails ? 1 : 0;
}
