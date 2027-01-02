// SPDX-License-Identifier: GPL-2.0-or-later
// The error correction and framing that DVB-S2 (EN 302 307-1) and DVB-T2 (EN 302 755) share, kept
// free of anything of the modulation so that both receivers can use it:
//   LdpcCode / LdpcDecoder   the LDPC codes of both standards (the address tables are those of
//                            third_party/xdsopl-ldpc), layered offset min-sum on 8-bit values, the
//                            360 checks of a layer side by side
//   BchCode                  the outer BCH codes over GF(2^16) and GF(2^14), t = 8, 10 or 12
//   bbScramble               the baseband scrambler
//   BbDeframer               BBFRAMEs (BBHEADER, user packets with their CRC-8, deleted null
//                            packets, ISSY) back to the transport stream
// And what DVB-S (EN 300 421) and DVB-T (EN 300 744) share:
//   Viterbi, punctured       the K = 7 code 171/133 with the rates 1/2 to 7/8
//   DvbSOuter                Forney deinterleaver, RS(204,188), energy dispersal -> TS packets
#pragma once
#include <array>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace dvb {

// Code rates by index; the same numbers are shown and carried through JNI.
enum Rate : int { R1_4 = 0, R1_3, R2_5, R1_2, R3_5, R2_3, R3_4, R4_5, R5_6, R8_9, R9_10, R7_8, kRates };
const char* rateName(int r);

class LdpcCode {
public:
    static constexpr int kPar = 360, kStride = 384;  // checks in parallel, and with room for whole SIMD registers
    struct Edge {
        uint16_t group;   // of 360 bits
        uint16_t shift;   // check t takes bit (t - shift) mod 360 of the group
        bool shared;      // the group is in this layer more than once
        bool wrap;        // the staircase's first check: no bit behind check 0
    };
    int n = 0, k = 0, q = 0;
    std::vector<std::vector<Edge>> layers;
    int edges = 0;
    // The code of DVB-S2 (t2 = false) or DVB-T2; nullptr when the standard has no such code.
    // The normal and short codes both standards have in common are the same object.
    static const LdpcCode* get(bool shortFrame, int rate, bool t2 = false);
    // systematic encoder (tests), info[k] one bit per byte -> out[n]
    void encode(const uint8_t* info, uint8_t* out) const;
};

class LdpcDecoder {
public:
    // llr[n] in transmission order after the bit deinterleaver, positive = 0; bits[n] one per byte.
    // Returns the iterations used, or -1 when no codeword was reached (bits then hold the best guess).
    int decode(const LdpcCode& c, const int8_t* llr, uint8_t* bits, int maxIter);
private:
    std::vector<int8_t> l_, r_, v_;
};

class BchCode {
public:
    // m = 16 (normal frames) or 14 (short), t errors, n = the LDPC code's k
    BchCode(int m, int t, int n);
    int n() const { return n_; }
    int k() const { return n_ - m_ * t_; }
    // corrects bits[n] in place: number of errors corrected, -1 = too many
    int decode(uint8_t* bits) const;
    void encode(uint8_t* bits) const;  // bits[k] -> parity behind it (tests)
    static const BchCode* get(bool shortFrame, int rate, bool t2 = false);
private:
    void remainder(const uint8_t* bits, int len, uint64_t rem[3]) const;
    int m_, t_, n_, deg_;
    std::vector<uint16_t> exp_, log_;
    std::vector<uint8_t> g_;                       // generator, g_[i] = coefficient of x^i
    std::vector<std::array<uint64_t, 3>> table_;   // byte-wise division
};

// bits[len], one per byte, from the start of a BBFRAME
void bbScramble(uint8_t* bits, int len);
uint8_t crc8(const uint8_t* p, size_t n);  // EN 302 307-1, 5.1.4, over bytes

// One BBFRAME after another in; TS packets of 188 bytes out.
class BbDeframer {
public:
    struct Info {
        bool valid = false;      // a header with a good CRC was seen
        bool ts = false;         // transport stream (else: generic stream, not handled)
        bool single = true, ccm = true, issy = false, npd = false;
        int rolloff = -1;        // hundredths, -1 reserved
        int isi = 0;             // input stream (several streams)
        int upl = 0;
    };
    std::function<void(const uint8_t* pkt, bool bad)> onPacket;
    // kbch bits, descrambled, one per byte. false: the header's CRC was wrong.
    bool frame(const uint8_t* bits, int kbch);
    void reset();
    void lost() { have_ = 0; synced_ = false; }  // a frame is missing
    const Info& info() const { return info_; }
    uint64_t crcErrors() const { return crcErr_; }
    // several streams on one carrier: the one to follow (-1: the first seen)
    void setIsi(int isi) { wantIsi_ = isi; }
private:
    void upEnd();
    Info info_;
    int wantIsi_ = -1, gotIsi_ = -1;
    std::vector<uint8_t> up_;
    size_t have_ = 0;
    bool synced_ = false;
    uint8_t prevCrc_ = 0;
    bool crcKnown_ = false;
    uint64_t crcErr_ = 0;
    std::vector<uint8_t> bytes_;
};

// ---- DVB-S / DVB-T -------------------------------------------------------------------------------

// The puncturing of a rate n/(n+1): which of X and Y of each input bit are sent, in sending order.
struct Puncture {
    int n;             // input bits per period
    int out;           // coded bits per period
    int pos[8];        // coded bit i of the period is mother code bit pos[i] (2 * input + (0: X, 1: Y))
};
const Puncture& puncture(int rate);  // R1_2, R2_3, R3_4, R5_6, R7_8

// Soft decision Viterbi decoder of the K = 7 code (X = 171, Y = 133 octal), continuous.
class Viterbi {
public:
    Viterbi() { reset(); }
    void reset();
    // n pairs of mother code values (0 = sure 0, 255 = sure 1, 128 = punctured or unknown) ->
    // appends decoded bits, delayed by the traceback
    void decode(const uint8_t* xy, size_t n, std::vector<uint8_t>& bits);
    static uint8_t parity(unsigned v) { return (uint8_t)__builtin_parity(v); }
    static constexpr unsigned kX = 0171, kY = 0133;  // the newest bit in the highest place
private:
    static constexpr int kBlock = 512, kTrace = 160;
    alignas(32) uint8_t m_[64];
    std::vector<uint8_t> dec_;   // decisions, a byte per state
    size_t fill_ = 0;
};

// Decoded bits of DVB-S (or bytes, DVB-T) to TS packets.
class DvbSOuter {
public:
    std::function<void(const uint8_t* pkt, bool bad)> onPacket;
    void reset();
    void bits(const uint8_t* b, size_t n);
    void byte(uint8_t v);
    bool locked() const { return lock_ > 0; }
    // of the packets since the last call: bytes corrected, packets, packets not correctable
    void counts(uint64_t out[3]) const { for (int i = 0; i < 3; i++) out[i] = cnt_[i]; }
private:
    void packet(const uint8_t* p204);
    // bit alignment on the sync bytes
    uint8_t sh_ = 0, inv_ = 0;
    int nbit_ = 0;
    std::vector<uint8_t> hist_;   // search: bits seen
    int lock_ = 0, pos_ = 0, miss_ = 0;
    // Forney deinterleaver
    std::array<std::vector<uint8_t>, 12> fifo_;
    std::array<size_t, 12> fp_{};
    int branch_ = 0;
    uint8_t buf_[204];
    int nbuf_ = 0, group_ = -1, warm_ = 0;
    uint64_t cnt_[3] = {0, 0, 0};
};

// RS(204,188), shortened from (255,239), t = 8, over 0x11d: errors corrected or -1
int rs204Decode(uint8_t* p);
void rs204Encode(uint8_t* p);  // p[188] -> 16 parity bytes behind it (tests)

}  // namespace dvb
