// SPDX-License-Identifier: GPL-2.0-or-later
// TETRA speech: Direct Mode (radio to radio or through a repeater, EN 300 396) and the downlink of a
// base station (EN 300 392-2), 25 kHz, pi/4-DQPSK, input: the channel's complex samples at 48 kHz.
//   - Direct Mode: tetra_dmo.h finds the bursts; the synchronization bursts tell who calls whom, the
//     network the radios are set to and whether the speech is encrypted (DMAC-SYNC, 396-3 clause
//     9.1.1), and with it the scrambling code of the speech slots,
//   - base station: tetra.h follows the cell and hands on the bursts of the four timeslots of frames
//     1-17. A slot carries speech when its checksum fits again and again. Who talks is not read: that
//     is in the signalling of the call set-up,
//   - speech: tetra_speech.h, then OpenACELP (third_party/openacelp). Played is the slot that talks
//     first, until it has been quiet for kHang,
//   - encrypted speech is noise without its key and stays silent: Direct Mode announces it; for the
//     rest tetra::SpeechJudge tells after two or three slots. Until it is sure the speech is held
//     back, not lost.
#pragma once
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <vector>
#include "tetra.h"
#include "tetra_dmo.h"
#include "tetra_speech.h"

class TetraVoice {
public:
    using cf = std::complex<float>;
    struct Event {
        enum Kind { Start, Update, End } kind = Start;
        // Each event tells all that is known of the call by then.
        bool direct = false;        // Direct Mode; else a base station
        int slot = 0;               // base station: timeslot 1-4
        int mcc = 0, mnc = 0;       // network
        uint32_t src = 0, dst = 0;  // Direct Mode: caller and called group or radio (0 = not received)
        bool encrypted = false;
    };
    TetraVoice();
    ~TetraVoice();
    // speech at 8 kHz, 160 samples (20 ms) each; first: of a call. Called from feed().
    using VoiceSink = std::function<void(const float* pcm, bool first)>;
    void setVoiceSink(VoiceSink s) { sink_ = std::move(s); }
    void reset();
    void retuned(int64_t hz);       // another channel: the call is over
    void feed(const cf* x, size_t n);
    std::vector<Event> poll();      // events since the last call (thread-safe)
    bool talking() const { return cur_ >= 0; }
    // bursts so far that carried speech or announced it, with a good checksum (thread-safe)
    long good() const { return good_.load(); }

    // the DMAC-SYNC PDU, shared with the host test
    struct Sync {
        bool ok = false;
        int encryption = 0;         // 0 none, 1 addresses too, 2 and 3 speech and data only
        int slot = 0, frame = 0;    // where it was sent: slot 0-3, frame 1-18
        int message = -1;           // table of clause 9.3.19: 8 SETUP, 13 OCCUPIED, 14 RELEASE, 15 TX CEASED, ...
        uint32_t src = 0, dst = 0, mni = 0;
        uint32_t code() const { return (mni & 0x3F) << 24 | src; }  // DM colour code, clause 8.2.4
    };
    static Sync parseSync(const std::vector<uint8_t>& s, const std::vector<uint8_t>& h);

private:
    struct Talk;
    static constexpr int kTalks = 8;                       // slots 1-4 of a base station, then the 4 slot phases of Direct Mode
    static constexpr long long kHang = 72000 * 6 / 10;
    static constexpr int kSlot = TetraDecoder::kSlotSyms * TetraDecoder::kSps;
    void direct(long long start, int type, const float* soft);
    bool frame18(long long at) const;
    void speech(int k, const float* soft1, bool full, uint32_t ecc30, long long at, int need);
    void start(int k, bool encrypted);
    void finish();
    void emit(Event::Kind k);
    void play(const int16_t* pcm, size_t n);

    TetraDecoder v_;
    TetraDmoDetector d_;
    std::vector<long long> due_;    // Direct Mode bursts found, not yet all received
    long long next_ = -1, done_ = -1;  // where the next speech slot of a Direct Mode call must be; the last burst read
    std::unique_ptr<Talk[]> talks_;
    int cur_ = -1;                  // the talk that plays
    long long heard_ = 0;           // its last good burst
    bool first_ = false;
    Sync sync_;                     // the Direct Mode call announced last
    long long syncAt_ = 0, phase0_ = -1;
    std::vector<float> out_;
    Event call_;
    std::atomic<long> good_{0};
    int64_t tunedHz_ = INT64_MIN;
    VoiceSink sink_;
    std::mutex mtx_;
    std::vector<Event> events_;
};
