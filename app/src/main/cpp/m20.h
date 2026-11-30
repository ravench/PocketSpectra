// SPDX-License-Identifier: GPL-2.0-or-later
// Decoder for Meteomodem M20 radiosondes (400-406 MHz): the modulation, header, bit coding and
// checksum of the M10 (see m10.h) at 9600 half-bit symbols per second, with a shorter frame:
//   - [0] length (0x45, older firmware 0x43), [1] type 0x20, the last two bytes = checksum
//     over all bytes before, high byte first. Byte [length] is the last one.
//   - height in cm (24 bit) at 0x08, velocity east/north in cm/s at 0x0B/0x0D, serial number
//     at 0x12 (3 bytes, little endian), frame counter at 0x15, velocity up at 0x18, latitude
//     and longitude in 1e-6 degrees at 0x1C/0x20, battery at 0x26. GPS values are big endian.
//     The number of satellites is not sent.
// Coding, layout and checksum were checked against the decoders of rs1729/RS (mXXmod.c); the
// code here is written from scratch.
#pragma once
#include "sonde_fsk.h"

class M20Decoder {
public:
    static constexpr double kSymbolRate = 9600;
    static constexpr int kMinLen = 0x43, kStdLen = 0x45, kMaxLen = 0x45 + 64;

    // sampleRate: rate of the discriminator samples given to feed()
    explicit M20Decoder(int sampleRate = 48000);
    // clears sync and pending frames
    void reset();
    // discriminator samples (any scale, either polarity)
    void feed(const float* x, size_t n);
    // frames with a valid checksum since the last call (thread-safe)
    std::vector<SondeFrame> poll() { return queue_.poll(); }
    long frames() const { return queue_.frames(); }
    // Frame starts found: header followed by a length and the type byte of an M20. Counts also
    // when the checksum fails later.
    long syncs() const { return syncs_.load(); }

private:
    bool byte(const uint8_t* f, int n);
    void decode(const uint8_t* f);

    MeteomodemRx rx_;
    SondeQueue queue_;
    std::atomic<long> syncs_{0};
};
