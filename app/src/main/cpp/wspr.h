// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <cstddef>
#include <cstdint>
#include <map>
#include <string>
#include <vector>

// WSPR ("Weak Signal Propagation Reporter"): beacons of radio amateurs with a few milliwatts to
// watts, one transmission of 110.6 s from the first second of an even minute, 200 Hz wide band
// around 1500 Hz of audio above the dial frequency. 162 symbols of 4-FSK, 1.46 Hz apart; 50 bits
// (callsign, locator, power) in a convolutional code of constraint length 32, rate 1/2.
// Own code; the constants of the coding and the layout of the messages were read in WSJT-X
// (lib/wsprcode) and checked against the test vector of the Rust crate "wspr" (tests/wspr).
namespace wspr {

constexpr int kSymbols = 162;

struct Decode {
    float snr;    // dB in 2500 Hz
    float dt;     // s against the nominal start (1 s into the slot)
    float freq;   // Hz, middle of the four tones above the dial frequency
    float drift;  // Hz over the transmission
    std::string text;  // "CALL GRID dBm"
};

// Callsigns heard in full by their 15 bit hash: a message with a 6 character locator carries only that.
typedef std::map<uint32_t, std::string> Hashes;

// Decodes one slot: audio at 12 kHz from the start of an even minute.
std::vector<Decode> decode(const float* audio, size_t n, Hashes& hashes);

// The parts, for the tests.
void encode(uint64_t bits50, uint8_t symbols[kSymbols]);      // bits in the order sent, first one in bit 49
bool unpack(uint64_t bits50, std::string& text, Hashes& hashes);  // false: no message a station sends
uint32_t hash15(const std::string& call);

}  // namespace wspr
