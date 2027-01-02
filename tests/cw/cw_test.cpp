// SPDX-License-Identifier: GPL-2.0-or-later
// CW decoder host test: an own keyer on a carrier through the real receive path (AnalogRx in CW
// mode) must come out as the text that was keyed: speeds, punctuation and prosigns, a speed
// change, a tone beside the pitch, stretched spacing, noise, a neighbour, and noise alone.
#include "cw_path.h"
#include <cstdio>
static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)

static const char* kPangram = "THE QUICK BROWN FOX JUMPS OVER THE LAZY DOG";
static const char* kQso = "CQ CQ DE HB9XYZ HB9XYZ K DL1ABC DE HB9XYZ <BT> GM OM TNX FER CALL <BT> UR RST 579 579 <BT> "
                          "QTH BERN, NAME HANS <BT> PWR 5W ANT DIPOLE. HW? <AR> DL1ABC DE HB9XYZ <KN> 73 ES GL <SK>";
static const char* kBeacon = "VVV DE DK0WCY/B JO44VQ 10144 KHZ PSE QSL VIA BURO = 599/1";

static std::string receive(const std::string& text, const Keying& k, double snrDb, double offHz = 0, int bw = 500) {
    std::mt19937 rng(5);
    std::vector<float> env;
    key(env, text, k, rng);
    RadioPath p(bw);
    p.run(carrierOf(env, p.amp(snrDb), offHz));
    return trimmed(p.text);
}

int main() {
    printf("CW: Tabelle\n");
    {
        // every character of the decoder's table against the keyer's own table
        int n = 0, bad = 0;
        for (const char* s : {"A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M", "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W",
                              "X", "Y", "Z", "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", ",", "?", "'", "!", "/", ")", ":", ";", "-",
                              "_", "\"", "@", "<AR>", "<SK>", "<BT>", "<KN>", "<AS>", "<KA>"}) {
            const char* t = CwDecoder::lookup(morse(s));
            n++;
            if (!t || std::string(t) != s) bad++;
        }
        CHECK(bad == 0, "%d Zeichen und Betriebszeichen, %d falsch", n, bad);
        CHECK(CwDecoder::lookup("........") == nullptr && CwDecoder::lookup("") == nullptr, "unbekannte Folge -> kein Zeichen");
    }

    printf("CW: Tempo (Träger auf der Frequenz, 30 dB in 500 Hz)\n");
    for (double wpm : {8.0, 12.0, 20.0, 30.0, 40.0}) {
        Keying k;
        k.wpm = wpm;
        const std::string want = wpm < 15 ? "PARIS DE HB9XYZ 599 TU" : kPangram;
        const std::string got = receive(want, k, 30);
        CHECK(got == want, "%2.0f WPM: \"%s\"", wpm, got.c_str());
    }
    {
        // the speed shown follows the keying
        std::mt19937 rng(5);
        std::vector<float> env;
        Keying k;
        k.wpm = 25;
        key(env, kPangram, k, rng);
        env.resize(env.size() - 2 * kBaseRate);  // stop in the middle of the text
        RadioPath p;
        auto base = carrierOf(env, p.amp(30));
        base.resize(base.size() - 3 * kBaseRate);
        p.run(base);
        const int w = p.rx.cw.wpm();
        CHECK(w >= 24 && w <= 26, "Anzeige bei 25 WPM: %d WPM", w);
        p.run(std::vector<cfl>(5 * kBaseRate));
        CHECK(p.rx.cw.wpm() == 0, "5 s nach dem Ende: keine Tempoanzeige (%d)", p.rx.cw.wpm());
    }

    printf("CW: Texte\n");
    {
        Keying k;
        std::string got = receive(kQso, k, 30);
        CHECK(got == kQso, "QSO mit Ziffern, Satz- und Betriebszeichen, 20 WPM: %d Fehler in %zu Zeichen", editDistance(kQso, got), strlen(kQso));
        if (got != kQso) printf("        \"%s\"\n", got.c_str());
        k.wpm = 24;
        std::string beacon = kBeacon;
        got = receive(beacon, k, 30);
        beacon.replace(beacon.find('='), 1, "<BT>");  // = and BT are the same sign
        CHECK(got == beacon, "Bake, 24 WPM: \"%s\"", got.c_str());
    }

    printf("CW: Tempowechsel, ungenaues Tempo, gedehnte Pausen\n");
    {
        std::mt19937 rng(5);
        std::vector<float> env;
        Keying k;
        const std::string a = "CQ CQ CQ DE HB9XYZ HB9XYZ PSE K ", b = "HB9XYZ DE DL1ABC DL1ABC UR 599 5NN BK ", c = "R R TU 73 E E";
        k.wpm = 16;
        key(env, a, k, rng);
        env.insert(env.end(), (size_t)(7 * 1.2 / 16 * kBaseRate), 0.f);
        k.wpm = 28;
        key(env, b, k, rng);
        env.insert(env.end(), (size_t)(7 * 1.2 / 28 * kBaseRate), 0.f);
        k.wpm = 20;
        key(env, c, k, rng);
        RadioPath p;
        p.run(carrierOf(env, p.amp(30)));
        const std::string got = trimmed(p.text);
        CHECK(got == a + b + c, "16 -> 28 -> 20 WPM: %d Fehler, \"%s\"", editDistance(a + b + c, got), got.c_str());
    }
    {
        Keying k;
        k.wpm = 22;
        k.jitter = 0.1;
        std::string got = receive(kPangram, k, 30);
        CHECK(got == kPangram, "jedes Element bis 10 %% zu lang oder zu kurz: \"%s\"", got.c_str());
        k = Keying();
        k.wpm = 18;
        k.gapWpm = 8;
        got = receive(kPangram, k, 30);
        // the first gaps come before the decoder knows the spacing: only the words after them count
        const std::string tail = std::string(kPangram).substr(10);
        CHECK(got.size() >= tail.size() && got.compare(got.size() - tail.size(), tail.size(), tail) == 0,
              "Zeichen 18 WPM, Pausen wie 8 WPM: \"%s\"", got.c_str());
        k = Keying();
        k.edgeMs = 1;
        got = receive(kPangram, k, 30);
        CHECK(got == kPangram, "harte Tastung (1 ms Flanken)");
        k.edgeMs = 12;
        got = receive(kPangram, k, 30);
        CHECK(got == kPangram, "weiche Tastung (12 ms Flanken)");
    }

    printf("CW: Ton neben der Tonhöhe, Filterbreiten\n");
    for (double off : {-75.0, -50.0, 30.0, 50.0, 100.0}) {
        std::mt19937 rng(5);
        std::vector<float> env;
        key(env, kPangram, Keying(), rng);
        RadioPath p;
        p.run(carrierOf(env, p.amp(30), off));
        const std::string got = trimmed(p.text);
        CHECK(got == kPangram, "%+4.0f Hz: verfolgt %+d Hz, %d Fehler", off, p.rx.cw.toneOffsetHz(), editDistance(kPangram, got));
    }
    for (int bw : {100, 250, 1000}) {
        const std::string got = receive(kPangram, Keying(), 30, 0, bw);
        CHECK(got == kPangram, "Filter %d Hz: %d Fehler", bw, editDistance(kPangram, got));
    }

    printf("CW: zwei Sender 300 Hz auseinander\n");
    for (double other : {-300.0, 300.0}) {
        std::mt19937 rng(5);
        std::vector<float> env, env2;
        Keying k;
        key(env, kPangram, k, rng);
        k.wpm = 27;
        key(env2, "QRZ QRZ DE DL1ABC DL1ABC DL1ABC TEST TEST DL1ABC DL1ABC QRZ QRZ DE DL1ABC", k, rng);
        env2.resize(env.size());
        RadioPath p(1000);  // the widest filter lets the neighbour through
        auto base = carrierOf(env, p.amp(30)), nb = carrierOf(env2, p.amp(30), other);
        for (size_t i = 0; i < base.size(); i++) base[i] += nb[i];
        p.run(base);
        const std::string got = trimmed(p.text);
        CHECK(got == kPangram, "gleich starker Nachbar bei %+.0f Hz, Filter 1000 Hz: \"%s\"", other, got.c_str());
    }

    printf("CW: Rauschen (20 WPM, Träger gegen Rauschen in 500 Hz, Eingang 240 kS/s; QSO-Text, je 2 Durchgänge)\n");
    {
        double cerAt8 = 1, cerAt6 = 1;
        for (double snr : {20.0, 10.0, 8.0, 6.0, 5.0, 4.0, 3.0, 2.0, 0.0}) {
            int err = 0, len = 0;
            for (int run = 0; run < 2; run++) {
                std::mt19937 rng(100 + run);
                std::vector<float> env;
                Keying k;
                k.jitter = 0.05;
                key(env, kQso, k, rng);
                RadioPath p(500, true);
                p.rng.seed(200 + run);
                p.run(carrierOf(env, p.amp(snr)));
                err += editDistance(kQso, trimmed(p.text));
                len += (int)strlen(kQso);
            }
            const double cer = (double)err / len;
            printf("        %4.0f dB: %5.1f %% Zeichenfehler\n", snr, 100 * cer);
            if (snr == 8) cerAt8 = cer;
            if (snr == 6) cerAt6 = cer;
        }
        CHECK(cerAt8 <= 0.01, "8 dB: höchstens 1 %% Zeichenfehler");
        CHECK(cerAt6 <= 0.05, "6 dB: höchstens 5 %% Zeichenfehler");
    }

    printf("CW: Bake eines Satelliten, Doppler nachgeführt (Schritte alle 250 ms)\n");
    for (double rate : {-100.0, -30.0, 60.0}) {
        // the shift moves by [rate] Hz/s from +-1.5 kHz; the receiver is tuned to it four times a second
        for (int fresh = 0; fresh < 2; fresh++) {
            std::mt19937 rng(5);
            std::vector<float> env;
            key(env, kPangram, Keying(), rng);
            RadioPath p(1000, true);
            auto base = carrierOf(env, p.amp(20));
            const double from = rate < 0 ? 1500 : -1500;
            double ph = 0;
            for (size_t i = 0; i < base.size(); i++) {
                base[i] *= std::polar(1.f, (float)ph);
                ph = std::fmod(ph + 2 * M_PI * (from + rate * i / kBaseRate) / kBaseRate, 2 * M_PI);
            }
            p.rx.setAfc(true);
            p.rx.setOffset(p.off + from);
            const size_t step = kBaseRate / 4;
            for (size_t at = 0; at + 1 < base.size(); at += step) {
                const double shift = std::round(from + rate * at / kBaseRate);
                if (at) fresh ? p.rx.setOffset(p.off + shift) : p.rx.followOffset(p.off + shift);
                p.run(std::vector<cfl>(base.begin() + at, base.begin() + std::min(base.size(), at + step + 1)));
            }
            const std::string got = trimmed(p.text);
            const int err = editDistance(kPangram, got);
            if (fresh) CHECK(err > 10, "%+4.0f Hz/s, jedes Mal neu eingestellt: %d Fehler (deshalb followOffset)", rate, err);
            else CHECK(err <= 1, "%+4.0f Hz/s nachgeführt: %d Fehler, \"%s\"", rate, err, got.c_str());
        }
    }

    printf("CW: nur Rauschen\n");
    for (int bw : {500, 1000}) {
        RadioPath p(bw, true);
        for (int s = 0; s < 300; s += 10) p.run(std::vector<cfl>(10 * kBaseRate));
        size_t chars = 0;
        for (char c : p.text) chars += c != ' ';
        CHECK(chars <= 5, "5 Minuten Rauschen, Filter %d Hz, Eingang 240 kS/s: %zu Zeichen \"%s\"", bw, chars, p.text.c_str());
    }
    {
        // a carrier that is not keyed (broadcast carrier, birdie) is no text either
        RadioPath p;
        p.run(std::vector<cfl>(30 * kBaseRate, cfl((float)p.amp(30), 0)));
        size_t chars = 0;
        for (char c : p.text) chars += c != ' ';
        CHECK(chars <= 2, "30 s Dauerträger: %zu Zeichen \"%s\"", chars, p.text.c_str());
    }

    printf("CW: Schalter\n");
    {
        std::mt19937 rng(5);
        std::vector<float> env;
        key(env, "CQ CQ DE HB9XYZ", Keying(), rng);
        RadioPath p;
        p.rx.setCwDecoder(false);
        p.run(carrierOf(env, p.amp(30)));
        CHECK(p.text.empty(), "Decoder aus: kein Text");
        RadioPath q;
        q.rx.setDemod(Demod::USB, 2700);
        q.run(carrierOf(env, q.amp(30), 700));
        CHECK(q.text.empty(), "USB statt CW: kein Text");
    }

    printf(fails ? "CW: %d FEHLER\n" : "CW: alles in Ordnung\n", fails);
    return fails ? 1 : 0;
}
