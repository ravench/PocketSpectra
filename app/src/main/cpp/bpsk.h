// SPDX-License-Identifier: GPL-2.0-or-later
// Telemetry of amateur satellites in BPSK, 1200 to 9600 Bd, from the complex channel samples
// (48 kHz, after the channel filter):
//   - coarse frequency from the averaged spectrum (a window as wide as the signal slid over it), fine
//     frequency from the squared differential products, which hold no data (+-1/4 of the symbol rate),
//   - root raised cosine filter (roll-off 0.35), symbol clock from the line of |x|^2 at the symbol rate,
//   - differential detection: each symbol against the one before, so no carrier phase is needed.
// Two framings are looked for in the same symbols at once:
//   AO-40 FEC (FUNcube-1, Nayif-1, JY1SAT; P. Karn KA9Q and J. Miller G3RUH, 2002): 5200 symbols, every
//     80th one of 65 sync symbols, a block interleaver of 80 x 65, convolutional code r = 1/2, K = 7 with
//     soft decision, CCSDS scrambler, two interleaved Reed-Solomon codes (160,128): 256 bytes,
//   AX.25 with NRZI, plain and G3RUH scrambled, kept when the CRC-16 fits (as packet.h).
#pragma once
#include <array>
#include <atomic>
#include <complex>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <vector>
#include "packet.h"

// The AO-40 FEC frame from soft symbols (positive = no phase change = 1).
class Ao40Fec {
public:
    static constexpr int kSymbols = 5200, kSync = 65, kRows = 80, kBytes = 256;
    void reset();
    // One symbol; true when it completed a frame (frame(), errors()).
    bool symbol(float s);
    const std::array<uint8_t, kBytes>& frame() const { return frame_; }
    int errors() const { return errors_; }  // bytes the Reed-Solomon codes put right
    long syncs() const { return syncs_; }   // times the sync symbols were found, with or without a frame
    // sync symbol [i] of 65, 1 or 0
    static int syncBit(int i);
    // byte [i] of the CCSDS scrambler, x^8 + x^7 + x^5 + x^3 + 1 from all ones
    static uint8_t scrambler(int i);
    static constexpr int kPolyA = 0x4F, kPolyB = 0x6D;  // the second one's symbols are inverted
    // Reed-Solomon (255,223) of the CCSDS, conventional basis, shortened to [n] bytes with 32 parity
    // bytes at the end: puts errors right in place, returns their number or -1.
    static int rsDecode(uint8_t* cw, int n);

private:
    bool decode();
    std::array<float, kSymbols> buf_{};
    int pos_ = 0, have_ = 0, errors_ = 0;
    long syncs_ = 0;
    std::array<uint8_t, kBytes> frame_{};
};

class BpskDecoder {
public:
    static constexpr int kRate = 48000;
    struct Frame {
        bool fec;                    // an AO-40 FEC frame of 256 bytes, else AX.25 without the CRC
        int errors;                  // FEC: bytes put right
        std::vector<uint8_t> data;
    };
    // symbol rate 1200, 2400, 4800 or 9600; clears everything
    void setBaud(int baud);
    int baud() const { return baud_; }
    void feed(const std::complex<float>* x, size_t n);
    // frames since the last call (thread-safe)
    std::vector<Frame> poll();
    float offsetHz() const { return offPub_.load(); }   // where the signal lies in the channel
    // 0 (noise) to 1 (clean): how well the symbols line up; above about 0.3 there is a BPSK signal
    float quality() const { return qualPub_.load(); }
    long syncs() const { return syncPub_.load(); }

private:
    using cf = std::complex<float>;
    void baseband(cf x);
    void symbol(cf y);
    void spectrum();
    int baud_ = 0;
    double fs_ = 0, sps_ = 0;
    int dec_ = 1;
    // decimation
    std::vector<float> lp_;
    std::vector<cf> lpHist_;
    size_t lpPos_ = 0;
    int decCount_ = 0;
    // coarse frequency
    std::vector<cf> seg_;
    std::vector<float> psd_, shape_, window_;
    std::vector<cf> twiddle_;
    size_t segPos_ = 0;
    int spectra_ = 0, away_ = 0;
    double nco_ = 0;                 // Hz
    std::complex<double> osc_{1, 0};
    // matched filter and clock
    std::vector<float> mf_;
    std::vector<cf> mfHist_;
    size_t mfPos_ = 0;
    std::array<cf, 4> y_{};
    double u_ = 0, next_ = 0;        // time in symbols: now, and of the next symbol
    std::complex<double> clock_{0, 0};
    // detection
    cf last_{};
    std::complex<double> sq_{0, 0};
    double mag_ = 0;
    int run_ = 0, block_ = 0;
    // framings
    Ao40Fec fec_;
    HdlcDeframer plain_{PacketDecoder::kMaxFrame}, g3ruh_{PacketDecoder::kMaxFrame};
    uint32_t scr_ = 0;
    std::atomic<float> offPub_{0}, qualPub_{0};
    std::atomic<long> syncPub_{0};
    std::mutex mtx_;
    std::vector<Frame> out_;
};
