// SPDX-License-Identifier: GPL-2.0-or-later
// 9600 Bd packet radio (G3RUH) receiver, see packet.h.
#include "packet.h"
#include <algorithm>
#include <cmath>
#include <utility>

uint16_t PacketDecoder::crc16(const uint8_t* p, size_t n) {
    uint16_t c = 0xFFFF;
    for (size_t i = 0; i < n; i++) {
        c ^= p[i];
        for (int k = 0; k < 8; k++) c = (c & 1) ? (uint16_t)((c >> 1) ^ 0x8408) : (uint16_t)(c >> 1);
    }
    return (uint16_t)~c;
}

bool HdlcDeframer::fcsOk(const uint8_t* p, size_t n) {
    return n >= 3 && PacketDecoder::crc16(p, n - 2) == (uint16_t)(p[n - 2] | p[n - 1] << 8);
}

void HdlcDeframer::reset() {
    hdlc_ = 0;
    inFrame_ = false;
    buf_.clear();
    done_.clear();
    cur_ = nbits_ = 0;
}

HdlcDeframer::Event HdlcDeframer::bit(int b) {
    hdlc_ = (hdlc_ << 1) | (uint32_t)b;
    if ((hdlc_ & 0xFF) == 0x7E) {  // flag: ends a frame and starts the next
        // the first seven bits of the closing flag are still in cur_: a whole frame leaves exactly them
        Event e = inFrame_ && nbits_ == 7 && !buf_.empty() ? Frame : Flag;
        if (e == Frame) done_.swap(buf_);
        inFrame_ = true;
        buf_.clear();
        cur_ = nbits_ = 0;
        return e;
    }
    if (!inFrame_) return None;
    if ((hdlc_ & 0x7F) == 0x7F) {  // seven ones: abort
        inFrame_ = false;
        return None;
    }
    if ((hdlc_ & 0x3F) == 0x3E) return None;  // zero after five ones: stuffed bit
    cur_ |= b << nbits_;                      // bytes arrive LSB first
    if (++nbits_ < 8) return None;
    if (buf_.size() >= max_) {
        inFrame_ = false;
        return None;
    }
    buf_.push_back((uint8_t)cur_);
    cur_ = nbits_ = 0;
    return None;
}

bool PacketDecoder::ax25Addresses(const uint8_t* p, size_t n) {
    for (size_t a = 0; a < 10; a++) {  // destination, source, up to 8 digipeaters
        if (n < (a + 1) * 7 + 1) return false;
        const uint8_t* c = p + a * 7;
        for (int i = 0; i < 6; i++) {
            int ch = c[i] >> 1;
            if ((c[i] & 1) || ch < 0x20 || ch > 0x7E) return false;
        }
        if (c[6] & 1) return a >= 1;  // last address: at least destination and source
    }
    return false;
}

void PacketDecoder::reset() {
    // windowed-sinc low-pass, cutoff 0.6 x bit rate
    const double fc = 0.6 * kBaud / kRate, pi = 3.14159265358979323846;
    double sum = 0;
    for (int i = 0; i < kTaps; i++) {
        double m = i - (kTaps - 1) / 2.0;
        double s = m == 0 ? 2 * fc : std::sin(2 * pi * fc * m) / (pi * m);
        sum += taps_[i] = (float)(s * (0.54 - 0.46 * std::cos(2 * pi * i / (kTaps - 1))));
    }
    for (float& t : taps_) t = (float)(t / sum);
    for (float& h : hist_) h = 0;
    histPos_ = 0;
    hi_ = lo_ = prev_ = t_ = 0;
    scr_ = 0;
    prevD_ = 0;
    hdlc_.reset();
    fec_.reset();
    fecOut_.clear();
    held_.clear();
    std::lock_guard<std::mutex> l(mtx_);
    out_.clear();
}

void PacketDecoder::feed(const float* x, size_t n) {
    if (taps_[kTaps / 2] == 0) reset();
    const float spb = (float)kRate / kBaud;
    for (size_t i = 0; i < n; i++) {
        hist_[histPos_] = std::isfinite(x[i]) ? x[i] : 0.f;  // NaN would stay in the peak followers for good
        if (++histPos_ == kTaps) histPos_ = 0;
        float v = 0;
        for (int k = 0, j = histPos_; k < kTaps; k++) {
            v += taps_[k] * hist_[j];
            if (++j == kTaps) j = 0;
        }
        // peaks: followed quickly upwards, released over about 100 bits
        hi_ += (v > hi_ ? 0.2f : 0.002f) * (v - hi_);
        lo_ += (v < lo_ ? 0.2f : 0.002f) * (v - lo_);
        v -= 0.5f * (hi_ + lo_);
        float last = t_;
        t_ += 1.f;
        // level crossing = bit boundary; pull the clock so boundaries sit at t = 0
        if ((v > 0) != (prev_ > 0)) {
            float frac = prev_ / (prev_ - v + 1e-12f);
            float at = last + frac;
            float err = at < spb / 2 ? at : at - spb;
            t_ -= 0.1f * err;
        }
        if (last < spb / 2 && t_ >= spb / 2) {  // middle of the bit lies between the two samples
            float mid = prev_ + (v - prev_) * (spb / 2 - last) / (t_ - last);
            bit(mid > 0 ? 1 : 0);
        }
        if (t_ >= spb) t_ -= spb;
        prev_ = v;
    }
}

void PacketDecoder::bit(int raw) {
    int d = (raw ^ (int)(scr_ >> 11) ^ (int)(scr_ >> 16)) & 1;  // 1 + x^12 + x^17
    scr_ = (scr_ << 1) | (uint32_t)raw;
    int b = d == prevD_ ? 1 : 0;  // NRZI
    prevD_ = d;

    if (hdlc_.bit(b) == HdlcDeframer::Frame) endFrame(hdlc_.frame());
    fec_.bit(raw, b, fecOut_);
    for (PacketFrame& f : fecOut_) {
        auto same = std::find_if(held_.begin(), held_.end(), [&](const PacketFrame& h) { return h.data == f.data; });
        if (same != held_.end()) held_.erase(same);
        hand(std::move(f));
    }
    fecOut_.clear();
    if (!held_.empty() && !fec_.inFx25()) {  // the block was not readable
        for (PacketFrame& f : held_) hand(std::move(f));
        held_.clear();
    }
}

void PacketDecoder::endFrame(const std::vector<uint8_t>& f) {
    size_t n = f.size();
    if (n < 17 || !HdlcDeframer::fcsOk(f.data(), n)) return;
    if (!ax25Addresses(f.data(), n - 2)) return;
    PacketFrame p;
    p.data.assign(f.begin(), f.end() - 2);
    if (fec_.inFx25()) held_.push_back(std::move(p));
    else hand(std::move(p));
}

void PacketDecoder::hand(PacketFrame f) {
    frames_++;
    std::lock_guard<std::mutex> l(mtx_);
    if (out_.size() < 256) out_.push_back(std::move(f));
}

std::vector<PacketFrame> PacketDecoder::poll() {
    std::lock_guard<std::mutex> l(mtx_);
    return std::exchange(out_, {});
}
