// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// DVB-T2 receiver (ETSI EN 302 755): samples of a HackRF or an RTL stick in, transport stream of one
// PLP out. Base profile and T2-Lite, one transmitter mode (SISO), 1K to 32K, all pilot patterns.
//
//   first thread   samples -> elementary rate 1/T (tuning and clock error taken out in one step),
//                  P1, frame timing, FFT, tracking of carrier and clock on the pilots
//   second thread  channel estimate, equaliser, L1 signalling, frequency and time deinterleaver
//   workers        cell deinterleaver, soft bits, LDPC, BCH, BBFRAMEs -> packets in order
//
// Without start() everything runs in the caller's thread, the same way every time.
//
// What it wants of the sample rate: 1.09 / T or more, so 10 MS/s for 8 MHz and 2.4 for 1.7 MHz.
#include "common.h"
#include <array>
#include <atomic>
#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace dvb {

class DvbT2Rx : public SampleSink {
public:
    enum Bandwidth : int { kAuto = 0, k1_7, k5, k6, k7, k8 };
    enum Profile : int { kAny = 0, kBase, kLite };
    static double elementaryRate(int bw);   // 1/T in Hz
    static double bandwidthHz(int bw);

    struct Plp {
        int id = 0, type = 0, group = 0;    // type 0 common, 1, 2 data
        bool ts = false, shortFrame = false, rotated = false, hem = false;
        int mod = 0;                        // t2::Mod
        int rate = 0;                       // dvb::Rate, -1 unknown
        int blocks = 0;                     // FEC blocks in the last frame
        int tiBlocks = 0, tiFrames = 0;     // time interleaving: blocks per frame, frames per block
    };
    struct Status {
        bool p1 = false;                    // a T2 preamble was found
        bool locked = false;                // L1 is being decoded
        bool data = false;                  // FEC blocks of the PLP come through
        int bandwidth = 0;
        bool lite = false, miso = false, unsupported = false;
        int fft = 0;                        // 1024 .. 32768
        int gi = -1;                        // t2::Gi
        int pp = 0;                         // 1 .. 8
        bool extended = false, fef = false;
        int symbols = 0;                    // per frame
        double frameMs = 0;
        int cellId = 0, networkId = 0, systemId = 0;
        std::vector<Plp> plps;
        int plp = -1;                       // the one followed (its id)
        double cfoHz = 0, ppm = 0;          // corrected
        double snr = 0;                     // dB, on the pilots
        double mer = 0;                     // dB, on the cells of the PLP
        double spreadUs = 0;                // echoes: from the first to the last path
        double iterations = 0;              // LDPC, average
        uint64_t frames = 0, l1Errors = 0, blocks = 0, blockErrors = 0, packets = 0, dropped = 0;
        double failing = 1;                 // share of bad blocks lately
        double bitrate = 0;                 // of the PLP's BBFRAME data, bit/s
    };

    DvbT2Rx();
    ~DvbT2Rx() override;

    // Between streams only.
    void setup(double sampleRate, int bandwidth = kAuto, int profile = kAny);
    void setOffset(double hz);              // where the channel's centre is in the band (default 0)
    // The PLP to follow; -1: the first one with data. Any time.
    void setPlp(int id);
    void setMaxIterations(int n);
    void start(int fecThreads = 2);
    void stop();                            // waits for what is under way
    void flush();                           // tests: everything received so far is decoded

    void onSamples(const uint8_t* cu8, size_t nBytes) override;
    void process(const cf* z, size_t n);

    Status status() const;
    // For the app, fields separated by 0x1F: stage (0 searching, 1 P1 found, 2 L1 read, 3 packets without errors),
    // FFT, guard interval ("19/256"), pilot pattern, extended, T2-Lite, MISO, cell, network and system number, SNR,
    // offset, clock, echoes in us, iterations, blocks, bad ones, packets, lost (blocks and gaps of the samples),
    // bit/s, PLP followed, PLPs: "id:type:modulation:rate:TS:rotated:short:HEM:blocks" each, separated by ';'
    std::string state() const;
    // seconds of processor time per stage since the start: resampling, P1 and sync, FFT and tracking,
    // channel and equaliser, cells to the interleaver, soft bits, LDPC, BCH and packets
    std::array<double, 8> load() const;
    // Equalised cells of the PLP for a constellation, the newest ones, unit mean power
    void constellation(std::vector<cf>& out) const;

    // On a worker thread, packets of 188 bytes in order, one call at a time.
    std::function<void(const uint8_t* packets, size_t count)> onTs;

    struct Impl;
private:
    std::unique_ptr<Impl> p_;
};

}  // namespace dvb
