// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
// Composite video (CVBS) to pictures: the part that FM amateur television and AM television share
// (atv_rx.h). In: the demodulated video at any rate, white up, sync down, any level and offset.
// Out: 720 x 576 (625 lines, PAL) or 720 x 480 (525 lines, NTSC) pixels, 25 or 30 pictures a second.
//
//  1. Search: 48 lines of the signal are laid on top of each other with the period of a 625-line and
//     of a 525-line signal; the line sync is the only thing that stays in its place. The better
//     of the two gives the standard, the line's phase and (with setAutoPolarity) the polarity.
//  2. Line sync: the edge is looked for by a matched filter (mean of 1.2 us before minus mean of
//     2.2 us after it) around the place where it is due, a loop of second order follows it.
//  3. Field sync: broad pulses keep the level at the sync tip through most of a half line. Where
//     they begin, at the start or in the middle of a line, tells the first field from the second.
//     Sources without interlace (computers, cameras: only first fields) fill both rows.
//  4. Levels from the back porch and the sync tip: white is 7/3 (625) or 5/2 (525) of the sync's
//     height above blanking.
//  5. Colour: the line is mixed with a free-running carrier; the burst gives its phase and
//     strength, for PAL also the sign of V in this line. PAL averages the colour of two lines
//     (which cancels phase errors). No burst: black and white. SECAM: black and white.
#include "common.h"
#include <cstdint>
#include <mutex>
#include <vector>

class Cvbs {
public:
    static constexpr int kW = 720, kH = 576;

    struct Status {
        bool locked = false;       // line sync found and followed
        bool fields = false;       // field sync too: pictures come
        int lines = 0;             // 625 or 525, 0 before the first lock
        bool colour = false;       // burst there
        bool interlaced = false;
        bool inverted = false;     // polarity turned round
        float snrDb = 0;           // white over the noise on the back porch
        uint32_t frames = 0;       // pictures finished
    };

    explicit Cvbs(double fs = 16e6) { setRate(fs); }
    void setRate(double fs);
    void setAutoPolarity(bool on) { autoPol_ = on; }
    void reset();
    void feed(const float* v, size_t n);
    Status status() const;
    // The last finished picture as 0xAARRGGBB, kW x (576 or 480), when it is newer than *seq.
    bool picture(std::vector<uint32_t>& out, int* height, uint32_t* seq) const;

private:
    struct Std { int lines; double lineUs, actUs, actLenUs, white, fsc; int f1, f2, rows, v1, v2; };
    static const Std kStd[2];
    double us(double t) const { return t * 1e-6 * fs_; }
    float mean(double a, double b) const;  // of the buffer between two places
    bool acquire();
    bool line();
    void sync2(bool a, bool b);
    void render(int row, bool twice, double p);
    void colourLine(double p, bool keep);
    void publish();

    double fs_ = 16e6;
    bool autoPol_ = true;
    float sign_ = 1;
    std::vector<float> b_;      // video, sign applied
    std::vector<double> s_;     // its running sum: s_[i] = b_[0] + .. + b_[i-1]
    uint64_t abs_ = 0;          // number of b_[0] in the stream
    // line sync
    bool lock_ = false;
    int std_ = 0;
    double pos_ = 0, per_ = 0, nom_ = 0;
    float q_ = 0;               // share of edges found, smoothed
    float tip_ = 0, blank_ = 0, noise_ = 0;
    // field sync
    int lineNo_ = 0, sinceV_ = 0, lastV_ = 0, vBad_ = 0, field_ = 0, first_ = 0;
    bool inV_ = false, vLock_ = false, interlaced_ = false;
    int rowsDone_ = 0;
    // colour
    std::vector<float> cos_, sin_, taps_;   // carrier over one line, low pass of the colour
    std::vector<float> mi_, mq_, u_, v_, pu_, pv_, y_;
    cf bPrev2_{}, bPrev_{}, ref_{};
    float drift_ = 0, sw_ = 0, burst_ = 0;
    bool colour_ = false;
    double fscSet_ = 0;
    // pictures
    std::vector<uint32_t> work_, done_;
    int doneH_ = kH;
    uint32_t seq_ = 0, from_ = 0;  // pictures finished in all, and at the last reset
    mutable std::mutex mtx_;
    Status st_;
};
