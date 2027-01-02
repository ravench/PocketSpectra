// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include "dsp.h"
#include "wspr.h"
#include "js8.h"
#include "q65.h"
#include "msk144.h"
#include "fst4.h"
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

// FT8 / FT4 / WSPR / JS8 / Q65 / MSK144 / FST4 / FST4W reception on the audio of the SSB receiver (USB, dial frequency = 0 Hz audio).
// feed() takes the 48 kHz audio tap, resamples it to 12 kHz and files it into the time slot
// the wall clock says (FT8: 15 s from :00/:15/:30/:45 UTC, FT4: 7.5 s, WSPR: two minutes from an even one). A finished slot waits
// for decode(), which runs ft8_lib (WSPR: wspr.h) (Q65: q65.h) on it; call decode() from a worker thread, it takes a while.
// JS8 has four speeds with slots of their own; all of them are received at once, each slot from half a second before
// its start (js8.h).
// Q65 has slots of 15, 30, 60 or 120 s; what does not decode in one is averaged with the next ones.
// MSK144 (msk144.h) does not wait for the end of a slot: every 0.3 s a block of 0.6 s is ready for decode().
// FST4 and FST4W (fst4.h) have slots of 15 s to half an hour: of those only the searched part of
// the band is kept, as complex baseband.
class Ft8Rx {
public:
    static constexpr int kRate = 12000;
    struct Message {
        int snr;      // dB in 2500 Hz, like WSJT-X
        float dt;     // s, start against the nominal start (0.5 s into the slot); MSK144: the ping, from the start decode() gives
        float freq;   // Hz, lowest tone above the dial frequency (WSPR, MSK144: the middle)
        std::string text;  // JS8: speed|slot start (UTC ms)|bits|frame, see Js8Text.kt; Q65: number of slots averaged|text
    };

    enum Mode { FT8 = 0, FT4 = 1, WSPR = 2, JS8 = 3, Q65 = 4, MSK144 = 5, FST4 = 6, FST4W = 7 };  // as in Ft8Mode (Kotlin)
    // [mode] of Q65: Q65 + 16 * submode (0 = A .. 4 = E) + 256 * length of the slot in s. [periodS]: length of the slots of FST4 and FST4W.
    void start(int mode, int periodS = 0);
    int slotMs() const {
        return mode_ == WSPR ? 120000 : mode_ == Q65 ? q65_->mode().period * 1000 : slow() ? periodS_ * 1000 : mode_ == FT4 ? 7500 : 15000;
    }
    // [n] samples at 48 kHz; [utcMs] is the wall clock at the end of the block. Samples are
    // counted from the first block on; the clock only corrects when it disagrees by more than
    // 0.2 s (lost samples, clock set). True when a slot became ready for decode().
    bool feed(const float* audio48k, size_t n, int64_t utcMs);
    // Decodes the slot that is ready: its start (UTC ms), or -1 when none waits. MSK144: all blocks that wait, and the
    // start of the first one.
    int64_t decode(std::vector<Message>& out);
    // Text of a message of 77 bits; false when it makes no sense. Remembers and looks up callsigns.
    static bool unpack(const uint8_t* payload, std::string& text);

private:
    std::mutex mtx_;        // slot buffers, between feed() and decode()
    std::mutex decodeMtx_;  // one decode at a time
    // MSK144: the audio of the block that fills, and the blocks that wait
    struct Block {
        int64_t start;  // UTC ms
        std::vector<float> audio;
    };
    bool feedMsk(const float* x, long n, int64_t firstMs);
    int64_t decodeMsk(std::vector<Message>& out);
    msk144::Receiver msk_{unpack};
    std::vector<float> fill_;
    int64_t fillStart_ = 0;  // time of its first sample, in samples since 1970
    std::vector<Block> blocks_;

    // JS8: the last 30 s, and the slots cut out of them
    struct Js8Slot {
        const js8::Speed* speed;
        int64_t start;  // UTC ms
        std::vector<float> audio;
    };
    int64_t decodeJs8(std::vector<Message>& out);
    bool feedJs8(const float* x, long n, int64_t firstMs);
    std::vector<float> ring_;
    int64_t at_ = -1, since_ = 0;  // time of the next sample and of the oldest good one, in samples since 1970
    std::vector<Js8Slot> js8Ready_;

    int mode_ = FT8, periodS_ = 60;
    bool slow() const { return mode_ == FST4 || mode_ == FST4W; }
    wspr::Hashes wsprCalls_;
    std::shared_ptr<q65::Decoder> q65_;
    dsp::DecimatorR dec_;
    fst4::Front front_;                 // FST4, FST4W: behind dec_
    std::vector<std::complex<float>> narrow_;
    std::vector<std::string> heardW_;   // FST4W stations of this session
    int rate_ = kRate, width_ = 1;      // of buf_: samples per second, floats per sample
    std::vector<float> tmp_, buf_, ready_;
    int64_t slotStart_ = 0, readyStart_ = 0;
    long pos_ = -1;  // write position in buf_ (samples), -1 = take it from the clock
    bool hasReady_ = false;
};
