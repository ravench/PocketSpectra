// SPDX-License-Identifier: GPL-2.0-or-later
// Decoder for Graw DFM radiosondes (DFM-06, DFM-09, DFM-17, PS-15; 400-406 MHz): 2-FSK with
// 2500 half-bit symbols per second, Manchester coded (1250 bit/s), frames of 280 bits sent
// without a gap (0.224 s each). Works on the FM discriminator output (see ManchesterRx).
//   - frame = 16 bit header 0x45CF + three blocks: configuration (7 code words), data 1 and
//     data 2 (13 code words each). A code word is an extended Hamming code (8,4), data bits
//     first; the code words of a block are interleaved (first bit of all words, then the second
//     ...). There is no checksum: each code word is decoded from the soft bits, and a block
//     only counts when every code word is clearly better than the second best one.
//   - a data block holds 48 bits and a packet number 0..8; the nine packets of one second carry
//     frame counter (0), time and satellites (1), latitude and speed (2), longitude and course
//     (3), height and climb (4), ..., date and number of satellites (8). Newer firmware sets a
//     mode in packet 0 and packs the same values into packets 0..3.
//     A frame is reported with packet 8 when packets 0..4 of the same second arrived (the
//     numbers go up within a second).
//   - the configuration block is one measurement channel per frame (number in the first
//     nibble). The serial number comes in the last channel: DFM-09/17 in two halves in
//     successive rounds (about 5 s until it is known), DFM-06 as six digits that have to arrive
//     twice. The channel number and the polarity tell the model. Until then frames have the
//     type "DFM" and no serial.
// Bit, block and packet layout were checked against the decoders of rs1729/RS (dfm09mod.c,
// dfm06.txt); the code here is written from scratch.
#pragma once
#include "sonde_fsk.h"

class DfmDecoder {
public:
    static constexpr double kSymbolRate = 2500;
    static constexpr int kFrameBits = 280, kDataBits = 264;
    // least lead of the best code word over the second best, as a share of the sum of the soft
    // bits (1 = no noise). Lower decodes about 1 dB weaker signals but lets wrong values through.
    static constexpr float kMinMargin = 0.3f;

    // sampleRate: rate of the discriminator samples given to feed()
    explicit DfmDecoder(int sampleRate = 48000);
    // clears sync, the collected packets and serial, and pending frames
    void reset();
    // discriminator samples (any scale, positive = higher frequency)
    void feed(const float* x, size_t n);
    // frames since the last call (thread-safe)
    std::vector<SondeFrame> poll() { return queue_.poll(); }
    long frames() const { return queue_.frames(); }
    // Frame starts found: a header whose configuration block decodes clearly. Counts also when
    // the data blocks are too damaged to decode.
    long syncs() const { return syncs_.load(); }

    // exposed for the host test transmitter
    static const char kHeader[33];           // header as half-bit symbols
    static uint8_t codeword(uint8_t nibble); // Hamming (8,4) code word, first bit = MSB

private:
    void frame();
    bool block(int offset, int words, uint8_t* nibbles, int& fixed) const;
    void config(const uint8_t* nib, int fixed);
    void data(const uint8_t* nib);
    void clearId();
    bool pressureType() const;
    const char* typeName() const;

    ManchesterRx rx_;
    float soft_[kDataBits];
    int nBits_ = 0;

    // identification from the configuration channels
    int endCh_ = 0;        // first byte of the all-zero channel that ends the measurements
    int maxCh_ = 0;        // highest channel that looks like a serial number channel
    int snCh_ = 0;         // channel the halves below came from
    uint32_t half_[2] = {0, 0};
    int haveHalf_ = 0;
    uint32_t lastSn_ = 0, sn_ = 0, sn6_ = 0;
    int typeCh_ = 0;       // serial number channel once the serial is confirmed, else 0
    std::string serial_;
    uint32_t raw_[9] = {0};  // measurement channels 0..8 (24 bit)
    int haveRaw_ = 0;
    float battery_ = 0;
    bool inverted_ = false;

    // packets of the current second
    int seen_ = 0, lastId_ = 9, mode_ = -1;
    SondeFrame cur_;
    double speed_ = 0, course_ = 0;

    SondeQueue queue_;
    std::atomic<long> syncs_{0};
};
