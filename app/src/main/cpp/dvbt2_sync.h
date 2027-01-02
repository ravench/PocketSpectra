// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// First half of the DVB-T2 receiver: from samples to the carriers of one OFDM symbol after another.
// Finds P1 (S1, S2, tuning error), the guard interval, the clock error from the distance of two P1,
// reads L1-pre, then follows carrier and clock on the pilots and the frames on their P1.
#include "dvbt2_fft.h"
#include "dvbt2_frame.h"
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <vector>

namespace dvb::t2 {

double threadSeconds();  // processor time of this thread

// Tuning and conversion to the elementary rate in one go, with positions that can be taken back.
class Front {
public:
    void init(double fs, double fe, double offsetHz);
    void push(const float* re, const float* im, size_t n);
    // samples up to (not including) output sample `end` are there; false: input is missing
    bool ensure(int64_t end);
    const float* re(int64_t at) const { return yr_.data() + (at - base_); }
    const float* im(int64_t at) const { return yi_.data() + (at - base_); }
    int64_t base() const { return base_; }
    int64_t made() const { return base_ + (int64_t)yr_.size(); }
    void drop(int64_t before);
    void setHz(double hz);              // tuning error, from the next sample made
    void setClock(double eps);          // the sender's clock against ours, 1 + eps input per output step
    void slip(double samples);          // output samples, from the next one made
    void rewind(int64_t at);            // make sample `at` and all behind it again
    double hz() const { return hz_; }
    double clock() const { return eps_; }
    double elementary() const { return fe_; }
    size_t pending() const { return xr_.size(); }

private:
    struct Seg { int64_t out; double in, step; };
    void mix(int64_t from, int64_t to);
    template <int T> void filter(double in, double step, size_t n, int64_t mixBase, float* r, float* i) const;
    double fs_ = 1, fe_ = 1, offset_ = 0, hz_ = 0, eps_ = 0;
    int taps_ = 24;
    std::vector<float> h_;
    std::vector<float> xr_, xi_;        // input, from xBase_
    int64_t xBase_ = 0;
    std::vector<float> yr_, yi_;        // output, from base_
    int64_t base_ = 0;
    std::vector<Seg> seg_;
    // oscillator
    double phase_ = 0, turn_ = 0;
    int64_t phaseAt_ = 0;
    alignas(16) float tc_[64], ts_[64];
    std::vector<float> mr_, mi_;
};

// Channel between pilot bearing carriers: Wiener filter for delays spread evenly over a given width
class Interpolator {
public:
    static constexpr int kTaps = 12;
    // width: of the delays as a share of the FFT length; snr of one pilot value
    void init(int dx, int pilots, float width, float snr);
    void run(const float* hr, const float* hi, float* outR, float* outI) const;  // [(pilots - 1) * dx + 1], 32 more are written
    float gain() const { return gain_; }    // noise that stays
private:
    template <int L> void go(const float* hr, const float* hi, float* outR, float* outI) const;
    int dx_ = 0, n_ = 0, lanes_ = 4, wq_ = -1, sq_ = -1;
    float gain_ = 1;
    std::vector<float> w_;                  // [offset of the window][tap][lane]
};

struct FrameInfo {
    std::shared_ptr<const FrameMap> map;
    L1Pre pre;
    uint64_t number = 0;                // counts frames received, a gap is a frame lost
    bool fresh = false;                 // the first one after a search
    double seconds = 0;                 // from the last frame's start to this one's
    float width = 0;                    // of the delays, as a share of the FFT length, centred on zero
    double spread = 0;                  // of the echoes, samples
    float noise = 0;                        // of one carrier, from the impulse response
};

struct Symbol {
    int l = 0;                          // -1: reception lost
    std::shared_ptr<const FrameInfo> f;
    std::vector<float> re, im;          // by carrier, delays centred
    float c = 1, s = 0;                 // common phase against the frame's first symbol: e^(j phi)
};

class Sync {
public:
    struct Info {
        bool p1 = false, tracking = false, miso = false, unsupported = false;
        int bandwidth = 0, s1 = 0, s2 = 0, fft = 0, gi = -1;
        double cfoHz = 0, ppm = 0;
        uint64_t preErrors = 0;
    };
    void init(double fs, int bandwidth, int profile, double offsetHz);
    void setOffset(double hz) { offset_ = hz; init(fs_, wantBw_, profile_, hz); }
    void feed(const float* re, const float* im, size_t n);
    std::function<void(std::shared_ptr<Symbol>)> onSymbol;
    std::shared_ptr<Symbol> blank();    // from the pool
    void recycle(std::shared_ptr<Symbol> s);
    Info info() const { std::lock_guard<std::mutex> lk(mx_); return info_; }
    std::atomic<bool> readPre{false};   // the second half asks for L1-pre to be read again
    double seconds[3] = {0, 0, 0};      // resampling, search and P1, FFT and tracking

private:
    enum State { kSearch, kGuard, kNext, kFrame, kCheck, kGap };
    struct P1 { int64_t at = 0; double metric = 0; float cr = 0, ci = 0, br = 0, bi = 0; int s1 = -1, s2 = -1; double cfo = 0, late = 0; bool ok = false; };
    void startSearch(bool nextBandwidth);
    bool step();
    bool ensure(int64_t end);
    bool scan(int64_t from, int64_t count, double threshold, P1& best);
    int find(int64_t end, P1& p);       // 1 found, 0 more samples, -1 not up to `end`
    bool decode(P1& p);
    bool wanted(int s1) const;
    bool guard();
    bool symbol();
    void transform(int64_t at);         // FFT of the window there
    void response(float& top, float& floor);
    bool delays();                      // window and delay ramp from P2; true: take the symbol again
    void take(Symbol& s, int l);
    void track(Symbol& s, int l);
    int l1Pre();                        // 1 as before, 2 new shape, 0 not read
    float width() const;
    bool coarse();
    bool check();
    void beginFrame(int64_t at);
    void setMode(const Mode& m);
    void publish();

    double fs_ = 10e6, offset_ = 0;
    int wantBw_ = 0, bw_ = 5, profile_ = 0;
    std::vector<int> order_;
    size_t turn_ = 0;
    Front in_;
    Fft fft_, fftP1_, fftCir_;
    State state_ = kSearch;
    int64_t at_ = 0;                    // where the state is reading
    int64_t searched_ = 0;
    P1 first_;
    std::vector<double> sumC_, sumB_;
    int log2n_ = 0, gi_ = 0;
    // frame
    std::shared_ptr<const FrameMap> map_;
    bool known_ = false;                // map_ comes from L1-pre
    L1Pre pre_;
    int64_t frameAt_ = 0, lastFrameAt_ = 0, expected_ = 0, gapAt_ = 0;
    int p1Off_ = 0;                     // where the P1 is seen, against frameAt_ (the middle of the echoes)
    int l_ = 0, back_ = 0, missed_ = 0, preBad_ = 0, sincePre_ = 0;
    bool fine_ = false, settled_ = false, fresh_ = true;
    bool young_ = true;                // the first frame after the search
    uint64_t number_ = 0;
    double centre_ = 0, spread_ = 0;    // delays seen in the window, samples
    float noise_ = 1e-6f;
    std::vector<float> echo_;
    Interpolator ip_;
    std::vector<float> rampR_, rampI_;
    std::vector<float> refR_, refI_;
    std::vector<uint8_t> refOk_;
    double lastPhi_ = 0;
    std::vector<std::shared_ptr<Symbol>> held_;
    std::shared_ptr<FrameInfo> frame_;
    std::vector<float> tr_, ti_;
    mutable std::mutex mx_;
    Info info_;
    std::mutex poolMx_;
    std::vector<std::shared_ptr<Symbol>> pool_;
};

}  // namespace dvb::t2
