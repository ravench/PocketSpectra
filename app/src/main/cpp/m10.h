// SPDX-License-Identifier: GPL-2.0-or-later
// Decoder for Meteomodem M10 radiosondes (400-406 MHz): 2-FSK with about 9615 half-bit symbols
// per second (4808 bit/s), one frame per second. Works on the FM discriminator output (see
// ManchesterRx); the signal is about 20 kHz wide, so the channel filter has to be wider than
// for voice.
//   - header and bit coding: see MeteomodemRx; the polarity does not matter.
//   - bytes MSB first: [0] length (0x64, more with extra sensors), [1] type (0x9F = M10 with
//     Trimble GPS, 0xAF = M10+ with Gtop GPS), ..., the last two bytes = checksum over all
//     bytes before (see meteomodemCheck), high byte first. Byte [length] is the last one.
//   - M10: velocity east/north/up (1/200 m/s) at 0x04, latitude and longitude (2^32 = 360
//     degrees) at 0x0E/0x12, height in mm at 0x16, satellites at 0x1E; M10+: latitude and
//     longitude in 1e-6 degrees at 0x04/0x08, height in cm (24 bit) at 0x0C, velocity in cm/s
//     at 0x0F. Both: battery at 0x45, serial number at 0x5D, frame counter at 0x62. All GPS
//     values are big endian.
// Frames of type 0x49 (satellite levels, every 10 s) pass the sync count but are not reported.
// Coding, layout and checksum were checked against the decoders of rs1729/RS (m10mod.c); the
// code here is written from scratch.
#pragma once
#include "sonde_fsk.h"

class M10Decoder {
public:
    static constexpr double kSymbolRate = 9615;
    static constexpr int kStdLen = 0x64, kMaxLen = 0x64 + 20;

    // sampleRate: rate of the discriminator samples given to feed()
    explicit M10Decoder(int sampleRate = 48000);
    // clears sync and pending frames
    void reset();
    // discriminator samples (any scale, either polarity)
    void feed(const float* x, size_t n);
    // frames with a valid checksum since the last call (thread-safe)
    std::vector<SondeFrame> poll() { return queue_.poll(); }
    long frames() const { return queue_.frames(); }
    // Frame starts found: header followed by a length and a type byte of an M10. Counts also
    // when the checksum fails later.
    long syncs() const { return syncs_.load(); }

private:
    bool byte(const uint8_t* f, int n);
    void decode(const uint8_t* f);

    MeteomodemRx rx_;
    SondeQueue queue_;
    std::atomic<long> syncs_{0};
};
