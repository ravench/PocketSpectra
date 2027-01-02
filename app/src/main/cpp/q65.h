// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

// Q65: weak and fading signals on VHF, UHF and microwaves (scatter, moon bounce). 85 symbols of
// 65-FSK: 22 of them the lowest tone for synchronization, 63 a code word over GF(64) of 13 symbols
// with the 77 bit message of FT8. Time slots of 15, 30, 60 or 120 s from the full minute UTC, the
// transmission starts 0.5 s (60 s and more: 1 s) into the slot. The submode A to E sets the tone
// spacing: 1, 2, 4, 8 or 16 times the symbol rate, the wide ones for signals spread by Doppler.
// The code (third_party/q65) is Nico Palermo's, from WSJT-X; synchronization, averaging and the order
// of the attempts are own code, after the way WSJT-X does it (lib/qra/q65/q65.f90, q65_loops.f90).
namespace q65 {

constexpr int kRate = 12000, kSymbols = 85, kSync = 22, kData = 63;
extern const int kSyncAt[kSync];  // symbols that send the lowest tone, from 0

struct Mode {
    int period;   // s
    int submode;  // 0 = A .. 4 = E
    int symbol() const { return period == 15 ? 1800 : period == 30 ? 3600 : period == 60 ? 7200 : 16000; }  // samples
    double baud() const { return (double)kRate / symbol(); }
    double spacing() const { return baud() * (1 << submode); }  // Hz between two tones
    double width() const { return 65 * spacing(); }
    double start() const { return period >= 60 ? 1.0 : 0.5; }   // s into the slot
    // a period of the list whose tones fit into the audio of an SSB receiver
    bool valid() const { return (period == 15 || period == 30 || period == 60 || period == 120) && submode >= 0 && submode <= 4 && width() < 2600; }
};

struct Decode {
    float snr;   // dB in 2500 Hz
    float dt;    // s against the nominal start
    float freq;  // Hz, lowest tone above the dial frequency
    int periods; // time slots averaged for it, 1 = this one alone
    std::array<uint8_t, 10> payload;  // the 77 bits, first one in the highest bit of byte 0, as in ft8_lib
};

class Decoder {
public:
    explicit Decoder(Mode mode);
    ~Decoder();
    Mode mode() const { return mode_; }
    // Ends a decode() that runs in another thread, and every later one, without a result.
    void cancel() { cancel_ = true; }
    // Decodes the slot that started at [slotMs] (UTC, ms): audio at 12 kHz. What does not decode is kept and
    // averaged with the slots two periods apart: a station sends in every second one.
    std::vector<Decode> decode(const float* audio, size_t n, int64_t slotMs);

private:
    struct Impl;
    const Mode mode_;
    std::atomic<bool> cancel_{false};
    std::unique_ptr<Impl> p_;
};

// The tones (0..65) of a message, for the tests.
void encode(const uint8_t payload[10], int tones[kSymbols]);

}  // namespace q65
