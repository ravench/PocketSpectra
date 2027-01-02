// SPDX-License-Identifier: GPL-2.0-or-later
// P25 (APCO Project 25) phase 2 voice, the downlink of a trunked traffic channel: two time slots on a
// carrier, H-DQPSK with 6000 symbols/s, on the NFM discriminator at 48 kHz (8 samples per symbol). It
// runs beside the phase 1 decoder (p25_voice.h) in the P25 voice mode.
//   - the discriminator summed over one symbol is the phase step: 01 +135, 00 +45, 10 -45, 11 -135
//     degrees, turned by the carrier offset, which the sync words measure,
//   - superframe of 360 ms: twelve bursts of 180 symbols. Each begins with 20 symbols between the
//     slots: S-ISCH (the sync word 575D57F7FF) before bursts 2, 3, 6, 7, 10, 11, else I-ISCH, a word
//     of a code of 40 bits that tells which burst follows. Bursts 0-9 belong to the slots 1, 2, 1, 2 ...
//     (voice), 10 and 11 to 2 and 1 (SACCH),
//   - a burst of 320 bits: 8 bits (spread) tell its kind: 4V and 2V (four or two AMBE+2 frames of 72 bits as DMR's,
//     and the encryption sync: 4 x 24 bits in the 4V bursts, their RS(44,16) check symbols in the 2V),
//     SACCH and FACCH (one MAC PDU, RS(52,30) and RS(45,26) shortened and punctured from RS(63,35)
//     over GF(64), CRC-12),
//   - MAC PDUs read: push to talk (algorithm, key, caller, group), its end, idle, hang time, and in
//     active ones the channel user messages (group or unit called, caller, emergency, encrypted) and
//     the network status broadcast. In the fourth superframe of the I-ISCH's count the SACCH names the
//     talker of the uplink, not of what is heard: skipped,
//   - encrypted speech is only noise without its key and is not handed over; a call joined late is
//     silent until its first encryption sync (at most 360 ms: the 2V burst alone is enough).
//
// Scrambling. All traffic bursts are XORed with a sequence of 4320 bits per superframe from a 44-bit
// shift register that starts with WACN (20 bits), system ID (12) and NAC (12). These are no secret (the
// control channel broadcasts them), but a traffic channel names them only inside the scrambling. They
// are not needed beforehand here: every bit of the sequence is a linear sum of the 44 bits, and
// so is every check of a linear code over scrambled bits. So the received bursts give equations for
// the 44 bits alone:
//   - each first Golay word (24,12) of a voice frame gives 12. The words of the last 40 frames, the most reliable first, are
//     tried four at a time (48 equations); a solution counts when at least four of the other words
//     have no error at all under it (about 1 in 4096 each by chance). Four clean words are enough, so it
//     also works at the bit error rates where speech is just intelligible,
//   - a SACCH or FACCH alone, its Reed-Solomon checks with the weakest symbols left out; its
//     CRC-12 then confirms it. This is for a channel without speech.
// The last values stay across channels and are tried first: channels of one site share them. What
// was received meanwhile (up to 240 ms) is decoded once they are known. status() says when a phase 2
// signal is there whose values have not been found (yet).
//
// Not received: the uplink (H-CPM, bursts of its own layout) and the phase 2 control channel.
// Constants: TIA-102.BBAC-A as the open-source decoders OP25, SDRTrunk (GPL-3) and DSD-FME
// have them, read for the facts only, no code taken; the modulation as Aeroflex, "Understanding and Testing
// P25 Phase 2 TDMA" describes it. tests/p25p2 checks scrambler and I-ISCH against OP25's.
#pragma once
#include "p25_voice.h"
#include <complex>
#include <cstdint>
#include <deque>

class P25Phase2Decoder {
public:
    struct Event : P25VoiceDecoder::Event { int slot = 1; };  // slot 1 or 2
    // one AMBE+2 frame of 20 ms in mbelib's 4x24 layout; first: the first of a call. Called from feed().
    using VoiceSink = std::function<void(int slot, const char ambe[4][24], bool first)>;
    void setVoiceSink(VoiceSink s) { sink_ = std::move(s); }
    struct Status {
        enum { None, Unread, Read };
        int state = None;  // no phase 2 signal; one that cannot be read (values not found); one that is read
        int wacn = 0, sysid = 0, nac = 0;  // with Read
    };
    Status status() const;

    void reset();
    void feed(const float* x, size_t n);  // discriminator samples at 48 kHz (1.0 = 10 kHz)
    void retuned(int64_t hz);             // as P25VoiceDecoder::retuned
    std::vector<Event> poll();
    int64_t syncs() const { return syncs_.load(std::memory_order_relaxed); }  // valid I-ISCH of a traffic channel
    float syncDc() const { return syncDc_.load(std::memory_order_relaxed); }  // carrier offset (1.0 = 10 kHz)

    // shared with the host test
    enum Kind { Voice4 = 0, SacchS = 3, Voice2 = 6, FacchS = 9, Datch = 10, SacchU = 12, Lcch = 13, FacchU = 15 };
    static uint64_t isch(int v);              // -> 40 bits; v: channel (2 bits), place (2), free, count (2)
    static uint64_t seedMask(int bit);        // which seed bits make up this bit of the sequence
    static uint8_t kindCode(int kind);        // 8 bits
    static uint32_t crc12(const uint8_t* bits, int n);
    // word of the RS(63,35) code: corrects errors and erased places in place, returns the errors
    // corrected beside the erasures, -1 if too many. Places before `from` are zeros left out
    static int rsDecode(uint8_t c[63], const bool erased[63], int from);
    static constexpr uint64_t kSync = 0x575D57F7FFULL;
    int64_t tries() const { return tries_; }  // solutions tried since reset()

private:
    using cf = std::complex<float>;
    struct Burst {
        int64_t end = 0;
        int rel = 0, slot = -1, kind = -1, count = -1;
        float soft[320];                      // > 0: bit 1
    };
    struct Checks;
    static const Checks& checks(int slot, int frame);
    struct Word { const Checks* checks; uint32_t sum; float weak; };  // sum: the Golay syndrome as received
    struct Talk {
        bool in = false, spoke = false;
        int64_t last = 0;
        Event call, told;
        uint8_t essB[4][4];                   // of the last four voice bursts
        bool have[4];
    };
    cf at(double pos) const;
    cf correlate(double pos, uint64_t word) const;
    void search(int64_t n);
    void burst();
    void place(Burst& b);
    void scrambled(const Burst& b);
    void read(const Burst& b);
    void voice(const Burst& b, const uint8_t* bits);
    void ess(Talk& t, const uint8_t* bits);
    static bool pdu(const uint8_t* bits, bool fast, uint8_t* octets);
    void mac(const Burst& b, const uint8_t* bits, bool fast);
    void message(Talk& t, const uint8_t* m, int n, bool user);
    void user(Talk& t, int service, bool group, uint32_t dst, uint32_t src);
    void setSeed(uint64_t s);
    void confirm();
    bool solveWords(size_t fresh);
    bool solveMac(const Burst& b, bool fast);
    void unscramble(const Burst& b, uint8_t* bits) const;
    void start(Talk& t);
    void emit(Talk& t, Event::Kind k);
    void endCall(Talk& t);
    void unlock();
    void publish();

    std::vector<cf> u_;                       // phase step over the last symbol as a unit vector (ring)
    std::vector<cf> c_;                       // correlation with the sync word (ring)
    float raw_[8] = {};
    int64_t head_ = 0, tunedHz_ = 0;
    bool locked_ = false;
    double pos_ = 0;                          // first symbol of the burst being received
    cf turn_{1, 0};                           // carrier offset over one symbol
    int rel_ = 0, base_ = -1, bad_ = 0, wrong_ = 0, unplaced_ = 0, count_ = -1;
    std::vector<Burst> held_;                 // received, place in the superframe not known yet
    std::deque<Burst> wait_;                  // scrambled ones not decoded yet
    std::vector<Word> words_;
    uint64_t seed_ = 0;
    bool haveSeed_ = false, confirmed_ = false;
    int64_t goodAt_ = 0;                      // last piece that passed its check under seed_
    int64_t tries_ = 0;
    std::vector<uint8_t> seq_;
    Talk talk_[2];
    VoiceSink sink_;
    mutable std::mutex mtx_;
    std::vector<Event> out_;
    Status st_;
    std::atomic<int64_t> syncs_{0};
    std::atomic<float> syncDc_{0};
};
