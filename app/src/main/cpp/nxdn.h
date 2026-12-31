// SPDX-License-Identifier: GPL-2.0-or-later
// NXDN decoder (NXDN Forum, NXDN TS 1-A Common Air Interface version 1.3 and TS 1-B Basic Operation
// version 1.3): 4FSK on the NFM discriminator at 48 kHz, both rates of the standard:
//   - NXDN48: 4800 bit/s, 2400 symbols/s, 6.25 kHz channels, +-350/+-1050 Hz (TS 1-A 3.3),
//   - NXDN96: 9600 bit/s, 4800 symbols/s, 12.5 kHz channels, +-800/+-2400 Hz.
// Both have the same frame of 192 symbols (80 ms or 40 ms, TS 1-A 4.3 and 4.4):
//   FSW 10 | LICH 8 | 174 symbols of functional channels
//   - receive filter: root raised cosine of roll-off 0.2 times the inverse sinc D(f) (TS 1-A 3.5),
//   - frame sync word -3 +1 -3 +3 -3 -3 +3 +3 -1 +3 (CDF59h, TS 1-A 4.4.4), found in either
//     polarity; symbol timing, DC offset and level from the sync word, then from all symbols of the
//     frame,
//   - scrambler: every symbol after the FSW (from the LICH on) is multiplied by a PN sequence
//     x^9 + x^4 + 1, register 0E4h at the start of each frame (TS 1-A 4.6, table 4.6-1),
//   - LICH: 7 bits and an even parity over the 4 most significant, one bit per symbol (+3 = 0,
//     -3 = 1), no other protection (TS 1-A 4.5.3). Only the settings of TS 1-A table 5.2-2 count,
//   - voice frames (RTCH, RDCH, RTCH_C): SACCH 60 bits | 4 x VCH 72 bits, two VCHs replaced by a
//     FACCH1 where the LICH's steal flag says so (TS 1-A 4.4.2, table 5.2-1). Channel coding of
//     SACCH (CRC-6), FACCH1 (CRC-12) and the outbound CAC of a control channel (CRC-16): CRC, four
//     tail bits, convolutional code K = 5 (G1 = 1 + D^3 + D^4, G2 = 1 + D + D^2 + D^4), puncturing
//     and a block interleaver (TS 1-A 4.5.1, 4.5.2, 4.5.4, 4.5.5),
//   - SACCH: SR octet (structure, RAN, TS 1-A 6.3) and 18 bits; four of them in a superframe carry
//     one 72-bit message, here VCALL (call type, source and destination, cipher type; TS 1-A
//     6.4.1.1, 6.5.12, 6.5.27). FACCH1 carries VCALL at the start and TX_REL at the end of a
//     transmission (TS 1-B 4.1.3),
//   - VCH: the 72 bits of an AMBE+2 EHR frame (3600 bit/s with FEC). They are handed to the voice
//     sink in mbelib's 4x24 layout with the same tables as DMR; TS 1-A 7.2.1 gives two coded test
//     frames that decode to their 49-bit values through exactly this layout (tests/nxdn). At 9600
//     bit/s with EHR every other frame carries FACCH1 instead of voice (TS 1-B 4.1.2.1),
//   - full rate voice (EFR, 9600 bit/s only, told by the transmission mode in VCALL, TS 1-A table
//     6.5-9): each half of a frame is one VCH of 144 bits, 20 ms of 4400 bit/s voice with 56 bits
//     of FEC (TS 1-A 7.1), and every frame carries voice. TS 1-A names the coder (AMBE+2) but not
//     its bit layout. Its four coded test frames (7.2.2) decode without an error to their 88 bits
//     as IMBE 7200x4400 with the interleaving of P25 Phase 1, the same as in System Fusion's Voice
//     FR (tests/nxdn); dsd-fme's experimental NXDN96_EFR build reads them the same way. They go to
//     a sink of their own in mbelib's 8x23 layout,
//   - a call starts only with a frame that carries voice or a VCALL / VCALL_IV (not with the IDLE
//     frames of a repeater's hang time or repeated TX_RELs); its voice is handed out only once its
//     VCALL is known (from FACCH1, or on late entry from a whole SACCH superframe) and says clear
//     and which vocoder: until then it is held (at most 320 ms of speech), then played or dropped,
//   - a call (one transmission) ends with TX_REL; without it at the first frame that carries only
//     IDLE (a repeater's hang time), after three frames in a row without voice or VCALL, at a VCALL
//     with other IDs, call type, cipher or vocoder (the next transmission, which starts at once), or
//     after 0.5 s without a frame. Nothing of it (IDs, cipher, VCALL) carries over to the next,
//   - encrypted calls (cipher type scramble, DES or AES in VCALL, or a VCALL_IV) are shown as
//     encrypted; their voice frames are not handed out. Nothing is decrypted,
//   - control channel (RCCH outbound): the CAC's SITE_INFO and SRV_INFO give the Location ID of the
//     site (category, system code, site code; TS 1-A 6.4.3, 6.5.2), shown like DMR's Capacity Plus.
// Written from the specification only.
#pragma once
#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

class NxdnDecoder {
public:
    struct Event {
        enum Kind { VoiceStart, Header, VoiceEnd } kind;
        int ran = -1;              // radio access number (0-63), -1 = not known yet
        uint32_t src = 0, dst = 0; // unit ID and group or unit ID (0 = not known)
        bool group = true;         // call type broadcast or conference (TS 1-A 6.5.12)
        int callType = -1;         // the 3-bit call type, -1 = no VCALL yet
        bool encrypted = false;    // cipher type other than 0 or a VCALL_IV: no voice is handed out
        bool efr = false;          // 9600 bit/s full rate vocoder: its voice goes to the full rate sink
    };
    // What a control channel says about its site (only from CACs that passed the CRC).
    struct Site {
        int ran = -1;
        int category = -1;         // 0 global, 2 regional, 1 local (the two bits of TS 1-A table 6.5-1)
        uint32_t system = 0, site = 0;
        int sightings = 0;         // CACs with a Location ID, each within 5 s of the one before
        int64_t lastAt = -1;
    };
    using VoiceSink = std::function<void(int slot, const char frame[4][24])>;
    using FullRateSink = std::function<void(const char frame[8][23])>;  // mbe_processImbe7200x4400Frame's layout

    // baud: 2400 (NXDN48) or 4800 (NXDN96); clears everything
    void setRate(int baud);
    int rate() const { return baud_; }
    void reset();
    // Host test: go on as if this many samples had passed since reset()
    void skipForTest(int64_t samples) { head_ += samples; }
    // The receiver is tuned to hz now. Another channel (half the spacing or more, 6.25 kHz for
    // NXDN48 and 12.5 kHz for NXDN96, from the frequency this was last taken as a new channel at):
    // a running call ends (VoiceEnd), the site is forgotten. A smaller move is fine tuning: nothing
    // changes. Not during feed().
    void retuned(int64_t hz);
    void setVoiceSink(VoiceSink s) { sink_ = std::move(s); }
    void setFullRateSink(FullRateSink s) { fullSink_ = std::move(s); }
    // discriminator samples at 48 kHz
    void feed(const float* x, size_t n);
    // call events since the last call (thread-safe)
    std::vector<Event> poll();
    // frames that passed their checks (the channel scan asks for it)
    int64_t syncs() const { return syncs_.load(std::memory_order_relaxed); }
    // DC of the discriminator at the last counted sync (AnalogRx: 1.0 = 10 kHz): how far the
    // carrier sits beside the tuned frequency (positive: above). 0 before the first.
    float syncDc() const { return syncDc_.load(std::memory_order_relaxed); }
    // True if a control channel CAC with a Location ID came since the last call and the site has
    // been seen at least twice; *out = what is known of it (thread-safe)
    bool site(Site* out);

    // ---- shared with the host test transmitter
    static const int kFsw[10];                  // sync word in symbol levels (+-1, +-3)
    static int pn(int k);                       // scrambler output for symbol k after the FSW (0 = first LICH symbol)
    static bool lichValid(int lich7);           // one of the settings of TS 1-A table 5.2-2
    static int lichParity(int lich7);           // even parity over bits 6-3
    // CRC of TS 1-A 4.5.5: `width` bits, register all ones, the polynomial without its top term
    static uint32_t crc(const uint8_t* bits, int n, int width, uint32_t poly);
    static constexpr uint32_t kCrc6 = 0x27, kCrc12 = 0x80F, kCrc16 = 0x1021;
    // convolutional code of TS 1-A 4.5.1.1 (4): n input bits (tail included) -> 2n bits G1, G2, ...
    static void convEncode(const uint8_t* in, int n, uint8_t* out);
    // the three channels: info bits (SR included where there is one) <-> bits on the air
    enum Channel { Sacch, Facch1, Cac };
    static int infoBits(Channel c);             // 26, 80, 155
    static int airBits(Channel c);              // 60, 144, 300
    static void encode(Channel c, const uint8_t* info, uint8_t* air);
    // soft bits (+1 = surely 1, -1 = surely 0) -> info bits; false if the CRC does not fit
    static bool decode(Channel c, const float* soft, uint8_t* info);
    // block interleaver of TS 1-A 4.5.4 (written in rows of `cols`, read in columns)
    static void interleave(const uint8_t* in, int n, int rows, uint8_t* out);
    // the 72 dibits of a half frame as sent -> its two EHR frames, or its one EFR frame
    static void halfRate(const uint8_t* dibits, char frame[2][4][24]);
    static void fullRate(const uint8_t* dibits, char frame[8][23]);
    // receive (D(f) = 1) or transmit (P(f) = sinc) shaping of TS 1-A 3.4/3.5, sps samples per symbol
    static std::vector<float> shaping(int sps, int spanSymbols, bool transmit);

private:
    struct Pending {
        int64_t se;          // sample of the centre of the last FSW symbol
        float dc, level, mu; // DC offset, level of +3, fractional timing (samples)
        bool inv;            // received inverted
        bool expected;       // not found: taken where the frame before says (a call being followed)
    };
    float sampleAt(double pos) const;
    float corrAt(int64_t end) const;
    void checkSync(int64_t end);
    bool measure(int64_t se, bool inv, float* dc, float* level, float* mu) const;
    void processFrame(Pending q);
    void refine(Pending& q) const;
    void handleVoice(int64_t se, int lich, const float* sv, bool checked, bool sacchOk, const uint8_t* sacch,
                     const bool facchOk[2], const uint8_t facch[2][80]);
    void controlFrame(int64_t se, const uint8_t* cac);
    void takeVcall(const uint8_t* o);
    void tell(bool start);
    void play();
    void endCall();
    void expect(const Pending& q);

    int baud_ = 2400, sps_ = 20;
    std::vector<float> fir_, raw_, hist_;
    int64_t head_ = 0;
    float bestCorr_ = 0;
    int64_t bestEnd_ = -1;
    std::vector<Pending> pending_;

    // the call being received (receive thread)
    bool inCall_ = false;
    int64_t lastFrame_ = 0;   // sync of the last frame counted for the call
    int64_t firstAt_ = -1;    // a checked frame that may start a call, -1: none
    bool firstCall_ = false;  // it carried voice or a VCALL / VCALL_IV
    // Voice held until the call's VCALL says whether and how it may be played (cipher type, vocoder), as
    // the dibits of half frames (two EHR frames or one EFR frame: the vocoder is not known yet). The
    // newest kHeld are kept: 320 ms of EFR; of EHR the newest kHeldEhr are played, 320 ms as well.
    static constexpr int kHeld = 16, kHeldEhr = 8;
    uint8_t held_[kHeld][72];
    int heldN_ = 0;
    void voice(const uint8_t (*halves)[72], int n);
    int misses_ = 0;          // expected frames in a row that were not confirmed
    int noVoice_ = 0;         // frames of the call in a row without voice and without VCALL
    struct Call {
        int ran = -1, ranCand = -1;
        bool vcall = false, group = true, encrypted = false, efr = false;
        int cipher = 0;
        int callType = -1;
        uint32_t src = 0, dst = 0;
        uint8_t part[4][18];  // SACCH superframe parts 1/4..4/4
        int nPart = 0;        // parts in a row collected, the next one expected is nPart (0 = 1/4)
        int partRan = -1;
        int64_t partAt = 0;
    } call_;
    Event told_{Event::Header};
    bool toldAny_ = false;
    int64_t prevChecked_ = -1;  // sync of the last checked voice frame (counted by syncs() in pairs)

    VoiceSink sink_;
    FullRateSink fullSink_;
    std::mutex mtx_;
    std::vector<Event> out_;
    void pushOut(const Event& e) { if (out_.size() >= 256) out_.erase(out_.begin()); out_.push_back(e); }
    std::atomic<int64_t> syncs_{0};
    std::atomic<float> syncDc_{0};  // see syncDc()
    float frameDc_ = 0;  // DC of the frame being read (processFrame), for syncDc()
    Site site_;          // guarded by mtx_
    bool siteFresh_ = false;
    int64_t tunedHz_ = 0;   // receive thread: where the channel was last taken as new (retuned())
    int64_t siteFrom_ = 0;  // receive thread: CACs of frames before this sample do not count (retuned())
};
