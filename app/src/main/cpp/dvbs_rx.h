// SPDX-License-Identifier: GPL-2.0-or-later
// Receiver for amateur television over DVB-S and DVB-S2 (engine mode Dvbs): finds the signal around
// the tuned frequency and its symbol rate, tries both standards and hands out the transport stream.
//   processing thread  onSamples(): spectrum search, symbol rate from the line of the squared
//                      amplitude, then DvbFront (dvbs_demod.h) -> symbols
//   demodulator thread S2Demod or S1Demod
//   LDPC threads       one or two; the frames leave in their order
// Transport stream packets go to onTs, one call at a time.
#pragma once
#include "common.h"
#include "dvbs_demod.h"
#include <condition_variable>
#include <deque>
#include <functional>
#include <map>
#include <mutex>
#include <string>
#include <thread>

class DvbsRx : public SampleSink {
public:
    // Symbol rates used on QO-100 and the terrestrial repeaters
    static const std::vector<int>& commonRates();

    DvbsRx();
    ~DvbsRx() override;
    // rate 0: automatic. offsetHz: where the tuned frequency lies from the stick's centre; the signal
    // is searched within +-rangeHz of it. Starts anew; not while onSamples() may run.
    void configure(uint32_t inputRate, int symbolRate, double offsetHz, double rangeHz);
    void reset();   // ends the threads and forgets everything; the stream must be stopped
    void onSamples(const uint8_t* cu8, size_t nBytes) override;

    // Transport stream packets of 188 bytes; onNew: another signal begins. From the decoder threads.
    std::function<void(const uint8_t* p, size_t packets)> onTs;
    std::function<void()> onNew;
    // state for the app, fields separated by 0x1F, in the order of Status
    std::string state();
    std::vector<cf> points();
    // Tests: onSamples() waits instead of dropping when the threads are behind.
    void setLossless(bool on) { lossless_ = on; }
    void drain();   // waits until everything taken in is decoded (tests)

    struct Status {
        int phase = 0;            // 0 searching, 1 signal found (trying), 2 locked
        int standard = 0;         // 1 DVB-S, 2 DVB-S2
        std::string mode;         // "8PSK 3/4"
        bool shortFrame = false, pilots = false, inverted = false;
        int rolloff = 0;
        double symbolRate = 0, offsetHz = 0, clockPpm = 0;  // offsetHz from the stick's centre
        float mer = 0, margin = 0, ber = 0, iterations = 0;
        uint64_t frames = 0, badFrames = 0, corrected = 0, packets = 0, dropped = 0;
        int kind = 0;             // 0 unknown, 1 transport stream, 2 generic stream (no picture)
        int isi = -1;             // input stream when there are several
        int bitrate = 0;          // of the transport stream, bit/s
    };
    Status status();

private:
    struct Cand { double hz, rs; float score; };
    struct Block { int gen; double rs; std::vector<cf> s; };
    struct Job { int gen; dvb::S2Frame f; };
    struct Done { int gen; bool ok; int iters, fixed, kbch; std::vector<uint8_t> bits; };

    void search(const cf* x, size_t n);
    void findSignals();
    void measure(const cf* x, size_t n);
    void begin(double hz, double rs);  // a try at this place
    void next();                       // the candidate after this one, or the search again
    void track(size_t n);
    void demodLoop();
    void fecLoop();
    void deliver(Done&& d);            // under outMtx_
    void packet(int gen, const uint8_t* p);
    void startThreads();
    void stopThreads();

    uint32_t fs_ = 2400000;
    int wantRs_ = 0;
    double wantHz_ = 0, range_ = 100000;
    bool lossless_ = false;

    // processing thread
    enum Phase { Search, Measure, Try, Locked } ph_ = Search;
    std::vector<cf> in_, fftIn_;
    std::vector<float> psd_;
    int psdN_ = 0;
    size_t skip_ = 0;
    std::vector<Cand> cands_;
    size_t candAt_ = 0;
    dvb::Channel meas_;
    std::vector<cf> sq_;
    std::vector<float> sqPsd_;
    int sqN_ = 0;
    dvb::DvbFront front_;
    size_t trySyms_ = 0;       // symbols since begin()
    size_t lastGood_ = 0;      // trySyms_ at the last good frame
    uint64_t goodSeen_ = 0;
    bool narrow_ = false;
    std::atomic<int> gen_{0};  // counts the tries: what the threads still deliver of an older one is dropped

    // symbols to the demodulator
    std::mutex symMtx_;
    std::condition_variable symCv_, symSpace_;
    std::deque<Block> syms_;
    bool busy_ = false;
    // S2 frames to the LDPC threads
    std::mutex fecMtx_;
    std::condition_variable fecCv_, fecSpace_;
    std::deque<std::pair<uint64_t, Job>> jobs_;
    uint64_t jobSeq_ = 0;
    int fecBusy_ = 0;
    // results in order
    std::mutex outMtx_;
    std::map<uint64_t, Done> done_;
    uint64_t outSeq_ = 0;
    int outGen_ = -1;
    dvb::BbDeframer bb_;
    std::mutex tsWrite_;
    int tsGen_ = -1;

    std::vector<std::thread> threads_;
    std::atomic<bool> run_{false};

    // demodulator's news for the processing thread and the app
    std::mutex stMtx_;
    Status st_;
    std::vector<cf> pts_;
    std::atomic<int> goodGen_{-1};
    std::atomic<uint64_t> good_{0};     // good frames or packets
    std::atomic<bool> header_{false};   // the demodulator sees frames
    std::atomic<double> carrierHz_{0};  // measured from the base of the symbols
    std::atomic<int> rolloff_{0};
    std::atomic<uint64_t> pkts_{0};
    double rateT_ = 0;
    uint64_t rateP_ = 0;
};
