// SPDX-License-Identifier: GPL-2.0-or-later
// Receiver for 9600 Bd packet radio (G3RUH FSK, AX.25): works on the FM discriminator output of
// the NFM receiver at 48 kHz (5 samples per bit, 25 kHz channel filter):
//   - low-pass at 0.6 x bit rate against the discriminator noise, which rises with frequency,
//   - decision level half way between the tracked positive and negative peaks, so a frequency
//     offset of the sender needs no settling time (the scrambled signal has no usable mean),
//   - bit clock from the level crossings, the bit is read in its middle (interpolated),
//   - descrambler 1 + x^12 + x^17, then NRZI (no change = 1): either polarity decodes,
//   - HDLC: flags 0x7E (also shared between frames), bit de-stuffing, abort on seven ones,
//   - a frame is kept when its CRC-16/X.25 fits and it starts with an AX.25 address field (7-bit
//     printable characters shifted left, the low bit set only in the last address): on noise
//     alone the CRC by itself would pass a frame every few hours. Satellites put more than
//     A-Z and 0-9 into their callsigns ("GS-H20"), so the characters are not checked further.
// FX.25 and IL2P (packet_fec.h) are read from the same bits, IL2P from those before the descrambler.
// An FX.25 packet holds the plain frame too: plain frames that end inside its block wait for the end
// of the block, and the same frame is handed out once.
// Frames are handed out as received, without the two CRC bytes.
#pragma once
#include "packet_fec.h"
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <vector>

// HDLC deframing (ISO/IEC 13239) of decoded bits (after NRZI): flags 0x7E, also shared between
// frames, bit de-stuffing, abort on seven ones, octets LSB first. Used by PacketDecoder and
// Hdlc4800Decoder.
class HdlcDeframer {
public:
    enum Event { None, Flag, Frame };
    explicit HdlcDeframer(size_t maxFrame) : max_(maxFrame) {}
    void reset();
    // One bit. Flag: a flag ended, a frame may start after it. Frame: the flag also closed a frame
    // of whole octets (frame(), with its two FCS octets), and the next may start after it.
    Event bit(int b);
    const std::vector<uint8_t>& frame() const { return done_; }
    // the last two octets of [p, p+n) are the CRC-16/X.25 of the ones before (low octet first)
    static bool fcsOk(const uint8_t* p, size_t n);

private:
    size_t max_;
    uint32_t hdlc_ = 0;  // last bits, newest at bit 0
    bool inFrame_ = false;
    std::vector<uint8_t> buf_, done_;
    int cur_ = 0, nbits_ = 0;
};

class PacketDecoder {
public:
    static constexpr int kRate = 48000;
    static constexpr int kBaud = 9600;
    static constexpr size_t kMaxFrame = 1024;  // bytes with CRC; AX.25 needs 330 at most

    // clears sync and pending frames
    void reset();
    // discriminator samples at 48 kHz (any scale and sign)
    void feed(const float* x, size_t n);
    // frames with valid CRC since the last call (thread-safe)
    std::vector<PacketFrame> poll();
    long frames() const { return frames_.load(); }

    // CRC-16/X.25 (reflected 0x1021, start and final XOR 0xFFFF; "123456789" gives 0x906E)
    static uint16_t crc16(const uint8_t* p, size_t n);
    // true when [p, p+n) starts with a complete AX.25 address field followed by a control byte
    static bool ax25Addresses(const uint8_t* p, size_t n);

private:
    void bit(int raw);
    void endFrame(const std::vector<uint8_t>& f);
    void hand(PacketFrame f);

    static constexpr int kTaps = 21;
    float taps_[kTaps] = {0};
    float hist_[kTaps] = {0};
    int histPos_ = 0;
    float hi_ = 0, lo_ = 0, prev_ = 0, t_ = 0;
    uint32_t scr_ = 0;   // received bits for the descrambler
    int prevD_ = 0;      // last descrambled bit (NRZI)
    HdlcDeframer hdlc_{kMaxFrame};
    PacketFec fec_;
    std::vector<PacketFrame> fecOut_, held_;  // held_: plain frames inside a running FX.25 block
    std::mutex mtx_;
    std::vector<PacketFrame> out_;
    std::atomic<long> frames_{0};
};
