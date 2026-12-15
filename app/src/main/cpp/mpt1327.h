#pragma once
// MPT1327 control channel display: recognises an MPT1327 trunked radio channel by its 1200 bit/s
// FFSK signalling and reads only what tells the channel apart: whether it is a control channel, the
// system identity code it broadcasts and how many codewords of each message type it carries.
// Own implementation after MPT 1327 (1997 issue), "A Signalling Standard for Trunked Private Land
// Mobile Radio Systems":
//   3.1   FFSK at 1200 bit/s (MPT 1317 tones: 1200 Hz = binary one, 1800 Hz = binary zero),
//         preamble of bit reversals ending with a zero;
//   3.2.1 codeword synchronisation SYNC 1100 0100 1101 0111 (control channel) and SYNT, its
//         complement (traffic and standard data channels);
//   3.2.2 64-bit codewords, bit 1 sent first: A (1 address, 0 data), 47 information bits, 16 check bits;
//   3.2.3 the first 15 check bits from the (63,48) cyclic code X^15+X^14+X^13+X^11+X^4+X^2+1 with
//         codeword bit 63 inverted, bit 64 even parity over the whole codeword;
//   3.3.3 forward control channel: slots of two codewords, a Control Channel System Codeword
//         (CCSC) and an address codeword, data codewords may displace both;
//   5.1   CCSC/DCSC: 0, SYS (15 bits), completion sequence (16), preamble 1010...10 (16) and check
//         bits that equal SYNC (SYNT for the data channel system codeword DCSC), so the last 32 bits
//         of a system codeword are the preamble and synchronisation of the next address codeword;
//   5.2-5.8 address codewords: bit 22 0 = GTC, else CAT (bits 23-25), TYPE and FUNC (bits 26-30).
//
// Scope, enforced by the structure of codeword(): a codeword is used only after its check bits and
// parity are right; a bad one is counted and dropped. Of an address codeword only bit 22, CAT, TYPE
// and FUNC are read (the message type); the prefix, idents, channel numbers and all other fields,
// and every data codeword other than a system codeword, are never read. Of a system codeword only
// SYS is read.
#include <chrono>
#include <complex>
#include <cstdint>
#include <mutex>
#include <vector>

class Mpt1327Decoder {
public:
    using cf = std::complex<float>;
    static constexpr int kRate = 48000;     // input: complex channel samples or FM audio
    static constexpr int kBitRate = 1200;
    static constexpr int kInnerRate = 12000;
    static constexpr int kSpb = kInnerRate / kBitRate;  // samples per bit after the decimation
    static constexpr uint16_t kSync = 0xC4D7, kSynt = 0x3B28, kPreamble = 0xAAAA;
    static constexpr int kMaxBadRun = 3;    // bad codewords in a row that end the lock
    static constexpr int kMaxNoSystem = 8;  // codewords without a CCSC that end the lock (2 may be displaced)
    static constexpr int kStallMs = 1000;   // no samples for this long (the stick stalled): not locked

    // message types of address codewords (MPT 1327 5.3)
    enum Msg {
        MsgGtc,          // go to channel
        MsgAloha,        // CAT 000 TYPE 00
        MsgAck,          // CAT 000 TYPE 01
        MsgAhoy,         // CAT 000 TYPE 10: ahoys from the TSC, requests from radio units
        MsgMark, MsgMaint, MsgClear, MsgMove, MsgBcast,  // CAT 000 TYPE 11 FUNC 0-4
        MsgMiscReserved, // CAT 000 TYPE 11 FUNC 5-7
        MsgSingle,       // CAT 001 TYPE 0: single address messages
        MsgShortData,    // CAT 001 TYPE 1: HEAD
        MsgStandardData, // CAT 010 and 101
        MsgSpare,        // CAT 011, 100 (spare), 110, 111 (reserved)
        MsgCount
    };
    enum Channel { ChannelNone, ChannelControl, ChannelTraffic };

    struct Stats {
        bool locked = false;              // on the slot structure of a control channel, a CCSC confirmed it
        int channel = ChannelNone;        // kind of the last synchronisation: SYNC (control) or SYNT
        int sys = -1;                     // system identity code, the same twice in a row; -1 none yet
        long long syncs = 0;              // codeword synchronisations found
        long long good = 0, bad = 0;      // codewords with right / wrong check bits
        long long systemCodewords = 0;    // CCSC and DCSC
        long long dataCodewords = 0;      // other data codewords (not read)
        long long msg[MsgCount] = {};     // address codewords by message type
    };

    Mpt1327Decoder();
    void reset();
    // complex channel samples at kRate (NFM channel filter); FM-demodulated here
    void feed(const cf* x, size_t n);
    // FM-demodulated audio at kRate (any scale)
    void feedAudio(const float* x, size_t n);
    // the state after the last block; a lock is not reported once no samples came for kStallMs
    Stats stats() const;

    // ---- building blocks, public for the host test; codeword bit 1 is bit 63 of the uint64 ----
    static uint16_t checkBits(uint64_t info48);  // 16 check bits (3.2.3) of the 48 information bits
    static bool codewordOk(uint64_t cw);
    static bool isAddress(uint64_t cw) { return (cw >> 63) & 1; }
    static int messageType(uint64_t cw);         // Msg of an address codeword
    // SYS of a system codeword (CCSC when sync is kSync, DCSC when kSynt), -1 if cw is none
    static int systemIdentity(uint64_t cw, uint16_t sync);

private:
    void audio(float a);
    void inner(float a);
    void codeword(uint64_t cw);
    void systemCodeword(uint64_t cw, uint16_t sync);
    void unlock();
    float softAt(long long s) const { return soft_[(size_t)s & kMask]; }

    static constexpr size_t kRing = 1024, kMask = kRing - 1;
    // FM discriminator
    cf prev_{1, 0};
    // 48 kHz -> 12 kHz
    std::vector<float> hDec_, histDec_;
    int posDec_ = 0, phaseDec_ = 0;
    float dcIn_ = 0, dcOut_ = 0;
    // tone discriminator around 1500 Hz
    std::vector<float> hLp_;
    std::vector<cf> histLp_;
    int posLp_ = 0;
    cf prevZ_{1, 0};
    float box_[kSpb] = {};
    float boxSum_ = 0;
    long long n_ = 0;                       // samples at kInnerRate
    std::vector<float> soft_;               // one-bit integrals, > 0 = binary one (ring)
    uint64_t reg_[kSpb] = {};               // hard bits per sampling phase (search)
    // search
    long long candAt_ = -1;                 // sample of the best synchronisation candidate, -1 none
    long long candDeadline_ = 0;            // decided one bit period after the first candidate
    float candScore_ = 0;
    uint16_t candSync_ = 0;
    uint64_t candPrev_ = 0;                 // the 64 bits ending with the synchronisation
    // receiving after a synchronisation
    bool receiving_ = false;
    uint16_t sync_ = 0;
    long long bitAt_ = 0;
    float el_ = 0;                          // early-late timing error
    uint64_t cw_ = 0;
    int cwBits_ = 0;
    int cwCount_ = 0;                       // codewords since the synchronisation
    int badRun_ = 0, noSystem_ = 0;
    int lastSys_ = -1;
    Stats st_;
    void publish();
    mutable std::mutex mtx_;
    Stats pub_;
    std::chrono::steady_clock::time_point lastFeed_;
};
