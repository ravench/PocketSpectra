// SPDX-License-Identifier: GPL-2.0-or-later
// Shared parts of the radiosonde decoders for Graw DFM and Meteomodem M10/M20:
//   - SondeFrame: what a decoder reports per telemetry frame,
//   - SondeQueue: the thread-safe frame queue between the receiver thread and the app,
//   - ManchesterRx: receiver for Manchester-coded 2-FSK on the FM discriminator output,
//   - MeteomodemRx: header, bit coding and bytes of the M10 and M20 frames, and their checksum.
//
// ManchesterRx works in half-bit symbols. It integrates the discriminator over each symbol
// (running sum, so any sample rate with at least ~4 samples per symbol works) and looks for the
// frame header by correlating the last symbols with the known pattern. The correlation is
// normalised and done on mean-free values, so the level and a frequency offset (DC) do not
// matter; its sign gives the polarity. After the header it delivers one soft value per data bit
// (second half minus first half) and keeps the bit clock on the transition in the middle of
// every bit. A clearly better header during a frame starts a new frame.
#pragma once
#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

struct SondeFrame {
    std::string type;    // "DFM09", "DFM17", "M10", "M20", ...
    std::string serial;  // empty while not known yet (DFM sends it in pieces)
    int frame = -1;      // frame counter of the sonde (DFM, M10, M20: 8 bit)
    double lat = 0, lon = 0, alt = 0;  // degrees, metres; valid if hasPos
    double vE = 0, vN = 0, vU = 0;     // m/s
    int sats = -1;                      // satellites used, -1 = not sent
    float batteryV = 0;                 // 0 = not sent / not known yet
    bool hasPos = false;
};

class SondeQueue {
public:
    void push(const SondeFrame& f) {
        frames_.fetch_add(1);
        std::lock_guard<std::mutex> l(mtx_);
        if (out_.size() < 64) out_.push_back(f);
    }
    std::vector<SondeFrame> poll() {
        std::lock_guard<std::mutex> l(mtx_);
        std::vector<SondeFrame> r;
        r.swap(out_);
        return r;
    }
    void clear() {
        std::lock_guard<std::mutex> l(mtx_);
        out_.clear();
    }
    long frames() const { return frames_.load(); }

private:
    std::mutex mtx_;
    std::vector<SondeFrame> out_;
    std::atomic<long> frames_{0};
};

class ManchesterRx {
public:
    enum Event { kNone, kHeader, kBit };

    // header: the half-bit symbols of the frame header as sent ('0' / '1', at most 64);
    // threshold: least normalised correlation (0..1) that counts as a header
    ManchesterRx(double sampleRate, double symbolRate, const char* header, float threshold);
    void reset();
    // one discriminator sample (any scale; positive = higher frequency)
    void push(float x);
    // Events that became due with the last push(); call until it returns kNone. kHeader: a
    // header ended, the bits of a new frame follow (also in the middle of a frame). kBit: soft > 0 means the second half of the bit was the higher
    // frequency, seen with the polarity in which the header matched.
    Event next(float& soft);
    // the decoder has all bits of the frame: search the next header
    void endFrame() { inFrame_ = false; }
    // header matched with the opposite sign (lower frequency = symbol '1')
    bool inverted() const { return sign_ < 0; }

private:
    double at(double t) const;  // running sum at the (fractional) sample time t
    void search();

    double sym_;                 // samples per symbol
    float thr_;
    std::vector<int8_t> hdr_;    // +1 / -1 per symbol
    double hdrNorm_ = 1;
    std::vector<double> sum_;    // ring: running sum of the samples
    std::vector<double> pts_;
    size_t mask_ = 0;
    int64_t now_ = 0;            // samples so far
    double acc_ = 0;

    // header search: best correlation since the threshold was passed
    bool pending_ = false, wantNext_ = false;
    int64_t bestAt_ = 0;
    double best_ = 0, bestPrev_ = 0, bestNext_ = 0, last_ = 0;

    bool inFrame_ = false, headerDue_ = false;
    double t0_ = 0;              // start of the next bit
    double quality_ = 0;         // correlation of the header of the current frame
    double level_ = 0;           // average |soft|
    int sign_ = 1;
};

// Frames of the Meteomodem sondes on top of ManchesterRx. A frame starts with a fixed pattern of
// 32 symbols. In the data every bit cell starts with a change of frequency and a 1 has a second
// change in its middle; read as Manchester bits half a cell later, a data bit is 1 when two
// Manchester bits in a row are equal, so the polarity does not matter. Bytes are sent MSB first.
class MeteomodemRx {
public:
    static constexpr int kMaxBytes = 136;
    static const char kHeader[33];  // header as half-bit symbols

    MeteomodemRx(double sampleRate, double symbolRate) : rx_(sampleRate, symbolRate, kHeader, 0.76f) {}
    void reset() {
        rx_.reset();
        nBytes_ = nBits_ = 0;
    }
    // Discriminator samples. onByte(bytes, n) is called with the frame so far after each
    // complete byte; it returns false when the frame is complete or not wanted.
    template <class F>
    void feed(const float* x, size_t n, F onByte) {
        float soft;
        for (size_t i = 0; i < n; i++) {
            rx_.push(x[i]);
            for (;;) {
                const ManchesterRx::Event e = rx_.next(soft);
                if (e == ManchesterRx::kNone) break;
                if (e == ManchesterRx::kHeader) {
                    nBytes_ = nBits_ = 0;
                    buf_[0] = 0;
                    prev_ = 1;  // last Manchester bit of the header
                    continue;
                }
                const int m = soft > 0;
                buf_[nBytes_] = (uint8_t)(buf_[nBytes_] << 1 | (m == prev_));
                prev_ = m;
                if (++nBits_ < 8) continue;
                nBits_ = 0;
                nBytes_++;
                if (nBytes_ == kMaxBytes || !onByte((const uint8_t*)buf_, nBytes_)) {
                    rx_.endFrame();
                    break;
                }
                buf_[nBytes_] = 0;
            }
        }
    }

private:
    ManchesterRx rx_;
    uint8_t buf_[kMaxBytes];
    int nBytes_ = 0, nBits_ = 0, prev_ = 1;
};

// Checksum of the Meteomodem M10 and M20 frames (16 bit, linear, the firmware's own design).
uint16_t meteomodemCheck(const uint8_t* p, size_t n, uint16_t start = 0);
