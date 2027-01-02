// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

// JS8 (the mode of JS8Call): 79 symbols of 8-FSK, 87 bits behind an LDPC code, in four speeds that share the
// band. This part goes from the audio of one time slot to the frames of 72 bits; what they say is
// worked out in Js8Text.kt.
namespace js8 {
constexpr int kRate = 12000, kSymbols = 79, kSpeeds = 4;

struct Speed {
    int id;          // number in JS8Call: 0 Normal, 1 Fast, 2 Turbo, 4 Slow
    int slotMs;      // a transmission starts at a multiple of this (UTC)
    int startMs;     // ... plus this
    int symbol;      // samples at 12 kHz; the tones are 12000 / symbol Hz apart
};
constexpr Speed kSpeed[kSpeeds] = {{4, 30000, 500, 3840}, {0, 15000, 500, 1920}, {1, 10000, 200, 1200}, {2, 6000, 100, 600}};

// The audio of a slot starts this long before it: a clock may be behind.
constexpr int kLeadMs = 500;

struct Decode {
    float snr;           // dB in 2500 Hz
    float dt;            // s, start against the nominal start
    float freq;          // Hz, lowest tone
    int bits;            // 1 first frame of a message, 2 last one, 4 data
    std::string frame;   // 12 characters of 6 bits
};

// Finds the transmissions of one speed in [n] samples at 12 kHz, slotMs long, from kLeadMs before the slot.
std::vector<Decode> decode(const Speed& speed, const float* audio, size_t n);
}  // namespace js8
