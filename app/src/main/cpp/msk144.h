// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

// MSK144: meteor scatter. One message of 77 bits (as in FT8) is sent as a frame of 144 bits in 72 ms, offset MSK
// with 2000 bit/s around 1500 Hz audio, over and over for the whole time slot of 15 s; a meteor lets a few frames
// through. The short messages ("Sh") have frames of 40 bits in 20 ms: a report and a check number of both callsigns.
//
// The way of decoding is the one of WSJT-X (mskrtd.f90 and what it calls, Joe Taylor K1JT, Steve Franke K9AN), written
// anew: blocks of 0.6 s, every 0.3 s the next one; pings are looked for in the spectrum of the squared signal, then
// single frames and sums of two and three around a ping are tried, then sums of four, five and seven frames.
namespace msk144 {
constexpr int kRate = 12000;
constexpr int kBlock = 7168, kStep = kBlock / 2;
constexpr float kCentre = 1500, kTolerance = 200;  // Hz audio: the middle of the signal, and how far a station may be off

struct Decode {
    int snr;     // dB as WSJT-X shows it: the strongest frame against the noise before, -8 to 24
    float at;    // s, from the start of the block
    float freq;  // Hz, the middle of the signal
    std::string text;
};

class Receiver {
public:
    // Text of a payload of 77 bits (10 bytes, as in ft8_lib); false: none that makes sense.
    using Unpack = std::function<bool(const uint8_t* payload, std::string& text)>;
    explicit Receiver(Unpack unpack);
    ~Receiver();
    // Forgets the noise level and the callsigns.
    void reset();
    // One block of kBlock samples; the next one starts kStep later (after a gap: anywhere).
    std::vector<Decode> block(const float* audio);

private:
    struct Fft;
    struct Impl;
    std::unique_ptr<Impl> p_;
};

// The 12 bit check number of "CALL1 CALL2" in a short message.
int pairHash(const std::string& calls);
}  // namespace msk144
