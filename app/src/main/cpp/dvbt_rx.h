// SPDX-License-Identifier: GPL-2.0-or-later
// DVB-T receiver (EN 300 744), software only: 2K and 8K, all guard intervals, QPSK, 16QAM and
// 64QAM, hierarchical modes (high or low priority stream), any channel width: 8, 7, 6 and 5 MHz with a
// HackRF, the narrow ones radio amateurs use (2 MHz and less) with an RTL stick too.
//
// Samples -> carrier shift and resampling to 8/7 of the channel width -> search for the guard
// interval (mode, guard, fine frequency) -> continual pilots (whole carriers) -> per symbol: FFT,
// common phase, frequency and clock loops, scattered pilots interpolated in time (linear over 4
// symbols) and frequency (Wiener), TPS -> soft bits weighted by the carrier's own quality ->
// deinterleavers -> Viterbi, RS and dispersal (dvb_fec.h) -> transport stream packets.
#pragma once
#include <array>
#include <atomic>
#include <condition_variable>
#include <deque>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "common.h"
#include "dvb_fec.h"

struct kiss_fft_state;

namespace dvb {

class DvbtRx : public SampleSink {
public:
    struct Params {               // from the TPS
        int bits = 2;             // per carrier: 2, 4, 6
        int hierarchy = 0;        // 0 none, else alpha 1, 2, 4
        int rateHp = R1_2, rateLp = R1_2;
        int guard = 0;            // 0: 1/32, 1: 1/16, 2: 1/8, 3: 1/4
        int mode = 0;             // 0: 2K, 1: 8K, 2: 4K
        bool operator==(const Params& o) const {
            return bits == o.bits && hierarchy == o.hierarchy && rateHp == o.rateHp && rateLp == o.rateLp && guard == o.guard && mode == o.mode;
        }
    };
    struct Status {
        int stage = 0;            // 0 searching, 1 OFDM found, 2 TPS read, 3 transport stream
        int fft = 0, guard = 0;   // 2048 or 8192; 32, 16, 8 or 4 (1/n)
        Params p;
        int cellId = -1;
        float snrDb = 0;          // on the pilots
        double offsetHz = 0;      // of the carrier
        double clockPpm = 0;
        float delayUs = 0;        // length of the echoes
        uint64_t packets = 0, bad = 0, corrected = 0;  // since the start: bytes corrected
        uint64_t dropped = 0;     // symbols the error correction had no time for
    };
    static double elementary(double bandwidthHz) { return bandwidthHz * 8 / 7; }

    DvbtRx();
    ~DvbtRx() override;
    // fs: rate of the samples, at least 8/7 of the channel width; offsetHz: place of the channel's middle in them
    void setup(double fs, double bandwidthHz, double offsetHz = 0);
    void setLowPriority(bool on) { lp_.store(on); }  // hierarchical: the second stream
    std::function<void(const uint8_t* pkt, bool bad)> onPacket;
    void onSamples(const uint8_t* cu8, size_t nBytes) override;
    void feed(const cf* x, size_t n);
    // Error correction on a thread of its own; stop before setup().
    void startThread();
    void stopThread();
    Status status() const { std::lock_guard<std::mutex> l(stM_); return st_; }
    // for the app, fields separated by 0x1F: stage, fft, guard, bits, hierarchy, rates (high, low: 0 1/2 ... 4 7/8),
    // cell, SNR, offset, clock, echoes in us, packets, bad ones, corrected bytes, dropped symbols
    std::string state() const;

private:
    void reset();
    void resample(const cf* x, size_t n);
    bool search();
    bool wholeCarriers();
    void enterTracking();
    void symbol();
    void data(int64_t l);
    void readTps(int bit);
    void moveWindow(int d);
    void placeWindow(const std::vector<cf>& y);
    void designInterpolator();
    void decode(const std::vector<uint8_t>& soft, int rate);
    void deliver(std::vector<uint8_t>&& soft, int rate);
    void applyTps(const uint8_t* s);
    void fft(kiss_fft_state* cfg, const cf* in, cf* out);

    double fs_ = 0, bw_ = 0, base_ = 0;  // base: offset in cycles per output sample
    std::atomic<bool> lp_{false};
    // carrier shift and resampler
    double inc_ = 0;                 // cycles per output sample to take off
    double ncoPh_ = 0, ratio0_ = 1, clock_ = 0, rpos_ = 0;
    int taps_ = 0;
    static constexpr int kPhases = 256;
    std::vector<float> bank_, xi_, xq_;
    size_t xn_ = 0;
    std::vector<cf> in_;
    std::vector<cf> b_;              // at the elementary rate
    size_t pos_ = 0;                 // start of the next symbol's window
    // OFDM
    enum { Search, Track } state_ = Search;
    int N_ = 0, G_ = 0, K_ = 0, nd_ = 0;
    std::array<kiss_fft_state*, 2> fftCfg_{};
    std::array<kiss_fft_state*, 2> delayCfg_{};
    std::vector<int> cont_[2], tps_[2], perm_[2], inv_[2], data_[2][4];
    std::vector<int8_t> sign_;       // of the pilots, by carrier
    std::vector<cf> ramp_, tmp_, spec_;
    static constexpr int kRing = 8;
    std::vector<cf> ring_[kRing];    // carriers of the last symbols, phase and window taken off
    int64_t l_ = 0;                  // symbols since tracking began
    double phase_ = 0;
    int scat_ = -1, scatMiss_ = 0;   // l + scat_ mod 4 = position of the scattered pilots
    int bad_ = 0;
    float noise_ = 0, sig_ = 0;
    static constexpr int kTap = 12;
    struct Weights { int first; std::array<float, kTap> w; };
    std::vector<Weights> wien_;      // by carrier
    std::vector<cf> h3_, h_;
    int sinceMove_ = 0;
    // TPS
    std::vector<uint8_t> tb_;
    bool tpsOk_ = false;
    int tpsMiss_ = 0, tpsAge_ = 0;
    int cellHalf_[2] = {-1, -1};
    Params p_;
    // decoding
    std::vector<uint8_t> soft_, xy_, hard_;
    std::vector<float> llr_;
    Viterbi vit_;
    DvbSOuter outer_;
    int vitRate_ = -1;
    std::atomic<bool> fecReset_{false};
    std::thread th_;
    std::mutex qm_;
    std::condition_variable qc_;
    std::deque<std::pair<std::vector<uint8_t>, int>> q_;
    std::vector<std::vector<uint8_t>> spare_;
    bool run_ = false;
    mutable std::mutex stM_;
    Status st_;
    std::atomic<int64_t> lastGood_{0};
};

}  // namespace dvb
