// SPDX-License-Identifier: GPL-2.0-or-later
// Demodulators of amateur digital television over DVB-S (EN 300 421) and DVB-S2 (EN 302 307-1), from
// the samples of the stick to transport stream packets. No threads in here: dvbs_rx.h adds them, the
// host test calls the parts directly.
//   DvbFront    mixes the signal to 0 Hz, filters and decimates, matched filter (root raised cosine)
//               in a polyphase bank that also follows the symbol clock (Gardner) -> one sample a symbol
//   S2Demod     frame search on the PLHEADER (differential, so any carrier offset), PLSCODE, carrier
//               phase over the frame by a Kalman smoother on headers, pilots and decided symbols,
//               descrambling, soft bits, deinterleaving -> S2Frame for the LDPC decoder
//   S1Demod     carrier (fourth power, then a decision directed loop), code rate, phase and spectrum
//               sense tried out with the Viterbi decoder -> TS packets
#pragma once
#include "common.h"
#include "dvb_fec.h"
#include <functional>
#include <memory>
#include <vector>

namespace dvb {

struct FftPlan;  // kiss_fft
// forward transform in place, n a power of two
void fftInPlace(std::vector<cf>& x);

// Mixer to 0 Hz and decimating low-pass, planar output.
class Channel {
public:
    // flat to pass, 60 dB down from out - pass (what folds onto the band) at the rate fs / decim
    void setup(double fs, double hz, double pass, int decim);
    double rate() const { return fs_ / decim_; }
    void setHz(double hz);
    double hz() const { return hz_; }
    static constexpr size_t kBlock = 256;
    // n up to kBlock; returns the number of samples written to x, y (kBlock each)
    size_t feed(const cf* in, size_t n, float* x, float* y);
private:
    double fs_ = 0, hz_ = 0;
    int decim_ = 1;
    cf ph_{1, 0};
    std::vector<cf> rot_;
    std::vector<float> h_, di_, dq_;
    size_t dn_ = 0;     // valid samples in di_/dq_
    size_t dpos_ = 0;   // start of the next output's window
};

class DvbFront {
public:
    // input rate, symbol rate, offset of the signal from the stick's centre, roll-off
    void setup(double fs, double rs, double offsetHz, float alpha);
    void setRolloff(float alpha);
    void setLoop(double bn);  // clock loop, noise bandwidth of the symbol rate
    void follow(double hz) { target_ = hz; }  // follows the carrier in steps too small to disturb the phase loop
    double offsetHz() const { return ch_.hz(); }
    double baseHz() const { return hz0_; }  // 0 Hz of the symbols given out
    double clockPpm() const { return -adj_ * 1e6; }
    double symbolRate() const { return rs_; }
    double inputRate() const { return fs_; }
    // samples in -> symbols appended to out. What follow() moved the mixer is turned back in the
    // symbols, so whoever follows the carrier sees one steady oscillator.
    void feed(const cf* in, size_t n, std::vector<cf>& out);
private:
    void design();
    double fs_ = 0, rs_ = 0, hz0_ = 0, target_ = 0;
    float alpha_ = 0.35f;
    double fi_ = 0;
    Channel ch_;
    // polyphase matched filter
    static constexpr int kPhases = 128;
    int taps_ = 0;
    std::vector<float> bank_;
    std::vector<float> mi_, mq_;
    size_t mn_ = 0;
    double mpos_ = 0;
    double step_ = 0, adj_ = 0;
    double kp_ = 0, ki_ = 0;
    bool half_ = false;
    cf mid_{0, 0}, prev_{0, 0};
    float pwr_ = 0;
    cf back_{1, 0};
};

struct Modcod { int bits, rate; };           // bits per symbol (0: reserved or dummy)
const Modcod& modcod(int m);                 // 0..31
std::string modcodName(int m);               // "8PSK 3/4"
float s2Threshold(int m);                    // Es/N0 in dB for quasi error free reception (table 13)
const std::vector<cf>& constellation(int bits, int rate);  // mean power 1
int s2FrameLen(int plscode);                 // symbols of a PLFRAME, 0 = reserved

struct S2Frame {
    int modcod = 0;
    bool shortFrame = false, pilots = false;
    float esn0 = 0;            // dB
    uint64_t seq = 0;
    std::vector<int8_t> llr;   // in codeword order
};

class S2Demod {
public:
    void reset(double rs);
    void setInverted(bool) {}
    // symbols in; a finished frame is given to onFrame
    std::function<void(S2Frame&&)> onFrame;
    void feed(const cf* s, size_t n);
    bool locked() const { return track_; }
    // cycles per symbol: carrier offset against 0 Hz of the symbols
    double freq() const { return f_; }
    float esn0() const { return snrDb_; }
    float mer() const { return merDb_; }
    int plscode() const { return pls_; }
    bool inverted() const { return inv_; }
    uint64_t missed() const { return missed_; }
    // some recent symbols after the carrier recovery
    std::vector<cf> points;
private:
    struct Peak { size_t pos; int pls; float score; bool inv; double f; };
    bool hunt();
    // SOF and PLSCODE differentials at i: score 0..1 (1 = clean), with the carrier offset
    float metric(size_t i, double* f, bool* inv) const;
    // all 90 symbols against the 128 PLSCODEs around offset f (reach steps of 1/270): best code, its share of the energy
    int decodePls(size_t i, bool inv, double* f, float* score, int only, int reach) const;
    void frame(size_t len, int pls);
    std::vector<cf> b_;
    double rs_ = 1e6;
    bool track_ = false, inv_ = false;
    size_t scanned_ = 0;
    std::vector<Peak> peaks_;
    double f_ = 0;          // cycles per symbol
    double fCoarse_ = 0, fN_ = 0;
    int sure_ = 0;          // frames whose frequency was checked against the data
    int pls_ = -1;
    int miss_ = 0;
    float snrDb_ = 0, merDb_ = 0, n0_ = 0, q_ = 1;
    uint64_t seq_ = 0, missed_ = 0;
};

class S1Demod {
public:
    std::function<void(const uint8_t*, bool)> onPacket;
    void reset(double rs);
    void feed(const cf* s, size_t n);
    bool locked() const { return outer_.locked(); }
    double freq() const { return w_ / (2 * M_PI); }
    int rate() const { return rate_; }
    float mer() const { return merDb_; }
    float ber() const { return ber_; }        // before the Viterbi decoder
    void counts(uint64_t out[3]) const { outer_.counts(out); }
    bool inverted() const { return conj_; }
    std::vector<cf> points;
private:
    struct Hyp { int rate, phase, rot; bool conj; float score; };
    bool acquire();
    void carrier(const cf* s, size_t n);
    void search();
    void decode();
    static float tryHyp(const std::vector<cf>& s, const Hyp& h);
    static void soft(const cf& v, int rot, bool conj, uint8_t o[2]);
    std::vector<cf> in_, sym_;
    bool car_ = false;
    double w_ = 0, th_ = 0, rs_ = 1e6;
    float amp_ = 1;
    double lockLp_ = 0;
    std::vector<Hyp> hyps_;
    size_t hypAt_ = 0;
    size_t total_ = 0, base_ = 0;  // symbols so far; at the start of the last search
    int rate_ = -1, phase_ = 0, rot_ = 0;
    bool conj_ = false;
    size_t since_ = 0;         // symbols decoded under this hypothesis without the outer code's lock
    int pp_ = 0;               // place in the puncturing period
    std::vector<uint8_t> xy_, bits_, prevXy_;
    size_t done_ = 0;
    Viterbi vit_;
    DvbSOuter outer_;
    size_t rest_ = 0;          // symbols to let pass before the next search
    float merDb_ = 0, ber_ = 0;
    int bad_ = 0;
};

}  // namespace dvb
