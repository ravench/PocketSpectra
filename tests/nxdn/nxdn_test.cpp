// SPDX-License-Identifier: GPL-2.0-or-later
// NXDN host test. First the pieces against NXDN TS 1-A version 1.3, each against its own reference
// written here from the text (not the decoder's code): frame sync word (4.4.4 and table 3.3-1),
// scrambler output as literal bits (4.6), LICH settings and parity (4.5.3, tables 5.2-1/5.2-2), CRCs
// (4.5.5), convolutional code, puncturing and interleaving of SACCH and FACCH1 as literal tables and
// of the CAC by the examples of 4.5.4, each channel's coding through errors, and the coded test frames of
// 7.2.1 (EHR) and 7.2.2 (EFR) through the VCH layouts and mbelib.
// Then the own transmitter (nxdn_tx.h: header, superframes with VCALL in the SACCH, TX_REL; NXDN96
// with VCH and FACCH1 frames taking turns; a control channel with SITE_INFO) into the decoder:
// IDs, RAN, all AMBE frames bit-exact, end, at noise levels and in both polarities, both rates; an
// encrypted call and late entry into one (no voice at all, EHR and EFR), full rate calls (EFR: every
// frame bit-exact, late entry, FACCH1 in either half, a noise table, the specification's test tone on
// the air and out of mbelib as a tone of its frequency), EHR and EFR one after the other, a repeater's
// hang time and repeated TX_RELs start no call; no call from noise, random 4FSK, the
// other rate or the DMR and dPMR test transmitters' recordings (arguments); the
// sample count across 2^31 and 2^32 (--wrap). Last the whole receiver: u8 I/Q at 1.92 MS/s with a
// frequency offset through AnalogRx NFM to the decoder, a table over the offset.
#include "analog_rx.h"
#include "nxdn_tx.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <random>
#include <string>
#include <vector>
extern "C" {
#include "mbelib.h"
}

static int fails = 0;
#define CHECK(c, ...) do { bool ok_ = (c); printf("   %s ", ok_ ? "OK  " : "FAIL"); printf(__VA_ARGS__); printf("\n"); if (!ok_) fails++; } while (0)
using nxdntx::Frame;
static std::mt19937 rng(48);

// ---------------------------------------------------------------- pieces against the specification

static void constantsTest() {
    // FSW CDF59h, dibits by table 3.3-1
    {
        const uint32_t hex = 0xCDF59;
        bool same = true;
        for (int k = 0; k < 10; k++) {
            const int d = (hex >> (18 - 2 * k)) & 3;
            same &= nxdntx::level(d >> 1, d & 1) == NxdnDecoder::kFsw[k];
        }
        CHECK(same, "FSW = CDF59h (-3 +1 -3 +3 -3 -3 +3 +3 -1 +3)");
    }
    // scrambler: registers S8..S0 = 0 1 1 1 0 0 1 0 0 (table 4.6-1), x^9 + x^4 + 1 (figure 4.6-1)
    {
        int s[9] = {0, 0, 1, 0, 0, 1, 1, 1, 0};  // S0 ... S8
        bool same = true;
        for (int k = 0; k < 182; k++) {
            same &= NxdnDecoder::pn(k) == s[0];
            const int in = s[0] ^ s[4];
            for (int i = 0; i < 8; i++) s[i] = s[i + 1];
            s[8] = in;
        }
        // the first nine outputs are the start value S0, S1, ... S8 itself
        const int first[9] = {0, 0, 1, 0, 0, 1, 1, 1, 0};
        for (int k = 0; k < 9; k++) same &= NxdnDecoder::pn(k) == first[k];
        // the 182 output bits written out (worked through by hand from figure 4.6-1; the same sequence
        // is in other NXDN implementations' scrambler tables), first bit = most significant, 2 bits padding
        const char* lit = "272AC37A6E450AD3F6496FC9A9980C651A5FD163ACB3C4";
        for (int k = 0; k < 182; k++) {
            int x;
            sscanf(lit + k / 4, "%1x", &x);
            same &= NxdnDecoder::pn(k) == ((x >> (3 - k % 4)) & 1);
        }
        CHECK(same, "Scrambler: 182 Ausgaben wie das Schieberegister von Bild 4.6-1, Start 0E4h, und wie die ausgeschriebene Folge");
    }
    // LICH: the settings of table 5.2-2 (8 voice/data settings per traffic channel and direction,
    // RTCH_C only outbound, 5 on the control channel)
    {
        int n = 0;
        for (int l = 0; l < 128; l++) n += NxdnDecoder::lichValid(l);
        const int some[] = {0b0011000, 0b0001000, 0b0000001, 0b0000011, 0b0000101, 0b0110110, 0b0110001, 0b1010110, 0b1000000,
                            0b1001110, 0b1001000, 0b1011000, 0b1110111, 0b1111001};
        bool all = true;
        for (int l : some) all &= NxdnDecoder::lichValid(l);
        const bool none = !NxdnDecoder::lichValid(0b0000111) && !NxdnDecoder::lichValid(0b1110110) && !NxdnDecoder::lichValid(0b1000010) &&
                          !NxdnDecoder::lichValid(0b1011010);
        // parity: even over the 4 most significant bits
        const bool par = NxdnDecoder::lichParity(0b1000000) == 1 && NxdnDecoder::lichParity(0b1010110) == 0 && NxdnDecoder::lichParity(0b1011000) == 1 &&
                         NxdnDecoder::lichParity(0b0000101) == 0;
        CHECK(n == 45 && all && none && par, "LICH: %d gültige Einstellungen (Tabelle 5.2-2: 45), Beispiele, Parität", n);
    }
    // CRCs (4.5.5): register all ones, no inversion at the end. The 16-bit one is the CRC known as
    // CRC-16/CCITT-FALSE, whose check value for "123456789" is 29B1h.
    {
        std::vector<uint8_t> b;
        for (char ch : std::string("123456789")) for (int i = 7; i >= 0; i--) b.push_back((uint8_t)((ch >> i) & 1));
        const uint32_t c16 = NxdnDecoder::crc(b.data(), (int)b.size(), 16, NxdnDecoder::kCrc16);
        bool good = c16 == 0x29B1;
        struct W { int w; uint32_t p; } ws[] = {{6, NxdnDecoder::kCrc6}, {12, NxdnDecoder::kCrc12}, {16, NxdnDecoder::kCrc16}};
        for (auto& w : ws) {
            // the polynomials as written in 4.5.2.1, 4.5.2.2, 4.5.1.1
            for (int t = 0; t < 50; t++) {
                std::vector<uint8_t> m(80);
                for (auto& x : m) x = (uint8_t)(rng() & 1);
                const uint32_t c = NxdnDecoder::crc(m.data(), 80, w.w, w.p);
                std::vector<uint8_t> mc = m;
                for (int i = 0; i < w.w; i++) mc.push_back((uint8_t)((c >> (w.w - 1 - i)) & 1));
                good &= NxdnDecoder::crc(mc.data(), (int)mc.size(), w.w, w.p) == 0;  // message and CRC: remainder 0
                for (int i = 0; i < 80; i++) { m[(size_t)i] ^= 1; good &= NxdnDecoder::crc(m.data(), 80, w.w, w.p) != c; m[(size_t)i] ^= 1; }
            }
        }
        const bool polys = NxdnDecoder::kCrc6 == 0x27 && NxdnDecoder::kCrc12 == 0x80F && NxdnDecoder::kCrc16 == 0x1021;
        CHECK(good && polys, "CRC-6/12/16: Polynome wie 4.5.x, CRC-16 Prüfwert %04X (29B1), Rest 0, jeder Einzelbitfehler erkannt", c16);
    }
    // convolutional code: the response to a single 1 is G1 = 1 0 0 1 1, G2 = 1 1 1 0 1
    {
        uint8_t in[5] = {1, 0, 0, 0, 0}, out[10];
        NxdnDecoder::convEncode(in, 5, out);
        const uint8_t want[10] = {1, 1, 0, 1, 0, 1, 1, 0, 1, 1};
        CHECK(memcmp(out, want, 10) == 0, "Faltungscode K=5: Impulsantwort G1 = 1+D^3+D^4, G2 = 1+D+D^2+D^4");
    }
    // interleaving (figures 4.5-11, 4.5-12): Y1 Y13 Y25 ... Y289 Y2 ... Y288 Y300
    {
        std::vector<uint8_t> y(300), o(300);
        bool good = true;
        for (int i = 0; i < 300; i++) y[(size_t)i] = 0;
        // index i as bits would not fit: check the order with one marked position at a time
        for (int i : {0, 12, 24, 288, 1, 287, 299}) {
            std::fill(y.begin(), y.end(), 0);
            y[(size_t)i] = 1;
            NxdnDecoder::interleave(y.data(), 300, 25, o.data());
            const int at = (int)(std::find(o.begin(), o.end(), 1) - o.begin());
            const int want = (i % 12) * 25 + i / 12;  // Y(i+1) is in row i/12, column i%12
            good &= at == want;
        }
        // Y1, Y13, Y25 are the first three sent, Y289 the 25th, Y2 the 26th
        auto pos = [&](int i) { std::fill(y.begin(), y.end(), 0); y[(size_t)i] = 1; NxdnDecoder::interleave(y.data(), 300, 25, o.data()); return (int)(std::find(o.begin(), o.end(), 1) - o.begin()); };
        good &= pos(0) == 0 && pos(12) == 1 && pos(24) == 2 && pos(288) == 24 && pos(1) == 25 && pos(299) == 299;
        CHECK(good, "Verschachtelung CAC 25 x 12: gesendet Y1 Y13 Y25 ... Y289 Y2 ... Y300");
    }
    // puncturing of the CAC (4.5.4): of X1 ... X14, X4 and X12 are not sent
    {
        uint8_t info[155];
        for (auto& x : info) x = (uint8_t)(rng() & 1);
        uint8_t air[300], de[300];
        NxdnDecoder::encode(NxdnDecoder::Cac, info, air);
        for (int r = 0; r < 25; r++) for (int c = 0; c < 12; c++) de[r * 12 + c] = air[c * 25 + r];
        uint8_t u[175] = {0};
        memcpy(u, info, 155);
        const uint32_t c16 = NxdnDecoder::crc(info, 155, 16, NxdnDecoder::kCrc16);
        for (int i = 0; i < 16; i++) u[155 + i] = (uint8_t)((c16 >> (15 - i)) & 1);
        uint8_t x[350];
        NxdnDecoder::convEncode(u, 175, x);
        const int kept[12] = {1, 2, 3, 5, 6, 7, 8, 9, 10, 11, 13, 14};  // X numbers
        bool good = NxdnDecoder::airBits(NxdnDecoder::Cac) == 300 && NxdnDecoder::airBits(NxdnDecoder::Sacch) == 60 && NxdnDecoder::airBits(NxdnDecoder::Facch1) == 144;
        for (int i = 0; i < 12; i++) good &= de[i] == x[kept[i] - 1];
        CHECK(good, "Punktierung CAC 1111111/1011101: X4 und X12 fallen weg; Längen 60/144/300");
    }
    // SACCH and FACCH1 against literal tables: the X numbers (convolutional code output X1, X2, ...;
    // X(2i-1) from G1, X(2i) from G2) in the order sent, after the puncturing matrices 111111/110110
    // and 11/01 and the interleavers 5 x 12 and 9 x 16 (4.5.2.1, 4.5.2.2, 4.5.4). The coded bits come
    // from a reference coder written here: CRC by the shift registers of figure 4.5-13, the generator
    // polynomials of 4.5.1.1 (4). encode() must send exactly that, decode() must read it back.
    {
        static const int kSacchX[60] = {
            1, 15, 29, 44, 58, 2, 16, 31, 45, 59, 3, 17, 32, 46, 61, 4, 19, 33, 47, 62,
            5, 20, 34, 49, 63, 7, 21, 35, 50, 64, 8, 22, 37, 51, 65, 9, 23, 38, 52, 67,
            10, 25, 39, 53, 68, 11, 26, 40, 55, 69, 13, 27, 41, 56, 70, 14, 28, 43, 57, 71,
        };
        static const int kFacchX[144] = {
            1, 23, 44, 65, 87, 108, 129, 151, 172, 3, 24, 45, 67, 88, 109, 131, 152, 173, 4, 25,
            47, 68, 89, 111, 132, 153, 175, 5, 27, 48, 69, 91, 112, 133, 155, 176, 7, 28, 49, 71,
            92, 113, 135, 156, 177, 8, 29, 51, 72, 93, 115, 136, 157, 179, 9, 31, 52, 73, 95, 116,
            137, 159, 180, 11, 32, 53, 75, 96, 117, 139, 160, 181, 12, 33, 55, 76, 97, 119, 140, 161,
            183, 13, 35, 56, 77, 99, 120, 141, 163, 184, 15, 36, 57, 79, 100, 121, 143, 164, 185, 16,
            37, 59, 80, 101, 123, 144, 165, 187, 17, 39, 60, 81, 103, 124, 145, 167, 188, 19, 40, 61,
            83, 104, 125, 147, 168, 189, 20, 41, 63, 84, 105, 127, 148, 169, 191, 21, 43, 64, 85, 107,
            128, 149, 171, 192,
        };
        // CRC: registers S(w-1) ... S0 preset to 1; the input plus S(w-1) is fed into S0 and into the
        // stages after the polynomial's terms (figure 4.5-13); the CRC is S(w-1) first
        auto refCrc = [](const std::vector<uint8_t>& m, const std::vector<int>& terms, int w) {
            std::vector<int> S((size_t)w, 1);
            for (uint8_t b : m) {
                const int fb = S[(size_t)(w - 1)] ^ b;
                for (int i = w - 1; i > 0; i--) S[(size_t)i] = S[(size_t)(i - 1)] ^ (std::find(terms.begin(), terms.end(), i) != terms.end() ? fb : 0);
                S[0] = fb;
            }
            std::vector<uint8_t> c;
            for (int i = w - 1; i >= 0; i--) c.push_back((uint8_t)S[(size_t)i]);
            return c;
        };
        // convolutional code: G1(D) = 1 + D^3 + D^4, G2(D) = 1 + D + D^2 + D^4 on the input history
        auto refConv = [](const std::vector<uint8_t>& u) {
            std::vector<uint8_t> x;
            auto at = [&](size_t i, int d) { return i >= (size_t)d ? u[i - (size_t)d] : 0; };
            for (size_t i = 0; i < u.size(); i++) {
                x.push_back((uint8_t)(at(i, 0) ^ at(i, 3) ^ at(i, 4)));
                x.push_back((uint8_t)(at(i, 0) ^ at(i, 1) ^ at(i, 2) ^ at(i, 4)));
            }
            return x;
        };
        struct Ch { NxdnDecoder::Channel ch; const char* name; int info, w; std::vector<int> terms; const int* table; int n; };
        const Ch chs[2] = {
            {NxdnDecoder::Sacch, "SACCH", 26, 6, {5, 2, 1}, kSacchX, 60},           // X6 + X5 + X2 + X + 1
            {NxdnDecoder::Facch1, "FACCH1", 80, 12, {11, 3, 2, 1}, kFacchX, 144},  // X12 + X11 + X3 + X2 + X + 1
        };
        for (const Ch& c : chs) {
            bool good = NxdnDecoder::airBits(c.ch) == c.n;
            for (int t = 0; t < 50 && good; t++) {
                std::vector<uint8_t> info((size_t)c.info);
                for (auto& b : info) b = (uint8_t)(rng() & 1);
                std::vector<uint8_t> u = info, crcBits = refCrc(info, c.terms, c.w);
                u.insert(u.end(), crcBits.begin(), crcBits.end());
                u.insert(u.end(), 4, 0);  // tail
                const std::vector<uint8_t> x = refConv(u);
                std::vector<uint8_t> want((size_t)c.n), air((size_t)c.n), back((size_t)c.info);
                for (int j = 0; j < c.n; j++) want[(size_t)j] = x[(size_t)(c.table[j] - 1)];
                NxdnDecoder::encode(c.ch, info.data(), air.data());
                std::vector<float> soft((size_t)c.n);
                for (int j = 0; j < c.n; j++) soft[(size_t)j] = want[(size_t)j] ? 1.f : -1.f;
                good &= air == want && NxdnDecoder::decode(c.ch, soft.data(), back.data()) && back == info;
            }
            CHECK(good, "%s gegen die ausgeschriebene Tabelle (CRC, Faltungscode, Punktierung, Verschachtelung): gesendet und gelesen wie verlangt", c.name);
        }
    }
    // each channel through bit errors: corrected; a block of other bits does not pass the CRC
    {
        const NxdnDecoder::Channel chs[3] = {NxdnDecoder::Sacch, NxdnDecoder::Facch1, NxdnDecoder::Cac};
        const char* names[3] = {"SACCH", "FACCH1", "CAC"};
        for (int ci = 0; ci < 3; ci++) {
            const auto ch = chs[ci];
            const int ni = NxdnDecoder::infoBits(ch), na = NxdnDecoder::airBits(ch);
            const int errs = ch == NxdnDecoder::Sacch ? 2 : ch == NxdnDecoder::Facch1 ? 3 : 5;
            int ok = 0, falsePass = 0;
            for (int t = 0; t < 200; t++) {
                std::vector<uint8_t> info((size_t)ni), air((size_t)na), got((size_t)ni);
                for (auto& b : info) b = (uint8_t)(rng() & 1);
                NxdnDecoder::encode(ch, info.data(), air.data());
                // errors spread over the coded bits before the interleaver (as the interleaver spreads a
                // burst on the air): one in each of `errs` equal parts, in the first half of it
                const int rows = ch == NxdnDecoder::Sacch ? 5 : ch == NxdnDecoder::Facch1 ? 9 : 25, cols = na / rows;
                for (int e = 0; e < errs; e++) {
                    const int p = e * na / errs + (int)(rng() % (unsigned)(na / errs / 2));
                    air[(size_t)((p % cols) * rows + p / cols)] ^= 1;
                }
                std::vector<float> soft((size_t)na);
                for (int i = 0; i < na; i++) soft[(size_t)i] = air[(size_t)i] ? 1.f : -1.f;
                ok += NxdnDecoder::decode(ch, soft.data(), got.data()) && got == info;
                for (auto& s : soft) s = (rng() & 1) ? 1.f : -1.f;
                falsePass += NxdnDecoder::decode(ch, soft.data(), got.data());
            }
            const int allowed = ch == NxdnDecoder::Sacch ? 12 : 2;  // CRC-6 lets 1 in 64 pass
            CHECK(ok == 200 && falsePass <= allowed, "%s: 200 von 200 Blöcken mit %d Bitfehlern richtig (%d), Zufallsbits durch die CRC: %d",
                  names[ci], errs, ok, falsePass);
        }
    }
}

// TS 1-A 7.2.1: the EHR test frames (49-bit voice coding data and the 72 bits with FEC) through the
// VCH layout of the decoder (the DMR tables into mbelib's 4x24) and mbelib's FEC: no error, the same
// 49 bits
static void vocoderTest() {
    struct V { const char* coded; const char* data; const char* name; } vs[] = {
        {"CEA8FE83ACC458200A", "FEE2121212100", "Ton 1031 Hz"},
        {"B9E881526173002A6B", "F801A99F8CE08", "Stille"},
    };
    for (auto& v : vs) {
        uint8_t b[72];
        for (int i = 0; i < 18; i++) { int x; sscanf(v.coded + i, "%1x", &x); for (int k = 0; k < 4; k++) b[i * 4 + k] = (uint8_t)((x >> (3 - k)) & 1); }
        std::vector<int> lv;
        nxdntx::bitsToLevels(b, 72, lv);
        // as the decoder takes a VCH: levels -> dibits -> mbelib layout
        char fr[4][24];
        memset(fr, 0, sizeof fr);
        for (int t = 0; t < 36; t++) {
            const int l = lv[(size_t)t];
            const int d = l == 3 ? 1 : l == 1 ? 0 : l == -1 ? 2 : 3;
            fr[DmrDecoder::rW[t]][DmrDecoder::rX[t]] = (char)(d >> 1);
            fr[DmrDecoder::rY[t]][DmrDecoder::rZ[t]] = (char)(d & 1);
        }
        char d[49];
        const int e0 = mbe_eccAmbe3600x2450C0(fr);
        mbe_demodulateAmbe3600x2450Data(fr);
        const int e1 = mbe_eccAmbe3600x2450Data(fr, d);
        int diff = 0;
        for (int i = 0; i < 49; i++) { int x; sscanf(v.data + i / 4, "%1x", &x); diff += d[i] != ((x >> (3 - i % 4)) & 1); }
        CHECK(e0 == 0 && e1 == 0 && diff == 0, "Sprachtestrahmen 7.2.1 (%s): %s -> %d korrigierte Bits, %d von 49 Bits anders", v.name, v.coded, e0 + e1, diff);
    }
}

// TS 1-A 7.2.2: the EFR test frames (88-bit voice coding data and the 144 bits with FEC). The tone's
// data line #2 is printed with the same last bit as #1 although its coded line differs from #1 in the
// last bit, which carries no FEC (the silence's two pairs differ in both): a misprint, 1 is taken here.
struct FullVector { const char* coded; const char* data; const char* name; };
static const FullVector kFullVectors[4] = {
    {"38928490D433C0BE1B91844FF058A589D839", "09B0880CC621F680A82600", "Ton 1011 Hz #1"},
    {"38928490D433C0BE1B91844FF058A589D83B", "09B0880CC621F680A82601", "Ton 1011 Hz #2"},
    {"6C42E85DE2E8269363D981F9BE23B18AE004", "040CFD7BFB7DF27B3D9E44", "Stille #1"},
    {"6C42E85DE2E8269363D981F9BE23B18AE006", "040CFD7BFB7DF27B3D9E45", "Stille #2"},
};
static std::vector<int> fullLevels(const FullVector& v) {
    uint8_t b[144];
    for (int i = 0; i < 144; i++) { int x; sscanf(v.coded + i / 4, "%1x", &x); b[i] = (uint8_t)((x >> (3 - i % 4)) & 1); }
    std::vector<int> l;
    nxdntx::bitsToLevels(b, 144, l);
    return l;
}
static void fullVocoderTest() {
    for (auto& v : kFullVectors) {
        const std::vector<int> lv = fullLevels(v);
        uint8_t d72[72];
        for (int t = 0; t < 72; t++) { const int l = lv[(size_t)t]; d72[t] = (uint8_t)(l == 3 ? 1 : l == 1 ? 0 : l == -1 ? 2 : 3); }
        char fr[8][23], d[88];
        NxdnDecoder::fullRate(d72, fr);
        nxdntx::FullFrame ff{};
        for (int r = 0; r < 8; r++) for (int c = 0; c < 23; c++) ff[(size_t)r][(size_t)c] = fr[r][c];
        std::vector<int> again;
        nxdntx::fullVch(ff, again);  // the transmitter's own table puts the same symbols on the air
        const int e0 = mbe_eccImbe7200x4400C0(fr);
        mbe_demodulateImbe7200x4400Data(fr);
        const int e1 = mbe_eccImbe7200x4400Data(fr, d);
        int diff = 0;
        for (int i = 0; i < 88; i++) { int x; sscanf(v.data + i / 4, "%1x", &x); diff += d[i] != ((x >> (3 - i % 4)) & 1); }
        CHECK(e0 == 0 && e1 == 0 && diff == 0 && again == lv, "Sprachtestrahmen 7.2.2, Vollrate (%s): %d korrigierte Bits, %d von 88 Bits anders", v.name, e0 + e1, diff);
        // a single error in any bit with FEC (4 x 23 Golay, 3 x 15 Hamming) leaves the 88 bits as they are
        // (mbelib's own table for the Hamming code named wrong bits, docs/THIRD_PARTY.md)
        int left = 0, tried = 0;
        for (int r = 0; r < 7; r++)
            for (int c = 0; c < (r < 4 ? 23 : 15); c++, tried++) {
                char g[8][23], b[88];
                NxdnDecoder::fullRate(d72, g);
                g[r][c] ^= 1;
                mbe_eccImbe7200x4400C0(g);
                mbe_demodulateImbe7200x4400Data(g);
                mbe_eccImbe7200x4400Data(g, b);
                left += memcmp(b, d, sizeof b) != 0;
            }
        CHECK(tried == 137 && left == 0, "Vollrate (%s): je ein falsches Bit an %d Stellen mit Fehlerschutz, %d nicht korrigiert", v.name, tried, left);
    }
}

// ---------------------------------------------------------------- the decoder alone

struct Heard {
    std::vector<Frame> frames;
    std::vector<nxdntx::FullFrame> full;
    std::vector<NxdnDecoder::Event> ev;
};
static void listen(NxdnDecoder& d, const std::vector<float>& x, Heard& h) {
    d.setVoiceSink([&](int, const char f[4][24]) { Frame y{}; for (int r = 0; r < 4; r++) for (int c = 0; c < 24; c++) y[r][c] = f[r][c]; h.frames.push_back(y); });
    d.setFullRateSink([&](const char f[8][23]) { nxdntx::FullFrame y{}; for (int r = 0; r < 8; r++) for (int c = 0; c < 23; c++) y[(size_t)r][(size_t)c] = f[r][c]; h.full.push_back(y); });
    for (size_t i = 0; i < x.size(); i += 480) {
        d.feed(x.data() + i, std::min<size_t>(480, x.size() - i));
        for (auto& e : d.poll()) h.ev.push_back(e);
    }
}
// Voice frames received against those sent, in order: lost frames and the bit errors of the others
// (each received frame is matched to the nearest of the next few sent ones)
struct Stats { int sent = 0, lost = 0, bits = 0, errors = 0; double lostPct() const { return 100.0 * lost / std::max(1, sent); } double ber() const { return 100.0 * errors / std::max(1, bits); } };
static Stats stats(const std::vector<Frame>& got, const std::vector<Frame>& sent) {
    Stats st;
    st.sent = (int)sent.size();
    auto dist = [](const Frame& a, const Frame& b) { int n = 0; for (int r = 0; r < 4; r++) for (int c = 0; c < 24; c++) n += a[r][c] != b[r][c]; return n; };
    size_t j = 0;
    int matched = 0;
    for (const Frame& g : got) {
        size_t best = j;
        int bd = 1 << 30;
        for (size_t k = j; k < std::min(sent.size(), j + 4); k++) { int d = dist(g, sent[k]); if (d < bd) { bd = d; best = k; } }
        if (bd > 24) continue;  // not one of them
        st.errors += bd;
        st.bits += 72;
        matched++;
        j = best + 1;
    }
    st.lost = st.sent - matched;
    return st;
}
static int same(const std::vector<Frame>& a, const std::vector<Frame>& b) {
    int n = 0;
    for (size_t i = 0; i < std::min(a.size(), b.size()); i++) n += a[i] == b[i];
    return n;
}
// what the NFM discriminator delivers at 48 kHz (1.0 = 10 kHz); sign -1: inverted
static std::vector<float> discriminator(const std::vector<int>& sym, int baud, float noise, float sign = 1, double offsetHz = 0) {
    std::normal_distribution<float> nd(0, noise);
    std::vector<float> x;
    for (double d : nxdntx::deviation(sym, 48000, baud, baud == 2400 ? 350 : 800)) x.push_back(sign * (float)((d + offsetHz) / 10000) + nd(rng));
    return x;
}
static std::vector<int> withGaps(const std::vector<int>& call, int before, int after) {
    std::vector<int> s;
    nxdntx::randomSymbols(s, before, rng);
    s.insert(s.end(), call.begin(), call.end());
    nxdntx::randomSymbols(s, after, rng);
    return s;
}
// the last that the events say of the call
struct Summary { int ran = -1; uint32_t src = 0, dst = 0; bool group = false, enc = false, efr = false, started = false, ended = false; int calls = 0; };
static Summary sum(const std::vector<NxdnDecoder::Event>& ev) {
    Summary s;
    for (auto& e : ev) {
        if (e.kind == NxdnDecoder::Event::VoiceStart) { s.started = true; s.calls++; }
        if (e.kind == NxdnDecoder::Event::VoiceEnd) s.ended = true;
        if (e.ran >= 0) s.ran = e.ran;
        if (e.src) s.src = e.src;
        if (e.dst) s.dst = e.dst;
        if (e.callType >= 0) s.group = e.group;
        s.enc |= e.encrypted;
        s.efr |= e.efr;
    }
    return s;
}

static void decodeTest() {
    // noise as a share of the outer level (1050 Hz = 0.105 for NXDN48, 2400 Hz = 0.24 for NXDN96)
    for (int baud : {2400, 4800}) {
        const bool n96 = baud == 4800;
        const float outer = n96 ? 0.24f : 0.105f;
        printf("   %s: Rauschen (Anteil der äußeren Stufe), Polarität -> Rahmen bitgenau, Nummern, RAN, Ende\n", n96 ? "NXDN96" : "NXDN48");
        for (float share : {0.03f, 0.25f, 0.5f}) {
            for (float sign : {1.f, -1.f}) {
                nxdntx::Call c;
                c.ran = 17; c.src = 4321; c.dst = 77; c.superframes = 4; c.mode = n96 ? 2 : 0;
                std::vector<Frame> sent;
                auto sym = withGaps(nxdntx::call(c, n96, rng, sent), 300, baud);
                NxdnDecoder d;
                d.setRate(baud);
                Heard h;
                listen(d, discriminator(sym, baud, share * outer, sign), h);
                const Summary s = sum(h.ev);
                const Stats st = stats(h.frames, sent);
                // clean: every frame bit-exact; with noise the AMBE frames' own FEC takes the rest
                const bool want = share < 0.1f ? same(h.frames, sent) == (int)sent.size() && h.frames.size() == sent.size()
                                  : share < 0.3f ? st.lostPct() <= 2 && st.ber() <= 1 : st.lostPct() <= 5 && st.ber() <= 6;
                CHECK(want && s.calls == 1 && s.ended && s.src == 4321 && s.dst == 77 && s.group && s.ran == 17 && !s.enc,
                      "Rauschen %.2f, %s: %.1f %% der Sprachrahmen verloren, %.2f %% Bitfehler (%zu ausgegeben), %u -> TG %u, RAN %d, Ende %s",
                      share, sign > 0 ? "normal" : "invertiert", st.lostPct(), st.ber(), h.frames.size(), s.src, s.dst, s.ran, s.ended ? "ja" : "nein");
            }
        }
    }
    // an individual call joined late (no header frame, no TX_REL: ends by time), repeater outbound
    for (int baud : {2400, 4800}) {
        nxdntx::Call c;
        c.header = false; c.release = false; c.callType = 4; c.src = 65000; c.dst = 3; c.ran = 1; c.inbound = false; c.superframes = 3;
        c.mode = baud == 4800 ? 2 : 0;
        std::vector<Frame> sent;
        auto sym = withGaps(nxdntx::call(c, baud == 4800, rng, sent), 200, baud);
        NxdnDecoder d;
        d.setRate(baud);
        Heard h;
        listen(d, discriminator(sym, baud, 0.003f), h);
        const Summary s = sum(h.ev);
        CHECK(s.calls == 1 && s.ended && s.src == 65000 && s.dst == 3 && !s.group && s.ran == 1 && same(h.frames, sent) == (int)sent.size(),
              "%s Einzelruf ohne Kopf und Ende (später Einstieg): %u -> %u, %s, RAN %d, %d von %zu Rahmen",
              baud == 4800 ? "NXDN96" : "NXDN48", s.src, s.dst, s.group ? "Gruppe" : "einzeln", s.ran, same(h.frames, sent), sent.size());
    }
    // frames whose FSW is broken (three of its symbols turned over): taken one frame period after the
    // frame before, by their LICH and CRCs; every voice frame still arrives
    for (int baud : {2400, 4800}) {
        nxdntx::Call c;
        c.superframes = 4;
        c.mode = baud == 4800 ? 2 : 0;
        std::vector<Frame> sent;
        auto call = nxdntx::call(c, baud == 4800, rng, sent);
        int broken = 0;
        for (size_t f = 2; f * 192 < call.size(); f += 3) {
            for (int k : {1, 4, 7}) call[f * 192 + (size_t)k] = -call[f * 192 + (size_t)k];
            broken++;
        }
        auto sym = withGaps(call, 200, baud);
        NxdnDecoder d;
        d.setRate(baud);
        Heard h;
        listen(d, discriminator(sym, baud, 0.01f), h);
        const Summary s = sum(h.ev);
        CHECK(same(h.frames, sent) == (int)sent.size() && h.frames.size() == sent.size() && s.calls == 1 && s.ended,
              "%s, FSW von %d Rahmen zerstört: %d von %zu AMBE-Rahmen bitgenau, %d Gespräch", baud == 2400 ? "NXDN48" : "NXDN96", broken,
              same(h.frames, sent), sent.size(), s.calls);
    }
    // FACCH1 stealing half of a frame (steal flags 10 and 01) in every superframe: the VCHs of the other
    // half still arrive, in order
    {
        nxdntx::Call c;
        c.steal = true;
        c.superframes = 4;
        std::vector<Frame> sent;
        auto sym = withGaps(nxdntx::call(c, false, rng, sent), 200, 2400);
        NxdnDecoder d;
        Heard h;
        listen(d, discriminator(sym, 2400, 0.01f), h);
        const Summary s = sum(h.ev);
        CHECK(h.frames == sent && sent.size() == 4 * 12 && s.calls == 1 && s.ended && s.src == 1234,
              "NXDN48, FACCH1 in der zweiten und in der ersten Rahmenhälfte: %d von %zu AMBE-Rahmen bitgenau, in der Reihenfolge", same(h.frames, sent), sent.size());
    }
    // a repeater's hang time after a call: frames with IDLE only (6 here, before and after the call) start
    // no call; a radio that sends TX_REL three times: one call, one end
    for (int baud : {2400, 4800}) {
        NxdnDecoder d;
        d.setRate(baud);
        Heard h;
        auto idle = withGaps(nxdntx::hangTime(5, 6), 200, 200);
        listen(d, discriminator(idle, baud, 0.01f), h);
        const size_t idleEvents = h.ev.size();
        nxdntx::Call c;
        c.releases = 3;
        c.mode = baud == 4800 ? 2 : 0;
        std::vector<Frame> sent;
        auto sym = withGaps(nxdntx::call(c, baud == 4800, rng, sent), 200, 0);
        auto tail = nxdntx::hangTime(5, 6);
        sym.insert(sym.end(), tail.begin(), tail.end());
        nxdntx::randomSymbols(sym, baud, rng);
        listen(d, discriminator(sym, baud, 0.01f), h);
        int starts = 0, ends = 0;
        for (auto& e : h.ev) { starts += e.kind == NxdnDecoder::Event::VoiceStart; ends += e.kind == NxdnDecoder::Event::VoiceEnd; }
        CHECK(idleEvents == 0 && starts == 1 && ends == 1 && same(h.frames, sent) == (int)sent.size() && h.frames.size() == sent.size(),
              "%s: 6 IDLE-Rahmen der Haltezeit -> %zu Ereignisse; Gespräch mit 3 x TX_REL und Haltezeit danach -> %d Beginn, %d Ende, %d von %zu AMBE-Rahmen",
              baud == 2400 ? "NXDN48" : "NXDN96", idleEvents, starts, ends, same(h.frames, sent), sent.size());
    }
    // Transmissions one after the other on a repeater, without TX_REL: nothing of one carries over to
    // the next. (1) clear, hang time, encrypted without header: the second plays nothing; (2) encrypted,
    // hang time, clear without header: the second plays once its VCALL is known and is not shown as
    // encrypted; (3) clear, then at once an encrypted one with header (another VCALL): two calls;
    // (4) a repeater that keys IDLE on and on after a call: the call ends with the first IDLE frames.
    for (int baud : {2400, 4800}) {
        const bool n96 = baud == 4800;
        const char* rate = n96 ? "NXDN96" : "NXDN48";
        auto run = [&](const nxdntx::Call& a, const nxdntx::Call& b, int hang, std::vector<Frame>& sa, std::vector<Frame>& sb, Heard& h) {
            auto sym = withGaps(nxdntx::call(a, n96, rng, sa), 200, 0);
            auto idle = nxdntx::hangTime(a.ran, hang);
            sym.insert(sym.end(), idle.begin(), idle.end());
            auto second = nxdntx::call(b, n96, rng, sb);
            sym.insert(sym.end(), second.begin(), second.end());
            nxdntx::randomSymbols(sym, baud, rng);
            NxdnDecoder d;
            d.setRate(baud);
            listen(d, discriminator(sym, baud, 0.01f), h);
        };
        auto starts = [](const Heard& h) { std::vector<NxdnDecoder::Event> v; for (auto& e : h.ev) if (e.kind == NxdnDecoder::Event::VoiceStart) v.push_back(e); return v; };
        auto lastOf = [](const Heard& h, uint32_t src) { NxdnDecoder::Event r{NxdnDecoder::Event::Header}; for (auto& e : h.ev) if (e.src == src) r = e; return r; };
        nxdntx::Call clear, enc;
        clear.release = false; clear.src = 1111; clear.dst = 11; clear.mode = n96 ? 2 : 0;
        enc.release = false; enc.src = 2222; enc.dst = 22; enc.cipher = 2; enc.mode = n96 ? 2 : 0;
        {
            nxdntx::Call b = enc;
            b.header = false;
            std::vector<Frame> sa, sb;
            Heard h;
            run(clear, b, 6, sa, sb, h);
            const auto e2 = lastOf(h, 2222);
            CHECK(h.frames == sa && starts(h).size() == 2 && e2.encrypted && !lastOf(h, 1111).encrypted,
                  "%s klar, Haltezeit, verschlüsselt ohne Kopf: %zu von %zu Rahmen des ersten, %zu ausgegeben, 2. verschlüsselt %s, %zu Gespräche",
                  rate, sa.size(), sa.size(), h.frames.size(), e2.encrypted ? "ja" : "nein", starts(h).size());
        }
        {
            nxdntx::Call b = clear;
            b.header = false;
            std::vector<Frame> sa, sb;
            Heard h;
            run(enc, b, 6, sa, sb, h);
            const auto e2 = lastOf(h, 1111);
            CHECK(h.frames == sb && starts(h).size() == 2 && !e2.encrypted && e2.kind == NxdnDecoder::Event::VoiceEnd,
                  "%s verschlüsselt, Haltezeit, klar ohne Kopf: %d von %zu Rahmen des zweiten bitgenau (%zu ausgegeben), 2. verschlüsselt %s",
                  rate, same(h.frames, sb), sb.size(), h.frames.size(), e2.encrypted ? "ja" : "nein");
        }
        {
            std::vector<Frame> sa, sb;
            Heard h;
            run(clear, enc, 0, sa, sb, h);
            const auto st = starts(h);
            CHECK(h.frames == sa && st.size() == 2 && lastOf(h, 2222).encrypted && !lastOf(h, 1111).encrypted,
                  "%s klar, sofort verschlüsselt mit Kopf (anderer VCALL): %zu Gespräche, %zu von %zu Rahmen (nur die des ersten)",
                  rate, st.size(), h.frames.size(), sa.size());
        }
        {
            std::vector<Frame> sa;
            auto sym = withGaps(nxdntx::call(clear, n96, rng, sa), 200, 0);
            auto idle = nxdntx::hangTime(clear.ran, 60);  // the repeater keys on: no end by silence
            sym.insert(sym.end(), idle.begin(), idle.end());
            NxdnDecoder d;
            d.setRate(baud);
            Heard h;
            auto x = discriminator(sym, baud, 0.01f);
            const size_t callEnd = (sym.size() - idle.size()) * 48000 / (size_t)baud;
            Heard during;
            listen(d, std::vector<float>(x.begin(), x.begin() + (long)(callEnd + 3 * 192 * 48000 / baud)), during);
            listen(d, std::vector<float>(x.begin() + (long)(callEnd + 3 * 192 * 48000 / baud), x.end()), h);
            const bool ended = !during.ev.empty() && during.ev.back().kind == NxdnDecoder::Event::VoiceEnd;
            CHECK(ended && h.ev.empty() && during.frames == sa, "%s Gespräch ohne TX_REL, danach 60 IDLE-Rahmen: Ende nach höchstens 3 IDLE-Rahmen %s, danach %zu Ereignisse",
                  rate, ended ? "ja" : "nein", h.ev.size());
        }
    }
    // late entry in the middle of a superframe (the first two frames missed) into a DES call (NXDN48
    // and NXDN96 with EFR): the cipher type comes with the next whole SACCH
    // superframe; until then the voice is held, then dropped: not one frame reaches the codec
    for (int baud : {2400, 4800}) {
        nxdntx::Call c;
        c.header = false;
        c.release = false;
        c.superframes = 4;
        c.cipher = 2;
        if (baud == 4800) c.mode = 3;
        std::vector<Frame> sent;
        auto call = nxdntx::call(c, false, rng, sent);
        call.erase(call.begin(), call.begin() + 2 * 192);
        auto sym = withGaps(call, 200, baud);
        NxdnDecoder d;
        d.setRate(baud);
        Heard h;
        listen(d, discriminator(sym, baud, 0.01f), h);
        const Summary s = sum(h.ev);
        CHECK(s.calls == 1 && s.enc && s.efr == (baud == 4800) && h.frames.empty() && h.full.empty() && s.src == 1234,
              "Späteinstieg mitten im Superrahmen, %s verschlüsselt (DES): erkannt %s, %zu Sprachrahmen ausgegeben",
              baud == 2400 ? "NXDN48" : "NXDN96 mit EFR", s.enc ? "ja" : "nein", h.frames.size() + h.full.size());
    }
    // the same into a clear call: the frames held until VCALL came are played then, in order (all
    // that fit the hold of 16 frames: the newest)
    {
        nxdntx::Call c;
        c.header = false;
        c.superframes = 4;
        std::vector<Frame> sent;
        auto call = nxdntx::call(c, false, rng, sent);
        call.erase(call.begin(), call.begin() + 2 * 192);
        sent.erase(sent.begin(), sent.begin() + 8);
        auto sym = withGaps(call, 200, 2400);
        NxdnDecoder d;
        Heard h;
        listen(d, discriminator(sym, 2400, 0.01f), h);
        // 6 frames before VCALL (2 of this superframe, 4 of the next): 24 VCHs, the oldest 8 dropped
        const std::vector<Frame> want(sent.begin() + 8, sent.end());
        CHECK(h.frames == want, "Späteinstieg mitten im Superrahmen, klar: %zu von %zu Sprachrahmen ausgegeben, die gehaltenen in der Reihenfolge (%d bitgenau)",
              h.frames.size(), sent.size(), same(h.frames, want));
    }
    // encrypted (DES), NXDN48 and NXDN96 with EFR: shown, no voice handed out
    for (int baud : {2400, 4800}) {
        nxdntx::Call c;
        c.cipher = 2;
        if (baud == 4800) c.mode = 3;
        std::vector<Frame> sent;
        auto sym = withGaps(nxdntx::call(c, false, rng, sent), 200, baud);
        NxdnDecoder d;
        d.setRate(baud);
        Heard h;
        listen(d, discriminator(sym, baud, 0.003f), h);
        const Summary s = sum(h.ev);
        CHECK(s.calls == 1 && s.enc && s.efr == (baud == 4800) && h.frames.empty() && h.full.empty() && s.src == 1234,
              "verschlüsselter Ruf (DES), %s: angezeigt %s, %zu Sprachrahmen ausgegeben", baud == 2400 ? "NXDN48" : "NXDN96 mit EFR", s.enc ? "ja" : "nein",
              h.frames.size() + h.full.size());
    }
    // control channel: SITE_INFO with a regional Location ID (category 10, system 1234, site 56)
    for (int baud : {2400, 4800}) {
        const uint32_t loc = 2u << 22 | 1234u << 8 | 56u;
        auto sym = withGaps(nxdntx::controlChannel(56 % 64, loc, 6), 100, 100);
        NxdnDecoder d;
        d.setRate(baud);
        Heard h;
        listen(d, discriminator(sym, baud, 0.01f, baud == 4800 ? -1.f : 1.f), h);
        NxdnDecoder::Site st;
        const bool got = d.site(&st);
        CHECK(got && st.category == 2 && st.system == 1234 && st.site == 56 && st.ran == 56 && st.sightings >= 5 && h.ev.empty() && d.syncs() >= 5,
              "%s Steuerkanal: Standort %s, Kategorie %d, System %u, Standort %u, RAN %d, %d mal, %lld geprüfte Rahmen, keine Rufe",
              baud == 4800 ? "NXDN96 (invertiert)" : "NXDN48", got ? "ja" : "nein", st.category, st.system, st.site, st.ran, st.sightings, (long long)d.syncs());
    }
    // a call cut off by retuning to another channel (half the spacing or more away: 3.125 kHz for
    // NXDN48, 6.25 kHz for NXDN96): its end is told, the next channel's call has nothing of it.
    // Fine tuning (less) keeps the call: what follows is taken as the same call going on.
    // (the cases added to the first one leave the random generator as they found it: the checks
    // that follow keep their signals)
    struct Retune { int baud; bool far; };
    auto keep = rng;
    for (const Retune& c : {Retune{2400, true}, Retune{2400, false}, Retune{4800, true}, Retune{4800, false}}) {
        const int baud = c.baud;
        const bool far = c.far;
        const int move = (baud == 4800 ? 6250 : 3125) - (far ? 0 : 1);
        nxdntx::Call a, b;
        a.src = 1111; a.dst = 11; a.ran = 3; a.release = false;
        b.src = 2222; b.dst = 22; b.ran = 4; b.header = false;
        std::vector<Frame> sent;
        auto sa = withGaps(nxdntx::call(a, baud == 4800, rng, sent), 200, 0);
        auto sb = withGaps(nxdntx::call(b, baud == 4800, rng, sent), 0, baud);
        NxdnDecoder d;
        d.setRate(baud);
        d.retuned(446100000);
        Heard ha, hb;
        listen(d, discriminator(sa, baud, 0.003f), ha);
        d.retuned(446100000 - move);
        hb.ev = d.poll();
        const size_t atRetune = hb.ev.size();
        listen(d, discriminator(sb, baud, 0.003f), hb);
        if (baud == 2400 && far) keep = rng;
        if (far) {
            const bool endA = !hb.ev.empty() && hb.ev.front().kind == NxdnDecoder::Event::VoiceEnd && hb.ev.front().src == 1111;
            bool clean = true;
            for (size_t i = endA ? 1 : 0; i < hb.ev.size(); i++) clean &= (hb.ev[i].src == 0 || hb.ev[i].src == 2222) && (hb.ev[i].ran == -1 || hb.ev[i].ran == 4);
            CHECK(endA && clean && sum(hb.ev).src == 2222, "%s, Kanalwechsel mitten im Gespräch (%d Hz): Ende gemeldet, danach nur Nummer und RAN des neuen Kanals",
                  baud == 4800 ? "NXDN96" : "NXDN48", move);
        } else {
            CHECK(sum(ha.ev).calls == 1 && !sum(ha.ev).ended && atRetune == 0, "%s, Feinabstimmung mitten im Gespräch (%d Hz): kein Ende beim Umstimmen (%zu Ereignisse)",
                  baud == 4800 ? "NXDN96" : "NXDN48", move, atRetune);
        }
    }
    rng = keep;
}

// NXDN96 with the full rate vocoder (EFR)
static int differing(const nxdntx::FullFrame& a, const nxdntx::FullFrame& b) {
    int n = 0;
    for (size_t r = 0; r < 8; r++) for (size_t c = 0; c < 23; c++) n += a[r][c] != b[r][c];
    return n;
}
static void fullRateTest() {
    const auto keep = rng;  // the checks that follow keep their signals
    // whole calls: polarity, late entry (from the middle of a superframe: the held frames too), FACCH1 in
    // either half; every frame bit-exact and in order, nothing to the half rate sink
    struct Case { const char* name; float sign; bool late, steal; };
    for (const Case& k : {Case{"normal", 1, false, false}, Case{"invertiert", -1, false, false}, Case{"Späteinstieg mitten im Superrahmen", 1, true, false},
                          Case{"FACCH1 in der zweiten und in der ersten Rahmenhälfte", 1, false, true}}) {
        nxdntx::Call c;
        c.mode = 3; c.superframes = 6; c.src = 4321; c.dst = 77; c.ran = 17; c.header = !k.late; c.steal = k.steal;
        std::vector<Frame> none;
        std::vector<nxdntx::FullFrame> sent;
        auto call = nxdntx::call(c, false, rng, none, &sent);
        if (k.late) {
            call.erase(call.begin(), call.begin() + 2 * 192);
            sent.erase(sent.begin(), sent.begin() + 4);
        }
        auto sym = withGaps(call, 200, 4800);
        NxdnDecoder d;
        d.setRate(4800);
        Heard h;
        listen(d, discriminator(sym, 4800, 0.01f, k.sign), h);
        const Summary s = sum(h.ev);
        CHECK(h.full == sent && h.frames.empty() && sent.size() >= 36 && s.calls == 1 && s.ended && s.efr && !s.enc && s.src == 4321 && s.dst == 77 && s.ran == 17,
              "NXDN96 EFR, %s: %zu von %zu Vollraten-Rahmen ausgegeben, bitgenau und in der Reihenfolge %s, %u -> TG %u, RAN %d", k.name, h.full.size(), sent.size(),
              h.full == sent ? "ja" : "nein", s.src, s.dst, s.ran);
    }
    // an EHR call right after an EFR one and the other way round, without a TX_REL between: each to its own sink
    for (bool fullFirst : {true, false}) {
        nxdntx::Call e, f;
        f.mode = 3; e.mode = 2;
        (fullFirst ? f : e).release = false;
        std::vector<Frame> se, none;
        std::vector<nxdntx::FullFrame> sf;
        auto a = nxdntx::call(f, false, rng, none, &sf), b = nxdntx::call(e, true, rng, se);
        if (!fullFirst) std::swap(a, b);
        a.insert(a.end(), b.begin(), b.end());
        NxdnDecoder d;
        d.setRate(4800);
        Heard h;
        listen(d, discriminator(withGaps(a, 200, 4800), 4800, 0.01f), h);
        CHECK(h.full == sf && h.frames == se && sum(h.ev).calls == 2, "NXDN96 %s: %zu von %zu EFR- und %zu von %zu EHR-Rahmen, %d Gespräche",
              fullFirst ? "EFR, sofort EHR" : "EHR, sofort EFR", h.full.size(), sf.size(), h.frames.size(), se.size(), sum(h.ev).calls);
    }
    // noise (share of the outer level): frames that arrive, their bit errors before and after mbelib's
    // FEC. Independent bit errors in 40000 of these frames leave: 0.32 % raw -> 0.03 %, 2.5 -> 0.7,
    // 4.6 -> 2.6, 7.9 -> 8.8 (the FEC fails as a whole beyond about 7 %); the bounds are above that
    printf("   NXDN96 EFR: Rauschen (Anteil der äußeren Stufe) -> Rahmen verloren, Bitfehler roh, nach der Fehlerkorrektur (88 Bits)\n");
    for (float share : {0.1f, 0.25f, 0.4f, 0.5f, 0.6f, 0.7f}) {
        nxdntx::Call c;
        c.mode = 3; c.superframes = 25;
        // real codewords, so that the FEC has something to correct: the four frames of 7.2.2 in turn
        std::vector<std::vector<int>> air;
        for (auto& v : kFullVectors) air.push_back(fullLevels(v));
        std::vector<Frame> none;
        auto sym = withGaps(nxdntx::call(c, false, rng, none, nullptr, &air), 200, 4800);
        NxdnDecoder d;
        d.setRate(4800);
        Heard h;
        listen(d, discriminator(sym, 4800, share * 0.24f), h);
        const int sentN = 25 * 8;
        std::vector<nxdntx::FullFrame> want;
        for (auto& l : air) {
            uint8_t q[72];
            for (int t = 0; t < 72; t++) q[t] = (uint8_t)(l[(size_t)t] == 3 ? 1 : l[(size_t)t] == 1 ? 0 : l[(size_t)t] == -1 ? 2 : 3);
            char f[8][23];
            NxdnDecoder::fullRate(q, f);
            nxdntx::FullFrame ff{};
            for (int r = 0; r < 8; r++) for (int j = 0; j < 23; j++) ff[(size_t)r][(size_t)j] = f[r][j];
            want.push_back(ff);
        }
        int raw = 0, after = 0;
        for (auto& g : h.full) {
            size_t best = 0;
            for (size_t i = 1; i < 4; i++) if (differing(g, want[i]) < differing(g, want[best])) best = i;
            raw += differing(g, want[best]);
            char f[8][23], b[88];
            for (int r = 0; r < 8; r++) for (int j = 0; j < 23; j++) f[r][j] = g[(size_t)r][(size_t)j];
            mbe_eccImbe7200x4400C0(f);
            mbe_demodulateImbe7200x4400Data(f);
            mbe_eccImbe7200x4400Data(f, b);
            for (int i = 0; i < 88; i++) { int x; sscanf(kFullVectors[best].data + i / 4, "%1x", &x); after += b[i] != ((x >> (3 - i % 4)) & 1); }
        }
        const double n = std::max<size_t>(1, h.full.size());
        const double lost = 100.0 * (sentN - (int)h.full.size()) / sentN, rawPct = 100 * raw / n / 144, afterPct = 100 * after / n / 88;
        const std::string line = "Rauschen %.2f: %.1f %% verloren, %.2f %% roh, %.2f %% nach der Korrektur";
        if (share <= 0.25f) CHECK(lost == 0 && afterPct <= 0.1, line.c_str(), share, lost, rawPct, afterPct);
        else if (share <= 0.5f) CHECK(lost <= 5 && afterPct < rawPct && afterPct <= 5, line.c_str(), share, lost, rawPct, afterPct);
        else printf(("        " + line + "\n").c_str(), share, lost, rawPct, afterPct);
    }
    // the test tone and the silence of 7.2.2 sent as a call and synthesised: mbelib gives a tone of
    // 1011 Hz, and silence far below it
    double rms[2] = {0, 0};
    for (int k = 0; k < 2; k++) {
        nxdntx::Call c;
        c.mode = 3; c.superframes = 12;
        const std::vector<std::vector<int>> air = {fullLevels(kFullVectors[2 * k]), fullLevels(kFullVectors[2 * k + 1])};
        std::vector<Frame> none;
        NxdnDecoder d;
        d.setRate(4800);
        Heard h;
        listen(d, discriminator(withGaps(nxdntx::call(c, false, rng, none, nullptr, &air), 200, 4800), 4800, 0.01f), h);
        mbe_parms cur, prev, enh;
        mbe_initMbeParms(&cur, &prev, &enh);
        std::vector<float> pcm;
        for (auto& g : h.full) {
            char f[8][23], b[88], str[128] = {0};
            for (int r = 0; r < 8; r++) for (int j = 0; j < 23; j++) f[r][j] = g[(size_t)r][(size_t)j];
            int e1 = 0, e2 = 0;
            float o[160];
            mbe_processImbe7200x4400Framef(o, &e1, &e2, str, f, b, &cur, &prev, &enh, 3);
            pcm.insert(pcm.end(), o, o + 160);
        }
        double best = 0;
        int hz = 0;
        if (pcm.size() > 1600) pcm.erase(pcm.begin(), pcm.begin() + 1600);
        for (int f = 200; f <= 3800; f += 2) {
            double a = 0, b = 0;
            for (size_t i = 0; i < pcm.size(); i++) { a += pcm[i] * cos(2 * M_PI * f * (double)i / 8000); b += pcm[i] * sin(2 * M_PI * f * (double)i / 8000); }
            if (a * a + b * b > best) { best = a * a + b * b; hz = f; }
        }
        for (float v : pcm) rms[k] += v * v;
        rms[k] = std::sqrt(rms[k] / (double)std::max<size_t>(1, pcm.size()));
        if (k == 0) CHECK(h.full.size() == 96 && std::abs(hz - 1011) <= 10, "Prüfton aus 7.2.2 gesendet, empfangen und mit mbelib erzeugt: %zu Rahmen, stärkster Ton %d Hz (verlangt 1011)", h.full.size(), hz);
        else CHECK(h.full.size() == 96 && rms[1] < rms[0] / 300, "Stille aus 7.2.2 ebenso: %zu Rahmen, %.0f dB unter dem Prüfton", h.full.size(), 20 * log10(rms[0] / std::max(1e-9, rms[1])));
    }
    rng = keep;
}

// Other signals, 60 s each, into both decoders: noise, random 4FSK at both rates, a two-level 4800
// bit/s signal; and each rate's NXDN into the other rate's decoder. No call, no voice, no counted frame.
static void falseTest() {
    struct Case { std::string name; std::vector<float> x; };
    std::vector<Case> cases;
    {
        std::normal_distribution<float> nd(0, 0.1f);
        std::vector<float> x(60 * 48000);
        for (auto& v : x) v = nd(rng);
        cases.push_back({"Rauschen", x});
    }
    for (int baud : {2400, 4800}) {
        std::vector<int> sym;
        nxdntx::randomSymbols(sym, 60 * baud, rng);
        cases.push_back({std::string("4FSK Zufall ") + (baud == 2400 ? "2400" : "4800") + " Bd", discriminator(sym, baud, 0.003f)});
    }
    {
        std::vector<float> x;
        std::normal_distribution<float> nd(0, 0.003f);
        float y = 0;
        for (int b = 0; b < 60 * 4800; b++) {
            const float level = (rng() & 1) ? 0.105f : -0.105f;
            for (int k = 0; k < 10; k++) { y += 0.35f * (level - y); x.push_back(y + nd(rng)); }
        }
        cases.push_back({"zweistufig 4800 bit/s (wie D-STAR)", x});
    }
    for (auto& c : cases) {
        for (int baud : {2400, 4800}) {
            NxdnDecoder d;
            d.setRate(baud);
            Heard h;
            listen(d, c.x, h);
            CHECK(h.ev.empty() && h.frames.empty() && d.syncs() == 0, "%s, 60 s, Decoder %s: %zu Ereignisse, %zu Sprachrahmen, %lld geprüfte Rahmen",
                  c.name.c_str(), baud == 2400 ? "NXDN48" : "NXDN96", h.ev.size(), h.frames.size(), (long long)d.syncs());
        }
    }
    for (int baud : {2400, 4800}) {
        nxdntx::Call c;
        c.superframes = 20;
        std::vector<Frame> sent;
        auto sym = withGaps(nxdntx::call(c, baud == 4800, rng, sent), 100, 100);
        NxdnDecoder d;
        d.setRate(baud == 2400 ? 4800 : 2400);
        Heard h;
        listen(d, discriminator(sym, baud, 0.003f), h);
        CHECK(h.ev.empty() && h.frames.empty() && d.syncs() == 0, "%s-Signal in den Decoder der anderen Rate: %zu Ereignisse, %zu Sprachrahmen",
              baud == 2400 ? "NXDN48" : "NXDN96", h.ev.size(), h.frames.size());
    }
}

// The transmitter's symbol clock off by +-100 ppm over a long call (NXDN48 20 superframes, 6.4 s): the
// timing follows the frames, every voice frame arrives bit-exact
static void clockTest() {
    for (int baud : {2400, 4800}) {
        for (int ppm : {100, -100}) {
            nxdntx::Call c;
            c.superframes = 20;
            c.mode = baud == 4800 ? 2 : 0;
            std::vector<Frame> sent;
            auto sym = withGaps(nxdntx::call(c, baud == 4800, rng, sent), 200, baud);
            std::normal_distribution<float> nd(0, 0.01f);
            std::vector<float> x;
            // samples at 48 kHz of a signal whose symbols are (1 + ppm) as long
            for (double d : nxdntx::deviation(sym, 48000 * (1 + ppm * 1e-6), baud, baud == 2400 ? 350 : 800)) x.push_back((float)(d / 10000) + nd(rng));
            NxdnDecoder d;
            d.setRate(baud);
            Heard h;
            listen(d, x, h);
            const Summary s = sum(h.ev);
            CHECK(same(h.frames, sent) == (int)sent.size() && h.frames.size() == sent.size() && s.calls == 1 && s.ended,
                  "%s, Sendertakt %+d ppm, %zu Sprachrahmen: %d bitgenau, %zu ausgegeben", baud == 2400 ? "NXDN48" : "NXDN96", ppm, sent.size(),
                  same(h.frames, sent), h.frames.size());
        }
    }
}

// Recordings of the other test transmitters (float32 discriminator samples at 48 kHz: DMR from
// tests/dmr/dmr_test --samples, dPMR from tests/dpmr/dpmr_test --samples) into both NXDN decoders:
// no counted frame, no call, no voice
static void recordingsTest(int n, char** files) {
    for (int i = 0; i < n; i++) {
        FILE* f = fopen(files[i], "rb");
        std::vector<float> x;
        if (f) {
            float b[4096];
            size_t k;
            while ((k = fread(b, sizeof(float), 4096, f)) > 0) x.insert(x.end(), b, b + k);
            fclose(f);
        }
        const char* name = strrchr(files[i], '/') ? strrchr(files[i], '/') + 1 : files[i];
        for (int baud : {2400, 4800}) {
            NxdnDecoder d;
            d.setRate(baud);
            Heard h;
            listen(d, x, h);
            CHECK(x.size() > 48000 && h.ev.empty() && h.frames.empty() && d.syncs() == 0, "%s (%.1f s) in den Decoder %s: %zu Ereignisse, %zu Sprachrahmen, %lld geprüfte Rahmen",
                  name, x.size() / 48000.0, baud == 2400 ? "NXDN48" : "NXDN96", h.ev.size(), h.frames.size(), (long long)d.syncs());
        }
    }
}

// A call long after the decoder was switched on: after 2^25 and 2^27 samples and across 2^31 and
// 2^32 (positions are int64_t throughout). run_all.sh builds this once more with the sanitizers on
// (nxdn_test --wrap).
static void wrapTest() {
    for (int e : {25, 27, 31, 32}) {
        for (int baud : {2400, 4800}) {
            const int64_t limit = (int64_t)1 << e;
            nxdntx::Call c;
            c.mode = baud == 4800 ? 2 : 0;
            std::vector<Frame> sent;
            auto sym = withGaps(nxdntx::call(c, baud == 4800, rng, sent), 200, baud);
            auto x = discriminator(sym, baud, 0.003f);
            NxdnDecoder d;
            d.setRate(baud);
            d.skipForTest(limit - (int64_t)x.size() / 2);
            Heard h;
            listen(d, x, h);
            const Summary s = sum(h.ev);
            CHECK(h.frames == sent && s.calls == 1 && s.ended && s.src == 1234 && s.dst == 56,
                  "%s, Zähler über 2^%d Abtastwerte: %d von %zu AMBE-Rahmen bitgenau, %u -> %u", baud == 2400 ? "NXDN48" : "NXDN96", e,
                  same(h.frames, sent), sent.size(), s.src, s.dst);
        }
    }
}

// ---------------------------------------------------------------- the whole receiver

// u8 I/Q at 1.92 MS/s, the station `off` from the stick centre and `ferr` off its channel, through
// AnalogRx NFM with the app's automatic filter (NXDN48 8 kHz, NXDN96 12.5 kHz) to the decoder
static bool receiver(int baud, double ferr, float noise, bool print) {
    const double fs = 1920000, off = -180000;
    nxdntx::Call c;
    c.ran = 9; c.src = 300; c.dst = 7; c.superframes = 4; c.mode = baud == 4800 ? 2 : 0;
    std::vector<Frame> sent;
    auto sym = withGaps(nxdntx::call(c, baud == 4800, rng, sent), 200, baud);
    const std::vector<double> dev = nxdntx::deviation(sym, fs, baud, baud == 2400 ? 350 : 800);
    std::normal_distribution<float> nd(0, noise);
    std::vector<uint8_t> cu8(2 * dev.size());
    double ph = 0;
    for (size_t i = 0; i < dev.size(); i++) {
        ph += 2 * M_PI * (off + ferr + dev[i]) / fs;
        cu8[2 * i] = (uint8_t)std::clamp((int)lrint(127.4 + 100 * (0.5 * cos(ph) + nd(rng))), 0, 255);
        cu8[2 * i + 1] = (uint8_t)std::clamp((int)lrint(127.4 + 100 * (0.5 * sin(ph) + nd(rng))), 0, 255);
    }
    AudioOut ao;
    AnalogRx rx(ao);
    rx.setOffset(off);
    rx.setDemod(Demod::NFM, baud == 2400 ? 8000 : 12500);
    rx.setSquelch(-200);
    std::vector<Frame> got;
    rx.nxdn.setVoiceSink([&](int, const char f[4][24]) { Frame x{}; for (int r = 0; r < 4; r++) for (int k = 0; k < 24; k++) x[r][k] = f[r][k]; got.push_back(x); });
    rx.setNxdnDecoder(baud);
    std::vector<NxdnDecoder::Event> ev;
    for (size_t i = 0; i < cu8.size(); i += 65536) {
        rx.onSamples(cu8.data() + i, std::min<size_t>(65536, cu8.size() - i));
        for (auto& e : rx.nxdn.poll()) ev.push_back(e);
    }
    const Summary s = sum(ev);
    const int exact = same(got, sent);
    const bool ok = exact == (int)sent.size() && got.size() == sent.size() && s.calls == 1 && s.ended && s.src == 300 && s.dst == 7 && s.ran == 9;
    if (print)
        CHECK(ok, "%s, Rauschen %.3f, Ablage %+.0f Hz: %d von %zu AMBE-Rahmen bitgenau (%zu empfangen), %u -> TG %u, RAN %d, Ende %s",
              baud == 2400 ? "NXDN48" : "NXDN96", noise, ferr, exact, sent.size(), got.size(), s.src, s.dst, s.ran, s.ended ? "ja" : "nein");
    // the carrier's offset as the decoder measures it at its syncs (the free channel search lists it)
    const float dcHz = rx.nxdn.syncDc() * 10000.f;
    if (print && ok)
        CHECK(std::fabs(dcHz - ferr) <= 150, "%s, Ablage %+.0f Hz: der Decoder misst %+.0f Hz (freie Kanalsuche)", baud == 2400 ? "NXDN48" : "NXDN96", ferr, dcHz);
    return ok;
}

// Usage: nxdn_test [DMR and dPMR recordings, .f32]   nxdn_test --wrap
int main(int argc, char** argv) {
    if (argc == 2 && std::string(argv[1]) == "--wrap") {
        wrapTest();
        printf(fails ? "NXDN TEST FAILED (%d)\n" : "nxdn --wrap: all checks passed\n", fails);
        return fails ? 1 : 0;
    }
    constantsTest();
    vocoderTest();
    fullVocoderTest();
    recordingsTest(argc - 1, argv + 1);
    decodeTest();
    fullRateTest();
    clockTest();
    falseTest();
    wrapTest();
    for (int baud : {2400, 4800}) {
        receiver(baud, 0, 0.005f, true);
        receiver(baud, baud == 2400 ? 300 : -600, 0.06f, true);
    }
    // frequency tolerance: how far off its channel a station may be with the automatic filter
    for (int baud : {2400, 4800}) {
        const int need = baud == 2400 ? 1000 : 1500;  // within these all must decode
        std::string line;
        int lo = 0, hi = 0;
        for (int f = 250; f <= 3000; f += 250) { if (!receiver(baud, f, 0.005f, false)) break; hi = f; }
        for (int f = 250; f <= 3000; f += 250) { if (!receiver(baud, -f, 0.005f, false)) break; lo = f; }
        CHECK(hi >= need && lo >= need, "%s Frequenzablage: alle Rahmen bitgenau von -%d bis +%d Hz (verlangt +-%d Hz)",
              baud == 2400 ? "NXDN48 (Filter 8 kHz)" : "NXDN96 (Filter 12,5 kHz)", lo, hi, need);
    }
    printf(fails ? "NXDN TEST FAILED (%d)\n" : "nxdn: all checks passed\n", fails);
    return fails ? 1 : 0;
}
