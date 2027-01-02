// SPDX-License-Identifier: GPL-2.0-or-later
// Packet radio with forward error correction, working on the bits of a demodulator:
//   FX.25 (Stensat, draft 0.01 of 2006): a 64-bit tag, then the ordinary AX.25 frame with its flags
//     and stuffed bits inside a Reed-Solomon block over GF(256), 16, 32 or 64 check bytes. Receivers
//     without FX.25 read the plain frame in it.
//   IL2P (draft 0.6 of 2024): sync word F1 5E 48, a header of 13 + 2 bytes, scrambled payload blocks
//     with 16 check bytes each (2 to 8 with the older "baseline" level) and, by arrangement of the
//     stations, a CRC-16 of the AX.25 frame in four Hamming (7,4) bytes. Whether the CRC is there is
//     not announced: it is looked for behind every packet.
// Written from the two specifications; interoperability was checked with Dire Wolf.
//
// An IL2P packet without CRC rests on Reed-Solomon alone. A block with few check bytes that needed
// all of its correction may well be a wrong one and is dropped.
#pragma once
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <vector>

// An AX.25 frame without its CRC, how it was protected and how many bytes were corrected.
struct PacketFrame {
    enum Kind { Plain, Fx25, Il2p, Il2pCrc };
    std::vector<uint8_t> data;
    Kind kind = Plain;
    int fixed = 0;
};

// Corrects a Reed-Solomon code word over GF(256) (polynomial 0x11D, first root alpha^first) with
// [parity] check bytes (at most 64) at its end; [n] up to 255, a shorter one stands for a word with
// zeros in front. Returns the number of bytes corrected, -1 when there are too many errors.
int rsCorrect(uint8_t* word, int n, int parity, int first);

// One stream of bits.
class PacketFec {
public:
    void reset();
    // One bit: [raw] as sent on the air (either polarity), [data] after descrambling and NRZI.
    // Frames that end with it are appended to [out].
    void bit(int raw, int data, std::vector<PacketFrame>& out);
    // the same where nothing but NRZI lies between the two
    void bit(int raw, std::vector<PacketFrame>& out) {
        int d = raw == last_;
        last_ = raw;
        bit(raw, d, out);
    }
    // a tag was found and its block is being received
    bool inFx25() const { return fxTag_ >= 0; }

private:
    void fx25(int b, std::vector<PacketFrame>& out);
    void il2p(int b, std::vector<PacketFrame>& out);
    bool il2pHeader();
    // false: the four bytes behind the packet were not its CRC
    bool il2pEnd(std::vector<PacketFrame>& out);

    int last_ = 0;
    // FX.25
    uint64_t tag_ = 0;
    int fxTag_ = -1;
    size_t fxBits_ = 0;
    uint8_t fxBlock_[255] = {0};
    // IL2P
    enum { Sync, Header, Payload, Crc } state_ = Sync;
    uint32_t acc_ = 0;
    int flip_ = 0, got_ = 0, need_ = 0;  // polarity; bits received and wanted in this state
    std::vector<uint8_t> buf_;
    uint8_t head_[13] = {0};             // header, corrected and descrambled
    int headFixed_ = 0;
};

// The frames of several demodulators of one signal: what ends within [window] of the first one is the
// same packet; the copy with the CRC, then the one with the fewest corrections, is kept.
class PacketPick {
public:
    explicit PacketPick(long window) : window_(window) {}
    void add(PacketFrame f, long now);
    // moves the frame to [out] once the window is over
    void step(long now, std::vector<PacketFrame>& out);
    void reset() { have_ = false; }

private:
    long window_, since_ = 0;
    bool have_ = false;
    PacketFrame best_;
};

// FX.25 and IL2P at 1200 Bd AFSK (1200 / 2200 Hz) on the FM discriminator output at 48 kHz. Plain
// AX.25 is not reported: at this speed multimon-ng reads it. Both tones are measured over one bit;
// several deciders weigh them differently, for senders with and without pre-emphasis.
class AfskFecDecoder {
public:
    static constexpr int kRate = 48000, kBaud = 1200;
    AfskFecDecoder() { reset(); }
    void reset();
    void feed(const float* x, size_t n);
    std::vector<PacketFrame> poll();  // thread-safe

private:
    static constexpr int kBit = kRate / kBaud, kTable = 240, kDeciders = 5;
    struct Decider { float prev = 0, t = 0; PacketFec fec; };
    float table_[kTable][4];
    float hist_[kBit][4];
    double sum_[4];
    int at_ = 0, phase_ = 0;
    long now_ = 0;
    Decider dec_[kDeciders];
    PacketPick pick_{kRate / 50};
    std::mutex mtx_;
    std::vector<PacketFrame> out_;
};

// FX.25 and IL2P at 300 Bd on shortwave: takes the bits of the receivers of HfPacketDecoder (Java),
// which lie side by side in frequency.
class HfFecDecoder {
public:
    static constexpr int kBranches = 9;
    void reset();
    // the next bits (0 or 1) of one receiver; receiver 0 comes first in each round
    void bits(int branch, const uint8_t* b, size_t n);
    std::vector<PacketFrame> poll();  // thread-safe

private:
    PacketFec fec_[kBranches];
    long now_ = 0;         // bits of receiver 0
    PacketPick pick_{75};  // a quarter of a second
    std::mutex mtx_;
    std::vector<PacketFrame> out_;
};
