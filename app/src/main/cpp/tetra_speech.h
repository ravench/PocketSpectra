// SPDX-License-Identifier: GPL-2.0-or-later
// The channel coding of TETRA speech (TCH/S), after ETSI EN 300 395-2 V1.3.3 clause 5: 137 bits per
// 30 ms of speech in three classes, the least sensitive sent as they are, the others with a 16-state
// convolutional code of rate 2/3 and 8/18 (8/17 in a half slot), a checksum over the most sensitive.
// A full timeslot carries two speech frames, a half slot (the other half taken for signalling) one.
// The scrambling is that of the signalling channels (TetraDecoder::scrambleSeq).
#pragma once
#include <cstdint>

namespace tetra {
constexpr int kSpeechBits = 137;
// soft: 432 (full slot) or 216 (half slot) type-5 bits, > 0 = 1; ecc30: the scrambling code. The bits
// go to a and b (half slot: a only). False: the checksum is wrong. metric: 0..1, how well the coded
// bits fit the decoded ones.
bool speechDecode(const float* soft, bool full, uint32_t ecc30, uint8_t* a, uint8_t* b, float* metric = nullptr);
// the counterpart, for the host test: b = nullptr: half slot
void speechEncode(const uint8_t* a, const uint8_t* b, uint32_t ecc30, uint8_t* out);

// Tells speech from the noise an encrypted call decodes to. The three parts of a frame's spectrum
// (LSPs 1-3, 4-6, 7-10) are coded apart, but the frequencies of a real one always rise from part to
// part and change little from frame to frame; encrypted bits put them anywhere.
class SpeechJudge {
public:
    void reset() { sum_ = 0; n_ = 0; }
    void frame(const uint8_t* bits);
    bool speech() const { return sum_ > kSure; }
    bool noise() const { return sum_ < -kSure; }
    int frames() const { return n_; }
    float sum() const { return sum_; }
private:
    static constexpr float kSure = 5.f, kMax = 12.f;
    float sum_ = 0;
    int n_ = 0;
    int last_[10] = {};
};
}  // namespace tetra
